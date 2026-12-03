# YT Lite (repo `tjshea90/yt-lite`, formerly `tubehaus-go`) — a light YouTube client for a 2 GB Android 10 Go tablet (MT8168, armeabi-v7a) + YouTube account sign-in

Modified copy of **biolend83/tubehaus** (branch `android-app`, GPL-3.0, imported unmodified in the first commit) — NOT related to the
separate `tjshea90/Tube` app. Goal: the same app, as light/fast as possible on the tablet, plus a way to sign in to the user's own
YouTube account so Premium benefits (no start-ad wait, "1080p Premium"/enhanced-bitrate formats, own subscriptions/library) work.

## FIRST THING EVERY SESSION (cold resume)
1. `bash tools/resume.sh` (also runs via the SessionStart hook; it starts the background autosaver) — git/remote state + NEXT STEPS.
2. Read `HANDOFF.md` fully. It is the source of truth for what is done / in progress / next.
3. If the report says **NO GIT REMOTE** or **Unpushed commits > 0**: fix that before anything else
   (`add_repo` tjshea90/yt-lite with push access — the repo is public since 2026-12-02 —, `git remote add origin https://github.com/tjshea90/yt-lite`, then `bash tools/checkpoint.sh "sync"`).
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

<!-- handoff:learnings:begin -->
## Session Learnings (auto-updated by handoff)

### Implicit Rules
- Stack: Kotlin 2.2, Compose BOM 2025.06.01, Media3 1.7.1, OkHttp 5.4, Coil 3.2, quickjs-kt 1.0.5, AGP 8.10.1, Gradle wrapper 9.3.0, JDK 21. Single Gradle module :android compiles android/src/main/kotlin + common/src + common/jvm. Package app.ytlite, application id io.github.tjshea90.ytlite. app.version in gradle.properties (now 1.3.0); versionCode derived from git commit time.
- Target: Android 10 (API 29) Go, 2 GB RAM, armeabi-v7a only, no Google Play Services/GMS/Firebase ever, WebView 74. Budgets: APK < 40 MB, PSS <= 90 MB idle, cold start < 5 s, no largeHeap, no polling, bound every list/cache.
- Verify: ./gradlew :android:assembleDebug, :android:testDebugUnitTest, :android:assembleRelease, :android:lintRelease, python3 tools/apicheck.py after dependency/large code changes. Use --offline. Run Gradle detached via nohup bash -c "... > log; echo exit=$? >> log" plus until-grep waiter.
- Release APK: android/build/outputs/apk/release/android-release.apk, signed with committed non-secret key signing/ytlite.keystore (public by design). apkanalyzer: /opt/android-sdk/cmdline-tools/latest/bin/apkanalyzer with JAVA_TOOL_OPTIONS= and _JAVA_OPTIONS= set empty.
- Checkpoint ladder: bash tools/resume.sh first each session (reads HANDOFF.md). bash tools/checkpoint.sh "msg" after each unit of work. Milestone: update HANDOFF.md first, then bash tools/checkpoint.sh --tag NAME "milestone(NAME): ...". Trailers in .checkpoint/trailers. Autosave loop commits wip every 90 s. CI publishes GitHub Release only for push to main whose head commit starts with milestone(.
- Rules: honest reporting (say what was not verified; no emulator, tablet is first real test). Never log/print/commit/send cookies or tokens. Credentials only Keystore-encrypted, sent only to youtube.com/google.com hosts. No PR unless user asks. Keep GPL-3.0 + upstream attribution. App name YT Lite everywhere. UI strings through tr(). Prefer deleting code to adding dependencies. Repo public since 2026-12-02.

### Key Decisions
- Decision: test scrolls lists via app's own scroll calls, no touch injection — Reason: a touch driver cannot be tested in the container and one that silently does nothing is worse (HANDOFF.md M5b design decisions).
- Decision: each scroll step taken INSIDE frame callback (withFrameNanos + dispatchRawDelta) — Reason: compose/measure work attributed to frame like a finger drag; flicks use animateScrollBy.
- Decision: every vertical list registers PerfList via PerfTrack (ItemGrid LazyGridState AND Home2.kt's two LazyColumn feeds, default design look==3) — Reason: Home's default look is LazyColumn, not grid.
- Decision: videos found dynamically (A: 720p H.264 at <=30 fps; B: 720p H.264 at 50+ fps accepted by player.plays()), saved to perftest-videos.txt the moment each is found — Reason: no hard-coded ids that go stale, and the kept pair makes every later test play the same two videos (fair A/B), even when a later search runs out of time. Video B played 4 times (default / Smoother video decoding ON / Compatible video picture ON / default again as noise floor) — Reason: 4th run measures run-to-run noise.
- Decision: Store.quiet (runtime only) blocks history, resume points, learning, SponsorBlock during test; stored settings never written; restore() in finally under NonCancellable; job starts CoroutineStart.UNDISPATCHED — Reason: Stop/onStop can never cancel it before its try/finally.
- Decision: finish() always clears running in finally — Reason: touch-eating scrim of banner must never stay up.
- Decision: memory and battery temperature sampled between measured parts, never during them — Reason: a periodic 10 s sampler stalled parts (getProcessMemoryInfo takes memory lock), so it was removed.
- Decision: data estimate in dialog 250-300 MB — Reason: user disclosure before 10 min run.
- Decision: no PR unless user asks; user merges branch; commits via bash tools/checkpoint.sh — Reason: user's own merge gate and CI release trigger control.

<!-- handoff:learnings:end -->
