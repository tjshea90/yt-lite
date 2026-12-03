package app.ytlite.ui

import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The press feel of every card (Press.kt): which touches count as a press, and what the sink and the shade end at. */
class PressTest {
    private fun press() = PressInteraction.Press(Offset.Zero)

    private class Seen { val log = mutableListOf<Boolean>(); val call: (Boolean) -> Unit = { log += it } }

    @Test fun a_press_and_its_release_report_down_then_up() {
        val s = Seen(); val t = PressTracker(s.call)
        val p = press()
        assertTrue(t.tryEmit(p)); assertTrue(t.pressed)
        assertTrue(t.tryEmit(PressInteraction.Release(p))); assertFalse(t.pressed)
        assertEquals(listOf(true, false), s.log)
    }

    @Test fun a_cancel_ends_a_press_too() {
        val s = Seen(); val t = PressTracker(s.call)
        val p = press()
        t.tryEmit(p); t.tryEmit(PressInteraction.Cancel(p))
        assertFalse(t.pressed)
        assertEquals(listOf(true, false), s.log)
    }

    @Test fun two_fingers_are_one_press_until_both_are_up() {
        val s = Seen(); val t = PressTracker(s.call)
        val a = press(); val b = press()
        t.tryEmit(a); t.tryEmit(b)
        t.tryEmit(PressInteraction.Release(a))
        assertTrue("one finger still holds it", t.pressed)
        t.tryEmit(PressInteraction.Cancel(b))
        assertFalse(t.pressed)
        assertEquals("told when it turned over, not for every finger", listOf(true, false), s.log)
    }

    @Test fun the_end_of_a_press_it_never_saw_changes_nothing() {
        val s = Seen(); val t = PressTracker(s.call)
        t.tryEmit(PressInteraction.Release(press()))
        t.tryEmit(PressInteraction.Cancel(press()))
        assertFalse(t.pressed)
        assertEquals(emptyList<Boolean>(), s.log)
    }

    @Test fun focus_and_hover_are_not_presses() {
        val s = Seen(); val t = PressTracker(s.call)
        t.tryEmit(FocusInteraction.Focus())
        t.tryEmit(HoverInteraction.Enter())
        assertFalse(t.pressed)
        assertEquals(emptyList<Boolean>(), s.log)
    }

    @Test fun the_suspending_emit_counts_the_same_and_nothing_is_there_to_collect() = runBlocking {
        val s = Seen(); val t = PressTracker(s.call)
        val p = press()
        t.emit(p); assertTrue(t.pressed)
        t.emit(PressInteraction.Release(p)); assertFalse(t.pressed)
        assertEquals(listOf(true, false), s.log)
        assertEquals(emptyList<Any>(), t.interactions.toList())
    }

    /** a clock that runs a frame each time it is asked (one 60 Hz frame of time), without waiting */
    private class StepClock : MonotonicFrameClock {
        var now = 0L
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R { yield(); now += 16_666_667L; return onFrame(now) }
    }

    private fun near(want: Float, got: Float) = assertEquals(want, got, 0.001f)

    @Test fun held_it_sinks_and_shades_and_let_go_it_is_back_at_rest() = runBlocking {
        val scope = CoroutineScope(coroutineContext + StepClock() + Job(coroutineContext[Job]))
        val feel = PressFeel(scope)
        near(1f, feel.sink); near(0f, feel.shade)
        feel.press(true)
        scope.coroutineContext[Job]!!.children.toList().joinAll()
        near(0.97f, feel.sink); near(0.1f, feel.shade)
        feel.press(false)
        scope.coroutineContext[Job]!!.children.toList().joinAll()
        near(1f, feel.sink); near(0f, feel.shade)
        scope.coroutineContext[Job]!!.cancel()
    }

    @Test fun a_button_sinks_deeper_and_springs_back() = runBlocking {
        val scope = CoroutineScope(coroutineContext + StepClock() + Job(coroutineContext[Job]))
        val feel = PressFeel(scope).also { it.sinkTo = 0.88f }
        feel.press(true)
        scope.coroutineContext[Job]!!.children.toList().joinAll()
        near(0.88f, feel.sink)
        feel.press(false)
        scope.coroutineContext[Job]!!.children.toList().joinAll()
        near(1f, feel.sink)
        scope.coroutineContext[Job]!!.cancel()
    }

    @Test fun let_go_half_way_down_it_turns_around_from_where_it_is() = runBlocking {
        val scope = CoroutineScope(coroutineContext + StepClock() + Job(coroutineContext[Job]))
        val feel = PressFeel(scope)
        feel.press(true)
        repeat(3) { yield() }
        val half = feel.sink
        assertTrue("it is on its way down (was $half)", half < 1f && half > 0.97f - 0.001f)
        feel.press(false)
        repeat(2) { yield() }
        // it goes on from where it was: not jumped to rest, and not back to the bottom first
        val turning = feel.sink
        assertTrue("turning around from $half (now $turning)", turning >= half - 0.0005f && turning < 0.999f)
        scope.coroutineContext[Job]!!.children.toList().joinAll()
        near(1f, feel.sink); near(0f, feel.shade)
        scope.coroutineContext[Job]!!.cancel()
    }

    @Test fun a_card_that_left_the_screen_keeps_its_rest_and_makes_no_noise() = runBlocking {
        val job = Job(coroutineContext[Job])
        val feel = PressFeel(CoroutineScope(coroutineContext + StepClock() + job))
        job.cancel()
        feel.press(true)        // the scope is gone: nothing starts, nothing throws
        near(1f, feel.sink); near(0f, feel.shade)
    }
}
