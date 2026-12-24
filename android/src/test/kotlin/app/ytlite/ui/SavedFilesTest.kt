package app.ytlite.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** M36: videos lie in the chosen folder itself, by their titles, among files that are not this app's: none of those is ever touched. */
class SavedFilesTest {
    private lateinit var dir: File
    @Before fun start() { dir = Files.createTempDirectory("ytlite-saved").toFile() }
    @After fun stop() { dir.deleteRecursively() }

    @Test fun titles_become_names_every_storage_takes() {
        assertEquals("AC DC - Live 1991 What", SavedFiles.name("AC/DC - Live: 1991 \"What?\""))
        assertEquals("hidden", SavedFiles.name("...hidden")); assertEquals("And Justice for All", SavedFiles.name(". . . And Justice for All"))
        assertEquals("The end", SavedFiles.name("  The\tend.. "))
        assertEquals("Straße 日本 😀", SavedFiles.name("Straße 日本 😀"))
        assertEquals("", SavedFiles.name("???")); assertEquals("", SavedFiles.name(""))
        val long = SavedFiles.name("😀".repeat(300))
        assertTrue(long.toByteArray().size <= 180); assertTrue("no half letter", long.all { it.isSurrogate() } && long.length % 2 == 0)
    }

    @Test fun a_name_that_is_taken_is_left_to_whoever_has_it() {
        File(dir, "Song.mp4").writeText("not ours")
        val a = SavedFiles.claim(dir, "Song", "abcdefghijk", "mp4"); val b = SavedFiles.claim(dir, "Song", "bcdefghijkl", "mp4")
        assertEquals("Song (2).mp4", a.name); assertEquals("Song (3).mp4", b.name)
        assertEquals("not ours", File(dir, "Song.mp4").readText())
        assertEquals("no letter left of the title: the video's id", "abcdefghijk.mp4", SavedFiles.claim(dir, "???", "abcdefghijk", "mp4").name)
        File(dir, "Folder.mp4").mkdirs()
        assertEquals("Folder (2).mp4", SavedFiles.claim(dir, "Folder", "abcdefghijk", "mp4").name)
    }

    @Test fun a_file_goes_to_another_storage_whole_or_not_at_all() {
        val from = File(dir, "x").apply { writeText("video") }
        val folder = File(dir, "to").apply { mkdirs() }
        val to = SavedFiles.claim(folder, "Song", "abcdefghijk", "mp4")
        var need = 0L
        assertFalse(SavedFiles.move(from, to, room = { need = it; false }, rename = { _, _ -> false }))
        assertEquals(5L, need); assertEquals("video", from.readText()); assertEquals(listOf("Song.mp4"), folder.list()!!.toList())
        // M34 F11: a whole copy counts, also when the original can't be deleted
        assertTrue(SavedFiles.move(from, to, rename = { _, _ -> false }, delete = { false }))
        assertEquals("video", to.readText()); assertTrue(from.isFile)
        assertEquals("no copy is left lying about", listOf("Song.mp4"), folder.list()!!.toList())
        assertNull(SavedFiles.bring(File(dir, "gone"), folder))
    }

    @Test fun only_files_of_our_own_leave_the_old_folder() {
        val d = File(dir, "abcdefghijk").apply { mkdirs() }
        for (n in listOf("abcdefghijk.mp4", "abcdefghijk.mp4.bak", ".seekable", ".downloading", "captions.vtt", "video.mp4.137.10..part")) File(d, n).writeText("o")
        File(d, "holiday.mp4").writeText("not ours")
        SavedFiles.clearOld(d, "abcdefghijk")
        assertEquals(listOf("holiday.mp4"), d.list()!!.toList())
        File(d, "holiday.mp4").delete()
        SavedFiles.clearOld(d, "abcdefghijk")
        assertFalse(d.exists())
        SavedFiles.clearOld(d, "abcdefghijk")
    }

    // ---- the folder is changed
    private fun saved(id: String, title: String, video: String, audio: String = video) =
        SavedVideo(id, title, "", "", 1, SavedFile(137, "video/mp4", "avc1", file = video), SavedFile(140, "audio/mp4", "mp4a", file = audio), 1)

    private val from get() = File(dir, "from")
    private val to get() = File(dir, "to")
    private fun put(name: String, text: String) = File(from, name).apply { parentFile!!.mkdirs(); writeText(text) }

    @Test fun the_videos_go_into_the_new_folder_and_write_over_nothing() {
        put("Song.mp4", "one"); put("bcdefghijkl/bcdefghijkl.mp4", "two"); put("cdefghijklm/video.mp4", "v"); put("cdefghijklm/audio.m4a", "a"); put("mine.txt", "x")
        to.mkdirs(); File(to, "Song.mp4").writeText("not ours"); File(to, "bcdefghijkl").mkdirs()
        val l = Offline.moveSaved(listOf(saved("abcdefghijk", "Song", "Song.mp4"), saved("bcdefghijkl", "Song", "bcdefghijkl/bcdefghijkl.mp4"),
            saved("cdefghijklm", "Two parts", "cdefghijklm/video.mp4", "cdefghijklm/audio.m4a")), from, to)!!
        // each keeps the name it has where that is free, the old ones their folders (they come out of them right after, see OfflineFlowTest)
        assertEquals(listOf("Song (2).mp4", "bcdefghijkl/bcdefghijkl.mp4", "cdefghijklm/video.mp4"), l.map { it.second.video.file })
        assertEquals("cdefghijklm/audio.m4a", l[2].second.audio.file); assertEquals(listOf(3L, 3L, 1L), l.map { it.second.video.size })
        assertEquals("not ours", File(to, "Song.mp4").readText())
        for ((v, text) in l.map { it.second.video.file }.zip(listOf("one", "two", "v"))) assertEquals(text, File(to, v).readText())
        assertEquals("x", File(from, "mine.txt").readText()); assertFalse(File(from, "Song.mp4").exists())
    }

    @Test fun a_folder_that_vanishes_half_way_is_a_move_that_failed() {
        put("Song.mp4", "one"); put("Other.mp4", "two"); to.mkdirs()
        val all = listOf(saved("abcdefghijk", "Song", "Song.mp4"), saved("bcdefghijkl", "Other", "Other.mp4"))
        // the card is pulled out after the first
        assertNull(Offline.moveSaved(all, from, to, rename = { a, b -> (a.name != "Other.mp4") && a.renameTo(b).also { if (b.name == "Song.mp4" && b.parentFile == to) { File(to, "Song.mp4").renameTo(File(dir, "card")); to.deleteRecursively() } } }))
        assertEquals("two", File(from, "Other.mp4").readText())
    }

    @Test fun when_one_cannot_go_all_are_back_where_they_were() {
        put("Song.mp4", "one"); put("bcdefghijkl/bcdefghijkl.mp4", "two"); put("Third.mp4", "three")
        to.mkdirs(); File(to, "Song.mp4").writeText("not ours")
        val all = listOf(saved("abcdefghijk", "Song", "Song.mp4"), saved("bcdefghijkl", "Song", "bcdefghijkl/bcdefghijkl.mp4"), saved("cdefghijklm", "Third", "Third.mp4"))
        // another storage, full before the third (and the originals could not be deleted)
        for (delete in listOf<(File) -> Boolean>(File::delete, { false }))
            assertNull(Offline.moveSaved(all, from, to, room = { it < 5 }, rename = { a, b -> a.parentFile == b.parentFile && a.renameTo(b) }, delete = delete))
        assertEquals("one", File(from, "Song.mp4").readText()); assertEquals("two", File(from, "bcdefghijkl/bcdefghijkl.mp4").readText()); assertEquals("three", File(from, "Third.mp4").readText())
        assertEquals(listOf("Song.mp4"), to.list()!!.toList()); assertEquals("not ours", File(to, "Song.mp4").readText())
    }
}
