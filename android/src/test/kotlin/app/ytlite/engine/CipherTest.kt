package app.ytlite.engine

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The script solver's bookkeeping: which solver is used, when the player script is read again, and the pause after a failure. */
class CipherTest {
    private lateinit var server: MockWebServer

    private class Fake(override val name: String, var loads: Boolean = true) : JsSolver {
        var loaded = 0
        var held = false
        var trimmed = 0
        override suspend fun load(playerJs: String): Boolean { loaded++; held = loads; return loads }
        override suspend fun solve(n: List<String>, sig: List<String>): Map<String, String>? = if (held) n.associate { "n:$it" to it.reversed() } else null
        override fun holdsPlayer() = held
        override fun trim() { trimmed++; held = false }
    }

    /** a solver that takes [ms] to read a script, as an interpreter on a small core does with a new player */
    private class Slow(val ms: Long, val fails: Boolean = false) : JsSolver {
        var loaded = 0
        @Volatile var held = false
        override suspend fun load(playerJs: String): Boolean { loaded++; delay(ms); if (fails) error("boom"); held = true; return true }
        override suspend fun solve(n: List<String>, sig: List<String>): Map<String, String>? = null
        override fun holdsPlayer() = held
    }

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
        Cipher.origin = server.url("/").toString().trimEnd('/')
    }

    @After fun tearDown() {
        Cipher.origin = "https://www.youtube.com"
        Cipher.resetForTest(null)
        Cipher.refreshAfterMs = 20_000
        runCatching { server.shutdown() }
    }

    private fun answerPlayer(id: String = "21c1f4b5") {
        server.enqueue(MockResponse().setBody("""var x="https:\/\/www.youtube.com\/s\/player\/$id\/www-widgetapi.vflset\/www-widgetapi.js";"""))
        server.enqueue(MockResponse().setBody("""(function(){var a={signatureTimestamp:20400};})()"""))
    }

    @Test fun the_chain_uses_the_first_solver_that_loads() {
        runBlocking {
            val a = Fake("A", loads = false)
            val b = Fake("B")
            val chain = SolverChain { listOf(a, b) }
            assertFalse(chain.holdsPlayer())
            assertTrue(chain.load("js"))
            assertEquals("B", chain.name)
            assertEquals(1, a.loaded)
            assertTrue(chain.holdsPlayer())
            assertEquals(mapOf("n:abc" to "cba"), chain.solve(listOf("abc"), emptyList()))
        }
    }

    @Test fun a_person_waiting_is_told_to_every_solver_of_the_chain() {
        runBlocking {
            var asked = ""
            val s = object : JsSolver {
                override suspend fun load(playerJs: String) = true
                override suspend fun solve(n: List<String>, sig: List<String>): Map<String, String>? = null
                override fun interactive(on: Boolean) { asked += if (on) "+" else "-" }
            }
            val chain = SolverChain { listOf(s) }
            chain.interactive(true)          // before the solvers are made: nothing to tell, no crash
            assertEquals("", asked)
            chain.load("js")                 // makes them
            chain.interactive(true); chain.interactive(false)
            assertEquals("+-", asked)
        }
    }

    @Test fun the_chain_with_no_working_solver_says_so() {
        runBlocking {
            val chain = SolverChain { listOf(Fake("A", loads = false), Fake("B", loads = false)) }
            assertFalse(chain.load("js"))
            assertEquals("none", chain.name)
            assertNull(chain.solve(listOf("abc"), emptyList()))
            assertFalse(chain.holdsPlayer())
        }
    }

    @Test fun the_chain_makes_its_solvers_only_when_the_first_script_comes() {
        runBlocking {
            var made = 0
            val a = Fake("A")
            val chain = SolverChain { made++; listOf(a) }
            chain.trim()
            assertEquals(0, made)
            chain.load("js")
            chain.load("js")
            assertEquals(1, made)
            chain.trim()
            assertEquals(1, a.trimmed)
            assertFalse(chain.holdsPlayer())
        }
    }

    @Test fun the_script_is_read_once_and_again_after_the_solver_gave_its_memory_back() {
        runBlocking {
            val f = Fake("A")
            Cipher.resetForTest(f)
            answerPlayer()
            assertEquals(20400, Cipher.ready())
            assertEquals(2, server.requestCount)
            // still held: nothing is asked again
            assertEquals(20400, Cipher.ready())
            assertEquals(2, server.requestCount)
            assertEquals(1, f.loaded)
            // the solver let go of it (idle, or the system needed the memory): the script is fetched and loaded again
            f.trim()
            answerPlayer()
            assertEquals(20400, Cipher.ready())
            assertEquals(4, server.requestCount)
            assertEquals(2, f.loaded)
        }
    }

    @Test fun a_solver_that_cannot_load_is_not_asked_for_every_video() {
        runBlocking {
            val f = Fake("A", loads = false)
            Cipher.resetForTest(f)
            answerPlayer()
            assertNull(Cipher.ready())
            assertEquals(1, f.loaded)
            val seen = server.requestCount
            // a moment later: no download, no second try (an interpreter reading a 3 MB script for a minute, per video, would be worse than no TV client)
            assertNull(Cipher.ready())
            assertNull(Cipher.ready())
            assertEquals(1, f.loaded)
            assertEquals(seen, server.requestCount)
        }
    }

    @Test fun no_solver_means_no_script() {
        runBlocking {
            Cipher.resetForTest(null)
            assertFalse(Cipher.available)
            assertNull(Cipher.ready())
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun a_play_does_not_wait_for_a_cold_solver_which_keeps_reading_in_the_background() {
        runBlocking {
            val f = Slow(700)
            Cipher.resetForTest(f)
            answerPlayer()
            val t0 = System.nanoTime()
            assertNull(Cipher.readyWithin(100))
            assertTrue("gave up at once, not after the load", (System.nanoTime() - t0) / 1_000_000 < 500)
            // the read goes on: asked again it is the same job (one download, one load), and it is ready when that ends
            assertEquals(20400, Cipher.readyWithin(5_000))
            assertEquals(1, f.loaded)
            assertEquals(2, server.requestCount)
            // from then on it is at once
            assertEquals(20400, Cipher.readyWithin(50))
            assertEquals(1, f.loaded)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun a_warm_solver_answers_within_the_wait_and_none_means_no_wait_at_all() {
        runBlocking {
            val f = Fake("A")
            Cipher.resetForTest(f)
            answerPlayer()
            assertEquals(20400, Cipher.readyWithin(2_000))
            assertEquals(1, f.loaded)
            Cipher.resetForTest(null)
            assertNull(Cipher.readyWithin(2_000))
        }
    }

    @Test fun the_timestamp_alone_does_not_make_the_solver_read_the_script() {
        runBlocking {
            val f = Fake("A")
            Cipher.resetForTest(f)
            answerPlayer()
            assertEquals(20400, Cipher.timestamp())
            assertEquals(0, f.loaded)
            assertEquals(2, server.requestCount)
            // kept: not downloaded again
            assertEquals(20400, Cipher.timestamp())
            assertEquals(2, server.requestCount)
            // the solver's own read is the usual one, later
            answerPlayer()
            assertEquals(20400, Cipher.ready())
            assertEquals(1, f.loaded)
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun no_solver_means_no_timestamp_and_no_download() {
        runBlocking {
            Cipher.resetForTest(null)
            assertNull(Cipher.timestamp())
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun the_timestamp_is_there_while_a_cold_read_is_still_going_on() {
        runBlocking {
            // the same two answers whichever asks first: the cold read and the timestamp ask at the same time
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.path!!.startsWith("/iframe_api")) MockResponse().setBody("""var x="https:\/\/www.youtube.com\/s\/player\/21c1f4b5\/www-widgetapi.vflset\/www-widgetapi.js";""")
                    else MockResponse().setBody("""(function(){var a={signatureTimestamp:20400};})()""")
            }
            val f = Slow(1_500)
            Cipher.resetForTest(f)
            assertNull(Cipher.readyWithin(200))          // the cold read goes on in its own job, holding the script lock
            val t0 = System.nanoTime()
            assertEquals(20400, Cipher.timestamp())
            assertTrue("waited for the read", (System.nanoTime() - t0) / 1_000_000 < 1_000)
            assertEquals(20400, Cipher.readyWithin(8_000))
            assertEquals(1, f.loaded)
        }
    }

    @Test fun a_solver_that_throws_is_no_crash_and_is_asked_again_by_the_next_play() {
        runBlocking {
            val f = Slow(10, fails = true)
            Cipher.resetForTest(f)
            answerPlayer()
            assertNull(Cipher.readyWithin(2_000))
            answerPlayer()
            assertNull(Cipher.readyWithin(2_000))
            assertEquals(2, f.loaded)
        }
    }
    // M32 F18: a new player whose script could not be had is tried again in 5 minutes, not in 6 hours; the old script meanwhile
    @Test fun a_failed_refresh_is_tried_again_soon_and_the_old_script_serves_meanwhile() {
        runBlocking {
            val f = Fake("A")
            Cipher.resetForTest(f)
            answerPlayer("aaaaaaaa")
            assertEquals(20400, Cipher.ready())
            // six hours on, YouTube has a new player and its script cannot be had (both paths 404)
            Cipher.ageCheckForTest(6 * 3600L + 1)
            server.enqueue(MockResponse().setBody("""var x="https:\/\/www.youtube.com\/s\/player\/bbbbbbbb\/www-widgetapi.vflset\/www-widgetapi.js";"""))
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(404))
            assertEquals("the old script still works", 20400, Cipher.ready())
            val asked = server.requestCount
            // a minute later: not asked again yet
            Cipher.ageCheckForTest(60)
            assertEquals(20400, Cipher.ready())
            assertEquals(asked, server.requestCount)
            // five minutes on: asked again, and the new player is read
            Cipher.ageCheckForTest(300)
            server.enqueue(MockResponse().setBody("""var x="https:\/\/www.youtube.com\/s\/player\/bbbbbbbb\/www-widgetapi.vflset\/www-widgetapi.js";"""))
            server.enqueue(MockResponse().setBody("""(function(){var a={signatureTimestamp:20500};})()"""))
            assertEquals(20500, Cipher.ready())
            assertEquals(2, f.loaded)
        }
    }

    // ------------------------------------------------------------------ M37: the player kept from before

    /** keeps what it loaded, as QuickSolver does in its folder; a script it has not seen takes [ms] */
    private class Keeping(var kept: KeptPlayer?, val ms: Long = 0, var reads: Boolean = true, var keptLoads: Boolean = true, val says: (String) -> String? = { "N$it" }) : JsSolver {
        var scripts = 0; var copies = 0
        @Volatile var held = false
        override suspend fun load(playerJs: String): Boolean { delay(ms); scripts++; held = reads; return reads }
        override suspend fun solve(n: List<String>, sig: List<String>): Map<String, String>? = n.mapNotNull { c -> says(c)?.let { "n:$c" to it } }.toMap()
        override fun holdsPlayer() = held
        override suspend fun kept() = kept
        override suspend fun loadKept(): Boolean { copies++; held = keptLoads; return keptLoads }
        override suspend fun remember(player: KeptPlayer) { kept = player }
    }

    /** YouTube serves player [id] with timestamp [sts] */
    private fun serve(id: String, sts: Int) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path!!.startsWith("/iframe_api")) MockResponse().setBody("""var x="https:\/\/www.youtube.com\/s\/player\/$id\/www-widgetapi.vflset\/www-widgetapi.js";""")
                else MockResponse().setBody("""(function(){var a={signatureTimestamp:$sts};})()""")
        }
    }

    private fun nowS() = System.currentTimeMillis() / 1000
    private fun daysAgo(d: Int) = nowS() - d * 86400L

    @Test fun a_kept_player_is_used_at_once_and_a_newer_one_is_read_afterwards() {
        runBlocking {
            serve("bbbbbbbb", 20500)
            val f = Keeping(KeptPlayer("aaaaaaaa", 20400, daysAgo(2)))
            Cipher.resetForTest(f)
            Cipher.refreshAfterMs = 300
            var soon = 0
            assertEquals("the kept one", 20400, Cipher.ready { soon = it })
            assertEquals(20400, soon)
            assertEquals("nothing asked of YouTube", 0, server.requestCount)
            assertEquals(1, f.copies); assertEquals(0, f.scripts)
            assertTrue(Cipher.unsure)
            // asked again meanwhile: the same one, not loaded again
            assertEquals(20400, Cipher.ready())
            assertEquals(1, f.copies)
            for (i in 0 until 100) { if (f.scripts > 0 && !Cipher.unsure) break; delay(50) }
            assertEquals("the new one, when it was read", 20500, Cipher.ready())
            assertEquals(1, f.scripts)
            assertFalse(Cipher.unsure)
            assertEquals("bbbbbbbb", f.kept!!.id); assertEquals(20500, f.kept!!.sts)
            assertTrue(nowS() - f.kept!!.currentAt < 60)
        }
    }

    @Test fun a_kept_player_that_is_still_youtubes_is_only_confirmed() {
        runBlocking {
            serve("aaaaaaaa", 20400)
            val f = Keeping(KeptPlayer("aaaaaaaa", 20400, daysAgo(2)))
            Cipher.resetForTest(f)
            assertEquals(20400, Cipher.ready())
            assertFalse("no other player", Cipher.refresh())
            assertFalse(Cipher.unsure)
            assertEquals("its id was asked for, not the script", 1, server.requestCount)
            assertEquals(0, f.scripts)
            assertTrue(nowS() - f.kept!!.currentAt < 60)
            // for hours nothing more is asked
            assertEquals(20400, Cipher.ready())
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun a_player_kept_too_long_ago_or_that_does_not_load_goes_the_long_way() {
        runBlocking {
            serve("bbbbbbbb", 20500)
            for (f in listOf(Keeping(KeptPlayer("aaaaaaaa", 20400, daysAgo(8))), Keeping(KeptPlayer("aaaaaaaa", 20400, nowS() + 9999)), Keeping(null),
                Keeping(KeptPlayer("aaaaaaaa", 20400, daysAgo(1)), keptLoads = false))) {
                Cipher.resetForTest(f)
                val told = ArrayList<Int>()
                assertEquals(20500, Cipher.ready { told += it })
                assertEquals("told the right one last", 20500, told.last())
                assertEquals(1, f.scripts)
                assertFalse(Cipher.unsure)
                assertEquals("bbbbbbbb", f.kept!!.id)
            }
        }
    }

    @Test fun a_newer_player_that_cannot_be_read_leaves_the_kept_one_and_is_not_tried_again_at_once() {
        runBlocking {
            serve("bbbbbbbb", 20500)
            val f = Keeping(KeptPlayer("aaaaaaaa", 20400, daysAgo(2)), reads = false)
            Cipher.resetForTest(f)
            Cipher.refreshAfterMs = 100
            assertEquals(20400, Cipher.ready())
            assertFalse(Cipher.refresh())
            assertEquals(1, f.scripts)
            // the solver lost its player over it: the kept one is loaded again, and the bad one left alone
            assertEquals(20400, Cipher.ready())
            assertEquals(2, f.copies)
            delay(400)
            assertFalse(Cipher.refresh())
            assertEquals(1, f.scripts)
        }
    }

    @Test fun a_newer_player_that_loads_but_answers_nothing_leaves_the_kept_one() {
        runBlocking {
            serve("bbbbbbbb", 20500)
            for (says in listOf<(String) -> String?>({ null }, { it }, { "enhanced_except_xyz_$it" })) {
                val f = Keeping(KeptPlayer("aaaaaaaa", 20400, daysAgo(2)), says = says)
                Cipher.resetForTest(f)
                assertEquals(20400, Cipher.ready())
                val with = Cipher.loaded
                assertFalse("nothing better to ask with", Cipher.renewed(with))
                assertEquals(1, f.scripts)
                assertEquals("aaaaaaaa", f.kept!!.id)
                assertEquals(20400, Cipher.ready())
                assertEquals("the kept one again", 2, f.copies)
                assertTrue(Cipher.unsure)
            }
        }
    }

    @Test fun a_newer_player_is_read_again_with_the_next_video_when_the_tablet_took_the_memory_back_meanwhile() {
        runBlocking {
            serve("bbbbbbbb", 20500)
            val f = Keeping(KeptPlayer("aaaaaaaa", 20400, daysAgo(2)))
            var short = true
            // (Android asks for memory while the script is read: it is given back as soon as that is done)
            Cipher.resetForTest(object : JsSolver by f {
                override suspend fun load(playerJs: String): Boolean = f.load(playerJs).also { if (short) f.held = false }
                override suspend fun solve(n: List<String>, sig: List<String>) = if (f.held) f.solve(n, sig) else null
            })
            assertEquals(20400, Cipher.ready())
            assertFalse(Cipher.refresh())
            assertEquals(20400, Cipher.ready())
            assertEquals("aaaaaaaa", f.kept!!.id)
            short = false
            assertTrue(Cipher.refresh())
            assertEquals(20500, Cipher.ready())
            // given back before the look: nothing is fetched for a solver that is not there
            Cipher.resetForTest(f); f.kept = KeptPlayer("aaaaaaaa", 20400, daysAgo(2))
            assertEquals(20400, Cipher.ready())
            f.held = false
            val asked = server.requestCount
            assertFalse(Cipher.refresh())
            assertEquals(asked, server.requestCount)
        }
    }

    @Test fun a_newer_player_waits_until_no_video_has_asked_for_a_while() {
        runBlocking {
            serve("bbbbbbbb", 20500)
            val f = Keeping(KeptPlayer("aaaaaaaa", 20400, daysAgo(2)))
            Cipher.resetForTest(f)
            Cipher.refreshAfterMs = 600
            for (i in 1..5) { assertEquals(20400, Cipher.ready()); delay(300) }
            assertEquals("not between two videos", 0, f.scripts)
            for (i in 0 until 100) { if (f.scripts > 0 && !Cipher.unsure) break; delay(50) }
            assertEquals(20500, Cipher.ready())
            assertEquals(1, f.scripts)
        }
    }

    @Test fun a_newer_player_that_is_too_much_for_the_tablet_is_no_crash() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        val crashed = java.util.concurrent.atomic.AtomicReference<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashed.set(e) }
        try {
            runBlocking {
                serve("bbbbbbbb", 20500)
                val f = Keeping(KeptPlayer("aaaaaaaa", 20400, daysAgo(2)))
                var tries = 0
                Cipher.resetForTest(object : JsSolver by f { override suspend fun load(playerJs: String): Boolean { tries++; f.held = false; throw OutOfMemoryError("test") } })
                Cipher.refreshAfterMs = 50
                assertEquals(20400, Cipher.ready())
                for (i in 0 until 100) { if (tries > 0) break; delay(20) }
                delay(100)
                assertEquals(1, tries)
                assertEquals("the kept one goes on", 20400, Cipher.ready())
            }
            assertNull(crashed.get())
        } finally { Thread.setDefaultUncaughtExceptionHandler(before) }
    }

    @Test fun without_an_answer_the_kept_player_goes_on() {
        runBlocking {
            server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(500) }
            val f = Keeping(KeptPlayer("aaaaaaaa", 20400, daysAgo(2)))
            Cipher.resetForTest(f)
            assertEquals(20400, Cipher.ready())
            assertFalse(Cipher.refresh())
            assertTrue("not known yet", Cipher.unsure)
            assertEquals(20400, Cipher.ready())
            assertEquals(1, f.copies)
        }
    }

    @Test fun six_hours_on_a_loaded_player_is_used_while_it_is_checked() {
        runBlocking {
            serve("aaaaaaaa", 20400)
            val f = Keeping(null)
            Cipher.resetForTest(f)
            assertEquals(20400, Cipher.ready())
            assertFalse(Cipher.unsure)
            serve("bbbbbbbb", 20500)
            Cipher.ageCheckForTest(6 * 3600L + 1)
            val asked = server.requestCount
            assertEquals("no wait for the new one", 20400, Cipher.ready())
            assertEquals(asked, server.requestCount)
            assertEquals(0, f.copies)
            assertTrue(Cipher.refresh())
            assertEquals(20500, Cipher.ready())
        }
    }

    @Test fun the_chain_keeps_only_through_its_first_solver() {
        runBlocking {
            val a = Keeping(KeptPlayer("aaaaaaaa", 20400, 1)); val b = Keeping(KeptPlayer("cccccccc", 1, 1))
            assertEquals("aaaaaaaa", SolverChain { listOf(a, b) }.kept()!!.id)
            val chain = SolverChain { listOf(a, b) }
            assertTrue(chain.loadKept()); assertTrue(chain.holdsPlayer())
            chain.remember(KeptPlayer("dddddddd", 2, 2)); assertEquals("dddddddd", a.kept!!.id); assertEquals("cccccccc", b.kept!!.id)
            assertNull("a browser engine reads the script itself", SolverChain { listOf(Fake("A"), b) }.kept())
        }
    }
}
