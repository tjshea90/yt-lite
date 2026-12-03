package app.ytlite.ui

import kotlin.math.abs

/**
 * How the performance test moves a list. The two loops take what they need as functions (the next frame, a scroll by so many pixels), so
 * the part that can go wrong without a tablet to try it on, turning round at the ends and never standing still, is checked by unit tests
 * with a fake list; PerfTest.kt gives them the real one.
 */
object PerfScrolling {
    /**
     * A steady scroll for [ms] milliseconds at [pxPerSec], one step per frame, down the page and, where the list ends, back up (and down again
     * at the top). [inFrame] runs what it is given INSIDE the next frame (the frame's own callback, with its time in nanoseconds): the list is
     * moved, and so measured, composed and laid out, in the frame that draws it, as a finger's drag is, and not in a message after it (which
     * would hide that work from the frame timing); [by] scrolls by that many pixels (positive: down the page) and returns how far the list
     * really went; [turned] is told each time the direction is set (true: down), the first time at the start.
     */
    suspend fun slow(ms: Long, pxPerSec: Float, inFrame: suspend ((Long) -> Unit) -> Unit, by: (Float) -> Float, turned: (Boolean) -> Unit) {
        var down = true
        turned(true)
        var start = -1L
        var last = 0L
        var stuck = 0
        var finished = false
        while (!finished) {
            inFrame { now ->
                if (start < 0) {
                    start = now; last = now
                } else if ((now - start) / 1_000_000L >= ms) {
                    finished = true
                } else {
                    // a long frame (a pause of the whole app) must not become one huge jump
                    val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.1f)
                    last = now
                    val want = (if (down) 1f else -1f) * pxPerSec * dt
                    if (want != 0f) {
                        val got = by(want)
                        // a list that hardly moved is at its end (or its top): turn round once that has happened twice running
                        stuck = if (abs(got) < abs(want) * 0.25f) stuck + 1 else 0
                        if (stuck >= 2) { down = !down; stuck = 0; turned(down) }
                    }
                }
            }
        }
    }

    /**
     * [n] quick flicks one after the other, [pauseMs] apart (the list slows down by itself after each, as it does after a finger lets go):
     * down the page, or up when the list can go no further down. [flick] moves the list by the pixels given (negative: up) in one quick
     * decelerating movement and returns when it has stopped; [pause] waits [pauseMs]; [turned] is told each flick's direction (true: down).
     */
    suspend fun flicks(
        n: Int,
        distance: () -> Float,
        canForward: () -> Boolean,
        flick: suspend (Float) -> Unit,
        pause: suspend () -> Unit,
        turned: (Boolean) -> Unit,
    ) {
        repeat(n) {
            val down = canForward()
            turned(down)
            val d = abs(distance())
            flick(if (down) d else -d)
            pause()
        }
    }
}
