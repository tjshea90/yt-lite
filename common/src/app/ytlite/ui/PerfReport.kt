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
) {
    val latePercent: Int get() = if (frames > 0) (late * 100 / frames).toInt() else 0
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
) {
    /** how long before its time a frame was ready, on average, in ms (near 0 or below: the decoder is struggling); null: not measured */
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
)

object PerfReport {
    /** [part] of [of] as a percentage with one decimal, in plain digits ("2.3"): no locale in it */
    fun percent(part: Long, of: Long): String {
        if (of <= 0) return "0.0"
        val t = part * 1000 / of
        return "${t / 10}.${t % 10}"
    }

    private fun seconds(ms: Long): String = "${ms / 1000}.${(ms % 1000) / 100} s"

    fun frameLines(f: FrameTimes): List<String> {
        if (f.frames == 0L) return listOf("The window drew no frames (nothing on the screen changed).")
        val out = mutableListOf(
            "The window drew ${f.frames} frames, ${f.avgMs} ms on average. Late (over 17 ms): ${f.late} = ${percent(f.late, f.frames)} %; over 33 ms ${f.over33}, over 100 ms ${f.over100}, over 700 ms ${f.over700}.",
        )
        if (f.late > 0) {
            if (f.steps.isNotEmpty()) out += "  The step that took longest in the late frames: " + f.steps.joinToString(", ") { "${it.first} (${it.second})" }
            if (f.worst.isNotEmpty()) out += "  Slowest frames: " + f.worst.joinToString(", ") { "${it.first} ms (${it.second})" }
        }
        return out
    }

    fun videoLines(p: PerfPhase): List<String> {
        val v = p.video ?: return listOf("The player could not say how it did.")
        val out = mutableListOf<String>()
        out += "Played: ${v.format.ifEmpty { "?" }}; decoder ${v.decoder.ifEmpty { "?" }}."
        p.firstPictureMs?.let { out += if (it >= 0) "First picture ${seconds(it)} after opening the video." else "No picture came." }
        out += "Stalls to buffer: ${v.stalls}" + if (v.stalls > 0) " (${v.stallMs} ms in all)." else "."
        val shown = (v.rendered + v.dropped).toLong()
        out += "Dropped frames: ${v.dropped} of $shown = ${percent(v.dropped.toLong(), shown)} %, at most ${v.maxDroppedInARow} in a row; ${v.skipped} skipped by the decoder."
        v.meanEarlyMs?.let {
            val m = it.roundToInt()
            out += "Frames were ready ${if (m > 0) "+$m" else "$m"} ms ahead of their time on average (near 0 or below: the decoder is struggling)."
        }
        return out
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
    }

    /** the same video under each setting: which dropped the fewest frames */
    private fun comparison(phases: List<PerfPhase>): String? {
        val c = phases.filter { it.config.isNotEmpty() && it.video != null && (it.video.rendered + it.video.dropped) > 0 }
        if (c.size < 2) return null
        fun rate(p: PerfPhase): Double = p.video!!.dropped.toDouble() / (p.video.rendered + p.video.dropped)
        val best = c.minWith(compareBy<PerfPhase>({ rate(it) }, { -(it.video!!.meanEarlyMs ?: Double.NEGATIVE_INFINITY) }))
        val all = c.joinToString("; ") { "${it.config}: ${percent(it.video!!.dropped.toLong(), (it.video.rendered + it.video.dropped).toLong())} % dropped" }
        return "The same video under each setting: $all. Fewest dropped frames: ${best.config}."
    }

    /** what a reader should look at first */
    fun verdict(phases: List<PerfPhase>): List<String> {
        val out = mutableListOf<String>()
        for (p in phases) {
            val f = p.frames
            if (p.video == null && f != null && f.frames >= 30 && f.latePercent >= 10)
                out += "${p.title}: ${f.latePercent} % of the frames were late" + (f.steps.firstOrNull()?.let { ", most often slowest in: ${it.first}" } ?: "") + "."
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
        if (out.isEmpty()) out += "Nothing stood out: no scrolling part had 10 % late frames, no video dropped 2 % of its frames, nothing stopped to buffer."
        return out
    }

    /**
     * The whole text: [head] (version, time, how it ended, the conditions), what stood out, every part, what did not complete, the memory, and
     * [tail] (the account page's usual report: device, decoders, memory, the app's own smoothness counters)
     */
    fun build(head: String, phases: List<PerfPhase>, failures: List<String>, peakMb: Int, tail: String): String = buildString {
        append(head.trimEnd()).append("\n\n")
        append("What stood out:\n")
        verdict(phases).forEach { append("- ").append(it).append('\n') }
        append('\n')
        phases.forEachIndexed { i, p -> append(phase(i + 1, p)).append('\n') }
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
