package app.ytlite.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

/**
 * clickable as in YouTube's app: the card sinks a little and a soft grey shape comes up behind it (no ripple),
 * quickly in and slowly out; [onLongClick] is holding it (the card's ⋮ menu).
 *
 * Nothing runs while the card just sits in a list. It used to start three coroutines the moment it was composed (one collecting the touches,
 * one for each of the two animated values), and a coroutine started while a list is being built does its first work in the NEXT frame's
 * animation callbacks, where the performance report blamed the late frames of a fling. Now the click modifier hands every touch straight to a
 * [PressTracker] (it is the interaction source itself, nobody collects it) and an animation starts only when a finger goes down or lifts
 * ([PressFeel]). Reading the two values happens in the draw phase only, so a touch does not recompose the card either.
 */
@Composable
fun Modifier.pressable(shape: Shape = RoundedCornerShape(12.dp), onLongClick: (() -> Unit)? = null, sink: Float = 0.97f, onClick: () -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val feel = remember(scope) { PressFeel(scope) }
    feel.sinkTo = sink
    val touch = remember(feel) { PressTracker(feel::press) }
    val ink = MaterialTheme.colorScheme.onSurface
    return graphicsLayer { scaleX = feel.sink; scaleY = feel.sink }
        .drawBehind { if (feel.shade > 0f) drawOutline(shape.createOutline(size, layoutDirection, this), ink.copy(alpha = feel.shade)) }
        .combinedClickable(touch, indication = null, role = Role.Button, onLongClick = onLongClick, onClick = onClick)
}

/**
 * Whether a finger is down on a clickable, from the interactions the click modifier emits: the rule of Compose's own `collectIsPressedAsState`
 * (a press is over when its Release or Cancel arrives; two fingers count as one press until both are up), but handed over directly, as the
 * [MutableInteractionSource] itself, so no coroutine has to sit and collect them. [changed] is told only when "is anything pressed" turns over.
 * Focus, hover and drag interactions are not this card's business and are ignored.
 */
class PressTracker(private val changed: (pressed: Boolean) -> Unit) : MutableInteractionSource {
    private val down = HashSet<PressInteraction.Press>(2)

    val pressed: Boolean get() = down.isNotEmpty()

    // nobody collects this source: the click modifier is given no indication, and the card draws its own press
    override val interactions: Flow<Interaction> get() = emptyFlow()

    override suspend fun emit(interaction: Interaction) { tryEmit(interaction) }

    override fun tryEmit(interaction: Interaction): Boolean {
        val before = down.isNotEmpty()
        when (interaction) {
            is PressInteraction.Press -> down.add(interaction)
            is PressInteraction.Release -> down.remove(interaction.press)
            is PressInteraction.Cancel -> down.remove(interaction.press)
            else -> return true
        }
        val after = down.isNotEmpty()
        if (after != before) changed(after)
        return true
    }
}

/**
 * What a press looks like: [sink] is the scale (1 at rest, [sinkTo] while held) and [shade] the alpha of the shape behind (0 at rest, 0.1 held).
 * Both are state read in the draw phase. [press] starts the animations on [scope] from wherever the values are now, so a card let go of half way
 * down turns around smoothly; a new press cancels the one before it.
 */
@Stable
class PressFeel(private val scope: CoroutineScope) {
    /** how far a press sinks it: a card a little, a button deeper */
    var sinkTo = 0.97f
    var sink by mutableFloatStateOf(1f)
        private set
    var shade by mutableFloatStateOf(0f)
        private set
    private var sinking: Job? = null
    private var shading: Job? = null

    fun press(down: Boolean) {
        sinking?.cancel()
        shading?.cancel()
        val to = sinkTo
        // let go: a button springs back (the web's buttons), a card settles
        val sinkSpec: AnimationSpec<Float> =
            if (down) tween(Motion.SHORT, easing = Motion.standard)
            else if (to < 0.96f) spring(0.5f, Spring.StiffnessMedium)
            else tween(Motion.MEDIUM, easing = Motion.standard)
        sinking = scope.launch { animate(sink, if (down) to else 1f, animationSpec = sinkSpec) { v, _ -> sink = v } }
        shading = scope.launch {
            animate(shade, if (down) 0.1f else 0f, animationSpec = tween(if (down) 90 else Motion.LONG, easing = Motion.standard)) { v, _ -> shade = v }
        }
    }
}
