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
 * Videos saved on this device to watch without internet. The video and the audio are kept as
 * YouTube serves them (two files with their index), so no conversion is needed: Android's player
 * reads them through the same DASH description it uses online, the desktop's mpv opens them directly.
 */
class Offline(private val app: AppState) {
    /** the app's own folder: the list of saved videos always stays here */
    private val home = File(app.platform.dataDir.toString(), "offline")
    /** where the videos' files are: the folder picked in Downloads, or the app's own */
    private val dir: File get() = app.store.settings.value.offlineDir.ifEmpty { null }?.let(::File) ?: home
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val index = JsonFile(File(home, "index.json").toOkioPath(), OfflineIndex.serializer(), OfflineIndex(), io)
    val folder: String get() = dir.absolutePath

    init {
        // saved videos from before the index (MuxIndex) are given one, once each, a little after start
        io.launch {
            kotlinx.coroutines.delay(15_000)
            runCatching { cleanOrphans() }
            for (s in index.value.items.values.toList()) {
                if (s.video.file != s.audio.file || s.id in progress) continue
                val mark = File(dir, "${s.id}/.seekable")
                if (mark.exists()) continue
                if (MuxIndex.ensure(File(dir, s.video.file))) runCatching { mark.createNewFile() }
            }
        }
    }

    /**
     * Moves the saved videos to [path] and keeps new ones there. Waits for no download: false
     * while one is under way, or when the folder can't be written; then nothing has moved.
     */
    suspend fun moveTo(path: String): Boolean = withContext(Dispatchers.IO) {
        if (progress.isNotEmpty()) return@withContext false
        val from = dir
        val to = File(path)
        if (to.canonicalPath == from.canonicalPath) return@withContext true
        if (!to.isDirectory && !to.mkdirs() || !to.canWrite()) return@withContext false
        val moved = ArrayList<String>()
        fun move(a: File, b: File) = a.renameTo(b) || runCatching { a.copyRecursively(b, overwrite = true) }.isSuccess && a.deleteRecursively()
        for (id in index.value.items.keys) {
            val a = File(from, id)
            if (!a.exists()) continue
            if (move(a, File(to, id))) moved += id
            else {
                // put back what already went, so every video still plays from where the list says
                File(to, id).deleteRecursively()
                for (m in moved) move(File(to, m), File(from, m))
                return@withContext false
            }
        }
        flush()
        app.store.settings.update { it.copy(offlineDir = if (to.canonicalPath == home.canonicalPath) "" else to.absolutePath) }
        true
    }
    val saved: StateFlow<OfflineIndex> get() = index.state

    /** writes the list of saved videos now (a kill right after a download must not orphan the files); call off the main thread when it can be */
    fun flush() { index.flushNow() }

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
    // parallel streams from one address is what makes YouTube ask for a sign-in
    private val slots = Semaphore(4)

    fun has(id: String) = id in index.value.items
    fun downloading(id: String) = id in progress

    /** a saved video as a stream for the player; null when it isn't saved (or its files are gone) */
    fun stream(id: String): Stream? {
        val s = index.value.items[id] ?: return null
        val vf = File(dir, s.video.file)
        val af = File(dir, s.audio.file)
        if (!vf.isFile || !af.isFile) return null
        val caps = s.caption?.let { c -> File(dir, c.file).takeIf { it.isFile }?.let { listOf(Caption(c.lang, c.name, it.toURI().toString(), false)) } }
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
            captions = s.caption?.let { c -> File(dir, c.file).takeIf { it.isFile }?.let { listOf(Caption(c.lang, c.name, it.toURI().toString(), false)) } }
                ?: emptyList(),
            expiresAt = Long.MAX_VALUE, client = "offline",
        )
    }

    /** [track] = an audio track other than the original; [caption] = captions to keep with it */
    /** [audioOnly] a song: only its sound, one small .m4a (the music player's save button) */
    fun start(v: Video, maxHeight: Int, track: String? = null, caption: Caption? = null, audioOnly: Boolean = false) {
        if (has(v.id) || downloading(v.id)) return
        progress[v.id] = 0f
        pending[v.id] = v
        app.toast(tr("Downloading: {t}").replace("{t}", v.title))
        jobs[v.id] = app.scope.launch {
            try {
                val got = slots.withPermit { withContext(Dispatchers.IO) { if (audioOnly) downloadSound(v) else download(v, maxHeight, track, caption) } }
                index.update { it.copy(items = it.items + (v.id to got)) }
                withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { flush() }   // not cancellable: the folder is in the list now
                app.toast(if (caption != null && got.caption == null) tr("The captions couldn't be added, the video was saved without them")
                    else tr("Saved for offline: {t}").replace("{t}", got.title))
            } catch (e: CancellationException) {
                withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { File(dir, v.id).deleteRecursively() }
                throw e
            } catch (e: Exception) {
                // a dropped connection keeps the unfinished stream files (their names carry itag and size): a try again carries on from them;
                // with little room left, or a video cancelled by you (above), everything goes
                withContext(Dispatchers.IO) {
                    val f = File(dir, v.id)
                    if (dir.usableSpace > (300L shl 20)) f.clearButParts() else f.deleteRecursively()
                }
                app.toast(tr("Couldn't download: {e}").replace("{e}", e.message ?: e.toString()))
            } finally {
                progress.remove(v.id); pending.remove(v.id); jobs.remove(v.id)
            }
        }
    }

    fun cancel(id: String) { jobs[id]?.cancel() }

    fun remove(id: String) {
        index.update { it.copy(items = it.items - id) }
        io.launch { flush(); File(dir, id).deleteRecursively() }
    }

    // ------------------------------------------------------------------ downloading

    private suspend fun download(v: Video, maxHeight: Int, track: String?, caption: Caption?): SavedVideo {
        val s = YouTube.stream(v.id)
        if (s.live) error(tr("Live streams can't be downloaded"))
        val video = pickVideo(s.video, maxHeight) ?: error(tr("This video can't be downloaded"))
        val audio = pickAudio(s.audio, video, track) ?: error(tr("This video can't be downloaded"))
        // room for the two parts, the joined file and the index copy (about 3 times), and some for the system
        checkSpace(3 * (video.contentLength + audio.contentLength))
        val folder = File(dir, v.id).apply { clearButParts(); mkdirs() }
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
        val vName = "${v.id}/video.${ext(video)}"
        val aName = "${v.id}/audio.${ext(audio)}"
        val total = (video.contentLength + audio.contentLength).coerceAtLeast(1)
        var before = 0L
        val vSize = fetch(v.id, video, File(dir, vName)) { got -> report(v.id, (before + got).toFloat() / total) }
        before = vSize
        val aSize = fetch(v.id, audio, File(dir, aName)) { got -> report(v.id, (before + got).toFloat() / total) }
        if (!folder.isDirectory) error("folder gone")
        // always one file: the picture and the sound put together, the two parts removed
        val oneName = "${v.id}/${v.id}.${ext(video)}"
        Mux.join(File(dir, vName), File(dir, aName), File(dir, oneName))
        File(dir, vName).delete(); File(dir, aName).delete()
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
    private suspend fun downloadSound(v: Video): SavedVideo {
        val s = YouTube.stream(v.id)
        if (s.live) error(tr("Live streams can't be downloaded"))
        val usable = s.audio.filter { it.indexRange != null && !it.drc }
        val main = usable.filter { it.audioDefault }.ifEmpty { usable }
        val audio = (main.filter { it.mime.endsWith("mp4") }.ifEmpty { main }).maxByOrNull { it.bitrate } ?: error(tr("This video can't be downloaded"))
        checkSpace(audio.contentLength)
        val folder = File(dir, v.id).apply { clearButParts(); mkdirs() }
        val name = "${v.id}/${v.id}.${ext(audio)}"
        val total = audio.contentLength.coerceAtLeast(1)
        val size = fetch(v.id, audio, File(dir, name)) { got -> report(v.id, got.toFloat() / total) }
        if (!folder.isDirectory) error("folder gone")
        val f = saved(audio, size, name).copy(init = null, index = null)
        return SavedVideo(
            id = v.id, title = s.title.ifEmpty { v.title }, author = s.author.ifEmpty { v.author },
            channelId = s.channelId.ifEmpty { v.channelId }, lengthSec = s.lengthSec.takeIf { it > 0 } ?: v.lengthSec,
            video = f, audio = f, at = System.currentTimeMillis() / 1000, views = s.views,
        )
    }

    private var lastReport = 0L
    private fun report(id: String, f: Float) {
        val now = System.currentTimeMillis()
        if (now - lastReport < 250 && f < 1f) return
        lastReport = now
        app.scope.launch { if (id in progress) progress[id] = f.coerceIn(0f, 1f) }
    }

    /**
     * Downloads one stream file in 10 MB pieces (one long request is slowed down by YouTube).
     * When the link expires or is refused part way, a fresh one is asked for and it carries on
     * where it stopped. Returns the size.
     */
    private suspend fun fetch(id: String, f: Format, out: File, progress: (Long) -> Unit): Long {
        // the part's name carries the itag and the size: a part of another stream is never carried on
        val part = File(out.path + ".${f.itag}.${f.contentLength}.part")
        var url = f.url
        var len = f.contentLength
        var have = if (len > 0 && part.isFile && part.length() in 1 until len) part.length() else 0L
        if (have == 0L) part.delete()
        var renewed = 0
        FileOutputStream(part, have > 0).use { sink ->
            while (len <= 0 || have < len) {
                coroutineContext.ensureActive()
                val to = if (len > 0) minOf(len - 1, have + CHUNK - 1) else have + CHUNK - 1
                val r = Net.client.newCall(Request.Builder().url(url).header("Range", "bytes=$have-$to").build()).execute()
                val code = r.code
                if (code == 403 || code == 410) {
                    r.close()
                    if (renewed++ >= 3) error("HTTP $code")
                    // the same track (language, dynamic range) as well as the same itag: a dub must not start in the middle of the file
                    url = YouTube.stream(id).let { s ->
                        (s.video + s.audio).firstOrNull { it.itag == f.itag && it.audioTrack == f.audioTrack && it.drc == f.drc }?.url
                    } ?: error("HTTP $code")
                    continue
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
        out.delete()
        if (!part.renameTo(out)) error(tr("The download stopped early"))
        return have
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
            val files = d.listFiles().orEmpty()
            if (files.all { it.name.endsWith(".part") || it.name.endsWith(".idx") }) {
                // an empty folder counts by its own age (a download may have just made it)
                if ((files.isNotEmpty() || d.lastModified() < old) && files.all { it.lastModified() < old }) d.deleteRecursively()
            }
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
            return (main.filter { it.mime.endsWith(want) }.ifEmpty { main }).maxByOrNull { it.bitrate }
        }
    }
}

