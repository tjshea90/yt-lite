---
date: 2026-12-03T18:36:37.594Z
project: tubehaus-go
session: c5bf045b
schema_version: 1
next_steps_count: 5
has_blockers: false
keywords: yt-lite, performance self-test, scroll boost, cpuhold, accessibility services, m8, perf report, finger step, handoff
headline: Goal: make YT Lite (modified GPL-3.0 copy of biolend83/tubehaus; light YouTube client for owner's 2 GB Android 10 Go tab
---

# Session Handoff Snapshot
> **Generated:** 12/3/2026, 6:36:37 PM

## 🎯 High-Level Objective
* **Goal:** Goal: make YT Lite (modified GPL-3.0 copy of biolend83/tubehaus; light YouTube client for owner's 2 GB Android 10 Go tablet, MediaTek MT8168 4x Cortex-A53, armeabi-v7a, WebView 74, no Google Play Services) as fast/smooth as possible with best playback quality. Core intent: owner runs in-app self-test (Settings → About → Performance test), pastes finished report; Claude analyses numbers, ships evidence-justified changes, test measures its own fixes. M8 answered 1.5.0 report: two owner-installed accessibility services cost ~37/31/8 % of UI thread (slow-stay/slow-hide/flicks); flicks missed 16.0 → 7.8 → 2.5 % of refreshes (over 33 ms) with CPU clock held up; opening video B hitched (12 of first 15 frames over 33 ms). Repo local /home/user/tubehaus-go; resume via `bash tools/resume.sh` then read HANDOFF.md (source of truth).

## 📌 Current State & Next Steps
* **Status:** DONE: M8a analysis saved docs/perf/1.5.0-report.txt (service ids redacted, repo public). M8b captions cut off UI thread, 320x180 media-session artwork. M8c scroll boost (CpuHold spinner thread, ScrollGate hook, Platform.boostCpu/lowRam, Settings toggle "Keep the processor fast while scrolling", automatic = isLowRamDevice). M8d test: boosted flick part, finger step (boost off/on/off, 3×15 s, waits 3 min, skipped if nobody), bridge verdict first, service details, baseline-profile compile status. M8e docs + app.version 1.6.0. M8f review fixes. Milestone pushed, APK sent. REMAINING owner-side: install 1.6.0 over 1.5.0, run test on charger after idle, second run with both accessibility services off, paste reports; merge branch to main (CI releases only from main); repo rename/merge task. REMAINING Claude-side: save report as docs/perf/1.6.0-report.txt with service ids redacted, read per AUDIT.md §7 "M8 (1.6.0): reading the new report", decide per HANDOFF.md NEXT STEPS item 6 (i–vii). Independent review: 8 findings, all fixed. Milestone commit 610eea6 pushed on branch ccr-08246583-9xx85y (tag m8-boost-and-finger local; tag push is 403 from cloud proxy). APK YT-Lite-1.6.0.apk 7,852,250 B sent to owner via SendUserFile. 183 unit tests (1 skipped), lint 0 errors/59 warnings, apicheck 0 unreviewed. NOTHING run on tablet (no emulator). Waiting for owner's next report (1.6.0 run, plus A/B with both accessibility services off).
* **Next Action:** Owner-side (not Claude): install 1.6.0 over 1.5.0; run self-test on charger after idle; second run with both accessibility services off; paste reports; merge branch to main (CI releases only from main); repo rename/merge task.

### Remaining Queue
- [ ] Claude-side: when 1.6.0 report arrives, save as docs/perf/1.6.0-report.txt with service ids redacted.
- [ ] Claude-side: read it per AUDIT.md §7 'M8 (1.6.0): reading the new report'.
- [ ] Claude-side: decide per HANDOFF.md NEXT STEPS item 6 (i–vii).
- [ ] Claude-side: waiting for owner's next report; no repo work pending.

## 🛠️ Modified Files Delta
* android/src/main/kotlin/app/ytlite/android/CpuHold.kt: new; spinner thread, held/scrolling wants, power/thermal asked in-thread, guarded start, 40 s cap.
* android/src/main/kotlin/app/ytlite/android/Compilation.kt: new; ProfileVerifier status line, texts per result code (0 = profile in app not installed, 327680 = no profile in build).
* android/src/main/kotlin/app/ytlite/android/ScreenReaders.kt: per-service details (feedback, event types, capabilities, flags, packages).
* android/src/main/kotlin/app/ytlite/android/MainActivity.kt: dispatchTouchEvent → PerfTouch.down; onStop releases boost.
* android/src/main/kotlin/app/ytlite/android/TubeApp.kt: boostCpu/holdCpu/compilation overrides, lowRam.
* android/src/main/kotlin/app/ytlite/android/AndroidPlayer.kt: small session artwork URI.
* android/build.gradle.kts: + androidx.profileinstaller 1.4.1 (version already in APK).
* common/src/app/ytlite/engine/ScrollGate.kt: guarded onMoving hook, isMoving, boostWanted(forced, setting, lowRam).
* common/src/app/ytlite/engine/Models.kt: Video.thumbSmall.
* common/src/app/ytlite/ui/AppState.kt: hook init, scrollBoostForced, scrollBoostOn().
* common/src/app/ytlite/ui/Platform.kt: boostCpu, holdCpu, compilation, lowRam, screenReaders.
* common/src/app/ytlite/ui/PerfTest.kt: 23 steps; flicksHeld = plain/boosted/held; fingerFlicks, fingerPart, listAgain, startPlace, boost(); PerfTouch.
* common/src/app/ytlite/ui/PerfReport.kt: bridgeLine, boosted + finger comparisons, near-top clock logic, power-saver/thermal hedge, new titles.
* common/src/app/ytlite/ui/PerfProfile.kt: KIND_BRIDGE, R8-merged-name note.
* common/src/app/ytlite/ui/PerfTestUi.kt: banner scrim removed while handsOn; short banner text.
* common/src/app/ytlite/ui/SettingsScreen.kt, common/src/app/ytlite/data/Library.kt: scrollBoost tri-state toggle.
* common/src/app/ytlite/ui/Transcript.kt, Smart.kt, Playback.kt: captions cut on Dispatchers.Default; session artwork option.
* android/src/test/kotlin/app/ytlite: PerfReportTest (33), ScrollBoostTest (7), ScreenReadersTest (3), PerfProfileTest (14), SettingsTest, TranscriptAtTest (3).
* README.md, AUDIT.md (§3 M8, §6, §7), HANDOFF.md (Done M8 + NEXT STEPS), docs/perf/1.5.0-report.txt, gradle.properties (app.version=1.6.0).

## 🚫 Failed Approaches (DO NOT RETRY)
* Approach: first CpuHold draft with one shared flag for test hold and boost's delayed stop → Result: boost stop would end test's held-CPU flick part 0.4 s after first flick, report would claim hold failed → Lesson: separate held/scrolling wants in CpuHold.
* Approach: cached application Context inside CpuHold object → Result: 2 new StaticFieldLeak lint warnings (61 vs 59) → Lesson: store PowerManager, not Context, in object fields.
* Approach: power-saver/thermal binder calls on UI thread at every scroll start → Result: reviewer flagged blocking binder calls + unguarded Thread.start (OutOfMemoryError in 2 GB 32-bit process escaping LaunchedEffect) → Lesson: ask from spinner thread, guard hook, catch start failure.
* Approach: clearAndSetSemantics on cards to cut accessibility bridge cost → Result: javap showed no shrink of Compose tree walk → Lesson: cost is the owner's two services; fix is owner-side.
* Approach: periodic memory/battery sampler during measured parts (earlier milestone) → Result: getProcessMemoryInfo took memory lock and stalled parts → Lesson: sample only between parts.
* Approach: foreground `sleep` to wait for Gradle → Result: harness rejects it → Lesson: run Gradle detached with nohup and wait with an until-grep loop on the log.

## 🔑 Crucial Context & Implicit Rules
* Stack: Kotlin 2.2, Compose BOM 2025.06.01, Media3 1.7.1, OkHttp 5.4, Coil 3.2, quickjs-kt 1.0.5, AGP 8.10.1, Gradle wrapper 9.3.0, JDK 21; single module :android compiles android/src/main/kotlin + common/src + common/jvm; package app.ytlite, application id io.github.tjshea90.ytlite; app.version in gradle.properties (now 1.6.0); versionCode derived from git commit time.
* Target: Android 10 (API 29) Go, 2 GB RAM, MT8168 4xA53, armeabi-v7a only, WebView 74; never Google Play Services/GMS/Firebase; budgets APK < 40 MB, PSS <= 90 MB idle, cold start < 5 s, no largeHeap, no polling, bound every list/cache.
* Verify: ./gradlew --offline :android:assembleDebug :android:testDebugUnitTest :android:assembleRelease :android:lintRelease, then python3 tools/apicheck.py after dependency/large code changes. Run Gradle detached (nohup bash -c "... > log; echo exit=$? >> log") and wait with until-grep loop; foreground sleep blocked. Baseline 1.6.0: 183 tests (1 skipped = live), lint 0 errors/59 warnings, apicheck 235 refs 0 unreviewed.
* Release APK android/build/outputs/apk/release/android-release.apk (7,852,250 B in 1.6.0), signed with committed non-secret key signing/ytlite.keystore; apkanalyzer at /opt/android-sdk/cmdline-tools/latest/bin/apkanalyzer with JAVA_TOOL_OPTIONS= and _JAVA_OPTIONS= set empty.
* Checkpoint ladder: bash tools/resume.sh first each session, read HANDOFF.md; bash tools/checkpoint.sh "msg" after each unit of work; milestone = update HANDOFF.md first, then bash tools/checkpoint.sh --tag NAME "milestone(NAME): ..."; trailers in .checkpoint/trailers; autosave loop commits wip every 90 s; CI publishes GitHub Release only for push to main whose head commit starts with milestone(.
* Rules: honest reporting (state what was not verified; no emulator, tablet is only real test); never log/print/commit/send cookies or tokens; credentials only Keystore-encrypted, sent only to youtube.com/google.com hosts; no PR unless user asks; keep GPL-3.0 + upstream attribution; app name YT Lite everywhere; UI strings through tr(); prefer deleting code to adding dependencies.
* Repo public since 2026-12-02: redact accessibility service ids and personal ids before saving reports under docs/perf.
* Self-test semantics: 'missed a refresh' = frame over 33 ms; UI-thread sampler ~every 20 ms; test banner shows 3 lines of 12 sp beside Stop (keep text <= ~110 chars); report sentences must not claim more than the data.

## Key Decisions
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

## 🙋 User Contribution (human-authored)
Ran the performance self-test on own tablet and pasted the finished 1.5.0 report with no accompanying words (only genuine user input in this stretch). Earlier in project: asked for the app to test itself so only the finished report needs sending; asked that learnings be considered for the Kestrel browser repos (handled in earlier tasks).

## 🙋 User Decisions (made by the human)
- **Testing is automated inside the app; owner only sends the finished report**
  - Reason: owner's stated wish: automate the entire testing so the app does it by itself and they simply send the finished report to Claude
  - Rejected: manual step-by-step tuning instructions for the owner to perform (asked for first, then replaced by the automation request)

---
*A short hint surfaces on session start; full context loads only if your next prompt matches a keyword above, or via manual `/handoff-resume`. The same record is available as a sibling `.json` file for external tools.*