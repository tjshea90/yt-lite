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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Several pieces of one file asked for at once, each on its own connection (one connection to YouTube is usually slower than
 * the line). A file is still only written at its end: a piece is appended when the ones before it are in, so a download cut
 * short leaves a whole beginning, which [Offline.fetch] carries on from on one connection.
 */
internal object RangeFetch {
    /** the length of a piece: small enough that YouTube sends it at full speed, and a few fit in memory (tests make it smaller) */
    var piece = 1 shl 20

    /** connections in all, shared by every download: so many to begin with... */
    const val FEW = 4
    /** ...and so many at most, while more of them bring more (M36, see [Pace]): where the mobile network or YouTube holds back each connection by itself */
    const val MAX = 8

    private val pace = Pace()
    private val using = MutableStateFlow(0)
    private suspend fun connect() {
        while (true) {
            val n = using.value
            if (n < pace.limit.value) { if (using.compareAndSet(n, n + 1)) return }
            else combine(using, pace.limit) { u, l -> u < l }.first { it }
        }
    }
    private fun disconnect() = using.update { it - 1 }

    /** pieces in memory in all (12 MB): more than the connections, so a slow one does not stop the others at once */
    private const val HELD = 12
    private val room = Semaphore(HELD)

    /** one connection for each request (HTTP/2 would put them all down one), in a pool of its own that lets go after half a minute */
    private val client: OkHttpClient by lazy {
        Net.client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).connectionPool(ConnectionPool(MAX, 30, TimeUnit.SECONDS)).build()
    }

    /**
     * M36: how many connections are worth it. Beginning with [FEW], two more are tried for a few seconds at a time: when the bytes then come a
     * fifth faster or more they stay, else the number goes back and stays there for that download.
     */
    internal class Pace(private val window: Long = 3_000) {
        val limit = MutableStateFlow(FEW)
        private var settled = false
        private var rate = 0.0              // with the connections before the two that are being tried; 0 = not known yet
        private var trying = false
        private var since = -1L; private var bytes = 0L

        /** [total] bytes have come at [now] (ms); [full]: all the connections were at work since the last call */
        @Synchronized fun seen(now: Long, total: Long, full: Boolean) {
            if (settled) return
            if (!full || since < 0) { since = now; bytes = total; return }
            if (now - since < window) return
            val r = (total - bytes).toDouble() / (now - since)
            since = now; bytes = total
            if (trying && r < rate * 1.2) { limit.value -= 2; settled = true; return }
            rate = r
            if (limit.value >= MAX) { settled = true; return }
            limit.value += 2; trying = true
            since = -1                      // (the new ones have to get going first)
        }
        /** the server turned a piece away while more than [FEW] were at work: no more than those from now on */
        @Synchronized fun refused() { if (limit.value > FEW) { limit.value = FEW; settled = true; tooMany = true } }
        private var tooMany = false
        /** another download begins, maybe on another line by now: what was found not worth it is tried once more */
        @Synchronized fun next() {
            since = -1                      // (the time in between is no measure)
            if (settled && !tooMany && limit.value < MAX) { settled = false; rate = 0.0; trying = false }      // (two that are still being tried are judged now)
        }
        @Synchronized fun reset() { tooMany = false; limit.value = FEW; settled = true; next() }
    }
    /** bytes that came in, by all downloads */
    private val came = AtomicLong()
    /** for tests */
    internal fun forget() = pace.reset()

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
    suspend fun append(url: String, from: Long, len: Long, sink: FileOutputStream, busy: () -> Boolean, log: DownloadLog.Entry? = null, progress: (Long) -> Unit): Long {
        val size = piece
        val count = ((len - from + size - 1) / size).toInt()
        var done = from
        val next = AtomicInteger(0)
        val turn = MutableStateFlow(0)                 // the piece whose turn it is to be written
        val received = AtomicLong(0)
        val at = AtomicReference(url)                  // where the pieces are asked for: once the server has sent one on to another address, there
        synchronized(pool) { if (downloads++ == 0) pace.next() }
        try {
            coroutineScope {
                // the player's need and the pace, looked at twice a second by one for all
                val alone = AtomicBoolean(busy())
                val watch = launch {
                    while (true) {
                        delay(500)
                        val b = busy()
                        alone.set(b)
                        if (b) log?.let { it.held += 500 }
                        pace.seen(System.currentTimeMillis(), came.get(), full = !b && using.value >= pace.limit.value)
                    }
                }
                val workers = List(minOf(HELD, count)) { worker ->
                    launch(Dispatchers.IO) {
                        while (next.get() < count) {
                            if (worker > 0 && alone.get()) { delay(500); continue }
                            // room, then a connection, then the piece: the lowest piece not yet written is always able to arrive
                            room.withPermit {
                                connect()
                                var connected = true
                                log?.let { it.connections = maxOf(it.connections, using.value) }
                                var buf: ByteArray? = null
                                try {
                                    if (worker > 0 && alone.get()) return@withPermit      // (it waited for the connection: the player may need the line by now)
                                    val i = next.getAndIncrement()
                                    if (i < count) {
                                        val start = from + i.toLong() * size
                                        val end = minOf(len, start + size)
                                        val b = buffer(size).also { buf = it }
                                        val n = read(url, at, start, end, len, b) { got -> came.addAndGet(maxOf(0, got).toLong()); progress(from + received.addAndGet(got.toLong())) }
                                        disconnect(); connected = false      // (not held while the pieces before are awaited)
                                        turn.first { it == i }
                                        sink.write(b, 0, n)
                                        done = end
                                        turn.value = i + 1
                                    }
                                } finally {
                                    if (connected) disconnect()
                                    buf?.let(::giveBack)
                                }
                            }
                        }
                    }
                }
                workers.joinAll()
                watch.cancel()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is Refused) pace.refused()
            currentCoroutineContext().ensureActive()    // (a cancel that shows as a closed connection)
        } finally {
            synchronized(pool) { if (--downloads == 0) pool.clear() }
        }
        return done
    }

    /** bytes [start] until [end] into [buf], from the address [at] (the first one that answers for another sets it); a connection that fails is tried twice more, at [url] */
    private suspend fun CoroutineScope.read(url: String, at: AtomicReference<String>, start: Long, end: Long, len: Long, buf: ByteArray, onBytes: (Int) -> Unit): Int {
        val want = (end - start).toInt()
        var attempt = 0
        while (true) {
            var got = 0
            val there = if (attempt == 0) at.get() else url
            val call = client.newCall(Request.Builder().url(there).header("Range", "bytes=$start-${end - 1}").build())
            // a cancelled download, or another piece that failed, closes the connection: a blocked read ends at once
            val guard = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
            try {
                call.execute().use { r ->
                    val range = r.header("Content-Range")?.let { Regex("bytes (\\d+)-\\d+/(\\d+)").find(it) }?.groupValues
                    if (r.code != 206 || range == null || range[1].toLongOrNull() != start || range[2].toLongOrNull() != len) throw if (there != url) IOException("not there any more") else Refused()
                    // M36: sent on to another server: the next pieces go there at once, not by way of the first each time
                    if (attempt == 0) r.request.url.toString().let { if (it != url) at.set(it) }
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
                if (there != url) at.compareAndSet(there, url)      // (the next pieces ask the first server again, which may send them elsewhere)
                onBytes(-got)                           // these will come again
                if (attempt++ >= 2) throw e
                delay(500L * attempt)
            } finally { guard.cancel() }
        }
    }
}
