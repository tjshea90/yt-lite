package app.ytlite.android

import android.media.MediaCodec
import android.media.MediaFormat
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import app.ytlite.ui.GlPace
import app.ytlite.ui.HalfRate
import java.nio.ByteBuffer

/**
 * The stock video renderer, except that while [HalfRate] says so it leaves every second picture of a 60 fps video out (the decoder still decodes all of
 * them: the pictures are only not shown, so the screen draws 30 a second at even gaps). A left-out picture is counted by the player as "skipped", not as
 * "dropped", so the report's dropped-frame numbers stay what they were. Everything else, and every other video, goes to the stock code unchanged.
 *
 * With the own renderer as the video's output ([ownOn]) the same two doors serve [pace], the own renderer's ladder (see [GlPace]): its lead holds each timed
 * release back until [GlPace.LEAD_MS] before the picture's time (see [EvenRelease]), and its last rung leaves every second picture out.
 */
@UnstableApi
internal class HalfRateRenderer(
    builder: Builder,
    private val halfRate: HalfRate,
    private val textureOn: () -> Boolean,
    /** the even picture timing (see [EvenRelease]): null = never; [evenOn] says whether Settings and the video's frame rate want it now */
    private val even: EvenRelease? = null,
    private val evenOn: () -> Boolean = { false },
    /** the own renderer's ladder, and whether the own renderer is the video's output now */
    private val pace: GlPace? = null,
    private val ownOn: () -> Boolean = { false },
    /** told the decoder's output format every time it changes (a new decoder, a new size): the picture test prints the colour matrix, range and transfer it names */
    private val onOutput: (MediaFormat?) -> Unit = {},
) : MediaCodecVideoRenderer(builder) {
    private var evenAdapter: EvenAdapter? = null

    /** the own renderer's lead for a picture of this video now, in ns (0 = none: another picture, a slow video, the ladder on its plain rung) */
    private fun leadFor(fps: Float): Long = pace?.let { if (ownOn() && GlPace.eligible(fps, true)) it.leadNs else 0L } ?: 0L

    /** what a timed release of this video does now: a lead in ns (the own renderer's), 0 = the TextureView's even timing, -1 = the stock release */
    private fun releaseMode(fps: Float): Long {
        val lead = leadFor(fps)
        if (lead > 0L) return lead
        return if (evenOn() && HalfRate.eligible(fps, textureOn())) 0L else -1L
    }

    /** the codec as the stock renderer should see it: with its timed releases held back while the release mode says so (read again for every picture: the ladder moves, the setting changes, the view changes) */
    private fun timed(codec: MediaCodecAdapter, format: Format): MediaCodecAdapter {
        val e = even ?: return codec
        if (e.broken || releaseMode(format.frameRate) < 0L) return codec
        val a = evenAdapter
        if (a != null && a.inner === codec) return a
        return EvenAdapter(codec, e) { releaseMode(format.frameRate) }.also { evenAdapter = it }
    }

    override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
        super.onOutputFormatChanged(format, mediaFormat)
        runCatching { onOutput(mediaFormat) }
    }

    // nothing held back may reach a codec that has been flushed (a seek, a new surface) or released
    override fun onPositionReset(positionUs: Long, joining: Boolean) { even?.cancel(); super.onPositionReset(positionUs, joining) }
    override fun flushOrReleaseCodec(): Boolean { even?.cancel(); return super.flushOrReleaseCodec() }
    override fun releaseCodec() { even?.cancel(); super.releaseCodec() }
    override fun onDisabled() { even?.cancel(); super.onDisabled() }
    // the flushes Media3 makes by itself reach the codec through here too, not through the three above: a sample too large for the codec, the end of a stream that needs a flush (checked in its source: flushCodec() is private and has three more callers)
    override fun resetCodecStateForFlush() { even?.cancel(); super.resetCodecStateForFlush() }

    override fun processOutputBuffer(
        positionUs: Long, elapsedRealtimeUs: Long, codec: MediaCodecAdapter?, buffer: ByteBuffer?, bufferIndex: Int, bufferFlags: Int,
        sampleCount: Int, bufferPresentationTimeUs: Long, isDecodeOnlyBuffer: Boolean, isLastBuffer: Boolean, format: Format,
    ): Boolean {
        // only while it plays (a paused seek must show its picture), never the last picture, never the end-of-stream marker
        if (codec != null && state == Renderer.STATE_STARTED && !isDecodeOnlyBuffer && !isLastBuffer &&
            bufferFlags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0 &&
            (halfRate.wants(format.frameRate, textureOn()) || (pace != null && ownOn() && pace.halving(format.frameRate, true))) &&
            HalfRate.leaveOut(bufferPresentationTimeUs, format.frameRate)
        ) {
            skipOutputBuffer(codec, bufferIndex, bufferPresentationTimeUs)
            return true
        }
        return super.processOutputBuffer(
            positionUs, elapsedRealtimeUs, if (codec == null) null else timed(codec, format), buffer, bufferIndex, bufferFlags, sampleCount,
            bufferPresentationTimeUs, isDecodeOnlyBuffer, isLastBuffer, format,
        )
    }
}
