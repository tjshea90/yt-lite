package app.ytlite.android

import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import android.Manifest
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.OrientationEventListener
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.ytlite.engine.Video
import app.ytlite.engine.YouTube
import app.ytlite.ui.App
import app.ytlite.ui.Screen
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch

/** M32 F26: the largest file taken as a profile to import (a real one is far smaller: the taste lists are capped) */
private const val MAX_PROFILE = 8 shl 20

class MainActivity : ComponentActivity() {
    private val state get() = tube.state

    /** the performance test's last step waits for a finger: this is the first place a touch is seen, whatever is on top of the list (one flag read otherwise) */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) app.ytlite.ui.PerfTouch.down()
        return super.dispatchTouchEvent(ev)
    }
    private var controller: ListenableFuture<MediaController>? = null

    private var pendingSave: Pair<ByteArray, (Boolean) -> Unit>? = null
    /** M39: the same bytes in the app's private storage while the system's file picker is open; gone when it is answered, or after an hour */
    private val draft by lazy { java.io.File(filesDir, "save-draft") }
    private fun oldDraft() = System.currentTimeMillis() - draft.lastModified() !in 0..3_600_000L
    private var pendingOpen: ((String?) -> Unit)? = null
    /** the download folder: what to tell once it is picked (and, if needed, all files access is given) */
    private var pendingFolder: ((String?) -> Unit)? = null
    /** a folder picked that needs access first: answered when the user comes back from that setting */
    private var pendingAccess: Pair<android.net.Uri, (String?) -> Unit>? = null
    private var accessLeft = false
    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val done = pendingFolder ?: return@registerForActivityResult
        pendingFolder = null
        if (uri == null) return@registerForActivityResult done(null)
        val path = folderPath(uri)
        if (path != null && writable(path)) return@registerForActivityResult done(path)
        // a folder that only the media database knows (a subfolder in the Downloads place) is read once access is given
        if (path == null && !runCatching { isMediaStoreId(treeId(uri)) }.getOrDefault(false)) return@registerForActivityResult done("")
        if (Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) {
            // the downloads are written as plain files (and indexed in place, MuxIndex), which a folder outside
            // this app's own needs all files access for; Android asks for it on its settings page
            pendingAccess = uri to done
            val pkg = android.net.Uri.parse("package:$packageName")
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg)) }
                .recoverCatching { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                .onFailure { pendingAccess = null; done(path ?: "") }
        } else if (Build.VERSION.SDK_INT < 30 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingAccess = uri to done
            askWrite.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else done(path ?: "")
    }
    private val askWrite = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val (uri, done) = pendingAccess ?: return@registerForActivityResult
        pendingAccess = null
        // M32 F3: refused = no folder (it used to go on and fail later, or write where it may not)
        done(if (granted) folderPath(uri) ?: "" else null)
    }

    private fun treeId(uri: android.net.Uri): String = android.provider.DocumentsContract.getTreeDocumentId(uri)

    /** a folder picked in the system's picker as a file path (see [pickedPath]); null when there is none */
    private fun folderPath(uri: android.net.Uri): String? = runCatching {
        val env = android.os.Environment.getExternalStorageDirectory()
        pickedPath(
            uri.authority, treeId(uri), env,
            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
            android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS),
            ::mediaPath,
        )
    }.getOrNull()

    /** the file path the media database has for row [id] (the Downloads place names its folders by it); null when it can't be read */
    @Suppress("DEPRECATION") // DATA is what the Downloads provider itself reads, and the app keeps plain file access
    private fun mediaPath(id: Long): String? {
        for (table in listOf(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, android.provider.MediaStore.Files.getContentUri("external"))) {
            val path = runCatching {
                contentResolver.query(android.content.ContentUris.withAppendedId(table, id), arrayOf(android.provider.MediaStore.MediaColumns.DATA), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
            if (path != null) return path
        }
        return null
    }

    private fun writable(path: String): Boolean = runCatching {
        val d = java.io.File(path)
        if (!d.isDirectory) return@runCatching false
        // M32 F3: a name of its own (never a file someone has there)
        java.io.File.createTempFile(".ytlite-", ".tmp", d).delete()
    }.getOrDefault(false)

    fun pickFolder(done: (String?) -> Unit) {
        pendingFolder = done
        runCatching { folderPicker.launch(null) }.onFailure { pendingFolder = null; done(null) }
    }

    private val saver = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val pending = pendingSave
        pendingSave = null
        if (uri == null) { draft.delete(); pending?.second?.invoke(false); return@registerForActivityResult }
        // M39: Android may close the app behind the system's file picker (2 GB tablet): what was to be saved is then in the draft
        val bytes = pending?.first ?: draft.takeIf { it.isFile && !oldDraft() }?.let { runCatching { it.readBytes() }.getOrNull() } ?: return@registerForActivityResult
        val done = pending?.second ?: { ok -> if (ok) state.toast(app.ytlite.ui.tr("Saved")) }
        // M32 F26: written off the main thread (the opener already was)
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = runCatching { contentResolver.openOutputStream(uri)!!.use { it.write(bytes) } }.isSuccess
            draft.delete()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { done(ok) }
        }
    }
    private val opener = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val done = pendingOpen ?: return@registerForActivityResult
        pendingOpen = null
        if (uri == null) return@registerForActivityResult done(null)
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // a file over the limit comes back as "" (the caller says it is too big or empty)
            val text = runCatching { readText(uri) }.getOrElse { if (it.message == "too large") "" else null }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { done(text) }
        }
    }

    /** A picked file as text (the taste profile's backup). M32 F26: at most 8 MB (a picked film must not fill the 128 MB heap);
     *  read in 8 KB steps (readNBytes is API 33) */
    private fun readText(uri: android.net.Uri): String =
        contentResolver.openInputStream(uri)!!.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > MAX_PROFILE) throw java.io.IOException("too large")
                out.write(buf, 0, n)
            }
            out.toString("UTF-8")
        }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /**
     * Compose's content capture offers the screen's text and boxes to a system service (Android's "content capture") and, while one listens,
     * walks the whole tree of what is on screen at every change. Nothing in this app wants it. (Whether a service listens on the tablet is
     * not known; the performance report's "Screen readers" line and profile kinds say which of the two tree walkers is the busy one.)
     */
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    private fun noContentCapture() {
        androidx.compose.ui.contentcapture.ContentCaptureManager.isEnabled = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // the navigation bar clear, the app's own colour under it: no grey band behind the three buttons
        enableEdgeToEdge(navigationBarStyle = androidx.activity.SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        super.onCreate(savedInstanceState)
        SpeedUp.later(this, null) // a first install on Android 10; nothing to do once this version is compiled
        tube.platform.activity = this
        if (Build.VERSION.SDK_INT >= 31) lifecycleScope.launch {
            // the window's "go small on Home" follows what plays: a video yes, music (only sound) no
            kotlinx.coroutines.flow.combine(
                state.player.state.map { it.playing }.distinctUntilChanged(),
                androidx.compose.runtime.snapshotFlow { listOf(state.playback.video?.id, state.playback.music, state.playback.withVideo, state.casting.link != null) },
            ) { _, _ -> }.collect { if (Build.VERSION.SDK_INT >= 26) runCatching { setPictureInPictureParams(pipParams()) } }
        }
        noContentCapture()
        // the store belongs to the application: a lambda that read it through the activity would keep a destroyed activity alive in a static
        val store = state.store
        ComposeA11y.setting = { store.settings.value.skipReaderWork }
        // the value belongs to the person (switching person replaces the whole settings value without a click on the switch): look again whenever it changes
        lifecycleScope.launch { store.settings.state.map { it.skipReaderWork }.distinctUntilChanged().collect { ComposeA11y.changed() } }
        setContent {
            ComposeA11yEffect() // Compose's screen-reader work is left out while no screen reader is on (Settings can bring it back)
            // not the bottom: the pages run under the clear navigation bar and keep their own last rows above it
            Box(Modifier.fillMaxSize().let { if (state.fullscreen || state.pip) it else it.windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing.only(androidx.compose.foundation.layout.WindowInsetsSides.Top + androidx.compose.foundation.layout.WindowInsetsSides.Horizontal)) }) { App(state) }
        }
        // for the report: how long after the process was created the first picture was drawn (the listener lets go of itself at once)
        window.decorView.viewTreeObserver.addOnDrawListener(object : android.view.ViewTreeObserver.OnDrawListener {
            override fun onDraw() {
                FrameStats.firstDraw()
                window.decorView.post { window.decorView.viewTreeObserver.removeOnDrawListener(this) }
            }
        })
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                state.backPeek = 0f
                // the performance test drives the screens itself: Back ends it (and puts everything back) instead of moving a page under it
                if (state.perf.running) { state.perf.stop("Back was pressed"); return }
                if (!state.back()) moveTaskToBack(true)
            }
            // Android 14+: the page follows the back gesture before it is let go
            override fun handleOnBackStarted(e: androidx.activity.BackEventCompat) { state.backFromRight = e.swipeEdge == androidx.activity.BackEventCompat.EDGE_RIGHT }
            override fun handleOnBackProgressed(e: androidx.activity.BackEventCompat) { state.backPeek = e.progress }
            override fun handleOnBackCancelled() { state.backPeek = 0f }
        })
        // the media session service keeps playing in the background and shows the controls
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        // the media notification
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        // a recreated activity (system font or display size changed, a restore after a kill) must not open the shared link again
        if (savedInstanceState == null) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** a shared or opened YouTube link */
    private fun handle(i: Intent?) {
        val text = when (i?.action) {
            Intent.ACTION_VIEW -> i.dataString
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        } ?: return
        // only YouTube's own addresses (the ones the manifest lists) and a bare @handle: any other link shared from another app stays with it
        val hosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "music.youtube.com")
        val words = text.trim().split(Regex("\\s+"))
        val url = words.firstOrNull { w ->
            runCatching { android.net.Uri.parse(w) }.getOrNull()?.let { (it.scheme == "https" || it.scheme == "http") && it.host?.lowercase() in hosts } == true
        } ?: words.firstOrNull { it.matches(Regex("@[\\w.-]+")) } ?: return
        // handled once: a restored activity gets no second go
        setIntent(Intent())
        state.scope.launch {
            val r = runCatching { YouTube.resolve(url) }.getOrNull() ?: return@launch
            when (r.first) {
                "video" -> state.watch(Video(r.second, ""))
                "playlist" -> state.go(Screen.Playlist(r.second))
                "channel" -> state.go(Screen.Channel(r.second))
            }
        }
    }

    fun saveFile(name: String, @Suppress("UNUSED_PARAMETER") mime: String, bytes: ByteArray, done: (Boolean) -> Unit) {
        pendingSave = bytes to done
        lifecycleScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { draft.writeBytes(bytes) }.onFailure { draft.delete() } }
            runCatching { saver.launch(name) }.onFailure { pendingSave = null; draft.delete(); done(false) }
        }
    }

    fun openTextFile(done: (String?) -> Unit) {
        pendingOpen = done
        opener.launch(arrayOf("*/*"))
    }

    // Full screen the YouTube way: the button turns the screen and holds it there until the phone
    // is physically turned the same way; from then on turning the phone enters and leaves full
    // screen by itself (as long as the system's auto-rotate allows it).
    /** the status and navigation bars stay hidden outside full screen too (Settings) */
    private var immersive = false
    private var full = false
    /** the video going full screen is a tall one (a Short or a phone recording): it fills the screen upright */
    var fullPortrait = false

    fun setHideBars(on: Boolean) {
        immersive = on
        bars(!on && !full)
    }

    fun setFullscreen(on: Boolean) {
        full = on
        bars(!on && !immersive)
        // the tilt sensor only while a full-screen lock is set (it is what lets go of the lock)
        if (on && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) && tilt.canDetectOrientation()) tilt.enable() else tilt.disable()
        // tablets (this 600 px at 170 dpi one is 564 dp wide: hence 540, not 600) keep whichever way they are held when leaving full screen; phones go back upright
        val tablet = resources.configuration.smallestScreenWidthDp >= 540
        requestedOrientation = when {
            on && fullPortrait -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            on -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            tablet -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }

    private fun bars(show: Boolean) {
        val c = WindowCompat.getInsetsController(window, window.decorView)
        if (show) c.show(WindowInsetsCompat.Type.systemBars())
        else {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private val tilt by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(angle: Int) {
                if (angle == ORIENTATION_UNKNOWN) return
                val sideways = angle in 60..120 || angle in 240..300
                val upright = angle <= 30 || angle >= 330
                // with the system's auto-rotate off, letting go would snap back to the locked
                // (portrait) way and leave full screen: then the button's direction stays
                if (!autoRotate()) return
                when (requestedOrientation) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE -> if (sideways) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT -> if (upright) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }
        }
    }

    private fun autoRotate() =
        android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0) == 1

    override fun onStart() {
        super.onStart()
        // the picture is loaded again while the app is on the screen
        tube.platform.appOnScreen = true
        FrameStats.attach(window)
        // the service stops the player when the app is swiped away, but the process and the video page outlive that: load the video again where
        // it stood (paused), so the play button and the picture are not left dead (does nothing when the player is in use)
        state.playback.revive(autoplay = false)
        // opening the app again (it often stays alive in the background): the YouTube fixes, at most once a day
        state.checkForUpdates()
    }

    override fun onResume() {
        super.onResume()
        ComposeA11y.reapply() // a screen reader may have been switched on in Android's settings meanwhile
        if (full && tilt.canDetectOrientation()) tilt.enable()
        // back from the all files access setting: moving there is tried either way, and says if it can't write
        // (the activity also resumes once before the setting covers it: only after it was left)
        if (Build.VERSION.SDK_INT >= 30 && accessLeft) pendingAccess?.let { (uri, done) -> pendingAccess = null; accessLeft = false; done(folderPath(uri) ?: "") }
    }

    override fun onPause() {
        if (pendingAccess != null) accessLeft = true
        tilt.disable()
        super.onPause()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (state.pip) return
        val landscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (newConfig.smallestScreenWidthDp >= 600) return
        // Settings → Full screen when turned sideways (#58)
        if (landscape && state.store.settings.value.rotateFull && !state.fullscreen && state.current is Screen.Watch && state.playback.video != null) {
            state.fullscreen = true; bars(false)
        } else if (!landscape && state.fullscreen && !(full && fullPortrait)) {
            // M34 F9: all of full screen ends here, as when its button ends it: the tilt sensor, and a brightness set by a swipe on the video
            // (the direction is not touched: a lock set here could keep the next turn out)
            state.fullscreen = false; full = false
            tilt.disable()
            window.attributes = window.attributes.apply { screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            bars(!immersive)
        }
    }

    /** while casting, the volume keys turn the TV up and down */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        val l = state.casting.link
        if (l != null && (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP || keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)) {
            l.setVolume(l.state.value.volume + if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) 0.05f else -0.05f)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** a video on screen and playing; a song from the Music tab is only sound and keeps playing behind
     *  other apps (a black picture-in-picture window for it was no use), unless its video is shown */
    private fun watchingVideo() = state.playback.video != null && state.casting.link == null && state.player.state.value.playing &&
        (!state.playback.music || state.playback.withVideo) && pipOnLeave()

    /** only where the device has picture-in-picture at all (the Go edition has not: there Home just leaves the app) */
    private fun pipOnLeave() = state.platform.canPip

    @androidx.annotation.RequiresApi(26)
    private fun pipParams(): PictureInPictureParams {
        val b = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(watchingVideo()).setSeamlessResizeEnabled(true)
        return b.build()
    }

    /** the player's picture-in-picture button */
    fun startPip() {
        if (Build.VERSION.SDK_INT >= 26) runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // going home while a video plays: keep it in a small window
        if (watchingVideo() && Build.VERSION.SDK_INT >= 26) {
            runCatching { enterPictureInPictureMode(pipParams()) }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        state.pip = isInPictureInPictureMode
    }

    override fun onStop() {
        super.onStop()
        FrameStats.detach()
        state.perf.stop("the app left the screen")
        tube.platform.appOnScreen = false
        // a fling that was under way when the app went away never reports its end (Compose pauses its frames meanwhile): the processor is let go here
        CpuHold.scroll(false, applicationContext)
        // the resume point is kept every 15 s while a video plays: bring it up to the second before the files are written
        // the point is set in memory here; the files are written on another thread (each is swapped in whole, so a kill in the middle keeps the old one)
        Slow.time("saving the library when the app left the screen") { state.playback.saveResume() }
        val store = state.store
        Thread({ runCatching { store.flush() }; runCatching { if (draft.isFile && oldDraft()) draft.delete() } }, "flush-on-stop").apply { isDaemon = true; start() }
        // background play is off: pause when the app goes away (but not into picture-in-picture)
        // (music always keeps playing, as a music app does)
        // a Short always pauses when the app goes away, whatever Background play says: Shorts loop, so one left playing
        // would go round and round with nobody watching (and Shorts never go to picture-in-picture)
        val shorts = state.current == Screen.Shorts && state.player.state.value.videoId != state.playback.video?.id
        if (shorts || (!state.store.settings.value.backgroundPlay && !state.pip && !state.playback.music)) { state.playback.cancelUpNext(); state.platform.player.pause() }
    }

    override fun onDestroy() {
        if (tube.platform.activity === this) tube.platform.activity = null
        controller?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }
}
