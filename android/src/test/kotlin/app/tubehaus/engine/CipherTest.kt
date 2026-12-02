package app.tubehaus.engine

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
}
