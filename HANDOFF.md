# HANDOFF — tubehaus-go (source of truth for cold resume; keep it accurate)

## Status
- Phase: **P1 — analysis + baseline** (project/CI/checkpoint tooling DONE; nothing optimised yet).
- Repo: https://github.com/tjshea90/tubehaus-go (private), branch `main`. Local checkout `/home/user/tubehaus-go`.
  New session: `add_repo` tjshea90/tubehaus-go (push) → `git clone --depth 1 https://github.com/tjshea90/tubehaus-go /home/user/tubehaus-go`
  → `bash tools/resume.sh`.
- Upstream: biolend83/tubehaus branch `android-app` @ `e0d7d8c` (read-only clones may exist at `/home/user/biolend83/tubehaus-android`;
  re-clone with `GIT_LFS_SKIP_SMUDGE=1 git clone --depth 1 --branch android-app https://github.com/biolend83/tubehaus`).
  The upstream `main` branch is the *server/web* app — NOT what we want. Commit `a12f01c` = pristine import (diff against it = our changes).
- Container: Android SDK platforms 29/34/36/37.0 + build-tools 34/35/36 present; NO NDK (fine: V8/`thv8` only builds when
  `android/v8/lib/libv8_monolith.a` exists). Gradle wrapper 9.3.0 (downloads on first use). JDK 21.
- Reference clones for research (read-only, may be gone): `/home/user/ref/yt-dlp`, `/home/user/ref/MediaServiceCore` (SmartTube's engine, OAuth device flow).

## What the app is (upstream facts, so you don't have to re-read)
- Kotlin 2.2, AGP 8.10.1, Compose BOM 2025.06.01, Media3 1.7.1, OkHttp 5.4, Coil 3.2, quickjs-kt 1.0.5. ~46K LOC Kotlin.
- Own InnerTube engine: `common/src/app/tubehaus/engine/InnerTube.kt` (every request: `InnerTube.call(endpoint, body, client)`),
  `common/jvm/app/tubehaus/engine/YouTube.kt` (search/channel/next/player; player order VISIONOS → IOS_PRODUCER → KIDS → SABR → TV(Cipher) → ANDROID_VR),
  `Net.kt` (single OkHttpClient, `Net.get/post`), `Cipher.kt` (EJS solver for TV client), `Sabr*.kt` + `common/sabr/*.js` (SABR front door; a 10 MB JS bundle).
- Upstream deliberately has NO Google sign-in ("no account"); sign-in is our new feature.
- Upstream applicationId `io.github.biolend83.tubehaus`, minSdk 25, compileSdk/targetSdk 36, all ABIs, bundles Pretendard variable font,
  ~920 KB `Strings.kt` of translations, Android Auto/Cast/TV UI, background upload-alert job, self-updater (downloads upstream APKs!).
- `clients.json` (repo root) is fetched daily by `Remote.kt` from upstream GitHub: that is upstream's live fix channel for YouTube client changes — keep.

## Done
- Private repo created, upstream imported (a12f01c), checkpoint ladder (tools/checkpoint.sh, autosave-loop.sh, resume.sh, hooks), CI workflow
  (.github/workflows/build.yml: tests + release APK + GitHub Release on `milestone(NAME):` commits), committed non-secret signing key, NOTICE.md, CLAUDE.md.

## NEXT STEPS
1. Baseline numbers: the unmodified app was built at `/home/user/biolend83/tubehaus-android` (log in the scratchpad `baseline-build.log`);
   record APK size, per-package dex size, compressed assets, native libs in the table below.
2. Slim build (measure after each step): armeabi-v7a only; minSdk 29; applicationId `io.github.tjshea90.tubehaus.go`, label "TubeHaus Go";
   drop `:desktop`, iOS, packaging, fastlane, docs; remove non-English `Strings.kt` tables; drop Pretendard (system font); decide SABR (10 MB JS)
   and Cast/Android Auto/TV UI/UploadAlerts/self-updater removal by measured cost; baseline profile; R8 rules audit.
3. Runtime tuning: player buffers (README says "buffer sized for 8K"!), cap to HW-decodable (H.264 ≤1080p30, prefer 720p), Coil caches, `isLowRamDevice`, `onTrimMemory`.
4. Sign-in + Premium: see `## Sign-in design` (to be written after research).
5. `apicheck.py` against API 29, unit tests, release build, push, `milestone(...)` commit for CI release, send APK to user.

## Baseline (unmodified upstream, release build)
(pending)

## Not verified (no emulator / no Premium account in the container)
- Everything that runs on the tablet; Google sign-in flow; Premium/enhanced-bitrate format delivery.
