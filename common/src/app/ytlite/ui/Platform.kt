package app.ytlite.ui

import app.ytlite.engine.Format

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import app.ytlite.engine.Caption
import app.ytlite.engine.Stream
import kotlinx.coroutines.flow.StateFlow
import okio.Path

/**
 * This app runs on a touch-screen Android tablet: no TV remote, no mouse. Compile-time constants, so the dex tools drop
 * the branches that only a TV or a mouse would take (the shared screens still carry them).
 */
const val TV = false
const val TOUCH = true

/** What the platform (Android) supplies; everything else is shared. */
interface Platform {
    val name: String               // "android" / "desktop" / "ios"
    /** the app's version name, for About */
    val version: String get() = ""
    val dataDir: Path
    val cacheDir: Path
    /** a device with little memory (small TV sticks): lighter pictures, fewer animations */
    val weak: Boolean get() = false
    /** a device Android itself calls low-RAM (the Go edition): the scroll boost is on for it unless the person says otherwise; elsewhere it is off (measured on one tablet of this kind only) */
    val lowRam: Boolean get() = weak
    /** videos can be saved to watch without internet (every app does; a platform without it can say so) */
    val canDownload: Boolean get() = true
    val player: VideoPlayer
    /** a picture request whose pixels code can read (Android draws to the GPU by default, which software canvases refuse) */
    fun readableImage(b: coil3.request.ImageRequest.Builder): coil3.request.ImageRequest.Builder = b
    /** the platform's say in how pictures are loaded (the Android tablet decodes them on two low-priority threads) */
    fun tuneImages(b: coil3.ImageLoader.Builder): coil3.ImageLoader.Builder = b
    /** Google Cast: the TVs on this Wi-Fi to send videos to (Android, the desktop); null where there is none */
    val caster: Caster? get() = null
    /** the player's button that moves the video into a small window over other apps (Android phones, iPhone and iPad) */
    val canPip: Boolean get() = false
    /** the Screenshot button: keeps the PNG the player made at [png] where this device keeps pictures, as [name],
     *  and copies it ([clip]: not for the picture test's many files); [sub]: in that folder of the app's own; returns where it went,
     *  for [openScreenshot], or null when it couldn't */
    fun saveScreenshot(png: String, name: String, clip: Boolean = true, sub: String = ""): String? = null
    fun openScreenshot(at: String) {}
    /** bytes this app has received over the network since it started, or -1 where that cannot be told (the picture test says how much data it loaded) */
    fun receivedBytes(): Long = -1L
    /** the screenshot message's button: the folder on the computer, the picture itself on a phone */
    val screenshotOpen: String get() = "Open folder"
    /** Android 12+: the system page where YouTube's addresses are switched on for this app ("Open by default") */
    val linkSettings: Boolean get() = false
    fun openLinkSettings() {}
    fun startPip() {}

    /** a share sheet where there is one; false when the link was copied to the clipboard instead */
    fun share(title: String, url: String): Boolean
    fun openExternal(url: String)
    /** asks where to save [bytes]; calls [done] with true when written */
    fun saveFile(name: String, mime: String, bytes: ByteArray, done: (Boolean) -> Unit)
    /** lets the user pick a file; calls [done] with its text (null when cancelled) */
    fun openTextFile(done: (String?) -> Unit)
    fun setFullscreen(on: Boolean)
    /** the video about to go full screen is taller than wide: a phone stays upright for it (#158) */
    fun fullscreenPortrait(portrait: Boolean) {}
    /** facts about this device for a bug report (no personal data): the account screen shows them under its check */
    fun diagnostics(): String = ""
    /** Android: hide the status and navigation bars outside full screen too */
    fun setImmersive(on: Boolean) {}
    /** screen brightness for the player's swipe gesture, 0..1; null where there is none (the desktop) */
    fun brightness(): Float? = null
    fun setBrightness(v: Float) {}
    /** plays a haptic on the vibration motor itself (Android: the system's own path is silent on many phones); false: not played */
    fun vibrate(type: androidx.compose.ui.hapticfeedback.HapticFeedbackType): Boolean = false
    /** the system media volume, 0..1, for the other swipe gesture; null where the app has its own (the desktop) */
    fun mediaVolume(): Float? = null
    fun setMediaVolume(v: Float) {}
    /** true on a metered connection (mobile data): the lower quality cap applies */
    fun metered(): Boolean = false
    /** Android 12+: colours taken from the wallpaper (Material You); null where there are none */
    fun wallpaperColors(dark: Boolean): androidx.compose.material3.ColorScheme? = null
    /** the app's type face, Pretendard (built in, as on the web 1.0); null: the system's */
    val font: androidx.compose.ui.text.font.FontFamily? get() = null
    /**
     * Hands a video link to a downloader app (YTDLnis, Seal, ...): false when there is none
     * installed, or the platform has no such thing
     */
    fun externalDownload(url: String): Boolean = false
    /** asks for a folder, starting at [start] (the system's folder picker); null when cancelled */
    fun pickFolder(start: String, done: (String?) -> Unit) { done(null) }

    // ---- what the performance test (Settings → About, PerfTest.kt) measures; a platform that cannot says so with the defaults ----
    /** starts counting the frames this app's window draws, apart from the run's own count (Android: FrameMetrics) */
    fun perfBegin() {}
    /** ends that count and hands it back; null where nothing was counted */
    fun perfEnd(): FrameTimes? = null
    /** keeps the screen from dimming and sleeping: the test runs minutes with no touch */
    fun keepScreenOn(on: Boolean) {}
    /** battery, heat and network now, for the report (no personal data) */
    fun deviceNow(): DeviceNow = DeviceNow()
    /** what the system counts against this app now, in MB (proportional set size); 0: unknown */
    fun memoryMb(): Int = 0
    /** the CPU's and the GPU's clock now, as far as the tablet lets the app read them; null when it tells nothing at all */
    fun clocks(): ClockReading? = null
    /** one line for the report: what the tablet says about its CPU and GPU clocks (governor, range) or that it says nothing; "" where there is no such thing */
    fun clockFacts(): String = ""
    /** the graphics chip's timings (a fixed job cold, back to back, at a 60 and a 30 Hz cadence), about 8 s; the performance test asks once at its start */
    fun gpuProbe(): String = ""
    /** starts looking at the UI thread's stack every few milliseconds (a sampler of its own), beside the frame count of [perfBegin] */
    fun profileBegin() {}
    /** ends that and hands back what the UI thread was doing; null where nothing was sampled */
    fun profileEnd(): UiProfile? = null
    /**
     * one line for the report: what makes Compose walk the whole tree of the screen at every change (a screen reader or another accessibility
     * service, Android's content capture, autofill), with the services' names; "" where there is no such thing
     */
    fun screenReaders(): String = ""
    /**
     * one line for the report: whether Android has compiled the app's code with its baseline profile yet (until it has, the first scrolls run
     * slower: the code is interpreted and compiled as it is used; the system does it when the tablet is idle and charging); "" where there is no such thing
     */
    fun compilation(): String = ""
    /**
     * an experiment of the test only: while on, one low-priority thread keeps a core busy so that the clock governor, which slows the cores while
     * they have little to do and gets no touch boost from a scroll the app makes itself, keeps them fast; off puts it back
     */
    fun holdCpu(on: Boolean) {}
    /**
     * the scroll boost: [on] while a list is being scrolled keeps the processor's clock up (the governor lets a fling run slow: the performance
     * report of 1.5.0 had the fast flicks miss 7.8 % of the refreshes at the clock it chose and 2.5 % with the clock held); off lets go a moment
     * later. Nothing where there is no such thing (a computer).
     */
    fun boostCpu(on: Boolean) {}
}

data class PlayerState(
    val videoId: String? = null,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    /** how far ahead is already downloaded */
    val bufferedMs: Long = 0,
    val ended: Boolean = false,
    /** the player holds a video it is not loading, playing or paused on: its service was stopped (swiping the app away) or it was never started;
     *  the screen may still show the video, so [Playback.revive] loads it again */
    val idle: Boolean = false,
    val error: String? = null,
    /** heights the current video offers */
    val heights: List<Int> = emptyList(),
    /** chosen height, 0 = automatic */
    val height: Int = 0,
    /** the picture and sound playing now, by YouTube's itag (0: unknown); Stats for nerds shows these (#167) */
    val videoItag: Int = 0,
    val audioItag: Int = 0,
    val speed: Float = 1f,
    val captions: Caption? = null,
    /** the language YouTube is machine-translating [captions] into; null: the track as it is */
    val captionsTranslated: String? = null,
    /** the video's audio languages (YouTube's dubs) as language to name; empty or one when there is no choice */
    val audioTracks: List<Pair<String, String>> = emptyList(),
    /** the language playing now */
    val audioTrack: String? = null,
    /** 0..1, only where the app has its own volume (the desktop) */
    val volume: Float = 1f,
    val muted: Boolean = false,
)

data class PlayOptions(
    val startMs: Long = 0,
    /** the highest picture height, for a player that adapts (the "Auto" quality, a TV): see [quality] */
    val maxHeight: Int = 1080,
    /** the quality the video starts at (Settings → Default video quality, see engine/Quality.kt): the video is pinned to it, no ramp-up from a low
     *  one; 0 = the best the device shows, -1 = not pinned (adapts up to [maxHeight]) */
    val quality: Int = -1,
    val autoplay: Boolean = true,
    val speed: Float = 1f,
    val captions: Caption? = null,
    val captionLang: String? = null,
    /** the track the captions button turns on: loaded with the video but hidden, so the button is instant */
    val standbyCaption: Caption? = null,
    val standbyTranslate: String? = null,
    val loop: Boolean = false,
    val volume: Float = 1f,
    /** music: only the sound is downloaded and played (the picture is a cover drawn by the app) */
    val audioOnly: Boolean = false,
    /** the video codec to prefer where there is a choice: "" automatic, "h264", "vp9", "av1" */
    val codec: String = "",
    /** a 60 frames-a-second picture whose decoder has no room to spare goes to the codec whose decoder has (Quality.plan's `slow`); off when the codec was picked for this video by hand */
    val fastDecoder: Boolean = false,
    /** Settings → Sound quality: "" best, "opus", "m4a", "low" (see Dash.audioFor) */
    val audioQuality: String = "",
    /** for the system media controls */
    val title: String = "",
    val artist: String = "",
    /** the picture for a cast receiver's screen (large) */
    val artwork: String = "",
    /**
     * The picture for this phone's own media controls (the notification, the lock screen): small, because the session copies the bitmap and sends it to the
     * system at every update, and the notification scales it down again each time (the 1280x720 one cost ~15 % of the UI thread while a video opened:
     * 1.5.0's report, part 25). Empty: [artwork] is used.
     */
    val sessionArtwork: String = "",
)

/** which still [VideoPlayer.grabPicture] reads: the decoded frame at its own size, or the picture at the size of the view that shows it */
enum class GrabSize { SOURCE, SHOWN }

/** a still for the picture test: its brightness ([plane]) and what it was read from, or why there is none ([error]) */
class PictureGrab(
    val plane: Plane? = null,
    /** the part of the player that was read ("TextureView", "own renderer", ...) */
    val from: String = "",
    /** the size of the view or surface it came from, as the screen has it, and what else the reader knows about it ("view 600x338, buffer 600x338") */
    val view: String = "",
    val error: String? = null,
    /** the still's mean red, green and blue (the plane has the brightness only); null when it was not read */
    val tint: Rgb? = null,
)

interface VideoPlayer {
    val state: StateFlow<PlayerState>
    fun load(s: Stream, o: PlayOptions)
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    fun setSpeed(x: Float)
    /** 0 = automatic */
    fun setHeight(h: Int)
    /** whether this player plays [f] here: a TV only takes what its hardware decodes (#167), so the codec and
     *  quality menus offer only those */
    fun plays(f: Format): Boolean = true
    fun setCaptions(c: Caption?, translateTo: String?)
    /** one of [PlayerState.audioTracks] for this video; every video starts in its original language */
    fun setAudioTrack(lang: String) {}
    fun setLoop(on: Boolean)
    /** full screen on a phone: the picture fills the screen, its edges cut (a pinch out), or fits whole (a pinch in) */
    fun setZoom(on: Boolean) {}
    /** read up to 3 minutes ahead instead of 45 seconds (still in a small, fixed memory budget) */
    fun setReadAhead(long: Boolean) {}
    /**
     * the video's surface: a TextureView by default since 1.8.0 (the GPU draws it: clearly sharper on the MT8168 tablet, and it fades with the page), or, with
     * [setTextureSurface] off, a SurfaceView (the screen's hardware composes it, the GPU copies nothing: lighter, softer there). [canPickSurface] says where
     * there is a choice (Android 14+ has none)
     */
    val canPickSurface: Boolean get() = false
    fun setTextureSurface(on: Boolean) {}
    /** the video decoder fed from a thread of its own (Android 6-11, where the player library leaves it off): [canAsyncDecode] says where it can be asked for; from the next video */
    val canAsyncDecode: Boolean get() = false
    fun setAsyncDecode(on: Boolean) {}
    /** "60 fps videos" on the sharper picture: every second picture is left out where the screen cannot draw them all (see [HalfRate]); [mode] is [HalfRate.AUTO], [HalfRate.ON] or [HalfRate.OFF] */
    val canHalfRate: Boolean get() = false
    fun setHalfRate(mode: String) {}
    /** pictures of a 60 fps video on the sharper picture reach the window at the same moment of every screen refresh (Settings → Even picture timing); where [canHalfRate] */
    fun setEvenTiming(on: Boolean) {}
    /**
     * Settings → Own sharp picture (experimental, off by default): the video is drawn by the app's own renderer, with the graphics chip sampling each picture as the
     * TextureView does, but onto a SurfaceView of its own, so the window is not redrawn for every picture (a 60 fps video then reaches the screen the way a SurfaceView's does).
     * [canGlPicture] says where there is a choice (the same places as [canPickSurface]); from the next video page
     */
    val canGlPicture: Boolean get() = false
    fun setGlPicture(on: Boolean) {}
    /** how the own renderer's pictures are paced (see [GlPace]): [GlPace.AUTO] (the default: a ladder), [GlPace.OFF], [GlPace.LEAD] or [GlPace.HOLD]; no Settings row, the performance test compares them */
    fun setGlPace(mode: String) {}
    /** Settings → captions: text size in %, the box behind them in % opacity (0 = an outline instead), 0 bottom / 1 higher / 2 top */
    fun setCaptionStyle(size: Int, bg: Int, pos: Int) {}
    /** the player's controls are up: captions at the bottom move above them instead of under the buttons (YouTube's) */
    fun setCaptionLift(up: Boolean) {}
    /**
     * A small, already softened picture of the frame showing now, for the glow around the video
     * in the dark theme (Ambient mode); null where the platform can't take one
     */
    suspend fun frame(): androidx.compose.ui.graphics.ImageBitmap? = null
    fun stop()

    /** players that apply a [SoundFx] (loudness matching, the equalizer and effects) */
    val canSound: Boolean get() = false
    fun setSound(fx: SoundFx) {}

    /** phones use the system volume; the desktop has a slider of its own */
    val hasVolume: Boolean get() = false
    /** the extra buttons on the video (PlayerExtras.kt), each one where the player can do it */
    val canScreenshot: Boolean get() = false
    val canBoost: Boolean get() = false
    val canPicture: Boolean get() = false
    /** louder than 100 %: 1, 1.25, 1.5 or 2 times the volume slider */
    fun setBoost(x: Float) {}
    /** brightness, contrast, saturation and sharpness ([app.ytlite.data.PictureFx]) */
    fun setPicture(fx: app.ytlite.data.PictureFx) {}
    /** the frame showing now, at the video's own size, as a PNG in [path]; false when there is none */
    suspend fun screenshot(path: String): Boolean = false
    /** the picture test can read a still of the video here ([grabPicture]) */
    val canGrabPicture: Boolean get() = false
    /**
     * The picture test (PerfPictures.kt): a still of the video's brightness, read back from the piece of the screen that shows it. [GrabSize.SHOWN] is the picture at the
     * size of the view that shows it, as drawn by the path in use (a TextureView's layer, the own renderer's surface); [GrabSize.SOURCE] is the decoded frame at its own size
     * (the TextureView only). [png]: the same still, in colour, is also written to that file. A path that cannot be read gives a [PictureGrab] with an [PictureGrab.error]
     * and no plane, with the reason in words (a plain SurfaceView is scaled by the display hardware after the app can read it).
     */
    suspend fun grabPicture(size: GrabSize, png: String? = null): PictureGrab = PictureGrab(error = "this player cannot give a still")
    /** what the video loaded last cost the player and its decoder, counted since it was loaded (the performance test reads it); null where nothing is counted */
    fun playbackStats(): PlaybackStats? = null
    fun setVolume(v: Float) {}
    fun setMuted(on: Boolean) {}

    /** Just the picture: the controls on top of it are drawn in Compose (PlayerControls.kt). */
    @Composable
    fun View(modifier: Modifier)
}

val LocalPlatform = staticCompositionLocalOf<Platform> { error("no platform") }
