package app.ytlite.ui

/**
 * A 60 frames-a-second video on the sharper picture (a TextureView): show every second picture when the screen cannot draw them all.
 *
 * Why: on the TextureView the window is drawn again for every picture, and the 1.5.0 report (60 fps video, video page) shows the tablet's graphics chip
 * managing about 36 of the 60 a second, unevenly, with the decoder dropping nothing: the pictures that came too late for a draw were thrown away by the
 * window, and the rest arrived at uneven gaps. Every second picture, at an even 30 a second, costs half the work and has no such gaps. (A SurfaceView does not
 * have the problem: the screen's own hardware shows each picture, so this never applies to it.)
 *
 * Three ways, Settings → Player → "60 fps videos": [AUTO] (the default) watches how many pictures the window really draws a second and climbs a ladder, for
 * that video only, each step judged by what the screen then really draws: 0 plain; 1 ([STAGE_BOOST]) the processor held at a high clock, because the tablet's
 * governor lags behind a frame loop (the 1.6.0 scroll test: held processor, 7.8 → 2.5 % missed refreshes); 2 ([STAGE_HALF]) every second picture. A step is
 * taken when the window is under [SHARE] of the video's rate for [STRIKES] windows of [WINDOW_MS] in a row; stage 1 gets one window to take hold and is
 * dropped for stage 2 if the next one is still under. [ON] goes straight to stage 2; [OFF] never leaves out a picture (it may still use stage 1).
 * A faster screen never leaves stage 0. Pure logic, so it is tested without a tablet: the player gives it the clock, the window's frame count and what is playing.
 */
class HalfRate {
    companion object {
        const val AUTO = ""
        const val ON = "on"
        const val OFF = "off"
        const val STAGE_PLAIN = 0
        const val STAGE_BOOST = 1
        const val STAGE_HALF = 2
        /** a video this fast (frames a second) or more is a candidate: 50, 59.94 and 60 qualify, 30 and 29.97 never do */
        const val MIN_FPS = 48f
        const val WINDOW_MS = 3_000L
        const val STRIKES = 2
        const val SHARE = 0.8
        /** the lines of the ladder's history kept for the report */
        private const val KEEP = 6

        fun eligible(fps: Float, textureView: Boolean): Boolean = textureView && fps >= MIN_FPS

        /**
         * Whether the picture with this time stamp is one of the second ones, which are left out: the picture's number in the video's own frame count, rounded,
         * is odd. Rounding takes up the small jitter of the time stamps. A picture that is kept always has its neighbours left out, so the gaps are even.
         */
        fun leaveOut(presentationUs: Long, fps: Float): Boolean {
            if (fps <= 0f) return false
            return Math.round(presentationUs.toDouble() * fps / 1_000_000.0) and 1L == 1L
        }
    }

    @Volatile var mode: String = AUTO
    @Volatile var stage = STAGE_PLAIN
        private set
    /** every second picture is being left out (stage 2 in the automatic mode) */
    val active: Boolean get() = stage == STAGE_HALF
    /** the processor should be held at a high clock now (stage 1; the player asks [app.ytlite.android.CpuHold] and stops when the video pauses) */
    val boost: Boolean get() = stage == STAGE_BOOST

    private var since = -1L
    private var framesThen = 0L
    private var strikes = 0
    private var started = -1L
    private var judged = 0
    private val log = ArrayList<String>()

    /** a new video, or a new surface: judge from the start */
    fun reset() { stage = STAGE_PLAIN; since = -1L; strikes = 0; started = -1L; judged = 0; synchronized(log) { log.clear() } }

    /** whether pictures are being left out now (read for every picture, on the player's own thread) */
    fun wants(fps: Float, textureView: Boolean): Boolean = eligible(fps, textureView) && when (mode) { ON -> true; OFF -> false; else -> stage == STAGE_HALF }

    /** what the ladder did for this video, for the report: "plain; CPU held high from 9 s (the window drew 36 a second of 60); every second picture from 15 s (…)" */
    fun history(): String = synchronized(log) { if (log.isEmpty()) (if (mode == ON) "every second picture from the start (Settings)" else "") else "plain; " + log.joinToString("; ") }

    private fun note(nowMs: Long, what: String) = synchronized(log) { log.add("$what from ${(nowMs - started) / 1000} s"); while (log.size > KEEP) log.removeAt(0); Unit }

    /**
     * Called by the player's own position clock (twice a second while it plays), no extra wake-up. [windowFrames] is how many frames the window has drawn
     * in all so far; [playing] is false while it is paused or loading, which starts the window count again (the stage stays: the same video goes on).
     */
    fun tick(nowMs: Long, windowFrames: Long, playing: Boolean, fps: Float, textureView: Boolean) {
        if (mode == ON || stage == STAGE_HALF || !eligible(fps, textureView) || !playing) {
            since = -1L; strikes = 0
            if (stage == STAGE_BOOST) judged = 0       // the processor is let go while it is not playing: the clock has to climb again
            return
        }
        if (started < 0) started = nowMs
        if (since < 0) { since = nowMs; framesThen = windowFrames; return }
        val span = nowMs - since
        if (span < WINDOW_MS) return
        val perSecond = (windowFrames - framesThen) * 1000.0 / span
        since = nowMs; framesThen = windowFrames
        val bad = perSecond < SHARE * fps
        val said = "the window drew ${perSecond.toInt()} a second of ${fps.toInt()}"
        when (stage) {
            STAGE_PLAIN -> {
                strikes = if (bad) strikes + 1 else 0
                if (strikes >= STRIKES) { stage = STAGE_BOOST; strikes = 0; judged = 0; note(nowMs, "processor held high ($said)") }
            }
            STAGE_BOOST -> {
                judged++
                if (judged < 2) return                 // the first window after the change is the clock climbing
                strikes = if (bad) strikes + 1 else 0
                // the first window that counts decides: still under means the processor was not the limit
                if (bad && mode != OFF && (judged == 2 || strikes >= STRIKES)) { stage = STAGE_HALF; note(nowMs, "every second picture ($said with the processor held)") }
            }
        }
    }
}
