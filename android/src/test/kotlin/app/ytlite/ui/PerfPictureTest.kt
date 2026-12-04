package app.ytlite.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The performance test measures the stored video picture in its normal parts and the other one in one part; the report names which is which. */
class PerfPictureTest {
    @Test fun the_normal_parts_use_the_stored_picture_and_keep_their_own_name() {
        assertEquals(true to null, PerfTest.pictureFor(stored = true, other = false))
        assertEquals(false to null, PerfTest.pictureFor(stored = false, other = false))
    }

    @Test fun the_other_part_uses_the_opposite_picture_and_says_so() {
        assertEquals(false to "Lighter video picture (SurfaceView)", PerfTest.pictureFor(stored = true, other = true))
        assertEquals(true to "Sharper video picture (TextureView)", PerfTest.pictureFor(stored = false, other = true))
    }
}
