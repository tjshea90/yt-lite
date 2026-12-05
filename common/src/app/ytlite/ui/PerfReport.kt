package app.ytlite.ui

import app.ytlite.engine.Format
import app.ytlite.engine.Stream
import kotlin.math.roundToInt

/**
 * The numbers of Settings → About → Performance test and how they are told. Everything here is plain data and pure functions (the
 * test itself, which drives the screens, is PerfTest.kt): so what the report says can be checked without a tablet.
 */

/** the frames a window drew during one part of the test (the system's FrameMetrics; Android) */
data class FrameTimes(
    val frames: Long = 0,
    val avgMs: Long = 0,
    val late: Long = 0,
    val over33: Long = 0,
    val over100: Long = 0,
    val over700: Long = 0,
    /** the step a late frame spent longest in, with how many late frames that was, most first */
    val steps: List<Pair<String, Long>> = emptyList(),
    /** the slowest frames: milliseconds and the step */
    val worst: List<Pair<Long, String>> = emptyList(),
    /** half of the frames took this many ms or less, and nine in ten */
    val medianMs: Long = 0,
    val p90Ms: Long = 0,
    /** the same as [steps] for the frames over 33 ms only: the ones that missed a refresh of the screen */
    val steps33: List<Pair<String, Long>> = emptyList(),
) {
    val latePercent: Int get() = if (frames > 0) (late * 100 / frames).toInt() else 0

    /** tenths of a percent of the frames that took over 33 ms (a refresh of the screen missed): 34 = 3.4 % */
    val over33Tenths: Int get() = if (frames > 0) (over33 * 1000 / frames).toInt() else 0
}

/** what one video's playback cost, as the player counted it */
data class PlaybackStats(
    /** the video these numbers are of: the player counts from the moment it loads one, so the test checks it is looking at its own */
    val videoId: String = "",
    val decoder: String = "",
    val format: String = "",
    /** [app.ytlite.engine.Sys.monoMs] when the first picture was shown; 0: none yet */
    val firstPictureAt: Long = 0,
    val stalls: Int = 0,
    val stallMs: Long = 0,
    val rendered: Int = 0,
    val dropped: Int = 0,
    val skipped: Int = 0,
    /** the most dropped in a row since the video was loaded; for a part of a video ([since]) all that is known is that it is at most this, and at most what the part dropped in all */
    val maxDroppedInARow: Int = 0,
    /** the sum, in microseconds, of how long before its time each frame was ready, and how many frames it is the sum of */
    val earlyUsTotal: Long = 0,
    val earlyCount: Int = 0,
    /** what the picture is drawn on ("TextureView ..." / "SurfaceView ..."): only a TextureView makes the window redraw once per shown video frame */
    val surface: String = "",
    /** every second picture was being left out on purpose at the end (HalfRate): the "skipped" count includes them */
    val leftOut: Boolean = false,
    /** how the video was played, in words: the codec rule, the picture timing, the steps of the 60 fps ladder; empty when plain (the report prints it after "Played:") */
    val how: String = "",
    /** what the own renderer counted for this video (GlPicture / GlStats: pictures drawn, how long each step took, how early they went to the screen); empty when the video did not use it */
    val gl: String = "",
    /** what the file and the decoder say about the colours ([ColourTags.both]): "file: primaries BT.709, limited range, SDR; decoder: BT.709, limited range, SDR"; empty when nothing was reported yet; with the own renderer on, "; own renderer no. N" (how many renderers were made since the app started: another number than the reading before = the renderer was made anew) (the picture test prints it per stream) */
    val colour: String = "",
) {
    /** how long before its time a frame was ready, on average, in ms (the player holds a picture back until about 50 ms before its time, so a decoder that keeps ahead reads 40 to 50; near 0 or below: it was late); null: not measured */
    val meanEarlyMs: Double? get() = if (earlyCount > 0) earlyUsTotal.toDouble() / earlyCount / 1000.0 else null

    /** what happened after [a] was taken: the player's counters run from the moment the video was loaded, so a part of a video is the difference of two readings */
    fun since(a: PlaybackStats?): PlaybackStats =
        if (a == null) this else copy(
            stalls = stalls - a.stalls, stallMs = stallMs - a.stallMs, rendered = rendered - a.rendered, dropped = dropped - a.dropped,
            skipped = skipped - a.skipped, earlyUsTotal = earlyUsTotal - a.earlyUsTotal, earlyCount = earlyCount - a.earlyCount,
            // a maximum is not a difference: the longest run may belong to the part before, so for this part it can only be bounded
            maxDroppedInARow = minOf(maxDroppedInARow, (dropped - a.dropped).coerceAtLeast(0)),
        )
}

/** the tablet while the test runs: a line of text (battery, heat, network) and the battery's temperature in °C */
data class DeviceNow(val text: String = "", val temperatureC: Double? = null, val batteryPercent: Int = -1, val charging: Boolean = false)

/** the titles of the scrolling parts whose results the report sets side by side ([PerfReport.scrollComparisons]); PerfTest.kt names its parts with these */
object PerfTitles {
    const val STAY = "Scrolling slowly, tabs stay in place"
    const val HIDE_SHOW = "Scrolling slowly, tabs hide and show"
    /** the same part when "Hide the tabs while scrolling" is off: nothing moved the tabs, so no comparison may count it as a part in which they did */
    const val HIDE_SHOW_STUCK = "Scrolling slowly, tabs would hide and show (switched off in Settings: they stay in place)"
    const val STAY_AGAIN = "Scrolling slowly, tabs stay in place, a second time (after the others)"
    const val HIDDEN = "Scrolling slowly, tabs hidden all the time"
    const val FLICKS = "Fast flicks, tabs hide and show"
    const val FLICKS_AGAIN = "Fast flicks, tabs hide and show, a second time (after the others, just before the boosted and the held ones)"
    const val FLICKS_HELD = "Fast flicks, tabs hide and show, the CPU held busy by a low-priority thread"
    /** the same flicks with the app's own scroll boost (the clock held up only while a list moves) */
    const val FLICKS_BOOSTED = "Fast flicks, tabs hide and show, with the app's own scroll boost"
    /** the last step: a person's finger on the list, three times 15 s, the boost forced off, on, off */
    const val FINGER_PLAIN = "Your finger flicking the list, the scroll boost off"
    const val FINGER_BOOSTED = "Your finger flicking the list, the scroll boost on"
    const val FINGER_PLAIN_AGAIN = "Your finger flicking the list, the scroll boost off, a second time"
}

/** one finished part of the test */
data class PerfPhase(
    val title: String,
    val seconds: Int,
    val frames: FrameTimes? = null,
    val video: PlaybackStats? = null,
    val videoId: String = "",
    /** ms from opening the video to its first picture; -1: no picture came; null: this part did not open the video (it went on with one that was open) */
    val firstPictureMs: Long? = null,
    /** the player setting this phase ran under (the comparison of the same video under each); empty: none */
    val config: String = "",
    val note: String = "",
    /** a part in which the list was scrolled (also while a video plays): its window frames are what the part is about, whatever [video] says */
    val scrolling: Boolean = false,
    /** how long the app's own scroll steps took (only the slow scrolls are timed step by step) */
    val steps: StepTimes? = null,
    /** the CPU and GPU clocks read during the part, when the tablet lets the app read them */
    val clocks: ClockStats? = null,
    /** what the UI thread was doing, looked at by a sampler (only the profile parts at the end) */
    val profile: UiProfile? = null,
)

object PerfReport {
    /** [part] of [of] as a percentage with one decimal, in plain digits ("2.3"): no locale in it */
    fun percent(part: Long, of: Long): String {
        if (of <= 0) return "0.0"
        val t = part * 1000 / of
        return "${t / 10}.${t % 10}"
    }

    private fun seconds(ms: Long): String = "${ms / 1000}.${(ms % 1000) / 100} s"

    /** the length of the frame that a share of the frames did not exceed, as FrameStats counts them: by whole ms, the last bucket (100) holding every frame over 99 ms */
    fun upTo(ms: Long): String = if (ms >= 100) "more than 99 ms" else "$ms ms or less"

    /**
     * What a part's frames say. The one that counts is the share over 33 ms: such a frame missed at least one refresh of a 60 Hz screen, which a
     * person sees as a stutter. A frame of 18 to 33 ms is over the 60 Hz budget but, with frames overlapping, is often still shown on time (the
     * first real report drew 958 frames in 16 s, 60 a second, with 54 % of them "late"), so that share is told apart and not made the verdict.
     */
    fun frameLines(f: FrameTimes): List<String> {
        if (f.frames == 0L) return listOf("The window drew no frames (nothing on the screen changed).")
        val spread = if (f.medianMs > 0 || f.p90Ms > 0) " (half took ${upTo(f.medianMs)}, nine in ten ${upTo(f.p90Ms)})" else ""
        val out = mutableListOf(
            "The window drew ${f.frames} frames, ${f.avgMs} ms on average$spread. Missed a refresh (over 33 ms): ${f.over33} = ${percent(f.over33, f.frames)} %; over 100 ms ${f.over100}, over 700 ms ${f.over700}.",
            "  Over the 60 Hz budget (over 17 ms): ${f.late} = ${percent(f.late, f.frames)} % (often still shown on time).",
        )
        if (f.over33 > 0 && f.steps33.isNotEmpty()) out += "  The step that took longest in the frames over 33 ms: " + f.steps33.joinToString(", ") { "${it.first} (${it.second})" }
        if (f.late > 0) {
            if (f.steps.isNotEmpty()) out += "  The step that took longest in the frames over 17 ms: " + f.steps.joinToString(", ") { "${it.first} (${it.second})" }
            if (f.worst.isNotEmpty()) out += "  Slowest frames: " + f.worst.joinToString(", ") { "${it.first} ms (${it.second})" }
        }
        return out
    }

    fun videoLines(p: PerfPhase): List<String> {
        val v = p.video ?: return listOf("The player could not say how it did.")
        val out = mutableListOf<String>()
        out += "Played: ${v.format.ifEmpty { "?" }}; decoder ${v.decoder.ifEmpty { "?" }}."
        if (v.how.isNotEmpty()) out += "How: ${v.how}."
        if (v.gl.isNotEmpty()) out += v.gl
        p.firstPictureMs?.let { out += if (it >= 0) "First picture ${seconds(it)} after opening the video." else "No picture came." }
        out += "Stalls to buffer: ${v.stalls}" + if (v.stalls > 0) " (${v.stallMs} ms in all)." else "."
        val shown = (v.rendered + v.dropped).toLong()
        out += "Dropped frames: ${v.dropped} of $shown = ${percent(v.dropped.toLong(), shown)} %, at most ${v.maxDroppedInARow} in a row; ${v.skipped} skipped" +
            (if (v.leftOut) " (every second picture is left out on purpose here, the 60 fps video is shown at 30)." else " by the decoder.")
        v.meanEarlyMs?.let {
            val m = it.roundToInt()
            out += "Frames were ready ${if (m > 0) "+$m" else "$m"} ms ahead of their time on average" + when {
                m >= 30 -> " (the decoder keeps ahead: the player holds a picture back until about 50 ms before its time, so about 40 to 50 is the most there is)."
                m > 0 -> " (the decoder is only a little ahead)."
                else -> " (the decoder was late)."
            }
        }
        return out
    }

    /**
     * How many pictures the screen can have shown, against the video's own frame rate. On a TextureView the window is redrawn once per shown video frame, so its
     * frame count over the part's time is the MOST the screen showed (other redraws count too). Lower than the video has: the decoder delivered them (it dropped
     * none) but the graphics chip or the window could not draw them all, so they never reached the screen and the rest came unevenly. Null when it does not apply.
     */
    fun shownLine(p: PerfPhase): String? {
        val v = p.video ?: return null
        val f = p.frames ?: return null
        if (!v.surface.startsWith("TextureView") || p.seconds <= 0 || f.frames <= 0) return null
        val fps = Regex("""(\d+(?:\.\d+)?) fps""").find(v.format)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it > 0 } ?: return null
        val shown = f.frames.toDouble() / p.seconds
        // what the player handed to the surface: every picture of the video, or half of them while every second one is left out (HalfRate), minus the dropped ones
        val delivered = if (v.rendered > 0) minOf(fps, v.rendered.toDouble() / p.seconds) else fps
        val text = "Pictures shown: at most about ${shown.roundToInt()} a second against the video's ${fps.roundToInt()}" +
            if (delivered < fps * 0.9) " (the player handed ${delivered.roundToInt()} a second to the screen: the others were left out on purpose or dropped)" else ""
        return if (shown < delivered * 0.9) "$text: the screen showed fewer pictures than the player handed over (the decoder dropped ${v.dropped}); the graphics chip or the window is the limit, and the pictures come unevenly."
        else "$text."
    }

    fun phase(n: Int, p: PerfPhase): String = buildString {
        append("== ").append(n).append(". ").append(p.title)
        if (p.config.isNotEmpty()) append(" [").append(p.config).append(']')
        if (p.videoId.isNotEmpty()) append(" (video ").append(p.videoId).append(')')
        append(", ").append(p.seconds).append(" s\n")
        if (p.note.isNotEmpty()) append(p.note).append('\n')
        if (p.video != null || p.videoId.isNotEmpty()) videoLines(p).forEach { append(it).append('\n') }
        p.frames?.let { f ->
            if (p.video != null) append("The window meanwhile: ")
            frameLines(f).forEach { append(it).append('\n') }
        }
        shownLine(p)?.let { append(it).append('\n') }
        p.steps?.let { append(it.line()).append('\n') }
        p.clocks?.let { append(it.line()).append('\n') }
        p.profile?.lines()?.forEach { append(it).append('\n') }
    }

    /**
     * The same video under each setting: which dropped the fewest frames, or that none did (a difference under half a point is noise: the
     * first real report had 0.0 % under all four and still named a "winner"), and how many frames the window drew meanwhile under each:
     * a video on a TextureView makes the screen draw every video frame, on a SurfaceView it does not.
     */
    private fun comparison(phases: List<PerfPhase>): String? {
        val c = phases.filter { it.config.isNotEmpty() && it.video != null && (it.video.rendered + it.video.dropped) > 0 }
        if (c.size < 2) return null
        fun rate(p: PerfPhase): Double = p.video!!.dropped.toDouble() / (p.video.rendered + p.video.dropped)
        val all = c.joinToString("; ") { "${it.config}: ${percent(it.video!!.dropped.toLong(), (it.video.rendered + it.video.dropped).toLong())} % dropped" }
        val spread = c.maxOf { rate(it) } - c.minOf { rate(it) }
        val result = if (spread < 0.005) "No setting dropped noticeably more frames than another."
            else "Fewest dropped frames: ${c.minWith(compareBy<PerfPhase>({ rate(it) }, { -(it.video!!.meanEarlyMs ?: Double.NEGATIVE_INFINITY) })).config}."
        val windows = c.filter { it.frames != null }.joinToString("; ") { "${it.config}: ${it.frames!!.frames}" }
        val screen = if (windows.isNotEmpty()) " Frames the window drew meanwhile (a high number: that picture setting makes the screen work for every video frame): $windows." else ""
        return "The same video under each setting: $all. $result$screen"
    }

    /** what a reader should look at first */
    fun verdict(phases: List<PerfPhase>): List<String> {
        val out = mutableListOf<String>()
        bridgeLine(phases)?.let { out += it }
        for (p in phases) {
            val f = p.frames
            // a scrolling part (also one with a video in the mini player); the window frames of a video's own page are only its few position updates
            if ((p.video == null || p.scrolling) && f != null && f.frames >= 30 && (f.over33Tenths >= 50 || f.over100 >= 3))
                out += "${p.title}: ${percent(f.over33, f.frames)} % of the frames took over 33 ms (a refresh of the screen missed; ${f.over100} over 100 ms)" +
                    ((f.steps33.firstOrNull() ?: f.steps.firstOrNull())?.let { ", most often slowest in: ${it.first}" } ?: "") + "."
            val label = p.title + if (p.config.isNotEmpty()) " [${p.config}]" else ""
            p.firstPictureMs?.let { ms ->
                if (ms < 0) out += "$label: no picture came."
                else if (ms > 4000) out += "$label: the first picture took ${seconds(ms)}."
            }
            val v = p.video ?: continue
            val shown = (v.rendered + v.dropped).toLong()
            if (shown > 0 && v.dropped * 100L / shown >= 2) out += "$label: ${percent(v.dropped.toLong(), shown)} % of the frames were dropped."
            if (v.stalls > 0) out += "$label: stopped to buffer ${v.stalls} time(s), ${v.stallMs} ms in all (the network, unless dropped frames are high too)."
        }
        comparison(phases)?.let { out += it }
        // a run of the picture comparison alone has no scrolling and no video part (the step that picks the test video is a part too, with nothing measured in it): nothing was
        // looked at, so nothing is said to have been fine; what is said to have been fine is only what ran
        val scrolled = phases.any { (it.video == null || it.scrolling) && (it.frames?.frames ?: 0) >= 30 }
        val played = phases.any { it.video != null }
        if (out.isEmpty() && (scrolled || played)) out += "Nothing stood out: " + listOfNotNull(
            if (scrolled) "no scrolling part missed a refresh on 5 % of its frames" else null,
            if (played) "no video dropped 2 % of its frames, nothing stopped to buffer" else null,
        ).joinToString(", ") + "."
        out += scrollComparisons(phases)
        return out
    }

    /**
     * The biggest single finding of the report of 1.5.0: Compose walks everything on the screen after every change and tells the accessibility
     * services that are switched on, and in the watched parts that took a third of the UI thread. Said when it took a tenth of it or more in some
     * watched part; the part where it took most is named. The head's "Screen readers" line says which services are on.
     */
    fun bridgeLine(phases: List<PerfPhase>): String? {
        var best: PerfPhase? = null
        var bestShare = 0L
        for (p in phases) {
            val pr = p.profile ?: continue
            if (pr.samples < 50) continue
            val n = pr.kinds.firstOrNull { it.first == UiProfileBuilder.KIND_BRIDGE }?.second?.toLong() ?: continue
            val share = n * 1000 / pr.samples
            if (share > bestShare) { bestShare = share; best = p }
        }
        val p = best?.takeIf { bestShare >= 100 } ?: return null
        val pr = p.profile!!
        val n = pr.kinds.first { it.first == UiProfileBuilder.KIND_BRIDGE }.second.toLong()
        return "The screen-reader bridge took ${percent(n, pr.samples.toLong())} % of the UI thread's time (${percent(n, pr.busy.toLong())} % of its busy time) in \"${p.title}\": " +
            "Compose walks everything on the screen after every change and tells the accessibility service(s) that are switched on (the head's \"Screen readers\" line names them). " +
            "From 1.7.0 the app leaves that work out in its main window unless a screen reader is on or the Settings switch \"Skip the screen-reader work\" is off, and the head's \"Compose's screen-reader work\" line says what it was when the test started: " +
            "where it says ON, switching those services off in Android Settings > Accessibility and running the test again shows what they cost; " +
            "where it says OFF and this share is still large, the cut did not reach what was sampled (a dialog or pop-up window keeps Compose's own handling, and a service that asks for the screen's content itself is answered whatever the switch says)."
    }

    /**
     * The scroll boost gives way to power saver and to a tablet that was told to cool down (CpuHold): a part that ran under either (the tablet's own
     * state is at the end of each part's note) says nothing about whether the boost works, and the report must not call that "it did not work".
     */
    private fun gaveWay(p: PerfPhase): Boolean =
        p.note.contains("power saver ON") || Regex("thermal status (moderate|severe|critical|emergency|shutdown)").containsMatchIn(p.note)

    /**
     * The same scroll under different conditions, side by side (one run each: only a big difference counts). The tabs: the first two reports had
     * the pass with the tabs staying in place at three times the late frames of the pass in which they hide and show, and could not tell the tabs
     * on the screen from the order the passes ran in, so "stay" runs a second time after the others, and once with the tabs hidden the whole time.
     * The flicks with the CPU held busy say whether the clock that lags in a scroll the app makes itself is part of why flicks miss refreshes; they
     * are set against the plain flicks that ran a little before them (the first flicks are minutes earlier and the order alone moved numbers before).
     * The flicks with the app's own boost ran between those two. A clock that was already near the highest this report saw without the hold or the
     * boost had nothing to be raised to: that is said instead of "it did not work".
     */
    fun scrollComparisons(phases: List<PerfPhase>): List<String> {
        fun part(title: String): PerfPhase? = phases.firstOrNull { it.title == title && (it.frames?.frames ?: 0L) >= 30L }
        fun share(p: PerfPhase): String {
            val f = p.frames!!
            return "${percent(f.over33, f.frames)} % over 33 ms, ${percent(f.late, f.frames)} % over 17 ms"
        }
        fun mhz(p: PerfPhase): Int = p.clocks?.takeIf { it.cpuMax > 0 }?.cpuAvg ?: 0
        fun cpu(p: PerfPhase): String = mhz(p).takeIf { it > 0 }?.let { ", CPU clock on average $it MHz" } ?: ""
        // the highest clock any part of this report saw: what "already as fast as it gets" means on this device (nothing is assumed about the chip)
        val top = phases.mapNotNull { it.clocks?.cpuMax }.maxOrNull() ?: 0
        fun nearTop(m: Int): Boolean = top > 0 && m * 100L >= top * 93L
        val out = mutableListOf<String>()
        val bars = listOf(
            "tabs stay in place" to PerfTitles.STAY, "tabs hide and show" to PerfTitles.HIDE_SHOW,
            "tabs stay in place (hiding them is switched off in Settings)" to PerfTitles.HIDE_SHOW_STUCK,
            "tabs stay in place a second time" to PerfTitles.STAY_AGAIN, "tabs hidden all the time" to PerfTitles.HIDDEN,
        ).mapNotNull { (name, title) -> part(title)?.let { name to it } }
        if (bars.size >= 2) {
            val moved = bars.any { it.second.title == PerfTitles.HIDE_SHOW || it.second.title == PerfTitles.HIDDEN }
            out += "The same slow scroll with the tabs in each state, in the order it ran: " + bars.joinToString("; ") { "${it.first}: ${share(it.second)}" } + ". " + if (moved)
                "Both passes with the tabs staying in place high and the others low: the tabs drawn on the screen cost frames. The second one as low as the others: it was the order the passes ran in (warming up)."
            else "The tabs never moved in these passes, so only the order is compared: a later pass lower than the first was warming up."
        }
        val first = part(PerfTitles.FLICKS)
        val again = part(PerfTitles.FLICKS_AGAIN)
        val held = part(PerfTitles.FLICKS_HELD)
        val boosted = part(PerfTitles.FLICKS_BOOSTED)
        val plain = again ?: first
        // the boosted flicks ran between the plain ones and the held ones, so those two are a little apart, not one straight after the other
        val apart = if (boosted != null) "a little apart (the flicks with the app's own boost ran between them)" else "one straight after the other"
        if (plain != null && held != null) {
            val lead = when {
                first != null && again != null ->
                    "The same fast flicks three times, in the order they ran: ${share(first)}${cpu(first)}; minutes later, ${share(again)}${cpu(again)}; then, ${if (boosted != null) "after the flicks with the app's own boost" else "straight after that"}, with the CPU held busy by a low-priority thread: ${share(held)}${cpu(held)}."
                again != null ->
                    "The same fast flicks without and with the CPU held busy by a low-priority thread, $apart: ${share(again)}${cpu(again)}; then ${share(held)}${cpu(held)}."
                else ->
                    "The same fast flicks without and with the CPU held busy by a low-priority thread (the plain ones minutes earlier, so only a big difference counts): ${share(plain)}${cpu(plain)}; then ${share(held)}${cpu(held)}."
            }
            val clock = if (mhz(plain) > 0 && mhz(held) > 0) {
                when {
                    mhz(held) * 100L >= mhz(plain) * 105L -> " The clock went up with the CPU held (${mhz(plain)} to ${mhz(held)} MHz)."
                    nearTop(mhz(plain)) -> " The clock was already near the highest this report saw without the hold (${mhz(plain)} of $top MHz), so the hold had little to raise (${mhz(plain)} to ${mhz(held)} MHz): the clock was not what held these flicks back."
                    else -> " The clock did not go up with the CPU held (${mhz(plain)} to ${mhz(held)} MHz): the hold did not work on this tablet, so this says nothing about the clock."
                }
            } else " The clock was not readable, so it cannot be said whether the hold raised it."
            out += lead + clock + " A big drop from the plain flicks to the held ones with the clock up: the lagging clock is part of why flicks miss refreshes; no drop: it is not the cause." +
                if (first != null && again != null) " The first two differing a lot: the order of the parts matters (warming up, heat) and the first cannot be set beside the later ones." else ""
        }
        if (plain != null && boosted != null) {
            val clock = if (mhz(plain) > 0 && mhz(boosted) > 0) {
                when {
                    mhz(boosted) * 100L >= mhz(plain) * 105L -> " The clock went up with the boost (${mhz(plain)} to ${mhz(boosted)} MHz)."
                    nearTop(mhz(plain)) -> " The clock was already near the highest this report saw without the boost (${mhz(plain)} of $top MHz), so it had little to raise (${mhz(plain)} to ${mhz(boosted)} MHz): the clock was not what held these flicks back."
                    gaveWay(boosted) -> " The clock did not go up with the boost (${mhz(plain)} to ${mhz(boosted)} MHz), but the tablet was on power saver or had been told to cool down in that part: the boost stays off then, by design, so this says nothing about whether it works."
                    else -> " The clock did not go up with the boost (${mhz(plain)} to ${mhz(boosted)} MHz): it did not work on this tablet."
                }
            } else " The clock was not readable, so it cannot be said whether the boost raised it."
            val most = held?.let { "; with the CPU held busy all the time, the most that can be had: ${share(it)}${cpu(it)}" } ?: ""
            out += "The same fast flicks with the app's own scroll boost (the clock is held up only while a list moves): ${share(boosted)}${cpu(boosted)}, against ${share(plain)}${cpu(plain)} without it$most." +
                clock + " A clear drop from the plain flicks to the boosted ones: the boost works (it is on by default on a low-RAM device like this one); no drop: it gives nothing here."
        }
        fingerComparison(::part, ::share, ::mhz, top)?.let { out += it }
        return out
    }

    /**
     * The last step, a person's own finger on the list: a part with the boost forced off, one on, one off again (the second "off" is what one
     * person's flicks vary by from one time to the next). Whether a real finger already gets a fast clock without the app's boost (the tablet's
     * own touch boost, or just a steady load) shows in the clock of the parts without it, and decides whether the app's boost is needed at all.
     * A verdict about the boost is given only against the parts without it that drew a similar number of frames (a list that moved much less in one part
     * is not the same test): a plain part that drew far fewer is set aside, and said so with its own share, which shows how much one person's flicks vary.
     * "Both times" is said only when two parts without it were compared. [top] is the highest clock any part of the report saw.
     */
    private fun fingerComparison(part: (String) -> PerfPhase?, share: (PerfPhase) -> String, mhz: (PerfPhase) -> Int, top: Int): String? {
        val off1 = part(PerfTitles.FINGER_PLAIN)
        val on = part(PerfTitles.FINGER_BOOSTED)
        val off2 = part(PerfTitles.FINGER_PLAIN_AGAIN)
        val parts = listOf("boost off" to off1, "boost on" to on, "boost off again" to off2).mapNotNull { (n, p) -> p?.let { n to it } }
        if (parts.size < 2) return null
        fun clock(p: PerfPhase): String = mhz(p).takeIf { it > 0 }?.let { ", CPU clock on average $it MHz" } ?: ""
        // each part says how long it ran (one cut short by a card that was touched is shorter than the others)
        val told = parts.joinToString("; ") { "${it.first} (${it.second.seconds} s): ${share(it.second)}, ${it.second.frames!!.frames} frames drawn${clock(it.second)}" }
        val offs = listOfNotNull(off1, off2)
        val drawn = parts.map { it.second.frames!!.frames }
        // only a part that drew about as many frames as the boosted one (the fewest at least 70 % of the most) was the same test as it. The 1.12.0 report of a
        // real finger had 591 / 639 / 424 frames: the first plain part and the boosted one were alike, the second plain part was not, and the verdict was refused for
        // all three although the two plain parts agreed (7.2 and 7.3 % over 33 ms against 2.3 % with the boost)
        fun alike(a: Long, b: Long) = minOf(a, b) * 10L >= maxOf(a, b) * 7L
        val alikeOffs = if (on == null) offs else offs.filter { alike(it.frames!!.frames, on.frames!!.frames) }
        val verdict = if (on != null && gaveWay(on)) {
            "The tablet was on power saver or had been told to cool down in the part with the boost: the boost stays off then, by design, so that part is not a test of it."
        } else if (on != null && offs.isNotEmpty() && alikeOffs.isEmpty()) {
            "The parts drew different numbers of frames (${drawn.min()} to ${drawn.max()}): the list moved much more in some than in others, so they cannot be compared fairly."
        } else if (on != null && offs.isNotEmpty()) {
            val a = on.frames!!.over33Tenths
            val low = alikeOffs.minOf { it.frames!!.over33Tenths }
            val high = alikeOffs.maxOf { it.frames!!.over33Tenths }
            val than = when {
                alikeOffs.size >= 2 -> "both times without it"
                offs.size == 1 -> "the time without it (one part only, so how much your flicks differ from one time to the next is not known)"
                else -> "the time without it that drew about as many frames (${alikeOffs[0].frames!!.frames})"
            }
            // a part without the boost that was left out of the comparison for its frame count still says how much one person's flicks vary
            val rest = offs.filter { it !in alikeOffs }.joinToString("") { o ->
                val t = o.frames!!.over33Tenths
                val d = kotlin.math.abs(t - low)
                " The other part without the boost drew ${o.frames!!.frames} frames, too different to be set beside it, and missed ${percent(o.frames!!.over33, o.frames!!.frames)} % over 33 ms: " +
                    if (d <= 15 || d * 4 <= maxOf(t, low)) "about what the part it is compared with missed, so your flicks varied little from one time to the next here."
                    else "not what the part it is compared with missed, so how much your flicks vary from one time to the next is not known."
            }
            when {
                a * 10 <= low * 7 && low - a >= 20 -> "With the boost on, clearly fewer frames missed a refresh than $than: it helps under a finger too.$rest"
                a * 10 >= high * 13 && a - high >= 20 -> "With the boost on, clearly more frames missed a refresh than without it: here it did not help.$rest"
                else -> "No clear difference between with and without the boost (one person's flicks differ from one time to the next, so only a big difference counts).$rest"
            }
        } else ""
        val clocks = offs.map { mhz(it) }.filter { it > 0 }
        val touch = if (clocks.isEmpty() || top <= 0) "" else {
            val avg = clocks.sum() / clocks.size
            val most = "the highest this report saw: $top"
            if (avg * 100L >= top * 85L) " Without the boost the clock already averaged $avg MHz under a finger ($most): the tablet raised it for a touch by itself, or your flicks kept it busy; either way the app's boost has little left to add for a finger."
            else if (avg * 100L <= top * 70L) " Without the boost the clock averaged only $avg MHz under a finger ($most; the moments between flicks are in the average): nothing kept it up."
            else " Without the boost the clock averaged $avg MHz under a finger ($most)."
        }
        return "Your finger on the list, in the order the parts ran (the boost was switched by the test, you did not know which was which): $told. $verdict$touch".trimEnd()
    }

    /**
     * The whole text: [head] (version, time, how it ended, the conditions), what stood out, every part, what did not complete, the memory, and
     * [tail] (the account page's usual report: device, decoders, memory, the app's own smoothness counters)
     */
    fun build(head: String, phases: List<PerfPhase>, failures: List<String>, peakMb: Int, tail: String, pictures: PictureText? = null): String = buildString {
        append(head.trimEnd()).append("\n\n")
        append("What stood out:\n")
        val stood = verdict(phases)
        stood.forEach { append("- ").append(it).append('\n') }
        pictures?.summary?.forEach { append("- ").append(it).append('\n') }
        if (stood.isEmpty() && pictures?.summary.isNullOrEmpty()) append("- No scrolling or video part ran, and the picture comparison has no finding to put here (see its section).\n")
        append('\n')
        phases.forEachIndexed { i, p -> append(phase(i + 1, p)).append('\n') }
        if (pictures != null) {
            pictures.section.forEach { append(it).append('\n') }
            append('\n')
        }
        if (failures.isNotEmpty()) {
            append("Steps that did not complete:\n")
            failures.forEach { append("- ").append(it).append('\n') }
            append('\n')
        }
        if (peakMb > 0) append("Memory: the most this app used was $peakMb MB (proportional set size, looked at after each part of the test).\n\n")
        if (tail.isNotBlank()) append("Device report:\n").append(tail.trimEnd()).append('\n')
    }
}

/** which videos the test plays: found by looking at the formats each one offers, the way the player will choose among them */
object PerfPick {
    /** the 720p H.264 formats of [s] that the player's decoder takes */
    fun h264At720(s: Stream, plays: (Format) -> Boolean): List<Format> =
        s.video.filter { it.codecFamily == "h264" && it.height == 720 && it.indexRange != null && plays(it) }

    /** a normal video whose 720p is 30 frames a second or fewer, with no 60 fps picture at 720p or above to be chosen instead */
    fun isThirty(s: Stream, plays: (Format) -> Boolean): Boolean {
        if (s.live) return false
        val at = h264At720(s, plays)
        return at.isNotEmpty() && at.all { it.fps in 1..30 } && s.video.none { it.height >= 720 && it.fps >= 50 && plays(it) }
    }

    /** a normal video with a 720p H.264 picture at 50 or more frames a second that the decoder takes */
    fun isSixty(s: Stream, plays: (Format) -> Boolean): Boolean = !s.live && h264At720(s, plays).any { it.fps >= 50 }
}
