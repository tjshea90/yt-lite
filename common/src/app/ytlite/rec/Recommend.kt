package app.ytlite.rec

import app.ytlite.patch.Patchable
import app.ytlite.data.Meta
import app.ytlite.data.Store
import app.ytlite.data.Taste
import app.ytlite.data.Shown
import app.ytlite.engine.SearchOptions
import app.ytlite.engine.SearchRefine
import app.ytlite.data.storeJson
import kotlinx.serialization.Serializable
import app.ytlite.data.meta
import app.ytlite.engine.Video
import app.ytlite.engine.YouTube
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import app.ytlite.engine.Sys
import kotlin.concurrent.Volatile
import kotlin.math.pow
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.math.ln
import kotlin.random.Random

// The recommendation engine. It runs entirely on this device: it learns from what you watch,
// how much of it, what you like, dislike, skip and hide, and keeps a score per channel and per
// keyword (a video's tags and #hashtags). Nothing is sent anywhere; Settings shows everything
// it learned and can wipe it.
//
// Home is built from candidate pools (videos related to what you watched, new uploads from
// your subscriptions, searches for the words you like, topics you picked, channels that keep
// showing up beside yours) ranked by those scores, with a few slots kept for something new so
// the feed doesn't collapse into one topic.
//
// It also learns title words as well as tags, tastes by the time of day and week, a rotating choice of
// which interests to search, neighbour channels, searches as a light signal, a limit per topic,
// a relevance floor once the profile knows enough, and fatigue after a binge of one channel.

private const val DECAY = 0.98          // per day: old tastes fade
private const val CAP = 10.0
private const val SHORT_MAX = 180       // seconds: what counts as a Short among search results

private fun now() = Sys.nowMs() / 1000

object Learn {
    // compiled once: the ranking reads these for every candidate of every Home load (two Regex compilations per video before)
    private val HASHTAG = Regex("#([^\\s#]{2,40})")
    private val HASHTAG_WORD = Regex("#[^\\s#]+")
    private val STOP = setOf("shorts", "short", "youtubeshorts", "viral", "fyp", "trending", "video", "youtube", "new", "official")

    /** Words that describe a video: its tags and the #hashtags in its title. */
    @Patchable
    fun tokens(title: String, keywords: List<String> = emptyList()): List<String> {
        val tags = HASHTAG.findAll(title).map { it.groupValues[1] }.toList()
        return (keywords.take(15) + tags).map { it.trim().lowercase().removePrefix("#") }
            .filter { it.length in 2..40 && it !in STOP }.distinct().take(20)
    }

    /** words every kind of title uses: never a taste of their own */
    private val GENERIC = setOf(
        "the", "and", "for", "with", "you", "your", "this", "that", "from", "are", "was", "how", "what", "why", "who", "when",
        "best", "top", "full", "part", "episode", "ep", "vs", "feat", "ft", "live", "music", "mv", "lyrics", "lyric", "audio",
        "hd", "4k", "1080p", "2024", "2025", "2026", "2027", "day", "time", "first", "last", "most", "ever", "all", "can", "will",
        "about", "just", "out", "not", "but", "one", "two", "my", "me", "we", "our", "his", "her", "they", "it", "is", "in", "on",
        "of", "to", "a", "an", "at", "by", "or", "be", "do", "so", "no", "up", "if", "as",
        "공식", "영상", "라이브", "풀버전", "하이라이트", "모음", "최신", "오늘", "이번", "그리고", "진짜", "너무", "정말", "가장",
        "하는", "있는", "없는", "되는", "하기", "보기", "합니다", "입니다", "ㅋㅋ", "ㅋㅋㅋ", "eng", "sub", "kor",
    )
    /** Korean particles: "아이유의", "아이유를" are "아이유" */
    private val PARTICLES = listOf("에서", "으로", "까지", "부터", "에게", "한테", "의", "를", "을", "이", "가", "은", "는", "에", "와", "과", "도", "로")

    /**
     * The runs of letters and digits in [s]. Not a Regex with p{L} classes: Kotlin/Native (the iPhone
     * and iPad app) has none and throws "No such character class" (#79, as #67 before it).
     */
    fun letterRuns(s: String): List<String> {
        val out = ArrayList<String>()
        val b = StringBuilder()
        for (c in s) if (c.isLetterOrDigit()) b.append(c) else if (b.isNotEmpty()) { out += b.toString(); b.clear() }
        if (b.isNotEmpty()) out += b.toString()
        return out
    }

    /** A title's own words, for the videos without tags: lower case, particles and everyday words left out. */
    fun words(title: String): List<String> =
        title.lowercase().replace(HASHTAG_WORD, " ").let(::letterRuns).asSequence()
            .map { w ->
                val hangul = w.any { it in '\uAC00'..'\uD7A3' }
                if (!hangul) w else PARTICLES.firstOrNull { w.length > it.length + 1 && w.endsWith(it) }?.let { w.dropLast(it.length) } ?: w
            }
            .filter { it.length >= 2 && it !in GENERIC && it !in STOP && !it.all(Char::isDigit) }
            .distinct().take(12).toList()

    /** the part of the week now: weekday or weekend, morning, afternoon, evening or night */
    fun bucket(): String {
        val h = Sys.hour()
        val d = Sys.today().split('-').mapNotNull { it.toIntOrNull() }
        val dow = if (d.size == 3) {
            // Sakamoto's method: 0 Sunday .. 6 Saturday
            val t = intArrayOf(0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4)
            val y = if (d[1] < 3) d[0] - 1 else d[0]
            (y + y / 4 - y / 100 + y / 400 + t[d[1] - 1] + d[2]) % 7
        } else 1
        val part = when (h) { in 6..11 -> "m"; in 12..17 -> "a"; in 18..23 -> "e"; else -> "n" }
        return (if (dow == 0 || dow == 6) "we" else "wd") + part
    }

    /** A search: its words count a little as an interest, now and at this time of day. */
    /** "Don't learn from what I watch" (or history off): nothing is learned, from any screen (#153) */
    private fun off(store: Store) = store.settings.value.learnOff || store.settings.value.historyOff

    fun searched(store: Store, q: String) {
        if (off(store)) return
        val ws = words(q).take(5)
        if (ws.isEmpty()) return
        val b = bucket()
        store.taste.update { t ->
            val kw = t.kw.toMutableMap()
            for (w in ws) kw[w] = minOf(4.0, maxOf(0.0, kw[w] ?: 0.0) + 0.6)
            val bt = (t.kwTime[b] ?: emptyMap()).toMutableMap()
            for (w in ws) bt[w] = minOf(4.0, (bt[w] ?: 0.0) + 0.4)
            t.copy(kw = kw, kwTime = t.kwTime + (b to bt))
        }
    }

    /** How much one viewing says you liked it: skipped < 0 < watched < finished < replayed < liked. */
    @Patchable
    fun engagement(watched: Double, length: Double, liked: Boolean = false, disliked: Boolean = false): Double {
        val len = length.coerceAtLeast(1.0)
        val ratio = watched.coerceAtLeast(0.0) / len
        var e = when {
            watched < 2 || ratio < 0.15 -> -0.8
            ratio < 0.5 -> 0.2
            ratio < 0.85 -> 0.6
            else -> 1.0 + 0.5 * minOf(3, if (ratio >= 2) ratio.toInt() - 1 else 0)
        }
        if (liked) e += 2.0
        if (disliked) e -= 3.0
        return e
    }

    private fun decayed(t: Taste): Taste {
        val days = (now() - (if (t.decayed == 0L) now() else t.decayed)) / 86400.0
        if (days < 0.25) return if (t.decayed == 0L) t.copy(decayed = now()) else t
        val f = DECAY.pow(days)
        fun m(x: Map<String, Double>) = x.mapValues { it.value * f }.filterValues { abs(it) >= 0.05 }
        return t.copy(ch = m(t.ch), kw = m(t.kw), kwTime = t.kwTime.mapValues { m(it.value) }, decayed = now())
    }

    /** Learn from one viewing. [short]: also remember it as seen so it doesn't come back. */
    fun learn(store: Store, v: Video, keywords: List<String>, watched: Double, length: Double,
              liked: Boolean = false, disliked: Boolean = false, short: Boolean = false) {
        if (off(store)) return
        val e = engagement(watched, length, liked, disliked)
        val toks = tokens(v.title, keywords)
        // the title's words count too, less than the tags (most videos found in lists have no tags)
        val ws = words(v.title).filter { it !in toks }
        val b = bucket()
        store.taste.update { t0 ->
            val t = decayed(t0)
            val ch = t.ch.toMutableMap()
            val names = t.names.toMutableMap()
            if (v.channelId.startsWith("UC")) {
                ch[v.channelId] = ((ch[v.channelId] ?: 0.0) + e).coerceIn(-CAP, CAP)
                names[v.channelId] = v.author.take(100)
            }
            val kw = t.kw.toMutableMap()
            for (k in toks) kw[k] = ((kw[k] ?: 0.0) + e * 0.5).coerceIn(-CAP, CAP)
            for (k in ws) kw[k] = ((kw[k] ?: 0.0) + e * 0.2).coerceIn(-CAP, CAP)
            // the same words by the time of the week: what you watch on weekday mornings, on weekend nights...
            val bt = (t.kwTime[b] ?: emptyMap()).toMutableMap()
            for (k in toks + ws) bt[k] = ((bt[k] ?: 0.0) + e * 0.4).coerceIn(-CAP, CAP)
            val seen = if (short) (t.seen + (v.id to now())).let { s ->
                if (s.size > 3000) s.entries.sortedByDescending { it.value }.take(3000).associate { it.key to it.value } else s
            } else t.seen
            fun trim(x: Map<String, Double>, keep: Int) =
                if (x.size > keep) x.entries.sortedByDescending { abs(it.value) }.take(keep).associate { it.key to it.value } else x
            val chT = trim(ch, 400)
            t.copy(ch = chT, kw = trim(kw, 900), seen = seen, names = names.filterKeys { it in chT },
                kwTime = t.kwTime + (b to trim(bt, 150)))
        }
    }

    /** Explicit signals from buttons. */
    fun nudgeChannel(store: Store, channelId: String, name: String, by: Double) {
        // like Learn.learn: nothing is remembered while learning or history is off (the likes list itself still works)
        if (store.quiet || off(store) || channelId.isEmpty()) return
        store.taste.update { t ->
            t.copy(ch = t.ch + (channelId to ((t.ch[channelId] ?: 0.0) + by).coerceIn(-CAP, CAP)), names = t.names + (channelId to name))
        }
    }

    fun pickTopics(store: Store, topics: List<String>) = store.taste.update { t ->
        t.copy(kw = t.kw + topics.associate { it.lowercase() to maxOf(2.0, t.kw[it.lowercase()] ?: 0.0) })
    }

    fun rememberRelated(store: Store, id: String, related: List<Video>) {
        if (store.quiet || off(store)) return      // the performance test's videos, and everything while learning or history is off, are not remembered
        store.taste.update { t ->
            val m = (t.related - id) + (id to related.filter { !it.short && !it.live }.take(20).map { it.meta() })
            t.copy(related = if (m.size > 40) m.entries.toList().takeLast(40).associate { it.key to it.value } else m)
        }
    }

    fun notInterested(store: Store, v: Video, channel: Boolean) = store.taste.update { t ->
        // hiding always works; the channel's score is only changed while learning is on (the same rule as nudgeChannel)
        val learn = !(store.quiet || off(store))
        if (channel) t.copy(hiddenChannels = (t.hiddenChannels + v.channelId).distinct().takeLast(500),
            ch = if (learn) t.ch + (v.channelId to -CAP) else t.ch)
        else t.copy(hiddenVideos = (t.hiddenVideos + v.id).distinct().takeLast(2000),
            ch = if (v.channelId.isEmpty() || !learn) t.ch else t.ch + (v.channelId to ((t.ch[v.channelId] ?: 0.0) - 1.5).coerceIn(-CAP, CAP)))
    }

    /** Undo of [notInterested]: the video (or channel) as [before] had it; what was learned since stays */
    fun undoNotInterested(store: Store, v: Video, channel: Boolean, before: Taste) = store.taste.update { t ->
        val ch = if (v.channelId.isEmpty()) t.ch else before.ch[v.channelId]?.let { t.ch + (v.channelId to it) } ?: (t.ch - v.channelId)
        if (channel) t.copy(hiddenChannels = t.hiddenChannels - v.channelId, ch = ch)
        else t.copy(hiddenVideos = t.hiddenVideos - v.id, ch = ch)
    }

    fun reset(store: Store) = store.taste.update { Taste() }
}

/**
 * Taste profiles: separate sets of what was learned, say one for machining videos, one for
 * documentaries and one for music, switched from Home. The one in use is store.taste, so learning
 * and ranking work unchanged; the others wait in store.profiles. What you hid and the Shorts
 * already shown count for every profile. Each profile has its own watch history and resume points
 * (Continue watching); subscriptions, playlists, Watch later and likes belong to the person.
 */
object Profiles {
    fun active(store: Store): String = store.settings.value.profile

    /** the main profile ("") first, then the others by name */
    fun names(store: Store): List<String> =
        listOf("") + (store.profiles.value.keys + active(store)).filter { it.isNotEmpty() }.distinct().sortedBy { it.lowercase() }

    fun switch(store: Store, name: String) {
        val from = active(store)
        if (name == from) return
        val cur = store.taste.value
        val stored = store.profiles.value[name]
        val next = stored ?: Taste()
        val lib = store.lib.value
        store.profiles.update {
            it - name + (from to cur.copy(seen = emptyMap(), shown = emptyMap(), hiddenVideos = emptyList(), hiddenChannels = emptyList(),
                hist = lib.hist, pos = lib.pos, ownHist = true))
        }
        store.taste.update {
            next.copy(seen = cur.seen, shown = cur.shown, hiddenVideos = cur.hiddenVideos, hiddenChannels = cur.hiddenChannels,
                hist = emptyList(), pos = emptyMap(), ownHist = false)
        }
        // its history comes in: a new profile starts with none; one put away before profiles had their own keeps today's
        if (stored == null || stored.ownHist) store.lib.update { it.copy(hist = next.hist, pos = next.pos) }
        store.settings.update { it.copy(profile = name) }
    }

    /** false when the name is taken or empty */
    fun rename(store: Store, old: String, new: String): Boolean {
        val n = new.trim()
        if (old.isEmpty() || n.isEmpty() || n in names(store)) return false
        if (old == active(store)) store.settings.update { it.copy(profile = n) }
        else store.profiles.update { m -> m[old]?.let { (m - old) + (n to it) } ?: m }
        return true
    }

    fun delete(store: Store, name: String) {
        if (name.isEmpty()) return
        if (name == active(store)) switch(store, "")
        store.profiles.update { it - name }
    }

    @Serializable
    private class ProfileFile(val ytlite: String, val version: Int, val name: String, val taste: Taste)

    /**
     * A profile as a file to keep or give to someone: only the channel and topic scores and the
     * channel names. No history, no related videos, nothing you hid.
     */
    fun export(store: Store, name: String): Pair<String, ByteArray> {
        val t = if (name == active(store)) store.taste.value else store.profiles.value[name] ?: Taste()
        val clean = Taste(ch = t.ch, kw = t.kw, names = t.names.filterKeys { it in t.ch })  // no history: it's yours
        val slug = buildString {
            for (c in name.ifEmpty { "main" }) if (c.isLetterOrDigit() || c == '_' || c == '-') append(c) else if (lastOrNull() != '-') append('-')
        }.trim('-').ifEmpty { "profile" }
        val json = storeJson.encodeToString(ProfileFile.serializer(), ProfileFile("profile", 1, name, clean))
        return "ytlite-profile-$slug.json" to json.encodeToByteArray()
    }

    /** Adds the profile in [text] next to the others (not switched to); its name, or null when it isn't a profile file. */
    fun import(store: Store, text: String, mainName: String): String? {
        val f = runCatching { storeJson.decodeFromString(ProfileFile.serializer(), text) }.getOrNull() ?: return null
        if (f.ytlite != "profile" || f.taste.ch.isEmpty() && f.taste.kw.isEmpty()) return null
        val base = f.name.trim().take(40).ifEmpty { mainName }
        val taken = names(store)
        var n = base
        var i = 2
        while (n in taken) n = "$base (${i++})"
        val t = f.taste
        store.profiles.update {
            it + (n to Taste(
                ch = t.ch.mapValues { (_, v) -> v.coerceIn(-CAP, CAP) },
                kw = t.kw.entries.take(2000).associate { (k, v) -> k to v.coerceIn(-CAP, CAP) },
                names = t.names.filterKeys { it in t.ch },
                ownHist = true,  // someone else's profile starts with no history here
            ))
        }
        return n
    }
}

/** New uploads of every subscription, from their RSS feeds (fast, no API quota, no account). */
class Feed(private val store: Store) {
    private val cache = Sys.concurrentMap<String, Pair<Long, List<Video>>>()
    @Volatile var updated = 0L
        private set
    /** M32 F37: channels of the last [all] that failed with nothing kept from before (a page can then say "couldn't load", not "nothing new") */
    @Volatile var failed = 0
        private set
    /** M32 F31: one more each time [all] has finished (the bell follows this instead of looking every 3 minutes) */
    val revision = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** M32 F31: one gate for every [all] (Home, the bell, Subscriptions and smart downloads each made their own 8: up to 32 fetches at once) */
    private val gate = Semaphore(8)
    private val running = java.util.concurrent.atomic.AtomicInteger()
    /** an [all] is under way */
    val busy: Boolean get() = running.get() > 0

    init {
        // M32 F32: on memory pressure the channels nobody subscribes to go (Home's own rows ask again when they need them)
        app.ytlite.ui.Caches.register { trimTo(store.lib.value.subs.keys, 0) }
    }

    suspend fun channel(cid: String, maxAge: Long = 900): List<Video> = fetch(cid, maxAge) ?: emptyList()

    /** null: the channel could not be read and nothing was kept from before */
    private suspend fun fetch(cid: String, maxAge: Long): List<Video>? {
        cache[cid]?.let { (t, v) -> if (now() - t < maxAge) return v }
        return try {
            YouTube.feed(cid).also { cache[cid] = now() to it; trimTo(store.lib.value.subs.keys, 60) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e     // M32 F24: a cancelled fetch is not a failure
        } catch (e: Exception) {
            cache[cid]?.second
        }
    }

    /** M32 F32: at most [extra] channels beyond the subscribed ones are kept (liked, neighbour and Shorts channels grew it for the whole run) */
    private fun trimTo(subs: Set<String>, extra: Int) {
        var over = cache.size - subs.size - extra
        if (over <= 0) return
        for (e in cache.entries.filter { it.key !in subs }.sortedBy { it.value.first }) {
            if (over-- <= 0) break
            cache.remove(e.key)
        }
    }

    suspend fun all(force: Boolean = false): List<Video> = withContext(Sys.IO) {
        val subs = store.lib.value.subs
        running.incrementAndGet()
        val lists = try {
            coroutineScope {
                subs.keys.map { cid -> async { gate.withPermit { fetch(cid, if (force) 60 else 900) } } }.awaitAll()
            }
        } finally { running.decrementAndGet() }
        val bad = lists.count { it == null }
        failed = bad
        // M32 F37: not "up to date" when every channel failed
        if (subs.isEmpty() || bad < subs.size) updated = now()
        revision.value = revision.value + 1
        lists.filterNotNull().flatten().map { v ->
            // the feed has no avatar; the subscription remembers one
            if (v.avatar.isEmpty()) v.copy(avatar = subs[v.channelId]?.thumb ?: "") else v
        }.sortedByDescending { it.publishedAt }
    }

    /**
     * The subscriptions' videos already fetched. M28: only subscribed channels: [channel] also fetches liked and
     * neighbour channels for Home's own rows, and those must not count as subscriptions (Home ranked them as such).
     */
    fun cached(): List<Video> {
        val subs = store.lib.value.subs
        return cache.entries.filter { it.key in subs }.flatMap { it.value.second }
            .map { v -> if (v.avatar.isEmpty()) v.copy(avatar = subs[v.channelId]?.thumb ?: "") else v }
            .sortedByDescending { it.publishedAt }
    }
}

/**
 * What Home already showed you, kept in the taste file so it survives a restart: each showing adds one, and the count
 * halves every 36 hours, so a video skipped today can come back in a few days. Bounded to the newest [KEEP].
 */
object Shows {
    const val HALF_LIFE = 36 * 3600.0
    const val KEEP = 800
    /** a video shown again within this is not counted again (opening the app twice in a row isn't two showings) */
    const val ONCE_PER = 2 * 3600L

    fun count(s: Shown?, nowSec: Long): Double =
        if (s == null) 0.0 else s.n * 0.5.pow((nowSec - s.at).coerceAtLeast(0) / HALF_LIFE)

    fun add(map: Map<String, Shown>, ids: Collection<String>, nowSec: Long): Map<String, Shown> {
        val out = HashMap(map)
        for (id in ids.toSet()) {
            val old = out[id]
            if (old != null && nowSec - old.at in 0 until ONCE_PER) continue
            out[id] = Shown(count(old, nowSec) + 1.0, nowSec)
        }
        if (out.size <= KEEP) return out
        return out.entries.sortedByDescending { it.value.at }.take(KEEP).associate { it.key to it.value }
    }
}

/**
 * How popular a video is for its kind, -0.4..1: its views on a log scale (10 thousand is 0, 10 million is 1), or, while
 * it is under two months old, how fast it gathers them (a thousand a day is 0, about 300 thousand a day is 1), whichever
 * is higher, so a new upload doing well counts as much as an old hit. 0 when the card doesn't say.
 */
object Pop {
    fun score(v: Video, nowSec: Long): Double {
        val views = SearchRefine.views(v) ?: return 0.0
        if (views <= 0) return -0.4
        val pop = ((log10(views.toDouble()) - 4) / 3).coerceIn(-0.4, 1.0)
        val up = SearchRefine.uploaded(v, nowSec) ?: return pop
        val days = (nowSec - up) / 86400.0
        if (days >= 60) return pop
        val vel = ((log10(views / days.coerceAtLeast(0.5)) - 3) / 2.5).coerceIn(-0.3, 1.0)
        return maxOf(pop, vel)
    }
}

/**
 * The kinds of video you watch (Shorts left out), by length: under 4 minutes, 4-20, 20-60, over an hour, and live. Each share is weighed
 * by how much of the video you watched, so long videos you abandon count for little. Null with under 20 in the history.
 */
object Kinds {
    fun band(len: Int, live: Boolean): Int = when {
        live -> 4
        len <= 0 -> -1
        len < 240 -> 0
        len < 1200 -> 1
        len < 3600 -> 2
        else -> 3
    }

    fun shares(hist: List<Meta>, pos: Map<String, List<Long>>): DoubleArray? {
        if (hist.size < 20) return null
        val w = DoubleArray(5)
        for (m in hist.take(200)) {
            if (!m.live && m.len in 1..SHORT_MAX) continue      // Shorts have their own tab and ranking
            val b = band(m.len, m.live)
            if (b < 0) continue
            val p = pos[m.id]
            val f = if (p != null && (p.getOrNull(1) ?: 0) > 0) (p[0].toDouble() / p[1]).coerceIn(0.1, 1.0) else 0.5
            w[b] += f
        }
        val sum = w.sum()
        if (sum <= 0) return null
        for (i in w.indices) w[i] /= sum
        return w
    }
}

internal data class Cand(val v: Video, val src: String, val tag: String? = null)

class Recommender(private val store: Store, private val feed: Feed) {
    private val pools = Sys.concurrentMap<String, Pair<Long, List<Cand>>>()
    /**
     * How often each video was handed to Home without being opened. Kept in the taste file (Taste.shown, see [Shows]) so a
     * restart doesn't bring back the same page; this session's own count stands in when learning or history is off.
     * Each showing lowers it, four (still unfaded) and it's left out, so a refresh brings different videos.
     */
    private val impressions = Sys.concurrentMap<String, Int>()
    init {
        // M32 F32: the session's own counts and the hours-long pools go on memory pressure (Taste.shown keeps the real counts)
        app.ytlite.ui.Caches.register { impressions.clear(); slowPools.clear() }
    }
    /** [list]: the first screenful of a fresh Home (what is actually seen), not the pages loaded below it */
    private fun shown(list: List<Video>) {
        // M32 F24: nothing counted while the performance test runs (its Home pages are not seen by anyone)
        if (store.quiet) return
        // M32 F32: bounded (timesShown takes the larger of this and the stored count, so clearing only forgets this session's extra)
        if (impressions.size > 2000) impressions.clear()
        for (v in list) impressions[v.id] = (impressions[v.id] ?: 0) + 1
        val set = store.settings.value
        if (list.isEmpty() || set.learnOff || set.historyOff) return
        val ids = list.map { it.id }
        store.taste.update { it.copy(shown = Shows.add(it.shown, ids, now())) }
    }
    private fun timesShown(t: Taste, id: String, nowSec: Long): Double =
        maxOf((impressions[id] ?: 0).toDouble(), Shows.count(t.shown[id], nowSec))
    /** pools kept for hours and through a refresh: the Popular lists of subscribed channels change slowly */
    private val slowPools = Sys.concurrentMap<String, Pair<Long, List<Cand>>>()
    private val rnd = Random.Default   // one generator shared by concurrent calls: the default one is safe for that

    private suspend fun pool(key: String, ttl: Long, fetch: suspend () -> List<Cand>): List<Cand> = pool(pools, key, ttl, fetch)

    private suspend fun pool(
        cache: MutableMap<String, Pair<Long, List<Cand>>>, key: String, ttl: Long, fetch: suspend () -> List<Cand>,
    ): List<Cand> {
        cache[key]?.let { (t, v) -> if (now() - t < ttl) return v }
        val items = try { fetch() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { return cache[key]?.second ?: emptyList() }   // a failure isn't kept (M32 F24: a cancel is no failure)
        cache[key] = now() to items
        if (cache.size > 120) cache.entries.minByOrNull { it.value.first }?.let { cache.remove(it.key) }
        return items
    }

    /** a search sorted by view count (videos only), [date] as SearchOptions: what's most watched for a word you like */
    private suspend fun searchPopular(q: String, tag: String?, date: Int, duration: Int, src: String = "kw"): List<Cand> =
        YouTube.search(q, SearchOptions(type = 1, sort = 3, date = date, duration = duration)).items
            .filterIsInstance<Video>().filter { !it.short && it.lengthSec !in 1..SHORT_MAX }
            .map { Cand(it, src, tag) }

    /**
     * your recent searches, when Home may use them: not with learning or history off, nor in a private moment, and
     * only in the main profile (the list is shared by every profile, and a profile of its own stays on its words)
     */
    private fun recentSearches(): List<String> {
        val s = store.settings.value
        return if (store.quiet || s.learnOff || s.historyOff || Profiles.active(store).isNotEmpty()) emptyList()
        else s.recentSearches.take(10)
    }

    /** a subscribed channel's most popular uploads (its Videos tab, Popular), or nothing when the channel has no such chip */
    private suspend fun channelPopular(cid: String): List<Cand> {
        val tok = YouTube.channel(cid, YouTube.Tab.VIDEOS).popular ?: return emptyList()
        return YouTube.browseMore(tok).items.filterIsInstance<Video>().filter { !it.short }.take(15).map { Cand(it, "subpop") }
    }

    private suspend fun search(q: String, src: String, tag: String?, shorts: Boolean): List<Cand> =
        YouTube.search(q, if (shorts) YouTube.Filter.SHORT else YouTube.Filter.VIDEOS).items
            .filterIsInstance<Video>()
            .filter { if (shorts) it.short || it.lengthSec in 1..SHORT_MAX else !it.short }
            .map { Cand(it, src, tag) }

    /** Starter topics for an empty profile. */
    val topics = listOf(
        "Music", "Gaming", "News", "Science", "Technology", "Cooking", "Travel", "Sports", "Comedy",
        "Movies", "Podcasts", "Documentaries", "Fitness", "Art", "Nature", "Cars", "Anime", "Education", "DIY", "Finance",
    )

    fun needsTopics(): Boolean {
        val t = store.taste.value
        val lib = store.lib.value
        // a new profile starts empty, whatever the library holds
        return t.kw.isEmpty() && (Profiles.active(store).isNotEmpty() && t.ch.isEmpty() || lib.hist.isEmpty() && lib.subs.isEmpty())
    }

    // these gather and rank hundreds of videos: off the main thread, so a slow TV box stays responsive
    suspend fun home(n: Int = 60, skip: Set<String> = emptySet()): List<Video> = withContext(Dispatchers.Default) {
        val t = store.taste.value
        val lib = store.lib.value
        val cands = ArrayList<Cand>()
        // videos related to what you watched recently (remembered when you watched them)
        for ((_, list) in t.related) cands += list.map { Cand(it.video(), "rel") }
        // subscriptions: the last two weeks. M28: asked again when the last full ask is over half an hour old (before,
        // Home kept the first answer for the whole run), and asked beside the searches below instead of before them
        val subsJob = async {
            val all = if (now() - feed.updated < 1800) feed.cached().ifEmpty { null } else null
            // with something kept already, Home waits at most 6 s for the new ask (on a slow day the kept list is used)
            // M32 F24: a cancel (Home left) passes through, a failure falls back to what is kept
            suspend fun ask() = try { feed.all() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            val fresh = if (all != null) null else if (feed.cached().isNotEmpty()) withTimeoutOrNull(6_000) { ask() } else ask()
            (all ?: fresh ?: feed.cached())
                .filter { it.channelId in lib.subs && !it.short && now() - it.publishedAt < 14 * 86400 }
        }
        // the words you like: five of your top fifteen, drawn at random by weight (the square root,
        // so the strongest doesn't win every time), so each refresh searches a different mix; and
        // the two you favour at this time of the week
        val top = t.kw.entries.filter { it.value > 0.5 }.sortedByDescending { it.value }.take(15).toMutableList()
        val drawn = ArrayList<String>()
        while (drawn.size < 5 && top.isNotEmpty()) {
            var r = rnd.nextDouble() * top.sumOf { sqrt(it.value) }
            val i = top.indexOfFirst { r -= sqrt(it.value); r <= 0 }.let { if (it < 0) top.size - 1 else it }
            drawn += top.removeAt(i).key
        }
        val now = t.kwTime[Learn.bucket()].orEmpty().entries.filter { it.value > 0.8 && it.key !in drawn }
            .sortedByDescending { it.value }.take(2).map { it.key }
        val liked = drawn + now
        // each word is searched either as YouTube ranks it or by view count (this year, this month or ever, and in the
        // length you watch most when one stands out), chosen anew each refresh: popular videos of the kinds you like
        // The choice holds for the hour (and the channels below for six), so opening the app again uses the cached
        // searches; a pull to refresh (clearCache) moves to the next choice.
        val kinds = Kinds.shares(lib.hist, lib.pos)
        // a length band for the view-count search only for 4-20 or 20-60 minutes: "under 4 minutes" would be mostly Shorts
        val longest = kinds?.let { k -> (1..2).maxByOrNull { k[it] }?.takeIf { k[it] >= 0.45 } }
        val hour = now() / 3600
        val plans = liked.map { kw ->
            val r = Random(kw.hashCode() * 31L + hour + refreshes * 7919L)
            if (r.nextDouble() < 0.5) Triple(kw, -1, 0)
            else Triple(kw, listOf(5, 5, 4, 0)[r.nextInt(4)], if (longest != null && r.nextBoolean()) intArrayOf(1, 3, 2)[longest] else 0)
        }
        val kwPools = plans.map { (kw, date, dur) ->
            async {
                if (date < 0) pool("kw:$kw", 3600) { search(kw, "kw", kw, false) }
                else pool("kwv:$kw:$date:$dur", 3600) { searchPopular(kw, kw, date, dur) }
            }
        }
        // the most popular uploads of two subscribed channels, drawn by how much you like them
        val subIds = lib.subs.keys.filter { it !in t.hiddenChannels }.sorted().toMutableList()
        val subRnd = Random(now() / (6 * 3600) + refreshes * 7919L)
        val subPicks = ArrayList<String>()
        while (subPicks.size < 2 && subIds.isNotEmpty()) {
            fun w(cid: String) = sqrt((1.0 + (t.ch[cid] ?: 0.0)).coerceAtLeast(0.3))
            var r = subRnd.nextDouble() * subIds.sumOf { w(it) }
            val i = subIds.indexOfFirst { r -= w(it); r <= 0 }.let { if (it < 0) subIds.size - 1 else it }
            subPicks += subIds.removeAt(i)
        }
        val subPop = subPicks.map { cid -> async { pool(slowPools, "subpop:$cid", 6 * 3600) { channelPopular(cid) } } }
        // two of your last four searches, searched again as the whole phrase, either as YouTube ranks it or by view
        // count this year; the view-count ones keep only videos with most of the search's words in the title
        val qRnd = Random(hour * 13 + refreshes * 7919L + 1)
        // (a search that is one of the liked words above is already searched there)
        val likedSet = liked.map { it.lowercase() }.toSet()
        val qPlans = recentSearches().filter { it.trim().lowercase() !in likedSet }.take(4).shuffled(qRnd).take(2)
            .map { it to qRnd.nextBoolean() }
        val qPools = qPlans.map { (phrase, byViews) ->
            async {
                val key = phrase.lowercase()
                // the row's title shows the search as you typed it
                if (!byViews) pool("q:$key", 3600) { search(phrase, "q", phrase, false) }
                else pool("qv:$key", 3600) {
                    val words = SearchRank.words(phrase)
                    // half or more of the search's words in the title or channel name
                    searchPopular(phrase, phrase, 5, 0, "q").filter { SearchRank.match(words, it.v) >= 0.5 }
                }
            }
        }
        // channels you like but aren't subscribed to
        val likedCh = t.ch.entries.sortedByDescending { it.value }.filter { it.value > 1.5 && it.key !in lib.subs }.map { it.key }.take(4)
        val chPools = likedCh.map { cid -> async { pool("ch:$cid", 3600) { feed.channel(cid, 3600).filter { !it.short }.map { Cand(it, "chan") } } } }
        // neighbour channels: ones YouTube lists beside the videos of two or more different channels you
        // watched (several of your channels agreeing on one is "made for the same audience")
        val watchedCh = lib.hist.take(300).associate { it.id to it.authorId }
        val near = HashMap<String, MutableSet<String>>()
        for ((vid, list) in t.related) {
            val src = watchedCh[vid]?.takeIf { it.isNotEmpty() } ?: continue
            for (m in list) if (m.authorId.isNotEmpty() && m.authorId != src) near.getOrPut(m.authorId) { HashSet() } += src
        }
        val neighbours = near.entries.filter { (cid, from) ->
            from.size >= 2 && cid !in lib.subs && cid !in likedCh && cid !in t.hiddenChannels && (t.ch[cid] ?: 0.0) > -1.0
        }.sortedByDescending { it.value.size }.take(3).map { it.key }
        val nearPools = neighbours.map { cid -> async { pool("near:$cid", 3600) { feed.channel(cid, 3600).filter { !it.short }.take(6).map { Cand(it, "near") } } } }
        cands += subsJob.await().map { Cand(it, "sub") }
        cands += kwPools.awaitAll().flatten() + chPools.awaitAll().flatten() + nearPools.awaitAll().flatten() +
            subPop.awaitAll().flatten() + qPools.awaitAll().flatten()
        if (cands.size < 30) {
            // a profile of its own stays on its words; the main one may wander into any topic
            val any = Profiles.active(store).isEmpty() || liked.isEmpty()
            val seeds = (liked + (if (any) topics.shuffled(rnd) else emptyList())).distinct().take(4)
            cands += seeds.map { q -> async { pool("seed:$q", 3600) { search(q, "pop", q, false) } } }.awaitAll().flatten()
        }
        if (sources.size > 4000) sources.clear()
        for (c in cands) if (c.v.id !in sources) sources[c.v.id] = c.src to (c.tag ?: "")
        kotlinx.coroutines.currentCoroutineContext().ensureActive()     // M32 F24: Home was left: nothing is counted as shown
        rank(cands, n, skip, t, lib.hist.associate { it.id to it }, shorts = false)
            .also { if (skip.isEmpty()) shown(it.take(SEEN_FIRST)) }
    }

    /** where Home's videos came from (subscriptions, related, a liked word...), for the 2.0 home's rows */
    private val sources = Sys.concurrentMap<String, Pair<String, String>>()
    fun sourceOf(id: String): Pair<String, String?>? = sources[id]?.let { it.first to it.second.ifEmpty { null } }

    /**
     * Discover: what you'd never be shown otherwise. Popular videos from topics you haven't
     * shown interest in, ranked without your taste (only what you've watched is left out).
     */
    suspend fun discover(n: Int = 40, skip: Set<String> = emptySet()): List<Video> = withContext(Dispatchers.Default) {
        val liked = store.taste.value.kw.keys.map { it.lowercase() }.toSet()
        val fresh = topics.filter { it.lowercase() !in liked }.shuffled(rnd).take(6)
        val cands = fresh.map { q -> async { pool("disc:$q", 3600) { search(q, "pop", q, false) } } }.awaitAll().flatten()
        rank(cands, n, skip, Taste(), store.lib.value.hist.associate { it.id to it }, shorts = false, personal = false)
    }

    /**
     * [seeds]: Shorts just watched to the end or liked. YouTube's own Shorts list after each of them
     * (what its app plays next) joins the pools; without any, the Shorts liked last start it.
     */
    suspend fun shorts(n: Int = 10, skip: Set<String> = emptySet(), seeds: List<String> = emptyList()): List<Video> = withContext(Dispatchers.Default) {
        val t = store.taste.value
        val lib = store.lib.value
        val cands = ArrayList<Cand>()
        val from = seeds.ifEmpty { lib.likes.filter { it.len in 1..SHORT_MAX }.map { it.id } }.distinct().take(2)
        val reels = from.map { id -> async { pool("reel:$id", 1800) { YouTube.shortsAfter(id).items.map { Cand(it, "reel") } } } }
        cands += feed.cached().filter { it.short }.map { Cand(it, "sub") }
        val likedCh = t.ch.entries.sortedByDescending { it.value }.filter { it.value > 0.5 && it.key !in lib.subs }.map { it.key }.take(6)
        val likedKw = t.kw.entries.sortedByDescending { it.value }.filter { it.value > 0.5 }.map { it.key }.take(5)
        val jobs = likedCh.map { cid -> async { pool("sch:$cid", 3600) { feed.channel(cid, 3600).filter { it.short }.map { Cand(it, "chan") } } } } +
            likedKw.map { kw -> async { pool("skw:$kw", 1800) { search("$kw #shorts", "kw", kw, true) } } } +
            listOf(async { pool("spop", 1800) { search("#shorts", "pop", null, true) } })
        cands += jobs.awaitAll().flatten()
        cands += reels.awaitAll().flatten()
        val seen = t.seen.filterValues { now() - it < 30 * 86400 }.keys
        rank(cands.filter { it.v.id !in seen }, n, skip, t, emptyMap(), shorts = true)
    }

    internal fun rank(
        items: List<Cand>, n: Int, skip: Set<String>, t: Taste, hist: Map<String, Meta>, shorts: Boolean, personal: Boolean = true,
    ): List<Video> {
        val lib = store.lib.value
        // what Home showed before counts in Discover too, so it reads the stored counts rather than [t] (empty there);
        // M34 F14: so do "Not interested" and "Don't recommend this channel"
        val shownT = store.taste.value
        val hiddenV = t.hiddenVideos.toSet() + shownT.hiddenVideos + lib.dislikes + skip
        val hiddenC = t.hiddenChannels.toSet() + shownT.hiddenChannels
        // in a profile of its own, a subscription counts only as much as the profile likes its channel
        val subBonus = if (Profiles.active(store).isEmpty()) 0.6 else 0.0
        val bonus = mapOf("sub" to subBonus, "subpop" to subBonus * 0.6, "rel" to 0.5, "reel" to 0.5, "chan" to 0.4,
            "near" to 0.35, "q" to 0.35, "kw" to 0.25, "pop" to 0.0)
        // what you searched for lately, newest first, weighed a little less each step back (Home only)
        // (only the words that say what a search is about: "how to" alone would match half of YouTube)
        val searches = if (personal && !shorts) recentSearches().map { Learn.words(it).toSet() }.filter { it.isNotEmpty() } else emptyList()
        val nowSec = now()
        val kinds = if (shorts || !personal) null else Kinds.shares(lib.hist, lib.pos)
        // the words you favour at this time of the week
        val nowKw = t.kwTime[Learn.bucket()].orEmpty()
        // enough watched to know: popular videos with nothing to do with you sink (subscriptions never)
        val mature = lib.hist.size >= 80
        val topicOf = HashMap<String, String?>()
        val best = HashMap<String, Pair<Double, Cand>>()
        // M28: the best plain score of each video and the pools it came from, apart: the old way added 0.15 on top of the
        // last total each time, so a video listed beside ten watched videos gained 1.5 and pushed everything else down
        val base = HashMap<String, Double>()
        val from = HashMap<String, MutableSet<String>>()
        // momentum: a channel in two or more of the last ten videos watched is what you're into right now
        val recent = lib.hist.take(10).groupingBy { it.authorId }.eachCount()
        for (c in items) {
            val v = c.v
            if (v.id in hiddenV || v.channelId in hiddenC) continue
            var lower = 0.0
            if (!shorts) {
                // already watched most of it
                val p = lib.pos[v.id]
                if (p != null && (p.getOrNull(1) ?: 0) > 0 && p[0] > (p[1] * 0.8)) continue
                if (v.id in hist && p == null) continue
                // opened and left early: a little lower, it can come back
                if (p != null && (p.getOrNull(1) ?: 0) > 0 && p[0] > p[1] * 0.15) lower += 0.2
                // a subscription's upload of the last three days sinks a little but stays: it's news you asked for
                val n = timesShown(shownT, v.id, nowSec)
                val newSub = c.src == "sub" && v.publishedAt > 0 && nowSec - v.publishedAt < 3 * 86400
                if (n >= 3.95 && !newSub) continue
                lower += if (newSub) 0.15 * n.coerceAtMost(4.0) else 0.35 * n
            }
            // momentum, but a binge of one channel (5 of the last 10) gets tired instead
            val rc = recent[v.channelId] ?: 0
            if (v.channelId.isNotEmpty()) { if (rc >= 5) lower += 0.1 else if (rc >= 2) lower -= 0.15 }
            val toks = Learn.tokens(v.title, listOfNotNull(c.tag))
            val titleWords = Learn.words(v.title)       // (once, for both uses)
            val ws = titleWords.filter { it !in toks }
            val n = (toks.size + ws.size).coerceAtLeast(1).toDouble()
            // tags count fully, the title's words half
            val kw = (toks.sumOf { t.kw[it] ?: 0.0 } + 0.5 * ws.sumOf { t.kw[it] ?: 0.0 }) / sqrt(n)
            // how well it matches one of your recent searches (the best one, newer searches count more)
            val have = if (searches.isEmpty()) emptySet() else SearchRank.wordsOf(v)
            var sm = 0.0
            for ((i, q) in searches.withIndex()) sm = maxOf(sm, SearchRank.match(q, have) * (1.0 - 0.08 * i))
            // how relevant it is to you, 0..1: where it came from (your subscriptions, related to what you watched),
            // your liked words in its own title (not the word a search was made with), its channel, your searches.
            // Popularity counts in full only for relevant videos, so popular videos off your topics can't crowd them out.
            val tTags = Learn.tokens(v.title)
            val tWords = titleWords.filter { it !in tTags }
            val titleKw = (tTags.sumOf { t.kw[it] ?: 0.0 } + 0.5 * tWords.sumOf { t.kw[it] ?: 0.0 }) /
                sqrt((tTags.size + tWords.size).coerceAtLeast(1).toDouble())
            val srcRel = when (c.src) { "sub", "subpop" -> 0.8; "rel", "reel" -> 0.7; "chan", "near" -> 0.5; else -> 0.0 }
            val relevant = maxOf(srcRel, tanh(titleKw.coerceAtLeast(0.0) / 1.5), tanh((t.ch[v.channelId] ?: 0.0).coerceAtLeast(0.0) / 3), sm)
            val pop = Pop.score(v, nowSec)
            val popTerm = 0.9 * pop * (if (personal && !shorts && pop > 0) 0.35 + 0.65 * relevant else 1.0)
            // the kind of video (by length) you watch most gets a lift, a kind you never watch sinks a little
            val kind = kinds?.let { k -> Kinds.band(v.lengthSec, v.live).takeIf { it >= 0 }?.let { 0.8 * (k[it] - 0.2) } } ?: 0.0
            val ctx = (toks + ws).sumOf { nowKw[it] ?: 0.0 } / sqrt(n)
            if (mature && c.src == "pop" && kw <= 0.05 && (t.ch[v.channelId] ?: 0.0) <= 0.0) lower += 0.35
            // its topic, for the limit per topic: the search word that found it, else its strongest liked word
            topicOf[v.id] = c.tag?.lowercase() ?: (toks + ws).filter { (t.kw[it] ?: 0.0) > 0.5 }.maxByOrNull { t.kw[it] ?: 0.0 }
            val fresh = v.publishedAt > 0 && now() - v.publishedAt < 3 * 86400
            // channel and words are squashed (tanh) so one favourite channel can't fill the page; popularity weighs
            // about as much as either (see Pop), so popular videos of the kinds you like come first
            val s = 1.6 * tanh((t.ch[v.channelId] ?: 0.0) / 3) + 1.5 * tanh(kw / 2.5) + 0.3 * ctx.coerceIn(-2.0, 3.0) +
                (bonus[c.src] ?: 0.0) + popTerm + 0.7 * sm + kind + (if (fresh) 0.25 else 0.0) - lower
            val old = best[v.id]
            // the same video from several pools: keep the best score plus a little for each other pool, two at most
            val prev = base[v.id]
            val top = if (prev == null) s else maxOf(prev, s)
            base[v.id] = top
            val pools = from.getOrPut(v.id) { HashSet() }.apply { add(c.src + ":" + (c.tag ?: "")) }
            best[v.id] = (top + 0.15 * minOf(pools.size - 1, 2)) to (if (old == null || prev == null || s > prev) c else old.second)
        }
        // drawn rather than sorted (Gumbel top-k: as if picked one by one, each with odds growing with its score), so
        // the best still lead but each refresh mixes in others near them
        val ranked = best.values.map { (sc, c) -> (sc + TEMPERATURE * gumbel()) to c }.sortedByDescending { it.first }
        val explore = ranked.filter { it.second.src == "pop" || it.second.src == "kw" }.map { it.second }.shuffled(rnd).toMutableList()
        val out = ArrayList<Video>()
        val perCh = HashMap<String, Int>()
        val ids = HashSet<String>()
        val perChMax = if (shorts) 2 else 3
        // titles nearly the same as one already taken (re-uploads, "part 2" of the same clip) are left out
        val words = ArrayList<Set<String>>()
        val perTopic = HashMap<String, Int>()
        fun wordsOf(title: String) = Learn.letterRuns(title.lowercase()).filter { it.length >= 2 }.toSet()
        fun alike(a: Set<String>, b: Set<String>): Boolean {
            if (a.size < 3 || b.size < 3) return false
            val both = a.count { it in b }
            return both.toDouble() / (a.size + b.size - both) >= 0.6
        }
        fun take(c: Cand): Boolean {
            val v = c.v
            if (v.id in ids || (perCh[v.channelId] ?: 0) >= perChMax && v.channelId.isNotEmpty()) return false
            if ((t.ch[v.channelId] ?: 0.0) <= -3) return false       // channels you keep skipping
            val w = wordsOf(v.title)
            if (words.any { alike(it, w) }) return false
            // at most three of one topic in the first twenty, so one interest can't fill the page
            val topic = topicOf[v.id]
            if (topic != null && out.size < 20 && (perTopic[topic] ?: 0) >= 3) return false
            if (topic != null) perTopic[topic] = (perTopic[topic] ?: 0) + 1
            words += w
            out += v; ids += v.id
            perCh[v.channelId] = (perCh[v.channelId] ?: 0) + 1
            return true
        }
        for ((_, c) in ranked) {
            if (out.size >= n) break
            if (out.size % 5 == 4) {        // every 5th slot: something new
                while (explore.isNotEmpty()) if (take(explore.removeAt(explore.size - 1))) break
                if (out.size >= n) break
            }
            take(c)
        }
        return out
    }

    private fun gumbel(): Double = -ln(-ln(rnd.nextDouble().coerceIn(1e-12, 1 - 1e-12)))

    private companion object {
        const val TEMPERATURE = 0.35
        /** the cards a fresh Home shows before any scrolling on the tablet (the featured ones and the first rows) */
        const val SEEN_FIRST = 12
    }

    /** pulls to refresh this session: each moves the hourly choices of searches and channels on */
    @Volatile private var refreshes = 0
    /** a pull to refresh: every kept search is asked again. M28: marked as run out instead of thrown away, so a search
     *  that fails right then (a bad connection) still gives its last answer instead of a thinner Home */
    fun clearCache() {
        refreshes++
        for (e in pools.entries) e.setValue(0L to e.value.second)
    }
}
