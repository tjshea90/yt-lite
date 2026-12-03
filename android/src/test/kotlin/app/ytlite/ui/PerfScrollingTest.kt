package app.ytlite.ui

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two scrolling loops of the performance test, on a list that is only a position between 0 and its end. */
class PerfScrollingTest {
    private class FakeList(val end: Float) {
        var pos = 0f
        val asked = mutableListOf<Float>()
        fun by(px: Float): Float { asked += px; val n = (pos + px).coerceIn(0f, end); val got = n - pos; pos = n; return got }
    }

    /** a clock that moves one 60 Hz frame each time a frame is run, or [jump] ns at frame number [at] (the app stood still for a moment) */
    private class FakeClock(val at: Int = -1, val jump: Long = 0) {
        var t = 0L; var n = 0
        fun next(): Long { n++; t += if (n == at) jump else 16_000_000L; return t }
    }

    @Test fun a_slow_scroll_goes_on_for_its_time_and_turns_at_the_ends() {
        val l = FakeList(1000f); val c = FakeClock(); val dirs = mutableListOf<Boolean>()
        runBlocking { PerfScrolling.slow(10_000, 400f, inFrame = { body -> body(c.next()) }, by = { l.by(it) }, turned = { dirs += it }) }
        assertEquals("it starts down the page", true, dirs.first())
        assertTrue("a thousand pixels at 400 a second: turned at the bottom and the top, got $dirs", dirs.size >= 4)
        assertTrue("always the other way: $dirs", dirs.zipWithNext().all { it.first != it.second })
        assertTrue("ran its 10 s: ${c.t}", c.t >= 10_000_000_000L && c.t < 10_100_000_000L)
        assertTrue("in range", l.pos in 0f..1000f)
    }

    @Test fun the_list_is_moved_inside_the_frame_and_not_between_frames() {
        val l = FakeList(1_000_000f); val c = FakeClock(); var inside = false; var outside = 0; var frames = 0
        runBlocking {
            PerfScrolling.slow(2_000, 400f, inFrame = { body -> inside = true; frames++; body(c.next()); inside = false }, by = { if (!inside) outside++; l.by(it) }, turned = {})
        }
        assertTrue("some frames ran: $frames", frames > 100)
        assertEquals("every step happened inside a frame's own callback", 0, outside)
        assertTrue("and the list moved: ${l.pos}", l.pos > 700f)
    }

    @Test fun a_long_list_is_scrolled_one_way_without_a_turn() {
        val l = FakeList(1_000_000f); val c = FakeClock(); val dirs = mutableListOf<Boolean>()
        runBlocking { PerfScrolling.slow(5_000, 400f, inFrame = { body -> body(c.next()) }, by = { l.by(it) }, turned = { dirs += it }) }
        assertEquals(listOf(true), dirs)
        assertEquals("about 400 px a second for 5 s", 2000f, l.pos, 60f)
    }

    @Test fun a_pause_of_the_whole_app_is_not_one_huge_jump() {
        val l = FakeList(1_000_000f); val c = FakeClock(at = 40, jump = 5_000_000_000L)
        runBlocking { PerfScrolling.slow(20_000, 400f, inFrame = { body -> body(c.next()) }, by = { l.by(it) }, turned = {}) }
        // the 5 s gap counts as 0.1 s of scrolling (40 px at 400 px/s), where an ordinary frame is 6.4 px
        assertEquals(40f, l.asked.max(), 0.01f)
    }

    @Test fun flicks_go_down_and_turn_up_where_the_list_ends() {
        val l = FakeList(10_000f); val dirs = mutableListOf<Boolean>(); var pauses = 0
        runBlocking {
            PerfScrolling.flicks(5, distance = { 3000f }, canForward = { l.pos < l.end }, flick = { px -> l.by(px) }, pause = { pauses++ }, turned = { dirs += it })
        }
        assertEquals(listOf(true, true, true, true, false), dirs)
        assertEquals(5, pauses)
        assertEquals(7000f, l.pos, 0.01f)
    }
}
