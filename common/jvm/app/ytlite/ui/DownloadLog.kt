package app.ytlite.ui

/**
 * M36: where the time of the last downloads went, for the account report ("downloads are slow" came back twice, and nothing on the tablet
 * said what is slow there): the links, how fast the bytes came, over how many connections, how long the player had the line, fresh links
 * asked for, and the joining. Lives in memory, the newest [KEEP]; no titles, no addresses.
 */
object DownloadLog {
    private const val KEEP = 8
    private val lines = ArrayDeque<String>()

    class Entry(private val now: () -> Long = System::currentTimeMillis) {
        private val t0 = now()
        private var links = 0L; private var what = ""
        private var since = 0L; private var from = 0L
        private var bytes = 0L; private var ms = 0L; private var joined = 0L; private var fresh = 0
        /** the most connections open at once */
        @Volatile var connections = 1
        /** ms with one connection because the player needed the line */
        @Volatile var held = 0L

        fun links(client: String, picture: String) { links = now() - t0; what = "$picture from $client" }
        fun begin(have: Long) { since = now(); from = have }
        fun end(have: Long) { ms += now() - since; bytes += have - from }
        fun renewed() { fresh++ }
        inline fun join(block: () -> Unit) { val t = System.currentTimeMillis(); block(); joinedIn(System.currentTimeMillis() - t) }
        fun joinedIn(t: Long) { joined = t }

        fun line(): String = "  $what: links ${secs(links)}, ${bytes / 1_000_000} MB in ${secs(ms)} (${speedText(if (ms > 0) bytes * 1000 / ms else 0)}, up to $connections connections" +
            (if (held > 0) ", one for ${secs(held)} while the video on the screen loaded" else "") + (if (fresh > 0) ", $fresh fresh links" else "") + "), joined in ${secs(joined)}\n"
        private fun secs(t: Long) = "${t / 100 / 10.0} s"
    }

    fun add(e: Entry) = put(e.line())
    fun note(what: String) = put("  $what\n")
    private fun put(line: String) = synchronized(lines) { lines.addLast(line); while (lines.size > KEEP) lines.removeFirst() }

    fun report(): String = synchronized(lines) { if (lines.isEmpty()) "" else "Last downloads:\n" + lines.joinToString("") }

    /** for tests */
    fun clear() = synchronized(lines) { lines.clear() }
}

/** how fast something comes in: the last few seconds of (time, bytes there) */
internal class Meter(private val span: Long = 4_000) {
    private val seen = ArrayDeque<Pair<Long, Long>>()
    /** [bytes] are there at [now] (ms): bytes a second, or null while there is too little to tell */
    fun at(now: Long, bytes: Long): Long? {
        // (fewer than before: a piece is asked for again)
        while (seen.isNotEmpty() && seen.last().second > bytes) seen.removeLast()
        seen.addLast(now to bytes)
        while (seen.size > 2 && now - seen.first().first > span) seen.removeFirst()
        val (t, b) = seen.first()
        return if (now - t < 800) null else (bytes - b) * 1000 / (now - t)
    }
}
