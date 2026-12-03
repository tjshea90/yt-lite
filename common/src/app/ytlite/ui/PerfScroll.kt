package app.ytlite.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The lists on the screen that the performance test (PerfTest.kt) scrolls. [ItemGrid], which every list of videos is (Home, search, channels,
 * playlists), registers its state while it is composed; the one registered last is the page in front. Nothing here is read by the screens:
 * a plain holder, so the test costs the app nothing when it does not run.
 */
object PerfScroll {
    private val grids = CopyOnWriteArrayList<LazyGridState>()

    fun add(s: LazyGridState) { grids.add(s) }
    fun remove(s: LazyGridState) { grids.remove(s) }

    /** the list of the page in front: the last one composed that is still there */
    val target: LazyGridState? get() = grids.lastOrNull()
}
