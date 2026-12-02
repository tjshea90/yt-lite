package app.ytlite.engine

import kotlinx.coroutines.CancellationException

/**
 * Song lyrics, from YouTube Music itself (timed where it has the times, else its plain text). Looked up only when the
 * lyrics are opened, by the song's video id, and kept for the rest of the session.
 */
object Lyrics {
    data class Line(val ms: Long, val text: String)

    /** [lines] carry times when [synced]; else they are the plain lyrics, one line each with time 0 */
    data class Found(val lines: List<Line>, val synced: Boolean)

    // only touched from the main thread (the lyrics view asks). Bounded: hours of radio must not grow them without end.
    private const val KEEP = 40
    private const val KEEP_MISSING = 200
    private val cache = object : LinkedHashMap<String, Found>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Found>?): Boolean = size > KEEP
    }
    private val missing = LinkedHashSet<String>()

    /** null: none found (or no connection) */
    suspend fun find(s: Song): Found? {
        cache[s.id]?.let { return it }
        if (s.id in missing) return null
        // a failed request (offline) is asked again next time; "none there" is remembered
        val found = try { youTube(s.id) } catch (e: CancellationException) { throw e } catch (_: Exception) { return null }
        if (found != null) cache[s.id] = found
        else {
            if (missing.size >= KEEP_MISSING) missing.remove(missing.first())
            missing += s.id
        }
        return found
    }

    /**
     * YouTube Music's lyrics for [videoId], as Flow (Flow-Tube/Flow) found them: the lyrics tab of
     * the song's "next" page (a browse id starting MPLY), asked for as YouTube Music's Android app,
     * comes with a start time per line; asked for as the web site, the same lyrics come as plain
     * text. Only songs (not music videos) have times. Two or three requests; none when YouTube
     * Music isn't free where this device is: it answers "not available".
     */
    private suspend fun youTube(videoId: String): Found? {
        val next = InnerTube.call("next", mapOf("videoId" to videoId), Clients.MUSIC)
        val tab = next.findAll("browseEndpoint").firstOrNull { it.at("browseId").str?.startsWith("MPLY") == true } ?: return null
        val body = mapOf("browseId" to tab.at("browseId").str, "params" to tab.at("params").str)
        val timed = InnerTube.call("browse", body, Clients.MUSIC_ANDROID)
            .findAll("timedLyricsData").firstOrNull().arr
            .mapNotNull { l ->
                val ms = l.at("cueRange.startTimeMilliseconds").str?.toLongOrNull() ?: return@mapNotNull null
                // a ♪ line only marks a gap between sung lines: kept, it shows as a pause
                Line(ms, (l.at("lyricLine").str ?: "").trim())
            }
        if (timed.count { it.text.isNotEmpty() && it.text.any { c -> c != '♪' && !c.isWhitespace() } } >= 2) return Found(timed, true)
        val plain = InnerTube.call("browse", body, Clients.MUSIC)
            .findAll("musicDescriptionShelfRenderer").firstOrNull()
            ?.at("description.runs")?.arr?.joinToString("") { it.at("text").str ?: "" }.orEmpty()
        return if (plain.isBlank()) null else Found(plain.lines().map { Line(0, it.trim()) }, false)
    }
}
