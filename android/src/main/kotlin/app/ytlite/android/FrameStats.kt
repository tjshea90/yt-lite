package app.ytlite.android

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import app.ytlite.ui.FrameTimes
import app.ytlite.ui.PerfReport

/** how many of this screen's own refreshes a frame took longer than: 0, 1, or 2 (two or more); 0 while the refresh time is not known */
internal fun refreshesOver(totalNs: Long, refreshNs: Long): Int = when {
    refreshNs <= 0 || totalNs <= refreshNs -> 0
    totalNs <= 2 * refreshNs -> 1
    else -> 2
}

/** one refresh of a screen of [hz] in nanoseconds; 0 for a rate that makes no sense */
internal fun refreshNanos(hz: Float): Long = if (hz > 0f) (1_000_000_000.0 / hz).toLong() else 0L

/**
 * The numbers behind "is it smooth", for the report on the account page, so the next round of tuning starts from facts and not from guesses.
 * The system times every frame this window draws (FrameMetrics, Android 7+); this counts them by length and by the step that took longest.
 * Counters only: nothing about what was on the screen. One small callback per drawn frame, on a thread of its own at background priority, and
 * only while the app is on the screen (see MainActivity). A video on a SurfaceView draws no window frames of its own, so playback itself is not
 * counted here; its dropped frames are in the report's "Last video" line.
 * The performance test (Settings → About) counts a part of its own beside the run's: [partBegin] / [partEnd].
 */
object FrameStats {
    /** the steps of a frame, as FrameMetrics names them; the UI thread's work (recomposition runs in the animation step) comes first, the GPU's last */
    private val STEPS = arrayOf(
        FrameMetrics.INPUT_HANDLING_DURATION to "input",
        FrameMetrics.ANIMATION_DURATION to "recomposition and animation",
        FrameMetrics.LAYOUT_MEASURE_DURATION to "layout",
        FrameMetrics.DRAW_DURATION to "drawing (recording)",
        FrameMetrics.SYNC_DURATION to "upload to the GPU",
        FrameMetrics.COMMAND_ISSUE_DURATION to "GPU commands",
        FrameMetrics.SWAP_BUFFERS_DURATION to "waiting for the GPU",
        FrameMetrics.UNKNOWN_DELAY_DURATION to "UI thread busy before the frame",
    )
    private const val MS = 1_000_000L
    private const val OVER33_NS = 33_333_334L   // two frames of a 60 Hz panel is 33.3 ms, not 34
    private const val LATE_NS = 17 * MS            // one frame of a 60 Hz panel (16.7 ms)
    private const val WORST = 5
    private const val HIST_MS = 100                // frames are counted by whole milliseconds up to here (the last bucket: more than 99 ms; see PerfReport.upTo)

    /** frames counted by length and by the step that took longest: one for the whole run of the app, one for a part of the performance test */
    private class Counts {
        var frames = 0L
        var totalNs = 0L
        var late = 0L
        var over33 = 0L
        var over100 = 0L
        var over700 = 0L
        /** frames longer than one and than two refreshes of this screen (see [refreshesOver]) */
        var overOne = 0L
        var overTwo = 0L
        val byStep = LongArray(STEPS.size)
        /** the same for the frames that missed a refresh of the screen (over 33 ms): the ones a person sees */
        val byStep33 = LongArray(STEPS.size)
        /** frames by length, rounded up to whole milliseconds: bucket i = "i ms or less" */
        val hist = IntArray(HIST_MS + 1)
        val worstNs = LongArray(WORST)
        val worstStep = Array(WORST) { "" }

        fun add(total: Long, step: Int, refreshes: Int) {
            frames++
            if (refreshes >= 1) overOne++
            if (refreshes >= 2) overTwo++
            totalNs += total
            hist[((total + MS - 1) / MS).coerceIn(0L, HIST_MS.toLong()).toInt()]++
            if (total <= LATE_NS) return
            late++
            if (total > OVER33_NS) { over33++; byStep33[step]++ }
            if (total > 100 * MS) over100++
            if (total > 700 * MS) over700++
            byStep[step]++
            // keep the slowest few, slowest first
            var at = WORST
            while (at > 0 && total > worstNs[at - 1]) at--
            if (at < WORST) {
                for (j in WORST - 1 downTo at + 1) { worstNs[j] = worstNs[j - 1]; worstStep[j] = worstStep[j - 1] }
                worstNs[at] = total; worstStep[at] = STEPS[step].second
            }
        }

        /** the lines of the report: what the late frames spent most time on, and the slowest */
        fun steps(): List<Pair<String, Long>> = STEPS.indices.filter { byStep[it] > 0 }.sortedByDescending { byStep[it] }.map { STEPS[it].second to byStep[it] }
        fun steps33(): List<Pair<String, Long>> = STEPS.indices.filter { byStep33[it] > 0 }.sortedByDescending { byStep33[it] }.map { STEPS[it].second to byStep33[it] }
        fun worst(): List<Pair<Long, String>> = (0 until WORST).filter { worstNs[it] > 0 }.map { worstNs[it] / MS to worstStep[it] }

        /** how long a frame took, in ms, that [q] of the frames did not take longer than (0.5: the middle one, 0.9: nine in ten) */
        fun quantileMs(q: Double): Long {
            if (frames == 0L) return 0
            val need = kotlin.math.ceil(frames * q).toLong().coerceAtLeast(1)
            var cum = 0L
            for (i in hist.indices) { cum += hist[i]; if (cum >= need) return i.toLong() }
            return HIST_MS.toLong()
        }
    }

    private val lock = Any()
    private val all = Counts()
    private var part: Counts? = null
    private var missed = 0L
    private var firstFrameNs = 0L
    private var sinceProcessStartMs = 0L

    private val thread by lazy { HandlerThread("frame-stats", Process.THREAD_PRIORITY_BACKGROUND).also { it.start() } }
    private val handler by lazy { Handler(thread.looper) }
    private var window: Window? = null
    /** one refresh of this screen, read at the first [attach] (65.3 Hz on the tablet: 15.3 ms, not the 16.7 of 60 Hz); 0: not known */
    @Volatile private var refreshNs = 0L

    private val listener = Window.OnFrameMetricsAvailableListener { _, fm, dropped -> add(fm, dropped) }

    /** while the activity is on the screen */
    fun attach(w: Window) {
        if (window === w) return
        detach()
        if (refreshNs == 0L) runCatching { @Suppress("DEPRECATION") val hz = w.windowManager.defaultDisplay.refreshRate; refreshNs = refreshNanos(hz) }
        runCatching { w.addOnFrameMetricsAvailableListener(listener, handler); window = w }
    }

    fun detach() {
        window?.let { runCatching { it.removeOnFrameMetricsAvailableListener(listener) } }
        window = null
    }

    /** the activity's first draw: how long after the process was created the first picture of the app was on its way to the screen */
    fun firstDraw() {
        synchronized(lock) { if (sinceProcessStartMs == 0L) sinceProcessStartMs = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime() }
    }

    private fun add(fm: FrameMetrics, dropped: Int) {
        // a frame cannot take less than nothing: whatever a vendor's timestamps say, the counters below need a length of 0 or more (this listener
        // runs whenever the app is on the screen, and an index below the histogram would end the process)
        val total = fm.getMetric(FrameMetrics.TOTAL_DURATION).coerceAtLeast(0)
        val first = fm.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L
        var step = 0
        var most = -1L
        if (total > LATE_NS) for (i in STEPS.indices) {
            val v = fm.getMetric(STEPS[i].first)
            if (v > most) { most = v; step = i }
        }
        val refreshes = refreshesOver(total, refreshNs)
        synchronized(lock) {
            missed += dropped
            // the first frame is the whole inflation of the screen: counted apart, not as a stutter
            if (first) { if (firstFrameNs == 0L) firstFrameNs = total; return }
            all.add(total, step, refreshes)
            part?.add(total, step, refreshes)
        }
    }

    /** how many frames the window has drawn since the app was started (the first, whole-screen frame not counted); the player reads it to see what the screen manages */
    fun framesDrawn(): Long = synchronized(lock) { all.frames }

    /** the performance test starts counting a part of its own (the run's count goes on beside it) */
    fun partBegin() { synchronized(lock) { part = Counts() } }

    /** ... and ends it: what the window drew since [partBegin]; null when none was begun */
    fun partEnd(): FrameTimes? = synchronized(lock) {
        val c = part ?: return@synchronized null
        part = null
        FrameTimes(
            frames = c.frames, avgMs = if (c.frames > 0) c.totalNs / c.frames / MS else 0,
            late = c.late, over33 = c.over33, over100 = c.over100, over700 = c.over700,
            steps = c.steps(), worst = c.worst(),
            medianMs = c.quantileMs(0.5), p90Ms = c.quantileMs(0.9), steps33 = c.steps33(),
        )
    }

    /** nanoseconds as milliseconds with one decimal, no locale in it */
    private fun tenths(ns: Long): String = ((ns + 50_000) / 100_000).let { "${it / 10}.${it % 10}" }

    /** the report's lines (empty before the first frame was counted) */
    fun report(): String = synchronized(lock) {
        val sb = StringBuilder()
        if (sinceProcessStartMs > 0) {
            sb.append("Start: the first picture ").append(sinceProcessStartMs).append(" ms after the process was created")
            if (firstFrameNs > 0) sb.append(" (that frame took ").append(firstFrameNs / MS).append(" ms)")
            sb.append('\n')
        }
        val c = all
        if (c.frames == 0L) return@synchronized sb.toString()
        sb.append("Smoothness since the app started: ").append(c.frames).append(" frames drawn, average ").append(c.totalNs / c.frames / MS).append(" ms (half took ")
            .append(PerfReport.upTo(c.quantileMs(0.5))).append(", nine in ten ").append(PerfReport.upTo(c.quantileMs(0.9))).append("). Missed a refresh (over 33 ms): ")
            .append(c.over33).append(" = ").append(c.over33 * 100 / c.frames).append("%; over 100 ms ").append(c.over100)
            .append(", over 700 ms ").append(c.over700).append(". Over the 60 Hz budget (17 ms): ").append(c.late).append(" = ").append(c.late * 100 / c.frames).append("%\n")
        val one = refreshNs
        if (one > 0) sb.append("  Against this screen's own refresh of ").append(tenths(one)).append(" ms: over one (").append(tenths(one)).append(" ms): ")
            .append(c.overOne).append(" = ").append(c.overOne * 100 / c.frames).append("%; over two (").append(tenths(2 * one)).append(" ms): ")
            .append(c.overTwo).append(" = ").append(c.overTwo * 100 / c.frames).append("%\n")
        if (c.over33 > 0) sb.append("  What the frames over 33 ms spent most time on: ")
            .append(c.steps33().joinToString(", ") { it.first + " " + it.second }).append('\n')
        if (c.late > 0) {
            sb.append("  What the late frames spent most time on: ")
                .append(c.steps().joinToString(", ") { it.first + " " + it.second }).append('\n')
            sb.append("  Slowest: ").append(c.worst().joinToString(", ") { it.first.toString() + " ms (" + it.second + ")" }).append('\n')
        }
        if (missed > 0) sb.append("  (").append(missed).append(" frame readings were lost: the counter thread was busy)\n")
        sb.toString()
    }
}
