package app.ytlite.ui

import app.ytlite.engine.Format
import kotlinx.coroutines.Dispatchers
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
        assertEquals(content.size.toLong(), Offline.fetch("abcdefghijk", format(), out, busy = busy) {})
        out
    }

    @Test fun the_pieces_come_at_once_and_make_the_file() {
        val out = fetch("a.mp4")
        assertArrayEquals(content, out.readBytes())
        assertTrue("several at once: ${most.get()}", most.get() >= 3)
        assertTrue("never more than the shared four: ${most.get()}", most.get() <= RangeFetch.MAX)
        assertEquals("one request a piece", 21, starts.size)
        assertTrue("the connections are used again, not opened for every piece: ${connections.get()}", connections.get() <= RangeFetch.MAX + 1)
        assertEquals("", File(dir, "a.mp4.137.${content.size}..part").let { if (it.exists()) "left" else "" })
    }

    @Test fun two_downloads_share_the_four_connections() = runBlocking {
        val a = launch(Dispatchers.IO) { Offline.fetch("abcdefghijk", format("/a"), File(dir, "a.mp4")) {} }
        val b = launch(Dispatchers.IO) { Offline.fetch("abcdefghijk", format("/b"), File(dir, "b.mp4")) {} }
        a.join(); b.join()
        assertArrayEquals(content, File(dir, "a.mp4").readBytes())
        assertArrayEquals(content, File(dir, "b.mp4").readBytes())
        assertTrue("${most.get()}", most.get() <= RangeFetch.MAX)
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
        val n = Offline.fetch("abcdefghijk", old, out, renew = { renewals++; odd = { _, _ -> null }; most.set(0); server.url("/new").toString() }) {}
        assertEquals(content.size.toLong(), n)
        assertArrayEquals(content, out.readBytes())
        assertEquals(1, renewals)
        assertTrue("several at once on the fresh link: ${most.get()}", most.get() >= 3)
    }

    @Test fun a_cancel_leaves_a_whole_beginning_that_carries_on() = runBlocking {
        wait = 0
        // the fourth piece and those after it are slow, so the cancel falls in the middle
        odd = { a, b -> if (a >= 3000) part(a, b).setBodyDelay(2, java.util.concurrent.TimeUnit.SECONDS) else null }
        val out = File(dir, "a.mp4")
        val job = launch(Dispatchers.IO) { Offline.fetch("abcdefghijk", format(), out) {} }
        val kept = Offline.partFile(format(), out)
        var waited = 0
        while (kept.length() < 3000 && waited++ < 500) delay(10)
        job.cancelAndJoin()
        val left = kept.readBytes()
        assertTrue("${left.size}", left.size in 1 until content.size)
        assertArrayEquals(content.copyOf(left.size), left)
        odd = { _, _ -> null }
        starts.clear()
        assertEquals(content.size.toLong(), Offline.fetch("abcdefghijk", format(), out) {})
        assertArrayEquals(content, out.readBytes())
        assertEquals(left.size, starts.min())
    }
}
