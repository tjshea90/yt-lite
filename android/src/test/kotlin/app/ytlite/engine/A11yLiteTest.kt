package app.ytlite.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the app leaves Compose's screen-reader work out. The numbers are AccessibilityServiceInfo's own constants (FEEDBACK_SPOKEN 1, HAPTIC 2,
 * AUDIBLE 4, VISUAL 8, GENERIC 16, BRAILLE 32, ALL_MASK -1), so this runs without a device. The launcher helper of the owner's tablet declares
 * "generic" feedback (read from its configuration file, which is in the owner's other repository); the floating phone declared generic feedback until
 * LinkMeter 0.2.214 and declares none now, so Android lists it to no other app at all.
 */
class A11yLiteTest {
    private val generic = 16
    private val visual = 8

    @Test fun two_helper_services_that_read_nothing_aloud_are_skipped() {
        assertTrue(A11yLite.skip(true, false, listOf(generic, generic)))
        assertTrue(A11yLite.skip(true, false, listOf(generic, visual or generic)))
    }

    @Test fun every_kind_of_feedback_a_screen_reader_gives_keeps_the_work() {
        for (f in listOf(1, 2, 4, 32, 1 or 2, 16 or 1, -1)) assertFalse("feedback $f", A11yLite.skip(true, false, listOf(generic, f)))
    }

    @Test fun one_reader_among_helpers_is_enough_to_keep_it() {
        assertFalse(A11yLite.skip(true, false, listOf(generic, generic, 1, generic)))
    }

    @Test fun touch_exploration_keeps_it_whatever_the_services_say() {
        assertFalse(A11yLite.skip(true, true, listOf(generic)))
        assertFalse(A11yLite.skip(true, true, emptyList()))
    }

    @Test fun the_settings_switch_off_keeps_it() {
        assertFalse(A11yLite.skip(false, false, listOf(generic)))
        assertFalse(A11yLite.skip(false, false, emptyList()))
    }

    @Test fun no_service_at_all_has_nothing_to_leave_out_and_nothing_to_bring_back() {
        assertTrue(A11yLite.skip(true, false, emptyList()))
    }

    @Test fun a_service_that_declares_no_feedback_type_is_not_a_reader() {
        // Android lists no such service to apps; if one were listed it would give no feedback at all
        assertTrue(A11yLite.skip(true, false, listOf(0)))
    }

    @Test fun the_words_say_the_same_as_the_decision() {
        assertTrue(A11yLite.words(true, false, listOf(generic, generic)).startsWith("skipped: 2 accessibility service(s)"))
        assertTrue(A11yLite.words(false, false, listOf(generic)).contains("Settings switch"))
        assertTrue(A11yLite.words(true, true, listOf(generic)).contains("touch exploration"))
        assertEquals("kept on: 1 of 3 enabled service(s) give a screen reader's feedback (speech, vibration, tones or braille)", A11yLite.words(true, false, listOf(generic, 1, generic)))
        assertTrue(A11yLite.words(true, false, emptyList()).startsWith("nothing to skip"))
    }

    @Test fun the_words_agree_with_the_decision_for_every_combination_of_two_services() {
        // 2 x 2 x 8 x 8 combinations (each service one of: none, one of the six bits, the whole mask): the decision and its words never disagree
        val kinds = listOf(0, 1, 2, 4, 8, 16, 32, -1)
        for (setting in listOf(true, false)) for (touch in listOf(true, false)) for (a in kinds) for (b in kinds) {
            val list = listOf(a, b)
            val skip = A11yLite.skip(setting, touch, list)
            val words = A11yLite.words(setting, touch, list)
            assertEquals("$setting $touch $list: $words", skip, words.startsWith("skipped") || words.startsWith("nothing to skip"))
        }
    }
}
