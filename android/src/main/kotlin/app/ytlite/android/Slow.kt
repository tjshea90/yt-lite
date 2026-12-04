package app.ytlite.android

/**
 * Main-thread work that took long, for the report ("the app is not responding" came up on the tablet and left no trace).
 *
 * Nothing runs by itself: [time] wraps the calls that can block the main thread (attaching or detaching the video surface, loading a video,
 * making the video view and waiting for the own renderer, making the media session and its notification, writing the library when the app
 * leaves the screen), and only a call that took [LIMIT_MS] or more is written down, in a ring of [KEEP] lines that lives in memory (no file, no
 * thread, no polling). The report shows it, so the next "not responding" says which call it was. Since 1.13.0 the limit is 60 ms, four frames: at
 * 250 ms the 1.12.0 report said "none" while opening a video drew its frames at 64 ms and single ones at 193 to 276 ms, and nothing said what in.
 */
object Slow {
    const val LIMIT_MS = 60L
    /** a call this long is marked in the line (it is the kind that makes a dialog "not responding" when it repeats) */
    const val SERIOUS_MS = 250L
    const val KEEP = 32

    private val ring = ArrayDeque<String>()
    private var count = 0

    inline fun <T> time(what: String, block: () -> T): T {
        val t0 = System.nanoTime()
        try {
            return block()
        } finally {
            note(what, (System.nanoTime() - t0) / 1_000_000L)
        }
    }

    /** a call of [ms] milliseconds: written down only when it was slow */
    fun note(what: String, ms: Long) {
        if (ms < LIMIT_MS) return
        synchronized(ring) {
            count++
            ring.addLast(line(count, what, ms))
            while (ring.size > KEEP) ring.removeFirst()
        }
    }

    fun line(n: Int, what: String, ms: Long) = "#$n $what took $ms ms" + if (ms >= SERIOUS_MS) " (!)" else ""

    /** the report's lines; empty when nothing was slow */
    fun report(): String = synchronized(ring) {
        if (ring.isEmpty()) "Slow main-thread calls (>= $LIMIT_MS ms): none since the app started\n"
        else "Slow main-thread calls (>= $LIMIT_MS ms), $count since the app started, the last ${ring.size}:\n" + ring.joinToString("") { "  $it\n" }
    }

    /** for tests */
    fun clear() = synchronized(ring) { ring.clear(); count = 0 }
}
