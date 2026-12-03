package app.ytlite.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The evidence the performance test collects besides frame times (PerfProfile.kt): step times, clocks and what the UI thread was doing. No tablet needed. */
class PerfProfileTest {
    private fun e(cls: String, method: String) = StackTraceElement(cls, method, "F.kt", 1)

    @Test fun step_times_are_counted_from_the_steps_given() {
        // 100 steps: 90 of 2 ms, 8 of 10 ms, 2 of 20 ms (in nanoseconds), room left over in the array
        val ns = LongArray(120)
        for (i in 0 until 90) ns[i] = 2_000_000
        for (i in 90 until 98) ns[i] = 10_000_000
        for (i in 98 until 100) ns[i] = 20_000_000
        val s = StepTimes.of(ns, 100)!!
        assertEquals(100, s.count)
        assertEquals(3_000L, s.avgUs)               // (90*2 + 8*10 + 2*20) ms / 100 = 3.0 ms
        assertEquals(10_000L, s.p95Us)              // the 95th of 100 is one of the 10 ms steps
        assertEquals(20_000L, s.maxUs)
        assertEquals(10, s.over8ms)
        assertEquals(2, s.over16ms)
        assertNull(StepTimes.of(LongArray(5), 0))
        assertNull(StepTimes.of(LongArray(0), 3))
    }

    @Test fun step_times_read_aloud() {
        val l = StepTimes(count = 900, avgUs = 3100, p95Us = 9400, maxUs = 61000, over8ms = 40, over16ms = 12).line()
        assertTrue(l, l.contains("900 steps, 3.1 ms on average, 95 in 100 took 9.4 ms or less, slowest 61.0 ms; over 8 ms: 40, over 16 ms: 12."))
    }

    @Test fun clocks_are_summarised_in_mhz_and_a_part_without_any_is_null() {
        val c = ClockStats.of(listOf(ClockReading(1_100_000, 400_000), ClockReading(1_500_000, 800_000), ClockReading(1_500_000, 0)))!!
        assertEquals(3, c.readings)
        assertEquals(1100, c.cpuMin); assertEquals(1366, c.cpuAvg); assertEquals(1500, c.cpuMax)
        // a reading that could not be taken (0) is left out of the GPU's figures, not counted as a stopped clock
        assertEquals(400, c.gpuMin); assertEquals(600, c.gpuAvg); assertEquals(800, c.gpuMax)
        assertTrue(c.line(), c.line().startsWith("Clocks while this part ran (3 readings): CPU (core 0) lowest 1100 MHz, average 1366, highest 1500; GPU lowest 400 MHz, average 600, highest 800."))
        assertNull(ClockStats.of(emptyList()))
        assertNull("nothing readable is no statistic", ClockStats.of(listOf(ClockReading(), ClockReading())))
        assertTrue(ClockStats.of(listOf(ClockReading(0, 500_000)))!!.line().contains("CPU clock not readable"))
    }

    @Test fun the_sampler_separates_idle_from_busy_and_names_what_the_busy_looks_were_in() {
        val b = UiProfileBuilder(20)
        val idle = arrayOf(e("android.os.MessageQueue", "nativePollOnce"), e("android.os.MessageQueue", "next"), e("android.os.Looper", "loop"))
        val text = arrayOf(
            e("android.text.StaticLayout", "<init>"), e("androidx.compose.ui.text.android.TextLayout", "<init>"),
            e("androidx.compose.runtime.ComposerImpl", "doCompose"), e("app.ytlite.ui.ComponentsKt", "VideoCard"), e("android.os.Looper", "loop"),
        )
        val image = arrayOf(e("coil3.compose.AsyncImagePainter", "onRemembered"), e("androidx.compose.runtime.ComposerImpl", "applyChanges"), e("app.ytlite.ui.ComponentsKt", "Img"))
        val sync = arrayOf(e("android.graphics.HardwareRenderer", "nSyncAndDrawFrame"), e("android.view.ViewRootImpl", "performDraw"))
        repeat(5) { b.add(idle) }
        repeat(3) { b.add(text) }
        repeat(1) { b.add(image) }
        repeat(1) { b.add(sync) }
        b.add(emptyArray())          // a thread that is gone: a look, and not busy
        val p = b.build()
        assertEquals(20, p.intervalMs); assertEquals(11, p.samples); assertEquals(5, p.busy)
        val kinds = p.kinds.toMap()
        assertEquals(4, kinds["composing (Compose runtime)"])       // 3 text + 1 image
        assertEquals(3, kinds["text"])
        assertEquals(1, kinds["pictures (Coil)"])
        assertEquals(4, kinds["this app's code"])
        assertEquals(1, kinds["waiting for the render thread"])
        // the innermost frame and the innermost frame of this app's own code, most first
        assertEquals("android.text.StaticLayout.<init>" to 3, p.leaves.first())
        assertEquals("ui.ComponentsKt.VideoCard" to 3, p.appFrames.first())
        assertTrue(p.appFrames.contains("ui.ComponentsKt.Img" to 1))
    }

    @Test fun the_profile_is_told_in_percent_of_the_busy_looks() {
        val b = UiProfileBuilder(20)
        val text = arrayOf(e("android.text.StaticLayout", "<init>"), e("app.ytlite.ui.ComponentsKt", "VideoCard"))
        repeat(2) { b.add(text) }
        repeat(2) { b.add(arrayOf(e("android.os.MessageQueue", "nativePollOnce"))) }
        val lines = b.build().lines()
        assertTrue(lines[0], lines[0].startsWith("Where the UI thread's time went: its stack was looked at every 20 ms, 4 times; it was busy in 2 of them = 50.0 %"))
        assertTrue(lines.toString(), lines.any { it.contains("text 100.0 %") })
        assertTrue(lines.toString(), lines.any { it.startsWith("  The innermost frame, most often: android.text.StaticLayout.<init> 100.0 %") })
        assertEquals(listOf("The sampler took no samples."), UiProfile().lines())
    }

    @Test fun the_tests_own_scroll_step_is_not_counted_as_work_of_the_app() {
        val b = UiProfileBuilder(20)
        // the slow scroll moves the list from its own frame callback: the harness (app.ytlite.ui.Perf...) sits OUTSIDE dispatchRawDelta
        val harness = arrayOf(e("app.ytlite.ui.PerfScrolling\$slow\$1", "invoke"), e("app.ytlite.ui.PerfTest\$run\$2", "invokeSuspend"), e("android.os.Looper", "loop"))
        // work in library code only (a lazy list measuring), under two dispatchRawDelta frames (the list's and the scrollable state's)
        val library = arrayOf(
            e("androidx.compose.foundation.lazy.layout.LazyLayoutMeasureScope", "measure"), e("androidx.compose.foundation.lazy.LazyListState", "dispatchRawDelta"),
            e("androidx.compose.foundation.gestures.DefaultScrollableState", "dispatchRawDelta"),
        ) + harness
        // a card's own composable inside the same call
        val card = arrayOf(
            e("androidx.compose.runtime.ComposerImpl", "doCompose"), e("app.ytlite.ui.ComponentsKt", "VideoCard"),
            e("androidx.compose.foundation.lazy.LazyListState", "dispatchRawDelta"),
        ) + harness
        repeat(3) { b.add(library) }
        repeat(2) { b.add(card) }
        val p = b.build()
        assertEquals(5, p.busy)
        val kinds = p.kinds.toMap()
        assertEquals("only the two looks inside a card are this app's code", 2, kinds["this app's code"])
        assertEquals("the list's own dispatchRawDelta frame is kept, so every look has the lazy list in it", 5, kinds["lazy list"])
        assertEquals(listOf("ui.ComponentsKt.VideoCard" to 2), p.appFrames)
        assertTrue(p.leaves.toString(), p.leaves.contains("androidx.compose.foundation.lazy.layout.LazyLayoutMeasureScope.measure" to 3))
    }

    @Test fun a_stack_without_the_scroll_call_is_read_whole() {
        val b = UiProfileBuilder(20)
        b.add(arrayOf(e("android.text.StaticLayout", "<init>"), e("app.ytlite.ui.PerfTest\$step", "run"), e("android.os.Looper", "loop")))
        val p = b.build()
        assertEquals(1, p.kinds.toMap()["this app's code"])
        assertEquals(listOf("ui.PerfTest\$step.run" to 1), p.appFrames)
    }

    @Test fun garbage_collection_is_told_from_the_runtimes_counters_not_from_a_stack() {
        // 39,322 KB = 38.4 MB
        val gc = GcDelta(runs = 12, blockingRuns = 1, blockingMs = 14, allocatedKb = 39_322)
        assertEquals("Garbage collection while this part ran: 12 collections, 1 of them made a thread wait (14 ms in all); the app allocated 38.4 MB.", gc.line())
        val b = UiProfileBuilder(20)
        b.add(arrayOf(e("java.lang.Daemons\$FinalizerDaemon", "runInternal"), e("java.lang.Thread", "run")))
        b.add(arrayOf(e("android.os.MessageQueue", "nativePollOnce")))
        val p = b.build().copy(gc = gc)
        assertTrue("no stack kind is called garbage collection: " + p.kinds, p.kinds.none { it.first.contains("garbage") })
        val lines = p.lines()
        assertTrue(lines.toString(), lines.contains("  " + gc.line()))
        assertTrue(lines.toString(), lines.last().contains("what that costs was not measured"))
        assertEquals(listOf("The sampler took no samples.", gc.line()), UiProfile(gc = gc).lines())
        assertEquals(listOf("The sampler took no samples."), UiProfile().lines())
    }

    @Test fun the_sampler_keeps_a_bounded_number_of_names() {
        val b = UiProfileBuilder(20)
        // many different innermost frames cannot grow the maps without end
        repeat(5000) { b.add(arrayOf(e("some.Class$it", "run"))) }
        repeat(10) { b.add(arrayOf(e("some.Class0", "run"))) }
        val p = b.build()
        assertEquals(5010, p.samples)
        assertEquals(12, p.leaves.size)
        assertEquals("some.Class0.run" to 11, p.leaves.first())
    }

    @Test fun the_screen_tree_walk_is_told_by_who_asked_for_it() {
        val b = UiProfileBuilder(20)
        // the walk of the whole screen tree (a Region op per node), asked for by the accessibility bridge in three looks and by content capture in one
        val walk = arrayOf(
            e("android.graphics.Region", "nativeOp"), e("android.graphics.Region", "op"),
            e("androidx.compose.ui.platform.SemanticsUtils_androidKt", "getAllUncoveredSemanticsNodesToIntObjectMap"),
        )
        val accessibility = walk + arrayOf(e("androidx.compose.ui.platform.AndroidComposeViewAccessibilityDelegateCompat", "getCurrentSemanticsNodes"), e("android.os.Looper", "loop"))
        val capture = walk + arrayOf(e("androidx.compose.ui.contentcapture.AndroidContentCaptureManager", "onSemanticsChange"), e("android.os.Looper", "loop"))
        val other = arrayOf(e("androidx.compose.ui.semantics.SemanticsNode", "fillOneLayerOfSemanticsWrappers"), e("androidx.compose.ui.node.LayoutNode", "getCollapsedSemantics"))
        repeat(3) { b.add(accessibility) }
        repeat(1) { b.add(capture) }
        repeat(2) { b.add(other) }
        repeat(4) { b.add(arrayOf(e("android.os.MessageQueue", "nativePollOnce"))) }
        val p = b.build()
        val kinds = p.kinds.toMap()
        assertEquals(6, p.busy)
        assertEquals(3, kinds["screen reader: accessibility bridge"])
        assertEquals(1, kinds["screen reader: content capture"])
        assertEquals("no autofill in any look", null, kinds["screen reader: autofill"])
        assertEquals("the regions are in the four looks of the walk", 4, kinds["screen regions (android.graphics.Region)"])
        assertEquals("only the two looks of the plain tree reading have a frame in the semantics package", 2, kinds["semantics tree (what all three read)"])
    }

    @Test fun the_innermost_frames_are_kept_together_as_a_path_so_a_leaf_says_who_asked_for_it() {
        val b = UiProfileBuilder(20)
        val deep = arrayOf(
            e("android.graphics.Region", "nativeOp"), e("android.graphics.Region", "op"), e("androidx.compose.ui.platform.SemanticsUtils_androidKt", "getAll"),
            e("androidx.compose.ui.platform.AndroidComposeViewAccessibilityDelegateCompat", "getCurrentSemanticsNodes"), e("androidx.compose.ui.platform.AndroidComposeViewAccessibilityDelegateCompat", "onSendAccessibilityEvent"),
            e("android.os.Looper", "loop"),
        )
        repeat(3) { b.add(deep) }
        b.add(arrayOf(e("android.text.StaticLayout", "<init>"), e("app.ytlite.ui.ComponentsKt", "VideoCard")))
        val p = b.build()
        assertEquals(5, UiProfileBuilder.PATH_DEPTH)
        assertEquals(
            "Region.nativeOp < Region.op < SemanticsUtils_androidKt.getAll < AndroidComposeViewAccessibilityDelegateCompat.getCurrentSemanticsNodes < AndroidComposeViewAccessibilityDelegateCompat.onSendAccessibilityEvent" to 3,
            p.paths.first(),
        )
        assertEquals("a stack shorter than the depth is a shorter path", "StaticLayout.<init> < ComponentsKt.VideoCard" to 1, p.paths[1])
        val lines = p.lines()
        assertTrue(lines.toString(), lines.any { it.startsWith("  The innermost 5 frames together (each is called by the one after it), most often:") })
        assertTrue(lines.toString(), lines.any { it.startsWith("    75.0 %  Region.nativeOp < Region.op < ") })
        assertFalse("no paths: no such lines", UiProfile(samples = 2, busy = 1).lines().any { it.contains("innermost 5 frames") })
    }

    @Test fun a_path_stops_where_the_tests_own_scroll_call_begins() {
        val b = UiProfileBuilder(20)
        // under dispatchRawDelta the harness's own frames come next; they are no part of what asked for the work
        b.add(arrayOf(
            e("androidx.compose.foundation.lazy.layout.LazyLayoutMeasureScope", "measure"), e("androidx.compose.foundation.lazy.LazyListState", "dispatchRawDelta"),
            e("app.ytlite.ui.PerfScrolling\$slow\$1", "invoke"), e("android.os.Looper", "loop"),
        ))
        assertEquals(listOf("LazyLayoutMeasureScope.measure < LazyListState.dispatchRawDelta" to 1), b.build().paths)
    }

    @Test fun a_name_the_optimizer_made_up_is_marked_as_saying_nothing_about_whose_work_it_was() {
        assertTrue(merged("app.ytlite.ui.UiProfileBuilder\$build\$\$inlined\$sortedByDescending\$1.compare"))
        assertTrue(merged("app.ytlite.cast.Mdns\$\$ExternalSyntheticLambda1.run"))
        assertFalse(merged("androidx.compose.ui.platform.AndroidComposeView.dispatchDraw"))
        val b = UiProfileBuilder(20)
        repeat(4) { b.add(arrayOf(e("app.ytlite.ui.UiProfileBuilder\$build\$\$inlined\$sortedByDescending\$1", "compare"), e("java.util.TimSort", "sort"))) }
        val text = b.build().lines().joinToString("\n")
        assertTrue(text, text.contains("is a small function that the optimizer folded into one class with others"))
        // a profile whose frames are all real names has no such note
        val plain = UiProfileBuilder(20)
        repeat(4) { plain.add(arrayOf(e("androidx.compose.ui.node.LayoutNode", "measure"))) }
        assertFalse(plain.build().lines().joinToString("\n").contains("folded into one class"))
    }

    @Test fun the_bridge_kind_has_one_name_that_the_report_can_look_for() {
        val b = UiProfileBuilder(20)
        b.add(arrayOf(e("android.graphics.Region", "nativeOp"), e("androidx.compose.ui.platform.AndroidComposeViewAccessibilityDelegateCompat", "checkForSemanticsChanges")))
        assertEquals(listOf(UiProfileBuilder.KIND_BRIDGE), b.build().kinds.map { it.first }.filter { it == UiProfileBuilder.KIND_BRIDGE })
    }
}
