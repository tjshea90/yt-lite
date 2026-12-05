# YT Lite

A light YouTube client for old, low-memory Android tablets. It is built and tuned for one device: a **2 GB Android 10 (Go edition) tablet
with a MediaTek MT8168 (32-bit ARM) and no Google Play Services**. Only the 32-bit ARM build (`armeabi-v7a`) is shipped, so it needs Android 10 or newer
and a CPU that runs 32-bit apps.

It is a modified copy of [TubeHaus](https://github.com/biolend83/tubehaus) by biolend83 (branch `android-app`), licensed GPL-3.0 like the original.
See [NOTICE.md](NOTICE.md) for what that means and [AUDIT.md](AUDIT.md) for what was changed and measured.

> [!NOTE]
> Everything here was built and unit-tested in a Linux container with no emulator or tablet. What runs on the tablet itself (start time, memory, playback,
> sign-in) has not been observed by the person who wrote the code. [AUDIT.md](AUDIT.md) lists exactly what is and is not verified.

## What it does

- Plays YouTube directly from YouTube's servers: search, channels, playlists, comments, Shorts, music, captions, offline downloads, Google Cast to a TV on the same Wi-Fi.
- Keeps your subscriptions, history, playlists and the recommendations it works out **on the device**. There is no server and no analytics.
- **Default video quality** (Settings → Quality): 720p by default, on every kind of connection. Every video starts at the quality you choose, or the best one
  below it when that is not offered; the highest bitrate of that quality is used. "Auto" brings back adaptive streaming.
- **Optional sign-in to your own YouTube account** (Settings → YouTube account): you approve a code on another device (youtube.com/activate), as on a smart TV.
  The tokens are encrypted with a key in the Android Keystore, kept in the app's private storage and sent only to YouTube and Google hosts. It plays age-restricted
  videos, and with a membership it skips the start-ad wait on the videos YouTube makes ad-free for it (Premium and Premium Lite) and, with full YouTube Premium, offers
  Premium's higher-bitrate formats where YouTube delivers them (Premium Lite does not include higher-quality video or audio, so a Lite account sees none).
  The page's check tells which membership the account looks like from where the ads stay. This app shows no ads whatever the account. Signing out deletes the tokens.
- **Useful extras, each with its own switch** (Settings → Integrations; all on by default): SponsorBlock (skips sponsors and other marked parts; its coloured marks on the seek bar),
  DeArrow (titles and thumbnails people chose instead of clickbait), Return YouTube Dislike (an estimate of the dislike count), and LRCLIB lyrics (when YouTube Music has no timed lyrics).
  What each one is sent is listed under *Network* below.
- **Tuned for the MT8168 tablet's hardware** (1.2.0): the video is drawn on its own hardware layer (a `SurfaceView`, so the screen's compositor does the work, not the GPU or the
  four small cores), "Best available" is 720p on the 600-pixel-wide screen, only the decoders the chip reports as hardware are used, and the app saves, parses and draws less while a
  video plays. (1.8.0 reversed the picture path after a side-by-side test on the tablet: the video is on a `TextureView` again by default because it looked clearly sharper there;
  Settings → Player → **Sharper video picture** off gives the lighter `SurfaceView`. 1.15.0 replaced both by one switch, **Sharp video picture**, on by default: the app's own renderer
  draws each picture with the same sampling, see below; off gives the plain, lightest `SurfaceView`; the "Smoother video decoding" switch was removed, it never showed a benefit.)
  The account page's report includes frame timing and the decoders' limits.
- **60 fps videos on the tablet** (1.9.0 to 1.13.0; the counting is confirmed by the user's own Performance test reports, how it looks by eye has not been reported yet): the sharper `TextureView` makes the app's window redraw for every video picture, and the 1.9.0 report shows that tops out near 46 pictures a second in full screen and 31 to 35 on the video page, so a 720p60 video cannot pass through it whatever the codec. The panel itself runs at 65.32 Hz, so even a perfect 60 fps video repeats one picture about five times a second in any player. 1.10.0 picks the codec whose decoder has room (H.264), hands each picture over at a steady moment of the refresh and, if the window still falls behind, steps down to every second picture; 1.11.0 adds an experimental **Own sharp picture** (Settings → Player, off by default): the app's own renderer draws each picture with the graphics chip, the way the sharper picture does, onto the video's own layer, so the window is not redrawn for it. The 1.11.0 report showed that renderer drawing 51 of about 59 pictures a second (the SurfaceView path: 59), because the decoder's queue replaces a picture nobody has taken yet; 1.12.0 holds each picture's release back until 32 ms before its time and, if that is not enough, holds the processor high and finally leaves every second picture out. The 1.12.0 report showed that the hold on the release is what mattered: the own renderer then drew 58 of the 59 pictures a second the player released (99 to 100 % of them, none dropped), against 52 (90 %) in 1.11.0; the processor hold added nothing. The Performance test (about 10 minutes) checks them; the reasoning and sources are in `docs/TEXTUREVIEW-TUNING.md`.
- **Measures itself** (1.3.0, sharper in 1.4.0 and 1.5.0): Settings → About → *Performance test* runs a ten-minute script by itself (scrolls the lists slowly and in fast flicks, plays two videos under four decoder settings, opens a video page) and ends with one
  report of frames that missed a screen refresh (over 33 ms), what they spent their time on, first-picture time, memory and heat, copied for you to send to whoever is tuning the app. Some parts watch the app's own UI thread from inside
  (what it spends its time on while a list scrolls or a video page opens), and the report carries the clock speeds the tablet reports, how long the app's own scroll step takes, and whether a screen reader (an accessibility service, the system's content capture)
  is making the app walk its whole screen at every change. In 1.6.0 its last step asks you to flick the list with your finger for about 45 seconds (it waits 3 minutes; if nobody comes it is skipped), to find out what a real finger gets that the app's own scrolling does not. Nothing it opens is added to your history, and no setting is changed.
- **Fast while it scrolls** (1.6.0, not yet measured on the tablet): while a list moves, one lowest-priority thread keeps a processor core busy so the clock does not sag between the bursts of work a fling makes (the 1.5.0 test showed fast flicks missing 7.8 % of the screen refreshes at the clock the system chose and 2.5 % with the clock held up); it stops 0.4 s after the scrolling does,
  never on power saver or a hot tablet, and can be switched off in Settings → display (automatic means on for a low-RAM "Go" device like this tablet, off elsewhere). Also in 1.6.0: a video page no longer cuts its captions into lines on the UI thread while it opens, and the lock-screen picture is a small one.
- **No screen-reader work unless a screen reader is on** (1.7.0, not yet measured on the tablet): Android tells every app when any accessibility helper is switched on, and Compose then describes every card on the screen to it after every scroll step, which took 8 to 37 % of the UI thread's time in one test on this tablet while two helpers (a floating button and a launcher helper, neither reads anything aloud) were on. Settings > "Skip the screen-reader work" puts it back; leave that switch off if you use Switch Access or Voice Access, which follow what the screen shows without speaking.
  The app now leaves that work out unless a service gives a screen reader's kind of feedback (speech, vibration, tones, braille) or touch exploration is on, and brings it back as soon as one is; Settings → display → *Skip the screen-reader work* switches this off. The performance test's head says what happened (*Compose's screen-reader work: OFF/ON in the main window*).
- **Lighter lists** (1.4.0 and 1.5.0, not yet measured on the tablet): the video cards read one shared copy of the lists and settings instead of each collecting its own; the picture, title and length lookups
  wait until a list has stopped moving; cards that scroll into view no longer fade in on a weak device (each fade was a picture-sized GPU layer); lazy-list items declare their kind so Compose reuses a card for a card.
  1.5.0: a card no longer starts a press-effect collector and two animations of its own (the press effect is drawn from state that changes only while a finger is down), asks for its DeArrow title once and for the video's length only when thumbnails are off, its ⋮ button shares one icon,
  and Compose's content capture is switched off (it walked the whole screen tree at every change whenever the system offered it a capture session).
- Small and quiet on a weak device: about 7 MB APK, no background polling, no updater, ambient glow off by default, only sound is loaded while the app is not on screen.

## What was removed from TubeHaus

The self-updater and release check, the optional TubeHaus server sync (it kept a copy of your library on a server), the Discord and star prompts, the
Wellbeing section, Import / Google Takeout import / Export, the language and region choice (always English and US), SABR, Android Auto, Nearby devices, the TV
interface, and the desktop-only settings. SponsorBlock, DeArrow, Return YouTube Dislike and LRCLIB lyrics were removed in 1.0.0 and **are back** in 1.1.0, each behind a switch
(they send no account data, see below). The full list is in [AUDIT.md](AUDIT.md).

## Network

Always: YouTube and Google hosts (videos, search, images, sign-in), devices on your own network for Google Cast, and `127.0.0.1` for live-stream rewind.
The sign-in token is sent only to YouTube and Google hosts; **none of the hosts below ever gets a cookie, a token or an account identifier** (plain requests).

| Host | What for | What it is sent | Switch (Settings) |
|---|---|---|---|
| `raw.githubusercontent.com` (`tjshea90/yt-lite/main/clients.json`) | fixes for YouTube changes: the list of client versions the app presents to YouTube | nothing about you; once a day at most | About → Check for YouTube fixes |
| `sponsor.ajay.app` | SponsorBlock parts, DeArrow titles | the first 4 characters of a hash of the video id (the answer covers every video under that prefix) | Integrations → SponsorBlock, DeArrow |
| `dearrow-thumb.ajay.app` | the frame DeArrow's users picked | the video id | Integrations → DeArrow thumbnails |
| `returnyoutubedislikeapi.com` | the dislike estimate | the video id | Integrations → Show dislikes |
| `lrclib.net` | lyrics, when YouTube Music has no timed ones | the song's title, artist and length, only when lyrics are opened | Music → Lyrics from LRCLIB |

Switch them all off and the app talks to YouTube, Google, your TV and your own device only (plus the fixes file, if you leave that on).

## Install

Download the APK of the newest entry on the [Releases](https://github.com/tjshea90/yt-lite/releases) page and open it on the tablet (allow installs from your browser or file manager); the entries `m1-slim`, `m2-signin` and `m2c-quickjs` are early builds from before the rename.
The package is `io.github.tjshea90.ytlite`, so it installs **next to** the older "TubeHaus Go" build and does not share its data: sign in again.
The version code is the time of the newest commit, so a newer build always has a higher one (also after a squash-merge), and every build is signed with the same key: a newer APK installs over an older one.

## Build

JDK 21 and the Android SDK (platform 36, with the build-tools the Android Gradle Plugin asks for). No NDK is needed.

```
./gradlew :android:assembleRelease      # android/build/outputs/apk/release/android-release.apk (R8 + resource shrink, armeabi-v7a)
./gradlew :android:testDebugUnitTest
python3 tools/apicheck.py               # after assembleDebug: calls to APIs that Android 10 does not have
```

`-Pabi=all` keeps every CPU architecture (to try the app on an emulator or a phone).

The release APK is signed with `signing/ytlite.keystore`, which is committed on purpose with the password `android`: it only keeps every build's signature the same, it is
**not secret**. Anyone can therefore build an APK that Android accepts as an update to yours, and such an update could read the app's data, the encrypted sign-in tokens included. That needs you to
install that APK yourself, which is acceptable for a personal, sideloaded app (many hobby apps ship a debug key the same way); if you distribute it more widely, generate your own key, keep it out of
the repository (a CI secret) and note that switching keys means uninstalling the old build first, which deletes its local data.

## For contributors (and for Claude Code sessions)

`CLAUDE.md` and `HANDOFF.md` are the working notes: what is done, what is next, and how to resume after an interruption (`bash tools/resume.sh`,
`bash tools/checkpoint.sh "message"`). The finished history of the early milestones (M1 to M7) is in [`docs/history/`](docs/history/HANDOFF-archive-M1-M7.md), the tablet's measuring reports are in `docs/perf/`,
and what was audited, and why, is in `AUDIT.md`. CI publishes a Release only when a push to `main` ends with a `milestone(NAME): ...` commit (see "Branches and releases" in `CLAUDE.md`).

## License and attribution

GPL-3.0, see [LICENSE](LICENSE). Based on [TubeHaus](https://github.com/biolend83/tubehaus) by biolend83 (GPL-3.0); the QuickJS-based link solver uses
[yt-dlp's EJS solver](https://github.com/yt-dlp/ejs) (Unlicense, with meriyah ISC and astring MIT inside) in `common/ejs`. The Android libraries (Jetpack Compose, Media3, OkHttp,
Coil, Kotlin, quickjs-kt) keep their own licenses.

## Disclaimer

YT Lite is independent, free, open-source software. It is **not affiliated with, endorsed by or sponsored by YouTube or Google**; "YouTube" is a trademark of Google LLC. It does not
host or distribute any videos: they come straight from YouTube to your device. Downloaded videos are for your own viewing; their copyright belongs to their owners, and sharing or
re-uploading them is your own responsibility. It comes with no warranty. Use it in line with the laws where you live and the terms of the services it connects to.
