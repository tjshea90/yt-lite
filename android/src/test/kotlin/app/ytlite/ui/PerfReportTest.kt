package app.ytlite.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the performance test's report says (PerfReport.kt): the numbers it is made from are checked here, the driver that collects them is not (no tablet). */
class PerfReportTest {
    private fun video(rendered: Int, dropped: Int, stalls: Int = 0, stallMs: Long = 0, earlyMs: Int = 8) = PlaybackStats(
        videoId = "abcdefghijk", decoder = "OMX.MTK.VIDEO.DECODER.AVC", format = "avc1 1280x720 at 60 fps, 3000 kbit/s", firstPictureAt = 5,
        stalls = stalls, stallMs = stallMs, rendered = rendered, dropped = dropped, maxDroppedInARow = 4,
        earlyUsTotal = (rendered + dropped) * earlyMs * 1000L, earlyCount = rendered + dropped,
    )

    @Test fun percent_is_plain_digits_with_one_decimal() {
        assertEquals("33.3", PerfReport.percent(1, 3))
        assertEquals("0.7", PerfReport.percent(7, 1000))
        assertEquals("100.0", PerfReport.percent(5, 5))
        assertEquals("0.0", PerfReport.percent(0, 0))
        assertEquals("0.0", PerfReport.percent(3, 0))
    }

    @Test fun a_window_that_drew_nothing_says_so() {
        assertEquals(listOf("The window drew no frames (nothing on the screen changed)."), PerfReport.frameLines(FrameTimes()))
    }

    @Test fun late_frames_come_with_their_step_and_the_slowest() {
        val lines = PerfReport.frameLines(
            FrameTimes(frames = 100, avgMs = 12, late = 5, over33 = 2, over100 = 1, over700 = 0, steps = listOf("layout" to 3L, "GPU commands" to 2L), worst = listOf(120L to "layout")),
        )
        assertEquals("The window drew 100 frames, 12 ms on average. Late (over 17 ms): 5 = 5.0 %; over 33 ms 2, over 100 ms 1, over 700 ms 0.", lines[0])
        assertEquals("  The step that took longest in the late frames: layout (3), GPU commands (2)", lines[1])
        assertEquals("  Slowest frames: 120 ms (layout)", lines[2])
        // no late frames: no step lines
        assertEquals(1, PerfReport.frameLines(FrameTimes(frames = 10, avgMs = 5)).size)
    }

    @Test fun video_lines_tell_the_picture_the_stalls_and_the_drops() {
        val p = PerfPhase("Video B", 45, video = video(rendered = 2700, dropped = 30), videoId = "abcdefghijk", firstPictureMs = 1500)
        val lines = PerfReport.videoLines(p)
        assertEquals("Played: avc1 1280x720 at 60 fps, 3000 kbit/s; decoder OMX.MTK.VIDEO.DECODER.AVC.", lines[0])
        assertEquals("First picture 1.5 s after opening the video.", lines[1])
        assertEquals("Stalls to buffer: 0.", lines[2])
        assertEquals("Dropped frames: 30 of 2730 = 1.0 %, at most 4 in a row; 0 skipped by the decoder.", lines[3])
        assertEquals("Frames were ready +8 ms ahead of their time on average (near 0 or below: the decoder is struggling).", lines[4])
        // a part that did not open the video has no first-picture line; one where none came says so
        assertFalse(PerfReport.videoLines(p.copy(firstPictureMs = null)).any { it.startsWith("First picture") || it.startsWith("No picture") })
        assertEquals("No picture came.", PerfReport.videoLines(p.copy(firstPictureMs = -1))[1])
        assertEquals("The player could not say how it did.", PerfReport.videoLines(PerfPhase("x", 1, videoId = "abcdefghijk"))[0])
    }

    @Test fun the_player_counters_of_a_part_are_the_difference_of_two_readings() {
        val before = video(rendered = 1000, dropped = 10, stalls = 1, stallMs = 400, earlyMs = 10)
        val after = before.copy(
            rendered = 2000, dropped = 30, stalls = 3, stallMs = 1400, skipped = 2, maxDroppedInARow = 9,
            earlyUsTotal = before.earlyUsTotal + 1000L * 4000, earlyCount = before.earlyCount + 1000,
        )
        val d = after.since(before)
        assertEquals(1000, d.rendered); assertEquals(20, d.dropped); assertEquals(2, d.stalls); assertEquals(1000L, d.stallMs); assertEquals(2, d.skipped)
        // the longest run is a maximum since the video was loaded, not a difference: for a part it is bounded by what the part dropped
        assertEquals(9, d.maxDroppedInARow)
        assertEquals("a part that dropped 3 frames cannot have a run of 9", 3, before.copy(dropped = before.dropped + 3, maxDroppedInARow = 9).since(before).maxDroppedInARow)
        assertEquals("a part that dropped none has no run", 0, before.copy(maxDroppedInARow = 9).since(before).maxDroppedInARow)
        assertEquals(4.0, d.meanEarlyMs!!, 0.001)
        assertEquals(after, after.since(null))
        assertNull(PlaybackStats().meanEarlyMs)
    }

    @Test fun a_quiet_run_says_nothing_stood_out() {
        val ok = listOf(
            PerfPhase("Scrolling", 15, frames = FrameTimes(frames = 900, avgMs = 9, late = 20)),
            PerfPhase("Video", 45, video = video(2700, 5), videoId = "abcdefghijk", firstPictureMs = 1200),
        )
        val v = PerfReport.verdict(ok)
        assertEquals(1, v.size)
        assertTrue(v[0], v[0].startsWith("Nothing stood out"))
    }

    @Test fun what_is_wrong_is_named_with_its_part() {
        val phases = listOf(
            PerfPhase("Scrolling slowly", 15, frames = FrameTimes(frames = 200, avgMs = 30, late = 60, steps = listOf("layout" to 40L))),
            PerfPhase("Few frames", 10, frames = FrameTimes(frames = 5, avgMs = 30, late = 5)),
            PerfPhase("Video B", 45, video = video(2600, 100, stalls = 2, stallMs = 3000), videoId = "abcdefghijk", firstPictureMs = 6200, config = "default settings"),
            PerfPhase("Video C", 45, video = null, videoId = "abcdefghijk", firstPictureMs = -1),
        )
        val v = PerfReport.verdict(phases)
        assertTrue(v.toString(), v.contains("Scrolling slowly: 30 % of the frames were late, most often slowest in: layout."))
        assertFalse("under 30 frames is no basis", v.any { it.startsWith("Few frames") })
        assertTrue(v.toString(), v.contains("Video B [default settings]: 3.7 % of the frames were dropped."))
        assertTrue(v.toString(), v.any { it.startsWith("Video B [default settings]: stopped to buffer 2 time(s), 3000 ms in all") })
        assertTrue(v.toString(), v.contains("Video B [default settings]: the first picture took 6.2 s."))
        assertTrue(v.toString(), v.contains("Video C: no picture came."))
    }

    @Test fun the_same_video_under_each_setting_is_compared() {
        val a = PerfPhase("Video B", 45, video = video(2650, 50), videoId = "abcdefghijk", config = "default settings")
        val b = PerfPhase("Video B", 45, video = video(2695, 5), videoId = "abcdefghijk", config = "Smoother video decoding ON")
        val v = PerfReport.verdict(listOf(a, b))
        val line = v.last()
        assertEquals("The same video under each setting: default settings: 1.8 % dropped; Smoother video decoding ON: 0.1 % dropped. Fewest dropped frames: Smoother video decoding ON.", line)
        // one setting alone is no comparison
        assertFalse(PerfReport.verdict(listOf(a)).any { it.startsWith("The same video") })
    }

    @Test fun the_whole_report_has_its_parts_in_order() {
        val text = PerfReport.build(
            head = "YT Lite performance test, version 1.3.0\nHow it ended: finished.\n",
            phases = listOf(PerfPhase("Scrolling", 15, frames = FrameTimes(frames = 100, avgMs = 9))),
            failures = listOf("Video B: took longer than 130 s and was stopped"),
            peakMb = 87,
            tail = "Device: Mediatek\n",
        )
        val order = listOf("YT Lite performance test", "What stood out:", "== 1. Scrolling, 15 s", "Steps that did not complete:", "- Video B: took longer", "Memory: the most this app used was 87 MB", "Device report:", "Device: Mediatek")
        var at = -1
        for (s in order) { val i = text.indexOf(s, at + 1); assertTrue("'$s' after $at in:\n$text", i > at); at = i }
        // no failures, no memory, no tail: no such parts
        val bare = PerfReport.build("head", emptyList(), emptyList(), 0, "")
        assertFalse(bare.contains("Steps that did not complete")); assertFalse(bare.contains("Memory:")); assertFalse(bare.contains("Device report:"))
    }
}
