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

    /** one picture drawn: the steps in microseconds and how far ahead of its time it went ([aheadUs] = null when it had no time) */
    fun picture(updateUs: Int, drawUs: Int, swapUs: Int, aheadUs: Int?) {
        synchronized(lock) {
            update[next] = updateUs; draw[next] = drawUs; swap[next] = swapUs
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
     * clock of [reset]. Says only what was counted: how many pictures reached the screen's buffer and how long the steps took, never that they were seen.
     */
    fun summary(nowMs: Long, fps: Float): String = synchronized(lock) {
        if (drawn == 0L && noWindow == 0L && errors == 0L) return ""
        val seconds = ((nowMs - sinceMs) / 1000.0).coerceAtLeast(0.001)
        val perSecond = drawn / seconds
        val sb = StringBuilder("Own renderer: $drawn pictures drawn in ${String.format(Locale.US, "%.1f", seconds)} s (${perSecond.toInt()} a second")
        if (fps > 0f) sb.append(" against the video's ${fps.toInt()}")
        sb.append(")")
        if (stored > 0) {
            sb.append("; each picture").append(if (drawn > stored) " (the last $stored)" else "").append(", median / 90 % under / worst, in ms: taking it from the decoder ${steps(update, stored)}, drawing it ${steps(draw, stored)}, handing it to the screen ${steps(swap, stored)}")
            val timed = (0 until stored).filter { ahead[it] != Int.MIN_VALUE }
            if (timed.isNotEmpty()) {
                val mean = timed.sumOf { ahead[it].toLong() }.toDouble() / timed.size / 1000.0
                sb.append("; handed over ${String.format(Locale.US, "%.1f", mean)} ms before its time on average, ${timed.count { ahead[it] < 0 }} of them after their time")
            }
        }
        if (note.isNotEmpty()) sb.append("; ").append(note)
        if (unstamped > 0) sb.append("; $unstamped carried a time that cannot be right and were shown at once")
        if (redrawn > 0) sb.append("; $redrawn drawn again for a window that came back")
        if (noWindow > 0) sb.append("; $noWindow taken while no window was showing")
        sb.append("; ").append(when (errors) { 0L -> "no errors"; 1L -> "1 error"; else -> "$errors errors" }).append('.')
        sb.toString()
    }
}
