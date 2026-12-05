# TextureView on the MT8168 tablet: what the sources say, what is measured, what 1.9.0 to 1.11.0 do

Written 2026-12-04 (session branch `ccr-14b08e66-ebwl8k`, request M12). Method: two research agents read primary sources (AOSP `android10-release`
frameworks/base and native, Media3 1.7.1 source on GitHub, developer.android.com, source.android.com, vendor and driver documents), I read our own reports
(`docs/perf/1.5.0-report.txt`), disassembled the Media3 1.7.1 jar the app is built with (`javap`), and probed YouTube live. **Nothing here was run on the tablet.**
Every claim carries its basis: SOURCE (read in code or a document), OWN (from the user's reports or a probe I ran), INFERRED (follows from the above, not read), UNKNOWN.

## 1. Why the TextureView looks sharper (and what it costs)
- SOURCE (AOSP android10 `libs/hwui/pipeline/skia/LayerDrawable.cpp`, `DeferredLayerUpdater.cpp`, Skia `SkGr.cpp`): a TextureView layer is drawn with
  `kLow_SkFilterQuality` = **bilinear, no mipmaps**, filtering forced whenever the layer size differs from the buffer size (always, for video).
  The decoder's buffer is sampled as an external OES texture. At a downscale beyond 2x plain bilinear skips source pixels: **crisper, but partly because of aliasing**
  (shimmer on fine detail), not only because of more detail. At or under 2x it is a fair, sharp-looking filter.
  Our scales: 720p -> 600 px wide portrait page 2.13x, -> 1024 px fullscreen 1.25x; 1080p -> 3.2x and 1.875x; 480p -> 1.42x and 0.8x (blurry upscaled).
- INFERRED: a SurfaceView on this tablet goes through the hardware composer's overlay scaler (vendor specific, not readable from source) and looks softer if that scaler
  uses a smoother kernel. Which one it is on the MT8168 is UNKNOWN (see section 2 for what the hardware agent found).
- SOURCE: the decoder is not involved: hardware and software decoders give the same pixels.

## 2. The 60 fps problem (OWN + SOURCE)
- OWN (1.5.0 report, part 23, TextureView, 60 fps 720p VP9, video page): the window drew **1714 frames in 47 s = 36 a second**, 34 ms on average, 41 % over 33 ms, the
  longest step "GPU commands" in 1590 of 1673 late frames; the decoder dropped 0.0 %. So about 24 of 60 pictures a second were thrown away by the window and the rest came unevenly.
- SOURCE (`DeferredLayerUpdater::apply`, `ImageConsumer::dequeueImage`): every window sync drains the SurfaceTexture queue and keeps only the newest picture; presentation
  timestamps are ignored on this path (SurfaceFlinger honours them only for a SurfaceView). That is exactly the throw-away-and-uneven behaviour measured.
- SOURCE (`EglManager.cpp`, `CanvasContext::computeDirtyRect`): HWUI redraws only the damaged region when the EGL driver lists `EGL_EXT_buffer_age` or `EGL_KHR_partial_update`
  (otherwise it keeps the buffer or discards it); a TextureView frame damages only the TextureView's bounds. UNKNOWN whether the MT8168 driver lists them: **ANSWERED by the 1.9.0 report (section 8): KHR_partial_update and KHR_swap_buffers_with_damage are listed, EXT_buffer_age is not.**
- OWN (probe, 2026-12-04, JCr6cJwDHFw and LXb3EKWsInQ): for a 60 fps source YouTube offers 30 fps only at **480p and below**; every tier from 720p up is 60 fps only.
- 1.9.0 answer: `HalfRate` (Settings -> Player & playback -> "60 fps videos": Automatic / Every second picture / Every picture). The renderer leaves every second picture of a 60 fps video
  out (counted as *skipped*, not *dropped*), so the screen gets an even 30 a second at half the work. Automatic switches it on, for that video only, when the window is seen to
  draw under 80 % of the video's rate in two 3-second windows in a row (a faster screen, or fullscreen if it keeps up, never switches it). Only ever on the TextureView.
  NOT verified on the tablet: that 30 even looks smoother than 36 uneven to the eye. The Performance test now runs 60 fps video as every picture / every second picture / the other
  picture / default / full screen, and the report line "Pictures shown: at most about N a second against the video's 60" says how many reach the screen.

## 3. The Gemini claims, one by one
| Claim | Verdict | Basis |
|---|---|---|
| Force H.264, block VP9/AV1 on this chip | **Right in effect, wrong in reason.** The app already prefers hardware decoders; the user's Settings holds codec = VP9 (all three reports), where Automatic is H.264 first. H.264 has 1.2-1.5x the bits of VP9 at 720p on most videos and the hardware H.264 decoder is faster (145 fps at 720p vs VP9 68; 64 vs 30 at 1080p). The reason is not "TextureView composition": the decoder output is the same. | OWN (report, probe) |
| `setMaxVideoFrameRate(30)` "because YouTube offers both 30 and 60 fps for almost all 720p+" | **False premise, harmful result.** For a 60 fps source there is no 30 fps stream at 720p+ (probe, and YouTube Help: switch to 480p or lower). With the cap ExoPlayer ranks a 480p30 track above 720p60; it does not keep the best 60 fps one. | SOURCE (Media3 `DefaultTrackSelector` L3638-3757), OWN |
| `setPreferredVideoMimeTypes(H264)` | Exists, soft preference. Our `Quality.plan`/`Dash.manifest` already pin one stream per codec choice, so it adds nothing. | SOURCE |
| `setMaxVideoBitrate(3.5 Mbit/s)`, cap 720p | Wrong for this goal: the user asked for quality and unlimited data; a bitrate cap makes the picture worse. | reasoning |
| `TextureView.isOpaque = true` | **No-op**: `mOpaque = true` is the default and Media3's PlayerView never changes it. | SOURCE (`TextureView.java` L119) |
| Alpha fades over the TextureView cost "full-screen blending passes" | **Overstated.** An alpha fade is bounded to the faded view's own rectangle (`RenderNodeDrawable`), and HWUI's damage is bounded too; the cost scales with the faded area, only while it animates. | SOURCE |
| "Return false in onSurfaceTextureDestroyed, reuse the SurfaceTexture" | Not applicable: Media3 owns the listener (returns true); stock PlayerView cannot do it. | SOURCE (`ExoPlayerImpl` L3158) |
| Bigger buffers help eMMC / "micro-stutters from YouTube throttling" | No basis: the report shows 0 stalls, first picture 1.3-2.2 s, "Frames were ready +45 ms ahead". The buffer is not the limit. | OWN |
| `hardwareAccelerated="true"`, no software layer | Already true (default for targetSdk >= 14); a TextureView draws nothing without it. | SOURCE |
| "Replace TextureView with SurfaceView" (second text) | Contradicts the user's own A/B result (TextureView clearly sharper). Android's docs recommend SurfaceView for power and frame timing, and say nothing about sharpness. | OWN, SOURCE |
| "Mali-G52 single core / MC1" | see section 4 (hardware agent). | |
| "One TextureView instance, move it between list items" | No video in lists here (one player view per video page). | code |
| Disable subtitle shadows | Subtitles are off in this use; no effect on video. | user |

## 4. The hardware, as far as it can be known
Tags: SPEC = a vendor/Arm document, SRC = vendor kernel source (Amazon's Fire HD 8 / Fire 7 MT8168 tree, `lineage-18.1`; your tablet's board support package may differ),
3P = a third-party database, INF = my inference, NF = looked for and not found. MediaTek publishes no MT8168 datasheet; the nearest document is the MT8365 / Genio 350 factsheet
(same GPU base address 0x13040000, same OPP table, Cortex-A53 at 2.0 GHz: very likely the same die, INF).

| Item | Finding | Tag |
|---|---|---|
| GPU cores | **CORRECTED BY THE 1.9.0 REPORT (section 8): Mali-G52 MC2, two cores, GL ES 3.2 r20p0.** (Earlier text here said MC1 from the vendor kernel source; the driver on the tablet says MC2; Gemini's "single core" is wrong.) [old text: Mali-G52 MC1: one core. Gemini's "single core" is right.] 2 or 3 execution engines: not confirmed (a database says 3EE). | SPEC, SRC (`shader_present=0x1`), 3P |
| GPU clocks | three steps **450 / 560 / 800 MHz** (650 / 700 / 800 mV) | SRC (`mt8168.dtsi`, `mtk_gpufreq_core.h`) |
| GPU clock control | **MediaTek's GED**, not Linux devfreq: goes up at 70 % load (`gx_tb_dvfs_margin = 30`), steps no faster than every 50 ms, aims at 16.67 ms frames. An app cannot raise it. Idle clock not documented. | SRC (`ged_dvfs.c`) |
| GPU peak | 2 pixels, 2 texels, 2 bilinear samples per clock per core: about **1.6 Gpixel/s at 800 MHz, 0.9 at 450 MHz** | SPEC (Arm per-core sheet) + INF arithmetic |
| Memory | LPDDR3-1600 (6.4 GB/s peak) or LPDDR4X-3200 (12.8 GB/s) depending on the board; **your unit's type is unknown** | SPEC, SRC |
| Process | 12 nm (Notebookcheck) or 14 nm (MediaTek, MT8365) | 3P / SPEC |
| MT8168 vs MT8168B | difference not documented anywhere I could find; B is listed at 2.0 GHz, 4 cores | NF, 3P |
| Hardware decode | the factsheet lists **MPEG-4 / H.264 / H.265 up to 1080p60**; VP9 and AV1 are not listed. Your own 1.5.0 report found a hardware VP9 decoder (68 fps at 720p, 30 at 1080p), so the board support package adds it; AV1 is software only. | SPEC, OWN |
| Refresh | the kernel hardcodes **60 fps** for the panel; a 600x1024 four-lane panel timing computes to about 62 Hz. The 1.5.0 scroll test drew 950-989 frames in 15 s. **The display supports 60 fps, not more.** 1.9.0's report prints the real mode list. | SRC, INF, OWN |
| Display pipeline | overlay engine (4+3 layers) -> resizer (**scales up only**) -> colour/gamma/dither -> DSI. **The overlay engine has no per-layer scaler**; a layer larger than its target on screen goes through the separate MDP engine (hardware resize) or is composed by the GPU. | SRC (`ddp_ovl.c`, `ddp_rsz.c`, `layering_rule.c`) |
| Picture-quality engine | MediaTek's colour / sharpness chain sits after the overlay engine and acts on the whole frame; a separate MDP sharpener exists. Whether the SurfaceView path uses it: unknown. No app API controls it. | SRC, NF |

### What this changes in my earlier reasoning
- "The GPU is the bottleneck for a TextureView": **not on fill rate or bandwidth.** A 600x1024 window with a video quad is at most 2 Mpixel a frame, 120 Mpixel/s at 60 fps = 7-13 % of the GPU's peak
  and about 1 GB/s of memory traffic against 6.4 GB/s even on LPDDR3 (INF). The 36 window frames a second with "GPU commands" as the long step more likely come from the **clock ramp**
  (a load under 70 % keeps the GPU at its low step, and 50 ms is the quickest it moves), a per-frame conversion of the decoder's buffer into something the shader can sample
  (unknown format, see below), or Compose overdraw. **I cannot tell which from here; 1.9.0's test is built to separate them** (60 fps every picture / every second picture / SurfaceView, plus the new
  "Panel", "Graphics driver" and "Pictures shown" lines).
- "SurfaceView is softer because of the overlay scaler": **the overlay engine does not scale at all.** A 1280x720 video in a 600-pixel window (2.1x down) cannot use the display resizer
  (up only, and the source is wider than its 730-pixel limit), so it is either resized by the MDP engine or composed by the GPU. A hardware polyphase resizer averages and reads softer;
  the GPU's plain bilinear skips pixels and reads sharper. This explains the A/B result in principle (INF), not proven for this unit.
  **A test you can do with a computer or adb:** Developer options -> "Disable HW overlays" (or `adb shell service call SurfaceFlinger 1008 i32 1`) makes the system compose everything on the GPU;
  if the SurfaceView then looks like the TextureView, the softness came from the hardware resize path. Apps cannot do this themselves.
- "Decoder output format": the vendor's tiled NV12 ("MM21", 16x32 blocks) is the mainline name for what these chips produce; whether this unit's GL driver samples it directly or converts it first is NF.
  1.9.0's report now lists the decoders' colour formats and the GL extensions (`GL_OES_EGL_image_external_essl3`, `GL_EXT_YUV_target`, ...).

## 5. What 1.9.0 changes, and what it deliberately does not
Changed (each one measured or sourced above):
1. **TextureView stays the default** (1.8.0) because it is sharper on this panel by the user's own test.
2. **60 fps videos on the TextureView: "Automatic" leaves every second picture out** when the window cannot keep up (section 2). Settings -> Player & playback -> 60 fps videos: Automatic / Every second picture / Every picture.
3. **The report grew the missing facts** (panel modes, GL driver, EGL/GL extensions, decoder colour formats, pictures shown per second, a full-screen 60 fps step, the A/B steps) so the next run settles what this document marks UNKNOWN.

Looked at and left alone (and why):
- **Quality plan.** "Best available" already limits the picture to 1.25x the panel's short side (600 px -> 720p) and pins the highest-bitrate stream of the chosen codec at that size. 720p is also the size where a TextureView's plain bilinear
  filter stays honest on the video page (2.13x down; 1080p would be 3.2x and alias). In full screen 720p is 1.25x down and 1080p 1.9x: 1080p would look finer there, but the size is chosen once per video and a 1080p60 stream
  is at the hardware decoder's limit (64 fps), so I did not make 1080p the default. If you want it for 30 fps videos, pick 1080p in Settings -> Quality -> Default video quality.
- **Codec.** Your Settings holds codec = VP9 (all three reports). For the same 720p, YouTube's H.264 has about 1.3x the bits of its VP9 (own probe), and the hardware H.264 decoder runs 2x faster (145 vs 68 fps).
  More bits is sharper in principle; faster decode is cooler and cheaper. **Try Settings -> Quality -> Video codec -> Automatic (on this low-RAM tablet: H.264 first) and compare by eye on the same video.** I did not change a stored choice behind your back.
- **`setMaxVideoFrameRate(30)`, a bitrate cap, bigger buffers, `setOpaque`, reusing the SurfaceTexture** (section 3): wrong, no-ops, or contradicting your goal.
- **Picture-in-picture:** Go devices disable it anyway and it costs nothing when unused; nothing to change.
- **GPU clock:** an app cannot set it (MediaTek GED). The CPU spinner already used for scrolling (CpuHold) does not raise the GPU clock and is not used for video.
- **HWC / MDP resize path, PQ engine:** closed vendor code; no app control. The only knob is the SurfaceView/TextureView choice, already made.

## 6. How to read your next report (after installing 1.9.0 and running Settings -> About -> Performance test)
1. "Panel:" line: the real refresh rate and modes. If it lists more than one mode (e.g. 60 and 90), tell me.
2. "Graphics driver:" lines: the Mali name (MC1 or MC2), and whether `EGL_EXT_buffer_age` / `EGL_KHR_partial_update` are present. If **missing**, the window repaints fully on every video frame; that is the first place to look for cost.
3. 60 fps video steps: compare window frames per second and "Pictures shown" between "every picture drawn", "every second picture left out", and "the other video picture" (SurfaceView). If "every second picture" shows a steady ~30 and "every picture" ~36 uneven, Automatic is right.
4. Full-screen step: does the TextureView keep 60 there?
Save it as `docs/perf/1.9.0-report.txt` with the accessibility service ids removed.

## 7. 720p60 in the sharp picture (1.10.0, request M13)
Request (2026-12-04): "You said this display can handle 60 fps. I want to watch 720p60 in the sharp TextureView mode. The problem is the dropped and uneven frames. Optimize it for 720p60 on my exact
hardware with all available hardware acceleration and RAM/CPU/GPU, and turn off anything unnecessary that slows playback or hogs RAM or CPU." **No new measurement exists and nothing here was run on the tablet:**
what follows is built from the 1.5.0 report, Media3 1.7.1 source and the vendor facts of section 4. Every change below is therefore a hypothesis the next report must confirm or reject; each one switches itself off if it does not help
or can be switched off in Settings.

### 7.1 Re-reading the 1.5.0 numbers
- OWN, part 23 (TextureView, 60 fps video on the video page): 1714 window frames in 47 s = 36 a second, 34 ms each, "GPU commands" the longest step in 1590 of 1673 late frames, decoder drops 0.0 %.
- OWN, part 18 (full-screen SurfaceView: the window draws almost nothing, 10 sparse frames): each window frame still took **38 ms**. And the scroll part (part 19), which keeps the chip busy back to back, averaged **22 ms** a frame.
  So a window frame costs 22-38 ms whatever is on it, and **the page's content is not what costs it** [CONTRADICTED by the 1.9.0 report, section 8: an almost empty full-screen window costs 17-21 ms, the video page 28-29 ms at the same picture rate, so both a fixed floor and a page part exist]; frames are *cheaper* when they follow each other without a rest. That is the signature of a per-frame fixed cost
  (wake-up, clock, driver) and not of too much to draw. (INF.)
- SRC (section 4): MediaTek's GED raises the GPU clock only at 70 % load, no faster than every 50 ms. A window frame that takes 2 refreshes (33 ms) keeps the GPU about 60 % busy: **below the threshold, so the clock stays low, so the frame
  stays at 33 ms.** A lockstep at 30 window frames a second, which is what 36 (and 24 pictures a second thrown away) looks like. (INF, unproven: the probe in 7.5 is built to test exactly this.)

### 7.2 Uneven arrival (SOURCE, Media3 1.7.1, `javap` of the jar the app is built with)
- `VideoFrameReleaseControl.getFrameReleaseAction`: a picture is released as soon as it is less than `MAX_EARLY_US_THRESHOLD` = 50 ms early; ExoPlayer's playback loop runs every `RENDERING_INTERVAL_MS` = 10 ms. So a picture is handed to the
  surface at the first 10 ms tick that finds it within 50 ms of its time: anywhere from 0 to 50 ms early, not at a fixed moment of the refresh.
- `VideoFrameReleaseHelper.adjustReleaseTime` snaps the time to a refresh (minus 80 % of one) and `MediaCodec.releaseOutputBuffer(index, releaseTimeNs)` passes it on. **A SurfaceView's picture is held by the display hardware until that
  refresh. A TextureView's picture is a SurfaceTexture that ignores the time** (section 2): the window shows the newest picture it has at each draw. With arrivals at wandering phases against the 60 Hz draw, some draws find two pictures (one is thrown
  away), some find none, so the cadence is uneven even when the window keeps up.
- 1.10.0 answer, **"Even picture timing"** (Settings -> Player & playback, default on; only on the TextureView, only for a video above 30 fps): `EvenRelease` holds each picture on a thread of its own and hands it over **one refresh before Media3's own snapped time**,
  by a plain `releaseOutputBuffer(index, true)` (render now). Every picture then reaches the window at the same phase of the refresh. At most 4 pictures are held at once (the decoder needs free buffers; a SurfaceView keeps about 4 waiting in the compositor);
  a picture with under 2 ms to wait goes at once as the stock renderer sends it; flush, seek, codec release and disabling the renderer cancel every held picture under the lock the release takes; a release that still hits a changed codec is swallowed, and 5 such
  strikes in 10 s turn the feature off for the process (and say so in the report). Cost: the picture shows up to about one refresh (17 ms) later or earlier than stock, an offset nobody sees in lip sync (INF). The report's "How:" line says how many pictures were held and how many went as stock.
  NOT verified: that the MT8168's decoders accept a release that is deferred this way, and that the phase it produces is a good one for the window's draw.

### 7.3 The decoder has to have room (OWN, section 3)
The user's stored codec is VP9. Its hardware decoder is rated 68 fps at 720p: **a 60 fps video keeps it 88 % busy**, with nothing in hand for a hiccup, more memory traffic and more heat. The H.264 decoder is rated 145 fps (41 % busy) and H.264 has about 1.3x the bits at the same size (own probe),
which is sharper in principle, not softer.
- Rule (`Quality.plan(slow = ...)`, `AndroidPlayer.busyDecoder`): for a video above 30 fps, when the chosen codec's hardware decoder is rated under **1.5x the video's rate at that picture size**, the first other codec in the user's order that has the *same size and a decoder with room* takes over.
  The size is never lowered to get it. Settings -> Quality -> **"Faster decoder for 60 fps videos"** (default on). A codec picked in the video's own menu is never overruled; for 30 fps videos nothing changes.
- The report says it: "How: H264 instead of VP9 (its decoder manages 68 frames a second at that size, the video has 60)". Compare by eye on the same video; if you prefer VP9's picture, switch the setting off.

### 7.4 The ladder when the window still cannot keep up (Automatic in "60 fps videos")
Each rung is judged by what the window really draws, in 3 s windows, for that video only:
1. **plain**; 2. **CPU held high** (`CpuHold`, the lowest-priority spinner the scroll boost uses): the GL driver's and the UI thread's own work per window frame is CPU work and the A53 cluster's governor lags behind a frame loop
   (OWN: 1.5.0 flicks 7.8 % -> 2.5 % missed with the clock held). **It does not raise the GPU clock** (section 5 stays true); whether it helps a video window is UNKNOWN, so it gets one window to take hold and is dropped for the next rung if the window is still under 80 % of the video's rate.
   It gives way to power saver and thermal throttling, ends when the video pauses or the app stops, and has a 15 minute cap; 3. **every second picture** (section 2).
A faster window never leaves rung 1. "Every second picture" in Settings goes straight to rung 3; "Every picture" never leaves a picture out (it may still use rung 2). The report's "How:" line lists the rungs the video went through, with the window's rate at each step.

### 7.5 Features off while the sharp picture plays, and what was looked at
Audit of everything that draws or runs while a video plays (grep and reading, nothing measured):
- **Ambient glow: now off whenever the picture is a TextureView.** Its draw (two bitmaps and two gradients through an offscreen layer 1.24 x 2.1 times the video's size) would run at every window frame, i.e. up to 60 times a second on a chip that cannot keep up
  as it is. Settings -> Ambient mode says so. (It still works on the SurfaceView.)
- Steady playback otherwise has no per-frame work of ours: the Watch page's position tick is 1 s, the player's own ticker 2 a second, the controls overlay hides itself after 2.5-3 s and animates nothing while hidden. Captions, SponsorBlock, DeArrow and Return YouTube Dislike
  do network and text work, not per-frame work; the scroll boost runs only while a list moves; Compose's screen-reader work has been skipped since 1.7.0 whenever no screen reader is on. Picture-in-picture is unavailable on Go and costs nothing unused. Full screen draws nothing under the video but black.
- **Looked at and not done:** caching the page below the video in an offscreen layer (a guess; the evidence says content is not the cost); a window of its own for the video (too invasive to ship without being able to run it); removing the window background (its cost is negligible);
  a GPU "hold" thread that keeps the chip loaded (contention risk, no way to test; only the probe below was built); `setMaxVideoFrameRate(30)` (would pick 480p30).
- Whether the window repaints fully at every video frame depends on the driver listing `EGL_EXT_buffer_age` / `EGL_KHR_partial_update` (section 2): ANSWERED in section 8 (partial_update is listed; HWUI then redraws in part, INF).

### 7.6 What the next report adds (Settings -> About -> Performance test, now about 13 minutes)
- **The GPU probe** (a fixed shader job on a throwaway 1024 x 600 surface): the first job after 1.5 s idle, the next ones, back to back, one every 16.7 ms, one every 33 ms, back to back again. Reading: jobs that are **slower at the sparse cadences** than back to back mean the chip rests and clocks down between jobs
  (the lockstep of 7.1 is then very likely, and the answer is a steady frame cadence, rung 2 of the ladder or half rate); jobs that are the same speed everywhere mean the cost is not the clock.
- **Video B, all on the same 720p60 test video (45 s each, full screen 30 s):** (1) H.264, even timing, every picture; (2) H.264, stock timing; (3) VP9 (the old codec), even timing; (4) H.264, every second picture; (5) H.264 on the SurfaceView (the other picture);
  (6) the default settings with the ladder at work; (7) full screen, H.264, even timing. Compare window frames a second, "Pictures shown", late frames and the "How:" line: 1 vs 2 is the effect of even timing, 1 vs 3 the effect of the codec, 1 vs 4 half rate, 1 vs 5 the TextureView's price.
- The "Settings in force" line now names the 60 fps mode, even timing, the faster-decoder choice, ambient, captions and the hidden bars.
- Save the report as `docs/perf/1.10.0-report.txt` with the accessibility service ids replaced by `<accessibility service N>` (public repo).

### 7.7 What is NOT verified (everything)
That 720p60 is smooth on the tablet in any of these ways; that the window-frame cost is the lockstep of 7.1; that deferring `releaseOutputBuffer` is accepted by this tablet's decoders and gives a better phase; the A/V offset of up to one refresh; that the CPU hold helps a video window and what it
costs in battery; whether H.264 at the same size is sharper or softer than VP9 on this panel; the ladder's thresholds (80 %, two windows of 3 s) on a real device.

### 7.8 A bug in 1.9.0 found while checking the 1.10.0 build
The Settings rows "60 fps videos" (1.9.0) did not exist in the app: `app.player` is a `SwitchPlayer` (it picks the local player or the cast receiver) that did not forward `canHalfRate`, `setHalfRate` or `setEvenTiming`, so the rows' condition was always false
(R8 removed them from the release build) and the Performance test's per-step `setHalfRate` calls reached nobody: **the 1.9.0 report's "every picture" and "every second picture" steps would have run with the same settings.** Fixed in 1.10.0 (the three members are forwarded;
`SwitchPlayerTest` reads both sources and fails when any `VideoPlayer` member is not forwarded). The stored mode did reach the player at start-up and Automatic is the default, so 1.9.0 playback behaved as designed; only the switch and the A/B steps were missing.

## 8. What the 1.9.0 report settled (the user's bare paste, 2026-12-04; `docs/perf/1.9.0-report.txt`)
It is a 1.9.0 report (run before 1.10.0 existed), so nothing in it tests the M13 changes. Every number below is in that file.

### 8.1 Facts that replace guesses
- **Panel (OWN):** one mode, 600x1024 at **65.32 Hz**, so a refresh every 15.31 ms; not 60 Hz. A 60 fps video repeats one picture about 5.3 times a second (65.32 - 60) in any player, and 30 pictures a second repeat one 5.3 times a second as well
  (2.18 refreshes per picture). That judder is the panel's, not the app's, and no player setting removes it (there is no other mode, and `Surface.setFrameRate` starts at Android 11).
- **GPU (OWN):** Mali-G52 **MC2** (the section 4 table said MC1), GL ES 3.2 r20p0, 16 texture units, 8192 largest texture. EGL: KHR_partial_update, KHR_swap_buffers_with_damage, ANDROID_front_buffer_auto_refresh present; EXT_buffer_age, EXT_swap_buffers_with_damage,
  ANDROID_native_fence_sync, EXT_protected_content missing. GL: OES_EGL_image_external (+ essl3), EXT_YUV_target, ARM_shader_framebuffer_fetch, EXT_multisampled_render_to_texture present.
  INF (from memory of AOSP 10, not read here): HWUI counts KHR_partial_update as buffer age, so it redraws only the damaged part; without ANDROID_native_fence_sync the GL consumer waits for the decoder's fence on the CPU (the second half is confirmed in 9.4: AOSP 10 `GLConsumer::doGLFenceWaitLocked`).
- **Decoder (OWN):** codec Automatic played 720p60 as H.264 on the hardware decoder (rated 145 fps at 720p), 0.0 % dropped, pictures ready 44-45 ms early in every step. The decoder is not what limits the TextureView; the VP9-to-H.264 rule of 7.3 changes nothing while the codec is Automatic.

### 8.2 The window path has a ceiling, and it is below 60
| 720p60 test video (part) | pictures delivered | window frames | per window frame | over 33 ms |
|---|---|---|---|---|
| TextureView, video page, Automatic (22) | 1556 + 1162 left out on purpose, in 47 s | 30.6 a second | 28 ms | 14.9 % |
| same settings (23) / (25) | 1554 / 1559 in 46 s | 31.2 / 31.4 a second | 27 / 28 ms | 11.9 / 11.6 % |
| TextureView, full screen (26) | 1786 in 31 s (about 58 a second) | **45.8 a second** | 21 ms | 5.2 % |
| SurfaceView, video page (24) | 2706 in 46 s (58.8 a second), 0 dropped | 109 in 46 s | n/a | n/a |
Automatic left every second picture out from about 7-8 s on in parts 22, 23 and 25 (the three steps had the same settings, see 7.8); in part 26 it never switched on, and only 46 of the 58 pictures a second delivered got into a window frame.
- **The window path tops out near 46 a second in full screen and 31-35 on the page.** The cost of a window frame is "GPU commands" (the CPU side of issuing the GL work) in about 95 % of the late frames. The SurfaceView path shows the same video at 58.8 a second with the window idle.
- **A fixed floor and a page part (OWN, video A, 25 fps):** 17 ms a window frame full screen, 29 ms on the video page. Even a nearly empty window costs 17 ms or more per video picture; the page adds 7-12 ms. This contradicts 7.1 ("whatever is on it") and the earlier reading that the page's content is not the cost.
  Ambient glow is OFF by default (`Settings.ambient = false`), so it is not the page part. With a video in the mini player the scroll frames cost 20 ms against 11-15 ms without one.
- **What this means for M13:** even timing, the CPU hold, half rate and the decoder choice change cadence and load, not the 17-29 ms a window frame costs. They may make 30 or 46 pictures a second more even; none of them can make 60 pass through the window.

### 8.3 Open until a report says
Why a window frame costs 17 ms or more (the GPU clock lockstep of 7.1, the CPU-side driver work, a CPU wait for the decoder's fence, the colour conversion of the decoder's own format): the 1.10.0 probe separates the first from the rest, nothing here separates the others.
Why the TextureView looks sharper (bilinear sampling by the GPU against the display hardware's scaler, or a colour-range difference): not known; see section 1.

### 8.4 Defects found in the report itself
`PerfReport.shownLine` compared the window's frames with the video's own rate even while every second picture was left out on purpose; the line then blamed "the graphics chip or the window". The "+45 ms ahead (near 0 or below: the decoder is struggling)" sentence read like a warning for a good number. Both are fixed in M14 (HANDOFF).

### 8.5 The way out (M14, 1.11.0): stop using the window for the picture
The only path that showed 60 pictures a second is the one where the window does not draw them. The sharp look is the GPU's own filtering of the decoder's picture, so M14 keeps that and moves it off the window: ExoPlayer decodes into a SurfaceTexture that the app owns on a thread of its own, the GPU draws each picture
onto the Surface of an ordinary SurfaceView (bilinear, as the TextureView does), and the picture is stamped with the time Media3 chose (`eglPresentationTimeANDROID`), so the display hardware shows it at the right refresh. The window is then redrawn for a video no more than it is for a SurfaceView. Opt-in (Settings -> Player & playback -> "Own sharp picture (experimental)"), default off,
with a fall back to the plain SurfaceView on any failure and a crash guard. NOT verified: that the Mali driver samples the decoder's pictures quickly on a thread of its own (an assumption; the 1.9.0 data does not test it), that it looks as sharp as the TextureView, its memory cost.

## 9. The own renderer (1.11.0, request M13 continued; the code is `GlPicture.kt`, `GlStats.kt`, `AndroidPlayer.attachGl`)

### 9.1 The pipeline
```
MediaCodec (H.264 hardware decoder, OMX.MTK.VIDEO.DECODER.AVC)
   -> Surface(SurfaceTexture)            owned by GlPicture, set as ExoPlayer's video output with setVideoSurface
   -> GL thread "gl-picture" (THREAD_PRIORITY_DISPLAY), woken by onFrameAvailable for each picture:
        updateTexImage()                 takes the picture (the texture is bound to the decoder's buffer)
        draw one quad, GL_LINEAR         external-OES shader, the texture matrix from getTransformMatrix
        eglPresentationTimeANDROID(ts)   ts = SurfaceTexture.getTimestamp() = the release time Media3 gave the picture
        eglSwapBuffers                   swap interval 1: the swap never waits for a refresh, only for a free buffer
   -> Surface of an ordinary SurfaceView, composed by SurfaceFlinger / the display hardware at that refresh
```
The window (HWUI) is not redrawn for a picture: the only thing that changes in the app's own window is the video's layer, as with the SurfaceView path of 1.9.0 that showed 58.8 pictures a second with 109 window frames in 46 s.
HalfRate, EvenRelease and the CPU hold (`CpuHold.video`) are for the TextureView and are off here (`textureOn` is false): the pictures are no longer handed to the window at wandering moments, they are stamped with their time.

### 9.2 Why it is built this way (SOURCE = read in this session or in the Media3 1.7.1 jars; OWN = reasoning; INF = from memory of AOSP 10, not read here)
- **Bilinear sampling by the GPU is the only thing taken from the TextureView.** The user's A/B test says the TextureView looks sharper; the cause is not proven (INF: the GPU's bilinear filter of the 1280x720 picture to the 600x338 layer against the display hardware's scaler, or a colour-range difference). The own renderer draws the picture at the SurfaceView's own pixel size, one GPU sample per pixel, the same filter. Whether the result looks the same is for the user's eye to say.
- **A presentation time instead of an early hand-over.** Media3 releases a picture at most 50 ms before its time and the codec stamps the buffer with that time. A SurfaceTexture ignores it (7.2), a window layer stamped with `eglPresentationTimeANDROID` does not. SOURCE (AOSP `android10-release`, read from android.googlesource.com in this session): `EGL_ANDROID_presentation_time` is in libEGL's own `gBuiltinExtensionString` (so every driver has it) and `eglPresentationTimeANDROIDImpl` is `native_window_set_buffers_timestamp(window, time)`, a time that stays on the window for every later buffer until changed; in `BufferQueueConsumer::acquireBuffer(expectedPresent)` a buffer whose explicit timestamp is later than `expectedPresent` is not acquired (`PRESENT_LATER`), so it waits for the refresh it is due at; when two or more are queued and the second is also due, the first is dropped (only for explicit, non-auto timestamps); a timestamp more than one second away from the expected present is taken for garbage and the buffer is acquired at once. That is the same rule a MediaCodec writing straight to a SurfaceView gets. A time more than 250 ms ahead or 5 s behind the clock is not used here (counted as "carried a time that cannot be right").
- **Swap interval 1** keeps the BufferQueue synchronous: with 0 it would be asynchronous and drop pictures instead of waiting.
- **`glClear` before the quad** although the quad covers every pixel: on a tile-based GPU it tells the driver the old contents of the buffer are not needed (INF).
- **The renderer owns its own EGL context** (a 1x1 pbuffer to bootstrap, then the window's EGL surface): nothing is shared with HWUI's context, so the app's own drawing never waits for it and the reverse.
- **A SurfaceView of ours inside the PlayerView's content frame** (layout `player_gl.xml`, `surface_type="none"`, the view put at index 0 as the library does for its own): the aspect ratio, the zoom, the captions, the shutter and the overlay keep working through the library's own code.
- **The decoder keeps its surface for 1.5 s after the last view goes**, so a page that goes while a full-screen view comes (or the reverse) does not restart the decoder.
- **Rejected:** a `GLSurfaceView` (its render thread is paced by the choreographer, not by the pictures); `TextureView.setOpaque` and `SurfaceTexture` reuse (7.x, no effect on the window cost); a `PixelCopy` loop (a copy per picture); drawing in the window with a custom view (the window is the problem).

### 9.3 What happens when something goes wrong
- No EGL, no GL ES 2 configuration, a shader that will not compile or link, a GL error at set-up: `fail()` -> `AndroidPlayer.glFailed` (main thread): ExoPlayer's output is cleared, the renderer released, the video goes on a plain SurfaceView of ours, the next video page makes an ordinary view; the report says `Own sharp picture: stopped on this run ...` and the video line says `SurfaceView (... the own renderer stopped: ...)`. Switching the setting off and on again tries once more.
- Three errors in a row while drawing or swapping end the same way. A swap, or the creation of a window surface, that fails because the Surface went away (BAD_SURFACE, BAD_NATIVE_WINDOW) just waits for the next window (counted as an error in the report); a lost context (CONTEXT_LOST) ends the renderer. After a failure the pictures still arriving are taken from the decoder and thrown away until the renderer is released, so the decoder does not stall (and the player's surface detach does not run into its timeout) while the main thread changes over to the plain view.
- The driver not listing `EGL_ANDROID_presentation_time` (libEGL of Android itself offers it, so not expected): pictures are shown as soon as they are drawn, and the renderer line says so.
- **Crash guard:** the file `filesDir/glpicture.trying` exists from the start of the renderer until it has set itself up, around the first picture taken from the decoder and around the first one drawn into a window (it is let go as soon as such a call has come back, also when no window showed, so a system kill of a paused or backgrounded app does not look like a crash; it is not rewritten for each picture while no window shows). If the next start finds it, the app stopped for good in the graphics driver: `Settings.glPicture` is switched off and the report says so (`switched off: the app stopped while ...`). Not guarded: a crash after the first picture.
- Surfaces: `surfaceDestroyed` takes the window away and waits (0.4 s at most) until the renderer has let go of it; `surfaceChanged` draws the last picture again at the new size, which also fills a paused video. A new video, or a stop, makes the renderer forget its last picture (`GlPicture.forget()`), so a window that comes next never shows the old video's last picture.

### 9.4 Expected cost (OWN, not measured)
One 600x338 (video page) or 1024x600 (full screen) quad per picture, 60 times a second: 12 to 37 Mpixel a second of one texture fetch, a fraction of what the Mali-G52 MC2 does. The unknowns are the driver's CPU work per picture (GL commands were the longest step in the window frames), the wait for the decoder's fence inside `updateTexImage` (SOURCE, AOSP 10 `GLConsumer::doGLFenceWaitLocked`: with no `EGL_ANDROID_native_fence_sync`, as on this tablet, it is `Fence::waitForever` on the CPU; with a TextureView the same wait runs inside the window's frame on the render thread, here only the GL thread waits), and what `eglSwapBuffers` waits for. The report measures the three separately (`taking it from the decoder`, `drawing it`, `handing it to the screen`, median / 90 % / worst in ms).
Memory: a second EGL context and a thread (a few MB: INF), three display buffers of 0.8 MB (page) to 2.4 MB (full screen), the decoder's own output buffers as before. The report's `App memory now` line is the measurement.

### 9.5 How to read the 1.11.0 report (Settings -> About -> Performance test, now about 14 minutes)
Look at the two parts `own sharp picture, H.264` (video page, 45 s; full screen, 30 s) against the same pages with the TextureView and the SurfaceView, and at the line `Own renderer: ...` in each.
| What the report shows | What it means | What follows |
|---|---|---|
| pictures a second at or above 55, window frames few (like the SurfaceView's 109 in 46 s), 0 dropped | the window path was the whole limit; the renderer passes 720p60 | judge the look by eye; if as sharp as the TextureView, make it the choice for 60 fps videos on Android 13 and older and say so in Settings |
| pictures a second between 45 and 55, `handing it to the screen` high (a median over 8 ms) | the swap waits: SurfaceFlinger holds the buffers, the display is the limit | look at `before its time` and the late count; try one buffer fewer / `eglSwapInterval 0` as an experiment |
| `taking it from the decoder` high (a median over 6 ms) | `updateTexImage` waits for the decoder's fence on the CPU | the decoder, not the draw, is the limit: try the SurfaceView-direct path for 60 fps only |
| `drawing it` high | the driver's per-draw CPU work; the same limit that hit the window | the GPU-side explanation (7.1 clock lockstep) was right: the next lever is a GPU hold on the renderer's thread |
| late count high, `before its time` near 0 or below | pictures reach the display after their time: a refresh of delay and uneven cadence | the thread priority, or the 50 ms look-ahead is spent before the picture arrives |
| `stopped on this run` / `switched off` | the renderer failed or crashed | the reason text names the step; fix that step |
| `taken while no window was showing` more than a few | pictures arrived while the page had no surface (page transitions) | normal at the start of a video: a few; many = the window logic |
"Taken while no window was showing" is normal for the first pictures of a video, which arrive before the SurfaceView has its surface.

### 9.6 NOT verified (nothing was run on the tablet, no emulator)
That the driver samples the decoder's pictures quickly on a thread of its own; that `eglPresentationTimeANDROID` is honoured by SurfaceFlinger on this MT8168 build; that the picture is as sharp as the TextureView; the memory cost; behaviour at page / full-screen / mini-player changes and across the app leaving the screen and coming back; the first picture's delay; that a paused video is redrawn after a window comes back; that captions and zoom still sit right over the SurfaceView; that Compose's `AndroidView` keeps the extra SurfaceView alive as it does the library's own. Everything above is from the source of the pieces and from the 1.9.0 numbers.

## 10. What the 1.11.0 report settled, and the paced release (1.12.0, M15; the code is `GlPace.kt`, `EvenRelease.kt` (lead), `GlPicture.kt`, `GlStats.kt`)
Report: `docs/perf/1.11.0-report.txt` (the user's bare paste of 2026-12-04, accessibility service id replaced, four stack profiles removed).

### 10.1 Facts from the report (numbers are the report's; INF = derived here)
| 720p60 H.264, hardware decoder, Settings otherwise as in the part | pictures a second reaching the screen | notes |
|---|---|---|
| SurfaceView (the window draws nothing) | 58.9 | 2690 pictures, 108 window frames in 46 s: the hardware path is flawless but not as sharp |
| TextureView, video page | 42 | 19-21 % of the window's frames over 33 ms |
| TextureView, full screen | 50 | |
| OWN RENDERER, video page | 51-52 drawn of about 59 the player released (INF: about 12 % never drawn) | window drew 109 frames in 46 s, no errors |
| OWN RENDERER, full screen | 51 of about 58 | |
| OWN RENDERER, 25 fps video | all of them | flawless |
Own-renderer steps per picture on 60 fps video (median / 90 % / worst, ms): taking it from the decoder 8.2-8.5 / 10.4-11.2 / 34-111; drawing it 3.1-3.5 / 15-16 / ; handing it to the screen 2.1-2.6 / 3.4-4.0 / 11-40; handed over 25.1 ms before its time. At 25 fps: the same 8.x for the update, drawing it 2.0 / 3.4 / .
EvenRelease and the ladder's processor hold changed nothing on the TextureView (window frames 1944 against 1916). Memory peak 130 MB (1.9.0: 117).

### 10.2 Why pictures are lost (SOURCE = Android 10 `android10-release`, fetched in this session)
- `BufferQueueProducer::queueBuffer`: `item.mIsDroppable = mCore->mAsyncMode || (mConsumerIsSurfaceFlinger && mCore->mQueueBufferCanDrop) || (mCore->mLegacyBufferDrop && mCore->mQueueBufferCanDrop) || (shared buffer ...)`. When the queue is not empty and the LAST queued item is droppable, the new picture OVERWRITES it (`mQueue.editItemAt(last) = item`, the old slot goes back to the free list) and the consumer gets `onFrameReplaced`, not `onFrameAvailable`.
- `connect()`: `mQueueBufferCanDrop = mDequeueTimeout <= 0` when `mConsumerControlledByApp && producerControlledByApp`; `mDequeueTimeout` starts at -1 (`BufferQueueProducer` constructor).
- A `SurfaceTexture` (JNI `SurfaceTexture_init`) makes its `GLConsumer` with `isControlledByApp = !singleBufferMode` (true), and a Surface made from its producer is `new Surface(producer, true)`. So every picture queued while the previous one has not been taken by `updateTexImage` replaces it, and Java is never told (`ConsumerBase::FrameAvailableListener::onFrameReplaced` is empty for the JNI listener). One `onFrameAvailable` callback = one `updateTexImage` = one picture drawn, however many were queued. `released - drawn` = pictures replaced.
- `Surface::setSwapInterval(0)` calls `setAsyncMode(true)`, which makes every queued window buffer droppable too (the display would then replace a stamped picture that is not due yet): the swap interval stays 1.
- `GLConsumer::doGLFenceWaitLocked`: when the buffer carries a valid fence and the EGL has no native fence sync (this tablet's), `mCurrentFence->waitForever(...)` waits on the CPU, inside `updateTexImage`, after the buffer has been acquired. No valid fence = no wait.

### 10.3 What it adds up to (INF)
A picture's callback has to start within one picture gap (15.3-16.7 ms on this panel and video) of the picture's arrival, or the next picture replaces it. The renderer's thread did about 14 ms of work per picture at the median (update 8.3 + draw 3.4 + swap 2.3) and more with the tails: 52 pictures a second x about 19 ms = one second, so it was saturated, and a saturated single thread in front of a droppable queue loses about one picture in eight. The draw step's 90 % of 15-16 ms (3.4 ms at 25 fps) is the window's three buffers: pictures were handed over 25 ms ahead (Media3 releases a picture when it is under 50 ms from its time, loop ticks of 10 ms: 40-50 ms; minus about 20 ms for the callback wait and the update), the display holds each stamped picture until its time, and the next dequeue waits for a buffer to come back.

### 10.4 Rejected (and why)
- Delaying `updateTexImage` after the callback: the buffer is acquired at the START of the call and the fence wait follows, so a delay turns a wait into a sleep (the same wall time) and widens the window in which the next picture can replace this one. No gain either way.
- A non-droppable queue: `SurfaceTexture(true)` (single buffer mode) sets `isControlledByApp = false` but also `setMaxBufferCount(1)`; a decoder needs several buffers (INF: it would fail to configure). `ImageReader` is a BufferItemConsumer made `controlledByApp` too (INF): the same replacement.
- Swap interval 0 (async mode): see 10.2.
- A second GL thread with its own context sharing a ring of copied textures (acquire and copy on one thread, draw and swap on the other): the right shape if the report shows the update is a WAIT (then two threads overlap the wait with the draw/swap), but untestable here and with a real risk of stale or torn pictures on Mali: only if the 1.12.0 report asks for it.

### 10.5 What 1.12.0 does
`GlPace` (pure, tested) is the ladder; modes Automatic / off / lead / hold are internal (the Performance test forces them; there is no Settings row). Rungs, judged by the delivery share of 3 s windows (pictures drawn or thrown away with no window / pictures the player released, `DecoderCounters.renderedOutputBufferCount`; two windows in a row; a window with under 45 released pictures says nothing):
1. LEAD (start of Automatic): `EvenRelease` holds each timed release until 32 ms before the picture's time and releases it WITH its time (`releaseOutputBuffer(index, target)`), so `SurfaceTexture.timestamp` is still the target and the presentation stamp works. Pictures then reach the renderer about 1.2 pictures ahead of their time instead of 1.5-3: no waiting for a free display buffer in the draw step, and one texture is enough. At most 4 pictures are held at once (more goes at once as stock), the holds are cancelled on a flush, seek, release or disable, five swallowed release errors in 10 s switch the whole thing off for the process.
2. HOLD (under 93 % for two windows): the processor held at a high clock (`CpuHold.video`) and the renderer's thread at the urgent display priority (-8). Helps if the update is processor work.
3. HALF (under 80 % for two judged windows at rung 2; the first window after the change is not judged): every second picture left out (30 even pictures a second, `HalfRateRenderer.processOutputBuffer` as for the TextureView). A share of 88 % (the 1.11.0 result) does NOT trigger it: 30 even pictures a second are not better than 53 of 60 with a few gaps.
New measurements per picture: the thread's own processor time inside the update (`Debug.threadCpuTimeNanos`; if it is a small part of the 8 ms, the update is a WAIT), the gap between the end of one picture's work and the start of the next (under 1 ms = the picture was already waiting: the thread had no rest), and released against taken. Everything is in the `Own renderer:` sentence of each part; the `How:` line carries the ladder's history.

### 10.6 How to read the 1.12.0 report (Performance test, about 14 minutes; the first four Video B parts are the four rungs on the same video)
| What the report shows | What it means | What follows |
|---|---|---|
| `released` against `took` over 97 % in the "release held" part, pictures a second near 59 | the lead was the fix | make it permanent; judge sharpness and smoothness by eye |
| the share barely moves between "pacing off" and "release held", `already waiting` high (over 50 %) | the thread is saturated whatever the lead | the update is the cost: read its processor time |
| update processor time under 2 ms of the 8 | the update is a fence WAIT | two threads (10.4, last item) is the next build |
| update processor time near the whole 8 ms | the driver does CPU work per picture | the "processor held" part shows how far the clock helps; a smaller picture or the SurfaceView path are the other levers |
| "processor held" part better than "release held" | the clock is part of it: the ladder's rung 2 stays | |
| handed over `ms before its time` about 19 with the lead (25 without), late count near 0 | the lead works as designed | |
| late count high with the lead | the lead is too short for the thread's tails | try a longer lead (40 ms) |
| `How:` shows `every second picture` | the ladder gave up on 60 | read why in its line |

Reading `released` against `took`: the player counts a picture when it hands it over (with the lead, up to about 50 ms before the renderer's thread has taken it: the counter is incremented when Media3 calls the release, which a javap of the 1.7.1 renderer showed in the M15 review), the renderer when it has taken it, so two to four pictures are always on their way. The sentence says "it took every one" up to a difference of 4 (`GlStats.IN_FLIGHT`) and calls only what is beyond that replaced; for scale, the loss in the 1.11.0 report was 7 to 8 pictures a second, over 300 in a 45 s part. Both counts start at the renderer's creation (`glBase`), so a renderer made again in the same video does not claim a loss it did not see.

### 10.7 NOT verified (nothing was run on the tablet, no emulator)
That holding the release until 32 ms before the time reduces the replaced pictures; that the picture still shows at the right refresh with the stamp (the stamp logic is 1.11.0's); that the urgent priority is allowed and does anything; that the processor hold helps the renderer's thread; what the update is made of (the report says); that `renderedOutputBufferCount` counts pictures at the moment Media3 releases them (it does in 1.7.1's source, as far as `javap` of the jar showed in M14; a held picture is counted before it is sent); the ladder's thresholds, which are choices, not measurements.

## 11. What the 1.12.0 report settled (the user's bare paste, 2026-12-04; digest in `docs/perf/1.12.0-report.txt`)

### 11.1 The table of 10.6, answered
| What the report shows | Answer in the 1.12.0 report |
|---|---|
| `released` against `took` over 97 % with the lead, about 59 pictures a second | YES: 99 % (2674 of 2690) and 100 % in the automatic part; 58 pictures a second; with pacing off (= 1.11.0) 90 % and 52 a second. Full screen: 98 % against 90 %. The lead was the fix. |
| update processor time under 2 ms of the 8 | YES: 1.0 to 1.1 ms of 8.1 to 8.4 ms (0.8 with the clock held), the same at 25 fps. The update is a WAIT. |
| "processor held" better than "release held" | NO: 58 a second both, replaced 29 against 16 (12 in the automatic part), clock 1975 MHz against 1212 to 1373. Rung 2 buys nothing and costs battery. |
| handed over about 19 ms before its time with the lead, late count near 0 | YES: 18.3 to 18.8 ms; 7 to 12 of 2690 after their time (0.3 to 0.4 %). |
| `already waiting` high (over 50 %) | not with the lead: 30 to 43 % (pacing off: 67 %). |
| `How:` shows every second picture | no; the automatic part never left rung 1. |

### 11.2 What it adds up to (INF)
- The own renderer now draws every picture it is given (0.4 to 1.6 % are still replaced when its thread is busy with the tail of a step); the display, not the app, limits the rest: 65.32 Hz repeats a 60 fps picture about 5.3 times a second in any player. What the screen showed cannot be measured in Java (`eglGetFrameTimestampsANDROID` is not in `android.opengl.EGLExt`; it would need native code, and the project has none): the user's eyes decide.
- The wait inside `updateTexImage` is about 7 ms whatever the picture rate, the load or the clock. The GPU probe says why it is plausible: one trivial 1024 x 600 job takes 4.7 to 6.6 ms back to back, every 16.7 ms and every 33 ms alike. So the chip does NOT clock down between jobs: the "clock lockstep" of section 7.1 is REJECTED, and a GPU job simply has about 5 ms of round trip on this tablet. What the 7 ms is made of (a conversion of the decoder's picture format, a driver lock, a fence) is UNKNOWN; it is not the decoder (pictures are ready 45 ms ahead).
- A second GL thread (10.4) would overlap that wait with the draw and the swap and bring the 0.4 to 1.6 % replaced to about 0. It is still NOT built: nothing in the report asks for it, the copy of every picture is one more GPU job per picture (about 5 ms of round trip each), and a stale or torn picture is a worse failure than a lost one.
- Both processor holds for video (rung 2 of `GlPace`, and rung 1 of the TextureView's `HalfRate`: the window still drew about 40 pictures a second with the clock at 1940 MHz) lift nothing. They stay in the code until the user's answer on the own renderer decides the cleanup (HANDOFF NEXT STEPS M16 item 7).

### 11.3 Not the video: what else the report showed
- The scroll boost works under a real finger (first time): 7.2 % of the frames over 33 ms without it, 2.3 % with it, 7.3 % without again; clock 1006 / 2001 / 886 MHz; 591 / 639 / 424 frames. (The report called the parts not comparable because 424 is 66 % of 639; 1.13.0 compares the boosted part with the plain parts of a similar frame count and says when the other plain part agrees.)
- Opening a video hitches (first 4 s: 14 window frames at 64 ms, 9 over 33 ms; single frames of 193 to 276 ms when a video page or the mini player's page opens). The UI thread is busy in only 18 % of the looks, so the long frames are waits and binder calls, not frames of work. 1.13.0 times the suspects (the AndroidView factory, the renderer's readiness wait, the window hand-over, the foreground-service start) in the Slow log, now from 60 ms.
- The tablet has not compiled the app (code 2, "enqueued"): every new version resets it and Android compiles only idle and charging. The first minutes after an install run on the JIT (the cold fast flicks: 12.9 % over 33 ms against 2.9 % minutes later).

## 12. The picture comparison (1.14.0, M17; the code is `PictureMetrics.kt`, `PerfPictures.kt`, `AndroidPlayer.grabPicture`)
The user's question (2026-12-05), after the blur report: "is the own sharp video as sharp as the TextureView? can you tell which quality settings look better through screenshots? add full screen screenshots of the same parts of videos in both full screen and the regular player size, and compare sharpness and quality with a variety of different settings". Nothing here was run on the tablet: the capture calls are read from the Android 10 source, the numbers are checked against numpy and PIL on a computer, the report's thresholds are first guesses (12.5).

### 12.1 What a still can and cannot say
- CAN (as numbers on BRIGHTNESS only): how much edge one picture has against the ideal picture of the same frame at the same size ("edge", 100 % = as much), how near it is to that ideal (SSIM 1.000 = the same, PSNR in dB), and whether two ways of showing the same frame (own renderer, TextureView) give the same pixels. Claude can also look at PNG files the user sends (the test keeps the first frame of every stream and picture in `Pictures/YT Lite/Picture test` when the "keep the pictures" box is ticked): a look is a second opinion on the numbers, not a replacement.
- CANNOT: smoothness (the own picture shows about 58 of 60 pictures a second, the TextureView about 40: the speed part of the test counts those), anything that moves, colour taste, the moment a picture reaches the glass. And NOT the plain SurfaceView at the size the screen shows it: the display hardware scales it after the app can read it (a screenshot made by the system would compose it with the GPU instead, which is not what the panel gets), so that path is reported as "not measured" instead of guessed. The only honest test of that path is the user's eye (the user's A/B test of 1.8.0 said it is softer).
- A still is only comparable to another when both show the same FRAME at the same SIZE: the test seeks to the middle of a frame (a fifth, a half and four fifths of video A, moved to the middle of a frame of its frame rate, so that two streams of one video stop on the same picture), pauses, waits until two stills in a row are equal, and checks the moment against the reference at 160 pixels wide (likeness at least 0.96); a still that is not the reference's moment is counted and left out of the numbers.

### 12.2 How a still is read (SOURCE: Android 10 `Readback.cpp`, `LayerDrawable.cpp`, `PixelCopy`; nothing run on the tablet)
- `TextureView.getBitmap(bitmap)` copies the layer into the bitmap's rectangle: the source is the whole layer, the filter is bilinear (`kLow_SkFilterQuality`) unless the copy is an integer translation, at ANY bitmap size. At the video's own size (1920x1080) it is the decoded picture 1:1 ("source" stills: the reference); at the view's size (600x338 on the video page, 1024x576 in full screen) it is what the window draws there, filtered the way the window's own drawing is. It returns the bitmap even when it failed, so the app treats an all-zero bitmap as a failure. It acquires the layer's latest buffer.
- `PixelCopy.request(surfaceView, bitmap)` takes the surface's last queued buffer. For the own renderer the EGL window and the SurfaceView's surface are the same native surface, so it returns the last picture the renderer drew, in the surface's size (the report prints view and surface sizes: if they differ, a scaling step sits between them). For a plain SurfaceView the same call gives the decoder's buffer, which is not what the screen shows: refused with that reason.
- INFERRED, not checked: a paused video leaves its last frame in the layer and in the surface's queue, so a still read after the seek is the paused frame. If the first report shows many "(picture still changing)" rows or "no picture after the seek" notes, this is where to look.

### 12.3 The numbers (`PictureMetrics.kt`, pure Kotlin, 15 tests against constants made by `tools/picture_reference.py`)
- Brightness = BT.709 luma, one byte a pixel. Reference = the SAME frame of the best stream (1080p H.264, else the tallest that plays), read 1:1 from the TextureView, scaled to the shown size by Lanczos-3 (the ideal scaler; PIL's LANCZOS gives the same pixels to within rounding in the unit tests). The reference stream's own rows are what the screen's bilinear scaling costs against that ideal, so no row is expected to reach 100 % and 1.000.
- Edge = mean Sobel gradient of the still over that of the reference (above 100 % is more edge, which aliasing, ringing and noise also add, so it is never called "sharper" without that doubt). Likeness = SSIM on 8x8 windows every 4 pixels (Wang's constants, uniform window); PSNR in dB. Own against TextureView: SSIM, PSNR, edge ratio, mean and largest pixel difference, per stream, frame and place.
- `tools/picture_simulation.py` shows what the table should look like (SIMULATION on two ordinary photographs, ratios of the sizes kept, NOT tablet data; the middle of two photographs, so only the direction counts): video page (600 wide): 1080p edge 112 %, likeness 0.88 (bilinear without mip maps skips source pixels: crisp and aliased); 720p 102 % / 0.94; 480p 94 % / 0.99. Full screen (1024 wide): 1080p 99 % / 0.97; 720p 91 % / 0.99; 480p 80 % / 0.92. If the tablet's numbers look like that, the 1080p stream is no sharper than the 720p at full screen and only aliases on the page: the quality plan's 720p cap (section 5) would be right.

### 12.4 What the test runs (about 4 minutes; Settings -> About -> Performance test, three boxes: speed measurements, picture comparison, keep the pictures)
- Pass 1 = the sharper picture (TextureView): video A, video page then full screen, streams 1080p H.264 (the reference), 720p H.264, 480p H.264, 720p VP9, 1080p VP9 (only those the decoder takes; the stream that played is read back from the player, never assumed), 3 frames each; the first pass also reads the reference's decoded frames and leaves its stills in the cache folder. Pass 2 = the own sharp picture, the same, set against pass 1's stills. The two passes force the picture path and the rest to plain settings (no half rate, no even timing, pacing automatic) and restore the user's settings after.
- Built to go on after a failure (the independent review of 2026-12-05 found nine ways it would not, all fixed before 1.14.0): a stream that does not start is noted and left; three unreadable stills in a row leave THAT stream, three left streams end the pass; the reference's decoded frame comes from the first stream that plays (the report names the stream when it is not the 1080p one); a pair of the own picture and the TextureView's is only made when both stills were steady and, where there is a reference, the reference's moment (the report counts the pairs left out); if the own renderer stops during its pass the stills are refused (the surface then shows the plain SurfaceView, which is not the own picture, and would have confirmed "the same picture" falsely); the frames are placed far from a frame edge in the 30 fps grid AND the 29.97 one (the format list says 30 for both); the switches go back to Settings after each pass; memory is looked at after each pass.
- The report also says how much data the passes loaded (this app's received bytes, `TrafficStats`): every stop loads a few seconds of video, so expect a few hundred MB; the dialog says so and warns on a metered connection.
- The report's section "Picture comparison (1.14.0)": the streams that played with their facts, the size of the stills, a table per place (stream, picture, edge, likeness, PSNR, frames counted, detail), the frames left out and the lowest likeness that counted, the own picture against the TextureView in one verdict, the stream nearest the reference at each place, what was NOT measured, notes (a stream that did not start, a still that could not be read, a path that was not the one asked for).

### 12.5 How to read the first report (every threshold is a first guess)
| What the section says | What it means and what to do |
|---|---|
| "are the same picture" (likeness 0.995 or more, edge within 2 %) | In stills the own picture IS the TextureView's. Any difference the eye sees is motion, timing or colour: the speed part's numbers (58 against about 40 pictures a second) say which. Together with a good look by eye this is the case for the M16 item 7 cleanup (own renderer on by default, delete `HalfRate`, the TextureView timing, `CpuHold.video`, `GlPace` rung 2). |
| "less edge ... it is softer" | Compare "Size of the stills": a surface smaller than the view means a second scaling; otherwise the sampling or the swap differs. Fix before any default change. |
| "more edge ... sharper, or noisier" | Look at likeness and at a kept PNG: ringing or aliasing add edge too. |
| "as much edge ... but is not the same picture" | A different filter or a shift of a pixel or so (the mean and largest pixel difference are printed). |
| `detail` under 1.5 on a row | The frame was flat (a black or blank frame): the row says little; pick another video. |
| "Frames: N of M ... not the reference's moment" with N large | The streams did not stop on the same frame; read the other rows with that doubt, and set `SAME_MOMENT` from the lowest likeness that counted. |
| "Nearest the reference at the video page / full screen" | Which stream the screen shows best at each size on this panel: the answer to "which quality setting looks better" in numbers (the plan's cap, the codec choice). |

### 12.6 Not verified
- That `getBitmap` and `PixelCopy` return what the source says on the MT8168's Android 10 (the vendor's GPU driver and buffer formats are not in the source I read); that a paused frame stays in the layer; that two streams stop on the same frame; every threshold (flat 1.5, same 0.995 / 2 %, moment 0.96). The first report after 1.14.0 decides all of them; the unit tests prove the arithmetic, not the tablet.

## 13. What the 1.14.0 picture report and the user's 13 kept stills settled, and 1.14.1 (M18; `PerfPictures.kt`, `PictureMetrics.kt`, `ColourTags.kt`, `AndroidPlayer.viewportFor`)

The user ran the picture comparison alone (5 min 24 s, 149 MB; report in `docs/perf/1.14.0-report.txt`) and then sent the 13 PNGs it kept (frames of a public video, not in the repo). The numbers below are the report's, or were measured here on the PNGs with the formulas of `tools/picture_reference.py` (SOURCE = measurement, not derived; INF = inferred).

### 13.1 Is the own sharp picture as sharp as the TextureView? Yes (SOURCE)
- Report: 18 pairs, likeness 0.9997 (lowest 0.9964), PSNR 61.7 dB, edge of the own picture 100.0 % of the TextureView's (99.9 to 100.3), pixels differ by 0.04 levels on average. On the PNGs: detail (mean Sobel) 99.9 to 100.0 % of the TextureView's for every stream and place, and the pixels differ by at most 1 level for 480p and VP9 at both places and for 720p H.264 on the video page.
- ONE EXCEPTION, and it is colour: own picture, FULL SCREEN, 720p H.264. Own minus TextureView: red +3.85, green +4.64, blue -0.53 of 255 (grey pixels differ by 0, the most colourful by +5.7 / +7.1). Taking the TextureView's pixels back to YCbCr with BT.709 and out again with BT.601 reproduces the own picture to 55.5 dB, so the difference is the colour matrix (BT.601 against BT.709), not noise or sharpness. The report's odd row (PSNR 42.9 dB against 52.4 dB for the same stream in the TextureView) was this; the report called the pair "the same picture in brightness" because it compared brightness only and took the middle of 18 pairs.
- INF, not checked: the same stream is fine at the video page, so the stream's tags cannot explain it; either the decoder's colour description reached the own renderer's SurfaceTexture differently at one surface size, or it is a one-off. A second reading of the same PNGs: the glitched picture has the VP9-like colour (about +4 red and green) and the pass showed it right after the page's last stream, 720p VP9 (the plan is 720p H.264, 480p H.264, 720p VP9 at the page, then the same at full screen); so it may be colour state the own renderer kept from the VP9 stream after the codec switch. UNPROVEN (one run, one picture). 1.14.1 prints the tags per stream, path and place, the colour of each row, and which stream each row was shown right after, so the next report can tell a size effect from a leftover.
- The own renderer's cost (the speed part, M15 / M16) is not touched by this: it is a question of eyes (M16 item 7), which these numbers cannot answer: a still has no smoothness.

### 13.2 Which quality looks better (SOURCE, one video, three frames, one busy frame looked at in detail)
- 1080p never played, so the reference of the 1.14.0 report is the 720p H.264 frame (13.4): the 720p H.264 rows (likeness 0.998) are the reference against itself through the screen's scaling, not a quality figure.
- 720p VP9 and 720p H.264 are alike in edge (102 % and 99 %) and both are finer than 480p at full screen. 480p keeps 95 % of the Sobel edge (the report's "edge": 96 to 97 %), but only 79 % of the fine texture (mean |Laplacian|) and 48 % of the finest band (0.3 to 0.5 cycles a pixel) on a busy frame: the report's edge understates how soft 480p is on texture. On the 600 px video page 480p is close (edge 97 %, fine texture 84 %).
- VP9 keeps more fine texture than H.264 at the same height: Sobel 116 %, mean |Laplacian| 142 %, finest band 224 % of the H.264's, at 3.9 against 2.3 Mbit/s (70 % more data).
- The median of three fixed frames (20, 50, 80 %) hides that this depends on the frame; 1.14.1 prints the lowest and the highest frame next to the middle.

### 13.3 VP9 against H.264: another colour, in both picture paths (SOURCE; cause unknown)
- 720p VP9 shows red and green about 4 levels higher than 720p and 480p H.264 in the TextureView AND in the own renderer. So it is not the own renderer: it is the stream or its decoder. Candidates (INF): the VP9 file carries no colour description and the decoder falls back to BT.601 while the H.264 files say BT.709, or the other way round. Which of the two is right cannot be told from a still. Both are encodes of one master, so a difference of 4 levels in the mean red and green is a difference in decoding, not in content (INF).
- 1.14.1 prints, per stream, what the file says (Media3 `Format.colorInfo`: matrix, range, transfer) and what the decoder says about its output (`MediaFormat` colour standard / range / transfer, from `onOutputFormatChanged`), and the colour difference of every row against the reference.

### 13.4 Why 1080p never started: ExoPlayer's viewport rule (SOURCE: Media3 1.7.1 bytecode, read with javap)
- The report has 8 notes "1080p H.264 / VP9 did not start within 20 s" (160 s lost). `DefaultTrackSelector.VideoTrackInfo.createForTrackGroup` passes `isSuitableForViewport` into BOTH `isWithinMaxConstraints` and `isWithinMinConstraints`. The viewport is the physical display (`TrackSelectionParameters.Builder()` leaves `isViewportSizeLimitedByPhysicalDisplaySize = true`; `selectVideoTrack` asks `Util.getCurrentDisplayModeSize`), and a track bigger than the smallest one that covers the display (720p on the 1024x600 panel) is not suitable. So the pinned 1080p (min = max = 1080) is neither within min nor within max, and a 720p track wins.
- It hits everything that pins a size above the panel: Settings quality 1080p and up, "Best available" with a Premium 1080p stream (the plan picks it on purpose: `Quality.plan` keeps Premium streams although they exceed the screen), the quality menu. It may be the reason the "1080p Premium" stream has never been seen on the tablet (the user's account is Premium Lite, so this was not checked).
- Fix (1.14.1): `AndroidPlayer.viewportFor(pinned)`: a pinned height calls `clearViewportSizeConstraints()` (which also sets `isViewportSizeLimitedByPhysicalDisplaySize = false`, verified in the bytecode), Auto and `setHeight(0)` call `setViewportSizeToPhysicalDisplaySize(true)` again. `ViewportTest` checks the switch on the real Media3 parameter classes; which track wins is decided by the track selector on the tablet, which was NOT run.
- Side effect to watch: a pinned 1080p now really plays 1080p on a 1024x600 panel (H.264 1080p: hardware decoder rated 64 fps here, VP9 1080p: 30 fps). Decoder load, memory and smoothness at 1080p were never observed on the tablet.

### 13.5 What 1.14.1 changes in the picture comparison
- Report: colour of every row against the reference (mean red, green, blue minus the reference's, levels of 255), fine texture next to edge, the lowest to the highest frame next to the middle, one row per stream AND place for the own picture against the TextureView (colour, fine texture, pixels, verdict), a separate colour verdict with the limit `SAME_COLOUR` = 1.0 level, the tags per stream, the sizes of stills when they differ between streams (480p at full screen is 1024x575, the others 1024x576), the reference's own row left out of "nearest the reference", per-place lines in "What stood out" with edge / fine texture / likeness per stream.
- Driver: the reason a stream did not start, in words that are true (no track chosen / another stream chosen instead / the stream chosen but still buffering / chosen but no picture drawn, which heights the video offers; the player's own error when it said one), a stream that did not start at a place is not waited for again at that place (the other place and the other pass still try or skip it by the same rule; the note says so), the stream each pass showed before the one it is on (`after`), one reading of the colour tags per picture path, place and stream, dialog and step texts (about 7 minutes, 150 to 300 MB, about 20 PNGs of 20 MB).
- An independent read-only review of the report text (before release) found what the unit tests could not, and 1.14.1 fixes it: (1) a headline "the same picture" over the middle of ALL pairs hid the one odd row (now `pairHeadline` names every row that is not the same in brightness or sharpness, and every row whose colour differs, and only then says the other rows are the same); (2) a colour taken as the MIDDLE of three frames reads zero where one frame shows a matrix error (a grey frame has none): a row's colour is now the frame where it differs most (`Group.colour`, `PairRow.colour`); (3) the colour verdict claimed "BT.601 against BT.709": a still cannot say which matrix, so it now says what was measured and that the numbers do not say why; (4) one reading of the tags per stream could have been taken in the other picture path: now per path, place and stream, listed per stream with where each differing reading came from; (5) likeness (SSIM) alone called a row of 42.9 dB the same as rows of 52 to 60 dB: `SAME_PSNR` 48 dB (a mean square error of 1 level) is now part of "same"; (6) a stream that failed at the page was skipped at full screen and in the other pass although the failure may have been a stall: the key is place and stream; (7) "did not start within 20 s" was printed for errors that came at once, and "played instead" for the wanted stream itself: the words now follow what was seen.
- Still first guesses, to be set by the next report: `SAME_COLOUR` 1.0 level, `SAME_FINE` 3 %, `SAME_EDGE` 2 %, `SAME_SSIM` 0.995, `SAME_PSNR` 48 dB, `FLAT_DETAIL` 1.5, `SAME_MOMENT` 0.96.

### 13.6 How to read the next report
| What the section says | What it means and what to do |
|---|---|
| 1080p H.264 and VP9 rows are there and the reference is "1080p H.264" | The viewport fix works. Read the rows: is 1080p sharper than 720p at full screen and on the page (edge, fine texture)? If not, the quality plan's cap at 720p is right for this panel. |
| 1080p did not start, with a reason | "720p H.264 played instead": the fix did not reach the selector (look at `setHeight` and `loadNow`). "still buffering": the network or the decoder. "the video offers H.264 at no height": the video has no 1080p. |
| "colour differs" in the own-against-TextureView rows, again full screen 720p H.264 | A repeatable glitch of the own renderer at one surface size: the colour description is lost or replaced for that buffer size; look at the tags (they are per stream, so equal at both places) and at `GlPicture`'s handling of the SurfaceTexture's dataspace. |
| "colour differs (shown right after 720p VP9)" in a row, or a row that differs only where its stream follows a stream of another codec | The own renderer keeps colour state from the stream before it (the hypothesis of 13.1): look at `GlPicture`'s SurfaceTexture / dataspace handling on a codec change (a fresh SurfaceTexture per stream would be the fix); check that the same stream at the same place in the TextureView pass agrees with the reference. |
| the row that differs is full screen 720p H.264 again but it follows another stream (or is the first of its pass) | It is a size effect (the surface size at full screen), not a leftover. |
| same rows are "same" this time | The 1.14.0 case was a one-off; keep the colour check in the test. |
| "colour differs from the 1080p H.264 frame" for VP9 rows | Compare the tags: a VP9 file with no colour tags against H.264 tagged BT.709 would explain it; then decide whether to tell the decoder the matrix (only with proof which one the encoder used: a still cannot give it). |
| fine texture of 480p well under its edge | Texture is what 480p loses first: the reason to keep Best available at 720p on this panel. |

### 13.7 Not verified
- Nothing of 1.14.1 was run on the tablet: that 1080p starts now, that it plays smoothly, that `onOutputFormatChanged` reports what the decoder uses, that a colour read back is the colour the screen shows (a TextureView bitmap and a PixelCopy are sRGB bitmaps of the GPU's output), every threshold above, the length (about 7 minutes) and the data (150 to 300 MB), and the leftover-colour hypothesis (13.1), which is a reading of one run.
- Which colour matrix is the right one for these streams: only the encoder's pipeline knows; the report says what each decoder was told and what each picture looks like, not which is correct.

## 14. What the 1.14.1 picture report settled, and 1.14.2 (M19; the user's bare paste, tablet time 2026-12-04 23:40; digest in `docs/perf/1.14.1-report.txt`; `PerfPictures.kt`, `ColourTags.kt`, `AndroidPlayer.kt`)

The user ran the picture comparison alone on 1.14.1 (5 min 42 s, 138 MB, no words with the paste). SOURCE = the report's numbers, read here; INF = inferred, nothing of it run.

### 14.1 The table of 13.6, answered
| 13.6 row | What the report shows |
|---|---|
| 1080p rows are there | YES (SOURCE). All five streams played at both places, 1080p H.264 is the reference, no "did not start" note: the viewport fix of 13.4 works (for stills: decoder load, smoothness and heat at 1080p were not looked at, a still has none). |
| Is 1080p sharper than 720p? | Barely, and only at full screen (SOURCE). 720p H.264 keeps 97 % of the 1080p frame's edge and 93 % of its fine texture at full screen; on the page 98 % and 103 % (above 100 % is the screen's own scaling of a big frame adding aliasing, as the report's legend says). For twice the data (4.6 against 2.3 Mbit/s) and a decoder rated 64 fps at 1080p. The quality plan's cap at 720p (1.25x the panel) stays right for this panel; the quality menu can still pin 1080p. |
| 480p | Loses fine texture first (SOURCE): 91 % on the page, 77 % at full screen, edge 95 % and 93 %. |
| 720p VP9 against 720p H.264 | VP9 keeps more fine texture (105 % and 108 % against 103 % and 93 %) at 3.9 against 2.3 Mbit/s (+70 % data), but its colour is shifted (next row). |
| "colour differs from the 1080p H.264 frame" for VP9 rows | YES, in both picture paths and both places (SOURCE): 720p VP9 +4.5 +4.2 -0.2, 1080p VP9 +4.6 +4.2 0.0 (own minus reference, levels of 255). The tags say it is a decoder matter (SOURCE): the file says primaries BT.709, limited range, SDR for every stream, H.264 and VP9 alike, and the H.264 decoder reports BT.709 / limited / SDR, but the VP9 hardware decoder (`OMX.MTK.VIDEO.DECODER.VP9`) reports colour standard 131071 = 0x1FFFF and transfer 65791 = 0x100FF, which are the "other" codes (primaries other, matrix other). INF: with no usable standard the graphics path converts with its default matrix, BT.601, and BT.601 read for BT.709 video is about +4 red and green and about 0 blue: the same numbers. The file says BT.709, so H.264's colours are the right ones (INF: both are encodes of one master). The app picks H.264 first on this tablet, so the user meets VP9's tint only by choosing VP9 by hand or on a video with no H.264 at that height. Not fixed: only the own renderer has a shader to correct in, and a correction there would be a guess about a decoder. |
| "colour differs" again at the first full-screen stream of the own pass, right after VP9 | YES, again (SOURCE). 1.14.1: own minus TextureView +3.9 +4.6 -0.5 for 1080p H.264, 42.9 dB, likeness 0.9969 (the other nine own-against-TextureView rows: 61.7 to 62.5 dB, 0.9997). 1.14.0: +3.85 +4.64 -0.53 for 720p H.264. Both times it is the first stream of the full-screen half of the OWN pass, shown right after the page's last stream, and that was VP9 both times (720p VP9, then 1080p VP9). It is not tied to a stream (720p, then 1080p), not to a size, not to the TextureView, and it happened once per run. |
| the VP9 rows' "likeness" (0.984 to 0.988, PSNR 40 to 41 dB) | Lowered by the colour shift alone (INF, arithmetic): +4.5 red and +4.2 green is about +3.9 levels of luma (0.2126 R + 0.7152 G + 0.0722 B), and likeness and PSNR are measured on luma. Read as "less like the reference" it misleads; 1.14.2 marks those rows "colour differs". |

### 14.2 The slip: what the two reports say and do not say
- The slip is the size and sign of VP9's own shift (+3.9 +4.6 -0.5 against +4.5 +4.2 -0.2): the own renderer showed an H.264 picture with the conversion the VP9 pictures get (SOURCE for the numbers, INF for the reading).
- Two readings fit, and the old order could not tell them apart because it had both changes at the same moment (the page ended on VP9, full screen began with H.264): (a) STATE LEFT BY THE VP9 STREAM after the codec change (the SurfaceTexture, the decoder's buffers or the driver's colour state for them); (b) THE CHANGE OF PLACE (a new view, perhaps a new renderer: the renderer is let go 1.5 s after the last view went, and the full-screen view may come before or after that).
- What it is NOT (SOURCE): a size effect (the page rows have no slip), a stream (720p and 1080p both), the TextureView (never), a one-off (twice, same place in the run).
- No fix in 1.14.2 and no change to `GlPicture`: the cause is not known and a blind change to a renderer that nobody can run here is worse than the slip (a few levels in red and green on the first stream after a change, found only by a measurement).

### 14.3 What 1.14.2 changes (the test and its report only; how a video is shown is untouched)
1. ORDER (`PerfPictures.order`): the first stream, then the streams of the other codec, then the rest of the first stream's codec. At the page the first stream is the reference. At full screen it is the stream the page ended on, so the change of place is no longer also a change of codec. Each place has one change H.264 to VP9 and one back. Plan 1080p H.264, 720p H.264, 480p H.264, 720p VP9, 1080p VP9 is shown at the page as 1080p H.264, 720p VP9, 1080p VP9, 720p H.264, 480p H.264, and at full screen as 480p H.264, 720p VP9, 1080p VP9, 1080p H.264, 720p H.264. The tables stay in the plan's order; the report lists the order shown ("Order the streams were shown in"). The text before a row's slip says what came right before it: another stream at the same place ("1080p VP9") or the stream and place before the change of place ("480p H.264 at the video page").
2. "own renderer no. N" at the end of each colour reading of the own pass: how many renderers were made since the app started. The same number at the page and at full screen = the renderer went on; a higher one = it was made anew.
3. A seek that fails is tried twice. A still measured against ANOTHER stream's decoded frame is left out of the numbers and counted in the "Frames:" line (1.14.1: frame 1 of the 1080p H.264 at the page had "no picture after the seek", so the 720p's decoded frame stood in as that frame's reference; the 720p H.264 rows then mixed one frame measured against its own decode with two measured against the 1080p's, and the frames column said 3/3).
4. The decoder's "other" codes are written out; the likeness-ranking lines say "colour differs" where it does.
5. "Nothing stood out" is said only for what ran (1.14.1 said no scrolling part and no video had a problem in a run that had neither: its only "part" was the step that picks the test video).
6. Dialog: about 6 minutes (5 min 42 s and 5 min 24 s measured), 100 to 300 MB (138 and 149 MB).
7. Thresholds read against two real reports and left as they were: `SAME_COLOUR` 1.0 (agreeing rows read 0.0 to 0.2, the slip and VP9 3.9 to 4.7), `SAME_PSNR` 48 dB (agreeing rows 61.7 to 62.5, the slip 42.9), `SAME_SSIM` 0.995 (0.9997 against 0.9969), `SAME_EDGE` 2 % (the own pairs read 99.9 to 100.3 %), `SAME_FINE` 3 % (100.0 %). All still first guesses from one video and one tablet, but the gaps are wide.

### 14.4 How to read the next report (the reordered run)
| Rows that say "colour differs" (own picture against the TextureView) | Reading |
|---|---|
| page, 720p H.264 (right after 1080p VP9) AND full screen, 1080p H.264 (right after 1080p VP9), not the first full-screen stream (480p H.264) | The slip follows the CODEC CHANGE VP9 to H.264, at both places. State left by the VP9 stream. Look at what `GlPicture` and the SurfaceTexture keep across a codec change (a fresh SurfaceTexture per stream is the candidate fix); the "own renderer no." tells whether the renderer was made anew in between. |
| only the first full-screen stream (480p H.264, "right after 480p H.264 at the video page") | The slip follows the CHANGE OF PLACE. Check "own renderer no.": a higher number at full screen = a new renderer; the new renderer's first stream is wrong (its setup), or the old one keeps something from the page's view. |
| the first full-screen stream AND a stream after VP9 | Both changes do it; fix the codec change first (it also applies at the page). |
| no row | The slip did not repeat (it did twice in a different order): look at the notes and "own renderer no." for a renderer made anew; if still nothing, it needs the exact old order (page ending on VP9 and full screen starting with H.264) to show. |
| a row that follows a VP9 stream and is VP9 itself | Not a slip: VP9 has the shift in both paths. |

### 14.5 Not verified
- Nothing of 1.14.2 was run on the tablet: the new order, the retry, "own renderer no.", the report text. The cause of the slip (14.2) is not known; (a) and (b) are readings of two runs. The VP9 reading (the graphics path's default matrix is BT.601 when the decoder says "other") is inferred from the match of the numbers, not read in a driver. Which colour is right for VP9 cannot be told from a still. 1080p smoothness, decoder load, memory and heat were never seen.

## 15. What the 1.14.2 picture report settled: where the colour slip starts (M20 plan; the user's bare paste, tablet time 2026-12-05 00:21; digest in `docs/perf/1.14.2-report.txt`)

The user ran the picture comparison alone on 1.14.2 (4 min 47 s, 132 MB, no words with the paste). SOURCE = the report's numbers, read here; INF = inferred, nothing of it run on the tablet.

### 15.1 The table of 14.4, answered: it matches none of its five rows, and that is the finding
| What the report shows (SOURCE) | Meaning |
|---|---|
| ONE row "colour differs": own picture, full screen, 1080p H.264, +3.9 +4.6 -0.5 against the TextureView (42.9 dB, likeness 0.9969), shown right after 1080p VP9. The other nine own-against-TextureView rows read 61.7 to 62.5 dB, likeness 0.9997, colour -0.1 to 0.0. | Same size, sign and stream as the 1.14.1 slip (+3.9 +4.7 -0.3 at the same row): it repeats. |
| The first full-screen stream (480p H.264, right after 480p H.264 at the page) is clean (0.0 0.0 -0.1). | The CHANGE OF PLACE alone does not do it. (In 1.14.0 and 1.14.1 the first full-screen stream did slip, but it was also a VP9 to H.264 change of the same size: see the list below.) |
| The page's VP9 to H.264 change (1080p VP9 to 720p H.264) is clean (own 0.0 -0.1 -0.4 against the TextureView's -0.1 -0.1 -0.3). | The codec change alone does not do it either (reading (a) of 14.2 does not hold by itself). |
| The stream after the slipping one (720p H.264 at full screen, size 1280x720 after 1920x1080) is clean again. | The slip does not stay: the next stream, of another size, is right. |
| The colour tags say "own renderer no. 1" for every stream of the own pass. | ONE renderer (one thread, one GL context, one SurfaceTexture, one external texture) served the page, the full screen and all ten streams: reading (b) of 14.2, "a renderer made anew at the change of place", is out. |

Every VP9 to H.264 change seen in three reports, with what came out: 1.14.0 720p VP9 to 720p H.264 (full screen, first stream): SLIP; 1.14.1 1080p VP9 to 1080p H.264 (full screen, first stream): SLIP; 1.14.2 1080p VP9 to 720p H.264 (page): clean; 1.14.2 1080p VP9 to 1080p H.264 (full screen): SLIP. The three slips are all at full screen AND all keep the SAME picture size (and so the same buffer format) as the VP9 stream before; the one clean change is at the page AND changes the size. The reports cannot tell "full screen" from "same size": they go together in all four changes.

### 15.2 What it probably is (INF; nothing in a report says what the driver keeps)
The slip has the size of VP9's own shift (VP9 +4.4 to +4.6 red, +4.1 to +4.2 green against the slip's +3.8 +4.6): the own renderer shows an H.264 picture converted the way the VP9 pictures are (the VP9 decoder says colour standard "other", so the graphics path takes its default). What the own renderer keeps for its whole life is the external texture (`GlPicture.tex`, bound to its one SurfaceTexture); the window path never keeps one (HWUI makes an image per picture, and the TextureView never slips). A driver may work out how to convert a YUV picture when a new buffer is bound to the texture, and reuse that when the new buffer has the SAME size and format as the one before (VP9 and H.264 decoders give the same YUV layout on this chip: colour formats listed 0x7f420888 and the like); a different size makes it set up anew. That fits all five observations of 15.1, and it is a reading, not a fact.

### 15.3 What M20 does about it (built in 1.15.0; see section 16)
1. In `GlPicture`, a `newTexture()` on the GL thread: make a fresh external texture (same parameters as in `init`), `SurfaceTexture.detachFromGLContext()`, `attachToGLContext(fresh)`, delete the old one, `haveFrame = false`. It runs on the thread that takes the pictures, so no picture is taken half way. Triggers: `AndroidPlayer.loadNow` (next to `forget()`) and `onVideoInputFormatChanged` when the sample MIME type differs from the stream before (the stream change inside one video, which is what the picture test does). Cost: one texture per stream change. Risk: how this driver treats detach/attach is unknown; any exception is counted like the other draw errors and three in a row switch the renderer off (the plain SurfaceView, as today). NOT a fresh SurfaceTexture: that would change ExoPlayer's video output in the middle of a video.
2. The check is the same picture test again (6 minutes): the 1080p H.264 row at full screen reads "same" after 1080p VP9 = the reading is right; the slip is back = it is not, and the next suspect is the buffers (a fresh SurfaceTexture per stream). The test's order stays as 1.14.2 prints it. If a test that separates "full screen" from "same size" is wanted first: at the page, play 720p VP9 then 720p H.264 (same size, no change of place), at full screen 720p VP9 then 480p H.264 (size changes); the fix makes that unnecessary.
3. Worth: small. The app picks H.264 first on this tablet, so a VP9 stream plays only if the user chooses it or a video has no H.264 at that height, and the slip needs a VP9 stream and then an H.264 stream of the same size while one renderer lives (a page or full screen view still open, or closed less than 1.5 s ago). It is a few levels of red and green on a video after a rare change, found only by a measurement. It belongs in the same build as the default change (HANDOFF, DECISION WAITING), not in a build of its own.

### 15.4 The rest of the report
- SAME SHARPNESS, third time: 30 pairs, likeness 0.9997 in the middle (lowest 0.9964, the slip row), PSNR 61.8 dB, edge 100.0 % of the TextureView's (99.9 to 100.3 %), fine texture 100.0 %, pixels 0.04 levels apart on average. The own picture IS the TextureView's picture; no quality is given up by the own renderer.
- QUALITY (reference 1080p H.264, TextureView): 720p H.264 keeps 97 % of the edge and 98 % (page) / 93 % (full screen) of the fine texture; 480p 94 and 93 % of the edge, 91 and 77 % of the fine texture (the same 91 / 77 as in 1.14.1: the 480p rows are steady between runs). The cap at 720p on this 1024x600 panel stays.
- A CLAIM OF 14.1 IS WITHDRAWN: "720p VP9 keeps about 15 points more fine texture than 720p H.264 at full screen" (1.14.1: 108 against 93 %). Now: 93 against 93 %. The same stream at the same place read 108 then 93 % of fine texture and its edge range 98-111 then 98-101 %, the 720p H.264 edge range at full screen 96-98 then 86-98 %: one of the three frames of a row differs between runs (INF: the pause lands on a neighbouring frame of a scene that moves; the same-moment gate, SSIM at 160 pixels wide at least 0.96, lets a neighbour through). Read the "edge" and "fine" columns to about +-10 and +-15 points; what repeated to the digit in both runs and is therefore safe: 480p loses fine texture (91 / 77 %), 1080p VP9 reads 107 / 110 %, the own picture equals the TextureView.
- 1080p again plays (the viewport fix of 13.4 holds) and still buys little on this panel.
- The Slow log (60 ms and over) held 7 calls in the whole run, the longest 126 ms (inflating the player), then 87, 81 (making the media session service), 66, 66, 62, 61 ms: opening a video costs the main thread up to about 130 ms per call in this build, never the 193 to 276 ms single frames of the 1.12.0 report. The three frames over 700 ms (998, 873, 703 ms: "UI thread busy before the frame", "drawing (recording)", "recomposition and animation") are NOT in that log, so the cause is not one of the timed calls; the report says the app's code waits to be compiled (result code 2), and an app installed over the old one starts uncompiled every time (INF: first-use work in interpreted code; the picture test's own stills work is also in this run). Nothing here can be told apart without a run that has the code compiled.
- Memory 63 MB at most (budget 90), the first picture 1251 ms after the process was created (budget 5 s).

### 15.5 Not verified
- (Written before M20 was built; the build is section 16.) The reading of 15.2 is inferred from five observations and no driver source; the one clean change at the page differs from the three slips in two ways at once. Which colour is the right one for VP9 cannot be told from a still. Smoothness by eye, 1080p decoder load and heat, and everything under 15.4's last two bullets remain unseen.

## 16. The 1.15.0 build (M20, `m20-lean-sharp`, 2026-12-05): what was kept, what was deleted, and what the next report must show

The user asked for a final build with the best defaults and nothing that proved unhelpful. The choices, and the evidence for each one (all from the user's own reports; nothing of 1.15.0 has run on the tablet):

| Piece | Verdict | Evidence |
|---|---|---|
| Own renderer (`GlPicture`) | KEPT, now ON by default, one row "Sharp video picture" | pixel-identical to the TextureView's picture (likeness 0.9997, PSNR 61.8 dB, 30 pairs in 1.14.2); 58 of 59 pictures a second at 60 fps against about 40 for the TextureView; the window is not redrawn per picture |
| Paced release, lead 32 ms (`EvenRelease`, `PacedVideoRenderer`) | KEPT, constants only (own renderer, fps >= 48) | lifted the own renderer from 90 % to 99-100 % of released pictures (1.12.0) |
| Fresh external texture at every decoder's output-format event (`GlPicture.newTexture`: detach, new texture, attach, `releaseTexImage`) | NEW, INF | the only trigger left in three reports is VP9 to H.264 at the same picture size (15.1, 15.2); `attachToGLContext` binds the CURRENT buffer (the old stream's last picture) to the new texture (GLConsumer.cpp, android-10.0.0_r47), so `releaseTexImage()` follows: it gives that buffer back and binds the 1x1 stand-in, and the first real picture is a new kind of image for the texture; the event comes after the old codec was drained and released and before the new one released a picture; the whole call runs inside the crash marker; on a GL failure the failure counter switches the renderer off |
| HalfRate ladder, TextureView even timing, `CpuHold.video`, GlPace rung 2 | DELETED | the hold bought nothing (58 a second as the lead alone), the TextureView's hold bought nothing (about 40 a second at 1940 MHz) |
| "Smoother video decoding" (async decode), GPU probe | DELETED | no benefit in any report; the probe was flat (4.7-6.6 ms at every cadence) |
| "Faster decoder for 60 fps videos" | rule kept, row deleted | the rule is `Quality.plan` (H.264 145 fps against VP9 68 fps at 720p); a codec chosen in the video's own menu is never overruled |
| "Sharper video picture" (TextureView as the shown picture) | row deleted; the TextureView stays only as the picture test's reference reader | the own picture equals it and plays more pictures; Settings key `textureSurface` is ignored in stored files |
| Quality 720p, codec automatic | UNCHANGED | 720p keeps 97 % of the 1080p frame's edge and 93 % of its fine texture at half the data (2.3 against 4.6 Mbit/s); 480p loses fine texture first; H.264 first (VP9's colour tag is "other" in the MediaTek decoder, 88 % busy at 60 fps) |
| Scroll boost, A11yLite, the Slow log | UNCHANGED | seen working in the 1.12.0 report (7.2 % to 2.3 % of frames over 33 ms) |

What the next report must show: in "Picture comparison (1.15.0)" the row for 1080p H.264 at full screen, own against TextureView, reads the same colour (0.0) and "own renderer no." counts as before. If that row still slips, the fresh texture is not the cause and 14.4's plan (find where the slip starts: before/after the first buffer of the new codec) is the next step. The test now has steps "Video B (60 fps), sharp video picture (own renderer, 45 s)", the plain SurfaceView reference, and the same at full screen (30 s); the old 7-step codec/timing matrix is gone.

Not verified: everything above on the tablet; whether `detachFromGLContext` / `attachToGLContext` on a SurfaceTexture that ExoPlayer holds a Surface for behaves the same on the MediaTek driver as in AOSP (read in the Android 10 source, not run); smoothness by eye.
