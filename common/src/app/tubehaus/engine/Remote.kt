package app.tubehaus.engine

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

    /** the list saved by an earlier check, if any; called once at start */
    fun restoreClients() {
        runCatching { clientsFile?.readTextOrNull()?.let(::clients) }.getOrNull()?.let { Clients.PLAYERS = it }
    }

    /** fetches the client list; keeps the current one when the file is missing or doesn't make sense. True when a good list came. */
    suspend fun refreshClients(): Boolean {
        val text = runCatching { Net.get(CLIENTS_URL) }.getOrNull() ?: return false
        val list = runCatching { clients(text) }.getOrNull() ?: return false
        Clients.PLAYERS = list
        runCatching { clientsFile?.writeText(text) }
        return true
    }

    /**
     * {"players": [{"name": "VISIONOS", "version": "1.02", "id": 101, "userAgent": "...",
     *               "extra": {"deviceMake": "Apple", ...}}, ...]}  (in the order they are tried)
     */
    internal fun clients(text: String): List<Client>? {
        val list = parse(text).at("players").arr.mapNotNull { p ->
            Client(
                name = p.at("name").str ?: return@mapNotNull null,
                version = p.at("version").str ?: return@mapNotNull null,
                id = p.at("id").int ?: return@mapNotNull null,
                userAgent = p.at("userAgent").str ?: return@mapNotNull null,
                extra = p.at("extra").obj?.mapValues { (_, v) ->
                    val prim = v as? JsonPrimitive
                    if (prim != null && !prim.isString) prim.content.toIntOrNull() ?: prim.content else v.str ?: ""
                } ?: emptyMap(),
            )
        }
        return list.takeIf { it.isNotEmpty() }
    }
}
