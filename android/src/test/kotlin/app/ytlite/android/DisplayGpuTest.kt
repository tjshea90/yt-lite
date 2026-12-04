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
}
