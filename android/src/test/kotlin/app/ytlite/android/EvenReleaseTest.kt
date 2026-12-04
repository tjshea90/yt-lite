package app.ytlite.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The arithmetic of the even picture timing: when a picture is held back and until when. (The thread and the codec are only seen on the tablet.) */
class EvenReleaseTest {
    private val v60 = 16_666_667L
    private val ms = 1_000_000L

    @Test fun aPictureFortyMillisecondsAheadIsHeldUntilOneRefreshBeforeItsTime() {
        // handed over 45 ms before its release time: held 45 - 16.7 = 28.3 ms
        val hold = EvenRelease.holdNs(targetNs = 1_000 * ms + 45 * ms, nowNs = 1_000 * ms, vsyncNs = v60)!!
        assertEquals(45 * ms - v60, hold)
    }

    @Test fun aPictureThatIsAlreadyCloseGoesAtOnceAsTheStockRendererWouldSendIt() {
        assertNull(EvenRelease.holdNs(targetNs = 1_000 * ms + 17 * ms, nowNs = 1_000 * ms, vsyncNs = v60))   // 17 ms ahead: 0.3 ms to hold, not worth it
        assertNull(EvenRelease.holdNs(targetNs = 1_000 * ms, nowNs = 1_000 * ms, vsyncNs = v60))             // due now
        assertNull(EvenRelease.holdNs(targetNs = 900 * ms, nowNs = 1_000 * ms, vsyncNs = v60))               // late
    }

    @Test fun anUnknownRefreshHoldsNothing() {
        assertNull(EvenRelease.holdNs(targetNs = 2_000 * ms, nowNs = 1_000 * ms, vsyncNs = 0))
        assertNull(EvenRelease.holdNs(targetNs = 2_000 * ms, nowNs = 1_000 * ms, vsyncNs = -5))
    }

    @Test fun theSameDistanceAheadOfEveryRefresh() {
        // the targets of pictures one refresh apart are held for the same time when they are handed over the same time ahead: the arrival keeps its place
        val a = EvenRelease.holdNs(targetNs = 10_000 * ms + 44 * ms, nowNs = 10_000 * ms, vsyncNs = v60)!!
        val b = EvenRelease.holdNs(targetNs = 10_000 * ms + 44 * ms + v60, nowNs = 10_000 * ms + v60, vsyncNs = v60)!!
        assertEquals(a, b)
    }

    @Test fun theMomentIsRoundedToTheNearestMillisecond() {
        assertEquals(1_028L, EvenRelease.uptimeAt(1_000L, 28_300_000L))
        assertEquals(1_029L, EvenRelease.uptimeAt(1_000L, 28_500_000L))
    }

    @Test fun atMostAFewPicturesAreHeldAtOnce() {
        assertEquals(4, EvenRelease.MAX_HELD)
    }
}
