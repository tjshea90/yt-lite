package app.ytlite.cast

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Socket

/** YouTube is handed on in pieces: a later piece that does not start where the last one ended must not reach the TV. */
class CastServerPiecesTest {
    private val youtube = MockWebServer().apply { start() }

    @After fun down() {
        CastServer.forget()
        youtube.shutdown()
    }

    /** the body the cast server sends for the whole video */
    private fun body(): String {
        // (the server listens on every address: 127.0.0.1 stands for the TV)
        val own = CastServer.base("127.0.0.1")
        val url = java.net.URI(CastServer.proxy(own, youtube.url("/v").toString()))
        return Socket("127.0.0.1", url.port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().write("GET ${url.path} HTTP/1.1\r\n\r\n".toByteArray())
            s.getInputStream().readBytes().decodeToString().substringAfter("\r\n\r\n")
        }
    }

    private fun first() = MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-3/10").setBody("0123")

    @Test fun piecesInOrderAreJoined() {
        youtube.enqueue(first())
        youtube.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 4-9/10").setBody("456789"))
        assertEquals("0123456789", body())
    }

    @Test fun aLaterPieceAnsweredWith200IsNotPassedOn() {
        youtube.enqueue(first())
        youtube.enqueue(MockResponse().setResponseCode(200).setBody("0123456789"))
        // nothing after the first piece (what was still in the server's buffer is dropped with the connection)
        val got = body()
        assertTrue(got, "0123".startsWith(got))
        assertEquals(2, youtube.requestCount)
    }

    @Test fun aLaterPieceFromAnotherPlaceIsNotPassedOn() {
        youtube.enqueue(first())
        youtube.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-9/10").setBody("0123456789"))
        // nothing after the first piece (what was still in the server's buffer is dropped with the connection)
        val got = body()
        assertTrue(got, "0123".startsWith(got))
        assertEquals(2, youtube.requestCount)
    }

    @Test fun aFirstAnswerOf200IsStillTheWholeFile() {
        youtube.enqueue(MockResponse().setResponseCode(200).setBody("0123456789"))
        assertEquals("0123456789", body())
    }

    /** M39 F7: a broadcast of hours must not keep every address it ever had */
    @Test fun oldPiecesOfABroadcastAreForgottenAndNothingElse() {
        val was = CastServer.clock
        var now = 0L
        CastServer.clock = { now }
        try {
            val video = CastServer.proxy("http://x", "https://h/videoplayback/id/1")
            CastServer.proxy("http://x", "https://h/hls_playlist/index.m3u8")
            CastServer.text("http://x", "<MPD/>", "application/dash+xml", "mpd")
            for (i in 1..3000) { now += 2_000; CastServer.proxy("http://x", "https://h/videoplayback/sq/$i/file/seg.ts") }
            val (items, keys) = CastServer.held()
            assertEquals("the keys go with them", items, keys)
            assertTrue("$items", items in 303..2100)
            assertEquals("still there, by the same address", video, CastServer.proxy("http://x", "https://h/videoplayback/id/1"))
            assertEquals(items, CastServer.held().first)
            assertEquals("the newest too", items, CastServer.proxy("http://x", "https://h/videoplayback/sq/3000/file/seg.ts").let { CastServer.held().first })
        } finally { CastServer.clock = was; CastServer.forget() }
    }
}
