package app.ytlite.rec

import app.ytlite.engine.Item
import app.ytlite.engine.Page
import app.ytlite.engine.SearchRefine
import app.ytlite.engine.Video
import kotlin.math.log10

/**
 * How well a video matches what you searched for, and the search order "Most viewed" uses: popular, but on topic.
 * Light on purpose (word sets of a few titles, no regex per video): it runs for every search page and every Home load
 * on the tablet's A53 cores.
 */
object SearchRank {
    /** the words of a search that say what it's about (everyday words left out; all of them when that leaves none) */
    fun words(query: String): Set<String> =
        Learn.words(query).toSet().ifEmpty { Learn.letterRuns(query.lowercase()).filter { it.length >= 2 }.toSet() }

    private val ENDINGS = setOf("s", "es", "ing", "ed", "er", "ers")

    /** a word of the title is the search's word, or the same word with an ending (car / cars, cook / cooking; not car / card) */
    private fun same(a: String, b: String): Boolean {
        if (a == b) return true
        val (short, long) = if (a.length <= b.length) a to b else b to a
        return short.length >= 3 && long.startsWith(short) && long.substring(short.length) in ENDINGS
    }

    /** the words of a video's title and channel name, to [match] against several searches */
    fun wordsOf(v: Video): Set<String> = Learn.letterRuns((v.title + " " + v.author).lowercase()).filter { it.length >= 2 }.toHashSet()

    /** 0..1: the share of [q]'s words found in the video's title or channel name */
    fun match(q: Set<String>, v: Video): Double = match(q, wordsOf(v))

    fun match(q: Set<String>, have: Set<String>): Double {
        if (q.isEmpty() || have.isEmpty()) return 0.0
        val hit = q.count { w -> w in have || have.any { same(it, w) } }
        return hit.toDouble() / q.size
    }

    /**
     * One page for "Most viewed" in search: YouTube's view-count results ([byViews]) together with its relevance
     * results ([byRelevance], the first page), each video scored by how relevant it is (the share of the search's
     * words in its title or channel, or a high place in YouTube's own relevance order, which also knows synonyms and
     * descriptions). Relevant ones (half or more) come first, by views with a lift for a closer match; the rest after
     * them, by views. Channels and playlists keep their places. The next page continues YouTube's view-count order.
     */
    fun popularRelevant(query: String, byViews: Page<Item>, byRelevance: Page<Item>?): Page<Item> {
        val q = words(query)
        val relPlace = HashMap<String, Int>()
        byRelevance?.items?.filterIsInstance<Video>()?.forEachIndexed { i, v -> relPlace.putIfAbsent(v.id, i) }
        val all = LinkedHashMap<String, Item>()
        for (it in byViews.items + byRelevance?.items.orEmpty()) all.putIfAbsent(it.id, it)
        data class Scored(val item: Video, val group: Int, val score: Double, val order: Int)
        val merged = all.values.toList()
        val scored = merged.withIndex().filter { it.value is Video }.map { (i, it) ->
            val v = it as Video
            val m = match(q, v)
            // YouTube's own first picks count as relevant even without the words (synonyms, the description); further
            // down its list a place alone can't make a video relevant (shelves like "People also watched" sit there)
            val place = relPlace[v.id]?.let { p -> (1.0 - p / 40.0).coerceAtLeast(0.0) * 0.9 }?.let { pl ->
                if (m > 0 || (relPlace[v.id] ?: 99) < 5) pl else minOf(pl, 0.45)
            } ?: 0.0
            val r = maxOf(m, place)
            val views = SearchRefine.views(v) ?: 0L
            Scored(v, if (r >= 0.5) 0 else 1, log10(1.0 + views) + 1.2 * r, i)
        }
        val videos = scored.sortedWith(compareBy<Scored>({ it.group }, { -it.score }, { it.order })).map { it.item }
        // channels and playlists keep their places among the results (a channel searched by name stays near the top)
        val out = ArrayList<Item>(merged.size)
        val vi = videos.iterator()
        for (it in merged) out += if (it is Video) vi.next() else it
        return Page(out, byViews.next)
    }
}
