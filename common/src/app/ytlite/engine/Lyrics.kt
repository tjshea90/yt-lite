package app.ytlite.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement

/**
 * Song lyrics: YouTube Music's own first (timed where it has the times), else LRCLIB (lrclib.net), a free, open
 * database of lyrics timed to the music (Settings, Music: it can be switched off, and then only YouTube Music is
 * asked). LRCLIB gets the song's title, artist and length, nothing else, and no account or cookie. Looked up only
 * when the lyrics are opened, and kept for the rest of the session.
 */
object Lyrics {
    data class Line(val ms: Long, val text: String)

    /** [lines] carry times when [synced]; else they are the plain lyrics, one line each with time 0 */
    data class Found(val lines: List<Line>, val synced: Boolean, val youTube: Boolean = false)

    // only touched from the main thread (the lyrics view asks). Bounded: hours of radio must not grow them without end.
    private const val KEEP = 40
    private const val KEEP_MISSING = 200
    private val cache = object : LinkedHashMap<String, Found>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Found>?): Boolean = size > KEEP
    }
    /** "none there": "id" when only YouTube Music was asked, "id+" when LRCLIB was too (then it is none for both) */
    private val missing = LinkedHashSet<String>()
    private val HEADERS = mapOf("User-Agent" to "YT Lite (https://github.com/tjshea90/yt-lite)")

    private fun isMissing(id: String, lrclib: Boolean) = "$id+" in missing || (!lrclib && id in missing)
    private fun miss(id: String, lrclib: Boolean) {
        if (missing.size >= KEEP_MISSING) missing.remove(missing.first())
        missing += if (lrclib) "$id+" else id
    }
    private fun keep(id: String, f: Found): Found { cache[id] = f; return f }

    /**
     * null: none found (or no connection). [lrclib] false asks YouTube Music only; what LRCLIB gave earlier this
     * session is then not shown either.
     */
    suspend fun find(s: Song, lrclib: Boolean = true): Found? = lookup(s, lrclib).found

    /** M32 F49: what [find] found, and whether a request failed with nothing found ([failed]: "couldn't load", not "none there") */
    data class Lookup(val found: Found?, val failed: Boolean)

    suspend fun lookup(s: Song, lrclib: Boolean = true): Lookup {
        cache[s.id]?.takeIf { lrclib || it.youTube }?.let { return Lookup(it, false) }
        if (isMissing(s.id, lrclib)) return Lookup(null, false)
        val (f, failed) = ask(s, lrclib)
        return Lookup(f, failed && f == null)
    }

    // (the caches above stay on the caller's thread; only the requests and the tree walks are on Dispatchers.Default: M32 F28)
    private suspend fun ask(s: Song, lrclib: Boolean): Pair<Found?, Boolean> {
        // a failed request (offline) is asked again next time; "none there" is remembered
        var failed = false
        // YouTube Music's own first: asked for by video id, so they can't belong to another song.
        // Its plain text (no times) only if LRCLIB has nothing better
        val yt = try { withContext(Dispatchers.Default) { youTube(s.id) } } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true; null }
        if (yt != null && (yt.synced || !lrclib)) return keep(s.id, yt) to failed
        if (lrclib) {
            val l = try { withContext(Dispatchers.Default) { lrclib(s) } } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true; null }
            if (l != null && (l.synced || yt == null)) return keep(s.id, l) to failed
        }
        if (yt != null) return keep(s.id, yt) to failed
        if (!failed) miss(s.id, lrclib)
        return null to failed
    }

    /** LRCLIB's lyrics for the song, null when it has none; a request that fails throws (asked again next time) */
    private suspend fun lrclib(s: Song): Found? {
        for (q in queries(s.title, s.artist).take(3)) {
            val list = parse(Net.get("https://lrclib.net/api/search?q=" + urlEncode(q), HEADERS)).arr
            // a music video runs longer than the song (an intro, an ending): then the plain words of
            // the song with the same name, without times that would not fit
            val exact = choose(list, s.lengthSec)
            val pick = exact ?: loose(list, q) ?: continue
            val synced = if (exact == null) null else pick.at("syncedLyrics").str?.takeIf { it.isNotBlank() }
            val found = if (synced != null) Found(lrc(synced), true)
            else Found((pick.at("plainLyrics").str ?: "").lines().map { Line(0, it.trim()) }, false)
            if (found.lines.none { it.text.isNotEmpty() }) continue
            return found
        }
        return null
    }

    /**
     * YouTube Music's lyrics for [videoId], as Flow (Flow-Tube/Flow) found them: the lyrics tab of
     * the song's "next" page (a browse id starting MPLY), asked for as YouTube Music's Android app,
     * comes with a start time per line; asked for as the web site, the same lyrics come as plain
     * text. Only songs (not music videos) have times. Two or three requests; none when YouTube
     * Music isn't free where this device is (Korea): it answers "not available" and LRCLIB takes over.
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
        if (timed.count { it.text.isNotEmpty() && it.text.any { c -> c != '♪' && !c.isWhitespace() } } >= 2) return Found(timed, true, youTube = true)
        val plain = InnerTube.call("browse", body, Clients.MUSIC)
            .findAll("musicDescriptionShelfRenderer").firstOrNull()
            ?.at("description.runs")?.arr?.joinToString("") { it.at("text").str ?: "" }.orEmpty()
        return if (plain.isBlank()) null else Found(plain.lines().map { Line(0, it.trim()) }, false, youTube = true)
    }

    /** the result whose length matches the song's (within 5 seconds), timed lyrics first */
    internal fun choose(list: List<JsonElement>, len: Int): JsonElement? {
        val fits = list.filter { r ->
            if (r.at("instrumental").bool) return@filter false
            val d = r.at("duration").str?.toDoubleOrNull() ?: return@filter len == 0
            len == 0 || kotlin.math.abs(d - len) <= 5
        }
        return fits.firstOrNull { !it.at("syncedLyrics").str.isNullOrBlank() } ?: fits.firstOrNull { !it.at("plainLyrics").str.isNullOrBlank() }
    }

    /** a result whose song name is in what was searched for, when no length fits */
    internal fun loose(list: List<JsonElement>, q: String): JsonElement? {
        val query = q.lowercase()
        return list.firstOrNull { r ->
            val name = clean(r.at("trackName").str ?: "").lowercase()
            !r.at("instrumental").bool && name.length >= 3 && query.contains(name) && !r.at("plainLyrics").str.isNullOrBlank()
        }
    }

    /**
     * What to search for. YouTube's titles carry extras ("[MV] IU(아이유) _ Blueming(블루밍)",
     * "Palette (feat. G-DRAGON) (팔레트 (feat. G-DRAGON))") and channel names ("이지금 [IU Official]",
     * "IU - Topic"); the lyrics are under the plain title and artist.
     */
    fun queries(title: String, channel: String): List<String> {
        var t = title.replace(Regex("[\\[【].*?[\\]】]"), " ")
        var artistFromTitle: String? = null
        // "IU 'Dear my crazy soulmate' MV": the name in quotes, the artist before it
        Regex("^(.*?)(?:^|\\s)['‘\"“](.+?)['’\"”](?=\\s|$)(.*)$").find(t.trim())?.let { m ->
            if (m.groupValues[1].isNotBlank()) artistFromTitle = m.groupValues[1].trim()
            t = m.groupValues[2] + " " + m.groupValues[3]
        }
        // "Artist - Title", "Artist _ Title"
        if (artistFromTitle == null) Regex("^(.+?)\\s+[-_–]\\s+(.+)$").find(t.trim())?.let { m ->
            artistFromTitle = m.groupValues[1].trim(); t = m.groupValues[2]
        }
        t = t.replace(Regex("(?i)\\b(official|music video|m/?v|lyrics?( video)?|audio|visualizer|performance video|live clip)\\b"), " ")
        val main = clean(t.replace(Regex("\\(.*?\\)+|（.*?）"), " "))
        val inner = Regex("\\(([^()]+)\\)").findAll(t).map { clean(it.groupValues[1]) }
            .firstOrNull { it.isNotEmpty() && !Regex("(?i)^(feat|ft|prod|with|from|ost)\\b").containsMatchIn(it) }
        val ch = channel.removeSuffix(" - Topic").replace(Regex("(?i)vevo|official|\\bchannel\\b"), " ")
        val chMain = clean(ch.replace(Regex("[\\[(（].*?[\\])）]"), " "))
        val chInner = Regex("[\\[(（]([^\\])）]+)[\\])）]").find(ch)?.groupValues?.get(1)?.let(::clean)
        val artists = listOfNotNull(artistFromTitle?.let { clean(it.replace(Regex("\\(.*?\\)"), " ")) }, chInner, chMain).filter { it.isNotEmpty() }.distinct()
        val titles = listOfNotNull(main.takeIf { it.isNotEmpty() }, inner).distinct()
        return buildList {
            for (a in artists.take(2)) for (x in titles) add("$x $a")
            titles.firstOrNull()?.let { add(it) }
        }.distinct()
    }

    private fun clean(s: String) = s.replace(Regex("[\"'“”‘’|]"), " ").replace(Regex("\\s+"), " ").trim()

    /** "[01:02.34] words" (a line may carry several times) */
    fun lrc(text: String): List<Line> {
        val stamp = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)]")
        return text.lines().flatMap { l ->
            val times = stamp.findAll(l).toList()
            if (times.isEmpty()) return@flatMap emptyList()
            val words = l.substring(times.last().range.last + 1).trim()
            times.map { m -> Line((m.groupValues[1].toLong() * 60_000 + (m.groupValues[2].toDouble() * 1000).toLong()), words) }
        }.sortedBy { it.ms }
    }
}
