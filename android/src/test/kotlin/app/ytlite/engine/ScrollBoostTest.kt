package app.ytlite.engine

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The scroll boost (the processor's clock is kept up while a list is scrolled): what the gate tells the app, and who decides whether it is
 * wanted. The hold itself (a thread of the lowest priority, CpuHold.kt) needs a tablet; this is only the part that tells it when.
 */
class ScrollBoostTest {
    @Before @After fun clean() = ScrollGate.reset()

    private fun told(): MutableList<Boolean> = mutableListOf<Boolean>().also { log -> ScrollGate.onMoving = { log += it } }

    @Test fun the_first_list_that_moves_and_the_last_that_stops_are_told_and_nothing_between() {
        val log = told()
        ScrollGate.begin()                     // a finger on the first list
        ScrollGate.begin()                     // a second list moves too (a fling and a drag overlapping)
        ScrollGate.end()                       // one of them stops: the other still moves
        assertEquals("only the first start is told", listOf(true), log)
        ScrollGate.end()
        assertEquals(listOf(true, false), log)
    }

    @Test fun every_scroll_after_a_stop_is_told_again() {
        val log = told()
        repeat(3) { ScrollGate.begin(); ScrollGate.end() }
        assertEquals(listOf(true, false, true, false, true, false), log)
    }

    @Test fun a_stop_without_a_start_tells_nothing_and_leaves_the_count_at_zero() {
        val log = told()
        ScrollGate.end()
        assertTrue("an end that was never begun is not 'the last list stopped'", log.isEmpty())
        ScrollGate.begin()
        assertEquals("the count did not go below zero", listOf(true), log)
    }

    @Test fun a_hook_that_fails_never_breaks_the_scroll_or_the_count() {
        // the boost is an extra: a failure in it (a thread that could not be made, say) must not come out of the list's effect and take the app with it
        ScrollGate.onMoving = { error("the clock boost failed") }
        ScrollGate.begin()
        assertTrue(ScrollGate.isMoving)
        ScrollGate.end()
        assertFalse(ScrollGate.isMoving)
        // and the gate tells the next scroll as if nothing had happened
        val log = told()
        ScrollGate.begin(); ScrollGate.end()
        assertEquals(listOf(true, false), log)
    }

    @Test fun a_list_is_moving_from_the_first_start_to_the_last_stop() {
        assertFalse(ScrollGate.isMoving)
        ScrollGate.begin(); ScrollGate.begin()
        assertTrue(ScrollGate.isMoving)
        ScrollGate.end()
        assertTrue("one list still moves", ScrollGate.isMoving)
        ScrollGate.end()
        assertFalse(ScrollGate.isMoving)
        // a stop that was never begun leaves it still
        ScrollGate.end()
        assertFalse(ScrollGate.isMoving)
    }

    @Test fun without_a_listener_the_gate_works_as_before() {
        ScrollGate.onMoving = null
        ScrollGate.begin(); ScrollGate.end()
    }

    @Test fun the_tests_word_counts_first_then_the_persons_then_the_device() {
        // the performance test forces it one way or the other for the parts that must run plain or boosted
        assertFalse(ScrollGate.boostWanted(forced = false, setting = true, lowRam = true))
        assertTrue(ScrollGate.boostWanted(forced = true, setting = false, lowRam = false))
        // the person's choice, once made, is kept whatever the device is
        assertFalse(ScrollGate.boostWanted(forced = null, setting = false, lowRam = true))
        assertTrue(ScrollGate.boostWanted(forced = null, setting = true, lowRam = false))
        // never chosen: on for a low-RAM (Go) device (the tablet this app is made for), off on any other
        assertTrue(ScrollGate.boostWanted(forced = null, setting = null, lowRam = true))
        assertFalse(ScrollGate.boostWanted(forced = null, setting = null, lowRam = false))
    }
}
