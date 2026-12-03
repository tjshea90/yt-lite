package app.ytlite.engine

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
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

    /** a list started moving (a finger down, a fling) */
    fun begin() { moving.update { it + 1 } }

    /** ... and stopped */
    fun end() {
        lastEnd = Sys.monoMs()
        moving.update { (it - 1).coerceAtLeast(0) }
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
        moving.value = 0
        lastEnd = 0L
        quietMs = 250L
        maxWaitMs = 4000L
    }
}
