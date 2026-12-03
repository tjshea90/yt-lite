package app.ytlite.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import app.ytlite.data.Library
import app.ytlite.data.Settings
import app.ytlite.data.Taste

/**
 * What every video card needs from the app's stores, collected ONCE where the page is built instead of by each card: a card used to start three
 * or four collectors of its own (a coroutine and a state object each, composed while the list measures, on four small cores). The cards read it
 * through [LocalCards]; where nobody provides it (null) they collect for themselves as before. A card reads only what it needs, so it is
 * recomposed for that and not for every change of a store: [hidden] and [hideWatched] change rarely, [resumePoint] is read only when "Hide
 * watched videos" is on (the position of a playing video is saved every few seconds).
 */
@Stable
class CardData(
    taste: State<Taste>,
    settings: State<Settings>,
    private val lib: State<Library>,
    private val avatars: State<Map<String, String>>,
    app: AppState,
) {
    /** the videos "Not interested" hid, as a set (a card asks it once per recomposition) */
    val hidden: State<Set<String>> = derivedStateOf { taste.value.hiddenVideos.toSet() }
    val hideWatched: State<Boolean> = derivedStateOf { settings.value.hideWatched }
    /** the page in front is one of the person's own lists (Watch later, a playlist, history, downloads): nothing is hidden there */
    val own: State<Boolean> = derivedStateOf { app.ownList() }

    fun resumePoint(id: String): List<Long>? = lib.value.pos[id]
    /** a channel's picture the app has asked for and kept (null: not yet) */
    fun avatar(channelId: String): String? = avatars.value[channelId]
}

val LocalCards = staticCompositionLocalOf<CardData?> { null }

@Composable
fun rememberCardData(app: AppState): CardData {
    val taste = app.store.taste.state.collectAsState()
    val settings = app.store.settings.state.collectAsState()
    val lib = app.store.lib.state.collectAsState()
    val avatars = app.store.avatars.state.collectAsState()
    return remember(app) { CardData(taste, settings, lib, avatars, app) }
}
