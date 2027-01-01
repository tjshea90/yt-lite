package app.ytlite.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import app.ytlite.data.Store
import app.ytlite.engine.Caption
import app.ytlite.engine.Format
import app.ytlite.engine.Shelf
import app.ytlite.engine.SponsorBlock
import app.ytlite.engine.Stream
import app.ytlite.engine.Video
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okio.Path
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections

/** Small fixes after 1.20.4: looping kept by a reload, a jump while paused, the time a Short played, Shorts taken out of a channel's rows. */
@OptIn(ExperimentalCoroutinesApi::class)
class SmallFixesTest {
    private lateinit var root: File
    private val player = Player()
    private lateinit var app: AppState

    private class Player : VideoPlayer {
        override val state = MutableStateFlow(PlayerState())
        val loads = Collections.synchronizedList(ArrayList<PlayOptions>())
        val seeks = Collections.synchronizedList(ArrayList<Long>())
        override fun load(s: Stream, o: PlayOptions) { loads += o }
        override fun play() {}
        override fun pause() {}
        override fun seekTo(ms: Long) { seeks += ms }
        override fun setSpeed(x: Float) {}
        override fun setHeight(h: Int) {}
        override fun setCaptions(c: Caption?, translateTo: String?) {}
        override fun setLoop(on: Boolean) {}
        override fun stop() {}
        @Composable override fun View(modifier: Modifier) {}
    }

    @Before fun start() {
        root = Files.createTempDirectory("ytlite-small").toFile()
        File(root, "data").mkdirs()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val platform = object : Platform {
            override val name = "test"
            override val dataDir: Path get() = File(root, "data").toOkioPath()
            override val cacheDir: Path get() = File(root, "cache").toOkioPath()
            override val player: VideoPlayer = this@SmallFixesTest.player
            override fun share(title: String, url: String) = true
            override fun openExternal(url: String) {}
            override fun saveFile(name: String, mime: String, bytes: ByteArray, done: (Boolean) -> Unit) {}
            override fun openTextFile(done: (String?) -> Unit) {}
            override fun setFullscreen(on: Boolean) {}
        }
        app = AppState(platform, Store(platform.dataDir))
    }

    // the store writes a changed file 400 ms later: let that happen before the folder goes
    @After fun stop() { Dispatchers.resetMain(); Thread.sleep(600); root.deleteRecursively() }

    /** what opening a video sets, without asking YouTube for it */
    @Suppress("UNCHECKED_CAST")
    private fun <T> put(field: String, value: T) {
        val f = Playback::class.java.getDeclaredField("$field\$delegate").apply { isAccessible = true }
        (f.get(app.playback) as MutableState<T>).value = value
        Snapshot.sendApplyNotifications()
    }

    private val id = "abcdefghijk"
    private fun open() {
        val f = Format(136, "http://127.0.0.1/v", "video/mp4", "avc1.4d401f", 1280, 720, 30, contentLength = 1, indexRange = 1L..2L)
        put("video", Video(id, "one"))
        put<Stream?>("stream", Stream(id = id, title = "one", author = "a", channelId = "c", lengthSec = 100, views = 1, description = "", keywords = emptyList(), live = false, hls = null,
            video = listOf(f), audio = emptyList(), captions = emptyList(), expiresAt = Long.MAX_VALUE, client = "TEST"))
    }

    @Test fun a_change_of_quality_keeps_the_video_looping() {
        app.playback                       // made before anything plays
        open()
        app.playback.loopVideo(true)
        app.playback.settingsChanged(keepHeight = false)
        assertEquals(1, player.loads.size)
        assertTrue(player.loads.single().loop)
    }

    private fun at(ms: Long, playing: Boolean) { player.state.value = PlayerState(videoId = id, positionMs = ms, durationMs = 100_000, playing = playing) }

    private fun sponsored() {
        app.playback
        open()
        app.store.settings.update { it.copy(sponsor = true, sponsorCats = listOf("sponsor")) }
        put("segments", listOf(SponsorBlock.Segment("u", "sponsor", 20_000, 30_000)))
    }

    @Test fun a_jump_into_a_part_while_paused_stays_there_on_play() {
        sponsored()
        at(4_500, true); at(5_000, true); at(5_000, false)
        at(25_000, false); at(25_000, true); at(25_500, true)
        assertEquals(emptyList<Long>(), player.seeks.toList())
    }

    @Test fun playing_into_a_part_still_skips_it() {
        sponsored()
        at(19_000, true); at(19_500, true); at(20_000, true)
        assertEquals(listOf(30_000L), player.seeks.toList())
    }

    // ---- the time a Short played
    @Test fun a_pause_adds_nothing_and_a_seek_is_not_watching() {
        val t = PlayedTime()
        for (p in 0L..5_000L step 500) t.at(p, 20_000)
        repeat(240) { t.at(5_000, 20_000) }          // two minutes paused
        t.at(5_500, 20_000)
        assertEquals(5_500L, t.ms)
        t.at(15_000, 20_000)                          // a seek forward
        t.at(2_000, 20_000)                           // and back
        t.at(2_500, 20_000)
        assertEquals(6_000L, t.ms)
        t.reset(); assertEquals(0L, t.ms)
    }

    @Test fun a_loop_counts_the_end_and_the_new_start() {
        val t = PlayedTime()
        for (p in 0L..9_500L step 500) t.at(p, 10_000)
        t.at(200, 10_000)                             // round again
        t.at(700, 10_000)
        assertEquals(10_700L, t.ms)
    }

    // ---- "No Shorts in lists" on a channel's rows
    @Test fun a_row_of_only_shorts_goes_and_a_mixed_one_keeps_the_rest() {
        val long = Video("aaaaaaaaaaa", "long")
        val short = Video("bbbbbbbbbbb", "short", short = true)
        val got = withoutShorts(listOf(Shelf("Shorts", listOf(short)), Shelf("Videos", listOf(long, short))))
        assertEquals(listOf(Shelf("Videos", listOf(long))), got)
    }
}
