package app.ytlite.engine

/**
 * The quality a video starts at (Settings → Default video quality), as one pure function so it can be tested without a phone.
 *
 * What the user asked for: every video loads at the chosen quality, or when the video has none of that size the next best one,
 * and at that size the most bits there are (the high-bitrate stream; a Premium account's "1080p Premium" has more than the plain 1080p).
 */
object Quality {
    /** Settings' choices, highest first; 0 = the best this device decodes and its screen shows */
    val CHOICES = listOf(0, 2160, 1440, 1080, 720, 480, 360, 240, 144)

    /** 720p on every network: more than a 600-pixel-high panel can show (it is scaled down, so it stays sharp), and a 1080p30 hardware decoder takes it at 60 frames */
    const val DEFAULT = 720

    /**
     * Whether a picture is worth sending to a panel whose short side is [panelShort] pixels ("Best available" asks): up to a quarter bigger than
     * the panel still shows more detail, scaled down, than the next size below it stretched up (a 600-pixel-high tablet: 720p, not 480p).
     * 0 = the panel is not known: everything fits.
     */
    fun fitsPanel(f: Format, panelShort: Int): Boolean = panelShort <= 0 || minOf(f.width, f.height).toLong() * 4 <= panelShort.toLong() * 5

    /** a size as the viewer names it: YouTube's own label ("720p60", "1080p Premium" → 720, 1080), else the picture's short side */
    fun tier(f: Format): Int {
        val named = f.qualityLabel.takeWhile { it.isDigit() }.toIntOrNull()
        if (named != null && named > 0) return named
        return if (f.width > 0 && f.height > 0) minOf(f.width, f.height) else f.height
    }

    /** "Best available", "2160p"…: the name of a choice */
    fun label(q: Int): String = if (q <= 0) "Best available" else "${q}p"

    /** what the player starts with: the codec family to build the manifest from, and the one stream in it to pin */
    class Plan(val family: String, val format: Format)

    /**
     * [video]: the video formats of a stream. [order]: the codec families allowed, the preferred first. [wanted]: Settings' choice
     * (0 = best). [plays]: whether this device decodes a format in hardware. [fits]: whether a picture is no bigger than the screen
     * (only "best" asks, so a size picked by hand is never held back by the screen). [preferPremium]: a "Premium" stream (YouTube's
     * enhanced-bitrate one, which only a Premium account is given) leads at its size, whatever the codec order says; off when the
     * user picked a codec by hand.
     *
     * The size: [wanted] if the video has it, else the highest one below it, and only when it has nothing below the lowest one above.
     * The codec: the first of [order] that has that size. The stream: the highest bitrate of that codec at that size (then the higher
     * frame rate). Null when no format can be used at all (no index range, which the player's manifest needs).
     */
    fun plan(
        video: List<Format>, order: List<String>, wanted: Int, plays: (Format) -> Boolean = { true },
        fits: (Format) -> Boolean = { true }, preferPremium: Boolean = true, slow: (Format) -> Boolean = { false },
    ): Plan? {
        val all = video.filter { it.indexRange != null }
        if (all.isEmpty()) return null
        // what the hardware takes; when it takes none, the smallest picture there is, in whatever codec (as Dash.manifest does)
        val usable = all.filter(plays).ifEmpty { listOf(all.minBy { it.height }) }
        // "best": what the screen can show (a Premium stream counts: its extra bits show scaled down too); a screen too small for all of it gets the smallest
        val pool = if (wanted > 0) usable else usable.filter { fits(it) || isPremium(it) }.ifEmpty { listOf(usable.minBy(::tier)) }
        val tiers = pool.map(::tier).distinct().sorted()
        val tier = if (wanted > 0) tiers.lastOrNull { it <= wanted } ?: tiers.first() else tiers.last()
        val at = pool.filter { tier(it) == tier }
        val rank = compareBy<Format>({ it.bitrate }, { it.fps }, { it.width })
        val premium = if (preferPremium) at.filter(::isPremium) else emptyList()
        if (premium.isNotEmpty()) return premium.maxWith(rank).let { Plan(it.codecFamily, it) }
        val family = order.firstOrNull { c -> at.any { it.codecFamily == c } } ?: at.first().codecFamily
        val first = at.filter { it.codecFamily == family }.maxWith(rank)
        return faster(at, order, first, rank, slow) ?: Plan(family, first)
    }

    /**
     * A fast picture (above 30 frames a second) whose decoder has no room to spare ([slow]) goes to the first other codec of [order] that has the same
     * size at the same frame rate or more and a decoder with room (a hardware VP9 decoder that manages 68 frames a second at 720p is busy 88 % of the time
     * at 60; the H.264 one, 145, 41 %). Null: keep [first].
     */
    private fun faster(at: List<Format>, order: List<String>, first: Format, rank: Comparator<Format>, slow: (Format) -> Boolean): Plan? {
        if (first.fps <= 30 || !slow(first)) return null
        for (c in order) {
            if (c == first.codecFamily) continue
            val pick = at.filter { it.codecFamily == c && it.fps >= first.fps && !slow(it) }.maxWithOrNull(rank) ?: continue
            return Plan(c, pick)
        }
        return null
    }

    private fun isPremium(f: Format) = f.qualityLabel.contains("Premium", true)
}
