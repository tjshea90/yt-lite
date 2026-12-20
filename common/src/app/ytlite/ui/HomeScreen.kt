package app.ytlite.ui

import app.ytlite.engine.Sys
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.ytlite.engine.Item
import app.ytlite.engine.Video
import app.ytlite.data.storeJson
import kotlinx.coroutines.withContext
import app.ytlite.rec.Learn
import app.ytlite.rec.Profiles
import kotlinx.coroutines.launch

/**
 * The last Home, kept on disk: shown the moment the app opens instead of grey shapes, while the fresh feed
 * loads behind it and then takes its place (and still there with no connection). Only the main feed, and only
 * for the taste profile it was made for.
 */
@kotlinx.serialization.Serializable
private data class HomeSnap(val profile: String = "", val videos: List<SnapVideo> = emptyList())

@kotlinx.serialization.Serializable
private data class SnapVideo(
    val id: String, val title: String = "", val author: String = "", val channelId: String = "", val lengthSec: Int = 0,
    val viewsText: String = "", val views: Long = 0, val publishedText: String = "", val publishedAt: Long = 0,
    val live: Boolean = false, val short: Boolean = false, val avatar: String = "",
)

private fun AppState.homeSnapFile() = platform.cacheDir / "home.json"

internal suspend fun AppState.readHomeSnap(): List<Video> = withContext(Sys.IO) {
    runCatching {
        val fs = okio.FileSystem.SYSTEM
        val f = homeSnapFile()
        if (!fs.exists(f)) return@runCatching emptyList()
        val snap = storeJson.decodeFromString(HomeSnap.serializer(), fs.read(f) { readUtf8() })
        if (snap.profile != store.settings.value.profile) emptyList()
        else snap.videos.map { Video(it.id, it.title, it.author, it.channelId, it.lengthSec, it.viewsText, it.views, it.publishedText, it.publishedAt, it.live, it.short, it.avatar) }
    }.getOrDefault(emptyList())
}

internal suspend fun AppState.saveHomeSnap(items: List<Item>) = withContext(Sys.IO) {
    runCatching {
        val videos = items.filterIsInstance<Video>().take(60).map {
            SnapVideo(it.id, it.title, it.author, it.channelId, it.lengthSec, it.viewsText, it.views, it.publishedText, it.publishedAt, it.live, it.short, it.avatar)
        }
        val fs = okio.FileSystem.SYSTEM
        val f = homeSnapFile()
        f.parent?.let { fs.createDirectories(it) }
        fs.write(f) { writeUtf8(storeJson.encodeToString(HomeSnap.serializer(), HomeSnap(store.settings.value.profile, videos))) }
    }
}

/** Remembered across visits to the tab so going back to Home doesn't reshuffle it. */
private object HomeCache {
    val items = mutableStateListOf<Item>()
    var at = 0L
    /** a fresh Home that came in by itself while the list was being scrolled: kept for the "New videos" button, not swapped in under the finger */
    var pending by mutableStateOf<List<Item>?>(null)
}

/** what the chips over the home feed (drawn with the top tabs, one row) ask the feed to do */
object HomeCtl {
    var show: (Boolean) -> Unit = {}
    var fresh: () -> Unit = {}
    var changed: () -> Unit = {}
}

@Composable
fun HomeScreen(app: AppState) {
    if (app.store.settings.value.homeOff) {
        FeedOff(tr("The home feed is off"), tr("Search for what you came for, or open your subscriptions.")) {
            Button(onClick = { app.go(Screen.Search()) }) { Text(tr("Search")) }
            TextButton(onClick = { app.go(Screen.Subs) }) { Text(tr("Subscriptions")) }
        }
        return
    }
    val profile = app.store.settings.state.collectAsState().value.profile
    var askTopics by remember(profile) { mutableStateOf(app.rec.needsTopics()) }
    if (askTopics) {
        TopicPicker(app) { askTopics = false }
        return
    }
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // M32 F39: which load failed while a list was on screen (the next page, or a fresh Home), for the Try again button below
    var failedMore by remember { mutableStateOf(false) }
    // the list was dragged during this visit: a fresh Home that loads by itself then waits behind the "New videos" button
    var touched by remember { mutableStateOf(false) }
    val drags = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput && available.y != 0f) touched = true
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }
    fun swapIn(fresh: List<Item>) {
        HomeCache.pending = null
        HomeCache.items.clear()
        HomeCache.items.addAll(fresh.distinctBy { it.id })
    }
    // a fresh Home asked for (pulled down, a chip tapped again, Discover or a profile switched) while another load was still running:
    // that one's result then goes straight on the screen, or is thrown away and loaded again when the mode or profile changed meanwhile
    var asked by remember { mutableStateOf(false) }
    /** auto: the load the screen starts by itself (on opening, or after 30 minutes away), not one the user asked for */
    suspend fun load(more: Boolean, auto: Boolean = false) {
        if (loading) { if (!more && !auto) asked = true; return }
        loading = true; error = null
        if (!more && !auto) asked = false
        val discover = app.discover
        val profile = app.store.settings.value.profile
        var again = false
        try {
            // M32 F33: one id set per page (the add below was a list scan per new video), and Home stops growing at 500
            val skip: HashSet<String> = if (more) HomeCache.items.mapTo(HashSet()) { it.id } else HashSet()
            if (more && skip.size >= 500) return
            val got = if (discover) app.rec.discover(40, skip) else app.rec.home(40, skip)
            if (discover != app.discover || profile != app.store.settings.value.profile) { again = !more; return }
            val waited = asked
            if (!more) asked = false
            if (more) HomeCache.items.addAll(got.filter { skip.add(it.id) })
            else if (auto && !waited && touched && HomeCache.items.isNotEmpty()) HomeCache.pending = got.distinctBy { it.id }
            else swapIn(got)
            HomeCache.at = Sys.nowMs()
            if (!more && !discover) app.saveHomeSnap(HomeCache.pending ?: HomeCache.items.toList())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: tr("Something went wrong"); failedMore = more
        } finally {
            loading = false
            // (a fresh Home asked for during a load of the next page is loaded now)
            if (again || asked) scope.launch { load(false) }
        }
    }
    LaunchedEffect(Unit) {
        // the app just opened: the last Home at once, while the fresh one loads (HomeCache.at stays 0, so it does)
        if (HomeCache.items.isEmpty() && HomeCache.at == 0L && !app.discover) {
            val last = app.readHomeSnap()
            if (HomeCache.items.isEmpty()) HomeCache.items.addAll(last)
        }
        if (HomeCache.items.isEmpty() || Sys.nowMs() - HomeCache.at > 30 * 60_000) load(false, auto = true)
    }
    // the chip already chosen, tapped again, brings a fresh feed (as does the refresh at the end)
    HomeCtl.fresh = { app.rec.clearCache(); scope.launch { load(false) }; Unit }
    HomeCtl.show = { discover ->
        if (app.discover == discover) HomeCtl.fresh()
        else { app.discover = discover; HomeCache.pending = null; HomeCache.items.clear(); scope.launch { load(false) } }
    }
    HomeCtl.changed = { HomeCache.pending = null; HomeCache.items.clear(); app.rec.clearCache(); scope.launch { load(false) } }
    when {
        HomeCache.items.isEmpty() && loading -> Skeleton()
        HomeCache.items.isEmpty() && error != null -> Problem(error!!) { scope.launch { load(false) } }
        HomeCache.items.isEmpty() -> Empty(tr("Nothing to show yet. Search for something you like"))
        else -> Box(Modifier.fillMaxSize().nestedScroll(drags)) {
            HomeFeed(
                HomeCache.items, app, loading = loading,
                onEnd = { load(true) },
                hero = LocalLook.current == 1 && !app.discover,
                refresh = { app.rec.clearCache(); load(false) },
                header = {
                    // the chips (All, Discover, the region...) are in the one row of tabs above the page
                    if (app.discover) Text(tr("Videos from topics you don't usually watch. Your likes aren't used here."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    else ResumeCard(app)
                },
            )
            // M32 F39: a failed load under a list on screen was silent (the end of the list just stopped); it says so and can try again
            if (error != null && !loading) androidx.compose.material3.FilledTonalButton(
                onClick = { val more = failedMore; error = null; scope.launch { load(more) } },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
            ) { Text(tr(if (failedMore) "Couldn't load more. Try again" else "Couldn't refresh. Try again")) }
            // the fresh Home waits here until it is asked for: tapped, it takes the list's place and the list goes back to the top
            HomeCache.pending?.let { fresh ->
                androidx.compose.material3.FilledTonalButton(
                    onClick = { swapIn(fresh); touched = false; app.homeKey++ },
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                ) { Text(tr("New videos")) }
            }
        }
    }
}

fun profileLabel(name: String) = name.ifEmpty { tr("Main") }

/** Imports a profile file; shows what it was added as, or returns null (nothing said) when it isn't one. */
fun importProfile(app: AppState, text: String): String? =
    Profiles.import(app.store, text, tr("Imported"))?.also { n ->
        app.toast(tr("Imported the profile “{p}”").replace("{p}", n))
    }

/** the home feed is built again next time (after a profile changed elsewhere) */
fun clearHome() = HomeCache.items.clear()

/**
 * Taste profiles (rec/Profiles): a chip with the one in use, the others and a new one in its menu.
 * With only the main profile it is just the icon.
 */
@Composable
fun ProfilePicker(app: AppState, changed: () -> Unit) {
    val s by app.store.settings.state.collectAsState()
    val parked by app.store.profiles.state.collectAsState()
    val names = remember(s.profile, parked) { Profiles.names(app.store) }
    var open by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    Box {
        Chip(false, onClick = { open = true }, label = if (names.size > 1) profileLabel(s.profile) else "", icon = Sym.Psychology.outline)
        DropdownMenu(open, onDismissRequest = { open = false }) {
            for (n in names) DropdownMenuItem(
                text = { Text(profileLabel(n)) },
                leadingIcon = { if (n == s.profile) androidx.compose.material3.Icon(Sym.Check.outline, null) },
                onClick = { open = false; if (n != s.profile) { Profiles.switch(app.store, n); changed() } },
            )
            DropdownMenuItem(text = { Text(tr("New profile")) }, leadingIcon = { androidx.compose.material3.Icon(Sym.Add.outline, null) },
                onClick = { open = false; naming = true })
            DropdownMenuItem(text = { Text(tr("Manage profiles")) }, leadingIcon = { androidx.compose.material3.Icon(Sym.Settings.outline, null) },
                onClick = { open = false; app.go(Screen.Learned) })
        }
    }
    if (naming) NameDialog(tr("New profile"), "", { naming = false }) { name ->
        if (name in names) app.toast(tr("That name is already used"))
        else { Profiles.switch(app.store, name); changed() }
    }
}

/** What a page shows when its feed is switched off in Settings → Focus. */
@Composable
fun FeedOff(title: String, sub: String, actions: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp, bottom = 20.dp))
            actions()
        }
    }
}

/** First start: a few topics give the recommender something to begin with. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TopicPicker(app: AppState, done: () -> Unit) {
    val picked = remember { mutableStateListOf<String>() }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 640.dp).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val profile = app.store.settings.state.collectAsState().value.profile
            if (profile.isNotEmpty()) Box(Modifier.padding(bottom = 12.dp)) { ProfilePicker(app) { clearHome(); app.rec.clearCache() } }
            Text(tr("What do you like to watch?"), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(
                tr("Pick a few topics to start. Your recommendations are worked out on this device, from what you watch - nothing leaves it."),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp, bottom = 20.dp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (t in app.rec.topics) {
                    val on = t in picked
                    FilterChip(on, onClick = { if (on) picked.remove(t) else picked.add(t) }, label = { Text(tr(t)) })
                }
            }
            Button(
                onClick = { Learn.pickTopics(app.store, picked.toList()); done() },
                enabled = picked.isNotEmpty(), modifier = Modifier.padding(top = 24.dp),
            ) { Text(tr("Continue")) }
        }
    }
}
