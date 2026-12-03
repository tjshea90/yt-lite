package app.ytlite.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * ComposeA11y reaches into Compose by name (two fields and two methods of the view's accessibility delegate). A Compose update that moves them must
 * fail HERE, in the build, and not show up as a tablet that quietly stopped skipping the screen-reader work. The first test loads the real Compose
 * classes of the build (nothing runs: no view is made); the others run the swap itself on stand-ins that have the same members.
 */
class ComposeA11yTest {
    @Test fun the_compose_in_this_build_has_what_the_trim_reaches() {
        val h = ComposeA11y.find(javaClass.classLoader!!)
        assertEquals("the view's delegate", "androidx.compose.ui.platform.AndroidComposeViewAccessibilityDelegateCompat", h.delegateOfView.type.name)
        assertEquals(java.util.List::class.java, h.services.type)
        assertFalse("the delegate's list is final", java.lang.reflect.Modifier.isFinal(h.services.modifiers))
        assertNotNull("isEnabled\$ui_release (read back for the report) is gone", h.enabled)
        assertNotNull("onSemanticsChange\$ui_release (the check asked for after the work was left out) is gone", h.nudge)
        assertEquals(java.lang.Boolean.TYPE, h.enabled!!.returnType)
    }

    // ---- stand-ins with the members of Compose's view and delegate (private field of the view; private non-final list, two methods in the delegate)
    private class StandInDelegate {
        private var enabledServices: List<Any?> = emptyList()
        var nudges = 0
        @Suppress("unused") fun enabledNow(): Boolean = enabledServices.isNotEmpty()
        @Suppress("unused") fun nudge() { nudges++ }
        fun list(): List<Any?> = enabledServices
        fun put(v: List<Any?>) { enabledServices = v }
    }
    private class StandInView(val delegate: StandInDelegate?) {
        @Suppress("unused") private val composeAccessibilityDelegate: StandInDelegate? = delegate
    }

    private fun hooks(): ComposeA11y.Hooks {
        val d = StandInView::class.java.getDeclaredField("composeAccessibilityDelegate").also { it.isAccessible = true }
        val s = StandInDelegate::class.java.getDeclaredField("enabledServices").also { it.isAccessible = true }
        val enabled = StandInDelegate::class.java.getDeclaredMethod("enabledNow")
        val nudge = StandInDelegate::class.java.getDeclaredMethod("nudge")
        return ComposeA11y.Hooks(d, s, enabled, nudge)
    }

    private val helper = "a helper service"
    private val reader = "a screen reader"
    private fun seen(skip: Boolean, vararg real: Any) = ComposeA11y.Seen(skip, real.toList(), "")
    private fun marks(): MutableSet<Any> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())

    @Test fun skipping_empties_the_list_and_keeps_that_one_list() {
        val v = StandInView(StandInDelegate().also { it.put(listOf(helper, helper)) })
        val m = marks()
        ComposeA11y.applyTo(hooks(), v, seen(true, helper, helper), m)
        val first = v.delegate!!.list()
        assertTrue(first.isEmpty())
        ComposeA11y.applyTo(hooks(), v, seen(true, helper, helper), m)
        assertSame("a second look must not make a new list every time", first, v.delegate.list())
        assertEquals(0, v.delegate.nudges)
    }

    @Test fun a_reader_puts_the_real_list_back_and_asks_for_one_check() {
        val v = StandInView(StandInDelegate().also { it.put(listOf(helper)) })
        val m = marks()
        ComposeA11y.applyTo(hooks(), v, seen(true, helper), m)
        val real = listOf<Any?>(helper, reader)
        ComposeA11y.applyTo(hooks(), v, ComposeA11y.Seen(false, real, ""), m)
        assertSame(real, v.delegate!!.list())
        assertEquals(1, v.delegate.nudges)
        ComposeA11y.applyTo(hooks(), v, ComposeA11y.Seen(false, real, ""), m)
        assertEquals("one check, not one per look", 1, v.delegate.nudges)
    }

    @Test fun a_list_that_compose_refilled_itself_is_left_alone_but_the_check_is_still_asked_for() {
        // touch exploration came on: Compose's own listener put the real list back before this code looked
        val v = StandInView(StandInDelegate().also { it.put(listOf(helper)) })
        val m = marks()
        ComposeA11y.applyTo(hooks(), v, seen(true, helper), m)
        val composes = listOf<Any?>(helper, reader)
        v.delegate!!.put(composes)
        ComposeA11y.applyTo(hooks(), v, ComposeA11y.Seen(false, listOf(helper, reader), ""), m)
        assertSame("a list this code did not put there is never replaced", composes, v.delegate.list())
        assertEquals(1, v.delegate.nudges)
    }

    @Test fun a_window_that_was_never_emptied_is_never_nudged_or_changed() {
        val own = listOf<Any?>(helper)
        val v = StandInView(StandInDelegate().also { it.put(own) })
        ComposeA11y.applyTo(hooks(), v, seen(false, helper), marks())
        assertSame(own, v.delegate!!.list())
        assertEquals(0, v.delegate.nudges)
    }

    @Test fun when_compose_refilled_the_list_while_the_work_is_to_be_left_out_it_is_emptied_again() {
        val v = StandInView(StandInDelegate().also { it.put(listOf(helper)) })
        val m = marks()
        ComposeA11y.applyTo(hooks(), v, seen(true, helper), m)
        v.delegate!!.put(listOf(helper))     // Compose's state listener ran (accessibility flipped off and on)
        ComposeA11y.applyTo(hooks(), v, seen(true, helper), m)
        assertTrue(v.delegate.list().isEmpty())
    }

    @Test fun nothing_throws_where_the_members_are_not_there() {
        // a window with no delegate yet, and an object that is not a Compose view at all (a changed Compose): the swap does nothing and says nothing
        ComposeA11y.applyTo(hooks(), StandInView(null), seen(true, helper), marks())
        ComposeA11y.applyTo(hooks(), "not a view", seen(true, helper), marks())
        ComposeA11y.applyTo(hooks(), "not a view", seen(false, helper), marks())
    }

    // ---- the wiring, which no stand-in can reach: an accidental deletion of one of these lines must fail a test, not ship
    private fun mainActivity(): String {
        val rel = "src/main/kotlin/app/ytlite/android/MainActivity.kt"
        val f = listOf(File(rel), File("android/$rel")).firstOrNull { it.exists() } ?: error("MainActivity.kt not found from ${File(".").absolutePath}")
        return f.readText()
    }

    @Test fun the_activity_hands_the_window_and_the_settings_value_to_the_hook() {
        val src = mainActivity()
        assertTrue("the window is not looked after", Regex("setContent \\{\\s*\\n\\s*ComposeA11yEffect\\(\\)").containsMatchIn(src))
        assertTrue("the Settings value is not what the hook reads", src.contains("ComposeA11y.setting = { store.settings.value.skipReaderWork }"))
        assertTrue("a change of the value (also a change of person) is not passed on", src.contains("store.settings.state.map { it.skipReaderWork }.distinctUntilChanged().collect { ComposeA11y.changed() }"))
        assertTrue("onResume does not look again", Regex("override fun onResume\\(\\) \\{\\s*\\n\\s*super.onResume\\(\\)\\s*\\n\\s*ComposeA11y.reapply\\(\\)").containsMatchIn(src))
    }
}
