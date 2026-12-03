# HANDOFF — YT Lite (repo `tjshea90/yt-lite`, public) — source of truth for cold resume; keep it accurate

## Status
- Phase: **M1 slim build, M2 sign-in, M2c QuickJS solver, M3 "YT Lite" (milestone `m3-ytlite`, APK 1.0.0 sent), M4 (v1.1.0: restored SponsorBlock/DeArrow/RYD/LRCLIB behind switches + hardware pass
  for the MT8168; milestone `m4-features-hw`), M4b (v1.1.1: the sign-in dialog no longer waits on the main thread and tells what it is doing; milestone `m4b-signin`; the user confirmed it works) and M4c
  (v1.1.2: the account check tells Premium Lite from Premium and shows its facts in seconds; milestone `m4c-lite`) are DONE IN CODE, verified by build/tests/lint/apicheck only.** What is left is the user's:
  install 1.1.2 on the tablet and report what the check's `Ads:` line says (see "Not verified" and NEXT STEPS M4c), and merge the branch (NEXT STEPS 8).
  NOT run on a device (no emulator in the container): the user's tablet is the first real test of everything.
- Repo: https://github.com/tjshea90/yt-lite — **the user renamed it from `tubehaus-go` and made it PUBLIC on 2026-12-02** (`gh api repos/tjshea90/yt-lite`: `private:false`, default branch `main`, no pull request exists). `origin` points at it.
  The branch `ccr-08246583-9xx85y` is NOT merged: `main` still holds M2c (CI Releases exist only for m1-slim, m2-signin, m2c-quickjs). It is the only branch this session may push to; the user merges; nothing here opens a PR unasked.
  Local checkout in the first cloud session: `/home/user/tubehaus-go`. New session: `add_repo` tjshea90/yt-lite (push) → `git clone https://github.com/tjshea90/yt-lite /home/user/yt-lite` → `bash tools/resume.sh`.
  The repo being public: a scan of the whole history (2026-12-02) found no token, cookie, private key or personal address; all 75+ commits are authored `Claude <noreply@anthropic.com>`; the only key-shaped literal is YouTube's public InnerTube web key inside the old SABR bundle (history only, deleted in M1); the committed `signing/ytlite.keystore` (password `android`) is public BY DESIGN, see README "Build" for what that means (anyone can sign an APK that installs over yours: install only from your own build/Releases).
- Upstream: biolend83/tubehaus branch `android-app` @ `e0d7d8c` (read-only clones may exist at `/home/user/biolend83/tubehaus-android`;
  re-clone with `GIT_LFS_SKIP_SMUDGE=1 git clone --depth 1 --branch android-app https://github.com/biolend83/tubehaus`).
  The upstream `main` branch is the *server/web* app — NOT what we want. Commit `a12f01c` = pristine import (diff against it = our changes).
- Container: Android SDK platforms 29/34/36/37.0 + build-tools 34/35/36; NO NDK (fine: V8/`thv8` only builds when `android/v8/lib/libv8_monolith.a` exists),
  no emulator. Gradle wrapper 9.3.0, JDK 21. A release build takes ~6 min. `apkanalyzer`: `/opt/android-sdk/cmdline-tools/latest/bin/apkanalyzer`
  (run with `JAVA_TOOL_OPTIONS= _JAVA_OPTIONS=`).
- Reference clones for research (read-only, may be gone): `/home/user/ref/yt-dlp`, `/home/user/ref/MediaServiceCore` (SmartTube's engine, OAuth device flow).
- The cloud session that built this may be bound to the *Tube* repo: hooks in `.claude/settings.json` then do not fire here →
  `bash tools/autosave-loop.sh start` (resume.sh does it) and `bash tools/checkpoint.sh "msg"` by hand after every unit of work.

## What the app is (upstream facts, so you don't have to re-read)
- Kotlin 2.2, AGP 8.10.1, Compose BOM 2025.06.01, Media3 1.7.1, OkHttp 5.4, Coil 3.2, quickjs-kt 1.0.5. ~46K LOC Kotlin.
- Own InnerTube engine: `common/src/app/ytlite/engine/InnerTube.kt` (`Clients`, `InnerTube.headers/context/call` — auth headers go in `headers()`),
  `common/jvm/app/ytlite/engine/YouTube.kt` (search/channel/next/player; player order VISIONOS → IOS_PRODUCER → KIDS → SABR → TV(Cipher) → ANDROID_VR),
  `Net.kt` (single OkHttpClient, `Net.get/post`), `Cipher.kt` + `android/.../WebSolver.kt` (EJS solver for the TV client, hidden WebView),
  `Sabr*.kt`/`JsSabr.kt`/`WebSabr.kt` + `common/sabr/*.js` (SABR front door; a 10 MB JS bundle run in QuickJS or a WebView).
- Playback = DASH manifest built on-device (`Dash.manifest`) → ExoPlayer (`android/.../AndroidPlayer.kt`). Quality/decoder filtering (`decodes()`) exists only on TV upstream.
- Upstream deliberately has NO Google sign-in ("no account"); sign-in is our new feature.
- Upstream applicationId `io.github.biolend83.tubehaus`, minSdk 25, compileSdk/targetSdk 36, all ABIs, Pretendard variable font,
  ~920 KB `Strings.kt` with 13 translation tables, Android Auto/Cast/TV UI, 15-min background UploadAlerts job, self-updater (downloads upstream APKs!).
- `clients.json` (repo root) is fetched daily by `Remote.kt` from upstream GitHub: upstream's live fix channel for YouTube client changes — KEEP.

## Baseline (unmodified upstream, release build, R8 on) — measured
| thing | compressed in APK | raw |
|---|---|---|
| **APK total** | **12,214,353 B (11.6 MiB)**, 411 entries | 29.3 MB |
| classes.dex (+classes2.dex 95 KB) | 3.61 MB | 7.6 MB |
| assets/PretendardVariable.ttf | 2.96 MB | 6.7 MB |
| assets/sabr-lite.js | 1.21 MB | 10.0 MB |
| lib/*/libquickjs.so (arm64 896 KB, x86_64 878 KB, x86 840 KB, armv7 625 KB) | 3.24 MB (armv7 alone 0.63 MB) | same |
| resources.arsc | 0.60 MB | |
| small assets (yt.solver.lib 46 KB, sabr-page 35 KB, PublicSuffixDatabase 42 KB, …) | ~0.2 MB | |
APK size is NOT the main risk on this device (budget < 40 MB). The real risks: heap/buffers (README says buffer "sized for 8K"; load control
allows 60 s–300 s and up to 400 MB!), SABR's JS engine memory, background work, startup, and decoder choice (MT8168 = H.264 hw; VP9/AV1 unconfirmed).
**After M1 (measured):** APK **6,832,160 B** (−44 %), 392 entries; classes.dex 6.43 MB (stored uncompressed: minSdk ≥ 28), resources.arsc 63 KB (was 603 KB),
yt.solver.lib 46 KB, PublicSuffixDatabase 42 KB, only `lib/armeabi-v7a/libandroidx.graphics.path.so` (7 KB) as native code; no font, no sabr, no quickjs.
Signed with the committed key (SHA-256 `b8a75a97…4744d`; M3 re-generated it as `ytlite.keystore`); package `io.github.tjshea90.tubehaus.go` (M3: `io.github.tjshea90.ytlite`), versionName `2.5.0-go1` (M3: `1.0.0`), minSdk 29, targetSdk 36.
**After M2c (measured):** release APK **7,548,883 B** (+667 KB: `libquickjs.so` 625 KB stored uncompressed + quickjs-kt classes), `apicheck.py` still 0 unreviewed, signature verified.
**After M2 (measured):** release APK **6,881,312 B** (+49 KB for sign-in; same signature/package), `apicheck.py` 0 unreviewed (239 androidx version-gated refs), 19 unit tests green (`AccountTest` 10, `ServerAddressTest` 9).
Debug APK (unminified) is 42.7 MB — that is NOT what ships. The dex (6.4 MB) is now the bulk: Compose + Media3 + app code; further cuts need R8 audits (M3).

## Decisions (M1)
- Single module `:android` (drop `:desktop`, iOS, packaging, fastlane, docs, `common/fonts`). Keep `common/src` + `common/jvm` + `common/ejs`.
- (M1 values, renamed in M3 — see Status) applicationId `io.github.tjshea90.tubehaus.go`, label "TubeHaus Go", minSdk 29, targetSdk 36, `abiFilters armeabi-v7a`, English-only resources
  (`Strings.kt`: `tr(s) = s`, translation tables deleted), system font (no Pretendard), signed with committed `signing/tubehaus-go.keystore`
  (storepass/keypass `android`, alias `tubehausgo`).
- REMOVE: UploadAlerts (15-min JobScheduler = polling), self-updater/`installUpdate` + FileProvider + REQUEST_INSTALL_PACKAGES (would fetch upstream APKs),
  V8 native path (arm64-only), SABR JS bundle (10 MB JS, QuickJS heap up to 1 GB on a 2 GB device — OOM risk). SABR was the 4th fallback; TV(+Cipher)
  and ANDROID_VR remain, and the signed-in TV client covers age/login-gated videos.
- KEEP: `clients.json` daily refresh (drop only the release-check part), Cast, MediaSession service, Coil, quickjs-kt only if still referenced.
- Runtime tuning: load control ~15 s min / 40–50 s max, byte cap ≤ 32 MB, back buffer 5 s; apply the `decodes()` (hardware decoder + size/rate) filter on
  every device, default ≤ 720p H.264 (+ AAC), 480p on mobile data; progress ticker only while playing; bounded Coil memory/disk cache; `onTrimMemory` clears
  caches; baseline profile (hand-written wildcard rules, unmeasured).

## Sign-in design (M2: BUILT, see "As built" below the plan)
- **Option A (primary) — TV device-code OAuth**: scrape the YouTube-on-TV client id/secret at runtime from `youtube.com/tv` → base.js (never hard-code),
  `POST https://www.youtube.com/o/oauth2/device/code` → show `user_code` + `youtube.com/activate` (user approves on any phone/PC; no password and no WebView on
  the tablet) → poll `…/o/oauth2/token` (grant `urn:ietf:params:oauth:grant-type:device_code`) → refresh token. Bearer is accepted by the **TVHTML5** InnerTube
  client only (`Authorization: Bearer …` in `InnerTube.headers` when `client == TV`). Premium ⇒ no start-ad wait on TV; "1080p Premium"/enhanced bitrate
  (itag 616, VP9, HLS with audio 235) appears in the TV `player` response for Premium accounts. Premium status check: WEB `next` topbar logo `YOUTUBE_PREMIUM_LOGO`.
  **LIVE-VERIFIED from the container (2026-12-02), no account involved:** `GET https://www.youtube.com/tv` (UA `Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version`)
  → `<script id="base-js" src="/s/_/kabuki/_/js/k=kabuki.base_cr…/m=base">` (1.1 MB) contains exactly one block
  `{clientId:"<id>.apps.googleusercontent.com",<minified key>:"<24-char secret>",scopes:"http://gdata.youtube.com https://www.googleapis.com/auth/youtube-paid-content"}`
  (regex `\{clientId:"([-\w]+\.apps\.googleusercontent\.com)",\w+:"([-\w]+)",scopes:"([^"]*)"`; the old MediaServiceCore pattern with `clientSecret:` no longer matches).
  `POST https://www.youtube.com/o/oauth2/device/code` JSON `{client_id, scope, device_id:<random hex>, model_name:"ytlr::"}` → HTTP 200
  `{device_code, user_code (12 chars), verification_url:"https://www.google.com/device", expires_in:1800, interval:5}`.
  **Also verified live through the app's own code (2026-12-02, `TUBEHAUS_LIVE=1 ./gradlew :android:testDebugUnitTest --tests '*LiveAccountTest*' -i`):** `Account.begin()` scraped the TV client and got a real 12-character
  device code (page google.com/device, interval 5 s) and `Account.poll()` got `authorization_pending` → `PENDING`. (The "Log.isLoggable not mocked" stack trace in that log is OkHttp probing for Android under a JVM test: harmless.)
  NOT verified (needs the user's account): the token poll after approval (`POST /o/oauth2/token`, `grant_type=http://oauth.net/grant_type/device/1.0`,
  refresh with `grant_type=refresh_token`), Bearer on TVHTML5 `/player`, whether Premium formats then appear.
- **Option B (optional, later) — WebView Google login** capturing cookies → SAPISIDHASH headers for WEB clients. Depends on the tablet's WebView version.
- Security: tokens only encrypted (Android Keystore AES-GCM) in app-private storage, never logged/printed/committed/sent anywhere except youtube.com/google.com hosts;
  never ask the user to paste secrets in chat. Sign out = delete tokens (+ revoke).
- **As built (M2):**
  - `common/jvm/app/ytlite/engine/Account.kt` — `object Account`: `begin()` (scrape TV client → device code), `poll(d)`, `bearer(force)` (refresh when <120 s left; lock;
    offline keeps a token that still has time; `invalid_grant` → signed out), `signOut(revoke)`, `probe(extra)` (diagnostics report, no secrets), `premium` (persisted with the
    tokens as `"prem"`; set when Premium-labelled adaptive formats are seen; reset by a new sign-in/sign-out), `kept` (false = vault failed, tokens in memory only).
    Tokens: JSON `{v,access,refresh,exp,cid,sec,scope,since,prem}` via `TokenVault`. The 401 path: `InnerTube.call` retries ONCE with `Account.bearer(force=true)`.
  - `android/.../Vault.kt` — `TokenVault` on Android Keystore AES-256-GCM (`filesDir/account.bin`, alias `ytlite-account` (was `tubehaus-go-account` before M3), atomic write). Attached in `TubeApp.init`.
  - `InnerTube.call`: `Authorization: Bearer …` ONLY for `Clients.TV`; test hook `InnerTube.baseUrl`.
  - `YouTube.kt`: `accountMode` ("auto"|"always"|"off", Settings → "Play with the account"); `accountFirst()` = signed in && Cipher.available && (always || premium) → TV player FIRST
    (no start ad; Premium formats if delivered); the TV fallback is also tried for age-restricted videos whenever signed in.
  - `AndroidPlayer.item()`: Premium-labelled video format with an index range that the device decodes is put first in the codec order; `decodes()` skips the screen-size cap for it.
  - UI: Settings → "YouTube account" (`ui/AccountDialog.kt`: code + "Open the page"/"Copy code" → polling → probe report with "Copy report"; signed in: "Check what it gets"/"Sign out").
    The report also carries `Platform.diagnostics()` (device, Android, ABI, RAM, WebView version, screen, decoders H.264/VP9/AV1/HEVC with hw/sw flags).
  - `WebSolver` (the TV client's link solver, a hidden WebView): released after 4 idle minutes and on `onTrimMemory ≥ RUNNING_LOW`; `Cipher.ready()` reloads the player script when
    `JsSolver.holdsPlayer()` is false (costs a few seconds for the next TV-path video, saves tens of MB on the 2 GB tablet).
  - Tests: `AccountTest` (10 MockWebServer tests: scrape, code, polling, denied/expired, renew, revoked grant, offline, Bearer only on TV + 401 retry, signed-out, Premium persistence).
- To disclose honestly: MT8168 may not hardware-decode VP9 → "1080p Premium" may be hidden by the decoder filter or play in software (stutter).
  Unverifiable here (no Premium account/emulator): must be tested on the tablet; the app should show Account status + a diagnostics page.

## Done
- Private repo created, upstream imported (a12f01c), checkpoint ladder (tools/checkpoint.sh, autosave-loop.sh, resume.sh, hooks), CI workflow
  (.github/workflows/build.yml: tests + release APK + GitHub Release on `milestone(NAME):` commits), committed non-secret signing key, NOTICE.md, CLAUDE.md.
- Baseline build + measurements (table above).
- M1 (`milestone(m1-slim)`): slim build, see Decisions (M1) and "After M1 (measured)".
- M2 (`milestone(m2-signin)`): TV device-code sign-in, encrypted vault, Bearer on TV client, account settings + diagnostics, Premium-aware codec order, solver memory release.
- M2c (`milestone(m2c-quickjs)`): QuickJS link solver + `SolverChain` (the sign-in no longer depends on the tablet's WebView version).
- M3 (`milestone(m3-ytlite)`, v1.0.0): YT Lite — quality setting, data-line purge, Wellbeing/Import/Export/Region removal, audit trims, rename, README/NOTICE/AUDIT.
- M4 (`milestone(m4-features-hw)`, v1.1.0, made 2026-12-02 after the user's first on-tablet report): SponsorBlock, DeArrow, Return YouTube Dislike and LRCLIB lyrics restored behind one switch each (Settings → Integrations; lyrics also under
  Music), all default ON, plain unauthenticated requests (`IntegrationsTest`, 16 tests); hardware pass (decoder fallback, RGB_565 pictures on weak devices, network wake mode while playing, `Cipher.readyWithin` so a cold
  solver never makes an ordinary play wait, QuickJS thread at background priority, opt-in "Lighter video picture", richer diagnostics report); fixed an upstream bug where a lyrics lookup cancelled by skipping to the next
  song was remembered as "no lyrics"; the lyrics screen cache is bounded; docs (README network table, AUDIT §3/§5/§6/§7, NOTICE).
  Final verification (2026-12-02, on commit `7b60181`): `assembleDebug` + `testDebugUnitTest` 57 tests, 0 failed, 1 skipped (live) + `assembleRelease` + `lintRelease` 0 errors (57 warnings, 27 hints) + `apicheck.py` 0 unreviewed;
  APK `YT-Lite-1.1.0.apk` 7,016,218 B (1.0.0: 6,967,066; +49 KB for the four restored features), sha256 `f2ff9734…d5e5`, versionCode 60560822, same signing cert as 1.0.0 (`f56b84ed…c6289`: installs over it), package
  `io.github.tjshea90.ytlite`, armeabi-v7a, `libquickjs.so` present. Every host literal in the dex was listed: YouTube/Google, the four integration hosts, raw.githubusercontent.com, plus namespace/doc strings of libraries (no requests).
  Sent to the user with `SendUserFile` in the session of 2026-12-02. NOT verified on a device: everything in AUDIT §6.
- M4b (`milestone(m4b-signin)`, v1.1.1, 2026-12-02, after the user's report "google says it successfully connected, but the app freezes" with the code dialog still showing): the sign-in no longer does any
  slow work on the main thread (token poll, Keystore save, diagnostics, probe regexes/JSON, sign-out), the Keystore save is time-boxed (8 s) with an in-memory fallback, the dialog shows what it is doing
  (status line, "I approved it: check now", the signed-in view the moment the tokens are in, a spinner row for the check), a secret-free "Sign-in log" is part of the report, `YouTube.device()` reads the account state
  off the caller's thread, docs for the public repo (HANDOFF/CLAUDE.md/resume.sh). The cause on the tablet was NOT observed (see NEXT STEPS M4b for the suspects and how to read the new dialog).
  Final verification (2026-12-02, on top of commit `d235f1d`): `assembleDebug` + `testDebugUnitTest` 65 tests, 0 failed, 1 skipped (live) (`AccountTest` 17, `CipherTest` 10) + `assembleRelease` + `lintRelease` 0 errors
  (57 warnings, 27 hints) + `apicheck.py` 0 unreviewed; APK `YT-Lite-1.1.1.apk` 7,032,598 B (1.1.0: 7,016,218), sha256 `6732826e…0cd6`, versionCode 60565500 (= commit time; a later commit makes a higher one),
  minSdk 29, armeabi-v7a, `libquickjs.so` present, v2-signed with the same cert as 1.0.0/1.1.0 (`f56b84ed…c6289`: installs over them). Sent to the user with `SendUserFile`.
  Live check without an account (2026-12-02, `scratchpad/probe_oauth.py`, prints no secrets): the TV page + script scrape, `device/code` (200) and a pending poll (`authorization_pending`, no `slow_down`) behave as the code expects; the approved answer was never seen live.
  The user then confirmed on the tablet: 1.1.1's sign-in completes and the check ends with the report ("it didn't freeze, it just hung for a while": that was the cold link-solver read the check waited for before it asked anything).
- M4c (`milestone(m4c-lite)`, v1.1.2, 2026-12-02/03, after "it still says no premium features. I have YouTube premium lite"): the report now says what Premium Lite is and is not (Google's Premium Lite page: ad-free on most videos, ads may stay on music/Shorts/search,
  background play + downloads, NOT "high quality audio and video" → `Premium formats: none seen` is the expected result for Lite; the two old test videos were both music videos, which keep their ads with Lite → the old `start ad: yes` was expected too); `Ads:` verdict from a music video + up to three
  normal ones (`Account.adPattern`); the account's facts show within seconds (`Cipher.timestamp()` + `Account.probe(onPartial)`), the link solver line follows; dialog/README/Settings texts say Premium vs Premium Lite. Nothing in the app was blocked for a Lite account: the app shows no ads, plays in the background and downloads for everyone.
  Final verification (on top of the `wip:` autosaves after `949f62c`): `assembleDebug` + `testDebugUnitTest` 76 tests, 0 failed, 1 skipped (live) (`AccountTest` 17, `CipherTest` 13, `ProbeTest` 8) + `assembleRelease` + `lintRelease` 0 errors (57 warnings, 27 hints) + `apicheck.py` 0 unreviewed; APK `YT-Lite-1.1.2.apk` 7,032,602 B,
  sha256 `4230a010…1ba7`, versionCode 60566311 (= commit time), minSdk 29, armeabi-v7a, v2-signed with the same cert (`f56b84ed…c6289`: installs over 1.1.0/1.1.1); the new report strings are in the dex. Sent to the user with `SendUserFile`.
  Live checks from the container are walled: anonymous TV and WEB `player` answers are UNPLAYABLE from this IP (`scratchpad/probe_ads.py`, `probe_ads_web.py`), so the verdict logic is unit-tested with mocked answers only.

## NEXT STEPS
**M5 — HARDWARE AUDIT PASS (user request 2026-12-03: "thorough audit … as fast/optimized as possible for my specific hardware … best CPU/GPU acceleration for the smoothest, best-quality playback", with the tablet's own sheet attached) — IN PROGRESS (started 2026-12-03). If you are a new session: read this block, `git log --oneline -15`, then continue at the first unticked item.**
The tablet's sheet (user file `hardware_.txt`): "alps 711 / tb8168p1_bsp", **MT8168B, GPU Mali-G52 MC2** (AUDIT.md §3 assumed a PowerVR GE8300: WRONG, fix it), Android 10 Go (API 29, patch 2021-07-05, build `sys_mssi_t_32_ago-user.2024070111` = a 32-bit system image), kernel 4.14.141, secure boot/locked bootloader, `ro.config.low_ram=true`, memory class 128 MB, 600x973 @ 170 dpi, font scale 1.2 (the user's setting), one user only, unencrypted. From the app's own report: hardware decoders `OMX.MTK.VIDEO.DECODER.AVC` / `.VP9` / `.HEVC` (all to 1080p30), AV1 software only, WebView 74, 1954 MB RAM.
Facts established so far (by reading code / docs, none measured): (1) the video is on a **TextureView** on Android <= 13 unless Settings -> "Lighter video picture" is on (default OFF; `AndroidPlayer.View()`, `res/layout/player_texture.xml`): every decoded frame goes through the GPU and wakes the UI thread; a SurfaceView is composed by the display hardware. Android's SurfaceView documentation (read 2026-12-03 through the web-fetch agent): "Starting in platform version N, SurfaceView's window position is updated synchronously with other View rendering. This means that translating and scaling a SurfaceView on screen will not cause rendering artifacts"; alpha between 0 and 1 is ignored before Android 14 ("Starting in … UPSIDE_DOWN_CAKE, SurfaceView will support arbitrary alpha blending"). So on Android 10 translate/scale (the mini-player fold, page slides) follow; only fades do not (the video pops instead of fading). `WatchSheet` already lays the video out per frame. (2) the release APK carries the baseline profile (`assets/dexopt/baseline.prof`, 115 KB uncompressed; 110.5 K expanded lines -> 29.5 K after R8) and `ProfileInstallerInitializer` + `ProfileInstallReceiver` are in its manifest. (3) the manifest handles rotation itself (`configChanges`), no `largeHeap`.
Plan (tick when committed):
1. [~] three read-only agent audits: B (Compose UI) and C (startup/data/network) are IN and recorded in the ledger below; A (player pipeline) was still running when this was written. Every finding is VERIFIED by reading the code before a change.
2. [x] Compose compiler metrics (`./gradlew :android:compileReleaseKotlin --rerun -PcomposeReports=1`): 1637 composables, 986 skippable, 0 restartable-but-not-skippable, strong skipping on; the 160 unstable args are the one `AppState` (identity compare). A stability config would HURT (marking Lib/Settings stable makes `equals` deep over 5000-entry maps). No change.
3. [x] video picture: SurfaceView by default (inverted switch "Compatible video picture" = `Settings.textureSurface`; the old `lightSurface` key is ignored; `SettingsTest`), the report line says which.
4. [~] the verified findings, smallest safe diffs: see the ledger.
5. [x] on-device measurement helpers: `FrameStats` (FrameMetrics, per-step blame for late frames, start time) + per-decoder limits in the report (`TubeApp.diagnostics`).
6. [ ] full check, apicheck, AUDIT.md/README/HANDOFF, bump `app.version`, milestone `m5-hw-audit`, SendUserFile the APK, honest report (what was NOT verified: everything on the tablet).
M5 findings ledger (agents' claims, each checked in code; `[x]` done, `[ ]` to do, `[-]` skipped: why). Done in code so far: SurfaceView default; the idle 2 s player poll is gone (the clock runs only while playing or loading); "Best available" picks 720p on the 600-px panel (`Quality.fitsPanel`, 480p before).
- C1 [ ] RSS: one 404/5xx/timeout switched RSS off for EVERY channel for an hour (`YouTube.feed`) -> every channel then does a full channel browse, 8 at once, on a 128 MB heap. Fix: only 3 failures in a row.
- C2 [ ] resume point rewrote library.json every 5 s of playback (`Playback.kt` collector -> `Store.savePosition`). Fix: every 15 s + on pause + when the app stops (`Playback.saveResume`).
- C3 [ ] `Store.flush()` (activity `onStop`, on Main) re-encoded and rewrote all six files whether changed or not. Fix: skip a file whose value is the one last written/read (`JsonFile.onDisk`).
- C4 [ ] DeArrow (default ON) parsed each answer on Main and KEPT up to 400 whole parsed trees (a probe of the live API: one answer = ~16 KB of JSON). Fix: parse on Default, keep only in-flight answers.
- C5 [ ] `YouTube.details/channel/search/...` walk the (hundreds of KB) JSON on the caller's thread = Main while a video opens. Fix: `withContext(Dispatchers.Default)` around the walk.
- C6 [ ] regexes compiled per call (`Learn.tokens/words`, `YouTube.rss` x4 per entry, `Format.audioContent`). Fix: hoist.
- C7 [ ] cold start: OkHttp client / codec lists built on the UI thread -> warm on a background thread from `TubeApp.onCreate`. (`AndroidPlayer` pieces: wait for agent A.)
- C8 [ ] `onTrimMemory` freed only Coil + the solver. Fix: also drop the prefetch caches (Infos, Streams, DeArrow answers).
- C9 [-] `Net.get` calls cannot be cancelled (medium risk on every request; the cost is bandwidth on a slow link only). C10 [-] fresh Home load on every cold start (a deliberate behaviour, not mine to change). C11 [-] lazy JSON files (data-loss risk if mishandled).
- B1 [ ] auto-hide bars animate their SIZE (`App.kt` AnimatedVisibility expand/shrink) -> Scaffold re-measures the lazy page every frame of every show/hide, on 4 A53s, mid-fling. Decide after reading.
- B2 [ ] seek bar drawn by recomposition (`PlayerControls.kt` Track: `fillMaxWidth(shown)`, `offset`), `marks/spans` rebuilt each time so Track never skips. Fix: `remember` the lists.
- B3 [ ] music mini-player runs `withFrameMillis` EVERY vsync for every song, even with no synced lyrics (`MusicScreens.kt:682`, `LyricsView.kt:292`) = a polling loop the budget forbids. Fix: only when there are synced lyrics.
- B4 [ ] Coil decodes up to 4 pictures in parallel at NORMAL priority on `Dispatchers.IO`, competing with the UI/Render threads; `.allowRgb565(weak)` is DEAD (the default bitmap config is HARDWARE on API 26+, so AUDIT s3 "RGB_565 pictures" is wrong: fix the doc). Fix: a 2-thread BACKGROUND-priority decoder pool; do not add `allowHardware(false)`.
- B5 [ ] per card: `app.dismissed(v)` collectAsState x2-3, `pressable` = 2 `animateFloatAsState` + `collectIsPressedAsState`, `channelAvatar` more (~8 effects per card composed in a fling). Fix: lighter `pressable`; filter once at list level.
- B6 [ ] `BoxWithConstraints` per `VideoRow` = a SubcomposeLayout per row (related list, history, playlists, landscape search). Fix: `widthIn(max)` + `fillMaxWidth(0.42f)`.
- B7/B8 [-] Shorts pages + PlayerBox/MiniPlayer recompose at 2 Hz (PlayerState is unstable): small; do only if cheap. B9 [ ] `arrive` fade on every new card (full-card alpha layers on a tile GPU): first screenful only. B10 [ ] `remember` the per-recomposition `toSet()/distinctBy/filter` on Home. B11 [-] skeleton brushes (loading only). B12 [ ] window background is white until the in-app dark theme draws: set it from the saved theme before `setContent`.
**M4c — PREMIUM LITE + A FASTER CHECK (user report on 1.1.1, 2026-12-02) — DONE in code (v1.1.2, build-verified; milestone `m4c-lite`) and CONFIRMED ON THE TABLET by the user's pasted report (2026-12-03): `logged_in=1`; `Ads: none on normal videos, still on music: how YouTube Premium Lite behaves` (the music video's answer: `ads in the answer: yes (START)`; all three normal videos: `no`); 26 adaptive formats up to 2160p (itags 133–137, 140, 160, 242–251, 271, 278, 313, 394–401), `Premium formats: none seen`, `HLS master: none`. The account facts arrived BEFORE the link solver finished (the user copied the text by selecting it while its last line still said "reading the player script…": the copy button is hidden during the check — see the small ideas below).** The user: the sign-in now WORKS ("it didn't freeze, it just hung for a while then shows the diagnostics"), but "it still says no premium features. I have YouTube Premium Lite".
Facts (checked 2026-12-02): Google's own Premium Lite page (support.google.com/youtube/answer/15968883, read through the web-fetch agent; curl from the container gets a CAPTCHA) says Lite = "watch most YouTube and YouTube Kids videos ad-free, offline, and in the background"; "you won't get ads on videos like gaming, news, and more"; "Ads, however, may still appear on music content, Shorts, and when you search or browse"; background play + downloads "for most videos", not on Shorts/music content;
"does not include YouTube Music Premium, or additional features such as continue watching, Jump ahead, queuing, or high quality audio and video". It never names "1080p Premium"/"enhanced bitrate". So `Premium formats: none seen` is the EXPECTED result for Lite, and the report's two test videos (dQw4w9WgXcQ, 9bZkp7q19f0) are both MUSIC videos, which keep their ads with Lite (the 1.1.0 report said `start ad in the answer: yes`).
Live checks from the container are walled (anonymous TV/WEB `player` answers are UNPLAYABLE from this IP; no account here), so none of the below can be seen live: unit tests with mocked answers only. `scratchpad/probe_ads.py` exists for a later try.
Plan (tick when committed):
1. [x] `Cipher.timestamp()`: the signature timestamp alone (download the player script, regex, no solver read, own mutex so a running cold read does not block it) → the check no longer waits a minute before it can ask. `ready()` feeds the same cache. (In the cold case the script is downloaded twice, once by each: about 3 MB, only when the person taps the check.)
2. [x] `Account.probe(extra: () -> String, onPartial)`: phase A = the TV questions with the account (a music video + up to 3 normal monetized ones: `rfscVS0vtbw` freeCodeCamp Python, `42QuXLucH3Q` Veritasium, `h6fcK_fRYaI` Kurzgesagt — all three exist, checked 2026-12-02 through an anonymous web answer for the titles) → `Ads:` verdict from where ads still are (`Account.adPattern`: normal videos ad-free + music with ads = the Premium Lite pattern; none anywhere = full Premium pattern; ads on a normal video = no ad-free membership seen; stops asking at the first normal video with ads) + the `Premium formats` line with "Nothing wrong for YouTube Premium Lite…" → `onPartial(text)`; phase B = the link solver line (cold read, may take a minute) → final report with the sign-in log and the device facts. The old "start ad in the answer: yes/no" line is now `ads in the answer: yes (START, …)/no`.
3. [x] Dialog: shows the partial report at once (no "Copy report" until the check is done), spinner text for the slow part, new hint text (Lite does not include higher-quality formats), new intro text, Settings subtitle, README paragraph.
4. [x] Tests: `ProbeTest` 8 (Lite / Premium / no-membership patterns, an unanswered video, nothing answering, partial before the solver, no secret in the report, the pattern words), `CipherTest` +3 (timestamp without a solver load, no solver = no download, timestamp while a cold read runs). `AccountTest` 17 unchanged.
5. [x] full check (below, under Done), milestone `milestone(m4c-lite): ...`, `SendUserFile` the APK, final report (said plainly: not seen on the tablet; Lite has nothing for this app to unlock beyond what it already does for everyone; the Lite "ad pattern" verdict is a prediction that only the tablet can confirm).
Small ideas NOT done (batch them with the next real change, then bump `app.version`; do not ship an APK for them alone): (1) show "Copy report" as soon as the partial report is there (the `if (!checking)` gate in `AccountDialog.kt`'s confirm button hides it during the solver read; the report is selectable, which is what the user did); (2) the texts say the first solver read takes "a minute or two" but the tablet measured 20.3 s cold in the 1.1.0 report → "about half a minute"; (3) nobody has yet seen the TV player with the link solver PLAY a video on the tablet (age-restricted ones are the sign-in's one practical use on a Lite account): ask the user to try one and say what happens.
The user's FULL 1.1.2 report (2026-12-03) added: `Link solver for the TV player: ready in 23154 ms (QuickJS, first read of this player (kept for the next start), 21963 ms)`; device unchanged from the 1.1.0 report (alps 711, Android 10, 1954 MB RAM, WebView 74, hw H.264/VP9/HEVC 1080p30); `App memory now: 98 MB (java heap 18, native 41, graphics 11)` with the solver loaded. The sign-in log held TWO checks: the first (+0 s) had its solver ready after 5369 ms (that is the kept-copy path: ~4 s engine + compile), the second (+110 s) did a FIRST READ again (22 s) although a kept copy should have existed. Unexplained; suspects: YouTube served another player version between the two checks (`iframe_api` can flip between ids during a rollout and `QuickSolver.writeCache` keeps ONE file, so alternating ids cost a cold read each time), or a kept copy that was cut (`readCache` needs the `//th-end` marker). Idea (4) for the next batch: put the player id (8 hex, not secret) and a reason in the solver line ("no kept copy" / "kept copy cut" / "kept copy did not load") so the next report says which. It only matters for how long the first TV-path video (an age-restricted one) waits.
What the user's account would need for the app to do more, if they ask: (a) "Play with the account: Always" makes the TV player first for every video — slower (the link solver) and with no gain on a Lite account; (b) the account's own subscriptions/library/history (M2b: `FEsubscriptions` with the TV Bearer) is NOT built — the only sign-in feature left that a Lite account would feel; (c) full Premium's "1080p Premium" has never been seen by this app on any account.
**M4b — SIGN-IN FREEZE (user report right after 1.1.0, 2026-12-02) — DONE in code (v1.1.1, build-verified; milestone `m4b-signin`). ROOT CAUSE NOT PROVEN (no device): everything below is mitigation + diagnosis. Open: the user's report from the tablet with 1.1.1 (does the dialog move on after the approval? what does its status line say? paste "Copy report" → its "Sign-in log").** The user: "When I connect my YouTube account, google says it successfully connected, but the app freezes like the screenshot" — the screenshot is the code dialog (code `CJG-XXL-GZL`, toast "Code copied", the Settings row behind it still says "Sign in with a code…" = not signed in): the dialog never moved on after the approval at google.com/device.
Checked here: the live endpoints still answer as the code expects (TV page + script scrape matches, device/code 200, polls at the 5 s interval → `authorization_pending`, no `slow_down`; script `scratchpad/probe_oauth.py`, no account needed) and `AccountTest` (MockWebServer) passes the approved path. No logic bug found by reading, so the suspects are device-side and cannot be measured here: (a) `Account.poll` did its post-HTTP work (token store = Android Keystore + file) on the MAIN thread (the LaunchedEffect), and so did `app.platform.diagnostics()` (codec list + memory info) and `probe`'s regexes/JSON; (b) the first solver read (20 s at normal priority in 1.0.0, BACKGROUND priority since M4) sits on the sign-in's critical path; (c) a dead keep-alive connection waits up to the 30 s read timeout; (d) the dialog gives no feedback, so any delay looks like a freeze.
Plan (all landed):
1. [x] engine (`Account.kt`, `Cipher.kt`, `QuickSolver.kt`): `poll/begin/probe` run on IO/Default; the vault save is time-boxed (`vaultPatienceMs` 8 s, the sign-in goes on in memory if the Keystore hangs, `Account.kept` says which) and runs under `NonCancellable` (a page closed at that moment must not lose the one-time tokens); the `signedIn` getter no longer loads the vault on the caller's thread (loaded in the background at `attach`); a short secret-free sign-in log in the report ("Sign-in log:" lines, steps and times only); poll `callTimeout` 20 s + idle-connection eviction after a failed poll; `slow_down` capped at 20 s (`Account.nextWaitMs`); `JsSolver.interactive(on)` puts the solver thread at normal priority while the person waits in the dialog; `YouTube.device()` reads the account state off the caller's thread (the player asks from Main and the first read is the Keystore).
2. [x] `AccountDialog.kt` (rewritten): status line ("Asking YouTube… (n)", "Not approved yet. Waiting… (n)", "No answer from YouTube (<exception name>). Trying again… (n)", "YouTube asked for a little more time…"), "I approved it: check now" button (asks at once instead of waiting out the interval), the signed-in view the moment the tokens are in, the check (probe) runs on its own scope with a spinner row and without hiding the buttons, sign-out off Main, double-tap guards (`starting`/`checking` set before the launch), Close always visible.
3. [x] `Vault.kt`: `save(null)` without the monitor; if the stored key will not encrypt, delete it and make a new one (once).
4. [x] tests (`AccountTest` 17: hanging vault, a page closed while the tokens are kept, the log holds no secret and notes `authorization_pending` once, poll off the caller's thread, `slow_down` cap, a screen asking `signedIn` never waits for the vault load; `CipherTest` 10 incl. `interactive` reaching every solver) → full check → `app.version=1.1.1` → APK to the user.
5. [x] docs for the now-public repo (HANDOFF repo line, CLAUDE.md / resume.sh `add_repo` text, signing-key note), checkpoint, milestone commit `milestone(m4b-signin): ...`.
**If the user still sees a stuck dialog with 1.1.1, read its status line:** "Not approved yet… (n)" with n rising = the app asks fine and YouTube still says pending (client id/secret mismatch, or the approval went to another code — compare the "Sign-in log" in the report); "No answer from YouTube (<Exception>)" = network/TLS problem on the tablet (the exception name says which); the line never changing (not even the try counter) = the main thread is blocked by something reading did not find (get a thread dump: `adb shell kill -3 <pid>` then `adb logcat -d | grep -A30 "main"`, or the ANR trace); "Signed in" + the report area empty for a long time = the probe's cold solver read (up to ~20 s, longer on a busy tablet) — that is the check, not the sign-in.
If interrupted: `git log --oneline | head` and `git diff` show where it stopped.
**M4 — user feedback after the first on-tablet report (2026-12-02, third session) — DONE in code (v1.1.0, build-verified; milestone `m4-features-hw`). Open: the user's on-tablet feedback on 1.1.0 (paste the account page's report, see AUDIT §7) and M3 step 8 (the user's two clicks).**
The user installed it and sent the diagnostics report. What it says: device `alps 711` (MT8168), Android 10, 1954 MB RAM (828 free), app heap limit 128 MB, low-RAM true, WebView 74 (so the QuickJS solver runs: ready in
**20.3 s** cold), screen 600x973 at 170 dpi, hardware decoders **H.264, VP9 and HEVC, each up to 1080p30** (`OMX.MTK.VIDEO.DECODER.*`); AV1 software only. Signed in OK, token kept encrypted; the TV client's answer for
dQw4w9WgXcQ has 26 adaptive formats (2160p…144p, AVC/VP9/AV1), **"start ad in the answer: yes", "Premium formats: none seen", "HLS master: none"** (either the account is not Premium for this client, or YouTube hands Premium out another way).
The user's words: "Optimize the app for this specific hardware." and "DeArrow and SponsorBlock and any other useful features can stay in the app with toggles to turn on and off. I meant to remove trackers and malevolent scripts and
anything saving my data or spyware, etc. I didn't mean to remove useful features."
Decisions (so a cold session does not re-ask): RESTORE with a Settings toggle each, original defaults (all ON): SponsorBlock (4-hex-char hash prefix only), DeArrow titles + thumbnails (same prefix scheme), Return YouTube Dislike
(sends the video id), LRCLIB lyrics (song title/artist/length, only when lyrics are opened). Keep REMOVED (the user asked, or they save data elsewhere / need hardware this tablet lacks): Wellbeing, Import/Takeout/Export,
Language/Region, self-updater + release check/What's new, the TubeHaus-server sync and "play through server" (stores the library on a server), custom-cert trust, Discord/star prompts, Nearby (LAN peers), TV UI, Android Auto, new-upload
notifications (15-min polling, removed in M1). Restored hosts must get NO Authorization header or cookie (they use the plain `Net.get`).
Plan (each = one checkpoint, tick when committed):
1. [x] (DONE, committed in the wip autosaves up to `fb646ef`; `IntegrationsTest` 16 tests; Settings → Integrations category + a LRCLIB switch under Music; UI wired as in the original incl. seek-bar part marks, player pill, dislike count, DeArrow titles/frames) Restore engine files `SponsorBlock.kt`, `DeArrow.kt`, `Dislikes.kt`, the LRCLIB half of `Lyrics.kt` (+ UA "YT Lite"), Settings fields + toggles; wire the UI exactly where the original had it (reverse-read `git diff bd4b9fe..db9a1af`,
       the removal; originals: `git show bd4b9fe:common/src/app/tubehaus/...`). Tests: sha256/prefix vector, DeArrow.pick/clean, SponsorBlock parse, Lyrics.lrc/queries.
2. [x] (DONE; all of a–e below landed) Hardware pass. Decided list (tick each in the commit that lands it; each one is small and compile/test-verified, none can be measured here):
       a) `AndroidPlayer`: `DefaultRenderersFactory.setEnableDecoderFallback(true)` (MTK hw decoder fails to init → next decoder, not an error);
          playback stats (decoder name, size/fps, dropped frames, surface kind) for the diagnostics report; Settings → Player "Lighter video picture" (opt-in, default OFF): SurfaceView instead
          of the TextureView the app uses below Android 14 (cheaper on a weak GPU; the mini-player fold animation may jump) — takes effect on the next video page.
       b) Coil `allowRgb565` on `weak` devices (half the picture memory/upload for thumbnails).
       c) Solver: `Cipher.warmUp()/readyWithin(ms)` so an ordinary account-first play never waits more than ~8 s on a cold solver (it falls through to the token-free clients while the
          solver keeps warming in the background); QuickSolver thread at background priority; `JsSolver.detail` (kept copy vs first read of a player) in the report.
       d) Report lines: surface, decoder/dropped frames of the last video, solver detail, account-play mode, process memory.
       e) AUDIT.md: GPU is probably PowerVR GE8300 (MT8168), not Mali-G52 (unmeasured either way).
       Original ideas, for reference: (see the numbers above): read `AndroidPlayer.decodes/familyOrder/fitsScreen`, Coil config (RGB_565, cache sizes, thumbnail sizes for a 600 px screen), solver warm-up so the 20 s never blocks a play,
       DeArrow request concurrency/payload, animations on a low-RAM device; add lines to the diagnostics report (account Premium evidence, solver cold/cached, codec the 720p plan picks) for the next round.
3. [x] Verify (assembleDebug + apicheck + tests + assembleRelease + lintRelease): done 2026-12-02, 57 tests 0 failed 1 skipped, lint 0 errors, apicheck 0 unreviewed, APK 7.02 MB; docs done; then `milestone(m4-features-hw)` commit, `SendUserFile` the APK, final report.
**M3 — "YT Lite" (session of 2026-12-02, second one) — CODE DONE, FINAL VERIFY + PUBLISH IN PROGRESS.** Tick each box only when it is in a commit.
User asked for: (a) a default-video-quality setting (720p default for ALL network types, highest bitrate, Premium-aware, every new video starts at that
quality or the next best available); (b) no trackers / data lines to tubehaus or to anything that is not Google/YouTube (except what the app needs);
(c) no self-updater (already gone in M1) but KEEP the fix channel that keeps YouTube playback working (`clients.json` via `Remote.kt`) if it breaks nothing;
(d) rename the app + every "tubehaus" reference to **YT Lite**, rename the GitHub repo to `yt-lite` and make it public (if possible);
(e) remove: Settings → Your data → Import, Import from Google Takeout, Export; the whole Wellbeing category; Language/Region (always US + English);
(f) a thorough speed/size/efficiency audit for the MT8168 (Android 10 Go, armeabi-v7a, 2 GB) and trim code/files that are unnecessary there without losing features.
Decisions taken (so a cold session does not re-ask): applicationId `io.github.tjshea90.ytlite` (installs NEXT TO the old "TubeHaus Go"; sign-in must be redone, data does not carry over),
Kotlin package `app.ytlite`, version `1.0.0`, versionCode = seconds from 2025-01-01 to the newest commit (`git log -1 --format=%ct`; monotonic, so builds update over each other, and a squash-merge or rebase cannot
lower it the way a commit COUNT could; a shallow clone is enough for CI; falls back to `app.versionCode` in `gradle.properties` when there is no git), keystore re-generated as `signing/ytlite.keystore` (still committed + non-secret: a PUBLIC repo means anyone can sign an
APK Android accepts as an update, and such an "update" keeps access to the app's Keystore-encrypted tokens — fine for a personal sideloaded app, switch to a CI secret key if it is ever
distributed; the user must be told). `Remote.kt` fetches `https://raw.githubusercontent.com/tjshea90/yt-lite/main/clients.json` (our own file; `.github/workflows/sync-clients.yml`
copies upstream's weekly, validated with jq; it only exists on `main` once the branch is merged). LICENSE is **GPL-3.0** (upstream's — earlier notes saying AGPL were wrong): keep LICENSE +
NOTICE.md + the attribution line in the in-app Disclaimer (legal, not branding).
Third-party hosts REMOVED: sponsor.ajay.app (SponsorBlock), dearrow(-thumb).ajay.app (DeArrow), returnyoutubedislikeapi.com, lrclib.net (YouTube Music lyrics stay),
the TubeHaus-server sync/"play through server", api.github.com release check + What's new, Discord link, upstream GitHub links. Kept: Google/YouTube hosts, GitHub raw for clients.json, LAN Cast, loopback.
Plan / order (each = one checkpoint):
0. [x] `tools/checkpoint.sh` trailer → this session (env `CLAUDE_SESSION_URL` overrides).
1. [x] Rename (mechanical, done after the audit trims so paths were stable): package/dirs, applicationId, label, strings, theme, keystore, Vault alias, CastService actions, taste-profile JSON key
       (`ytlite`), CI (`fetch-depth: 0`, artifact `yt-lite-release-apk`, asset `YTLite-<name>.apk`), `sync-clients.yml`, `settings.gradle.kts` (`yt-lite`), `tools/resume.sh`, baseline-profile rules
       (`app/ytlite/**`), docs (`README.md` new, `NOTICE.md`, `CLAUDE.md`, this file). New logo/icon/notification mark (rounded screen + play triangle, teal on navy), no opening animation.
2. [x] Third-party data lines removed (SponsorBlock, DeArrow, RYD, LRCLIB, server sync/"play through server", release check/What's new, Discord, custom-cert `Net.kt`);
       `Remote.kt` is now just the `clients.json` fix channel (daily, opt-out "Check for YouTube fixes", success-only timestamp; `RemoteTest` 3 tests).
3. [x] Wellbeing removed (Watch time/Stats screen, break/bedtime/daily reminders, Kids mode and every `kids` guard, DayStats/WatchStats).
4. [x] Import / Google Takeout / Export rows+dialogs + `Transfer.kt` removed; Region + Language removed (`InnerTube.hl="en"`, `gl="US"` constants; `LANGS` kept for caption names);
       comment "Translate" (iOS-only) + `Platform.installUpdate/engineVersion/updateEngine/openTextFiles/deviceRegion/deviceLanguage` removed.
       KEPT on purpose: the taste-profile export/import inside Settings → Your data → "What YT Lite learned about you" (the user listed only 3 rows), "Import a playlist" (Music, a URL import).
5. [x] Quality: `engine/Quality.kt` (pure picker, `QualityTest` 16 tests) + Settings → Quality → "Default video quality" (720p default, ALL networks; 2160…144 + Best available);
       every video starts pinned at that height or the next best available, highest bitrate, Premium-labelled format leads at its tier unless a codec was picked by hand; player menu "Auto" = adaptive.
6. [x] Audit + trims, all of WP1–WP7 (details and numbers in `AUDIT.md`): SABR purge, Android Auto/Car removal, Nearby removal, TV UI removal, Compose hot paths + desktop flags removed, ambient glow default OFF,
       hand-written baseline profile (wildcards over `app/ytlite/**`, media3, okhttp, okio, coil3, serialization, quickjs, kotlin, coroutines, androidx core/activity/collection; AGP merged it with the libraries'
       profiles: 110,110 expanded lines → 29,356 after R8; the compressed `baseline.prof` size is not a good indicator), `kotlin_builtins` excluded, `coreLibraryDesugaring` and `androidx.webkit` removed,
       Kotlin no-assertion flags, EmojiCompat start-up task removed from the manifest, 104 unused imports removed. Measured on the final release build: APK 6,967,066 B (M2c: 7,548,883; upstream 12,214,353), classes.dex 5.98 MB,
       Kotlin source 87 files / 24.1K lines (upstream 103 / 42.2K). Dex by library ≈ compose 1.52 MB, app 1.28 MB, media3 1.17 MB. `TvSettingsScreen`/`tvKey` show up in R8's `usage.txt` (dead branches removed).
       Decided NOT worth it: custom ExoPlayer extractor list (~100 KB), dropping `media3-ui`, license files (30 KB), `PublicSuffixDatabase`, MANAGE_EXTERNAL_STORAGE (no effect on API 29), taste-profile export.
6b. [x] Review pass (`code-review` skill, high, whole branch): no correctness bug; fixed lyrics-cache bound, versionCode scheme, update-check gating, PiP gating, client-list sanity limits (app + workflow), lint errors
       (Haptics `@RequiresApi(30)` helper, manifest `tools:ignore`, Thumb suppress), per-session commit trailers (`.checkpoint/trailers`, see CLAUDE.md). Accepted + written in AUDIT.md §4/§8: committed signing key, loopback server, sound-only background.
7. [x] Final verify DONE (after the review fixes; repeat only if code changes): `assembleDebug` + `apicheck.py` (0 unreviewed; 235 refs are androidx's own version-gated ones; NOTE the script did not look at `app.*` code until this session fixed it — the 6 app-code hits are guarded and allowlisted in the script) · `testDebugUnitTest` 38 tests, 0 failures,
       1 skipped (`LiveAccountTest`, needs the network and `TUBEHAUS_LIVE=1`) · `assembleRelease`: APK **6,967,066 B**, classes.dex 5,984,812 B, package `io.github.tjshea90.ytlite`, versionCode 60558826 (= commit time),
       signature verifies (v2; cert SHA-256 `f56b84ed…c6289`), no EmojiCompat initializer in the merged manifest, `baseline.prof` 5,430 B (110,065 expanded rules → 29,326 after R8, 11,817 of the expanded ones for
       `app/ytlite`) · `lintRelease` 0 errors (57 warnings, 27 hints) · secrets scan of the tree and the whole history: nothing of ours; the only hits are in upstream's old SABR bundle, history only (a Google API key literal
       `GOOG_API_KEY` in third-party library code, package authors' e-mail addresses in licence text), not in the tree or the APK; all commits are authored `Claude <noreply@anthropic.com>` (no personal address).
7b. [x] (milestone commit `m3-ytlite` made; APK `YT-Lite-1.0.0.apk` 6,967,066 B, sha256 `ad30cb27…b3c5`, sent to the user in the session of 2026-12-02) Milestone commit `bash tools/checkpoint.sh --tag m3-ytlite "milestone(m3-ytlite): YT Lite — ..."` (the message MUST start with `milestone(m3-ytlite):`; CI only publishes a Release for a push to `main`, i.e. after
       the user merges the branch — branch pushes beyond `ccr-08246583-9xx85y` are not allowed from here, and tag pushes are refused by the proxy) · `SendUserFile` the release APK (copy it as `YT-Lite-1.0.0.apk`).
8. [~] **Rename + public: DONE by the user on 2026-12-02. The MERGE is still open (the user's click).** Merge `ccr-08246583-9xx85y` into `main`. CI (`build.yml`) builds + tests every push to `main` and every pull request, but publishes a Release only for a PUSH whose head commit message starts with
       `milestone(`: so a *squash-merge* titled `milestone(m4b-signin): YT Lite 1.1.1 ...` publishes the Release with the APK; a plain merge commit or a rebase-merge (head = a `docs:`/`wip:` commit) does not (then: Actions → build → Run workflow only builds an artifact).
       Until the merge: the in-app fix check (`raw.githubusercontent.com/tjshea90/yt-lite/main/clients.json`) gets a 404 and quietly keeps the built-in client list (tried at most once an hour); `sync-clients.yml` exists only on the branch.
       Do NOT open a pull request unless the user asks (a PR also runs CI on a clean Linux runner: a free second check of the tests and the release build).
**Resume rule:** the first unticked box above is where to continue; `git log --oneline | head` shows what landed.
**Final report to the user (do not forget it, an interrupted session may not have sent it):** per request item what was done; the numbers (APK, dex, source lines); behaviour changes — ambient glow off by
default, background play is sound-only (video stays off while the screen is off), no opening animation, Android Auto/voice browse and headset-resume removed, Nearby/TV UI/comment Translate removed, new package
id installs beside "TubeHaus Go" (re-sign-in; data does not carry over and Export is gone), taste-profile files use the key `ytlite`, new icon; the PUBLIC-repo signing-key warning; the GPL-3.0 correction
(not AGPL); `clients.json` only works from `main` after the merge and the sync workflow reads upstream's repo on CI; and what was NOT verified (everything on the device: start time, PSS, jank, ART using the
profile, quality fallback on real videos, Premium formats / VP9 on the MT8168, sign-in token poll after approval, QuickJS solver on a real player script and `libquickjs.so` on armv7).

**M1 — ALL DONE (commit `milestone(m1-slim)`); the list below is kept as the record of what changed. What was verified: compile, unit tests, apicheck, aapt2/apksigner
inspection. What was NOT: anything on a device (startup, WebView solver, playback, memory).**
1. [x] Gradle: `settings.gradle.kts` (:android only), root `build.gradle.kts` (drop multiplatform/compose-multiplatform plugins), `gradle.properties`
       (version `2.5.0-go1`, code 1), `android/build.gradle.kts` (id/label/minSdk/abi/locale/signing, drop V8/cmake + sabrOnly + font/sabr asset dirs); delete `desktop/ packaging/ fastlane/ docs/ common/fonts`.
2. [x] `Strings.kt` → English only (`tr` identity). Remove the UI-language chooser rows (`SettingsScreen.kt` ~l.443, `HomeScreen.kt` ~l.298).
3. [x] Manifest + code: remove UploadAlerts (+ settings toggles), updater (`installUpdate`, FileProvider, `update_paths.xml`, REQUEST_INSTALL_PACKAGES, update dialog/check; keep `Remote.refreshClients`),
       V8Runtime + `src/main/cpp`, SABR host (`Sabr.host` disabled cleanly so `YouTube.stream` skips it), Pretendard `font` → null.
4. [x] `AndroidPlayer.kt`: load control + `decodes()` for all devices + ticker only while playing; Coil caches; `onTrimMemory`.
5. [x] `./gradlew :android:assembleDebug :android:testDebugUnitTest :android:assembleRelease` then `python3 tools/apicheck.py`; record APK size in the Baseline table; `bash tools/checkpoint.sh --tag m1-slim "milestone(m1-slim): ..."`
       (commit message must START with `milestone(m1-slim):` for CI to publish the release); send the APK to the user with SendUserFile.
**M2 — sign-in: DONE IN CODE (milestone `m2-signin`), AWAITING THE USER'S DEVICE RESULT.** Verified here: compile, unit tests (Account 10 + ServerAddress 9), release build, `apicheck.py`,
   aapt2/apksigner inspection, and the sign-in endpoints live-checked WITHOUT an account (scrape, device code, pending poll, invalid_grant format).
   NOT verified (needs the user's tablet + account): the approved-code token issuance, Bearer on TVHTML5 `/player`, whether Premium formats arrive in `adaptiveFormats` (TV client) or only
   in the HLS master (itag 616), VP9 hardware decode on the MT8168, whether the tablet's WebView is new enough for the EJS solver, and every memory/startup number.
   **What to ask the user for:** install the APK → Settings → YouTube account → "Get a sign-in code" → approve at google.com/device on another device (pick the Premium account) → the report
   that appears (or "Check what it gets" → "Copy report") pasted back. The report has no secrets. How to read it:
   - `Video …: OK` + `Premium formats in the adaptive list: 1080p Premium…` → the TV-first path works. Then check `decoders` (VP9 `hw` for ≥1080p?). If VP9 is software-only the app
     still lists it but `decodes()` hides software VP9 above ~480p → decide: allow SW VP9 for 1080p Premium (stutter) or HW H.264 only.
   - `none seen` + `HLS has itag 616` → **M2b: HLS Premium path** (play the TV HLS master's itag 616 + audio 235 variants as a filtered master from a `data:` URI; hardware-decodable variants only).
   - neither, `Video …: OK` → the account may not be Premium, or YouTube hands Premium out another way: check `quality labels`/`itags` lines, compare yt-dlp's `tv_samsung`/`tv` handling.
   - `Video …: LOGIN_REQUIRED`/HTTP 401/403 → Bearer rejected: check refresh path, client id/scopes scraped (`youtube-paid-content`), TV UA.
   - `Link solver for the TV player: ready in N ms (QuickJS|WebView)` → which engine did it; N is the first-load cost (QuickJS on the A53: expect tens of seconds the first time). `NOT available` → both
     solvers failed to load the TV player script: check `WebView:` line (old version?), whether `libquickjs.so` loads (logcat `UnsatisfiedLinkError`), `fastpre.js`/`core` vs a new player layout (re-sync `common/ejs` with yt-dlp/ejs).
   - sign-in itself fails ("YouTube's TV script has changed") → the regex in `Account.scrapeClient` needs the new shape of the client block; fetch `https://www.youtube.com/tv` and its `base-js` again.
**M2c — DONE IN CODE (milestone `m2c-quickjs`), untested on a device: WebView-free link solver.** Why: `common/ejs/yt.solver.lib.min.js` needs Chrome/WebView ≥ 93 (`?.` `??` `||=` `Object.hasOwn`, found by an
   acorn scan: parses only at ecmaVersion 2022); the tablet has no Play Services so its WebView is probably the ROM's (Android 10 era) → solver would not even load → TV/Bearer path dead.
   Plan: `QuickSolver` (quickjs-kt 1.0.5, own 24 MB-stack thread, lib + astring-list glue + core + `fastpre.js` + a small driver; preprocessed player cached in `cacheDir/ejs`, compiled ONCE
   (`Function("_result", pre)`), answers = `_result.n(c)`/`_result.sig(c)`), `SolverChain` (WebView first when its major ≥ 93, QuickJS otherwise / on failure), `JsSolver.trim()` + idle release,
   solver name in the probe report. Files: `android/.../QuickSolver.kt`, `Cipher.kt`, `TubeApp.kt`, `WebSolver.kt`, `android/build.gradle.kts`.
   Built as planned (`QuickSolver.kt`, `SolverChain` + `JsSolver.holdsPlayer/trim/name` in `Cipher.kt`, `Cipher` remembers a failed load for 20 min so a broken solver is not retried per video,
   wired in `TubeApp.kt`: `SolverChain { WebSolver if WebView major ≥ 93; QuickSolver }`). Verified: compile, release build (R8 kept `com.dokar.quickjs.*`; `lib/armeabi-v7a/libquickjs.so` 625 KB packaged),
   25 unit tests (`CipherTest` 6: chain order/fallback/lazy make/reload after release/failure pause; `AccountTest` 10; `ServerAddressTest` 9), `apicheck.py` 0 unreviewed.
   NOT verified: running the solver against a REAL YouTube player, in QuickJS or WebView — the permission classifier blocked executing the downloaded player script (even inside a QuickJS-WASM sandbox in the
   scratchpad, with `acorn`+`quickjs-emscripten` installed there), so the JS pipeline is the upstream-proven one (JsSabr.kt/page-src.mjs at `a12f01c`) ported literally. Unknowns for the tablet: does
   `libquickjs.so` load on the MT8168 (armv7), first-load time on a Cortex-A53 (preprocess of a 2.6 MB TV player; later app starts only compile the cached copy in `cacheDir/ejs`), QuickJS memory.
   To test it for real later: a `-Plive=true` unit test needs the quickjs-kt JVM artifact (not the Android AAR), or run `harness.cjs`-style code in WebAssembly QuickJS if the user allows executing the downloaded script.
**M2b (if needed, after the report):** HLS Premium playback; `Account.sawPremium()` from the HLS probe once it is playable. Account feeds (subscriptions import) via `FEsubscriptions` with the TV Bearer.
**Later (needs the tablet):** startup/PSS measurements (`adb shell dumpsys meminfo io.github.tjshea90.ytlite`, `adb shell cmd package compile -m speed-profile -f io.github.tjshea90.ytlite` to test the baseline profile), idle-memory review of the Compose UI, a recorded baseline profile (Macrobenchmark) to replace the hand-written one.

## Not verified (no emulator / no Premium account in the container)
- Everything that runs on the tablet; Google sign-in flow; Premium/enhanced-bitrate format delivery; real memory/CPU numbers.
- 1.1.2: SEEN on the user's Premium Lite account (their report, 2026-12-03): no ads on three normal videos, ads (START) on the music one = the Lite pattern; the account facts show before the solver line. Still unseen: a full Premium account's answer (`1080p Premium` has never
  been seen on any account); that the three normal test videos stay monetized and available (they are listed in `Account.PLAIN_TESTS`); the solver's final line in that report (the user copied it before it finished); the TV player + link solver actually PLAYING a video on the tablet (try an age-restricted one).
- 1.1.1: (the user CONFIRMED the sign-in dialog now completes; the real cause of the 1.1.0 freeze was never observed: the fixes are for the suspects listed under NEXT STEPS M4b, and the new
  status line / "Sign-in log" exist to tell which one it was if it ever sticks again); what YouTube answers to an APPROVED code (the live endpoints were only polled while pending); whether the first solver read fits
  in the time the dialog waits at normal priority; the Keystore's real latency on the MT8168.
