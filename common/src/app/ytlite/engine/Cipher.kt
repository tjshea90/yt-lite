package app.ytlite.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile

/**
 * Runs yt-dlp's EJS solver (common/ejs) on YouTube's player script. Supplied by the platform:
 * Android a hidden WebView; elsewhere none yet, and the videos that need it stay unplayable there.
 */
interface JsSolver {
    /** reads a player script, ready to answer its challenges; false when it couldn't */
    suspend fun load(playerJs: String): Boolean
    /** each challenge's answer, keyed "n:<challenge>" and "sig:<challenge>"; null when it failed */
    suspend fun solve(n: List<String>, sig: List<String>): Map<String, String>?
    /** true while a player script is loaded; asking counts as use, so an idle solver that frees its memory waits a little longer */
    fun holdsPlayer(): Boolean = true
    /** gives its memory back now (the system is short of it); the next [load] starts again */
    fun trim() {}
    /** what runs the script, for the diagnostics ("WebView", "QuickJS") */
    val name: String get() = "solver"
    /** how the last script was got ready ("kept copy", "first read of this player"), for the diagnostics */
    val detail: String get() = ""
    /** true while a person is waiting for this solver (the account page's check): it runs at normal priority then, in the background otherwise */
    fun interactive(on: Boolean) {}
    /** M37: the player script this solver kept from before, ready much sooner than a new one; null when there is none (or reading one is quick anyway) */
    suspend fun kept(): KeptPlayer? = null
    /** loads what [kept] told of; false when it couldn't */
    suspend fun loadKept(): Boolean = false
    /** the script loaded now is this player: remembered with the kept copy */
    suspend fun remember(player: KeptPlayer) {}
}

/** a player script a solver has kept: YouTube's id for it, its signature timestamp, and when it was last seen to be the one YouTube serves ([currentAt], s) */
data class KeptPlayer(val id: String, val sts: Int, val currentAt: Long)

/**
 * The first of [make]'s solvers that manages to load the script: a browser engine where the system has a modern one, another
 * engine where it hasn't. [make] is asked when the first script comes (it looks at the system's WebView, which costs a call).
 */
class SolverChain(private val make: () -> List<JsSolver>) : JsSolver {
    @Volatile private var made: List<JsSolver>? = null
    @Volatile private var active: JsSolver? = null
    private fun solvers(): List<JsSolver> = made ?: make().also { made = it }

    override suspend fun load(playerJs: String): Boolean {
        for (s in solvers()) if (s.load(playerJs)) { active = s; return true }
        active = null
        return false
    }
    override suspend fun solve(n: List<String>, sig: List<String>): Map<String, String>? = active?.solve(n, sig)
    // (the first one's: what a later one kept is not looked at while the first may still load the script itself)
    override suspend fun kept(): KeptPlayer? = solvers().firstOrNull()?.kept()
    override suspend fun loadKept(): Boolean = solvers().firstOrNull()?.let { s -> s.loadKept().also { if (it) active = s } } == true
    override suspend fun remember(player: KeptPlayer) { active?.remember(player) }
    override fun holdsPlayer(): Boolean = active?.holdsPlayer() == true
    override fun trim() { made?.forEach { it.trim() } }
    override fun interactive(on: Boolean) { made?.forEach { it.interactive(on) } }
    override val name: String get() = active?.name ?: "none"
    override val detail: String get() = active?.detail ?: ""
}

/**
 * The web player's challenges, for the clients whose stream links come locked: each link's
 * signature ("s", scrambled) and its "n" parameter (without the right answer YouTube slows the
 * download to a crawl or refuses it). The answers come from the player script YouTube's own pages
 * use, run by [JsSolver]; the script changes every week or two, so its id is checked every few
 * hours and a new one is loaded when it appears.
 *
 * Needed by the TV client only, which is the one that still serves what the token-free clients
 * call "not available": videos made for kids, and some labels' music videos (found in a
 * extractor, which uses the same client for them).
 */
object Cipher {
    @Volatile var solver: JsSolver? = null
    private val lock = Mutex()
    @Volatile private var player: String? = null
    private var sts = 0
    private var checkedAt = 0L
    private var failedAt = 0L
    private const val RECHECK_S = 6 * 3600L
    private const val RETRY_S = 20 * 60L
    /** a kept player that was YouTube's own within these days still opens its links (yt-dlp gave every user one old player for weeks, 2025-09) */
    private const val KEPT_GOOD_S = 7 * 86400L
    /** a newer player is read once no video has asked for this long: reading it takes the solver half a minute, and the next video would wait for that */
    internal var refreshAfterMs = 60_000L
    /** where the player's id and script come from; the tests point it at a local server */
    internal var origin = "https://www.youtube.com"
    /** tests: the last check [sec] seconds earlier than it was */
    internal fun ageCheckForTest(sec: Long) { checkedAt -= sec }
    internal fun resetForTest(s: JsSolver?) { solver = s; player = null; sts = 0; checkedAt = 0; failedAt = 0; quickSts = 0; quickAt = 0; unsure = false; refreshFrom = 0; askedAt = 0; refreshing?.cancel(); refreshing = null }
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36"

    val available: Boolean get() = solver != null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var warming: Deferred<Int?>? = null

    /**
     * [ready], without making a play wait for a cold solver: reading a player for the first time takes 20 s on a Go tablet's small cores
     * (a kept copy a few seconds). It is asked in a job of its own, and null comes back when it isn't ready within [ms]; the job goes on,
     * so the next video finds it ready. Asked again while it runs, it is the same job (never a second read).
     */
    suspend fun readyWithin(ms: Long): Int? {
        val job = synchronized(this) { warming?.takeIf { it.isActive } ?: scope.async { ready() }.also { warming = it } }
        return try {
            withTimeoutOrNull(ms) { job.await() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** the id of the player script YouTube serves now; null when it can't be read */
    private suspend fun currentPlayerId(): String? = runCatching {
        val api = Net.get("$origin/iframe_api", mapOf("User-Agent" to UA))
        Regex("""player\\?/([0-9a-f]{8})""").find(api)?.groupValues?.get(1)
    }.getOrNull()

    /** the TV player: since 2026-11 the main web player can't be solved outside a browser (yt-dlp moved the same way) */
    private suspend fun playerScript(id: String): String? =
        runCatching { Net.get("$origin/s/player/$id/tv-player-ias.vflset/tv-player-ias.js", mapOf("User-Agent" to UA)) }.getOrNull()
            ?: runCatching { Net.get("$origin/s/player/$id/player_ias.vflset/en_US/base.js", mapOf("User-Agent" to UA)) }.getOrNull()

    /** more than 5 digits (YouTube's "tcl" player, late 2026) is cut to the first 5, as yt-dlp does (#18126) */
    private fun timestampOf(js: String): Int? = Regex("""signatureTimestamp[=:](\d+)""").find(js)?.groupValues?.get(1)?.take(5)?.toIntOrNull()

    // the number alone, for [timestamp]: written by [ready] too, read without the lock a cold read of the script holds for a minute
    @Volatile private var quickSts = 0
    @Volatile private var quickAt = 0L
    private val quickLock = Mutex()

    /**
     * The player's signature timestamp alone: the number a TV question carries, without the solver reading the script. A cold read takes a
     * minute on a Go tablet, and the account page need not wait for it to ask what the account gets. null when there is no solver (no TV
     * path on this device) or the script could not be read. The script is downloaded for it (and again by [ready]); the number is kept six hours.
     */
    suspend fun timestamp(): Int? {
        if (solver == null) return null
        if (quickSts != 0 && Sys.nowMs() / 1000 - quickAt < RECHECK_S) return quickSts
        return quickLock.withLock {
            if (quickSts != 0 && Sys.nowMs() / 1000 - quickAt < RECHECK_S) return@withLock quickSts
            val id = currentPlayerId()
            val t = id?.let { playerScript(it) }?.let(::timestampOf) ?: return@withLock quickSts.takeIf { it != 0 }
            quickSts = t; quickAt = Sys.nowMs() / 1000
            t
        }
    }

    /** M37: the player in the solver is one kept from before, and YouTube may serve a newer one by now ([refresh] finds out) */
    @Volatile internal var unsure = false
        private set
    /** the id of the player in the solver */
    internal val loaded: String? get() = player
    /** the solver still works with player [id], and that is YouTube's own */
    internal fun sureOf(id: String?): Boolean = !unsure && player == id
    /** links made with player [id] were turned away: true when there is another one in the solver by now (looks for a newer one first, when [id] was only kept) */
    internal suspend fun renewed(id: String?): Boolean {
        if (id == null) return false
        // (another one by now, or none: the solver lost it meanwhile, and [ready] brings one back)
        if (player != id || solver?.holdsPlayer() != true) return true
        refresh()
        // (none: the newer one is there but can't be read, so there is nothing better than the kept one)
        return player.let { it != null && it != id }
    }
    private var refreshing: Job? = null
    /** when a video last asked (ms) */
    @Volatile private var askedAt = 0L
    /** not before then (s): a newer player the solver could not read, or not answer with, would fail again, half a minute of work each time */
    private var refreshFrom = 0L

    /**
     * The player's signature timestamp, with its script loaded in the solver; null when there is none. [soon] is told the timestamp as soon as
     * it is known, before the solver reads the script (which takes seconds, or half a minute): YouTube can be asked meanwhile.
     */
    suspend fun ready(soon: (Int) -> Unit = {}): Int? = lock.withLock {
        val s = solver ?: return@withLock null
        askedAt = Sys.monoMs()
        val now = Sys.nowMs() / 1000
        // the solver could not read the script a moment ago (an old engine, no memory): not again for every video
        if (failedAt != 0L && now - failedAt < RETRY_S) return@withLock null
        if (!s.holdsPlayer()) player = null     // the solver gave its memory back: the script is read again
        if (player != null && now - checkedAt < RECHECK_S) return@withLock sts
        // M37: a player kept from before does at once what a new one does after half a minute: it is used now, and the newer one, if there is
        // one, is read when the video has its links
        val kept = s.kept()?.takeIf { now - it.currentAt in 0 until KEPT_GOOD_S }
        if (kept != null && (player == null || player == kept.id)) {
            if (player == null) soon(kept.sts)
            if (player != null || s.loadKept()) {
                player = kept.id; sts = kept.sts
                unsure = true
                if (now >= refreshFrom && refreshing?.isActive != true) refreshing = scope.launch {
                    while (true) { val left = askedAt + refreshAfterMs - Sys.monoMs(); if (left <= 0) break; delay(left) }
                    runCatching { refresh() }       // (nobody waits for it: also a tablet that has no memory left for it goes on with the kept one)
                }
                return@withLock sts
            }
        }
        val id = currentPlayerId()
        if (id == null) return@withLock if (player != null) sts else null
        // M32 F18: "checked" only once the check succeeded: a new player id whose script could not be had is tried again in 5 minutes,
        // not after RECHECK_S with the old script meanwhile
        if (id == player) { current(s, now); return@withLock sts }
        val retrySoon = { checkedAt = now - RECHECK_S + 300 }
        val js = playerScript(id) ?: run { retrySoon(); return@withLock if (player != null) sts else null }
        val t = timestampOf(js) ?: run { retrySoon(); return@withLock if (player != null) sts else null }
        soon(t)
        if (!s.load(js)) { failedAt = Sys.nowMs() / 1000; return@withLock null }
        failedAt = 0L
        player = id; sts = t
        current(s, now)
        quickSts = t; quickAt = Sys.nowMs() / 1000
        sts
    }

    /** a challenge for trying a player out */
    private const val TEST = "thFastPreTest"

    /**
     * M28: an answer equal to the challenge, or the solver's "enhanced_except_..." error text, means the solver failed on it: a link with it is
     * throttled or refused, so it counts as no answer
     */
    private fun answered(n: String, answer: String?): Boolean = answer != null && answer != n && !answer.startsWith("enhanced_except")

    /** [player], loaded in [s], is the one YouTube serves [now] */
    private suspend fun current(s: JsSolver, now: Long) {
        checkedAt = now
        unsure = false
        player?.let { s.remember(KeptPlayer(it, sts, now)) }
    }

    /**
     * M37: is the kept player in the solver still YouTube's own? If not, the new one is read in its place. Returns whether another player is
     * loaded now. (What fails here is tried again with a later video: until then the kept one goes on.)
     */
    internal suspend fun refresh(): Boolean {
        if (!unsure || Sys.nowMs() / 1000 < refreshFrom || solver?.holdsPlayer() != true) return false
        val id = currentPlayerId() ?: return false
        // fetched before the lock is taken: a video that asks meanwhile does not wait for the download
        val js = if (id == player) null else playerScript(id) ?: return false
        return lock.withLock {
            val s = solver ?: return@withLock false
            val now = Sys.nowMs() / 1000
            if (!unsure || player == null || now < refreshFrom || !s.holdsPlayer()) return@withLock false
            if (id == player) { current(s, now); return@withLock false }
            val t = js?.let(::timestampOf) ?: return@withLock false
            // a script the solver can't read, or can't answer with (that it loaded only says that its text ran): the kept player goes on, and the
            // next look is later
            val loads = s.load(js)
            if (!loads || !answered(TEST, s.solve(listOf(TEST), emptyList())?.get("n:$TEST"))) {
                player = null
                // (a solver that gave its memory back in between says nothing about the script, which is kept by now)
                if (!loads) refreshFrom = now + RETRY_S else if (s.holdsPlayer()) refreshFrom = now + RECHECK_S
                return@withLock false
            }
            player = id; sts = t
            current(s, now)
            quickSts = t; quickAt = now
            true
        }
    }

    /**
     * Unlocks a TV answer's formats in place of their "signatureCipher" and "n": each format's
     * playable URL by its index in [formats]; formats it couldn't unlock are left out.
     */
    suspend fun urls(formats: List<kotlinx.serialization.json.JsonElement>): Map<Int, String> {
        val s = solver ?: return emptyMap()
        class Locked(val i: Int, val base: String, val sp: String, val sig: String?)
        val locked = formats.mapIndexedNotNull { i, f ->
            f.at("url").str?.let { return@mapIndexedNotNull Locked(i, it, "", null) }
            val c = f.at("signatureCipher").str ?: f.at("cipher").str ?: return@mapIndexedNotNull null
            val q = query(c)
            val url = q["url"] ?: return@mapIndexedNotNull null
            Locked(i, url, q["sp"] ?: "signature", q["s"])
        }
        val sigs = locked.mapNotNull { it.sig }.distinct()
        val ns = locked.mapNotNull { query(it.base.substringAfter('?', ""))["n"] }.distinct()
        val answers = s.solve(ns, sigs) ?: return emptyMap()
        val out = HashMap<Int, String>()
        for (l in locked) {
            var u = l.base
            if (l.sig != null) u += "&" + l.sp + "=" + enc(answers["sig:" + l.sig] ?: continue)
            val n = query(u.substringAfter('?', ""))["n"]
            if (n != null) u = withParam(u, "n", answers["n:$n"]?.takeIf { answered(n, it) } ?: continue)
            out[l.i] = u
        }
        return out
    }

    /** how long the link waits behind the start ad the answer placed (YouTube refuses it until then; about 0.8 of the skip offset) */
    fun prerollMs(d: kotlinx.serialization.json.JsonElement?): Long =
        d.at("adPlacements").arr.filter { it.at("adPlacementRenderer.config.adPlacementConfig.kind").str == "AD_PLACEMENT_KIND_START" }
            .maxOfOrNull { p -> (p.at("adPlacementRenderer.renderer.instreamVideoAdRenderer.skipOffsetMilliseconds").str?.toLongOrNull()?.let { it * 8 / 10 } ?: 8000L) }
            ?.coerceAtMost(8000L) ?: 0L

    /** [url] with its [key] parameter set to [value] */
    private fun withParam(url: String, key: String, value: String): String {
        val base = url.substringBefore('?')
        val parts = url.substringAfter('?', "").split('&').filter { it.isNotEmpty() && it.substringBefore('=') != key }
        return base + "?" + (parts + (key + "=" + enc(value))).joinToString("&")
    }

    private fun query(q: String): Map<String, String> = q.split('&').mapNotNull { kv ->
        val k = kv.substringBefore('=', "").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        k to dec(kv.substringAfter('=', ""))
    }.toMap()

    private fun dec(s: String): String {
        val b = s.replace('+', ' ')
        val out = ArrayList<Byte>()
        var i = 0
        while (i < b.length) {
            val ch = b[i]
            if (ch == '%' && i + 2 < b.length) {
                val h = b.substring(i + 1, i + 3).toIntOrNull(16)
                if (h != null) { out += h.toByte(); i += 3; continue }
            }
            ch.toString().encodeToByteArray().forEach { out += it }
            i++
        }
        return out.toByteArray().decodeToString()
    }

    private fun enc(s: String): String = buildString {
        for (b in s.encodeToByteArray()) {
            val c = (b.toInt() and 0xff).toChar()
            if (c.isLetterOrDigit() && c.code < 128 || c in "-_.~") append(c)
            else append('%').append(((b.toInt() and 0xff) or 0x100).toString(16).substring(1).uppercase())
        }
    }
}
