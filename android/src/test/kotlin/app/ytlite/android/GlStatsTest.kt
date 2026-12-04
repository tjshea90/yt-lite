package app.ytlite.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlStatsTest {
    @Test fun nothing_drawn_and_nothing_wrong_says_nothing() {
        assertEquals("", GlStats().summary(10_000, 60f))
    }

    @Test fun percentile_reads_a_sorted_copy_of_the_first_n() {
        val a = intArrayOf(5, 1, 4, 2, 3, 99, 99)
        assertEquals(3, GlStats.percentile(a, 5, 0.5))
        assertEquals(4, GlStats.percentile(a, 5, 0.9))
        assertEquals(5, GlStats.percentile(a, 5, 1.0))
        assertEquals(1, GlStats.percentile(a, 5, 0.0))
        assertEquals(0, GlStats.percentile(a, 0, 0.5))
        // the caller's array is not sorted in place
        assertEquals(5, a[0])
    }

    @Test fun the_summary_gives_the_rate_the_steps_and_how_early_the_pictures_went() {
        val g = GlStats()
        g.reset(0)
        for (i in 0 until 600) g.picture(1_000, 2_000, if (i == 599) 30_000 else 3_000, if (i < 60) -5_000 else 20_000)
        val t = g.summary(10_000, 60f)
        assertTrue(t, t.startsWith("Own renderer: 600 pictures drawn in 10.0 s (60 a second against the video's 60)"))
        assertTrue(t, t.contains("; each picture, median / 90 % under / worst, in ms: taking it from the decoder 1.0 / 1.0 / 1.0"))
        assertTrue(t, t.contains("drawing it 2.0 / 2.0 / 2.0"))
        // nine in ten took 3 ms, the worst one 30
        assertTrue(t, t.contains("handing it to the screen 3.0 / 3.0 / 30.0"))
        // (540 * 20 - 60 * 5) / 600 = 17.5
        assertTrue(t, t.contains("handed over 17.5 ms before its time on average, 60 of them after their time"))
        assertTrue(t, t.endsWith("; no errors."))
        assertEquals(600L, g.drawn)
        assertEquals(60L, g.late)
    }

    @Test fun pictures_without_a_time_are_left_out_of_the_early_figure_and_counted_apart() {
        val g = GlStats()
        g.reset(0)
        repeat(10) { g.picture(1_000, 1_000, 1_000, null) }
        g.unstampedPicture(); g.unstampedPicture()
        val t = g.summary(1_000, 0f)
        assertFalse(t, t.contains("before its time"))
        assertFalse("no frame rate known: nothing is compared", t.contains("against the video's"))
        assertTrue(t, t.contains("10 pictures drawn in 1.0 s (10 a second)"))
        assertTrue(t, t.contains("2 carried a time that cannot be right and were shown at once"))
    }

    @Test fun windows_that_were_missing_pictures_drawn_again_errors_and_the_drivers_note_are_told() {
        val g = GlStats()
        g.reset(0)
        g.note = "the driver lists no EGL_ANDROID_presentation_time"
        g.picture(1_000, 1_000, 1_000, 1_000)
        repeat(3) { g.noWindowPicture() }
        repeat(2) { g.redraw() }
        g.error()
        val t = g.summary(2_000, 60f)
        assertTrue(t, t.contains("; the driver lists no EGL_ANDROID_presentation_time"))
        assertTrue(t, t.contains("; 2 drawn again for a window that came back"))
        assertTrue(t, t.contains("; 3 taken while no window was showing"))
        assertTrue(t, t.endsWith("; 1 error."))
        g.error()
        assertTrue(g.summary(2_000, 60f).endsWith("; 2 errors."))
        // the note is about the driver, not about one video: reset keeps it
        g.reset(5_000)
        assertEquals("the driver lists no EGL_ANDROID_presentation_time", g.note)
        assertEquals(0L, g.drawn)
        assertEquals("nothing counted since the reset: nothing to say", "", g.summary(6_000, 60f))
    }

    @Test fun only_the_last_pictures_that_fit_the_ring_are_remembered_but_all_are_counted() {
        val g = GlStats()
        g.reset(0)
        // 100 slow pictures first, then enough fast ones to push every slow one out of the ring
        repeat(100) { g.picture(1_000, 1_000, 90_000, 0) }
        repeat(GlStats.RING) { g.picture(1_000, 1_000, 2_000, 0) }
        assertEquals((GlStats.RING + 100).toLong(), g.drawn)
        val t = g.summary(100_000, 60f)
        assertTrue(t, t.contains("handing it to the screen 2.0 / 2.0 / 2.0"))
        assertTrue("the sentence says which pictures the steps are of", t.contains("each picture (the last ${GlStats.RING}), median"))
    }

    @Test fun the_late_count_is_read_from_the_same_pictures_as_the_early_figure() {
        val g = GlStats()
        g.reset(0)
        // 100 pictures after their time, then a ring full of pictures 1 ms early: the early figure no longer holds the first ones, so the late count must not either
        repeat(100) { g.picture(1_000, 1_000, 1_000, -5_000) }
        repeat(GlStats.RING) { g.picture(1_000, 1_000, 1_000, 1_000) }
        assertEquals("the counter itself keeps the whole run", 100L, g.late)
        val t = g.summary(100_000, 60f)
        assertTrue(t, t.contains("handed over 1.0 ms before its time on average, 0 of them after their time"))
    }

    @Test fun the_marker_of_a_crash_is_found_once_and_cleared() {
        val dir = File.createTempFile("glpicture", "").let { f -> f.delete(); f.mkdirs(); f }
        try {
            assertFalse(GlPicture.crashedBefore(dir))
            File(dir, "glpicture.trying").writeText("1")
            assertTrue(GlPicture.crashedBefore(dir))
            assertFalse("the marker is cleared when it has been seen", GlPicture.crashedBefore(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun the_shaders_ask_for_the_extension_and_use_the_texture_matrix() {
        assertTrue(GlPicture.FRAGMENT.startsWith("#extension GL_OES_EGL_image_external : require"))
        assertTrue(GlPicture.FRAGMENT.contains("samplerExternalOES"))
        assertTrue(GlPicture.VERTEX.contains("uTexMatrix * aTexCoord"))
    }

    @Test fun the_pictures_the_player_released_and_the_renderer_never_took_are_counted_as_replaced() {
        val g = GlStats()
        g.reset(0)
        repeat(50) { g.picture(1_000, 1_000, 1_000, 1_000) }
        val t = g.summary(1_000, 60f, released = 60)
        assertTrue(t, t.contains("; the player released 60 pictures to it and it took 50 (83 %): 10 were replaced in the decoder's queue before it could take them"))
        // pictures taken while no window showed were taken too
        repeat(5) { g.noWindowPicture() }
        assertTrue(g.summary(1_000, 60f, released = 55).contains("it took every one"))
    }

    @Test fun a_few_pictures_still_on_their_way_are_not_called_replaced() {
        val g = GlStats()
        g.reset(0)
        repeat(50) { g.picture(1_000, 1_000, 1_000, 1_000) }
        val within = g.summary(1_000, 60f, released = 50 + GlStats.IN_FLIGHT)
        assertTrue(within, within.contains("it took every one"))
        assertFalse(within, within.contains("were replaced"))
        val over = g.summary(1_000, 60f, released = 50 + GlStats.IN_FLIGHT + 1)
        assertTrue(over, over.contains("5 were replaced in the decoder's queue before it could take them"))
    }

    @Test fun without_a_count_of_released_pictures_or_with_an_impossible_one_nothing_is_claimed() {
        val g = GlStats()
        g.reset(0)
        repeat(50) { g.picture(1_000, 1_000, 1_000, 1_000) }
        assertFalse(g.summary(1_000, 60f).contains("the player released"))
        assertFalse(g.summary(1_000, 60f, released = -1).contains("the player released"))
        assertFalse("the counters of another video: fewer released than taken", g.summary(1_000, 60f, released = 10).contains("the player released"))
    }

    @Test fun the_processor_time_of_the_update_and_the_share_of_waiting_pictures_are_told() {
        val g = GlStats()
        g.reset(0)
        // 6 pictures already waiting (gap 0.2 ms), 4 after a rest (gap 9 ms); the update took 8 ms of which 0.5 ms processor
        repeat(6) { g.picture(8_000, 2_000, 2_000, 20_000, updateCpuUs = 500, gapUs = 200) }
        repeat(4) { g.picture(8_000, 2_000, 2_000, 20_000, updateCpuUs = 500, gapUs = 9_000) }
        val t = g.summary(1_000, 60f)
        assertTrue(t, t.contains("taking it from the decoder 8.0 / 8.0 / 8.0 (the thread's own processor time in it: median 0.5, 90 % under 0.5), drawing it"))
        assertTrue(t, t.contains("; 60 % of the pictures were already waiting when the thread finished the one before (under 1 ms between the two)"))
    }

    @Test fun readings_that_were_not_taken_are_left_out_of_the_processor_and_waiting_figures() {
        val g = GlStats()
        g.reset(0)
        repeat(10) { g.picture(8_000, 2_000, 2_000, 20_000) }        // the defaults: no processor time, no gap
        val t = g.summary(1_000, 60f)
        assertFalse(t, t.contains("processor time"))
        assertFalse(t, t.contains("already waiting"))
        // the first picture of a run has no gap: it is not counted as a rest
        val h = GlStats()
        h.reset(0)
        h.picture(8_000, 2_000, 2_000, 20_000, updateCpuUs = 100, gapUs = -1)
        h.picture(8_000, 2_000, 2_000, 20_000, updateCpuUs = 100, gapUs = 100)
        assertTrue(h.summary(1_000, 60f).contains("100 % of the pictures were already waiting"))
    }
}
