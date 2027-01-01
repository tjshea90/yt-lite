package app.ytlite.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Where the sign-in is kept between starts. The platform encrypts it (Android Keystore). */
interface TokenVault {
    fun load(): String?
    /** null forgets it; false: it could not be kept, so the sign-in lasts only until the app closes */
    fun save(value: String?): Boolean
}

/** What the person types at google.com/device on another device (or this one) to approve the sign-in */
class DeviceCode internal constructor(
    internal val deviceCode: String,
    val userCode: String,
    val url: String,
    val expiresAtMs: Long,
    val intervalSec: Int,
    internal val clientId: String,
    internal val clientSecret: String,
)

enum class Poll { PENDING, SLOW_DOWN, DONE, DENIED, EXPIRED, FAILED }

/** the result of [Account.probe]: a report with no secrets in it, and whether Premium-only formats were seen */
class Probe(val ok: Boolean, val premium: Boolean, val report: String)

/**
 * Signing in to a YouTube account the way a TV does it: the TV app's own client (id and secret read from YouTube's TV page at
 * run time, never kept in the source), a code the person approves on any other device, and a token that goes only to youtube.com.
 * No password is typed on this tablet and no WebView is involved. The token is accepted by the TV client (TVHTML5) of
 * [InnerTube]; with a Premium account that client plays without the start ad and may offer Premium's own formats.
 *
 * Secrets: the tokens are never logged or shown. [TokenVault] keeps them encrypted.
 */
object Account {
    private const val UA = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
    private const val GRANT_DEVICE = "http://oauth.net/grant_type/device/1.0"
    private val JSON = "application/json".toMediaType()

    // where the sign-in talks to; the tests point these at a local server
    internal var tvPageUrl = "https://www.youtube.com/tv"
    internal var originBase = "https://www.youtube.com"
    internal var oauthBase = "https://www.youtube.com/o/oauth2"
    internal var revokeUrl = "https://oauth2.googleapis.com/revoke"

    private class Tokens(
        val access: String, val refresh: String, val expSec: Long,
        val clientId: String, val clientSecret: String, val scope: String, val sinceSec: Long,
    )

    @Volatile private var vault: TokenVault? = null
    @Volatile private var tokens: Tokens? = null
    @Volatile private var loaded = false
    /** false when the vault could not keep the tokens (they live only in memory then) */
    @Volatile var kept = true
        private set
    private val lock = Mutex()
    /** counts sign-outs: a renewal that started before one must not sign the person back in */
    private val generation = java.util.concurrent.atomic.AtomicLong()
    /** M39: held for a moment while [tokens] and [generation] change together (never across the vault or the network) */
    private val state = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val signedInFlow = MutableStateFlow(false)

    /**
     * How long a sign-in waits for the platform's vault to keep the tokens before it goes on in memory only. The vault is the
     * Android Keystore, a slow and sometimes stuck part of a cheap tablet: it must not be able to hang the screen.
     */
    internal var vaultPatienceMs = 8_000L

    // ------------------------------------------------------------------ what the sign-in did: a short log for the report, steps and times only

    private val trail = ArrayDeque<String>()
    private var trailT0 = 0L
    private var lastNote = ""
    @Volatile private var polls = 0

    private fun trailStart() = synchronized(trail) { trail.clear(); trailT0 = Sys.nowMs(); lastNote = ""; polls = 0 }

    private fun note(s: String) = synchronized(trail) {
        if (trailT0 == 0L) trailT0 = Sys.nowMs()
        if (trail.size >= 24) trail.removeFirst()
        trail.addLast("+" + (Sys.nowMs() - trailT0) / 1000 + " s  " + s)
    }

    /** an answer that comes back every few seconds (the same "not yet") is noted once, with the try it first came on */
    private fun noteChange(key: String, text: String = key) {
        synchronized(trail) { if (key == lastNote) return; lastNote = key }
        note(text)
    }

    internal fun trailText(): String = synchronized(trail) { trail.joinToString("\n") { "  $it" } }

    /** for the screens: true while there is a sign-in. Never waits for the vault: it is read in the background (at [attach]) */
    val signedIn: StateFlow<Boolean> get() { if (!loaded) scope.launch { ensureLoaded() }; return signedInFlow }

    /** set once Premium-only formats were seen in an answer to this account (kept with the tokens, until sign-out) */
    val premium: Boolean get() { ensureLoaded(); return premiumSeen }
    @Volatile private var premiumSeen = false

    private fun now() = Sys.nowMs() / 1000

    /** tests: back to a clean state with this vault */
    internal fun resetForTest(v: TokenVault?) {
        vault = v; tokens = null; loaded = false; premiumSeen = false; kept = true; signedInFlow.value = false
        vaultPatienceMs = 8_000L; trailStart()
    }

    /** the platform's vault; the tokens are read from it in the background, so no screen waits for the Keystore */
    fun attach(v: TokenVault) { vault = v; scope.launch { ensureLoaded() } }

    @Synchronized private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val gen = generation.get()
        val raw = vault?.load()
        val t = raw?.let(::decode) ?: return
        val prem = runCatching { parse(raw).at("prem").bool }.getOrDefault(false)
        synchronized(state) {
            if (gen != generation.get() || tokens != null) return       // signed in anew, or out, while the vault was slow
            tokens = t
            premiumSeen = prem
            signedInFlow.value = true
        }
    }

    val isSignedIn: Boolean get() { ensureLoaded(); return tokens != null }

    /** when the sign-in was made (seconds since 1970), 0 when signed out */
    val sinceSec: Long get() { ensureLoaded(); return tokens?.sinceSec ?: 0 }

    private fun encode(t: Tokens): String = buildJsonObject {
        put("v", 1); put("access", t.access); put("refresh", t.refresh); put("exp", t.expSec)
        put("cid", t.clientId); put("sec", t.clientSecret); put("scope", t.scope); put("since", t.sinceSec); put("prem", premiumSeen)
    }.toString()

    private fun decode(s: String): Tokens? = runCatching {
        val o = parse(s)
        Tokens(
            o.at("access").str ?: return null, o.at("refresh").str ?: return null, o.at("exp").long ?: 0,
            o.at("cid").str ?: return null, o.at("sec").str ?: return null, o.at("scope").str ?: "", o.at("since").long ?: 0,
        )
    }.getOrNull()

    /** the sign-in is kept by the platform's vault, within [vaultPatienceMs]; then (and only then) the screens see it */
    // M39: [gen] is the count of sign-outs from BEFORE these tokens were asked for, and [replaces] the ones they renew: signed out (or in anew) since, they are dropped (false)
    private suspend fun store(t: Tokens, gen: Long, replaces: Tokens? = null): Boolean = withContext(NonCancellable) {
        // YouTube hands these over once: a page closed in this very moment must not lose them
        synchronized(state) {
            if (gen != generation.get() || (replaces != null && tokens !== replaces)) return@withContext false
            tokens = t
            loaded = true
        }
        val ok = keep(encode(t), gen)
        // M32 F7: a sign-out while the vault was writing wins: the screens are not told "signed in" ([keep] has put the file right)
        synchronized(state) {
            if (gen != generation.get()) return@withContext false
            kept = ok
            signedInFlow.value = true
        }
        true
    }

    /** M39: something was written for a sign-in that is over: the file says again what is true now (a new sign-in meanwhile was wiped by the plain delete that stood here) */
    private fun putRight() {
        val v = vault ?: return
        val cur = tokens
        runCatching { v.save(cur?.let(::encode)) }
        if (cur != null && tokens == null) runCatching { v.save(null) }
    }

    /** true when the vault kept [value]; false when it could not, or did not answer in time (the sign-in then lasts until the app closes) */
    private suspend fun keep(value: String, gen: Long): Boolean {
        val v = vault ?: return false
        val job = scope.async {
            val ok = runCatching { v.save(value) }.getOrDefault(false)
            if (gen != generation.get()) putRight()
            ok
        }
        val done = withTimeoutOrNull(vaultPatienceMs) { job.await() }
        if (done == null) {
            note("the vault did not answer within $vaultPatienceMs ms: this sign-in lasts until the app closes")
            // slow, not stuck: when it does finish, the flag follows. M32 F7: a sign-out meanwhile wins: what it wrote late is deleted
            scope.launch {
                if (runCatching { job.await() }.getOrDefault(false) && gen == generation.get()) kept = true
            }
        }
        return done ?: false
    }

    /** signs out of this device: the tokens are forgotten and, best effort, told to Google to be revoked */
    fun signOut(revoke: Boolean = true) {
        ensureLoaded()
        val t = synchronized(state) {
            val was = tokens
            generation.incrementAndGet()
            tokens = null
            premiumSeen = false
            signedInFlow.value = false
            was
        }
        // M32 F7: a file that could not be deleted would sign in again at the next start: tried again a little later, and noted
        if (vault?.save(null) == false) {
            note("could not remove the saved sign-in yet")
            val gen = generation.get()
            scope.launch { delay(3000); if (gen == generation.get() && tokens == null) vault?.save(null) }
        }
        if (t != null && revoke) scope.launch {
            runCatching {
                val req = Request.Builder().url(revokeUrl)
                    .post("token=${java.net.URLEncoder.encode(t.refresh, "UTF-8")}".toRequestBody("application/x-www-form-urlencoded".toMediaType())).build()
                Net.client.newCall(req).execute().close()
            }
        }
    }

    // ------------------------------------------------------------------ the TV client's id and secret, read from YouTube's own TV page

    private class Oauth(val id: String, val secret: String, val scope: String)

    private suspend fun scrapeClient(): Oauth {
        val page = Net.get(tvPageUrl, mapOf("User-Agent" to UA, "Accept-Language" to "en-US"))
        val src = Regex("""id="base-js"[^>]*\ssrc="([^"]+)"""").find(page)?.groupValues?.get(1)
            ?: Regex("""src="(/s/_/kabuki/[^"]+)"""").find(page)?.groupValues?.get(1)
            ?: throw YtError("YouTube's TV page has changed (no script found)", YtError.Kind.OTHER)
        val js = Net.get(if (src.startsWith("http")) src else originBase + src, mapOf("User-Agent" to UA))
        val m = Regex("""\{clientId:"([-\w]+\.apps\.googleusercontent\.com)",\w+:"([-\w]+)",scopes:"([^"]*)"""").find(js)
            ?: throw YtError("YouTube's TV script has changed (no sign-in client found)", YtError.Kind.OTHER)
        return Oauth(m.groupValues[1], m.groupValues[2], m.groupValues[3])
    }

    /** the app's client, with a limit on the whole call: a polling that waits half a minute on a dead connection looks like a freeze */
    private val oauthClient by lazy { Net.client.newBuilder().callTimeout(20, TimeUnit.SECONDS).build() }

    /** one call to YouTube's OAuth server: its status and its JSON answer (an error answer too: the polling lives on those) */
    private suspend fun oauth(path: String, body: JsonObject): Pair<Int, JsonObject?> = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$oauthBase/$path")
            .post(body.toString().toRequestBody(JSON))
            .header("User-Agent", UA).header("Origin", "https://www.youtube.com").header("Referer", "https://www.youtube.com/tv").build()
        try {
            oauthClient.newCall(req).execute().use { r ->
                r.code to runCatching { parse(r.body?.string().orEmpty()) as? JsonObject }.getOrNull()
            }
        } catch (e: java.io.IOException) {
            // a connection the network dropped while the tablet idled: the next call starts a new one
            Net.client.connectionPool.evictAll()
            throw e
        }
    }

    // ------------------------------------------------------------------ signing in

    /** asks YouTube for a code to show; the person approves it at [DeviceCode.url]. Off the main thread: reading YouTube's TV script is work */
    suspend fun begin(): DeviceCode = withContext(Dispatchers.Default) {
        trailStart()
        note("asking YouTube for a sign-in code")
        try {
            val c = scrapeClient()
            val deviceId = java.util.UUID.randomUUID().toString().replace("-", "")
            val (status, j) = oauth("device/code", buildJsonObject {
                put("client_id", c.id); put("scope", c.scope); put("device_id", deviceId); put("model_name", "ytlr::")
            })
            val dc = j.at("device_code").str
            val uc = j.at("user_code").str
            if (status != 200 || dc == null || uc == null) throw YtError("YouTube would not give a sign-in code (HTTP $status)", YtError.Kind.OTHER)
            val interval = (j.at("interval").int ?: 5).coerceAtLeast(3)
            note("code received (to be asked about every $interval s)")
            DeviceCode(
                dc, uc, j.at("verification_url").str ?: "https://www.google.com/device",
                Sys.nowMs() + (j.at("expires_in").long ?: 1800L) * 1000, interval, c.id, c.secret,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            note("no code: " + (e.message ?: e::class.simpleName))
            throw e
        }
    }

    /** the wait before the next [poll]: YouTube's "slow down" adds 5 s, up to 20 s (a wait that grows without end looks like a freeze) */
    internal fun nextWaitMs(wait: Long, r: Poll): Long = if (r == Poll.SLOW_DOWN) (wait + 5_000).coerceAtMost(20_000) else wait

    /**
     * Asks whether the code was approved; DONE means the tokens are in and kept. All of it off the main thread, the keeping too
     * (the Keystore and the disk): the person is looking at the screen while this runs.
     */
    suspend fun poll(d: DeviceCode): Poll = withContext(Dispatchers.IO) {
        if (Sys.nowMs() > d.expiresAtMs) { noteChange("the code ran out"); return@withContext Poll.EXPIRED }
        val n = ++polls
        val gen = generation.get()
        val (status, j) = oauth("token", buildJsonObject {
            put("client_id", d.clientId); put("client_secret", d.clientSecret); put("code", d.deviceCode); put("grant_type", GRANT_DEVICE)
        })
        val access = j.at("access_token").str
        val refresh = j.at("refresh_token").str
        if (access != null && refresh != null) {
            premiumSeen = false
            val t0 = Sys.nowMs()
            val stored = store(Tokens(access, refresh, now() + (j.at("expires_in").long ?: 3600L), d.clientId, d.clientSecret, j.at("scope").str ?: "", now()), gen)
            if (!stored) { note("approved on try $n, but signed out meanwhile"); return@withContext Poll.FAILED }
            note("approved on try $n; the tokens were kept in ${Sys.nowMs() - t0} ms (in the vault: ${if (kept) "yes" else "no"})")
            return@withContext Poll.DONE
        }
        val err = j.at("error").str
        val what = "HTTP $status, " + (if (access != null) "an access token without a refresh token" else "answer: " + (err ?: "none"))
        noteChange(what, "try $n: $what")
        when (err) {
            "authorization_pending" -> Poll.PENDING
            "slow_down" -> Poll.SLOW_DOWN
            "access_denied" -> Poll.DENIED
            "expired_token", "code_expired" -> Poll.EXPIRED
            else -> Poll.FAILED
        }
    }

    // ------------------------------------------------------------------ using it

    /**
     * An access token for the TV client, renewed when it is about to run out; null when signed out. [force]: it was refused,
     * get a new one. With no network a token that still has time is used as it is.
     */
    suspend fun bearer(force: Boolean = false): String? {
        withContext(Dispatchers.IO) { ensureLoaded() }       // a stuck Keystore must never hold the main thread on the monitor
        val first = tokens ?: return null
        if (!force && first.expSec - now() > 120) return first.access
        return lock.withLock {
            val cur = tokens ?: return@withLock null
            // another caller renewed it while this one waited
            if (cur !== first && cur.expSec - now() > 120) return@withLock cur.access
            if (!force && cur.expSec - now() > 120) return@withLock cur.access
            val gen = generation.get()
            try {
                val (_, j) = oauth("token", buildJsonObject {
                    put("client_id", cur.clientId); put("client_secret", cur.clientSecret); put("refresh_token", cur.refresh); put("grant_type", "refresh_token")
                })
                val access = j.at("access_token").str
                if (gen != generation.get()) {
                    // signed out while the renewal was under way: stays signed out
                    null
                } else if (access != null) {
                    if (store(Tokens(access, j.at("refresh_token").str ?: cur.refresh, now() + (j.at("expires_in").long ?: 3600L), cur.clientId, cur.clientSecret, cur.scope, cur.sinceSec), gen, cur)) access else null
                } else {
                    // the grant is gone (access removed on the Google account, or its password changed): signed out for good
                    if (j.at("error").str == "invalid_grant" && tokens === cur) signOut(revoke = false)
                    null
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cur.expSec > now()) cur.access else null
            }
        }
    }

    /** noted by the player code when an answer carried formats only Premium gets */
    internal fun sawPremium() {
        ensureLoaded()
        if (premiumSeen) return
        premiumSeen = true
        // kept across restarts ("auto" plays with the account from the first video on); the Keystore is never asked on the caller's (maybe main) thread
        // M39: after a renewal that is under way, and with the tokens as they are then: it wrote the old ones over the renewed ones
        scope.launch { lock.withLock {
            val (gen, t) = synchronized(state) { generation.get() to tokens }
            if (t == null) return@withLock
            val ok = keep(encode(t), gen)
            if (gen == generation.get()) kept = ok
        } }
    }

    /**
     * The TV client's answer about one video, as far as the report needs it. [error] is set when no answer came (the other fields are
     * empty then); [answered] is false for an answer that carried no formats at all (a video the TV client calls unavailable).
     */
    private class Seen(
        val id: String,
        val music: Boolean,
        val error: String? = null,
        val status: String? = null,
        val reason: String? = null,
        val formats: Int = 0,
        val hls: String? = null,
        val labels: List<String> = emptyList(),
        val itags: List<Int> = emptyList(),
        val ads: List<String> = emptyList(),      // the kinds of the ad placements in the answer; empty: no ads
        val flags: List<String> = emptyList(),
    ) {
        val answered: Boolean get() = error == null && (formats > 0 || hls != null)
        val premiumLabels: List<String> get() = labels.filter { it.contains("Premium", true) }
    }

    /**
     * Long-lived, monetized videos to ask about: a music one (an official music video: its ads stay with Premium Lite) and normal ones
     * (a programming course, a physics channel, an explainer channel: Premium Lite takes their ads out). Several normal ones, so that a
     * video that has no ads of its own is not taken for the membership's doing.
     */
    private val MUSIC_TESTS = listOf("dQw4w9WgXcQ", "9bZkp7q19f0")
    private val PLAIN_TESTS = listOf("rfscVS0vtbw", "42QuXLucH3Q", "h6fcK_fRYaI")

    /**
     * What the ads in the answers say about the membership. YouTube Premium takes them out of every video, Premium Lite out of most
     * (music content, Shorts, search and browsing keep theirs), no membership out of none. [music] and [plain]: for each video that
     * answered, whether its answer carried ads.
     */
    internal fun adPattern(music: List<Boolean>, plain: List<Boolean>): String = when {
        plain.isEmpty() -> "could not tell (no answer about a normal video)"
        plain.any { it } -> "ads on a normal video too: YouTube does not treat this sign-in as ad-free (no Premium or Premium Lite on this account, or the TV player does not see it)"
        music.isEmpty() -> "none on the normal videos (no answer about a music video to compare with)"
        music.any { it } -> "none on normal videos, still on music: how YouTube Premium Lite behaves (full Premium has none on music either)"
        else -> "none on normal videos or on music: how YouTube Premium behaves"
    }

    private suspend fun ask(id: String, music: Boolean, ctx: JsonObject?): Seen = try {
        val d = InnerTube.call("player", buildMap { put("videoId", id); put("contentCheckOk", true); put("racyCheckOk", true); if (ctx != null) put("playbackContext", ctx) }, Clients.TV, authenticated = true)
        val af = d.at("streamingData.adaptiveFormats").arr
        // what the answer itself says about who asked: a yes/no flag each, nothing about the account
        val flags = d.at("responseContext.serviceTrackingParams").arr.flatMap { sp ->
            sp.at("params").arr.mapNotNull { p ->
                val k = p.at("key").str ?: return@mapNotNull null
                if (k.contains("logged_in") || k.contains("premium", true)) k + "=" + (p.at("value").str ?: "") else null
            }
        }.distinct()
        Seen(
            id, music, status = d.at("playabilityStatus.status").str, reason = d.at("playabilityStatus.reason").str,
            formats = af.size, hls = d.at("streamingData.hlsManifestUrl").str,
            labels = af.mapNotNull { it.at("qualityLabel").str }.distinct(), itags = af.mapNotNull { it.at("itag").int }.distinct().sorted(),
            ads = d.at("adPlacements").arr.map { it.at("adPlacementRenderer.config.adPlacementConfig.kind").str?.removePrefix("AD_PLACEMENT_KIND_") ?: "?" },
            flags = flags,
        )
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Seen(id, music, error = e.message ?: e::class.simpleName ?: "error")
    }

    /** one video's lines of the report: all of them for the first that answered, the ones that matter for the others */
    private fun describe(v: Seen, full: Boolean, sb: StringBuilder) {
        sb.append("Video ").append(v.id).append(if (v.music) " (music)" else " (not music)").append(": ")
        if (v.error != null) { sb.append(v.error).append('\n'); return }
        sb.append(v.status)
        v.reason?.let { sb.append(" (").append(it).append(')') }
        sb.append('\n')
        if (!v.answered) return
        if (full) {
            sb.append("  adaptive formats: ").append(v.formats).append('\n')
            sb.append("  quality labels: ").append(v.labels.joinToString(", ")).append('\n')
            sb.append("  itags: ").append(v.itags.joinToString(",")).append('\n')
        }
        sb.append("  ads in the answer: ").append(if (v.ads.isEmpty()) "no" else "yes (" + v.ads.distinct().joinToString(", ") + ")").append('\n')
        if (full) sb.append("  login flags in the answer: ").append(if (v.flags.isEmpty()) "none" else v.flags.joinToString(", ")).append('\n')
        sb.append("  Premium formats in the adaptive list: ").append(if (v.premiumLabels.isEmpty()) "none seen" else v.premiumLabels.joinToString(", ")).append('\n')
    }

    /**
     * Asks the TV client, with the account, about well-known videos, and says what came back: what the ads in the answers say about the
     * membership (Premium takes them out of every video, Premium Lite out of most), whether the Premium-only formats ("1080p Premium")
     * are there, the first answer's quality labels, itags and HLS variants (where YouTube keeps the enhanced-bitrate itag 616), and
     * whether the link solver the TV player needs works here. Nothing secret. [extra] (facts about the device, from the platform) is
     * appended. [onPartial] gets the report as far as the account's own facts go, as soon as they are in: the link solver's first read
     * of a player takes a minute on a Go tablet, and nobody should wait for it to see what the account gets.
     */
    suspend fun probe(extra: () -> String = { "" }, onPartial: ((String) -> Unit)? = null): Probe =
        withContext(Dispatchers.Default) { probeNow(extra, onPartial) }

    private suspend fun probeNow(extra: () -> String, onPartial: ((String) -> Unit)?): Probe {
        val sb = StringBuilder()
        sb.append("Signed in: ").append(if (isSignedIn) "yes" else "no").append('\n')
        sb.append("Token kept on this device: ").append(if (kept) "yes (encrypted)" else "no (memory only)").append('\n')
        // the number a TV question carries, got without the solver reading the whole script: the account's facts come first
        val sts = try {
            Cipher.timestamp()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val ctx = sts?.let {
            kotlinx.serialization.json.buildJsonObject {
                put("contentPlaybackContext", kotlinx.serialization.json.buildJsonObject { put("signatureTimestamp", kotlinx.serialization.json.JsonPrimitive(it)) })
            }
        }
        note("the check: the signature timestamp " + (if (sts != null) "is in" else "is not available"))
        val all = ArrayList<Seen>()
        for (id in MUSIC_TESTS) { val v = ask(id, true, ctx); all += v; if (v.answered) break }
        // one normal video with ads settles it; with none in all of them (or all that answer) it is the ad-free pattern
        for (id in PLAIN_TESTS) { val v = ask(id, false, ctx); all += v; if (v.answered && v.ads.isNotEmpty()) break }
        val answered = all.filter { it.answered }
        val first = answered.firstOrNull()
        val premiumLabels = answered.flatMap { it.premiumLabels }.distinct()
        val prem = premiumLabels.isNotEmpty()      // Premium's formats in an adaptive list: this app plays those
        var hls616 = false                          // itag 616 only in the HLS master: seen, not played yet
        sb.append("Ads: ").append(adPattern(answered.filter { it.music }.map { it.ads.isNotEmpty() }, answered.filter { !it.music }.map { it.ads.isNotEmpty() })).append('\n')
        sb.append("Premium formats (\"1080p Premium\", the higher-bitrate ones): ").append(if (prem) premiumLabels.joinToString(", ") else "none seen").append('\n')
        if (!prem) sb.append("  Nothing wrong for YouTube Premium Lite: it does not include higher-quality video or audio (Google's Premium Lite page). Full Premium lists them here, on the videos that have them.\n")
        sb.append('\n')
        for (v in all) {
            describe(v, full = v === first, sb = sb)
            if (v === first) {
                val hls = v.hls
                if (hls != null) {
                    sb.append("  HLS master: ")
                    try {
                        val m = Net.get(hls, mapOf("User-Agent" to Clients.TV.userAgent))
                        val rows = m.lines().filter { it.startsWith("#EXT-X-STREAM-INF") }.mapNotNull { l ->
                            val res = Regex("""RESOLUTION=(\d+x\d+)""").find(l)?.groupValues?.get(1) ?: return@mapNotNull null
                            val codec = Regex("""CODECS="([^"]*)"""").find(l)?.groupValues?.get(1)?.substringBefore(',')?.substringBefore('.') ?: ""
                            "$res $codec"
                        }.distinct()
                        val hlsItags = Regex("""/itag/(\d+)/""").findAll(m).map { it.groupValues[1].toInt() }.distinct().sorted().toList()
                        sb.append(rows.joinToString(", ")).append('\n')
                        sb.append("  HLS itags: ").append(hlsItags.joinToString(",")).append('\n')
                        if (616 in hlsItags) { hls616 = true; sb.append("  HLS has itag 616 (1080p Premium)\n") }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        sb.append("could not be read (").append(e.message).append(")\n")
                    }
                } else sb.append("  HLS master: none\n")
            }
        }
        if (prem) sawPremium()
        note("the check: " + answered.size + " of " + all.size + " answers had formats; Premium formats " + (if (prem) "seen" else "not seen"))
        // the account's facts are all in: shown now, the slow part follows
        val partial = sb.toString().trimEnd() + "\n\nLink solver for the TV player: reading the player script… (the first read takes a minute or two on this tablet)"
        runCatching { onPartial?.invoke(partial) }
        // the TV player's links come locked: a script is run (in a hidden WebView, or in QuickJS where the WebView is too old) to open them.
        // A person waits for this one, so the solver runs at normal priority meanwhile (in the background it is slower, for a play's sake)
        val t0 = Sys.nowMs()
        Cipher.solver?.interactive(true)
        val ready = try {
            kotlinx.coroutines.withTimeoutOrNull(200_000) { Cipher.ready() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } finally {
            Cipher.solver?.interactive(false)
        }
        val solverMs = Sys.nowMs() - t0
        note("the check: the link solver " + (if (ready != null) "was ready after $solverMs ms" else "is not available (after $solverMs ms)"))
        sb.append('\n').append("Link solver for the TV player: ").append(if (ready != null) "ready in $solverMs ms (${Cipher.solver?.name}${Cipher.solver?.detail?.takeIf { it.isNotEmpty() }?.let { ", $it" } ?: ""})" else "NOT available").append('\n')
        sb.append("Play with the account: ").append(YouTube.accountMode).append(" (Premium formats seen before: ").append(if (premium) "yes" else "no").append(")\n")
        // what the sign-in did and when: steps and times, never a token
        trailText().takeIf { it.isNotEmpty() }?.let { sb.append("Sign-in log:\n").append(it).append('\n') }
        val device = try { extra() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { "" }
        if (device.isNotBlank()) sb.append('\n').append(device.trimEnd())
        return Probe(first?.status == "OK", prem || hls616, sb.toString().trimEnd())
    }
}
