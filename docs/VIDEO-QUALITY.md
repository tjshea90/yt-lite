# What decides how sharp a YT Lite video looks (besides resolution)

Written 2026-12-04 (session on branch `ccr-14b08e66-ebwl8k`). Method: read the code at every release (`git show <sha>:...`), read the user's own reports in `docs/perf/`,
and asked YouTube live from the cloud container (script was in the session scratchpad: InnerTube `player` for the VISIONOS, IOS_PRODUCER and ANDROID_VR clients, no account).
**Nothing here was run on the tablet.** Where a point is a guess about the chip's display hardware it says so.

## 1. What changed between the "crisp" builds and now (code facts)

| Build | What the player did | Source |
|---|---|---|
| upstream, `m1-slim`, `m2-signin`, `m2c-quickjs` (2026-12-02) | **Adaptive** ABR, `setMaxVideoSize(MAX, 1080)` on Wi-Fi (480 on mobile data), no pin, no "highest bitrate" flag. H.264 first (weak-device rule). Video on a **TextureView** (Android < 14). | `AndroidPlayer.load()`, `Playback.start()`, `Settings.maxHeight/maxHeightMobileData` at the tags |
| 1.0.0 (M3) | New "Default video quality": every video **pinned** at 720p (any network), `setForceHighestSupportedBitrate(true)`, highest-bitrate stream at that size (`Quality.plan`). TextureView. | `Quality.kt` |
| 1.1.x | Same. Decoder fallback + diagnostics lines. TextureView; "Lighter video picture" opt-in = SurfaceView. | |
| **1.2.0 (M5)** | **SurfaceView became the default** (switch inverted: "Compatible video picture" = old TextureView). "Best available" = 720p on the 600 px panel (was 480p). 10-bit formats need a hardware 10-bit profile. | `AndroidPlayer.View()` |
| 1.3.0 - 1.7.0 | Nothing in stream selection or the picture path changed (`Quality.kt`/`Dash.kt`/`YouTube.kt`/`AndroidPlayer` diff 1.1.2 -> HEAD shows only the above). | `git diff eb0bbbe HEAD` |

So since 1.1.2 exactly **one** thing changed in how pixels reach the screen: TextureView -> SurfaceView (1.2.0). Before 1.0.0 the player also adapted up to 1080p.

**The user's own settings** (`docs/perf/1.3.0 / 1.4.0 / 1.5.0-report.txt`, "Settings in force"): quality 720p, **codec vp9**, compatible video picture off (= SurfaceView), smoother decoding off.
Last video in all three: `x-vnd.on2.vp9 1280x720 at 60 fps, 5726 kbit/s, decoder OMX.MTK.VIDEO.DECODER.VP9`. Automatic (codec empty) would have been **H.264 first** on this tablet (`weak` = `ro.config.low_ram=true`).

## 2. Live numbers: how many bits YouTube gives each codec (average kbit/s, SDR, 2026-12-04)

| Video | Tier | H.264 | VP9 | AV1 |
|---|---|---|---|---|
| dQw4w9WgXcQ (25 fps) | 720p | 993 | 664 | 660 |
| | 1080p | **3038** | 1158 | 1142 |
| LXb3EKWsInQ (60 fps) | 720p60 | 2402 | 1643 | (HDR only) |
| | 1080p60 | 4230 | 3081 | (HDR only) |
| 42QuXLucH3Q (30 fps, talking) | 720p | 266 | 357 | 368 |
| | 1080p | 1021 | 814 | 645 |

Reading it: at 720p H.264 usually carries **1.2-1.5x** the data of VP9 (2 of 3 videos), but not always (the talking-head video: VP9 1.3x more). From 720p to 1080p H.264's data triples (dQw4w9WgXcQ: 993 -> 3038), VP9's does not.
Bits per displayed pixel per frame, 25 fps video, 1024x576 fullscreen on this panel: H.264 720p 0.067 | VP9 720p 0.045 | H.264 1080p 0.206 (3x).
IOS_PRODUCER answers with H.264 only (<= 1080p); VISIONOS and ANDROID_VR give the same itags and bitrates (verified for dQw4w9WgXcQ).
HDR rows exist at the same tier with the HIGHEST bitrate (LXb3: 720p60 VP9 HDR avg 4290 kbit/s). The app drops them (10-bit; `tenBitInHardware`): correct on a panel with no HDR.

## 3. Every knob that is not the resolution

### A. YouTube's side (what the answer offers; the app only picks among it)
1. **Codec family**: avc1 / VP9 / AV1 - different bit budgets at one size (table above).
2. **Bitrate tier inside a size**: usually one stream per codec per size; extra ones: 30 vs 60 fps, SDR vs HDR. The `bitrate` field is the PEAK, `averageBitrate` the real mean (42QuXLucH3Q 720p H.264: peak 1339, average 266). The app ranks by peak (`Quality.plan` rank); that only matters between 30/60 fps or HDR rows of the same codec.
3. **Frame rate**: set by the source. A 60 fps tier has more bits but fewer per frame. No choice when the source is 60 fps (YouTube then offers no 30 fps variant at >= 720p).
4. **HDR / colour**: 10-bit BT.2020 rows (filtered out here).
5. **Which client answers** (VISIONOS -> IOS_PRODUCER -> ANDROID_VR; KIDS; TV): same itags for the token-free ones; the **TV client with a full Premium account** is the only source of "1080p Premium" (enhanced bitrate). Never seen: the user's account is Premium **Lite**, which does not include it (HANDOFF M4c).
6. Account-side YouTube preferences ("Video quality preferences", "Higher picture quality") are not read by this app.

### B. The player (Media3 1.7.1 / ExoPlayer, `AndroidPlayer.kt`)
1. Pin: `setMinVideoSize(0,h)`, `setMaxVideoSize(MAX,h)`, `setForceHighestSupportedBitrate(true)`. "Auto" in the quality menu = adaptive up to Settings' quality (720 by default), starting low and ramping up.
2. **Decoder**: hardware first, fallback to software (`setEnableDecoderFallback`). The decoder standards are exact: **a hardware and a software decoder give the same pixels**, so "hardware vs software acceleration" does not change sharpness (it only changes drops/heat). What differs is what the chip does *after* decoding (section C).
3. **Picture path**: SurfaceView (display hardware composes the decoder's buffer) vs TextureView (the GPU samples it as a texture and draws it into the window). Different scaler and colour-conversion path. Which one looks sharper on the MT8168 is **not known**; it is the one thing that changed.
4. `plays()`/`decodes()`: size and rate the hardware takes (H.264 hardware: 1080p at 64 fps, 720p at 145 fps; **VP9 hardware: only 30 fps at 1080p, 68 fps at 720p**; AV1 software only).
5. Resize mode FIT (default) vs ZOOM (setZoom).
6. Not set anywhere: `maxVideoBitrate`, `preferredVideoMimeTypes`, viewport size, any GL video effect. There is **no sharpening on Android**: Settings' "Picture button" (brightness/contrast/saturation/sharpness) exists in the code but `canPicture` is false outside the desktop player.
7. (Until 1.14.2) async decoder queueing ("Smoother video decoding"): timing only, no effect on sharpness; removed in 1.15.0.

### C. The app's Settings and menus
- Settings -> Quality: **Default video quality**, **Video codec** (Automatic / H.264 / VP9 / AV1), Sound quality (audio only).
- Settings -> Player: **Sharp video picture** (the own renderer, on by default since 1.15.0; before: Sharper/Compatible video picture, Smoother video decoding), Read further ahead (stalls only).
- Settings -> YouTube account: **Play with the account** (Premium streams only if the account gets them).
- On a video: player menu -> Quality (heights, with "plays with another codec" rows), Video codec, **Play with** (force a client), Stats for nerds (shows codec, itag, kbit/s of what plays), Zoom.
- Downloads: H.264 first at the highest height (`OfflineJvm.pickVideo`).

### D. The tablet (Android 10 Go, MT8168B, Mali-G52 MC2, panel 600x1024 at 170 dpi - portrait 600x973 with the bar)
Things to look at in the tablet's own Settings (names vary by maker; none verified on this device):
- Developer options: **Disable HW overlays** (forces GPU compositing of the SurfaceView, making it behave like the TextureView path), Force GPU rendering, **Simulate color space** (must be "Disabled").
- Display: Night Light / Reading mode / eye-comfort tint (a colour cast reads as "less crisp"), any "colour mode", "picture mode" or MiraVision-style sharpness/contrast/dynamic-contrast menu, Adaptive brightness. Display size (170 dpi) and Font size (1.2) only change layout, not video quality.
- Accessibility: Colour correction, Colour inversion, High contrast.
- Battery saver / heat: lowers clocks -> dropped frames, not blur.
- Wi-Fi: since M39 (1.21.0) the quality of Settings gives way for a while on a weak link; only a quality picked in the video's own menu is held, and stalls.
- Fixed by the hardware: 1024x600 panel (a 1280x720 picture is scaled by 0.8 in landscape fullscreen, 0.47 in the portrait page), decoders above.

## 4. Suspects, strongest first
1. **Codec = VP9 set in Settings** (all three reports). Automatic = H.264 on this tablet, which usually has more bits at 720p. Cost to test: one setting.
2. **TextureView -> SurfaceView in 1.2.0** - the only pixel-path change since 1.1.2. Cost to test: one setting (Compatible video picture ON).
3. **Adaptive up to 1080p (before 1.0.0) -> pinned 720p**: 1080p H.264 (3x the data, downscaled 0.53x on this panel) is the likeliest "extremely crisp" look; the user says resolution is not the cause, so test 1 and 2 first.
4. Minor: ranking by peak bitrate, 60 fps preference, a tint/picture mode on the tablet.

## 5. Test protocol (existing switches only, 10 minutes, same video, paused on the same frame, full screen landscape)
| Run | Settings | If this one looks best, the cause is |
|---|---|---|
| A | as now (720p, VP9, Compatible OFF) | baseline |
| B | Video codec = H.264 | the codec |
| C | B + Compatible video picture ON (next video page) | the picture path |
| D | quality 1080p, codec H.264 | bits per screen pixel (resolution) |
The Screenshot button copies the frame off the surface at the video's own size (PixelCopy / `getBitmap`, `AndroidPlayer.screenshot`, not verified to be the raw decoder output on this chip): if A's and C's screenshots look alike but the screen looks different, the difference is probably the display path (scaler / colour conversion), not the decode.

## 6. Open (needs the user's go-ahead, nothing built as of d010547)
- Rank formats by `averageBitrate` and add "Prefer sharper (more data)" = H.264 at the highest size the hardware takes.
- A GL sharpening pass through Media3 `setVideoEffects` (forces the GPU path; cost on Mali-G52 unmeasured).
- Put codec + average kbit/s + bits per screen pixel + surface kind in the Performance test report.

## 7. Result (the user's own A/B test on the tablet, 2026-12-04) and what 1.8.0 (M11) did with it
The user switched **Compatible video picture** (TextureView) on and said it is **"significantly more crisp than SurfaceView, even on the same videos"**. So suspect 2 of section 4 is confirmed by eye
(one person, one tablet, no pixel measurement). Codec, bitrate and resolution were the same in both runs, and a hardware and a software decoder give the same pixels (section 3 B2), so the difference is the path
after the decoder: a SurfaceView's buffer is scaled by the display hardware (HWC overlay), a TextureView's is sampled and drawn by the GPU, which scales it with its own filter.
(Not measured: which scaler setting makes the overlay path soft; the developer option "Disable HW overlays" would show it, system-wide and at a power cost.)

Cost of the sharper path (from the 1.5.0 report, video page, not full screen): the window drew 1714 frames against about 110, 41 % of its frames took over 33 ms, the average clock was about 1526 MHz against about 1050,
and video frames were still dropped 0.0 %. That is why 1.2.0 made the SurfaceView the default; the user prefers the picture.

**1.8.0 changes:** `Settings.textureSurface` and `AndroidPlayer.textureSurface` default **true** (Settings label **Sharper video picture**; off = the old SurfaceView, "lighter"); an install whose file has no key gets it
(the old default `false` was never written); `View()` re-runs `update` only when `playing` changes (it used to run twice a second); the Performance test measures the stored picture in its normal parts and the other one in one part.
Android 14+ stays on a SurfaceView (no choice there, and not this tablet).

## 8. Kestrel browser (tjshea90/Browser, read only, nothing changed there)
- **Web pages (YouTube in GeckoView)**: Gecko draws each film frame as a SurfaceTexture image through its own compositor (`research/VIDEO_ACCELERATION.md`: "Gecko on Android draws each film frame as a SurfaceTexture image ...
  no overlay path"). That is already the GPU-sampled kind of path, the one the user found sharper, so there is no SurfaceView to swap. GeckoView's own `BACKEND_TEXTURE_VIEW` switches the whole page surface and
  Kestrel's research rejects it ("slower, still synchronous"); the finding here does not change that. Whether Gecko's film looks as crisp as YT Lite's TextureView is **not known**: judge it by eye on the same video.
- **Kestrel's own player** (`NativePlayerActivity`, `InlinePlayer`, for films that have a plain address): both put Media3 on a **SurfaceView** (`setVideoSurfaceView(surface)`), the soft path on this tablet. This is where
  the finding applies: an opt-in (then default-on if the user agrees by eye) "sharper picture" switch that uses a `TextureView` with `setVideoTextureView`. Care: `InlinePlayer` uses the media-overlay z-order above Gecko's surface,
  which a TextureView does not need; the full-screen turn code (`FullscreenTurner`) resizes one surface and must be checked with a TextureView; the GPU cost shown in section 7 applies.
- Also from section 2: if Kestrel ever picks the stream itself (its rendition cap is 720p by design), 720p H.264 usually carries more bits than 720p VP9.
