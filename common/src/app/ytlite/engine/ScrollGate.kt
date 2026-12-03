package app.ytlite.engine

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.withTimeoutOrNull

/**
 * While a list is being scrolled, the lookups its cards start (a channel's picture, DeArrow's title, a video's length) wait. They use the same
 * four small cores the scrolling needs (a channel page is a few hundred KB of JSON to read, a secure connection to open) and each answer redraws
 * a card under the finger. A list says when a finger or a fling starts moving it and when it stops ([begin] / [end]); a lookup calls [idle]
 * first, and goes on once no list is moving and none has been for [quietMs], at most [maxWaitMs] later (a list scrolled for ever, or one that
 * never said it stopped, cannot hold a lookup back for good). The three callers (the avatar, DeArrow's title, a length: Components.kt, DeArrow.kt,
 * rec/Lengths.kt) run in the effect of the card that asks, so a card scrolled away while its lookup waits cancels it.
 */
object ScrollGate {
    /** how long the lists must have been still: a flick is often followed by another */
    internal var quietMs = 250L
    internal var maxWaitMs = 4000L

    private val moving = MutableStateFlow(0)
    @Volatile private var lastEnd = 0L

    /**
     * told when the first list starts moving (true) and when the last one that moved has stopped (false), from the thread that called [begin] or
     * [end] (the main one): the app raises the processor's clock meanwhile (Platform.boostCpu, AppState). Whatever it throws stays out of the scroll.
     */
    @Volatile var onMoving: ((Boolean) -> Unit)? = null

    /** whether a moving list raises the processor's clock: the performance test's say ([forced]), else the person's ([setting]), else on for a device Android calls low-RAM */
    fun boostWanted(forced: Boolean?, setting: Boolean?, lowRam: Boolean): Boolean = forced ?: setting ?: lowRam

    /** a list is moving at this moment (one that was begun and not yet ended) */
    val isMoving: Boolean get() = moving.value > 0

    private fun told(on: Boolean) {
        // the hook is the app's extra (the clock boost): a failure in it must never break a scroll, nor leave the lookups' gate shut
        runCatching { onMoving?.invoke(on) }
    }

    /** a list started moving (a finger down, a fling) */
    fun begin() { if (moving.getAndUpdate { it + 1 } == 0) told(true) }

    /** ... and stopped */
    fun end() {
        lastEnd = Sys.monoMs()
        if (moving.getAndUpdate { (it - 1).coerceAtLeast(0) } == 1) told(false)
    }

    /** returns at once when no list is moving or was just now; otherwise when they have been still for [quietMs], or after [maxWaitMs] */
    suspend fun idle() {
        withTimeoutOrNull(maxWaitMs) {
            while (true) {
                moving.first { it == 0 }
                val still = Sys.monoMs() - lastEnd
                if (still >= quietMs) return@withTimeoutOrNull
                delay(quietMs - still)
            }
        }
    }

    internal fun reset() {
        onMoving = null
        moving.value = 0
        lastEnd = 0L
        quietMs = 250L
        maxWaitMs = 4000L
    }
}
