---
date: 2026-12-04T03:54:18.781Z
project: tubehaus-go
session: 52ce61fa
schema_version: 1
next_steps_count: 5
has_blockers: true
keywords: yt-lite, m10, merge to main, handoff archive, release flow, milestone commit, clients.json, performance test 1.7.0, repo cleanup, resume.sh
headline: Goal: YT Lite (repo tjshea90/yt-lite, local /home/user/tubehaus-go) M10 = user request 2026-12-04 "Merge and clean up th
---

# Session Handoff Snapshot
> **Generated:** 12/4/2026, 3:54:18 AM

## 🎯 High-Level Objective
* **Goal:** Goal: YT Lite (repo tjshea90/yt-lite, local /home/user/tubehaus-go) M10 = user request 2026-12-04 "Merge and clean up the yt lite repo": merge session branch ccr-08246583-9xx85y into main, clean docs/metadata. Core intent: repo is public and CI releases only from main, so main must hold the newest build; cold-resume docs must be short and true so every new session spends little usage and never trusts stale text. Cleanup scope chosen by Claude: docs/metadata only, no app code, no history rewrite, no deleting Releases/branches.

## 📌 Current State & Next Steps
* **Status:** DONE: merge to main, CI green, Release published, clients.json live, docs cleanup written (HANDOFF split, archive, README, CLAUDE.md, NOTICE.md) and handoff-saved; docs commit is pushed to main right after this save as a non-milestone tip (CI builds, publishes nothing) — if resume.sh shows unpushed commits, run the checkpoint script then push HEAD to main by fast-forward. REMAINING (user only): paste repo description + topics on github.com; optional delete of merged session branch and 3 outdated Releases (m1-slim, m2-signin, m2c-quickjs). NOT VERIFIED: nothing of M8/M9 (1.6.0/1.7.0) ever seen on the tablet; nothing run on the tablet in M10.
* **Blocker:** Repository description and topics cannot be set from the cloud container: proxy answers HTTP 403 for repository settings writes; the user must paste them. No other blockers.
* **Next Action:** Cold resume: bash tools/resume.sh, then read HANDOFF.md (54 KB); nothing Claude-owned is open after M10; read docs/history/HANDOFF-archive-M1-M7.md only to learn why something old was done

### Remaining Queue
- [ ] WAITING ON THE USER: install YT Lite 1.7.0 over 1.6.0, run Settings > About > Performance test (23 steps, about 10-11 min, last step needs a finger; on the charger after the tablet idled), paste the report; save it as docs/perf/1.7.0-report.txt with every accessibility service id replaced by <accessibility service N> (public repo); read it with AUDIT.md s7 'M9 (1.7.0): reading the new report' and the decisions in HANDOFF NEXT STEPS M9 item 5 and M8 item 6; next milestone is M11
- [ ] USER-ONLY on github.com: paste the repo description and topics (text in HANDOFF NEXT STEPS M10 item 2; the old description still says AGPL-3.0 but the licence is GPL-3.0); optional: delete the merged session branch ccr-08246583-9xx85y and the outdated Releases m1-slim, m2-signin, m2c-quickjs
- [ ] Before the next release: git fetch and merge origin/main into the branch first, update HANDOFF.md, make the milestone commit last, push its sha to refs/heads/main, confirm the CI run is green and the Release holds YTLite-NAME.apk
- [ ] If a 1.6.0 or 1.7.0 report shows the finger parts already boosted by the tablet: consider making the scroll boost default off (HANDOFF M8 item 6 iii); if the boosted flick clock did not rise: try Process.setThreadPriority(THREAD_PRIORITY_DEFAULT) on the spinner thread (ii)

## 🛠️ Modified Files Delta
* HANDOFF.md: 153 KB → 54 KB; Status rewritten (compact Phase line, MERGED paragraph); Baseline, Decisions M1, Done up to M7, NEXT STEPS M7 and older, per-version Not-verified notes moved verbatim to the archive; M10 added under Done and NEXT STEPS (AT A GLANCE paragraph, release flow, user steps); Not verified rewritten short; M9 item 5 now says then M11
* docs/history/HANDOFF-archive-M1-M7.md: new, 108 KB, five parts of verbatim moved text plus an introduction naming the source commit bfdbfa1
* README.md: Install names the newest Release entry and the early builds; contributors paragraph points to docs/history, docs/perf, AUDIT.md and the release rule
* CLAUDE.md: new section Branches and releases (CI rule, release flow, proxy limits); first-session step 4 points to the archive; L3 wording says tip of a push to main; Session Learnings block regenerated
* AGENTS.md: Session Learnings block regenerated (stale 'branch not merged' decision replaced)
* NOTICE.md: change-list pointer now names docs/history
* .handoff/handoff.json, .handoff/handoff.md and a new archive pair: this save

## 🚫 Failed Approaches (DO NOT RETRY)
* Approach: PATCH repo description and topics through gh api → Result: HTTP 403 'Repository settings writes are not permitted through this proxy' → Lesson: hard proxy policy; do not retry or work around; give the user the text (HANDOFF NEXT STEPS M10 item 2)
* Approach: pushing the branch tip (a docs commit) to main to merge → Result: not done; CI would build but publish no Release because the tip message does not start with milestone( → Lesson: push the exact milestone sha to refs/heads/main first, docs after
* Approach: nohup wrapper with & inside a run_in_background call (Launcher work, same session) → Result: harness reported completed at once because the outer command exited → Lesson: run an until-loop directly with run_in_background, or a bounded foreground for/sleep loop; a bare foreground sleep is blocked
* Approach: slimming Compose card semantics (clearAndSetSemantics) to cut the accessibility tree walk → Result: rejected after javap evidence of ui-release 1.8.3 → Lesson: it does not shrink the walk; the lever was Compose's enabledServices list (M9)

## 🔑 Crucial Context & Implicit Rules
* Stack: Kotlin 2.2, Compose BOM 2025.06.01 (compose-ui 1.8.3), Media3 1.7.1, OkHttp 5.4, Coil 3.2, quickjs-kt 1.0.5, AGP 8.10.1, Gradle wrapper 9.3.0, JDK 21; single module :android compiles android/src/main/kotlin + common/src + common/jvm; package app.ytlite, application id io.github.tjshea90.ytlite; app.version in gradle.properties (now 1.7.0); versionCode derived from git commit time
* Target: Android 10 (API 29) Go, 2 GB RAM, MT8168 4xA53, armeabi-v7a only, WebView 74; never Google Play Services/GMS/Firebase; budgets APK < 40 MB, PSS <= 90 MB idle, cold start < 5 s, no largeHeap, no polling, bound every list/cache
* Verify: gradlew --offline assembleDebug testDebugUnitTest assembleRelease lintRelease, then python3 tools/apicheck.py after dependency/large code changes; run Gradle detached and wait with an until-grep loop on the log, foreground sleep is blocked. Baseline 1.7.0: 200 tests (1 skipped = live), lint 0 errors/53 warnings/27 hints, apicheck 235 refs 0 unreviewed
* Release APK android/build/outputs/apk/release/android-release.apk (7,868,634 B in 1.7.0), signed with the committed non-secret key signing/ytlite.keystore; apkanalyzer at /opt/android-sdk/cmdline-tools/latest/bin/apkanalyzer with JAVA_TOOL_OPTIONS and _JAVA_OPTIONS set empty
* Checkpoint ladder: bash tools/resume.sh first each session, read HANDOFF.md (short since M10; history in docs/history/HANDOFF-archive-M1-M7.md); bash tools/checkpoint.sh msg after each unit of work; milestone = update HANDOFF.md first, then checkpoint.sh --tag NAME with a message starting milestone(NAME); trailers in .checkpoint/trailers; autosave loop commits wip every 90 s
* Releases: default branch main; build.yml runs on push to main and PRs, skips a pushed tip starting wip:, publishes a GitHub Release only for a push to main whose TIP commit message starts milestone(NAME) (asset YTLite-NAME.apk, tag created by CI; tag pushes from the container get 403); release flow = merge origin/main into branch first (sync-clients.yml bot pushes clients.json weekly), milestone commit last, push its sha to refs/heads/main fast-forward only, check the run with gh api actions/runs?branch=main
* Proxy: pushes to refs/heads/* work; tag pushes 403; repository settings writes (description, topics) 403 so the user pastes them; origin URL still says tubehaus-go and works by redirect
* HANDOFF.md must keep exactly the headings Status and NEXT STEPS because tools/resume.sh prints only those; never leave HANDOFF.md describing work that is not in a commit
* Rules: honest reporting (state what was not verified; no emulator, the tablet is the only real test); never log/print/commit/send cookies or tokens; credentials only Keystore-encrypted, sent only to youtube.com/google.com hosts; no PR unless the user asks; keep GPL-3.0 + upstream attribution; app name YT Lite everywhere; UI strings through tr(); prefer deleting code to adding dependencies
* Repo public since 2026-12-02: redact accessibility service ids and personal ids before saving reports under docs/perf
* Self-test semantics: missed a refresh = frame over 33 ms; UI-thread sampler about every 20 ms; test banner shows 3 lines of 12 sp beside Stop (keep text <= about 110 chars); report sentences must not claim more than the data

## Key Decisions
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

## 🙋 User Contribution (human-authored)
Tj renamed the GitHub repo from tubehaus-go to yt-lite and made it public himself on 2026-12-02 (recorded in HANDOFF Status); asked 'Merge and clean up the yt lite repo' on 2026-12-04 (INBOX of the Launcher repo); earlier ran the YT Lite Performance test on his tablet three times and pasted the reports (1.3.0, 1.4.0, 1.5.0) that drove M6 to M8, and asked for the M9 accessibility-aware speedup in his own words.

## Summary
Branch merged to main by fast-forward (main 4fe2f83 → 2c162ce = milestone(m9-skip-screen-reader-work), 153 commits); CI run 47260488335 (#19) on main green; Release m9-skip-screen-reader-work published with YTLite-m9-skip-screen-reader-work.apk 7,868,634 B; clients.json on main answers 200 so in-app fix check works. Docs cleanup: HANDOFF.md 153 KB → 54 KB, finished history moved verbatim to docs/history/HANDOFF-archive-M1-M7.md (check script: 0 lines lost); Status/NEXT STEPS/README/CLAUDE.md/NOTICE.md say merged; CLAUDE.md got a Branches and releases section. Repo description/topics could not be set (proxy 403) → user pastes text from HANDOFF NEXT STEPS M10 item 2. Nothing run on tablet; app code untouched.

---
*A short hint surfaces on session start; full context loads only if your next prompt matches a keyword above, or via manual `/handoff-resume`. The same record is available as a sibling `.json` file for external tools.*