package app.ytlite.ui

import app.ytlite.ui.Mux.bytes
import app.ytlite.ui.Mux.put32
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * M36: [PlainMp4] for the videos that come as WebM (sharper than 1080p): the picture and the sound of the same seconds in the same
 * cluster, block by block in the order of time, with an index before them. (Joined the old way each cluster held five or ten seconds
 * of one of the two, and a player that reads on from where it is ran out of the other.)
 */
internal object PlainWebm {
    private const val INFO = 0x1549A966L
    private const val TIMESTAMP = 0xE7L
    private const val SIMPLE = 0xA3L
    private const val GROUP = 0xA0L
    private const val BLOCK = 0xA1L
    private const val TYPE = 0x83L
    private const val DURATION = 0x4489L
    private const val SCALE = 0x2AD7B1L

    /** a block (or the group it is in): where it lies in the source, where in it the number, time and flags are, its time in ms */
    private class Block(val at: Long, val size: Int, val head: Int, val time: Long)

    private class Track(val f: RandomAccessFile, val number: Long, val picture: Boolean, val entry: ByteArray, val clusters: List<Mux.El>) {
        private var next = 0
        /** the blocks read and not handed out yet */
        val held = ArrayDeque<Block>()
        /** reads clusters until there is a block, or none is left */
        fun fill(): Boolean {
            while (held.isEmpty()) { if (next >= clusters.size) return false; blocks(f, clusters[next++], number, held) }
            return true
        }
    }

    /** writes the picture and the sound of [sources] (one file each, or one with both) to [out], which is made anew. Throws on anything it cannot read for sure */
    fun write(sources: List<File>, out: File): Boolean {
        val open = ArrayList<RandomAccessFile>()
        try {
            var head: ByteArray? = null
            var info: ByteArray? = null
            val tracks = ArrayList<Track>()
            for (s in sources) {
                val f = RandomAccessFile(s, "r").also { open += it }
                val top = Mux.children(f, 0, f.length())
                val seg = top.firstOrNull { it.id == Mux.SEGMENT } ?: error("no segment")
                val kids = Mux.children(f, seg.data, seg.end)
                val inf = kids.firstOrNull { it.id == INFO } ?: error("no info")
                val infoKids = Mux.children(f, inf.data, inf.end)
                // (block times are milliseconds, as everywhere in WebM)
                if (infoKids.any { it.id == SCALE && uint(f, it) != 1_000_000L }) error("another clock")
                if (head == null) {
                    head = f.bytes(top.first().at, (top.first().end - top.first().at).toInt())
                    info = infoKids.filter { it.id != DURATION }.fold(ByteArray(0)) { b, e -> b + f.bytes(e.at, (e.end - e.at).toInt()) }
                }
                val all = kids.filter { it.id == Mux.CLUSTER }
                val entries = (kids.firstOrNull { it.id == Mux.TRACKS } ?: error("no tracks")).let { Mux.children(f, it.data, it.end) }.filter { it.id == Mux.ENTRY }
                for (e in entries) {
                    val c = Mux.children(f, e.data, e.end)
                    val number = c.firstOrNull { it.id == Mux.NUMBER }?.let { uint(f, it) } ?: error("no number")
                    val type = c.firstOrNull { it.id == TYPE }?.let { uint(f, it) }
                    if (type != 1L && type != 2L || sources.size == 2 && type != (if (s === sources[0]) 1L else 2L)) continue
                    tracks += Track(f, number, type == 1L, Mux.entry(f, e, type.toInt()), if (entries.size == 1) all else all.filter { holds(f, it, number) })
                }
            }
            tracks.sortBy { if (it.picture) 0 else 1 }
            if (tracks.size != 2 || !tracks[0].picture || tracks[1].picture) error("odd tracks")
            val (v, a) = tracks
            if (v.clusters.isEmpty() || a.clusters.isEmpty()) error("no clusters")

            // the front, with room for the index and the length, which are only known at the end
            val starts = v.clusters.size
            val infoBytes = Mux.ebml(INFO, info!! + Mux.ebml(DURATION, ByteArray(8)))
            val tracksBytes = Mux.ebml(Mux.TRACKS, v.entry + a.entry)
            val cues = 12L + POINT * starts
            val seek = seekHead(infoBytes.size, tracksBytes.size)
            val front = seek.size + infoBytes.size + tracksBytes.size + cues
            val places = LongArray(starts); val times = LongArray(starts)
            var size = front                     // of the Segment's data so far
            var end = 0L
            out.outputStream().buffered(1 shl 20).use { w ->
                w.write(head!!)
                w.write(Mux.idBytes(Mux.SEGMENT)); w.write(Mux.sizeBytes(0))
                w.write(seek); w.write(infoBytes); w.write(tracksBytes)
                w.write(ByteArray(cues.toInt()))
                // one cluster for each of the picture's (YouTube begins one at every key frame): its blocks and the sound's until the next one starts
                val ahead = ArrayDeque<Block>()
                blocks(v.f, v.clusters[0], v.number, ahead)
                for (k in 0 until starts) {
                    val picture = ArrayDeque(ahead); ahead.clear()
                    if (k + 1 < starts) blocks(v.f, v.clusters[k + 1], v.number, ahead)
                    if (picture.isEmpty() || k + 1 < starts && ahead.isEmpty()) error("empty cluster")
                    times[k] = picture.first().time
                    places[k] = size
                    val until = if (k + 1 < starts) ahead.first().time else Long.MAX_VALUE
                    var part = ArrayList<Pair<Track, Block>>()
                    while (true) {
                        val p = picture.firstOrNull()
                        val s = if (a.fill()) a.held.first().takeIf { it.time < until } else null
                        // a block's time is two bytes, counted from its cluster's: a very long stretch goes on in another cluster
                        val t = if (p != null && (s == null || p.time <= s.time)) v to picture.removeFirst() else if (s != null) a to a.held.removeFirst() else break
                        if (part.isNotEmpty() && t.second.time - part[0].second.time > 30_000) { size += cluster(part, w); part = ArrayList() }
                        part += t
                        end = maxOf(end, t.second.time)
                    }
                    size += cluster(part, w)
                }
            }
            RandomAccessFile(out, "rw").use { f ->
                if (f.length() != head!!.size + 12 + size) error("short file")
                f.seek(head.size + 4L); f.write(Mux.sizeBytes(size))
                val data = head.size + 12L + seek.size
                // the length: the last element of Info
                f.seek(data + infoBytes.size - 8); f.writeDouble(end.toDouble())
                val b = java.io.ByteArrayOutputStream()
                for (k in 0 until starts) b.write(Mux.ebml(CUE_POINT, number(CUE_TIME, times[k]) + Mux.ebml(CUE_POSITIONS, number(CUE_TRACK, 1) + number(CUE_CLUSTER, places[k]))))
                if (b.size() + 12L != cues) error("odd index")
                f.seek(data + infoBytes.size + tracksBytes.size); f.write(Mux.ebml(CUES, b.toByteArray()))
            }
            return true
        } finally { open.forEach { runCatching { it.close() } } }
    }

    /** where Info, Tracks and Cues begin: Android's own reader (since 10) uses the index only when this is there */
    private fun seekHead(info: Int, tracks: Int): ByteArray {
        fun head(n: Long) = Mux.ebml(0x114D9B74L, listOf(INFO to n, Mux.TRACKS to n + info, CUES to n + info + tracks)
            .fold(ByteArray(0)) { b, (id, at) -> b + Mux.ebml(0x4DBBL, Mux.ebml(0x53ABL, Mux.idBytes(id)) + number(0x53ACL, at)) })
        return head(head(0).size.toLong())
    }

    private const val CUES = 0x1C53BB6BL
    private const val CUE_POINT = 0xBBL
    private const val CUE_TIME = 0xB3L
    private const val CUE_POSITIONS = 0xB7L
    private const val CUE_TRACK = 0xF7L
    private const val CUE_CLUSTER = 0xF1L
    /** an entry of the index: every number in it takes 8 bytes, every size too */
    private const val POINT = 9 + 17 + 9 + 17 + 17

    private fun number(id: Long, v: Long) = Mux.ebml(id, ByteArray(8).also { put32(it, 0, v ushr 32); put32(it, 4, v and 0xffffffffL) })
    private fun uint(f: RandomAccessFile, e: Mux.El): Long = f.bytes(e.data, e.len.toInt()).fold(0L) { v, b -> (v shl 8) or (b.toLong() and 0xff) }

    /** whether the first block of cluster [c] is of track [number] (joined files have clusters of one track each) */
    private fun holds(f: RandomAccessFile, c: Mux.El, number: Long): Boolean {
        val l = ArrayDeque<Block>()
        blocks(f, c, number, l, first = true)
        return l.isNotEmpty()
    }

    /** the blocks of track [number] in cluster [c]; one of another track is an error, unless only the [first] is looked at */
    private fun blocks(f: RandomAccessFile, c: Mux.El, number: Long, to: ArrayDeque<Block>, first: Boolean = false) {
        var base = -1L
        var p = c.data
        while (p < c.end) {
            val e = Mux.el(f, p)
            if (e.len < 0) error("no size")
            when (e.id) {
                TIMESTAMP -> base = uint(f, e)
                SIMPLE, GROUP -> {
                    val b = if (e.id == SIMPLE) e else Mux.children(f, e.data, e.end).firstOrNull { it.id == BLOCK } ?: error("no block")
                    val h = f.bytes(b.data, 4)
                    if (h[0].toInt() and 0x80 == 0 || base < 0) error("odd block")
                    if ((h[0].toLong() and 0x7f) != number) { if (first) return; error("another track") }
                    to.addLast(Block(e.at, (e.end - e.at).toInt(), (b.data - e.at).toInt(), base + ((h[1].toInt() shl 8) or (h[2].toInt() and 0xff))))
                    if (first) return
                }
            }
            p = e.end
        }
    }

    /** writes [part] as one cluster; its size in the file */
    private fun cluster(part: List<Pair<Track, Block>>, w: OutputStream): Long {
        val base = part.minOf { it.second.time }
        val time = number(TIMESTAMP, base)
        val len = time.size + part.sumOf { it.second.size.toLong() }
        w.write(Mux.idBytes(Mux.CLUSTER)); w.write(Mux.sizeBytes(len)); w.write(time)
        for ((t, b) in part) {
            val d = t.f.bytes(b.at, b.size)
            val rel = (b.time - base).toInt()
            if (rel > Short.MAX_VALUE) error("time out of reach")
            d[b.head] = (if (t.picture) 0x81 else 0x82).toByte()
            d[b.head + 1] = (rel shr 8).toByte(); d[b.head + 2] = rel.toByte()
            w.write(d)
        }
        return 12 + len
    }
}
