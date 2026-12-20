package app.ytlite.ui

import app.ytlite.data.JsonFile
import app.ytlite.data.Settings
import app.ytlite.data.Store
import app.ytlite.engine.Format
import app.ytlite.engine.Storyboard
import app.ytlite.engine.Video
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import okio.FileSystem
import okio.Path
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.random.Random

/** M32 (1.18.0): the fixes of the merged review that can be shown without a device (F54). */
class M32FixesTest {
    private val fs = FileSystem.SYSTEM
    private lateinit var dir: Path
    private val noBackgroundSave = CoroutineScope(Job().also { it.cancel() })

    @Before fun makeDir() {
        dir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "ytlite-m32-${System.nanoTime()}"
        fs.createDirectories(dir)
    }

    // the store writes a changed file 400 ms later: let that happen before the folder goes
    @After fun removeDir() { Thread.sleep(900); fs.deleteRecursively(dir) }

    // ---- F1: a bad file restored from its .bak must not move over that good .bak at the next save
    @Test fun a_bad_file_restored_from_the_backup_keeps_the_backup_good() {
        fs.write(dir / "settings.json") { writeUtf8("{ not json") }
        fs.write(dir / "settings.json.bak") { writeUtf8("""{"longBuffer":true}""") }
        val f = JsonFile(dir / "settings.json", Settings.serializer(), Settings(), noBackgroundSave)
        assertTrue("the value came from the .bak", f.value.longBuffer)
        f.update { it.copy(glPicture = false) }
        assertTrue(f.flushNow())
        val bak = fs.read(dir / "settings.json.bak") { readUtf8() }
        assertEquals("the good backup stays", """{"longBuffer":true}""", bak)
        assertTrue(fs.read(dir / "settings.json") { readUtf8() }.contains("\"glPicture\":false"))
        // the bad file was kept for the user, not lost
        assertTrue(fs.list(dir).any { it.name.startsWith("settings.json.broken-") })
        // from now on the file is good again: the next save keeps it as the .bak, as usual
        f.update { it.copy(glPicture = true) }
        assertTrue(f.flushNow())
        assertTrue(fs.read(dir / "settings.json.bak") { readUtf8() }.contains("\"glPicture\":false"))
    }

    // ---- F2: a person whose files cannot be read is not switched to, and nothing changes
    @Test fun a_switch_to_a_person_with_a_broken_file_changes_nothing() {
        val store = Store(dir)
        store.subscribe("UCmine", "Mine", "", true)
        val other = store.addPerson("Other")
        val theirs = dir / "people" / other
        fs.createDirectories(theirs)
        fs.write(theirs / "settings.json") { writeUtf8("{}") }
        fs.write(theirs / "library.json") { writeUtf8("{ broken") }
        assertFalse(store.switchPerson(other))
        assertEquals("still the same person", "", store.people.value.current)
        assertEquals("their library is still the one in use", setOf("UCmine"), store.lib.value.subs.keys)
    }

    @Test fun a_switch_and_back_keeps_each_persons_library() {
        val store = Store(dir)
        store.subscribe("UCmine", "Mine", "", true)
        val other = store.addPerson("Other")
        assertTrue(store.switchPerson(other))
        assertEquals(other, store.people.value.current)
        assertTrue("a new person starts empty", store.lib.value.subs.isEmpty())
        store.subscribe("UCtheirs", "Theirs", "", true)
        assertTrue(store.switchPerson(""))
        assertEquals(setOf("UCmine"), store.lib.value.subs.keys)
        assertTrue(store.switchPerson(other))
        assertEquals(setOf("UCtheirs"), store.lib.value.subs.keys)
    }

    // ---- F23: a storyboard spec whose columns x rows overflow is refused (frame() divided by 0)
    @Test fun a_storyboard_that_overflows_is_refused_and_a_normal_one_works() {
        assertNull(Storyboard.parse("https://i.ytimg.com/sb/x/\$L/\$N.jpg|160#90#100#65536#65536#5000#M\$M#sig"))
        val ok = assertNotNullAndGet(Storyboard.parse("https://i.ytimg.com/sb/x/\$L/\$N.jpg|160#90#100#10#10#5000#M\$M#sig"))
        val fr = ok.frame(12_000, 500_000)
        assertEquals(2, fr.col)
        assertEquals(0, fr.row)
    }

    private fun <T> assertNotNullAndGet(v: T?): T { assertNotNull(v); return v!! }

    // ---- F6: a kill between the two renames of the index repair leaves only x.mp4.bak: it is put back
    @Test fun an_interrupted_index_repair_is_put_back() {
        val d = File(dir.toString())
        val f = File(d, "x.mp4")
        File(d, "x.mp4.bak").writeText("video")
        assertTrue(app.ytlite.ui.MuxIndex.restore(f))
        assertEquals("video", f.readText())
        // a file that is there is never touched
        File(d, "x.mp4.bak").writeText("old")
        assertTrue(app.ytlite.ui.MuxIndex.restore(f))
        assertEquals("video", f.readText())
        // nothing at all: false
        assertFalse(app.ytlite.ui.MuxIndex.restore(File(d, "y.mp4")))
    }

    // ---- F5: the audio is in the video's own container, or none (Mux cannot join MP4 and WebM)
    @Test fun audio_is_picked_in_the_videos_container_or_not_at_all() {
        val mp4v = Format(137, "u", "video/mp4", "avc1.640028", 1920, 1080, indexRange = 1L..2L)
        val webmv = Format(248, "u", "video/webm", "vp9", 1920, 1080, indexRange = 1L..2L)
        val opus = Format(251, "u", "audio/webm", "opus", bitrate = 160_000, indexRange = 1L..2L)
        val aac = Format(140, "u", "audio/mp4", "mp4a.40.2", bitrate = 128_000, indexRange = 1L..2L)
        assertEquals(140, Offline.pickAudio(listOf(opus, aac), mp4v)?.itag)
        assertEquals(251, Offline.pickAudio(listOf(opus, aac), webmv)?.itag)
        assertNull("only WebM audio for an MP4 video: none, the download stops before any byte", Offline.pickAudio(listOf(opus), mp4v))
    }

    // ---- F3: a folder already there under a video's name stops the move
    @Test fun a_move_never_writes_over_a_folder_of_the_same_name() {
        val to = File(dir.toString(), "to").apply { mkdirs() }
        File(to, "abcdefghijk").mkdirs()
        assertEquals(listOf("abcdefghijk"), Offline.takenIn(listOf("abcdefghijk", "bcdefghijkl"), to))
        assertTrue(Offline.takenIn(listOf("bcdefghijkl"), to).isEmpty())
    }

    // ---- F13: shuffling keeps a song that is in the list twice
    @Test fun shuffle_keeps_a_repeated_song() {
        val l = listOf("a", "b", "a", "c")
        repeat(20) { seed ->
            val s = shuffledFrom(l, 2, Random(seed))
            assertEquals("a", s.first())
            assertEquals(l.sorted(), s.sorted())
        }
    }

    // ---- F10: a Home card's queue is the feed after it, not the whole feed from the top
    @Test fun the_home_queue_starts_after_the_tapped_card() {
        val feed = (1..8).map { Video("vid0000000$it", "V$it") }
        assertEquals(listOf("vid00000006", "vid00000007", "vid00000008"), feedAfter(feed, "vid00000005").map { it.id })
        assertTrue(feedAfter(feed, "vid00000008").isEmpty())
        // a card that is not in the list (moved away): the rest of the list, without it
        assertEquals(8, feedAfter(feed, "nothere0000").size)
    }
}
