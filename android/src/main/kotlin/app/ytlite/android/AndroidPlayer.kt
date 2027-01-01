package app.ytlite.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.net.Uri
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import app.ytlite.engine.Caption
import app.ytlite.engine.Dash
import app.ytlite.engine.Format
import app.ytlite.engine.Net
import app.ytlite.engine.Quality
import app.ytlite.engine.Stream
import app.ytlite.engine.YouTube
import app.ytlite.ui.ColourTags
import app.ytlite.ui.PlayOptions
import app.ytlite.ui.GrabSize
import app.ytlite.ui.PictureGrab
import app.ytlite.ui.PictureMetrics
import app.ytlite.ui.Plane
import app.ytlite.ui.Rgb
import app.ytlite.ui.PlayerState
import app.ytlite.ui.VideoPlayer
import app.ytlite.ui.Waits
import app.ytlite.ui.againOptions
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * ExoPlayer playing YouTube's adaptive streams through a DASH manifest built on the device
 * (see [Dash]), so quality follows the connection and can be pinned from the app.
 * One player for the whole app; [PlaybackService] puts it in a media session for the
 * notification, the lock screen and background play.
 */
@OptIn(UnstableApi::class)
class AndroidPlayer(private val ctx: Context) : VideoPlayer {
    companion object {
        /** Settings → Read further ahead, set before the player is first made */
        @Volatile var longBuffer = false
        /**
         * a TextureView below Android 14 instead of a SurfaceView, only while something asks for it: the picture test's reference pass (a TextureView is the one
         * view whose decoded frame can be read back at its own size). Not a Setting any more (1.15.0: the own renderer is the same picture without the window
         * redraw; with it off the video is the plain, lightest SurfaceView); the test sets it back to false when it is done
         */
        @Volatile var textureSurface = false
        /** Settings → Sharp video picture (on by default since 1.15.0): the video drawn by our own renderer ([GlPicture]) onto a SurfaceView; set before the player is first made */
        @Volatile var glPicture = true
        /** the last run stopped in the graphics driver while the own renderer started: off for THIS run whatever the setting says (Settings re-sends it at start); switching the setting off clears it */
        @Volatile var glOffThisRun = false
        /** so many bytes must have come before the measured line speed is believed */
        private const val LINE_BYTES = 512 * 1024L
    }

    override fun setReadAhead(long: Boolean) { longBuffer = long }
    override val canPickSurface get() = Build.VERSION.SDK_INT < 34
    override fun setTextureSurface(on: Boolean) { textureSurface = on }
    /** the own renderer's pictures of a 60 fps video are released to it [EvenRelease.LEAD_MS] before their time (see [EvenRelease]); the stock renderer is swapped for [PacedVideoRenderer] below */
    private val even = EvenRelease()
    // ---- the own renderer (GlPicture.kt): the picture is drawn by the graphics chip onto a SurfaceView, so the window is not redrawn for every picture ----
    override val canGlPicture get() = canPickSurface
    override fun setGlPicture(on: Boolean) {
        glPicture = on
        if (!on) glOffThisRun = false
        // switching it off and on again is the way to try again after a failure; the views alive keep what they have until they go
        if (!on) { glBroken = false; glReason = ""; if (glViews.isEmpty()) releaseGl() }
    }
    /** the renderer: null when it is not wanted, not started yet or given up on (main thread) */
    @Volatile private var gl: GlPicture? = null
    private var glBroken = false
    /** why the renderer was given up on in this run ("" = it was not); the video then plays on a plain SurfaceView */
    @Volatile private var glReason = ""
    /** a player view of the own-renderer kind and the SurfaceView of ours inside it; [surface] is that view's window while it has one */
    private class GlView(val player: PlayerView, val sv: SurfaceView) { var surface: Surface? = null }
    private val glViews = mutableListOf<GlView>()
    /** the renderer's decoder surface is ExoPlayer's video output now (read by the video renderer on the player's own thread) */
    @Volatile private var glOutput = false
    /** how many renderers were made since the app started (one is let go 1.5 s after the last view): the picture test prints it, so a colour that slips in a renderer that was made anew can be told from one that slips in the one that went on */
    @Volatile private var glMade = 0
    private val mainHandler = Handler(Looper.getMainLooper())
    private val glIdle = Runnable { if (glViews.isEmpty()) clearGlOutput() }

    private fun ensureGl(): GlPicture? {
        // asked first: a renderer that is still alive (a view went a moment ago, its idle timer has not run) must not make the next view an own-renderer one once the setting is off
        if (glBroken || glOffThisRun || !glPicture || !canGlPicture) return null
        gl?.let { return it }
        return GlPicture(ctx.filesDir) { r, why -> if (r === gl) glFailed(why) }.also { gl = it; glMade++; glBase = statCounters?.also { c -> c.ensureUpdated() }?.renderedOutputBufferCount ?: 0; it.start() }
    }

    /**
     * Nothing shows the video any more: ExoPlayer stops decoding into the renderer (a video with no surface is not decoded at all, as with the plain views) and the
     * renderer itself (a thread and a GL context) is let go; the next view makes it again, which takes some 30 to 100 ms
     */
    private fun clearGlOutput() {
        releaseGl()
    }

    private fun releaseGl() {
        val g = gl ?: return
        gl = null
        if (glOutput) { glOutput = false; g.decoderSurface?.let { runCatching { exo.clearVideoSurface(it) } } }
        g.release()
    }

    /** the renderer stopped working (told on the main thread): the video goes on a plain SurfaceView of ours from here on, and the next video page makes no own-renderer view */
    private fun glFailed(why: String) {
        val g = gl ?: return
        gl = null
        glBroken = true
        glReason = why
        if (glOutput) { glOutput = false; g.decoderSurface?.let { runCatching { exo.clearVideoSurface(it) } } }
        g.release()
        glViews.lastOrNull()?.let { v -> runCatching { exo.setVideoSurfaceView(v.sv) } }
        statSurface = "SurfaceView (the own renderer stopped: $why)"
    }

    /** the window of the renderer is the newest view that has one; [wait]: the old window must be gone when this returns (a surface that is being destroyed) */
    private fun glWindow(wait: Boolean) {
        val g = gl ?: return
        g.setWindow(glViews.lastOrNull { it.surface?.isValid == true }?.surface, wait)
    }

    private fun contentFrameOf(v: View): AspectRatioFrameLayout? {
        if (v is AspectRatioFrameLayout) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) contentFrameOf(v.getChildAt(i))?.let { return it }
        return null
    }

    /** a player view without a video surface: a SurfaceView of ours goes into its content frame (under the captions and the shutter, as the library's own would), and the renderer's decoder surface becomes the video output */
    private fun attachGl(g: GlPicture, pv: PlayerView): Boolean {
        val frame = contentFrameOf(pv) ?: return false
        val out = g.decoderSurface ?: return false
        val sv = SurfaceView(pv.context)
        sv.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        val gv = GlView(pv, sv)
        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) { gv.surface = holder.surface; glWindow(false) }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { gv.surface = holder.surface; glWindow(false); gl?.redraw() }
            override fun surfaceDestroyed(holder: SurfaceHolder) { gv.surface = null; Slow.time("video view: the renderer giving its window up") { glWindow(true) } }
        })
        frame.addView(sv, 0)
        glViews += gv
        mainHandler.removeCallbacks(glIdle)
        if (!glOutput) { exo.setVideoSurface(out); glOutput = true }
        return true
    }

    private fun detachGl(pv: PlayerView) {
        val gv = glViews.firstOrNull { it.player === pv } ?: return
        glViews -= gv
        gv.surface = null
        if (gl != null) Slow.time("video view: the renderer giving its window up") { glWindow(true) } else runCatching { exo.clearVideoSurfaceView(gv.sv) }
        // the decoder keeps its surface for a moment: a page that goes while a full-screen one comes (or the other way) must not restart the decoder
        if (glViews.isEmpty() && gl != null) { mainHandler.removeCallbacks(glIdle); mainHandler.postDelayed(glIdle, 1_500) }
    }

    /** the view that shows the video: the player view's own surface, or the SurfaceView of the own renderer */
    private fun videoSurfaceOf(pv: PlayerView?): View? = pv?.videoSurfaceView ?: glViews.firstOrNull { it.player === pv }?.sv
    // what the last video played on, for the diagnostics report (set on the main thread, read from any)
    @Volatile private var statDecoder = ""
    @Volatile private var statFormat = ""
    /** what the stream's own colour tags and the decoder's output format say about the colours of the video loaded last, in words ([ColourTags]); the picture test prints them */
    @Volatile private var statColourFile = ""
    @Volatile private var statColourDecoder = ""
    @Volatile private var statDropped = 0
    @Volatile private var statSurface = ""
    // for the performance test (PerfTest.kt): what the player and its decoder counted for the video loaded last. Written on the main thread
    // (the analytics listener's), read by it too; the decoder's own counters are read after ensureUpdated()
    private var statCounters: androidx.media3.exoplayer.DecoderCounters? = null
    private var statFirstPicture = 0L
    /** M39: the waits of the video loaded last (its start, after a jump, stops), and below what the connection gave it: for the account report, kept in memory only */
    private val waits = Waits()
    private var pieces = 0
    private var pieceBits = 0L
    private var pieceMs = 0L
    private var slowestPiece = 0L
    private var lastPieceHeight = 0
    private var stepsDown = 0
    private var stepsUp = 0
    private var statVideoId = ""
    /** what the decoder's counter of released pictures had already reached when the own renderer was made (a renderer made later in the same video counts from zero, the decoder's counter does not) */
    private var glBase = 0

    /** the colour matrix, range and transfer the decoder's output format names (MediaFormat's color-standard, color-range, color-transfer; API 24 and up), in words */
    private fun colourOfOutput(f: android.media.MediaFormat?): String {
        if (f == null) return ColourTags.decoder(null, null, null)
        fun key(k: String): Int? = if (f.containsKey(k)) runCatching { f.getInteger(k) }.getOrNull() else null
        return ColourTags.decoder(key(android.media.MediaFormat.KEY_COLOR_STANDARD), key(android.media.MediaFormat.KEY_COLOR_RANGE), key(android.media.MediaFormat.KEY_COLOR_TRANSFER))
    }

    /** what the video loaded last cost the player and its decoder; null before the first video */
    override fun playbackStats(): app.ytlite.ui.PlaybackStats? {
        val c = statCounters
        if (c == null && statFormat.isEmpty()) return null
        c?.ensureUpdated()
        val offsets = c?.videoFrameProcessingOffsetCount ?: 0
        val now = android.os.SystemClock.elapsedRealtime()
        val stops = waits.of(Waits.Kind.STOP, now)
        return app.ytlite.ui.PlaybackStats(
            videoId = statVideoId, decoder = statDecoder, format = statFormat, firstPictureAt = statFirstPicture,
            stalls = stops.times, stallMs = stops.ms,
            rendered = c?.renderedOutputBufferCount ?: 0, dropped = c?.droppedBufferCount ?: 0, skipped = c?.skippedOutputBufferCount ?: 0,
            maxDroppedInARow = c?.maxConsecutiveDroppedBufferCount ?: 0,
            // how long before its time a frame was ready: near 0 or below on average = the decoder is struggling
            earlyUsTotal = if (c != null && offsets > 0) c.totalVideoFrameProcessingOffsetUs else 0, earlyCount = offsets,
            surface = statSurface,
            how = statHow(),
            colour = ColourTags.both(statColourFile, statColourDecoder).let { c -> if (c.isNotEmpty() && glOutput) "$c; own renderer no. $glMade" else c },
            gl = if (glOutput) gl?.stats?.summary(android.os.SystemClock.elapsedRealtime(), exo.videoFormat?.frameRate ?: 0f, if (c == null) -1L else (c.renderedOutputBufferCount - glBase).toLong()) ?: "" else "",
        )
    }

    /** Settings → Sharp video picture in one phrase for the report; "" when it is off and nothing happened to it */
    private fun glLine(): String = when {
        GlPicture.crashNote.isNotEmpty() -> "switched off: ${GlPicture.crashNote}"
        glReason.isNotEmpty() -> "stopped on this run, the video went on a plain SurfaceView: $glReason"
        gl != null && glOutput -> "on, drawing now"
        glPicture -> "on (from the next video page; no own-renderer view is showing now)"
        else -> ""
    }

    /** the facts about the last video's decoding, one line each, for the report the account page makes (no personal data) */
    fun stats(): String = buildString {
        append("Video picture: ").append(statSurface.ifEmpty { "not shown yet" }).append('\n')
        glLine().let { if (it.isNotEmpty()) append("Sharp video picture (own renderer): ").append(it).append('\n') }
        if (statFormat.isNotEmpty()) {
            append("Last video: ").append(statFormat).append(", decoder ").append(statDecoder.ifEmpty { "?" })
                .append(", dropped frames ").append(statDropped).append('\n')
        }
        // M39: does it stop to load, and is it the connection? Sums and counts only: no address, no title
        waits.line(android.os.SystemClock.elapsedRealtime()).let { if (it.isNotEmpty()) append("Waits of the last video: ").append(it).append('\n') }
        if (pieces > 0) {
            append("Loading of the last video: ").append(pieces).append(" pieces of picture, on average ").append(if (pieceMs > 0) pieceBits / pieceMs else 0).append(" kbit/s, the slowest ").append(slowestPiece)
                .append(" kbit/s; quality gave way ").append(stepsDown).append(" times, came back ").append(stepsUp).append(" times, last piece ").append(lastPieceHeight).append("p")
            lineState?.let { append(" of ").append(it.pin).append("p") }
            if (lineBytes >= LINE_BYTES) append("; the line is measured at ").append(meter.bitrateEstimate / 1000).append(" kbit/s")
            append('\n')
        }
    }

    private val st = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = st
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // M29: the player's copy of the one client (same connections, same caption cleaning) gives up on a read that stalls after 10 s instead
    // of 30: a connection that stops sending mid-video is dropped and the piece asked again while the 30-60 s read-ahead still lasts.
    // A live stream keeps 30 s (a broadcast can pause for longer), and so does the app's own server on 127.0.0.1 (LiveDvr), which asks
    // YouTube for an older piece, up to three times, before it answers anything
    @Volatile private var liveNow = false
    private val coming = Coming()
    private val dataSource = DefaultDataSource.Factory(ctx, OkHttpDataSource.Factory(Net.client.newBuilder()
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .addInterceptor { chain ->
            if (liveNow || chain.request().url.host == "127.0.0.1") chain.withReadTimeout(30, java.util.concurrent.TimeUnit.SECONDS).proceed(chain.request())
            else chain.proceed(chain.request())
        }
        .build()).setTransferListener(coming))

    /**
     * The memory this app may use. The read-ahead lives there: ExoPlayer's usual ~130 MB of video is more than a
     * small TV (Chromecast with Google TV HD, Fire TV sticks: a 192-256 MB limit) has room for next to the app, and
     * it crashed after a few minutes of video (#99). So at most a third of it, and such a device counts as [weak].
     */
    private val heap = Runtime.getRuntime().maxMemory()
    private val weak: Boolean by lazy {
        heap <= 300L * 1024 * 1024 ||
            (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).isLowRamDevice
    }

    /** loudness matching, the equalizer and effects (SoundProcessor), between the decoder and the speaker */
    // one per audio sink: a processor belongs to one chain only
    private val sounds = java.util.concurrent.CopyOnWriteArrayList<SoundProcessor>()
    @Volatile private var soundFx = app.ytlite.ui.SoundFx()
    override val canSound get() = true
    override fun setSound(fx: app.ytlite.ui.SoundFx) { heard = fx; soundFx = boosted(fx); for (p in sounds) p.fx = soundFx }
    /** the sound settings as asked, before the Volume boost is added */
    @Volatile private var heard = app.ytlite.ui.SoundFx()
    /** the Volume boost button: decibels added to the sound's gain (SoundProcessor clips what goes over) */
    @Volatile private var boostDb = 0f
    private fun boosted(fx: app.ytlite.ui.SoundFx) = if (boostDb == 0f) fx else fx.copy(gainDb = fx.gainDb + boostDb)

    // the extra buttons on the video (PlayerExtras.kt): Screenshot (Android 10+, saved with MediaStore) and Volume boost
    override val canScreenshot get() = Build.VERSION.SDK_INT >= 29
    override val canBoost get() = true
    override fun setBoost(x: Float) {
        boostDb = if (x <= 1f) 0f else (20 * kotlin.math.log10(x.toDouble())).toFloat()
        setSound(heard)
    }

    /** the frame showing now, copied off the video surface at the video's own size (as many pixels as it shows) */
    override suspend fun screenshot(path: String): Boolean {
        val surface = videoSurfaceOf(view) ?: return false
        val vs = exo.videoSize
        val w = if (vs.width > 0) vs.width else surface.width
        val h = if (vs.height > 0) vs.height else surface.height
        if (w <= 0 || h <= 0) return false
        val bmp = runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return false
        val ok = runCatching {
            when (surface) {
                is SurfaceView -> surface.holder.surface.isValid && suspendCancellableCoroutine { c ->
                    PixelCopy.request(surface, bmp, { r -> c.resume(r == PixelCopy.SUCCESS) }, Handler(Looper.getMainLooper()))
                }
                is TextureView -> surface.getBitmap(bmp) != null
                else -> false
            }
        }.getOrDefault(false)
        // M32 F35: the copy has finished here (a cancelled PixelCopy may still write, so only a finished one frees it): a 1080p frame is 8 MB of native memory
        if (!ok) { bmp.recycle(); return false }
        return try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { java.io.File(path).apply { parentFile?.mkdirs() }.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }.getOrDefault(false)
            }
        } finally { bmp.recycle() }
    }

    override val canGrabPicture get() = true

    /** what [grabBitmap] found: a bitmap read, or the reason there is none; [from] and [view] say what was read, for the report */
    private class Grabbed(val bitmap: Bitmap? = null, val from: String = "", val view: String = "", val error: String? = null)

    /**
     * The picture test's still ([VideoPlayer.grabPicture]), read back from the piece of the screen that shows the video; the plane is the picture's brightness and the tint is its mean red, green and blue
     * (both made off the main thread; when [png] is given the picture is also written there). What each path gives, from the Android 10 source (`Readback.cpp`, `LayerDrawable.cpp`):
     * - a TextureView: `getBitmap(bitmap)` copies the layer into a bitmap of ANY size with the GPU, the whole picture scaled to the bitmap (bilinear unless 1:1), the way the
     *   window draws it: a bitmap of the video's size is the decoded frame, one of the view's size is what the screen shows;
     * - the own renderer's SurfaceView: `PixelCopy` of its surface is the last picture the renderer drew, at the surface's size (no scaling);
     * - a plain SurfaceView: only the decoded frame; the display hardware scales that one after the app can read it, so what the screen shows cannot be read at all.
     */
    override suspend fun grabPicture(size: GrabSize, png: String?): PictureGrab {
        val got = kotlinx.coroutines.withContext(Dispatchers.Main.immediate) { runCatching { grabBitmap(size) }.getOrElse { Grabbed(error = "the read failed: " + (it::class.simpleName ?: "error") + (it.message?.let { m -> ": " + m.take(100) } ?: "")) } }
        val bmp = got.bitmap ?: return PictureGrab(from = got.from, view = got.view, error = got.error ?: "no picture was read")
        try {
            val (plane, tint) = kotlinx.coroutines.withContext(Dispatchers.Default) { lumaOf(bmp) }
            val kept = png == null || kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching { java.io.File(png).apply { parentFile?.mkdirs() }.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }.getOrDefault(false)
            }
            return PictureGrab(plane, got.from, got.view + if (kept) "" else "; the PNG could not be written", tint = tint)
        } finally {
            bmp.recycle()
        }
    }

    /** the bitmap's brightness and its mean red, green and blue, a strip of rows at a time (a 1080p bitmap as ints would be 8 MB more on a 2 GB tablet's heap) */
    private fun lumaOf(bmp: Bitmap): Pair<Plane, Rgb> {
        val w = bmp.width
        val h = bmp.height
        val out = ByteArray(w * h)
        val strip = (65_536 / w).coerceIn(1, h)
        val px = IntArray(w * strip)
        val sums = LongArray(3)
        var y = 0
        while (y < h) {
            val rows = minOf(strip, h - y)
            bmp.getPixels(px, 0, w, 0, y, w, rows)
            System.arraycopy(PictureMetrics.lumaOf(px, w, rows).v, 0, out, y * w, w * rows)
            PictureMetrics.addColour(px, w * rows, sums)
            y += rows
        }
        return Plane(w, h, out) to PictureMetrics.rgbOf(sums, w.toLong() * h)
    }

    /** true when the bitmap is still the empty one a failed copy leaves: 25 pixels spread over it are all 0 (a black picture is 0xFF000000, an alpha of 255) */
    private fun untouched(bmp: Bitmap): Boolean {
        for (i in 0 until 5) for (j in 0 until 5) if (bmp.getPixel((bmp.width - 1) * (2 * i + 1) / 10, (bmp.height - 1) * (2 * j + 1) / 10) != 0) return false
        return true
    }

    private fun copyError(code: Int): String? = when (code) {
        PixelCopy.SUCCESS -> null
        PixelCopy.ERROR_SOURCE_NO_DATA -> "the surface had no picture to copy"
        PixelCopy.ERROR_SOURCE_INVALID -> "the surface is not valid"
        PixelCopy.ERROR_DESTINATION_INVALID -> "the bitmap could not be written"
        PixelCopy.ERROR_TIMEOUT -> "the copy timed out"
        else -> "the copy failed (code $code)"
    }

    /** on the main thread: the still as a bitmap of the size asked for, from the path the video view uses */
    private suspend fun grabBitmap(size: GrabSize): Grabbed {
        val pv = view ?: return Grabbed(error = "no video view is on the screen")
        if (!pv.isShown) return Grabbed(error = "the video view is not on the screen")
        val vs = exo.videoSize
        val tv = pv.videoSurfaceView as? TextureView
        if (tv != null) {
            val where = "view ${tv.width}x${tv.height}"
            if (!tv.isAvailable) return Grabbed(from = "TextureView", view = where, error = "the TextureView has no surface yet")
            val w = if (size == GrabSize.SOURCE) vs.width else tv.width
            val h = if (size == GrabSize.SOURCE) vs.height else tv.height
            if (w <= 0 || h <= 0) return Grabbed(from = "TextureView", view = where, error = "no picture size yet (${w}x$h)")
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            if (tv.getBitmap(bmp) == null || untouched(bmp)) { bmp.recycle(); return Grabbed(from = "TextureView", view = where, error = "TextureView.getBitmap left the bitmap empty") }
            return Grabbed(bmp, "TextureView", "$where, read at ${w}x$h")
        }
        val own = glViews.firstOrNull { it.player === pv }
        // the renderer stopped (glFailed): its view is still there, but the video now goes to that SurfaceView straight from the decoder, so a copy of it is NOT the own picture
        if (own != null && gl == null) return Grabbed(from = "own renderer", error = "the own renderer has stopped (${glReason.ifEmpty { "no reason given" }}), the video is on a plain SurfaceView")
        val sv = own?.sv ?: (pv.videoSurfaceView as? SurfaceView) ?: return Grabbed(error = "the video view has no surface to read")
        val from = if (own != null) "own renderer" else "SurfaceView"
        val frame = sv.holder.surfaceFrame
        val where = "view ${sv.width}x${sv.height}, surface ${frame.width()}x${frame.height()}"
        if (!sv.holder.surface.isValid) return Grabbed(from = from, view = where, error = "the SurfaceView's surface is not valid")
        if (own == null && size == GrabSize.SHOWN) return Grabbed(from = from, view = where, error = "a plain SurfaceView is scaled by the display hardware after the app can read it, so the picture the screen shows cannot be read (only the decoded frame)")
        if (own != null && size == GrabSize.SOURCE) return Grabbed(from = from, view = where, error = "the own renderer's decoded frame cannot be read (only a TextureView gives it)")
        val w = if (size == GrabSize.SOURCE) vs.width else frame.width()
        val h = if (size == GrabSize.SOURCE) vs.height else frame.height()
        if (w <= 0 || h <= 0) return Grabbed(from = from, view = where, error = "no picture size yet (${w}x$h)")
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val code = suspendCancellableCoroutine<Int> { c -> PixelCopy.request(sv, bmp, { r -> c.resume(r) }, Handler(Looper.getMainLooper())) }
        val why = copyError(code) ?: if (untouched(bmp)) "the copy left the bitmap empty" else null
        if (why != null) { bmp.recycle(); return Grabbed(from = from, view = where, error = why) }
        return Grabbed(bmp, from, "$where, read at ${w}x$h")
    }

        private val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(ctx) {
        // a hardware decoder that won't start (a MediaTek one that is still held by something, say) hands over to the next decoder
        // for the format, the software one, in place of ending the video with an error
        init { setEnableDecoderFallback(true) }
        // the same renderer the library would make (DefaultRenderersFactory 1.7.1: 50 dropped frames per report, the factory's own adapter factory), as PacedVideoRenderer
        override fun buildVideoRenderers(
            context: Context, extensionRendererMode: Int, mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector, enableDecoderFallback: Boolean,
            eventHandler: Handler, eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener, allowedVideoJoiningTimeMs: Long,
            out: ArrayList<androidx.media3.exoplayer.Renderer>,
        ) {
            super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
            val at = out.indexOfFirst { it is androidx.media3.exoplayer.video.MediaCodecVideoRenderer }
            if (at >= 0) out[at] = PacedVideoRenderer(
                androidx.media3.exoplayer.video.MediaCodecVideoRenderer.Builder(context)
                    .setCodecAdapterFactory(getCodecAdapterFactory())
                    .setMediaCodecSelector(mediaCodecSelector)
                    .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                    .setEnableDecoderFallback(enableDecoderFallback)
                    .setEventHandler(eventHandler)
                    .setEventListener(eventListener)
                    .setMaxDroppedFramesToNotify(50),
                even, { glOutput },
                // a codec has told its output format: no picture of an older stream is left in the queue (the old codec was drained and released first) and none of this one
                // has been released yet, so this is the moment for the renderer's fresh texture (GlPicture.newTexture; the slip of the 1.14.x reports was VP9 then H.264)
                { f -> statColourDecoder = colourOfOutput(f); if (glOutput) gl?.newTexture() },
            )
        }
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink =
            androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(SoundProcessor().also { it.fx = soundFx; sounds += it }))
                .build()
    }

    // M39: what the connection gives, as the library measures it from the pieces themselves. Before half a megabyte has come its number is a guess by country and kind of network: not used
    private val meter = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.getSingletonInstance(ctx)
    @Volatile private var lineBytes = 0L
    /** the video plays at the quality of Settings and gives way while the line is too weak for it ([LineSelection]); null: Auto, a quality picked by hand, a live stream, a file */
    @Volatile private var lineState: LineState? = null

    val exo: ExoPlayer = ExoPlayer.Builder(ctx, renderers)
        .setBandwidthMeter(meter)
        .setTrackSelector(androidx.media3.exoplayer.trackselection.DefaultTrackSelector(ctx, LineFactory({ if (lineBytes >= LINE_BYTES) meter.bitrateEstimate else 0L }, coming) { lineState }))
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        // a video surface that is attached or taken away makes the MAIN thread wait for the player's own thread (2 s by default, and the page, the
        // fullscreen and the mini player each swap it, up to four times in a move): a decoder that is slow to let go froze the screen for seconds and
        // the system's "isn't responding" dialog came up. 1 s: if the player does not answer by then it fails with a timeout, which recover() mends
        .setDetachSurfaceTimeoutMs(1_000)
        // while it plays (and only then): the CPU stays awake and the Wi-Fi at full power, so background play with the screen off doesn't run dry
        // when a small tablet naps between two reads of the network (the lock is let go on pause, and WAKE_LOCK is in the manifest)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(10_000)
        // yt-lite (2 GB tablet): a short read-ahead in a small fixed budget (upstream: 1 to 5 minutes, up to 400 MB of the app's heap).
        // M39: 30 s to 60 s (it was 15 to 45: a hotspot that pauses for 20 s emptied it), at most 24 MB and a sixth of the heap (Settings → Read further ahead: up to 3 minutes and 48 MB, at most a quarter of the
        // heap, so the setting does something on a 128 MB heap: about 32 MB there instead of the same 21 MB as without it). The memory is the same as before.
        // It starts with 1 s loaded and goes on after a stop with 2 s (1.5 and 3 before); 11 s behind stay loaded, so the 10 s back button needs no network.
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(if (longBuffer) 60_000 else 30_000, if (longBuffer) 180_000 else 60_000, 1_000, 2_000)
                .setBackBuffer(11_000, true)
                .setTargetBufferBytes((if (longBuffer) minOf(48 * 1024 * 1024L, heap / 4) else minOf(24 * 1024 * 1024L, heap / 6)).toInt())
                .setPrioritizeTimeOverSizeThresholds(false)
                .build(),
        )
        .build()

    private var stream: Stream? = null
    private var opts = PlayOptions()
    /** the codec and the one stream this video starts with (see [Quality.plan]); null for a live stream, a saved file, or an unpinned load */
    private var plan: Quality.Plan? = null
    private var caption: Caption? = null
    private var translateTo: String? = null
    /** the subtitle track inside the media item (shown or not): toggling it never reloads the video */
    private var loadedCaption: Caption? = null
    private var loadedTranslate: String? = null
    /** the app is on the screen (or in picture-in-picture): the picture is wanted */
    private var onScreen = true
    /** background play (the app off the screen, a locked screen): only the sound is loaded, which saves the video's download and decoding */
    private val noPicture get() = !onScreen
    /** the view on screen, for [frame] */
    private var view: PlayerView? = null
    private var zoomed = false
    private val views = mutableSetOf<PlayerView>()
    override fun setZoom(on: Boolean) {
        zoomed = on
        // every view showing it: the page's and the full-screen one are both alive while full screen
        for (v in views) v.resizeMode = if (on) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
    }
    /** the captions, drawn by a view of ours over the video in place of the PlayerView's own (see [youTubeLook]) */
    private var captions: SubtitleView? = null

    /** every decoder of the device, listed once: a MediaCodecList is a call to the media service that asks the chip's codecs one by one (it ran twice, on first play) */
    private val decoders by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder } }

    /** codec families this phone decodes in hardware, best first */
    private val codecs: List<String> by lazy {
        val hw = decoders.filter { isHardware(it) }.flatMap { it.supportedTypes.toList() }.map { it.lowercase() }.toSet()
        buildList {
            // a weak device decodes AV1 and VP9 in hardware on paper, yet stutters on them (#99): H.264 first there
            if (weak) add("h264")
            if ("video/av01" in hw) add("av1")
            if ("video/x-vnd.on2.vp9" in hw) add("vp9")
            add("h264")
            add("vp9"); add("av1")
        }.distinct()
    }

    /** the size and rate limits of the hardware decoders of one type, read once (getCapabilitiesForType copies them on every call); null = the decoder did not say */
    private val capsOf = java.util.concurrent.ConcurrentHashMap<String, List<MediaCodecInfo.VideoCapabilities?>>()
    private fun limits(type: String): List<MediaCodecInfo.VideoCapabilities?> = capsOf.getOrPut(type) {
        decoders.filter { c -> isHardware(c) && c.supportedTypes.any { it.equals(type, true) } }
            .map { c -> runCatching { c.getCapabilitiesForType(type).videoCapabilities }.getOrNull() }
    }
    /** the answer for a type, size and frame rate: the same few combinations come up for every video, and a stream is asked about ~25 formats */
    private val taken = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /**
     * Whether a hardware decoder takes this size at this frame rate (some devices freeze on 8K, and software decoding 1080p stutters on a
     * Cortex-A53). The screen is not asked: a quality picked by hand is shown whatever the panel, see [fitsScreen].
     */
    private fun decodes(f: Format): Boolean {
        val type = when (f.codecFamily) { "av1" -> "video/av01"; "vp9" -> "video/x-vnd.on2.vp9"; "h264" -> "video/avc"; else -> return true }
        if (f.width <= 0 || f.height <= 0) return true
        val ten = tenBit(f)
        return taken.getOrPut("$type ${f.width}x${f.height}@${f.fps}${if (ten) " 10-bit" else ""}") {
            (!ten || tenBitInHardware(type)) && limits(type).any { v ->
                v == null || runCatching {
                    if (f.fps > 0) v.areSizeAndRateSupported(f.width, f.height, f.fps.toDouble()) else v.isSizeSupported(f.width, f.height)
                }.getOrDefault(true)
            }
        }
    }

    @Volatile private var statCodecRule = ""

    /** how this video was played, for the report: the codec rule, and the own renderer's paced release for a 60 fps video */
    private fun statHow(): String = listOf(
        statCodecRule,
        if (glOutput && EvenRelease.eligible(exo.videoFormat?.frameRate ?: 0f)) "own-renderer pacing: each picture released ${EvenRelease.LEAD_MS} ms before its time (${even.summary()}, counted since the app started)" else "",
    ).filter { it.isNotEmpty() }.joinToString("; ")

    private val rateTaken = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * How many frames a second the best hardware decoder of the format's codec says it manages at this size (0: it did not say). This is the number the
     * report prints as "VP9 68 fps at 720p" (the tablet: H.264 145, VP9 68).
     */
    private fun decoderRate(f: Format): Int {
        val type = when (f.codecFamily) { "av1" -> "video/av01"; "vp9" -> "video/x-vnd.on2.vp9"; "h264" -> "video/avc"; else -> return 0 }
        if (f.width <= 0 || f.height <= 0) return 0
        return rateTaken.getOrPut("$type ${f.width}x${f.height}") {
            limits(type).maxOfOrNull { v -> v?.let { runCatching { it.getSupportedFrameRatesFor(f.width, f.height).upper.toInt() }.getOrNull() } ?: 0 } ?: 0
        }
    }

    /** a fast picture whose decoder is busy more than two thirds of the time at its rate: [Quality.plan] looks for another codec (see [Quality.Plan]) */
    private fun busyDecoder(f: Format): Boolean = f.fps > 30 && decoderRate(f).let { it in 1 until f.fps * 3 / 2 }

    /** a 10-bit picture (VP9 profile 2, 10-bit AV1: YouTube's "HDR" formats), from its codec string ("vp09.02.…", "av01.0.12M.10") */
    private fun tenBit(f: Format): Boolean {
        val p = f.codecs.split('.')
        return when (f.codecFamily) {
            "vp9" -> (p.getOrNull(1)?.toIntOrNull() ?: 0) >= 2 || (p.getOrNull(3)?.toIntOrNull() ?: 8) > 8
            "av1" -> (p.getOrNull(3)?.toIntOrNull() ?: 8) > 8
            else -> false
        }
    }

    private val tenBitTaken = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    /**
     * Whether a hardware decoder lists a 10-bit profile for [type]. The size and rate check above cannot tell: it said yes to an HDR stream the
     * chip's decoder (profile 0 only, as the older MediaTek ones are) does not take, and the picture then came from the software decoder, which
     * stutters on four Cortex-A53 cores. A 10-bit picture is no use on an ordinary panel either.
     */
    private fun tenBitInHardware(type: String): Boolean = tenBitTaken.getOrPut(type) {
        val wanted = if (type == "video/av01") setOf(
            MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10, MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10, MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10Plus,
        ) else setOf(
            MediaCodecInfo.CodecProfileLevel.VP9Profile2, MediaCodecInfo.CodecProfileLevel.VP9Profile3, MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR,
            MediaCodecInfo.CodecProfileLevel.VP9Profile3HDR, MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR10Plus, MediaCodecInfo.CodecProfileLevel.VP9Profile3HDR10Plus,
        )
        decoders.any { c ->
            isHardware(c) && c.supportedTypes.any { it.equals(type, true) } &&
                runCatching { c.getCapabilitiesForType(type).profileLevels.any { it.profile in wanted } }.getOrDefault(false)
        }
    }

    /** the screen in pixels (a TV's panel, not its smaller menu resolution) */
    private val screen by lazy { Util.getCurrentDisplayModeSize(ctx) }

    /** whether the picture is worth sending to the panel (short sides, up to a quarter over: see [Quality.fitsPanel]): what "Best available" holds to */
    private fun fitsScreen(f: Format): Boolean = Quality.fitsPanel(f, if (screen.x <= 0 || screen.y <= 0) 0 else minOf(screen.x, screen.y))

    /** isHardwareAccelerated is Android 10+; before that, the software decoders are the ones named OMX.google.* / c2.android.* */
    private fun isHardware(c: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 29) c.isHardwareAccelerated
        else c.name.lowercase().let { !it.startsWith("omx.google.") && !it.startsWith("c2.android.") && !it.contains(".sw.") }

    private var refreshedId: String? = null
    private var refreshedAt = 0L

    // The connection dropped or changed (Wi-Fi to mobile data, another Wi-Fi, a tunnel): keep trying until the
    // video plays again, as long as it is still the one open. A new network means a new address, and YouTube's
    // links are tied to the address they were made for, so then fresh links, from where it stopped.
    private var recovering: kotlinx.coroutines.Job? = null
    private var recoverId: String? = null
    private var lastPos = 0L
    /** M39: where you jumped to while the connection was being got back: the fresh links start there, not where it broke off */
    private var seekWanted: Long? = null
    /** M39: the quality picked by hand for the video loaded (0 = Auto); null: as Settings says. Kept when the video is loaded again by itself */
    private var picked: Int? = null
    /** M32 F9: play or pause as last asked (a pause during a recovery is kept; it used to be undone by the value read before the waits) */
    @Volatile private var intent = true
    /** M32 F9: the last error's text, kept for after a recovery that gave up (sync() had cleared it while recovering) */
    private var lastErr: String? = null
    private val netChanged = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var netSeen: Network? = null

    private fun recover(s: Stream, fresh: Boolean) {
        if (recovering?.isActive == true && recoverId == s.id) return
        recovering?.cancel()
        recoverId = s.id
        var pos = exo.currentPosition.takeIf { it > 0 } ?: lastPos
        seekWanted = null
        val me = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var n = 0
            var needFresh = fresh
            // M28: links YouTube refused (403 and the like): the same links again only fail again, so each try asks for
            // fresh ones, and a client whose fresh links were refused too is passed over on the next ask. (The first
            // refusal does not count against the client: links that ran out, or a new network, are refused as well,
            // and fresh links from the same client then play.)
            fun refused() = exo.playerError?.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
            // M34 F16: it plays again, or it is paused by you and ready to (waiting on for a picture kept the spinner up 15 to 20 s)
            fun up() = exo.isPlaying || (!intent && exo.playbackState == Player.STATE_READY)
            val avoid = mutableSetOf<String>()
            // at most 14 tries (about 4 minutes with the waits): then the error stays on the screen for the person to act on
            while (stream?.id == s.id && exo.playerError != null && n < 14) {
                sync()
                if (n > 0) {
                    // longer waits, at most 30 s; a network coming back cuts the wait short
                    kotlinx.coroutines.withTimeoutOrNull(minOf(30_000L, 1_000L shl n.coerceAtMost(5))) { netChanged.receive(); needFresh = true }
                }
                n++
                if (stream?.id != s.id || exo.playerError == null) break
                if (needFresh || n % 3 == 0 || refused()) {
                    val got = runCatching { YouTube.stream(s.id, avoid) }.getOrNull()
                    if (got != null && stream?.id == s.id) {
                        refreshedId = s.id; refreshedAt = android.os.SystemClock.elapsedRealtime()
                        seekWanted?.let { pos = it }
                        val height = picked
                        load(got, againOptions(opts, got, pos, intent, exo.playbackParameters.speed, exo.repeatMode == Player.REPEAT_MODE_ONE, caption, translateTo, loadedCaption, loadedTranslate))
                        if (height != null) setHeight(height)
                        exo.playWhenReady = intent
                        needFresh = false
                        // the answer of this try before the next one
                        kotlinx.coroutines.withTimeoutOrNull(20_000L) { while (exo.playerError == null && !up()) delay(300) }
                        if (exo.playerError == null) break
                        if (refused()) {
                            avoid += got.client
                            // every way this device plays was refused: the error and its Try again stay on the screen
                            if (avoid.containsAll(YouTube.clientNames())) break
                        }
                    }
                } else {
                    exo.prepare(); exo.playWhenReady = intent
                    kotlinx.coroutines.withTimeoutOrNull(15_000L) { while (exo.playerError == null && !up()) delay(300) }
                    if (exo.playerError == null) break
                }
            }
            if (recovering === coroutineContext[kotlinx.coroutines.Job]) recovering = null
            if (exo.playerError != null) waits.end(android.os.SystemClock.elapsedRealtime())     // given up
            sync()
        }
        recovering = me
        me.start()
    }

    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return
            if (netSeen == network) return
            val had = netSeen
            netSeen = network
            if (had == null) return
            // another network: the old pooled connections lead nowhere now
            runCatching { Net.client.connectionPool.evictAll() }
            lineBytes = 0L          // what the old one gave says nothing about this one
            netChanged.trySend(Unit)
            scope.launch {
                val s = stream ?: return@launch
                if (exo.playerError != null) recover(s, true)
            }
        }
    }

    init {
        runCatching {
            (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).registerDefaultNetworkCallback(netCallback)
        }
        // the first video of the run used to wait on the system's codec list (and the one thing it decides, the picture's size): read now, off the main thread
        Thread({ runCatching { codecs; limits("video/avc"); limits("video/x-vnd.on2.vp9") } }, "codec-list").apply { isDaemon = true }.start()
        exo.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (exo.isPlaying) lastPos = exo.currentPosition
                sync()
                if (exo.isPlaying || exo.isLoading) tick()
            }
            override fun onCues(cueGroup: CueGroup) { captions?.setCues(placed(cueGroup.cues)) }
            // M32 F9: a pause or play from the notification or a headset counts as asked too
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) intent = playWhenReady
            }
            override fun onPlayerError(error: PlaybackException) {
                lastErr = error.message ?: error.errorCodeName
                st.update { it.copy(error = error.message ?: error.errorCodeName) }
                // stream URLs expire after a few hours: fetch fresh ones and carry on
                val s = stream ?: return
                // once per video and few minutes: links refused again right away (a TV answer whose start ad
                // still holds them, a blocked address) would otherwise load, fail and load again for ever (#101)
                val now = android.os.SystemClock.elapsedRealtime()
                // a live stream fallen out of its window: back to the live edge
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    exo.seekToDefaultPosition(); exo.prepare(); return
                }
                // the connection dropped or changed (Wi-Fi to mobile data, a tunnel, a lift): keep trying until it
                // plays again (see recover)
                val net = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                    error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
                if (net) return recover(s, false)
                if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
                    // refused links: fresh ones; again right after the last fresh ones only while reconnecting
                    // (a new network), else links refused at once would load and fail for ever (#101)
                    if (refreshedId != s.id || now - refreshedAt > 180_000L || recovering?.isActive == true) {
                        refreshedId = s.id; refreshedAt = now
                        recover(s, true)
                    }
                }
            }
        })
        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(t: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                statDecoder = "$decoderName (started in $initializationDurationMs ms)"
            }
            override fun onVideoInputFormatChanged(t: AnalyticsListener.EventTime, format: androidx.media3.common.Format, decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
                statColourFile = ColourTags.file(format.colorInfo?.colorSpace, format.colorInfo?.colorRange, format.colorInfo?.colorTransfer)
                statFormat = (format.sampleMimeType?.substringAfter('/') ?: "?") + " " + format.width + "x" + format.height +
                    (if (format.frameRate > 0f) " at " + format.frameRate.toInt() + " fps" else "") + (if (format.bitrate > 0) ", " + format.bitrate / 1000 + " kbit/s" else "")
            }
            override fun onDroppedVideoFrames(t: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) { statDropped += droppedFrames }
            // the performance test's numbers: the decoder's counters (kept by reference: they stay readable after it is released), the first picture, the waits
            override fun onVideoEnabled(t: AnalyticsListener.EventTime, counters: androidx.media3.exoplayer.DecoderCounters) { statCounters = counters; glBase = 0 }
            override fun onRenderedFirstFrame(t: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                if (statFirstPicture == 0L) statFirstPicture = app.ytlite.engine.Sys.monoMs()
            }
            override fun onPlaybackStateChanged(t: AnalyticsListener.EventTime, state: Int) {
                val now = android.os.SystemClock.elapsedRealtime()
                when {
                    state == Player.STATE_BUFFERING -> waits.buffering(now, exo.totalBufferedDuration)
                    state == Player.STATE_IDLE && recovering?.isActive == true -> waits.lost(now)
                    else -> waits.end(now)
                }
            }
            override fun onPositionDiscontinuity(t: AnalyticsListener.EventTime, oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) waits.jump(android.os.SystemClock.elapsedRealtime())
            }
            override fun onPlayWhenReadyChanged(t: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) = waits.wants(android.os.SystemClock.elapsedRealtime(), playWhenReady)
            override fun onBandwidthEstimate(t: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) { lineBytes += totalBytesLoaded }
            override fun onLoadCompleted(t: AnalyticsListener.EventTime, info: LoadEventInfo, data: MediaLoadData) {
                val h = data.trackFormat?.height ?: 0
                if (data.trackType != C.TRACK_TYPE_VIDEO || data.dataType != C.DATA_TYPE_MEDIA || h <= 0) return
                pieces++; pieceBits += info.bytesLoaded * 8; pieceMs += info.loadDurationMs
                if (info.loadDurationMs > 0) (info.bytesLoaded * 8 / info.loadDurationMs).let { if (pieces == 1 || it < slowestPiece) slowestPiece = it }
                if (lastPieceHeight != 0 && h < lastPieceHeight) stepsDown++ else if (lastPieceHeight != 0 && h > lastPieceHeight) stepsUp++
                lastPieceHeight = h
            }
            // YouTube often turns down its machine translations (HTTP 429): then the track as it is
            override fun onLoadError(t: AnalyticsListener.EventTime, info: LoadEventInfo, data: MediaLoadData, error: IOException, wasCanceled: Boolean) {
                // side-loaded subtitles load as a plain file (track type unknown): tell them by the address
                val c = loadedCaption ?: return
                if (info.dataSpec.uri.toString() != YouTube.captionUrl(c, loadedTranslate)) return
                // M28: captions off, and the unseen standby track (loaded ready for the CC button) failed, often a
                // machine translation YouTube refused (429): drop it, so a track nobody looks at cannot stop the video
                if (caption == null) { dropStandbyCaption(); return }
                if (loadedTranslate == null) return
                caption?.let { setCaptions(it, null) }
            }
        })
        // the position moves only while playing or loading, and every player event calls sync() as well: the clock below runs just then.
        // (Before M5 a loop woke the main thread every 2 s for ever, also with the app in the background and nothing playing.)
    }

    private var ticker: kotlinx.coroutines.Job? = null

    /** the position clock: twice a second while the player plays or loads, started by the first event that says so, gone when it stops */
    private fun tick() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (exo.isPlaying || exo.isLoading) {
                sync()
                delay(500)
            }
            sync()
        }
    }

    // M29: what sync() reads from the tracks, worked out again only when the player has new tracks (a new Tracks object: another
    // video, or another selection), not on each tick of the clock twice a second, also with the screen off in the background
    private var tracksRead: androidx.media3.common.Tracks? = null
    private var trackHeights: List<Int> = emptyList()
    private var trackLanguages: List<Pair<String, String>> = emptyList()
    private var trackPlayingLang: String? = null

    private fun sync() {
        val tracks = exo.currentTracks
        if (tracks !== tracksRead) {
            tracksRead = tracks
            trackHeights = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                .flatMap { g -> (0 until g.length).map { g.getTrackFormat(it).height } }.filter { it > 0 }.distinct().sorted()
            // one adaptation set per container and language (see Dash): one entry per language
            val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }
            trackLanguages = audio.mapNotNull { g -> g.getTrackFormat(0).let { f -> f.language?.let { l -> l to (f.label ?: l) } } }.distinctBy { it.first }
            trackPlayingLang = audio.firstOrNull { it.isSelected }?.getTrackFormat(0)?.language
        }
        val heights = trackHeights
        val languages = trackLanguages
        val playingLang = trackPlayingLang
        val pinned = lineState?.pin ?: exo.trackSelectionParameters.minVideoHeight.takeIf { it > 0 && it != Int.MAX_VALUE } ?: 0
        st.update {
            it.copy(
                videoId = stream?.id,
                playing = exo.isPlaying,
                buffering = exo.playbackState == Player.STATE_BUFFERING || recovering?.isActive == true,
                positionMs = exo.currentPosition.coerceAtLeast(0),
                durationMs = exo.duration.takeIf { d -> d != C.TIME_UNSET } ?: 0,
                bufferedMs = exo.bufferedPosition.coerceAtLeast(0),
                ended = exo.playbackState == Player.STATE_ENDED,
                idle = exo.playbackState == Player.STATE_IDLE && exo.playerError == null,
                heights = heights,
                height = pinned,
                heightPicked = (picked ?: 0) > 0,
                // the manifest names each representation by its itag (an audio one "itag-track")
                videoItag = exo.videoFormat?.id?.toIntOrNull() ?: 0,
                audioItag = exo.audioFormat?.id?.substringBefore('-')?.toIntOrNull() ?: 0,
                speed = exo.playbackParameters.speed,
                captions = caption,
                captionsTranslated = translateTo.takeIf { caption != null },
                audioTracks = languages,
                audioTrack = playingLang,
                // M32 F9: a recovery that gave up shows the error again (with its Try again)
                error = if (exo.playerError == null || recovering?.isActive == true) null else lastErr ?: it.error,
            )
        }
    }

    override fun load(s: Stream, o: PlayOptions) = Slow.time("loading a video into the player") { loadNow(s, o) }

    private fun loadNow(s: Stream, o: PlayOptions) {
        // another video: the recovery of the one before has nothing more to do
        if (recoverId != s.id) { recovering?.cancel(); recovering = null }
        // the same video again (fresh stream URLs) keeps the language you picked
        val audioLang = exo.trackSelectionParameters.preferredAudioLanguages.firstOrNull()?.takeIf { stream?.id == s.id }
        // M32 F9: another video: a recovery before it played starts at ITS start, not where the last video was
        if (s.id != stream?.id) lastPos = o.startMs
        lastErr = null
        intent = o.autoplay
        val same = stream?.id == s.id
        seekWanted = null; picked = null
        stream = s
        liveNow = s.live
        opts = o
        statDropped = 0; statDecoder = ""; statFormat = ""; statColourFile = ""; statColourDecoder = ""
        statCounters = null; glBase = 0; statFirstPicture = 0L; statVideoId = s.id
        // loaded again by itself after the connection was lost: the same watching, so its waits and pieces are counted on
        if (!same || recovering?.isActive != true) { waits.load(android.os.SystemClock.elapsedRealtime(), o.autoplay); countPieces() }
        gl?.let { it.stats.reset(android.os.SystemClock.elapsedRealtime()); it.forget() }
        caption = o.captions
        translateTo = if (o.captions != null && o.captionLang != null && o.captions.lang.substringBefore('-') != o.captionLang) o.captionLang else null
        loadedCaption = caption ?: o.standbyCaption
        loadedTranslate = if (caption != null) translateTo else o.standbyTranslate
        // a standby track refused earlier (see dropStandbyCaption) is not loaded again
        if (caption == null && loadedCaption?.let { YouTube.captionUrl(it, loadedTranslate) in refusedCaptions } == true) { loadedCaption = null; loadedTranslate = null }
        st.value = PlayerState(videoId = s.id, buffering = true, speed = o.speed, captions = caption, captionsTranslated = translateTo)
        // Settings → Default video quality: the video starts at it, or at the next best one it has, pinned (no ramp-up from a low quality) with the
        // most bits at that size; "Auto" in the quality menu lets it adapt to the connection up to it again. M39: where the line gives less than that takes, the next pieces
        // come smaller until it is better ([LineSelection]); a quality picked in the menu is held as before
        plan = if (o.quality >= 0 && !s.live && s.video.isNotEmpty()) Quality.plan(s.video, familyOrder(o), o.quality, plays = ::decodes, fits = ::fitsScreen, preferPremium = o.codec.isEmpty(), slow = if (o.fastDecoder) ::busyDecoder else { _ -> false }) else null
        // said in the report when the 60 fps rule moved the video to another codec (what the chosen one would have been is asked once more, without the rule)
        statCodecRule = plan?.takeIf { o.fastDecoder && it.format.fps > 30 }?.let { p ->
            val plain = Quality.plan(s.video, familyOrder(o), o.quality, plays = ::decodes, fits = ::fitsScreen, preferPremium = o.codec.isEmpty())
            if (plain != null && plain.family != p.family) "${p.family.uppercase()} instead of ${plain.family.uppercase()} (its decoder manages ${decoderRate(plain.format)} frames a second at that size, the video has ${plain.format.fps})" else ""
        } ?: ""
        val pin = plan?.format?.height ?: 0
        coming.clear()
        // the same video again (a reconnect, another codec): at the height that could be had a moment ago
        lineState = if (pin <= 0) null else lineState?.takeIf { same && it.pin == pin }?.also { it.started = false } ?: LineState(pin)
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setMinVideoSize(0, 0)
            .setMaxVideoSize(Int.MAX_VALUE, if (pin > 0) pin else o.maxHeight)
            .setForceHighestSupportedBitrate(false)
            .viewportFor(pin > 0)
            .setPreferredAudioLanguage(audioLang)      // null: the original track (the manifest's "main" one)
            .setPreferredTextLanguage(caption?.lang)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, caption == null)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, noPicture || o.audioOnly)
            .build()
        exo.setMediaItem(item(s), o.startMs)
        exo.repeatMode = if (o.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exo.playbackParameters = PlaybackParameters(o.speed)
        exo.prepare()
        exo.playWhenReady = o.autoplay
    }

    private fun item(s: Stream): MediaItem {
        val b = MediaItem.Builder().setMediaId(s.id)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(opts.title.ifEmpty { s.title }).setArtist(opts.artist.ifEmpty { s.author })
                    .setArtworkUri(opts.sessionArtwork.ifEmpty { opts.artwork }.takeIf { it.isNotEmpty() }?.let(Uri::parse)).build(),
            )
        if (s.live || s.video.isEmpty()) {
            // a downloaded video: one file, opened as it is
            if (s.hls?.startsWith("file:") == true) b.setUri(s.hls)
            else b.setUri(s.hls).setMimeType(MimeTypes.APPLICATION_M3U8)
            // close to the edge, as far behind it as the stream's segments allow (1 s in an ultra-low-latency one, 2 s in a
            // low one, 5 s otherwise), and a little faster or slower to stay there
            if (s.live) {
                val (target, min) = when (s.latency) { "ULTRA_LOW" -> 3_000L to 2_000L; "LOW" -> 5_000L to 3_000L; else -> 8_000L to 5_000L }
                b.setLiveConfiguration(MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(target).setMinOffsetMs(min).setMinPlaybackSpeed(0.97f).setMaxPlaybackSpeed(1.03f).build())
            }
        } else {
            val s = s.copy(audio = Dash.audioFor(s.audio, opts.audioQuality).ifEmpty { s.audio })
            // the codec the plan chose (an unpinned load: the codec of Settings first, then the best this phone decodes)
            val mpd = Dash.manifest(s, plan?.let { listOf(it.family) } ?: familyOrder(opts), plays = ::decodes)
            b.setUri("data:application/dash+xml;base64," + Base64.encodeToString(mpd.toByteArray(), Base64.NO_WRAP))
                .setMimeType(MimeTypes.APPLICATION_MPD)
        }
        loadedCaption?.let { c ->
            b.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(YouTube.captionUrl(c, loadedTranslate)))
                        .setMimeType(MimeTypes.TEXT_VTT).setLanguage(c.lang).setLabel(c.name)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build(),
                ),
            )
        }
        return b.build()
    }

    override fun play() {
        if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0)
        // stop() (the service does it when the app is swiped away) leaves the video in the player but IDLE, and play() alone never wakes it:
        // the play button did nothing and the position stayed where it was
        else if (exo.playbackState == Player.STATE_IDLE && exo.mediaItemCount > 0) exo.prepare()
        intent = true
        exo.play()
    }
    override fun pause() { intent = false; exo.pause() }
    override fun seekTo(ms: Long) {
        if (recovering?.isActive == true && !liveNow) seekWanted = ms
        exo.seekTo(ms)
    }

    /** the pieces are about 5 s long: a jump into the middle of one loads and decodes it from its start. In a long video a seek bar is not that exact anyway (a pixel is half a second or more) */
    override fun seekNear(ms: Long) {
        val long = !liveNow && exo.duration.let { it != C.TIME_UNSET && it >= 270_000L }
        if (!long) { seekTo(ms); return }
        try {
            exo.setSeekParameters(androidx.media3.exoplayer.SeekParameters(2_700_000L, 2_700_000L))
            seekTo(ms)
        } finally { exo.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT) }
    }

    private fun countPieces() { pieces = 0; pieceBits = 0L; pieceMs = 0L; slowestPiece = 0L; lastPieceHeight = 0; stepsDown = 0; stepsUp = 0 }

    override fun setSpeed(x: Float) {
        exo.playbackParameters = PlaybackParameters(x); sync()
    }

    override fun plays(f: Format): Boolean = decodes(f)

    /**
     * The codec families this video may use, the preferred first: the one picked in Settings, then what the device decodes best (a weak device:
     * hardware H.264 first; else the codec that reaches the highest quality, say VP9 at 1080p over AV1 that stops at 720p).
     */
    private fun familyOrder(o: PlayOptions): List<String> {
        val s = stream ?: return codecs
        val device = if (weak) codecs else codecs.sortedByDescending { c -> s.video.filter { it.codecFamily == c && it.indexRange != null && decodes(it) }.maxOfOrNull { it.height } ?: 0 }
        return (listOfNotNull(o.codec.takeIf { it.isNotEmpty() }) + device).distinct()
    }

    override fun setHeight(h: Int) {
        picked = h.coerceAtLeast(0)
        lineState = null
        val p: TrackSelectionParameters.Builder = exo.trackSelectionParameters.buildUpon()
        if (h <= 0) p.setMinVideoSize(0, 0).setMaxVideoSize(Int.MAX_VALUE, opts.maxHeight).setForceHighestSupportedBitrate(false)
        else p.setMinVideoSize(0, h).setMaxVideoSize(Int.MAX_VALUE, h).setForceHighestSupportedBitrate(true)
        p.viewportFor(h > 0)
        exo.trackSelectionParameters = p.build()
        sync()
    }

    override fun setCaptions(c: Caption?, translateTo: String?) {
        val s = stream ?: return
        caption = c
        this.translateTo = translateTo
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setPreferredTextLanguage(c?.lang ?: loadedCaption?.lang).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, c == null).build()
        // off, or back on with the track that is already loaded: just show or hide it
        if (c == null || (c == loadedCaption && translateTo == loadedTranslate)) { sync(); return }
        // another track: side-loaded subtitles are part of the media item, so rebuild it where we are
        loadedCaption = c
        loadedTranslate = translateTo
        val pos = exo.currentPosition
        val playing = exo.playWhenReady
        lineState?.started = false
        waits.rebuilt(android.os.SystemClock.elapsedRealtime())
        exo.setMediaItem(item(s), pos)
        exo.prepare()
        exo.playWhenReady = playing
        sync()
    }

    /** standby caption addresses refused while this app runs: not side-loaded again (each try costs a rebuild) */
    private val refusedCaptions = HashSet<String>()

    private fun dropStandbyCaption() {
        val s = stream ?: return
        loadedCaption?.let { refusedCaptions += YouTube.captionUrl(it, loadedTranslate) }
        opts = opts.copy(standbyCaption = null, standbyTranslate = null)
        loadedCaption = null
        loadedTranslate = null
        val pos = exo.currentPosition
        val playing = exo.playWhenReady
        lineState?.started = false
        waits.rebuilt(android.os.SystemClock.elapsedRealtime())
        exo.setMediaItem(item(s), pos)
        exo.prepare()
        exo.playWhenReady = playing
        sync()
    }

    /** the app came onto the screen or left it */
    fun onScreen(shown: Boolean) {
        if (onScreen == shown) return
        onScreen = shown
        pictureTracks()
    }

    private fun pictureTracks() {
        val off = noPicture || opts.audioOnly
        if (exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO) == off) return
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, off).build()
    }

    override fun setAudioTrack(lang: String) {
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setPreferredAudioLanguage(lang).build()
        sync()
    }

    /** the picture copied off the video surface at 32×18 (the copy scales it), then blurred: scaled up it is a soft wash of colour */
    override suspend fun frame(): ImageBitmap? {
        val surface = videoSurfaceOf(view) ?: return null
        if (surface.width == 0 || surface.height == 0) return null
        val bmp = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888)
        val ok = runCatching {
            when (surface) {
                is SurfaceView -> surface.holder.surface.isValid && suspendCancellableCoroutine { c ->
                    PixelCopy.request(surface, bmp, { r -> c.resume(r == PixelCopy.SUCCESS) }, Handler(Looper.getMainLooper()))
                }
                is TextureView -> surface.getBitmap(bmp) != null
                else -> false
            }
        }.getOrDefault(false)
        if (!ok) return null
        val w = bmp.width
        val h = bmp.height
        var px = IntArray(w * h).also { bmp.getPixels(it, 0, w, 0, 0, w, h) }
        repeat(3) { px = blur(px, w, h, true); px = blur(px, w, h, false) }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        return bmp.asImageBitmap()
    }

    /** one pass of a box blur, across or down */
    private fun blur(src: IntArray, w: Int, h: Int, across: Boolean, r: Int = 2): IntArray {
        val out = IntArray(src.size)
        for (y in 0 until h) for (x in 0 until w) {
            var red = 0; var green = 0; var blue = 0
            for (d in -r..r) {
                val p = if (across) src[y * w + (x + d).coerceIn(0, w - 1)] else src[(y + d).coerceIn(0, h - 1) * w + x]
                red += p shr 16 and 0xff; green += p shr 8 and 0xff; blue += p and 0xff
            }
            val n = 2 * r + 1
            out[y * w + x] = (0xff shl 24) or (red / n shl 16) or (green / n shl 8) or (blue / n)
        }
        return out
    }

    /**
     * Captions as YouTube draws them: white on a see-through black box behind each line, a bit
     * larger than the phone's own caption style, and the video's colours and fonts left out.
     */
    private fun SubtitleView.youTubeLook() {
        // Settings → caption size, background (no box: an outline keeps them readable) and position (#54)
        val a = (capBg * 255 / 100).coerceIn(0, 255)
        setStyle(CaptionStyleCompat(android.graphics.Color.WHITE, (a shl 24) or 0x080808, android.graphics.Color.TRANSPARENT,
            if (a == 0) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE, android.graphics.Color.BLACK, null))
        setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * 1.1f * capSize / 100f)
        setBottomPaddingFraction(if (capPos == 1) 0.2f else if (capLift && capPos != 2) 0.16f else SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
        setApplyEmbeddedStyles(false)
    }

    @Volatile private var capSize = 100
    @Volatile private var capBg = 75
    @Volatile private var capPos = 0
    @Volatile private var capLift = false

    override fun setCaptionLift(up: Boolean) {
        if (up == capLift) return
        capLift = up
        captions?.let { v -> v.post { v.youTubeLook() } }
    }

    override fun setCaptionStyle(size: Int, bg: Int, pos: Int) {
        capSize = size; capBg = bg; capPos = pos
        captions?.let { v -> v.post { v.youTubeLook(); v.setCues(placed(exo.currentCues.cues)) } }
    }

    /** the cues to show: centred, and with captions at the top stacked down from the top edge, one under the other */
    private fun placed(cues: List<Cue>): List<Cue> {
        if (capPos != 2) return cues.map(::centred)
        var line = 1
        return cues.map { c ->
            val n = c.text?.lines()?.size ?: 1
            centred(c).buildUpon().setLine(line.toFloat(), Cue.LINE_TYPE_NUMBER).setLineAnchor(Cue.ANCHOR_TYPE_START).build().also { line += n }
        }
    }

    /**
     * Placed as on YouTube. Auto-generated captions come pinned to the video's left edge
     * (align:start position:0%): the lines stay left-aligned but the block sits in the middle.
     * And WebVTT puts a caption on the very last line, half cut off by the edge: it goes a little
     * way up instead.
     */
    private fun centred(c: Cue): Cue {
        val b = c.buildUpon()
        if (c.position != Cue.DIMEN_UNSET || c.size != Cue.DIMEN_UNSET) b.setPosition(Cue.DIMEN_UNSET).setPositionAnchor(Cue.TYPE_UNSET).setSize(Cue.DIMEN_UNSET)
        if (c.lineType == Cue.LINE_TYPE_NUMBER && c.line < 0) b.setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET)
        return b.build()
    }

    override fun setLoop(on: Boolean) {
        exo.repeatMode = if (on) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
    }

    override fun stop() {
        recovering?.cancel(); recovering = null
        exo.stop()
        exo.clearMediaItems()
        gl?.forget()
        stream = null
        seekWanted = null; picked = null; lineState = null
        st.value = PlayerState()
        // the performance test's counters are of a video that is no longer there (the report's "Last video" line keeps what it knew)
        statCounters = null; glBase = 0; statFirstPicture = 0L; statVideoId = ""
    }

    @Composable
    override fun View(modifier: Modifier) {
        // only the flag the view needs: the whole state changes twice a second while a video plays, and every change would run `update` again
        val playing by remember(state) { state.map { it.playing }.distinctUntilChanged() }.collectAsState(false)
        AndroidView(
            factory = { c ->
                // Settings → Sharp video picture (on by default since 1.15.0, Android 13 and older): our own renderer draws each picture with the GPU's smooth
                // sampling, the look that was clearly sharper than a SurfaceView's on the MT8168 tablet (the user's A/B test of 2026-12-04, then measured pixel for pixel
                // equal to a TextureView's, likeness 0.9997), onto a SurfaceView of ours, so the window is not redrawn for each picture (GlPicture.kt). The renderer
                // starts with the first view and is asked to be ready (normally 30 to 100 ms); if it is not, or fails, this view is an ordinary SurfaceView (the lightest).
                // A TextureView (the window draws every frame: docs/perf/1.5.0-report.txt) is made only while the picture test asks for it as its reference.
                val g = ensureGl()
                // the main thread waits here for the renderer (30 to 100 ms, 1.2 s at most): timed, like the other parts of making the view, for the slow-call log
                val own = Slow.time("video view: waiting for the own renderer") { g != null && (g.awaitReady(1_200) || run { glFailed(g.failure ?: "the renderer was not ready in 1.2 s"); false }) }
                val plain = !own && (android.os.Build.VERSION.SDK_INT >= 34 || !textureSurface)
                val made = Slow.time("video view: inflating the player") {
                    if (plain) PlayerView(c)
                    else android.view.LayoutInflater.from(c).inflate(if (own) R.layout.player_gl else R.layout.player_texture, null) as PlayerView
                }
                made.apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setShowSubtitleButton(true)
                    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)   // the thumbnail shows until the first frame
                    resizeMode = if (zoomed) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                    player = exo
                    subtitleView?.visibility = View.GONE
                    val subs = SubtitleView(c).apply {
                        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        youTubeLook()
                        setCues(placed(exo.currentCues.cues))
                    }
                    overlayFrameLayout?.addView(subs)
                    captions = subs
                }.also {
                    view = it; views += it
                    val drawn = own && Slow.time("video view: putting the renderer's surface in") { gl?.let { r -> attachGl(r, it) } == true }
                    if (own && !drawn) glFailed("the player view has no place for a video surface")
                                        statSurface = if (drawn) "Own renderer (the graphics chip draws each picture onto a SurfaceView of its own; the window is not redrawn for it)"
                        else if (it.videoSurfaceView is TextureView) "TextureView (sharper picture: the GPU draws every frame)"
                        else "SurfaceView (the screen's hardware composes it)" + if (glReason.isNotEmpty()) "; the own renderer stopped: $glReason" else ""
                }
            },
            update = { v ->
                // the controls are drawn in Compose (PlayerControls.kt), the same on every screen
                v.useController = false
                if (v.player !== exo) Slow.time("attaching the video surface") { v.player = exo }
                v.keepScreenOn = playing
            },
            onRelease = { v ->
                detachGl(v)
                Slow.time("taking the video surface away") { v.player = null }
                views -= v
                if (view === v) { view = null; captions = null }
            },
            modifier = modifier,
        )
    }
}

/**
 * ExoPlayer's track selector keeps video down to the screen on its own: its "viewport" is the physical display, a track bigger than the
 * smallest one that covers the display is "not suitable for the viewport", and then NEITHER its max NOR its min constraint holds
 * (Media3 1.7.1, DefaultTrackSelector.VideoTrackInfo), so a 720p track beat a pinned 1080p one on the 1024x600 tablet and a size picked in
 * Settings, in the quality menu or by "Best available" (a Premium 1080p stream) silently played smaller (1.14.0's picture test: all eight
 * "1080p did not start" notes). A pinned size is what the user asked for, so it wins; unpinned (Auto) the screen limit stays as it was.
 */
internal fun TrackSelectionParameters.Builder.viewportFor(pinned: Boolean): TrackSelectionParameters.Builder =
    if (pinned) clearViewportSizeConstraints() else setViewportSizeToPhysicalDisplaySize(true)
