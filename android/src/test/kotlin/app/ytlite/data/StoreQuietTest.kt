package app.ytlite.data

import app.ytlite.engine.Video
import okio.FileSystem
import okio.Path
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** While the performance test runs ([Store.quiet]) nothing it plays or searches is remembered, as with "Pause watch history"; the setting itself is not touched. */
class StoreQuietTest {
    private lateinit var dir: Path

    @Before fun makeDir() {
        dir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "ytlite-store-quiet-${System.nanoTime()}"
        FileSystem.SYSTEM.createDirectories(dir)
    }

    // the store writes a changed file 400 ms later: let that happen before the folder goes, or it would be made again
    @After fun removeDir() { Thread.sleep(900); FileSystem.SYSTEM.deleteRecursively(dir) }

    @Test fun a_quiet_store_remembers_no_position_and_no_search() {
        val store = Store(dir)
        val v = Video("abcdefghijk", "A video")
        store.quiet = true
        assertTrue(store.noHistory)
        store.savePosition(v, 120, 600)
        store.rememberMusicSearch("a song")
        assertNull(store.position(v.id))
        assertTrue(store.lib.value.hist.isEmpty())
        assertTrue(store.music.value.searches.isEmpty())
        assertEquals("the stored setting is not the one that is on", false, store.settings.value.historyOff)

        // back to normal: remembered again
        store.quiet = false
        store.savePosition(v, 120, 600)
        store.rememberMusicSearch("a song")
        assertEquals(120L, store.position(v.id))
        assertEquals(listOf("a song"), store.music.value.searches)
        store.flush()
    }

    @Test fun paused_history_is_still_respected() {
        val store = Store(dir)
        store.settings.update { it.copy(historyOff = true) }
        assertTrue(store.noHistory)
        store.savePosition(Video("abcdefghijk", "A video"), 120, 600)
        assertNull(store.position("abcdefghijk"))
        store.flush()
    }
}
