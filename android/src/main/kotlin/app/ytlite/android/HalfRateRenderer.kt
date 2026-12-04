package app.ytlite.android

import android.media.MediaCodec
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import app.ytlite.ui.HalfRate
import java.nio.ByteBuffer

/**
 * The stock video renderer, except that while [HalfRate] says so it leaves every second picture of a 60 fps video out (the decoder still decodes all of
 * them: the pictures are only not shown, so the screen draws 30 a second at even gaps). A left-out picture is counted by the player as "skipped", not as
 * "dropped", so the report's dropped-frame numbers stay what they were. Everything else, and every other video, goes to the stock code unchanged.
 */
@UnstableApi
internal class HalfRateRenderer(
    builder: Builder,
    private val halfRate: HalfRate,
    private val textureOn: () -> Boolean,
    /** the even picture timing (see [EvenRelease]): null = never; [evenOn] says whether Settings and the video's frame rate want it now */
    private val even: EvenRelease? = null,
    private val evenOn: () -> Boolean = { false },
) : MediaCodecVideoRenderer(builder) {
    private var evenAdapter: EvenAdapter? = null

    /** the codec as the stock renderer should see it: with its timed releases held back while [evenOn] says so */
    private fun timed(codec: MediaCodecAdapter, format: Format): MediaCodecAdapter {
        val e = even ?: return codec
        if (e.broken || !evenOn() || !HalfRate.eligible(format.frameRate, textureOn())) return codec
        val a = evenAdapter
        if (a != null && a.inner === codec) return a
        return EvenAdapter(codec, e).also { evenAdapter = it }
    }

    // nothing held back may reach a codec that has been flushed (a seek, a new surface) or released
    override fun onPositionReset(positionUs: Long, joining: Boolean) { even?.cancel(); super.onPositionReset(positionUs, joining) }
    override fun flushOrReleaseCodec(): Boolean { even?.cancel(); return super.flushOrReleaseCodec() }
    override fun releaseCodec() { even?.cancel(); super.releaseCodec() }
    override fun onDisabled() { even?.cancel(); super.onDisabled() }

    override fun processOutputBuffer(
        positionUs: Long, elapsedRealtimeUs: Long, codec: MediaCodecAdapter?, buffer: ByteBuffer?, bufferIndex: Int, bufferFlags: Int,
        sampleCount: Int, bufferPresentationTimeUs: Long, isDecodeOnlyBuffer: Boolean, isLastBuffer: Boolean, format: Format,
    ): Boolean {
        // only while it plays (a paused seek must show its picture), never the last picture, never the end-of-stream marker
        if (codec != null && state == Renderer.STATE_STARTED && !isDecodeOnlyBuffer && !isLastBuffer &&
            bufferFlags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0 &&
            halfRate.wants(format.frameRate, textureOn()) && HalfRate.leaveOut(bufferPresentationTimeUs, format.frameRate)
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
