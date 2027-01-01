package app.ytlite.android

import app.ytlite.engine.Account
import coil3.request.allowHardware
import coil3.request.allowRgb565
import coil3.request.crossfade
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import android.content.pm.PackageManager
import app.ytlite.engine.Cipher
import app.ytlite.engine.Net
import app.ytlite.engine.SolverChain
import app.ytlite.ui.Caches
import app.ytlite.ui.DownloadLog
import app.ytlite.ui.Infos
import app.ytlite.ui.Streams
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.Settings
import android.view.WindowManager
import app.ytlite.data.Store
import app.ytlite.ui.AppState
import app.ytlite.ui.DeviceNow
import app.ytlite.ui.Platform
import app.ytlite.ui.VideoPlayer
import app.ytlite.ui.Caster
import app.ytlite.cast.GoogleCast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import java.io.File
import okio.Path
import okio.Path.Companion.toOkioPath
import kotlin.math.roundToInt

class TubeApp : Application(), coil3.SingletonImageLoader.Factory {
    @Volatile private var loaderMade = false
    lateinit var platform: AndroidPlatform
        private set
    // M32 F34: the store (it reads the eight JSON files in its constructor) is warmed on a thread of its own; the main thread then only waits for what is left
    private val store by lazy { Store(platform.dataDir) }
    val state: AppState by lazy { AppState(platform, store) }

    override fun onCreate() {
        super.onCreate()
        platform = AndroidPlatform(this)
        CrashTrail.install(this)
        // the one HTTP client (building it reads the system's certificate store) is made here, beside the start-up, not by whoever asks first on the main thread
        Thread({ runCatching { Net.client } }, "net-warm").apply { isDaemon = true }.start()
        Thread({ runCatching { store } }, "store-warm").apply { isDaemon = true }.start()
    }

    /** the picture loader, tuned for this device; Coil asks for it on first use (never made just to be cleared: see onTrimMemory) */
    override fun newImageLoader(context: coil3.PlatformContext): coil3.ImageLoader {
        loaderMade = true
        return platform.tuneImages(coil3.ImageLoader.Builder(context))
            .components { app.ytlite.engine.Sys.imageNetwork(this) }
            .diskCache { coil3.disk.DiskCache.Builder().directory(platform.cacheDir / "images").maxSizeBytes((if (platform.weak) 64L else 150L) shl 20).build() }
            // a small TV stick: a smaller picture memory and no fades, so scrolling a row doesn't stall
            .memoryCache { coil3.memory.MemoryCache.Builder().maxSizePercent(context, if (platform.weak) 0.12 else 0.25).build() }
            .crossfade(!platform.weak)
            // a thumbnail has no transparency: 2 bytes a pixel instead of 4 where memory is short
            .allowRgb565(platform.weak)
            .build()
    }

    /** 2 GB tablet: hand memory back as soon as the system asks (decoded images are the biggest thing that can be dropped) */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // M28: the levels are not a scale. 20 (UI_HIDDEN) only says the app left the screen (every Home press): then
        // only the pictures go, which nobody sees now. The JavaScript solver (seconds to read the player script
        // again on this chip) goes only when memory really runs short: 10 and 15 while running, 60 and up in the
        // background. 40 (just in the background list) lets the cheap things go and keeps the solver.
        val cb = android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        val short = level in cb..android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE
        if (level >= cb) {
            if (loaderMade) runCatching { coil3.SingletonImageLoader.get(this).memoryCache?.clear() }
        }
        if (short) Cipher.solver?.trim()
        if (short || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            // what was asked for ahead of time (the next video's links and page: up to 12 and 30 of them) is asked again when it is wanted
            Streams.clear(); Infos.clear(); app.ytlite.ui.FirstComments.clear()
            Caches.trimAll()
        }
    }
}

val Context.tube: TubeApp get() = applicationContext as TubeApp

class AndroidPlatform(private val app: Application) : Platform {
    override val name = "android"
    override val version: String by lazy { runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "" }
    override fun readableImage(b: coil3.request.ImageRequest.Builder) = b.allowHardware(false)

    /**
     * Pictures are decoded on two threads of the lowest ordinary priority (the background group, which the scheduler gives little of the
     * processor while anything else wants it). Coil's own choice is up to four at normal priority, which on four small cores compete with the
     * UI and render threads while a list is flung: a thumbnail may arrive a moment later, a frame does not.
     */
    private val decoders by lazy {
        java.util.concurrent.ThreadPoolExecutor(2, 2, 20, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue()) { r ->
            Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "image-decode")
        }.apply { allowCoreThreadTimeOut(true) }.asCoroutineDispatcher()
    }
    override fun tuneImages(b: coil3.ImageLoader.Builder) = b.decoderCoroutineContext(decoders)

    // the TV client's locked links (the account's token plays through it; kids' videos...): opened by yt-dlp's solver, in a hidden WebView where
    // the system's is modern enough, in QuickJS (inside the app) where it is not or fails.
    // no SABR (upstream's 10 MB JavaScript front door): the player clients and the TV client (with the account's token) do the work.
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

    override val dataDir: Path = File(app.filesDir, "ytlite").toOkioPath()
    override val cacheDir: Path = app.cacheDir.toOkioPath()
    /** the Downloads page's Change opens Android's folder picker (an SD card too) */
    override fun pickFolder(start: String, done: (String?) -> Unit) { activity?.pickFolder(done) ?: done(null) }
    /** Android/data/<this app>/files: beside Downloads and Movies on the tablet's shared storage, and nobody's folder to look in */
    override val workDir: Path? get() = runCatching { app.getExternalFilesDir("unfinished") }.getOrNull()?.toOkioPath()

    private val awake = java.util.concurrent.atomic.AtomicInteger()
    @Suppress("DEPRECATION") // (as in CastService: the newer low-latency lock works only while the app is on the screen)
    private val awakeWifi by lazy {
        (app.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
            .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ytlite:download").apply { setReferenceCounted(false) }
    }
    private val awakeCpu by lazy {
        (app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "ytlite:download").apply { setReferenceCounted(false) }
    }
    override fun keepAwake(on: Boolean) {
        val n = if (on) awake.incrementAndGet() else awake.decrementAndGet()
        // (the limit is only a net under it: a download lets go when it ends)
        if (on && n == 1) { runCatching { awakeWifi.acquire() }; runCatching { awakeCpu.acquire(3 * 3600_000L) } }
        if (!on && n == 0) { runCatching { awakeWifi.release() }; runCatching { awakeCpu.release() } }
    }

    override fun filesChanged(paths: List<String>) {
        val shared = paths.filter { it.startsWith("/storage/") }.ifEmpty { return }
        runCatching { android.media.MediaScannerConnection.scanFile(app, shared.toTypedArray(), null, null) }
    }

    /** a small-memory device (the 2 GB Go tablet): lighter pictures, fewer animations, H.264 first */
    override val weak: Boolean by lazy {
        val am = app.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        Runtime.getRuntime().maxMemory() <= 300L * 1024 * 1024 || am.isLowRamDevice
    }
    /** what Android itself says: a Go device (the scroll boost's default) */
    override val lowRam: Boolean by lazy {
        (app.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).isLowRamDevice
    }
    private val playerLazy = lazy {
        // the own renderer (GlPicture.kt) leaves a marker file while it starts and draws its first picture: still there = the app stopped for good in the graphics driver, so it stays off
        // a first find switches it off for this run only (a low-memory kill or a swipe away in that moment looks the same as a driver crash); a second one in a row switches the setting off for good
        var offThisRun = false
        runCatching {
            val strike = java.io.File(app.filesDir, GlPicture.STRIKE)
            if (GlPicture.crashedBefore(app.filesDir)) {
                if (strike.exists()) {
                    GlPicture.crashNote = "the app stopped twice in a row while the own renderer was starting or drawing its first picture: switched off in Settings"
                    (app as TubeApp).state.store.settings.update { it.copy(glPicture = false) }
                    strike.delete()
                } else {
                    GlPicture.crashNote = "the app stopped while the own renderer was starting or drawing its first picture on the last run: off for this run; a second time in a row switches the setting off"
                    strike.createNewFile()
                    offThisRun = true
                }
            }
            // M32 F16: no "else strike.delete()": a run with the renderer off (no marker) used to forget the strike, so crash and off runs alternated;
            // GlPicture deletes the strike when it has drawn a first picture
        }
        runCatching { (app as TubeApp).state.store.settings.value.let { AndroidPlayer.longBuffer = it.longBuffer; AndroidPlayer.glPicture = it.glPicture && !offThisRun; AndroidPlayer.glOffThisRun = offThisRun } }
        AndroidPlayer(app).also { it.onScreen(appOnScreen) }
    }
    val androidPlayer by playerLazy
    /** the app is on the screen (off it, only the sound is loaded); never makes the player itself */
    override var appOnScreen = true
        set(v) { field = v; if (playerLazy.isInitialized()) androidPlayer.onScreen(v) }
    override val player: VideoPlayer get() = androidPlayer

    /** lets multicast packets in while looking for Cast devices (Android drops them otherwise) */
    private val multicastLock by lazy {
        (app.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
            .createMulticastLock("ytlite-cast").apply { setReferenceCounted(false) }
    }
    override val caster: Caster by lazy {
        GoogleCast(
            CoroutineScope(SupervisorJob() + Dispatchers.Main),
            awake = { d -> CastService.set(app, d) },
            multicast = { on -> runCatching { if (on) multicastLock.acquire() else multicastLock.release() } },
        )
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

    override fun setImmersive(on: Boolean) {
        activity?.setHideBars(on)
    }

    override val canPip: Boolean
        get() = android.os.Build.VERSION.SDK_INT >= 26 &&
            app.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
    override fun startPip() { activity?.startPip() }

    /** the Screenshot button: into Pictures/YT Lite with MediaStore (no permission needed on Android 10+), and the clipboard */
    override fun saveScreenshot(png: String, name: String, clip: Boolean, sub: String): String? = runCatching {
        if (Build.VERSION.SDK_INT < 29) return null
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/YT Lite" + if (sub.isNotEmpty()) "/$sub" else "")
        }
        val r = app.contentResolver
        val uri = keepPicture(
            java.io.File(png),
            insert = { r.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) },
            copy = { uri, from -> r.openOutputStream(uri)?.use { out -> from.inputStream().use { it.copyTo(out) } } != null },
            drop = { r.delete(it, null, null) },
        ) ?: return null
        if (clip) runCatching {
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
    override fun receivedBytes(): Long = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid()).let { if (it < 0) -1L else it }
    override val linkSettings: Boolean get() = android.os.Build.VERSION.SDK_INT >= 31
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

    // ---- the performance test (Settings → About, PerfTest.kt) ----
    override fun perfBegin() = FrameStats.partBegin()
    override fun perfEnd() = FrameStats.partEnd()
    override fun clocks() = Clocks.read()
    override fun clockFacts() = Clocks.facts()
    override fun profileBegin() = UiSampler.begin()
    override fun profileEnd() = UiSampler.end()
    override fun screenReaders() = ScreenReaders.line(activity ?: app)
    override fun compilation() = if (SpeedUp.slowRun) "Compilation of the app's code: " + SpeedUp.status(app).removePrefix("speed: ") + "; run the test again after that."
        else Compilation.line() + " (" + SpeedUp.status(app) + ")"
    override fun holdCpu(on: Boolean) = CpuHold.set(on)
    override fun boostCpu(on: Boolean) = CpuHold.scroll(on, app)

    override fun keepScreenOn(on: Boolean) {
        val a = activity ?: return
        a.runOnUiThread {
            if (on) a.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else a.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun memoryMb(): Int = runCatching {
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        (am.getProcessMemoryInfo(intArrayOf(android.os.Process.myPid())).firstOrNull()?.totalPss ?: 0) / 1024
    }.getOrDefault(0)

    /** battery (level, charging, heat), the system's thermal status, power saver and the network, as one line; no name of a network, no place */
    override fun deviceNow(): DeviceNow = runCatching {
        val b = app.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = b?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = (b?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val tenths = b?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val temp = if (tenths == Int.MIN_VALUE || tenths <= 0) null else tenths / 10.0
        val pm = app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val thermal = if (Build.VERSION.SDK_INT >= 29) listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown").getOrNull(pm.currentThermalStatus) else null
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val net = when {
            caps == null -> "no network"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "another network"
        } + (caps?.linkDownstreamBandwidthKbps?.takeIf { it > 0 }?.let { ", about ${it / 1000} Mbit/s down as the system estimates it" } ?: "")
        val text = buildString {
            append("battery ").append(if (level >= 0 && scale > 0) "${level * 100 / scale} %" else "?").append(if (plugged) ", charging" else ", on battery")
            if (temp != null) append(", ").append(temp).append(" °C")
            if (thermal != null) append("; thermal status ").append(thermal)
            append("; power saver ").append(if (pm.isPowerSaveMode) "ON" else "off")
            append("; ").append(net)
        }
        DeviceNow(text, temp, if (level >= 0 && scale > 0) level * 100 / scale else -1, plugged)
    }.getOrDefault(DeviceNow())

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
        sb.append(DisplayGpu.display(app)).append(DisplayGpu.gl())
        // this app's own memory (proportional set size): what the system counts against it, native engines and pictures included
        runCatching {
            val pm = am.getProcessMemoryInfo(intArrayOf(android.os.Process.myPid())).firstOrNull()
            if (pm != null) sb.append("App memory now: ").append(pm.totalPss / 1024).append(" MB (java heap ").append(pm.dalvikPss / 1024).append(", native ")
                .append(pm.nativePss / 1024).append(", graphics ").append(pm.getMemoryStat("summary.graphics")?.toIntOrNull()?.div(1024) ?: 0).append(")\n")
        }
        if (playerLazy.isInitialized()) sb.append(androidPlayer.stats())
        sb.append(FrameStats.report())
        sb.append(Slow.report())
        sb.append(CrashTrail.report(app))
        sb.append(DownloadLog.report())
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
            // each hardware decoder's own limits: what the next round of tuning needs to know (frame rates, level, how many at once, features)
            for (c in of) if (c.isHardwareAccelerated) sb.append(decoderDetail(c, type))
        }
        sb.toString()
    }.getOrDefault("")

    /** one hardware decoder's limits as the system reports them: frame rates at 720p/1080p, the top level, performance points, instances, features */
    private fun decoderDetail(c: android.media.MediaCodecInfo, type: String): String = runCatching {
        val caps = c.getCapabilitiesForType(type)
        val v = caps.videoCapabilities
        fun fps(w: Int, h: Int): String = v?.let { runCatching { it.getSupportedFrameRatesFor(w, h).upper.toInt().toString() }.getOrNull() } ?: "-"
        val top = caps.profileLevels.maxOfOrNull { it.level }
        val avc = type == "video/avc"
        val feats = buildList {
            if (caps.isFeatureSupported(android.media.MediaCodecInfo.CodecCapabilities.FEATURE_AdaptivePlayback)) add("adaptive")
            if (caps.isFeatureSupported(android.media.MediaCodecInfo.CodecCapabilities.FEATURE_TunneledPlayback)) add("tunneled")
            if (caps.isFeatureSupported(android.media.MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback)) add("secure")
            if (Build.VERSION.SDK_INT >= 30 && caps.isFeatureSupported(android.media.MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)) add("low-latency")
        }
        // what the decoder can hand out (the format the graphics chip then has to read): 0x7f... values are the maker's own
        val colours = caps.colorFormats.joinToString(" ") { "0x" + Integer.toHexString(it) }
        val points = if (Build.VERSION.SDK_INT >= 29) v?.supportedPerformancePoints?.joinToString(" ") { it.toString() } else null
        "  ${c.name}: ${fps(1280, 720)} fps at 720p, ${fps(1920, 1080)} fps at 1080p, level " +
            (if (top == null) "?" else if (avc) avcLevel(top) else "0x" + Integer.toHexString(top)) +
            ", up to ${caps.maxSupportedInstances} at once, " + (if (feats.isEmpty()) "no extras" else feats.joinToString("/")) +
            (if (points.isNullOrEmpty()) "" else ", points $points") + ", colour formats $colours\n"
    }.getOrDefault("")

    private fun avcLevel(l: Int) = when (l) {
        0x1 -> "1"; 0x2 -> "1b"; 0x4 -> "1.1"; 0x8 -> "1.2"; 0x10 -> "1.3"; 0x20 -> "2"; 0x40 -> "2.1"; 0x80 -> "2.2"; 0x100 -> "3"; 0x200 -> "3.1"
        0x400 -> "3.2"; 0x800 -> "4"; 0x1000 -> "4.1"; 0x2000 -> "4.2"; 0x4000 -> "5"; 0x8000 -> "5.1"; 0x10000 -> "5.2"
        else -> "0x" + Integer.toHexString(l)
    }
}

/**
 * The temporary [png] put into a new gallery row: [insert] makes the row, [copy] fills it (false: it could not). A row that was
 * not filled is [drop]ped, not left empty in the gallery; the temporary file goes either way. The row, or null.
 */
internal fun <U : Any> keepPicture(png: java.io.File, insert: () -> U?, copy: (U, java.io.File) -> Boolean, drop: (U) -> Unit): U? {
    try {
        val row = insert() ?: return null
        var filled = false
        try {
            filled = copy(row, png)
        } finally {
            if (!filled) runCatching { drop(row) }
        }
        return row.takeIf { filled }
    } finally {
        png.delete()
    }
}
