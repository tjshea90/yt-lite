package app.ytlite.android

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter

/**
 * The paced release of the own renderer ([GlPicture]) for a 60 fps video: each picture is held back until [LEAD_MS] before its time and released WITH its time.
 *
 * Why (the 1.11.0 report, the Android 10 source it was read against, and the 1.12.0 report that proved it): the renderer's thread needs about 14 ms of every
 * 16.7 ms to take a picture from the decoder, draw it and hand it to the screen, and a SurfaceTexture's queue REPLACES a picture that nobody has taken yet. Media3
 * hands a picture over 40 to 50 ms early, which only crowds the display's three buffers and the thread's queue (the renderer drew 51 to 52 of 59 pictures a
 * second). Held until 32 ms before its time, the picture meets a thread that is ready for it: 58 of 59 pictures a second, 0 dropped, 99 to 100 % of the released
 * ones drawn. The picture is released WITH its time (releaseOutputBuffer(index, time)), so the renderer still stamps it for the right refresh.
 *
 * Safety: the held pictures are cancelled (under the lock the release takes) whenever the codec is flushed, a seek happens, or the codec is released;
 * a release that still finds the codec changed is swallowed; five of those in ten seconds turn the whole thing off for the rest of the process.
 * Only used while the own renderer is the video's output and the video is [MIN_FPS] or faster. (Until 1.14.2 the class also had a second mode for the
 * TextureView, and the app a ladder with a processor hold and a half-rate rung above this; the reports showed they bought nothing and 1.15.0 removed them.)
 */
@UnstableApi
internal class EvenRelease {
    companion object {
        /** how long before its own time a picture is handed to the renderer (the display's three buffers hold about 1.2 pictures of that) */
        const val LEAD_MS = 32L
        const val LEAD_NS = LEAD_MS * 1_000_000L
        /** a video this fast (frames a second) or more is paced: 50, 59.94 and 60 qualify, 30 and 29.97 never do */
        const val MIN_FPS = 48f
        fun eligible(fps: Float): Boolean = fps >= MIN_FPS

        /** under this much to wait there is nothing to hold: the picture goes as the stock renderer would send it */
        const val MIN_HOLD_NS = 2_000_000L
        /** pictures held back at once, at most: the decoder needs free buffers to go on decoding (a SurfaceView's frames wait in the screen compositor, about 4 of them, without trouble) */
        const val MAX_HELD = 4
        private const val STRIKES_MAX = 5
        private const val STRIKE_WINDOW_MS = 10_000L

        /**
         * How long to hold a picture whose release time (Media3's, on [System.nanoTime]'s clock) is [targetNs] when it is [nowNs], so that it goes [leadNs] before that time.
         * Null: not worth holding (under [MIN_HOLD_NS] to wait, or no lead). Pure, so it is tested without a tablet.
         */
        fun holdForLeadNs(targetNs: Long, nowNs: Long, leadNs: Long): Long? {
            if (leadNs <= 0L) return null
            val wait = targetNs - leadNs - nowNs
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
    /** how many pictures were held back and handed over late, on time, since the process began; for the report */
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

    /** the picture [index] of [codec], due at [targetNs]: held back until [LEAD_MS] before it and sent with the time, or sent now exactly as the stock renderer would (see [holdForLeadNs]) */
    fun release(codec: MediaCodecAdapter, index: Int, targetNs: Long) {
        val now = System.nanoTime()
        val hold = if (broken) null else holdForLeadNs(targetNs, now, LEAD_NS)
        val h = if (hold == null) null else looper()
        val mine: Int
        val room: Boolean
        synchronized(lock) { mine = generation; room = pending < MAX_HELD; if (room && h != null && hold != null) pending++ }
        if (hold == null || h == null || !room) { sentAsStock++; codec.releaseOutputBuffer(index, targetNs); return }
        heldTotal++
        h.postAtTime({ fire(codec, index, mine, targetNs) }, uptimeAt(SystemClock.uptimeMillis(), hold))
    }

    private fun fire(codec: MediaCodecAdapter, index: Int, mine: Int, stampNs: Long) {
        synchronized(lock) {
            if (mine != generation) return
            if (pending > 0) pending--
            try {
                codec.releaseOutputBuffer(index, stampNs)
            } catch (e: RuntimeException) {
                // the codec was flushed, stopped or released between the cancel and this call (a stale index); a run of them means it is not working here
                val now = SystemClock.elapsedRealtime()
                if (now - strikeSince > STRIKE_WINDOW_MS) { strikeSince = now; strikes = 0 }
                if (++strikes >= STRIKES_MAX) { broken = true; Slow.note("paced release switched off (${e.javaClass.simpleName})", Slow.LIMIT_MS) }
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

/** the codec, except that a timed release goes through [EvenRelease] while [on] says so (asked for every picture: the own renderer may have gone since the adapter was made); everything else is the codec's own */
@UnstableApi
internal class EvenAdapter(private val d: MediaCodecAdapter, private val even: EvenRelease, private val on: () -> Boolean = { true }) : MediaCodecAdapter by d {
    val inner: MediaCodecAdapter get() = d
    override fun releaseOutputBuffer(index: Int, renderTimeStampNs: Long) {
        if (on()) even.release(d, index, renderTimeStampNs) else d.releaseOutputBuffer(index, renderTimeStampNs)
    }
    override fun registerOnBufferAvailableListener(listener: MediaCodecAdapter.OnBufferAvailableListener): Boolean = d.registerOnBufferAvailableListener(listener)
}
