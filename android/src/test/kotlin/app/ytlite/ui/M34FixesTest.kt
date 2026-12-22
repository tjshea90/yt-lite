package app.ytlite.ui

import androidx.compose.runtime.snapshots.Snapshot
import app.ytlite.data.Settings
import app.ytlite.data.Store
import app.ytlite.data.Taste
import app.ytlite.data.storeJson
import app.ytlite.engine.Format
import app.ytlite.engine.Page
import app.ytlite.engine.Remote
import app.ytlite.engine.Clients
import app.ytlite.engine.Video
import app.ytlite.engine.YtError
import app.ytlite.engine.parse
import app.ytlite.engine.playlistContinuationOf
import app.ytlite.rec.Cand
import app.ytlite.rec.Feed
import app.ytlite.rec.Recommender
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

/** M34 (1.20.0): the fixes of the merged review of 1.19.0 that can be shown without a device. */
class M34FixesTest {
    private lateinit var dir: File
    @Before fun makeDir() { dir = Files.createTempDirectory("ytlite-m34").toFile() }
    // the store writes a changed file 400 ms later: let that happen before the folder goes
    @After fun removeDir() { Thread.sleep(600); dir.deleteRecursively() }

    // ---- F1: the playlist goes on with the token beside its videos, never with the page's own (a shelf of other playlists)
    private fun token(t: String) = """{"continuationItemViewModel":{"continuationCommand":{"innertubeCommand":{"continuationCommand":{"token":"$t"}}}}}"""
    private fun section(vararg inside: String) = """{"itemSectionRenderer":{"contents":[${inside.joinToString(",")}]}}"""
    private val lockup = """{"lockupViewModel":{"contentId":"abcdefghijk"}}"""
    private fun page(vararg parts: String) = parse("""{"sectionListRenderer":{"contents":[${parts.joinToString(",")}]}}""")

    @Test fun a_long_playlist_goes_on_with_its_own_token() {
        assertEquals("videos", playlistContinuationOf(page(section(lockup, token("videos")), token("other"))))
        assertEquals("videos", playlistContinuationOf(page(section("""{"playlistVideoListRenderer":{"contents":[{"playlistVideoRenderer":{"videoId":"abcdefghijk"}},${token("videos")}]}}"""), token("other"))))
    }

    @Test fun a_short_playlist_ends_with_its_videos() {
        assertNull("the page's token brings other playlists", playlistContinuationOf(page(section(lockup), token("other"))))
        assertNull(playlistContinuationOf(null))
        assertEquals("a page of another shape: as before", "other", playlistContinuationOf(page(token("other"))))
    }

    // ---- F2, F3: reading a whole list while another page is on its way, and starting before the first page is there
    private fun ids(r: IntRange) = r.map { Video("vid%08d".format(it), "V$it") }

    /** runs [block] while the snapshot changes are announced, as the app's frame clock does */
    private fun withSnapshots(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking {
        val pump = launch { while (true) { Snapshot.sendApplyNotifications(); delay(2) } }
        try { withTimeout(5_000) { block() } } finally { pump.cancel() }
    }

    @Test fun the_whole_list_is_read_although_a_page_is_already_on_its_way() = withSnapshots {
        val gate = CompletableDeferred<Unit>()
        val pager = Pager({ Page(ids(1..3), "p2") }, { t -> if (t == "p2") { gate.await(); Page(ids(4..6), "p3") } else Page(ids(7..8), null) })
        pager.load()
        val scroll = launch { pager.loadMore() }
        delay(20)
        assertTrue(pager.loading)
        val all = launch { pager.loadAll(300) }
        delay(20)
        assertEquals("nothing is given up while it waits", 3, pager.items.size)
        gate.complete(Unit); scroll.join(); all.join()
        assertEquals(8, pager.items.size)
    }

    @Test fun a_failing_page_ends_the_whole_list_with_what_there_is() = withSnapshots {
        val pager = Pager<Video>({ Page(ids(1..3), "p2") }, { error("offline") })
        pager.loadAll(300)
        assertEquals(3, pager.items.size)
        assertEquals("p2", pager.next)
    }

    @Test fun pages_load_by_themselves_also_when_asked_before_the_first_one_came() = withSnapshots {
        val gate = CompletableDeferred<Unit>()
        var asked = 0
        val pager = Pager({ gate.await(); Page(ids(1..3), "2") }, { t -> asked++; val n = t.toInt(); Page(ids(n * 3 - 2..n * 3), "${n + 1}") })
        val first = launch { pager.load() }
        delay(20)
        val auto = launch { pager.keepLoading(10) }
        delay(20)
        assertEquals(0, asked)
        gate.complete(Unit); first.join(); auto.join()
        assertEquals("up to the limit, then it stops", 12, pager.items.size)
        assertEquals(3, asked)
    }

    // ---- F4: which failed songs are passed over by themselves
    @Test fun only_a_song_that_is_unavailable_is_passed_over_and_a_run_of_them_ends() {
        assertTrue(skipsSong(YtError.Kind.UNAVAILABLE, 0, 3, 0))
        assertTrue(skipsSong(YtError.Kind.AGE, 1, 3, 4))
        assertFalse("the last song", skipsSong(YtError.Kind.UNAVAILABLE, 2, 3, 0))
        assertFalse("five in a row", skipsSong(YtError.Kind.UNAVAILABLE, 0, 30, 5))
        for (k in listOf(YtError.Kind.LOGIN, YtError.Kind.NETWORK, YtError.Kind.OTHER, null)) assertFalse("$k", skipsSong(k, 0, 3, 0))
    }

    // ---- F7: a part that is whole is not asked for again, and stays a part
    private fun fmt(url: String, size: Long) = Format(137, url, "video/mp4", "avc1.640028", 1920, 1080, contentLength = size, indexRange = 1L..2L)

    @Test fun a_whole_part_makes_no_request_and_half_a_part_is_carried_on() = runBlocking {
        val server = MockWebServer().apply { start() }
        try {
            val f = fmt(server.url("/v").toString(), 10)
            val out = File(dir, "video.mp4")
            val part = Offline.partFile(f, out)
            part.writeText("0123456789")
            assertEquals(10L, Offline.have(f, part))
            assertEquals(10L, Offline.fetch("abcdefghijk", f, out, keepPart = true) {})
            assertEquals(0, server.requestCount)
            assertTrue(part.isFile); assertFalse(out.exists())
            part.writeText("0123")
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 4-9/10").setBody("456789"))
            assertEquals(10L, Offline.fetch("abcdefghijk", f, out, keepPart = true) {})
            assertEquals("bytes=4-9", server.takeRequest().getHeader("Range"))
            assertEquals("0123456789", part.readText())
            // without keepPart (a song): the finished file, as before
            Offline.fetch("abcdefghijk", f, out) {}
            assertEquals("0123456789", out.readText()); assertFalse(part.exists())
            // a part of another size is nothing to carry on from
            part.writeText("0123456789ABC")
            assertEquals(0L, Offline.have(f, part))
        } finally { server.shutdown() }
    }

    // ---- F20: the two inputs may go as soon as the joined file is whole, before the index is written
    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val o = ByteArrayOutputStream(); val n = 8 + parts.sumOf { it.size }
        for (k in 3 downTo 0) o.write(n shr (8 * k)); o.write(type.toByteArray()); parts.forEach(o::write)
        return o.toByteArray()
    }
    private fun mp4(data: String): ByteArray = box("ftyp", ByteArray(8)) +
        box("moov", box("mvhd", ByteArray(100)), box("trak", box("tkhd", ByteArray(84)), box("mdia", box("mdhd", ByteArray(24).also { it[15] = 1 }))), box("mvex", box("trex", ByteArray(24)))) +
        box("moof", box("mfhd", ByteArray(8)), box("traf", box("tfhd", ByteArray(8)), box("tfdt", ByteArray(8)))) + box("mdat", data.toByteArray())

    @Test fun the_parts_are_gone_before_the_index_copy_is_made() {
        val v = File(dir, "v.137.part").apply { writeBytes(mp4("PICTURE")) }
        val a = File(dir, "a.140.part").apply { writeBytes(mp4("SOUND")) }
        val out = File(dir, "abcdefghijk.mp4")
        var called = 0
        Mux.join(v, a, out, webm = false) {
            called++
            assertTrue("the joined file is whole", out.isFile && !File(out.path + ".part").exists() && !File(out.path + ".idx").exists())
            v.delete(); a.delete()
        }
        assertEquals(1, called)
        val text = out.readText(Charsets.ISO_8859_1)
        assertTrue("PICTURE" in text && "SOUND" in text)
        assertEquals(listOf(out.name), dir.list()!!.filter { it != ".seekable" })
    }

    @Test fun parts_that_cannot_be_joined_do_not_count_as_joined() {
        val v = File(dir, "v.part").apply { writeText("not a video") }
        assertThrows(Exception::class.java) { Mux.join(v, v, File(dir, "o.mp4"), webm = false) { error("called") } }
        assertFalse(File(dir, "o.mp4").exists())
    }

    // ---- F8: what was removed by hand is remembered, the newest 300
    @Test fun a_removed_download_is_remembered_and_the_list_is_bounded() {
        var s = Settings()
        for (i in 1..305) s = s.withRemovedDownload("v$i")
        s = s.withRemovedDownload("v10")
        assertEquals(300, s.removedDownloads.size)
        assertEquals("v10", s.removedDownloads.last())
        assertEquals(1, s.removedDownloads.count { it == "v10" })
        assertFalse("v5" in s.removedDownloads)
        assertEquals(s.removedDownloads, storeJson.decodeFromString(Settings.serializer(), storeJson.encodeToString(Settings.serializer(), s)).removedDownloads)
        assertTrue("an older file", storeJson.decodeFromString(Settings.serializer(), """{"longBuffer":true}""").removedDownloads.isEmpty())
    }

    // ---- F11: a whole copy counts although the original can't be deleted
    @Test fun a_whole_copy_is_kept_when_the_original_cannot_be_deleted() {
        val a = File(dir, "a").apply { mkdirs() }; File(a, "x.mp4").writeText("video")
        val b = File(dir, "b")
        assertTrue(Offline.moveFolder(a, b, rename = { _, _ -> false }, delete = { false }))
        assertEquals("video", File(b, "x.mp4").readText())
        // the way back: what is left of it is written over
        File(a, "x.mp4").writeText("half")
        assertTrue(Offline.moveFolder(b, a, overwrite = true, rename = { _, _ -> false }))
        assertEquals("video", File(a, "x.mp4").readText()); assertFalse(b.exists())
    }

    @Test fun without_room_or_with_a_failed_copy_the_original_stays() {
        val a = File(dir, "a").apply { mkdirs() }; File(a, "x.mp4").writeText("video")
        var need = 0L
        assertFalse(Offline.moveFolder(a, File(dir, "b"), room = { need = it; false }, rename = { _, _ -> false }))
        assertEquals(5L, need)
        // a file is in the way: the copy fails
        val c = File(dir, "c").apply { mkdirs() }; File(c, "x.mp4").writeText("other")
        assertFalse(Offline.moveFolder(a, c, rename = { _, _ -> false }))
        assertEquals("video", File(a, "x.mp4").readText())
    }

    // ---- F12: folders a killed download left
    @Test fun only_folders_of_downloads_that_never_ended_are_swept() {
        val now = System.currentTimeMillis(); val old = now - 2 * 86_400_000L; val before = old - 3_600_000L
        fun folder(name: String, at: Long, vararg files: String) = File(dir, name).apply {
            mkdirs(); files.forEach { File(this, it).apply { writeText("x"); setLastModified(at) } }; setLastModified(at)
        }
        assertTrue("killed while joining", Offline.abandoned(folder("a", before, Offline.UNFINISHED, "captions.vtt", "x.mp4"), old))
        assertTrue("captions and parts (an older version)", Offline.abandoned(folder("b", before, "captions.vtt", "video.mp4.137.9..part"), old))
        assertTrue("empty and old", Offline.abandoned(folder("c", before), old))
        assertFalse("under way or just killed", Offline.abandoned(folder("d", now, Offline.UNFINISHED, "x.mp4.part"), old))
        assertFalse("no mark and a whole video", Offline.abandoned(folder("e", before, "x.mp4"), old))
        assertFalse("empty, just made", Offline.abandoned(folder("f", now), old))
    }

    // ---- F14: what Discover ranks without your taste still leaves out what you hid
    @Test fun discover_leaves_out_hidden_channels_and_videos() {
        val store = Store(dir.toOkioPath())
        store.taste.update { it.copy(hiddenChannels = listOf("UChidden"), hiddenVideos = listOf("hid00000000")) }
        val cands = listOf(Video("aaaaaaaaaaa", "A", channelId = "UChidden", views = 5_000_000), Video("hid00000000", "B", channelId = "UCx", views = 5_000_000),
            Video("ccccccccccc", "C", channelId = "UCy", views = 5_000_000)).map { Cand(it, "pop") }
        val out = Recommender(store, Feed(store)).rank(cands, 40, emptySet(), Taste(), emptyMap(), shorts = false, personal = false)
        assertEquals(listOf("ccccccccccc"), out.map { it.id })
    }

    // ---- F15: with the checks off only a client list this version saved is used
    @Test fun an_older_versions_client_list_is_left_alone_when_the_checks_are_off() {
        val builtIn = Clients.PLAYERS
        try {
            val f = dir.toOkioPath() / "clients.json"
            File(dir, "clients.json").writeText("""{"players": [{"name": "SAVED", "version": "1", "id": 1, "userAgent": "ua"}]}""")
            Remote.clientsFile = f; Remote.appVersion = "1.20.0"
            Remote.restoreClients(sameVersion = true)
            assertEquals("no version beside it", builtIn, Clients.PLAYERS)
            File(dir, "clients.ver").writeText("1.19.0")
            Remote.restoreClients(sameVersion = true)
            assertEquals(builtIn, Clients.PLAYERS)
            File(dir, "clients.ver").writeText("1.20.0")
            Remote.restoreClients(sameVersion = true)
            assertEquals(listOf("SAVED"), Clients.PLAYERS.map { it.name })
            Clients.PLAYERS = builtIn
            File(dir, "clients.ver").delete()
            Remote.restoreClients()
            assertEquals("checks on: as before", listOf("SAVED"), Clients.PLAYERS.map { it.name })
        } finally { Clients.PLAYERS = builtIn; Remote.clientsFile = null }
    }
}
