package app.ytlite.engine

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The account page's check, against a local server that answers as the TV client's `player` call is made to answer here: what it
 * says about the membership (Premium Lite takes the ads out of most videos but not out of music, Premium out of all, no membership out
 * of none), that it shows the account's facts before the link solver has read its script, and that no secret gets into the report.
 * What no test here can say is what YouTube really answers an account that has Premium Lite: that needs the tablet.
 */
class ProbeTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: MockWebServer

    private class MemVault : TokenVault {
        var data: String? = null
        override fun load(): String? = data
        override fun save(value: String?): Boolean { data = value; return true }
    }

    /** a solver that reads its script only when [gate] opens, as a cold read on a small core takes a minute */
    private class GatedSolver : JsSolver {
        val gate = CompletableDeferred<Unit>()
        @Volatile var loaded = false
        @Volatile var wasInteractive = false
        override suspend fun load(playerJs: String): Boolean { gate.await(); loaded = true; return true }
        override suspend fun solve(n: List<String>, sig: List<String>): Map<String, String>? = null
        override fun holdsPlayer() = loaded
        override fun interactive(on: Boolean) { if (on) wasInteractive = true }
        override val name: String get() = "Gated"
    }

    private val music = "dQw4w9WgXcQ"
    private val normal = listOf("rfscVS0vtbw", "42QuXLucH3Q", "h6fcK_fRYaI")
    private val answers = ConcurrentHashMap<String, String>()
    private val asked = CopyOnWriteArrayList<String>()
    private val vault = MemVault()

    private fun now() = System.currentTimeMillis() / 1000

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
        val base = server.url("/").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.startsWith("/youtubei/v1/player") -> {
                        val id = parse(request.body.readUtf8()).at("videoId").str ?: ""
                        asked += id
                        answers[id]?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404).setBody("{}")
                    }
                    path.startsWith("/iframe_api") -> MockResponse().setBody("""var x="https:\/\/www.youtube.com\/s\/player\/21c1f4b5\/www-widgetapi.vflset\/www-widgetapi.js";""")
                    path.contains("tv-player-ias") -> MockResponse().setBody("""(function(){var a={signatureTimestamp:20400};})()""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        InnerTube.baseUrl = base
        Cipher.origin = base
        val f = tmp.newFile("identity.json")
        f.writeText("""{"visitorData":"VISITOR","at":${now()}}""")
        InnerTube.identityFile = f.toOkioPath()
        vault.data = """{"v":1,"access":"AT-SECRET","refresh":"RT-SECRET","exp":${now() + 3600},"cid":"cid.apps.googleusercontent.com","sec":"SEC-SECRET","scope":"s","since":${now()}}"""
        Account.resetForTest(vault)
        Cipher.resetForTest(GatedSolver().also { it.gate.complete(Unit) })
        YouTube.accountMode = "auto"
    }

    @After fun tearDown() {
        InnerTube.baseUrl = null
        Cipher.origin = "https://www.youtube.com"
        Cipher.resetForTest(null)
        Account.resetForTest(null)
        runCatching { server.shutdown() }
    }

    /** a TV `player` answer: these quality labels, these ad placement kinds, signed in (the flag YouTube puts in its answers) */
    private fun answer(labels: List<String>, ads: List<String> = emptyList()): String {
        val formats = labels.mapIndexed { i, l -> """{"itag":${100 + i},"qualityLabel":"$l"}""" }.joinToString(",")
        val placements = ads.joinToString(",") { """{"adPlacementRenderer":{"config":{"adPlacementConfig":{"kind":"AD_PLACEMENT_KIND_$it"}}}}""" }
        return """{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[$formats]},"adPlacements":[$placements],""" +
            """"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"1"}]}]}}"""
    }

    private val plainLabels = listOf("2160p", "1080p", "720p", "360p")

    @Test fun premium_lite_is_the_pattern_of_ads_only_on_music_and_no_premium_formats() {
        answers[music] = answer(plainLabels, ads = listOf("START", "END"))
        normal.forEach { answers[it] = answer(plainLabels) }
        val p = runBlocking { Account.probe() }
        assertTrue(p.report, p.report.contains("Ads: none on normal videos, still on music: how YouTube Premium Lite behaves"))
        assertTrue(p.report, p.report.contains("""Premium formats ("1080p Premium", the higher-bitrate ones): none seen"""))
        assertTrue(p.report, p.report.contains("Nothing wrong for YouTube Premium Lite"))
        assertTrue(p.report, p.report.contains("ads in the answer: yes (START, END)"))
        assertTrue(p.report, p.report.contains("login flags in the answer: logged_in=1"))
        assertTrue(p.ok)
        assertFalse(p.premium)
        assertFalse(Account.premium)
        // all three normal videos were asked: one without ads of its own is no proof
        assertEquals(listOf(music) + normal, asked.toList())
    }

    @Test fun full_premium_has_no_ads_on_music_either_and_its_own_formats() {
        answers[music] = answer(plainLabels + "1080p Premium")
        normal.forEach { answers[it] = answer(plainLabels + "1080p Premium") }
        val p = runBlocking { Account.probe() }
        assertTrue(p.report, p.report.contains("Ads: none on normal videos or on music: how YouTube Premium behaves"))
        assertTrue(p.report, p.report.contains("""Premium formats ("1080p Premium", the higher-bitrate ones): 1080p Premium"""))
        assertFalse(p.report, p.report.contains("Nothing wrong for YouTube Premium Lite"))
        assertTrue(p.premium)
        // what the check saw is kept: "auto" plays with the account from now on
        assertTrue(Account.premium)
    }

    @Test fun no_membership_has_ads_on_a_normal_video_and_the_asking_stops_there() {
        answers[music] = answer(plainLabels, ads = listOf("START"))
        answers[normal[0]] = answer(plainLabels, ads = listOf("START", "MILLISECONDS"))
        val p = runBlocking { Account.probe() }
        assertTrue(p.report, p.report.contains("Ads: ads on a normal video too: YouTube does not treat this sign-in as ad-free"))
        assertEquals(listOf(music, normal[0]), asked.toList())
        assertFalse(p.premium)
    }

    @Test fun a_video_that_does_not_answer_is_said_so_and_the_next_one_is_tried() {
        // the first music video is not there: the second is asked; the normal ones answer
        answers["9bZkp7q19f0"] = answer(plainLabels, ads = listOf("START"))
        normal.forEach { answers[it] = answer(plainLabels) }
        val p = runBlocking { Account.probe() }
        assertTrue(p.report, p.report.contains("Video $music (music): "))
        assertTrue(p.report, p.report.contains("Video 9bZkp7q19f0 (music): OK"))
        assertTrue(p.report, p.report.contains("Ads: none on normal videos, still on music"))
        assertEquals(listOf(music, "9bZkp7q19f0") + normal, asked.toList())
    }

    @Test fun nothing_answering_is_told_not_guessed() {
        val p = runBlocking { Account.probe() }
        assertTrue(p.report, p.report.contains("Ads: could not tell (no answer about a normal video)"))
        assertFalse(p.ok)
        assertFalse(p.premium)
    }

    @Test fun the_account_facts_come_before_the_link_solver_has_read_its_script() {
        val solver = GatedSolver()
        Cipher.resetForTest(solver)
        answers[music] = answer(plainLabels, ads = listOf("START"))
        normal.forEach { answers[it] = answer(plainLabels) }
        val partials = CopyOnWriteArrayList<String>()
        runBlocking {
            val job = async { Account.probe(extra = { "DEVICE FACTS" }, onPartial = { partials += it }) }
            withTimeout(15_000) { while (partials.isEmpty()) delay(10) }
            // the solver is still being waited for: the page already has what the account gets
            assertFalse(solver.loaded)
            assertFalse(job.isCompleted)
            val partial = partials.first()
            assertTrue(partial, partial.contains("Ads: none on normal videos, still on music"))
            assertTrue(partial, partial.contains("Link solver for the TV player: reading the player script"))
            assertFalse(partial, partial.contains("DEVICE FACTS"))
            solver.gate.complete(Unit)
            val p = job.await()
            assertTrue(p.report, p.report.contains("Link solver for the TV player: ready in"))
            assertTrue(p.report, p.report.contains("(Gated"))
            assertFalse(p.report, p.report.contains("reading the player script"))
            assertTrue(p.report, p.report.trimEnd().endsWith("DEVICE FACTS"))
            // a person waits for the solver meanwhile: it ran at normal priority
            assertTrue(solver.wasInteractive)
        }
        assertEquals(1, partials.size)
    }

    @Test fun the_report_holds_no_token_secret_or_cookie() {
        answers[music] = answer(plainLabels, ads = listOf("START"))
        normal.forEach { answers[it] = answer(plainLabels) }
        val p = runBlocking { Account.probe(extra = { "Device: test" }) }
        for (secret in listOf("AT-SECRET", "RT-SECRET", "SEC-SECRET", "VISITOR", "cid.apps.googleusercontent.com")) {
            assertFalse("the report holds $secret: ${p.report}", p.report.contains(secret))
        }
    }

    @Test fun the_ad_pattern_in_words() {
        assertTrue(Account.adPattern(listOf(true), emptyList()).startsWith("could not tell"))
        assertTrue(Account.adPattern(listOf(true), listOf(false, true)).startsWith("ads on a normal video too"))
        assertTrue(Account.adPattern(listOf(false), listOf(true)).startsWith("ads on a normal video too"))
        assertTrue(Account.adPattern(emptyList(), listOf(false)).startsWith("none on the normal videos (no answer about a music video"))
        assertTrue(Account.adPattern(listOf(true), listOf(false, false)).contains("Premium Lite"))
        assertTrue(Account.adPattern(listOf(false), listOf(false)).endsWith("how YouTube Premium behaves"))
    }
}
