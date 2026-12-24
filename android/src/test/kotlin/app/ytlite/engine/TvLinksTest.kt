package app.ytlite.engine

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

/** M37: how long a video that only the TV client plays takes to its links, and what happens when the player kept from before is too old. */
class TvLinksTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val base get() = server.url("/").toString().trimEnd('/')
    private fun now() = System.currentTimeMillis()

    // YouTube, as far as this needs it
    @Volatile private var serves = "bbbbbbbb" to 20500          // the player it hands out
    @Volatile private var takes = setOf(20400, 20500)            // the timestamps whose answers open
    @Volatile private var adMs = 0L                             // how long the links stay shut behind the start ad
    @Volatile private var says = "OK"
    @Volatile private var plain: String? = null                 // what the clients that need no solver are told
    @Volatile private var cutOff = 0                            // so many TV questions whose connection breaks
    private val asked = CopyOnWriteArrayList<Pair<Int, Long>>()  // the timestamp of each TV question, and when
    private val others = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var refuses = false
    @Volatile private var silent = false                        // no answer from where the videos are
    private val shutUntil = java.util.concurrent.atomic.AtomicLong()

    /** takes [ms] for a script it has not seen and [keptMs] for the kept one; a signature's answer names the player it was solved with */
    private inner class Solver(var kept: KeptPlayer?, val ms: Long, val keptMs: Long) : JsSolver {
        @Volatile var with = 0
        var scripts = 0
        /** so many times the tablet takes the memory back as soon as the kept one is loaded */
        var taken = 0
        override suspend fun load(playerJs: String): Boolean { delay(ms); scripts++; with = Regex("signatureTimestamp:(\\d+)").find(playerJs)!!.groupValues[1].toInt(); return true }
        override suspend fun solve(n: List<String>, sig: List<String>) = if (with == 0) null else n.associate { "n:$it" to "N$it" } + sig.associate { "sig:$it" to "$with" }
        override fun holdsPlayer() = with != 0
        override suspend fun kept() = kept
        override suspend fun loadKept(): Boolean { delay(keptMs); with = if (taken-- > 0) 0 else kept!!.sts; return true }
        override suspend fun remember(player: KeptPlayer) { kept = player }
    }

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!
                return when {
                    path.startsWith("/iframe_api") -> MockResponse().setBody("""var x="https:\/\/www.youtube.com\/s\/player\/${serves.first}\/www-widgetapi.vflset\/www-widgetapi.js";""")
                    path.startsWith("/s/player/") -> MockResponse().setBody("""(function(){var a={signatureTimestamp:${serves.second}};})()""")
                    path.startsWith("/youtubei/v1/player") -> {
                        val body = request.body.readUtf8()
                        if ("TVHTML5" !in body) { others.incrementAndGet(); return MockResponse().setBody(if (plain == "OK") open() else """{"playabilityStatus":{"status":"$plain","reason":"$plain"}}""") }
                        val sts = Regex(""""signatureTimestamp":(\d+)""").find(body)!!.groupValues[1].toInt()
                        asked += sts to now()
                        if (cutOff > 0) { cutOff--; return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
                        if (refuses) return MockResponse().setResponseCode(403)
                        shutUntil.set(now() + adMs)
                        MockResponse().setBody(answer(sts))
                    }
                    path.startsWith("/videoplayback") && silent -> MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                    path.startsWith("/videoplayback") -> {
                        val q = request.requestUrl!!
                        val right = q.queryParameter("sig") == q.queryParameter("for") && q.queryParameter("sig")!!.toInt() in takes && q.queryParameter("n")!!.startsWith("N")
                        if (right && now() >= shutUntil.get()) MockResponse().setBody("x") else MockResponse().setResponseCode(403)
                    }
                    else -> MockResponse().setBody("{}")
                }
            }
        }
        server.start()
        InnerTube.baseUrl = base
        // a saved visitor identity, so InnerTube doesn't go and ask for one
        InnerTube.identityFile = tmp.newFile("identity.json").apply { writeText("""{"visitorData":"VISITOR","at":${now() / 1000}}""") }.toOkioPath()
        Cipher.origin = base
        YouTube.force = "TV"
    }

    @After fun tearDown() {
        InnerTube.baseUrl = null
        Cipher.origin = "https://www.youtube.com"
        Cipher.resetForTest(null)
        Cipher.refreshAfterMs = 20_000
        YouTube.force = ""; YouTube.accountMode = "auto"
        Account.resetForTest(Vault(null))
        runCatching { server.shutdown() }
    }

    private class Vault(var data: String?) : TokenVault { override fun load() = data; override fun save(value: String?): Boolean { data = value; return true } }

    /** the answer of a client whose links are open */
    private fun open() = """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"abcdefghijk","title":"t","lengthSeconds":"10"},"streamingData":{"expiresInSeconds":"21540","adaptiveFormats":[
        {"itag":136,"mimeType":"video/mp4; codecs=\"avc1\"","bitrate":1000,"contentLength":"1000","url":"$base/open"},{"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a\"","bitrate":1000,"contentLength":"1000","url":"$base/open"}]}}"""

    private fun answer(sts: Int): String {
        fun f(itag: Int, mime: String) = """{"itag":$itag,"mimeType":"$mime","bitrate":1000,"contentLength":"1000","signatureCipher":"s=abc&sp=sig&url=${java.net.URLEncoder.encode("$base/videoplayback?itag=$itag&for=$sts&n=xyz", "UTF-8")}"}"""
        val ad = if (adMs > 0) """,{"adPlacementRenderer":{"config":{"adPlacementConfig":{"kind":"AD_PLACEMENT_KIND_START"}},"renderer":{"instreamVideoAdRenderer":{"skipOffsetMilliseconds":"${adMs * 10 / 8 + 500}"}}}}""" else ""
        return """{"playabilityStatus":{"status":"$says","reason":"because"},"videoDetails":{"videoId":"abcdefghijk","title":"t","lengthSeconds":"10"},
            "adPlacements":[{}$ad],
            "streamingData":{"expiresInSeconds":"21540","adaptiveFormats":[${f(136, "video/mp4; codecs=\\\"avc1\\\"")},${f(140, "audio/mp4; codecs=\\\"mp4a\\\"")}]}}"""
    }

    private fun daysAgo(d: Int) = now() / 1000 - d * 86400L
    private fun ask(): Pair<Stream, Long> { val t = now(); val s = runBlocking { YouTube.stream("abcdefghijk") }; return s to now() - t }

    @Test fun youtube_is_asked_while_a_new_player_is_read_and_the_ads_wait_runs_meanwhile() {
        adMs = 1_500
        Cipher.resetForTest(Solver(null, ms = 1_600, keptMs = 0))
        val t = now()
        val (s, took) = ask()
        assertEquals("TVHTML5", s.client)
        assertTrue(s.video.single().url, "sig=20500" in s.video.single().url && "n=Nxyz" in s.video.single().url)
        assertEquals("asked once", listOf(20500), asked.map { it.first })
        assertTrue("before the script was read: ${asked[0].second - t}", asked[0].second - t < 1_000)
        assertTrue("the two waits one after the other are 3.1 s: $took", took in 1_500..2_700)
    }

    @Test fun with_a_kept_player_nothing_new_is_read_before_the_links_are_there() {
        val solver = Solver(KeptPlayer("aaaaaaaa", 20400, daysAgo(1)), ms = 3_000, keptMs = 300)
        Cipher.resetForTest(solver)
        val (s, took) = ask()
        assertTrue("sig=20400" in s.audio.single().url)
        assertEquals(listOf(20400), asked.map { it.first })
        assertTrue("$took", took < 1_500)
        assertEquals(0, solver.scripts)
    }

    @Test fun links_a_kept_player_cannot_open_any_more_are_asked_again_with_the_new_one() {
        takes = setOf(20500)
        val solver = Solver(KeptPlayer("aaaaaaaa", 20400, daysAgo(6)), ms = 100, keptMs = 50)
        Cipher.resetForTest(solver)
        val (s, _) = ask()
        assertTrue(s.video.single().url, "sig=20500" in s.video.single().url)
        assertEquals(listOf(20400, 20500), asked.map { it.first })
        assertEquals(1, solver.scripts)
        assertFalse(Cipher.unsure)
        assertEquals("bbbbbbbb", solver.kept!!.id)
    }

    @Test fun a_video_that_is_gone_is_not_asked_for_twice_when_the_player_is_youtubes_own() {
        says = "ERROR"; serves = "aaaaaaaa" to 20400
        Cipher.resetForTest(Solver(KeptPlayer("aaaaaaaa", 20400, daysAgo(1)), ms = 100, keptMs = 50))
        try { ask(); org.junit.Assert.fail() } catch (e: YtError) { assertEquals("because", e.message) }
        assertEquals(listOf(20400), asked.map { it.first })
        // a newer player: once more with that, in case it was the old one YouTube turned away
        says = "ERROR"; serves = "bbbbbbbb" to 20500; asked.clear()
        Cipher.resetForTest(Solver(KeptPlayer("aaaaaaaa", 20400, daysAgo(1)), ms = 100, keptMs = 50))
        try { ask(); org.junit.Assert.fail() } catch (e: YtError) { assertEquals("because", e.message) }
        assertEquals(listOf(20400, 20500), asked.map { it.first })
    }

    @Test fun a_question_the_connection_lost_while_the_player_was_read_is_asked_again() {
        cutOff = 9
        Cipher.resetForTest(Solver(KeptPlayer("aaaaaaaa", 20400, daysAgo(1)), ms = 100, keptMs = 1_500))
        val back = Thread { Thread.sleep(1_200); cutOff = 0 }.apply { start() }
        val (s, _) = ask()
        back.join()
        assertTrue("sig=20400" in s.video.single().url)
    }

    @Test fun a_solver_that_lost_its_memory_at_the_wrong_moment_costs_a_second_round_and_not_the_video() {
        val solver = Solver(KeptPlayer("aaaaaaaa", 20400, daysAgo(1)), ms = 5_000, keptMs = 50).apply { taken = 1 }
        Cipher.resetForTest(solver)
        val (s, _) = ask()
        assertTrue("sig=20400" in s.video.single().url)
        assertEquals(listOf(20400, 20400), asked.map { it.first })
        // every time: said so after the second
        Cipher.resetForTest(solver.apply { with = 0; taken = 99 }); asked.clear()
        try { ask(); org.junit.Assert.fail() } catch (e: YtError) { assertEquals(YtError.Kind.UNAVAILABLE, e.kind) }
        assertEquals(2, asked.size); assertEquals(0, solver.scripts)
    }

    @Test fun links_that_get_no_answer_at_all_are_not_the_old_players_fault() {
        silent = true
        val solver = Solver(KeptPlayer("aaaaaaaa", 20400, daysAgo(1)), ms = 5_000, keptMs = 50)
        Cipher.resetForTest(solver)
        val (_, took) = ask()
        assertEquals(1, asked.size); assertEquals(0, solver.scripts)
        assertTrue("$took", took < 3_000)
    }

    @Test fun an_address_youtube_wants_a_sign_in_from_costs_no_new_player() {
        // (the plain clients, then the TV's, each told to sign in: what an address shared by many gets now and then)
        YouTube.force = ""; plain = "LOGIN_REQUIRED"; says = "LOGIN_REQUIRED"
        val solver = Solver(KeptPlayer("aaaaaaaa", 20400, daysAgo(1)), ms = 5_000, keptMs = 50)
        Cipher.resetForTest(solver)
        val t = now()
        try { ask(); org.junit.Assert.fail() } catch (e: YtError) { assertEquals(YtError.Kind.LOGIN, e.kind) }
        assertEquals("the TV client once", listOf(20400), asked.map { it.first })
        assertEquals("the new player is not read while someone waits", 0, solver.scripts)
        assertTrue("${now() - t}", now() - t < 3_000)
        // and the same for a client that is refused outright
        says = "OK"; refuses = true; asked.clear()
        Cipher.resetForTest(solver)
        try { ask(); org.junit.Assert.fail() } catch (e: YtError) { assertEquals(YtError.Kind.LOGIN, e.kind) }
        assertEquals(listOf(20400), asked.map { it.first })
        assertEquals(0, solver.scripts)
    }

    @Test fun the_tv_client_still_brings_the_video_when_only_the_plain_ones_are_told_to_sign_in() {
        YouTube.force = ""; plain = "LOGIN_REQUIRED"
        Cipher.resetForTest(Solver(KeptPlayer("aaaaaaaa", 20400, daysAgo(1)), ms = 5_000, keptMs = 50))
        val (s, _) = ask()
        assertEquals("TVHTML5", s.client)
        assertEquals("each of the others once", 3, others.get())
    }

    @Test fun a_video_that_can_go_the_usual_way_does_not_wait_for_a_new_player() {
        // signed in, the account's own player is asked first; the kept player's links are not taken any more
        YouTube.force = ""; YouTube.accountMode = "always"; plain = "OK"; takes = setOf(20500)
        Account.resetForTest(Vault("""{"v":1,"access":"AT","refresh":"RT","exp":${now() / 1000 + 9_000},"cid":"cid","sec":"sec","scope":"s","since":1}"""))
        val solver = Solver(KeptPlayer("aaaaaaaa", 20400, daysAgo(1)), ms = 5_000, keptMs = 50)
        Cipher.resetForTest(solver)
        val (s, took) = ask()
        assertEquals(listOf(20400), asked.map { it.first })
        assertEquals("VISIONOS", s.client)
        assertTrue("$took", took < 3_000)
        assertEquals(0, solver.scripts)
        // once the new one was read, the account's player is back
        runBlocking { assertTrue(Cipher.refresh()) }
        assertEquals("TVHTML5", ask().first.client)
    }

    @Test fun a_kept_copy_that_does_not_load_leaves_one_question_with_the_right_timestamp() {
        val solver = object : JsSolver by Solver(null, ms = 300, keptMs = 0) {
            override suspend fun kept() = KeptPlayer("aaaaaaaa", 20400, daysAgo(1))
            override suspend fun loadKept(): Boolean { delay(400); return false }
        }
        Cipher.resetForTest(solver)
        val (s, _) = ask()
        assertTrue(s.video.single().url, "sig=20500" in s.video.single().url && "for=20500" in s.video.single().url)
    }

    @Test fun a_warm_solver_is_as_before() {
        val solver = Solver(null, ms = 50, keptMs = 0)
        Cipher.resetForTest(solver)
        ask(); asked.clear()
        val (s, took) = ask()
        assertTrue("sig=20500" in s.video.single().url)
        assertEquals(listOf(20500), asked.map { it.first })
        assertTrue("$took", took < 1_000)
        assertEquals(1, solver.scripts)
    }
}
