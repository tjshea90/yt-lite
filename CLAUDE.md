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
- Stack: Kotlin 2.2, Compose BOM 2025.06.01, Media3 1.7.1, OkHttp 5.4, Coil 3.2, quickjs-kt 1.0.5, AGP 8.10.1, Gradle wrapper 9.3.0, JDK 21; single module :android compiles android/src/main/kotlin + common/src + common/jvm; package app.ytlite, application id io.github.tjshea90.ytlite; app.version in gradle.properties (now 1.6.0); versionCode derived from git commit time.
- Target: Android 10 (API 29) Go, 2 GB RAM, MT8168 4xA53, armeabi-v7a only, WebView 74; never Google Play Services/GMS/Firebase; budgets APK < 40 MB, PSS <= 90 MB idle, cold start < 5 s, no largeHeap, no polling, bound every list/cache.
- Verify: ./gradlew --offline :android:assembleDebug :android:testDebugUnitTest :android:assembleRelease :android:lintRelease, then python3 tools/apicheck.py after dependency/large code changes. Run Gradle detached (nohup bash -c "... > log; echo exit=$? >> log") and wait with until-grep loop; foreground sleep blocked. Baseline 1.6.0: 183 tests (1 skipped = live), lint 0 errors/59 warnings, apicheck 235 refs 0 unreviewed.
- Release APK android/build/outputs/apk/release/android-release.apk (7,852,250 B in 1.6.0), signed with committed non-secret key signing/ytlite.keystore; apkanalyzer at /opt/android-sdk/cmdline-tools/latest/bin/apkanalyzer with JAVA_TOOL_OPTIONS= and _JAVA_OPTIONS= set empty.
- Checkpoint ladder: bash tools/resume.sh first each session, read HANDOFF.md; bash tools/checkpoint.sh "msg" after each unit of work; milestone = update HANDOFF.md first, then bash tools/checkpoint.sh --tag NAME "milestone(NAME): ..."; trailers in .checkpoint/trailers; autosave loop commits wip every 90 s; CI publishes GitHub Release only for push to main whose head commit starts with milestone(.
- Rules: honest reporting (state what was not verified; no emulator, tablet is only real test); never log/print/commit/send cookies or tokens; credentials only Keystore-encrypted, sent only to youtube.com/google.com hosts; no PR unless user asks; keep GPL-3.0 + upstream attribution; app name YT Lite everywhere; UI strings through tr(); prefer deleting code to adding dependencies.
- Repo public since 2026-12-02: redact accessibility service ids and personal ids before saving reports under docs/perf.
- Self-test semantics: 'missed a refresh' = frame over 33 ms; UI-thread sampler ~every 20 ms; test banner shows 3 lines of 12 sp beside Stop (keep text <= ~110 chars); report sentences must not claim more than the data.

### Key Decisions
- Decision: scroll boost = one lowest-priority spinner thread (CpuHold) while any list moves: ScrollGate.onMoving → AppState hook → Platform.boostCpu → CpuHold.scroll; 400 ms tail, 40 s cap — Reason: held-CPU test part proved clock lag is main flick-miss cause (7.8 → 2.5 %); programmatic scroll gets no vendor touch boost under schedutil.
- Decision: power saver/thermal (>= moderate) asked by spinner thread every 2 s, never UI thread; hook wrapped so it cannot break a scroll; thread-start failure caught; MainActivity.onStop releases boost — Reason: review found unguarded binder calls + possible OutOfMemoryError on UI thread; stopped activity never reports scroll end.
- Decision: CpuHold keeps separate held (test experiment) and scrolling (boost) wants — Reason: boost's delayed stop would otherwise end the test's held part after 0.4 s and report would falsely say hold did not work.
- Decision: Settings.scrollBoost tri-state (null = automatic); automatic = on only where ActivityManager.isLowRamDevice (Platform.lowRam) — Reason: benefit measured on one Go tablet only; old default (heap <= 300 MB or low-RAM) covers most phones.
- Decision: rejected slimming card semantics — Reason: javap of ui-release 1.8.3 shows clearAndSetSemantics does not shrink Compose accessibility tree walk; cost is owner's two services (<accessibility service 1>, <accessibility service 2>) → recommended A/B: switch both off in Android Settings → Accessibility, rerun; narrow their event types / drop window-content capability.
- Decision: finger step design: boost forced off/on/off via PerfTest.boost() (tells a list already moving); list started two screens down (avoid pull-to-refresh); any open video (incl. mini player) closed; part cut short if video opens; Back/Stop ends test (banner says so) — Reason: real finger may get vendor touch boost the programmatic scroll never gets; validity of comparison.
- Decision: report must not claim more than data: no boost verdict when parts drew very different frame counts (< 70 % of max) or boost part ran under power saver/thermal >= moderate; clocks judged against highest clock in the report, not MT8168 absolutes; 'did not work' only if plain clock not already near top; each part shows own seconds — Reason: reviewer findings; one-run, one-person numbers.
- Decision: browser repos (kestrel) deliberately untouched in M8 — Reason: boost unproven on tablet; accessibility finding applies to every app, mention only.
- Decision: no PR created; branch not merged to main; APK sent directly — Reason: owner merges; CI releases only from main HEAD commit starting with milestone(.
- Decision: earlier standing decisions kept: test moves lists via app's own scroll calls (no touch injection; untestable in container, silent no-op worse); each scroll step taken inside frame callback; every vertical list registers PerfList via PerfTrack; test videos found dynamically and saved to perftest-videos.txt so every later run plays the same pair; Store.quiet blocks history/resume/learning during test; finish() always clears running so touch-eating banner scrim never stays.

<!-- handoff:learnings:end -->
