package app.ytlite.ui

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Small files as YouTube sends them (one track, in fragments), made here for the tests, and readers of MP4 and WebM of their own (not the
 * app's), so that a mistake in the app's writer is not read back by the same mistake.
 */
object MadeFiles {
    class Sample(val dur: Int, val shift: Int, val key: Boolean, val data: ByteArray) {
        override fun equals(other: Any?) = other is Sample && dur == other.dur && shift == other.shift && key == other.key && data.contentEquals(other.data)
        override fun hashCode() = data.contentHashCode()
        override fun toString() = "($dur ${if (shift != 0) "+$shift " else ""}${if (key) "key " else ""}${data.size}B#${data.contentHashCode()})"
    }

    // ------------------------------------------------------------------ MP4
    fun box(type: String, vararg parts: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(i32(8 + parts.sumOf { it.size })); o.write(type.toByteArray(Charsets.ISO_8859_1)); parts.forEach(o::write)
        return o.toByteArray()
    }
    fun i32(vararg v: Int) = ByteArray(v.size * 4) { (v[it / 4] shr (24 - 8 * (it % 4))).toByte() }

    /** pictures: [seconds] of them at 30 a second, a key frame and [every] seconds a fragment, shown out of order as H.264 does */
    fun pictures(seconds: Int, every: Int = 5, seed: Int = 1, size: Int = 40): List<List<Sample>> = (0 until seconds * 30).map { i ->
        Sample(512, if (i % 3 == 1) 1536 else if (i % 3 == 2) 0 else 512, i % (every * 30) == 0, bytes(seed * 100_000 + i, size + i % 7))
    }.chunked(every * 30)

    /** sound: AAC, 1024 ticks of 44100 each, about [every] seconds a fragment */
    fun sound(seconds: Int, every: Int = 10, seed: Int = 2): List<List<Sample>> = (0 until seconds * 44100 / 1024).map { i ->
        Sample(1024, 0, true, bytes(seed * 100_000 + i, 11 + i % 5))
    }.chunked(every * 44100 / 1024)

    private fun bytes(seed: Int, n: Int) = ByteArray(n) { (seed * 31 + it * 7 + (seed shr 8)).toByte() }

    private fun trak(id: Int, video: Boolean, edit: Boolean): ByteArray = box("trak",
        box("tkhd", i32(7, 0, 0, id, 0, 0, 0, 0, 0, 0, 0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000, if (video) 640 shl 16 else 0, if (video) 360 shl 16 else 0)),
        if (edit) box("edts", box("elst", i32(0, 1, 0, 512, 0x10000))) else ByteArray(0),
        box("mdia",
            box("mdhd", i32(0, 0, 0, if (video) 15360 else 44100, 0, 0x55c40000)),
            box("hdlr", i32(0, 0), (if (video) "vide" else "soun").toByteArray(), i32(0, 0, 0), byteArrayOf(0)),
            box("minf",
                if (video) box("vmhd", i32(1, 0, 0)) else box("smhd", i32(0, 0)),
                box("dinf", box("dref", i32(0, 1), box("url ", i32(1)))),
                box("stbl", box("stsd", i32(0, 1), box(if (video) "avc1" else "mp4a", ByteArray(28) { it.toByte() })),
                    box("stts", i32(0, 0)), box("stsc", i32(0, 0)), box("stsz", i32(0, 0, 0)), box("stco", i32(0, 0))))))

    private fun moov(vararg traks: ByteArray, ids: List<Int>) = box("moov",
        box("mvhd", i32(0, 0, 0, 1000, 0, 0x10000, 0x1000000, 0, 0, 0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000, 0, 0, 0, 0, 0, 0, 9)), *traks,
        box("mvex", *ids.map { box("trex", i32(0, it, 1, 0, 0, 0)) }.toTypedArray()))

    /** one fragment: the way YouTube writes them, the first sample's flags apart from the others' default */
    private fun fragment(id: Int, video: Boolean, time: Long, l: List<Sample>, no: Int): ByteArray {
        fun moof(offset: Int): ByteArray = box("moof", box("mfhd", i32(0, no)), box("traf",
            box("tfhd", i32(if (video) 0x20020 else 0x20028, id), if (video) i32(0x1010000) else i32(1024, 0x2000000)),
            box("tfdt", i32(0x1000000, (time shr 32).toInt(), time.toInt())),
            box("trun", i32(if (video) 0xb05 else 0x201, l.size, offset), if (video) i32(0x2000000) else ByteArray(0),
                *l.map { if (video) i32(it.dur, it.data.size, it.shift) else i32(it.data.size) }.toTypedArray())))
        val head = moof(0).size
        return moof(head + 8) + box("mdat", *l.map { it.data }.toTypedArray())
    }

    /** one track as YouTube sends it */
    fun fragments(f: File, l: List<List<Sample>>, video: Boolean, edit: Boolean = false, start: Long = 0, /** ticks missing after the first fragment */ hole: Long = 0): File = f.apply { outputStream().use { o ->
        o.write(box("ftyp", "dash".toByteArray(), i32(0), "iso6avc1mp41".toByteArray()))
        o.write(moov(trak(1, video, edit), ids = listOf(1)))
        var t = start
        for ((i, x) in l.withIndex()) { o.write(fragment(1, video, t, x, i + 1)); t += x.sumOf { it.dur }; if (i == 0) t += hole }
    } }

    /** a video as the app joined it before M36: the two tracks' fragments one after the other in the order of time */
    fun joinedBefore(f: File, v: List<List<Sample>>, a: List<List<Sample>>): File = f.apply { outputStream().use { o ->
        o.write(box("ftyp", "dash".toByteArray(), i32(0), "iso6avc1mp41".toByteArray()))
        o.write(moov(trak(1, true, false), trak(2, false, false), ids = listOf(1, 2)))
        val all = ArrayList<Triple<Double, Boolean, Int>>()
        for ((video, l) in listOf(true to v, false to a)) { var t = 0L; for ((i, x) in l.withIndex()) { all += Triple(t.toDouble() / if (video) 15360 else 44100, video, i); t += x.sumOf { it.dur } } }
        val at = longArrayOf(0, 0)
        for ((no, x) in all.sortedBy { it.first }.withIndex()) {
            val l = (if (x.second) v else a)[x.third]; val k = if (x.second) 0 else 1
            o.write(fragment(k + 1, x.second, at[k], l, no + 1)); at[k] += l.sumOf { it.dur }.toLong()
        }
    } }

    class Box(val b: ByteArray, val type: String, val from: Int, val to: Int) {
        fun kids(skip: Int = 0): List<Box> = boxes(b, from + skip, to)
        operator fun get(t: String) = kids().first { it.type == t }
        fun u(i: Int) = ((b[from + i].toInt() and 255) shl 24) or ((b[from + i + 1].toInt() and 255) shl 16) or ((b[from + i + 2].toInt() and 255) shl 8) or (b[from + i + 3].toInt() and 255)
    }
    fun boxes(b: ByteArray, from: Int = 0, to: Int = b.size): List<Box> {
        val l = ArrayList<Box>(); var p = from
        while (p + 8 <= to) { val s = Box(b, "", p, to).u(0); check(s in 8..to - p) { "box of $s at $p" }; l += Box(b, String(b, p + 4, 4, Charsets.ISO_8859_1), p + 8, p + s); p += s }
        check(p == to) { "$p of $to" }
        return l
    }

    /** a track read from a file's tables: its samples, and where each one lies */
    class Read(val video: Boolean, val samples: List<Sample>, val at: List<Int>, val length: Int, val edits: List<Int>)
    /** the tracks of an ordinary MP4 */
    fun plain(f: File): List<Read> {
        val b = f.readBytes()
        val top = boxes(b)
        check(top.map { it.type } == listOf("ftyp", "moov", "mdat")) { top.map { it.type }.toString() }
        return top[1].kids().filter { it.type == "trak" }.map { t ->
            val m = t["mdia"]; val s = m["minf"]["stbl"]
            fun table(name: String, width: Int): List<IntArray> { val x = s.kids().firstOrNull { it.type == name } ?: return emptyList(); return List(x.u(4)) { r -> IntArray(width) { x.u(8 + 4 * (r * width + it)) } } }
            fun runs(name: String) = table(name, 2).flatMap { r -> List(r[0]) { r[1] } }
            val z = s["stsz"]; val sizes = List(z.u(8)) { z.u(12 + 4 * it) }
            val dur = runs("stts"); val shift = runs("ctts").ifEmpty { sizes.map { 0 } }
            val keys = s.kids().firstOrNull { it.type == "stss" }?.let { table("stss", 1).map { it[0] - 1 }.toSet() }
            val chunks = table("stco", 1).map { it[0] }; val per = table("stsc", 3)
            check(dur.size == sizes.size && shift.size == sizes.size) { "tables of ${sizes.size}, ${dur.size}, ${shift.size}" }
            val out = ArrayList<Sample>(); val at = ArrayList<Int>()
            for ((c, place) in chunks.withIndex()) {
                var p = place
                repeat(per.last { it[0] <= c + 1 }[1]) { val i = out.size; at += p; out += Sample(dur[i], shift[i], keys?.contains(i) ?: true, b.copyOfRange(p, p + sizes[i])); p += sizes[i] }
            }
            check(out.size == sizes.size) { "${out.size} of ${sizes.size} samples are in chunks" }
            Read(String(b, m["hdlr"].from + 8, 4) == "vide", out, at, m["mdhd"].u(16), t.kids().firstOrNull { it.type == "edts" }?.get("elst")?.let { e -> listOf(e.u(8), e.u(12)) } ?: emptyList())
        }
    }

    /**
     * What Android's own reader hands a player of the track [id] of a file in fragments: it begins at the first one that has some of the track and goes
     * from fragment to fragment; one with nothing of the track in it is the end (MPEG4Source::fragmentedRead)
     */
    fun androidReads(f: File, id: Int): List<Sample> {
        val b = f.readBytes(); val out = ArrayList<Sample>()
        for (x in boxes(b)) if (x.type == "moof") {
            val t = x.kids().filter { it.type == "traf" }.firstOrNull { it["tfhd"].u(4) == id } ?: if (out.isEmpty()) continue else return out
            val h = t["tfhd"]; val hf = h.u(0) and 0xffffff; var p = 8
            check(hf and 0x20000 != 0)
            var dur = 0; var flags = 0
            if (hf and 8 != 0) { dur = h.u(p); p += 4 }
            if (hf and 0x10 != 0) error("size")
            if (hf and 0x20 != 0) flags = h.u(p)
            val r = t["trun"]; val rf = r.u(0) and 0xffffff; p = 12
            var at = x.from - 8 + r.u(8)
            var first: Int? = null
            if (rf and 4 != 0) { first = r.u(p); p += 4 }
            for (i in 0 until r.u(4)) {
                var d = dur; var g = if (i == 0 && first != null) first else flags; var c = 0
                if (rf and 0x100 != 0) { d = r.u(p); p += 4 }
                val z = r.u(p); p += 4
                if (rf and 0x400 != 0) { g = r.u(p); p += 4 }
                if (rf and 0x800 != 0) { c = r.u(p); p += 4 }
                out += Sample(d, c, g and 0x10000 == 0, b.copyOfRange(at, at + z)); at += z
            }
        }
        return out
    }

    // ------------------------------------------------------------------ WebM
    /** (time in ms, key frame, the bytes) */
    data class Block(val time: Int, val key: Boolean, val data: String)
    fun el(id: Long, vararg parts: ByteArray) = Mux.ebml(id, parts.fold(ByteArray(0)) { a, b -> a + b })
    fun webm(f: File, video: Boolean, seconds: Int, every: Int): File {
        val step = if (video) 40 else 20
        val clusters = (0 until seconds * 1000 / step).map { it * step }.chunked(every * 1000 / step).map { l ->
            el(0x1F43B675, el(0xE7, i32(l[0])), *l.map { t -> el(0xA3, byteArrayOf(0x81.toByte(), ((t - l[0]) shr 8).toByte(), (t - l[0]).toByte(), if (t == l[0] || !video) 0x80.toByte() else 0), "$video$t".toByteArray()) }.toTypedArray())
        }
        f.writeBytes(el(0x1A45DFA3, el(0x4282, "webm".toByteArray())) + el(0x18538067,
            el(0x1549A966, el(0x2AD7B1, i32(1_000_000)), el(0x4489, ByteArray(8))),
            el(0x1654AE6B, el(0xAE, el(0xD7, byteArrayOf(1)), el(0x73C5, byteArrayOf(1)), el(0x83, byteArrayOf(if (video) 1 else 2)), el(0x86, (if (video) "V_VP9" else "A_OPUS").toByteArray()))),
            *clusters.toTypedArray()))
        return f
    }

    /** the two as the app joined them before M36: each track in clusters of its own, in the order of time */
    fun joinedBefore(f: File, webms: List<File>): File {
        val entries = ArrayList<ByteArray>(); val clusters = ArrayList<Pair<Int, ByteArray>>()
        for ((k, x) in webms.withIndex()) {
            val b = x.readBytes(); val seg = els(b)[1]
            for ((id, s, e) in els(b, seg.second, seg.third)) when (id) {
                0x1654AE6BL -> { val t = els(b, s, e)[0]; entries += b.copyOfRange(t.second, t.third).also { it[9] = (k + 1).toByte(); it[20] = (k + 1).toByte() } }
                0x1F43B675L -> {
                    val c = b.copyOfRange(s, e); val inside = els(c)
                    for ((id2, s2, _) in inside) if (id2 == 0xA3L) c[s2] = (0x81 + k).toByte()
                    clusters += inside[0].let { (_, s2, e2) -> (s2 until e2).fold(0) { v, i -> (v shl 8) or (c[i].toInt() and 255) } } to c
                }
            }
        }
        f.writeBytes(el(0x1A45DFA3, el(0x4282, "webm".toByteArray())) + el(0x18538067, el(0x1549A966, el(0x2AD7B1, i32(1_000_000))),
            el(0x1654AE6B, *entries.map { el(0xAE, it) }.toTypedArray()), *clusters.sortedBy { it.first }.map { el(0x1F43B675, it.second) }.toTypedArray()))
        return f
    }

    private fun num(b: ByteArray, from: Int, keep: Boolean): Pair<Long, Int> {
        val n = Integer.numberOfLeadingZeros(b[from].toInt() and 255) - 23
        var v = (b[from].toLong() and 255).let { if (keep) it else it and (255L shr n) }
        for (i in 1 until n) v = (v shl 8) or (b[from + i].toLong() and 255)
        return v to n
    }
    /** (id, where its data starts, where it ends), all of known size */
    fun els(b: ByteArray, from: Int = 0, to: Int = b.size): List<Triple<Long, Int, Int>> {
        val l = ArrayList<Triple<Long, Int, Int>>(); var p = from
        while (p < to) { val (id, a) = num(b, p, true); val (s, c) = num(b, p + a, false); l += Triple(id, p + a + c, p + a + c + s.toInt()); p += a + c + s.toInt() }
        check(p == to) { "$p of $to" }
        return l
    }
    /** track number to its blocks, in the order of the file; and the number of times the file goes from one track to the other */
    fun blocks(b: ByteArray): Pair<Map<Int, List<Block>>, Int> {
        val out = HashMap<Int, ArrayList<Block>>(); var turns = 0; var last = 0
        val seg = els(b).first { it.first == 0x18538067L }
        for ((id, s, e) in els(b, seg.second, seg.third)) if (id == 0x1F43B675L) {
            var base = 0
            for ((k, x, y) in els(b, s, e)) when (k) {
                0xE7L -> base = (x until y).fold(0) { v, i -> (v shl 8) or (b[i].toInt() and 255) }
                0xA3L -> { val t = b[x].toInt() and 127; if (t != last) turns++; last = t
                    out.getOrPut(t) { ArrayList() } += Block(base + ((b[x + 1].toInt() shl 8) or (b[x + 2].toInt() and 255)), b[x + 3].toInt() and 0x80 != 0, String(b, x + 4, y - x - 4)) }
            }
        }
        return out to turns
    }
}
