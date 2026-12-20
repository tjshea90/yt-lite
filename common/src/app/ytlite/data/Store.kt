package app.ytlite.data

import app.ytlite.engine.Video
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.put
import app.ytlite.engine.Sys
import app.ytlite.engine.SysLock
import app.ytlite.engine.hex
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import kotlin.random.Random

val storeJson = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

/** One JSON file kept in memory as a StateFlow and written back (atomically) shortly after each change. */
@OptIn(FlowPreview::class)
class JsonFile<T>(private val file: Path, private val ser: KSerializer<T>, private val empty: T, scope: CoroutineScope) {
    // a getter, not a field: load() runs in the first initializer below, before fields after it are set
    private val fs: FileSystem get() = FileSystem.SYSTEM
    // the debounced save (a background thread) and flushNow (the main one) may meet
    private val writing = SysLock()
    /** what was last read from the file or written to it: a flush with nothing new to say writes nothing (it ran for all six files on every Home press, on the main thread) */
    @kotlin.concurrent.Volatile private var onDisk: T? = null
    /** the file couldn't be READ (not: it was read and is wrong): nothing is written over it this run */
    @kotlin.concurrent.Volatile private var unreadable = false
    /** M32 F1: the value came from the .bak (the file itself was missing or bad): the next save must not move that file over the good .bak */
    @kotlin.concurrent.Volatile private var fromBackup = false
    // (declared above flow: load() sets them, and an initializer below would reset them; load() sets onDisk only for a value read from the file itself,
    // so a value taken from the .bak is written back to the file by the first save)
    private val flow = MutableStateFlow(load() ?: empty)
    val state: StateFlow<T> get() = flow
    val value: T get() = flow.value

    init {
        // Windows: an antivirus, the search indexer or a second copy of the app can hold the file for a moment.
        // Try again a few times, and never let a save that fails take the app down (it did: issue #47)
        // M32 F1: no drop(1): the first value may already be a change (the save itself skips a value that is what the file holds)
        flow.debounce(400).onEach {
            for (i in 1..5) { if (trySave()) break; delay(300L * i) }
        }.launchIn(scope)
    }

    private fun bak(): Path = (file.toString() + ".bak").toPath()

    /** the text of [p], read again a few times when the device says it can't (a read error is not a corrupt file); null = not there */
    private fun readText(p: Path): String? {
        var last: okio.IOException? = null
        for (i in 1..3) {
            try { return if (fs.exists(p)) fs.read(p) { readUtf8() } else null } catch (e: okio.IOException) { last = e }
        }
        throw last!!
    }

    private fun load(): T? {
        val text = try { readText(file) } catch (e: okio.IOException) { unreadable = true; return null }
        if (text != null) {
            try { return storeJson.decodeFromString(ser, text).also { onDisk = it } } catch (e: Exception) {
                // keep the unreadable file for the user instead of overwriting it with nothing
                runCatching { fs.copy(file, (file.toString() + ".broken-" + Sys.nowMs()).toPath()) }
            }
        }
        // the file is missing (a kill between the two renames of a save) or was bad: the copy before it
        return try { readText(bak())?.let { storeJson.decodeFromString(ser, it) }?.also { fromBackup = true } } catch (e: Exception) { null }
    }

    /** writes what the flow holds NOW (not what was held when a retry was queued) */
    private fun save() = writing.run {
        if (unreadable) throw okio.IOException("not read")
        val v = flow.value
        // M32 F1: what the file already holds is not written again (a delayed save after a flush of the same value)
        if (v === onDisk) return@run
        file.parent?.let { fs.createDirectories(it) }
        val tmp = (file.toString() + ".tmp").toPath()
        val text = storeJson.encodeToString(ser, v)
        fs.write(tmp) { writeUtf8(text) }
        // on the disk before the swap: a dead battery then leaves the old file or the new one, not half of one
        runCatching { fs.openReadWrite(tmp).use { it.flush() } }
        val b = bak()
        // M32 F1: a file that was missing or bad at start is not moved over the good .bak it was restored from
        val had = fs.exists(file) && !fromBackup
        if (had) fs.atomicMove(file, b)
        try {
            fs.atomicMove(tmp, file)
        } catch (e: okio.IOException) {
            if (had) runCatching { fs.atomicMove(b, file) }
            runCatching { fs.delete(tmp) }
            throw e
        }
        onDisk = v
        fromBackup = false
    }

    /** false when the file couldn't be written this time (the next change, or the retry, writes it) */
    private fun trySave(): Boolean = try { save(); true } catch (e: Exception) { false }

    fun update(f: (T) -> T) = flow.update(f)

    /** writes the file now, unless it already holds this very value; false when it could not be written (the delayed save tries again) */
    fun flushNow(): Boolean = if (flow.value === onDisk) true else trySave()

    /** a copy of what's in it, written to [to] (another person's folder, see Store.switchPerson), through a temporary file.
     *  M32 F2: throws when this file could not be read at start (what it holds is the empty fallback, not the person's data) */
    fun copyTo(to: Path) {
        if (unreadable) throw okio.IOException("not read")
        val text = storeJson.encodeToString(ser, flow.value)
        to.parent?.let { fs.createDirectories(it) }
        val tmp = (to.toString() + ".tmp").toPath()
        fs.write(tmp) { writeUtf8(text) }
        runCatching { fs.openReadWrite(tmp).use { it.flush() } }
        fs.atomicMove(tmp, to)
    }

    /** M32 F2: what [from] holds (nothing there: empty); null when it is there but cannot be read or decoded */
    fun readFrom(from: Path): T? = try {
        readText(from)?.let { storeJson.decodeFromString(ser, it) } ?: empty
    } catch (e: Exception) { null }

    /** [v] (read with [readFrom]) in place of what it held; written to its own file now (the delayed save retries a failure) */
    fun put(v: T) {
        flow.value = v
        trySave()
    }

    /** what [from] holds (nothing there: empty) in place of what it held; saved to its own file shortly. A file that can't be read leaves the current one as it is */
    fun takeFrom(from: Path) {
        put(readFrom(from) ?: return)
    }
}

/** The people who use the app on this device, each with a library, taste and settings of their own (a household on one TV) */
@Serializable
data class People(
    /** who is using it now; "" is the first person, whose files have always been in the data folder itself */
    val current: String = "",
    /** everyone, the first person included (as [firstName]) */
    val names: List<String> = emptyList(),
    val firstName: String = "",
    /** person id -> their PIN, hashed (Store.pinHash); someone without one is picked with no question */
    val pins: Map<String, String> = emptyMap(),
    /** phones and computers: ask who is watching when the app opens (a TV always asks) */
    val askOnOpen: Boolean = false,
)

private fun now() = Sys.nowMs() / 1000

/** The app's data: library, learned taste and settings, each in its own file. */
class Store(dir: Path) {
    private val scope = CoroutineScope(SupervisorJob() + Sys.IO)
    val lib = JsonFile(dir / "library.json", Library.serializer(), Library(), scope)
    val taste = JsonFile(dir / "taste.json", Taste.serializer(), Taste(), scope)
    val settings = JsonFile(dir / "settings.json", Settings.serializer(), Settings(), scope)
    /** the performance test is running: what it opens, plays and searches is not remembered (history, resume points, what is learned). Not saved: only for this run of the app */
    @kotlin.concurrent.Volatile var quiet = false
    /** nothing is remembered about what is watched or searched: the person paused the history, or the performance test runs */
    val noHistory: Boolean get() = quiet || settings.value.historyOff
    /** the taste profiles not in use, by name ("" = the main one); the one in use is [taste] (see rec/Profiles) */
    val profiles = JsonFile(dir / "profiles.json", MapSerializer(String.serializer(), Taste.serializer()), emptyMap(), scope)
    /** channel id -> its picture, for cards whose list came without one (see channelAvatar) */
    val avatars = JsonFile(dir / "avatars.json", MapSerializer(String.serializer(), String.serializer()), emptyMap(), scope)
    /** the music tab's recent songs, searches and pages */
    val music = JsonFile(dir / "music.json", MusicData.serializer(), MusicData(), scope)
    val people = JsonFile(dir / "people.json", People.serializer(), People(), scope)
    private val base = dir
    /** what each person has of their own; the channel pictures stay shared */
    private val own get() = listOf(lib to "library.json", taste to "taste.json", settings to "settings.json", profiles to "profiles.json",
        music to "music.json")
    private fun folder(id: String) = base / "people" / id

    /**
     * Another person's things in place of this one's: whoever uses the app now is put away in
     * people/<id>/, and [id]'s come out (nothing yet: an empty library and the usual settings).
     * The files in the data folder are always the person using it, so nothing else needs to know.
     */
    fun switchPerson(id: String): Boolean {
        val cur = people.value.current
        if (id == cur) return true
        val dark = settings.value.dark
        val to = folder(id.ifEmpty { "_first" })
        val fresh = !FileSystem.SYSTEM.exists(to / "settings.json")
        // M32 F2: all or nothing. Every one of the person's files is read first; one that can't be read stops the switch before
        // anything changed (it used to be skipped, and the person using the app now was then saved as that person)
        val take = own.map { (f, name) -> stage(f, to / name) ?: return false }
        flush()
        try {
            for ((f, name) in own) f.copyTo(folder(cur.ifEmpty { "_first" }) / name)
        } catch (e: Exception) { return false }
        take.forEach { it() }
        // a new person starts in the device's look, not the default
        if (fresh) settings.update { it.copy(dark = dark) }
        people.update { it.copy(current = id) }
        flush(); people.flushNow()
        return true
    }

    private fun <T> stage(f: JsonFile<T>, p: Path): (() -> Unit)? = f.readFrom(p)?.let { v -> { f.put(v) } }

    /** a new person (their library starts empty); returns their id */
    fun addPerson(name: String): String {
        val id = "p" + Sys.nowMs().toString(36)
        people.update { it.copy(names = (if (it.names.isEmpty()) listOf("") else it.names) + "$id:$name") }
        people.flushNow()
        return id
    }

    fun hasPin(id: String) = people.value.pins[id] != null
    fun pinOk(id: String, pin: String) = people.value.pins[id].let { it == null || it == pinHash(id, pin) }
    /** a PIN for [id], or none ([pin] null) */
    fun setPin(id: String, pin: String?) {
        people.update { p -> p.copy(pins = if (pin == null) p.pins - id else p.pins + (id to pinHash(id, pin))) }
        people.flushNow()
    }
    private fun pinHash(id: String, pin: String) = java.security.MessageDigest.getInstance("SHA-256").digest("ytlite-person:$id:$pin".encodeToByteArray()).hex()

    /** someone else on this device leaves: their folder is deleted (never the one using it now). M32 F2: the deleting is done on
     *  [Sys.IO] (a folder of five files, the library up to ~1 MB) and the list is changed after it */
    suspend fun removePerson(id: String) {
        if (id == people.value.current) return
        kotlinx.coroutines.withContext(Sys.IO) { runCatching { FileSystem.SYSTEM.deleteRecursively(folder(id.ifEmpty { "_first" })) } }
        if (id == people.value.current) return
        people.update { p -> p.copy(names = p.names.filter { personId(it) != id }, pins = p.pins - id) }
        people.flushNow()
    }

    fun flush() {
        lib.flushNow(); taste.flushNow(); settings.flushNow(); profiles.flushNow(); avatars.flushNow(); music.flushNow()
    }

    companion object {
        /** names are kept as "id:name" ("" for the first person) */
        fun personId(entry: String) = if (entry.isEmpty()) "" else entry.substringBefore(":")
        fun personName(entry: String) = entry.substringAfter(":", "")
    }

    // ---------------------------------------------------------- music
    fun rememberSong(m: SongMeta) {
        if (noHistory) return
        music.update { it.copy(recent = (listOf(m) + it.recent.filter { r -> r.id != m.id }).take(200)) }
    }

    fun rememberMusicSearch(q: String) {
        val t = q.trim()
        if (t.isEmpty() || noHistory) return
        music.update { it.copy(searches = (listOf(t) + it.searches.filter { s -> !s.equals(t, true) }).take(20)) }
    }

    fun rememberCard(c: CardMeta) {
        if (noHistory) return
        music.update { it.copy(opened = (listOf(c) + it.opened.filter { o -> o.id != c.id }).take(40)) }
    }

    /** a song saved for offline in the music tab (or no more) */
    fun songSaved(m: SongMeta, on: Boolean) {
        music.update { it.copy(saved = (if (on) listOf(m) else emptyList()) + it.saved.filter { l -> l.id != m.id }) }
    }

    fun likeSong(m: SongMeta, on: Boolean) {
        music.update { it.copy(liked = (if (on) listOf(m) else emptyList()) + it.liked.filter { l -> l.id != m.id }) }
    }

    // ---------------------------------------------------------- subscriptions
    fun isSubbed(cid: String) = cid in lib.value.subs

    fun subscribe(cid: String, name: String, thumb: String, on: Boolean) {
        lib.update { l -> l.copy(subs = if (on) l.subs + (cid to Sub(name, thumb, now())) else l.subs - cid) }
    }

    /** fills in a channel's name and picture (imports often come without them); keeps the subscription date */
    fun updateSub(cid: String, name: String, thumb: String) = lib.update { l ->
        val s = l.subs[cid] ?: return@update l
        l.copy(subs = l.subs + (cid to s.copy(name = name.ifEmpty { s.name }, thumb = thumb.ifEmpty { s.thumb })))
    }

    // ---------------------------------------------------------- subscription groups (this device only)
    fun newGroup(name: String) {
        val n = name.trim().take(60)
        if (n.isEmpty()) return
        lib.update { l -> if (l.groups.any { it.name == n }) l else l.copy(groups = l.groups + SubGroup(n)) }
    }

    fun renameGroup(old: String, name: String) {
        val n = name.trim().take(60)
        if (n.isEmpty() || n == old || lib.value.groups.any { it.name == n }) return
        lib.update { l -> if (l.groups.any { it.name == n }) l else l.copy(groups = l.groups.map { if (it.name == old) it.copy(name = n) else it }) }
        if (settings.value.subsGroup == old) settings.update { it.copy(subsGroup = n) }
    }

    fun deleteGroup(name: String) {
        lib.update { l -> l.copy(groups = l.groups.filter { it.name != name }) }
        if (settings.value.subsGroup == name) settings.update { it.copy(subsGroup = "") }
    }

    fun setInGroup(name: String, cid: String, on: Boolean) = lib.update { l ->
        l.copy(groups = l.groups.map { g ->
            if (g.name != name) g else g.copy(channels = if (on) (g.channels - cid) + cid else g.channels - cid)
        })
    }

    fun unsubscribeAll() = lib.update { it.copy(subs = emptyMap()) }

    // ---------------------------------------------------------- history and resume points
    fun savePosition(v: Video, seconds: Long, length: Long) {
        if (noHistory) return
        lib.update { l ->
            val pos = (l.pos + (v.id to listOf(seconds, length, now()))).let { p ->
                // M28: trimmed to 4500 once past 5000, so the sort runs once per 500 new videos, not on every save (each 15 s while playing)
                if (p.size > 5000) p.entries.sortedByDescending { it.value.getOrNull(2) ?: 0 }.take(4500).associate { it.key to it.value } else p
            }
            val old = l.hist.firstOrNull { it.id == v.id }
            // M29: the video playing is already first in the history after its first save: the history is left as it is (the
            // same list), not rebuilt every 30 s; screens that group or filter it (History, Subscriptions) then skip that work. Its time is
            // brought up to date once an hour (so a video resumed the next day, or watched past midnight, is listed under the right day)
            if (old != null && old === l.hist.first() && (old.title.isNotEmpty() || v.title.isEmpty()) && now() - old.at in 0..3599) return@update l.copy(pos = pos)
            val m = v.meta(now()).let { if (old != null && it.title.isEmpty()) old.copy(at = now()) else it }
            l.copy(pos = pos, hist = (listOf(m) + l.hist.filter { it.id != v.id }).take(3000))
        }
    }

    fun position(id: String): Long? = lib.value.pos[id]?.let { p ->
        val t = p.getOrNull(0) ?: 0
        val len = p.getOrNull(1) ?: 0
        // finished (or nearly) means start again from the beginning
        if (t < 10 || (len > 0 && t > len - 15)) null else t
    }

    fun removeFromHistory(id: String) {
        lib.update { it.copy(hist = it.hist.filter { h -> h.id != id }, pos = it.pos - id) }
    }

    fun clearHistory() {
        lib.update { it.copy(hist = emptyList(), pos = emptyMap()) }
        // the music tab's recent songs go too
        music.update { it.copy(recent = emptyList(), searches = emptyList()) }
    }

    // ---------------------------------------------------------- lists
    fun inList(list: String, id: String): Boolean = when (list) {
        "wl" -> lib.value.wl.any { it.id == id }
        "likes" -> lib.value.likes.any { it.id == id }
        "dislikes" -> id in lib.value.dislikes
        else -> lib.value.playlists[list]?.items?.any { it.id == id } == true
    }

    /** M32 F51: many videos added to one of your playlists in ONE update (the import added them one update each: 1000 copies of the library) */
    fun addToPlaylist(list: String, videos: List<Video>) = lib.update { l ->
        val pl = l.playlists[list] ?: return@update l
        val add = videos.distinctBy { it.id }
        val ids = add.mapTo(HashSet()) { it.id }
        l.copy(playlists = l.playlists + (list to pl.copy(items = pl.items.filter { it.id !in ids } + add.map { it.meta() }, updated = now())))
    }

    fun setInList(list: String, v: Video, on: Boolean) {
        setInListHere(list, v, on)
    }

    private fun setInListHere(list: String, v: Video, on: Boolean) = lib.update { l ->
        val m = v.meta()
        when (list) {
            "wl" -> l.copy(wl = (if (on) listOf(m) else emptyList()) + l.wl.filter { it.id != v.id })
            "likes" -> l.copy(
                likes = (if (on) listOf(m) else emptyList()) + l.likes.filter { it.id != v.id },
                dislikes = if (on) l.dislikes - v.id else l.dislikes,
            )
            "dislikes" -> l.copy(
                dislikes = l.dislikes.filter { it != v.id } + (if (on) listOf(v.id) else emptyList()),
                likes = if (on) l.likes.filter { it.id != v.id } else l.likes,
            )
            else -> l.playlists[list]?.let { pl ->
                val items = pl.items.filter { it.id != v.id } + (if (on) listOf(m) else emptyList())
                l.copy(playlists = l.playlists + (list to pl.copy(items = items, updated = now())))
            } ?: l
        }
    }

    fun newPlaylist(title: String, first: Video?): String {
        val id = "HP" + Random.nextBytes(8).hex()
        lib.update { it.copy(playlists = it.playlists + (id to PlaylistData(title.take(150), listOfNotNull(first?.meta()), now()))) }
        return id
    }

    fun renamePlaylist(id: String, title: String) {
        lib.update { l ->
            l.playlists[id]?.let { l.copy(playlists = l.playlists + (id to it.copy(title = title.take(150), updated = now()))) } ?: l
        }
    }

    fun deletePlaylist(id: String) {
        lib.update { it.copy(playlists = it.playlists - id) }
    }

    fun movePlaylistItem(id: String, from: Int, to: Int) {
        val n = lib.value.playlists[id]?.items?.size ?: return
        if (from !in 0 until n || to !in 0 until n) return
        moveHere(id, from, to)
    }

    private fun moveHere(id: String, from: Int, to: Int) = lib.update { l ->
        val pl = l.playlists[id] ?: return@update l
        val items = pl.items.toMutableList()
        if (from !in items.indices || to !in items.indices) return@update l
        items.add(to, items.removeAt(from))
        l.copy(playlists = l.playlists + (id to pl.copy(items = items, updated = now())))
    }
}
