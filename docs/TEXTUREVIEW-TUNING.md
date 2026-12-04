# TextureView on the MT8168 tablet: what the sources say, what is measured, what 1.9.0 does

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
  (otherwise it keeps the buffer or discards it); a TextureView frame damages only the TextureView's bounds. UNKNOWN whether the MT8168 driver lists them: **1.9.0's report prints it**.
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
| GPU cores | **Mali-G52 MC1: one core.** Gemini's "single core" is right. 2 or 3 execution engines: not confirmed (a database says 3EE). | SPEC, SRC (`shader_present=0x1`), 3P |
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
