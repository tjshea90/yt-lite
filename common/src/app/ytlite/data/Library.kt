package app.ytlite.data

import app.ytlite.engine.Video
import kotlinx.serialization.Serializable

// The whole library lives in one JSON file on this device.

@Serializable
data class Meta(
    val id: String,
    val title: String = "",
    val author: String = "",
    val authorId: String = "",
    val len: Int = 0,
    val published: Long = 0,
    val views: Long = 0,
    val live: Boolean = false,
    /** when it was watched (history only), epoch seconds */
    val at: Long = 0,
) {
    fun video() = Video(id, title, author, authorId, len, views = views, publishedAt = published, live = live)
}

fun Video.meta(at: Long = 0) = Meta(id, title, author, channelId, lengthSec, publishedAt, views, live, at)

@Serializable
data class Sub(val name: String = "", val thumb: String = "", val at: Long = 0)

@Serializable
data class PlaylistData(val title: String, val items: List<Meta> = emptyList(), val updated: Long = 0)

/** A named set of subscribed channels (like PocketTube's), shown as its own tab in Subscriptions. */
@Serializable
data class SubGroup(val name: String, val channels: List<String> = emptyList())

@Serializable
data class Library(
    val subs: Map<String, Sub> = emptyMap(),
    val hist: List<Meta> = emptyList(),
    /** id -> [seconds, length, when] */
    val pos: Map<String, List<Long>> = emptyMap(),
    val wl: List<Meta> = emptyList(),
    val likes: List<Meta> = emptyList(),
    val dislikes: List<String> = emptyList(),
    val playlists: Map<String, PlaylistData> = emptyMap(),
    /** subscription groups, in the order of their tabs (kept on this device; a server doesn't have them) */
    val groups: List<SubGroup> = emptyList(),
)

/** What the recommenders learned. Everything here can be seen and wiped in Settings. */
@Serializable
data class Taste(
    /** channel id -> affinity, about -10..10 */
    val ch: Map<String, Double> = emptyMap(),
    /** keyword -> affinity */
    val kw: Map<String, Double> = emptyMap(),
    /** videos already shown as Shorts, id -> when */
    val seen: Map<String, Long> = emptyMap(),
    val names: Map<String, String> = emptyMap(),
    val decayed: Long = 0,
    /** related videos of recently watched ones, the home feed's main candidates */
    val related: Map<String, List<Meta>> = emptyMap(),
    /** "not interested": hidden videos and channels */
    val hiddenVideos: List<String> = emptyList(),
    val hiddenChannels: List<String> = emptyList(),
    /** keyword -> affinity by the time it was watched ("wdm" weekday morning ... "wen" weekend night) */
    val kwTime: Map<String, Map<String, Double>> = emptyMap(),
    /**
     * A profile waiting in store.profiles: its own watch history and resume points (the one in use has them in
     * the library). ownHist false: put away before profiles had their own, so it takes the history as it is.
     */
    val hist: List<Meta> = emptyList(),
    val pos: Map<String, List<Long>> = emptyMap(),
    val ownHist: Boolean = false,
)

/** the picture's look: each -100..100, 0 as the video is; sharpness 0..100 */
@Serializable
data class PictureFx(val brightness: Int = 0, val contrast: Int = 0, val saturation: Int = 0, val gamma: Int = 0, val sharpness: Int = 0) {
    val plain get() = this == PictureFx()
}

@Serializable
data class Settings(
    /** Settings → Default video quality: every video starts at this height (the next best one when it has none), on every network;
     *  0 = the best this device decodes and its screen shows (engine/Quality.kt) */
    val quality: Int = app.ytlite.engine.Quality.DEFAULT,
    val autoplay: Boolean = true,
    val captions: Boolean = false,
    val captionLang: String = "",
    /** captions: text size in % (50..200), the box behind them in % opacity (0 = no box, an outline instead),
     *  and where they sit: 0 at the bottom, 1 a little higher, 2 at the top (#54) */
    val captionSize: Int = 100,
    val captionBg: Int = 75,
    val captionPos: Int = 0,
    /** player gestures on touch screens, each its own switch (#57): double-tap the sides to skip 10 s; swipe for brightness and volume */
    val doubleTapSeek: Boolean = true,
    val swipeGestures: Boolean = true,
    /** touch screens: a small vibration on gestures and toggles (jumps, likes, the player sheet landing) */
    val haptics: Boolean = true,
    /** phones: turning sideways while a video plays goes full screen, upright leaves it (#58) */
    val rotateFull: Boolean = true,
    /** hidden by choice (#57): the Music tab, the AirPlay/cast button on the player, the logo in the top bar */
    val hideMusicTab: Boolean = false,
    val hideCastButton: Boolean = false,
    val hideLogo: Boolean = false,
    /** the computer: pages added to the side menu below its tabs, in RAIL_EXTRAS' order ("wl", "history", ...) */
    val railExtra: List<String> = emptyList(),
    val speed: Float = 1f,
    val backgroundPlay: Boolean = true,
    /** Android: swiped away from recent apps while playing, the video goes on in the background; off, it stops and the app closes */
    val playAfterSwipe: Boolean = false,
    /** calm mode: no view counts, no Shorts tab, no autoplay of the next video */
    val calm: Boolean = false,
    val dark: Int = 0,            // 0 follow system, 1 light, 2 dark
    /** following the system: the dark theme it switches to, 2 dark or 3 black (#78) */
    val nightTheme: Int = 2,
    val historyOff: Boolean = false,
    /** the taste profile in use (rec/Profiles): "" = the main one */
    val profile: String = "",
    /** the desktop player's own volume, 0..1 */
    val volume: Float = 1f,
    // focus: take away the parts of YouTube that pull you in, one switch each
    val hideThumbs: Boolean = false,
    val hideComments: Boolean = false,
    val homeOff: Boolean = false,
    /** watched videos drawn faded in Subscriptions */
    val dimWatched: Boolean = false,
    /** how far back a subscription group's feed goes, in days */
    val groupDays: Int = 7,
    /** nothing is learned from what you watch (no taste profile) */
    val learnOff: Boolean = false,
    /** leaving the video page: 0 the mini player, 1 pause, 2 stop */
    val leaveVideo: Int = 0,
    /** Home opens with the video you left in the middle, if the last one was (ui/Components.kt ResumeCard) */
    val continueHome: Boolean = true,
    /** Settings → Home page: the parts of Home switched off (ui/Home2.kt HOME_PARTS: "shorts", "interests", "subs"...) */
    val homeHidden: List<String> = emptyList(),
    /** the video whose Continue card was closed with ×: not offered again */
    val resumeHidden: String = "",
    /** yt-lite: Play with the account: "auto", "always" or "off" (see YouTube.accountMode) */
    val accountPlay: String = "auto",
    /** videos watched to the end are left out of Home, Subscriptions, search and related videos */
    val hideWatched: Boolean = false,
    /** the computer: buttons on the video's bar, each switched on in Settings → Player & playback */
    val btnSpeed: Boolean = false,
    val btnShot: Boolean = false,
    val btnPicture: Boolean = false,
    val btnBoost: Boolean = false,
    /** the picture's look, the Picture button's sliders (kept until set back) */
    val picture: PictureFx = PictureFx(),
    /** the playback method picked in the player: "" the usual order, else a client (YouTube.methods) */
    val playMethod: String = "",
    val subsFeedOff: Boolean = false,
    /** the bell at the top (new uploads from subscriptions) is hidden */
    val bellOff: Boolean = false,
    /** when the bell's page was last opened, epoch seconds; uploads after it count as new */
    val notifSeen: Long = 0,
    /** channels whose uploads the bell leaves out (their "None" in the Subscribed menu) */
    val bellMuted: List<String> = emptyList(),
    /** after a double tap forward, a button to the most replayed part ahead */
    val jumpAhead: Boolean = true,
    /** keep Watch later and new subscription videos downloaded, [smartCount] of them */
    val smartDownloads: Boolean = false,
    val smartCount: Int = 5,
    /** the downloads smart downloads made itself (the only ones it ever takes away) */
    val smartIds: List<String> = emptyList(),
    /** with groups: Subscriptions shows only the groups' tabs, not the feed of every channel */
    val subsHideAll: Boolean = false,
    /** the tab Subscriptions opens on: a group's name, "" = all */
    val subsGroup: String = "",
    /** what you searched for lately, newest first (none kept while history is off) */
    val recentSearches: List<String> = emptyList(),
    val hideShorts: Boolean = false,
    val hideRelated: Boolean = false,
    /** once a day: the stream client list, YouTube's fixes (engine/Remote.kt) */
    val checkUpdates: Boolean = true,
    /** text size: 1 normal, up to 1.5 */
    val textScale: Float = 1f,
    /** search results as a grid of cards on wide screens (a list by default) */
    val searchGrid: Boolean = false,
    /** Android: hide the status and navigation bars everywhere, not only in full screen */
    val hideBars: Boolean = false,
    /** phones: the bottom tabs slide away while scrolling down and come back scrolling up */
    val autoHideNav: Boolean = true,
    /**
     * Android: keep the processor's clock up while a list is scrolled ([Platform.boostCpu], Settings → Display). null = automatic: on where the
     * device is a weak one (low RAM: the Go tablet this app is made for), off elsewhere; the person's choice, once made, is kept.
     */
    val scrollBoost: Boolean? = null,
    /**
     * Android: leave Compose's screen-reader work out while no screen reader is on ([app.ytlite.engine.A11yLite], ComposeA11y.kt). On the tablet it was 8 to
     * 37 % of the UI thread while scrolling (one test), because two helper services are switched on that read nothing aloud. On unless the person says otherwise;
     * a screen reader (speech, vibration, tones, braille, touch exploration) always gets it.
     */
    val skipReaderWork: Boolean = true,
    /** touch screens: a tap on the video plays or pauses it (else it shows the controls) */
    val tapToPause: Boolean = false,
    /** read about 20 minutes ahead instead of 5 (more memory) */
    val longBuffer: Boolean = false,
    /**
     * the video on a TextureView (the graphics chip draws every frame: it fades and moves exactly with the page, and on the MT8168 Go tablet it was
     * clearly sharper than the SurfaceView, same video, same codec: the user's own A/B test of 2026-12-04) instead of a SurfaceView (the screen's
     * own hardware composes the picture: nothing for the small GPU to copy, lighter but softer there). On by default since 1.8.0 (M11; 1.2.0 to 1.7.0
     * had it off). Android 14+ always uses a SurfaceView. Before M5 this was `lightSurface` (the other way round, default off); old settings files carry
     * that key and it is ignored. A file written before 1.8.0 never stored `false` (it was the default then), so every install gets the new default.
     */
    val textureSurface: Boolean = true,
    /**
     * Android 6-11: the video decoder is fed from a thread of its own ("asynchronous buffer queueing", which the player library turns on by itself only
     * from Android 12). It is meant to cut dropped frames on slow chips, and it is off here until it has been tried on the tablet: the report says
     * what it did (dropped frames before and after).
     */
    /**
     * 60 fps videos on the sharper picture (a TextureView): "" = automatic (every second picture only when the screen is seen not to draw them all), "on" = always,
     * "off" = never. See `HalfRate`. Only the TextureView needs it; a SurfaceView never does.
     */
    val halfRate: String = "",
    /** 60 fps videos: when the chosen codec's hardware decoder is busy more than two thirds of the time at that size and rate (the tablet's VP9 decoder: 68 frames a second at 720p), the codec whose decoder has room (H.264: 145) plays it. On by default; a codec picked for one video in its own menu is never overruled. */
    val fastDecoder60: Boolean = true,
    /** 60 fps videos on the sharper picture: each picture is handed to the window one screen refresh before its time, at the same moment of every refresh, instead of up to 50 ms early at wandering moments (EvenRelease.kt). On by default. */
    val evenTiming: Boolean = true,
    /** the video drawn by the app's own renderer onto a SurfaceView (AndroidPlayer, GlPicture.kt) instead of a TextureView: the same sampled look without a window redraw for every picture. Experimental, off by default; switched off by itself if the app stopped while it started */
    val glPicture: Boolean = false,
    val asyncDecode: Boolean = false,
    /** what the panel beside the video shows first on wide screens: "next" or "comments" */
    val sideTab: String = "next",
    /** phones: the search box at the bottom, within reach of a thumb */
    val searchAtBottom: Boolean = false,
    /** the desktop's theater mode: the video across the window, its details and the side panel under it (T) */
    val theater: Boolean = false,
    /** under the video: 0 everything, 1 only the title, 2 nothing (just the player) */
    val underVideo: Int = 0,
    /** with "everything" under the video: the parts switched off one by one (see UNDER_PARTS) */
    val hideUnder: List<String> = emptyList(),
    /** desktop and tablets: the side menu folded into a small button */
    val railCollapsed: Boolean = false,
    /** the quality a download is saved in (the last one chosen) */
    val offlineHeight: Int = 720,
    /** desktop: where downloads are kept; "" = the app's own folder */
    val offlineDir: String = "",
    /** dark theme: the video's colours glow softly around it, as on YouTube. Off unless asked: the glow is redrawn
     *  almost every frame during playback, which a small tablet's GPU feels */
    val ambient: Boolean = false,
    /** the "Most replayed" wave over the seek bar */
    val heatmap: Boolean = true,
    /** DeArrow: titles (and with [dearrowThumbs] thumbnails) people chose instead of clickbait */
    val dearrow: Boolean = true,
    val dearrowThumbs: Boolean = true,
    /** the dislike count under a video (Return YouTube Dislike's estimate) */
    val showDislikes: Boolean = true,
    /** SponsorBlock: the parts people marked in videos; the kinds in [sponsorCats] are skipped by themselves */
    val sponsor: Boolean = true,
    val sponsorCats: List<String> = listOf("sponsor", "selfpromo", "interaction"),
    /** lyrics of songs the app can't get from YouTube Music itself are looked up at LRCLIB (lrclib.net), only when lyrics are opened */
    val lyricsLrclib: Boolean = true,
    /** when the YouTube fixes were last fetched (epoch ms) */
    val checkedAt: Long = 0,
    /** the speed you chose for a channel (id -> speed): its videos start at it */
    val channelSpeed: Map<String, Float> = emptyMap(),
    /** a speed changed while watching is kept for that channel (else it becomes the speed of every video) */
    val speedPerChannel: Boolean = true,
    /** the video codec the player prefers: "" automatic, "h264", "vp9" or "av1" */
    val codec: String = "",
    /** sound (#175): "" the best there is, "opus" or "m4a" the best of that kind, "low" the smallest */
    val audioQuality: String = "",
    /** music: only the sound is downloaded (less data), the picture comes back with "Watch video" */
    val musicAudioOnly: Boolean = true,
    /** where the sung line sits, percent from the top of the lyrics */
    val lyricsAt: Int = 45,
    /** Settings → Display → Design: 0 classic, 3 default, 4 YouTube (Classic's layout, YouTube's red); 1 and 2 were the big cards and glass looks, shown as 3 (ui/Theme.kt, Components.kt) */
    val look: Int = 3,
    /** "This video at a glance" under the video (ui/Smart.kt) */
    val smart: Boolean = true,
    /** channels whose new videos are saved by themselves (ui/AutoSave.kt): channel id → from when (epoch s) */
    val autoSave: Map<String, Long> = emptyMap(),
    /** the sound (ui/Sound.kt): loudness matching; the equalizer and effects, for music and (with [soundVideo]) videos */
    val soundNorm: Boolean = true,
    val soundVideo: Boolean = false,
    val eqOn: Boolean = false,
    val eqGains: List<Float> = emptyList(),
    val soundWidth: Int = 100,
    val soundBalance: Int = 0,
    val nightSound: Boolean = false,
)

/** a song as the music tab remembers it */
@Serializable
data class SongMeta(
    val id: String,
    val title: String = "",
    val artist: String = "",
    val artistId: String = "",
    val album: String = "",
    val albumId: String = "",
    val len: Int = 0,
    val art: String = "",
)

/** an album or an artist as the music tab remembers it */
@Serializable
data class CardMeta(val id: String, val title: String = "", val subtitle: String = "", val art: String = "", val kind: String = "")

/** The music tab's memory, on this device: songs played, searches, albums and artists opened, newest first. */
@Serializable
data class MusicData(
    val recent: List<SongMeta> = emptyList(),
    val searches: List<String> = emptyList(),
    val opened: List<CardMeta> = emptyList(),
    /** songs liked in the music player (also in Liked videos) */
    val liked: List<SongMeta> = emptyList(),
    /** songs saved for offline from the music tab: they sit in its library, apart from the downloaded videos */
    val saved: List<SongMeta> = emptyList(),
    /** the songs saved before that list (2.2.0) moved into it */
    val savedSorted: Boolean = false,
)
