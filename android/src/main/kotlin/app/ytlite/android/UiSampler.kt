package app.ytlite.android

import android.os.Debug
import android.os.Looper
import app.ytlite.ui.GcDelta
import app.ytlite.ui.UiProfile
import app.ytlite.ui.UiProfileBuilder
import java.util.concurrent.ThreadLocalRandom

/**
 * What the UI thread is doing, seen from outside: a thread of its own looks at the main thread's stack about every [INTERVAL_MS] while a profile
 * part of the performance test (Settings → About) runs, and [UiProfileBuilder] counts what it saw. Looking at a stack stops the main thread while
 * the stack is read; what that costs this tablet was NOT measured (the report holds the same scrolling once without a sampler: compare). Three
 * choices keep it from making things worse than they have to be: the thread has the ordinary priority (a sampler held back by other threads
 * while it has the main thread stopped would stop it for longer), the gap between looks varies (17 to 23 ms, so the looks do not settle on one
 * moment of the 16.7 ms frame), and [end] does not wait for it (it is called on the main thread inside the part's last frames).
 * Beside the stacks, the runtime's garbage collection counters are read at both ends (the stack cannot show a wait for the collector).
 * Not running at any other time, so nothing here costs anything in everyday use.
 */
object UiSampler {
    private const val INTERVAL_MS = 20
    private var builder: UiProfileBuilder? = null
    private var thread: Thread? = null
    private var gcBefore: LongArray? = null

    @Synchronized fun begin() {
        end()
        val b = UiProfileBuilder(INTERVAL_MS)
        val main = Looper.getMainLooper().thread
        builder = b
        gcBefore = gcNow()
        thread = Thread({
            val rnd = ThreadLocalRandom.current()
            while (!Thread.currentThread().isInterrupted) {
                runCatching { b.add(main.stackTrace) }
                try { Thread.sleep(rnd.nextLong(INTERVAL_MS - 3L, INTERVAL_MS + 4L)) } catch (_: InterruptedException) { break }
            }
        }, "ui-sampler").apply { isDaemon = true; start() }
    }

    /** stops the sampler and returns what it saw; null when none was running */
    @Synchronized fun end(): UiProfile? {
        val t = thread ?: return null
        thread = null
        // not joined: a look that is under way ends on its own, and [UiProfileBuilder] takes it safely while the result is made
        t.interrupt()
        val before = gcBefore
        gcBefore = null
        val gc = gcDelta(before, gcNow())
        return builder?.build()?.copy(gc = gc).also { builder = null }
    }

    /** the runtime's counters: collections, those that made a thread wait, the ms that took, the bytes allocated (all since the process began); null: not given */
    private fun gcNow(): LongArray? {
        fun stat(name: String): Long? = runCatching { Debug.getRuntimeStat(name)?.trim()?.toLongOrNull() }.getOrNull()
        val runs = stat("art.gc.gc-count") ?: return null
        val blocking = stat("art.gc.blocking-gc-count") ?: return null
        val blockingMs = stat("art.gc.blocking-gc-time") ?: return null
        val bytes = stat("art.gc.bytes-allocated") ?: return null
        return longArrayOf(runs, blocking, blockingMs, bytes)
    }

    private fun gcDelta(a: LongArray?, b: LongArray?): GcDelta? =
        if (a == null || b == null) null
        else GcDelta((b[0] - a[0]).coerceAtLeast(0), (b[1] - a[1]).coerceAtLeast(0), (b[2] - a[2]).coerceAtLeast(0), ((b[3] - a[3]) / 1024).coerceAtLeast(0))
}
