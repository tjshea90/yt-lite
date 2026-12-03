package app.ytlite.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** one part of the performance test: what it is called, the longest it may take, and what it does */
class PerfStep(val title: String, val limitMs: Long, val run: suspend () -> Unit)

/** thrown by a step that cannot run here (no network, a setting this Android does not have): the report says [message], and the test goes on */
class PerfSkip(message: String) : Exception(message)

/**
 * Runs the steps one after another. The test drives screens and a decoder on a tablet nobody could try it on beforehand, so every step is
 * walled in: one that fails or runs over its time is written down ([onFail]) and the test goes on with the next; only a cancellation (the Stop
 * button, the app leaving the screen) ends it, and then too [restore] runs, so nothing is left changed.
 */
class PerfRunner(
    private val onStep: (index: Int, title: String) -> Unit,
    private val onFail: (title: String, why: String) -> Unit,
    private val afterStep: () -> Unit,
    private val restore: suspend () -> Unit,
) {
    suspend fun run(steps: List<PerfStep>) {
        try {
            for ((i, s) in steps.withIndex()) {
                onStep(i, s.title)
                try {
                    withTimeout(s.limitMs) { s.run() }
                } catch (e: TimeoutCancellationException) {
                    onFail(s.title, "took longer than ${s.limitMs / 1000} s and was stopped")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: PerfSkip) {
                    onFail(s.title, e.message ?: "skipped")
                } catch (e: Throwable) {
                    onFail(s.title, (e::class.simpleName ?: "error") + (e.message?.let { ": " + it.take(160) } ?: ""))
                }
                runCatching { afterStep() }
            }
        } finally {
            withContext(NonCancellable) { runCatching { restore() } }
        }
    }
}
