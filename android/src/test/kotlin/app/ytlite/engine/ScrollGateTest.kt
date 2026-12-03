package app.ytlite.engine

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The gate the lookups of the video cards wait at while a list is being scrolled (ScrollGate.kt). The times are shortened; each waits on events, not on a clock. */
class ScrollGateTest {
    @Before @After fun clean() = ScrollGate.reset()

    @Test fun a_lookup_is_not_held_when_no_list_has_moved() = runBlocking<Unit> {
        // a long quiet time that is NOT waited for when nothing has moved: the gate must not hold a lookup "just in case"
        ScrollGate.quietMs = 5_000
        withTimeout(1000) { ScrollGate.idle() }
    }

    @Test fun a_lookup_waits_while_a_list_moves_and_goes_on_a_moment_after_it_stops() = runBlocking<Unit> {
        ScrollGate.quietMs = 30
        ScrollGate.maxWaitMs = 20_000
        ScrollGate.begin()
        val waiting = async { ScrollGate.idle() }
        delay(150)
        assertFalse("the list is still moving", waiting.isCompleted)
        ScrollGate.end()
        withTimeout(5000) { waiting.await() }
    }

    @Test fun it_waits_for_every_list_that_moves() = runBlocking<Unit> {
        ScrollGate.quietMs = 20
        ScrollGate.maxWaitMs = 20_000
        ScrollGate.begin(); ScrollGate.begin()
        val waiting = async { ScrollGate.idle() }
        ScrollGate.end()
        delay(150)
        assertFalse("one list is still moving", waiting.isCompleted)
        ScrollGate.end()
        withTimeout(5000) { waiting.await() }
    }

    @Test fun a_list_that_never_stops_cannot_hold_a_lookup_back_for_good() = runBlocking<Unit> {
        ScrollGate.quietMs = 30
        ScrollGate.maxWaitMs = 120
        ScrollGate.begin()
        withTimeout(5000) { ScrollGate.idle() }
    }

    @Test fun a_stop_without_a_start_does_not_leave_the_gate_open_for_the_next_one() = runBlocking<Unit> {
        ScrollGate.quietMs = 10
        ScrollGate.maxWaitMs = 20_000
        ScrollGate.end(); ScrollGate.end()
        ScrollGate.begin()
        val waiting = async { ScrollGate.idle() }
        delay(150)
        assertFalse("the count must not have gone below nothing", waiting.isCompleted)
        ScrollGate.end()
        withTimeout(5000) { waiting.await() }
    }

    @Test fun the_quiet_time_after_a_stop_is_waited_for() = runBlocking<Unit> {
        ScrollGate.quietMs = 300
        ScrollGate.maxWaitMs = 20_000
        ScrollGate.begin(); ScrollGate.end()
        val t0 = System.nanoTime()
        withTimeout(10_000) { ScrollGate.idle() }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("waited about the quiet time ($ms ms)", ms >= 250)
    }
}
