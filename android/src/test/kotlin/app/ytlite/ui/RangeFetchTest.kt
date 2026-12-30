package app.ytlite.ui

import app.ytlite.engine.Format
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** M35: a file asked for in several pieces at once comes out the same, carries on after a cut, and uses one connection while a video plays. */
class RangeFetchTest {
    private lateinit var dir: File
    private lateinit var server: MockWebServer
    private val content = ByteArray(20_500) { (it * 31 + it / 256).toByte() }
    private val starts = Collections.synchronizedList(ArrayList<Int>())
    /** connections opened: a request that is the first of its connection */
    private val connections = AtomicInteger()
    private val now = AtomicInteger()
    private val most = AtomicInteger()
    private var wait = 60L
    private var piece = 0

    /** what one request does in place of the usual 206; null = the usual */
    private var odd: (start: Int, end: Int) -> MockResponse? = { _, _ -> null }

    @Before fun start() {
        dir = Files.createTempDirectory("ytlite-range").toFile()
        piece = RangeFetch.piece
        RangeFetch.piece = 1000
        RangeFetch.forget()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val (a, b) = Regex("bytes=(\\d+)-(\\d+)").find(request.getHeader("Range")!!)!!.destructured
                val start = a.toInt()
                val end = minOf(b.toInt(), content.size - 1)
                starts += start
                if (request.sequenceNumber == 0) connections.incrementAndGet()
                most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
                Thread.sleep(wait)
                now.decrementAndGet()
                return odd(start, end) ?: part(start, end)
            }
        }
        server.start()
    }

    @After fun stop() {
        server.shutdown()
        RangeFetch.piece = piece
        dir.deleteRecursively()
    }

    private fun part(start: Int, end: Int) = MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $start-$end/${content.size}")
        .setBody(Buffer().write(content, start, end - start + 1))

    private fun format(path: String = "/v") = Format(137, server.url(path).toString(), "video/mp4", "avc1.640028", 1920, 1080, contentLength = content.size.toLong(), indexRange = 1L..2L)

    private fun fetch(name: String, busy: () -> Boolean = { false }): File = runBlocking {
        val out = File(dir, name)
        assertEquals(content.size.toLong(), Offline.fetch(format(), out, busy = busy) {})
        out
    }

    @Test fun the_pieces_come_at_once_and_make_the_file() {
        val out = fetch("a.mp4")
        assertArrayEquals(content, out.readBytes())
        assertTrue("several at once: ${most.get()}", most.get() >= 3)
        assertTrue("never more than the shared few: ${most.get()}", most.get() <= RangeFetch.FEW)
        assertEquals("one request a piece", 21, starts.size)
        assertTrue("the connections are used again, not opened for every piece: ${connections.get()}", connections.get() <= RangeFetch.MAX + 1)
        assertEquals("", File(dir, "a.mp4.137.${content.size}..part").let { if (it.exists()) "left" else "" })
    }

    @Test fun two_downloads_share_the_four_connections() = runBlocking {
        val a = launch(Dispatchers.IO) { Offline.fetch(format("/a"), File(dir, "a.mp4")) {} }
        val b = launch(Dispatchers.IO) { Offline.fetch(format("/b"), File(dir, "b.mp4")) {} }
        a.join(); b.join()
        assertArrayEquals(content, File(dir, "a.mp4").readBytes())
        assertArrayEquals(content, File(dir, "b.mp4").readBytes())
        assertTrue("${most.get()}", most.get() <= RangeFetch.FEW)
    }

    @Test fun a_part_left_behind_is_carried_on_from() {
        Offline.partFile(format(), File(dir, "a.mp4")).writeBytes(content.copyOf(5_000))
        assertArrayEquals(content, fetch("a.mp4").readBytes())
        assertTrue("nothing already there is asked for again: ${starts.min()}", starts.min() == 5_000)
    }

    @Test fun while_a_video_streams_there_is_one_connection() {
        wait = 5
        assertArrayEquals(content, fetch("a.mp4", busy = { true }).readBytes())
        assertEquals(1, most.get())
    }

    // ---- M36: the player's need, not its mere playing, holds a download back
    @Test fun the_player_needs_the_line_only_while_it_has_little_ahead() {
        val s = PlayerState(videoId = "x", playing = true, positionMs = 60_000, durationMs = 600_000, bufferedMs = 100_000)
        assertFalse("40 s ahead", Offline.needsLine(s, saved = false))
        assertFalse("25 s ahead", Offline.needsLine(s.copy(bufferedMs = 85_000), saved = false))
        assertTrue("5 s ahead", Offline.needsLine(s.copy(bufferedMs = 65_000), saved = false))
        assertTrue("filling up", Offline.needsLine(s.copy(playing = false, buffering = true, bufferedMs = 90_000), saved = false))
        assertFalse("a saved video uses no line", Offline.needsLine(s.copy(bufferedMs = 60_000, buffering = true), saved = true))
        assertFalse("paused", Offline.needsLine(s.copy(playing = false, bufferedMs = 60_000), saved = false))
        assertFalse("all of it is there", Offline.needsLine(s.copy(positionMs = 595_000, bufferedMs = 599_500), saved = false))
        assertTrue("a live stream says no length", Offline.needsLine(s.copy(durationMs = 0, bufferedMs = 64_000), saved = false))
        assertTrue("before the player itself loads again, which is at 15 s", Offline.needsLine(s.copy(bufferedMs = 78_000), saved = false))
    }

    @Test fun a_download_goes_from_one_connection_to_several_when_the_player_has_enough() {
        wait = 60
        var asked = 0
        assertArrayEquals(content, fetch("a.mp4", busy = { asked++ == 0 }).readBytes())
        assertTrue("several after half a second: ${most.get()}", most.get() >= 3)
    }

    @Test fun the_pieces_that_wait_for_a_connection_step_aside_too() {
        // the player asks for the line at once, which is seen half a second later: four are at work then, eight wait for their turn
        wait = 300
        val t0 = System.nanoTime()
        val at = AtomicInteger(); val worst = AtomicInteger()
        server.dispatcher.let { usual -> server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (System.nanoTime() - t0 < 1_200_000_000) return usual.dispatch(request)
                worst.accumulateAndGet(at.incrementAndGet(), ::maxOf)
                try { return usual.dispatch(request) } finally { at.decrementAndGet() }
            }
        } }
        assertArrayEquals(content, fetch("a.mp4", busy = { starts.isNotEmpty() }).readBytes())
        assertEquals("one after the other", 1, worst.get())
    }

    // ---- M36: more connections only where they bring more
    private fun pace(speed: (Int) -> Long): Pair<Int, Int> {
        val p = RangeFetch.Pace(window = 1000)
        var bytes = 0L; var most = 0
        for (i in 0..120) { p.seen(i * 500L, bytes, full = true); most = maxOf(most, p.limit.value); bytes += speed(p.limit.value) / 2 }
        return p.limit.value to most
    }
    @Test fun the_number_of_connections_follows_what_they_bring() {
        assertEquals("the line is full with four: six are tried once and given up", 4 to 6, pace { 5_000_000 })
        assertEquals("each one is held back by itself: all eight", 8 to 8, pace { it * 180_000L })
        assertEquals("full with six", 6 to 8, pace { minOf(it, 6) * 180_000L })
        // while the connections are not all at work nothing is concluded
        val p = RangeFetch.Pace(window = 1000)
        for (i in 0..120) p.seen(i * 500L, i * 1000L, full = i % 2 == 0)
        assertEquals(RangeFetch.FEW, p.limit.value)
        for (i in 121..140) p.seen(i * 500L, i * 1000L, full = true)
        assertEquals("tried and found no better", 4, p.limit.value)
        p.reset(); assertEquals(RangeFetch.FEW, p.limit.value)
        // the next download looks again; a server that turned one away at more than four is not asked by more any more
        for (i in 0..20) p.seen(i * 500L, i * 1000L * p.limit.value, full = true)
        assertTrue("${p.limit.value}", p.limit.value > RangeFetch.FEW)
        // short downloads that bring nothing more over more connections: the number does not creep up from one to the next
        val q = RangeFetch.Pace(window = 1000); var worst = 0; var t = 0L
        for (n in 1..20) { q.next(); repeat(5) { q.seen(t, t * 1000, full = true); t += 500; worst = maxOf(worst, q.limit.value) }; t += 3_000 }
        assertEquals("two more are tried, never four", 6, worst)
        p.refused(); p.next()
        for (i in 21..60) p.seen(i * 500L, i * 1000L * p.limit.value, full = true)
        assertEquals(RangeFetch.FEW, p.limit.value)
    }

    // ---- M36: YouTube often sends a request on to another server; not once for every piece
    @Test fun the_address_the_server_sends_on_to_is_asked_directly_from_then_on() {
        val first = AtomicInteger()
        wait = 5
        server.dispatcher.let { usual -> server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path == "/v") { first.incrementAndGet(); MockResponse().setResponseCode(302).setHeader("Location", server.url("/other")) } else usual.dispatch(request)
        } }
        assertArrayEquals(content, fetch("a.mp4").readBytes())
        assertTrue("${first.get()} of 21 pieces went by way of the first", first.get() in 1..RangeFetch.FEW)
    }

    @Test fun a_server_sent_on_to_that_stops_answering_is_left_for_the_first_one() = leaves(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
    @Test fun a_server_sent_on_to_that_refuses_is_left_for_the_first_one() = leaves(MockResponse().setResponseCode(403))

    private fun leaves(how: MockResponse) {
        wait = 5
        val gone = AtomicInteger()
        server.dispatcher.let { usual -> server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/v" -> MockResponse().setResponseCode(302).setHeader("Location", server.url(if (gone.get() == 0) "/other" else "/third"))
                request.path == "/other" && starts.size >= 8 -> { gone.set(1); how }
                else -> usual.dispatch(request)
            }
        } }
        assertArrayEquals(content, fetch("a.mp4").readBytes())
        assertEquals(1, gone.get())
        assertEquals("still in pieces: each one once", 21, starts.size)
    }

    // ---- M36: what the Downloads page and the account report say
    @Test fun the_speed_is_that_of_the_last_seconds() {
        val m = Meter()
        assertEquals(null, m.at(0, 0)); assertEquals(null, m.at(500, 1_000_000))
        assertEquals(2_000_000L, m.at(1000, 2_000_000))
        for (t in 1..10) m.at(1000L + t * 500, 2_000_000)
        assertEquals("it stands still now", 0L, m.at(6500, 2_000_000))
        // a piece is asked for again: never a speed below nothing
        assertTrue((m.at(7500, 1_000_000) ?: 0) >= 0)
        assertEquals("3.2 MB/s", speedText(3_210_000)); assertEquals("85 KB/s", speedText(85_300))
    }

    @Test fun the_account_report_says_where_the_time_went() {
        DownloadLog.clear()
        assertEquals("", DownloadLog.report())
        var t = 0L
        val e = DownloadLog.Entry { t }
        t = 1_500; e.links("TV", "720p h264"); e.begin(0); t = 11_500; e.end(30_000_000); e.connections = 6; e.held = 2_000; e.renewed(); e.joinedIn(900)
        DownloadLog.add(e)
        assertEquals("Last downloads:\n  720p h264 from TV: links 1.5 s, 30 MB in 10.0 s (3.0 MB/s, up to 6 connections, one for 2.0 s while the video on the screen loaded, 1 fresh links), joined in 0.9 s\n", DownloadLog.report())
        repeat(20) { DownloadLog.note("n$it") }
        assertTrue("the newest few", "n19" in DownloadLog.report() && "720p" !in DownloadLog.report())
        DownloadLog.clear()
    }

    @Test fun a_connection_that_drops_is_tried_again() {
        val dropped = AtomicInteger()
        odd = { a, b -> if (a == 3000 && dropped.getAndIncrement() == 0) part(a, b).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) else null }
        assertArrayEquals(content, fetch("a.mp4").readBytes())
        assertEquals(2, starts.count { it == 3000 })
    }

    @Test fun a_piece_the_server_refuses_is_left_to_the_one_connection_loop() {
        // only the small pieces of the parallel path are refused: the loop after asks for the rest at once
        odd = { a, b -> if (a == 7000 && b - a < 1000) MockResponse().setResponseCode(503) else null }
        assertArrayEquals(content, fetch("a.mp4").readBytes())
    }

    // ---- M38 F1
    @Test fun a_cancel_also_ends_a_request_of_the_one_connection_loop_that_gets_no_answer() = runBlocking {
        wait = 0
        val silent = AtomicInteger()
        // the pieces are refused, so the loop asks for the rest at once: that request gets no answer
        odd = { a, b ->
            if (b - a < 1000) MockResponse().setResponseCode(503)
            else { silent.incrementAndGet(); MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
        }
        val job = async(Dispatchers.IO) { Offline.fetch(format(), File(dir, "a.mp4")) {} }
        var waited = 0
        while (silent.get() == 0 && waited++ < 500) delay(10)
        assertEquals("the loop has asked", 1, silent.get())
        delay(200)
        val t0 = System.nanoTime()
        job.cancel()
        val e = runCatching { job.await() }.exceptionOrNull()
        job.join()              // (await ends at the cancel, the request only when it is closed)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("was $e", e is CancellationException)
        assertTrue("$ms ms", ms < 3_000)
    }

    @Test fun a_server_that_ignores_ranges_still_gives_the_file() {
        odd = { _, _ -> MockResponse().setResponseCode(200).setBody(Buffer().write(content)) }
        assertArrayEquals(content, fetch("a.mp4").readBytes())
    }

    @Test fun a_refused_link_is_replaced_and_the_fresh_one_is_asked_in_pieces_again() = runBlocking {
        // the old link is refused to everything (as an expired one is), the fresh one serves
        val old = format("/old")
        var renewals = 0
        odd = { _, _ -> MockResponse().setResponseCode(403) }
        val out = File(dir, "a.mp4")
        val n = Offline.fetch(old, out, renew = { renewals++; odd = { _, _ -> null }; most.set(0); server.url("/new").toString() }) {}
        assertEquals(content.size.toLong(), n)
        assertArrayEquals(content, out.readBytes())
        assertEquals(1, renewals)
        assertTrue("several at once on the fresh link: ${most.get()}", most.get() >= 3)
    }

    @Test fun a_file_made_anew_meanwhile_is_not_put_behind_the_beginning_of_the_old_one() = runBlocking {
        // three pieces are there when the link is refused; the fresh one gives the same format, of another length
        for (other in listOf(content.size + 700, content.size - 700)) {
            val out = File(dir, "a$other.mp4")
            Offline.partFile(format(), out).writeBytes(content.copyOf(3000))
            odd = { _, _ -> MockResponse().setResponseCode(403) }
            val e = runCatching {
                Offline.fetch(format("/old"), out, renew = {
                    odd = { a, b -> MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $a-$b/$other").setBody(Buffer().write(ByteArray(b - a + 1))) }
                    server.url("/new").toString()
                }) {}
            }.exceptionOrNull()
            assertTrue("$e", e is IllegalStateException)
            assertFalse(out.exists())
        }
    }

    @Test fun a_cancel_leaves_a_whole_beginning_that_carries_on() = runBlocking {
        wait = 0
        // the fourth piece and those after it are slow, so the cancel falls in the middle
        odd = { a, b -> if (a >= 3000) part(a, b).setBodyDelay(2, java.util.concurrent.TimeUnit.SECONDS) else null }
        val out = File(dir, "a.mp4")
        val job = launch(Dispatchers.IO) { Offline.fetch(format(), out) {} }
        val kept = Offline.partFile(format(), out)
        var waited = 0
        while (kept.length() < 3000 && waited++ < 500) delay(10)
        job.cancelAndJoin()
        val left = kept.readBytes()
        assertTrue("${left.size}", left.size in 1 until content.size)
        assertArrayEquals(content.copyOf(left.size), left)
        odd = { _, _ -> null }
        starts.clear()
        assertEquals(content.size.toLong(), Offline.fetch(format(), out) {})
        assertArrayEquals(content, out.readBytes())
        assertEquals(left.size, starts.min())
    }
}
