package app.ytlite.engine

import app.ytlite.ui.Offline
import app.ytlite.ui.RangeFetch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * M35 against YouTube itself: a stream downloaded in several pieces at once is byte for byte the one downloaded on one
 * connection. Skipped unless `YTLITE_LIVE=1`: `YTLITE_LIVE=1 ./gradlew :android:testDebugUnitTest --tests '*LiveDownloadTest*' -i`.
 */
class LiveDownloadTest {
    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").run { f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; update(b, 0, n) } }; digest() }

    @Test fun several_connections_give_the_same_file_as_one() {
        assumeTrue("set YTLITE_LIVE=1 to talk to YouTube", System.getenv("YTLITE_LIVE") == "1")
        val dir = Files.createTempDirectory("ytlite-live").toFile()
        val piece = RangeFetch.piece
        try {
            runBlocking {
                // Big Buck Bunny (10 minutes, open film), the smallest picture: tens of MB, enough for many pieces
                // (not the Android VR links: YouTube gives only their first 1.5 MB or so, whichever way they are asked)
                val s = YouTube.stream("aqz-KE-bpKQ", avoid = setOf("ANDROID_VR"))
                val f = Offline.pickVideo(s.video, 360)!!
                suspend fun run(name: String, size: Int): Long {
                    RangeFetch.piece = size
                    val t = System.currentTimeMillis()
                    Offline.fetch(s.id, f, File(dir, name)) {}
                    return System.currentTimeMillis() - t
                }
                // the parallel path itself reaches the end (it must not be the one-connection loop behind it doing the work)
                val alone = File(dir, "pieces.bin")
                alone.outputStream().use { sink -> assertEquals(f.contentLength, RangeFetch.append(f.url, 0, f.contentLength, sink, { false }) {}) }
                val many = run("many.mp4", piece)
                val one = run("one.mp4", Int.MAX_VALUE)          // the old way: 10 MB ranges, one connection
                println("live download ${f.contentLength / 1e6} MB (${f.height}p, ${s.client}): several $many ms, one $one ms")
                assertEquals(f.contentLength, File(dir, "many.mp4").length())
                assertArrayEquals(sha(File(dir, "one.mp4")), sha(File(dir, "many.mp4")))
                assertArrayEquals(sha(File(dir, "one.mp4")), sha(alone))
            }
        } finally { RangeFetch.piece = piece; dir.deleteRecursively() }
    }
}
