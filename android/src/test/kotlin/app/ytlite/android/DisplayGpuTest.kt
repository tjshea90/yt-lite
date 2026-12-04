package app.ytlite.android

import org.junit.Assert.assertEquals
import org.junit.Test

/** The report names which of the asked-for graphics extensions a driver lists and which it lacks. */
class DisplayGpuTest {
    @Test fun extensions_are_split_into_listed_and_missing_in_the_order_asked() {
        val all = "EGL_KHR_image EGL_EXT_buffer_age EGL_ANDROID_native_fence_sync"
        assertEquals(
            "EGL_EXT_buffer_age EGL_ANDROID_native_fence_sync; missing: EGL_KHR_partial_update",
            DisplayGpu.present(all, listOf("EGL_EXT_buffer_age", "EGL_KHR_partial_update", "EGL_ANDROID_native_fence_sync")),
        )
    }

    @Test fun nothing_listed_and_everything_listed_read_plainly() {
        assertEquals("none of them; missing: A B", DisplayGpu.present("", listOf("A", "B")))
        assertEquals("A B", DisplayGpu.present("B A C", listOf("A", "B")))
    }

    @Test fun an_extension_name_is_matched_whole_not_as_a_prefix() {
        assertEquals("none of them; missing: GL_EXT_YUV_target", DisplayGpu.present("GL_EXT_YUV_target_extra", listOf("GL_EXT_YUV_target")))
    }

    @Test fun the_probe_text_gives_the_medians_and_the_ninetieth_percentiles_of_each_cadence() {
        val text = DisplayGpu.probeText(
            "1024 x 600", cold = 31.0, followers = listOf(12.0, 8.0, 6.0, 6.0),
            back = List(10) { 6.0 }, at60 = List(10) { if (it == 9) 20.0 else 9.0 }, at30 = List(10) { 14.0 }, after = List(10) { 6.5 },
        )
        assertEquals(true, text.contains("first job after 1.5 s of idleness 31.0 ms, the next ones 12.0, 8.0, 6.0, 6.0 ms"))
        assertEquals(true, text.contains("back to back: 6.0 ms (90 % under 6.0)"))
        assertEquals(true, text.contains("every 16.7 ms (a 60 Hz window): 9.0 ms (90 % under 9.0)"))
        assertEquals(true, text.contains("one every 33 ms: 14.0 ms"))
        assertEquals(true, text.endsWith("\n"))
    }

    @Test fun the_probe_text_survives_an_empty_group() {
        val text = DisplayGpu.probeText("1 x 1", 1.0, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        assertEquals(true, text.contains("0.0 ms"))
    }
}
