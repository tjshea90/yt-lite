package app.ytlite.ui

import app.ytlite.engine.Format
import app.ytlite.engine.Sys
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toPath
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/**
 * Settings → About → Performance test → the picture comparison (1.14.0, colour and fine detail 1.14.1): the same frames of one video, read back as stills from the screen's
 * own pieces under different settings, and measured. What it can say is about sharpness, likeness and mean colour of single pictures; what it cannot (smoothness, which
 * colour is the right one, a plain SurfaceView, whatever moves) it says it cannot. The numbers are made by [PictureMetrics] (checked against numpy and PIL); what is measured is [PictureShot] and [PicturePair], collected in a
 * [PictureLog]; [PerfPictures.text] tells it. The runner that drives the player is [PerfPictures].
 */

/** the two ways a picture reaches the screen that a still can be read from (a plain SurfaceView cannot: see [VideoPlayer.grabPicture]) */
object PicturePath {
    const val TEXTURE = "Sharper video picture (TextureView)"
    const val OWN = "Own sharp picture"

    /** the name in the table */
    fun short(path: String): String = if (path == OWN) "own picture" else "TextureView"

    /** what [PictureGrab.from] says when this path is the one that was read */
    fun source(path: String): String = if (path == OWN) "own renderer" else "TextureView"
}

object PicturePlace {
    const val PAGE = "video page"
    const val FULL = "full screen"
}

/** a stream the test asks the player for: a codec family ("h264", "vp9") at a height */
class PictureWant(val codec: String, val height: Int) {
    val label: String get() = "${height}p ${codecLabel(codec)}"
}

fun codecLabel(codec: String): String = when (codec) {
    "h264" -> "H.264"
    "vp9" -> "VP9"
    "av1" -> "AV1"
    else -> codec
}

/** one still, measured: [sharpness], [ssim] and [psnr] are against the reference at the same size (NaN when there is none, or when the frame was not the reference's moment) */
class PictureShot(
    val path: String,
    val place: String,
    /** what played, from the format the player reported ("720p H.264") */
    val stream: String,
    /** which of the frames (0-based) */
    val frame: Int,
    /** the size of the still, "600x338" */
    val shown: String,
    /** [PictureMetrics.detail] of the still */
    val detail: Double,
    val sharpness: Double = Double.NaN,
    val ssim: Double = Double.NaN,
    val psnr: Double = Double.NaN,
    /** whether the still showed the reference's moment at 160 pixels wide ([PictureMetrics.sameMoment]); null: there was no reference to ask */
    val sameMoment: Boolean? = null,
    /** the likeness at 160 pixels wide that [sameMoment] was decided by ([PictureMetrics.coarseSsim]); NaN: there was no reference */
    val moment: Double = Double.NaN,
    /** two stills one after the other never became equal: the picture was still changing */
    val unsteady: Boolean = false,
    /** [PictureMetrics.fineness]: the share of the reference's finest texture (mean |Laplacian|) the still keeps; NaN: no reference, or a reference without texture */
    val fine: Double = Double.NaN,
    /** the still's mean red, green and blue minus the reference frame's, in levels of 255 (the reference's moment only); null: no reference, not its moment, or colour not read */
    val colour: Rgb? = null,
)

/** the own picture's still against the TextureView's of the same stream, frame and place (same size) */
class PicturePair(
    val place: String,
    val stream: String,
    val frame: Int,
    val ssim: Double,
    val psnr: Double,
    /** [PictureMetrics.detail] of the own picture over that of the TextureView */
    val sharpness: Double,
    val meanDiff: Double,
    val maxDiff: Int,
    /** [PictureMetrics.fineness] of the own picture against the TextureView's: the share of its finest texture the own picture has; NaN when the TextureView's still has none */
    val fine: Double = Double.NaN,
    /** the own picture's mean red, green and blue minus the TextureView's, in levels of 255; null when colour was not read */
    val colour: Rgb? = null,
)

/** everything the picture comparison learned; [PerfPictures.text] tells it */
class PictureLog {
    var videoId = ""
    var lengthSec = 0
    var fps = 0
    /** where in the video the frames were taken, in ms */
    var positionsMs: List<Long> = emptyList()
    /** the stream the others are judged against ("1080p H.264"), "" when none could be made */
    var reference = ""
    /** what each stream that played was: label to a line of facts */
    val streams = LinkedHashMap<String, String>()
    /** what the stream's file and its decoder said about colour (matrix, range, transfer): label to the line [ColourTags.both] makes */
    val colours = LinkedHashMap<String, String>()
    /** the size of the stills of each place, per path: "own picture video page" to "600x338, view 600x338, surface 600x338" */
    val views = LinkedHashMap<String, String>()
    val shots = ArrayList<PictureShot>()
    val pairs = ArrayList<PicturePair>()
    val notes = ArrayList<String>()
    /** the passes that ran, in words ("TextureView: 30 stills") */
    val passes = ArrayList<String>()
    var kept = 0
    var keptWhere = ""
    /** what the passes received over the network, in bytes, when the device could say ([loadedKnown]) */
    var loadedBytes = 0L
    var loadedKnown = false
    /** pairs of the own picture and the TextureView's that were not made because a still was not the reference's moment or was still changing */
    var pairsLeftOut = 0
    val empty: Boolean get() = shots.isEmpty() && notes.isEmpty() && passes.isEmpty()
}

/** what the report gets from a [PictureLog]: lines for "What stood out", and the section */
class PictureText(val summary: List<String>, val section: List<String>)

object PerfPictures {
    /** the frames per stream: where in the video, as a share of its length */
    val SPOTS = listOf(0.2, 0.5, 0.8)

    /** the detail ([PictureMetrics.detail]) under which a frame has too little edge to tell sharp from soft: a first guess, to be set by the first report */
    const val FLAT_DETAIL = 1.5

    /** the own picture counts as the same as the TextureView's at this likeness (median over the pairs) and this share of its edge: a first guess, to be set by the first report */
    const val SAME_SSIM = 0.995
    const val SAME_EDGE = 0.02

    /** the own picture keeps as much fine texture as the TextureView's within this share of it (a first guess, like the others) */
    const val SAME_FINE = 0.03

    /**
     * two pictures have the same colours when their mean red, green and blue are within this many levels of 255 of each other (the largest of the three; the middle of the
     * frames of a row). A first guess: another colour matrix (BT.601 against BT.709) moved red and green by 4 to 5 levels in the 1.14.0 stills, two encodes of one video
     * differ by a few tenths.
     */
    const val SAME_COLOUR = 1.0

    private fun f(x: Double, n: Int): String = if (x.isNaN()) "-" else String.format(Locale.ROOT, "%.${n}f", x)
    private fun pct(x: Double): String = if (x.isNaN()) "-" else String.format(Locale.ROOT, "%.0f", x * 100) + " %"
    private fun pct1(x: Double): String = if (x.isNaN()) "-" else String.format(Locale.ROOT, "%.1f", x * 100) + " %"

    /** the frame rates that also exist as "NTSC" rates (24 as 23.976, 30 as 29.97, 48, 60 as 59.94): the format list says 30 for both, so the frame grid of a video of 300 s may be off by 7 frames */
    private val NTSC = setOf(24, 30, 48, 60)

    /** how far (ms) [t] is from the nearest edge between two frames of a grid of [frame] ms */
    private fun edgeDistance(t: Double, frame: Double): Double {
        val x = t / frame
        val phase = x - floor(x)
        return minOf(phase, 1.0 - phase) * frame
    }

    /**
     * where in the video the frames are: [SPOTS] of [lengthMs], each moved (within a frame either way) to the moment farthest from an edge between two frames, in the grid of [fps]
     * and, for a rate that also exists as an NTSC rate, in that grid too (the middle of a frame is far from the edge between two, so two streams of one video, one in MP4 and
     * one in WebM with its millisecond rounding, show the same one)
     */
    fun positions(lengthMs: Long, fps: Int): List<Long> {
        val rate = fps.coerceIn(1, 120)
        val grids = if (rate in NTSC) listOf(1000.0 / rate, 1001.0 / rate) else listOf(1000.0 / rate)
        val span = grids.max()
        return SPOTS.map { s ->
            val target = lengthMs * s
            var best = target.toLong()
            var bestDistance = -1.0
            var c = (target - span / 2).toLong()
            val end = (target + span / 2).toLong()
            while (c <= end) {
                val d = grids.minOf { edgeDistance(c.toDouble(), it) }
                if (d > bestDistance) { bestDistance = d; best = c }
                c++
            }
            best
        }
    }

    /** the streams to play, the reference first: H.264 at the highest height up to 1080 the decoder takes, then H.264 720 and 480, VP9 720 and the highest VP9 up to 1080 */
    fun plan(formats: List<Format>, plays: (Format) -> Boolean): List<PictureWant> {
        val ok = formats.filter { it.isVideo && it.height > 0 && it.indexRange != null && plays(it) }
        fun heights(codec: String) = ok.filter { it.codecFamily == codec && it.height <= 1080 }.map { it.height }.toSortedSet()
        val h264 = heights("h264")
        val vp9 = heights("vp9")
        val out = ArrayList<PictureWant>()
        fun add(codec: String, h: Int?) { if (h != null && out.none { it.codec == codec && it.height == h }) out += PictureWant(codec, h) }
        add("h264", h264.maxOrNull())
        add("h264", 720.takeIf { it in h264 })
        add("h264", 480.takeIf { it in h264 })
        add("vp9", 720.takeIf { it in vp9 })
        add("vp9", vp9.maxOrNull()?.takeIf { it > 720 })
        return out
    }

    /** the facts about a format for the report's legend: "itag 136, avc1.4d401f, 1280x720, 30 fps, 1.6 Mbit/s" */
    fun facts(fm: Format): String = "itag ${fm.itag}, ${fm.codecs}, ${fm.width}x${fm.height}" + (if (fm.fps > 0) ", ${fm.fps} fps" else "") +
        (if (fm.bitrate > 0) ", " + f(fm.bitrate / 1_000_000.0, 1) + " Mbit/s" else "")

    // ------------------------------------------------------------------------------------------------ the numbers

    private class Group(val path: String, val place: String, val stream: String, val shots: List<PictureShot>) {
        val used: List<PictureShot> get() = shots.filter { it.sameMoment == true && !it.sharpness.isNaN() }
        val sharp: Double get() = PictureMetrics.median(used.map { it.sharpness })
        val ssim: Double get() = PictureMetrics.median(used.map { it.ssim })
        val psnr: Double get() = PictureMetrics.median(used.map { it.psnr })
        val detail: Double get() = PictureMetrics.median(shots.map { it.detail })
    }

    private fun groups(log: PictureLog): List<Group> {
        val order = log.streams.keys.toList()
        return log.shots.groupBy { Triple(it.path, it.place, it.stream) }
            .map { (k, v) -> Group(k.first, k.second, k.third, v.sortedBy { it.frame }) }
            .sortedWith(compareBy<Group>({ if (it.path == PicturePath.TEXTURE) 0 else 1 }, { if (it.place == PicturePlace.PAGE) 0 else 1 }, { order.indexOf(it.stream).let { i -> if (i < 0) 99 else i } }))
    }

    /** what the own picture's pairs say, over all of them: the middle likeness, the lowest, the own picture's edge as a share of the TextureView's, how far apart the pixels were */
    class PairSummary(val n: Int, val ssimMedian: Double, val ssimLowest: Double, val edgeMedian: Double, val edgeLowest: Double, val edgeHighest: Double, val meanDiff: Double, val maxDiff: Int, val psnrMedian: Double)

    fun pairSummary(pairs: List<PicturePair>): PairSummary? {
        if (pairs.isEmpty()) return null
        // a flat TextureView still has no edge to take a ratio of (NaN): those pairs count for likeness, not for edge
        val edges = pairs.map { it.sharpness }.filter { !it.isNaN() }
        return PairSummary(
            pairs.size, PictureMetrics.median(pairs.map { it.ssim }), pairs.minOf { it.ssim },
            PictureMetrics.median(edges), edges.minOrNull() ?: Double.NaN, edges.maxOrNull() ?: Double.NaN,
            PictureMetrics.median(pairs.map { it.meanDiff }), pairs.maxOf { it.maxDiff }, PictureMetrics.median(pairs.map { it.psnr }),
        )
    }

    /** the verdict on the own picture against the TextureView, in words that claim no more than a still holds */
    fun pairVerdict(s: PairSummary): String {
        val same = s.ssimMedian >= SAME_SSIM && abs(s.edgeMedian - 1.0) <= SAME_EDGE
        return when {
            s.edgeMedian.isNaN() -> "In these stills there was no edge to compare (the frames were flat), so the own picture could not be called sharper or softer than the TextureView's (likeness ${f(s.ssimMedian, 4)})."
            same -> "In these stills the own picture and the TextureView's are the same picture in brightness (likeness ${f(s.ssimMedian, 4)}, the own one has ${pct1(s.edgeMedian)} of the TextureView's edge; colour is not compared): " +
                "if the own one looks different to your eye, it is something a still does not hold (smoothness, colour, the moment a picture is shown)."
            s.edgeMedian < 1.0 - SAME_EDGE -> "In these stills the own picture has less edge than the TextureView's (${pct1(s.edgeMedian)} of it, middle of ${s.n} pairs): it is softer."
            s.edgeMedian > 1.0 + SAME_EDGE -> "In these stills the own picture has more edge than the TextureView's (${pct1(s.edgeMedian)} of it, middle of ${s.n} pairs): sharper, or noisier (a measure of edge cannot tell the two apart)."
            else -> "In these stills the own picture has as much edge as the TextureView's (${pct1(s.edgeMedian)}) but is not the same picture (likeness ${f(s.ssimMedian, 4)} against ${f(SAME_SSIM, 3)} for the same): " +
                "a different scaling filter or a shift of a pixel or so."
        }
    }

    // ------------------------------------------------------------------------------------------------ the text

    /** the report's picture comparison, or null when nothing of it ran */
    fun text(log: PictureLog): PictureText? {
        if (log.empty) return null
        val gs = groups(log)
        val summary = ArrayList<String>()
        val out = ArrayList<String>()
        out += "Picture comparison (1.14.0): the same frames of one video, read back as stills and measured. Numbers are of brightness only; what a still cannot hold (smoothness, colour taste, anything that moves) is not in them."
        if (log.videoId.isNotEmpty()) {
            out += "Video ${log.videoId} (${log.fps} frames a second, ${log.lengthSec} s long), paused on ${log.positionsMs.size} frames at ${log.positionsMs.joinToString(", ") { (it / 1000).toString() + "." + ((it % 1000) / 100) + " s" }} " +
                "(${PerfPictures.SPOTS.joinToString(", ") { (it * 100).toInt().toString() + " %" }} of its length)."
        }
        if (log.passes.isNotEmpty()) out += "Passes: " + log.passes.joinToString("; ") + "."
        if (log.loadedKnown) out += "Data loaded while the passes ran: about ${Math.round(log.loadedBytes / 1_000_000.0)} MB (everything this app received in that time)."
        if (log.reference.isNotEmpty()) {
            out += "Reference: the ${log.reference} frame as the decoder made it, cut down to the size shown by Lanczos-3 (the ideal scaler; the screen's own scaler is bilinear). " +
                "Edge = how much edge the still has as a share of the reference's (100 % = the same; below: softer; above: more, which aliasing, ringing and noise also add). " +
                "Likeness = SSIM on 8x8 windows (1.000 = the same picture), PSNR in dB (higher = nearer). A frame counts only when it is the reference's moment (the two agree at 160 pixels wide); middles of the frames that did. " +
                "The reference stream's own rows show what the screen's scaling does to the ideal picture (bilinear against Lanczos: at full screen it may lose some edge, on the small video page it may add aliasing, which reads as more edge and less likeness); the other rows add what a smaller or more compressed stream loses."
        } else {
            out += "There was no reference (the decoded frame of the best stream could not be read), so only the own picture against the TextureView can be compared."
        }
        if (log.streams.isNotEmpty()) {
            out += "Streams that played:"
            log.streams.forEach { (label, facts) -> out += "  $label: $facts" }
        }
        if (log.views.isNotEmpty()) {
            out += "Size of the stills (the view; for the own picture also the surface its pictures are drawn on):"
            log.views.forEach { (k, v) -> out += "  $k: $v" }
        }
        for (place in listOf(PicturePlace.PAGE, PicturePlace.FULL)) {
            val rows = gs.filter { it.place == place }
            if (rows.isEmpty()) continue
            out += ""
            out += "$place:"
            out += "  " + "stream".padEnd(13) + "picture".padEnd(13) + "edge".padEnd(9) + "likeness".padEnd(10) + "PSNR".padEnd(10) + "frames".padEnd(8) + "detail"
            for (g in rows) {
                val of = "${g.used.size}/${g.shots.size}"
                val flat = g.detail < FLAT_DETAIL
                out += "  " + g.stream.padEnd(13) + PicturePath.short(g.path).padEnd(13) + (if (g.used.isEmpty()) "-" else pct(g.sharp)).padEnd(9) +
                    (if (g.used.isEmpty()) "-" else f(g.ssim, 3)).padEnd(10) + (if (g.used.isEmpty()) "-" else f(g.psnr, 1) + " dB").padEnd(10) + of.padEnd(8) +
                    f(g.detail, 1) + (if (flat) " (flat: little to tell sharp from soft)" else "") + (if (g.shots.any { it.unsteady }) " (picture still changing)" else "")
            }
        }
        val judged = log.shots.filter { it.sameMoment != null }
        if (judged.isNotEmpty()) {
            val off = judged.count { it.sameMoment == false }
            val lowest = judged.filter { it.sameMoment == true }.minOfOrNull { it.moment } ?: Double.NaN
            out += ""
            out += "Frames: $off of ${judged.size} stills were not the reference's moment and are left out of the numbers (the likeness at 160 pixels wide must be at least ${f(PictureMetrics.SAME_MOMENT, 2)}; " +
                "the lowest that counted: ${f(lowest, 3)}). A high number of them means the streams did not stop on the same frame, and the rows say little."
        }
        // own against TextureView
        val ps = pairSummary(log.pairs)
        out += ""
        if (ps != null) {
            out += "Own sharp picture against the TextureView (same stream, frame and place, ${ps.n} pairs): likeness ${f(ps.ssimMedian, 4)} in the middle (lowest ${f(ps.ssimLowest, 4)}), PSNR ${f(ps.psnrMedian, 1)} dB, " +
                "edge of the own picture ${pct1(ps.edgeMedian)} of the TextureView's (${pct1(ps.edgeLowest)} to ${pct1(ps.edgeHighest)}), pixels differ by ${f(ps.meanDiff, 2)} levels on average and ${ps.maxDiff} at most."
            out += pairVerdict(ps)
            if (log.pairsLeftOut > 0) out += "${log.pairsLeftOut} more pairs were left out of this: one of the two stills was not the reference's moment or was still changing."
            summary += "Pictures: " + pairVerdict(ps)
        } else if (gs.any { it.path == PicturePath.OWN } && gs.any { it.path == PicturePath.TEXTURE }) {
            out += "The own picture could not be set against the TextureView's (no pair of stills of the same size" + (if (log.pairsLeftOut > 0) ", ${log.pairsLeftOut} left out because a still was not the reference's moment or was still changing" else "") + ")."
        } else if (gs.none { it.path == PicturePath.OWN }) {
            out += "The own picture was not read, so it was not set against the TextureView's."
        }
        // which stream is nearest the reference, at each place, on the TextureView (the pictures the app mostly shows)
        for (place in listOf(PicturePlace.PAGE, PicturePlace.FULL)) {
            val rows = gs.filter { it.place == place && it.path == PicturePath.TEXTURE && it.used.isNotEmpty() }
            if (rows.size < 2) continue
            val best = rows.sortedByDescending { it.ssim }
            out += "Nearest the reference at the $place (TextureView): " + best.joinToString(", ") { "${it.stream} (likeness ${f(it.ssim, 3)}, edge ${pct(it.sharp)})" } + "."
        }
        val shownBest = gs.filter { it.path == PicturePath.TEXTURE && it.used.isNotEmpty() }
        if (shownBest.isNotEmpty() && log.reference.isNotEmpty()) {
            summary += "Pictures: nearest the ${log.reference} reference on this screen (TextureView, likeness): " +
                listOf(PicturePlace.PAGE, PicturePlace.FULL).mapNotNull { pl ->
                    shownBest.filter { it.place == pl }.maxByOrNull { it.ssim }?.let { "$pl ${it.stream} (${f(it.ssim, 3)})" }
                }.joinToString(", ") + "."
        }
        if (log.kept > 0) out += "Kept ${log.kept} pictures as PNG files in ${log.keptWhere}: the first frame of every stream and picture, to look at (and to send)."
        out += "Not measured: the plain SurfaceView (the display hardware scales it after the app can read it, so what the screen shows cannot be read); smoothness (how many pictures a second reach the screen: the speed part of the Performance test counts those); colour (brightness only is compared); the picture while it moves."
        if (log.notes.isNotEmpty()) {
            out += "Notes:"
            log.notes.take(40).forEach { out += "  - $it" }
            if (log.notes.size > 40) out += "  - ... ${log.notes.size - 40} more"
        }
        return PictureText(summary, out)
    }
}

/**
 * Runs the picture comparison on a tablet: opens video A with [PicturePath] as its picture, then for the page and full screen plays each stream of [PerfPictures.plan]
 * and, for each of the frames, seeks, pauses, waits for a steady picture, reads a still and measures it ([PictureMetrics]). The first pass (the TextureView) also reads the
 * reference stream's decoded frames, which every later still is judged against, and leaves its stills in a cache folder for the second pass (the own picture) to be
 * set against. Nothing is stored but the numbers in [log]; the cache folder goes at the end ([clean]).
 */
class PictureRun(
    private val app: AppState,
    private val open: suspend (String) -> Long,
    private val close: () -> Unit,
    private val toPage: () -> Unit,
    val log: PictureLog = PictureLog(),
) {
    private val dir get() = app.platform.cacheDir / "picture-test"
    private val source = arrayOfNulls<Plane>(PerfPictures.SPOTS.size)
    /** how many streams were asked for the decoded frame of each spot (a stream whose read failed leaves it to the next one, twice at most) */
    private val sourceTries = IntArray(PerfPictures.SPOTS.size)
    /** the TextureView stills (keys of [key]) that a still of the own picture may be set against: the reference's moment, and steady */
    private val pairable = HashSet<String>()
    private val ideals = HashMap<String, Plane>()
    private var plan: List<PictureWant> = emptyList()
    private var ascending = true
    private var fails = 0
    private val stamp = java.time.LocalDateTime.now().let { "%02d%02d-%02d%02d".format(it.monthValue, it.dayOfMonth, it.hour, it.minute) }

    /** the PNG files are kept too (first frame of each stream and picture) */
    var keep = false

    /** the folder of the stills the second pass is set against goes: at the start, and when the test ends */
    fun clean() {
        runCatching { FileSystem.SYSTEM.deleteRecursively(dir, mustExist = false) }
        runCatching { FileSystem.SYSTEM.delete(app.platform.cacheDir / "picture-test.png", mustExist = false) }
    }

    suspend fun pass(path: String, videoId: String) {
        if (!app.player.canGrabPicture) throw PerfSkip("this player cannot read a still")
        if (path == PicturePath.OWN && !app.player.canGlPicture) throw PerfSkip("the own sharp picture does not exist on this Android version")
        if (path == PicturePath.TEXTURE) clean()
        close()
        app.player.setTextureSurface(true)
        app.player.setGlPicture(path == PicturePath.OWN)
        app.player.setHalfRate(HalfRate.OFF)
        app.player.setEvenTiming(false)
        app.player.setGlPace(GlPace.AUTO)
        app.playback.codecFor = null
        toPage()
        delay(800)
        val deadline = Sys.monoMs() + PASS_MS
        val first = open(videoId)
        if (first < 0) throw PerfSkip("video A showed no picture: " + (app.playback.error?.take(100) ?: "nothing came"))
        val s = app.playback.stream ?: throw PerfSkip("the video's streams are not known")
        if (plan.isEmpty()) {
            plan = PerfPictures.plan(s.video, app.player::plays)
            if (plan.isEmpty()) throw PerfSkip("video A offers no stream the decoder takes")
            log.videoId = videoId
            log.lengthSec = s.lengthSec
        }
        if (log.positionsMs.isEmpty()) {
            val fps = s.video.filter { it.fps in 1..120 && it.height in 360..1080 }.map { it.fps }.minOrNull() ?: 30
            log.fps = fps
            val lengthMs = app.player.state.value.durationMs.takeIf { it > 0 } ?: (s.lengthSec * 1000L)
            log.positionsMs = PerfPictures.positions(lengthMs, fps)
        }
        val before = log.shots.count { it.path == path }
        val rx0 = app.platform.receivedBytes()
        fails = 0
        var leftStreams = 0
        var stopped = ""
        try {
            places@ for (place in listOf(PicturePlace.PAGE, PicturePlace.FULL)) {
                if (place == PicturePlace.FULL) { app.setFull(true); delay(1_500) }
                for (want in plan) {
                    if (Sys.monoMs() > deadline) { stopped = "ran out of time ($place, ${want.label} and the streams after it were not read)"; break@places }
                    val fmt = select(want)
                    if (fmt == null) { log.notes += "${PicturePath.short(path)}, $place: ${want.label} did not start within 20 s"; continue }
                    val label = "${fmt.height}p ${codecLabel(fmt.codecFamily)}"
                    log.streams.getOrPut(label) { PerfPictures.facts(fmt) }
                    val order = if (ascending) log.positionsMs.indices.toList() else log.positionsMs.indices.reversed()
                    ascending = !ascending
                    for (k in order) {
                        capture(path, place, label, k, log.positionsMs[k])
                        if (fails >= 3) {
                            // one flaky stream does not end the pass: it is left, the next one is tried; three left streams end it
                            log.notes += "${PicturePath.short(path)}, $place, $label: three stills in a row could not be read, the stream was left"
                            fails = 0
                            leftStreams++
                            break
                        }
                    }
                    if (leftStreams >= 3) { stopped = "three streams could not be read, so the pass was left ($place)"; break@places }
                }
            }
        } finally {
            if (stopped.isNotEmpty()) log.notes += "${PicturePath.short(path)}: $stopped"
            log.passes += "${PicturePath.short(path)}: ${log.shots.count { it.path == path } - before} stills"
            val rx1 = app.platform.receivedBytes()
            if (rx0 >= 0 && rx1 >= rx0) { log.loadedBytes += rx1 - rx0; log.loadedKnown = true }
            runCatching { if (app.fullscreen) app.setFull(false) }
        }
    }

    /** plays [want] from where the video is (the height pinned) until its first picture, and answers the format that plays; null when it does not within 20 s */
    private suspend fun select(want: PictureWant): Format? {
        app.playback.playWithCodec(want.codec, want.height)
        val t0 = Sys.monoMs()
        while (Sys.monoMs() - t0 < 20_000) {
            delay(200)
            val st = app.player.state.value
            if (st.error != null) return null
            val f = app.playback.stream?.video?.firstOrNull { it.itag == st.videoItag } ?: continue
            if (f.codecFamily == want.codec && f.height == want.height && !st.buffering) {
                val rendered = app.player.playbackStats()?.rendered ?: 1
                if (rendered > 0) return f
            }
        }
        return null
    }

    /** paused on the frame at [pos]: true when the player showed it (it was not buffering and had drawn a picture since the seek), then a moment for the picture to reach the view */
    private suspend fun showFrame(pos: Long): Boolean {
        app.player.pause()
        delay(150)
        val before = app.player.playbackStats()?.rendered
        app.player.seekTo(pos)
        val t0 = Sys.monoMs()
        var ok = false
        while (Sys.monoMs() - t0 < 10_000) {
            delay(120)
            val st = app.player.state.value
            if (st.error != null) return false
            val rendered = app.player.playbackStats()?.rendered
            val drawn = before == null || rendered == null || rendered > before
            if (!st.buffering && drawn && Sys.monoMs() - t0 >= 300) { ok = true; break }
        }
        delay(350)
        return ok
    }

    /** a still of [size], asked again until two in a row are the same (a picture still on its way changes): the last one and whether it settled; an error is tried again three times */
    private suspend fun still(size: GrabSize, png: String?): Pair<PictureGrab, Boolean> {
        var last: PictureGrab? = null
        var errors = 0
        var tries = 0
        while (tries < 5) {
            val g = app.player.grabPicture(size, if (tries >= 1) png else null)
            val p = g.plane
            if (p == null) {
                if (++errors >= 3) return g to false
                delay(400)
                continue
            }
            tries++
            val prev = last?.plane
            if (prev != null && prev.w == p.w && prev.h == p.h && PictureMetrics.meanAbsDiff(prev, p) < STEADY_LEVELS) return g to true
            last = g
            delay(250)
        }
        return last!! to false
    }

    private fun ideal(place: String, k: Int, w: Int, h: Int): Plane? {
        val s = source[k] ?: return null
        if (ideals.size > 12) ideals.clear()
        return ideals.getOrPut("$place:$k:${w}x$h") { PictureMetrics.resize(s, w, h) }
    }

    private fun key(place: String, stream: String, k: Int) = "T-" + (place + "-" + stream + "-" + k).replace(Regex("[^A-Za-z0-9]+"), "_")

    private suspend fun capture(path: String, place: String, label: String, k: Int, pos: Long) {
        val who = "${PicturePath.short(path)}, $place, $label, frame ${k + 1}"
        if (!showFrame(pos)) { log.notes += "$who: no picture after the seek"; fails++; return }
        val tmp = (app.platform.cacheDir / "picture-test.png").toString()
        // the reference's decoded frames, in the first pass at the page (a TextureView gives them at the video's own size): the first stream that plays gives them (the
        // plan has the best first); when its read failed, the next stream is asked (twice at most) and the report says whose frame it is
        if (path == PicturePath.TEXTURE && place == PicturePlace.PAGE && source[k] == null && sourceTries[k] < 2) {
            sourceTries[k]++
            val (src, _) = still(GrabSize.SOURCE, if (keep && k == 0) tmp else null)
            val p = src.plane
            if (p != null) {
                source[k] = p
                if (log.reference.isEmpty()) log.reference = label
                else if (label != log.reference) log.notes += "frame ${k + 1}: the reference is the $label's decoded frame (the ${log.reference}'s could not be read)"
                if (keep && k == 0) save(tmp, "reference $label, decoded frame (${p.w}x${p.h})")
            } else log.notes += "$who: the decoded frame could not be read: ${src.error}"
        }
        val (g, steady) = still(GrabSize.SHOWN, if (keep && k == 0) tmp else null)
        val p = g.plane
        if (p == null) { log.notes += "$who: ${g.error ?: "no picture"}" + (if (g.view.isNotEmpty()) " (${g.view})" else ""); fails++; return }
        val wanted = PicturePath.source(path)
        // not what was asked for (the own renderer was not ready, so the view is a TextureView): not counted, and not a success either, so a pass of them ends
        if (g.from != wanted) { log.notes += "$who: the picture was read from the ${g.from}, not the $wanted (the other path is in use): not counted"; fails++; return }
        fails = 0
        log.views.getOrPut("${PicturePath.short(path)} $place") { "${p.w}x${p.h}, ${g.view}" }
        if (keep && k == 0) save(tmp, "${PicturePath.short(path)}, $place, $label")
        val shot = measure(path, place, label, k, p, steady)
        log.shots += shot
        // a still is set against the other path's only when both are steady and, where there is a reference, its moment
        val ok = !shot.unsteady && shot.sameMoment != false
        if (path == PicturePath.TEXTURE) {
            val kk = key(place, label, k)
            withContext(Sys.IO) { runCatching { put(kk, p) } }
            if (ok) pairable += kk
        } else pair(place, label, k, p, ok)
    }

    private suspend fun measure(path: String, place: String, label: String, k: Int, p: Plane, steady: Boolean): PictureShot = withContext(kotlinx.coroutines.Dispatchers.Default) {
        val shown = "${p.w}x${p.h}"
        val ref = ideal(place, k, p.w, p.h)
        val d = PictureMetrics.detail(p)
        if (ref == null) return@withContext PictureShot(path, place, label, k, shown, d, unsteady = !steady)
        val moment = PictureMetrics.coarseSsim(p, ref)
        if (moment < PictureMetrics.SAME_MOMENT) return@withContext PictureShot(path, place, label, k, shown, d, sameMoment = false, moment = moment, unsteady = !steady)
        val m = PictureMetrics.measure(p, ref)
        PictureShot(path, place, label, k, shown, d, m.sharpness, m.ssim, m.psnr, true, moment, !steady)
    }

    /** the own picture's still against the TextureView's of the same stream, place and frame, when the first pass left one of the same size */
    private suspend fun pair(place: String, label: String, k: Int, own: Plane, ownOk: Boolean) {
        val kk = key(place, label, k)
        val tex = withContext(Sys.IO) { get(kk) } ?: return
        if (!ownOk || kk !in pairable) { log.pairsLeftOut++; return }
        if (tex.w != own.w || tex.h != own.h) {
            log.notes += "$place, $label, frame ${k + 1}: the own picture is ${own.w}x${own.h} and the TextureView's was ${tex.w}x${tex.h}: not set against each other"
            return
        }
        val pr = withContext(kotlinx.coroutines.Dispatchers.Default) {
            var worst = 0
            for (i in own.v.indices) worst = maxOf(worst, abs((own.v[i].toInt() and 0xFF) - (tex.v[i].toInt() and 0xFF)))
            val edge = PictureMetrics.sharpness(own, tex)
            PicturePair(place, label, k, PictureMetrics.ssim(own, tex), PictureMetrics.psnr(own, tex), edge, PictureMetrics.meanAbsDiff(own, tex), worst)
        }
        log.pairs += pr
    }

    /** the file goes into the pictures folder off the main thread (a MediaStore insert and a copy of a file), and the temporary one is gone either way */
    private suspend fun save(png: String, what: String) {
        val name = "YT Lite picture test $stamp - $what".replace(Regex("""[\\/:*?"<>|]"""), "")
        val at = withContext(Sys.IO) {
            val r = runCatching { app.platform.saveScreenshot(png, name, clip = false, sub = "Picture test") }.getOrNull()
            runCatching { FileSystem.SYSTEM.delete(png.toPath(), mustExist = false) }
            r
        }
        if (at != null) { log.kept++; log.keptWhere = "Pictures/YT Lite/Picture test" }
    }

    private fun put(key: String, p: Plane) {
        FileSystem.SYSTEM.createDirectories(dir)
        FileSystem.SYSTEM.write(dir / key) { writeInt(p.w); writeInt(p.h); write(p.v) }
    }

    private fun get(key: String): Plane? = runCatching {
        FileSystem.SYSTEM.read(dir / key) {
            val w = readInt()
            val h = readInt()
            Plane(w, h, readByteArray(w.toLong() * h))
        }
    }.getOrNull()

    private companion object {
        /** a pass may take this long (the step's own limit is a little more) */
        const val PASS_MS = 420_000L
        /** two stills one after the other are "the same picture" when their mean difference is under this many levels */
        const val STEADY_LEVELS = 0.25
    }
}
