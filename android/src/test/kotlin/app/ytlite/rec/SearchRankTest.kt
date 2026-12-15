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
        assertEquals(0.0, SearchRank.match(setOf("car"), Video("d", "Card tricks")), 0.0)
        assertEquals(1.0, SearchRank.match(setOf("cook"), Video("e", "Cooking for one")), 1e-9)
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

    @Test fun a_channel_keeps_its_place_and_a_late_relevance_place_alone_is_not_relevant() {
        val byViews = Page<Item>(listOf(Channel("ch", "Chess Club"), Video("hit", "Top 10 goals", views = 50_000_000),
            Video("c1", "Chess openings for beginners", views = 100_000)))
        val rel = Page<Item>(List(10) { Video("r$it", "Chess openings part $it", views = 1_000L * (it + 1)) } +
            Video("late", "Funny dog video", views = 90_000_000))
        val ids = SearchRank.popularRelevant("chess openings", byViews, rel).items.map { it.id }
        assertEquals("ch", ids.first())
        assertTrue(ids.indexOf("late") > ids.indexOf("r0") && ids.indexOf("hit") > ids.indexOf("c1"))
    }

    @Test fun without_a_relevance_page_the_view_count_page_is_still_sorted_by_match() {
        val byViews = Page<Item>(listOf(Video("x", "Unrelated", views = 10_000_000), Video("y", "Chess openings", views = 1_000)))
        assertEquals(listOf("y", "x"), SearchRank.popularRelevant("chess openings", byViews, null).items.map { it.id })
    }
}
