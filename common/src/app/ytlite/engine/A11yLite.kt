package app.ytlite.engine

/**
 * When the app may leave out Compose's screen-reader work (the part that does it is `android/.../ComposeA11y.kt`).
 *
 * Compose describes every card on the screen to the accessibility services after each change, and walks the whole tree of the screen to do it. In the
 * performance report of 1.5.0 that was in 17 to 55 % of the busy looks of the scrolling parts, on a tablet whose two accessibility services are not
 * screen readers at all (a launcher helper and a floating phone). Compose does all of it behind ONE test, read from the bytecode of Compose 1.8.3: the
 * system says "an accessibility service is on" AND the list of the enabled services, which the view keeps in a field of its own, is not empty. A helper
 * that only draws a window or presses a button therefore costs every Compose app on the tablet, and the app cannot ask Android to hide it.
 *
 * What the app can do is look at what is on: a screen reader gives its feedback by speaking, by vibrating, by tones or on a braille display (or asks
 * for touch exploration), and only that needs the screen described after every change. Services that give none of those (a helper that draws, taps
 * or watches windows) do not need it from this app; their own calls for the screen's content are answered whenever they ask, with or without the
 * work. What they do not get while it is left out is this app's events about its own cards, so a service that follows the screen's content without
 * speaking (Switch Access, Voice Access) loses that: the work is left out unless a screen reader is on, and Settings brings it back for good.
 */
object A11yLite {
    /** AccessibilityServiceInfo.FEEDBACK_SPOKEN (1) | HAPTIC (2) | AUDIBLE (4) | BRAILLE (32); GENERIC (16) and VISUAL (8) are what helpers and flashing alerts use */
    const val READER_FEEDBACK = 1 or 2 or 4 or 32

    /** the numbers are AccessibilityServiceInfo's own, so this can be tried without a device */
    fun isReader(feedbackType: Int): Boolean = feedbackType and READER_FEEDBACK != 0

    /**
     * true = leave the screen-reader work out: the person has not switched this off in Settings ([setting]), touch exploration (what a screen
     * reader turns on) is off, and none of the enabled services ([feedbackTypes], one entry per service) gives a screen reader's kind of feedback.
     * No service at all also says true: there is nothing for Compose to do then and nothing to bring back.
     */
    fun skip(setting: Boolean, touchExploration: Boolean, feedbackTypes: List<Int>): Boolean =
        setting && !touchExploration && feedbackTypes.none { isReader(it) }

    /** the same decision in words, for the performance report's head */
    fun words(setting: Boolean, touchExploration: Boolean, feedbackTypes: List<Int>): String = when {
        !setting -> "kept on by the Settings switch"
        touchExploration -> "kept on: touch exploration is on (a screen reader)"
        feedbackTypes.any { isReader(it) } -> "kept on: ${feedbackTypes.count { isReader(it) }} of ${feedbackTypes.size} enabled service(s) give a screen reader's feedback (speech, vibration, tones or braille)"
        feedbackTypes.isEmpty() -> "nothing to skip: no accessibility service is on"
        else -> "skipped: ${feedbackTypes.size} accessibility service(s) are on and none of them is a screen reader"
    }
}
