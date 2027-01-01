package app.ytlite.ui

import app.ytlite.engine.Caption
import app.ytlite.engine.Stream
import app.ytlite.ui.Waits.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** M39: the player's waits told apart, and what a video loaded again by itself keeps */
class WaitsTest {
    private fun Waits.say(k: Kind, now: Long) = of(k, now).let { Triple(it.times, it.ms, it.longestMs) }

    @Test fun a_start_a_jump_and_a_stop_are_counted_apart() {
        val w = Waits()
        w.load(1_000, play = true); w.buffering(1_010, 0); w.end(1_800)
        w.buffering(20_000, 150); w.end(23_000)
        w.jump(30_000); w.buffering(30_001, 0); w.end(30_400)
        w.buffering(50_000, 90); w.end(51_000)
        assertEquals(Triple(1, 800L, 800L), w.say(Kind.START, 60_000))
        assertEquals(Triple(1, 400L, 400L), w.say(Kind.JUMP, 60_000))
        assertEquals(Triple(2, 4_000L, 3_000L), w.say(Kind.STOP, 60_000))
        assertEquals("start 800 ms; after a jump 1 (400 ms in all, the longest 400 ms); stopped to load 2 (4000 ms in all, the longest 3000 ms), 90 ms loaded when the last stop began", w.line(60_000))
    }
    @Test fun a_pause_ends_the_count_and_a_wait_while_paused_is_none() {
        val w = Waits()
        w.load(1_000, true); w.end(1_100)
        w.buffering(2_000, 0); w.wants(3_000, false); w.wants(9_000, true); w.end(10_000)
        assertEquals(Triple(1, 2_000L, 2_000L), w.say(Kind.STOP, 20_000))
        w.wants(20_000, false); w.jump(21_000); w.end(22_000)
        assertEquals(0, w.of(Kind.JUMP, 23_000).times)
    }
    @Test fun a_wait_that_goes_on_is_in_the_sums() {
        val w = Waits(); w.load(1_000, true); w.end(1_100); w.buffering(5_000, 0)
        assertEquals(Triple(1, 700L, 700L), w.say(Kind.STOP, 5_700))
    }
    @Test fun a_lost_connection_is_one_stop_and_a_jump_turns_it_into_a_jump() {
        val w = Waits(); w.load(1_000, true); w.end(1_100)
        w.buffering(5_000, 0); w.lost(6_000); w.buffering(7_000, 0); w.end(9_000)
        assertEquals(Triple(1, 4_000L, 4_000L), w.say(Kind.STOP, 9_000))
        w.buffering(10_000, 0); w.jump(11_000); w.jump(11_500); w.end(12_000)
        assertEquals(Triple(2, 5_000L, 4_000L), w.say(Kind.STOP, 20_000))
        assertEquals(Triple(1, 1_000L, 1_000L), w.say(Kind.JUMP, 20_000))
    }
    @Test fun other_captions_are_no_stop_and_another_video_starts_from_nothing() {
        val w = Waits(); w.load(1_000, true); w.end(1_100); w.rebuilt(5_000); w.buffering(5_001, 0); w.end(5_500)
        assertEquals(0, w.of(Kind.STOP, 6_000).times)
        w.load(7_000, false)
        assertEquals("", w.line(8_000))
    }

    private fun stream(vararg c: Caption) = Stream("id", "t", "a", "c", 600, 0, "", emptyList(), false, null, emptyList(), emptyList(), c.toList(), 0L, "x")

    @Test fun what_was_chosen_since_survives_a_reconnect() {
        val old = Caption("en", "English", "http://old/en", false)
        val auto = Caption("en", "English (auto)", "http://new/auto", true)
        val new = Caption("en", "English", "http://new/en", false)
        val o = PlayOptions(startMs = 5, speed = 1f, loop = false, quality = 720, title = "T", standbyCaption = old)
        val a = againOptions(o, stream(auto, new), 90_000, true, 1.5f, true, old, "nl", old, "nl")
        assertEquals(90_000, a.startMs); assertEquals(1.5f, a.speed); assertTrue(a.loop)
        assertEquals(new, a.captions); assertEquals("nl", a.captionLang); assertNull(a.standbyCaption)
        assertEquals("T", a.title); assertEquals(720, a.quality)
        val off = againOptions(o, stream(auto), 0, false, 1f, false, null, null, old, "nl")
        assertNull(off.captions); assertEquals(auto, off.standbyCaption); assertEquals("nl", off.standbyTranslate)
        assertEquals("a track that is gone stays as it was", old, againOptions(o, stream(), 0, true, 1f, false, old, null, null, null).captions)
    }
}
