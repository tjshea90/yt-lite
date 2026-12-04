package app.ytlite.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The own renderer's ladder: which rung each mode is on, and when the automatic mode climbs (and when it does not). */
class GlPaceTest {
    /** the clock the player ticks the ladder with: time, pictures the player released, pictures the renderer took */
    private class Feed { var t = 0L; var released = 0.0; var drawn = 0.0 }

    /** the player releases [perSecond] pictures a second and the renderer draws [share] of them, for [seconds] s, ticked twice a second like the player's clock */
    private fun run(g: GlPace, f: Feed, share: Double, seconds: Int, perSecond: Double = 59.0, fps: Float = 60f, own: Boolean = true, playing: Boolean = true) {
        repeat(seconds * 2) {
            f.t += 500; f.released += perSecond / 2; f.drawn += perSecond / 2 * share
            g.tick(f.t, f.released.toLong(), f.drawn.toLong(), playing, fps, own)
        }
    }

    @Test fun every_mode_is_on_its_own_rung() {
        val g = GlPace()
        assertEquals("automatic starts on the first rung", GlPace.STAGE_LEAD, g.stage)
        assertEquals(32_000_000L, g.leadNs)
        assertFalse(g.boost)
        g.mode = GlPace.OFF
        assertEquals(GlPace.STAGE_PLAIN, g.stage); assertEquals(0L, g.leadNs); assertFalse(g.boost)
        g.mode = GlPace.LEAD
        assertEquals(GlPace.STAGE_LEAD, g.stage); assertEquals(32_000_000L, g.leadNs); assertFalse(g.boost)
        g.mode = GlPace.HOLD
        assertEquals(GlPace.STAGE_HOLD, g.stage); assertEquals(32_000_000L, g.leadNs); assertTrue(g.boost)
    }

    @Test fun only_fast_videos_on_the_own_renderer_are_candidates() {
        assertTrue(GlPace.eligible(60f, true))
        assertTrue(GlPace.eligible(50f, true))
        assertTrue(GlPace.eligible(59.94f, true))
        assertFalse("30 fps never", GlPace.eligible(30f, true))
        assertFalse("29.97 fps never", GlPace.eligible(29.97f, true))
        assertFalse("another picture never", GlPace.eligible(60f, false))
        val g = GlPace()
        assertFalse(g.halving(60f, true))
    }

    @Test fun automatic_stays_on_the_first_rung_while_the_renderer_keeps_up() {
        val g = GlPace(); val f = Feed()
        run(g, f, share = 0.97, seconds = 60)
        assertEquals(GlPace.STAGE_LEAD, g.stage)
        assertFalse(g.boost)
        assertFalse(g.history().contains("processor held high"))
    }

    @Test fun one_bad_window_is_not_enough_and_two_in_a_row_climb_to_the_second_rung() {
        val g = GlPace(); val f = Feed()
        run(g, f, share = 0.88, seconds = 3)      // the first window only starts the count
        run(g, f, share = 0.88, seconds = 3)      // the first judged window: one strike
        assertEquals(GlPace.STAGE_LEAD, g.stage)
        run(g, f, share = 0.88, seconds = 3)      // the second strike
        assertEquals(GlPace.STAGE_HOLD, g.stage)
        assertTrue(g.boost)
        assertTrue(g.history().contains("processor held high and the thread urgent"))
        assertTrue("the share is in the history", g.history().contains("88 %"))
    }

    @Test fun a_good_window_between_two_bad_ones_starts_the_count_again() {
        val g = GlPace(); val f = Feed()
        run(g, f, share = 0.88, seconds = 3)
        run(g, f, share = 0.88, seconds = 3)
        run(g, f, share = 0.99, seconds = 3)
        run(g, f, share = 0.88, seconds = 3)
        assertEquals(GlPace.STAGE_LEAD, g.stage)
    }

    @Test fun the_second_rung_is_given_a_window_to_take_hold_and_a_share_of_88_percent_is_not_halved() {
        val g = GlPace(); val f = Feed()
        run(g, f, share = 0.88, seconds = 9)
        assertEquals(GlPace.STAGE_HOLD, g.stage)
        run(g, f, share = 0.88, seconds = 60)
        assertEquals("under 93 % but over 80 %: not worth leaving out half of the pictures", GlPace.STAGE_HOLD, g.stage)
        assertFalse(g.halving(60f, true))
    }

    @Test fun under_80_percent_with_the_processor_held_leaves_every_second_picture_out() {
        val g = GlPace(); val f = Feed()
        run(g, f, share = 0.70, seconds = 9)
        assertEquals(GlPace.STAGE_HOLD, g.stage)
        run(g, f, share = 0.70, seconds = 3)      // the window in which the clock climbs: not judged
        assertEquals(GlPace.STAGE_HOLD, g.stage)
        run(g, f, share = 0.70, seconds = 6)      // two judged windows
        assertEquals(GlPace.STAGE_HALF, g.stage)
        assertTrue(g.halving(60f, true))
        assertFalse("a 30 fps video never", g.halving(30f, true))
        assertFalse("the processor is let go with half the work", g.boost)
        assertTrue(g.history().contains("every second picture"))
        run(g, f, share = 0.10, seconds = 30)
        assertEquals("the last rung stays", GlPace.STAGE_HALF, g.stage)
    }

    @Test fun the_forced_modes_never_climb() {
        val g = GlPace(); val f = Feed()
        g.mode = GlPace.LEAD
        run(g, f, share = 0.30, seconds = 60)
        assertEquals(GlPace.STAGE_LEAD, g.stage)
        g.mode = GlPace.HOLD
        run(g, f, share = 0.30, seconds = 60)
        assertEquals(GlPace.STAGE_HOLD, g.stage)
        g.mode = GlPace.OFF
        run(g, f, share = 0.30, seconds = 60)
        assertEquals(GlPace.STAGE_PLAIN, g.stage)
    }

    @Test fun a_pause_starts_the_window_again_and_a_window_with_few_pictures_says_nothing() {
        val g = GlPace(); val f = Feed()
        run(g, f, share = 0.88, seconds = 3)
        run(g, f, share = 0.88, seconds = 2)
        run(g, f, share = 0.88, seconds = 4, playing = false)   // a pause in the middle of the second window
        run(g, f, share = 0.88, seconds = 3)                    // starts again
        run(g, f, share = 0.88, seconds = 2)
        assertEquals("no two judged windows in a row yet", GlPace.STAGE_LEAD, g.stage)
        // a stall: the player released next to nothing for a while
        val h = GlPace(); val e = Feed()
        run(h, e, share = 0.88, seconds = 3)
        run(h, e, share = 0.0, seconds = 12, perSecond = 3.0)
        assertEquals(GlPace.STAGE_LEAD, h.stage)
    }

    @Test fun counters_that_go_back_start_the_window_again() {
        val g = GlPace(); val f = Feed()
        run(g, f, share = 0.88, seconds = 6)          // one strike on the way
        f.released = 0.0; f.drawn = 0.0               // a new decoder, new counters
        run(g, f, share = 0.88, seconds = 3)          // restarts the window
        run(g, f, share = 0.88, seconds = 3)          // one strike again: not two
        assertEquals(GlPace.STAGE_LEAD, g.stage)
    }

    @Test fun a_video_under_the_least_frame_rate_or_on_another_picture_is_never_judged() {
        val g = GlPace(); val f = Feed()
        run(g, f, share = 0.10, seconds = 60, fps = 30f)
        run(g, f, share = 0.10, seconds = 60, own = false)
        assertEquals(GlPace.STAGE_LEAD, g.stage)
    }

    @Test fun reset_goes_back_to_the_first_rung() {
        val g = GlPace(); val f = Feed()
        run(g, f, share = 0.5, seconds = 9)
        assertEquals(GlPace.STAGE_HOLD, g.stage)
        g.reset()
        assertEquals(GlPace.STAGE_LEAD, g.stage)
        assertFalse(g.history().contains("processor"))
    }

    @Test fun the_history_names_the_mode_and_the_lead() {
        val g = GlPace()
        assertTrue(g.history().contains("32 ms"))
        g.mode = GlPace.OFF
        assertTrue(g.history().contains("pacing off"))
    }
}
