# AUDIT — speed / size / efficiency for the MT8168 tablet (Android 10 Go, armeabi-v7a, 2 GB)

Written during M3. Every number below was measured in the build container with the tools named next to it; nothing was run on a device
(there is no emulator here), so **what the tablet itself does is listed under "Not verified"**. Method: release build (R8 + resource shrink),
`apkanalyzer` (size, dex by package, with R8's `mapping.txt`), R8's `usage.txt` (what it removed), AGP's `intermediates/*art_profile`.

## 1. Numbers (release APK, armeabi-v7a)

| build | APK (bytes) | classes.dex (bytes) | note |
|---|---|---|---|
| upstream, all ABIs, fonts, SABR bundle | 12,214,353 | ~7.6 MB raw | baseline |
| M1 slim | 6,832,160 | ~6.43 MB | fonts, translations, SABR JS, V8, updater, upload job gone |
| M2c (sign-in + QuickJS solver) | 7,548,883 | | `libquickjs.so` 625 KB + sign-in |
| M3 start (after quality / data lines / Wellbeing / Import-Export) | 7,303,011 | 6,255,992 | |
| **M3 final (this audit)** | **6,967,066** | **5,984,812** | −336 KB (−4.6 %) vs M3 start, −582 KB (−7.7 %) vs M2c, −5.2 MB (−43 %) vs upstream |

Kotlin source: 87 files / 24.1 K lines / 1.38 MB, against upstream's 103 files / 42.2 K lines / 2.65 MB (the 13 translation tables alone were 0.92 MB).
App code in the dex (estimate, `apkanalyzer`): 1.28 MB, was 1.47 MB at M3 start.

Where the dex is now (apkanalyzer estimates, so they add up to about 5.1 MB): androidx.compose 1.52 MB · app 1.28 MB · media3 1.17 MB (exoplayer 454 KB, extractor 253 KB,
session 222 KB, common 153 KB, ui 50 KB) · kotlinx 171 KB · kotlin 138 KB · okhttp3 135 KB · coil3 92 KB · recyclerview 95 KB (pulled in by `PlayerView`) · okio 52 KB.
Outside the dex: `libquickjs.so` 625 KB (stored uncompressed, the link solver for a WebView that is too old), `yt.solver.lib.min.js` 46 KB, `PublicSuffixDatabase.list` 42 KB (OkHttp),
`resources.arsc` 56 KB, all `res/` 158 KB. The dex and the `.so` are stored uncompressed (AGP's default for minSdk 29: no extract step, mapped straight from the APK), so the APK size is also the install size.

## 2. What was removed, and why it matters on this tablet

(M4 note: SponsorBlock, DeArrow, Return YouTube Dislike and LRCLIB, removed in M3, came back with a switch each; see sections 3 and 5.)

| removed | why |
|---|---|
| SABR (host, live, index, check; `Sabr.host` was permanently null, so every branch was dead) | a 10 MB JS bundle + QuickJS heap up to 1 GB was the 4th fallback; gone since M1, the dead Kotlin around it now too (`LiveDvr` keeps its own 127.0.0.1 playlist server) |
| Android Auto / voice browse (`CarLibrary`, `ArtProvider`, MediaBrowser/Library service) | needs Google Play Services / a car; `PlaybackService` is a plain `MediaSessionService`, `SessionPlayer` keeps Next/Previous on the notification and headset buttons |
| Nearby devices (LAN UDP peers of other TubeHaus apps) | a network data line to non-Google peers, useless with one device |
| TV UI (`TvApp`, `TvBrowse`, `TvWatch`, `tvMode`, leanback manifest bits, banner) | the tablet has a touch screen; `TV`/`TOUCH` are top-level `const val`s so kotlinc inlines them and R8 folds the leftover branches (proof below) |
| desktop-only `Platform` flags and Settings rows: tray, autostart, always-on-top, keyboard shortcuts, sound output, "memory for the video", hidden pointer, "Open"/"Save as one file" in Downloads | unreachable on Android (their `Platform` flags were false); 8 dead `Settings` fields went with them. Old settings files still load (`ignoreUnknownKeys`) |
| `coreLibraryDesugaring` | the dex had no `j$` (desugared library) classes: nothing used it, and minSdk 29 has `java.time` natively. One build step less |
| `androidx.webkit` dependency | no import anywhere; R8 had already dropped it from the dex |
| `kotlin/**.kotlin_builtins` in the APK | metadata only `kotlin-reflect` reads; there is no reflection in the app (−12 KB) |
| 104 unused imports | hygiene (no size effect) |

Proof that the TV branches fold: `android/build/outputs/mapping/release/usage.txt` (R8's list of what it removed) has 15 entries for `TvSettingsScreen` / `tvKey` (the function and its generated lambda classes); across the app R8 removed 228 whole classes and members of 1,086 more (largest groups: `PlayerControlsKt` 48 classes, `SettingsScreenKt` 21,
`PlayerExtrasKt` 17). The source still has the `if (TV)` / `if (!TOUCH)` branches (about 100 lines of them in `SettingsScreen`, `App`, `PlayerControls`); they cost nothing in the APK.
Deleting them from the source is cosmetic and was left alone to keep the diff reviewable.

## 3. Changes that affect speed or memory while the app runs (by reading the code and the platform, not by measurement)

* **Ambient mode default OFF.** Its glow draws a large blurred layer around the video almost every frame; on this tablet's GPU (the tablet's own hardware sheet, 2026-12-03, says **Mali-G52 MC2**; an earlier version of this line guessed a PowerVR GE8300 from the SoC name, which was wrong) that is the most expensive thing the player UI does. Still a toggle.
* **Background play loads sound only.** When the app is not on screen the player drops the video track (no download, no decode) and brings it back on return (`AndroidPlayer.onScreen`, driven by `MainActivity.onStart/onStop`).
* **Per-card Compose overhead.** Every video card used to install a middle-click `pointerInput`, hover tracking and a hover-preview player hook (mouse features): replaced by one touch-only `pressable` modifier. Fewer pointer-input nodes per list item = less composition and less input dispatch while scrolling.
* **Baseline profile** (`android/src/main/baseline-prof.txt`): hand-written wildcard rules for the app, ExoPlayer/media3, OkHttp, Okio, Coil, serialization, QuickJS, Kotlin and coroutines. After AGP/R8 the profile has 29,356 rules (was 10,401: the libraries' own). ART compiles them in the idle, charging background compile, so the first screens and the first video stop running in the interpreter/JIT on four Cortex-A53 cores. A recorded profile (Macrobenchmark on the tablet) would be better; this cannot be recorded in a container.
* **Kotlin null-check calls off** (`-Xno-param-assertions -Xno-call-assertions -Xno-receiver-assertions`): fewer instructions per call in the app's own code.
* **M4, from the first on-tablet report (MT8168 "alps 711", Android 10 Go, 1954 MB, heap limit 128 MB, 600x973 at 170 dpi, hardware H.264/VP9/HEVC to 1080p30, AV1 software only, WebView 74).** What the numbers changed, all by reading the code (none measured):
  * `DefaultRenderersFactory.setEnableDecoderFallback(true)`: when the MediaTek hardware decoder will not start (still held by another app, say) ExoPlayer takes the next decoder (software) instead of ending the video with an error.
  * ~~Pictures decode as RGB_565 on weak devices~~ **(corrected in M5)**: `allowRgb565(weak)` is set, but Coil only turns a picture into RGB_565 when it would otherwise be an ARGB_8888 JPEG; on Android 8+ the default is a **hardware bitmap** (`Bitmap.Config.HARDWARE`, kept in graphics memory, not in the 128 MB Java heap, and uploaded once), so the line only touches the pictures that must be readable (`allowHardware(false)`: cover colours). Read from Coil 3.2.0's classes (`javap`), not run. Hardware bitmaps are the better case here; do not add `allowHardware(false)` globally.
  * `setWakeMode(WAKE_MODE_NETWORK)`: CPU and Wi-Fi lock held only while playing, so background play with the screen off does not run dry when the tablet naps between two network reads (`WAKE_LOCK` was already in the manifest).
  * **The link solver never makes an ordinary play wait**: `Cipher.readyWithin(8 s)` runs the solver in a job of its own; when the account's player is the first choice and the solver is cold (about 20 s for a player it has never read, a few seconds for the kept copy), the video plays the usual way at once and the solver finishes in the background for the next one. Videos only the TV client can play (age-restricted, some labels) still wait, as nothing else can play them. The QuickJS thread runs at background priority, so reading a player does not stutter the picture or scrolling. (In the default "When Premium is found" mode the solver is not on the normal path at all: the 20.3 s in the report was the diagnostics button's own cold read.)
  * ~~Lighter video picture (off by default)~~ **replaced in M5 by the opposite default**: the video is on a `SurfaceView` on every Android version, and Settings → Player → **Compatible video picture** (default off) brings the old `TextureView` back. See "M5" below.
  * The report now carries facts for the next round: the video surface in use, the decoder, format, frame rate and **dropped frames** of the last video, the app's own memory (Java / native / graphics), how the link solver got ready (kept copy vs first read, and how long), the "Play with the account" mode, the ad kinds the TV answer lists and the answer's own login flags.
  * Looked at and left alone: 720p60 H.264 (inside the decoder's 1080p30 budget, and "highest bitrate" is what was asked; the dropped-frames line will say if it is too much), Coil's memory cache (already 12 % and no crossfade on a weak device), the audio processor (already a plain copy when no effect is on), thumbnail sizes (480x360 for a 600 px card is already the nearest YouTube size), the phone layout (565 dp wide in portrait is compact, landscape gets 2 columns).
* **Data lines cut to what is needed** (M3, partly reverted in M4): the TubeHaus server sync, the GitHub API release check and the Discord/star prompts are gone for good. SponsorBlock, DeArrow, Return YouTube Dislike and LRCLIB lyrics were removed in M3 and are **back in M4 behind one switch each** (Settings → Integrations, Music), because they are useful and send nothing about you (section 5). Each lookup is lazy (only for what is on screen or playing), bounded (DeArrow: 4 concurrent requests, ≤ 4,000 answers kept; dislikes ≤ 500; lyrics ≤ 40 songs; SponsorBlock ≤ 200 parts per video) and unauthenticated.
* **Cleartext HTTP only to 127.0.0.1** (the live DVR playlist server); everything else must be HTTPS (`network_security.xml`).

* **M5 — hardware audit pass** (the user's request on 2026-12-03 with the tablet's own sheet: **MT8168B, Mali-G52 MC2 GPU, 4x Cortex-A53, 600x973 @ 170 dpi, `ro.config.low_ram=true`, memory class 128 MB, Android 10 Go with a 32-bit system image**). Three read-only audits (player pipeline, Compose UI, startup/data/network) and the Compose compiler's own reports were read; each finding was checked in the code before a change. **Nothing below was measured on the tablet.**
  * **The video is on a `SurfaceView` by default** (`AndroidPlayer.View()`, switch "Compatible video picture"). On a `TextureView` every decoded frame is copied through the GPU into the app's own window and wakes the UI thread; a `SurfaceView` is composed by the display hardware (the HWC), so the Mali-G52 and the four small cores do nothing per frame. Android's documentation (read 2026-12-03): since Android 7 a SurfaceView's position is updated in step with the other views, so moving and scaling it (the mini-player fold, page slides) are fine; **a fade (alpha between 0 and 1) is ignored below Android 14**, so on a fade the video pops instead of fading. `WatchSheet` already lays the video out per frame. The report's *Video picture* line says which one was used.
  * **"Best available" is 720p on this panel** (`Quality.fitsPanel`: a picture up to a quarter bigger than the panel's short side counts as fitting; 600 px -> 720p fits, 1080p does not). Before, the rule was "no taller than the short side", which gave 480p stretched up to 600 px.
  * **The player's clock** woke the main thread every 2 s for ever, also in the background with nothing playing: it now runs (twice a second) only while the player plays or loads (`AndroidPlayer.tick`).
  * **The resume point** was saved every 5 s of playback, each time re-encoding and rewriting the whole library file (history up to 3,000 and positions up to 5,000 entries, up to ~1 MB) on a tablet whose flash and four cores also feed the player: now every 15 s, at once on pause, when the app leaves the screen and when another video opens (`Playback.saveResume`).
  * **Files**: `Store.flush()` (activity `onStop`, on the main thread) re-encoded and rewrote all six JSON files whether changed or not; a file is now written only when it holds something other than what it last read or wrote (`JsonFile.onDisk`, `JsonFileTest`).
  * **Main thread**: DeArrow (default on) parsed every answer on the UI thread and kept up to 400 whole parsed answers (a live probe: one answer is ~16 KB of JSON; the parsed trees on a long browse were tens of MB of a 128 MB heap): parsed on Default, only in-flight answers kept, and the one `Brand` per video is what stays. `YouTube.details/search/channel/comments/...` walked their (hundreds of KB) JSON on the caller's thread = the main thread, while a video opens and mid-scroll: now on Default. Regexes that were compiled per entry/per candidate (`rss`, `Learn`, `ago`, `Format.audioContent`) are compiled once.
  * **RSS feed**: one 404/5xx/dropped connection from one channel switched RSS off for EVERY channel for an hour, sending each to its full channel page (a big answer each, 8 at once, on a 128 MB heap); now three failures in a row are needed.
  * **Start-up and first play**: the HTTP client (TLS trust store) is built on a background thread beside the start-up; the system's codec list (two scans before, one now) and the decoders' limits are read in the background, and `decodes()` is memoised (it was ~25 formats x all decoders x a copy of their capabilities on every play).
  * **Pictures**: Coil decodes on two background-priority threads (`TubeApp.decoders`; its own choice is up to four at normal priority, competing with the UI and render threads while a list is flung). A thumbnail may arrive a moment later in a fast fling; a frame should not.
  * **UI**: no `BoxWithConstraints` (a sub-composition per row, composed while the list measures) under each `VideoRow`; the music mini-player's lyric clock (`withFrameMillis`, one wake-up per screen refresh for as long as a song plays) runs only when synced lyrics exist and, for the one-line mini player, four times a second; the auto-hiding bars animate their size in 150 ms instead of the ~0.3 s spring (every frame of that the Scaffold measures the page again).
  * **Memory pressure**: `onTrimMemory` also drops the prefetched stream links and watch-page data (up to 12 + 30 entries).
  * **10-bit formats** (VP9 profile 2, 10-bit AV1: the "HDR" ones) are only picked when a hardware decoder lists a 10-bit profile (`decodes()` could not tell before and the picture would have come from the software decoder).
  * **Opt-in, off by default: Settings → Player → "Smoother video decoding"** (Android 6-11): ExoPlayer's asynchronous MediaCodec queueing. Media3 1.7.1 turns it on by itself only from Android 12 (read in `DefaultMediaCodecAdapterFactory`'s bytecode); Google's advice is to enable it per device where frames drop. It is a switch because nobody has run that decoder path on this MediaTek chip; the report says whether it is on, and "dropped frames" says what it did.
  * **Measuring for the next round** (the report, Settings → YouTube account → Copy report): the lines *Start: the first picture N ms after the process was created*, *Smoothness since the app started: N frames drawn, average x ms. Late (over 17 ms): …* with *What the late frames spent most time on:* and *Slowest:* (`FrameStats`), *Video picture:*, *Decoder queueing:*, *Last video: …, decoder …, dropped frames N*, and under each *H.264/VP9/AV1/HEVC decoders:* line one line per hardware decoder with the frame rates it takes at 720p/1080p, its level, how many instances it can run at once, its extras and its performance points (`TubeApp.decoderDetail`).
  * **Looked at, no change**: the Compose compiler's reports (1637 composables, 986 skippable, none restartable-but-not-skippable; the 160 unstable arguments are the one `AppState`, compared by identity; a stability config would make `equals` deep over 5000-entry maps and slow things down); the baseline profile is in the release APK and `ProfileInstaller` is wired. **Candidates for the next round, if the report's frame timing points at them**: the per-card effects (`dismissed` collects three flows per card, `pressable` two animations and an interaction collector); the seek bar drawn by recomposition (`Track`); the 2 Hz recomposition of `PlayerBox` / `Controls` / `MiniPlayer` (PlayerState is unstable); the `arrive` fade on every new card; Shorts' three composed pages reading the player state; `Net.get` cannot cancel a running request; a startup profile for dex layout; an async queueing default for this chip if the switch above proves itself.

## 4. Looked at and left alone (with the reason)

* Custom ExoPlayer extractor/subtitle lists (~100 KB of dex): the default factories are referenced by name; a custom build trades risk for 1.4 % of the dex.
* Dropping `media3-ui` (`PlayerView`, `SubtitleView`, `AspectRatioFrameLayout`: 50 KB + recyclerview 95 KB): would mean writing a video surface and subtitle renderer; not without a device to test on.
* `PublicSuffixDatabase.list` (42 KB compressed, OkHttp) and the license files (30 KB): 0.6 % of the APK; excluding the first is only safe if nothing ever asks OkHttp for a registrable domain, which cannot be proven without running the app.
* `MANAGE_EXTERNAL_STORAGE` permission: only used when the user picks a download folder outside the app's own; has no effect on Android 10 (it was introduced in API 30).
* `Platform` members that only Cast (a TV on the Wi-Fi) still implements (volume, mute): not dead.
* Taste-profile export/import (Settings → Your data → What the app learned about you): you listed three rows, this is another feature; say the word and it goes.
* The loopback server for live-stream rewind (`LiveDvr`: 127.0.0.1 only, one thread per connection, no password): it only carries public live-stream playlists and segments (no cookies, no tokens) and
  is the small replacement of upstream's own server, so the worst another app on the tablet can do is open connections and waste memory. A cap on handler threads could break rewind in ways that
  cannot be tested here, so it stays as it is.
* Background play is sound only: when the app is not on screen the video track is switched off (the hardware decoder is released: a 2 GB Go tablet kills what it has to hold), and coming back switches it on.
  A short detour (the system folder picker, say) can therefore stall the picture for a moment until the next sync sample. A deliberate trade-off.
* The resume bar on a thumbnail reads the position once, as the card is built (upstream's behaviour; observing it would recompose every card on every save). Lint's `StateFlowValueCalledInComposition` is suppressed there with a comment.

## 5. Network surface after this audit

youtube.com / youtubei / googlevideo.com / ytimg.com / google.com / googleusercontent hosts (the app's job), LAN Google Cast discovery (mDNS, local), 127.0.0.1 (live DVR),
and these other hosts, every one of them reached with a plain `Net.get` (no cookie jar, no `Authorization` header; the account's token is added only inside `InnerTube.call` for the TV client, whose host is youtube.com):

| host | when | what leaves the device | switch |
|---|---|---|---|
| `raw.githubusercontent.com/tjshea90/yt-lite/main/clients.json` | at most once a day | nothing about you (a plain GET) | Settings → About → Check for YouTube fixes |
| `sponsor.ajay.app` (SponsorBlock `skipSegments`, DeArrow `branding`) | a video plays / a card is shown | the first 4 hex characters of the SHA-256 of the video id (65,536 buckets): the server cannot tell which video | Integrations → SponsorBlock, DeArrow |
| `dearrow-thumb.ajay.app` | a card whose DeArrow thumbnail exists | the video id (the thumbnail API needs it) | Integrations → DeArrow thumbnails |
| `returnyoutubedislikeapi.com` | the watch page's like/dislike buttons | the video id | Integrations → Show dislikes |
| `lrclib.net` | only when lyrics are opened and YouTube Music has no timed ones | the song's title, artist and length (User-Agent `YT Lite`) | Music → Lyrics from LRCLIB |

`IntegrationsTest` checks what the first two send (the SHA-256 vectors, the prefix of a known id) and how each answer is read; it does not go online.
No analytics, crash reporting, ads, push or Firebase libraries are in the app (dex scan of every package: no firebase, gms, sentry, facebook, adjust, crashlytics, appsflyer, mixpanel, amplitude, bugsnag, datadog; `com.google.*` is Guava 62 KB (media3 needs it) and 1.6 KB of Accompanist, `androidx.media3.exoplayer.analytics` is ExoPlayer's local event listener, not telemetry).

## 6. Not verified (needs the tablet)

* Everything on-device: cold start time, PSS, scrolling smoothness, whether ART actually uses the profile, battery.
* Playback at the new default 720p on each network type, the "next best" fallback on real videos, Premium formats and VP9 decode on the MT8168.
* Google sign-in end to end (token poll after approval), the QuickJS solver against a real player script, `libquickjs.so` loading on armv7.
  1.1.2's account check tells Premium Lite (no ads on normal videos, ads kept on music) from full Premium (none anywhere) from no membership (ads on normal videos) by the ad placements in the TV client's answers for one music video and up to three normal ones. That was a prediction from how Google describes Lite (its help page: ads may still appear on music content; no "high quality audio and video"); the user's own Premium Lite account then showed exactly it on the tablet (2026-12-03: no ads on the three normal videos, a start ad on the music one, `logged_in=1`, no Premium formats). A full Premium account has never been tried. The report's first part now shows in seconds; only the link-solver line waits for the script read.
  1.1.0's sign-in dialog stayed on the code after the approval at google.com/device (the user's report); 1.1.1 moves the Keystore/diagnostics work off the main thread, time-boxes the Keystore save, and shows a status line + an "I approved it: check now" button + a secret-free "Sign-in log" in the report. The cause was not observed: whether 1.1.1 cures it is unverified until the tablet runs it.
* The side effects of turning ambient mode off and background play to sound-only (both intended; neither could be watched running).
* M4: whether the TextureView drops frames at 720p60 on this GPU (and whether "Lighter video picture" cures it without breaking the mini-player fold), RGB_565 banding, that `readyWithin(8 s)` is the right patience for the kept-copy read on the A53 cores, SponsorBlock's auto-skip timing (the player ticks twice a second), the DeArrow frames' cost on a long feed.
* M5: **all of it**. That the SurfaceView is smoother than the TextureView on this tablet (expected from how the display pipeline works, not seen) and that nothing looks wrong in the mini-player fold or the page slides (a fade now pops the video; if it looks bad, Settings → Compatible video picture), that 720p60 H.264 plays without dropped frames, that two background-priority decoder threads do not leave thumbnails visibly late in a fling, that the 15 s resume save loses nothing a person would miss (a pause, the Home button and opening another video all save at once; a crash or kill can lose up to 15 s), the shorter bar animation, "Smoother video decoding" in either state, and every unit of the numbers above.

## 7. How to measure on the tablet (for the next session)

In the app: Settings → YouTube account → the report (Probe) now ends with the device lines: *Video picture*, *Last video: … dropped frames N* (play a video for a minute first), *App memory now*, and the solver line says
whether the player came from the kept copy or was read for the first time and how long it took. Paste it back to the next session.
M5 adds: *Video picture:* (SurfaceView or TextureView), *Decoder queueing:* (synchronous or asynchronous), *Start:* (time of the first picture after the process was created), *Smoothness since the app started:* (frames drawn, how many were late: over 17 / 33 / 100 / 700 ms; then *What the late frames spent most time on:* = input, recomposition and animation, layout, drawing (recording), upload to the GPU, GPU commands, waiting for the GPU, UI thread busy before the frame, each with its summed milliseconds; and *Slowest:* = the five worst frames with their dominant step) and, after each *<codec> decoders:* line, one line per hardware decoder (frame rates at 720p and 1080p, level, instances at once, adaptive/tunneled/secure/low-latency, performance points). Scroll Home for a while and play a video for a minute before copying it; the lines only count what happened since the app started.

```
adb shell am start -W io.github.tjshea90.ytlite/.MainActivity          # TotalTime = cold start
adb shell dumpsys meminfo io.github.tjshea90.ytlite                    # PSS after the home page settles (budget ≤ 90 MB idle)
adb shell cmd package compile -m speed-profile -f io.github.tjshea90.ytlite   # force the profile compile now instead of waiting for idle
adb shell dumpsys package io.github.tjshea90.ytlite | grep -i "status="       # confirm "speed-profile"
adb shell dumpsys gfxinfo io.github.tjshea90.ytlite                    # jank while scrolling Home
```

## 8. Review and lint (final pass)

* **Code review** (the `code-review` skill, "high", over the whole branch against `main`): no confirmed correctness bug. Findings acted on: the lyrics cache and its "none found" set are bounded now (40 / 200 entries);
  `versionCode` is the newest commit's time instead of a commit count (a squash-merge could have made a count smaller than an installed build, and Android refuses that as a downgrade);
  the client-list check no longer fires twice at start nor more than once an hour while it fails (offline, or the file not on `main` yet); picture-in-picture is only attempted where the device has it (Go has not);
  `Remote.clients` and the weekly workflow both refuse oversized or control-character text in the list; checkpoint commits use the session's own trailers.
  Findings accepted and written up above: the committed signing key (README, NOTICE and the final report say what a public repository means for it), the loopback server, the sound-only background trade-off.
* **`./gradlew :android:lintRelease`** (the full lint; the release build only runs the fatal subset): before this pass 6 errors in 3 kinds, none a crash on Android 10. `NewApi` ×4 in `Haptics` (API-30 vibration
  primitives: guarded by `SDK_INT >= 30`, but not where lint could see it; now in a `@RequiresApi(30)` helper), `MissingClass` ×1 (the manifest's override of `androidx.startup.InitializationProvider` that removes EmojiCompat's
  start-up task: the class is in the dex, lint just cannot see that library on its compile classpath; `tools:ignore`), `StateFlowValueCalledInComposition` ×1 (above). The warnings that remain are style (`ObsoleteSdkInt`, `UseKtx`,
  `AutoboxingStateCreation` hints…) and have no size or speed effect worth a risky edit.
* **`tools/apicheck.py`** (calls in the dex to APIs Android 10 lacks): its "0 unreviewed" in the earlier notes did not cover the app's own code, only third-party prefixes (the script came from another app and still named that app's
  package). Fixed: `app.ytlite` is checked now. The app's own calls to newer APIs are six, all behind an `SDK_INT` check or a `@RequiresApi` helper (picture-in-picture auto-enter ≥ 31, `isExternalStorageManager` ≥ 30,
  vibration primitives ≥ 30, vibration attributes ≥ 33) and are listed in the script's allowlist with that reason; lint's `NewApi`, which does see guards, reports 0 errors. A new unguarded call from our code now fails the script.
