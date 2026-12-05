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
        assertTrue(all.contains("colour is not compared"))
        assertTrue(all.contains("something a still does not hold"))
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
        assertTrue(report, report.contains("Picture comparison (1.14.0)"))
        val stood = report.substringAfter("What stood out:\n").substringBefore("\n\n")
        assertTrue(stood, stood.contains("Pictures:"))
        // a run of the picture comparison alone measured no scrolling and no video: it must not say that nothing stood out there
        assertFalse(report, report.contains("Nothing stood out"))
        // without a picture test the report is what it was
        assertFalse(PerfReport.build("head", emptyList(), emptyList(), 0, "").contains("Picture comparison"))
        assertTrue(PerfReport.build("head", emptyList(), emptyList(), 0, "").contains("No scrolling or video part ran"))
        assertNotNull(t)
    }
}
