package app.ytlite.engine

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Most viewed": the Popular chip of a channel tab, and the local sort by view count. */
class ViewSortTest {
    private fun json(s: String) = Json.parseToJsonElement(s)

    @Test fun finds_the_popular_chip_in_the_older_shape() {
        val root = json("""{"header":{"feedFilterChipBarRenderer":{"contents":[
            {"chipCloudChipRenderer":{"text":{"simpleText":"Latest"},"navigationEndpoint":{"continuationCommand":{"token":"L"}}}},
            {"chipCloudChipRenderer":{"text":{"simpleText":"Popular"},"navigationEndpoint":{"continuationCommand":{"token":"P"}}}},
            {"chipCloudChipRenderer":{"text":{"simpleText":"Oldest"},"navigationEndpoint":{"continuationCommand":{"token":"O"}}}}]}}}""")
        assertEquals("P", popularToken(root))
    }

    @Test fun finds_the_popular_chip_in_the_newer_shape() {
        val root = json("""{"chipBarViewModel":{"chips":[
            {"chipViewModel":{"text":"Latest","tapCommand":{"innertubeCommand":{"continuationCommand":{"token":"L"}}}}},
            {"chipViewModel":{"text":"Popular","tapCommand":{"innertubeCommand":{"continuationCommand":{"token":"P2"}}}}},
            {"chipViewModel":{"text":"Oldest","tapCommand":{"innertubeCommand":{"continuationCommand":{"token":"O"}}}}}]}}""")
        assertEquals("P2", popularToken(root))
    }

    @Test fun three_unnamed_chips_take_the_middle_one_and_none_gives_null() {
        val three = json("""{"a":[{"chipViewModel":{"text":"x","c":{"continuationCommand":{"token":"1"}}}},
            {"chipViewModel":{"text":"y","c":{"continuationCommand":{"token":"2"}}}},
            {"chipViewModel":{"text":"z","c":{"continuationCommand":{"token":"3"}}}}]}""")
        assertEquals("2", popularToken(three))
        assertNull(popularToken(json("""{"contents":[]}""")))
        assertNull(popularToken(null))
    }

    @Test fun sorts_videos_by_views_unknown_counts_next_and_other_items_last() {
        val ch = Channel(id = "c", name = "c")
        val a = Video("a", "a", views = 10)
        val b = Video("b", "b", views = 5_000)
        val u = Video("u", "u")
        val z = Video("z", "z", viewsText = "No views")
        val out = sortByViews(listOf<Item>(ch, a, u, b, z))
        assertEquals(listOf("b", "a", "z", "u", "c"), out.map { it.id })
    }
}
