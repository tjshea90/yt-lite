package app.ytlite.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every second picture of a 60 fps video on the TextureView: which pictures, and when the automatic mode switches on. */
class HalfRateTest {
    @Test fun every_second_picture_by_its_number_is_left_out_with_even_gaps() {
        val fps = 60f
        val us = { n: Int -> (n * 1_000_000.0 / fps).toLong() }
        val out = (0 until 12).map { HalfRate.leaveOut(us(it), fps) }
        assertEquals(listOf(false, true, false, true, false, true, false, true, false, true, false, true), out)
    }

    @Test fun the_small_jitter_of_the_time_stamps_does_not_change_the_choice() {
        // 59.94 fps: 16 683 us a picture; stamps a few hundred microseconds off still round to the same picture number
        val fps = 59.94f
        for (n in 0 until 40) {
            val exact = (n * 1_000_000.0 / fps).toLong()
            assertEquals("picture $n", n % 2 == 1, HalfRate.leaveOut(exact + 300, fps))
            assertEquals("picture $n", n % 2 == 1, HalfRate.leaveOut(exact - 300, fps))
        }
    }

    @Test fun a_video_without_a_frame_rate_loses_nothing() {
        assertFalse(HalfRate.leaveOut(1_000_000L, 0f))
        assertFalse(HalfRate.leaveOut(1_000_000L, -1f))
    }

    @Test fun only_fast_videos_on_a_texture_view_are_candidates() {
        assertTrue(HalfRate.eligible(60f, true))
        assertTrue(HalfRate.eligible(50f, true))
        assertTrue(HalfRate.eligible(59.94f, true))
        assertFalse("30 fps never", HalfRate.eligible(30f, true))
        assertFalse("29.97 fps never", HalfRate.eligible(29.97f, true))
        assertFalse("a SurfaceView never", HalfRate.eligible(60f, false))
    }

    @Test fun on_and_off_do_not_look_at_the_screen() {
        val h = HalfRate()
        h.mode = HalfRate.ON
        assertTrue(h.wants(60f, true))
        assertFalse(h.wants(30f, true))
        assertFalse(h.wants(60f, false))
        h.mode = HalfRate.OFF
        assertFalse(h.wants(60f, true))
    }

    /** the window draws [fps] frames a second for [seconds] seconds, ticked twice a second like the player's clock */
    private fun run(h: HalfRate, drawn: Double, seconds: Int, startMs: Long = 0, startFrames: Long = 0, fps: Float = 60f): Pair<Long, Long> {
        var frames = startFrames.toDouble()
        var t = startMs
        repeat(seconds * 2) { t += 500; frames += drawn / 2; h.tick(t, frames.toLong(), true, fps, true) }
        return t to frames.toLong()
    }

    @Test fun automatic_stays_off_while_the_screen_keeps_up() {
        val h = HalfRate()
        run(h, drawn = 58.0, seconds = 30)
        assertFalse(h.active)
        assertFalse(h.wants(60f, true))
    }

    @Test fun automatic_holds_the_processor_after_two_slow_windows_in_a_row() {
        val h = HalfRate()
        // the 1.5.0 report: 36 a second for a 60 fps video; the first 3 s window is the baseline, so the first step comes after 3 + 3 + 3 s
        val (t, f) = run(h, drawn = 36.0, seconds = 5)
        assertFalse("not yet: one slow window is not two", h.boost)
        run(h, drawn = 36.0, seconds = 5, startMs = t, startFrames = f)
        assertTrue(h.boost)
        assertFalse("the processor comes first: no picture is left out yet", h.active)
        assertFalse(h.wants(60f, true))
        assertTrue(h.history().contains("processor held high"))
    }

    @Test fun a_processor_hold_that_works_is_kept_and_nothing_is_left_out() {
        val h = HalfRate()
        var (t, f) = run(h, drawn = 36.0, seconds = 10)
        assertTrue(h.boost)
        // with the processor held the window draws 58 a second
        run(h, drawn = 58.0, seconds = 30, startMs = t, startFrames = f)
        assertTrue(h.boost)
        assertFalse(h.active)
    }

    @Test fun a_processor_hold_that_does_not_help_gives_way_to_every_second_picture_and_stays_so() {
        val h = HalfRate()
        var (t, f) = run(h, drawn = 36.0, seconds = 10)
        assertTrue(h.boost)
        val r = run(h, drawn = 38.0, seconds = 10, startMs = t, startFrames = f)
        assertTrue(h.active)
        assertFalse("the hold is let go when it did not help", h.boost)
        assertTrue(h.wants(60f, true))
        assertTrue(h.history().contains("every second picture"))
        // it stays on for this video even when the window then draws 30 a second (that is the point of it)
        run(h, drawn = 30.0, seconds = 10, startMs = r.first, startFrames = r.second)
        assertTrue(h.active)
    }

    @Test fun the_hold_gets_a_window_to_take_hold_before_it_is_judged() {
        val h = HalfRate()
        // the hold starts at 6.5 s (baseline 0.5 s, windows end 3.5 and 6.5 s); the window ending at 9.5 s is the clock climbing, the one at 12.5 s decides
        var r = run(h, drawn = 36.0, seconds = 7)
        assertTrue(h.boost)
        r = run(h, drawn = 36.0, seconds = 3, startMs = r.first, startFrames = r.second)   // a slow window while the clock climbs
        assertFalse(h.active)
        r = run(h, drawn = 58.0, seconds = 6, startMs = r.first, startFrames = r.second)   // then fast ones
        assertFalse(h.active)
        assertTrue(h.boost)
    }

    @Test fun the_off_mode_may_hold_the_processor_but_never_leaves_a_picture_out() {
        val h = HalfRate()
        h.mode = HalfRate.OFF
        run(h, drawn = 30.0, seconds = 40)
        assertTrue(h.boost)
        assertFalse(h.active)
        assertFalse(h.wants(60f, true))
    }

    @Test fun one_slow_window_between_good_ones_is_forgiven() {
        val h = HalfRate()
        var (t, f) = run(h, drawn = 58.0, seconds = 6)
        run(h, drawn = 30.0, seconds = 3, startMs = t, startFrames = f).also { t = it.first; f = it.second }
        run(h, drawn = 58.0, seconds = 6, startMs = t, startFrames = f)
        assertFalse(h.active)
    }

    @Test fun a_pause_starts_the_count_again_and_a_new_video_starts_it_over() {
        val h = HalfRate()
        var t = 0L; var f = 0L
        repeat(5) {
            val r = run(h, drawn = 36.0, seconds = 4, startMs = t, startFrames = f); t = r.first; f = r.second
            h.tick(t, f, false, 60f, true)   // paused or loading: the count is dropped
        }
        assertFalse("never two slow windows in a row without a break", h.active)
        run(h, drawn = 36.0, seconds = 12, startMs = t, startFrames = f)
        assertTrue("two slow windows in a row, once uninterrupted, take the first step", h.boost)
        h.reset()
        assertFalse(h.boost)
        assertFalse(h.active)
        assertEquals("", h.history())
    }

    @Test fun a_pause_while_the_hold_is_on_makes_it_settle_again() {
        val h = HalfRate()
        var r = run(h, drawn = 36.0, seconds = 7)
        assertTrue(h.boost)
        r = run(h, drawn = 36.0, seconds = 3, startMs = r.first, startFrames = r.second)    // the window at 9.5 s: the clock climbing
        h.tick(r.first, r.second, false, 60f, true)                                          // paused: the hold is let go
        // after the pause the first slow window is the clock climbing again: it must not end the hold
        run(h, drawn = 36.0, seconds = 4, startMs = r.first, startFrames = r.second)
        assertFalse(h.active)
        assertTrue(h.boost)
    }

    @Test fun the_on_mode_is_half_from_the_start_and_says_so() {
        val h = HalfRate()
        h.mode = HalfRate.ON
        assertTrue(h.wants(60f, true))
        assertEquals("every second picture from the start (Settings)", h.history())
    }

    @Test fun a_slow_video_a_surface_view_or_the_off_mode_never_switch_it_on() {
        for (case in 0..2) {
            val h = HalfRate()
            var t = 0L; var f = 0.0
            repeat(40) {
                t += 500; f += 10
                when (case) {
                    0 -> h.tick(t, f.toLong(), true, 30f, true)
                    1 -> h.tick(t, f.toLong(), true, 60f, false)
                    else -> { h.mode = HalfRate.OFF; h.tick(t, f.toLong(), true, 60f, true) }
                }
            }
            assertFalse("case $case", h.active)
            if (case != 2) assertFalse("case $case", h.boost)
        }
    }
}
