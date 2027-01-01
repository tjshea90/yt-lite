package app.ytlite.engine

import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlin.concurrent.Volatile

/**
 * The app's one look outside Google and YouTube: a single public file in this app's own GitHub repository, at most once a day
 * and only when Settings → "Check for YouTube fixes" is on. Nothing about the user is sent (a plain GET, no identifier).
 *
 * clients.json: the InnerTube clients the player asks for streams. YouTube breaks clients by retiring their versions; with the
 * list fetched here a fix reaches installed apps without a new release. The last good list is kept, and the built-in one is the
 * fallback. (A scheduled workflow in the repository keeps the file current.)
 */
object Remote {
    private const val CLIENTS_URL = "https://raw.githubusercontent.com/tjshea90/yt-lite/main/clients.json"
    const val DAY = 86_400_000L

    /** where the last good client list is kept; set by the app */
    @Volatile var clientsFile: okio.Path? = null

    /** this app's version; set by the app, kept beside the list ([versionFile]) */
    @Volatile var appVersion = ""
    private val versionFile: okio.Path? get() = clientsFile?.let { f -> f.parent?.div("clients.ver") }

    /**
     * the list saved by an earlier check, if any; called once at start. M34 F15: [sameVersion] (the checks are off, so it is never refreshed):
     * only a list this very version saved: an older one would hide the newer one built into an update
     */
    fun restoreClients(sameVersion: Boolean = false) {
        if (sameVersion && runCatching { versionFile?.readTextOrNull() }.getOrNull() != appVersion) return
        runCatching { clientsFile?.readTextOrNull()?.let(::clients) }.getOrNull()?.let { Clients.PLAYERS = it }
    }

    /** fetches the client list; keeps the current one when the file is missing or doesn't make sense. True when a good list came. */
    suspend fun refreshClients(): Boolean {
        val text = runCatching { Net.get(CLIENTS_URL) }.getOrNull() ?: return false
        val list = runCatching { clients(text) }.getOrNull() ?: return false
        Clients.PLAYERS = list
        // (file work: the check is started from the main thread)
        withContext(Sys.IO) { runCatching { clientsFile?.writeText(text); versionFile?.writeText(appVersion) } }
        return true
    }

    /**
     * {"players": [{"name": "VISIONOS", "version": "1.02", "id": 101, "userAgent": "...",
     *               "extra": {"deviceMake": "Apple", ...}}, ...]}  (in the order they are tried)
     */
    internal fun clients(text: String): List<Client>? {
        val list = parse(text).at("players").arr.take(MAX_PLAYERS).mapNotNull { p ->
            Client(
                name = sane(p.at("name").str, 40) ?: return@mapNotNull null,
                version = sane(p.at("version").str, 40) ?: return@mapNotNull null,
                id = p.at("id").int?.takeIf { it in 1..9_999 } ?: return@mapNotNull null,
                userAgent = sane(p.at("userAgent").str, 400) ?: return@mapNotNull null,
                extra = p.at("extra").obj?.entries?.take(20)?.associate { (k, v) ->
                    val prim = v as? JsonPrimitive
                    k to if (prim != null && !prim.isString) prim.content.toIntOrNull() ?: prim.content else v.str?.take(120)?.filterNot(Char::isISOControl) ?: ""
                } ?: emptyMap(),
            )
        }
        return list.takeIf { it.isNotEmpty() }
    }

    private const val MAX_PLAYERS = 12

    /** text that ends up in a request header or the request's JSON: not empty, not longer than [max], no control characters (a line break would split a header) */
    private fun sane(s: String?, max: Int): String? = s?.takeIf { it.length in 1..max && it.none(Char::isISOControl) }
}
