package app.ytlite.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The page showed a video its player had been stopped under (the app was swiped away); where the video is loaded again, and when it is left alone. */
class ReviveTest {
    private val idle = PlayerState(videoId = "abcdefghijk", idle = true)

    @Test fun an_idle_player_on_this_video_comes_back_where_it_stood() {
        assertEquals(95_000L, Playback.reviveStart("abcdefghijk", true, idle.copy(positionMs = 95_000), savedSec = 40, music = false))
    }

    @Test fun without_a_position_of_its_own_the_saved_one_is_used_and_none_means_the_start() {
        assertEquals(40_000L, Playback.reviveStart("abcdefghijk", true, idle, savedSec = 40, music = false))
        assertEquals(0L, Playback.reviveStart("abcdefghijk", true, idle, savedSec = null, music = false))
    }

    @Test fun a_song_ignores_the_saved_position() {
        assertEquals(0L, Playback.reviveStart("abcdefghijk", true, idle, savedSec = 40, music = true))
    }

    @Test fun nothing_is_done_while_the_player_is_in_use_or_the_page_has_nothing_to_load() {
        // playing, paused or buffering players are not idle
        assertNull(Playback.reviveStart("abcdefghijk", true, idle.copy(idle = false), 40, false))
        // another video is in the player
        assertNull(Playback.reviveStart("abcdefghijk", true, idle.copy(videoId = "zzzzzzzzzzz"), 40, false))
        // nothing loaded yet, loading, failed or live: the caller says canLoad = false
        assertNull(Playback.reviveStart("abcdefghijk", false, idle, 40, false))
        // the player holds nothing (a fresh process)
        assertNull(Playback.reviveStart("abcdefghijk", true, PlayerState(), 40, false))
    }
}
