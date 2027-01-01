package app.ytlite.ui

/**
 * M39: every wait of the video loaded last, told apart: its start, after a jump, and a stop (it was playing and ran dry, or the connection was lost). Only the time in which
 * the video should be playing counts, and a reconnect goes on counting. Times are a clock that never goes back, in ms. For the account report and the performance test: memory only.
 */
class Waits {
    enum class Kind { START, JUMP, STOP }
    class Count(val times: Int, val ms: Long, val longestMs: Long)

    private val times = IntArray(3)
    private val ms = LongArray(3)
    private val longest = LongArray(3)
    private var kind = Kind.START
    private var waiting = false
    private var wants = false
    private var counted = false
    private var since = 0L
    private var thisMs = 0L
    /** seconds loaded ahead when the last stop began, as the player told it; -1: no stop yet */
    var aheadAtStopMs = -1L
        private set

    /** another video is loaded; [play]: it should start by itself */
    fun load(now: Long, play: Boolean) {
        times.fill(0); ms.fill(0); longest.fill(0)
        waiting = false; counted = false; since = 0L; thisMs = 0L; aheadAtStopMs = -1L
        wants = play
        begin(now, Kind.START, -1)
    }

    /** the connection is lost and the player goes on trying: a stop, until it plays again (a start or a jump that was under way stays one) */
    fun lost(now: Long) { if (!waiting) begin(now, Kind.STOP, -1) }

    /** the video is put together anew where it stands (other captions were chosen): asked for, so no stop */
    fun rebuilt(now: Long) { end(now); begin(now, Kind.START, -1) }

    /** the player has to wait for data; without a jump before it that is a stop, [aheadMs] with so much still loaded */
    fun buffering(now: Long, aheadMs: Long) { if (!waiting) begin(now, Kind.STOP, aheadMs) }

    fun jump(now: Long) {
        if (waiting && kind == Kind.JUMP) return          // dragged on before the last jump was there: one wait
        end(now)
        begin(now, Kind.JUMP, -1)
    }

    /** it plays on, ended, or nothing more is tried */
    fun end(now: Long) {
        if (!waiting) return
        hold(now)
        if (counted) longest[kind.ordinal] = maxOf(longest[kind.ordinal], thisMs)
        waiting = false; counted = false; thisMs = 0L
    }

    fun wants(now: Long, play: Boolean) { wants = play; run(now) }

    private fun begin(now: Long, k: Kind, aheadMs: Long) {
        waiting = true; kind = k; counted = false; thisMs = 0L; since = 0L
        if (k == Kind.STOP && wants) aheadAtStopMs = aheadMs
        run(now)
    }

    /** the clock of this wait runs only while the video should be playing */
    private fun run(now: Long) {
        if (!waiting || !wants) { hold(now); return }
        if (since == 0L) since = now
        if (!counted) { counted = true; times[kind.ordinal]++ }
    }

    private fun hold(now: Long) {
        if (since == 0L) return
        val d = (now - since).coerceAtLeast(0)
        ms[kind.ordinal] += d; thisMs += d
        since = 0L
    }

    fun of(k: Kind, now: Long): Count {
        val live = if (since != 0L && k == kind) (now - since).coerceAtLeast(0) else 0L
        return Count(times[k.ordinal], ms[k.ordinal] + live, maxOf(longest[k.ordinal], if (k == kind) thisMs + live else 0L))
    }

    /** one line for the report; "" before anything was waited for */
    fun line(now: Long): String {
        fun say(c: Count) = if (c.times == 0) "0" else "${c.times} (${c.ms} ms in all, the longest ${c.longestMs} ms)"
        val stop = of(Kind.STOP, now)
        val jump = of(Kind.JUMP, now)
        if (stop.times + jump.times + of(Kind.START, now).times == 0) return ""
        return "start ${of(Kind.START, now).ms} ms; after a jump ${say(jump)}; stopped to load ${say(stop)}" +
            (if (stop.times > 0 && aheadAtStopMs >= 0) ", $aheadAtStopMs ms loaded when the last stop began" else "")
    }
}
