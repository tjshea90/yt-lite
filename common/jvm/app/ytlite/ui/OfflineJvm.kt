package app.ytlite.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.ytlite.data.JsonFile
import app.ytlite.engine.Caption
import app.ytlite.engine.Format
import app.ytlite.engine.Vtt
import app.ytlite.engine.Net
import app.ytlite.engine.Stream
import app.ytlite.engine.Video
import app.ytlite.engine.YouTube
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.coroutineContext

// The downloader, Java's way (Android and the desktop): files and ranged requests through OkHttp.
// iOS plays HLS and has no downloads; its Offline is in common/ios.

/** the same format, pointing at the file: the players play it exactly as they play YouTube's */
fun SavedFile.format(f: File) = Format(
    itag = itag, url = f.toURI().toString(), mime = mime, codecs = codecs, width = width, height = height, fps = fps,
    bitrate = bitrate, contentLength = size, initRange = init?.let { it[0]..it[1] }, indexRange = index?.let { it[0]..it[1] },
    sampleRate = sampleRate, channels = channels,
)

/**
 * Videos saved on this device to watch without internet: each one ordinary file (see [Mux]), named after the video, in the folder
 * picked in Downloads. Everything else (the unfinished pieces, the captions, the list) is in the app's own storage (M36).
 */
class Offline(private val app: AppState) {
    /** the app's own folder: the list of saved videos always stays here */
    private val home = File(app.platform.dataDir.toString(), "offline")
    /** where the videos' files are: the folder picked in Downloads, or the app's own */
    private val dir: File get() = app.store.settings.value.offlineDir.ifEmpty { null }?.let(::File) ?: home
    /** where downloads are put together, a folder for each: out of sight, and on the same storage as the picked folder when the
     *  platform has such a place (the finished file is then only renamed) */
    private val work: File get() = (if (dir == home) null else app.platform.workDir?.let { File(it.toString()) }) ?: File(home, "unfinished")
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val index = JsonFile(File(home, "index.json").toOkioPath(), OfflineIndex.serializer(), OfflineIndex(), io)
    val folder: String get() = dir.absolutePath

    /** one at a time: the saved videos are moved, mended, or removed */
    private val files = Mutex()

    init {
        // a little after start: what killed downloads left is swept, and the videos of earlier versions are mended, once each
        io.launch {
            delay(15_000)
            runCatching { cleanOrphans() }
            mendAll()
        }
    }

    // ------------------------------------------------------------------ videos saved by earlier versions

    /**
     * M36: the videos saved before it lie in folders named by their ids, in a layout other players stop at (see [PlainMp4]). In a folder you
     * picked, each is written anew as an ordinary file under its title, right in that folder; its old folder goes when that is done. One
     * after the other on a thread of the lowest priority, never the one on the screen, and while nothing plays. (In the app's own storage
     * no other player gets at them: they stay as they are.)
     */
    private suspend fun mendAll() {
        if (dir == home || index.value.items.values.none { !it.plain }) return
        val lowest = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "mend").apply { priority = Thread.MIN_PRIORITY } }.asCoroutineDispatcher()
        try {
            for (id in index.value.items.values.filter { !it.plain }.sortedByDescending { it.at }.map { it.id }) {
                if (app.store.quiet) return
                // (the player is only looked at once there is a video: making it is the main thread's)
                if (withContext(Dispatchers.Main) { app.playback.video != null }) {
                    val player = withContext(Dispatchers.Main) { app.player.state }
                    player.first { !it.playing && !it.buffering }
                }
                try { files.withLock { withContext(lowest) { mend(id) } } }
                catch (e: CancellationException) { throw e } catch (e: Exception) { /* it stays as it is and is tried again after the next start */ }
            }
        } finally { lowest.close() }
    }

    private suspend fun mend(id: String) {
        val s = index.value.items[id]?.takeIf { !it.plain } ?: return
        val folder = dir
        val old = File(folder, s.video.file).also { MuxIndex.restore(it) }
        val sound = File(folder, s.audio.file)
        if (folder == home || !old.isFile || !sound.isFile) return
        val size = s.size
        if (folder.usableSpace < size + (200L shl 20) || work.apply { mkdirs() }.usableSpace < size + (200L shl 20)) return
        val webm = old.name.endsWith(".webm")
        val made = File(work, "$id.mend")
        var target: File? = null
        try {
            // (what can't be made plain is only brought out of its folder)
            val plain = try { Mux.plain(listOf(old, sound).distinct(), made, webm, sync = true) } catch (e: Exception) { false }
            if (!plain && old != sound) return
            val to = SavedFiles.claim(folder, s.title, id, old.extension).also { target = it }
            if (plain && !SavedFiles.move(made, to)) return
            val captions = s.caption?.let { keepCaptions(id, it, File(folder, it.file)) }
            // on the main thread, where a video is opened: either it opened the old file and keeps it, or it opens the new one
            val swapped = withContext(Dispatchers.Main) {
                val now = index.value.items[id]
                if (now != s || app.playback.video?.id == id || (!plain && !SavedFiles.move(old, to, room = { false }))) false
                else {
                    val f = s.video.copy(file = to.name, size = to.length(), init = null, index = null)
                    index.update { it.copy(items = it.items + (id to s.copy(video = f, audio = f.copy(itag = s.audio.itag, mime = s.audio.mime, codecs = s.audio.codecs,
                        bitrate = s.audio.bitrate, sampleRate = s.audio.sampleRate, channels = s.audio.channels), caption = captions, plain = true))) }
                    true
                }
            }
            if (!swapped) return
            target = null                    // it is the video now
            // the old files go only when the list on the disk names the new one
            if (flush()) dropOld(folder, s)
            app.platform.filesChanged(listOf(old.path, to.path))
        } finally { made.delete(); target?.delete() }
    }

    /** deletes the files [s] had in [folder] */
    private fun dropOld(folder: File, s: SavedVideo) {
        val own = File(folder, s.id)
        if (s.video.file.startsWith("${s.id}/")) SavedFiles.clearOld(own, s.id)
        else for (f in setOf(s.video, s.audio)) File(folder, f.file).let { if (it.length() == f.size) it.delete() }   // (another file under that name since is not ours)
    }

    /** a video's captions, copied into the app's own storage */
    private fun keepCaptions(id: String, c: SavedCaption, from: File): SavedCaption? {
        if (c.own) return c
        if (!from.isFile) return null
        val to = File(home, "captions/$id.vtt")
        return runCatching { to.parentFile?.mkdirs(); from.copyTo(to, overwrite = true); c.copy(file = "captions/$id.vtt", own = true) }.getOrNull()
    }

    /**
     * Moves the saved videos to [path] and keeps new ones there. Waits for no download: false
     * while one is under way, or when the folder can't be written; then nothing has moved.
     */
    suspend fun moveTo(path: String): Boolean = withContext(Dispatchers.IO) {
        moveError = null
        if (progress.isNotEmpty()) return@withContext false
        val from = dir
        val to = File(path)
        if (to.canonicalPath == from.canonicalPath) return@withContext true
        if (!to.isDirectory && !to.mkdirs() || !to.canWrite()) return@withContext false
        moving = true
        try {
            files.withLock {
                val room = { need: Long -> (to.usableSpace >= need + (200L shl 20)).also { if (!it) moveError = tr("Not enough free space") } }
                val all = index.value.items.values.filter { File(from, it.video.file).isFile }
                val moved = moveSaved(all, from, to, room) ?: return@withLock false
                // each with its captions in the app's own storage (M36), like the ones saved since
                index.update { it.copy(items = it.items + moved.associate { (was, now) -> was.id to now.copy(caption = was.caption?.let { c -> keepCaptions(was.id, c, File(from, c.file)) }) }) }
                flush()
                app.store.settings.update { it.copy(offlineDir = if (to.canonicalPath == home.canonicalPath) "" else to.absolutePath) }
                // M32 F3: the new folder is on the disk before this returns: a kill now must not leave the setting on the old folder
                app.store.settings.flushNow()
                for ((was, _) in moved) if (was.video.file.startsWith("${was.id}/")) SavedFiles.clearOld(File(from, was.id), was.id)
                app.platform.filesChanged(moved.flatMap { (was, now) -> listOf(File(from, was.video.file).path, File(to, now.video.file).path) })
                true
            }.also { if (it) io.launch { mendAll() } }
        } finally { moving = false }
    }

    /** M32 F3: the saved videos are being moved to another folder: no download starts and none is removed meanwhile */
    @Volatile var moving = false
        private set
    /** why the last [moveTo] failed, when it knows (shown under the folder) */
    @Volatile var moveError: String? = null
        private set
    val saved: StateFlow<OfflineIndex> get() = index.state

    /** writes the list of saved videos now (a kill right after a download must not orphan the files); call off the main thread when it can be.
     *  false: it could not be written yet (the delayed save tries again) */
    fun flush(): Boolean = index.flushNow()

    /** downloads under way: video id → done 0..1 */
    val progress = mutableStateMapOf<String, Float>()
    /** what the downloads under way are (for the Downloads page) */
    val pending = mutableStateMapOf<String, Video>()
    /** the quality question is open for this video */
    var asking by mutableStateOf<Video?>(null)
    /** the download dialog can offer the audio tracks and captions */
    val pickTracks = true

    private val jobs = HashMap<String, Job>()
    // four at a time, the rest wait their turn: more would only split the same connection, and many
    // parallel streams from one address is what makes YouTube ask for a sign-in (M35: their pieces share
    // RangeFetch.MAX connections, so one download alone uses them all)
    private val slots = Semaphore(4)

    fun has(id: String) = id in index.value.items
    fun downloading(id: String) = id in progress

    /** a saved video as a stream for the player; null when it isn't saved (or its files are gone) */
    fun stream(id: String): Stream? {
        val s = index.value.items[id] ?: return null
        val vf = File(dir, s.video.file).also { MuxIndex.restore(it) }   // M32 F6: an index repair cut short left only its .bak
        val af = File(dir, s.audio.file)
        if (!vf.isFile || !af.isFile) return null
        val caps = s.caption?.let { c -> File(if (c.own) home else dir, c.file).takeIf { it.isFile }?.let { listOf(Caption(c.lang, c.name, it.toURI().toString(), false)) } }
            ?: emptyList()
        // one file with the picture and the sound (every download since 1.8.1): the players open it as it is
        if (s.video.file == s.audio.file) return Stream(
            id = s.id, title = s.title, author = s.author, channelId = s.channelId, lengthSec = s.lengthSec, views = 0,
            description = "", keywords = emptyList(), live = false, hls = vf.toURI().toString(),
            video = emptyList(), audio = emptyList(), captions = caps, expiresAt = Long.MAX_VALUE, client = "offline",
        )
        return Stream(
            id = s.id, title = s.title, author = s.author, channelId = s.channelId, lengthSec = s.lengthSec, views = 0,
            description = "", keywords = emptyList(), live = false, hls = null,
            video = listOf(s.video.format(vf)), audio = listOf(s.audio.format(af)),
            captions = caps,
            expiresAt = Long.MAX_VALUE, client = "offline",
        )
    }

    /** [track] = an audio track other than the original; [caption] = captions to keep with it */
    /** [audioOnly] a song: only its sound, one small .m4a (the music player's save button) */
    /** [smart]: smart downloads started it (and may remove it later); any other save takes the video over from smart downloads (M32 F4) */
    fun start(v: Video, maxHeight: Int, track: String? = null, caption: Caption? = null, audioOnly: Boolean = false, smart: Boolean = false) {
        if (has(v.id) || downloading(v.id)) return
        // M32 F5: the id becomes a folder name: only a real video id (the same rule as the folder sweep below)
        if (!SavedFiles.ID_FOLDER.matches(v.id)) return
        if (moving) { app.toast(tr("Wait for the move to finish")); return }
        if (!smart) app.store.settings.value.let { s ->
            // M34 F8: asked for again: automatic downloads may bring it again too
            if (v.id in s.smartIds || v.id in s.removedDownloads) app.store.settings.update { it.copy(smartIds = it.smartIds - v.id, removedDownloads = it.removedDownloads - v.id) }
        }
        progress[v.id] = 0f
        pending[v.id] = v
        app.toast(tr("Downloading: {t}").replace("{t}", v.title))
        // M35: while the player needs the line, a download keeps to one connection (read on the IO threads; the player is made here, on the main one)
        val player = app.player.state
        val busy = { needsLine(player.value, saved = has(player.value.videoId ?: "")) }
        // M36: the Wi-Fi and the processor stay awake for it (counted: until the last download has ended)
        app.platform.keepAwake(true)
        jobs[v.id] = app.scope.launch {
            val place = File(work, v.id)             // (as the folder is now; it can't be changed while a download runs)
            try {
                val (got, written) = slots.withPermit { withContext(Dispatchers.IO) {
                    val made = if (audioOnly) downloadSound(v, place, busy) else download(v, place, maxHeight, track, caption, busy)
                    // from here on it is not cancelled: the file gets its place in the folder and in the list, or neither
                    withContext(NonCancellable) { keep(made).let { it to flush() }.also { place.deleteRecursively() } }
                } }
                app.toast(if (!written) tr("Saved, but the list could not be written yet")
                    else if (caption != null && got.caption == null) tr("The captions couldn't be added, the video was saved without them")
                    else tr("Saved for offline: {t}").replace("{t}", got.title))
            } catch (e: CancellationException) {
                withContext(Dispatchers.IO + NonCancellable) { place.deleteRecursively() }
                throw e
            } catch (e: Exception) {
                // a dropped connection keeps the unfinished stream files (their names carry itag and size): a try again carries on from them;
                // with little room left, or a video cancelled by you (above), everything goes
                withContext(Dispatchers.IO) {
                    if (work.usableSpace > (300L shl 20)) place.clearButParts() else place.deleteRecursively()
                }
                app.toast(tr("Couldn't download: {e}").replace("{e}", e.message ?: e.toString()))
            } finally {
                app.platform.keepAwake(false)
                progress.remove(v.id); pending.remove(v.id); jobs.remove(v.id); speed.remove(v.id)
            }
        }
    }

    /** a finished download, still in its working folder */
    private class Made(val video: SavedVideo, val file: File, /** cleaned captions to keep with it */ val captions: File? = null)

    /** gives [m] its place in the chosen folder, under the video's title, and in the list of saved ones */
    private suspend fun keep(m: Made): SavedVideo = files.withLock {
        val folder = dir.apply { mkdirs() }
        val to = SavedFiles.claim(folder, m.video.title, m.video.id, m.file.extension)
        if (!SavedFiles.move(m.file, to, room = { folder.usableSpace > it + (200L shl 20) })) {
            to.delete()
            error(if (folder.usableSpace < m.file.length() + (200L shl 20)) tr("Not enough free space on this device") else tr("YT Lite can't write to that folder."))
        }
        val s = m.video.copy(video = m.video.video.copy(file = to.name), audio = m.video.audio.copy(file = to.name),
            caption = m.captions?.let { f -> m.video.caption?.let { keepCaptions(m.video.id, it, f) } })
        index.update { it.copy(items = it.items + (s.id to s)) }
        app.platform.filesChanged(listOf(to.path))
        s
    }

    /** [byUser] false: smart downloads takes its own back; else automatic downloads leave the video alone from now on (M34 F8) */
    fun cancel(id: String, byUser: Boolean = true) {
        val job = jobs[id] ?: return
        if (byUser) leaveAlone(id)
        job.cancel()
    }

    private fun leaveAlone(id: String) = app.store.settings.update { it.withRemovedDownload(id) }

    /** [byUser]: as for [cancel] */
    fun remove(id: String, byUser: Boolean = true) {
        if (moving) { app.toast(tr("Wait for the move to finish")); return }
        if (byUser) leaveAlone(id)
        // M32 F5: the folder as it is now (not after a folder change)
        val folder = dir
        io.launch { files.withLock {
            // (read here: the video may just have been mended, and lie elsewhere now)
            val s = index.value.items[id] ?: gone.remove(id) ?: return@withLock
            index.update { it.copy(items = it.items - id) }
            flush()
            dropOld(folder, s)
            if (s.caption?.own == true) File(home, s.caption.file).delete()
            app.platform.filesChanged(listOf(File(folder, s.video.file).path))
        } }
    }

    // ------------------------------------------------------------------ downloading

    private suspend fun download(v: Video, maxHeight: Int, track: String?, caption: Caption?, busy: () -> Boolean): SavedVideo {
        val s = YouTube.stream(v.id)
        if (s.live) error(tr("Live streams can't be downloaded"))
        val video = pickVideo(s.video, maxHeight) ?: error(tr("This video can't be downloaded"))
        val audio = pickAudio(s.audio, video, track) ?: error(tr("This video can't be downloaded"))
        val vName = "${v.id}/video.${ext(video)}"
        val aName = "${v.id}/audio.${ext(audio)}"
        val vPart = partFile(video, File(dir, vName))
        val aPart = partFile(audio, File(dir, aName))
        val oneName = "${v.id}/${v.id}.${ext(video)}"
        File(dir, "$oneName.part").delete()      // half a joined file, left by a kill: never carried on, only in the way
        // M34 F20: room for twice the video, and some for the system: the two parts and the joined file, then (the parts gone) the joined file and
        // its copy with the index. What an earlier try left of the parts is there already
        checkSpace(2 * (video.contentLength + audio.contentLength) - have(video, vPart) - have(audio, aPart))
        val folder = File(dir, v.id).apply { clearButParts(); mkdirs(); File(this, UNFINISHED).createNewFile() }
        // the captions, cleaned as the player shows them; without them the video is still saved
        val cap = caption?.let { want ->
            runCatching {
                val c = s.captions.firstOrNull { it.lang == want.lang && it.name == want.name } ?: want
                val text = Vtt.clean(Net.get(YouTube.captionUrl(c)))
                require("-->" in text)
                val name = "${v.id}/captions.vtt"
                File(dir, name).writeText(text)
                SavedCaption(c.lang, c.name, name)
            }.getOrNull()
        }
        val total = (video.contentLength + audio.contentLength).coerceAtLeast(1)
        var before = 0L
        // M34 F7: both stay parts until they are joined: a sound that failed took the finished picture with it, and the next try fetched it again
        val vSize = fetch(v.id, video, File(dir, vName), keepPart = true, busy = busy) { got -> report(v.id, (before + got).toFloat() / total) }
        before = vSize
        fetch(v.id, audio, File(dir, aName), keepPart = true, busy = busy) { got -> report(v.id, (before + got).toFloat() / total) }
        if (!folder.isDirectory) error("folder gone")
        // always one file: the picture and the sound put together, the two parts removed
        try {
            Mux.join(vPart, aPart, File(dir, oneName), webm = video.mime.endsWith("webm")) { vPart.delete(); aPart.delete() }
        } catch (e: Exception) {
            vPart.delete(); aPart.delete()       // parts that cannot be joined are never carried on
            throw e
        }
        // (parts of another quality, from an earlier try)
        folder.listFiles()?.forEach { if (it.name.endsWith(".part")) it.delete() }
        val size = File(dir, oneName).length()
        return SavedVideo(
            id = v.id, title = s.title.ifEmpty { v.title }, author = s.author.ifEmpty { v.author },
            channelId = s.channelId.ifEmpty { v.channelId }, lengthSec = s.lengthSec.takeIf { it > 0 } ?: v.lengthSec,
            video = saved(video, size, oneName).copy(init = null, index = null), audio = saved(audio, size, oneName).copy(init = null, index = null), at = System.currentTimeMillis() / 1000,
            audioName = if (track != null && audio.audioTrack == track) audio.audioTrackName ?: audio.audioLang ?: "" else "",
            caption = cap, views = s.views,
        )
    }

    /** a song's sound alone: the best mp4 (AAC) track, which every player opens, saved as one file */
    private suspend fun downloadSound(v: Video, busy: () -> Boolean): SavedVideo {
        val s = YouTube.stream(v.id)
        if (s.live) error(tr("Live streams can't be downloaded"))
        val usable = s.audio.filter { it.indexRange != null && !it.drc }
        val main = usable.filter { it.audioDefault }.ifEmpty { usable }
        val audio = (main.filter { it.mime.endsWith("mp4") }.ifEmpty { main }).maxByOrNull { it.bitrate } ?: error(tr("This video can't be downloaded"))
        checkSpace(audio.contentLength)
        val folder = File(dir, v.id).apply { clearButParts(); mkdirs(); File(this, UNFINISHED).createNewFile() }
        val name = "${v.id}/${v.id}.${ext(audio)}"
        val total = audio.contentLength.coerceAtLeast(1)
        val size = fetch(v.id, audio, File(dir, name), busy = busy) { got -> report(v.id, got.toFloat() / total) }
        if (!folder.isDirectory) error("folder gone")
        val f = saved(audio, size, name).copy(init = null, index = null)
        return SavedVideo(
            id = v.id, title = s.title.ifEmpty { v.title }, author = s.author.ifEmpty { v.author },
            channelId = s.channelId.ifEmpty { v.channelId }, lengthSec = s.lengthSec.takeIf { it > 0 } ?: v.lengthSec,
            video = f, audio = f, at = System.currentTimeMillis() / 1000, views = s.views,
        )
    }

    /** M32 F36: each download's own last report (one shared time let a fast download hide the others' bars) */
    private val lastReport = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun report(id: String, f: Float) {
        val now = System.currentTimeMillis()
        if (now - (lastReport[id] ?: 0L) < 250 && f < 1f) return
        if (f >= 1f) lastReport.remove(id) else lastReport[id] = now
        app.scope.launch { if (id in progress) progress[id] = f.coerceIn(0f, 1f) }
    }

    /** free bytes seen when a download was last refused for lack of room, 0 = it was not */
    @Volatile private var lowAt = 0L

    /** false while the disk is still about as full as when the last download was refused: automatic downloads wait, nothing is asked of the network */
    fun roomToTry(): Boolean = lowAt == 0L || dir.usableSpace > lowAt + (100L shl 20)

    /** refuses a download that would not fit: [need] bytes and 200 MB for the system */
    private fun checkSpace(need: Long) {
        val free = dir.apply { mkdirs() }.usableSpace
        if (free > 0 && free < need + (200L shl 20)) { lowAt = free; error(tr("Not enough free space on this device")) }
        lowAt = 0L
    }

    /** empties a video's folder for a new try but keeps the unfinished parts, which [fetch] carries on from */
    private fun File.clearButParts() {
        listFiles()?.forEach { if (!it.name.endsWith(".part")) it.deleteRecursively() }
    }

    /** unfinished parts of downloads that were never carried on, and their empty folders (a kill left them) */
    private val ID_FOLDER = Regex("[A-Za-z0-9_-]{11}")

    private fun cleanOrphans() {
        val old = System.currentTimeMillis() - 2 * 86_400_000L
        for (d in dir.listFiles().orEmpty()) {
            // only this app's own folders (named by the 11-character video id): the folder may be one you picked, with other apps' files in it
            if (!d.isDirectory || !ID_FOLDER.matches(d.name) || d.name in index.value.items || d.name in progress) continue
            // (an empty folder only in the app's own: in Downloads or Movies it may be anyone's)
            if (abandoned(d, old, emptyToo = dir == home)) d.deleteRecursively()
        }
    }

    private fun saved(f: Format, size: Long, name: String) = SavedFile(
        itag = f.itag, mime = f.mime, codecs = f.codecs, width = f.width, height = f.height, fps = f.fps, bitrate = f.bitrate,
        size = size, init = f.initRange?.let { listOf(it.first, it.last) }, index = f.indexRange?.let { listOf(it.first, it.last) },
        sampleRate = f.sampleRate, channels = f.channels, file = name,
    )

    private fun ext(f: Format) = if (f.mime.endsWith("webm")) "webm" else if (f.isVideo) "mp4" else "m4a"

    companion object {
        private const val CHUNK = 10L shl 20

        /** in a video's folder until the video is in the list of saved ones: a download Android killed is told by it (see [abandoned]) */
        internal const val UNFINISHED = ".downloading"

        // the part's name carries the itag and the size: a part of another stream is never carried on
        // M32 F5: and the audio track and dynamic range: a retry with another dub never carries on a part of the first one
        internal fun partFile(f: Format, out: File) =
            File(out.path + ".${f.itag}.${f.contentLength}.${f.audioTrack ?: ""}${if (f.drc) "d" else ""}.part")

        /** the bytes of [f] an earlier try left in [part] (a part that is already whole is kept: it was thrown away and fetched again) */
        internal fun have(f: Format, part: File): Long =
            if (f.contentLength > 0 && part.isFile && part.length() in 1..f.contentLength) part.length() else 0L

        /**
         * Downloads one stream file in ranges (one long request is slowed down by YouTube), several at once
         * ([RangeFetch]; one while [busy] = a video is streaming), then in 10 MB pieces on one connection for
         * whatever that could not get. When the link expires or is refused part way, a fresh one is asked for
         * ([renew]) and it carries on where it stopped, several at once again. Returns the size.
         * [keepPart]: the whole file stays under its part's name ([partFile]).
         */
        internal suspend fun fetch(id: String, f: Format, out: File, keepPart: Boolean = false, busy: () -> Boolean = { false },
                                   renew: suspend () -> String? = { freshUrl(id, f) }, progress: (Long) -> Unit): Long {
            val part = partFile(f, out)
            var url = f.url
            var len = f.contentLength
            var have = have(f, part)
            if (have == 0L) part.delete()
            var renewed = 0
            var several = true       // once for each link: what the pieces can't get, the loop below does (and says why)
            FileOutputStream(part, have > 0).use { sink ->
                while (len <= 0 || have < len) {
                    coroutineContext.ensureActive()
                    if (several && len - have > RangeFetch.piece) {
                        several = false
                        have = RangeFetch.append(url, have, len, sink, busy, progress)
                        if (sink.channel.size() > have) sink.channel.truncate(have)    // (a write that failed half way)
                        continue
                    }
                    val to = if (len > 0) minOf(len - 1, have + CHUNK - 1) else have + CHUNK - 1
                    val r = Net.client.newCall(Request.Builder().url(url).header("Range", "bytes=$have-$to").build()).execute()
                    val code = r.code
                    if (code == 403 || code == 410) {
                        r.close()
                        if (renewed++ >= 3) error("HTTP $code")
                        url = renew() ?: error("HTTP $code")
                        several = true
                        continue
                    }
                    if (code == 416) {
                        // M32 F5: the range is past what the server has: the part is not what it thought; once from the start
                        r.close()
                        if (renewed++ >= 3 || have == 0L) error("HTTP $code")
                        sink.channel.truncate(0)
                        have = 0
                        continue
                    }
                    if (code == 206 && have > 0) {
                        // M32 F5: an answer for another place than asked is not appended
                        val start = r.header("Content-Range")?.let { Regex("bytes (\\d+)-").find(it)?.groupValues?.get(1)?.toLongOrNull() }
                        if (start != null && start != have) {
                            r.close()
                            if (renewed++ >= 3) error("HTTP $code")
                            sink.channel.truncate(0)
                            have = 0
                            continue
                        }
                    }
                    if (code == 200 && have > 0) {
                        // the server ignored the range and sends the whole file: start over rather than append it
                        r.close()
                        sink.channel.truncate(0)
                        have = 0
                        if (renewed++ >= 3) error("HTTP $code")
                        continue
                    }
                    var got = 0L
                    r.use {
                        if (code != 200 && code != 206) error("HTTP $code")
                        if (len <= 0) len = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                            ?: r.body?.contentLength()?.takeIf { code == 200 && it > 0 } ?: 0
                        val input = r.body?.byteStream() ?: error("empty")
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            sink.write(buf, 0, n)
                            coroutineContext.ensureActive()
                            got += n
                            progress(have + got)
                        }
                    }
                    have += got
                    // a whole file in one answer, or nothing more to come: done
                    if (code == 200 || got == 0L) break
                }
            }
            if (len > 0 && have < len) error(tr("The download stopped early"))
            if (len > 0 && have > len) error(tr("The download stopped early"))
            if (keepPart) return have
            out.delete()
            if (!part.renameTo(out)) error(tr("The download stopped early"))
            return have
        }

        /** a fresh link for [f]: the same track (language, dynamic range) as well as the same itag: a dub must not start in the middle of the file */
        private suspend fun freshUrl(id: String, f: Format): String? = YouTube.stream(id).let { s ->
            (s.video + s.audio).firstOrNull { it.itag == f.itag && it.audioTrack == f.audioTrack && it.drc == f.drc }?.url
        }

        /**
         * M34 F12: whether [d], the folder of a video that is not in the list, was left by a download that never ended: it carries the mark
         * [UNFINISHED] or holds nothing but pieces, and nothing in it changed since [old] (ms). [emptyToo]: an empty one counts
         */
        internal fun abandoned(d: File, old: Long, emptyToo: Boolean = true): Boolean {
            val files = d.listFiles().orEmpty()
            if (files.isEmpty() && !emptyToo) return false
            val left = files.any { it.name == UNFINISHED } || files.all { it.name.endsWith(".part") || it.name.endsWith(".idx") || it.name == "captions.vtt" }
            // an empty folder counts by its own age (a download may have just made it)
            return left && (files.isNotEmpty() || d.lastModified() < old) && files.all { it.lastModified() < old }
        }

        /**
         * [a] becomes [b]: renamed, or on another disk copied when [room] has space for that many bytes. M34 F11: once the copy is whole it counts,
         * also when the original can't be deleted (completely): that used to be a failure, and the whole copy was deleted while the original was half gone.
         */
        internal fun moveFolder(a: File, b: File, room: (Long) -> Boolean = { true }, overwrite: Boolean = false,
                                rename: (File, File) -> Boolean = File::renameTo, delete: (File) -> Boolean = File::deleteRecursively): Boolean {
            if (rename(a, b)) return true
            if (!room(a.walkTopDown().filter { it.isFile }.sumOf { it.length() })) return false
            if (runCatching { a.copyRecursively(b, overwrite) }.getOrDefault(false).not()) return false
            runCatching { delete(a) }
            return true
        }

        /** M32 F3: the videos of [ids] that already have a folder of that name in [to] (a move never writes over those) */
        internal fun takenIn(ids: Collection<String>, to: File): List<String> = ids.filter { File(to, it).exists() }

        /** the short side: a portrait video's height is its long side */
        private fun size(f: Format) = if (f.width > 0) minOf(f.width, f.height) else f.height

        /** the highest height up to [maxHeight]; at that height H.264 first (plays everywhere), then VP9, AV1 */
        fun pickVideo(list: List<Format>, maxHeight: Int): Format? {
            val usable = list.filter { it.indexRange != null && it.height > 0 }
            val fit = usable.filter { size(it) <= maxHeight }.ifEmpty { usable.sortedBy { size(it) }.take(1) }
            val top = fit.maxOfOrNull { size(it) } ?: return null
            val rank = mapOf("h264" to 0, "vp9" to 1, "av1" to 2)
            return fit.filter { size(it) == top }
                .sortedWith(compareBy<Format>({ rank[it.codecFamily] ?: 3 }, { -it.fps }, { -it.bitrate })).firstOrNull()
        }

        /**
         * the original-language audio (or the [track] asked for: a dub, audio description), in the
         * container that goes with the video (AAC with MP4, Opus with WebM)
         */
        fun pickAudio(list: List<Format>, video: Format, track: String? = null): Format? {
            val usable = list.filter { it.indexRange != null && !it.drc }
            val main = usable.filter { track != null && it.audioTrack == track }
                .ifEmpty { usable.filter { it.audioDefault } }.ifEmpty { usable }
            val want = if (video.mime.endsWith("webm")) "webm" else "mp4"
            // M32 F5: only the video's own container: the two are joined into one file (Mux), which cannot mix MP4 and WebM;
            // null here fails the download at once, before any byte, not after both parts were fetched
            return main.filter { it.mime.endsWith(want) }.maxByOrNull { it.bitrate }
        }
    }
}

