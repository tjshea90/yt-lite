package app.ytlite.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * ComposeA11y reaches into Compose by name (two fields and two methods of the view's accessibility delegate). A Compose update that moves them must
 * fail HERE, in the build, and not show up as a tablet that quietly stopped skipping the screen-reader work. Loads the real Compose classes of the
 * build (nothing runs: no view is made).
 */
class ComposeA11yTest {
    @Test fun the_compose_in_this_build_has_what_the_trim_reaches() {
        val h = ComposeA11y.find(javaClass.classLoader!!)
        assertEquals("composeAccessibilityDelegate", h.delegateOfView.name)
        assertEquals("enabledServices", h.services.name)
        assertEquals(java.util.List::class.java, h.services.type)
        assertNotNull("isEnabled\$ui_release (read back for the report) is gone", h.enabled)
        assertNotNull("onSemanticsChange\$ui_release (the nudge after a screen reader appears) is gone", h.nudge)
    }
}
