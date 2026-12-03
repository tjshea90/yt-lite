package app.ytlite.android

import android.os.Looper
import android.os.Process
import app.ytlite.ui.UiProfile
import app.ytlite.ui.UiProfileBuilder

/**
 * What the UI thread is doing, seen from outside: a thread of its own at the lowest priority looks at the main thread's stack every
 * [INTERVAL_MS] while a profile part of the performance test (Settings → About) runs, and [UiProfileBuilder] counts what it saw. Looking at a
 * stack stops the main thread for a moment (a few hundred microseconds on this tablet's small cores), about 1.5 % of its time at this rate: the
 * report says the part is a bit slower for it. Not running at any other time, so nothing here costs anything in everyday use.
 */
object UiSampler {
    private const val INTERVAL_MS = 20
    private var builder: UiProfileBuilder? = null
    private var thread: Thread? = null

    @Synchronized fun begin() {
        end()
        val b = UiProfileBuilder(INTERVAL_MS)
        val main = Looper.getMainLooper().thread
        builder = b
        thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST)
            while (!Thread.currentThread().isInterrupted) {
                runCatching { b.add(main.stackTrace) }
                try { Thread.sleep(INTERVAL_MS.toLong()) } catch (_: InterruptedException) { break }
            }
        }, "ui-sampler").apply { isDaemon = true; start() }
    }

    /** stops the sampler and returns what it saw; null when none was running */
    @Synchronized fun end(): UiProfile? {
        val t = thread ?: return null
        thread = null
        t.interrupt()
        runCatching { t.join(300) }
        return builder?.build().also { builder = null }
    }
}
