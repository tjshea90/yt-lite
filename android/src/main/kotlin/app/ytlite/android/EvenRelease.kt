package app.ytlite.android

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter

/**
 * Pictures that reach the window at the same moment of every screen refresh, for a 60 fps video on the TextureView.
 *
 * Why: Media3 hands a decoded picture to the video surface up to 50 ms before it is due and leaves it to the display hardware to show it at the right
 * refresh (SurfaceFlinger honours the release time of a SurfaceView's picture). A TextureView's picture is a SurfaceTexture, which ignores that time: the
 * window shows the newest picture it has at each refresh. The player's loop runs every 10 ms, so the pictures arrive at moments that wander against the
 * 60 Hz refresh and some refreshes get none and the next two: uneven, even when the window keeps up. This holds each picture back until one refresh
 * before Media3's own target time (the target already sits 80 % of a refresh ahead of a refresh) and hands it over then, on a thread of its own, so
 * every picture arrives the same distance ahead of the refresh it belongs to.
 *
 * Safety: the held pictures are cancelled (under the lock the release takes) whenever the codec is flushed, a seek happens, or the codec is released;
 * a release that still finds the codec changed is swallowed; five of those in ten seconds turn the whole thing off for the rest of the process.
 * Never used while the picture is a SurfaceView, for videos at 30 frames a second or less, or when switched off in Settings.
 */
@UnstableApi
internal class EvenRelease(private val vsyncNs: () -> Long) {
    companion object {
        /** under this much to wait there is nothing to even out: the picture goes as the stock renderer would send it */
        const val MIN_HOLD_NS = 2_000_000L
        /** pictures held back at once, at most: the decoder needs free buffers to go on decoding (a SurfaceView's frames wait in the screen compositor, about 4 of them, without trouble) */
        const val MAX_HELD = 4
        private const val STRIKES_MAX = 5
        private const val STRIKE_WINDOW_MS = 10_000L

        /**
         * How long to hold a picture whose release time (Media3's, on [System.nanoTime]'s clock) is [targetNs] when it is [nowNs] and a refresh lasts [vsyncNs]:
         * until one refresh before the target. Null: not worth holding, release as the stock renderer does. Pure, so it is tested without a tablet.
         */
        fun holdNs(targetNs: Long, nowNs: Long, vsyncNs: Long): Long? {
            if (vsyncNs <= 0L) return null
            val wait = targetNs - vsyncNs - nowNs
            return if (wait >= MIN_HOLD_NS) wait else null
        }

        /** a moment [holdNs] from now on [SystemClock.uptimeMillis]'s clock, rounded to the nearest millisecond */
        fun uptimeAt(uptimeNowMs: Long, holdNs: Long): Long = uptimeNowMs + (holdNs + 500_000L) / 1_000_000L
    }

    private val lock = Any()
    private var generation = 0
    @Volatile var broken = false
        private set
    private var strikes = 0
    private var strikeSince = 0L
    private var pending = 0
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    /** how many pictures were handed over late, on time (held) since the process began; for the report */
    @Volatile var heldTotal = 0L
        private set
    @Volatile var sentAsStock = 0L
        private set

    private fun looper(): Handler? {
        handler?.let { return it }
        return synchronized(lock) {
            handler ?: runCatching {
                val t = HandlerThread("even-release", Process.THREAD_PRIORITY_DISPLAY)
                t.start()
                thread = t
                Handler(t.looper).also { handler = it }
            }.getOrNull()
        }
    }

    /** the picture [index] of [codec], due at [targetNs]: held back, or sent now exactly as the stock renderer would (see [holdNs]) */
    fun release(codec: MediaCodecAdapter, index: Int, targetNs: Long) {
        val hold = if (broken) null else holdNs(targetNs, System.nanoTime(), vsyncNs())
        val h = if (hold == null) null else looper()
        val mine: Int
        val room: Boolean
        synchronized(lock) { mine = generation; room = pending < MAX_HELD; if (room && h != null && hold != null) pending++ }
        if (hold == null || h == null || !room) { sentAsStock++; codec.releaseOutputBuffer(index, targetNs); return }
        heldTotal++
        h.postAtTime({ fire(codec, index, mine) }, uptimeAt(SystemClock.uptimeMillis(), hold))
    }

    private fun fire(codec: MediaCodecAdapter, index: Int, mine: Int) {
        synchronized(lock) {
            if (mine != generation) return
            if (pending > 0) pending--
            try {
                codec.releaseOutputBuffer(index, true)
            } catch (e: RuntimeException) {
                // the codec was flushed, stopped or released between the cancel and this call (a stale index); a run of them means it is not working here
                val now = SystemClock.elapsedRealtime()
                if (now - strikeSince > STRIKE_WINDOW_MS) { strikeSince = now; strikes = 0 }
                if (++strikes >= STRIKES_MAX) { broken = true; Slow.note("even picture timing switched off (${e.javaClass.simpleName})", Slow.LIMIT_MS) }
            }
        }
    }

    /** the codec was flushed (a seek, a new surface that needs one) or released: nothing held may be sent after this returns */
    fun cancel() {
        synchronized(lock) {
            generation++
            pending = 0
            handler?.removeCallbacksAndMessages(null)
        }
    }

    /** for the report: how many pictures were held back / sent as the stock renderer does */
    fun summary(): String = "held $heldTotal, sent as stock $sentAsStock" + if (broken) ", switched off after errors" else ""
}

/** the codec, except that a timed release goes through [EvenRelease] (everything else is the codec's own) */
@UnstableApi
internal class EvenAdapter(private val d: MediaCodecAdapter, private val even: EvenRelease) : MediaCodecAdapter by d {
    val inner: MediaCodecAdapter get() = d
    override fun releaseOutputBuffer(index: Int, renderTimeStampNs: Long) = even.release(d, index, renderTimeStampNs)
    override fun registerOnBufferAvailableListener(listener: MediaCodecAdapter.OnBufferAvailableListener): Boolean = d.registerOnBufferAvailableListener(listener)
}
