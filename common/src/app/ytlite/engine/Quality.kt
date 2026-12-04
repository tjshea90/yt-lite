package app.ytlite.engine

/**
 * The quality a video starts at (Settings → Default video quality), as one pure function so it can be tested without a phone.
 *
 * What the user asked for: every video loads at the chosen quality, or when the video has none of that size the next best one,
 * and at that size the most bits there are (the high-bitrate stream; a Premium account's "1080p Premium" has more than the plain 1080p).
 */
object Quality {
    /** Settings' choices, highest first; 0 = the best this device's decoders take (its screen is only asked when "Limit to the screen" is on) */
    val CHOICES = listOf(0, 2160, 1440, 1080, 720, 480, 360, 240, 144)

    /**
     * "Best for this device" on every network (1.8.0; it was 720p, from 1.0.0 to 1.7.0, which is why pictures got softer than the first builds):
     * the biggest picture the hardware decoders take at the most bits there are, however small the screen. A big picture shown on a small panel is
     * scaled down, which is sharper than a small one, and the stream with more bits is the part that makes edges crisp.
     */
    const val DEFAULT = 0

    /** a frame-rate limit's choices (Settings → Advanced video): 0 = whatever the decoder takes */
    val FPS_CHOICES = listOf(0, 30, 60)

    /**
     * What one bit of each codec is worth, for the "Automatic" codec: VP9 and AV1 draw a sharper picture than H.264 from the same bits (about a
     * third and a half more is the usual figure), so a stream's worth is its bitrate times this, and the stream with the highest worth leads.
     * Not a measurement of this tablet: that is why the codec can be pinned in Settings.
     */
    fun worth(f: Format): Double = f.bitrate * when (f.codecFamily) { "av1" -> 1.5; "vp9" -> 1.3; else -> 1.0 }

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
    fun label(q: Int): String = if (q <= 0) "Best for this device" else "${q}p"

    /** what the player starts with: the codec family to build the manifest from, and the one stream in it to pin */
    class Plan(val family: String, val format: Format)

    /**
     * [video]: the video formats of a stream. [order]: the codec families allowed, the preferred first. [wanted]: Settings' choice
     * (0 = best). [plays]: whether this device decodes a format in hardware. [fits]: whether a picture is no bigger than the screen
     * (only "best" asks, so a size picked by hand is never held back by the screen). [preferPremium]: a "Premium" stream (YouTube's
     * enhanced-bitrate one, which only a Premium account is given) leads at its size, whatever the codec order says; off when the
     * user picked a codec by hand. [maxFps]: no stream above this frame rate while there is one at or below it (0 = no limit). [byWorth]: the caller sets it only with no
     * codec picked by hand: the stream with the highest [worth] at that size leads, whatever [order] says (off: the first family of [order] that has it).
     *
     * The size: [wanted] if the video has it, else the highest one below it, and only when it has nothing below the lowest one above.
     * The codec: the first of [order] that has that size. The stream: the highest bitrate of that codec at that size (then the higher
     * frame rate). Null when no format can be used at all (no index range, which the player's manifest needs).
     */
    fun plan(
        video: List<Format>, order: List<String>, wanted: Int, plays: (Format) -> Boolean = { true },
        fits: (Format) -> Boolean = { true }, preferPremium: Boolean = true, maxFps: Int = 0, byWorth: Boolean = false,
    ): Plan? {
        val all = video.filter { it.indexRange != null }
        if (all.isEmpty()) return null
        // what the hardware takes; when it takes none, the smallest picture there is, in whatever codec (as Dash.manifest does)
        val playable = all.filter(plays).ifEmpty { listOf(all.minBy { it.height }) }
        // a frame-rate limit holds only while some stream is within it (a 60 fps video with nothing at 30 still plays)
        val usable = if (maxFps > 0) playable.filter { it.fps <= maxFps }.ifEmpty { playable } else playable
        // "best": what the screen can show (a Premium stream counts: its extra bits show scaled down too); a screen too small for all of it gets the smallest
        val pool = if (wanted > 0) usable else usable.filter { fits(it) || isPremium(it) }.ifEmpty { listOf(usable.minBy(::tier)) }
        val tiers = pool.map(::tier).distinct().sorted()
        val tier = if (wanted > 0) tiers.lastOrNull { it <= wanted } ?: tiers.first() else tiers.last()
        val at = pool.filter { tier(it) == tier }
        val rank = compareBy<Format>({ it.bitrate }, { it.fps }, { it.width })
        val premium = if (preferPremium) at.filter(::isPremium) else emptyList()
        if (premium.isNotEmpty()) return premium.maxWith(rank).let { Plan(it.codecFamily, it) }
        // the codec: by worth when the caller leaves it to the app (no codec picked by hand), else the first of [order] that has this size
        if (byWorth) return at.maxWith(compareBy<Format>({ worth(it) }, { it.fps }, { it.width })).let { Plan(it.codecFamily, it) }
        val family = order.firstOrNull { c -> at.any { it.codecFamily == c } } ?: at.first().codecFamily
        return Plan(family, at.filter { it.codecFamily == family }.maxWith(rank))
    }

    private fun isPremium(f: Format) = f.qualityLabel.contains("Premium", true)
}
