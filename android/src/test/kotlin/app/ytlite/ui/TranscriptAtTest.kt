package app.ytlite.ui

import app.ytlite.engine.Vtt
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The captions of a video as transcript lines ([transcriptAt]), asked for from composition effects, i.e. on the main thread. The performance
 * test's report of 1.5.0 caught the cutting of a track running on the UI thread while a video opened (about a fifth of its busy time):
 * the text may come in however it likes, the cutting must not happen on the caller's thread.
 */
class TranscriptAtTest {
    private val sample = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nhello\n\n00:00:02.000 --> 00:00:03.000\nworld\n"

    @Test fun the_text_is_cut_into_lines_on_a_worker_thread_not_the_callers() = runBlocking {
        val caller = Thread.currentThread()
        var parsedOn: Thread? = null
        val url = "test://parsed-elsewhere"
        val lines = transcriptAt(url, fetch = { sample }, parse = { parsedOn = Thread.currentThread(); Vtt.lines(it) })
        transcripts.remove(url)
        assertNotNull(lines)
        assertEquals(listOf("hello", "world"), lines!!.map { it.text })
        assertNotNull(parsedOn)
        assertNotSame("the lines were cut on the thread that asked", caller, parsedOn)
    }

    @Test fun a_second_ask_is_answered_from_what_is_kept_without_fetching() = runBlocking {
        val url = "test://kept"
        val first = transcriptAt(url, fetch = { sample })
        var fetched = false
        val second = transcriptAt(url, fetch = { fetched = true; "" })
        transcripts.remove(url)
        assertNotNull(first)
        assertSame(first, second)
        assertEquals("a transcript that is kept is not fetched again", false, fetched)
    }

    @Test fun a_failed_fetch_or_parse_gives_null_and_keeps_nothing() = runBlocking {
        val a = "test://no-network"
        val b = "test://bad-text"
        assertNull(transcriptAt(a, fetch = { throw java.io.IOException("offline") }))
        assertNull(transcriptAt(b, fetch = { sample }, parse = { throw IllegalStateException("unreadable") }))
        assertEquals(false, transcripts.containsKey(a))
        assertEquals(false, transcripts.containsKey(b))
    }

    @Test fun a_clean_text_gives_the_same_lines_without_being_cleaned_again() {
        val rolling = "WEBVTT\n\n00:00:01.000 --> 00:00:03.000 align:start\n \nso <c>here</c>\n\n00:00:03.000 --> 00:00:05.000\nso here\nwe go\n\n00:00:05.000 --> 00:00:07.000\nwe go\nagain\n"
        val clean = Vtt.clean(rolling)
        assertEquals(listOf("so here", "we go", "again"), Vtt.linesOf(clean).map { it.text })
        assertEquals(Vtt.lines(rolling), Vtt.linesOf(clean))
    }

    @Test fun a_page_that_went_is_no_failure() = runBlocking {
        val thrown = runCatching { transcriptAt("test://gone", fetch = { throw kotlinx.coroutines.CancellationException("gone") }) }.exceptionOrNull()
        assertEquals(true, thrown is kotlinx.coroutines.CancellationException)
    }

    @Test fun the_card_waits_until_the_picture_has_enough_ahead() = runBlocking {
        val st = kotlinx.coroutines.flow.MutableStateFlow(PlayerState(videoId = "v", durationMs = 600_000, bufferedMs = 4_000))
        val w = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { lineFree(st, "v") }
        kotlinx.coroutines.delay(150); assertEquals(true, w.isActive)
        st.value = st.value.copy(bufferedMs = 16_000)
        kotlinx.coroutines.withTimeout(2_000) { w.join() }
        st.value = PlayerState(videoId = "v", durationMs = 8_000, bufferedMs = 7_900)
        kotlinx.coroutines.withTimeout(2_000) { lineFree(st, "v") }
    }
}
