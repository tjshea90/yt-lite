package app.ytlite.ui

import app.ytlite.engine.Format
import app.ytlite.engine.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which videos the performance test plays: judged by the formats each offers and the decoder takes, so every test uses comparable ones. */
class PerfPickTest {
    private fun f(h: Int, fps: Int, codecs: String = "avc1.64001f", index: Boolean = true) = Format(
        itag = h * 100 + fps, url = "https://example.invalid/$h/$fps/$codecs", mime = if (codecs.startsWith("avc")) "video/mp4" else "video/webm",
        codecs = codecs, width = h * 16 / 9, height = h, fps = fps, bitrate = h * 3000 + fps * 100,
        initRange = if (index) 0L..99L else null, indexRange = if (index) 100L..199L else null,
    )

    private fun s(vararg v: Format, live: Boolean = false) = Stream(
        id = "abcdefghijk", title = "t", author = "a", channelId = "c", lengthSec = 300, views = 1, description = "", keywords = emptyList(),
        live = live, hls = null, video = v.toList(), audio = emptyList(), captions = emptyList(), expiresAt = 0, client = "test",
    )

    private val all: (Format) -> Boolean = { true }

    @Test fun a_normal_thirty_fps_video_is_one() {
        assertTrue(PerfPick.isThirty(s(f(360, 30), f(720, 30), f(1080, 30)), all))
        assertFalse("no 720p H.264 at all", PerfPick.isThirty(s(f(360, 30), f(1080, 30)), all))
        assertFalse("a live stream is no test video", PerfPick.isThirty(s(f(720, 30), live = true), all))
    }

    @Test fun a_video_with_a_sixty_fps_picture_is_not_a_thirty_fps_one() {
        assertFalse("720p60 beside 720p30", PerfPick.isThirty(s(f(720, 30), f(720, 60)), all))
        assertFalse("a 1080p60 that would be chosen instead", PerfPick.isThirty(s(f(720, 30), f(1080, 60)), all))
        // ... unless the decoder does not take that one
        assertTrue(PerfPick.isThirty(s(f(720, 30), f(1080, 60)), { it.fps < 50 }))
    }

    @Test fun a_sixty_fps_video_needs_an_h264_720p_the_decoder_takes() {
        assertTrue(PerfPick.isSixty(s(f(720, 30), f(720, 60)), all))
        assertFalse("the decoder does not take it", PerfPick.isSixty(s(f(720, 30), f(720, 60)), { it.fps < 50 }))
        assertFalse("VP9 only: not the hardware path this test is about", PerfPick.isSixty(s(f(720, 60, codecs = "vp09.00.40.08")), all))
        assertFalse("a 1080p60 is not a 720p60", PerfPick.isSixty(s(f(720, 30), f(1080, 60)), all))
        assertFalse(PerfPick.isSixty(s(f(720, 60), live = true), all))
        assertFalse("without its index it cannot be played", PerfPick.isSixty(s(f(720, 60, index = false)), all))
    }

    @Test fun the_formats_at_720_are_the_h264_ones_that_play() {
        val st = s(f(720, 30), f(720, 60), f(720, 60, codecs = "vp09.00.40.08"), f(480, 30))
        assertEquals(listOf(30, 60), PerfPick.h264At720(st, all).map { it.fps })
        assertEquals(listOf(30), PerfPick.h264At720(st, { it.fps < 50 }).map { it.fps })
    }
}
