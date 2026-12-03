package app.ytlite.ui

import org.junit.Assert.assertEquals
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
        assertEquals(3_560L, s.avgUs)               // (90*2 + 8*10 + 2*20) / 100 = 3.0 ms ... plus nothing else: see below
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
}
