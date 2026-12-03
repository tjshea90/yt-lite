package app.ytlite.android

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window

/**
 * The numbers behind "is it smooth", for the report on the account page, so the next round of tuning starts from facts and not from guesses.
 * The system times every frame this window draws (FrameMetrics, Android 7+); this counts them by length and by the step that took longest.
 * Counters only: nothing about what was on the screen. One small callback per drawn frame, on a thread of its own at background priority, and
 * only while the app is on the screen (see MainActivity). A video on a SurfaceView draws no window frames of its own, so playback itself is not
 * counted here; its dropped frames are in the report's "Last video" line.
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
    private const val LATE_NS = 17 * MS            // one frame of a 60 Hz panel (16.7 ms)
    private const val WORST = 5

    private val lock = Any()
    private var frames = 0L
    private var totalNs = 0L
    private var late = 0L
    private var over33 = 0L
    private var over100 = 0L
    private var over700 = 0L
    private var missed = 0L
    private val byStep = LongArray(STEPS.size)
    private val worstNs = LongArray(WORST)
    private val worstStep = Array(WORST) { "" }
    private var firstFrameNs = 0L
    private var sinceProcessStartMs = 0L

    private val thread by lazy { HandlerThread("frame-stats", Process.THREAD_PRIORITY_BACKGROUND).also { it.start() } }
    private val handler by lazy { Handler(thread.looper) }
    private var window: Window? = null

    private val listener = Window.OnFrameMetricsAvailableListener { _, fm, dropped -> add(fm, dropped) }

    /** while the activity is on the screen */
    fun attach(w: Window) {
        if (window === w) return
        detach()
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
        val total = fm.getMetric(FrameMetrics.TOTAL_DURATION)
        val first = fm.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L
        var step = 0
        var most = -1L
        if (total > LATE_NS) for (i in STEPS.indices) {
            val v = fm.getMetric(STEPS[i].first)
            if (v > most) { most = v; step = i }
        }
        synchronized(lock) {
            missed += dropped
            // the first frame is the whole inflation of the screen: counted apart, not as a stutter
            if (first) { if (firstFrameNs == 0L) firstFrameNs = total; return }
            frames++
            totalNs += total
            if (total <= LATE_NS) return
            late++
            if (total > 2 * LATE_NS) over33++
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
    }

    /** the report's lines (empty before the first frame was counted) */
    fun report(): String = synchronized(lock) {
        val sb = StringBuilder()
        if (sinceProcessStartMs > 0) {
            sb.append("Start: the first picture ").append(sinceProcessStartMs).append(" ms after the process was created")
            if (firstFrameNs > 0) sb.append(" (that frame took ").append(firstFrameNs / MS).append(" ms)")
            sb.append('\n')
        }
        if (frames == 0L) return@synchronized sb.toString()
        sb.append("Smoothness since the app started: ").append(frames).append(" frames drawn, average ").append(totalNs / frames / MS).append(" ms. Late (over 17 ms): ")
            .append(late).append(" = ").append(late * 100 / frames).append("%; over 33 ms ").append(over33).append(", over 100 ms ").append(over100)
            .append(", over 700 ms ").append(over700).append('\n')
        if (late > 0) {
            sb.append("  What the late frames spent most time on: ")
                .append(STEPS.indices.filter { byStep[it] > 0 }.sortedByDescending { byStep[it] }.joinToString(", ") { STEPS[it].second + " " + byStep[it] }).append('\n')
            sb.append("  Slowest: ").append((0 until WORST).filter { worstNs[it] > 0 }.joinToString(", ") { (worstNs[it] / MS).toString() + " ms (" + worstStep[it] + ")" }).append('\n')
        }
        if (missed > 0) sb.append("  (").append(missed).append(" frame readings were lost: the counter thread was busy)\n")
        sb.toString()
    }
}
