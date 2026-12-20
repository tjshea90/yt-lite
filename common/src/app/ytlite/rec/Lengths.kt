package app.ytlite.rec

import androidx.compose.runtime.mutableStateMapOf
import app.ytlite.engine.ScrollGate
import app.ytlite.engine.Sys
import app.ytlite.engine.Video
import app.ytlite.engine.YouTube
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * The lengths the subscription feed lacks (#131): it comes from each channel's RSS, which has none. A channel's
 * Videos tab lists its recent videos with their lengths, so it is asked once, when one of that channel's videos
 * without a length is on screen, never for channels nobody scrolls to.
 */
object Lengths {
    /** video id → seconds, for the cards to read (they redraw when one arrives) */
    val known = mutableStateMapOf<String, Int>()
    /** the channels already asked in this run of the app (answered or failed: once each) */
    private val asked = Sys.concurrentMap<String, Boolean>()
    /** the channel being asked right now → how it ended: true = asked (not again), false = the card that asked went away first (the next card of that channel asks) */
    private val inFlight = HashMap<String, CompletableDeferred<Boolean>>()
    private val gate = Semaphore(3)

    private val channelLengths: suspend (String) -> Map<String, Int>? = { channelId ->
        try {
            YouTube.channel(channelId, YouTube.Tab.VIDEOS).items.items.filterIsInstance<Video>().filter { it.lengthSec > 0 }.associate { it.id to it.lengthSec }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }
    /** the channel's recent videos with their lengths (video id → seconds); null: it could not be read (a test puts its own here) */
    internal var lookup: suspend (String) -> Map<String, Int>? = channelLengths

    fun of(v: Video): Int = v.lengthSec.takeIf { it > 0 } ?: known[v.id] ?: 0

    /**
     * looks up [v]'s channel when the video has no length yet (once per channel and run of the app). It runs in the coroutine of the card that
     * asks (its LaunchedEffect): a card scrolled away while a list moves, while the lookup waits for its turn or for the answer, drops it, so
     * after a long fling only the channels of the cards still there are asked. The cards of one channel share one request; when the card that made
     * it goes away before the answer is in, the next card of that channel makes it.
     */
    suspend fun want(v: Video) {
        if (v.lengthSec > 0 || v.live || v.short || v.channelId.isEmpty()) return
        val channel = v.channelId
        if (v.id in known || channel in asked) return
        // not while a list is being scrolled: the answer is a whole channel page
        ScrollGate.idle()
        while (v.id !in known && channel !in asked) {
            val mine = CompletableDeferred<Boolean>()
            val theirs = synchronized(inFlight) { inFlight[channel] ?: run { inFlight[channel] = mine; null } }
            if (theirs != null) {
                // another card of this channel has the request: its answer is mine too; if it went away first, this card asks
                if (theirs.await()) return
                continue
            }
            var finished = false
            try {
                gate.withPermit { lookup(channel)?.let { if (it.isNotEmpty()) {
                    // M32 F32: bounded; the channels are asked again when one of their cards shows (clearing only [known] would leave them blank)
                    if (known.size > 6000) { known.clear(); asked.clear() }
                    known.putAll(it)
                } } }
                finished = true
            } finally {
                synchronized(inFlight) { if (inFlight[channel] === mine) inFlight.remove(channel) }
                if (finished) asked[channel] = true
                mine.complete(finished)
            }
            return
        }
    }

    init {
        // M32 F32: emptied together with the screens' caches when Android asks for memory back
        app.ytlite.ui.Caches.register { known.clear(); asked.clear() }
    }

    internal fun reset() {
        known.clear()
        asked.clear()
        synchronized(inFlight) { inFlight.clear() }
        lookup = channelLengths
    }
}
