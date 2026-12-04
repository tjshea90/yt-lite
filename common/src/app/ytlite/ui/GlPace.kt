package app.ytlite.ui

/**
 * The own renderer's ladder for a 60 frames-a-second video: how the player's pictures are paced, judged by how many of them the renderer really drew.
 *
 * Why (the 1.11.0 report, and the Android 10 source it was read against): the own renderer drew 51 to 52 of the 59 pictures a second the player handed
 * over. A SurfaceTexture's queue is droppable: a picture queued while the previous one has not been taken yet REPLACES it, silently. The renderer's
 * thread needed about 14 ms of every 16.7 ms (and more with the tails of its steps), so it was late for more than one picture gap often enough to lose
 * one picture in eight; the window's three buffers also made its drawing step wait when pictures were handed over 25 ms (1.5 pictures) ahead. Media3 sends
 * a picture 40 to 50 ms before its time; this holds each one back until [LEAD_MS] before its time, so the thread meets it when it is needed.
 *
 * The rungs (each judged by the delivery share of the window before it: pictures drawn / pictures the player released, windows of [WINDOW_MS],
 * [STRIKES] in a row):
 *  0 [STAGE_PLAIN] the player's own release (what 1.11.0 did); only [OFF] and the test use it.
 *  1 [STAGE_LEAD] the release is held until [LEAD_MS] before the picture's time. The first rung of [AUTO].
 *  2 [STAGE_HOLD] as 1, and the processor is held at a high clock and the renderer's thread runs at an urgent priority: helps if the 8 ms the renderer spends
 *    taking a picture from the decoder is processor work (the next report says: it measures the thread's processor time in that step). Taken when the share
 *    stays under [SHARE_NEXT].
 *  3 [STAGE_HALF] every second picture is left out (30 even pictures a second, the way [HalfRate] does it for the TextureView): only when the share stays
 *    under [SHARE_HALF] with the processor held, because 30 even pictures look better than 45 uneven ones, but 53 of 60 do not need it.
 * [LEAD] and [HOLD] force rung 1 and 2, [OFF] rung 0 (the Performance test compares them); [AUTO] climbs. A video under [MIN_FPS] is never paced.
 *
 * Pure logic, so it is tested without a tablet: the player gives it the clock, how many pictures it released and the renderer drew, and what is playing.
 */
class GlPace {
    companion object {
        const val AUTO = ""
        const val OFF = "off"
        const val LEAD = "lead"
        const val HOLD = "hold"
        const val STAGE_PLAIN = 0
        const val STAGE_LEAD = 1
        const val STAGE_HOLD = 2
        const val STAGE_HALF = 3
        /** a video this fast (frames a second) or more is paced: 50, 59.94 and 60 qualify, 30 and 29.97 never do */
        const val MIN_FPS = 48f
        const val WINDOW_MS = 3_000L
        const val STRIKES = 2
        /** under this share of the player's pictures drawn, for [STRIKES] windows: the next rung */
        const val SHARE_NEXT = 0.93
        /** under this share at rung 2: every second picture */
        const val SHARE_HALF = 0.80
        /** how long before its own time a picture is handed to the renderer (the display's three buffers hold about 1.2 pictures of that) */
        const val LEAD_MS = 32L
        /** a window in which the player released fewer pictures than this says nothing (a stall, a seek, a pause) */
        const val MIN_RELEASED = 45L
        /** the lines of the ladder's history kept for the report */
        private const val KEEP = 6

        fun eligible(fps: Float, own: Boolean): Boolean = own && fps >= MIN_FPS
    }

    /** [AUTO], [OFF], [LEAD] or [HOLD]; read for every picture on the player's own thread */
    @Volatile var mode: String = AUTO
    @Volatile private var auto = STAGE_LEAD

    /** the rung in force now */
    val stage: Int get() = when (mode) { OFF -> STAGE_PLAIN; LEAD -> STAGE_LEAD; HOLD -> STAGE_HOLD; else -> auto }

    /** how long before its time a picture is released to the renderer, in ns; 0 = as the player does it. Read for every picture; applies to a video of [MIN_FPS] and more only */
    val leadNs: Long get() = if (stage >= STAGE_LEAD) LEAD_MS * 1_000_000L else 0L

    /** the processor is held at a high clock and the renderer's thread is made urgent (rung 2; the player asks [app.ytlite.android.CpuHold] and stops when the video pauses) */
    val boost: Boolean get() = stage == STAGE_HOLD

    /** every second picture is being left out now (rung 3) */
    fun halving(fps: Float, own: Boolean): Boolean = eligible(fps, own) && stage == STAGE_HALF

    private var since = -1L
    private var releasedThen = 0L
    private var drawnThen = 0L
    private var strikes = 0
    private var started = -1L
    private var judged = 0
    private val log = ArrayList<String>()

    /** a new video, or a new renderer: start again at the first rung and judge from the start */
    fun reset() {
        auto = STAGE_LEAD; since = -1L; strikes = 0; started = -1L; judged = 0
        synchronized(log) { log.clear() }
    }

    /** what the ladder did for this video, for the report: "release held until 32 ms before each picture's time; processor held from 9 s (drew 88 % of 177 pictures)" */
    fun history(): String = synchronized(log) {
        val base = when (mode) {
            OFF -> "the player's own release (pacing off, a test setting)"
            LEAD -> "release held until $LEAD_MS ms before each picture's time (a test setting)"
            HOLD -> "release held until $LEAD_MS ms before each picture's time, processor held and the thread urgent (a test setting)"
            else -> "release held until $LEAD_MS ms before each picture's time"
        }
        if (log.isEmpty()) base else base + "; " + log.joinToString("; ")
    }

    private fun note(nowMs: Long, what: String) = synchronized(log) { log.add("$what from ${(nowMs - started) / 1000} s"); while (log.size > KEEP) log.removeAt(0); Unit }

    /**
     * Called by the player's own position clock (twice a second while it plays), no extra wake-up. [released] is how many pictures the player has handed over
     * so far, [drawn] how many of them the renderer has taken (drawn or thrown away with no window), both since the video was loaded; [playing] is false while
     * it is paused or loading, which starts the window again (the rung stays: the same video goes on). [own] says the own renderer is the video's output.
     */
    fun tick(nowMs: Long, released: Long, drawn: Long, playing: Boolean, fps: Float, own: Boolean) {
        if (mode != AUTO || auto >= STAGE_HALF || !eligible(fps, own) || !playing) {
            since = -1L; strikes = 0
            if (auto == STAGE_HOLD) judged = 0       // the processor is let go while it is not playing: the clock has to climb again
            return
        }
        if (started < 0) started = nowMs
        if (since < 0 || released < releasedThen || drawn < drawnThen) { since = nowMs; releasedThen = released; drawnThen = drawn; strikes = 0; return }      // (counters that went back: a new decoder, a new video)
        val span = nowMs - since
        if (span < WINDOW_MS) return
        val dReleased = released - releasedThen
        val dDrawn = drawn - drawnThen
        since = nowMs; releasedThen = released; drawnThen = drawn
        if (dReleased < MIN_RELEASED) { strikes = 0; return }
        val share = dDrawn.toDouble() / dReleased
        val said = "it drew ${Math.round(share * 100)} % of the $dReleased pictures the player released"
        when (auto) {
            STAGE_LEAD -> {
                strikes = if (share < SHARE_NEXT) strikes + 1 else 0
                if (strikes >= STRIKES) { auto = STAGE_HOLD; strikes = 0; judged = 0; note(nowMs, "processor held high and the thread urgent ($said)") }
            }
            STAGE_HOLD -> {
                judged++
                if (judged < 2) return                 // the first window after the change is the clock climbing
                strikes = if (share < SHARE_HALF) strikes + 1 else 0
                if (strikes >= STRIKES) { auto = STAGE_HALF; strikes = 0; note(nowMs, "every second picture ($said with the processor held)") }
            }
        }
    }
}
