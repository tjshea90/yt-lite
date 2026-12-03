package app.ytlite.ui

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import app.ytlite.engine.ScrollGate

/**
 * Tells [ScrollGate] while [state] is being scrolled (a finger on the list, a fling after it), so the lookups the cards start (a channel's
 * picture, DeArrow's title) wait until it is still. One effect for the whole list, not one per card. The performance test moves its lists
 * without a finger and says so itself (PerfTest.slowScroll).
 */
@Composable
fun ScrollGateFor(state: ScrollableState) {
    LaunchedEffect(state) {
        var on = false
        try {
            snapshotFlow { state.isScrollInProgress }.collect { now ->
                if (now != on) { on = now; if (now) ScrollGate.begin() else ScrollGate.end() }
            }
        } finally {
            // the page went away in the middle of a scroll: it must not leave the gate shut
            if (on) ScrollGate.end()
        }
    }
}
