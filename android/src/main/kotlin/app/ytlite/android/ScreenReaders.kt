package app.ytlite.android

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager
import android.view.autofill.AutofillManager
import android.view.contentcapture.ContentCaptureManager

/**
 * What can make Compose walk the whole tree of what is on the screen at every change, for the head of the performance test's report: an
 * accessibility service that is switched on (TalkBack, Select to Speak, a switch or voice control, a screen-time or "assistive touch" app...),
 * Android's content capture, autofill. The first report's profile showed that walk using 15 to 19 % of the UI thread, and the only two callers
 * of it in the library are the accessibility bridge and the content capture bridge, so which one is on is the first thing to know.
 * Only names of services (their package and class) are read; nothing about what they do. Best effort: what cannot be read is said so.
 * Asked of the ACTIVITY's context where there is one: autofill and content capture are per window (an Application's manager has no client and
 * no session: autofill then always says off, and content capture says on whenever the system offers the app a service at all).
 */
object ScreenReaders {
    fun line(c: Context): String {
        val parts = ArrayList<String>(3)
        parts += runCatching { accessibility(c) }.getOrElse { "accessibility could not be read" }
        parts += runCatching { contentCapture(c) }.getOrElse { "content capture could not be read" }
        parts += runCatching { autofill(c) }.getOrElse { "autofill could not be read" }
        val head = "Screen readers (what makes the app walk the whole screen tree at every change): " + parts.joinToString("; ") + "."
        val detail = runCatching { details(c) }.getOrDefault("")
        // what the app did about it (ComposeA11y): without this line the head would say the work is on when the app has left it out
        val skipped = runCatching { ComposeA11y.status(c) }.getOrDefault("")
        return listOf(head, detail, skipped).filter { it.isNotEmpty() }.joinToString("\n")
    }

    /** what each enabled service asked Android for: the report of 1.5.0 knew only that two were on, not what they were reading */
    private fun details(c: Context): String {
        val am = c.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return ""
        val list = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        if (list.isEmpty()) return ""
        return "What those services asked Android for: " + list.joinToString("; ") {
            service(it.id.orEmpty().take(100), it.feedbackType, it.eventTypes, it.capabilities, it.flags, it.packageNames?.toList(), c.packageName)
        } + "."
    }

    /** one service as a phrase; the numbers are AccessibilityServiceInfo's and AccessibilityEvent's own constants (spelled out so that it can be tried without a device) */
    internal fun service(id: String, feedback: Int, events: Int, capabilities: Int, flags: Int, packages: List<String>?, ours: String): String {
        val kinds = listOf(1 to "spoken", 2 to "haptic", 4 to "audible", 8 to "visual", 16 to "generic", 32 to "braille").filter { feedback and it.first != 0 }.map { it.second }
        val seen = when {
            events == -1 -> "all event types"
            else -> Integer.bitCount(events).toString() + " event type(s)" + (if (events and 2048 != 0) " (screen content changes" + (if (events and 4096 != 0) " and scrolls)" else ")") else if (events and 4096 != 0) " (scrolls)" else "")
        }
        fun yn(b: Boolean) = if (b) "yes" else "no"
        val apps = when {
            packages.isNullOrEmpty() -> "all apps"
            ours in packages -> "${packages.size} named app(s), this one among them"
            else -> "${packages.size} named app(s), not this one"
        }
        return "$id (feedback: ${kinds.joinToString("/").ifEmpty { "none" }}; events: $seen; may read the window's content: ${yn(capabilities and 1 != 0)}; " +
            "asks for views marked not important too: ${yn(flags and 2 != 0)}; follows the other windows: ${yn(flags and 64 != 0)}; " +
            "touch exploration: ${yn(flags and 4 != 0)}; for: $apps)"
    }

    private fun accessibility(c: Context): String {
        val am = c.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return "accessibility not available"
        val names = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).mapNotNull { it.id?.take(100) }
        return "accessibility " + (if (am.isEnabled) "ON" else "off") + ", touch exploration " + (if (am.isTouchExplorationEnabled) "ON" else "off") +
            ", " + (if (names.isEmpty()) "no service switched on" else "${names.size} service(s) switched on: " + names.joinToString(", "))
    }

    private fun contentCapture(c: Context): String {
        // no manager for a context = the system offers this app no content-capture service (none installed, the package not allowed, or the user said no)
        val cc = c.getSystemService(ContentCaptureManager::class.java) ?: return "content capture: not offered to this app"
        return "content capture " + (if (cc.isContentCaptureEnabled) "ON (a service listens to this app; the app switched Compose's side of it off at start)" else "off")
    }

    private fun autofill(c: Context): String {
        val af = c.getSystemService(AutofillManager::class.java) ?: return "autofill not available"
        return "autofill " + (if (af.isEnabled) "ON" else "off")
    }
}
