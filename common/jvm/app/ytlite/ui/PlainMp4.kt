package app.ytlite.ui

import app.ytlite.ui.Mux.bytes
import app.ytlite.ui.Mux.put32
import app.ytlite.ui.Mux.u32
import app.ytlite.ui.Mux.u64
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.BitSet

/**
 * M36: a download as the plain MP4 every player reads. YouTube sends the picture and the sound as fragments (5 and 10 seconds long);
 * put one after the other in one file they play in this app, but Android's own reader, which most other players stand on, takes a
 * fragment of the other track for the end of its own: the picture or the sound stops there. So the samples are copied as they are
 * into an ordinary file: the tables that say where each one is (`moov`) first, then picture and sound in turn, half a second each.
 *
 * A very long video ([MAX_SAMPLES]) stays in fragments, so that a player need not hold tables for hours of it, but every fragment
 * then has both the picture and the sound of the same seconds in it, and an index before them.
 */
internal object PlainMp4 {
    /** above this many samples (about an hour and a half of 30 pictures a second) the tables would take the player more than 16 MB */
    const val MAX_SAMPLES = 450_000

    /** the movie's own clock, in ticks a second */
    private const val MOVIE = 1000L

    private class Defaults(val dur: Long, val size: Long, val flags: Long)

    private class Track(val f: RandomAccessFile, val id: Long, val trak: ByteArray, val scale: Long, val movieScale: Long, val video: Boolean,
                        val sound: Boolean, val trex: Defaults, val moofs: List<Mux.Box>)

    /** some samples of one track, in decoding order, and where they lie in the source */
    private class Samples {
        var n = 0
        var size = IntArray(1024)
        var dur = IntArray(1024)
        var shift = IntArray(1024)          // shown this many ticks after it is decoded
        val sync = BitSet()
        var runs = 0
        var runFirst = IntArray(64)
        var runAt = LongArray(64)
        var start = -1L
        var end = 0L
        /** when the last picture has been shown (pictures are not decoded in the order they are shown) */
        var shown = 0L

        fun run(at: Long) {
            if (runs == runFirst.size) { runFirst = runFirst.copyOf(runs * 2); runAt = runAt.copyOf(runs * 2) }
            runFirst[runs] = n; runAt[runs] = at; runs++
        }
        fun add(bytes: Long, ticks: Long, cts: Int, key: Boolean) {
            if (bytes < 0 || bytes > Int.MAX_VALUE || ticks < 0 || ticks > Int.MAX_VALUE) error("odd sample")
            if (n == size.size) { size = size.copyOf(n * 2); dur = dur.copyOf(n * 2); shift = shift.copyOf(n * 2) }
            size[n] = bytes.toInt(); dur[n] = ticks.toInt(); shift[n] = cts; sync.set(n, key)
            shown = maxOf(shown, end + cts + ticks)
            n++; end += ticks
        }
    }

    /**
     * Writes the tracks of [sources] (the picture's file and the sound's; or one file that has them all) to [out], which is made anew.
     * False when there is nothing better to make of it: a file that is plain already, or a sound alone too long for tables. Throws on
     * anything it cannot read for sure; [out] is then no use.
     */
    fun write(sources: List<File>, out: File, maxSamples: Int = MAX_SAMPLES): Boolean {
        val open = ArrayList<RandomAccessFile>()
        try {
            val tracks = ArrayList<Track>()
            for (s in sources) {
                val found = tracksOf(RandomAccessFile(s, "r").also { open += it })
                // of two files each gives the track it is there for; a file that is both gives its two
                if (sources.size == 1) tracks += found else tracks += found.first { t -> if (s === sources[0]) t.video else t.sound }
            }
            tracks.sortBy { if (it.video) 0 else 1 }
            if (tracks.isEmpty() || tracks.all { it.moofs.isEmpty() }) return false
            if (tracks.size > 2 || tracks.count { it.video } > 1 || tracks.any { !it.video && !it.sound || it.moofs.isEmpty() }) error("odd tracks")
            val all = ArrayList<Samples>()
            var left = maxSamples
            for (t in tracks) {
                val s = Samples()
                for (m in t.moofs) { read(t, m, s); if (s.n > left) break }
                if (s.n > left) return tracks[0].video && fragments(tracks, out)
                left -= s.n
                if (s.n == 0) error("empty track")
                all += s
            }
            plain(tracks, all, out)
            return true
        } finally { open.forEach { runCatching { it.close() } } }
    }

    // ------------------------------------------------------------------ reading

    private fun kid(b: ByteArray, from: Int, to: Int, type: String) = Mux.kids(b, from, to).firstOrNull { it.first == type }
    /** the box at the end of the path [types] inside the box at 0 */
    private fun path(b: ByteArray, vararg types: String): Triple<String, Int, Int>? {
        var at = Triple("", 0, b.size)
        for (t in types) at = kid(b, at.second + 8, at.third, t) ?: return null
        return at
    }

    private fun tracksOf(f: RandomAccessFile): List<Track> {
        val top = Mux.boxes(f, 0, f.length())
        val moovBox = top.firstOrNull { it.type == "moov" } ?: error("no moov")
        if (moovBox.size > (64 shl 20)) error("moov too big")
        val moov = f.bytes(moovBox.at, moovBox.size.toInt())
        val moofs = top.filter { it.type == "moof" }
        val movieScale = kid(moov, 8, moov.size, "mvhd")?.let { (_, s, _) -> u32(moov, s + if (moov[s + 8].toInt() == 1) 28 else 20) } ?: MOVIE
        val trex = HashMap<Long, Defaults>()
        kid(moov, 8, moov.size, "mvex")?.let { (_, s, e) ->
            for ((t, p, _) in Mux.kids(moov, s + 8, e)) if (t == "trex") trex[u32(moov, p + 12)] = Defaults(u32(moov, p + 20), u32(moov, p + 24), u32(moov, p + 28))
        }
        return Mux.kids(moov, 8, moov.size).filter { it.first == "trak" }.map { (_, s, e) ->
            val trak = moov.copyOfRange(s, e)
            val tkhd = path(trak, "tkhd") ?: error("no tkhd")
            val id = u32(trak, tkhd.second + if (trak[tkhd.second + 8].toInt() == 1) 28 else 20)
            val mdhd = path(trak, "mdia", "mdhd") ?: error("no mdhd")
            val scale = u32(trak, mdhd.second + if (trak[mdhd.second + 8].toInt() == 1) 28 else 20)
            val hdlr = path(trak, "mdia", "hdlr") ?: error("no hdlr")
            val kind = String(trak, hdlr.second + 16, 4, Charsets.ISO_8859_1)
            if (scale <= 0) error("no clock")
            Track(f, id, trak, scale, movieScale.coerceAtLeast(1), kind == "vide", kind == "soun", trex[id] ?: Defaults(0, 0, 0), moofs)
        }
    }

    /** adds the samples of [t] in the fragment [box] to [to]: none when the fragment is another track's */
    private fun read(t: Track, box: Mux.Box, to: Samples) {
        val m = t.f.bytes(box.at, box.size.toInt())
        var after = -1L                      // where the data of a run ends that the next one, if it says nothing, begins at
        for ((k, s, e) in Mux.kids(m, 8, m.size)) if (k == "traf") {
            var base = box.at
            var dur = t.trex.dur; var size = t.trex.size; var flags = t.trex.flags
            var mine = false
            val before = to.n
            for ((k2, s2, _) in Mux.kids(m, s + 8, e)) when (k2) {
                "tfhd" -> {
                    val fl = u32(m, s2 + 8) and 0xffffff
                    mine = u32(m, s2 + 12) == t.id
                    var p = s2 + 16
                    if (fl and 0x1 != 0L) { base = u64(m, p); p += 8 }
                    else if (fl and 0x20000 == 0L && after >= 0) base = after
                    if (fl and 0x2 != 0L) p += 4
                    if (fl and 0x8 != 0L) { dur = u32(m, p); p += 4 }
                    if (fl and 0x10 != 0L) { size = u32(m, p); p += 4 }
                    if (fl and 0x20 != 0L) flags = u32(m, p)
                }
                "tfdt" -> if (mine) {
                    val at = if (m[s2 + 8].toInt() == 1) u64(m, s2 + 12) else u32(m, s2 + 12)
                    if (to.start < 0) { to.start = at; to.end = at }
                    else if (at != to.end) {
                        // a hole (or a hair of overlap): the sample before it lasts until here
                        val last = if (to.n > 0) to.dur[to.n - 1] + (at - to.end) else -1
                        if (last < 1 || last > Int.MAX_VALUE) error("times go back")
                        to.dur[to.n - 1] = last.toInt(); to.end = at
                    }
                }
                "trun" -> {
                    val fl = u32(m, s2 + 8) and 0xffffff
                    val count = u32(m, s2 + 12).toInt()
                    var p = s2 + 16
                    var at = base
                    if (fl and 0x1 != 0L) { at = base + u32(m, p).toInt(); p += 4 } else if (after >= 0) at = after else error("no data offset")
                    var first = -1L
                    if (fl and 0x4 != 0L) { first = u32(m, p); p += 4 }
                    if (mine && to.start < 0) { to.start = 0; to.end = 0 }
                    if (mine) to.run(at)
                    for (i in 0 until count) {
                        var d = dur; var z = size; var g = if (i == 0 && first >= 0) first else flags; var c = 0
                        if (fl and 0x100 != 0L) { d = u32(m, p); p += 4 }
                        if (fl and 0x200 != 0L) { z = u32(m, p); p += 4 }
                        if (fl and 0x400 != 0L) { g = u32(m, p); p += 4 }
                        if (fl and 0x800 != 0L) { c = u32(m, p).toInt(); p += 4 }
                        if (mine) to.add(z, d, c, g and 0x10000 == 0L)
                        at += z
                    }
                    after = at
                }
            }
            // a picture track that calls every sample a key frame names none: a fragment of YouTube's begins with one, the rest are not
            if (mine && t.video && to.n - before > 1 && to.sync.nextClearBit(before) >= to.n) to.sync.clear(before + 1, to.n)
        }
    }

    // ------------------------------------------------------------------ writing

    private class Buf(n: Int) {
        var b = ByteArray(n); var p = 0
        fun room(n: Int) { if (p + n > b.size) b = b.copyOf(maxOf(b.size * 2, p + n)) }
        fun u16(v: Int) { room(2); b[p] = (v shr 8).toByte(); b[p + 1] = v.toByte(); p += 2 }
        fun u32(v: Long) { room(4); put32(b, p, v and 0xffffffffL); p += 4 }
        fun u32(v: Int) = u32(v.toLong())
        fun u64(v: Long) { u32(v ushr 32); u32(v) }
        fun put(src: ByteArray, from: Int = 0, to: Int = src.size) { room(to - from); src.copyInto(b, p, from, to); p += to - from }
        fun name(s: String) = put(s.toByteArray(Charsets.ISO_8859_1))
        fun zeros(n: Int) { room(n); java.util.Arrays.fill(b, p, p + n, 0); p += n }
        inline fun box(type: String, inside: () -> Unit) { val at = p; u32(0); name(type); inside(); put32(b, at, (p - at).toLong()) }
    }

    /** the samples [first] until [first] + [n] of track [t], one after the other in the file */
    private class Chunk(val t: Int, val first: Int, val n: Int, val bytes: Long, val time: Double)

    private fun plain(tracks: List<Track>, all: List<Samples>, out: File) {
        val chunks = ArrayList<Chunk>()
        for ((i, t) in tracks.withIndex()) {
            val s = all[i]
            if (s.start != 0L) error("starts late")
            var time = 0L; var from = 0; var fromTime = 0L; var bytes = 0L
            for (k in 0 until s.n) {
                if (k > from && time - fromTime >= t.scale / 2) {
                    chunks += Chunk(i, from, k - from, bytes, fromTime.toDouble() / t.scale)
                    from = k; fromTime = time; bytes = 0
                }
                bytes += s.size[k]; time += s.dur[k]
            }
            chunks += Chunk(i, from, s.n - from, bytes, fromTime.toDouble() / t.scale)
        }
        chunks.sortBy { it.time }            // (stable: at the same moment the picture goes first)
        val data = chunks.sumOf { it.bytes }
        val wide = data > 0xf0000000L
        val at = LongArray(chunks.size)      // each chunk's place, counted from the first byte of the data
        for (i in 1 until chunks.size) at[i] = at[i - 1] + chunks[i - 1].bytes

        val o = Buf(4096 + all.sumOf { it.n } * 8)
        ftyp(o, tracks, "isom")
        val offsets = ArrayList<Pair<Int, Int>>()          // where the tables of places are, and how many there are in each
        o.box("moov") {
            mvhd(o, tracks.indices.maxOf { movieLength(tracks[it], all[it].shown) }, tracks.size + 1)
            for ((i, t) in tracks.withIndex()) {
                val s = all[i]
                trak(o, t, i + 1, s) { tables(o, t, s, i, chunks, at, wide, offsets) }
            }
        }
        val head = o.p + if (wide) 16 else 8
        for ((p, n) in offsets) for (k in 0 until n) {
            if (wide) { val v = u64(o.b, p + 8 * k) + head; put32(o.b, p + 8 * k, v ushr 32); put32(o.b, p + 8 * k + 4, v and 0xffffffffL) }
            else put32(o.b, p + 4 * k, u32(o.b, p + 4 * k) + head)
        }
        if (wide) { o.u32(1); o.name("mdat"); o.u64(data + 16) } else { o.u32(data + 8); o.name("mdat") }
        out.outputStream().buffered(1 shl 20).use { w ->
            w.write(o.b, 0, o.p)
            val readers = tracks.indices.map { Reader(tracks[it].f, all[it]) }
            for (c in chunks) readers[c.t].copy(c.n, w)
        }
        if (out.length() != head + data) error("short file")
    }

    /** hands the samples of a track out in order */
    private class Reader(val f: RandomAccessFile, val s: Samples) {
        private var i = 0; private var run = -1; private var at = 0L
        fun copy(n: Int, w: OutputStream) {
            var left = n
            while (left > 0) {
                while (run + 1 < s.runs && s.runFirst[run + 1] <= i) { run++; at = s.runAt[run] }
                val stop = minOf(i + left, if (run + 1 < s.runs) s.runFirst[run + 1] else s.n)
                var len = 0L
                for (k in i until stop) len += s.size[k]
                Mux.copy(f, at, len, w)
                at += len; left -= stop - i; i = stop
            }
        }
    }

    private fun ftyp(o: Buf, tracks: List<Track>, major: String) = o.box("ftyp") {
        val sound = tracks.none { it.video }
        o.name(if (sound) "M4A " else major); o.u32(512)
        if (sound) o.name("M4A ")
        o.name("isom"); o.name("iso2")
        // (the first four letters of the picture's sample entry are its codec: avc1, av01...)
        tracks.firstOrNull { it.video }?.let { t -> path(t.trak, "mdia", "minf", "stbl", "stsd")?.let { (_, s, _) -> o.put(t.trak, s + 20, s + 24) } }
        o.name("mp41")
    }

    /** (start in the track's clock or -1 for a pause, length in the movie's clock); [end]: when the track has been shown to its end */
    private fun edits(t: Track, end: Long): List<Pair<Long, Long>> {
        val (_, s, _) = path(t.trak, "edts", "elst") ?: return emptyList()
        val b = t.trak
        val v1 = b[s + 8].toInt() == 1
        val l = (0 until u32(b, s + 12).toInt()).map { k ->
            val p = s + 16 + k * if (v1) 20 else 12
            val len = if (v1) u64(b, p) else u32(b, p)
            val from = if (v1) u64(b, p + 8) else u32(b, p + 4).toInt().toLong()
            // YouTube's say 0 = all of it, which only a file in fragments may
            from to if (from >= 0 && (len == 0L || from + len * t.scale / t.movieScale > end)) ((end - from).coerceAtLeast(0) * MOVIE / t.scale) else len * MOVIE / t.movieScale
        }
        return if (l.size == 1 && l[0].first == 0L) emptyList() else l
    }

    private fun movieLength(t: Track, end: Long): Long = edits(t, end).ifEmpty { null }?.sumOf { it.second } ?: (end * MOVIE / t.scale)

    private fun mvhd(o: Buf, length: Long, nextId: Int) = o.box("mvhd") {
        o.u32(0); o.u32(0); o.u32(0); o.u32(MOVIE); o.u32(length)
        o.u32(0x10000); o.u16(0x100); o.zeros(10)
        for (v in longArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)) o.u32(v)
        o.zeros(24); o.u32(nextId)
    }

    /** the source's track box under the number [id] and as long as [all] (its samples, or the last of them), with [tables] in the place of its (empty) ones */
    private fun trak(o: Buf, t: Track, id: Int, all: Samples, open: Boolean = false, tables: () -> Unit) = o.box("trak") {
        val b = t.trak
        val end = all.end
        for ((k, s, e) in Mux.kids(b, 8, b.size)) when (k) {
            "tkhd" -> {
                val p = o.p
                o.put(b, s, e)
                o.b[p + 11] = (o.b[p + 11].toInt() or 3).toByte()       // switched on, part of the movie
                val v1 = b[s + 8].toInt() == 1
                put32(o.b, p + if (v1) 28 else 20, id.toLong())
                if (v1) put32(o.b, p + 36, 0)
                put32(o.b, p + if (v1) 40 else 28, movieLength(t, all.shown))
            }
            "mdia" -> {
                edits(t, all.shown).let { l -> if (l.isNotEmpty()) o.box("edts") { o.box("elst") {
                    o.u32(0); o.u32(l.size)
                    for ((from, len) in l) { o.u32(if (open && from >= 0) 0 else len); o.u32(from); o.u32(0x10000) }
                } } }
                o.box("mdia") { for ((k2, s2, e2) in Mux.kids(b, s + 8, e)) when (k2) {
                    "mdhd" -> o.box("mdhd") {
                        val v1 = end > 0xffffffffL
                        o.u32(if (v1) 0x1000000 else 0); o.zeros(if (v1) 16 else 8); o.u32(t.scale); if (v1) o.u64(end) else o.u32(end)
                        val lang = s2 + if (b[s2 + 8].toInt() == 1) 40 else 28
                        o.put(b, lang, lang + 2); o.u16(0)
                    }
                    "minf" -> o.box("minf") { for ((k3, s3, e3) in Mux.kids(b, s2 + 8, e2)) if (k3 == "stbl") o.box("stbl") {
                        val (_, s4, e4) = kid(b, s3 + 8, e3, "stsd") ?: error("no stsd")
                        o.put(b, s4, e4)
                        tables()
                    } else o.put(b, s3, e3) }
                    else -> o.put(b, s2, e2)
                } }
            }
            "edts" -> {}                     // (written before mdia, with real lengths)
            else -> o.put(b, s, e)
        }
    }

    /** a table of (how many in a row, the value) */
    private inline fun runs(o: Buf, n: Int, value: (Int) -> Int) {
        val at = o.p
        o.u32(0)
        var rows = 0; var k = 0
        while (k < n) {
            val v = value(k); var e = k + 1
            while (e < n && value(e) == v) e++
            o.u32(e - k); o.u32(v); rows++; k = e
        }
        put32(o.b, at, rows.toLong())
    }

    private fun tables(o: Buf, t: Track, s: Samples, i: Int, chunks: List<Chunk>, at: LongArray, wide: Boolean, offsets: MutableList<Pair<Int, Int>>) {
        o.box("stts") { o.u32(0); runs(o, s.n) { s.dur[it] } }
        if ((0 until s.n).any { s.shift[it] != 0 }) o.box("ctts") {
            o.u32(if ((0 until s.n).any { s.shift[it] < 0 }) 0x1000000 else 0)
            runs(o, s.n) { s.shift[it] }
        }
        if (t.video && s.sync.cardinality() < s.n) o.box("stss") {
            o.u32(0); o.u32(s.sync.cardinality())
            var k = s.sync.nextSetBit(0)
            while (k >= 0) { o.u32(k + 1); k = s.sync.nextSetBit(k + 1) }
        }
        o.box("stsc") {
            o.u32(0)
            val rows = o.p; o.u32(0)
            var n = 0; var no = 0; var last = -1
            for (c in chunks) if (c.t == i) { no++; if (c.n != last) { o.u32(no); o.u32(c.n); o.u32(1); last = c.n; n++ } }
            put32(o.b, rows, n.toLong())
        }
        o.box("stsz") { o.u32(0); o.u32(0); o.u32(s.n); o.room(4 * s.n); for (k in 0 until s.n) o.u32(s.size[k]) }
        o.box(if (wide) "co64" else "stco") {
            val n = chunks.count { it.t == i }
            o.u32(0); o.u32(n)
            offsets += o.p to n
            for ((k, c) in chunks.withIndex()) if (c.t == i) if (wide) o.u64(at[k]) else o.u32(at[k])
        }
    }

    // ------------------------------------------------------------------ a very long video

    /** fragments that each hold the picture and the sound of the same seconds, with an index (`sidx`) before them; read and written one at a time */
    private fun fragments(tracks: List<Track>, out: File): Boolean {
        val v = tracks[0]; val a = tracks.getOrNull(1)
        val mine = v.moofs.filter { m -> starts(v, m) != null }
        val times = mine.map { starts(v, it)!! }
        if (mine.isEmpty() || mine.size > 0xffff || times[0] != 0L) error("odd fragments")
        // how long it all is: the last fragment of each track
        val last = Samples().also { read(v, mine.last(), it) }
        val end = last.end
        val lastSound = a?.let { t -> t.moofs.lastOrNull { starts(t, it) != null }?.let { m -> Samples().also { read(t, m, it) } } ?: error("no sound") }
        val o = Buf(1 shl 16)
        ftyp(o, tracks, "iso5")
        val length = maxOf(movieLength(v, last.shown), a?.let { movieLength(it, lastSound!!.shown) } ?: 0L)
        o.box("moov") {
            mvhd(o, length, tracks.size + 1)
            for ((i, t) in tracks.withIndex()) trak(o, t, i + 1, if (i == 0) last else lastSound!!, open = true) {
                for (k in listOf("stts", "stsc")) o.box(k) { o.zeros(8) }
                o.box("stsz") { o.zeros(12) }
                o.box("stco") { o.zeros(8) }
            }
            o.box("mvex") {
                o.box("mehd") { o.u32(0); o.u32(length) }
                for (i in tracks.indices) o.box("trex") { o.u32(0); o.u32(i + 1); o.u32(1); o.zeros(12) }
            }
        }
        val index = o.p
        o.box("sidx") {
            o.u32(0x1000000); o.u32(1); o.u32(v.scale); o.u64(0); o.u64(0); o.u16(0); o.u16(mine.size)
            for (k in mine.indices) { o.u32(0); o.u32(((times.getOrNull(k + 1) ?: end) - times[k]).coerceAtLeast(1)); o.u32(0x90000000L) }
        }
        val sizes = LongArray(mine.size)
        out.outputStream().buffered(1 shl 20).use { w ->
            w.write(o.b, 0, o.p)
            val sound = a?.let(::Sound)
            for (k in mine.indices) {
                val p = Samples().also { read(v, mine[k], it) }
                // (the last picture lasts until the next fragment's first, as in [read] and [Sound.take]: a reader that adds the lengths up stays in time)
                times.getOrNull(k + 1)?.let { t -> if (p.n > 0 && t != p.end) { val d = p.dur[p.n - 1] + (t - p.end); if (d < 1 || d > Int.MAX_VALUE) error("times go back"); p.dur[p.n - 1] = d.toInt() } }
                val until = times.getOrNull(k + 1)?.let { it.toDouble() / v.scale } ?: Double.MAX_VALUE
                val s = sound?.take(until)
                o.p = 0
                val places = IntArray(2)
                o.box("moof") {
                    o.box("mfhd") { o.u32(0); o.u32(k + 1) }
                    traf(o, 1, p, 0, p.n, times[k]) { places[0] = it }
                    if (s != null && s.n > 0) traf(o, 2, s, 0, s.n, s.start) { places[1] = it }
                }
                val picture = (0 until p.n).sumOf { p.size[it].toLong() }
                val noise = if (s == null) 0L else (0 until s.n).sumOf { s.size[it].toLong() }
                if (picture + noise > 0x7fffff00L) error("piece too big")
                put32(o.b, places[0], o.p + 8L)
                if (places[1] > 0) put32(o.b, places[1], o.p + 8L + picture)
                sizes[k] = o.p + 8 + picture + noise
                o.u32(8 + picture + noise); o.name("mdat")
                w.write(o.b, 0, o.p)
                Reader(v.f, p).copy(p.n, w)
                if (s != null && s.n > 0) Reader(a.f, s).copy(s.n, w)
            }
        }
        // the sizes are known now: into the index
        RandomAccessFile(out, "rw").use { f ->
            if (f.length() != index + 40L + 12L * sizes.size + sizes.sum()) error("short file")
            val n = ByteArray(4)
            for (k in sizes.indices) { put32(n, 0, sizes[k]); f.seek(index + 40L + 12L * k); f.write(n) }
        }
        return true
    }

    /** when the samples of [t] in fragment [m] start; null when it has none of them */
    private fun starts(t: Track, m: Mux.Box): Long? {
        val b = t.f.bytes(m.at, m.size.toInt())
        for ((k, s, e) in Mux.kids(b, 8, b.size)) if (k == "traf") {
            val head = kid(b, s + 8, e, "tfhd") ?: continue
            if (u32(b, head.second + 12) != t.id) continue
            val at = kid(b, s + 8, e, "tfdt") ?: error("no time")
            return if (b[at.second + 8].toInt() == 1) u64(b, at.second + 12) else u32(b, at.second + 12)
        }
        return null
    }

    /** the sound of a long video, a stretch at a time */
    private class Sound(val t: Track) {
        private var next = 0
        private var held = Samples()
        private var from = 0
        private var time = 0L

        /** the samples that start before [until] (seconds) and were not handed out yet */
        fun take(until: Double): Samples {
            val r = Samples()
            while (true) {
                if (from >= held.n) {
                    held = Samples(); from = 0
                    while (held.n == 0) { if (next >= t.moofs.size) return r; read(t, t.moofs[next++], held) }
                    time = held.start
                    // (a hole between two fragments: the sample before it lasts until here, as in [read])
                    if (r.n > 0 && time != r.end) { val d = r.dur[r.n - 1] + (time - r.end); if (d < 1 || d > Int.MAX_VALUE) error("times go back"); r.dur[r.n - 1] = d.toInt(); r.end = time }
                }
                if (r.n == 0) { r.start = time; r.end = time }
                var run = 0; var at = held.runAt[0]
                // (the place of the first one left)
                var i = 0
                while (i < from) { while (run + 1 < held.runs && held.runFirst[run + 1] <= i) { run++; at = held.runAt[run] }; at += held.size[i]; i++ }
                var fresh = true
                while (from < held.n) {
                    if (time.toDouble() / t.scale >= until) return r
                    while (run + 1 < held.runs && held.runFirst[run + 1] <= from) { run++; at = held.runAt[run]; fresh = true }
                    if (fresh) { r.run(at); fresh = false }
                    r.add(held.size[from].toLong(), held.dur[from].toLong(), held.shift[from], true)
                    at += held.size[from]; time += held.dur[from]; from++
                }
            }
        }
    }

    private inline fun traf(o: Buf, id: Int, s: Samples, from: Int, to: Int, start: Long, place: (Int) -> Unit) {
        val video = id == 1
        val shifted = (from until to).any { s.shift[it] != 0 }
        o.box("traf") {
            o.box("tfhd") { o.u32(if (video) 0x20000 else 0x20020); o.u32(id); if (!video) o.u32(0x2000000) }
            o.box("tfdt") { o.u32(0x1000000); o.u64(start) }
            o.box("trun") {
                o.u32((if ((from until to).any { s.shift[it] < 0 }) 0x1000000 else 0) or 0x301 or (if (video) 0x400 else 0) or (if (shifted) 0x800 else 0))
                o.u32(to - from)
                place(o.p); o.u32(0)
                for (k in from until to) {
                    o.u32(s.dur[k]); o.u32(s.size[k])
                    if (video) o.u32(if (s.sync[k]) 0x2000000 else 0x1010000)
                    if (shifted) o.u32(s.shift[k])
                }
            }
        }
    }
}
