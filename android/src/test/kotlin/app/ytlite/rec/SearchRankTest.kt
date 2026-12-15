package app.ytlite.rec

import app.ytlite.engine.Channel
import app.ytlite.engine.Item
import app.ytlite.engine.Page
import app.ytlite.engine.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Most viewed" in search keeps popular videos that are on topic first; Home reads the same match against your searches. */
class SearchRankTest {
    @Test fun the_share_of_search_words_in_title_or_channel_with_word_endings() {
        val q = SearchRank.words("best electric cars 2026")
        assertEquals(setOf("electric", "cars"), q)
        assertEquals(1.0, SearchRank.match(q, Video("a", "Electric car review", author = "Auto")), 1e-9)
        assertEquals(0.5, SearchRank.match(q, Video("b", "Cars of the year")), 1e-9)
        assertEquals(0.0, SearchRank.match(q, Video("c", "Funny cats")), 0.0)
        // only everyday words: they count after all
        assertEquals(setOf("how", "to"), SearchRank.words("how to"))
    }

    @Test fun popular_off_topic_videos_come_after_relevant_ones() {
        val byViews = Page<Item>(listOf(
            Video("viral", "Biggest song of the year", views = 900_000_000),
            Video("ev1", "Electric cars explained", views = 5_000_000),
            Video("ev2", "My electric car after 1 year", views = 800_000),
        ), next = "NEXT")
        val byRelevance = Page<Item>(listOf(
            Video("ev3", "Tesla Model 3 long term review", views = 2_000_000),   // no search word, but YouTube's first pick
            Channel("ch", "Electric Car Channel"),
            Video("ev1", "Electric cars explained", views = 5_000_000),
        ))
        val out = SearchRank.popularRelevant("electric cars", byViews, byRelevance)
        assertEquals(listOf("ev1", "ev3", "ev2", "viral", "ch"), out.items.map { it.id })
        assertEquals("NEXT", out.next)
        assertTrue(out.items.distinctBy { it.id }.size == out.items.size)
    }

    @Test fun without_a_relevance_page_the_view_count_page_is_still_sorted_by_match() {
        val byViews = Page<Item>(listOf(Video("x", "Unrelated", views = 10_000_000), Video("y", "Chess openings", views = 1_000)))
        assertEquals(listOf("y", "x"), SearchRank.popularRelevant("chess openings", byViews, null).items.map { it.id })
    }
}
