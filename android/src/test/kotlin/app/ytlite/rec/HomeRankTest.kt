package app.ytlite.rec

import app.ytlite.data.Meta
import app.ytlite.data.Shown
import app.ytlite.engine.Video
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of Home's ranking that keep it from showing the same page: stored showings, popularity, kinds of video. */
class HomeRankTest {
    private val now = 1_800_000_000L

    @Test fun a_showing_fades_by_half_every_36_hours() {
        val s = Shown(2.0, now)
        assertEquals(2.0, Shows.count(s, now), 1e-9)
        assertEquals(1.0, Shows.count(s, now + 36 * 3600), 1e-9)
        assertEquals(0.0, Shows.count(null, now), 0.0)
    }

    @Test fun showings_add_up_once_per_two_hours_and_keep_only_the_newest() {
        var m = Shows.add(emptyMap(), listOf("a", "a", "b"), now)
        assertEquals(1.0, m["a"]!!.n, 1e-9)
        // again within two hours: not counted twice
        m = Shows.add(m, listOf("a"), now + 600)
        assertEquals(1.0, m["a"]!!.n, 1e-9)
        m = Shows.add(m, listOf("a"), now + Shows.ONCE_PER)
        assertEquals(1.0 + Math.pow(0.5, Shows.ONCE_PER / Shows.HALF_LIFE), m["a"]!!.n, 1e-9)
        val many = (0 until Shows.KEEP + 50).associate { "v$it" to Shown(1.0, now - it) }
        val kept = Shows.add(many, listOf("new"), now)
        assertEquals(Shows.KEEP, kept.size)
        assertTrue("new" in kept && "v0" in kept && "v${Shows.KEEP + 49}" !in kept)
    }

    @Test fun more_views_score_higher_and_a_fast_new_upload_counts_like_a_hit() {
        val small = Pop.score(Video("s", "s", views = 2_000), now)
        val mid = Pop.score(Video("m", "m", views = 500_000), now)
        val hit = Pop.score(Video("h", "h", views = 20_000_000), now)
        assertTrue(small < mid && mid < hit)
        assertEquals(1.0, hit, 1e-9)
        // two days old with 700 thousand views (350 thousand a day): as good as a ten-million hit
        val fresh = Pop.score(Video("f", "f", views = 700_000, publishedAt = now - 2 * 86400), now)
        assertEquals(1.0, fresh, 1e-6)
        assertEquals(0.0, Pop.score(Video("u", "u"), now), 0.0)
    }

    @Test fun kinds_are_shares_of_what_was_watched_weighed_by_how_much() {
        assertNull(Kinds.shares(List(5) { Meta("x$it", len = 100) }, emptyMap()))
        val hist = List(20) { Meta("s$it", len = 200) } + List(10) { Meta("short$it", len = 50) } + List(20) { Meta("l$it", len = 1500) }
        // the short ones watched to the end, the long ones a tenth; Shorts left out
        val pos = (0 until 20).associate { "s$it" to listOf(200L, 200L, 0L) } + (0 until 20).associate { "l$it" to listOf(150L, 1500L, 0L) }
        val k = Kinds.shares(hist, pos)!!
        assertArrayEquals(doubleArrayOf(1 / 1.1, 0.0, 0.1 / 1.1, 0.0, 0.0), k, 1e-9)
        assertEquals(4, Kinds.band(0, true))
        assertEquals(-1, Kinds.band(0, false))
    }
}
