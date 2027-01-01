package app.ytlite.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.ytlite.data.JsonFile
import app.ytlite.engine.Caption
import app.ytlite.engine.Cipher
import app.ytlite.engine.Clients
import app.ytlite.engine.Format
import app.ytlite.engine.Vtt
import app.ytlite.engine.Net
import app.ytlite.engine.Stream
import app.ytlite.engine.Video
import app.ytlite.engine.YouTube
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicReference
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
 * [streamOf]: a video's links, M37 the ones the page, the player or the download dialog already has or is getting (asking again took as long
 * once more: half a minute for a video only the TV client plays), else asked for now (the tests give their own). Links last six hours: older than
 * one hour, they are asked for afresh, as a download on a slow line takes long. What runs out on the way is renewed by [fetch].
 */
class Offline(private val app: AppState, private val streamOf: suspend (String) -> Stream = { id -> withContext(Dispatchers.Main) { Streams.get(app.scope, id, leftS = 5 * 3600) } }) {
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

    /** one at a time: the saved videos are moved to another folder, get their place, or are removed */
    private val files = Mutex()
    /** one at a time: videos of earlier versions are written anew (which takes a while: nothing else waits for that) */
    private val mending = Mutex()

    init { io.launch { delay(15_000); tidy() } }

    /** a little after start: what killed downloads left is swept, and the videos of earlier versions are mended, once each */
    internal suspend fun tidy() {
        if (movingTo.isFile) files.withLock { runCatching { bringBack() } }
        runCatching { cleanOrphans() }
        mendAll()
    }

    // ------------------------------------------------------------------ videos saved by earlier versions

    /**
     * M36: the videos saved before it lie in folders named by their ids, in a layout other players stop at (see [PlainMp4]). In a folder you
     * picked, each is written anew as an ordinary file under its title, right in that folder; its old folder goes when that is done. One
     * after the other on a thread of the lowest priority, never the one on the screen, and while nothing plays. (In the app's own storage
     * no other player gets at them: they stay as they are, with the index that lets this app jump in them.)
     */
    private suspend fun mendAll(): Unit = mending.withLock {
        val old = index.value.items.values.filter { !it.plain && it.id !in progress }
        if (dir == home) {
            for (s in old) {
                val mark = File(home, "${s.id}/.seekable")
                if (s.video.file != s.audio.file || mark.exists()) continue
                // M39: it is written a second time next to itself: not on a storage that it would fill
                val f = File(home, s.video.file)
                if (home.usableSpace.let { it > 0 && it < f.length() + (200L shl 20) }) continue
                if (runCatching { MuxIndex.ensure(File(home, s.video.file)) }.getOrDefault(false)) runCatching { mark.createNewFile() }
            }
            return@withLock
        }
        if (old.isEmpty()) return@withLock
        val lowest = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "mend").apply { priority = Thread.MIN_PRIORITY } }.asCoroutineDispatcher()
        try {
            for (id in old.sortedByDescending { it.at }.map { it.id }) {
                if (app.store.quiet) return@withLock
                // (the player is only looked at once there is a video: making it is the main thread's)
                if (withContext(Dispatchers.Main) { app.playback.video != null }) {
                    val player = withContext(Dispatchers.Main) { app.player.state }
                    player.first { !it.playing && !it.buffering }
                }
                try { withContext(lowest) { mend(id) } }
                catch (e: CancellationException) { throw e } catch (e: Exception) { /* it stays as it is and is tried again after the next start */ }
            }
        } finally { lowest.close() }
    }

    /** M39: while the videos are being moved, the folder they go to: a move that Android killed half-way is told by it */
    private val movingTo = File(home, "moving-to")

    /**
     * M39: the list still names the old folder for the videos a killed move had moved already, so they showed as saved and did not play: they are put back beside the others, and the
     * folder can be changed again. (Called with [files] held.)
     */
    private fun bringBack() {
        val to = runCatching { File(movingTo.readText()) }.getOrNull() ?: return
        val folder = dir
        fun there(f: File, s: SavedVideo) = mine(f, s.video) != null && mine(f, s.audio) != null
        val lost = if (to.path.isEmpty() || to.canonicalPath == folder.canonicalPath) emptyList() else index.value.items.values.filter { !there(folder, it) && there(to, it) }
        if (lost.isNotEmpty()) {
            val back = moveSaved(lost, to, folder, { folder.usableSpace >= it + (200L shl 20) }) ?: return       // (tried again after the next start)
            index.update { l -> l.copy(items = l.items + back.map { it.second }.filter { it.id in l.items }.associateBy { it.id }) }
            if (!flush()) return
            app.platform.filesChanged(back.flatMap { (was, now) -> listOf(File(to, was.video.file).path, File(folder, now.video.file).path) })
        }
        movingTo.delete()
    }

    private suspend fun mend(id: String) {
        val s = index.value.items[id]?.takeIf { !it.plain } ?: return
        val folder = dir
        if (folder == home || withContext(Dispatchers.Main) { app.playback.video?.id == id }) return
        val old = mine(folder, s.video) ?: return
        val sound = mine(folder, s.audio) ?: return
        val size = s.size
        if (folder.usableSpace < size + (200L shl 20) || work.apply { mkdirs() }.usableSpace < size + (200L shl 20)) return
        val webm = old.name.endsWith(".webm")
        val made = File(work, "$id.mend")
        var near: File? = null
        var claimed: File? = null
        try {
            // (what can't be made plain is only brought out of its folder)
            if (Mux.tryPlain(listOf(old, sound).distinct(), made, webm) ?: return) {
                // on the disk before the old one goes: a battery that dies now must not leave neither
                java.io.RandomAccessFile(made, "rw").use { it.fd.sync() }
                near = SavedFiles.bring(made, folder) ?: return
            } else if (old != sound) return
            files.withLock {
                // (removed, or moved to another folder meanwhile: this was for nothing)
                if (dir != folder || index.value.items[id] != s) return
                val captions = s.caption?.let { keepCaptions(id, it, File(folder, it.file)) }
                val to = if ('/' in s.video.file) SavedFiles.claim(folder, s.title, id, old.extension).also { claimed = it } else old
                // on the main thread, where a video is opened: either it opened the old file and keeps it, or it opens the new one
                val swapped = withContext(Dispatchers.Main) {
                    if (index.value.items[id] != s || app.playback.video?.id == id) return@withContext false
                    val from = near ?: old
                    if (from != to && !from.renameTo(to)) return@withContext false
                    near = null; claimed = null              // it is the video now
                    index.update { it.copy(items = it.items + (id to s.copy(plain = true, caption = captions,
                        video = s.video.copy(file = to.name, size = to.length(), init = null, index = null),
                        audio = s.audio.copy(file = to.name, size = to.length(), init = null, index = null)))) }
                    true
                }
                if (!swapped) return
                // the old files go only when the list on the disk names the new one (else the sweep of a later start finds them)
                if (flush()) {
                    if ('/' in s.video.file) SavedFiles.clearOld(File(folder, id), id) else if (sound != old) sound.delete()
                }
                app.platform.filesChanged(listOf(old.path, to.path))
            }
        } finally { made.delete(); near?.delete(); claimed?.delete() }
    }

    /** deletes the files [s] had in [folder] */
    private fun dropFiles(folder: File, s: SavedVideo) {
        if ('/' in s.video.file) SavedFiles.clearOld(File(folder, s.id), s.id)
        else for (f in setOf(s.video, s.audio)) File(folder, f.file).let { if (folder == home || it.length() == f.size) it.delete() }   // (another file under that name since is not ours)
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
    suspend fun moveTo(path: String): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        // (one at a time, and it goes on to its end also when the page is left)
        if (!busyMoving.compareAndSet(false, true)) { moveError = tr("Wait for the move to finish"); return@withContext false }
        try {
            moveError = null
            if (progress.isNotEmpty()) return@withContext false
            val to = File(path)
            if (!to.isDirectory && !to.mkdirs() || !to.canWrite()) return@withContext false
            files.withLock {
                val from = dir
                if (movingTo.isFile) bringBack()
                if (to.canonicalPath == from.canonicalPath) return@withLock true
                val room = { need: Long -> (to.usableSpace >= need + (200L shl 20)).also { if (!it) moveError = tr("Not enough free space") } }
                val all = index.value.items.values.filter { mine(from, it.video) != null && mine(from, it.audio) != null }
                home.mkdirs()
                runCatching { movingTo.outputStream().use { it.write(to.absolutePath.toByteArray()); it.fd.sync() } }
                val moved = moveSaved(all, from, to, room) ?: run { movingTo.delete(); return@withLock false }
                // each with its captions in the app's own storage (M36), like the ones saved since
                val now = moved.map { (was, now) -> now.copy(caption = was.caption?.let { c -> keepCaptions(was.id, c, File(from, c.file)) }) }
                // (not one removed meanwhile)
                for (v in now) if (!has(v.id)) dropFiles(to, v)
                index.update { l -> l.copy(items = l.items + now.filter { it.id in l.items }.associateBy { it.id }) }
                flush()
                app.store.settings.update { it.copy(offlineDir = if (to.canonicalPath == home.canonicalPath) "" else to.absolutePath) }
                // M32 F3: the new folder is on the disk before this returns: a kill now must not leave the setting on the old folder
                app.store.settings.flushNow()
                movingTo.delete()
                for ((was, _) in moved) if ('/' in was.video.file) SavedFiles.clearOld(File(from, was.id), was.id)
                app.platform.filesChanged(moved.flatMap { (was, now) -> listOf(File(from, was.video.file).path, File(to, now.video.file).path) })
                true
            }.also { if (it) io.launch { mendAll() } }
        } finally { busyMoving.set(false) }
    }
    private val busyMoving = java.util.concurrent.atomic.AtomicBoolean()

    /** M32 F3: the saved videos are being moved to another folder: no download starts and none is removed meanwhile */
    val moving: Boolean get() = busyMoving.get()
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
    // the connections of RangeFetch, so one download alone uses them all)
    private val slots = Semaphore(4)

    fun has(id: String) = id in index.value.items
    fun downloading(id: String) = id in progress

    /** the file of [f] in [folder] while it is still the one this app put there: under a title only with the length it was saved with (it may be another by now, yours) */
    private fun mine(folder: File, f: SavedFile): File? {
        val x = File(folder, f.file)
        if (folder == home || '/' in f.file) { MuxIndex.restore(x); return x.takeIf { it.isFile } }      // M32 F6: an index repair cut short left only its .bak
        return x.takeIf { it.isFile && it.length() == f.size }
    }

    /** a saved video as a stream for the player; null when it isn't saved (or its files are gone) */
    fun stream(id: String): Stream? {
        val s = index.value.items[id] ?: return null
        val vf = mine(dir, s.video) ?: return null
        val af = mine(dir, s.audio) ?: return null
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
        val busy = { needsLine(player.value, saved = app.playback.stream?.client == "offline") }
        jobs[v.id] = app.scope.launch {
            // M36: the Wi-Fi and the processor stay awake for it (counted: until the last download has ended)
            app.platform.keepAwake(true)
            val place = File(work, v.id)             // (as the folder is now; it can't be changed while a download runs)
            try {
                val (got, written) = slots.withPermit { withContext(Dispatchers.IO) {
                    val made = if (audioOnly) downloadSound(v, place, busy) else download(v, place, maxHeight, track, caption, busy)
                    ensureActive()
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
                // M38 F1: a cancel can end as the error of the step it interrupted (a join that fails): still a cancel, nothing is kept
                if (!isActive) {
                    withContext(Dispatchers.IO + NonCancellable) { place.deleteRecursively() }
                    ensureActive()          // (throws the cancellation, as the branch above does)
                }
                Streams.forget(v.id)        // (the kept answer may be what is wrong: a live stream that has ended since, a link that is no good)
                // a dropped connection keeps the unfinished stream files (their names carry itag and size): a try again carries on from them;
                // with little room left, or a video cancelled by you (above), everything goes
                withContext(Dispatchers.IO) {
                    if (work.usableSpace > (300L shl 20)) place.clearButParts() else place.deleteRecursively()
                }
                app.toast(tr("Couldn't download: {e}").replace("{e}", e.message ?: e.toString()))
            } finally {
                app.platform.keepAwake(false)
                claims.drop(v.id)
                progress.remove(v.id); pending.remove(v.id); jobs.remove(v.id); speed.remove(v.id); meters.remove(v.id)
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
        val s = index.value.items[id] ?: return
        index.update { it.copy(items = it.items - id) }
        io.launch { files.withLock {
            flush()
            dropFiles(folder, s)
            // (not those of the same video saved again meanwhile)
            if (s.caption?.own == true && index.value.items[id]?.caption == null) File(home, s.caption.file).delete()
            app.platform.filesChanged(listOf(File(folder, s.video.file).path))
        } }
    }

    // ------------------------------------------------------------------ downloading

    private suspend fun download(v: Video, place: File, maxHeight: Int, track: String?, caption: Caption?, busy: () -> Boolean): Made {
        val log = DownloadLog.Entry()
        val s = streamOf(v.id)
        if (s.live) error(tr("Live streams can't be downloaded"))
        val video = pickVideo(s.video, maxHeight) ?: error(tr("This video can't be downloaded"))
        val audio = pickAudio(s.audio, video, track) ?: error(tr("This video can't be downloaded"))
        log.links(from(s), "${video.height}p ${video.codecFamily}")
        ready(place)
        val vFile = File(place, "video.${ext(video)}")
        val aFile = File(place, "audio.${ext(audio)}")
        val vPart = partFile(video, vFile)
        val aPart = partFile(audio, aFile)
        // M34 F20: room for twice the video, and some for the system: the two parts and the finished file. What an earlier try left of the parts is there already
        checkSpace(v.id, 2 * (video.contentLength + audio.contentLength), have(video, vPart) + have(audio, aPart), video.contentLength + audio.contentLength)
        // the captions, cleaned as the player shows them; without them the video is still saved
        val captions = File(place, "captions.vtt")
        val cap = caption?.let { want ->
            runCatching {
                val c = s.captions.firstOrNull { it.lang == want.lang && it.name == want.name } ?: want
                val text = Net.get(YouTube.captionUrl(c))      // (Net cleans YouTube's captions as they arrive)
                require("-->" in text)
                captions.writeText(text)
                SavedCaption(c.lang, c.name, captions.name)
            }.getOrNull()
        }
        val total = (video.contentLength + audio.contentLength).coerceAtLeast(1)
        var before = 0L
        // M34 F7: both stay parts until they are joined: a sound that failed took the finished picture with it, and the next try fetched it again
        val vSize = fetch(video, vFile, keepPart = true, busy = busy, log = log, renew = { fresh(v.id, video, it) }) { got -> report(v.id, before + got, total) }
        before = vSize
        fetch(audio, aFile, keepPart = true, busy = busy, log = log, renew = { fresh(v.id, audio, it) }) { got -> report(v.id, before + got, total) }
        if (!place.isDirectory) error("folder gone")
        // always one file: the picture and the sound put together, the two parts removed
        val one = File(place, "${v.id}.${ext(video)}")
        log.join {
            try {
                Mux.join(vPart, aPart, one, webm = video.mime.endsWith("webm")) { vPart.delete(); aPart.delete() }
            } catch (e: Exception) {
                vPart.delete(); aPart.delete()       // parts that cannot be joined are never carried on
                throw e
            }
        }
        DownloadLog.add(log)
        val size = one.length()
        return Made(SavedVideo(
            id = v.id, title = s.title.ifEmpty { v.title }, author = s.author.ifEmpty { v.author },
            channelId = s.channelId.ifEmpty { v.channelId }, lengthSec = s.lengthSec.takeIf { it > 0 } ?: v.lengthSec,
            video = saved(video, size, one.name), audio = saved(audio, size, one.name), at = System.currentTimeMillis() / 1000,
            audioName = if (track != null && audio.audioTrack == track) audio.audioTrackName ?: audio.audioLang ?: "" else "",
            caption = cap, views = s.views, plain = true,
        ), one, captions.takeIf { cap != null })
    }

    /** a song's sound alone: the best mp4 (AAC) track, which every player opens, saved as one file */
    private suspend fun downloadSound(v: Video, place: File, busy: () -> Boolean): Made {
        val log = DownloadLog.Entry()
        val s = streamOf(v.id)
        if (s.live) error(tr("Live streams can't be downloaded"))
        val usable = s.audio.filter { it.indexRange != null && !it.drc }
        val main = usable.filter { it.audioDefault }.ifEmpty { usable }
        val audio = (main.filter { it.mime.endsWith("mp4") }.ifEmpty { main }).maxByOrNull { it.bitrate } ?: error(tr("This video can't be downloaded"))
        log.links(from(s), "sound")
        ready(place)
        checkSpace(v.id, 2 * audio.contentLength, 0, audio.contentLength)
        val got = File(place, "audio.${ext(audio)}")
        val total = audio.contentLength.coerceAtLeast(1)
        fetch(audio, got, busy = busy, log = log, renew = { fresh(v.id, audio, it) }) { n -> report(v.id, n, total) }
        if (!place.isDirectory) error("folder gone")
        // M36: YouTube's fragments become an ordinary file here too; what can't be made one stays as it came, as before
        val one = File(place, "${v.id}.${ext(audio)}")
        log.join {
            val plain = Mux.tryPlain(listOf(got), one, webm = audio.mime.endsWith("webm")) == true
            if (!plain) { one.delete(); if (!got.renameTo(one)) error("rename") }
        }
        DownloadLog.add(log)
        val f = saved(audio, one.length(), one.name)
        return Made(SavedVideo(
            id = v.id, title = s.title.ifEmpty { v.title }, author = s.author.ifEmpty { v.author },
            channelId = s.channelId.ifEmpty { v.channelId }, lengthSec = s.lengthSec.takeIf { it > 0 } ?: v.lengthSec,
            video = f, audio = f, at = System.currentTimeMillis() / 1000, views = s.views, plain = true,
        ), one)
    }

    /**
     * A link for [f] in place of [refused]: the one in the answer the app has by now (the picture's renewal brought the sound's too), else from a
     * new one. The same track (language, dynamic range) as well as the same itag: a dub must not start in the middle of the file.
     */
    private suspend fun fresh(id: String, f: Format, refused: String): String? = withContext(Dispatchers.Main) {
        suspend fun link() = Streams.get(app.scope, id).let { s -> (s.video + s.audio).firstOrNull { it.itag == f.itag && it.audioTrack == f.audioTrack && it.drc == f.drc }?.url }
        link()?.takeIf { it != refused } ?: run { Streams.forget(id); link() }
    }

    /** who gave the links, for the report; where they came locked also how the solver got ready, which is most of the wait */
    private fun from(s: Stream) = s.client + (if (s.client == Clients.TV.name) Cipher.solver?.detail?.ifEmpty { null }?.let { " (solver: $it)" } ?: "" else "")

    /** makes a download's working folder, with nothing in it but the unfinished parts of an earlier try (also one an earlier version left in the chosen folder) */
    private fun ready(place: File) {
        // (it is written to only at the end: better said now than after an hour)
        if (!dir.isDirectory && !dir.mkdirs() || !dir.canWrite()) error(tr("YT Lite can't write to that folder."))
        place.clearButParts(); place.mkdirs()
        // half a joined file, left by a kill: never carried on, only in the way
        place.listFiles().orEmpty().filter { it.name.startsWith(place.name) }.forEach { it.delete() }
        val old = File(dir, place.name)
        if (old.isDirectory && abandoned(old, Long.MAX_VALUE, emptyToo = false)) {
            old.listFiles().orEmpty().filter { it.name.endsWith(".part") }.forEach { it.renameTo(File(place, it.name)) }
            SavedFiles.clearOld(old, place.name)
        }
    }

    /** M32 F36: each download's own last report (one shared time let a fast download hide the others' bars) */
    private val lastReport = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** [got] of [total] bytes of the download [id] are there */
    private fun report(id: String, got: Long, total: Long) {
        val f = got.toFloat() / total
        val now = System.currentTimeMillis()
        if (now - (lastReport[id] ?: 0L) < 250 && f < 1f) return
        if (f >= 1f) lastReport.remove(id) else lastReport[id] = now
        app.scope.launch { if (id in progress) { progress[id] = f.coerceIn(0f, 1f); meters.getOrPut(id) { Meter() }.at(now, got)?.let { speed[id] = it } } }
    }

    /** M36: how fast each download under way comes in, bytes a second over the last few seconds (for the Downloads page) */
    val speed = mutableStateMapOf<String, Long>()
    private val meters = HashMap<String, Meter>()

    /** free bytes seen when a download was last refused for lack of room, 0 = it was not */
    @Volatile private var lowAt = 0L
    private val claims = SpaceClaims()

    /** false while the disk is still about as full as when the last download was refused: automatic downloads wait, nothing is asked of the network */
    fun roomToTry(): Boolean = lowAt == 0L || work.usableSpace > lowAt + (100L shl 20)

    /** refuses a download that would not fit: [full] bytes where it is put together, of which [have] are there already, what the other downloads under way still have to write (M39), [size] in the chosen folder (usually the same storage), and 200 MB for the system */
    private fun checkSpace(id: String, full: Long, have: Long, size: Long) {
        val w = work.apply { mkdirs() }
        val free = w.usableSpace
        if (!claims.take(id, full, have, free) { other -> File(w, other).listFiles().orEmpty().sumOf { it.length() } } || dir.usableSpace.let { it > 0 && it < size + (200L shl 20) }) { lowAt = free; claims.drop(id); error(tr("Not enough free space on this device")) }
        lowAt = 0L
    }

    /** empties a download's working folder for a new try but keeps the unfinished parts, which [fetch] carries on from */
    private fun File.clearButParts() {
        listFiles()?.forEach { if (!it.name.endsWith(".part")) it.deleteRecursively() }
    }

    /** what downloads that were never carried on, moves and mends left behind when Android killed the app */
    private fun cleanOrphans() {
        val old = System.currentTimeMillis() - 2 * 86_400_000L
        // the working folders: all of it is this app's own
        for (w in setOf(work, File(home, "unfinished"))) if (w.canonicalPath != dir.canonicalPath) for (d in w.listFiles().orEmpty())
            if (d.name !in progress && d.walkBottomUp().all { it.lastModified() < old }) d.deleteRecursively()
        val items = index.value.items
        // captions of videos that are gone (one removed just as it got its place); not when the list is empty: it may only have been unreadable this time
        if (items.isNotEmpty()) for (c in File(home, "captions").listFiles().orEmpty()) if (c.nameWithoutExtension !in items && c.lastModified() < old) c.delete()
        for (d in dir.listFiles().orEmpty()) {
            if (SavedFiles.isLeftCopy(d, old)) { d.delete(); continue }
            // only this app's own folders (named by the 11-character video id): the folder may be one you picked, with other apps' files in it
            if (!d.isDirectory || !SavedFiles.ID_FOLDER.matches(d.name) || d.name in progress) continue
            val saved = items[d.name]
            // M36: its video lies in the chosen folder itself by now (killed between the two), or it is a download of an earlier version that never ended
            // (an empty folder only in the app's own: in Downloads or Movies it may be anyone's)
            if (if (saved != null) '/' !in saved.video.file else abandoned(d, old, emptyToo = dir == home)) SavedFiles.clearOld(d, d.name)
        }
    }

    private fun saved(f: Format, size: Long, name: String) = SavedFile(
        itag = f.itag, mime = f.mime, codecs = f.codecs, width = f.width, height = f.height, fps = f.fps, bitrate = f.bitrate,
        size = size,
        sampleRate = f.sampleRate, channels = f.channels, file = name,
    )

    private fun ext(f: Format) = if (f.mime.endsWith("webm")) "webm" else if (f.isVideo) "mp4" else "m4a"

    companion object {
        private const val CHUNK = 10L shl 20

        /** before M36, in a video's folder until the video was in the list of saved ones: a download Android killed is told by it (see [abandoned]) */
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
         * ([renew], which is told the refused one) and it carries on where it stopped, several at once again. Returns the size.
         * [keepPart]: the whole file stays under its part's name ([partFile]).
         */
        internal suspend fun fetch(f: Format, out: File, keepPart: Boolean = false, busy: () -> Boolean = { false }, log: DownloadLog.Entry? = null,
                                   renew: suspend (refused: String) -> String? = { null }, progress: (Long) -> Unit): Long = coroutineScope {
            // M38 F1: a cancelled download closes the request under way: a blocked call ends at once (as in RangeFetch.read and Net.get)
            val asking = AtomicReference<okhttp3.Call?>(null)
            val guard = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { asking.get()?.cancel() } }
            try {
                fetchHere(f, out, keepPart, busy, log, renew, progress, asking)
            } catch (e: java.io.IOException) {
                ensureActive()              // (a cancel shows as a closed connection: it stays a cancel)
                throw e
            } finally { guard.cancel() }
        }

        /** [fetch] itself; the request of its one connection is always in [asking] */
        private suspend fun fetchHere(f: Format, out: File, keepPart: Boolean, busy: () -> Boolean, log: DownloadLog.Entry?,
                                      renew: suspend (refused: String) -> String?, progress: (Long) -> Unit, asking: AtomicReference<okhttp3.Call?>): Long {
            val part = partFile(f, out)
            var url = f.url
            var len = f.contentLength
            var have = have(f, part)
            if (have == 0L) part.delete()
            var renewed = 0
            log?.begin(have)
            var again = 3            // times the pieces are tried again after one that did come this way
            var several = true       // once for each link: what the pieces can't get, the loop below does (and says why)
            FileOutputStream(part, have > 0).use { sink ->
                while (len <= 0 || have < len) {
                    coroutineContext.ensureActive()
                    if (several && len - have > RangeFetch.piece) {
                        several = false
                        have = RangeFetch.append(url, have, len, sink, busy, log, progress)
                        if (sink.channel.size() > have) sink.channel.truncate(have)    // (a write that failed half way)
                        continue
                    }
                    val to = if (len > 0) minOf(len - 1, have + CHUNK - 1) else have + CHUNK - 1
                    val call = Net.client.newCall(Request.Builder().url(url).header("Range", "bytes=$have-$to").build())
                    asking.set(call)
                    coroutineContext.ensureActive()         // (a cancel just before had no call to close yet)
                    val r = call.execute()
                    val code = r.code
                    if (code == 403 || code == 410) {
                        r.close()
                        if (renewed++ >= 3) error("HTTP $code")
                        log?.renewed()
                        url = renew(url) ?: error("HTTP $code")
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
                    if (code == 206 && len > 0 && (r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: len) != len) {
                        // another file by now (YouTube made it anew, a fresh link gives that one): never put behind the beginning of the old one
                        r.close()
                        error(tr("The download stopped early"))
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
                    if (code == 206 && got > 0 && again-- > 0) several = true
                    // a whole file in one answer, or nothing more to come: done
                    if (code == 200 || got == 0L) break
                }
            }
            log?.end(have)
            if (len > 0 && have < len) error(tr("The download stopped early"))
            if (len > 0 && have > len) error(tr("The download stopped early"))
            if (keepPart) return have
            out.delete()
            if (!part.renameTo(out)) error(tr("The download stopped early"))
            return have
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
         * M36: whether the video in the player needs the line for itself: it is filling up, or it streams with less than 35 seconds loaded ahead
         * (it loads up to 60 and starts again at 30: at 35 a download steps aside in time). [saved]: it plays from this device. 1.20.1 held a download to one connection while anything played
         */
        internal fun needsLine(s: PlayerState, saved: Boolean): Boolean = when {
            saved || !(s.playing || s.buffering) -> false
            s.buffering -> true
            s.durationMs > 0 && s.bufferedMs >= s.durationMs - 1_000 -> false         // all of it is there
            else -> s.bufferedMs - s.positionMs < 35_000
        }

        /**
         * The files of [videos] go from [from] to [to], under the names they have, or their titles where those are taken: (as it was, as it is now) for each, or null when one could not
         * go ([room] says whether another storage has space for that many bytes): then those that had gone are back where they were. Nothing that was
         * in [to] is written over. M34 F11: a whole copy counts, also when the original can't be deleted
         */
        internal fun moveSaved(videos: List<SavedVideo>, from: File, to: File, room: (Long) -> Boolean = { true },
                               rename: (File, File) -> Boolean = File::renameTo, delete: (File) -> Boolean = File::delete): List<Pair<SavedVideo, SavedVideo>>? {
            val moved = ArrayList<Pair<SavedVideo, SavedVideo>>()
            /** one file, under [title]: its new name; null when it stayed */
            fun one(s: SavedVideo, file: String, title: String): String? {
                val source = File(from, file).also { if ('/' in file) MuxIndex.restore(it) }
                // it keeps its name (an old one its folder too) when that is free there: a move that was killed is then carried on by doing it again
                val same = File(to, file)
                val free = if ('/' in file) !same.exists() && same.parentFile!!.let { it.isDirectory || it.mkdir() }
                    else try { same.createNewFile() } catch (e: java.io.IOException) { false }
                val target = if (free) same else try { SavedFiles.claim(to, title, s.id, source.extension) } catch (e: IllegalStateException) { return null }
                if (SavedFiles.move(source, target, room, rename, delete)) return target.relativeTo(to).path
                target.delete()
                if (target.parentFile != to) target.parentFile?.delete()      // (only when nothing is in it)
                return null
            }
            /** (no check for room: that is where they just were; what is left of a video there is this app's own, so it is written over) */
            fun back(file: String, name: String?) { if (name != null) File(from, file).let { it.parentFile?.mkdirs(); SavedFiles.move(File(to, name), it, rename = rename); if ('/' in name) File(to, name).parentFile?.delete() } }
            for (s in videos) {
                val video = one(s, s.video.file, s.title)
                val audio = if (s.audio.file == s.video.file) video else if (video == null) null else one(s, s.audio.file, s.title + " (sound)")
                if (video == null || audio == null) {
                    back(s.video.file, video)
                    for ((was, now) in moved) { back(was.video.file, now.video.file); if (was.audio.file != was.video.file) back(was.audio.file, now.audio.file) }
                    return null
                }
                moved += s to s.copy(video = s.video.copy(file = video, size = File(to, video).length()), audio = s.audio.copy(file = audio, size = File(to, audio).length()))
            }
            return moved
        }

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


/** M39: the room the downloads under way still need, so that two that each fit alone do not fill the storage together and both fail near their end */
internal class SpaceClaims {
    private val full = HashMap<String, Long>()

    /** room for [id]'s [need] bytes, of which [have] are there already, beside what the others still have to write ([written]: what each has so far) and 200 MB; [free] 0 = not known */
    @Synchronized fun take(id: String, need: Long, have: Long, free: Long, written: (String) -> Long): Boolean {
        val others = full.entries.filter { it.key != id }.sumOf { (it.value - written(it.key)).coerceAtLeast(0) }
        if (free > 0 && free < need - have + others + (200L shl 20)) return false
        full[id] = need
        return true
    }

    @Synchronized fun drop(id: String) { full.remove(id) }
}
