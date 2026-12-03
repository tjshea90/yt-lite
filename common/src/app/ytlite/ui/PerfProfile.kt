package app.ytlite.ui

/**
 * The three kinds of evidence the performance test collects besides the system's frame times, all as plain data with pure functions so the
 * numbers and the words can be checked without a tablet:
 *  - [StepTimes]: how long the app's own scroll step took (the UI thread's share of a frame, no GPU in it),
 *  - [ClockStats]: the CPU and GPU clocks read while a part ran (does the tablet run slower in one part than in another?),
 *  - [UiProfile]: what the UI thread was doing, from a sampler that looked at its stack every few milliseconds ([UiProfileBuilder]).
 */

private fun ms1(us: Long): String = "${us / 1000}.${(us % 1000) / 100}"

/**
 * How long each step of a slow scroll took inside its frame: the list is moved by the frame's own callback, so a step is the measuring, laying
 * out and (for a card that comes into view) composing, on the UI thread. Everything the GPU does is not in it.
 */
data class StepTimes(
    val count: Int = 0,
    val avgUs: Long = 0,
    val p95Us: Long = 0,
    val maxUs: Long = 0,
    val over8ms: Int = 0,
    val over16ms: Int = 0,
) {
    fun line(): String =
        "The app's own scroll step (measuring, laying out and composing what comes into view, on the UI thread; no GPU in it): $count steps, " +
            "${ms1(avgUs)} ms on average, 95 in 100 took ${ms1(p95Us)} ms or less, slowest ${ms1(maxUs)} ms; over 8 ms: $over8ms, over 16 ms: $over16ms."

    companion object {
        /** the first [n] durations in [nanos]; null when there are none */
        fun of(nanos: LongArray, n: Int): StepTimes? {
            val k = n.coerceIn(0, nanos.size)
            if (k == 0) return null
            val s = nanos.copyOf(k).also { it.sort() }
            val sum = s.fold(0L) { a, b -> a + b }
            val p95 = s[(kotlin.math.ceil(k * 0.95).toInt() - 1).coerceIn(0, k - 1)]
            return StepTimes(
                count = k, avgUs = sum / k / 1000, p95Us = p95 / 1000, maxUs = s[k - 1] / 1000,
                over8ms = s.count { it > 8_000_000L }, over16ms = s.count { it > 16_000_000L },
            )
        }
    }
}

/** one reading of the clocks, in kHz; 0: the tablet did not say */
data class ClockReading(val cpuKHz: Int = 0, val gpuKHz: Int = 0)

/** the clocks over a part: how many readings, and the lowest, mean and highest of each in MHz (0: never readable) */
data class ClockStats(
    val readings: Int = 0,
    val cpuMin: Int = 0, val cpuAvg: Int = 0, val cpuMax: Int = 0,
    val gpuMin: Int = 0, val gpuAvg: Int = 0, val gpuMax: Int = 0,
) {
    fun line(): String {
        val cpu = if (cpuMax > 0) "CPU (core 0) lowest $cpuMin MHz, average $cpuAvg, highest $cpuMax" else "CPU clock not readable"
        val gpu = if (gpuMax > 0) "; GPU lowest $gpuMin MHz, average $gpuAvg, highest $gpuMax" else ""
        return "Clocks while this part ran ($readings readings): $cpu$gpu."
    }

    companion object {
        fun of(r: List<ClockReading>): ClockStats? {
            if (r.isEmpty()) return null
            fun stat(v: List<Int>): Triple<Int, Int, Int> =
                if (v.isEmpty()) Triple(0, 0, 0) else Triple(v.min() / 1000, (v.sumOf { it.toLong() } / v.size / 1000).toInt(), v.max() / 1000)
            val (cl, ca, ch) = stat(r.map { it.cpuKHz }.filter { it > 0 })
            val (gl, ga, gh) = stat(r.map { it.gpuKHz }.filter { it > 0 })
            if (ch == 0 && gh == 0) return null
            return ClockStats(r.size, cl, ca, ch, gl, ga, gh)
        }
    }
}

/**
 * What ART's garbage collector did while a profile part ran, from the runtime's own counters read before and after ([runs] collections, [blockingRuns]
 * of them made a thread wait, [blockingMs] the time that took, [allocatedKb] what the app allocated). The UI thread's stack cannot show this: a thread
 * that waits for the collector is inside the runtime, not in a Java frame.
 */
data class GcDelta(val runs: Long = 0, val blockingRuns: Long = 0, val blockingMs: Long = 0, val allocatedKb: Long = 0) {
    fun line(): String =
        "Garbage collection while this part ran: $runs collections, $blockingRuns of them made a thread wait ($blockingMs ms in all); " +
            "the app allocated ${allocatedKb / 1024}.${allocatedKb % 1024 * 10 / 1024} MB."
}

/**
 * What the UI thread did while a profile part ran: [samples] looks at its stack, [busy] of them in something other than waiting for the next
 * message; of those, how many had code of each kind somewhere in the stack ([kinds]), what the innermost frame was ([leaves]) and the innermost
 * frame of this app's own code ([appFrames]). Counts, most first. [gc]: the collector's counters over the same part, when the runtime gives them.
 */
data class UiProfile(
    val intervalMs: Int = 0,
    val samples: Int = 0,
    val busy: Int = 0,
    val kinds: List<Pair<String, Int>> = emptyList(),
    val leaves: List<Pair<String, Int>> = emptyList(),
    val appFrames: List<Pair<String, Int>> = emptyList(),
    val gc: GcDelta? = null,
    /** the innermost [UiProfileBuilder.PATH_DEPTH] frames together, innermost first ("Region.nativeOp < Region.op < ..."), most often first: who calls the leaf */
    val paths: List<Pair<String, Int>> = emptyList(),
) {
    fun lines(): List<String> {
        if (samples == 0) return listOfNotNull("The sampler took no samples.", gc?.line())
        fun pct(n: Int) = PerfReport.percent(n.toLong(), busy.toLong())
        val out = mutableListOf(
            "Where the UI thread's time went: its stack was looked at every $intervalMs ms, $samples times; it was busy in $busy of them = " +
                "${PerfReport.percent(busy.toLong(), samples.toLong())} % (idle: waiting for the next frame or message).",
        )
        if (busy > 0) {
            if (kinds.isNotEmpty()) out += "  Busy looks that had code of this kind anywhere in the stack (a look can be in several): " + kinds.joinToString(", ") { "${it.first} ${pct(it.second)} %" }
            if (leaves.isNotEmpty()) out += "  The innermost frame, most often: " + leaves.joinToString(", ") { "${it.first} ${pct(it.second)} %" }
            if (appFrames.isNotEmpty()) out += "  The innermost frame of this app's own code, most often: " + appFrames.joinToString(", ") { "${it.first} ${pct(it.second)} %" }
            if (paths.isNotEmpty()) {
                out += "  The innermost ${UiProfileBuilder.PATH_DEPTH} frames together (each is called by the one after it), most often:"
                paths.forEach { out += "    ${pct(it.second)} %  ${it.first}" }
            }
        }
        if (busy > 0 && (leaves + appFrames + paths).any { merged(it.first) })
            out += "  (A name with \$\$inlined\$ or ExternalSyntheticLambda in it is a small function that the optimizer folded into one class with others: the name is one of several, it does not say whose work it was; read the frames around it.)"
        gc?.let { out += "  " + it.line() }
        out += "  (The sampler itself stops the UI thread for a moment at each look; what that costs was not measured: the same scrolling is in the report once without a sampler, compare the frame lines.)"
        return out
    }
}

/** a frame name that R8 made up when it folded small functions into one class (a comparator, a lambda): it says nothing about who owned the work */
internal fun merged(name: String): Boolean = name.contains("\$\$inlined\$") || name.contains("ExternalSyntheticLambda")

/**
 * Collects the samples. The sampler (android/UiSampler.kt) hands over the main thread's stack, innermost frame first; this decides what it
 * was doing. Pure and bounded (at most [LIMIT] different names are kept), so it can be tested with made-up stacks.
 */
class UiProfileBuilder(private val intervalMs: Int) {
    private var samples = 0
    private var busy = 0
    private val kindCounts = IntArray(KINDS.size)
    private val leaves = HashMap<String, Int>()
    private val appFrames = HashMap<String, Int>()
    private val paths = HashMap<String, Int>()

    @Synchronized fun add(stack: Array<StackTraceElement>) {
        samples++
        val top = stack.firstOrNull() ?: return
        // waiting for the next message is what a thread with nothing to do looks like
        if (top.className == "android.os.MessageQueue" && top.methodName == "nativePollOnce") return
        busy++
        // The test moves a list by calling dispatchRawDelta from its own scroll step, so in those parts the frames outside the outermost such
        // call are the test's own (its lambdas are app.ytlite.ui.Perf...), not work of the app: they would count as "this app's code" and be
        // named as the innermost app frame whenever the work was in library code. Everything from there outwards is left out.
        var end = stack.size
        for (i in stack.indices.reversed()) if (stack[i].methodName == "dispatchRawDelta") { end = i + 1; break }
        var seen = 0
        var app: String? = null
        for (n in 0 until end) {
            val e = stack[n]
            val c = e.className
            for (i in KINDS.indices) if (seen and (1 shl i) == 0 && KINDS[i].matches(c, e.methodName)) seen = seen or (1 shl i)
            if (app == null && c.startsWith("app.ytlite.")) app = c.removePrefix("app.ytlite.") + "." + e.methodName
        }
        for (i in KINDS.indices) if (seen and (1 shl i) != 0) kindCounts[i]++
        bump(leaves, top.className + "." + top.methodName)
        app?.let { bump(appFrames, it) }
        bump(paths, path(stack, end))
    }

    /** the innermost frames as "Class.method < Class.method < ...": a leaf alone does not say who asked for it (an R8-merged comparator, a Region op) */
    private fun path(stack: Array<StackTraceElement>, end: Int): String = buildString {
        for (n in 0 until minOf(end, PATH_DEPTH)) {
            if (n > 0) append(" < ")
            append(stack[n].className.substringAfterLast('.')).append('.').append(stack[n].methodName)
        }
    }

    private fun bump(m: HashMap<String, Int>, key: String) {
        if (m.size < LIMIT || key in m) m[key] = (m[key] ?: 0) + 1
    }

    @Synchronized fun build(): UiProfile = UiProfile(
        intervalMs = intervalMs, samples = samples, busy = busy,
        kinds = KINDS.indices.filter { kindCounts[it] > 0 }.sortedByDescending { kindCounts[it] }.map { KINDS[it].name to kindCounts[it] },
        leaves = top(leaves, 12), appFrames = top(appFrames, 10), paths = top(paths, 8),
    )

    private fun top(m: Map<String, Int>, n: Int): List<Pair<String, Int>> = m.entries.sortedByDescending { it.value }.take(n).map { it.key to it.value }

    /** a kind of work, found by the class of any frame (or, for the waits, by the method of a frame) */
    private class Kind(val name: String, val prefixes: List<String> = emptyList(), val methods: List<String> = emptyList()) {
        fun matches(cls: String, method: String): Boolean = prefixes.any { cls.startsWith(it) } || (methods.isNotEmpty() && method in methods)
    }

    companion object {
        private const val LIMIT = 3000
        /** how many of the innermost frames make a path (see [UiProfile.paths]) */
        const val PATH_DEPTH = 5
        /** the kind that is Compose's accessibility bridge: the report's verdict names its share of the UI thread */
        const val KIND_BRIDGE = "screen reader: accessibility bridge"
        private val KINDS = listOf(
            // the walk of the whole screen tree that a screen reader, content capture or autofill makes at every change: the first report's profile
            // had 15 to 19 % of the busy looks in it (Region.nativeOp, SemanticsNode.fillOneLayerOfSemanticsWrappers), these say which consumer asked
            Kind(KIND_BRIDGE, listOf("androidx.compose.ui.platform.AndroidComposeViewAccessibilityDelegateCompat", "androidx.compose.ui.platform.AndroidAccessibilityManager")),
            Kind("screen reader: content capture", listOf("androidx.compose.ui.contentcapture.", "androidx.compose.ui.platform.coreshims.")),
            Kind("screen reader: autofill", listOf("androidx.compose.ui.autofill.")),
            Kind("semantics tree (what all three read)", listOf("androidx.compose.ui.semantics.")),
            Kind("screen regions (android.graphics.Region)", listOf("android.graphics.Region")),
            Kind("composing (Compose runtime)", listOf("androidx.compose.runtime.")),
            Kind("lazy list", listOf("androidx.compose.foundation.lazy.")),
            Kind("layout and measuring", listOf("androidx.compose.ui.node.", "androidx.compose.ui.layout.", "androidx.compose.foundation.layout.")),
            Kind("text", listOf("androidx.compose.ui.text.", "androidx.compose.foundation.text.", "android.text.", "android.graphics.text.", "androidx.compose.material3.Text")),
            Kind("pictures (Coil)", listOf("coil3.")),
            Kind("drawing (recording)", listOf("androidx.compose.ui.graphics.", "android.graphics.RecordingCanvas", "android.graphics.RenderNode", "android.view.RenderNode", "android.graphics.Canvas")),
            Kind("animation", listOf("androidx.compose.animation.")),
            Kind("pointer input and clicks", listOf("androidx.compose.ui.input.", "androidx.compose.foundation.gestures.", "androidx.compose.foundation.Clickable", "androidx.compose.foundation.Combined")),
            Kind("this app's code", listOf("app.ytlite.")),
            Kind("waiting for the render thread", methods = listOf("nSyncAndDrawFrame")),
            Kind("waiting for another process (binder)", methods = listOf("transactNative")),
            Kind("waiting on a lock or sleeping", methods = listOf("wait", "park", "sleep", "nativeSleep")),
            // no "garbage collection" kind: a thread waiting for the collector sits inside the runtime, in no Java frame of its own (see [GcDelta])
        )
    }
}
