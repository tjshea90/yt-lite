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
    private fun run(g: GlPace, f: Feed, share: Double, seconds: Double, perSecond: Double = 59.0, fps: Float = 60f, own: Boolean = true, playing: Boolean = true) {
        repeat((seconds * 2).toInt()) {
            f.t += 500; f.released += perSecond / 2; f.drawn += perSecond / 2 * share
            g.tick(f.t, f.released.toLong(), f.drawn.toLong(), playing, fps, own)
        }
    }

    /** one tick, which only starts the first window: after it, every [window] is judged at its last tick */
    private fun prime(g: GlPace, f: Feed) = run(g, f, share = 1.0, seconds = 0.5)

    /** one window of 3 s at the given share (six ticks), judged at the last one when [prime] came first */
    private fun window(g: GlPace, f: Feed, share: Double, playing: Boolean = true) = run(g, f, share, seconds = 3.0, playing = playing)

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
        assertFalse(GlPace().halving(60f, true))
    }

    @Test fun automatic_stays_on_the_first_rung_while_the_renderer_keeps_up() {
        val g = GlPace(); val f = Feed()
        prime(g, f)
        repeat(20) { window(g, f, share = 0.97) }
        assertEquals(GlPace.STAGE_LEAD, g.stage)
        assertFalse(g.boost)
        assertFalse(g.history().contains("processor held high"))
    }

    @Test fun one_bad_window_is_not_enough_and_two_in_a_row_climb_to_the_second_rung() {
        val g = GlPace(); val f = Feed()
        prime(g, f)
        window(g, f, share = 0.88)
        assertEquals("one strike", GlPace.STAGE_LEAD, g.stage)
        window(g, f, share = 0.88)
        assertEquals(GlPace.STAGE_HOLD, g.stage)
        assertTrue(g.boost)
        assertTrue(g.history().contains("processor held high and the thread urgent"))
        assertTrue("the share is in the history", g.history().contains("88 %"))
    }

    @Test fun a_good_window_between_two_bad_ones_starts_the_count_again() {
        val g = GlPace(); val f = Feed()
        prime(g, f)
        window(g, f, share = 0.88)
        window(g, f, share = 0.99)
        window(g, f, share = 0.88)
        assertEquals(GlPace.STAGE_LEAD, g.stage)
    }

    @Test fun the_second_rung_is_given_a_window_to_take_hold_and_a_share_of_88_percent_is_not_halved() {
        val g = GlPace(); val f = Feed()
        prime(g, f)
        repeat(2) { window(g, f, share = 0.88) }
        assertEquals(GlPace.STAGE_HOLD, g.stage)
        repeat(20) { window(g, f, share = 0.88) }
        assertEquals("under 93 % but over 80 %: not worth leaving out half of the pictures", GlPace.STAGE_HOLD, g.stage)
        assertFalse(g.halving(60f, true))
    }

    @Test fun under_80_percent_with_the_processor_held_leaves_every_second_picture_out() {
        val g = GlPace(); val f = Feed()
        prime(g, f)
        repeat(2) { window(g, f, share = 0.70) }
        assertEquals(GlPace.STAGE_HOLD, g.stage)
        window(g, f, share = 0.70)      // the window in which the clock climbs: not judged
        assertEquals(GlPace.STAGE_HOLD, g.stage)
        window(g, f, share = 0.70)      // the first judged window: one strike
        assertEquals(GlPace.STAGE_HOLD, g.stage)
        window(g, f, share = 0.70)      // the second
        assertEquals(GlPace.STAGE_HALF, g.stage)
        assertTrue(g.halving(60f, true))
        assertFalse("a 30 fps video never", g.halving(30f, true))
        assertFalse("the processor is let go with half the work", g.boost)
        assertTrue(g.history().contains("every second picture"))
        repeat(10) { window(g, f, share = 0.10) }
        assertEquals("the last rung stays", GlPace.STAGE_HALF, g.stage)
    }

    @Test fun the_forced_modes_never_climb() {
        val g = GlPace(); val f = Feed()
        prime(g, f)
        g.mode = GlPace.LEAD
        repeat(10) { window(g, f, share = 0.30) }
        assertEquals(GlPace.STAGE_LEAD, g.stage)
        g.mode = GlPace.HOLD
        repeat(10) { window(g, f, share = 0.30) }
        assertEquals(GlPace.STAGE_HOLD, g.stage)
        g.mode = GlPace.OFF
        repeat(10) { window(g, f, share = 0.30) }
        assertEquals(GlPace.STAGE_PLAIN, g.stage)
        assertFalse(g.halving(60f, true))
    }

    @Test fun a_pause_starts_the_window_again() {
        val g = GlPace(); val f = Feed()
        prime(g, f)
        window(g, f, share = 0.88)                       // one strike
        window(g, f, share = 0.88, playing = false)      // a pause: the count and the window start again
        window(g, f, share = 0.88)                       // only starts a window
        window(g, f, share = 0.88)                       // one strike, not two
        assertEquals(GlPace.STAGE_LEAD, g.stage)
        window(g, f, share = 0.88)
        assertEquals(GlPace.STAGE_HOLD, g.stage)
    }

    @Test fun a_window_with_few_pictures_says_nothing() {
        val g = GlPace(); val f = Feed()
        prime(g, f)
        window(g, f, share = 0.88)                       // one strike
        repeat(4) { run(g, f, share = 0.0, seconds = 3.0, perSecond = 3.0) }       // a stall: next to nothing released
        window(g, f, share = 0.88)                       // one strike again, not two
        assertEquals(GlPace.STAGE_LEAD, g.stage)
    }

    @Test fun counters_that_go_back_start_the_window_again() {
        val g = GlPace(); val f = Feed()
        prime(g, f)
        window(g, f, share = 0.88)                       // one strike
        f.released = 0.0; f.drawn = 0.0                  // a new decoder, new counters
        window(g, f, share = 0.88)                       // restarts the window
        window(g, f, share = 0.88)                       // one strike again: not two
        assertEquals(GlPace.STAGE_LEAD, g.stage)
    }

    @Test fun a_video_under_the_least_frame_rate_or_on_another_picture_is_never_judged() {
        val g = GlPace(); val f = Feed()
        run(g, f, share = 0.10, seconds = 60.0, fps = 30f)
        run(g, f, share = 0.10, seconds = 60.0, own = false)
        assertEquals(GlPace.STAGE_LEAD, g.stage)
    }

    @Test fun reset_goes_back_to_the_first_rung() {
        val g = GlPace(); val f = Feed()
        prime(g, f)
        repeat(2) { window(g, f, share = 0.5) }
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
