package app.ytlite.ui

import app.ytlite.rec.Learn
import app.ytlite.rec.SearchRank
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import app.ytlite.engine.Video
import app.ytlite.engine.YouTube
import app.ytlite.engine.SearchOptions
import app.ytlite.engine.SearchRefine
import app.ytlite.engine.Sys
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.FlowRow
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** a search as it was left: Back from a result comes to it again, not to a fresh search */
internal class SearchMemo(val query: String, val filter: SearchOptions, val refine: SearchRefine, val pager: Pager<app.ytlite.engine.Item>,
                          val index: Int, val offset: Int)

@Composable
fun SearchScreen(app: AppState, initial: String) {
    // the same search as the one left (Back from a result): its filters, results and place come back
    val memo = remember { app.lastSearch?.takeIf { initial.isNotEmpty() && it.query == initial } }
    var text by remember { mutableStateOf(initial) }
    var query by remember { mutableStateOf(initial) }
    // "Most viewed" on (Settings.sortViews): a new search asks YouTube for its view-count order, over all its results
    var filter by remember { mutableStateOf(memo?.filter ?: SearchOptions(sort = if (app.store.settings.value.sortViews) 3 else 0)) }
    var refine by remember { mutableStateOf(memo?.refine ?: SearchRefine()) }
    var filters by remember { mutableStateOf(false) }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    /** M32 F46: a pasted link is being looked up (it took seconds with nothing on the screen) */
    var resolving by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    // read as state, so switching list/grid or moving the box redraws at once
    val prefs by app.store.settings.state.collectAsState()

    fun submit(q: String) {
        val t = q.trim()
        if (t.isEmpty()) return
        suggestions = emptyList()
        // the box lets go of the keyboard before this screen is replaced: on the iPhone and iPad the keyboard
        // otherwise stays tied to the old box, and nothing typed from the second search on arrived
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        // a normal search: the stack entry, and the light signals for Home (not with history off)
        fun runSearch() {
            query = t
            if (app.stack.lastOrNull() is Screen.Search) app.stack[app.stack.size - 1] = Screen.Search(t)   // (not if you have left while a link was looked up)
            if (!app.store.noHistory) Learn.searched(app.store, t)
            if (!app.store.noHistory) app.store.settings.update { s ->
                s.copy(recentSearches = (listOf(t) + s.recentSearches.filter { !it.equals(t, true) }).take(30))
            }
        }
        // a pasted link opens what it points to
        if (t.startsWith("http") || t.startsWith("@") || t.contains("youtube.com") || t.contains("youtu.be")) {
            scope.launch {
                resolving = true
                // M32 F24: leaving the page cancels the look-up and nothing opens late (runCatching took the cancel for a failure)
                val r = try { YouTube.resolve(t) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null } finally { resolving = false }
                when (r?.first) {
                    "video" -> app.watch(Video(r.second, ""))
                    "playlist" -> app.go(Screen.Playlist(r.second))
                    "channel" -> app.go(Screen.Channel(r.second))
                    else -> {
                        // looked like a link but is not one: an ordinary search (M32 F46: and it says so)
                        if (t.startsWith("http")) app.toast(tr("That didn't open - searching instead"))
                        runSearch()
                    }
                }
            }
            return
        }
        runSearch()
    }

    fun forget(q: String) = app.store.settings.update { s -> s.copy(recentSearches = s.recentSearches - q) }

    LaunchedEffect(text) {
        if (text == query || text.isBlank()) { suggestions = emptyList(); return@LaunchedEffect }
        delay(200)
        val got = try { YouTube.suggestions(text) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { emptyList() }
        // Search pressed while the answer was coming: it must not bring the list back over the results
        if (text.trim() != query) suggestions = got
    }
    LaunchedEffect(Unit) { if (initial.isEmpty()) runCatching { focus.requestFocus() } }

    @Composable
    fun SearchBox(modifier: Modifier = Modifier) {
        Row(modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { app.back() }) { Icon(Sym.ArrowBack.fill, tr("Back")) }
            // a round, filled field (Material 3's search bar), not a boxed outline
            SearchField(text, { text = it; if (it.isEmpty()) runCatching { focus.requestFocus() } }, tr("Search YouTube"),
                Modifier.weight(1f).padding(end = 8.dp).focusRequester(focus), onSearch = { submit(text) })
        }
    }

    val bottom = prefs.searchAtBottom && TOUCH
    Column(Modifier.fillMaxSize()) {
        if (!bottom) SearchBox()
        // the suggestions or the results; with the box at the bottom it sits under them
        Column(Modifier.weight(1f).fillMaxWidth()) {
        // recent searches: all of them in an empty box, the ones that match above the suggestions while typing
        val recent = prefs.recentSearches.filter { text.isBlank() || (it.startsWith(text.trim(), true) && !it.equals(text.trim(), true)) }
            .take(if (text.isBlank()) 30 else 3)
        val typing = text.isNotBlank() && text != query
        if (resolving) { Busy(Modifier.fillMaxWidth().padding(32.dp)); return@Column }
        if (suggestions.isNotEmpty() || (recent.isNotEmpty() && (text.isBlank() || typing))) {
            LazyColumn(Modifier.fillMaxSize()) {
                if (text.isBlank()) item {
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Recent searches"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { app.store.settings.update { it.copy(recentSearches = emptyList()) } }) { Text(tr("Clear all")) }
                    }
                }
                items(recent.distinct(), key = { "r$it" }) { s ->
                    Row(Modifier.fillMaxWidth().clickable { text = s; submit(s) }.padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Sym.History.outline, null)
                        Text(s, Modifier.weight(1f).padding(start = 16.dp, top = 12.dp, bottom = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { forget(s) }) { Icon(Sym.Close.outline, tr("Remove")) }
                    }
                }
                items(suggestions.filter { s -> recent.none { it.equals(s, true) } }.distinct(), key = { "s$it" }) { s ->
                    Row(Modifier.fillMaxWidth().clickable { text = s; submit(s) }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Sym.Search.outline, null)
                        Text(s, Modifier.padding(start = 16.dp))
                    }
                }
            }
            return@Column
        }
        if (query.isEmpty()) return@Column
        val compact = LocalCompact.current
        val grid = prefs.searchGrid
        Row(verticalAlignment = Alignment.CenterVertically) {
            LazyRow(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // the kind of result, then the rest of YouTube's filters in a panel
                item {
                    // the view-count order has its own chip beside this one, so it isn't counted here
                    val n = filter.count - (if (filter.sort == 3) 1 else 0) + refine.count
                    Chip(n > 0, onClick = { filters = true }, label = tr("Filters") + if (n > 0) " ($n)" else "")
                }
                // YouTube's own view-count order for this search, and the default for the next ones (the same switch as in every list)
                item {
                    // a views range from Filters can stay; only another order turns it off
                    val on = filter.sort == 3 && refine.sort == 0
                    Chip(on, onClick = {
                        filter = filter.copy(sort = if (on) 0 else 3)
                        if (!on) refine = refine.copy(sort = 0)
                        app.store.settings.update { it.copy(sortViews = !on) }
                    }, label = tr("Most viewed"), icon = Sym.SwapVert.outline)
                }
                // Shorts: YouTube's own type for them (9), not "under 4 minutes"; not offered with Shorts hidden
                val kinds = listOfNotNull(0 to "All", 1 to "Videos", if (app.noShorts) null else 9 to "Shorts", 2 to "Channels", 3 to "Playlists", 4 to "Movies")
                items(kinds) { (t, label) ->
                    Chip(filter.type == t, onClick = { filter = filter.copy(type = t) }, label = tr(label))
                }
            }
            // phones always show one card per row; wider screens can pick a list or a grid
            if (!compact && !TV) IconButton(onClick = { app.store.settings.update { it.copy(searchGrid = !grid) } }) {
                if (grid) Icon(Sym.ViewList.outline, tr("Show as a list"))
                else Icon(Sym.GridView.outline, tr("Show as a grid"))
            }
        }
        if (filters) SearchFilters(filter, { f ->
            // choosing the order in Filters sets the default for the next searches too, as the chip does
            if ((f.sort == 3) != (filter.sort == 3)) app.store.settings.update { it.copy(sortViews = f.sort == 3) }
            filter = f
        }, refine, { refine = it }) { filters = false }
        val pager = remember(query to filter) {
            memo?.pager?.takeIf { memo.query == query && memo.filter == filter } ?: Pager({ firstPage(query, filter) }, { morePage(query, filter, it) })
        }
        LaunchedEffect(pager) { if (!pager.started) pager.load() }
        val gridState = remember(pager) {
            if (pager === memo?.pager) androidx.compose.foundation.lazy.grid.LazyGridState(memo.index, memo.offset) else androidx.compose.foundation.lazy.grid.LazyGridState()
        }
        // kept when the page goes (a result opened), for Back
        val keep by androidx.compose.runtime.rememberUpdatedState(Triple(query, filter, refine))
        androidx.compose.runtime.DisposableEffect(pager) {
            onDispose {
                val (q, f, r) = keep
                app.lastSearch = SearchMemo(q, f, r, pager, gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
            }
        }
        // channels hidden with "Don't recommend this channel" stay out of the results too
        val hidden = app.store.taste.state.collectAsState().value.hiddenChannels.toSet()
        val loaded = pager.items.filter {
            !(app.noShorts && it is Video && it.short) && !(it is Video && it.channelId in hidden) &&
                !(it is app.ytlite.engine.Channel && it.id in hidden)
        }
        // refined: only within what is loaded, so more is loaded on request, not on reaching the end
        val refined = if (refine.active) refine.apply(loaded, Sys.nowMs() / 1000) else loaded
        // "All": YouTube sends a shelf of Shorts with each page (about half of it); as on its site they go in one row,
        // after the first results, and the list stays the videos you searched for
        val shelfShorts = if (filter.type == 0 && !refine.active) refined.filter { it is Video && it.short }.map { it as Video }.distinctBy { it.id } else emptyList()
        val shown = if (shelfShorts.isEmpty()) refined else refined.filter { !(it is Video && it.short) }
        when {
            pager.items.isEmpty() && pager.loading -> Skeleton(rows = !compact && !grid && !TV, wide = true)
            pager.items.isEmpty() && pager.error != null -> Problem(pager.error!!) { scope.launch { pager.load() } }
            pager.items.isEmpty() && pager.started -> Empty(tr("No results"))
            else -> ItemGrid(
                shown, app,
                state = gridState,
                shelf = if (shelfShorts.isEmpty()) null else ({ SearchShorts(app, shelfShorts) }),
                loading = pager.loading, onEnd = if (refine.active) null else ({ pager.loadMore() }),
                rows = !compact && !grid && !TV, wideRows = true,
                empty = if (refine.active || shelfShorts.isNotEmpty()) null else tr("Nothing to show with your current filters"),
                header = if (!refine.active) null else ({
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        val videos = loaded.count { it is Video }
                        Text(if (shown.isEmpty()) tr("No matching videos in the loaded results")
                            else tr("{m} of {n} loaded videos match. This order and view range only apply to the results loaded so far.")
                                .replace("{n}", "$videos").replace("{m}", "${shown.size}"),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (pager.next != null) TextButton(onClick = { scope.launch { pager.loadMore() } }, enabled = !pager.loading) { Text(tr("Load more results")) }
                        else Text(tr("No more results to load."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }),
            )
        }
        }
        if (bottom) SearchBox(Modifier.imePadding())
    }
}

/**
 * The first page of a search. "Most viewed" (sort 3) for videos asks YouTube twice at once, by view count and by
 * relevance, and keeps the popular videos that are on topic first (SearchRank.popularRelevant): YouTube's own
 * view-count order alone brings very popular videos that only brush the search. Later pages go on in view-count order.
 */
private suspend fun firstPage(query: String, filter: SearchOptions): app.ytlite.engine.Page<app.ytlite.engine.Item> {
    if (filter.sort != 3 || filter.type !in setOf(0, 1, 9)) return YouTube.search(query, filter)
    return coroutineScope {
        val views = async { runCatching { YouTube.search(query, filter) } }
        // the relevance page only helps: it gets 4 seconds, and the results come without it after that
        val relevance = async { kotlinx.coroutines.withTimeoutOrNull(4000) { runCatching { YouTube.search(query, filter.copy(sort = 0)) }.getOrNull() } }
        val v = views.await()
        val r = relevance.await()
        when {
            // the merge tokenizes every title: off the main thread (this runs on the caller's, YouTube.search returns there)
            v.isSuccess -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { SearchRank.popularRelevant(query, v.getOrThrow(), r) }
            r != null -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { SearchRank.popularRelevant(query, app.ytlite.engine.Page(emptyList(), r.next), r) }   // view-count order failed
            else -> throw v.exceptionOrNull()!!
        }
    }
}

/**
 * M29: a later page of a search. For "Most viewed" each new page is ranked on its own as the first one is (the videos
 * on topic first, by views; the rest after them), so page 2 onwards no longer brings popular videos that only brush
 * the search ahead of the ones about it. What was already shown keeps its place: only the new page is ordered.
 */
private suspend fun morePage(query: String, filter: SearchOptions, token: String): app.ytlite.engine.Page<app.ytlite.engine.Item> {
    val page = YouTube.searchMore(token)
    if (filter.sort != 3 || filter.type !in setOf(0, 1, 9)) return page
    return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { SearchRank.popularRelevant(query, page, null) }
}

/**
 * YouTube's Filters panel: upload date, length, features and the order of the results; and what
 * YouTube doesn't offer, done here on the loaded results: fewest views, oldest first, a view range.
 */
@Composable
private fun SearchFilters(o: SearchOptions, set: (SearchOptions) -> Unit, r: SearchRefine, setR: (SearchRefine) -> Unit, close: () -> Unit) {
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            @Composable
            fun group(title: String, options: List<Pair<Int, String>>, now: Int, pick: (Int) -> Unit) {
                Text(tr(title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((v, label) in options) FilterChip(now == v, onClick = { pick(v) }, label = { Text(tr(label)) })
                }
            }
            group("Upload date", listOf(0 to "Any time", 1 to "Last hour", 2 to "Today", 3 to "This week", 4 to "This month", 5 to "This year"), o.date) { set(o.copy(date = it)) }
            group("Duration", listOf(0 to "Any length", 1 to "Under 4 minutes", 3 to "4 - 20 minutes", 2 to "Over 20 minutes"), o.duration) { set(o.copy(duration = it)) }
            group("Features", listOf(0 to "Any", 1 to "Live"), if (o.live) 1 else 0) { set(o.copy(live = it == 1)) }
            // the last two are done here: a "most viewed" list turned around would never reach the little-watched videos,
            // so YouTube is asked by relevance
            group("Sort by", listOf(0 to "Relevance", 2 to "Upload date", 3 to "View count", 1 to "Rating", 11 to "Fewest views", 12 to "Oldest first"),
                if (r.sort != 0) 10 + r.sort else o.sort) {
                if (it > 10) { setR(r.copy(sort = it - 10)); set(o.copy(sort = 0)) } else { setR(r.copy(sort = 0)); set(o.copy(sort = it)) }
            }
            Text(tr("View count range"), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                @Composable
                fun limit(label: String, now: Long?, pick: (Long?) -> Unit, m: Modifier) {
                    var t by remember(now == null) { mutableStateOf(now?.toString() ?: "") }
                    OutlinedTextField(t, { x -> t = x.filter { it.isDigit() }.take(15); pick(t.toLongOrNull()) }, m,
                        label = { Text(tr(label)) }, placeholder = { Text(tr("No limit")) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                limit("Minimum views", r.minViews, { setR(r.copy(minViews = it)) }, Modifier.weight(1f))
                limit("Maximum views", r.maxViews, { setR(r.copy(maxViews = it)) }, Modifier.weight(1f))
            }
            if (r.minViews != null && r.maxViews != null && r.maxViews < r.minViews)
                Text(tr("Maximum views must be at least the minimum"), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { set(SearchOptions(type = o.type)); setR(SearchRefine()) }) { Text(tr("Reset")) }
                TextButton(onClick = close) { Text(tr("Done")) }
            }
        }
    }
}

/** the Shorts among the results, standing up in one row (one opens in the Shorts player) */
@Composable
private fun SearchShorts(app: AppState, list: List<Video>) {
    val edge = if (LocalCompact.current) 12.dp else 24.dp
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text("Shorts", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = edge, bottom = 10.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(list, key = { it.id }) { v ->
                val shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
                androidx.compose.foundation.layout.Box(
                    Modifier.width(if (LocalCompact.current) 140.dp else 170.dp).aspectRatio(9f / 16f).clip(shape).clickable { app.watch(v) },
                ) {
                    // M32 F44: "Hide thumbnails" covers the Shorts shelf too
                    if (!app.store.settings.value.hideThumbs) Img(v.thumb, Modifier.fillMaxSize())
                    androidx.compose.foundation.layout.Box(Modifier.matchParentSize().background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(0.55f to androidx.compose.ui.graphics.Color.Transparent, 1f to androidx.compose.ui.graphics.Color(0xD9000000))))
                    Text(v.title, color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 3,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomStart).padding(10.dp))
                }
            }
        }
    }
}
