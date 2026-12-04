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
- 1.9.0 answer: `HalfRate` (Settings -> Player -> "60 fps videos": Automatic / Every second picture / Every picture). The renderer leaves every second picture of a 60 fps video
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

## 4. Hardware (filled in below from the hardware research; see the end of this file)
