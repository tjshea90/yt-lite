package app.ytlite.engine

import kotlinx.serialization.json.JsonElement

/**
 * The sort chips over a channel's Videos, Shorts or Live tab (Latest, Popular, Oldest): the token that loads
 * the tab in YouTube's own "Popular" order (most viewed first, over the whole channel, not just one page), or
 * null when the tab has none. Both shapes YouTube sends are read: the older chipCloudChipRenderer and the newer
 * chipViewModel. The app asks in English (InnerTube.hl), so the label is "Popular"; when it isn't found by name
 * and there are exactly three chips, the middle one is YouTube's order Latest, Popular, Oldest.
 */
fun popularToken(root: JsonElement?): String? {
    if (root == null) return null
    val chips = ArrayList<Pair<String, String?>>()
    for (c in root.findAll("chipCloudChipRenderer") + root.findAll("chipViewModel")) {
        val label = (c.at("text").text ?: "").trim()
        chips += label to c.findFirst("continuationCommand").at("token").str
    }
    chips.firstOrNull { it.first.equals("Popular", ignoreCase = true) }?.let { return it.second }
    return if (chips.size == 3) chips[1].second else null
}

/**
 * [items] with the videos most viewed first. Only reorders what is given (a list already loaded here);
 * a video whose count is unknown goes after the counted ones, anything that is not a video (a channel,
 * a playlist) after the videos, each group in its old order. One pass to read the counts, then a sort:
 * cheap enough for every recomposition of a few hundred cards on the tablet.
 */
fun <T : Item> sortByViews(items: List<T>): List<T> {
    if (items.size < 2) return items
    val keyed = items.mapIndexed { i, it ->
        val n = (it as? Video)?.let(SearchRefine::views)
        Triple(it, i, when { it !is Video -> 2; n == null -> 1; else -> 0 }) to (n ?: 0L)
    }
    return keyed.sortedWith(compareBy<Pair<Triple<T, Int, Int>, Long>>({ it.first.third }, { -it.second }, { it.first.second }))
        .map { it.first.first }
}

/**
 * M28: [sortByViews] over the first [cap] items only, the rest after them as they came: past the cap, a page loaded
 * at the end of the list stays at the end instead of being sorted in above what is on the screen.
 */
fun <T : Item> sortByViewsFirst(items: List<T>, cap: Int): List<T> =
    if (items.size <= cap) sortByViews(items) else sortByViews(items.take(cap)) + items.drop(cap)
