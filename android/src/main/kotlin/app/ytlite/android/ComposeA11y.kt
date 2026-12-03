package app.ytlite.android

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import app.ytlite.engine.A11yLite
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Leaves Compose's screen-reader work out while no screen reader is on ([A11yLite] decides; Settings can switch it off).
 *
 * What was read from Compose 1.8.3's bytecode (`AndroidComposeViewAccessibilityDelegateCompat`): the view's delegate does all of its accessibility
 * work (the change checks after every layout and semantics change, the events, the whole-tree walk behind them) only while
 * `isEnabled$ui_release()` is true, which is `AccessibilityManager.isEnabled && enabledServices.isNotEmpty()`, and `enabledServices` is a plain
 * field of the delegate, filled from `getEnabledAccessibilityServiceList(-1)` when the delegate is made and again by two state listeners. On the
 * tablet that costs a third of the UI thread while scrolling because the owner's two helper services are on, although neither reads the screen
 * aloud. This puts a list of its own, empty, in that field (so the delegate behaves as when no service is on at all), puts it back as soon as a
 * screen reader shows up, and does nothing at all where the two fields are not what this code expects (a Compose update: a test pins them, and
 * [status] says so in the report). Services that ask the window for its content are still answered: the node provider is not behind that test.
 * Everything here runs on the main thread except [status].
 */
object ComposeA11y {
    private const val VIEW = "androidx.compose.ui.platform.AndroidComposeView"
    private const val DELEGATE = "androidx.compose.ui.platform.AndroidComposeViewAccessibilityDelegateCompat"

    /** Settings: whether the work is to be left out when no screen reader is on; the activity says, true until it does */
    @Volatile var setting: () -> Boolean = { true }

    /** the delegate's list while the work is left out; compared by identity, so that only a list this code put there is ever taken out again */
    private val EMPTY: List<AccessibilityServiceInfo> = java.util.Collections.unmodifiableList(ArrayList<AccessibilityServiceInfo>(0))

    /** the three members of Compose that are used: the view's delegate, the delegate's list, and (for the report and a nudge) two methods */
    internal class Hooks(val delegateOfView: Field, val services: Field, val enabled: Method?, val nudge: Method?)

    /** looks the members up; throws what is wrong. Separate from the cache so that a unit test can run it against the Compose jar. */
    internal fun find(loader: ClassLoader): Hooks {
        val view = Class.forName(VIEW, false, loader)
        val delegate = Class.forName(DELEGATE, false, loader)
        val d = view.getDeclaredField("composeAccessibilityDelegate")
        require(d.type == delegate) { "the view's accessibility delegate is a ${d.type.name}" }
        val s = delegate.getDeclaredField("enabledServices")
        require(s.type == java.util.List::class.java) { "the delegate's service list is a ${s.type.name}" }
        require(!java.lang.reflect.Modifier.isFinal(s.modifiers)) { "the delegate's service list is final" }
        d.isAccessible = true
        s.isAccessible = true
        val enabled = runCatching { delegate.getDeclaredMethod("isEnabled\$ui_release").also { it.isAccessible = true } }.getOrNull()
        val nudge = runCatching { delegate.getDeclaredMethod("onSemanticsChange\$ui_release").also { it.isAccessible = true } }.getOrNull()
        return Hooks(d, s, enabled, nudge)
    }

    @Volatile private var looked = false
    @Volatile private var hooks: Hooks? = null
    @Volatile private var whyNot: String? = null

    private fun hooks(): Hooks? {
        if (!looked) {
            looked = true
            try { hooks = find(ComposeA11y::class.java.classLoader!!) } catch (e: Throwable) { whyNot = (e.javaClass.simpleName + ": " + (e.message ?: "")).take(160) }
        }
        return hooks
    }

    private val views = CopyOnWriteArrayList<WeakReference<View>>()
    /** lazy: the object is also loaded by a unit test (ComposeA11yTest), where the Android classes are stubs that throw */
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var listening = false

    private val stateListener = AccessibilityManager.AccessibilityStateChangeListener { main.post { reapply() } }
    private val touchListener = AccessibilityManager.TouchExplorationStateChangeListener { main.post { reapply() } }

    /** what Android says now and what the decision is */
    private class Seen(val skip: Boolean, val real: List<AccessibilityServiceInfo>, val words: String)

    private fun read(c: Context): Seen? {
        val am = c.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return null
        val real = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val types = real.map { it.feedbackType }
        val on = setting()
        val touch = am.isTouchExplorationEnabled
        return Seen(A11yLite.skip(on, touch, types), real, A11yLite.words(on, touch, types))
    }

    /** a Compose window (the view that owns the screen tree) is on screen: look after its delegate from now on */
    fun attach(view: View) {
        if (views.none { it.get() === view }) views.add(WeakReference(view))
        listen(view.context)
        apply(view, read(view.context))
    }

    fun detach(view: View) {
        views.removeAll { val v = it.get(); v == null || v === view }
    }

    /**
     * Asked again: the Settings switch moved, the activity came back to the front (a screen reader is switched on in Android's settings, which
     * is outside the app), or Android said that accessibility or touch exploration changed (Compose's own listeners put the real list back
     * first, then this runs: it is posted behind them).
     */
    fun reapply() {
        val live = views.mapNotNull { it.get() }
        views.removeAll { it.get() == null }
        if (live.isEmpty()) return
        val seen = read(live[0].context)
        for (v in live) apply(v, seen)
    }

    /** the Settings switch moved: looked at again once the new value is stored (from any thread) */
    fun changed() { main.post { reapply() } }

    private fun listen(c: Context) {
        if (listening) return
        val am = c.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return
        listening = true
        runCatching { am.addAccessibilityStateChangeListener(stateListener) }
        runCatching { am.addTouchExplorationStateChangeListener(touchListener) }
    }

    private fun apply(view: View, seen: Seen?) {
        val h = hooks() ?: return
        if (seen == null) return
        runCatching {
            val d = h.delegateOfView.get(view) ?: return
            val now = h.services.get(d)
            if (seen.skip) {
                if (now !== EMPTY) h.services.set(d, EMPTY)
            } else if (now === EMPTY) {
                h.services.set(d, seen.real)   // a screen reader (or the switch): the delegate works again, and looks at the screen once
                runCatching { h.nudge?.invoke(d) }
            }
        }
    }

    /** one line for the report's head: what this did to the main window, read back from Compose itself */
    fun status(c: Context): String {
        val h = hooks() ?: return "Compose's screen-reader work: the app could not reach it (${whyNot ?: "no reason"}), so Compose does it as usual."
        val seen = runCatching { read(c) }.getOrNull()
        val view = views.firstNotNullOfOrNull { it.get() } ?: return "Compose's screen-reader work: no window is looked after yet."
        val on = runCatching { h.enabled?.invoke(h.delegateOfView.get(view)) as? Boolean }.getOrNull()
        val now = when (on) { true -> "ON in the main window"; false -> "OFF in the main window"; null -> "state not readable" }
        return "Compose's screen-reader work: $now (" + (seen?.words ?: "services not readable") + ")."
    }
}

/** told from inside the content of a window: the Compose view that owns it is looked after while it is on screen */
@Composable
fun ComposeA11yEffect() {
    val view = LocalView.current
    DisposableEffect(view) {
        ComposeA11y.attach(view)
        onDispose { ComposeA11y.detach(view) }
    }
}
