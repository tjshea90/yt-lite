package app.ytlite.android

import org.junit.Assert.assertEquals
import org.junit.Test

/** Frames counted against the screen's own refresh: 15.3 ms on the 65.3 Hz tablet. */
class RefreshesOverTest {
    private val one = refreshNanos(65.3f)
    private fun ms(v: Double) = (v * 1_000_000).toLong()

    @Test fun at65Hz() {
        assertEquals(0, refreshesOver(ms(15.0), one))
        assertEquals(1, refreshesOver(ms(16.0), one))
        assertEquals(1, refreshesOver(ms(30.0), one))
        assertEquals(2, refreshesOver(ms(31.0), one))
    }

    @Test fun aRateThatMakesNoSenseCountsNothing() {
        assertEquals(0L, refreshNanos(0f))
        assertEquals(0L, refreshNanos(-1f))
        assertEquals(0L, refreshNanos(Float.NaN))
        assertEquals(0, refreshesOver(ms(100.0), 0))
    }
}
