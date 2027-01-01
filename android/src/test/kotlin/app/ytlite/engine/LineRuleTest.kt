package app.ytlite.engine

import app.ytlite.engine.LineRule.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** M39: when a video that starts at the quality of Settings gives way to the line, and comes back */
class LineRuleTest {
    private val sizes = listOf(Size(720, 2_500_000), Size(480, 1_200_000), Size(360, 700_000), Size(240, 300_000), Size(144, 120_000))
    private fun pick(now: Int, ahead: Double, line: Long, since: Long = 60_000, share: Double = 1.0, speed: Float = 1f, s: List<Size> = sizes) = LineRule.pick(s, now, ahead, since, line, share, speed)

    @Test fun it_stays_while_nothing_is_measured() = assertEquals(0, pick(0, 0.0, 0))
    @Test fun it_stays_on_a_good_line_however_little_is_loaded() = assertEquals(0, pick(0, 0.0, 20_000_000))
    @Test fun a_weak_line_lowers_it_as_far_as_needed_at_once() {
        assertEquals(1, pick(0, 10.0, 2_000_000))
        assertEquals(3, pick(0, 10.0, 700_000))
        assertEquals("nothing is low enough: the lowest", 4, pick(0, 10.0, 100_000))
    }
    @Test fun with_enough_loaded_a_short_dip_changes_nothing() = assertEquals(0, pick(0, 40.0, 2_000_000))
    @Test fun a_line_so_weak_that_the_next_piece_would_come_too_late_lowers_it_even_then() = assertEquals(4, pick(0, 40.0, 300_000))
    @Test fun it_comes_back_one_step_at_a_time_with_room_to_spare() {
        assertEquals(1, pick(2, 25.0, 20_000_000))
        assertEquals("too little loaded", 2, pick(2, 15.0, 20_000_000))
        assertEquals("changed a moment ago", 2, pick(2, 25.0, 20_000_000, since = 5_000))
        assertEquals("no room to spare", 1, pick(1, 25.0, 3_000_000))
    }
    @Test fun what_the_pieces_really_take_counts() {
        assertEquals("a still picture at half its stated bitrate fits", 0, pick(0, 10.0, 2_000_000, share = 0.5))
        assertEquals("twice as fast needs twice the line", 1, pick(0, 10.0, 4_000_000, speed = 2f))
    }
    @Test fun a_height_whose_pieces_do_not_join_on_is_passed_over() {
        val s = listOf(Size(720, 2_500_000), Size(480, 1_200_000, fits = false), Size(360, 700_000))
        assertEquals(2, pick(0, 10.0, 2_000_000, s = s))
        assertEquals(0, pick(2, 30.0, 20_000_000, s = s))
        assertEquals(2, pick(1, 30.0, 0, s = s))
        assertEquals("none joins on: as it is", 0, pick(0, 1.0, 1000, s = listOf(Size(720, 1, false), Size(480, 1, false))))
    }

    @Test fun a_piece_that_comes_too_late_is_given_up_for_a_smaller_one() {
        val total = 1_600_000L; val lowest = 2_300_000.0                                   // 5 s of 720p, and of 240p with its sound
        assertTrue("0.6 Mbit/s: 19 s to go, 12 loaded", LineRule.giveUp(2.5, 187_500, total, 12.0, lowest))
        assertEquals("30 s loaded: it comes in time", false, LineRule.giveUp(2.5, 187_500, total, 30.0, lowest))
        assertEquals("nearly there", false, LineRule.giveUp(18.0, 1_350_000, total, 1.0, lowest))
        assertEquals("a good line", false, LineRule.giveUp(2.0, 1_500_000, total, 0.0, lowest))
        assertEquals("too early to say", false, LineRule.giveUp(1.0, 10_000, total, 0.0, lowest))
        assertEquals("nothing comes at all: a smaller one would not either", false, LineRule.giveUp(9.0, 0, total, 0.0, lowest))
        assertEquals("the size is not known", false, LineRule.giveUp(9.0, 10_000, -1, 0.0, lowest))
    }

    /** two minutes on a line that gives [line](second): how long the player stood still. Pieces of 5 s, one at a time, 60 s ahead at most */
    private fun play(rule: Boolean, line: (Int) -> Long): Double {
        var t = 0.0; var ahead = 0.0; var now = 0; var changed = -100.0; var stood = 0.0; var loaded = 0; var measured = 0L
        var started = false
        while (loaded < 60) {
            if (rule) { val n = pick(now, ahead, measured, ((t - changed) * 1000).toLong()); if (n != now) { now = n; changed = t } }
            val bits = (sizes[now].bitrate + 160_000) * 5.0
            val real = line(t.toInt())
            val d = bits / real
            if (started) { stood += maxOf(0.0, d - ahead); ahead = maxOf(0.0, ahead - d) }
            t += d; ahead += 5; loaded++; started = true
            measured = if (measured == 0L) real else (measured + real) / 2
            if (ahead > 55) { t += ahead - 55; ahead = 55.0 }
        }
        return stood
    }

    @Test fun a_hotspot_that_gets_weak_for_three_minutes_no_longer_stops_the_video() {
        val line = { s: Int -> if (s in 40..220) 900_000L else 15_000_000L }
        val before = play(false, line); val after = play(true, line)
        assertTrue("fixed quality stood still for $before s", before > 5)
        assertTrue("with the rule $after s", after < 1)
    }
    @Test fun a_line_that_is_weak_from_the_start_stops_it_less() {
        val line = { _: Int -> 1_500_000L }
        assertTrue(play(false, line) > 60)
        assertTrue("" + play(true, line), play(true, line) < 10)
    }
}
