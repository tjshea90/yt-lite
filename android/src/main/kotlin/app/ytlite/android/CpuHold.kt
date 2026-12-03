package app.ytlite.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

/**
 * One thread of the lowest priority that only counts, so that one core is never idle and the governor (schedutil: the clock follows how busy the
 * cores have been) keeps the cluster's clock high. A scroll the app makes by itself gets none of the touch boost a finger's scroll may get, and the
 * governor lets a bursty load like a fling run at 850 to 1300 MHz of the 2001 the chip can do: in the performance report of 1.5.0 the fast flicks
 * missed 7.8 % of the refreshes at the clock the governor chose and 2.5 % with this thread running (the clock then stayed at 2001 MHz). Two users:
 * the test's experiment ([set]) and the scroll boost ([scroll], Settings → "Keep the processor fast while scrolling"). The thread runs while either
 * of them wants it and each one letting go leaves the other's want alone (the boost's delayed stop must not end the test's hold). It is a daemon,
 * ends by itself after 40 s whatever happens, and can never outlive the app.
 */
object CpuHold {
    private const val CAP_NS = 40_000_000_000L
    /** a flick is often followed by another, and a clock that fell back takes a while to climb again: the boost outlasts the scroll a little */
    private const val TAIL_MS = 400L

    @Volatile private var spinner: Thread? = null
    @Volatile private var turns = 0L
    /** the test's hold ([set]) and the scroll boost ([scroll]): the thread runs while either is on */
    @Volatile private var held = false
    @Volatile private var scrolling = false
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val stopLater = Runnable { setScrolling(false) }

    /** the performance test's experiment */
    fun set(on: Boolean) = update { held = on }

    private fun setScrolling(on: Boolean) = update { scrolling = on }

    @Synchronized private fun update(change: () -> Unit) {
        change()
        if (!(held || scrolling)) { spinner = null; return }      // the thread sees this and ends
        if (spinner?.isAlive == true) return                       // one at a time (a thread that ran out its 40 s is dead and does not count)
        val t = Thread({
            val me = Thread.currentThread()
            val end = System.nanoTime() + CAP_NS
            var x = 1.0
            while (spinner === me && (held || scrolling) && System.nanoTime() < end) {
                repeat(20_000) { x = x * 1.0000001 + 1e-9; if (x > 1e6) x = 1.0 }
            }
            turns += x.toLong()      // a read of the work: it cannot be removed as unused
        }, "perf-cpu-hold")
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        spinner = t
        t.start()
    }

    /**
     * The scroll boost: [on] when the first list starts moving, off when the last one stops (ends [TAIL_MS] later). Not while the tablet is on
     * power saver or has been told by the system to cool down. Called on the main thread.
     */
    fun scroll(on: Boolean, c: Context) {
        main.removeCallbacks(stopLater)
        if (!on) { main.postDelayed(stopLater, TAIL_MS); return }
        val pm = c.getSystemService(Context.POWER_SERVICE) as? PowerManager
        // best effort: a failed read is "go on"
        val spare = runCatching { pm == null || (!pm.isPowerSaveMode && pm.currentThermalStatus < PowerManager.THERMAL_STATUS_MODERATE) }.getOrDefault(true)
        if (spare) setScrolling(true)
    }
}
