# AGENTS.md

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
