package app.ytlite.rec

import app.ytlite.engine.ScrollGate
import app.ytlite.engine.Video
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The lengths the subscription feed lacks (Lengths.kt): asked per channel, in the coroutine of the card that shows the video. No network: the lookup is replaced. */
class LengthsTest {
    @Before @After fun clean() { Lengths.reset(); ScrollGate.reset() }

    private fun video(id: String, channel: String) = Video(id = id, title = id, channelId = channel)

    @Test fun the_cards_of_a_channel_share_one_request_and_the_lengths_are_kept() = runBlocking<Unit> {
        var asks = 0
        Lengths.lookup = { asks++; mapOf("a1" to 61, "a2" to 125) }
        listOf(video("a1", "ch"), video("a2", "ch")).map { async { Lengths.want(it) } }.awaitAll()
        assertEquals(1, asks)
        assertEquals(61, Lengths.of(video("a1", "ch")))
        assertEquals(125, Lengths.of(video("a2", "ch")))
        // once per channel and run: a later card of this channel (its video not in the answer) does not ask again
        Lengths.want(video("a3", "ch"))
        assertEquals(1, asks)
        assertEquals(0, Lengths.of(video("a3", "ch")))
    }

    @Test fun a_channel_that_could_not_be_read_is_not_asked_again_by_every_card() = runBlocking<Unit> {
        var asks = 0
        Lengths.lookup = { asks++; null }
        Lengths.want(video("a", "ch")); Lengths.want(video("b", "ch"))
        assertEquals(1, asks)
    }

    @Test fun a_video_that_needs_no_lookup_asks_nothing() = runBlocking<Unit> {
        var asks = 0
        Lengths.lookup = { asks++; null }
        Lengths.want(Video("a", "t", channelId = "ch", lengthSec = 5))
        Lengths.want(Video("b", "t", channelId = "ch", live = true))
        Lengths.want(Video("c", "t", channelId = "ch", short = true))
        Lengths.want(Video("d", "t"))
        assertEquals(0, asks)
    }

    @Test fun the_card_that_asked_going_away_hands_the_request_to_the_next_card_of_its_channel() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        var asks = 0
        Lengths.lookup = { asks++; if (asks == 1) { started.complete(Unit); never.await() }; mapOf("b" to 200) }
        val first = launch { Lengths.want(video("a", "ch")) }
        withTimeout(5000) { started.await() }
        val second = launch { Lengths.want(video("b", "ch")) }
        delay(100)                      // the second card is waiting for the first one's answer
        first.cancelAndJoin()           // the first card was scrolled away while its request was on its way
        withTimeout(5000) { second.join() }
        assertEquals(2, asks)
        assertEquals(200, Lengths.of(video("b", "ch")))
    }

    @Test fun a_card_scrolled_away_while_a_list_moves_asks_nothing_and_the_ones_that_stay_ask_when_it_stops() = runBlocking<Unit> {
        ScrollGate.quietMs = 30
        ScrollGate.maxWaitMs = 20_000
        var asks = 0
        Lengths.lookup = { asks++; mapOf("a" to 61) }
        ScrollGate.begin()
        val gone = launch { Lengths.want(video("a", "gone")) }
        val stays = launch { Lengths.want(video("b", "stays")) }
        delay(150)
        assertEquals("nothing is asked while a list moves", 0, asks)
        gone.cancelAndJoin()
        ScrollGate.end()
        withTimeout(5000) { stays.join() }
        assertEquals("only the card that stayed asked", 1, asks)
        // the channel of the card that went away was never asked: its next card does
        Lengths.want(video("a", "gone"))
        assertEquals(2, asks)
    }
}
