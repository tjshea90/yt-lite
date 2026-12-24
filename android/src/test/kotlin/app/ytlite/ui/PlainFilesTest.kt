package app.ytlite.ui

import app.ytlite.ui.MadeFiles.Sample
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * M36: downloads froze in another player. The app put YouTube's fragments of the picture and of the sound one after the other in one file, and
 * Android's own reader, which most players stand on, takes a fragment of the other track for the end of its own. Now they are ordinary files.
 */
class PlainFilesTest {
    private lateinit var dir: File
    @Before fun start() { dir = Files.createTempDirectory("ytlite-plain").toFile(); DownloadLog.clear() }
    @After fun stop() { dir.deleteRecursively() }

    private val v = MadeFiles.pictures(32)
    private val a = MadeFiles.sound(32)
    private fun file(n: String) = File(dir, n)
    private fun same(what: String, want: List<Sample>, got: List<Sample>) {
        assertEquals("$what: how many", want.size, got.size)
        for (i in want.indices) assertEquals("$what $i", want[i], got[i])
    }

    @Test fun what_1_20_1_made_stops_androids_reader_and_the_new_file_has_everything() {
        val old = MadeFiles.joinedBefore(file("old.mp4"), v, a)
        assertEquals("the picture ends after its first fragment", 150, MadeFiles.androidReads(old, 1).size)
        assertEquals("and the sound after its own", 430, MadeFiles.androidReads(old, 2).size)
        val out = file("abcdefghijk.mp4")
        var joined = 0
        Mux.join(MadeFiles.fragments(file("v"), v, true), MadeFiles.fragments(file("a"), a, false), out, webm = false) { joined++; assertTrue(out.isFile) }
        assertEquals(1, joined)
        val (p, s) = MadeFiles.plain(out)
        assertTrue(p.video); assertFalse(s.video)
        same("picture", v.flatten(), p.samples); same("sound", a.flatten(), s.samples)
        assertEquals(v.flatten().sumOf { it.dur }, p.length); assertEquals(a.flatten().sumOf { it.dur }, s.length)
        assertEquals("nothing else is left", setOf("old.mp4", "v", "a", out.name), dir.list()!!.toSet())
        assertEquals("", DownloadLog.report())
        // picture and sound of the same moment lie close together, all through the file: a player on slow storage never jumps far
        val whole = out.length()
        for (sec in 0 until 31) {
            val x = p.at[sec * 30]; val y = s.at[sec * 44100 / 1024]
            assertTrue("second $sec: ${x - y} of $whole apart", kotlin.math.abs(x - y) < whole / 20)
        }
    }

    @Test fun an_earlier_download_is_mended_to_the_same_file() {
        val made = file("new.mp4"); val mended = file("mended.mp4")
        assertTrue(Mux.plain(listOf(MadeFiles.fragments(file("v"), v, true), MadeFiles.fragments(file("a"), a, false)), made, webm = false))
        assertTrue(Mux.plain(listOf(MadeFiles.joinedBefore(file("old.mp4"), v, a)), mended, webm = false))
        assertTrue(made.readBytes().contentEquals(mended.readBytes()))
        assertFalse("an ordinary file is left as it is", Mux.plain(listOf(made), file("again.mp4"), webm = false))
    }

    @Test fun a_very_long_video_stays_in_fragments_that_each_have_both() {
        val out = file("long.mp4")
        assertTrue(PlainMp4.write(listOf(MadeFiles.fragments(file("v"), v, true), MadeFiles.fragments(file("a"), a, false)), out, maxSamples = 1000))
        same("picture", v.flatten(), MadeFiles.androidReads(out, 1))
        same("sound", a.flatten(), MadeFiles.androidReads(out, 2))
        // its index: as many pieces as fragments, their sizes go to the end of the file, their times to the end of the video
        val top = MadeFiles.boxes(out.readBytes())
        assertEquals(listOf("ftyp", "moov", "sidx", "moof", "mdat"), top.take(5).map { it.type })
        val x = top[2]
        val n = x.u(28) and 0xffff
        assertEquals(v.size, n)
        assertEquals(out.length(), x.to + (0 until n).sumOf { x.u(32 + 12 * it).toLong() })
        assertEquals(v.flatten().sumOf { it.dur }, (0 until n).sumOf { x.u(36 + 12 * it) })
        // and a joined one becomes the same
        val again = file("again.mp4")
        assertTrue(PlainMp4.write(listOf(MadeFiles.joinedBefore(file("old.mp4"), v, a)), again, maxSamples = 1000))
        assertTrue(out.readBytes().contentEquals(again.readBytes()))
    }

    @Test fun a_hole_in_the_sound_of_a_very_long_video_stays_a_hole() {
        // (a second is missing after the first 10: what comes after it is not to be heard early)
        val whole = MadeFiles.fragments(file("v"), v, true)
        val late = MadeFiles.fragments(file("a"), a, false, hole = 44100L)
        assertTrue(PlainMp4.write(listOf(whole, late), file("o.mp4"), maxSamples = 1000))
        val l = MadeFiles.androidReads(file("o.mp4"), 2)
        // the same for the picture: a reader that adds the lengths up stays in time with the sound
        assertTrue(PlainMp4.write(listOf(MadeFiles.fragments(file("v"), v, true, hole = 15360L), MadeFiles.fragments(file("a"), a, false)), file("p.mp4"), maxSamples = 1000))
        assertEquals(512 + 15360, MadeFiles.androidReads(file("p.mp4"), 1)[149].dur)
        assertEquals(1024 + 44100, l[429].dur); assertTrue(l.withIndex().all { (i, s) -> i == 429 || s.dur == 1024 }); assertEquals(a.flatten().size, l.size)
    }

    @Test fun the_shift_of_the_first_picture_is_kept_with_a_real_length() {
        val out = file("o.mp4")
        assertTrue(Mux.plain(listOf(MadeFiles.fragments(file("v"), v, true, edit = true), MadeFiles.fragments(file("a"), a, false)), out, webm = false))
        val (p, s) = MadeFiles.plain(out)
        // YouTube's edit says "from tick 512, 0 = to the end", and 0 is only allowed in a file in fragments
        assertEquals(512, p.edits[1]); assertTrue("${p.edits}", p.edits[0] in 32_000..32_100)
        assertTrue(s.edits.isEmpty())
        // in fragments it stays as YouTube wrote it: with a length the app's player left the shift out (every picture a frame late)
        assertTrue(PlainMp4.write(listOf(file("v"), file("a")), file("long.mp4"), maxSamples = 1000))
        val e = MadeFiles.boxes(file("long.mp4").readBytes()).first { it.type == "moov" }.kids().first { it.type == "trak" }["edts"]["elst"]
        assertEquals(listOf(1, 0, 512), listOf(e.u(4), e.u(8), e.u(12)))
    }

    @Test fun a_song_becomes_an_ordinary_file_too() {
        val out = file("song.m4a")
        assertTrue(Mux.plain(listOf(MadeFiles.fragments(file("a"), a, false)), out, webm = false))
        val s = MadeFiles.plain(out).single()
        assertFalse(s.video); same("sound", a.flatten(), s.samples)
        assertEquals("M4A ", String(out.readBytes(), 8, 4))
        assertFalse("too long for tables: left as it came", PlainMp4.write(listOf(file("a")), file("x"), maxSamples = 10))
    }

    @Test fun what_it_cannot_read_for_sure_is_joined_as_before_and_said_so() {
        // (times that do not begin at 0: no such file of YouTube's was seen, the join before copes with it)
        val out = file("o.mp4")
        Mux.join(MadeFiles.fragments(file("v"), v, true, start = 5000), MadeFiles.fragments(file("a"), a, false), out, webm = false)
        assertTrue(MadeFiles.boxes(out.readBytes()).count { it.type == "moof" } == v.size + a.size)
        assertTrue(DownloadLog.report(), "not made plain: starts late" in DownloadLog.report())
        file("half").writeBytes(file("v").readBytes().copyOf(5000))
        assertTrue(Mux.tryPlain(listOf(file("half"), file("a")), file("p"), webm = false) != true)
    }

    @Test fun a_webm_has_picture_and_sound_in_turn() {
        val pv = MadeFiles.webm(file("v.webm"), true, 32, 5); val pa = MadeFiles.webm(file("a.webm"), false, 32, 10)
        val out = file("abcdefghijk.webm")
        Mux.join(pv, pa, out, webm = true)
        assertEquals("", DownloadLog.report())
        val (l, turns) = MadeFiles.blocks(out.readBytes())
        val want = MadeFiles.blocks(pv.readBytes()).first[1]!! to MadeFiles.blocks(pa.readBytes()).first[1]!!
        assertEquals(want.first, l[1]); assertEquals(want.second, l[2])
        assertTrue("$turns", turns > 700)
        // the index points at the clusters
        val b = out.readBytes(); val seg = MadeFiles.els(b).last(); val kids = MadeFiles.els(b, seg.second, seg.third)
        assertEquals(b.size, seg.third)
        val cues = kids.first { it.first == 0x1C53BB6BL }
        val starts = kids.filter { it.first == 0x1F43B675L }.map { it.second - 12 - seg.second }
        val said = MadeFiles.els(b, cues.second, cues.third).map { (_, x, y) -> MadeFiles.els(b, x, y).last().let { (_, x2, y2) -> MadeFiles.els(b, x2, y2).last() }.let { (_, s, e) -> (s until e).fold(0) { v, i -> (v shl 8) or (b[i].toInt() and 255) } } }
        assertEquals(7, said.size); assertEquals(starts, said)
        // and the list in front says where the index is, which Android's own reader wants before it uses one
        val head = kids.first(); assertEquals(0x114D9B74L, head.first)
        val places = MadeFiles.els(b, head.second, head.third).associate { (_, x, y) -> MadeFiles.els(b, x, y).map { (_, p, q) -> (p until q).fold(0L) { v, i -> (v shl 8) or (b[i].toLong() and 255) } }.let { it[0] to it[1].toInt() } }
        for (id in listOf(0x1549A966L, 0x1654AE6BL, 0x1C53BB6BL)) assertEquals(kids.first { it.first == id }.second - 12 - seg.second, places[id])
        // one made before M36 (each track in clusters of its own) becomes the same file
        val mended = file("m.webm")
        val old = MadeFiles.joinedBefore(file("old.webm"), listOf(pv, pa))
        assertEquals("one track for five or ten seconds, then the other", 8, MadeFiles.blocks(old.readBytes()).second)
        assertTrue(Mux.plain(listOf(old), mended, webm = true))
        assertTrue(out.readBytes().contentEquals(mended.readBytes()))
    }
}
