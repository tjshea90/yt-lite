package app.ytlite.ui

import app.ytlite.engine.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the picture comparison plays and what its report says (PerfPictures.kt); the driver that reads the stills is not run here (no tablet), the numbers are made by PictureMetrics (PictureMetricsTest). */
class PerfPicturesTest {
    private fun fmt(itag: Int, codecs: String, h: Int, fps: Int = 30, mime: String = "video/mp4") =
        Format(itag, "https://x/$itag", mime, codecs, width = h * 16 / 9, height = h, fps = fps, bitrate = h * 3000, initRange = 0L..99L, indexRange = 100L..199L)

    private val all = listOf(
        fmt(137, "avc1.640028", 1080), fmt(136, "avc1.4d401f", 720), fmt(135, "avc1.4d401e", 480), fmt(134, "avc1.4d401e", 360),
        fmt(248, "vp9", 1080, mime = "video/webm"), fmt(247, "vp9", 720, mime = "video/webm"), fmt(244, "vp9", 480, mime = "video/webm"),
        fmt(399, "av01.0.08M.08", 1080, mime = "video/mp4"),
        Format(140, "https://x/140", "audio/mp4", "mp4a.40.2"),
    )

    @Test fun the_streams_to_play_start_with_the_best_h264_which_is_the_reference() {
        val plan = PerfPictures.plan(all) { true }
        assertEquals(listOf("1080p H.264", "720p H.264", "480p H.264", "720p VP9", "1080p VP9"), plan.map { it.label })
    }

    @Test fun a_codec_the_decoder_does_not_take_is_left_out() {
        val plan = PerfPictures.plan(all) { it.codecFamily == "h264" }
        assertEquals(listOf("1080p H.264", "720p H.264", "480p H.264"), plan.map { it.label })
    }

    @Test fun a_video_without_1080_is_judged_against_its_720() {
        val no1080 = all.filter { it.height != 1080 }
        val plan = PerfPictures.plan(no1080) { true }
        assertEquals(listOf("720p H.264", "480p H.264", "720p VP9"), plan.map { it.label })
    }

    @Test fun audio_and_unknown_sizes_are_never_planned() {
        assertEquals(emptyList<String>(), PerfPictures.plan(listOf(Format(140, "u", "audio/mp4", "mp4a.40.2"))) { true }.map { it.label })
        assertEquals(listOf("360p H.264"), PerfPictures.plan(listOf(fmt(134, "avc1.4d401e", 360))) { true }.map { it.label })
    }

    /** how far from the nearest edge between two frames of a grid of [frameMs], as a share of a frame (0.5 = the middle) */
    private fun edge(t: Long, frameMs: Double): Double {
        val x = t / frameMs
        val ph = x - Math.floor(x)
        return minOf(ph, 1 - ph)
    }

    @Test fun frames_sit_far_from_the_edge_between_two_frames_in_the_grid_of_the_rate_and_of_its_ntsc_twin() {
        for (fps in listOf(24, 25, 30, 50, 60)) for (len in listOf(95_000L, 300_000L, 1_234_567L, 3_600_000L, 10_800_000L)) {
            val ps = PerfPictures.positions(len, fps)
            assertEquals(3, ps.size)
            for ((i, p) in ps.withIndex()) {
                val what = "spot $i of $len ms at $fps fps: $p"
                assertEquals(what, len * PerfPictures.SPOTS[i], p.toDouble(), 1000.0 / fps)
                val plain = edge(p, 1000.0 / fps)
                if (fps in listOf(24, 30, 60)) {
                    // the list says 30 for 29.97 too: the frame must be far from an edge in both grids
                    val ntsc = edge(p, 1001.0 / fps)
                    assertTrue("$what: $plain, $ntsc", plain >= 0.2 && ntsc >= 0.2)
                } else assertTrue("$what: $plain", plain >= 0.45)
            }
        }
    }

    @Test fun a_stream_the_manifest_leaves_out_is_not_planned() {
        val no = Format(137, "https://x/137", "video/mp4", "avc1.640028", width = 1920, height = 1080, fps = 30, bitrate = 4_000_000)
        assertEquals(listOf("720p H.264"), PerfPictures.plan(listOf(no, fmt(136, "avc1.4d401f", 720))) { true }.map { it.label })
    }

    private fun shot(path: String, place: String, stream: String, frame: Int, sharp: Double, ssim: Double, psnr: Double = 38.0, same: Boolean? = true, detail: Double = 9.0, shown: String = "600x338") =
        PictureShot(path, place, stream, frame, shown, detail, sharp, ssim, psnr, same)

    private fun log(own: Double = 1.0, ownSsim: Double = 0.9999): PictureLog {
        val l = PictureLog()
        l.videoId = "abcdefghijk"; l.lengthSec = 300; l.fps = 30; l.positionsMs = listOf(60_016, 150_016, 240_016)
        l.reference = "1080p H.264"
        l.streams["1080p H.264"] = "itag 137, avc1.640028, 1920x1080, 30 fps, 4.0 Mbit/s"
        l.streams["720p H.264"] = "itag 136, avc1.4d401f, 1280x720, 30 fps, 1.6 Mbit/s"
        l.views["TextureView video page"] = "600x338, view 600x338, read at 600x338"
        for (path in listOf(PicturePath.TEXTURE, PicturePath.OWN)) for (place in listOf(PicturePlace.PAGE, PicturePlace.FULL)) {
            val k = if (path == PicturePath.OWN) own else 1.0
            for (f in 0..2) {
                l.shots += shot(path, place, "1080p H.264", f, 0.98 * k, 0.97)
                l.shots += shot(path, place, "720p H.264", f, 0.93 * k, 0.95)
            }
        }
        for (place in listOf(PicturePlace.PAGE, PicturePlace.FULL)) for (s in listOf("1080p H.264", "720p H.264")) for (f in 0..2)
            l.pairs += PicturePair(place, s, f, ownSsim, 55.0, own, 0.1, 3)
        l.passes += "TextureView: 12 stills"; l.passes += "own picture: 12 stills"
        return l
    }

    @Test fun an_empty_log_says_nothing() = assertNull(PerfPictures.text(PictureLog()))

    @Test fun the_same_picture_is_called_the_same_and_does_not_claim_more_than_a_still_holds() {
        val t = PerfPictures.text(log())!!
        val all = t.section.joinToString("\n")
        assertTrue(all, all.contains("are the same picture in brightness"))
        // colour was not read in this log, so the text does not send the reader to a colour check that was not made
        assertFalse(all, all.contains("colour (see below)"))
        assertTrue(all, all.contains("it is something a still does not hold (smoothness, the moment a picture is shown)"))
        val read = PerfPictures.text(coloured(null, null))!!.section.joinToString("\n")
        assertTrue(read, read.contains("it is colour (see below) or something a still does not hold"))
        assertTrue(all.contains("Reference: the 1080p H.264 frame"))
        assertTrue(all.contains("itag 136"))
        assertTrue(all.contains("video page:"))
        assertTrue(all.contains("full screen:"))
        assertTrue(all.contains("Not measured: the plain SurfaceView"))
        assertTrue(t.summary.first().startsWith("Pictures: In these stills the own picture and the TextureView's are the same picture"))
    }

    @Test fun a_softer_own_picture_is_called_softer() {
        val t = PerfPictures.text(log(own = 0.90, ownSsim = 0.97))!!
        val all = t.section.joinToString("\n")
        assertTrue(all, all.contains("has less edge than the TextureView's (90.0 % of it"))
        assertTrue(all.contains("it is softer"))
    }

    @Test fun a_sharper_or_noisier_own_picture_is_called_so_with_the_doubt() {
        val t = PerfPictures.text(log(own = 1.08, ownSsim = 0.97))!!
        val all = t.section.joinToString("\n")
        assertTrue(all, all.contains("more edge than the TextureView's (108.0 % of it"))
        assertTrue(all.contains("noisier"))
    }

    @Test fun equal_edge_but_a_different_picture_says_so() {
        val t = PerfPictures.text(log(own = 1.0, ownSsim = 0.93))!!
        val all = t.section.joinToString("\n")
        assertTrue(all, all.contains("as much edge as the TextureView's"))
        assertTrue(all.contains("is not the same picture"))
    }

    @Test fun flat_stills_have_no_edge_to_compare_and_do_not_turn_the_range_into_dashes() {
        val flat = PerfPictures.pairSummary(listOf(PicturePair("p", "s", 0, 0.999, 50.0, Double.NaN, 0.1, 2)))!!
        assertTrue(PerfPictures.pairVerdict(flat), PerfPictures.pairVerdict(flat).contains("no edge to compare"))
        val mixed = PerfPictures.pairSummary(listOf(
            PicturePair("p", "s", 0, 0.999, 50.0, Double.NaN, 0.1, 2), PicturePair("p", "s", 1, 0.999, 50.0, 0.99, 0.1, 2), PicturePair("p", "s", 2, 0.999, 50.0, 1.01, 0.1, 2),
        ))!!
        assertEquals(0.99, mixed.edgeLowest, 1e-9)
        assertEquals(1.01, mixed.edgeHighest, 1e-9)
    }

    @Test fun pairs_that_were_left_out_are_counted_in_the_report() {
        val l = log()
        l.pairsLeftOut = 2
        val all = PerfPictures.text(l)!!.section.joinToString("\n")
        assertTrue(all, all.contains("2 more pairs were left out"))
        val none = log()
        none.pairs.clear()
        none.pairsLeftOut = 6
        val text = PerfPictures.text(none)!!.section.joinToString("\n")
        assertTrue(text, text.contains("6 left out because a still was not the reference's moment"))
    }

    @Test fun the_thresholds_are_where_the_text_says() {
        val s = PerfPictures.pairSummary(listOf(PicturePair("p", "s", 0, PerfPictures.SAME_SSIM, 50.0, 1.0 + PerfPictures.SAME_EDGE - 0.001, 0.1, 2)))!!
        assertTrue(PerfPictures.pairVerdict(s).contains("are the same picture"))
        val below = PerfPictures.pairSummary(listOf(PicturePair("p", "s", 0, PerfPictures.SAME_SSIM - 0.001, 50.0, 1.0, 0.1, 2)))!!
        assertFalse(PerfPictures.pairVerdict(below).contains("are the same picture"))
        assertNull(PerfPictures.pairSummary(emptyList()))
    }

    @Test fun a_frame_that_was_not_the_references_moment_is_counted_but_not_measured() {
        val l = log()
        l.shots.clear()
        l.shots += shot(PicturePath.TEXTURE, PicturePlace.PAGE, "720p H.264", 0, 0.9, 0.95)
        l.shots += shot(PicturePath.TEXTURE, PicturePlace.PAGE, "720p H.264", 1, Double.NaN, Double.NaN, Double.NaN, same = false)
        l.shots += shot(PicturePath.TEXTURE, PicturePlace.PAGE, "720p H.264", 2, 0.92, 0.96)
        val all = PerfPictures.text(l)!!.section.joinToString("\n")
        val row = all.lines().first { it.contains("720p H.264") && it.contains("TextureView") && it.contains("/") }
        assertTrue(row, row.contains("2/3"))
        // the middle of the two that counted, not of the three
        assertTrue(row, row.contains("91 %"))
        // and the report says how many frames were left out
        assertTrue(all, all.contains("Frames: 1 of 3 stills were not the reference's moment"))
    }

    @Test fun the_data_loaded_is_said_only_when_it_was_counted() {
        val l = log()
        assertFalse(PerfPictures.text(l)!!.section.joinToString("\n").contains("Data loaded"))
        l.loadedKnown = true; l.loadedBytes = 187_400_000
        val all = PerfPictures.text(l)!!.section.joinToString("\n")
        assertTrue(all, all.contains("Data loaded while the passes ran: about 187 MB"))
    }

    @Test fun a_flat_frame_is_flagged_and_no_reference_leaves_dashes() {
        val l = PictureLog()
        l.positionsMs = listOf(1000)
        l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.PAGE, "720p H.264", 0, "600x338", 0.6)
        l.shots += PictureShot(PicturePath.OWN, PicturePlace.PAGE, "720p H.264", 0, "600x338", 0.6, unsteady = true)
        val all = PerfPictures.text(l)!!.section.joinToString("\n")
        assertTrue(all, all.contains("There was no reference"))
        assertTrue(all.contains("(flat: little to tell sharp from soft)"))
        assertTrue(all.contains("(picture still changing)"))
        assertTrue(all.contains("The own picture could not be set against the TextureView's"))
    }

    @Test fun notes_are_listed_and_cut_at_forty() {
        val l = log()
        repeat(45) { l.notes += "note $it" }
        val all = PerfPictures.text(l)!!.section.joinToString("\n")
        assertTrue(all.contains("- note 39"))
        assertFalse(all.contains("- note 40"))
        assertTrue(all.contains("5 more"))
    }

    @Test fun the_report_carries_the_section_and_the_summary_line() {
        val t = PerfPictures.text(log())!!
        val report = PerfReport.build("head", emptyList(), emptyList(), 0, "", t)
        assertTrue(report, report.contains("Picture comparison (1.15.0)"))
        val stood = report.substringAfter("What stood out:\n").substringBefore("\n\n")
        assertTrue(stood, stood.contains("Pictures:"))
        // a run of the picture comparison alone measured no scrolling and no video: it must not say that nothing stood out there
        assertFalse(report, report.contains("Nothing stood out"))
        // without a picture test the report is what it was
        assertFalse(PerfReport.build("head", emptyList(), emptyList(), 0, "").contains("Picture comparison"))
        assertTrue(PerfReport.build("head", emptyList(), emptyList(), 0, "").contains("No scrolling or video part ran"))
        assertNotNull(t)
    }

    // ------------------------------------------------------------------------------------------------ colour, fine texture, the legend (1.14.1)

    /** pairs for two streams at two places; the own picture's colour is the TextureView's except where [offPlace] and [offStream] say (the 1.14.0 tablet: full screen, 720p H.264) */
    private fun coloured(offPlace: String?, offStream: String?, diff: Rgb = Rgb(3.9, 4.6, -0.5)): PictureLog {
        val l = log()
        l.pairs.clear()
        for (place in listOf(PicturePlace.PAGE, PicturePlace.FULL)) for (s in listOf("1080p H.264", "720p H.264")) for (f in 0..2) {
            val off = place == offPlace && s == offStream
            l.pairs += PicturePair(place, s, f, if (off) 0.97 else 0.9999, 55.0, 1.0, 0.1, 3, 1.0, if (off) diff else Rgb(0.1, -0.1, 0.0))
        }
        return l
    }

    private fun row(ssim: Double = 0.9999, edge: Double = 1.0, fine: Double = 1.0, colour: Rgb? = Rgb(0.0, 0.0, 0.0), psnr: Double = 55.0, after: String = "") =
        PerfPictures.PairRow(PicturePlace.PAGE, "720p H.264", 3, ssim, ssim, psnr, edge, edge, edge, fine, 0.1, 3, colour, after)

    @Test fun a_colour_that_differs_is_named_in_its_row_and_in_the_lines_that_stood_out() {
        val t = PerfPictures.text(coloured(PicturePlace.FULL, "720p H.264"))!!
        val all = t.section.joinToString("\n")
        assertTrue(all, all.contains("colours differ from the TextureView's by more than 1.0 level of 255 in 1 of 4 rows"))
        assertTrue(all, all.contains("full screen, 720p H.264: +3.9 +4.6 -0.5"))
        assertTrue(all, all.contains("The numbers do not say why"))
        assertTrue(all, all.contains("another colour matrix or range"))
        assertFalse("no claim about which matrix was used", all.contains("BT.601 against BT.709"))
        assertTrue(all.contains("cannot be told from a still"))
        // the table has one line a stream and place, so the median over all of them cannot hide the one that differs
        val line = all.lines().first { it.contains("+3.9 +4.6 -0.5") && it.contains("colour differs") }
        assertTrue(line, line.trimStart().startsWith("full screen") && line.contains("720p H.264") && line.trimEnd().endsWith("colour differs"))
        assertEquals(3, all.lines().count { it.contains(" dB") && it.trimEnd().endsWith(" same") })
        assertTrue(t.summary.toString(), t.summary.any { it.startsWith("Pictures: colour of the own picture against the TextureView's: The own picture's colours differ") })
    }

    @Test fun colours_that_agree_say_so() {
        val t = PerfPictures.text(coloured(null, null))!!
        val all = t.section.joinToString("\n")
        assertTrue(all, all.contains("the colours agree"))
        assertTrue(all, all.contains("to within 0.1 levels of 255 (the limit is 1.0)"))
        assertFalse(all.contains("colours differ from the TextureView's"))
        assertTrue(t.summary.toString(), t.summary.any { it.contains("the colours agree") })
        // pairs whose colour was not read say nothing about it
        val none = log()
        assertFalse(PerfPictures.text(none)!!.section.joinToString("\n").contains("Colour:"))
    }

    @Test fun a_stream_row_carries_its_edge_range_fine_texture_and_colour_against_the_reference() {
        val l = PictureLog()
        l.videoId = "abcdefghijk"; l.lengthSec = 300; l.fps = 30; l.positionsMs = listOf(60_016, 150_016, 240_016)
        l.reference = "1080p H.264"
        l.streams["1080p H.264"] = "itag 137"; l.streams["720p VP9"] = "itag 247"
        val sharps = listOf(0.97, 0.99, 1.01)
        for (f in 0..2) {
            l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.PAGE, "1080p H.264", f, "600x338", 9.0, 1.0, 0.99, 40.0, true, 0.99, false, 1.0, Rgb(0.0, 0.1, 0.0))
            l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.PAGE, "720p VP9", f, "600x338", 9.0, sharps[f], 0.97, 38.0, true, 0.99, false, 0.80 + f * 0.1, Rgb(3.9, 4.6, -0.5))
        }
        l.colours += StreamColour(PicturePath.TEXTURE, PicturePlace.PAGE, "720p VP9", "file: no colour tags; decoder: BT.601 (625 lines), limited range, SDR")
        val t = PerfPictures.text(l)!!
        val all = t.section.joinToString("\n")
        val row = all.lines().first { it.trimStart().startsWith("720p VP9") && it.contains("TextureView") }
        assertTrue(row, row.contains("99 % (97-101)"))
        assertTrue(row, row.contains("90 %"))
        assertTrue(row, row.contains("+3.9 +4.6 -0.5"))
        assertTrue(all, all.contains("  720p VP9: file: no colour tags; decoder: BT.601 (625 lines), limited range, SDR (1 reading)"))
        // the lines that stood out answer "which quality is nearer the best"; the reference is not listed against itself
        assertTrue(t.summary.toString(), t.summary.any { it.startsWith("Pictures at the video page against the 1080p H.264 reference (TextureView; edge / fine texture / likeness): 720p VP9 99 % / 90 % / 0.970 (colour differs: its likeness is lowered by that).") })
        assertTrue(t.summary.toString(), t.summary.any { it.startsWith("Pictures: colour differs from the 1080p H.264 frame") && it.contains("TextureView, video page, 720p VP9 +3.9 +4.6 -0.5") })
        assertFalse(t.summary.toString(), t.summary.any { it.contains("1080p H.264 100 %") })
    }

    @Test fun the_reference_is_not_called_nearest_to_itself() {
        val l = PictureLog()
        l.positionsMs = listOf(1000); l.reference = "1080p H.264"
        l.streams["1080p H.264"] = "a"; l.streams["720p H.264"] = "b"; l.streams["480p H.264"] = "c"
        for ((s, ssim) in listOf("1080p H.264" to 0.995, "720p H.264" to 0.97, "480p H.264" to 0.94))
            l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.FULL, s, 0, "1024x576", 9.0, 0.9, ssim, 35.0, true, 0.99)
        val line = PerfPictures.text(l)!!.section.first { it.startsWith("Nearest the 1080p H.264 reference at the full screen") }
        assertTrue(line, line.contains("720p H.264 (likeness 0.970") && line.contains("480p H.264 (likeness 0.940"))
        assertFalse(line, line.contains("1080p H.264 (likeness"))
        // one stream besides the reference: nothing to put in order
        l.shots.removeAll { it.stream == "480p H.264" }
        assertTrue(PerfPictures.text(l)!!.section.none { it.startsWith("Nearest the") })
    }

    @Test fun stills_of_one_place_that_differ_in_size_are_listed() {
        val l = PictureLog()
        l.positionsMs = listOf(1000); l.reference = "720p H.264"
        l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.FULL, "720p H.264", 0, "1024x576", 9.0)
        l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.FULL, "480p H.264", 0, "1024x575", 9.0)
        val all = PerfPictures.text(l)!!.section.joinToString("\n")
        assertTrue(all, all.contains("The stills of one place were not all of one size"))
        assertTrue(all, all.contains("TextureView full screen: 720p H.264 1024x576; 480p H.264 1024x575"))
        l.shots.clear()
        l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.FULL, "720p H.264", 0, "1024x576", 9.0)
        l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.FULL, "480p H.264", 0, "1024x576", 9.0)
        assertFalse(PerfPictures.text(l)!!.section.joinToString("\n").contains("not all of one size"))
    }

    @Test fun a_row_is_judged_on_colour_edge_fine_texture_and_likeness() {
        assertEquals("same", PerfPictures.rowVerdict(row()))
        assertEquals("colour differs", PerfPictures.rowVerdict(row(colour = Rgb(3.9, 4.6, -0.5))))
        assertEquals("colour differs, softer edge", PerfPictures.rowVerdict(row(edge = 0.9, colour = Rgb(1.5, 0.0, 0.0))))
        assertEquals("softer edge, less fine texture", PerfPictures.rowVerdict(row(edge = 0.95, fine = 0.9)))
        assertEquals("more edge, more fine texture", PerfPictures.rowVerdict(row(edge = 1.05, fine = 1.1)))
        assertEquals("not the same picture", PerfPictures.rowVerdict(row(ssim = 0.97)))
        assertEquals("same (flat frames: no edge to compare)", PerfPictures.rowVerdict(row(edge = Double.NaN, fine = Double.NaN)))
        // colour that was not read is not a difference; the limit is where the text says
        assertEquals("same", PerfPictures.rowVerdict(row(colour = null)))
        assertEquals("same", PerfPictures.rowVerdict(row(colour = Rgb(PerfPictures.SAME_COLOUR, 0.0, 0.0))))
        assertEquals("colour differs", PerfPictures.rowVerdict(row(colour = Rgb(PerfPictures.SAME_COLOUR + 0.01, 0.0, 0.0))))
    }

    @Test fun the_same_edge_with_less_fine_texture_is_not_called_the_same() {
        val v = PerfPictures.pairVerdict(PerfPictures.pairSummary(listOf(PicturePair("p", "s", 0, 0.999, 50.0, 1.0, 0.1, 2, 0.90)))!!)
        assertTrue(v, v.contains("as much edge as the TextureView's (100.0 %) but less fine texture (90.0 % of the TextureView's)"))
        assertFalse(v.contains("are the same picture"))
        val same = PerfPictures.pairVerdict(PerfPictures.pairSummary(listOf(PicturePair("p", "s", 0, 0.999, 50.0, 1.0, 0.1, 2, 1.0 + PerfPictures.SAME_FINE - 0.001)))!!)
        assertTrue(same, same.contains("are the same picture in brightness") && same.contains("of its fine texture"))
    }

    @Test fun pairs_make_one_row_a_stream_and_place_in_the_order_they_came() {
        val rows = PerfPictures.pairRows(coloured(PicturePlace.FULL, "720p H.264").pairs)
        assertEquals(listOf("video page|1080p H.264", "video page|720p H.264", "full screen|1080p H.264", "full screen|720p H.264"), rows.map { "${it.place}|${it.stream}" })
        assertTrue(rows.all { it.n == 3 })
        assertEquals(listOf(false, false, false, true), rows.map { it.colourDiffers })
        assertEquals(3.9, rows[3].colour!!.r, 1e-9)
        assertEquals(0.97, rows[3].ssimMedian, 1e-9)
        assertTrue(PerfPictures.pairRows(emptyList()).isEmpty())
    }

    @Test fun colour_is_written_in_levels_with_a_sign_and_no_negative_zero() {
        assertEquals("+3.9 +4.6 -0.5", PerfPictures.colourText(Rgb(3.9, 4.6, -0.5)))
        assertEquals("0.0 0.0 0.0", PerfPictures.colourText(Rgb(0.04, -0.04, 0.0)))
        assertEquals("-", PerfPictures.colourText(null))
        assertEquals("-", PerfPictures.colourText(Rgb(Double.NaN, 0.0, 0.0)))
        assertNull(PerfPictures.colourVerdict(emptyList()))
        assertNull(PerfPictures.colourVerdict(listOf(row(colour = null))))
    }

    // ------------------------------------------------------------------------------------------------ what the independent review found (1.14.1)

    /** one place and stream whose pairs are [ssim] / [psnr], among five rows that are perfect: the middle of all pairs is perfect, the row is not */
    private fun oneOddRow(ssim: Double, psnr: Double, colour: Rgb? = Rgb(0.0, 0.0, 0.0)): PictureLog {
        val l = log()
        l.pairs.clear()
        for (place in listOf(PicturePlace.PAGE, PicturePlace.FULL)) for (s in listOf("1080p H.264", "720p H.264", "480p H.264")) for (f in 0..2) {
            val odd = place == PicturePlace.FULL && s == "720p H.264"
            l.pairs += PicturePair(place, s, f, if (odd) ssim else 0.9999, if (odd) psnr else 55.0, 1.0, 0.1, 3, 1.0, colour)
        }
        return l
    }

    @Test fun a_middle_that_says_the_same_picture_does_not_hide_the_one_row_that_is_not() {
        val t = PerfPictures.text(oneOddRow(0.93, 42.9))!!
        val all = t.section.joinToString("\n")
        val head = t.summary.first()
        assertTrue(head, head.startsWith("Pictures: In 1 of 6 rows (stream and place) the own picture is NOT the TextureView's in brightness or sharpness, although the middle of all 18 pairs says it is: full screen, 720p H.264: not the same picture."))
        assertFalse(head, head.contains("are the same picture"))
        assertTrue(all, all.contains("In the other 5 rows it is the same picture in brightness (likeness 0.9999 in the middle of all pairs)."))
        // the table still has the row, with its verdict
        assertTrue(all, all.lines().any { it.trimStart().startsWith("full screen") && it.contains("720p H.264") && it.trimEnd().endsWith("not the same picture") })
        // the plain log (no odd row) still gets the plain sentence
        assertTrue(PerfPictures.text(log())!!.summary.first().contains("are the same picture in brightness"))
    }

    @Test fun likeness_alone_does_not_call_a_row_with_a_low_psnr_the_same() {
        // 1.14.0: likeness 0.998 over a row of 42.9 dB was called the same as its neighbours' 52 to 60 dB
        assertEquals("pixels differ by more than about a level (42.9 dB)", PerfPictures.rowVerdict(row(ssim = 0.998, psnr = 42.9)))
        assertEquals("same", PerfPictures.rowVerdict(row(ssim = 0.998, psnr = PerfPictures.SAME_PSNR)))
        assertEquals("not the same picture", PerfPictures.rowVerdict(row(ssim = 0.97, psnr = 42.9)))
        val head = PerfPictures.text(oneOddRow(0.998, 42.9))!!.summary.first()
        assertTrue(head, head.contains("full screen, 720p H.264: pixels differ by more than about a level (42.9 dB)"))
        // a colour that differs moves the pixels too: the row says colour, not also "pixels differ"
        assertEquals("colour differs", PerfPictures.rowVerdict(row(ssim = 0.998, psnr = 42.9, colour = Rgb(3.9, 4.6, -0.5))))
    }

    @Test fun a_row_reads_the_frame_where_the_colour_differs_most_not_the_middle_of_the_frames() {
        val l = log()
        l.pairs.clear()
        // a grey frame shows nothing of a matrix error, a colourful one shows it: the middle of the three is zero
        val diffs = listOf(Rgb(0.0, 0.0, 0.0), Rgb(0.1, 0.0, 0.0), Rgb(3.9, 4.6, -0.5))
        for (f in 0..2) l.pairs += PicturePair(PicturePlace.FULL, "720p H.264", f, 0.9999, 55.0, 1.0, 0.1, 3, 1.0, diffs[f])
        val r = PerfPictures.pairRows(l.pairs).single()
        assertEquals(3.9, r.colour!!.r, 1e-9)
        assertEquals(4.6, r.colour!!.g, 1e-9)
        assertTrue(r.colourDiffers)
        // the same for a stream against the reference
        val g = PictureLog()
        g.positionsMs = listOf(1000, 2000, 3000); g.reference = "1080p H.264"
        for (f in 0..2) g.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.FULL, "720p VP9", f, "1024x576", 9.0, 0.99, 0.99, 40.0, true, 0.99, false, 1.0, diffs[f])
        val all = PerfPictures.text(g)!!
        assertTrue(all.section.joinToString("\n"), all.section.any { it.trimStart().startsWith("720p VP9") && it.contains("+3.9 +4.6 -0.5") })
        assertTrue(all.summary.toString(), all.summary.any { it.startsWith("Pictures: colour differs from the 1080p H.264 frame") && it.contains("+3.9 +4.6 -0.5") })
    }

    @Test fun a_colour_that_follows_the_stream_shown_before_it_says_so() {
        val l = log()
        l.pairs.clear()
        for (place in listOf(PicturePlace.PAGE, PicturePlace.FULL)) for (s in listOf("720p VP9", "720p H.264")) for (f in 0..2) {
            val off = place == PicturePlace.FULL && s == "720p H.264"
            l.pairs += PicturePair(place, s, f, 0.9999, 55.0, 1.0, 0.1, 3, 1.0, if (off) Rgb(3.9, 4.6, -0.5) else Rgb(0.0, 0.0, 0.0), if (off) "720p VP9" else "")
        }
        val rows = PerfPictures.pairRows(l.pairs)
        assertEquals(listOf("", "", "", "720p VP9"), rows.map { it.after })
        assertEquals("colour differs (shown right after 720p VP9)", PerfPictures.rowVerdict(rows[3]))
        assertEquals("same", PerfPictures.rowVerdict(rows[0]))
        val t = PerfPictures.text(l)!!
        val cv = t.summary.first { it.startsWith("Pictures: colour of the own picture") }
        assertTrue(cv, cv.contains("full screen, 720p H.264: +3.9 +4.6 -0.5 (shown right after 720p VP9)"))
        // the verdict claims no cause: it says what the numbers do not say
        assertFalse(cv, cv.contains("because"))
        assertTrue(cv, cv.contains("The numbers do not say why"))
    }

    @Test fun colour_tags_are_listed_per_stream_with_where_they_were_read_when_they_differ() {
        val l = log()
        val a = "file: primaries BT.709, limited range, SDR; decoder: BT.709, limited range, SDR"
        val b = "file: primaries BT.709, limited range, SDR; decoder: BT.601 (625 lines), limited range, SDR"
        for (path in listOf(PicturePath.TEXTURE, PicturePath.OWN)) for (place in listOf(PicturePlace.PAGE, PicturePlace.FULL))
            l.colours += StreamColour(path, place, "1080p H.264", a)
        l.colours += StreamColour(PicturePath.TEXTURE, PicturePlace.PAGE, "720p H.264", a)
        l.colours += StreamColour(PicturePath.OWN, PicturePlace.PAGE, "720p H.264", a)
        l.colours += StreamColour(PicturePath.OWN, PicturePlace.FULL, "720p H.264", b)
        val lines = PerfPictures.text(l)!!.section
        assertTrue(lines.toString(), lines.any { it.startsWith("Colour tags (") && it.contains("not its matrix coefficients") })
        // one reading, the same everywhere
        assertTrue(lines.toString(), lines.contains("  1080p H.264: $a (4 readings, all the same)"))
        // two different readings of one stream: each says where it was read
        assertTrue(lines.toString(), lines.contains("  720p H.264: $a (TextureView video page, own picture video page)"))
        assertTrue(lines.toString(), lines.contains("  720p H.264: $b (own picture full screen)"))
        // nothing read, nothing printed
        assertTrue(PerfPictures.text(log())!!.section.none { it.startsWith("Colour tags") })
    }

    @Test fun a_single_pair_is_not_called_pairs() {
        val l = log()
        l.pairs.clear()
        l.pairs += PicturePair(PicturePlace.PAGE, "720p H.264", 0, 0.9999, 55.0, 1.0, 0.1, 3)
        val all = PerfPictures.text(l)!!.section.joinToString("\n")
        assertTrue(all, all.contains("same stream, frame and place, 1 pair)"))
        assertFalse(all, all.contains("1 pairs"))
    }

    @Test fun a_row_whose_colour_differs_is_named_in_the_headline_and_its_brightness_is_not_judged_on_its_own() {
        val t = PerfPictures.text(coloured(PicturePlace.FULL, "720p H.264"))!!
        val head = t.summary.first()
        assertTrue(head, head.startsWith("Pictures: In 1 of 4 rows the colours differ (see Colour): full screen, 720p H.264; a colour that differs moves brightness and likeness too, so those two are not judged separately there. "))
        assertTrue(head, head.endsWith("In the other 3 rows it is the same picture in brightness (likeness 0.9999 in the middle of all pairs)."))
        assertFalse(head, head.contains("NOT the TextureView's"))
        // a row that is odd in sharpness AND in colour is in the first sentence, once
        val l = coloured(PicturePlace.FULL, "720p H.264")
        l.pairs.clear()
        for (place in listOf(PicturePlace.PAGE, PicturePlace.FULL)) for (s in listOf("1080p H.264", "720p H.264")) for (f in 0..2) {
            val off = place == PicturePlace.FULL && s == "720p H.264"
            l.pairs += PicturePair(place, s, f, 0.9999, 55.0, if (off) 0.9 else 1.0, 0.1, 3, 1.0, if (off) Rgb(3.9, 4.6, -0.5) else Rgb(0.0, 0.0, 0.0))
        }
        val both = PerfPictures.text(l)!!.summary.first()
        assertTrue(both, both.startsWith("Pictures: In 1 of 4 rows (stream and place) the own picture is NOT the TextureView's in brightness or sharpness, although the middle of all 12 pairs says it is: full screen, 720p H.264: softer edge. "))
        assertFalse(both, both.contains("the colours differ (see Colour)"))
    }

    // ------------------------------------------------------------------------------------------------ M19: what the 1.14.1 report showed

    private fun plan5() = PerfPictures.plan(all) { true }

    @Test fun at_the_page_the_reference_stays_first_then_the_other_codec_then_the_rest_of_the_reference_codec() {
        val plan = plan5()
        assertEquals(listOf("1080p H.264", "720p VP9", "1080p VP9", "720p H.264", "480p H.264"), PerfPictures.order(PicturePlace.PAGE, plan, null).map { it.label })
        // the page has a change from H.264 to VP9 and one from VP9 back to H.264 inside it
        assertEquals(listOf("h264", "vp9", "vp9", "h264", "h264"), PerfPictures.order(PicturePlace.PAGE, plan, null).map { it.codec })
        // every stream is shown once, whatever the order
        assertEquals(plan.map { it.label }.sorted(), PerfPictures.order(PicturePlace.PAGE, plan, null).map { it.label }.sorted())
    }

    @Test fun at_full_screen_the_stream_the_page_ended_on_goes_first_so_the_change_of_place_is_not_a_change_of_codec() {
        val plan = plan5()
        val page = PerfPictures.order(PicturePlace.PAGE, plan, null)
        val full = PerfPictures.order(PicturePlace.FULL, plan, page.last())
        assertEquals(listOf("480p H.264", "720p VP9", "1080p VP9", "1080p H.264", "720p H.264"), full.map { it.label })
        // the same stream goes across the change of place, and full screen has its own change from VP9 back to H.264, as the page has
        assertEquals(page.last().label, full.first().label)
        assertEquals(listOf("h264", "vp9", "vp9", "h264", "h264"), full.map { it.codec })
        assertEquals(plan.map { it.label }.sorted(), full.map { it.label }.sorted())
        // a page that ended on VP9 (the streams after it did not start) starts full screen on VP9, and then the other codec, then the rest of VP9
        val vp9Ended = PerfPictures.order(PicturePlace.FULL, plan, plan.first { it.label == "1080p VP9" })
        assertEquals(listOf("1080p VP9", "1080p H.264", "720p H.264", "480p H.264", "720p VP9"), vp9Ended.map { it.label })
        // nothing known of the page: the page's order
        assertEquals(PerfPictures.order(PicturePlace.PAGE, plan, null).map { it.label }, PerfPictures.order(PicturePlace.FULL, plan, null).map { it.label })
        // the stream the page ended on is not in this plan: the page's order too
        assertEquals(PerfPictures.order(PicturePlace.PAGE, plan, null).map { it.label }, PerfPictures.order(PicturePlace.FULL, plan, PictureWant("h264", 360)).map { it.label })
    }

    @Test fun a_plan_of_one_or_of_one_codec_keeps_its_streams() {
        val one = PerfPictures.plan(listOf(fmt(136, "avc1.4d401f", 720))) { true }
        assertEquals(listOf("720p H.264"), PerfPictures.order(PicturePlace.PAGE, one, null).map { it.label })
        assertEquals(listOf("720p H.264"), PerfPictures.order(PicturePlace.FULL, one, one.first()).map { it.label })
        val h264 = PerfPictures.plan(all) { it.codecFamily == "h264" }
        assertEquals(listOf("1080p H.264", "720p H.264", "480p H.264"), PerfPictures.order(PicturePlace.PAGE, h264, null).map { it.label })
        assertEquals(listOf("480p H.264", "1080p H.264", "720p H.264"), PerfPictures.order(PicturePlace.FULL, h264, h264.last()).map { it.label })
    }

    @Test fun the_tables_follow_the_plan_and_the_report_says_in_what_order_the_streams_were_shown() {
        val l = log()
        // the streams played in the order of PerfPictures.order, which is not the order of the tables
        l.streams.clear()
        for (s in listOf("1080p H.264", "720p VP9", "720p H.264")) l.streams[s] = "facts of $s"
        l.order += listOf("1080p H.264", "720p H.264", "720p VP9")
        l.shots.clear()
        for (s in listOf("1080p H.264", "720p VP9", "720p H.264")) for (f in 0..2) l.shots += shot(PicturePath.TEXTURE, PicturePlace.PAGE, s, f, 0.98, 0.97)
        l.visits += "TextureView, video page: 1080p H.264 > 720p VP9 > 720p H.264"
        l.visits += "TextureView, full screen: 720p H.264 > 1080p H.264 > 720p VP9"
        l.colours += StreamColour(PicturePath.TEXTURE, PicturePlace.PAGE, "720p VP9", "tags of the VP9")
        l.colours += StreamColour(PicturePath.TEXTURE, PicturePlace.PAGE, "720p H.264", "tags of the H.264")
        val lines = PerfPictures.text(l)!!.section
        val at = { s: String -> lines.indexOfFirst { it.startsWith(s) } }
        // the legend, the colour tags and the table list the streams in the plan's order
        assertTrue(lines.toString(), at("  1080p H.264: facts of") < at("  720p H.264: facts of") && at("  720p H.264: facts of") < at("  720p VP9: facts of"))
        assertTrue(lines.toString(), at("  720p H.264: tags of the H.264") in 0 until at("  720p VP9: tags of the VP9"))
        val table = lines.filter { it.contains("TextureView") && it.contains(" dB") && it.startsWith("  ") }.map { it.substring(2, 15).trim() }
        assertEquals(listOf("1080p H.264", "720p H.264", "720p VP9"), table)
        // the order they were shown in is printed, so a slip of colour can be read against what came before it
        assertTrue(lines.toString(), lines.contains("  TextureView, video page: 1080p H.264 > 720p VP9 > 720p H.264"))
        assertTrue(lines.toString(), lines.contains("  TextureView, full screen: 720p H.264 > 1080p H.264 > 720p VP9"))
        assertTrue(lines.toString(), lines.any { it.startsWith("Order the streams were shown in") })
        // none shown, none printed
        assertTrue(PerfPictures.text(log())!!.section.none { it.startsWith("Order the streams were shown in") })
    }

    @Test fun a_still_measured_against_another_streams_frame_is_left_out_and_counted() {
        val l = log()
        l.shots.clear(); l.pairs.clear()
        // frame 1 of the page: the reference stream could not be read there, the 720p stood in; the 1080p's own frame 1 was not read at all
        l.standIns[0] = "720p H.264"
        for (f in 0..2) {
            val other = f == 0
            if (f != 0) l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.PAGE, "1080p H.264", f, "600x338", 9.0, 1.0, 0.998, 48.0, true, 0.99)
            l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.PAGE, "720p H.264", f, "600x338", 9.0, if (other) 0.6 else 0.98, if (other) 0.9 else 0.992, 43.0, true, 0.99, otherRef = other)
        }
        val t = PerfPictures.text(l)!!
        val all = t.section.joinToString("\n")
        // the frames column counts what was used
        val row = all.lines().first { it.trimStart().startsWith("720p H.264") && it.contains("TextureView") }
        assertTrue(row, row.contains("2/3"))
        // the frame measured against another stream's frame does not move the middle: 98 %, not the 60 % of frame 1
        assertTrue(row, row.contains("98 % (98-98)"))
        // the Frames line says how many, and whose frame stood in
        val frames = all.lines().first { it.startsWith("Frames:") }
        assertTrue(frames, frames.contains("1 more were measured against the decoded frame of another stream than the reference's (frame 1: the 720p H.264's, because the 1080p H.264's of that moment could not be read)"))
        assertTrue(frames, frames.contains("the frames column shows how many stills of each row count"))
        // nothing stood in: nothing said
        val clean = PerfPictures.text(log())!!.section.joinToString("\n")
        assertFalse(clean, clean.lines().first { it.startsWith("Frames:") }.contains("another stream"))
    }

    @Test fun a_stream_whose_colour_differs_is_marked_where_streams_are_ranked_by_likeness() {
        val l = PictureLog()
        l.positionsMs = listOf(1000); l.reference = "1080p H.264"
        l.streams["1080p H.264"] = "a"; l.streams["720p H.264"] = "b"; l.streams["720p VP9"] = "c"
        l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.FULL, "1080p H.264", 0, "1024x576", 9.0, 1.0, 0.998, 50.0, true, 0.99, false, 1.0, Rgb(0.0, 0.0, 0.0))
        l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.FULL, "720p H.264", 0, "1024x576", 9.0, 0.97, 0.99, 45.0, true, 0.99, false, 0.93, Rgb(0.1, -0.1, 0.1))
        l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.FULL, "720p VP9", 0, "1024x576", 9.0, 1.01, 0.986, 41.0, true, 0.99, false, 1.08, Rgb(4.5, 4.2, -0.2))
        val t = PerfPictures.text(l)!!
        val nearest = t.section.first { it.startsWith("Nearest the 1080p H.264 reference at the full screen") }
        assertTrue(nearest, nearest.contains("720p VP9 (likeness 0.986, edge 101 %, fine 108 %, colour differs)"))
        assertTrue(nearest, nearest.contains("720p H.264 (likeness 0.990, edge 97 %, fine 93 %)"))
        assertTrue(nearest, nearest.contains("rated lower in likeness for that reason alone"))
        val stood = t.summary.first { it.startsWith("Pictures at the full screen against the 1080p H.264 reference") }
        assertTrue(stood, stood.contains("720p VP9 101 % / 108 % / 0.986 (colour differs: its likeness is lowered by that)"))
        assertTrue(stood, stood.contains("720p H.264 97 % / 93 % / 0.990, 720p VP9 101 % / 108 % / 0.986"))
        // streams that agree in colour are not marked
        l.shots.removeAll { it.stream == "720p VP9" }
        l.shots += PictureShot(PicturePath.TEXTURE, PicturePlace.FULL, "720p VP9", 0, "1024x576", 9.0, 1.01, 0.986, 41.0, true, 0.99, false, 1.08, Rgb(0.2, 0.1, 0.0))
        val calm = PerfPictures.text(l)!!
        assertTrue(calm.section.none { it.contains("colour differs") && it.startsWith("Nearest") })
        assertTrue(calm.summary.none { it.contains("lowered by that") })
    }
}
