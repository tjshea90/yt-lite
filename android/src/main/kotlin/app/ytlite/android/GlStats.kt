package app.ytlite.android

import java.util.Locale

/**
 * What the own renderer ([GlPicture]) counted for the video that is playing: how many pictures it drew, how long each step of a picture took and how early it was
 * handed to the screen. Written on the renderer's thread, read for the report. Plain numbers and no Android classes, so it is tested without a tablet.
 *
 * The three steps of a picture, in microseconds: [update] (taking it from the decoder: the texture is bound to the new buffer, and on this chip that can wait for
 * the decoder's fence), [draw] (the GL calls that put it on the screen's buffer) and [swap] (handing the buffer to the display hardware, which waits when the
 * hardware still holds three). [ahead] is how long before its own time the picture was handed over: the time Media3 gave it, minus the clock at the hand-over;
 * negative = it came after its time and shows a refresh late.
 */
internal class GlStats {
    companion object {
        /** how many pictures are remembered: a 45 s step at 60 a second is 2700 */
        const val RING = 4096

        /** a gap between two pictures' work under this: the next picture was already waiting for the thread */
        const val WAITING_US = 1_000

        /**
         * how many pictures are always on their way when the player's count and the renderer's count are read: the player counts a picture when it hands it over (and,
         * with the paced release, a little before the picture is even sent), the renderer when it has taken it, about 14 ms to 50 ms later, which is two to four pictures
         * of a 60 fps video; a difference up to this is not a loss
         */
        const val IN_FLIGHT = 4L

        /** the reading under which [share] of the readings are (a sorted copy of the first [n] of [a]), 0 when there are none */
        fun percentile(a: IntArray, n: Int, share: Double): Int {
            if (n <= 0) return 0
            val s = a.copyOf(n).also { it.sort() }
            return s[((n - 1) * share).toInt().coerceIn(0, n - 1)]
        }

        private fun ms(us: Int) = String.format(Locale.US, "%.1f", us / 1000.0)
    }

    /** something about the driver that changes how to read the numbers (not cleared by [reset]); "" = nothing */
    @Volatile var note = ""

    private val lock = Any()
    private val update = IntArray(RING)
    private val draw = IntArray(RING)
    private val swap = IntArray(RING)
    private val ahead = IntArray(RING)
    private val cpu = IntArray(RING)
    private val gap = IntArray(RING)
    private var stored = 0
    private var next = 0
    private var sinceMs = 0L

    /** pictures drawn on the screen's buffer since [reset] */
    @Volatile var drawn = 0L; private set
    /** pictures taken from the decoder while no window was showing (the app or the page was away): they were thrown away */
    @Volatile var noWindow = 0L; private set
    /** the last picture drawn again for a window that came back (not counted in [drawn]) */
    @Volatile var redrawn = 0L; private set
    @Volatile var errors = 0L; private set
    /** pictures handed over after their own time */
    @Volatile var late = 0L; private set
    /** pictures that carried a time too far from the clock to be right (shown at once instead of at that time) */
    @Volatile var unstamped = 0L; private set

    fun reset(nowMs: Long) {
        synchronized(lock) {
            stored = 0; next = 0; sinceMs = nowMs
            drawn = 0; noWindow = 0; redrawn = 0; errors = 0; late = 0; unstamped = 0
        }
    }

    /**
     * one picture drawn: the steps in microseconds and how far ahead of its time it went ([aheadUs] = null when it had no time); [updateCpuUs] the thread's own
     * processor time inside the update and [gapUs] the rest between the previous picture's work and this one's (-1 = not known)
     */
    fun picture(updateUs: Int, drawUs: Int, swapUs: Int, aheadUs: Int?, updateCpuUs: Int = -1, gapUs: Int = -1) {
        synchronized(lock) {
            update[next] = updateUs; draw[next] = drawUs; swap[next] = swapUs; cpu[next] = updateCpuUs; gap[next] = gapUs
            if (aheadUs != null) { ahead[next] = aheadUs; if (aheadUs < 0) late++ } else ahead[next] = Int.MIN_VALUE
            next = (next + 1) % RING
            if (stored < RING) stored++
            drawn++
        }
    }

    fun noWindowPicture() { noWindow++ }
    fun redraw() { redrawn++ }
    fun error() { errors++ }
    fun unstampedPicture() { unstamped++ }

    private fun steps(a: IntArray, n: Int) = "${ms(percentile(a, n, 0.5))} / ${ms(percentile(a, n, 0.9))} / ${ms(percentile(a, n, 1.0))}"

    /**
     * One sentence for the performance report; "" when nothing was drawn and nothing went wrong. [fps] is the video's own frame rate (0 = unknown), [nowMs] the
     * clock of [reset], [released] how many pictures the player has handed to the renderer's surface since the video was loaded (-1 = not known). Says only what
     * was counted: how many pictures reached the screen's buffer and how long the steps took, never that they were seen. A picture the player released that the
     * renderer never took was replaced in the decoder's queue (Android's queue keeps one picture; a newer one replaces an older one that nobody has taken yet).
     */
    fun summary(nowMs: Long, fps: Float, released: Long = -1L): String = synchronized(lock) {
        if (drawn == 0L && noWindow == 0L && errors == 0L) return ""
        val seconds = ((nowMs - sinceMs) / 1000.0).coerceAtLeast(0.001)
        val perSecond = drawn / seconds
        val sb = StringBuilder("Own renderer: $drawn pictures drawn in ${String.format(Locale.US, "%.1f", seconds)} s (${perSecond.toInt()} a second")
        if (fps > 0f) sb.append(" against the video's ${fps.toInt()}")
        sb.append(")")
        val taken = drawn + noWindow
        if (released > 0L && released >= taken) {
            val lost = released - taken
            sb.append("; the player released $released pictures to it and ").append(
                if (lost <= IN_FLIGHT) "it took every one (up to $IN_FLIGHT are always still on their way when the two counts are read)"
                else "it took ${taken} (${Math.round(taken * 100.0 / released)} %): $lost were replaced in the decoder's queue before it could take them (up to $IN_FLIGHT of those are still on their way)",
            )
        }
        if (stored > 0) {
            sb.append("; each picture").append(if (drawn > stored) " (the last $stored)" else "").append(", median / 90 % under / worst, in ms: taking it from the decoder ${steps(update, stored)}")
            val cpus = (0 until stored).map { cpu[it] }.filter { it >= 0 }.toIntArray()
            if (cpus.isNotEmpty()) sb.append(" (the thread's own processor time in it: median ${ms(percentile(cpus, cpus.size, 0.5))}, 90 % under ${ms(percentile(cpus, cpus.size, 0.9))})")
            sb.append(", drawing it ${steps(draw, stored)}, handing it to the screen ${steps(swap, stored)}")
            val timed = (0 until stored).filter { ahead[it] != Int.MIN_VALUE }
            if (timed.isNotEmpty()) {
                val mean = timed.sumOf { ahead[it].toLong() }.toDouble() / timed.size / 1000.0
                sb.append("; handed over ${String.format(Locale.US, "%.1f", mean)} ms before its time on average, ${timed.count { ahead[it] < 0 }} of them after their time")
            }
            val gaps = (0 until stored).map { gap[it] }.filter { it >= 0 }
            if (gaps.isNotEmpty()) sb.append("; ${Math.round(gaps.count { it < WAITING_US } * 100.0 / gaps.size)} % of the pictures were already waiting when the thread finished the one before (under ${WAITING_US / 1000} ms between the two)")
        }
        if (note.isNotEmpty()) sb.append("; ").append(note)
        if (unstamped > 0) sb.append("; $unstamped carried a time that cannot be right and were shown at once")
        if (redrawn > 0) sb.append("; $redrawn drawn again for a window that came back")
        if (noWindow > 0) sb.append("; $noWindow taken while no window was showing")
        sb.append("; ").append(when (errors) { 0L -> "no errors"; 1L -> "1 error"; else -> "$errors errors" }).append('.')
        sb.toString()
    }
}
