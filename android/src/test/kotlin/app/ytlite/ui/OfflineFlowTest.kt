package app.ytlite.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.ytlite.data.Store
import app.ytlite.engine.Caption
import app.ytlite.engine.Comment
import app.ytlite.engine.Page
import app.ytlite.engine.Format
import app.ytlite.engine.InnerTube
import app.ytlite.engine.Stream
import app.ytlite.engine.Video
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.Path
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * M36: a download from beginning to end, from a server on this computer: where the file lies, what it is called, and what is left of what the
 * earlier versions made. "Downloads to strange subfolders with weird names instead of just the folder I selected".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineFlowTest {
    private lateinit var root: File
    private lateinit var picked: File
    private lateinit var main: ExecutorCoroutineDispatcher
    private lateinit var server: MockWebServer
    private lateinit var app: AppState
    private lateinit var offline: Offline
    private val platform by lazy { Tablet() }

    private inner class Tablet : Platform {
        override val name = "test"
        override val dataDir: Path get() = File(root, "data").toOkioPath()
        override val cacheDir: Path get() = File(root, "cache").toOkioPath()
        override val workDir: Path? get() = File(root, "work").toOkioPath()
        override val player: VideoPlayer = Player()
        val awake = Collections.synchronizedList(ArrayList<Boolean>())
        val told = Collections.synchronizedList(ArrayList<String>())
        override fun keepAwake(on: Boolean) { awake += on }
        override fun filesChanged(paths: List<String>) { told += paths }
        override fun share(title: String, url: String) = true
        override fun openExternal(url: String) {}
        override fun saveFile(name: String, mime: String, bytes: ByteArray, done: (Boolean) -> Unit) {}
        override fun openTextFile(done: (String?) -> Unit) {}
        override fun setFullscreen(on: Boolean) {}
    }

    private class Player : VideoPlayer {
        override val state = MutableStateFlow(PlayerState())
        override fun load(s: Stream, o: PlayOptions) {}
        override fun play() {}
        override fun pause() {}
        override fun seekTo(ms: Long) {}
        override fun setSpeed(x: Float) {}
        override fun setHeight(h: Int) {}
        override fun setCaptions(c: Caption?, translateTo: String?) {}
        override fun setLoop(on: Boolean) {}
        override fun stop() {}
        @Composable override fun View(modifier: Modifier) {}
    }

    private val v = MadeFiles.pictures(32)
    private val a = MadeFiles.sound(32)
    private val served = HashMap<String, ByteArray>()
    /** what a request gets in place of the bytes; null = the bytes */
    @Volatile private var odd: (path: String, start: Int) -> MockResponse? = { _, _ -> null }
    /** requests that get no answer at all, by path and length */
    @Volatile private var silent: (path: String, length: Int) -> Boolean = { _, _ -> false }
    /** the links the server turns away */
    @Volatile private var refused: (String) -> Boolean = { false }
    private val asked = Collections.synchronizedList(ArrayList<String>())
    private var piece = 0

    @Before fun start() {
        root = Files.createTempDirectory("ytlite-flow").toFile()
        picked = File(root, "Movies").apply { mkdirs() }
        piece = RangeFetch.piece; RangeFetch.piece = 5_000
        DownloadLog.clear()
        main = Executors.newSingleThreadExecutor { Thread(it, "main") }.asCoroutineDispatcher()
        Dispatchers.setMain(main)
        served["/v"] = MadeFiles.fragments(File(root, "v"), v, true).readBytes()
        served["/a"] = MadeFiles.fragments(File(root, "a"), a, false).readBytes()
        served["/c"] = "WEBVTT\n\n00:00.000 --> 00:02.000\nhello\n".toByteArray()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringBefore('?').substringBefore('&')
                val all = served[path] ?: return MockResponse().setResponseCode(404)
                val range = request.getHeader("Range")?.let { Regex("bytes=(\\d+)-(\\d+)").find(it) } ?: return MockResponse().setBody(Buffer().write(all))
                val from = range.groupValues[1].toInt(); val to = minOf(range.groupValues[2].toInt(), all.size - 1)
                asked += "$path $from"
                if (refused(request.path!!)) return MockResponse().setResponseCode(403)
                if (silent(path, to - from + 1)) return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                return odd(path, from) ?: MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $from-$to/${all.size}").setBody(Buffer().write(all, from, to - from + 1))
            }
        }
        server.start()
        File(root, "data").mkdirs()
        open()
        app.store.settings.update { it.copy(offlineDir = picked.absolutePath) }
        app.store.settings.flushNow()
        // someone else's, in the folder that was picked
        File(picked, "My holiday.mp4").writeText("not ours")
        File(picked, "holidays-22").apply { mkdirs() }.let { File(it, "beach.mp4").writeText("not ours") }      // (named as a video's id could be)
    }

    /** the app starts (again) */
    private fun open() = runBlocking(main) {
        app = AppState(platform, Store(platform.dataDir))
        app.player                                   // made on the main thread, as in the app
        offline = Offline(app) { stream(it) }
    }

    @After fun stop() {
        server.shutdown()
        RangeFetch.piece = piece
        Dispatchers.resetMain(); main.close()
        root.deleteRecursively()
    }

    private val titles = HashMap<String, String>()
    private fun stream(id: String) = Stream(
        id = id, title = titles[id] ?: "Song: the \"best\" one", author = "Someone", channelId = "c", lengthSec = 32, views = 5, description = "", keywords = emptyList(), live = false, hls = null,
        video = listOf(Format(136, server.url("/v").toString(), "video/mp4", "avc1.4d401f", 1280, 720, 30, contentLength = served["/v"]!!.size.toLong(), indexRange = 1L..2L)),
        audio = listOf(Format(140, server.url("/a").toString(), "audio/mp4", "mp4a.40.2", bitrate = 128_000, contentLength = served["/a"]!!.size.toLong(), indexRange = 1L..2L)),
        captions = listOf(Caption("en", "English", server.url("/c").toString(), false)), expiresAt = Long.MAX_VALUE, client = "TEST",
    )

    private val one = "abcdefghijk"
    private val two = "bcdefghijkl"
    private val shown = setOf("My holiday.mp4", "holidays-22")
    private fun files() = picked.list()!!.toSet()
    private fun until(what: String, ok: () -> Boolean) { for (i in 1..600) { if (ok()) return; Thread.sleep(20) }; throw AssertionError("not in 12 s: $what (${files()}, ${File(root, "work").walk().toList()})") }

    private fun download(id: String = one, audioOnly: Boolean = false, caption: Caption? = null) {
        runBlocking(main) { offline.start(Video(id, "tapped"), 720, caption = caption, audioOnly = audioOnly) }
        until("download of $id") { !offline.downloading(id) }
    }
    private fun untouched() {
        assertEquals("not ours", File(picked, "My holiday.mp4").readText()); assertEquals("not ours", File(picked, "holidays-22/beach.mp4").readText())
    }
    private fun work() = File(root, "work").walk().filter { it.isFile }.toList()

    @Test fun a_download_is_one_ordinary_file_by_its_title_right_in_the_picked_folder() {
        download(caption = Caption("en", "English", server.url("/c").toString(), false))
        assertEquals(shown + "Song the best one.mp4", files())
        val f = File(picked, "Song the best one.mp4")
        val (p, s) = MadeFiles.plain(f)
        assertEquals(v.flatten(), p.samples); assertEquals(a.flatten(), s.samples)
        untouched(); assertEquals("nothing is left where it was put together", emptyList<File>(), work())
        val item = offline.saved.value.items.getValue(one)
        assertEquals("Song the best one.mp4", item.video.file); assertTrue(item.plain); assertEquals(f.length(), item.size)
        // it plays from there, with its captions, which are not in the folder
        val st = offline.stream(one)!!
        assertEquals(f.canonicalFile, File(URI(st.hls!!)).canonicalFile)
        assertTrue("hello" in File(URI(st.captions.single().url)).readText())
        assertEquals("awake for as long as it took", listOf(true, false), platform.awake.toList())
        assertEquals(listOf(f.path), platform.told.toList())
        assertTrue(DownloadLog.report(), "720p h264 from TEST" in DownloadLog.report())
        // and after the next start
        open()
        assertNotNull(offline.stream(one))
        runBlocking { offline.tidy() }
        assertEquals(shown + "Song the best one.mp4", files()); untouched()
    }

    /** YouTube itself: its answers point at this computer's files, each answer's links with its number behind them; [lastS]: how long they are good for */
    private fun withYoutube(lastS: Int = 21_540, slowMs: Long = 0, test: (questions: java.util.concurrent.atomic.AtomicInteger) -> Unit) {
        val questions = java.util.concurrent.atomic.AtomicInteger()
        val youtube = MockWebServer()
        youtube.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!request.path!!.startsWith("/youtubei/v1/player")) return MockResponse().setResponseCode(404)
                val n = questions.incrementAndGet()
                fun f(itag: Int, mime: String, path: String, more: String) = """{"itag":$itag,"url":"${server.url(path)}?answer=$n","mimeType":"$mime","contentLength":"${served[path]!!.size}","initRange":{"start":"0","end":"1"},"indexRange":{"start":"1","end":"2"},$more}"""
                return MockResponse().setHeadersDelay(slowMs, java.util.concurrent.TimeUnit.MILLISECONDS).setBody("""{"playabilityStatus":{"status":"OK"},"videoDetails":{"title":"Asked once","lengthSeconds":"32"},"streamingData":{"expiresInSeconds":"$lastS","adaptiveFormats":[
                    ${f(136, "video/mp4; codecs=\\\"avc1.4d401f\\\"", "/v", "\"width\":1280,\"height\":720,\"fps\":30,\"bitrate\":9")},${f(140, "audio/mp4; codecs=\\\"mp4a.40.2\\\"", "/a", "\"bitrate\":128000")}]}}""")
            }
        }
        youtube.start()
        InnerTube.baseUrl = youtube.url("/").toString().trimEnd('/')
        InnerTube.identityFile = File(root, "identity.json").apply { writeText("""{"visitorData":"VISITOR","at":${System.currentTimeMillis() / 1000}}""") }.toOkioPath()
        try {
            runBlocking(main) { Streams.clear(); offline = Offline(app) }
            test(questions)
        } finally {
            InnerTube.baseUrl = null
            runBlocking(main) { Streams.clear() }
            youtube.shutdown()
        }
    }

    // M37: "it took about a minute to start": what the page or the dialog had just asked YouTube was asked once more
    @Test fun a_download_takes_the_links_the_app_already_has_or_is_getting() = withYoutube(slowMs = 700) { questions ->
        // the dialog has just asked, and the download begins before the answer
        runBlocking(main) { Streams.prefetch(app.scope, one) }
        download(one)
        assertEquals(1, questions.get())
        assertTrue(offline.has(one)); assertTrue("Asked once.mp4" in files())
        // a video the page has open: at once
        runBlocking(main) { Streams.get(app.scope, two) }
        assertEquals(2, questions.get())
        download(two)
        assertEquals(2, questions.get()); assertTrue(offline.has(two))
        assertTrue(DownloadLog.report(), Regex("from VISIONOS: links 0\\.[0-3] s").containsMatchIn(DownloadLog.report()))
        // one nobody asked for yet
        download("cdefghijklm"); assertEquals(3, questions.get())
    }

    @Test fun links_that_have_been_there_for_long_are_asked_for_afresh() = withYoutube(lastS = 4 * 3600) { questions ->
        runBlocking(main) { Streams.get(app.scope, one); Streams.get(app.scope, one) }
        assertEquals("good enough to play", 1, questions.get())
        download(one)
        assertEquals(2, questions.get()); assertTrue(offline.has(one))
    }

    @Test fun kept_links_that_are_refused_cost_one_question_for_the_picture_and_the_sound() = withYoutube { questions ->
        runBlocking(main) { Streams.get(app.scope, one) }
        refused = { "answer=1" in it }
        download(one)
        assertEquals(2, questions.get())
        assertTrue(offline.has(one))
        val (p, s) = MadeFiles.plain(File(picked, "Asked once.mp4"))
        assertEquals(v.flatten(), p.samples); assertEquals(a.flatten(), s.samples)
    }

    @Test fun a_download_that_failed_does_not_get_the_same_answer_again() = withYoutube { questions ->
        odd = { path, _ -> if (path == "/a") MockResponse().setResponseCode(500) else null }
        download(one); assertFalse(offline.has(one))
        odd = { _, _ -> null }
        val before = questions.get()
        download(one)
        assertEquals(before + 1, questions.get()); assertTrue(offline.has(one))
    }

    @Test fun two_of_the_same_name_a_song_and_a_removal() {
        File(picked, "Song the best one.mp4").writeText("not ours")
        download(one); download(two); download("cdefghijklm", audioOnly = true)
        assertEquals(shown + listOf("Song the best one (2).mp4", "Song the best one (3).mp4", "Song the best one.m4a", "Song the best one.mp4"), files())
        assertEquals("not ours", File(picked, "Song the best one.mp4").readText())
        assertEquals(a.flatten(), MadeFiles.plain(File(picked, "Song the best one.m4a")).single().samples)
        runBlocking(main) { offline.remove(one) }
        until("removal") { !File(picked, "Song the best one (2).mp4").exists() }
        assertNull(offline.stream(one)); assertNotNull(offline.stream(two))
        assertEquals(shown + listOf("Song the best one (3).mp4", "Song the best one.m4a", "Song the best one.mp4"), files()); untouched()
    }

    @Test fun a_cancelled_or_failed_download_leaves_nothing_in_the_folder_and_carries_on() {
        odd = { path, _ -> if (path == "/a") MockResponse().setResponseCode(500) else null }
        download()
        assertEquals(shown, files()); assertFalse(offline.has(one))
        val parts = work()
        assertTrue("$parts", parts.size == 2 && parts.all { it.name.endsWith(".part") })
        odd = { _, _ -> null }; asked.clear()
        download()
        assertTrue("the picture is not fetched again: $asked", asked.none { it.startsWith("/v") })
        assertEquals(shown + "Song the best one.mp4", files())
        // cancelled in the middle: nothing is kept
        odd = { path, from -> if (path == "/v" && from > 5_000) MockResponse().setHeadersDelay(3, java.util.concurrent.TimeUnit.SECONDS).setResponseCode(500) else null }
        runBlocking(main) { offline.start(Video(two, "tapped"), 720) }
        until("a first piece") { work().any { it.length() >= 5_000 } }
        runBlocking(main) { offline.cancel(two) }
        until("the cancel") { !offline.downloading(two) && work().isEmpty() }
        assertEquals(shown + "Song the best one.mp4", files())
        assertEquals("each time it was awake it was let go again", platform.awake.count { it }, platform.awake.count { !it })
    }

    // ---- M38 F1
    @Test fun a_cancel_while_the_server_says_nothing_ends_at_once_and_leaves_nothing() {
        val hanging = AtomicInteger()
        // the first piece comes, the others are refused: the loop on one connection asks for the rest and hears nothing
        odd = { path, from -> if (path == "/v" && from > 0) MockResponse().setResponseCode(503) else null }
        silent = { path, length -> (path == "/v" && length > RangeFetch.piece).also { if (it) hanging.incrementAndGet() } }
        runBlocking(main) { offline.start(Video(two, "tapped"), 720) }
        until("the request without an answer") { hanging.get() > 0 }
        Thread.sleep(200)
        assertTrue("there is something to clean up", work().isNotEmpty())
        val t0 = System.nanoTime()
        runBlocking(main) { offline.cancel(two) }
        until("the cancel") { !offline.downloading(two) && work().isEmpty() }
        assertTrue("at once", System.nanoTime() - t0 < 3_000_000_000)
        assertEquals(shown, files())
        assertEquals("awake no longer", platform.awake.count { it }, platform.awake.count { !it })
    }

    @Test fun the_folder_is_changed_and_changed_back_to_the_apps_own() {
        download(one); download(two)
        val other = File(root, "Card").apply { mkdirs() }; File(other, "Song the best one.mp4").writeText("not ours")
        assertTrue(runBlocking { offline.moveTo(other.absolutePath) })
        assertEquals(shown, files()); untouched()
        assertEquals(listOf("Song the best one (2).mp4", "Song the best one (3).mp4", "Song the best one.mp4"), other.list()!!.sorted())
        assertEquals("not ours", File(other, "Song the best one.mp4").readText())
        assertNotNull(offline.stream(one)); assertNotNull(offline.stream(two))
        val own = File(root, "data/offline")
        assertTrue(runBlocking { offline.moveTo(own.absolutePath) })
        assertEquals("", app.store.settings.value.offlineDir)
        assertEquals(listOf("Song the best one.mp4"), other.list()!!.sorted())
        open()
        assertEquals(v.flatten(), MadeFiles.plain(File(URI(offline.stream(one)!!.hls!!))).first().samples)
        runBlocking { offline.tidy() }
        assertNotNull(offline.stream(one)); assertNotNull(offline.stream(two))
        // the app's own folder: a download is put together and kept there
        download("cdefghijklm")
        assertNotNull(offline.stream("cdefghijklm")); assertEquals(shown, files())
    }

    @Test fun a_file_of_yours_under_the_name_of_a_saved_one_is_not_taken_for_it() {
        download(one)
        // deleted in a file manager, and another one put there by the same name
        val f = File(picked, "Song the best one.mp4"); assertTrue(f.delete()); f.writeText("not ours")
        assertNull(offline.stream(one))
        runBlocking { offline.tidy() }
        val other = File(root, "Card")
        assertTrue(runBlocking { offline.moveTo(other.absolutePath) })
        assertEquals("not ours", f.readText()); assertTrue(other.list()!!.isEmpty())
        assertTrue(runBlocking { offline.moveTo(picked.absolutePath) })
        runBlocking(main) { offline.remove(one) }
        until("removal") { !offline.has(one) }; Thread.sleep(200)
        assertEquals("not ours", f.readText())
    }

    @Test fun a_second_change_waits_for_the_first_which_ends_also_when_the_page_is_left() {
        download(one); download(two)
        val x = File(root, "X"); val y = File(root, "Y")
        val done = runBlocking(Dispatchers.IO) { listOf(x, y).map { async { offline.moveTo(it.absolutePath) } }.map { it.await() } }
        assertTrue("$done", done.count { it } >= 1)
        assertNotNull(offline.stream(one)); assertNotNull(offline.stream(two))
        val to = File(root, "Z")
        val page = CoroutineScope(Dispatchers.IO)
        page.launch { offline.moveTo(to.absolutePath) }; Thread.sleep(2); page.cancel()
        until("the move") { !offline.moving }
        assertNotNull(offline.stream(one)); assertNotNull(offline.stream(two))
    }

    /** a video as 1.20.1 left it in the picked folder, with the list it wrote */
    private fun before(id: String, title: String, extra: String = "") {
        val d = File(picked, id).apply { mkdirs() }
        MadeFiles.joinedBefore(File(d, "$id.mp4"), v, a)
        File(d, ".seekable").writeText(""); File(d, "captions.vtt").writeText("WEBVTT\n\n00:00.000 --> 00:02.000\nhello\n")
        if (extra.isNotEmpty()) File(d, extra).writeText("not ours")
        titles[id] = title
        val size = File(d, "$id.mp4").length()
        val list = File(root, "data/offline/index.json").apply { parentFile!!.mkdirs() }
        val item = """"$id":{"id":"$id","title":"$title","author":"Someone","channelId":"c","lengthSec":32,"video":{"itag":136,"mime":"video/mp4","codecs":"avc1.4d401f","width":1280,"height":720,"fps":30,"size":$size,"init":[0,700],"index":[701,900],"file":"$id/$id.mp4"},""" +
            """"audio":{"itag":140,"mime":"audio/mp4","codecs":"mp4a.40.2","size":$size,"init":[0,600],"index":[601,700],"file":"$id/$id.mp4"},"at":17000000${id.first().code},"caption":{"lang":"en","name":"English","file":"$id/captions.vtt"},"views":7}"""
        val had = if (list.isFile) list.readText().removePrefix("""{"items":{""").removeSuffix("}}") + "," else ""
        list.writeText("""{"items":{$had$item}}""")
    }

    @Test fun videos_of_earlier_versions_come_out_of_their_folders_as_ordinary_files() {
        before(one, "First: part 1"); before(two, "Second", extra = "notes.txt")
        app.store.settings.flushNow(); open()
        assertNotNull("they play as they are until then", offline.stream(one))
        runBlocking { offline.tidy() }
        assertEquals(shown + listOf("First part 1.mp4", "Second.mp4", two), files())
        assertEquals("a file that is not ours stays, and its folder with it", listOf("notes.txt"), File(picked, two).list()!!.toList())
        untouched()
        for ((id, name) in listOf(one to "First part 1.mp4", two to "Second.mp4")) {
            val (p, s) = MadeFiles.plain(File(picked, name))
            assertEquals(v.flatten(), p.samples); assertEquals(a.flatten(), s.samples)
            val i = offline.saved.value.items.getValue(id)
            assertTrue(i.plain); assertEquals(name, i.video.file); assertEquals(File(picked, name).length(), i.size); assertEquals(7L, i.views)
            assertTrue("hello" in File(URI(offline.stream(id)!!.captions.single().url)).readText())
        }
        assertTrue(work().isEmpty())
        // the list on the disk says so too, and there is nothing more to do
        open()
        val time = File(picked, "Second.mp4").lastModified()
        runBlocking { offline.tidy() }
        assertNotNull(offline.stream(one)); assertEquals(time, File(picked, "Second.mp4").lastModified())
        assertTrue(File(picked, "First part 1.mp4").path in platform.told)
    }

    @Test fun the_video_on_the_screen_is_left_alone_until_later() {
        before(one, "First"); before(two, "Second")
        app.store.settings.flushNow(); open()
        val set = Playback::class.java.getDeclaredMethod("setVideo", Video::class.java).apply { isAccessible = true }
        runBlocking(main) { set.invoke(app.playback, Video(one, "First")) }
        runBlocking { offline.tidy() }
        assertEquals(shown + listOf("Second.mp4", one), files())
        assertNotNull(offline.stream(one)); assertTrue("half a copy is not left", work().isEmpty())
        runBlocking(main) { set.invoke(app.playback, null) }
        runBlocking { offline.tidy() }
        assertEquals(shown + listOf("First.mp4", "Second.mp4"), files())
    }

    @Test fun what_a_kill_left_is_swept_and_what_is_not_ours_stays() {
        download(one)
        // killed after the video had its new place, before the old folder went
        File(picked, one).mkdirs(); File(picked, "$one/$one.mp4").writeText("the old one"); File(picked, "$one/.seekable").writeText("")
        // a copy to another storage, and pieces of a download of 1.20.1, cut short days ago; and an empty folder of someone's
        val old = System.currentTimeMillis() - 3 * 86_400_000L
        File(picked, ".ytlite-123.tmp").apply { writeText("half"); setLastModified(old) }
        File(picked, two).apply { mkdirs() }.let { d -> File(d, ".downloading").writeText(""); File(d, "video.mp4.136.9..part").writeText("x"); d.listFiles()!!.forEach { it.setLastModified(old) } }
        File(picked, "cdefghijklm").apply { mkdirs(); setLastModified(old) }
        val captions = File(root, "data/offline/captions/$two.vtt").apply { parentFile!!.mkdirs(); writeText("x"); setLastModified(old) }
        runBlocking { offline.tidy() }
        assertEquals(shown + listOf("Song the best one.mp4", "cdefghijklm"), files()); untouched()
        assertNotNull(offline.stream(one)); assertFalse(captions.exists())
    }

    @Test fun videos_in_the_apps_own_storage_stay_as_they_are() {
        before(one, "First")
        val own = File(root, "data/offline")
        assertTrue(File(picked, one).renameTo(File(own, one)))
        File(own, "$one/.seekable").delete()
        app.store.settings.update { it.copy(offlineDir = "") }; app.store.settings.flushNow(); open()
        runBlocking { offline.tidy() }
        // (with the index that 1.20.1 made for those that had none)
        assertTrue(File(own, "$one/$one.mp4").isFile); assertTrue(File(own, "$one/.seekable").isFile)
        assertFalse(offline.saved.value.items.getValue(one).plain); assertNotNull(offline.stream(one))
        // moved to a folder of your choice they become ordinary files
        assertTrue(runBlocking { offline.moveTo(picked.absolutePath) })
        until("mending") { offline.saved.value.items.getValue(one).plain }
        assertEquals(shown + "First.mp4", files())
        assertEquals(v.flatten(), MadeFiles.plain(File(picked, "First.mp4")).first().samples)
        assertFalse(File(own, one).exists())
    }

    // ---- M39: a move to another folder that Android killed half-way
    @Test fun videos_a_killed_move_had_moved_play_again_after_the_next_start() {
        titles[one] = "One"; titles[two] = "Two"
        download(one); download(two)
        val to = File(root, "Elsewhere").apply { mkdirs() }
        // the first had gone when the app was killed: the list and the setting still say the old folder
        File(root, "data/offline/moving-to").writeText(to.absolutePath)
        assertTrue(File(picked, "One.mp4").renameTo(File(to, "One.mp4")))
        open()
        assertNull("this is what it looked like", offline.stream(one)); assertNotNull(offline.stream(two))
        runBlocking { offline.tidy() }
        assertNotNull(offline.stream(one)); assertNotNull(offline.stream(two)); untouched()
        assertFalse(File(root, "data/offline/moving-to").exists())
        // the same, and the move is asked for again before the sweep
        File(root, "data/offline/moving-to").writeText(to.absolutePath)
        assertTrue(File(picked, "One.mp4").renameTo(File(to, "One.mp4")))
        open()
        val other = File(root, "Third").apply { mkdirs() }
        assertTrue(runBlocking { offline.moveTo(other.absolutePath) })
        assertEquals(setOf("One.mp4", "Two.mp4"), other.list()!!.toSet())
        assertNotNull(offline.stream(one)); assertNotNull(offline.stream(two))
        assertFalse(File(root, "data/offline/moving-to").exists())
    }

    @Test fun two_downloads_that_fit_alone_but_not_together_do_not_both_begin() {
        val gb = 1L shl 30
        val c = SpaceClaims()
        assertTrue(c.take("a", 2 * gb, 0, 3 * gb) { 0 })
        assertFalse(c.take("b", 2 * gb, 0, 3 * gb) { 0 })
        assertTrue("the first has written most of it: what it has is off the free space already", c.take("b", gb, 0, 2 * gb) { 2 * gb - (1L shl 20) })
        c.drop("a"); c.drop("b")
        assertTrue("one after the other", c.take("b", 2 * gb, 0, 3 * gb) { 0 })
        assertTrue("its own claim is not counted against it, nor what it has", c.take("b", 2 * gb, gb, 2 * gb) { 0 })
        assertTrue("not known how much is free", c.take("d", 9 * gb, 0, 0) { 0 })
    }

    @Test fun a_second_copy_left_by_a_killed_index_repair_goes_and_a_torn_one_keeps_it() {
        val f = File(root, "x.mp4"); val bak = File(root, "x.mp4.bak")
        f.writeText("indexed video"); bak.writeText("the video")
        assertTrue(MuxIndex.restore(f)); assertFalse(bak.exists()); assertEquals("indexed video", f.readText())
        f.writeText("torn"); bak.writeText("the video")
        assertTrue(MuxIndex.restore(f)); assertTrue(bak.exists())
        f.delete()
        assertTrue(MuxIndex.restore(f)); assertEquals("the video", f.readText())
    }

    @Test fun the_queue_works_by_place_when_a_video_is_in_it_twice() = runBlocking(main) {
        val q = app.playback
        val (a, b) = Video("a", "A") to Video("b", "B")
        fun ids() = q.queue.joinToString("") { it.id }
        fun set() { q.queue = listOf(a, b, a) }
        set(); q.moveInQueue(2, 1); assertEquals("aab", ids())
        set(); q.moveInQueue(0, 1); assertEquals("baa", ids())
        set(); q.unqueueAt(2); assertEquals("ab", ids())
        set(); q.unqueueAt(0); assertEquals("ba", ids())
        set(); q.unqueueAt(3); q.moveInQueue(3, 0); q.unqueueAt(-1); assertEquals("aba", ids())
        assertNull(q.openFromQueue(7))
    }

    @Test fun the_first_comments_are_asked_for_once() = runBlocking(main) {
        FirstComments.clear()
        var asked = 0
        val page = Page<Comment>(emptyList(), null)
        suspend fun ask() = FirstComments.get(app.scope, "t") { asked++; kotlinx.coroutines.delay(50); page }
        val both = listOf(app.scope.async { ask() }, app.scope.async { ask() })
        both.forEach { assertTrue(it.await() === page) }
        ask(); assertEquals(1, asked)
        FirstComments.clear()
        runCatching { FirstComments.get(app.scope, "t") { error("offline") } }
        ask(); assertEquals("a failure is not kept", 2, asked)
        FirstComments.clear()
    }
}
