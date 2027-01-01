package app.ytlite.cast

import app.ytlite.ui.CastDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.concurrent.thread

/** The TV's state is written from several threads: one must never put back what another has just changed. */
class CastStateTest {
    @Test fun parallelWritesKeepEachOther() {
        val p = CastPlayer(CastDevice("id", "TV", "", "127.0.0.1", 8009), CoroutineScope(Dispatchers.Unconfined))
        var lost = 0
        var lostSpeed = 0
        // each field has one writer, which reads its own value back after writing it
        val a = thread { repeat(200_000) { i -> val v = (i and 1).toFloat(); p.setVolume(v); if (p.state.value.volume != v) lost++ } }
        val b = thread { repeat(200_000) { i -> val x = 1f + (i and 1); p.setSpeed(x); if (p.state.value.speed != x) lostSpeed++ } }
        a.join(); b.join()
        assertEquals(0, lost)
        assertEquals(0, lostSpeed)
    }
}
