package app.ytlite.android

import androidx.media3.common.TrackSelectionParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Media3's viewport rule and the way a pinned quality gets past it (AndroidPlayer.viewportFor), on the real Media3 parameter classes. The track selector itself
 * (which track wins) runs only on a device: what is checked here is that the switch is thrown the way the Media3 1.7.1 bytecode reads.
 */
@Suppress("DEPRECATION")
class ViewportTest {
    private fun base() = TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT.buildUpon()

    @Test fun a_pinned_size_lifts_the_display_limit() {
        val p = base().setViewportSizeToPhysicalDisplaySize(true).viewportFor(true).build()
        assertFalse(p.isViewportSizeLimitedByPhysicalDisplaySize)
        assertEquals(Int.MAX_VALUE, p.viewportWidth)
        assertEquals(Int.MAX_VALUE, p.viewportHeight)
    }

    @Test fun auto_puts_the_display_limit_back_after_a_pin() {
        val pinned = base().viewportFor(true).build()
        assertFalse(pinned.isViewportSizeLimitedByPhysicalDisplaySize)
        val auto = pinned.buildUpon().viewportFor(false).build()
        assertTrue(auto.isViewportSizeLimitedByPhysicalDisplaySize)
    }

    @Test fun the_size_limits_a_pin_sets_are_left_alone() {
        val p = base().setMinVideoSize(0, 1080).setMaxVideoSize(Int.MAX_VALUE, 1080).viewportFor(true).build()
        assertEquals(1080, p.minVideoHeight)
        assertEquals(1080, p.maxVideoHeight)
    }
}
