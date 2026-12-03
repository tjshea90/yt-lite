package app.ytlite.ui

import app.ytlite.engine.Vtt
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
}
