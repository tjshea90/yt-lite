# YT Lite (repo `tjshea90/yt-lite`, formerly `tubehaus-go`) — a light YouTube client for a 2 GB Android 10 Go tablet (MT8168, armeabi-v7a) + YouTube account sign-in

Modified copy of **biolend83/tubehaus** (branch `android-app`, GPL-3.0, imported unmodified in the first commit) — NOT related to the
separate `tjshea90/Tube` app. Goal: the same app, as light/fast as possible on the tablet, plus a way to sign in to the user's own
YouTube account so Premium benefits (no start-ad wait, "1080p Premium"/enhanced-bitrate formats, own subscriptions/library) work.

## FIRST THING EVERY SESSION (cold resume)
1. `bash tools/resume.sh` (also runs via the SessionStart hook; it starts the background autosaver) — git/remote state + NEXT STEPS.
2. Read `HANDOFF.md` fully. It is the source of truth for what is done / in progress / next.
3. If the report says **NO GIT REMOTE** or **Unpushed commits > 0**: fix that before anything else
   (`add_repo` tjshea90/yt-lite with push access — the repo is public since 2026-12-02 —, `git remote add origin https://github.com/tjshea90/yt-lite`, then `bash tools/checkpoint.sh "sync"`).
4. Continue from `## NEXT STEPS` in HANDOFF.md. Do not redo anything under `## Done`. (The history of M1 to M7 is in `docs/history/HANDOFF-archive-M1-M7.md`: read it only when you need the reason for something old.)

## Interruption protocol (the user's usage limit can cut a session at any moment)
Checkpoint ladder — automatic via `.claude/settings.json` hooks, `tools/autosave-loop.sh` and `tools/checkpoint.sh`:
- **L0** every Write/Edit → throttled (90 s) `wip:` commit + background push (hook)
- **L0b** `tools/autosave-loop.sh` every 90 s in the background (covers long builds / edits made outside the hooks)
- **L1** end of every turn (Stop hook) → forced `wip:` commit + push
- **L2** after each finished unit of work → `bash tools/checkpoint.sh "feat: ..."` (real message)
- **L3** each milestone → `bash tools/checkpoint.sh --tag mN-name "msg"` AND update HANDOFF.md first
  (Done / NEXT STEPS must be accurate *before* tagging). A `milestone(NAME): ...` commit that is the TIP of a push to `main` makes CI publish a GitHub Release with the APK (see "Branches and releases").
Rule: before starting any task >10 minutes, write its plan + first step under `## NEXT STEPS` in HANDOFF.md.
Rule: never leave HANDOFF.md describing work that isn't in a commit.
Note: the cloud session may have been started in a *different* repo (the Tube app); hooks then do not cover this repo —
run `bash tools/autosave-loop.sh start` and call `tools/checkpoint.sh` by hand after each unit of work.

## Branches and releases (since the merge of 2026-12-04)
- `main` is the default branch and the release branch. The session branch `ccr-08246583-9xx85y` was merged into it by fast-forward on 2026-12-04 (no squash, because HANDOFF.md and AUDIT.md cite commit SHAs; no PR). A new session works on its own branch from `main`.
- CI (`.github/workflows/build.yml`) tests and builds every push to `main` and every pull request; it skips a pushed tip whose message starts with `wip:`. It publishes a GitHub Release only for a PUSH to `main` whose TIP commit message starts with `milestone(NAME)`:
  the Release name and the tag are NAME, the asset is `YTLite-NAME.apk`. CI creates the tag; a tag push from the cloud container gets HTTP 403.
- To release: finish and verify on your branch; `git fetch origin && git merge origin/main` FIRST (`sync-clients.yml` bot-pushes `clients.json` to `main` weekly when upstream changed it, and a merge commit must not become the tip); update HANDOFF.md; make the milestone commit LAST
  (`bash tools/checkpoint.sh --tag NAME "milestone(NAME): ..."`); then `git push origin <that commit's sha>:refs/heads/main` (fast-forward only, never force) and read the run: `gh api 'repos/tjshea90/yt-lite/actions/runs?branch=main&per_page=2'`.
- Ordinary work (docs, tools) goes to `main` the same way with a tip that does not start with `milestone(`: CI builds and tests it and publishes nothing. An autosave `wip:` commit must never be the tip you push.
- Repository settings (description, topics) cannot be changed from the cloud container: the proxy answers HTTP 403 "Repository settings writes are not permitted through this proxy"; the user does it on github.com. Do not retry or work around it.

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
- After adding a Settings row or any UI behind a condition: `python3 tools/dexstrings.py android/build/outputs/apk/release/android-release.apk "<its label>"` (exit 1 = missing): R8 removes a row whose condition folds to false and nothing else shows it (1.9.0 lost two rows that way).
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
- Stack: Kotlin 2.2, Compose BOM 2025.06.01 (compose-ui 1.8.3), Media3 1.7.1, OkHttp 5.4, Coil 3.2, quickjs-kt 1.0.5, AGP 8.10.1, Gradle wrapper 9.3.0, JDK 21; single module :android compiles android/src/main/kotlin + common/src + common/jvm; package app.ytlite, application id io.github.tjshea90.ytlite; app.version in gradle.properties (now 1.10.0); versionCode derived from git commit time
- Target: Android 10 (API 29) Go, 2 GB RAM, MT8168 4xA53, armeabi-v7a only, WebView 74; never Google Play Services/GMS/Firebase; budgets APK < 40 MB, PSS <= 90 MB idle, cold start < 5 s, no largeHeap, no polling, bound every list/cache
- Verify: gradlew (online; --offline failed in M11/M12) assembleDebug testDebugUnitTest assembleRelease lintRelease, then python3 tools/apicheck.py after dependency/large code changes; run Gradle detached and wait with an until-grep loop on the log, foreground sleep is blocked. Baseline 1.10.0: 249 tests (1 skipped = live), lint 0 errors/59 warnings/27 hints, apicheck 235 refs 0 unreviewed
- Release APK android/build/outputs/apk/release/android-release.apk (7,868,634 B in 1.7.0, 1.8.0 and 1.9.0; 7,901,406 B in 1.10.0), signed with the committed non-secret key signing/ytlite.keystore; apkanalyzer at /opt/android-sdk/cmdline-tools/latest/bin/apkanalyzer with JAVA_TOOL_OPTIONS and _JAVA_OPTIONS set empty
- Checkpoint ladder: bash tools/resume.sh first each session, read HANDOFF.md (short since M10; history in docs/history/HANDOFF-archive-M1-M7.md); bash tools/checkpoint.sh msg after each unit of work; milestone = update HANDOFF.md first, then checkpoint.sh --tag NAME with a message starting milestone(NAME); trailers in .checkpoint/trailers; autosave loop commits wip every 90 s
- Releases: default branch main; build.yml runs on push to main and PRs, skips a pushed tip starting wip:, publishes a GitHub Release only for a push to main whose TIP commit message starts milestone(NAME) (asset YTLite-NAME.apk, tag created by CI; tag pushes from the container get 403); release flow = merge origin/main into branch first (sync-clients.yml bot pushes clients.json weekly), milestone commit last, push its sha to refs/heads/main fast-forward only, check the run with gh api actions/runs?branch=main
- Proxy: pushes to refs/heads/* work; tag pushes 403; repository settings writes (description, topics) 403 so the user pastes them; origin URL still says tubehaus-go and works by redirect
- HANDOFF.md must keep exactly the headings Status and NEXT STEPS because tools/resume.sh prints only those; never leave HANDOFF.md describing work that is not in a commit
- Rules: honest reporting (state what was not verified; no emulator, the tablet is the only real test); never log/print/commit/send cookies or tokens; credentials only Keystore-encrypted, sent only to youtube.com/google.com hosts; no PR unless the user asks; keep GPL-3.0 + upstream attribution; app name YT Lite everywhere; UI strings through tr(); prefer deleting code to adding dependencies
- Repo public since 2026-12-02: redact accessibility service ids and personal ids before saving reports under docs/perf
- Self-test semantics: missed a refresh = frame over 33 ms; UI-thread sampler about every 20 ms; test banner shows 3 lines of 12 sp beside Stop (keep text <= about 110 chars); report sentences must not claim more than the data

### Key Decisions
- Decision: M11 (1.8.0) video picture is a TextureView by default (Settings.textureSurface = true, 'Sharper video picture'); SurfaceView is the opt-out 'lighter' path — Reason: the user's own A/B test on the MT8168 tablet found the TextureView 'significantly more crisp, even on the same videos'; decoders are bit-exact so the display path differs; cost measured in the 1.5.0 report (17x window frames, higher CPU clock, 0.0 % dropped video frames) stays visible in the Performance test
- Decision: ANR mitigation = ExoPlayer detach timeout 1 s + zero-polling Slow log of main-thread calls over 250 ms in the account report; a StallWatch thread was rejected — Reason: project rule no polling; cause of the user's 'isn't responding' dialogs was never seen (no ApplicationExitInfo on Android 10)
- Decision: resume-after-swipe = PlayerState.idle + AndroidPlayer.play() prepares when IDLE + Playback.revive from MainActivity.onStart and the rail Resume — Reason: PlaybackService.onTaskRemoved stop() leaves ExoPlayer IDLE while Playback.video and the page live on
- Decision: merge by fast-forward (push exact sha 2c162ce to refs/heads/main), no squash, no PR, no history rewrite — Reason: HANDOFF.md and AUDIT.md cite commit SHAs a squash would orphan; resume tooling would flag the old branch forever; user asked for a merge, not a PR
- Decision: push the milestone commit 2c162ce to main BEFORE any docs commit — Reason: CI publishes a GitHub Release only for a push to main whose TIP message starts with milestone(; branch tip bfdbfa1 was a docs commit and would have published nothing
- Decision: cleanup = docs/metadata only; old Releases m1-slim/m2-signin/m2c-quickjs and the session branch left alone; origin URL still tubehaus-go (redirect works) — Reason: nothing can be verified on the tablet; deleting Releases/branches was not asked and is hard to undo; user can delete
- Decision: finished history (Done up to M7, NEXT STEPS M7 and older, M1-era Baseline/Decisions, old long Phase text, per-version Not-verified notes) moved VERBATIM to docs/history/HANDOFF-archive-M1-M7.md; HANDOFF.md keeps exactly the headings Status and NEXT STEPS — Reason: every cold resume reads all of HANDOFF.md (153 KB → 54 KB saves usage); tools/resume.sh awk prints only those two headings; lossless, a check script found 0 missing lines
- Decision: paragraph 'M6 measurement protocol' stays in HANDOFF.md NEXT STEPS — Reason: comment in common/src/app/ytlite/ui/PerfTest.kt points to it and the cleanup touches no app code
- Decision: before the next release merge origin/main into the branch and make the milestone commit the LAST commit, then push its sha to main — Reason: sync-clients.yml bot pushes clients.json to main weekly; a merge commit must not become the pushed tip or CI publishes no Release
- Decision: repo description/topics handed to the user as text, never retried — Reason: proxy answers HTTP 403 Repository settings writes are not permitted; hard policy, no workaround
- Decision: M9 ComposeA11y empties Compose's private enabledServices list by reflection while no screen reader is on (rule A11yLite, Settings switch Skip the screen-reader work default on, report head line says OFF or ON with reason) — Reason: Compose 1.8.3 does all accessibility work behind enabledServices.isNotEmpty(); 1.5.0 report showed two accessibility services costing 8-37 % of the UI thread while scrolling
- Decision: scroll boost = one lowest-priority spinner thread (CpuHold) while any list moves (ScrollGate.onMoving → AppState hook → Platform.boostCpu → CpuHold.scroll), 400 ms tail, 40 s cap; power saver/thermal asked by the spinner thread every 2 s never the UI thread; hook wrapped so it cannot break a scroll; MainActivity.onStop releases it — Reason: held-CPU test part showed clock lag is the main flick-miss cause (7.8 → 2.5 %); programmatic scroll gets no vendor touch boost; review found unguarded binder calls on UI thread
- Decision: CpuHold keeps separate held (test experiment) and scrolling (boost) wants — Reason: boost's delayed stop would end the test's held part after 0.4 s and the report would falsely say the hold did not work
- Decision: Settings.scrollBoost tri-state (null = automatic = on only where ActivityManager.isLowRamDevice) — Reason: benefit measured on one Go tablet only
- Decision: rejected slimming card semantics — Reason: javap of ui-release 1.8.3 shows clearAndSetSemantics does not shrink the accessibility tree walk; the cost is the owner's two accessibility services (ids redacted in public repo)
- Decision: finger step in the test: boost forced off/on/off via PerfTest.boost(); list started two screens down; any open video closed; Back/Stop ends test — Reason: a real finger may get a vendor touch boost the programmatic scroll never gets
- Decision: report must not claim more than the data: no boost verdict when parts drew very different frame counts (< 70 % of max) or the boost part ran under power saver/thermal >= moderate; clocks judged against the highest clock seen; 'did not work' only if plain clock not already near top — Reason: reviewer findings; one run, one person
- Decision: Kestrel browser got the learnings in its own repo (alpha124/125: page accessibility off unless a screen reader, clock logging, opt-in boost experiment OFF) — Reason: same tablet; supersedes the older 'browser repos untouched in M8'; nothing run on the tablet
- Decision: test moves lists via the app's own scroll calls (no touch injection), each step inside a frame callback, every vertical list registers PerfList, test videos found dynamically and saved in perftest-videos.txt, Store.quiet blocks history/resume/learning during a test, finish() always clears running — Reason: touch injection untestable in the container and a silent no-op is worse; the touch-eating banner scrim must never stay

- Decision: M12 (1.9.0) 60 fps on the TextureView = HalfRate (HalfRateRenderer overrides MediaCodecVideoRenderer.processOutputBuffer and skips every second picture; setting '60 fps videos' Automatic/Every second/Every picture; Automatic only after two 3 s windows under 80 % of the video's rate; TextureView only) — Reason: the 1.5.0 report drew 36 uneven window frames/s for 60 fps video (GPU commands the long step, 0.0 % decoder drops) and YouTube has no 30 fps stream for 60 fps sources at 720p+, so setMaxVideoFrameRate(30) would pick 480p30; not tried on the tablet
- Decision: M12 changed no quality plan and no stored codec (VP9 in the user's file) — Reason: 'Best available' already limits to 1.25x the panel (720p, where bilinear stays honest at 2.13x down); Automatic = H.264 first on this low-RAM tablet; the user is asked to compare by eye; docs/TEXTUREVIEW-TUNING.md has the claim-by-claim verdicts (Gemini's setOpaque, bitrate cap, buffers, SurfaceTexture reuse rejected)
- Decision: M12 report additions (DisplayGpu: panel modes, GL driver and EGL/GL extensions; decoder colour formats; 'Pictures shown'; full-screen 60 fps step) — Reason: MC1 vs MC2, buffer-age/partial-update, the real refresh modes and the shown-picture rate cannot be read from source; the next report settles them
- Decision: M13 (1.10.0) 60 fps on the TextureView, four parts: (1) FASTER DECODER = Quality.plan(slow) / Quality.faster + AndroidPlayer.busyDecoder: when a video above 30 fps has a hardware decoder rated under 1.5x its rate at that size (VP9 68 fps at 720p vs 60 needed), the first other codec at the SAME size with room takes over (H.264 145 fps); setting 'Faster decoder for 60 fps videos' default on, a codec picked in the video's own menu is never overruled; (2) EVEN PICTURE TIMING = EvenRelease (HandlerThread, releaseOutputBuffer(index, true) one refresh before Media3's snapped target, at most 4 held, cancelled under the lock on flush/seek/release/disable, 5 swallowed errors in 10 s switch it off; setting default on); (3) HalfRate is a LADDER (0 plain, 1 CpuHold.video, 2 every second picture), each rung judged by the window's real frame rate (80 % of the video's rate, two 3 s windows); (4) ambient glow off whenever the picture is a TextureView, DisplayGpu.probe (fixed shader job cold / back to back / 16.7 ms / 33 ms cadence) in the report head, Performance test Video B = seven 720p60 steps by codec and timing (about 13 min) — Reason: the 1.5.0 report shows a window frame costs 22-38 ms whatever is on it (GED raises the GPU clock only at 70 % load: a 33 ms lockstep is the hypothesis), Media3 hands pictures to a TextureView 0-50 ms early at 10 ms ticks and a SurfaceTexture ignores the release time (uneven arrival), and the VP9 hardware decoder runs 88 % busy at 60 fps; none of it run on the tablet, section 7 of docs/TEXTUREVIEW-TUNING.md has the sources and what the next report must show
- Decision: M13 rejected or deferred: setMaxVideoFrameRate(30) (picks 480p30), a GPU hold thread (contention, untestable here; only the probe), a separate video window (invasive), an offscreen cache of the page below the video (speculative: the evidence says content is not the cost), a quality-plan change, a rewrite of the stored codec — Reason: nothing can be run here, so each change must switch itself off or be switchable, and the next report decides
- Decision: SwitchPlayer (app.player) must forward EVERY VideoPlayer member; SwitchPlayerTest reads Platform.kt and Cast.kt and fails on a missing override (allowed gap: canSound / setSound, upstream's, left alone: forwarding would switch on audio processing nobody measured). After adding a Settings row look for its label in the release dex (dexdump -d under /opt/android-sdk/build-tools/36.0.0 or a string-table parser) — Reason: in 1.9.0 the '60 fps videos' rows were folded away by R8 because SwitchPlayer returned the interface default canHalfRate = false, and the test's setHalfRate calls were no-ops; only the dex showed it

<!-- handoff:learnings:end -->
