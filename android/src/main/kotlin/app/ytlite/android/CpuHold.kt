package app.ytlite.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock

/**
 * One thread of the lowest priority that only counts, so that one core is never idle and the governor (schedutil: the clock follows how busy the
 * cores have been) keeps the cluster's clock high. A scroll the app makes by itself gets none of the touch boost a finger's scroll may get, and the
 * governor lets a bursty load like a fling run at 850 to 1300 MHz of the 2001 the chip can do: in the performance report of 1.5.0 the fast flicks
 * missed 7.8 % of the refreshes at the clock the governor chose and 2.5 % with this thread running (the clock then stayed at 2001 MHz). Two users:
 * the test's experiment ([set]) and the scroll boost ([scroll], Settings → "Keep the processor fast while scrolling"). The thread runs while either
 * of them wants it and each one letting go leaves the other's want alone (the boost's delayed stop must not end the test's hold). It is a daemon,
 * ends by itself after 40 s whatever happens, and can never outlive the app.
 *
 * The main thread only flips two flags and posts one delayed message: the questions to the system (power saver? too hot?) and the starting of the
 * thread's own work are asked from the thread itself, or guarded, so that a scroll never waits for the system's answer.
 */
object CpuHold {
    private const val CAP_NS = 40_000_000_000L
    /** a 60 fps video's hold (the second step of the ladder in HalfRate) may run longer: it ends with the video, a pause, or the system's call to save power */
    private const val VIDEO_CAP_NS = 15L * 60_000_000_000L
    /** a flick is often followed by another, and a clock that fell back takes a while to climb again: the boost outlasts the scroll a little */
    private const val TAIL_MS = 400L
    /** the thread looks at the power state when it starts and then this often (its own work, not the main thread's) */
    private const val LOOK_NS = 2_000_000_000L
    /** after "no" (power saver, or the system asks to cool down) the boost is not tried again for this long: no thread per scroll on a tablet that says no */
    private const val AWAY_MS = 5_000L

    @Volatile private var spinner: Thread? = null
    @Volatile private var turns = 0L
    /** the test's hold ([set]) and the scroll boost ([scroll]): the thread runs while either is on */
    @Volatile private var held = false
    @Volatile private var scrolling = false
    /** the 60 fps ladder's hold ([video]) while a video that the window cannot keep up with plays */
    @Volatile private var video = false
    /** the system's power service (read once on the first scroll; the thread asks it, never the main thread) */
    @Volatile private var power: PowerManager? = null
    @Volatile private var awayUntil = 0L
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val stopLater = Runnable { setScrolling(false) }

    /** the performance test's experiment */
    fun set(on: Boolean) = update { held = on }

    private fun setScrolling(on: Boolean) = update { scrolling = on }

    @Synchronized private fun update(change: () -> Unit) {
        change()
        if (!(held || scrolling || video)) { spinner = null; return }      // the thread sees this and ends
        if (spinner?.isAlive == true) return                       // one at a time (a thread that ran out its 40 s, or gave way, is dead and does not count)
        val t = Thread({ spin(Thread.currentThread()) }, "perf-cpu-hold")
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        spinner = t
        // a process short of memory can fail to make a thread (an OutOfMemoryError, "pthread_create failed"): the boost is a help, never a need, so it does without
        try { t.start() } catch (_: Throwable) { spinner = null }
    }

    private fun spin(me: Thread) {
        val begin = System.nanoTime()
        var look = 0L                      // the first look is at once
        var x = 1.0
        while (spinner === me && (held || scrolling || video)) {
            val now = System.nanoTime()
            if (now - begin >= if (video) VIDEO_CAP_NS else CAP_NS) break
            if (now >= look) {
                look = now + LOOK_NS
                // only the boost gives way to power saver and to the system's call to cool down; the test's hold is an experiment that asked for it
                if (!held && !spare()) { awayUntil = SystemClock.elapsedRealtime() + AWAY_MS; break }
            }
            repeat(20_000) { x = x * 1.0000001 + 1e-9; if (x > 1e6) x = 1.0 }
        }
        turns += x.toLong()      // a read of the work: it cannot be removed as unused
    }

    /** best effort: a failed read is "go on" */
    private fun spare(): Boolean {
        val pm = power ?: return true
        return runCatching { !pm.isPowerSaveMode && pm.currentThermalStatus < PowerManager.THERMAL_STATUS_MODERATE }.getOrDefault(true)
    }

    /**
     * The 60 fps ladder's hold: [on] while the video plays and HalfRate says the processor should be held, off when it stops, pauses or the ladder moves on.
     * Gives way to power saver and to the system's call to cool down like the scroll boost. May be called often with the same value (the player's clock).
     */
    fun video(on: Boolean, c: Context) {
        if (video == on) return
        if (on) {
            if (power == null) power = c.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (SystemClock.elapsedRealtime() < awayUntil) return
        }
        update { video = on }
    }

    /**
     * The scroll boost: [on] when the first list starts moving, off when the last one stops (ends [TAIL_MS] later). Not while the tablet is on
     * power saver or has been told by the system to cool down (the thread asks, see [spin]). Called on the main thread.
     */
    fun scroll(on: Boolean, c: Context) {
        main.removeCallbacks(stopLater)
        if (!on) { main.postDelayed(stopLater, TAIL_MS); return }
        if (power == null) power = c.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (SystemClock.elapsedRealtime() < awayUntil) return
        setScrolling(true)
    }
}
