# YT Lite (repo `tjshea90/yt-lite`, formerly `tubehaus-go`) — a light YouTube client for a 2 GB Android 10 Go tablet (MT8168, armeabi-v7a) + YouTube account sign-in

Modified copy of **biolend83/tubehaus** (branch `android-app`, GPL-3.0, imported unmodified in the first commit) — NOT related to the
separate `tjshea90/Tube` app. Goal: the same app, as light/fast as possible on the tablet, plus a way to sign in to the user's own
YouTube account so Premium benefits (no start-ad wait, "1080p Premium"/enhanced-bitrate formats, own subscriptions/library) work.

## FIRST THING EVERY SESSION (cold resume)
1. `bash tools/resume.sh` (also runs via the SessionStart hook; it starts the background autosaver) — git/remote state + NEXT STEPS.
2. Read `HANDOFF.md` fully. It is the source of truth for what is done / in progress / next.
3. If the report says **NO GIT REMOTE** or **Unpushed commits > 0**: fix that before anything else
   (`add_repo` tjshea90/yt-lite — tjshea90/tubehaus-go until the user has renamed it on GitHub; try yt-lite first — with push access, `git remote add origin ...`, then `bash tools/checkpoint.sh "sync"`).
4. Continue from `## NEXT STEPS` in HANDOFF.md. Do not redo anything under `## Done`.

## Interruption protocol (the user's usage limit can cut a session at any moment)
Checkpoint ladder — automatic via `.claude/settings.json` hooks, `tools/autosave-loop.sh` and `tools/checkpoint.sh`:
- **L0** every Write/Edit → throttled (90 s) `wip:` commit + background push (hook)
- **L0b** `tools/autosave-loop.sh` every 90 s in the background (covers long builds / edits made outside the hooks)
- **L1** end of every turn (Stop hook) → forced `wip:` commit + push
- **L2** after each finished unit of work → `bash tools/checkpoint.sh "feat: ..."` (real message)
- **L3** each milestone → `bash tools/checkpoint.sh --tag mN-name "msg"` AND update HANDOFF.md first
  (Done / NEXT STEPS must be accurate *before* tagging). A `milestone(NAME): ...` commit makes CI publish a GitHub Release with the APK.
Rule: before starting any task >10 minutes, write its plan + first step under `## NEXT STEPS` in HANDOFF.md.
Rule: never leave HANDOFF.md describing work that isn't in a commit.
Note: the cloud session may have been started in a *different* repo (the Tube app); hooks then do not cover this repo —
run `bash tools/autosave-loop.sh start` and call `tools/checkpoint.sh` by hand after each unit of work.

## Target device & budgets (skill: tj-android-kit:low-ram-android)
Android 10 (API 29), Go edition, 2 GB RAM, MediaTek MT8168 (4× Cortex-A53), 32-bit → ship `armeabi-v7a` only.
Budgets: APK < 40 MB, PSS ≤ 90 MB idle, cold start < 5 s. Go disables PiP / overlays / split-screen → never depend on them.
No largeHeap, no polling, no off-screen services except active playback/download. Bound every list and cache.
MT8168 hardware decodes H.264 reliably; VP9/AV1 are NOT assumed (the app picks by what MediaCodecList reports as hardware).
No Google Play Services on the tablet: no GMS/Firebase APIs, ever.

## Layout
`android/` app module (Compose UI shell, ExoPlayer, services, `Vault` = Keystore token store, `WebSolver`/`QuickSolver` = the link solver) ·
`common/src` shared Kotlin (engine, data, ui) · `common/jvm` JVM-only engine bits (OkHttp, `YouTube.kt`, `Account.kt` = TV device-code sign-in) ·
`common/ejs` yt-dlp's `n`/signature solver (JS + `fastpre.js`), run in a hidden WebView when it is ≥ 93, else in QuickJS (`SolverChain`). SABR is removed.

## Build / verify
- `./gradlew :android:assembleRelease` (R8 + shrink; APK in `android/build/outputs/apk/release/`) · `./gradlew :android:testDebugUnitTest`
- After ANY dependency change or large code move: `./gradlew :android:assembleDebug && python3 tools/apicheck.py` (calls to APIs missing on API 29).
- No emulator in the cloud container; on-device behaviour is only verified by the user's tablet. Say so honestly.
- Signed with the committed non-secret key `signing/ytlite.keystore` (so every build installs over the previous one).

## Rules
- Honest reporting: do not claim something works unless a command proved it. Say what was NOT verified.
- Sign-in security: never log, print, commit or send cookies/tokens; never ask the user to paste secrets into chat; store credentials
  only encrypted (Android Keystore) in app-private storage; send them only to youtube.com / google.com hosts.
- Keep GPL-3.0 + upstream attribution (LICENSE, NOTICE.md). The app is **YT Lite** everywhere (label, strings, package `app.ytlite`, id `io.github.tjshea90.ytlite`);
  the only "TubeHaus" text left is credit to the upstream author. Prefer deleting code to adding dependencies; check APK size after each change.
- Commits made by Claude end with the attribution trailers given in the session's system reminder: write those lines once per session to `.checkpoint/trailers`
  (untracked; `tools/checkpoint.sh` appends them to every checkpoint; without the file it adds a generic co-author line).
