package app.ytlite.android

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.chunk.MediaChunk
import androidx.media3.exoplayer.source.chunk.MediaChunkIterator
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.BaseTrackSelection
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter
import app.ytlite.engine.LineRule

/**
 * M39: one video that plays at the quality of Settings ([pin]) and may step down while the line is too weak for it. Kept by [AndroidPlayer] and not by the selection, because
 * the captions, the app coming back on screen or a reconnect make a new selection. Written on the player's own thread.
 */
internal class LineState(val pin: Int) {
    /** the height the next piece comes in */
    @Volatile var height = pin
    @Volatile var changedAt = 0L
    /** a piece of this load is there: the first one always comes at [height], whatever the line was before */
    @Volatile var started = false
}

/** the usual selections, except that the video of a load with a [LineState] gets a [LineSelection]; [line]: bits a second as measured, 0 = not yet */
@OptIn(UnstableApi::class)
internal class LineFactory(private val line: (BandwidthMeter) -> Long, private val state: () -> LineState?) : ExoTrackSelection.Factory {
    private val usual = AdaptiveTrackSelection.Factory()
    override fun createTrackSelections(definitions: Array<out ExoTrackSelection.Definition?>, meter: BandwidthMeter, id: MediaPeriodId, timeline: Timeline): Array<ExoTrackSelection?> {
        val out = usual.createTrackSelections(definitions, meter, id, timeline)
        val s = state() ?: return out
        for (i in definitions.indices) {
            val d = definitions[i] ?: continue
            if (d.group.type == C.TRACK_TYPE_VIDEO && d.tracks.size > 1) out[i] = LineSelection(d.group, d.tracks, d.type, s) { line(meter) }
        }
        return out
    }
}

/**
 * The video's streams up to the quality of Settings, one picked for each piece by [LineRule]. Before M39 the one stream of that height was fixed: a line that gave less than it
 * takes emptied the buffer and the video stopped. Auto keeps the library's own selection, a height picked by hand stays fixed.
 */
@OptIn(UnstableApi::class)
internal class LineSelection(group: TrackGroup, tracks: IntArray, type: Int, private val s: LineState, private val line: () -> Long) : BaseTrackSelection(group, tracks, type) {
    /** the heights, the highest first, each with its streams (the most bits first: that is the order of the base class) */
    private val heights: List<Pair<Int, List<Int>>> = (0 until length).groupBy { getFormat(it).height }.toList().sortedByDescending { it.first }
    private var speed = 1f
    private var selected = (heights.firstOrNull { it.first <= s.height } ?: heights.last()).second.first()
    private var reason = C.SELECTION_REASON_INITIAL

    override fun onPlaybackSpeed(playbackSpeed: Float) { speed = playbackSpeed }
    override fun getSelectedIndex() = selected
    override fun getSelectionReason() = reason
    override fun getSelectionData(): Any? = null

    /** a refused address at the start of a load is not this height's fault (links that ran out, a client YouTube refuses): it fails at once, as with one stream, and the player asks for fresh links */
    override fun excludeTrack(index: Int, exclusionDurationMs: Long): Boolean = s.started && super.excludeTrack(index, exclusionDurationMs)

    override fun updateSelectedTrack(playbackPositionUs: Long, bufferedDurationUs: Long, availableDurationUs: Long, queue: List<MediaChunk>, mediaChunkIterators: Array<out MediaChunkIterator>) {
        val nowMs = SystemClock.elapsedRealtime()
        val last = queue.lastOrNull()
        if (last != null) s.started = true
        // the next piece is asked for by its number, not its time: a height whose pieces are cut at other times would repeat or leave out a part
        fun joins(i: Int): Boolean {
            if (last == null) return true
            val next = mediaChunkIterators.getOrNull(i) ?: return true
            if (next === MediaChunkIterator.EMPTY) return true          // its index is not read yet: asked again once it is
            return next.next() && kotlin.math.abs(next.chunkStartTimeUs - last.endTimeUs) <= 500_000L
        }
        val stream = IntArray(heights.size)
        val sizes = heights.mapIndexed { n, (h, all) ->
            val ok = all.firstOrNull { !isTrackExcluded(it, nowMs) }
            stream[n] = ok ?: all.first()
            LineRule.Size(h, getFormat(stream[n]).bitrate, ok != null && joins(ok))
        }
        val now = heights.indexOfFirst { it.first <= s.height }.let { if (it < 0) heights.size - 1 else it }
        var bits = 0.0
        var stated = 0.0
        for (c in queue.takeLast(4)) {
            val sec = (c.endTimeUs - c.startTimeUs) / 1e6
            if (sec <= 0 || c.trackFormat.bitrate <= 0 || c.bytesLoaded() <= 0) continue
            bits += c.bytesLoaded() * 8.0
            stated += c.trackFormat.bitrate * sec
        }
        val to = LineRule.pick(
            sizes, now, (bufferedDurationUs / 1e6 / speed).coerceAtLeast(0.0), if (s.changedAt == 0L) Long.MAX_VALUE else nowMs - s.changedAt,
            if (s.started) line() else 0L, LineRule.share(bits, stated), speed,
        )
        if (to != now) { s.height = heights[to].first; s.changedAt = nowMs; reason = C.SELECTION_REASON_ADAPTIVE }
        selected = stream[to]
    }
}
