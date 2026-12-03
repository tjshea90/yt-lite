---
date: 2026-12-03T06:56:48.375Z
project: tubehaus-go
session: 242f3de9
schema_version: 1
next_steps_count: 6
has_blockers: true
keywords: perf test, m5b, yt-lite, performance report, perftest, handoff, milestone m5b, m6
headline: Goal: YT Lite (GitHub tjshea90/yt-lite, local /home/user/tubehaus-go, branch ccr-08246583-9xx85y, GPL-3.0 modified copy 
---

# Session Handoff Snapshot
> **Generated:** 12/3/2026, 6:56:48 AM

## 🎯 High-Level Objective
* **Goal:** Goal: YT Lite (GitHub tjshea90/yt-lite, local /home/user/tubehaus-go, branch ccr-08246583-9xx85y, GPL-3.0 modified copy of biolend83/tubehaus, unrelated to tjshea90/Tube) = light YouTube client for 2 GB Android 10 Go tablet (MT8168B, Mali-G52 MC2, armeabi-v7a, 600x973 at 170 dpi) with YouTube TV device-code sign-in. Milestone M5b: Settings > About > Performance test runs full measurement protocol unattended (17 steps, ~10 min, ~250-300 MB data), ends with ONE report (shown, auto-copied to clipboard, saved to dataDir/perftest-last.txt after every step) user pastes to Claude. Core intent: replace manual multi-run measurement protocol with in-app automatic test so user only sends finished report; purpose = data for M6 default-tuning decisions.

## 📌 Current State & Next Steps
* **Status:** Done: M5b built (v1.3.0, milestone commit 29435ac pushed on branch ccr-08246583-9xx85y; not merged, no PR opened because user merges branch and PR only on request). Independent read-only review found 9 defects, all fixed (9d0e368, 2b6efed). Verified only by build/tests/lint/apicheck. APK sent to user. Remaining: user on-device run and pasted report (only user can do it: no emulator in container); branch merge by user. Why nothing further automated: device behaviour unverifiable here. Nothing in 1.3.0 has run on a device.
* **Blocker:** None in the container. Only gap is on-device verification, which only the user can do. Nothing in 1.3.0 has run on a device.
* **Next Action:** User installs YT-Lite-1.3.0.apk over 1.2.0, plugs in charger, runs Settings > About > Performance test (about 10 min, hands off), pastes finished report to Claude.

### Remaining Queue
- [ ] New session reads report top to bottom: head (version, how it ended, tablet start/end, battery temps, settings in force), 'What stood out' verdict lines, per-phase frame lines and video lines, video-B comparison (4th run is noise floor), 'Steps that did not complete'. If the 60 fps video was not found, that itself is a finding.
- [ ] Then M6: pick from open [ ] items in HANDOFF M5 ledger according to numbers; change defaults only when a switch clearly wins in two runs.
- [ ] Queued small ideas: show Copy report during account check; 'about half a minute' wording; player id in solver line.
- [ ] User still must merge branch ccr-08246583-9xx85y into main (squash merge titled milestone(...) publishes CI release). User's age-restricted-video test on TV player still unanswered.
- [ ] Nothing in 1.3.0 has run on a device: if report shows driver failure, fix driver first.

## 🛠️ Modified Files Delta
* common/src/app/ytlite/ui/PerfTest.kt: new driver, 17 steps (593 lines)
* common/src/app/ytlite/ui/PerfReport.kt: new pure report builder + PerfPick (194 lines)
* common/src/app/ytlite/ui/PerfRunner.kt: new per-step timeout, PerfSkip, restore in finally (47 lines)
* common/src/app/ytlite/ui/PerfScrolling.kt: new slow loop inside frame, flicks via animateScrollBy (68 lines)
* common/src/app/ytlite/ui/PerfScroll.kt: new PerfList registry + PerfTrack (57 lines)
* common/src/app/ytlite/ui/PerfTestUi.kt: new confirm dialog, banner with Stop and scrim, result dialog with copy/share (137 lines)
* common/src/app/ytlite/ui/Components.kt: ItemGrid calls PerfTrack
* common/src/app/ytlite/ui/Home2.kt: both Home LazyColumn feeds call PerfTrack
* common/src/app/ytlite/ui/AppState.kt: perf holder
* common/src/app/ytlite/ui/App.kt: perfBars hook, PerfTestHost
* common/src/app/ytlite/ui/SettingsScreen.kt: About row for Performance test
* common/src/app/ytlite/data/Store.kt: quiet (runtime only) and noHistory
* common/src/app/ytlite/ui/Playback.kt: learnNow uses Store.noHistory; SponsorBlock skipped while Store.quiet
* common/src/app/ytlite/ui/SearchScreen.kt: two history/learning guards use Store.noHistory
* common/src/app/ytlite/rec/Recommend.kt: respects Store.quiet/noHistory
* common/src/app/ytlite/ui/Platform.kt: perf hooks, playbackStats
* common/src/app/ytlite/ui/Cast.kt: perf hook (1 line)
* common/jvm/app/ytlite/engine/Sys.kt: monoMs (3 lines)
* android/src/main/kotlin/app/ytlite/android/FrameStats.kt: per-part frame counts, rewritten (94 lines changed)
* android/src/main/kotlin/app/ytlite/android/AndroidPlayer.kt: DecoderCounters stats (43 lines)
* android/src/main/kotlin/app/ytlite/android/TubeApp.kt: device state (47 lines)
* android/src/main/kotlin/app/ytlite/android/MainActivity.kt: Back/onStop stop the test (3 lines)
* android/src/test/kotlin/app/ytlite/ui/PerfReportTest.kt: new tests
* android/src/test/kotlin/app/ytlite/ui/PerfRunnerTest.kt: new tests
* android/src/test/kotlin/app/ytlite/ui/PerfScrollingTest.kt: new tests
* android/src/test/kotlin/app/ytlite/ui/PerfPickTest.kt: new tests
* android/src/test/kotlin/app/ytlite/data/StoreQuietTest.kt: new tests
* gradle.properties: app.version 1.3.0
* HANDOFF.md, AUDIT.md, README.md: docs (M5b status, version, what happens after report)

## 🚫 Failed Approaches (DO NOT RETRY)
* Approach: first driver version registered only ItemGrid's LazyGridState → Result: under default design Home's LazyColumn never found, test would wait 60 s and blame Home → Lesson: register every vertical list type (PerfList/PerfTrack), not one.
* Approach: withFrameNanos then scrollBy after resumption → Result: compose/measure work ran outside metered frame → Lesson: scroll inside the frame callback.
* Approach: Search step called awaitList right after app.go() → Result: could grab list of page being left → Lesson: pass an except parameter to awaitList.
* Approach: periodic 10 s memory/heat sampler → Result: stalled measured parts (getProcessMemoryInfo takes memory lock) → Lesson: sample only between parts; removed.
* Approach: pickVideos saved picks only after both searches → Result: slow search for B lost good A → Lesson: save each pick at once.
* Approach: streamOf swallowed the step's own TimeoutCancellationException → Result: timeouts masked → Lesson: ensureActive() rethrow.
* Approach: quiet set before playback.close() → Result: user's own open video lost resume point → Lesson: close playback first, then set quiet.
* Approach: finish() could leave running=true → Result: scrim could stay up → Lesson: clear running in finally.
* Approach: maxDroppedInARow repeated an earlier part's burst → Result: wrong drop counts → Lesson: bound by the part's own drops.
* Approach: Gradle run in detached ( ... ) & subshell → Result: reports 'completed exit 0' immediately → Lesson: use nohup bash -c with log ending in exit=N plus until-grep waiter.

## 🔑 Crucial Context & Implicit Rules
* Stack: Kotlin 2.2, Compose BOM 2025.06.01, Media3 1.7.1, OkHttp 5.4, Coil 3.2, quickjs-kt 1.0.5, AGP 8.10.1, Gradle wrapper 9.3.0, JDK 21. Single Gradle module :android compiles android/src/main/kotlin + common/src + common/jvm. Package app.ytlite, application id io.github.tjshea90.ytlite. app.version in gradle.properties (now 1.3.0); versionCode derived from git commit time.
* Target: Android 10 (API 29) Go, 2 GB RAM, armeabi-v7a only, no Google Play Services/GMS/Firebase ever, WebView 74. Budgets: APK < 40 MB, PSS <= 90 MB idle, cold start < 5 s, no largeHeap, no polling, bound every list/cache.
* Verify: ./gradlew :android:assembleDebug, :android:testDebugUnitTest, :android:assembleRelease, :android:lintRelease, python3 tools/apicheck.py after dependency/large code changes. Use --offline. Run Gradle detached via nohup bash -c "... > log; echo exit=$? >> log" plus until-grep waiter.
* Release APK: android/build/outputs/apk/release/android-release.apk, signed with committed non-secret key signing/ytlite.keystore (public by design). apkanalyzer: /opt/android-sdk/cmdline-tools/latest/bin/apkanalyzer with JAVA_TOOL_OPTIONS= and _JAVA_OPTIONS= set empty.
* Checkpoint ladder: bash tools/resume.sh first each session (reads HANDOFF.md). bash tools/checkpoint.sh "msg" after each unit of work. Milestone: update HANDOFF.md first, then bash tools/checkpoint.sh --tag NAME "milestone(NAME): ...". Trailers in .checkpoint/trailers. Autosave loop commits wip every 90 s. CI publishes GitHub Release only for push to main whose head commit starts with milestone(.
* Rules: honest reporting (say what was not verified; no emulator, tablet is first real test). Never log/print/commit/send cookies or tokens. Credentials only Keystore-encrypted, sent only to youtube.com/google.com hosts. No PR unless user asks. Keep GPL-3.0 + upstream attribution. App name YT Lite everywhere. UI strings through tr(). Prefer deleting code to adding dependencies. Repo public since 2026-12-02.

## Key Decisions
- Decision: test scrolls lists via app's own scroll calls, no touch injection — Reason: a touch driver cannot be tested in the container and one that silently does nothing is worse (HANDOFF.md M5b design decisions).
- Decision: each scroll step taken INSIDE frame callback (withFrameNanos + dispatchRawDelta) — Reason: compose/measure work attributed to frame like a finger drag; flicks use animateScrollBy.
- Decision: every vertical list registers PerfList via PerfTrack (ItemGrid LazyGridState AND Home2.kt's two LazyColumn feeds, default design look==3) — Reason: Home's default look is LazyColumn, not grid.
- Decision: videos found dynamically (A: 720p H.264 at <=30 fps; B: 720p H.264 at 50+ fps accepted by player.plays()), saved to perftest-videos.txt the moment each is found — Reason: no hard-coded ids that go stale, and the kept pair makes every later test play the same two videos (fair A/B), even when a later search runs out of time. Video B played 4 times (default / Smoother video decoding ON / Compatible video picture ON / default again as noise floor) — Reason: 4th run measures run-to-run noise.
- Decision: Store.quiet (runtime only) blocks history, resume points, learning, SponsorBlock during test; stored settings never written; restore() in finally under NonCancellable; job starts CoroutineStart.UNDISPATCHED — Reason: Stop/onStop can never cancel it before its try/finally.
- Decision: finish() always clears running in finally — Reason: touch-eating scrim of banner must never stay up.
- Decision: memory and battery temperature sampled between measured parts, never during them — Reason: a periodic 10 s sampler stalled parts (getProcessMemoryInfo takes memory lock), so it was removed.
- Decision: data estimate in dialog 250-300 MB — Reason: user disclosure before 10 min run.
- Decision: no PR unless user asks; user merges branch; commits via bash tools/checkpoint.sh — Reason: user's own merge gate and CI release trigger control.

## 🙋 User Contribution (human-authored)
Asked for self-running performance test in own words: \"automate this entire testing so the app does it by itself and I simply send the finished report to Claude\". Earlier: renamed GitHub repo to tjshea90/yt-lite and made it public (2026-12-02); installs builds on tablet and pastes app's reports back (account/diagnostics report from 1.1.2); supplied tablet's hardware sheet; has YouTube Premium Lite.

## 🙋 User Decisions (made by the human)
- **Replace manual multi-run measurement protocol with in-app automatic test; user only sends finished report**
  - Reason: Stated goal: 'I simply send the finished report to Claude'
  - Rejected: Running the manual M6 steps by hand

## Summary
YT Lite M5b session. Goal: self-running in-app performance test. Built, verified by build/tests/lint/apicheck only. Nothing run on device. Next: user runs test on tablet, pastes report; new session analyzes report, then M6. Branch ccr-08246583-9xx85y pushed (milestone commit 29435ac), not merged, no PR. APK YT-Lite-1.3.0.apk sent to user (7,114,522 B, sha256 fff9a272...9106, versionCode 60588617, signed with cert f56b84ed...c6289). Independent read-only review found 9 defects, all fixed in 9d0e368 and 2b6efed. Verified: 110 unit tests (25 new) 0 failed; lintRelease 0 errors (59 warnings); apicheck.py 0 unreviewed.

---
*A short hint surfaces on session start; full context loads only if your next prompt matches a keyword above, or via manual `/handoff-resume`. The same record is available as a sibling `.json` file for external tools.*