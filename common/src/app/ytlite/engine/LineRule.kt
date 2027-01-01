package app.ytlite.engine

/**
 * M39 (the owner's wish: a video must not stop to buffer): when a video that starts at the quality of Settings gives way, and when it goes back up. One pure function, asked before
 * each piece (about 5 s of video) is fetched, so it can be tested without a phone. Nothing that is loaded is ever thrown away: only the NEXT piece is smaller.
 */
object LineRule {
    /** one picture height the video has ([bitrate]: what its manifest says); [fits]: it can be taken now (its pieces join on) */
    class Size(val height: Int, val bitrate: Int, val fits: Boolean = true)

    /** the sound, and what the requests themselves cost, in bits a second */
    private const val SOUND = 160_000

    /** what one second of watching needs, in bits; [share]: how much of the stated bitrate the last pieces really took (YouTube states the peak) */
    fun need(bitrate: Int, share: Double, speed: Float): Double = (bitrate * share + SOUND) * speed

    /**
     * Which of [sizes] (the highest first) the next piece comes in; [now] is the one chosen last. [aheadSec]: seconds of watching already loaded; [sinceMs]: how long ago it
     * changed; [line]: bits a second the connection gives, 0 = nothing measured yet (then it stays as it is).
     *
     * Down (at once, as far as needed) when the line gives less than the video takes and less than 25 s is loaded, or when six seconds of video would take about as long to
     * fetch as there is loaded. Up one height at a time, with 20 s loaded, 20 s after the last change, and a fifth of the line to spare.
     */
    fun pick(sizes: List<Size>, now: Int, aheadSec: Double, sinceMs: Long, line: Long, share: Double, speed: Float): Int {
        var at = now.coerceIn(0, sizes.size - 1)
        // the chosen one can't be taken: the next lower one that can, else the nearest above
        if (!sizes[at].fits) at = (at + 1 until sizes.size).firstOrNull { sizes[it].fits } ?: (at - 1 downTo 0).firstOrNull { sizes[it].fits } ?: return at
        if (line <= 0) return at
        fun need(i: Int) = need(sizes[i].bitrate, share, speed)
        if (need(at) > 0.95 * line && (aheadSec < 25 || need(at) * 6 / line > aheadSec - 3)) {
            val lower = (at + 1 until sizes.size).filter { sizes[it].fits }
            return lower.firstOrNull { need(it) <= 0.8 * line } ?: lower.lastOrNull() ?: at
        }
        val up = (at - 1 downTo 0).firstOrNull { sizes[it].fits }
        return if (up != null && aheadSec >= 20 && sinceMs >= 20_000 && need(up) <= 0.8 * line) up else at
    }

    /**
     * Whether the piece that is being fetched is given up for a smaller one. The line's speed is known only once a piece has come, and a large one on a line that has just got weak takes
     * longer than there is loaded. [sec] and [bytes]: how long it has been coming and how much of [total] is there; [aheadSec]: watching loaded before this piece; [lowest]: bits of the
     * smallest piece in its place. Only when it would come too late (within 2 s), and the smaller one in less than two thirds of the time that is left for this one.
     */
    fun giveUp(sec: Double, bytes: Long, total: Long, aheadSec: Double, lowest: Double): Boolean {
        if (sec < 2 || bytes <= 0 || total <= bytes) return false
        val rate = bytes * 8 / sec
        val left = (total - bytes) * 8 / rate
        return left > aheadSec - 2 && lowest / rate * 1.5 < left
    }

    /** the real bitrate of the last pieces ([bits] in [seconds] of video) against the stated one; 1 when nothing is known. Held between 0.25 and 1.5: a still picture says little about what comes next */
    fun share(bits: Double, statedBits: Double): Double = if (bits <= 0 || statedBits <= 0) 1.0 else (bits / statedBits).coerceIn(0.25, 1.5)
}
