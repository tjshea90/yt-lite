package app.ytlite.ui

import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** TEMPORARY (M36): the pieces as 1.20.1 asked for them and as they are asked for now, on lines of several kinds; prints the speeds */
class TempSpeedTest {
    /** a server whose line carries [line] bytes a second in all and [each] on one connection, [trip] ms away; [hop]: every request to /v is sent on to /w first */
    private class Line(val line: Long, val each: Long, val trip: Long, val hop: Boolean, val size: Int) : AutoCloseable {
        val s = ServerSocket(0); val url = "http://127.0.0.1:${s.localPort}/v"; @Volatile var open = 0; var most = 0
        private var free = 0L                    // when the shared line is free again, ns
        init { thread(isDaemon = true) { while (true) { val c = try { s.accept() } catch (e: Exception) { break }; thread(isDaemon = true) { try { serve(c) } catch (_: Exception) {} } } } }
        private fun serve(c: Socket) = c.use {
            c.tcpNoDelay = true
            Thread.sleep(trip)                   // the connection's own handshake
            val r = c.getInputStream().bufferedReader(Charsets.ISO_8859_1); val o = c.getOutputStream(); val b = ByteArray(8192)
            while (true) {
                val first = r.readLine() ?: break; var from = 0; var to = size - 1
                while (true) { val l = r.readLine() ?: return@use; if (l.isEmpty()) break; Regex("(?i)range: bytes=(\\d+)-(\\d+)").find(l)?.let { from = it.groupValues[1].toInt(); to = it.groupValues[2].toInt() } }
                Thread.sleep(trip)
                if (hop && first.startsWith("GET /v")) { o.write("HTTP/1.1 302 Found\r\nLocation: /w\r\nContent-Length: 0\r\n\r\n".toByteArray()); o.flush(); continue }
                synchronized(this) { open++; most = maxOf(most, open) }
                o.write("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $from-$to/$size\r\nContent-Length: ${to - from + 1}\r\n\r\n".toByteArray())
                var left = to - from + 1; var mine = System.nanoTime()
                while (left > 0) {
                    val n = minOf(left, b.size)
                    val now = System.nanoTime()
                    mine = maxOf(mine, now - 20_000_000) + n * 1_000_000_000L / each
                    val shared = synchronized(this) { free = maxOf(free, now - 20_000_000) + n * 1_000_000_000L / line; free }
                    val wait = maxOf(mine, shared) - now
                    if (wait > 1_000_000) Thread.sleep(wait / 1_000_000)
                    o.write(b, 0, n); left -= n
                }
                o.flush(); synchronized(this) { open-- }
            }
        }
        override fun close() = s.close()
    }

    @Test fun compare() {
        val dir = File(System.getProperty("java.io.tmpdir"))
        val size = 16 shl 20
        val playing = PlayerState(videoId = "x", playing = true, positionMs = 60_000, durationMs = 600_000, bufferedMs = 100_000)
        val out = StringBuilder()
        val rows = listOf(
            "line 5 MB/s, each connection as fast as the line" to Line(5_000_000, 50_000_000, 40, false, size),
            "the same, every request sent on to another server first" to Line(5_000_000, 50_000_000, 40, true, size),
            "line 5 MB/s, each connection held to 1.5 Mbit/s" to Line(5_000_000, 190_000, 40, false, size),
            "line 5 MB/s, each connection held to 4 Mbit/s" to Line(5_000_000, 500_000, 40, true, size),
            "line 1 MB/s" to Line(1_000_000, 50_000_000, 40, false, size),
        )
        // (all at once: they do not share a line; the pieces' own limits are shared by the app, so old and new and each row go one after the other)
        for ((what, l) in rows) l.use {
            for (video in listOf(false, true)) {
                fun run(name: String, n: Int, block: suspend (FileOutputStream, Long) -> Long): String {
                    val f = File(dir, "temp-speed"); l.most = 0
                    val t = System.nanoTime()
                    val got = FileOutputStream(f).use { o -> runBlocking { block(o, n.toLong()) } }
                    val s = (System.nanoTime() - t) / 1e9
                    f.delete(); check(got == n.toLong()) { "$name $got" }
                    return "$name %.2f MB/s (%d connections)".format(n / 1e6 / s, l.most)
                }
                // (a slow one gets less to carry: about ten seconds each)
                val old = if (video) minOf(size.toLong(), l.each * 6, l.line * 6).toInt() else minOf(size.toLong(), l.each * 40, l.line * 10).toInt()
                RangeFetch.forget()
                out.append("SPEED $what${if (video) ", a video playing with 40 s loaded ahead" else ""}: ")
                    .append(run("1.20.1", old) { o, n -> OldRangeFetch.append(l.url, 0, l.size.toLong().coerceAtMost(n).let { l.sizeAs(it) }, o, { video && (playing.playing || playing.buffering) }) {} }).append(", ")
                RangeFetch.forget()
                val now = minOf(size.toLong(), l.each * 60, l.line * 10).toInt()
                out.append(run("now", now) { o, n -> RangeFetch.append(l.url, 0, l.sizeAs(n), o, { video && Offline.needsLine(playing, saved = false) }) {} }).append('\n')
            }
        }
        println(out); File("build/temp-speed.txt").writeText(out.toString())
    }
    private fun Line.sizeAs(n: Long): Long { asSize = n; return n }
}
