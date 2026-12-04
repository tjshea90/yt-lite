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

    @Test fun withALeadAPictureIsHeldUntilThatLongBeforeItsTime() {
        // handed over 45 ms before its time, lead 32 ms: held 13 ms
        assertEquals(13 * ms, EvenRelease.holdForLeadNs(targetNs = 1_000 * ms + 45 * ms, nowNs = 1_000 * ms, leadNs = 32 * ms))
        // 40 ms before its time: 8 ms
        assertEquals(8 * ms, EvenRelease.holdForLeadNs(targetNs = 1_000 * ms + 40 * ms, nowNs = 1_000 * ms, leadNs = 32 * ms))
    }

    @Test fun withALeadAPictureThatIsAlreadyCloseEnoughGoesAtOnce() {
        assertNull(EvenRelease.holdForLeadNs(targetNs = 1_000 * ms + 33 * ms, nowNs = 1_000 * ms, leadNs = 32 * ms))     // 1 ms to hold: not worth it
        assertNull(EvenRelease.holdForLeadNs(targetNs = 1_000 * ms + 20 * ms, nowNs = 1_000 * ms, leadNs = 32 * ms))     // closer than the lead already
        assertNull(EvenRelease.holdForLeadNs(targetNs = 900 * ms, nowNs = 1_000 * ms, leadNs = 32 * ms))                 // late
        assertNull("no lead, no hold", EvenRelease.holdForLeadNs(targetNs = 2_000 * ms, nowNs = 1_000 * ms, leadNs = 0))
        assertNull(EvenRelease.holdForLeadNs(targetNs = 2_000 * ms, nowNs = 1_000 * ms, leadNs = -1))
    }

    @Test fun withALeadEveryPictureGoesTheSameDistanceBeforeItsTimeWhateverItsEarlyRelease() {
        // pictures that Media3 would hand over 41, 44 and 49 ms early all go 32 ms before their time: the hold plus the time already passed = 41 - 32.. etc.
        for (early in listOf(41L, 44L, 49L)) {
            val hold = EvenRelease.holdForLeadNs(targetNs = 5_000 * ms + early * ms, nowNs = 5_000 * ms, leadNs = 32 * ms)!!
            assertEquals(32 * ms, (early * ms) - hold)
        }
    }
}
