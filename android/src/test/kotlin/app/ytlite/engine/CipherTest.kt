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
}
