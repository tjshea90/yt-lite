package app.ytlite.ui

import app.ytlite.engine.Net
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Several pieces of one file asked for at once, each on its own connection (one connection to YouTube is usually slower than
 * the line). A file is still only written at its end: a piece is appended when the ones before it are in, so a download cut
 * short leaves a whole beginning, which [Offline.fetch] carries on from on one connection.
 */
internal object RangeFetch {
    /** the length of a piece: small enough that YouTube sends it at full speed, and a few fit in memory (tests make it smaller) */
    var piece = 2 shl 20

    /** connections in all, shared by every download: what four downloads at once made before, so never more than then */
    const val MAX = 4
    private val slots = Semaphore(MAX)

    /** pieces in memory in all (12 MB): two more than the connections, so a slow one does not stop the others at once */
    private const val HELD = 6
    private val room = Semaphore(HELD)

    /** one connection for each request (HTTP/2 would put them all down one), in a pool of its own that lets go after half a minute */
    private val client: OkHttpClient by lazy {
        Net.client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).connectionPool(ConnectionPool(MAX, 30, TimeUnit.SECONDS)).build()
    }

    /** buffers for the pieces, at most [HELD] of them; emptied when no download is left */
    private val pool = ArrayList<ByteArray>()
    private var downloads = 0

    private fun buffer(size: Int): ByteArray = synchronized(pool) { pool.removeLastOrNull()?.takeIf { it.size == size } } ?: ByteArray(size)
    private fun giveBack(b: ByteArray) = synchronized(pool) { if (pool.size < HELD) pool += b }

    /** the server answered something this path does not handle (a refused or stale link, no ranges): the caller's loop does */
    private class Refused : Exception()

    /**
     * Appends bytes [from] until [len] of [url] to [sink], which stands at [from]. While [busy] (the app is streaming a video)
     * only one connection asks, as before. Returns how far the file got: [len], or less when anything was off (a refused or odd
     * answer, the network or the disk failing); the caller carries on from there, and reports what is wrong. Only a cancel is thrown.
     */
    suspend fun append(url: String, from: Long, len: Long, sink: FileOutputStream, busy: () -> Boolean, progress: (Long) -> Unit): Long {
        val size = piece
        val count = ((len - from + size - 1) / size).toInt()
        var done = from
        val next = AtomicInteger(0)
        val turn = MutableStateFlow(0)                 // the piece whose turn it is to be written
        val received = AtomicLong(0)
        synchronized(pool) { downloads++ }
        try {
            coroutineScope {
                repeat(minOf(HELD, count)) { worker ->
                    launch(Dispatchers.IO) {
                        while (next.get() < count) {
                            if (worker > 0 && busy()) { delay(500); continue }
                            // room, then a connection, then the piece: the lowest piece not yet written is always able to arrive
                            room.withPermit {
                                slots.acquire()
                                var connected = true
                                var buf: ByteArray? = null
                                try {
                                    val i = next.getAndIncrement()
                                    if (i < count) {
                                        val start = from + i.toLong() * size
                                        val end = minOf(len, start + size)
                                        val b = buffer(size).also { buf = it }
                                        val n = read(url, start, end, len, b) { got -> progress(from + received.addAndGet(got.toLong())) }
                                        slots.release(); connected = false      // (not held while the pieces before are awaited)
                                        turn.first { it == i }
                                        sink.write(b, 0, n)
                                        done = end
                                        turn.value = i + 1
                                    }
                                } finally {
                                    if (connected) slots.release()
                                    buf?.let(::giveBack)
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()    // (a cancel that shows as a closed connection)
            println("DEBUG-RF " + e + " " + e.stackTraceToString().lineSequence().take(8).joinToString(" | "))
        } finally {
            synchronized(pool) { if (--downloads == 0) pool.clear() }
        }
        return done
    }

    /** bytes [start] until [end] into [buf]; a connection that fails is tried twice more */
    private suspend fun CoroutineScope.read(url: String, start: Long, end: Long, len: Long, buf: ByteArray, onBytes: (Int) -> Unit): Int {
        val want = (end - start).toInt()
        var attempt = 0
        while (true) {
            var got = 0
            val call = client.newCall(Request.Builder().url(url).header("Range", "bytes=$start-${end - 1}").build())
            // a cancelled download, or another piece that failed, closes the connection: a blocked read ends at once
            val guard = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
            try {
                call.execute().use { r ->
                    val range = r.header("Content-Range")?.let { Regex("bytes (\\d+)-\\d+/(\\d+)").find(it) }?.groupValues
                    if (r.code != 206 || range == null || range[1].toLongOrNull() != start || range[2].toLongOrNull() != len) { println("DEBUG-RF code=" + r.code + " cr=" + r.header("Content-Range") + " start=" + start + " len=" + len + " proto=" + r.protocol + " host=" + r.request.url.host); throw Refused() }
                    val input = r.body?.byteStream() ?: throw IOException("empty")
                    while (got < want) {
                        val n = input.read(buf, got, minOf(64 * 1024, want - got))
                        if (n < 0) throw IOException("short")
                        got += n
                        onBytes(n)
                        ensureActive()
                    }
                }
                return got
            } catch (e: IOException) {
                ensureActive()
                onBytes(-got)                           // these will come again
                if (attempt++ >= 2) throw e
                delay(500L * attempt)
            } finally { guard.cancel() }
        }
    }
}
