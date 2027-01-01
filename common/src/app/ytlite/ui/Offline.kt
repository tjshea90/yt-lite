package app.ytlite.ui

import app.ytlite.data.SongMeta
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ytlite.engine.Caption
import app.ytlite.engine.Format
import app.ytlite.engine.Sys
import app.ytlite.engine.Video
import app.ytlite.engine.oneDecimal
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** One downloaded file: the format it came from (with its index ranges) and where it lies. */
@Serializable
data class SavedFile(
    val itag: Int,
    val mime: String,
    val codecs: String,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val bitrate: Int = 0,
    val size: Long = 0,
    val init: List<Long>? = null,
    val index: List<Long>? = null,
    val sampleRate: Int = 0,
    val channels: Int = 2,
    /** relative to the offline folder */
    val file: String,
)

/** captions saved with a video, cleaned WebVTT ([file] relative to the offline folder; [own]: to the app's own one, whichever is picked: M36) */
@Serializable
data class SavedCaption(val lang: String, val name: String, val file: String, val own: Boolean = false)

@Serializable
data class SavedVideo(
    val id: String,
    val title: String,
    val author: String = "",
    val channelId: String = "",
    val lengthSec: Int = 0,
    val video: SavedFile,
    val audio: SavedFile,
    val at: Long = 0,
    /** the audio track's name when it isn't the original (a dub, audio description) */
    val audioName: String = "",
    val caption: SavedCaption? = null,
    /** M29: the view count when it was saved, for Most viewed (0 for one saved before 1.17.6: then the history's count is used) */
    val views: Long = 0,
    /** M36: an ordinary file every player reads, right in the folder (or nothing better can be made of it); false: saved before that */
    val plain: Boolean = false,
) {
    val size: Long get() = if (video.file == audio.file) video.size else video.size + audio.size
    fun asVideo() = Video(id, title, author, channelId, lengthSec, views = views)
}

@Serializable
data class OfflineIndex(val items: Map<String, SavedVideo> = emptyMap())

/** "123 MB", "1.4 GB" */
fun sizeText(bytes: Long): String = when {
    bytes >= 1L shl 30 -> oneDecimal(bytes / (1024.0 * 1024 * 1024)) + " GB"
    else -> "${(bytes shr 20).coerceAtLeast(1)} MB"
}

/** M36: bytes a second as "3.2 MB/s", "85 KB/s" */
fun speedText(perSecond: Long): String = if (perSecond >= 100_000) oneDecimal(perSecond / 1_000_000.0) + " MB/s" else "${perSecond / 1000} KB/s"

/** a video's audio tracks to pick from: (track id, name), the original first; empty when it has one */
fun audioChoices(audio: List<Format>): List<Pair<String, String>> {
    val out = audio.filter { !it.drc && it.audioTrack != null }.distinctBy { it.audioTrack }.sortedBy { if (it.audioDefault) 0 else 1 }
        .map { f -> f.audioTrack!! to (f.audioTrackName ?: f.audioLang?.let { Sys.languageName(it, "en") } ?: f.audioTrack) }
    return if (out.size > 1) out else emptyList()
}

/** a label with the choice beside it; the choice opens a list */
@Composable
private fun Choice(label: String, now: String, options: List<String>, pick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Box {
            TextButton(onClick = { open = true }) { Text(now, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            DropdownMenu(open, onDismissRequest = { open = false }) {
                options.forEachIndexed { i, o -> DropdownMenuItem(text = { Text(o) }, onClick = { open = false; pick(i) }) }
            }
        }
    }
}

/**
 * Which quality to save (asked once per download, the last choice is remembered), and where the
 * device can: the audio track (original, a dub, audio description) and captions to keep with it.
 */
@Composable
fun OfflineDialog(app: AppState, v: Video) {
    val all = listOf(2160, 1440, 1080, 720, 480, 360)
    var pick by remember { mutableStateOf(app.store.settings.value.offlineHeight) }
    // remembered for next time only when picked here (not when lowered to fit this video)
    var picked by remember { mutableStateOf(false) }
    // the video's own sharpest picture (the short side, so an upright 1080×1920 is 1080p): only the qualities up to it
    // are offered; 0 while it is asked for, or when it couldn't be
    var best by remember { mutableStateOf(0) }
    val heights = if (best <= 0) all else all.filter { it <= best }.ifEmpty { listOf(all.last()) }
    // the video's audio tracks and captions, asked for while the dialog is open
    var tracks by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var caps by remember { mutableStateOf<List<Caption>>(emptyList()) }
    LaunchedEffect(v.id) {
        // M34 F21: the answer the player already has, when it is still good (the download itself takes the same one)
        runCatching { Streams.get(app.scope, v.id) }.getOrNull()?.let { s ->
            best = s.video.maxOfOrNull { f -> if (f.width > 0 && f.height > 0) minOf(f.width, f.height) else f.height } ?: 0
            // the choice from last time, if this video doesn't have it: the best it has
            if (best > 0 && pick > best) pick = all.firstOrNull { it <= best } ?: all.last()
            if (app.offline.pickTracks) { tracks = audioChoices(s.audio); caps = s.captions }
        }
    }
    var track by remember { mutableStateOf(0) }
    var cap by remember { mutableStateOf<Caption?>(null) }
    // with a server connected: kept on the server instead, and played from there on every device (#126)
    AlertDialog(
        onDismissRequest = { app.offline.asking = null },
        title = { Text(tr("Download")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(v.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 8.dp))
                for (h in heights) Row(
                    Modifier.fillMaxWidth().clickable { pick = h; picked = true }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(pick == h, onClick = { pick = h; picked = true })
                    Text(if (h == 360) "${h}p · " + tr("smallest") else "${h}p")
                }
                // the sound alone, as a song is kept: much smaller, and it plays with the screen off
                Row(
                    Modifier.fillMaxWidth().clickable { pick = 0 }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(pick == 0, onClick = { pick = 0 })
                    Text(tr("Audio only"))
                }
                if (pick > 0 && tracks.isNotEmpty()) Choice(tr("Audio track"), tracks.getOrNull(track)?.second ?: "", tracks.map { it.second }) { track = it }
                if (pick > 0 && caps.isNotEmpty()) Choice(tr("Captions"), cap?.name ?: tr("Off"), listOf(tr("Off")) + caps.map { it.name }) { cap = caps.getOrNull(it - 1) }
                // only when the video's own qualities aren't known
                if (best <= 0 && pick > 0) Text(tr("If the video isn't that sharp, the best it has is saved."), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                Text(tr("For your own viewing only. Sharing or re-uploading it is your own responsibility."), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (picked && pick > 0) app.store.settings.update { it.copy(offlineHeight = pick) }
                app.offline.asking = null
                if (pick == 0) app.offline.start(v, 0, audioOnly = true)
                else app.offline.start(v, pick, tracks.getOrNull(track)?.takeIf { track > 0 }?.first, cap)
            }) { Text(tr("Download")) }
        },
        dismissButton = { TextButton(onClick = { app.offline.asking = null }) { Text(tr("Cancel")) } },
    )
}

@Composable
private fun DownloadFolder(app: AppState) {
    val scope = rememberCoroutineScope()
    var folder by remember { mutableStateOf(app.offline.folder) }
    var note by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr("Download folder"), style = MaterialTheme.typography.titleSmall)
            Text(folder, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        TextButton(onClick = {
            app.platform.pickFolder(folder) { picked ->
                if (picked == "") note = tr("YT Lite can't use that folder. Try picking it under the tablet's own storage.")
                else if (picked != null) scope.launch {
                    note = tr("Moving...")
                    val ok = app.offline.moveTo(picked)
                    folder = app.offline.folder
                    note = if (ok) "" else app.offline.moveError ?: if (app.offline.progress.isNotEmpty()) tr("Wait until the downloads finish, then try again.")
                        else tr("YT Lite can't write to that folder.")
                }
            }
        }) { Text(tr("Change")) }
    }
}

/**
 * The songs saved in the music tab, which its library shows rather than Downloads. Those saved before the
 * list was kept (2.2.0: the sound alone, no picture) are put into it once.
 */
@Composable
fun savedSongIds(app: AppState): Set<String> {
    val md by app.store.music.state.collectAsState()
    val saved by app.offline.saved.collectAsState()
    LaunchedEffect(md.savedSorted, saved.items.size) {
        if (md.savedSorted || saved.items.isEmpty()) return@LaunchedEffect
        val old = saved.items.values.filter { it.video.file == it.audio.file && it.video.height <= 0 && md.saved.none { m -> m.id == it.id } }
        app.store.music.update { m -> m.copy(saved = m.saved + old.map { SongMeta(it.id, it.title, it.author, it.channelId, len = it.lengthSec) }, savedSorted = true) }
    }
    return remember(md.saved) { md.saved.map { it.id }.toSet() }
}

/** Library → Downloads: what is being saved, and what is saved (it plays without internet). */
@Composable
fun DownloadsScreen(app: AppState) {
    val saved by app.offline.saved.collectAsState()
    val songs = savedSongIds(app)
    val byViews = app.store.settings.state.collectAsState().value.sortViews
    val items = remember(saved, songs, byViews) {
        val mine = saved.items.values.filter { it.id !in songs }
        if (!byViews) mine.sortedByDescending { it.at }
        else {
            // most viewed first; one saved before the count was kept takes it from the history, if it is there
            val hist = app.store.lib.value.hist.associateBy({ it.id }, { it.views })
            mine.sortedWith(compareByDescending<SavedVideo> { it.views.takeIf { n -> n > 0 } ?: hist[it.id] ?: 0L }.thenByDescending { it.at })
        }
    }
    var note by remember { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionTitle(tr("Downloads")) }
                if (items.size > 1) Box(Modifier.padding(end = 12.dp)) { MostViewedChip(app) }
            }
            Text(
                if (items.isEmpty()) tr("Videos you download play here without internet.")
                else tr("{n} videos · {s} on this device").replace("{n}", "${items.size}").replace("{s}", sizeText(items.sumOf { it.size })),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
            )
            // where the files are, and a button to keep them somewhere else (the system's folder picker)
            DownloadFolder(app)
            SmartDownloadsCard(app, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            AutoSavedChannels(app)
            if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
        }
        items(app.offline.pending.values.filter { it.id !in songs }, key = { "p" + it.id }) { v ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(v.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    TextButton(onClick = { app.offline.cancel(v.id) }) { Text(tr("Cancel")) }
                }
                val p = app.offline.progress[v.id] ?: 0f
                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                Text("${(p * 100).toInt()}%" + (app.offline.speed[v.id]?.takeIf { p < 1f }?.let { " · " + speedText(it) } ?: ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(items, key = { "s" + it.id }) { s ->
            // (Remove download is in the video's menu already)
            VideoRow(s.asVideo(), app)
            Text(
                listOfNotNull(if (s.video.height > 0) "${s.video.height}p" else tr("Audio only"), s.audioName.ifEmpty { null }, s.caption?.name, sizeText(s.size)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, bottom = 6.dp),
            )
        }
    }
}

/** M32 F53: the channels whose new videos are saved by themselves, in one place (each was only seen on its own page), each can be stopped here */
@Composable
private fun AutoSavedChannels(app: AppState) {
    if (!app.platform.canDownload) return
    val auto = app.store.settings.state.collectAsState().value.autoSave
    if (auto.isEmpty()) return
    val subs = app.store.lib.state.collectAsState().value.subs
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(tr("Saved automatically from channels"), style = MaterialTheme.typography.titleSmall)
        Text(tr("New videos from these channels download by themselves on Wi-Fi, in the download quality from Settings."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (cid in auto.keys.sortedBy { (subs[it]?.name ?: it).lowercase() }) {
            val name = subs[cid]?.name ?: tr("A channel")
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).clickable { app.go(Screen.Channel(cid, subs[cid]?.name ?: "")) }.padding(vertical = 10.dp))
                TextButton(onClick = { app.setAutoSave(cid, false); app.toast(tr("New videos won't be saved anymore")) }) { Text(tr("Stop")) }
            }
        }
    }
}
