package app.ytlite.ui

import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ytlite.data.Meta
import app.ytlite.engine.Sys
import app.ytlite.engine.Video
import kotlinx.coroutines.delay

private fun nowSec() = Sys.nowMs() / 1000

// ------------------------------------------------------------------ days as "2026-11-07"

internal fun daysFromCivil(y0: Int, m: Int, d: Int): Long {
    val y = if (m <= 2) y0 - 1 else y0
    val era = (if (y >= 0) y else y - 399) / 400
    val yoe = y - era * 400
    val doy = (153 * (m + (if (m > 2) -3 else 9)) + 2) / 5 + d - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146097L + doe - 719468
}

internal fun civil(z0: Long): Triple<Int, Int, Int> {
    val z = z0 + 719468
    val era = (if (z >= 0) z else z - 146096) / 146097
    val doe = (z - era * 146097).toInt()
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val d = doy - (153 * mp + 2) / 5 + 1
    val m = mp + if (mp < 10) 3 else -9
    val y = yoe + era.toInt() * 400 + if (m <= 2) 1 else 0
    return Triple(y, m, d)
}

/** the day [n] days before [day] */
fun dayBefore(day: String, n: Int): String {
    val p = day.split('-').mapNotNull { it.toIntOrNull() }
    if (p.size != 3) return day
    val (y, m, d) = civil(daysFromCivil(p[0], p[1], p[2]) - n)
    return "$y-${m.toString().padStart(2, '0')}-${d.toString().padStart(2, '0')}"
}

private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

/** "2026-11" → "November 2026" */
fun monthName(m: String): String {
    val i = m.drop(5).toIntOrNull() ?: return m
    return tr(MONTHS[(i - 1).coerceIn(0, 11)]) + " " + m.take(4)
}

/**
 * The local day ("2026-12-01") an epoch second falls on. There is no time zone in common code, so the offset
 * from UTC comes from today's date and the hour on the clock (rounded to the hour: a half-hour zone can put
 * something watched in the half hour around midnight on the next day, which is all it costs).
 */
fun dayOf(epoch: Long): String {
    val off = localOffset() ?: return ""
    return dayOf(epoch, off)
}

/** the local offset from UTC in seconds (see [dayOf]), or null when today's date can't be read */
fun localOffset(): Long? {
    val now = nowSec()
    val p = Sys.today().split('-').mapNotNull { it.toIntOrNull() }
    if (p.size != 3) return null
    val localNow = daysFromCivil(p[0], p[1], p[2]) * 86400 + Sys.hour() * 3600L + now % 3600
    return Math_round(localNow - now, 3600)
}

/** [dayOf] with the offset worked out once by the caller (M29: a list of 3000 no longer reads the clock and the date 3000 times) */
fun dayOf(epoch: Long, off: Long): String {
    if (epoch <= 0) return ""
    val (y, m, d) = civil((epoch + off).floorDiv(86400L))
    return "$y-${m.toString().padStart(2, '0')}-${d.toString().padStart(2, '0')}"
}

/** [x] to the nearest multiple of [step] */
private fun Math_round(x: Long, step: Long): Long {
    val r = x.mod(step)
    return if (r * 2 >= step) x - r + step else x - r
}

/** the heading a watch at [at] goes under, as YouTube's history: Today, Yesterday, This week, This month, then the month */
fun historyBucket(at: Long, today: String = Sys.today()): String =
    historyBucket(at, today, dayBefore(today, 1), dayBefore(today, 7), localOffset())

/** [historyBucket] with yesterday, a week ago and the offset worked out once for a whole list */
private fun historyBucket(at: Long, today: String, yesterday: String, weekAgo: String, off: Long?): String {
    if (at <= 0) return tr("Earlier")
    val day = if (off == null) "" else dayOf(at, off)
    return when {
        day == today -> tr("Today")
        day == yesterday -> tr("Yesterday")
        day > weekAgo -> tr("This week")
        day.take(7) == today.take(7) -> tr("This month")
        else -> monthName(day.take(7))
    }
}

/** the history grouped under its headings, in the order it comes (newest first), so each heading shows once */
fun historyGroups(list: List<Meta>, today: String): List<Pair<String, List<Meta>>> {
    val yesterday = dayBefore(today, 1)
    val weekAgo = dayBefore(today, 7)
    val off = localOffset()
    val out = LinkedHashMap<String, MutableList<Meta>>()
    for (m in list) out.getOrPut(historyBucket(m.at, today, yesterday, weekAgo, off)) { mutableListOf() }.add(m)
    return out.toList()
}

/** the kinds the history can be narrowed to, as YouTube's chips over it */
private val HISTORY_KINDS = listOf("All", "Videos", "Shorts", "Live")

private fun Meta.kind(): String = when {
    live -> "Live"
    len in 1..60 -> "Shorts"
    else -> "Videos"
}

/** History: what you watched, newest first, under the day it was watched, with search, kinds and a pause switch. */
@Composable
fun HistoryScreen(app: AppState) {
    val lib by app.store.lib.state.collectAsState()
    val set by app.store.settings.state.collectAsState()
    var q by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("All") }
    var confirm by remember { mutableStateOf(false) }
    val phone = LocalCompact.current && TOUCH
    val byViews = set.sortViews
    val today = Sys.today()
    // M29: the filter, the grouping and the sort only when what they read changes (a resume point is kept every 30 s
    // while a video plays, which changes the library but not the history's order), and each title lowercased once
    val list = remember(lib.hist, q, kind) {
        val words = q.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty() && kind == "All") lib.hist
        else lib.hist.filter { m ->
            (kind == "All" || m.kind() == kind) &&
                (words.isEmpty() || (m.title.lowercase() + "\n" + m.author.lowercase()).let { t -> words.all { t.contains(it) } })
        }
    }
    // grouped in the order they come (newest first), so each heading shows once; Most viewed: one list, most viewed first
    val groups = remember(list, today, byViews) {
        if (list.isEmpty()) emptyList()
        else if (byViews) listOf(tr("Most viewed") to list.sortedByDescending { it.views })
        else historyGroups(list, today)
    }
    val c = MaterialTheme.colorScheme
    Narrow {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            // a TV's page has its name above already
            if (!TV) item(key = "title") {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("History"), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    if (lib.hist.isNotEmpty()) TextButton(onClick = { confirm = true }) { Text(tr("Clear all")) }
                }
            }
            if (TV && lib.hist.isNotEmpty()) item(key = "clear") {
                TextButton(onClick = { confirm = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text(tr("Clear all")) }
            }
            item(key = "search") {
                SearchField(q, { q = it }, tr("Search your history"), Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp))
            }
            item(key = "kinds") {
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(HISTORY_KINDS) { k -> Chip(kind == k, { kind = k }, tr(k)) }
                    item { MostViewedChip(app) }
                }
            }
            // paused: said plainly at the top, with the way back
            if (set.historyOff) item(key = "paused") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).clip(RoundedCornerShape(12.dp))
                    .background(c.surfaceContainerHigh).padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Sym.Pause.outline, null, Modifier.size(20.dp), tint = c.onSurfaceVariant)
                    Text(tr("Watch history is paused"), Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { app.store.settings.update { it.copy(historyOff = false) } }) { Text(tr("Turn history back on")) }
                }
            }
            if (list.isEmpty()) item(key = "empty") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Sym.History.outline, null, Modifier.size(64.dp), tint = c.onSurfaceVariant)
                    Text(if (lib.hist.isEmpty()) tr("Videos you watch show up here") else tr("Nothing here"),
                        color = c.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
                }
            }
            for ((label, ms) in groups) {
                item(key = "h:$label") {
                    Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 6.dp))
                }
                items(ms, key = { "v:" + it.id }) { m ->
                    VideoRow(m.video(), app, big = phone, extra = listOf(tr("Remove from history") to { app.store.removeFromHistory(m.id) }))
                }
            }
            // the switch itself, at the bottom as YouTube keeps "Manage all history"
            if (lib.hist.isNotEmpty() && !set.historyOff) item(key = "pause") {
                TextButton(onClick = { app.store.settings.update { it.copy(historyOff = true) } }, modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp)) {
                    Icon(Sym.Pause.outline, null, Modifier.size(18.dp))
                    Text(tr("Pause watch history"), Modifier.padding(start = 8.dp))
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(tr("Clear all watch history?")) },
        text = { Text(tr("Resume points are cleared too. This can't be undone.")) },
        confirmButton = { TextButton(onClick = { app.store.clearHistory(); confirm = false }) { Text(tr("Clear")) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(tr("Cancel")) } },
    )
}

/** how far back the bell looks: older uploads are not news */
private const val NOTIF_DAYS = 14L

/** when the bell was last opened; a first start counts the last two days as new, not every upload ever */
private fun AppState.notifSeen(): Long = store.settings.value.notifSeen.takeIf { it > 0 } ?: (nowSec() - 2 * 86400)

/** the uploads the bell is about: the subscriptions' videos of the last two weeks, newest first */
private fun AppState.notifItems(all: List<Video>): List<Video> {
    val subs = store.lib.value.subs
    val muted = store.settings.value.bellMuted.toSet()
    val from = nowSec() - NOTIF_DAYS * 86400
    return all.filter { it.channelId in subs && it.channelId !in muted && it.publishedAt > from && it.id !in store.taste.value.hiddenVideos }.distinctBy { it.id }.take(150)
}

/** the bell shows at all: there are channels, their feed is on, it isn't switched off, and it isn't a TV */
fun AppState.bellShown(): Boolean {
    val s = store.settings.value
    return !TV && !s.bellOff && !s.subsFeedOff && store.lib.value.subs.isNotEmpty()
}

/**
 * The bell at the top, as YouTube's: a red count of the subscriptions' uploads since it was last opened.
 * It counts what the subscription feed already has; with nothing yet it asks for the feed once, a little
 * after start-up so the first page isn't slowed, and looks again every few minutes.
 */
@Composable
fun NotifBell(app: AppState) {
    val set by app.store.settings.state.collectAsState()
    // M32 F31: counted again when the feed was fetched (by anyone) or what it reads changed, not every 3 minutes (no polling)
    val rev by app.feed.revision.collectAsState()
    val subs = app.store.lib.state.collectAsState().value.subs
    val hidden = app.store.taste.state.collectAsState().value.hiddenVideos
    LaunchedEffect(Unit) {
        delay(8000)
        // the top bar comes back often: with no feed to be had (offline), ask at most every 10 minutes
        val now = Sys.monoMs()
        if (app.feed.cached().isEmpty() && !app.feed.busy && app.bellAskedAt.let { it == null || now - it >= 600_000 }) {
            app.bellAskedAt = now
            app.scope.launch { runCatching { app.feed.all() } }   // not cut off by the bar sliding away again
        }
    }
    val seen = remember(set.notifSeen) { app.notifSeen() }
    val n = remember(rev, seen, set.bellMuted, subs, hidden) { app.notifItems(app.feed.cached()).count { it.publishedAt > seen } }
    Box {
        IconButton(onClick = { app.go(Screen.Notifications) }) {
            Icon(if (n > 0) Sym.Notifications.fill else Sym.Notifications.outline, tr("Notifications"))
        }
        if (n > 0) Box(
            Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 4.dp).height(16.dp).widthIn(min = 16.dp)
                .clip(RoundedCornerShape(8.dp)).background(Red).padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (n > 9) "9+" else "$n", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                // the digits' own middle on the bubble's: a line of text is centred with room for letters that go
                // below it, which digits don't have, so they sat low. Digits stand on the baseline, about 0.72 em tall
                modifier = Modifier.layout { m, c ->
                    val p = m.measure(c)
                    val base = p[androidx.compose.ui.layout.FirstBaseline]
                    val shift = if (base == androidx.compose.ui.layout.AlignmentLine.Unspecified) 0
                        else kotlin.math.round(p.height / 2f - (base - 10.sp.toPx() * 0.36f)).toInt()
                    layout(p.width, p.height) { p.place(0, shift) }
                })
        }
    }
}

/** The bell's page: new uploads first (with a blue dot), then the rest of the last two weeks. Leaving it marks them read. */
@Composable
fun NotificationsScreen(app: AppState) {
    val seen = remember { app.notifSeen() }
    var items by remember { mutableStateOf(app.notifItems(app.feed.cached())) }
    var loading by remember { mutableStateOf(items.isEmpty()) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    /** M32 F25: the page showed what there is (a list, or a load that worked and found nothing): only then does leaving mark it read */
    var shownOnce by remember { mutableStateOf(items.isNotEmpty()) }
    LaunchedEffect(reload) {
        loading = items.isEmpty()
        failed = false
        runCatching { app.feed.all(force = reload > 0) }
            .onSuccess { items = app.notifItems(it); failed = items.isEmpty() && app.feed.failed > 0 }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; failed = items.isEmpty() }
        loading = false
        if (!failed) shownOnce = true
    }
    // whatever was on the page when it is left is read now (not after a load that failed, or a page left while it loaded)
    DisposableEffect(Unit) { onDispose { if (shownOnce) app.store.settings.update { it.copy(notifSeen = nowSec()) } } }
    var read by remember { mutableStateOf(false) }
    val (fresh, older) = items.partition { !read && it.publishedAt > seen }
    val c = MaterialTheme.colorScheme
    Narrow {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "title") {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Notifications"), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    if (fresh.isNotEmpty()) TextButton(onClick = {
                        read = true
                        app.store.settings.update { it.copy(notifSeen = nowSec()) }
                    }) { Text(tr("Mark all as read")) }
                    IconButton(onClick = { reload++ }) { Icon(Sym.Replay.outline, tr("Refresh")) }
                }
            }
            when {
                loading -> item(key = "busy") { Busy(Modifier.fillMaxWidth().padding(48.dp)) }
                failed -> item(key = "problem") { Problem(tr("Couldn't load your subscriptions")) { reload++ } }
                items.isEmpty() -> item(key = "empty") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Sym.Notifications.outline, null, Modifier.size(72.dp), tint = c.onSurfaceVariant)
                        Text(tr("Nothing new from your subscriptions"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
                        Text(tr("New videos from channels you subscribe to show up here"), color = c.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                else -> {
                    if (fresh.isNotEmpty()) {
                        item(key = "h:new") { NotifHeading(tr("New")) }
                        items(fresh, key = { "n:" + it.id }) { v -> NotifRow(v, app, unread = true) }
                    }
                    if (older.isNotEmpty()) {
                        item(key = "h:old") { NotifHeading(tr("Earlier")) }
                        items(older, key = { "o:" + it.id }) { v -> NotifRow(v, app, unread = false) }
                    }
                }
            }
        }
    }
}

@Composable
private fun NotifHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp))
}

/** one upload, as YouTube's notification: a dot when new, the channel's picture, "who uploaded: what", when, the picture */
@Composable
private fun NotifRow(v: Video, app: AppState, unread: Boolean) {
    val c = MaterialTheme.colorScheme
    val hide = app.store.settings.value.hideThumbs
    Row(
        Modifier.fillMaxWidth().clickable { app.watch(v) }.padding(start = 4.dp, end = 0.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.width(16.dp).padding(top = 18.dp), contentAlignment = Alignment.Center) {
            if (unread) Box(Modifier.size(6.dp).clip(CircleShape).background(Color(0xFF3EA6FF)))
        }
        Avatar(channelAvatar(app, v.channelId, v.avatar), 44, Modifier.clickable { app.go(Screen.Channel(v.channelId, v.author)) })
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Text(
                buildAnnotatedString {
                    // the words come from the language ("{a} uploaded: {t}"), the channel's name in bold wherever it falls
                    val tpl = tr("{a} uploaded: {t}").replace("{t}", titleOf(v, app))
                    val at = tpl.indexOf("{a}")
                    if (at < 0) append(tpl) else {
                        append(tpl.substring(0, at))
                        withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(v.author) }
                        append(tpl.substring(at + 3))
                    }
                },
                style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis,
                color = if (unread) c.onSurface else c.onSurface.copy(alpha = 0.85f),
            )
            Text(ago(v.publishedAt), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        }
        if (!hide) Thumb(v, app, Modifier.width(120.dp), rounded = 8)
        VideoMenu(v, app)
    }
}
