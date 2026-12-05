package app.ytlite.android

import android.media.MediaFormat
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import java.nio.ByteBuffer

/**
 * The stock video renderer, except that while the own renderer ([GlPicture]) is the video's output ([ownOn]) a 60 fps video's timed releases are held back until
 * [EvenRelease.LEAD_MS] before each picture's time (see [EvenRelease]); every other video and every other output goes to the stock code unchanged. It also tells
 * [onOutput] the decoder's output format every time it changes (a new decoder, a new size): the picture test prints the colour matrix, range and transfer it names.
 */
@UnstableApi
internal class PacedVideoRenderer(
    builder: Builder,
    private val even: EvenRelease,
    /** whether the own renderer is the video's output now */
    private val ownOn: () -> Boolean,
    private val onOutput: (MediaFormat?) -> Unit = {},
) : MediaCodecVideoRenderer(builder) {
    private var evenAdapter: EvenAdapter? = null

    /** the codec as the stock renderer should see it: with its timed releases held back while the own renderer shows a fast video (asked again for every picture: the view changes) */
    private fun timed(codec: MediaCodecAdapter, format: Format): MediaCodecAdapter {
        if (even.broken || !EvenRelease.eligible(format.frameRate) || !ownOn()) return codec
        val a = evenAdapter
        if (a != null && a.inner === codec) return a
        return EvenAdapter(codec, even) { ownOn() }.also { evenAdapter = it }
    }

    override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
        super.onOutputFormatChanged(format, mediaFormat)
        runCatching { onOutput(mediaFormat) }
    }

    // nothing held back may reach a codec that has been flushed (a seek, a new surface) or released
    override fun onPositionReset(positionUs: Long, joining: Boolean) { even.cancel(); super.onPositionReset(positionUs, joining) }
    override fun flushOrReleaseCodec(): Boolean { even.cancel(); return super.flushOrReleaseCodec() }
    override fun releaseCodec() { even.cancel(); super.releaseCodec() }
    override fun onDisabled() { even.cancel(); super.onDisabled() }
    // the flushes Media3 makes by itself reach the codec through here too, not through the three above: a sample too large for the codec, the end of a stream that needs a flush (checked in its source: flushCodec() is private and has three more callers)
    override fun resetCodecStateForFlush() { even.cancel(); super.resetCodecStateForFlush() }

    override fun processOutputBuffer(
        positionUs: Long, elapsedRealtimeUs: Long, codec: MediaCodecAdapter?, buffer: ByteBuffer?, bufferIndex: Int, bufferFlags: Int,
        sampleCount: Int, bufferPresentationTimeUs: Long, isDecodeOnlyBuffer: Boolean, isLastBuffer: Boolean, format: Format,
    ): Boolean = super.processOutputBuffer(
        positionUs, elapsedRealtimeUs, if (codec == null) null else timed(codec, format), buffer, bufferIndex, bufferFlags, sampleCount,
        bufferPresentationTimeUs, isDecodeOnlyBuffer, isLastBuffer, format,
    )
}
