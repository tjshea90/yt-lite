package app.ytlite.android

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The slow-call log: only a slow call is written down, the ring is bounded, and the report says which call it was. */
class SlowTest {
    @Before @After fun clear() = Slow.clear()

    @Test fun a_quick_call_leaves_no_trace() {
        Slow.note("quick", Slow.LIMIT_MS - 1)
        assertTrue(Slow.report(), Slow.report().contains("none since the app started"))
    }

    @Test fun a_slow_call_is_named_with_its_time() {
        Slow.note("attaching the video surface", 1873)
        val r = Slow.report()
        assertTrue(r, r.contains("1 since the app started"))
        assertTrue(r, r.contains("#1 attaching the video surface took 1873 ms"))
    }

    @Test fun the_ring_keeps_the_last_calls_and_counts_all() {
        repeat(Slow.KEEP + 6) { Slow.note("call $it", 300) }
        val r = Slow.report()
        assertTrue(r, r.contains("${Slow.KEEP + 6} since the app started, the last ${Slow.KEEP}"))
        assertFalse("the oldest are dropped", r.contains("call 0 took"))
        assertTrue(r, r.contains("call ${Slow.KEEP + 5} took 300 ms"))
        assertEquals(Slow.KEEP, r.lines().count { it.startsWith("  #") })
    }

    @Test fun time_returns_the_result_and_still_notes_when_the_block_throws() {
        assertEquals(7, Slow.time("fast") { 3 + 4 })
        runCatching { Slow.time("fails") { Thread.sleep(Slow.LIMIT_MS + 20); error("x") } }
        assertTrue(Slow.report(), Slow.report().contains("fails took"))
    }
}
