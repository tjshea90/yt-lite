# HANDOFF — tubehaus-go (source of truth for cold resume; keep it accurate)

## Status
- Phase: **M1 slim build DONE and built (milestone `m1-slim`); M2 sign-in in progress.** Release APK 6.83 MB (baseline 12.21 MB), unit tests green,
  `apicheck.py` 0 unreviewed. NOT run on a device (no emulator): the user's tablet is the first real test.
- Repo: https://github.com/tjshea90/tubehaus-go (private), branch `main`. Local checkout `/home/user/tubehaus-go`.
  New session: `add_repo` tjshea90/tubehaus-go (push) → `git clone --depth 1 https://github.com/tjshea90/tubehaus-go /home/user/tubehaus-go`
  → `bash tools/resume.sh`.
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
- Own InnerTube engine: `common/src/app/tubehaus/engine/InnerTube.kt` (`Clients`, `InnerTube.headers/context/call` — auth headers go in `headers()`),
  `common/jvm/app/tubehaus/engine/YouTube.kt` (search/channel/next/player; player order VISIONOS → IOS_PRODUCER → KIDS → SABR → TV(Cipher) → ANDROID_VR),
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
Signed with the committed key (SHA-256 `b8a75a97…4744d`); package `io.github.tjshea90.tubehaus.go`, versionName `2.5.0-go1`, minSdk 29, targetSdk 36.
Debug APK (unminified) is 42.7 MB — that is NOT what ships. The dex (6.4 MB) is now the bulk: Compose + Media3 + app code; further cuts need R8 audits (M3).

## Decisions (M1)
- Single module `:android` (drop `:desktop`, iOS, packaging, fastlane, docs, `common/fonts`). Keep `common/src` + `common/jvm` + `common/ejs`.
- applicationId `io.github.tjshea90.tubehaus.go`, label "TubeHaus Go", minSdk 29, targetSdk 36, `abiFilters armeabi-v7a`, English-only resources
  (`Strings.kt`: `tr(s) = s`, translation tables deleted), system font (no Pretendard), signed with committed `signing/tubehaus-go.keystore`
  (storepass/keypass `android`, alias `tubehausgo`).
- REMOVE: UploadAlerts (15-min JobScheduler = polling), self-updater/`installUpdate` + FileProvider + REQUEST_INSTALL_PACKAGES (would fetch upstream APKs),
  V8 native path (arm64-only), SABR JS bundle (10 MB JS, QuickJS heap up to 1 GB on a 2 GB device — OOM risk). SABR was the 4th fallback; TV(+Cipher)
  and ANDROID_VR remain, and the signed-in TV client covers age/login-gated videos.
- KEEP: `clients.json` daily refresh (drop only the release-check part), Cast, MediaSession service, Coil, quickjs-kt only if still referenced.
- Runtime tuning: load control ~15 s min / 40–50 s max, byte cap ≤ 32 MB, back buffer 5 s; apply the `decodes()` (hardware decoder + size/rate) filter on
  every device, default ≤ 720p H.264 (+ AAC), 480p on mobile data; progress ticker only while playing; bounded Coil memory/disk cache; `onTrimMemory` clears
  caches; baseline profile (hand-written wildcard rules, unmeasured).

## Sign-in design (M2, not started)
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
  NOT verified (needs the user's account): the token poll after approval (`POST /o/oauth2/token`, `grant_type=http://oauth.net/grant_type/device/1.0`,
  refresh with `grant_type=refresh_token`), Bearer on TVHTML5 `/player`, whether Premium formats then appear.
- **Option B (optional, later) — WebView Google login** capturing cookies → SAPISIDHASH headers for WEB clients. Depends on the tablet's WebView version.
- Security: tokens only encrypted (Android Keystore AES-GCM) in app-private storage, never logged/printed/committed/sent anywhere except youtube.com/google.com hosts;
  never ask the user to paste secrets in chat. Sign out = delete tokens (+ revoke).
- To disclose honestly: MT8168 may not hardware-decode VP9 → "1080p Premium" may be hidden by the decoder filter or play in software (stutter).
  Unverifiable here (no Premium account/emulator): must be tested on the tablet; the app should show Account status + a diagnostics page.

## Done
- Private repo created, upstream imported (a12f01c), checkpoint ladder (tools/checkpoint.sh, autosave-loop.sh, resume.sh, hooks), CI workflow
  (.github/workflows/build.yml: tests + release APK + GitHub Release on `milestone(NAME):` commits), committed non-secret signing key, NOTICE.md, CLAUDE.md.
- Baseline build + measurements (table above).

## NEXT STEPS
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
**M2 — sign-in (after M1 ships):** live-check the id/secret scrape + device-code request from the container → `Account` engine + encrypted token vault →
   Bearer on TV client (+refresh on 401) → Account screen in Settings (code + QR-less instructions, status, Premium badge, sign out) → use the signed-in
   TV player path first when signed in (Premium formats, no start ad) → diagnostics ("Share debug info": decoders, chosen client/itag, premium flag, no secrets).
**M3 — polish:** baseline profile, startup/PSS measurements on the tablet (ask the user for `dumpsys meminfo` / stats), subscriptions/library via account feeds (FEsubscriptions with Bearer on TV client).

## Not verified (no emulator / no Premium account in the container)
- Everything that runs on the tablet; Google sign-in flow; Premium/enhanced-bitrate format delivery; real memory/CPU numbers.
