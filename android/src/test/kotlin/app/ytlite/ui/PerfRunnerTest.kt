package app.ytlite.ui

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The performance test's runner: a step that fails or runs long must not end the test, and whatever the end, everything is put back. */
class PerfRunnerTest {
    private fun runner(log: MutableList<String>, restore: suspend () -> Unit = { log += "restore" }, after: () -> Unit = { log += "after" }) = PerfRunner(
        onStep = { i, t -> log += "step $i $t" }, onFail = { t, why -> log += "fail $t: $why" }, afterStep = after, restore = restore,
    )

    @Test fun steps_run_in_order_and_everything_is_put_back_at_the_end() {
        val log = mutableListOf<String>()
        runBlocking { runner(log).run(listOf(PerfStep("a", 1000) { log += "run a" }, PerfStep("b", 1000) { log += "run b" })) }
        assertEquals(listOf("step 0 a", "run a", "after", "step 1 b", "run b", "after", "restore"), log)
    }

    @Test fun a_step_that_fails_is_written_down_and_the_next_one_runs() {
        val log = mutableListOf<String>()
        runBlocking {
            runner(log).run(listOf(
                PerfStep("boom", 1000) { error("bad") },
                PerfStep("skipped", 1000) { throw PerfSkip("no network") },
                PerfStep("fine", 1000) { log += "run fine" },
            ))
        }
        assertTrue(log.toString(), log.contains("fail boom: IllegalStateException: bad"))
        assertTrue(log.toString(), log.contains("fail skipped: no network"))
        assertTrue(log.toString(), log.contains("run fine"))
        assertEquals("restore", log.last())
    }

    @Test fun a_step_that_runs_over_its_time_is_stopped() {
        val log = mutableListOf<String>()
        runBlocking {
            runner(log).run(listOf(PerfStep("slow", 1000) { delay(30_000); log += "never" }, PerfStep("next", 1000) { log += "run next" }))
        }
        assertTrue(log.toString(), log.contains("fail slow: took longer than 1 s and was stopped"))
        assertFalse(log.contains("never"))
        assertTrue(log.contains("run next"))
    }

    @Test fun stopping_the_test_puts_everything_back_and_runs_no_more_steps() {
        val log = mutableListOf<String>()
        runBlocking {
            val job = launch { runner(log).run(listOf(PerfStep("long", 60_000) { delay(60_000) }, PerfStep("never", 1000) { log += "never ran" })) }
            delay(150)
            job.cancelAndJoin()
        }
        assertTrue(log.toString(), log.contains("restore"))
        assertFalse(log.contains("never ran"))
        assertTrue("a stop is no failure: $log", log.none { it.startsWith("fail") })
    }

    @Test fun a_failing_restore_or_report_write_does_not_end_the_test() {
        val log = mutableListOf<String>()
        runBlocking {
            runner(log, restore = { error("restore broke") }, after = { error("disk full") }).run(listOf(PerfStep("a", 1000) { log += "run a" }, PerfStep("b", 1000) { log += "run b" }))
        }
        assertEquals(listOf("step 0 a", "run a", "step 1 b", "run b"), log)
    }
}
