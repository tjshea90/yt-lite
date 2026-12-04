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
 *
 * The own renderer ([GlPicture]) uses it in a second way, the LEAD: its thread needs about 14 ms of every 16.7 ms to take a picture from the decoder, draw it
 * and hand it to the screen, and a SurfaceTexture's queue replaces a picture that nobody has taken yet, so a picture that arrives 40 to 50 ms early only
 * crowds the display's three buffers and the thread's queue. With a lead the picture is held until that long before its time (GlPace.LEAD_MS) and released
 * WITH its time (releaseOutputBuffer(index, time)), so the renderer still stamps it for the right refresh.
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

        /**
         * How long to hold a picture whose release time is [targetNs] when it is [nowNs], so that it goes [leadNs] before that time. Null: not worth holding
         * (under [MIN_HOLD_NS] to wait, or no lead). Pure, so it is tested without a tablet.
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

    /**
     * the picture [index] of [codec], due at [targetNs]: held back, or sent now exactly as the stock renderer would (see [holdNs]). With a [leadNs] (the own
     * renderer) it is held until that long before [targetNs] and sent with the time; without, until one refresh before it and sent to be shown at once.
     */
    fun release(codec: MediaCodecAdapter, index: Int, targetNs: Long, leadNs: Long = 0L) {
        val now = System.nanoTime()
        val hold = if (broken) null else if (leadNs > 0L) holdForLeadNs(targetNs, now, leadNs) else holdNs(targetNs, now, vsyncNs())
        val h = if (hold == null) null else looper()
        val mine: Int
        val room: Boolean
        synchronized(lock) { mine = generation; room = pending < MAX_HELD; if (room && h != null && hold != null) pending++ }
        if (hold == null || h == null || !room) { sentAsStock++; codec.releaseOutputBuffer(index, targetNs); return }
        heldTotal++
        val stamp = if (leadNs > 0L) targetNs else 0L
        h.postAtTime({ fire(codec, index, mine, stamp) }, uptimeAt(SystemClock.uptimeMillis(), hold))
    }

    /** [stampNs] > 0: released with that time (the own renderer stamps the picture with it); 0: released to be shown at once (the TextureView ignores the time) */
    private fun fire(codec: MediaCodecAdapter, index: Int, mine: Int, stampNs: Long) {
        synchronized(lock) {
            if (mine != generation) return
            if (pending > 0) pending--
            try {
                if (stampNs > 0L) codec.releaseOutputBuffer(index, stampNs) else codec.releaseOutputBuffer(index, true)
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

/**
 * the codec, except that a timed release goes through [EvenRelease] (everything else is the codec's own); [mode] is asked for every picture: the lead of the
 * own renderer's paced release in ns, 0 = the TextureView's even timing, -1 = this picture goes as the stock renderer sends it (the mode changed since the
 * adapter was made)
 */
@UnstableApi
internal class EvenAdapter(private val d: MediaCodecAdapter, private val even: EvenRelease, private val mode: () -> Long = { 0L }) : MediaCodecAdapter by d {
    val inner: MediaCodecAdapter get() = d
    override fun releaseOutputBuffer(index: Int, renderTimeStampNs: Long) {
        val m = mode()
        if (m < 0L) d.releaseOutputBuffer(index, renderTimeStampNs) else even.release(d, index, renderTimeStampNs, m)
    }
    override fun registerOnBufferAvailableListener(listener: MediaCodecAdapter.OnBufferAvailableListener): Boolean = d.registerOnBufferAvailableListener(listener)
}
