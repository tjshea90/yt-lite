package app.ytlite.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * M34 F1 against YouTube itself: a playlist is read to its end, and no further. Skipped unless `YTLITE_LIVE=1`:
 * `YTLITE_LIVE=1 ./gradlew :android:testDebugUnitTest --tests '*LivePlaylistTest*' -i`.
 */
class LivePlaylistTest {
    @Test fun a_playlist_of_more_than_100_videos_is_read_to_its_end() {
        assumeTrue("set YTLITE_LIVE=1 to talk to YouTube", System.getenv("YTLITE_LIVE") == "1")
        runBlocking {
            // about 180 videos (2026-12-22)
            val p = YouTube.playlist("PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI")
            val all = ArrayList<Item>(p.items.items)
            var next = p.items.next; var pages = 1
            while (next != null && pages < 10) { val m = YouTube.browseMore(next); all += m.items; next = m.next; pages++ }
            println("live playlist: ${p.items.items.size} on the first page, ${all.size} in $pages pages, not videos: ${all.count { it !is Video }}")
            assertTrue("${all.size}", all.size > 120)
            assertTrue(all.all { it is Video })
            // about 75 videos: one page, and the page's own token (other playlists) is not taken for more of it
            val short = YouTube.playlist("PLMC9KNkIncKtPzgY-5rmhvj7fax8fdxoj")
            println("live playlist: short one ${short.items.items.size}")
            assertTrue(short.items.items.size in 20..100)
            assertNull(short.items.next)
        }
    }
}
