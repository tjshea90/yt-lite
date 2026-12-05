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

    @Test fun frames_that_missed_a_refresh_come_first_with_their_step_and_the_slowest() {
        val lines = PerfReport.frameLines(
            FrameTimes(
                frames = 100, avgMs = 12, late = 5, over33 = 2, over100 = 1, over700 = 0, medianMs = 9, p90Ms = 15,
                steps = listOf("layout" to 3L, "GPU commands" to 2L), steps33 = listOf("layout" to 2L), worst = listOf(120L to "layout"),
            ),
        )
        assertEquals("The window drew 100 frames, 12 ms on average (half took 9 ms or less, nine in ten 15 ms or less). Missed a refresh (over 33 ms): 2 = 2.0 %; over 100 ms 1, over 700 ms 0.", lines[0])
        assertEquals("  Over the 60 Hz budget (over 17 ms): 5 = 5.0 % (often still shown on time).", lines[1])
        assertEquals("  The step that took longest in the frames over 33 ms: layout (2)", lines[2])
        assertEquals("  The step that took longest in the frames over 17 ms: layout (3), GPU commands (2)", lines[3])
        assertEquals("  Slowest frames: 120 ms (layout)", lines[4])
        // no late frames: no step lines; no median known (an older count): no spread in brackets
        val calm = PerfReport.frameLines(FrameTimes(frames = 10, avgMs = 5))
        assertEquals(2, calm.size)
        assertFalse(calm[0].contains("half took"))
    }

    @Test fun the_last_bucket_of_the_frame_lengths_is_told_as_more_than_99_ms_not_as_100_or_less() {
        assertEquals("15 ms or less", PerfReport.upTo(15))
        assertEquals("99 ms or less", PerfReport.upTo(99))
        assertEquals("more than 99 ms", PerfReport.upTo(100))
        val l = PerfReport.frameLines(FrameTimes(frames = 50, avgMs = 150, late = 50, over33 = 50, over100 = 40, medianMs = 140, p90Ms = 100))[0]
        assertTrue(l, l.contains("(half took more than 99 ms, nine in ten more than 99 ms)"))
    }

    @Test fun over_33_ms_is_counted_in_tenths_of_a_percent() {
        assertEquals(34, FrameTimes(frames = 958, over33 = 33).over33Tenths)
        assertEquals(0, FrameTimes().over33Tenths)
    }

    @Test fun video_lines_tell_the_picture_the_stalls_and_the_drops() {
        val p = PerfPhase("Video B", 45, video = video(rendered = 2700, dropped = 30), videoId = "abcdefghijk", firstPictureMs = 1500)
        val lines = PerfReport.videoLines(p)
        assertEquals("Played: avc1 1280x720 at 60 fps, 3000 kbit/s; decoder OMX.MTK.VIDEO.DECODER.AVC.", lines[0])
        assertEquals("First picture 1.5 s after opening the video.", lines[1])
        assertEquals("Stalls to buffer: 0.", lines[2])
        assertEquals("Dropped frames: 30 of 2730 = 1.0 %, at most 4 in a row; 0 skipped by the decoder.", lines[3])
        assertEquals("Frames were ready +8 ms ahead of their time on average (the decoder is only a little ahead).", lines[4])
        // the 1.9.0 report said "+45 ms ... the decoder is struggling" of a decoder that was fine: 45 is what a decoder that keeps ahead reads
        val ahead = { ms: Int -> PerfReport.videoLines(p.copy(video = video(rendered = 2700, dropped = 30, earlyMs = ms)))[4] }
        assertTrue(ahead(45), ahead(45).startsWith("Frames were ready +45 ms ahead of their time on average (the decoder keeps ahead"))
        assertEquals("Frames were ready -3 ms ahead of their time on average (the decoder was late).", ahead(-3))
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
            PerfPhase("Scrolling slowly", 15, frames = FrameTimes(frames = 200, avgMs = 30, late = 60, over33 = 20, steps33 = listOf("layout" to 15L), steps = listOf("GPU commands" to 40L))),
            PerfPhase("Few frames", 10, frames = FrameTimes(frames = 5, avgMs = 30, late = 5, over33 = 5)),
            PerfPhase("Video B", 45, video = video(2600, 100, stalls = 2, stallMs = 3000), videoId = "abcdefghijk", firstPictureMs = 6200, config = "default settings"),
            PerfPhase("Video C", 45, video = null, videoId = "abcdefghijk", firstPictureMs = -1),
        )
        val v = PerfReport.verdict(phases)
        assertTrue(v.toString(), v.contains("Scrolling slowly: 10.0 % of the frames took over 33 ms (a refresh of the screen missed; 0 over 100 ms), most often slowest in: layout."))
        assertFalse("under 30 frames is no basis", v.any { it.startsWith("Few frames") })
        assertTrue(v.toString(), v.contains("Video B [default settings]: 3.7 % of the frames were dropped."))
        assertTrue(v.toString(), v.any { it.startsWith("Video B [default settings]: stopped to buffer 2 time(s), 3000 ms in all") })
        assertTrue(v.toString(), v.contains("Video B [default settings]: the first picture took 6.2 s."))
        assertTrue(v.toString(), v.contains("Video C: no picture came."))
    }

    @Test fun frames_over_17_ms_alone_are_not_a_stutter() {
        // the first real report: 958 frames, 54 % over the 60 Hz budget, 3.4 % over 33 ms, none over 100: smooth enough, and not flagged
        val slow = PerfPhase("Scrolling slowly", 15, frames = FrameTimes(frames = 958, avgMs = 19, late = 519, over33 = 33, steps = listOf("recomposition and animation" to 251L)))
        val v = PerfReport.verdict(listOf(slow))
        assertEquals(v.toString(), 1, v.size)
        assertTrue(v[0], v[0].startsWith("Nothing stood out"))
        // five percent over 33 ms is a stutter; so are three frames over 100 ms
        assertTrue(PerfReport.verdict(listOf(slow.copy(frames = slow.frames!!.copy(over33 = 48)))).single().startsWith("Scrolling slowly: 5.0 %"))
        assertTrue(PerfReport.verdict(listOf(slow.copy(frames = slow.frames!!.copy(over100 = 3)))).single().startsWith("Scrolling slowly:"))
    }

    @Test fun a_scroll_with_a_video_in_the_mini_player_is_judged_by_its_window_frames_and_a_video_page_is_not() {
        val frames = FrameTimes(frames = 1152, avgMs = 22, late = 748, over33 = 73, steps33 = listOf("GPU commands" to 50L))
        val mini = PerfPhase("Scrolling the list while video A plays in the mini player", 22, frames = frames, video = video(569, 0), videoId = "abcdefghijk", scrolling = true)
        val page = PerfPhase("Video A in the video page", 63, frames = FrameTimes(frames = 149, avgMs = 41, late = 149, over33 = 30, over100 = 10), video = video(1511, 0), videoId = "abcdefghijk", firstPictureMs = 2600)
        val v = PerfReport.verdict(listOf(mini, page))
        assertTrue(v.toString(), v.any { it.startsWith("Scrolling the list while video A plays in the mini player: 6.3 %") && it.endsWith("most often slowest in: GPU commands.") })
        assertFalse("the video page's own few position updates are not a scroll", v.any { it.startsWith("Video A in the video page") })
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

    @Test fun when_no_setting_dropped_more_no_winner_is_named_and_the_window_frames_are_told() {
        // the first real report: 0.0 % under all four, 112 / 105 / 1771 / 105 frames drawn by the window; the old line named the TextureView
        fun cfg(name: String, window: Long) = PerfPhase("Video B", 45, frames = FrameTimes(frames = window, avgMs = 30), video = video(2700, 0), videoId = "abcdefghijk", config = name)
        val v = PerfReport.verdict(listOf(cfg("default settings", 112), cfg("Smoother video decoding ON", 105), cfg("Lighter video picture (SurfaceView)", 1771), cfg("default settings, second time", 105)))
        val line = v.last()
        assertTrue(line, line.contains("No setting dropped noticeably more frames than another."))
        assertFalse(line, line.contains("Fewest dropped frames"))
        assertTrue(line, line.contains("default settings: 112; Smoother video decoding ON: 105; Lighter video picture (SurfaceView): 1771; default settings, second time: 105."))
        // half a point or more is a difference again
        val worse = PerfPhase("Video B", 45, video = video(2650, 50), videoId = "abcdefghijk", config = "Lighter video picture (SurfaceView)")
        assertTrue(PerfReport.verdict(listOf(cfg("default settings", 112), worse)).last().contains("Fewest dropped frames: default settings."))
    }

    @Test fun a_part_tells_its_step_times_clocks_and_profile() {
        val p = PerfPhase(
            "Scrolling", 15, frames = FrameTimes(frames = 100, avgMs = 9),
            steps = StepTimes(count = 900, avgUs = 3100, p95Us = 9400, maxUs = 61000, over8ms = 40, over16ms = 12),
            clocks = ClockStats(readings = 7, cpuMin = 1100, cpuAvg = 1500, cpuMax = 1500),
            profile = UiProfile(intervalMs = 20, samples = 10, busy = 5, kinds = listOf("text" to 4), leaves = listOf("android.text.StaticLayout.<init>" to 2)),
        )
        val text = PerfReport.phase(3, p)
        for (s in listOf("The app's own scroll step", "900 steps, 3.1 ms on average, 95 in 100 took 9.4 ms or less, slowest 61.0 ms; over 8 ms: 40, over 16 ms: 12.",
            "Clocks while this part ran (7 readings): CPU (core 0) lowest 1100 MHz, average 1500, highest 1500.", "Where the UI thread's time went", "text 80.0 %", "android.text.StaticLayout.<init> 40.0 %"))
            assertTrue("'$s' in:\n$text", text.contains(s))
        // without them the part is as before
        val plain = PerfReport.phase(1, PerfPhase("x", 1, frames = FrameTimes(frames = 1)))
        assertFalse(plain.contains("scroll step")); assertFalse(plain.contains("Clocks")); assertFalse(plain.contains("UI thread"))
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

    private fun scroll(title: String, frames: Long, over33: Long, late: Long, cpuAvg: Int = 0) = PerfPhase(
        title, 15, frames = FrameTimes(frames = frames, avgMs = 12, late = late, over33 = over33), scrolling = true,
        clocks = if (cpuAvg > 0) ClockStats(15, cpuAvg - 100, cpuAvg, cpuAvg + 100) else null,
    )

    @Test fun the_tabs_in_each_state_and_the_held_cpu_are_set_side_by_side() {
        val parts = listOf(
            scroll(PerfTitles.STAY, 900, 12, 405), scroll(PerfTitles.HIDE_SHOW, 900, 10, 120), scroll(PerfTitles.FLICKS, 200, 48, 100, cpuAvg = 1100),
            scroll(PerfTitles.STAY_AGAIN, 900, 11, 400), scroll(PerfTitles.HIDDEN, 1000, 3, 90),
            scroll(PerfTitles.FLICKS_AGAIN, 200, 46, 100, cpuAvg = 1120), scroll(PerfTitles.FLICKS_HELD, 210, 12, 60, cpuAvg = 1900),
        )
        val lines = PerfReport.scrollComparisons(parts)
        assertEquals(lines.toString(), 2, lines.size)
        assertTrue(lines[0], lines[0].startsWith("The same slow scroll with the tabs in each state, in the order it ran: tabs stay in place: 1.3 % over 33 ms, 45.0 % over 17 ms; " +
            "tabs hide and show: 1.1 % over 33 ms, 13.3 % over 17 ms; tabs stay in place a second time: 1.2 % over 33 ms, 44.4 % over 17 ms; tabs hidden all the time: 0.3 % over 33 ms, 9.0 % over 17 ms. " +
            "Both passes with the tabs staying in place high"))
        assertTrue(lines[1], lines[1].startsWith("The same fast flicks three times, in the order they ran: 24.0 % over 33 ms, 50.0 % over 17 ms, CPU clock on average 1100 MHz; " +
            "minutes later, 23.0 % over 33 ms, 50.0 % over 17 ms, CPU clock on average 1120 MHz; " +
            "then, straight after that, with the CPU held busy by a low-priority thread: 5.7 % over 33 ms, 28.5 % over 17 ms, CPU clock on average 1900 MHz. " +
            "The clock went up with the CPU held (1120 to 1900 MHz)."))
        assertTrue("the order of the parts matters when the two plain ones differ: $lines", lines[1].contains("The first two differing a lot"))
        // they are part of what the report puts first, after what was wrong
        val v = PerfReport.verdict(parts)
        assertTrue(v.toString(), v.takeLast(2) == lines)
    }

    @Test fun the_held_flicks_are_set_against_the_plain_ones_that_ran_straight_before_them_or_the_early_ones_with_a_warning() {
        val held = scroll(PerfTitles.FLICKS_HELD, 210, 12, 60, cpuAvg = 1900)
        val straight = PerfReport.scrollComparisons(listOf(scroll(PerfTitles.FLICKS_AGAIN, 200, 46, 100, cpuAvg = 1120), held)).single()
        assertTrue(straight, straight.startsWith("The same fast flicks without and with the CPU held busy by a low-priority thread, one straight after the other: 23.0 % over 33 ms"))
        assertFalse(straight, straight.contains("minutes earlier"))
        // only the early flicks: said to be minutes apart, so that a small difference is not read as the clock's
        val early = PerfReport.scrollComparisons(listOf(scroll(PerfTitles.FLICKS, 200, 48, 100, cpuAvg = 1100), held)).single()
        assertTrue(early, early.contains("(the plain ones minutes earlier, so only a big difference counts): 24.0 % over 33 ms"))
        assertFalse(early, early.contains("one straight after the other"))
    }

    @Test fun a_hold_that_did_not_raise_the_clock_says_nothing_about_the_clock() {
        val flat = PerfReport.scrollComparisons(listOf(scroll(PerfTitles.FLICKS_AGAIN, 200, 46, 100, cpuAvg = 1100), scroll(PerfTitles.FLICKS_HELD, 200, 44, 100, cpuAvg = 1130))).single()
        assertTrue(flat, flat.contains("The clock did not go up with the CPU held (1100 to 1130 MHz): the hold did not work on this tablet, so this says nothing about the clock."))
        // a clock that could not be read at all
        val blind = PerfReport.scrollComparisons(listOf(scroll(PerfTitles.FLICKS_AGAIN, 200, 46, 100), scroll(PerfTitles.FLICKS_HELD, 200, 44, 100))).single()
        assertTrue(blind, blind.contains("The clock was not readable"))
        assertFalse(blind, blind.contains("CPU clock on average"))
    }

    @Test fun with_hiding_switched_off_the_tabs_never_moved_and_only_the_order_is_compared() {
        val line = PerfReport.scrollComparisons(listOf(
            scroll(PerfTitles.STAY, 900, 45, 405), scroll(PerfTitles.HIDE_SHOW_STUCK, 900, 12, 120), scroll(PerfTitles.STAY_AGAIN, 900, 11, 400),
        )).single()
        assertTrue(line, line.contains("tabs stay in place (hiding them is switched off in Settings): 1.3 % over 33 ms"))
        assertTrue(line, line.contains("The tabs never moved in these passes, so only the order is compared"))
        assertFalse("no talk of tabs that cost frames when none was hidden: $line", line.contains("the tabs drawn on the screen cost frames"))
    }

    @Test fun a_report_without_those_parts_has_no_such_comparison() {
        assertEquals(emptyList<String>(), PerfReport.scrollComparisons(emptyList()))
        // one part alone is nothing to compare; a part with too few frames is not counted
        assertEquals(emptyList<String>(), PerfReport.scrollComparisons(listOf(scroll(PerfTitles.STAY, 900, 12, 405))))
        assertEquals(emptyList<String>(), PerfReport.scrollComparisons(listOf(scroll(PerfTitles.STAY, 900, 12, 405), scroll(PerfTitles.HIDDEN, 10, 0, 0))))
        // the flicks are compared only when both were run
        assertEquals(emptyList<String>(), PerfReport.scrollComparisons(listOf(scroll(PerfTitles.FLICKS, 200, 48, 100, cpuAvg = 1100))))
    }

    @Test fun the_apps_own_boost_is_set_against_the_plain_flicks_and_the_held_ones() {
        val parts = listOf(
            scroll(PerfTitles.FLICKS_AGAIN, 200, 46, 100, cpuAvg = 1120), scroll(PerfTitles.FLICKS_BOOSTED, 210, 14, 70, cpuAvg = 1850),
            scroll(PerfTitles.FLICKS_HELD, 210, 12, 60, cpuAvg = 1990),
        )
        val lines = PerfReport.scrollComparisons(parts)
        assertEquals(lines.toString(), 2, lines.size)
        assertTrue(lines[0], lines[0].startsWith("The same fast flicks without and with the CPU held busy by a low-priority thread, a little apart (the flicks with the app's own boost ran between them): 23.0 % over 33 ms"))
        assertFalse("the boosted flicks sit between them: " + lines[0], lines[0].contains("straight after"))
        val boost = lines[1]
        assertTrue(boost, boost.startsWith("The same fast flicks with the app's own scroll boost (the clock is held up only while a list moves): 6.6 % over 33 ms, 33.3 % over 17 ms, CPU clock on average 1850 MHz, " +
            "against 23.0 % over 33 ms, 50.0 % over 17 ms, CPU clock on average 1120 MHz without it; with the CPU held busy all the time, the most that can be had: 5.7 % over 33 ms"))
        assertTrue(boost, boost.contains("The clock went up with the boost (1120 to 1850 MHz)."))
    }

    @Test fun a_boost_that_did_not_raise_the_clock_is_said_not_to_work_and_a_clock_that_could_not_be_read_is_said_so() {
        val flat = PerfReport.scrollComparisons(listOf(scroll(PerfTitles.FLICKS_AGAIN, 200, 46, 100, cpuAvg = 1100), scroll(PerfTitles.FLICKS_BOOSTED, 200, 45, 100, cpuAvg = 1120))).single()
        assertTrue(flat, flat.contains("The clock did not go up with the boost (1100 to 1120 MHz): it did not work on this tablet."))
        assertFalse("no held part, no talk of it: $flat", flat.contains("held busy"))
        val blind = PerfReport.scrollComparisons(listOf(scroll(PerfTitles.FLICKS_AGAIN, 200, 46, 100), scroll(PerfTitles.FLICKS_BOOSTED, 200, 45, 100))).single()
        assertTrue(blind, blind.contains("The clock was not readable, so it cannot be said whether the boost raised it."))
    }

    private fun finger(title: String, frames: Long, over33: Long, cpuAvg: Int = 0) = scroll(title, frames, over33, over33 * 2, cpuAvg)

    @Test fun a_finger_with_the_boost_on_is_set_against_the_two_times_without_it() {
        val better = PerfReport.scrollComparisons(listOf(
            finger(PerfTitles.FINGER_PLAIN, 500, 60, 1000), finger(PerfTitles.FINGER_BOOSTED, 520, 15, 1900), finger(PerfTitles.FINGER_PLAIN_AGAIN, 480, 54, 1040),
        )).single()
        assertTrue(better, better.startsWith("Your finger on the list, in the order the parts ran (the boost was switched by the test, you did not know which was which): " +
            "boost off (15 s): 12.0 % over 33 ms, 24.0 % over 17 ms, 500 frames drawn, CPU clock on average 1000 MHz; boost on (15 s): 2.8 % over 33 ms, 5.7 % over 17 ms, 520 frames drawn, CPU clock on average 1900 MHz; " +
            "boost off again (15 s): 11.2 % over 33 ms, 22.5 % over 17 ms, 480 frames drawn, CPU clock on average 1040 MHz."))
        assertTrue(better, better.contains("clearly fewer frames missed a refresh than both times without it: it helps under a finger too."))
        // the clock is judged against the highest this report saw (2000 here), not against numbers of one chip
        assertTrue(better, better.contains("Without the boost the clock averaged only 1020 MHz under a finger (the highest this report saw: 2000; the moments between flicks are in the average): nothing kept it up."))
    }

    @Test fun a_finger_that_already_gets_a_fast_clock_says_the_boost_has_little_left_to_add_without_naming_a_cause() {
        val same = PerfReport.scrollComparisons(listOf(
            finger(PerfTitles.FINGER_PLAIN, 500, 14, 1900), finger(PerfTitles.FINGER_BOOSTED, 520, 13, 1990), finger(PerfTitles.FINGER_PLAIN_AGAIN, 480, 16, 1850),
        )).single()
        assertTrue(same, same.contains("No clear difference between with and without the boost"))
        assertTrue(same, same.contains("Without the boost the clock already averaged 1875 MHz under a finger (the highest this report saw: 2090)"))
        assertTrue(same, same.contains("the tablet raised it for a touch by itself, or your flicks kept it busy; either way the app's boost has little left to add for a finger."))
        assertFalse("a cause is not claimed: $same", same.contains("boosts for a touch by itself"))
        val worse = PerfReport.scrollComparisons(listOf(
            finger(PerfTitles.FINGER_PLAIN, 500, 10, 1500), finger(PerfTitles.FINGER_BOOSTED, 500, 60, 1990), finger(PerfTitles.FINGER_PLAIN_AGAIN, 500, 12, 1500),
        )).single()
        assertTrue(worse, worse.contains("clearly more frames missed a refresh than without it: here it did not help."))
        assertTrue(worse, worse.contains("Without the boost the clock averaged 1500 MHz under a finger (the highest this report saw: 2090)."))
    }

    @Test fun a_finger_part_that_drew_too_few_frames_is_not_compared_and_one_part_alone_is_nothing() {
        // the person flicked in one part only
        assertEquals(emptyList<String>(), PerfReport.scrollComparisons(listOf(finger(PerfTitles.FINGER_PLAIN, 500, 60), finger(PerfTitles.FINGER_BOOSTED, 3, 0))))
        assertEquals(emptyList<String>(), PerfReport.scrollComparisons(listOf(finger(PerfTitles.FINGER_PLAIN, 500, 60))))
        // two parts are enough to be told side by side; the verdict about the boost waits for one with it and one without
        val two = PerfReport.scrollComparisons(listOf(finger(PerfTitles.FINGER_PLAIN, 500, 60), finger(PerfTitles.FINGER_PLAIN_AGAIN, 500, 58))).single()
        assertTrue(two, two.contains("boost off (15 s): 12.0 % over 33 ms") && two.contains("boost off again (15 s): 11.6 % over 33 ms"))
        assertFalse(two, two.contains("clearly") || two.contains("No clear difference"))
    }

    @Test fun a_finger_verdict_needs_parts_that_drew_a_similar_number_of_frames() {
        // the list moved much less in the part with the boost: fewer misses there prove nothing
        val uneven = PerfReport.scrollComparisons(listOf(
            finger(PerfTitles.FINGER_PLAIN, 500, 60, 1000), finger(PerfTitles.FINGER_BOOSTED, 200, 5, 1900), finger(PerfTitles.FINGER_PLAIN_AGAIN, 480, 54, 1040),
        )).single()
        assertTrue(uneven, uneven.contains("The parts drew different numbers of frames (200 to 500): the list moved much more in some than in others, so they cannot be compared fairly."))
        assertFalse(uneven, uneven.contains("clearly") || uneven.contains("No clear difference"))
        // the frames are still told, and so is the clock
        assertTrue(uneven, uneven.contains("200 frames drawn"))
    }

    @Test fun a_plain_part_that_drew_far_fewer_frames_is_set_aside_and_the_rest_is_still_compared() {
        // the 1.12.0 report of the user's finger: 591 / 639 / 424 frames, 7.2 / 2.3 / 7.3 % over 33 ms; the first version refused all three because 424 is 66 % of 639
        val real = PerfReport.scrollComparisons(listOf(
            finger(PerfTitles.FINGER_PLAIN, 591, 43, 1006), finger(PerfTitles.FINGER_BOOSTED, 639, 15, 2001), finger(PerfTitles.FINGER_PLAIN_AGAIN, 424, 31, 886),
        )).single()
        assertTrue(real, real.contains("clearly fewer frames missed a refresh than the time without it that drew about as many frames (591): it helps under a finger too."))
        assertTrue(real, real.contains("The other part without the boost drew 424 frames, too different to be set beside it, and missed 7.3 % over 33 ms: about what the part it is compared with missed, so your flicks varied little"))
        assertFalse(real, real.contains("cannot be compared fairly") || real.contains("both times"))
        // a plain part that drew fewer frames AND missed a different share says that the variation is not known
        val odd = PerfReport.scrollComparisons(listOf(
            finger(PerfTitles.FINGER_PLAIN, 591, 43, 1006), finger(PerfTitles.FINGER_BOOSTED, 639, 15, 2001), finger(PerfTitles.FINGER_PLAIN_AGAIN, 424, 12, 886),
        )).single()
        assertTrue(odd, odd.contains("missed 2.8 % over 33 ms: not what the part it is compared with missed, so how much your flicks vary from one time to the next is not known."))
        // no part alike at all: still refused, with the range of all three
        val none = PerfReport.scrollComparisons(listOf(
            finger(PerfTitles.FINGER_PLAIN, 300, 20, 1006), finger(PerfTitles.FINGER_BOOSTED, 639, 15, 2001), finger(PerfTitles.FINGER_PLAIN_AGAIN, 424, 31, 886),
        )).single()
        assertTrue(none, none.contains("The parts drew different numbers of frames (300 to 639)"))
    }

    @Test fun with_one_part_without_the_boost_it_is_not_called_both_times() {
        val one = PerfReport.scrollComparisons(listOf(finger(PerfTitles.FINGER_PLAIN, 500, 60, 1000), finger(PerfTitles.FINGER_BOOSTED, 520, 15, 1900))).single()
        assertTrue(one, one.contains("clearly fewer frames missed a refresh than the time without it (one part only, so how much your flicks differ from one time to the next is not known): it helps under a finger too."))
        assertFalse(one, one.contains("both times"))
    }

    @Test fun a_part_cut_short_says_how_long_it_ran() {
        val short = PerfPhase(PerfTitles.FINGER_PLAIN_AGAIN, 6, frames = FrameTimes(frames = 400, avgMs = 12, late = 100, over33 = 40), scrolling = true)
        val long = finger(PerfTitles.FINGER_PLAIN, 500, 60)
        val line = PerfReport.scrollComparisons(listOf(long, short)).single()
        assertTrue(line, line.contains("boost off (15 s): 12.0 % over 33 ms") && line.contains("boost off again (6 s): 10.0 % over 33 ms"))
        assertFalse(line, line.contains("15 s each"))
    }

    @Test fun a_clock_that_was_already_near_the_highest_is_not_called_a_boost_that_did_not_work() {
        // plain 1950 MHz, boost 1990 (the highest the report saw is 2090): nothing was left to raise
        val line = PerfReport.scrollComparisons(listOf(scroll(PerfTitles.FLICKS_AGAIN, 200, 30, 100, cpuAvg = 1950), scroll(PerfTitles.FLICKS_BOOSTED, 200, 28, 100, cpuAvg = 1990))).single()
        assertTrue(line, line.contains("The clock was already near the highest this report saw without the boost (1950 of 2090 MHz), so it had little to raise (1950 to 1990 MHz): the clock was not what held these flicks back."))
        assertFalse(line, line.contains("it did not work on this tablet"))
        val held = PerfReport.scrollComparisons(listOf(scroll(PerfTitles.FLICKS_AGAIN, 200, 30, 100, cpuAvg = 1950), scroll(PerfTitles.FLICKS_HELD, 200, 28, 100, cpuAvg = 1990))).single()
        assertTrue(held, held.contains("The clock was already near the highest this report saw without the hold (1950 of 2090 MHz), so the hold had little to raise"))
        assertFalse(held, held.contains("the hold did not work on this tablet"))
    }

    @Test fun a_boost_that_the_tablet_held_back_for_power_saver_or_heat_is_not_called_broken() {
        val saver = " The tablet then: battery 20 %, on battery, 35.0 °C; thermal status none; power saver ON; Wi-Fi."
        val hot = " The tablet then: battery 60 %, charging, 41.0 °C; thermal status moderate; power saver off; Wi-Fi."
        for (why in listOf(saver, hot)) {
            val line = PerfReport.scrollComparisons(listOf(
                scroll(PerfTitles.FLICKS_AGAIN, 200, 46, 100, cpuAvg = 1100),
                scroll(PerfTitles.FLICKS_BOOSTED, 200, 45, 100, cpuAvg = 1120).copy(note = why),
            )).single()
            assertTrue(line, line.contains("the tablet was on power saver or had been told to cool down in that part: the boost stays off then, by design"))
            assertFalse(line, line.contains("it did not work on this tablet"))
        }
        // a quiet tablet: as before
        val calm = " The tablet then: battery 60 %, charging, 33.0 °C; thermal status none; power saver off; Wi-Fi."
        val broken = PerfReport.scrollComparisons(listOf(
            scroll(PerfTitles.FLICKS_AGAIN, 200, 46, 100, cpuAvg = 1100), scroll(PerfTitles.FLICKS_BOOSTED, 200, 45, 100, cpuAvg = 1120).copy(note = calm),
        )).single()
        assertTrue(broken, broken.contains("it did not work on this tablet."))
        // the finger part with the boost under power saver is not a test of it
        val finger = PerfReport.scrollComparisons(listOf(
            finger(PerfTitles.FINGER_PLAIN, 500, 60, 1000), finger(PerfTitles.FINGER_BOOSTED, 520, 58, 1000).copy(note = saver), finger(PerfTitles.FINGER_PLAIN_AGAIN, 480, 54, 1040),
        )).single()
        assertTrue(finger, finger.contains("The tablet was on power saver or had been told to cool down in the part with the boost: the boost stays off then, by design, so that part is not a test of it."))
        assertFalse(finger, finger.contains("clearly") || finger.contains("No clear difference"))
    }

    @Test fun the_three_flicks_say_the_held_ones_came_after_the_boosted_ones_when_there_were_boosted_ones() {
        val parts = listOf(
            scroll(PerfTitles.FLICKS, 200, 48, 100, cpuAvg = 1100), scroll(PerfTitles.FLICKS_AGAIN, 200, 46, 100, cpuAvg = 1120),
            scroll(PerfTitles.FLICKS_BOOSTED, 210, 14, 70, cpuAvg = 1850), scroll(PerfTitles.FLICKS_HELD, 210, 12, 60, cpuAvg = 1990),
        )
        val three = PerfReport.scrollComparisons(parts)[0]
        assertTrue(three, three.contains("minutes later, 23.0 % over 33 ms, 50.0 % over 17 ms, CPU clock on average 1120 MHz; then, after the flicks with the app's own boost, with the CPU held busy by a low-priority thread: 5.7 % over 33 ms"))
        assertFalse(three, three.contains("straight after"))
    }

    private fun profiled(title: String, samples: Int, busy: Int, bridge: Int?) = PerfPhase(
        title, 12, scrolling = true,
        profile = UiProfile(
            intervalMs = 20, samples = samples, busy = busy,
            kinds = listOfNotNull(bridge?.let { UiProfileBuilder.KIND_BRIDGE to it }, "composing (Compose runtime)" to busy / 2),
        ),
    )

    @Test fun the_screen_reader_bridge_is_the_first_finding_with_its_share_of_the_ui_thread_when_it_took_a_tenth_or_more() {
        val v = PerfReport.verdict(listOf(
            profiled("Watched from inside: fast flicks", 500, 140, 40),
            profiled("Watched from inside: scrolling slowly, tabs stay in place", 500, 338, 186),
        ))
        assertTrue(v.toString(), v.first().startsWith("The screen-reader bridge took 37.2 % of the UI thread's time (55.0 % of its busy time) in \"Watched from inside: scrolling slowly, tabs stay in place\""))
        assertTrue(v.first(), v.first().contains("From 1.7.0 the app leaves that work out in its main window unless a screen reader is on"))
        assertTrue(v.first(), v.first().contains("where it says OFF and this share is still large, the cut did not reach what was sampled"))
        assertTrue(v.first(), v.first().contains("says what it was when the test started"))
        assertFalse(v.first(), v.first().contains("cannot switch that off"))
        // a finding, so "nothing stood out" is not said
        assertFalse(v.toString(), v.any { it.startsWith("Nothing stood out") })
    }

    @Test fun a_bridge_that_took_little_or_was_not_seen_or_was_looked_at_too_briefly_is_not_a_finding() {
        assertNull(PerfReport.bridgeLine(listOf(profiled("p", 500, 300, 49))))          // 9.8 % of all looks
        assertNull(PerfReport.bridgeLine(listOf(profiled("p", 500, 300, null))))        // never in a stack
        assertNull(PerfReport.bridgeLine(listOf(profiled("p", 40, 30, 30))))            // 40 looks say nothing
        assertNull(PerfReport.bridgeLine(listOf(PerfPhase("no profile", 12, scrolling = true))))
        assertTrue(PerfReport.bridgeLine(listOf(profiled("p", 500, 300, 50)))!!.contains("took 10.0 % of the UI thread's time (16.6 % of its busy time)"))
    }

    @Test fun the_pictures_shown_are_counted_against_the_videos_frame_rate_on_a_texture_view_only() {
        // the 1.5.0 report, part 23: a 60 fps video, 1714 window frames in 47 s = 36 a second, 0 dropped by the decoder
        val tex = video(2737, 0).copy(surface = "TextureView (sharper picture: the GPU draws every frame)")
        val slow = PerfPhase("Video B", 47, frames = FrameTimes(frames = 1714, avgMs = 34), video = tex, videoId = "abcdefghijk")
        val line = PerfReport.shownLine(slow)!!
        assertTrue(line, line.startsWith("Pictures shown: at most about 36 a second against the video's 60"))
        assertTrue(line, line.contains("the screen showed fewer pictures than the player handed over (the decoder dropped 0)"))
        assertTrue("it is part of the report", PerfReport.phase(1, slow).contains(line))
        // a screen that keeps up says no more than the numbers
        val fine = slow.copy(frames = FrameTimes(frames = 2800, avgMs = 14))
        assertEquals("Pictures shown: at most about 60 a second against the video's 60.", PerfReport.shownLine(fine))
        // every second picture left out on purpose (HalfRate): the player hands 30 a second over, the window draws 33, which is not "fewer than the video has"
        val half = slow.copy(video = tex.copy(rendered = 1410, skipped = 1330, leftOut = true), frames = FrameTimes(frames = 1560, avgMs = 18))
        val halfLine = PerfReport.shownLine(half)!!
        assertEquals("Pictures shown: at most about 33 a second against the video's 60 (the player handed 30 a second to the screen: the others were left out on purpose or dropped).", halfLine)
        // on a SurfaceView the window does not redraw per video frame: its frame count says nothing about the pictures
        assertNull(PerfReport.shownLine(slow.copy(video = tex.copy(surface = "SurfaceView (the screen's hardware composes it)"))))
        assertNull(PerfReport.shownLine(slow.copy(video = tex.copy(surface = ""))))
        // nothing to say without window frames, a length of time or a frame rate in the format
        assertNull(PerfReport.shownLine(slow.copy(frames = null)))
        assertNull(PerfReport.shownLine(slow.copy(seconds = 0)))
        assertNull(PerfReport.shownLine(slow.copy(video = tex.copy(format = "avc1 1280x720"))))
    }

    @Test fun how_the_video_was_played_is_a_line_of_its_own_and_only_when_there_is_something_to_say() {
        val plain = PerfPhase("Video B", 45, video = video(2700, 0), videoId = "abcdefghijk")
        assertEquals(false, PerfReport.videoLines(plain).any { it.startsWith("How:") })
        val how = PerfPhase("Video B", 45, video = video(2700, 0).copy(how = "H264 instead of VP9 (its decoder manages 68 frames a second at that size, the video has 60); even picture timing (held 2400, sent as stock 3)"), videoId = "abcdefghijk")
        val lines = PerfReport.videoLines(how)
        assertEquals(true, lines.any { it.startsWith("How: H264 instead of VP9") && it.endsWith("sent as stock 3).") })
        // directly after "Played:"
        assertEquals(true, lines[1].startsWith("How:"))
    }

    @Test fun a_part_that_measured_nothing_does_not_make_the_run_a_quiet_one() {
        // the picture comparison alone still has the step that picks the test video (0 s, nothing measured): the real report of 1.14.1 said "Nothing stood out: no scrolling part
        // missed a refresh ..." for it
        val picked = PerfReport.verdict(listOf(PerfPhase("The test video", 0, videoId = "abcdefghijk")))
        assertTrue(picked.toString(), picked.none { it.startsWith("Nothing stood out") })
        // only what ran is said to have been fine
        val scrollOnly = PerfReport.verdict(listOf(PerfPhase("Scrolling", 15, frames = FrameTimes(frames = 900, avgMs = 9, late = 20))))
        assertEquals("Nothing stood out: no scrolling part missed a refresh on 5 % of its frames.", scrollOnly.single())
        val videoOnly = PerfReport.verdict(listOf(PerfPhase("Video", 45, video = video(2700, 5), videoId = "abcdefghijk", firstPictureMs = 1200)))
        assertEquals("Nothing stood out: no video dropped 2 % of its frames, nothing stopped to buffer.", videoOnly.single())
        // a part with fewer than 30 frames is no basis (as it is for a finding)
        val few = PerfReport.verdict(listOf(PerfPhase("Few frames", 10, frames = FrameTimes(frames = 5, avgMs = 30, late = 5))))
        assertTrue(few.toString(), few.none { it.startsWith("Nothing stood out") })
        // the whole report of such a run has no contradiction in its list
        val report = PerfReport.build("head", listOf(PerfPhase("The test video", 0, videoId = "abcdefghijk")), emptyList(), 0, "", PictureText(listOf("Pictures: x"), listOf("section")))
        assertFalse(report, report.contains("Nothing stood out"))
        assertTrue(report, report.contains("- Pictures: x"))
    }
}
