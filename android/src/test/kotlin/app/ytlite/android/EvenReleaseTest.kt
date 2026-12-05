package app.ytlite.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The arithmetic of the paced release: when a picture is held back and until when. (The thread and the codec are only seen on the tablet.) */
class EvenReleaseTest {
    private val ms = 1_000_000L

    @Test fun theMomentIsRoundedToTheNearestMillisecond() {
        assertEquals(1_028L, EvenRelease.uptimeAt(1_000L, 28_300_000L))
        assertEquals(1_029L, EvenRelease.uptimeAt(1_000L, 28_500_000L))
    }

    @Test fun atMostAFewPicturesAreHeldAtOnce() {
        assertEquals(4, EvenRelease.MAX_HELD)
    }

    @Test fun aPictureIsHeldUntilTheLeadBeforeItsTime() {
        // handed over 45 ms before its time, lead 32 ms: held 13 ms
        assertEquals(13 * ms, EvenRelease.holdForLeadNs(targetNs = 1_000 * ms + 45 * ms, nowNs = 1_000 * ms, leadNs = 32 * ms))
        // 40 ms before its time: 8 ms
        assertEquals(8 * ms, EvenRelease.holdForLeadNs(targetNs = 1_000 * ms + 40 * ms, nowNs = 1_000 * ms, leadNs = 32 * ms))
        assertEquals(32 * ms, EvenRelease.LEAD_NS)
    }

    @Test fun aPictureThatIsAlreadyCloseEnoughGoesAtOnce() {
        assertNull(EvenRelease.holdForLeadNs(targetNs = 1_000 * ms + 33 * ms, nowNs = 1_000 * ms, leadNs = 32 * ms))     // 1 ms to hold: not worth it
        assertNull(EvenRelease.holdForLeadNs(targetNs = 1_000 * ms + 20 * ms, nowNs = 1_000 * ms, leadNs = 32 * ms))     // closer than the lead already
        assertNull(EvenRelease.holdForLeadNs(targetNs = 900 * ms, nowNs = 1_000 * ms, leadNs = 32 * ms))                 // late
        assertNull("no lead, no hold", EvenRelease.holdForLeadNs(targetNs = 2_000 * ms, nowNs = 1_000 * ms, leadNs = 0))
        assertNull(EvenRelease.holdForLeadNs(targetNs = 2_000 * ms, nowNs = 1_000 * ms, leadNs = -1))
    }

    @Test fun everyPictureGoesTheSameDistanceBeforeItsTimeWhateverItsEarlyRelease() {
        // pictures that Media3 would hand over 41, 44 and 49 ms early all go 32 ms before their time
        for (early in listOf(41L, 44L, 49L)) {
            val hold = EvenRelease.holdForLeadNs(targetNs = 5_000 * ms + early * ms, nowNs = 5_000 * ms, leadNs = 32 * ms)!!
            assertEquals(32 * ms, (early * ms) - hold)
        }
    }

    @Test fun onlyFastVideosArePaced() {
        assertTrue(EvenRelease.eligible(60f))
        assertTrue(EvenRelease.eligible(59.94f))
        assertTrue(EvenRelease.eligible(50f))
        assertFalse(EvenRelease.eligible(30f))
        assertFalse(EvenRelease.eligible(29.97f))
        assertFalse(EvenRelease.eligible(0f))
    }
}
