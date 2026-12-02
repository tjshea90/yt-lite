package app.tubehaus.android

import app.tubehaus.engine.Account
import coil3.request.allowHardware
import app.tubehaus.cast.Lan as NearLan
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import android.app.UiModeManager
import android.content.res.Configuration
import android.content.pm.PackageManager
import app.tubehaus.engine.Cipher
import app.tubehaus.engine.SolverChain
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.Settings
import android.view.WindowManager
import app.tubehaus.data.Store
import app.tubehaus.ui.AppState
import app.tubehaus.ui.Platform
import app.tubehaus.ui.VideoPlayer
import app.tubehaus.ui.Caster
import app.tubehaus.cast.GoogleCast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import okio.Path
import okio.Path.Companion.toOkioPath
import kotlin.math.roundToInt

class TubeApp : Application() {
    lateinit var platform: AndroidPlatform
        private set
    val state: AppState by lazy { AppState(platform, Store(platform.dataDir)) }

    override fun onCreate() {
        super.onCreate()
        platform = AndroidPlatform(this)
    }

    /** 2 GB tablet: hand memory back as soon as the system asks (decoded images are the biggest thing that can be dropped) */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            runCatching { coil3.SingletonImageLoader.get(this).memoryCache?.clear() }
            Cipher.solver?.trim()
        }
    }
}

val Context.tube: TubeApp get() = applicationContext as TubeApp

class AndroidPlatform(private val app: Application) : Platform {
    override val name = "android"
    override fun readableImage(b: coil3.request.ImageRequest.Builder) = b.allowHardware(false)

    // the TV client's locked links (the account's token plays through it; kids' videos...): opened by yt-dlp's solver, in a hidden WebView where
    // the system's is modern enough, in QuickJS (inside the app) where it is not or fails.
    // tubehaus-go: no SABR here (upstream's 10 MB JavaScript front door): Sabr.host stays null, so Sabr.available is false and every
    // SABR branch of YouTube.kt is skipped; the player clients and the TV client (with the account's token) do the work.
    init {
        Cipher.solver = SolverChain {
            // the solver's script needs Chrome/WebView 93 (?. ?? ||= Object.hasOwn): a tablet with no Play Store keeps the WebView it shipped with
            buildList { if (webViewMajor() >= 93) add(WebSolver(app)); add(QuickSolver(app)) }
        }
        // the YouTube account's tokens: encrypted with a key in the Android Keystore, in the app's private files
        Account.attach(Vault(File(app.filesDir, "account.bin")))
    }

    private fun webViewMajor(): Int =
        runCatching { android.webkit.WebView.getCurrentWebViewPackage()?.versionName?.substringBefore('.')?.toIntOrNull() }.getOrNull() ?: 0

    override val dataDir: Path = File(app.filesDir, "tubehaus").toOkioPath()
    override val cacheDir: Path = app.cacheDir.toOkioPath()
    /** the Downloads page's Change opens Android's folder picker (an SD card too) */
    override val canChooseDownloads: Boolean get() = !isTv
    override fun pickFolder(start: String, done: (String?) -> Unit) { activity?.pickFolder(done) ?: done(null) }
    /** a TV says so by its UI mode (Android TV, Google TV) or the leanback feature */
    private val isTv: Boolean by lazy {
        (app.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            app.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }
    override val weak: Boolean by lazy {
        val am = app.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        // TV sticks with 1.5 to 2 GB (Chromecast HD, Fire TV Stick 4K Max) may give an app a large heap and still
        // have a slow GPU: count them as small too (#142)
        val total = runCatching { android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem }.getOrDefault(0L)
        Runtime.getRuntime().maxMemory() <= 300L * 1024 * 1024 || am.isLowRamDevice ||
            (isTv && total in 1L..(2560L * 1024 * 1024))
    }
    // Settings → TV mode can force it either way (a TV box that doesn't say it is one)
    override val tv: Boolean
        get() = when (runCatching { (app as TubeApp).state.store.settings.value.tvMode }.getOrDefault(0)) {
            1 -> true
            2 -> false
            else -> isTv
        }
    // a TV has a remote, not a touch screen: it gets the wide layout and the keyboard player
    override val touch: Boolean get() = !tv
    private val playerLazy = lazy {
        AndroidPlayer.longBuffer = runCatching { (app as TubeApp).state.store.settings.value.longBuffer }.getOrDefault(false)
        AndroidPlayer(app).also { it.onScreen(appOnScreen) }
    }
    val androidPlayer by playerLazy
    /** the app is on the phone's screen (#129: the picture with Android Auto connected); never makes the player itself */
    var appOnScreen = true
        set(v) { field = v; if (playerLazy.isInitialized()) androidPlayer.onScreen(v) }
    override val player: VideoPlayer get() = androidPlayer

    /** lets multicast packets in while looking for Cast devices (Android drops them otherwise) */
    private val multicastLock by lazy {
        (app.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
            .createMulticastLock("tubehaus-cast").apply { setReferenceCounted(false) }
    }
    override val caster: Caster by lazy {
        GoogleCast(
            CoroutineScope(SupervisorJob() + Dispatchers.Main),
            awake = { d -> CastService.set(app, d) },
            multicast = { on -> runCatching { if (on) multicastLock.acquire() else multicastLock.release() } },
        )
    }

    /** nearby devices: lets the other devices' hellos in, as for Cast */
    private val nearLock by lazy {
        (app.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
            .createMulticastLock("tubehaus-near").apply { setReferenceCounted(false) }
    }
    override val nearby: app.tubehaus.ui.Nearby by lazy {
        NearLan { on -> runCatching { if (on) nearLock.acquire() else nearLock.release() } }
    }

    /** set by the activity: runs file pickers and full screen, which need an Activity */
    var activity: MainActivity? = null

    override fun share(title: String, url: String): Boolean {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, url)
        val chooser = Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { app.startActivity(chooser); true } catch (e: ActivityNotFoundException) { false }
    }

    override fun openExternal(url: String) {
        try {
            app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {}
    }

    override fun saveFile(name: String, mime: String, bytes: ByteArray, done: (Boolean) -> Unit) {
        activity?.saveFile(name, mime, bytes, done) ?: done(false)
    }

    override fun openTextFile(done: (String?) -> Unit) {
        activity?.openTextFile(done) ?: done(null)
    }

    override fun openTextFiles(done: (List<Pair<String, String>>) -> Unit) {
        activity?.openTextFiles(done) ?: done(emptyList())
    }

    override fun setImmersive(on: Boolean) {
        activity?.setHideBars(on)
    }

    override val canPip: Boolean
        get() = !tv && android.os.Build.VERSION.SDK_INT >= 26 &&
            app.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
    override fun startPip() { activity?.startPip() }

    /** the Screenshot button: into Pictures/TubeHaus with MediaStore (no permission needed on Android 10+), and the clipboard */
    override fun saveScreenshot(png: String, name: String): String? = runCatching {
        if (Build.VERSION.SDK_INT < 29) return null
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/TubeHaus")
        }
        val r = app.contentResolver
        val uri = r.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        r.openOutputStream(uri)?.use { out -> java.io.File(png).inputStream().use { it.copyTo(out) } } ?: return null
        java.io.File(png).delete()
        runCatching {
            val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newUri(r, name, uri))
        }
        uri.toString()
    }.getOrNull()
    override fun openScreenshot(at: String) {
        runCatching {
            app.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(at), "image/png")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }
    override val screenshotOpen: String get() = "Open"
    override val linkSettings: Boolean get() = !tv && android.os.Build.VERSION.SDK_INT >= 31
    override fun openLinkSettings() {
        runCatching {
            app.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS,
                android.net.Uri.parse("package:" + app.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun fullscreenPortrait(portrait: Boolean) { activity?.fullPortrait = portrait }

    override fun setFullscreen(on: Boolean) {
        activity?.setFullscreen(on)
        // brightness set by the gesture lasts while in full screen; out of it the system's applies again
        if (!on) activity?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE } }
    }

    private val audio by lazy { app.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    /** this window's brightness; until the gesture sets one it follows the system setting */
    private val haptics by lazy { Haptics(app) }
    override fun vibrate(type: androidx.compose.ui.hapticfeedback.HapticFeedbackType) = haptics.play(type)

    override fun brightness(): Float? {
        val w = activity?.window ?: return null
        val own = w.attributes.screenBrightness
        if (own >= 0) return own
        return runCatching { Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)
    }

    override fun setBrightness(v: Float) {
        val w = activity?.window ?: return
        w.attributes = w.attributes.apply { screenBrightness = v.coerceIn(0.01f, 1f) }
    }

    override fun mediaVolume(): Float {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
    }

    override fun setMediaVolume(v: Float) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (v.coerceIn(0f, 1f) * max).roundToInt(), 0)
    }

    override fun wallpaperColors(dark: Boolean): ColorScheme? =
        if (Build.VERSION.SDK_INT < 31) null else if (dark) dynamicDarkColorScheme(app) else dynamicLightColorScheme(app)

    /** YTDLnis and Seal take a shared link and download it; the first one installed gets it */
    override fun externalDownload(url: String): Boolean {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
        val pm = app.packageManager
        for (pkg in listOf("com.deniscerri.ytdl", "com.junkfood.seal", "com.junkfood.seal.foss")) {
            val target = Intent(send).setPackage(pkg)
            if (pm.queryIntentActivities(target, 0).isEmpty()) continue
            return try { app.startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: ActivityNotFoundException) { false }
        }
        return false
    }

    override fun metered(): Boolean =
        (app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered

    /** what the engine needs to know about this device when playback goes wrong: no personal data */
    override fun diagnostics(): String = runCatching {
        val sb = StringBuilder()
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(", Android ").append(Build.VERSION.RELEASE)
            .append(" (API ").append(Build.VERSION.SDK_INT).append("), ABI ").append(Build.SUPPORTED_ABIS.joinToString("/")).append('\n')
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        sb.append("RAM: ").append(mi.totalMem shr 20).append(" MB total, ").append(mi.availMem shr 20).append(" MB free; app heap limit ")
            .append(Runtime.getRuntime().maxMemory() shr 20).append(" MB; low-RAM device: ").append(am.isLowRamDevice).append('\n')
        val wv = runCatching { android.webkit.WebView.getCurrentWebViewPackage() }.getOrNull()
        sb.append("WebView: ").append(if (wv != null) wv.packageName + " " + wv.versionName else "none").append('\n')
        val dm = app.resources.displayMetrics
        sb.append("Screen: ").append(dm.widthPixels).append('x').append(dm.heightPixels).append(" at ").append(dm.densityDpi).append(" dpi\n")
        val decoders = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
        for ((label, type) in listOf("H.264" to "video/avc", "VP9" to "video/x-vnd.on2.vp9", "AV1" to "video/av01", "HEVC" to "video/hevc")) {
            val of = decoders.filter { c -> c.supportedTypes.any { it.equals(type, true) } }
            sb.append(label).append(" decoders: ")
            if (of.isEmpty()) sb.append("none")
            else sb.append(of.joinToString("; ") { c ->
                val v = runCatching { c.getCapabilitiesForType(type).videoCapabilities }.getOrNull()
                val p1080 = v != null && runCatching { v.areSizeAndRateSupported(1920, 1080, 30.0) }.getOrDefault(false)
                (if (c.isHardwareAccelerated) "hw " else "sw ") + c.name + (if (p1080) " 1080p30" else " below 1080p30")
            })
            sb.append('\n')
        }
        sb.toString()
    }.getOrDefault("")
}
