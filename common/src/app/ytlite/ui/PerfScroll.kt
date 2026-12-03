package app.ytlite.ui

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A vertical list of the screen that the performance test (PerfTest.kt) can scroll: the state to move and what the test asks of it, the same
 * whether the list is a grid (every list of videos but Home's) or a column (Home's own, in the default design).
 */
class PerfList(
    val state: ScrollableState,
    val items: () -> Int,
    val visible: () -> Int,
    val height: () -> Int,
    val toTop: suspend () -> Unit,
) {
    /** laid out, with something on it */
    val ready: Boolean get() = items() > 6 && visible() > 0
}

/**
 * The lists on the screen. [ItemGrid] and Home's two feeds (Home2.kt) register their state while they are composed ([PerfTrack]); the one
 * registered last is the page in front. Nothing here is read by the screens: a plain holder, so the test costs the app nothing when it does not run.
 */
object PerfScroll {
    private val lists = CopyOnWriteArrayList<PerfList>()

    fun add(l: PerfList) { lists.add(l) }
    fun remove(l: PerfList) { lists.remove(l) }

    /** the list of the page in front: the last one composed that is still there */
    val target: PerfList? get() = lists.lastOrNull()
}

/** a grid is on the screen: the performance test may scroll it */
@Composable
fun PerfTrack(state: LazyGridState) {
    DisposableEffect(state) {
        val l = PerfList(state, { state.layoutInfo.totalItemsCount }, { state.layoutInfo.visibleItemsInfo.size }, { state.layoutInfo.viewportSize.height }, { state.scrollToItem(0) })
        PerfScroll.add(l)
        onDispose { PerfScroll.remove(l) }
    }
}

/** a column is on the screen: the performance test may scroll it */
@Composable
fun PerfTrack(state: LazyListState) {
    DisposableEffect(state) {
        val l = PerfList(state, { state.layoutInfo.totalItemsCount }, { state.layoutInfo.visibleItemsInfo.size }, { state.layoutInfo.viewportSize.height }, { state.scrollToItem(0) })
        PerfScroll.add(l)
        onDispose { PerfScroll.remove(l) }
    }
}
