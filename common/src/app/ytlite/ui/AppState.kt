package app.ytlite.ui

import app.ytlite.engine.Sys
import app.ytlite.engine.YouTube
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.ytlite.data.Store
import app.ytlite.engine.InnerTube
import app.ytlite.engine.Remote
import app.ytlite.engine.ScrollGate
import app.ytlite.engine.Video
import app.ytlite.engine.urlDecode
import app.ytlite.rec.Feed
import app.ytlite.rec.Recommender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Home : Screen
    data object Shorts : Screen
    data object Subs : Screen
    data object Library : Screen
    data object Settings : Screen
    data object Learned : Screen
    data object History : Screen
    data class Search(val query: String = "") : Screen
    data class Watch(val id: String) : Screen
    data class Channel(val id: String, val name: String = "") : Screen
    data class Playlist(val id: String, val title: String = "") : Screen
    /** a list kept on this device: "wl", "likes" or one of your playlists (HP...) */
    data class Local(val key: String) : Screen
    /** the subscribed channels, to remove some or all */
    data object ManageSubs : Screen
    /** videos saved on this device */
    data object Downloads : Screen
    /** one of YouTube's topic pages (TOPICS): Music, Live, News... */
    data class Topic(val key: String) : Screen
    /** the music tab: search, recent songs, albums and artists */
    data object Music : Screen
    /** the music tab's search on a page of its own (the phone's opened-up bar) */
    data object MusicSearch : Screen
    /** the songs you liked and played, the albums and artists you opened */
    data object MusicLibrary : Screen
    /** what is playing as music: the cover, the lyrics, the queue */
    data object NowPlaying : Screen
    data class Album(val id: String, val title: String = "") : Screen
    data class Artist(val id: String, val name: String = "") : Screen
    /** one category of Settings ("display", "player"...); a search through all of them when [query] is set */
    data class SettingsPage(val key: String) : Screen
    /** the TV home's recommendations as a page of their own, more coming as you go down */
    data object Recommended : Screen
    /** the bell: new uploads from the subscriptions since it was last opened */
    data object Notifications : Screen
    /** what a paid YouTube plan sells and YT Lite does for free, each with its switch */
    data object Perks : Screen
}

/** the screens a tab opens: going to one starts over from it (Music and Live are tabs at the top on phones) */
val TABS = listOf(Screen.Home, Screen.Shorts, Screen.Subs, Screen.Library, Screen.Music) + TOP_TOPICS.map { Screen.Topic(it) }

/** [parent]: the app's first window, when this is another one (a video opened with a middle click) */
class AppState(val platform: Platform, val store: Store, private val parent: AppState? = null) {
    /** another window of the app: the library is the first one's, the start-up things (updates, sync, who is watching) are left to it */
    val extra get() = parent != null
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    /** F5: bumped to build the page again, which loads it afresh */
    val reload = androidx.compose.runtime.mutableIntStateOf(0)
    val stack = mutableStateListOf<Screen>(if (store.settings.value.homeOff) Screen.Subs else Screen.Home)
    private val homeRoot: Screen get() = if (store.settings.value.homeOff) Screen.Subs else Screen.Home
    val current: Screen get() = stack.last()
    init {
        // the YouTube visitor identity is kept with the app's data (never in backups or exports)
        InnerTube.identityFile = platform.dataDir / "identity.json"
        Remote.clientsFile = platform.dataDir / "clients.json"
        Remote.appVersion = platform.version
        Remote.restoreClients(sameVersion = !store.settings.value.checkUpdates)
        // the scroll boost: the processor's clock stays up while a list is being scrolled (one hook for the whole app: the first window sets it);
        // letting go is always passed on, so a switch turned off in the middle of a scroll cannot leave it up
        if (parent == null) ScrollGate.onMoving = { on -> if (!on || scrollBoostOn()) platform.boostCpu(on) }
    }

    /** the performance test's: the scroll boost forced on or off for the parts that must run one way or the other, whatever Settings says (null: Settings) */
    @Volatile var scrollBoostForced: Boolean? = null
    /** whether a list that starts moving raises the processor's clock: the test's say, else Settings, else on where Android calls the device low-RAM (a Go tablet) */
    fun scrollBoostOn(): Boolean = ScrollGate.boostWanted(scrollBoostForced, store.settings.value.scrollBoost, platform.lowRam)

    /** full screen on a wide screen: the comments beside the video */
    var fsComments by mutableStateOf(false)
    /** Home shows things outside what you usually watch */
    var discover by mutableStateOf(false)

    /**
     * The YouTube fixes (the client list, see [Remote]): fetched when the app opens, at most once a day unless [now];
     * [quiet]: say nothing when there is nothing to say. A failed fetch is tried again at the next opening, but never while one is
     * still under way (the activity and the first screen both ask) and not more than once an hour (offline, or the file not there yet).
     */
    fun checkForUpdates(now: Boolean = false, quiet: Boolean = true) {
        val set = store.settings.value
        if (!now) {
            if (!set.checkUpdates || Sys.nowMs() - set.checkedAt < Remote.DAY) return
            if (Sys.nowMs() - lastFixTry < 3_600_000L) return
        }
        // M32 F48: a tap on "Check now" said nothing until the answer came (and nothing at all while a check was already running)
        if (!fixCheckRunning.compareAndSet(false, true)) { if (!quiet) toast(tr("Checking for YouTube fixes…")); return }
        lastFixTry = Sys.nowMs()
        if (!quiet) toast(tr("Checking for YouTube fixes…"))
        scope.launch {
            val ok = try { Remote.refreshClients() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { false } finally { fixCheckRunning.set(false) }
            if (ok) store.settings.update { it.copy(checkedAt = Sys.nowMs()) }
            if (!quiet) toast(tr(if (ok) "YouTube fixes are up to date" else "Couldn't check for YouTube fixes"))
        }
    }
    private val fixCheckRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var lastFixTry = 0L

    val feed = Feed(store)
    val rec = Recommender(store, feed)
    /** the player in use: this device's own, or a TV's while casting */
    val player by lazy { SwitchPlayer(platform.player, scope) }
    val casting by lazy { Casting(this) }
    val playback = Playback(this)
    /** videos saved to watch without internet */
    val offline by lazy { Offline(this) }
    val snackbar = SnackbarHostState()

    var fullscreen by mutableStateOf(false)
    /** the last search as it was left (its filters, results and scroll), for when Back returns to it */
    internal var lastSearch: SearchMemo? = null
    /** Android picture-in-picture: only the video is drawn */
    var pip by mutableStateOf(false)
    /** Settings → About → Performance test: the app measures itself and writes one report (PerfTest.kt) */
    val perf by lazy { PerfTest(this) }
    /**
     * Set by the page frame (App.kt) while its auto-hiding bars exist: shows (true) or hides (false) them as a finger scrolling the list would.
     * Programmatic scrolling does not go through the nested-scroll chain that does it, so the performance test calls this in step with its own
     * scrolling; null when there are no such bars on the screen.
     */
    var perfBars: ((Boolean) -> Unit)? = null
    /** the Shorts screen's keys while it is open (up and down change the Short) */
    var shortsKeys: ((androidx.compose.ui.input.key.Key) -> Boolean)? = null

    /** Shorts are hidden everywhere: by their own switch or by calm mode */
    val noShorts: Boolean get() = store.settings.value.let { it.calm || it.hideShorts }

    /** how the last page change went, for its animation: 1 forward, -1 back, 0 to a tab */
    var lastMove = 0
    /** Android 14+'s back gesture under way (predictive back): 0..1 how far, and from which side; the page shrinks to it */
    var backPeek by mutableStateOf(0f)
    var backFromRight by mutableStateOf(false)
    /** counts taps on the tab that is already open: its list goes back to the top (Refreshable) */
    var reselect by androidx.compose.runtime.mutableIntStateOf(0)
        private set
    /** counts presses of the Home key (desktop): the page's list goes back to the top, without reloading */
    var homeKey by androidx.compose.runtime.mutableIntStateOf(0)

    /** the pages Back left, newest last: Forward opens them again; going anywhere else forgets them */
    val ahead = mutableStateListOf<Screen>()

    /** there is a page to go back to (the side menu's Back button) */
    val canBack: Boolean get() = stack.size > 1 || stack.lastOrNull() != homeRoot

    fun forward(): Boolean {
        if (fullscreen || ahead.isEmpty()) return false
        val s = ahead.removeAt(ahead.size - 1)
        lastMove = 1
        // a video that was closed meanwhile is opened again
        if (s is Screen.Watch && playback.video?.id != s.id) playback.open(Video(s.id, ""))
        if (s is Screen.Watch) stack.removeAll { it is Screen.Watch }
        stack.add(s)
        return true
    }

    fun go(s: Screen) {
        // the page that is already on top is not stacked again (the Settings gear on Settings, a double tap)
        if (s !in TABS && s !is Screen.Watch && s !is Screen.Search && stack.lastOrNull() == s) return
        ahead.clear()
        if (s in TABS) {
            if (stack.size == 1 && stack[0] == s) { reselect++; return }
            lastMove = 0
            stack.clear(); stack.add(s)
            return
        }
        lastMove = 1
        // opening the video that is already open just returns to it
        if (s is Screen.Watch) stack.removeAll { it is Screen.Watch }
        stack.add(s)
    }

    /**
     * Opens [s] as one of the pages of the tab [root] (the phone's opened-up bar): the tab stays
     * underneath, so Back from it returns to the tab.
     */
    fun goUnder(root: Screen, s: Screen) {
        if (s == root) { go(root); return }
        ahead.clear()
        lastMove = if (stack.firstOrNull() == root) 1 else 0
        stack.clear(); stack.add(root); stack.add(s)
    }

    /** false when there is nowhere to go back to (the app may close) */
    /** what's open on the page in front (a panel, lyrics...): Back closes the newest one first; see BackHook */
    val backHooks = mutableListOf<() -> Boolean>()

    fun back(hooks: Boolean = true): Boolean {
        if (hooks) {
            for (h in backHooks.toList().asReversed()) if (h()) return true
        }
        if (fullscreen) { setFull(false); return true }
        if (stack.size > 1) { lastMove = -1; ahead.add(stack.removeAt(stack.size - 1)); return true }
        if (stack.last() != homeRoot) { lastMove = 0; stack[0] = homeRoot; return true }
        return false
    }

    fun setFull(on: Boolean) {
        fullscreen = on
        if (on) platform.fullscreenPortrait(playback.stream?.video?.maxByOrNull { it.height }?.let { it.height > it.width } == true)
        platform.setFullscreen(on)
    }

    /** the TV has asked "Who's watching?" since it opened (or there is only one person) */
    var whoAsked by mutableStateOf(parent != null)

    /** the list of chapters is open (kept here, not in the player's controls: they hide while the video plays) */
    var chaptersOpen by mutableStateOf(false)

    /** someone else uses the app now: their library, recommendations and settings.
     *  M32 F2: the files are read and written on [Sys.IO] (about 11 flushes and 10 file copies, they ran on the main thread); a second
     *  tap meanwhile is ignored; nothing on the screen changes until the switch is done; a person whose files can't be read is not switched to */
    suspend fun switchPerson(id: String): Boolean {
        if (id == store.people.value.current) return true
        if (switching) return false
        switching = true
        try {
            playback.close()
            val ok = kotlinx.coroutines.withContext(Sys.IO) { store.switchPerson(id) }
            if (!ok) { toast(tr("Couldn't switch: that person's files could not be read")); return false }
            clearHome(); rec.clearCache(); clearMusicSession(); lastSearch = null; FirstComments.clear()
            bellAskedAt = null
            stack.clear(); stack.add(homeRoot)
            return true
        } finally { switching = false }
    }
    private var switching = false

    /** when the bell last asked for the subscription feed ([Sys.monoMs]); null: not yet */
    var bellAskedAt: Long? = null

    /** a Short opened from a list: the Shorts player starts on it (then goes on with others) */
    var shortFirst: Video? = null

    /** [implicit]: [queue] is the feed it was tapped in (Playback.open) */
    fun watch(v: Video, queue: List<Video> = emptyList(), implicit: Boolean = false) {
        // a middle click: in a window of its own
        // a Short plays upright in the Shorts player, as on YouTube, not in the wide video page
        if (v.short && !noShorts) {
            playback.close()
            shortFirst = v
            // on top of where it was tapped, so Back returns there (the Shorts tab itself starts over)
            ahead.clear(); lastMove = 1
            if (current != Screen.Shorts) stack.add(Screen.Shorts)
            return
        }
        playback.open(v, queue, implicit = implicit)
        go(Screen.Watch(v.id))
    }

    /** a downloader app (YTDLnis, Seal) takes the link; without one, say which to get */
    fun download(v: Video) {
        if (!platform.externalDownload("https://www.youtube.com/watch?v=${v.id}")) toast(tr("Install YTDLnis or Seal to download videos"))
    }

    /** A link in a description or a post: YouTube's own (videos, channels, playlists, #tags) open here, the rest in the browser. */
    fun openLink(url: String) {
        val u = if (url.startsWith("www.")) "https://$url" else url
        if (!Regex("^https?://([\\w-]+\\.)?(youtube\\.com|youtu\\.be)/", RegexOption.IGNORE_CASE).containsMatchIn(u)) {
            platform.openExternal(u); return
        }
        Regex("/hashtag/([^/?#]+)").find(u)?.let { go(Screen.Search("#" + urlDecode(it.groupValues[1]))); return }
        // M32 F24: a page changed while the link was looked up: the answer does not open on top of where you went
        val at = stack.size to current
        scope.launch {
            val r = try { YouTube.resolve(u) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            if (stack.size != at.first || current != at.second) return@launch
            when (r?.first) {
                "video" -> watch(Video(r.second, ""))
                "playlist" -> go(Screen.Playlist(r.second))
                "channel" -> go(Screen.Channel(r.second))
                else -> platform.openExternal(u)
            }
        }
    }

    fun share(title: String, url: String) {
        if (!platform.share(title, url)) toast(tr("Link copied"))
    }

    /** a short message at the bottom; a newer one replaces the one showing (quick key presses don't queue up, #107) */
    private var toastJob: kotlinx.coroutines.Job? = null
    fun toast(msg: String) {
        // cancelling the last one takes it off the screen, or out of the queue if it hasn't shown yet
        toastJob?.cancel()
        toastJob = scope.launch { snackbar.showSnackbar(msg) }
    }

    /** a message with a button (Undo, ...), shown a little longer; [onAction] runs when the button is pressed */
    fun toast(msg: String, action: String, onAction: () -> Unit) {
        toastJob?.cancel()
        toastJob = scope.launch {
            val r = snackbar.showSnackbar(msg, actionLabel = action, duration = androidx.compose.material3.SnackbarDuration.Long)
            if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) onAction()
        }
    }
}
