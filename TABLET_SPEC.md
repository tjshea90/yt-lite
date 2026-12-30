# Target device spec: Alps 711 (MT8168, Android 10 Go)

Audience: AI agents building or optimizing Android apps for this one physical tablet.
Sources: on-device system report (2026-12-01), Device Info app export, Settings and Device Info screenshots, and a Spec Probe app report (all 2026-12-30). Values marked "live" can change; read them at runtime.

**Evidence tags**
- `[M]` measured on the tablet
- `[U]` stated by the owner
- `[D]` derived from measured values or AOSP behavior; not directly observed
- `[P]` public documentation or public chip specs; not measured on this unit

---

## 1. Hard constraints (read first)

1. **32-bit only.** Native code must include `armeabi-v7a`. `arm64-v8a` libraries cannot load. `[M]`
2. **API 29 exactly.** Guard or avoid every API above 29. Use `minSdk` 29 or lower. `[M]`
3. **Low-RAM Go device.** `isLowRamDevice()` is true; Java heap limit is 128 MB (256 MB with `largeHeap`, which should not be used). `[M]`
4. **No overlays.** `SYSTEM_ALERT_WINDOW` cannot be granted; `Settings.canDrawOverlays()` is always false. `[M]`
5. **No notification listeners.** `NotificationListenerService` cannot be granted access or bound. `[P]`
6. **No Google Play services in the system image.** Do not depend on FCM, Play Integrity, Play Billing, Fused Location from GMS, unbundled ML Kit, or downloadable fonts. `[M]`
7. **Portrait is a compact-width layout.** 564 dp wide, so `sw600dp` resources never apply. `[M]`
8. **Font scale is 1.2.** Text must reflow at 1.2 and survive 1.3. `[M]`
9. **Storage is about 90% full (live).** Keep APKs, caches and databases small and bounded. `[M]`
10. **Animator scales may be 0 (live).** Never gate logic on animation duration. `[M]`
11. **Accessibility services are always running.** Frequent UI content changes cost extra CPU system-wide. `[M]`
12. **Not rooted, bootloader locked.** Privileged features need `adb` grants or an accessibility service. `[M]`
13. **The display runs at 65.3 Hz, not 60.** The frame budget is 15.3 ms. Never hard-code 16.67 ms. `[M]`
14. **One rear 2 MP camera: fixed focus, no flash.** No front camera, NFC or cellular. `[M]`
15. **WebView is Chromium 74, from 2019.** Modern JS and CSS fail in it. Build web content for `chrome74` (section 11). `[M]`
16. **Only the accelerometer sends data.** Gyroscope, compass, light, proximity and every fused sensor were silent in a live test. `[M]`
17. **`hasSystemFeature()` is wrong on this tablet.** It claims a front camera, gyroscope, compass, light and proximity sensors. Confirm real hardware before showing a feature. `[M]`
18. **Do not use Vulkan.** No Vulkan hardware feature is declared. Use OpenGL ES. `[M]`

---

## 2. Device identity

| Field | Value |
|---|---|
| Description | "Secure" generic Alps 711 tablet, modified Android 10 Go `[U]` |
| `Build.MANUFACTURER` / `BRAND` | `alps` / `alps` |
| `Build.MODEL` | `711` |
| `Build.DEVICE` / `BOARD` | `tb8168p1_bsp` |
| `Build.PRODUCT` | `vnd_tb8168p1_bsp` |
| `Build.HARDWARE` | `mt8168` |
| `Build.ID` | `QP1A.190711.020` |
| `Build.DISPLAY` | `sys_mssi_t_32_ago-user.2024070111 release-keys` |
| `Build.VERSION.INCREMENTAL` | `1719850017` |
| `Build.TYPE` / `TAGS` | `user` / `release-keys` |
| Fingerprint (build, vendor, odm, boot) | `alps/vnd_tb8168p1_bsp/tb8168p1_bsp:10/QP1A.190711.020/1719850017:user/release-keys` |
| Fingerprint (system, product) | `alps/sys_mssi_t_32_ago/mssi_t_32_ago:10/QP1A.190711.020/1719850017:user/release-keys` |
| Build date | 2024-07-01 |
| Default locale | `en-US` |

To special-case this tablet: `Build.DEVICE == "tb8168p1_bsp" && Build.MODEL == "711"`. Prefer capability checks (`isLowRamDevice`, `SDK_INT`) where possible.

---

## 3. CPU and GPU

| Item | Value |
|---|---|
| SoC | MediaTek MT8168B `[M]` |
| CPU | 4x Cortex-A53, 12 nm `[P]`; 4 cores online `[M]` |
| Clock range | 850 to 2001 MHz on all four cores `[M]`; public MT8168B data gives the same range `[P]`. All four seen at 2001 MHz at once (live) `[M]` |
| Clock steps | 850, 918, 987, 1056, 1125, 1216, 1308, 1400, 1466, 1533, 1633, 1700, 1767, 1834, 1917, 2001 MHz `[M]` |
| Clock domain | One shared by all four cores, so one busy thread raises the clock and power use of all four `[M]`/`[D]` |
| Instruction extensions | NEON, VFPv4, integer divide, CRC32, AES, PMULL, SHA-1, SHA-2 `[M]`. AES-GCM and TLS are hardware-assisted `[D]` |
| Governor | `schedutil`; clocks rise only under load `[M]` |
| Core layout | All four cores are the same small type. No big cores for heavy threads `[P]` |
| CPU report | `ARMv7 Processor rev 4 (v7l)`; kernel is 32-bit too (`armv7l`) `[M]` |
| ABI list | `armeabi-v7a, armeabi`; 64-bit list is empty `[M]` |
| Speed reference | Geekbench 6 about 188 single-core, 520 multi-core for the MT8168 `[P]`. Those are 64-bit runs, so expect less here `[D]` |
| GPU | ARM Mali-G52, **1 shader core**, 3 execution engines, Bifrost 7.4 `[M]`; up to 800 MHz `[P]` |
| GPU throughput per clock | 24 FP32 multiply-adds, 2 texels, 2 pixels `[M]` |
| GPU L2 cache / bus | 128 KB / 128-bit `[M]` |
| OpenGL ES | 3.2 with the Android Extension Pack; max texture 8192, MSAA up to 16x `[M]` |
| Vulkan | No `android.hardware.vulkan.*` feature declared `[M]`. Treat as unavailable |
| GPU driver | `v1.r20p0-01rel0`, an old release that will not be updated `[M]`/`[D]` |
| Video hardware | H.264, HEVC and VP9 up to 1080p at 30 fps `[M]`. Details in section 7 |

- **Ignore the GPU name string.** `GL_RENDERER` says `Mali-G52 MC2`, but the kernel driver reports one core (mask `0x1`). Do not pick quality settings from the name.
- **GPU budget:** this is the smallest G52 configuration. Keep overdraw low, avoid full-screen blur and multi-pass effects, and use 4x MSAA at most. `[D]`
- **Custom rendering:** target OpenGL ES 3.0 to 3.2. One app reported "Vulkan 1.1", but that is probably only the Android loader's version, not a working driver. `[D]`
- **Textures:** ASTC (LDR and HDR) and ETC2 are supported. Prefer ASTC. `[M]`

---

## 4. Memory

| Item | Value |
|---|---|
| Total RAM visible to Android | 2,001,520 kB (1.91 GiB) `[M]` |
| Available with normal apps open | about 955 to 1,079 MiB (live) `[M]` |
| Low-memory threshold | 144 MiB available; the system reports low memory below this `[M]` |
| Truly free | about 94 MiB (live) `[M]` |
| Swap | 1,759 MiB of zram; 40 to 226 MiB used (live) `[M]` |
| `memoryClass` / `largeMemoryClass` | 128 MB / 256 MB `[M]` |
| `ro.config.low_ram` | `true` `[M]` |
| Platform maximum DRAM setting | 4 GiB; this is not the installed amount `[M]` |

**System baseline (PSS, live)** `[M]`

| Process | PSS |
|---|---|
| `system` | 91 MB |
| Settings, when open | 61 MB |
| SystemUI | 59 MB, plus a second `:ui` process |
| Stock launcher, fresh | 25 MB |
| Stock launcher, after long use | 183 MB seen; it leaks and stays bound by SystemUI |

Notes:
- Cached background processes compete for about 1 GB. Expect to be killed in the background; save state early.
- On API 26+, bitmap pixels live in native memory. They do not count toward the 128 MB Java limit but do raise PSS and kill risk. `[P]`
- One full-screen ARGB_8888 bitmap (600x1024) is 2.34 MiB. `[D]`

---

## 5. Storage

| Item | Value |
|---|---|
| Type | eMMC, 32 GB nominal (29.8 GiB) `[M]` |
| `/data` size | 27.7 GiB on `/dev/block/mmcblk0p34` `[M]` |
| `/data` free | 3.1 GiB, 89% used on 2026-12-30; 1.3 GiB, 96% used on 2026-12-01 (live) `[M]` |
| Memory card | None inserted (live); adoptable storage is supported `[M]` |
| System partition | 0.57 GiB, 100% used. Normal, because it is read-only `[M]` |
| Encryption | None (`ro.crypto.state=unencrypted`) `[M]` |

Notes:
- Nearly full eMMC writes slowly. Batch writes, use SQLite WAL, avoid `fsync` storms, keep all disk I/O off the main thread. `[D]`
- App data is not encrypted at rest. Protect tokens and secrets with Android Keystore keys, which are hardware-backed here. `[M]`
- With no file-based encryption, credential storage is readable before the first unlock after boot. `[D]`

---

## 6. Display and layout

| Item | Value |
|---|---|
| Panel | 600x1024 px, natural portrait `[M]` |
| Density | 170 dpi, scale 1.0625; no override active `[M]` |
| Physical size | 7.2 in diagonal, 165 ppi `[M]`; about 8.8 x 16.0 cm `[D]` |
| App area, portrait | 600x973 px `[M]` = 564x915 dp `[M]` |
| Status bar | 26 px = 24 dp `[M]` |
| Navigation bar | 51 px = 48 dp, three buttons: Back, Home, Recents `[M]` |
| Space between the bars, portrait | 600x947 px `[M]` = 564x891 dp `[M]` |
| Hardware Back/Home keys | None `[D]` |
| Display cutout | None enabled `[M]` |
| Font scale | 1.2, so 1 sp = 1.275 px `[M]` |
| Auto-rotate | Off, used in portrait (live) `[M]` |
| Refresh rate | 65.32 Hz, one fixed mode; 15.3 ms per frame `[M]` |
| Panel mounting | Probably rotated 270 degrees inside the case (`primary_display_orientation=3`), so the system rotates each frame to portrait `[D]` |
| HDR, wide color | Not supported `[M]` |
| Screen timeout | 60 s (live) `[M]` |
| Brightness | Manual mode (live) `[M]` |

**What this means for layout** (portrait `[M]`, landscape `[D]`)

| Check | Portrait | Landscape |
|---|---|---|
| Width class | Compact (564 dp) | Expanded (about 915 to 963 dp) |
| Height class | Expanded (about 915 to 963 dp) | Medium (564 dp or less) |
| `sw600dp` resources | Not used | Not used |
| `layout-large` / `SCREENLAYOUT_SIZE_LARGE` | Matches | Matches |

- "Is this a tablet?" checks disagree: `sw600dp` says no, `SCREENLAYOUT_SIZE_LARGE` says yes. Decide from the current window width instead.
- In landscape, AOSP moves the three-button bar to the side on displays under 600 dp. Handle left and right insets.
- With text at 1.2x, text-heavy rows have the room of a screen about 470 dp wide.
- Android picks `mdpi` resources here, scaled 1.0625x. `[M]` Supply `mdpi` or vector assets; `xxhdpi`-only images waste memory and decode time.
- Decode images to the displayed size, never larger than 600 px wide in portrait.
- Read the real rate from `Display.getRefreshRate()` and drive animation and game loops from frame time. 30 and 60 fps video will not divide evenly into 65.3 Hz.
- Hold `FLAG_KEEP_SCREEN_ON` only on screens that need it (video, reading, navigation); otherwise the screen sleeps after 60 s.
- `Configuration` reads `w564dp h891dp sw564dp`. The height excludes both bars. `[M]`

---

## 7. Input, sensors, radios, media

| Area | Details |
|---|---|
| Touch | `mtk-tpd` on `/dev/input/event2` `[M]` |
| Keys | `mtk-kpd` on `/dev/input/event1`: Power, Volume Up, Volume Down only `[M]` |
| Headset detection | `ACCDET` on `/dev/input/event0`, implying a wired headset jack `[M]`/`[D]` |
| **Working sensor** | Accelerometer only: 60 events in 3 s, range 39.2 m/s², up to 100 Hz `[M]` |
| **Silent sensors** | Gyroscope, magnetometer, light, proximity: listed by Android, but sent nothing in a 3 s live test `[M]` |
| **Silent fused sensors** | Rotation vector, game and geomagnetic rotation vector, gravity, linear acceleration, orientation. They depend on the silent sensors `[M]`/`[D]` |
| Sensors not listed | Barometer, step counter, step detector, significant motion, temperature `[M]` |
| Camera | One rear camera, 2 MP. Fixed focus, no flash, `LIMITED` level, 4x digital zoom `[M]` |
| Camera output | Photo, preview and video up to 1600x1200; also 1280x720 and 640x480; 5 to 30 fps `[M]` |
| Camera sensor orientation | **270 degrees**, unusual for a rear camera (most are 90) `[M]` |
| Microphone | Yes, mono or stereo capture, 8 to 48 kHz `[M]` |
| Speaker | 44.1 or 48 kHz stereo stream; 15 media volume steps `[M]` |
| Audio latency | Native 48 kHz, 1024-frame buffer (21 ms). Low-latency audio not declared `[M]` |
| Wi-Fi | 2.4 and 5 GHz, Wi-Fi Direct `[M]`; chip supports Wi-Fi 5 (802.11ac) `[P]` |
| Wi-Fi link seen | 78 Mbps on 2.4 GHz (live) `[M]` |
| Bluetooth | Classic and LE. LE 2M PHY, Coded PHY (long range), extended and periodic advertising, multiple advertisements, offloaded filtering and scan batching `[M]` |
| USB | Host (OTG) and accessory modes supported `[M]` |
| Location | GPS only; no network location provider `[M]`. Expect slow or no fix indoors `[D]` |
| FM radio | FM tuner input and system app present `[M]`; reception not tested, and usually needs wired headphones as the antenna `[D]` |
| Touch points | Five or more at once `[M]` |
| NFC, ultra-wideband | Not supported `[M]` |
| Fingerprint, face unlock | Not declared `[M]` |
| Cellular | None. No baseband, telephony feature not declared `[M]` |
| Battery | Li-ion, health good. Maker's profile says 3,900 mAh, but the charge counter implies 7,400 mAh `[M]`. Trust neither; use the percentage only |
| Vendor media flags | FLV playback; BesLoudness audio enhancement `[M]` |

- **Motion:** build on the accelerometer alone. Tilt, shake and screen rotation work, and steps can be estimated in software. Compass, gyro control and AR do not work. `[D]`
- **Sensor checks:** a non-null `getDefaultSensor()` proves nothing here. Register the listener, and if no event arrives in about 1 s, hide the feature or fall back.
- **No auto-brightness or ear and pocket detection.** They need the silent light and proximity sensors. `[D]`
- **Camera preview:** read `SENSOR_ORIENTATION` and never hard-code 90, or the picture will be upside down. CameraX does this for you. `[D]`
- **Scanning:** with fixed focus, 2 MP and no torch, use large codes, good light and some distance. Skip autofocus and torch controls. `[M]`/`[D]`
- **Front camera:** list real cameras with `getCameraIdList()`. The front-camera feature flag is wrong.
- BLE scanning on Android 10 needs location permission and location switched on. `[P]`
- Declare optional hardware with `<uses-feature android:required="false">`, then confirm it at runtime as above.
- **Audio effects available** `[M]`: Loudness Enhancer, Dynamics Processing, Equalizer, Bass Boost, Virtualizer, reverbs, Visualizer, echo canceller. No noise suppressor or automatic gain control.
- BesLoudness may alter speaker output. Audio-effect apps should test on the real speaker. `[D]`

**Video codecs** `[M]` (limits as declared by the device)

| Format | Hardware decode | Hardware encode | Software only |
|---|---|---|---|
| H.264 (AVC) | 2048x1088, High profile, level 4.2, 62 Mbps; 1080p60, 720p120 | 1080p30, 720p60, High profile | Decode 720p at 11 to 25 fps; encode 480p |
| HEVC (H.265) | 2048x1088, Main (8-bit) only, level 4.1, 30 Mbps; 1080p60 | 720p at 30 to 55 fps | Decode 720p at 23 to 51 fps |
| VP9 | 2048x1088, profile 0 (8-bit) only; 1080p30, 720p60 | None | Decode up to 720p30 |
| VP8 | 2048x1088; 1080p at 23 to 79 fps | None | Decode 720p at 20 to 43 fps; encode 720p at 11 to 25 fps |
| **AV1** | **None** | None | **Decode 640x480 at most** |
| MPEG-2, WMV/VC-1, Xvid | 1080p class | None | None |
| MPEG-4 Part 2 | 896x896, so 480p30 | 176x144 only | Encode 176x144 |
| H.263 | 720x576 | 176x144 only | Decode 352x288 |
| HEIC images | Yes | None | None |
| Dolby Vision, VVC | None | None | None |

| Audio | Formats |
|---|---|
| Decode and encode | AAC, Opus, FLAC, AMR-NB, AMR-WB |
| Decode only | MP3, Vorbis, ALAC, APE, MP2, GSM, ADPCM (MS and DVI/IMA), G.711 (A-law and mu-law), PCM |
| Not available | Dolby AC-3 and E-AC-3, DTS. Pick an AAC or Opus track, or bundle a decoder |

- **Playback order:** H.264, HEVC or VP9 at 480p to 720p. The panel is 600x1024, so 1080p adds load with no visible gain. `[D]`
- **Safe ceiling:** the device's own performance rating for its hardware decoders is 1080p at 30 fps. For 60 fps video, choose 720p.
- **Exclude AV1** in track selection and web players. The stock decoder rejects even 854x480. `[M]`
- **Exclude 10-bit and HDR** streams (HEVC Main10, VP9 profile 2). Hardware is 8-bit only and the screen has no HDR. `[M]`
- **Recording and transcoding:** use the H.264 hardware encoder, 720p30 by default. The HEVC encoder accepts 1280x720 but rejects 1920x1080 and 854x480, probably because it needs sizes in multiples of 16. `[M]`/`[D]`
- Up to 8 hardware codec instances can be declared, but memory runs out first. Use one video at a time and release codecs in `onStop()`. `[D]`
- Audio decoders named `OMX.MTK.AUDIO.*` are labelled "hardware" but probably run on the CPU, so assume no power saving. `[D]`
- Let `MediaCodecList` choose the decoder, so vendor hardware is used before software.

---

## 8. OS build and security state

| Item | Value |
|---|---|
| Android | 10, API 29, Go edition, 32-bit system image (`mssi_t_32_ago`) `[M]` |
| Security patch | 2021-07-05 `[M]` |
| First API level | 29 `[M]` |
| Kernel | 4.14.141 `[M]` |
| MediaTek base | `alps-mp-q0.mp3-V4.160` `[M]` |
| Custom ROM | None detected (no LineageOS properties) `[M]` |
| Treble | Supported `[M]` |
| Seamless (A/B) updates | Not supported `[M]` |
| Root | No root management app detected `[M]` |
| Bootloader | Locked (`ro.boot.flash.locked=1`) `[M]` |
| Verified boot / dm-verity | `green` / `enforcing` `[M]` |
| Users | One maximum. No multi-user, no managed profiles `[M]` |
| Device admin | Supported `[M]` |
| Not declared `[M]` | Freeform windows, picture-in-picture, app widgets, voice recognizers, telephony, NFC, Vulkan, low-latency audio |
| Declared but false `[M]` | Front camera; gyroscope, compass, light and proximity send no data |
| Pinned home shortcuts | Not supported `[M]` |
| Keystore | Hardware-backed keys work `[M]` |
| ADB | USB debugging is switched on and off (live): on 2026-12-01, off 2026-12-30. No TCP port open `[M]` |

**Privileged access without root**
- These were granted to a sideloaded app on this tablet: `WRITE_SECURE_SETTINGS`, `DUMP`, `PACKAGE_USAGE_STATS`, `CHANGE_CONFIGURATION`. `[M]`
- Android 10 has no built-in wireless debugging. A helper started from `adb shell` dies at reboot and must be started again over USB. `[P]`
- USB debugging must be turned on before any `adb` command in this file will work.
- SELinux denies an app (`untrusted_app_27`) connecting to a Unix socket owned by the `shell` domain. Use another channel for shell helpers. `[M]`
- Android refuses `dumpsys meminfo` of other apps to a normal app. `[M]`

---

## 9. Platform limits

**Off by default on Go edition** `[P]`
- Drawing over other apps, picture-in-picture, split screen, multi-display
- Live wallpapers, launcher shortcuts, VR mode
- Large images in widgets and notifications (`RemoteViews` image size is reduced)

Confirmed on this tablet: overlays and pinned shortcuts are refused, and picture-in-picture is not declared. Live wallpaper is declared. App widgets are not declared, so test one on the owner's home screen before building on them. `[M]`

Give every one of these a plain fallback. An accessibility service's `TYPE_ACCESSIBILITY_OVERLAY` window is the only practical overlay route, and only for apps with a real accessibility purpose.

**Android 10 rules that affect all apps** `[P]`
- Background activity starts are blocked. Use a notification.
- TLS 1.3 is on by default; SHA-1 certificates are rejected.
- Restricted non-SDK interfaces may fail.

**Extra rules when targeting API 29 or higher** `[P]`
- Scoped storage applies (`requestLegacyExternalStorage` opts out on Android 10).
- Apps cannot toggle Wi-Fi with `setWifiEnabled()`; use the Wi-Fi settings panel.
- Apps cannot execute binaries from their writable home directory.
- Full-screen intents need `USE_FULL_SCREEN_INTENT`.

**Missing because API is above 29:** dynamic color, `RenderEffect` blur, platform splash screen, predictive back, IME inset animations, `ApplicationExitInfo`, expedited jobs, runtime notification permission, exact-alarm permission. Use AndroidX compat versions or skip.

---

## 10. Runtime, background work, power

**ART compilation** `[M]`
- `pm.dexopt.install=speed-profile`, `bg-dexopt=speed-profile`, `first-boot=quicken`, `inactive=verify`. Compiler target is `cortex-a53`.
- Apps unused for 10 days can lose their compiled code when storage is low, so the next start is slower.
- Sideloaded apps start only partly compiled. Ship a baseline profile with `androidx.profileinstaller`.
- To force compile after install: `adb shell cmd package compile -m speed-profile -f <pkg>`.

**Background limits**
- MediaTek **DuraSpeed** (`com.mediatek.duraspeed`) is installed but switched **off** (`setting.duraspeed.enabled=0`) `[M]`. If background work stops unexpectedly, check that it is still off.
- Doze timing `[M]`: light idle after 3 min inactive (plus 3 min pre-idle), light idle windows 5 to 15 min, deep idle after 30 min inactive.
- With no FCM, use WorkManager with batched network work. Use a foreground service only for user-visible ongoing work. `[D]`
- Battery saver is switched on and off often on this tablet. Handle `ACTION_POWER_SAVE_MODE_CHANGED`. `[M]`

---

## 11. System software

**System package facts** `[M]`
- 138 system packages, 35 of them theme, cutout or navigation overlays, all inactive.
- No `com.google.*` package is in the system image, and the Device Info app could not read a Google Play services version.
- WebView is the AOSP `com.android.webview`, Chromium 74.0.3729.186, and the only provider installed. See the WebView section below.
- Disabled: `com.android.nfc`, `com.android.gallery3d`, FBReader.
- Present and useful: DocumentsUI (file picker), AOSP browser, PermissionController, System Tracing (`com.android.traceur`).
- No stock calendar, email or Play Store app. Always handle "no app can open this".
- MediaTek and OEM extras: Camera, EngineerMode, YGPS, DataProtection, CallRecorder, CapCtrl, SimProcessor, `com.debug.loggerui`, `bnd.com`.

**WebView: Chromium 74.0.3729.186** `[M]`

It is a system app with no Google Play to update it, so treat 74 as permanent `[D]`. Support below is from MDN compatibility data `[P]`.

| Area | Works in 74 | Missing in 74 (version that added it) |
|---|---|---|
| JS syntax | Modules, dynamic `import()`, async generators, public and private class fields, BigInt | `?.` and `??` (80), `??=` (85), private methods (84), static blocks (94), top-level `await` (89) |
| JS built-ins | `globalThis`, `Array.flat`, `Object.fromEntries`, `String.matchAll` | `Promise.allSettled` (76), `Promise.any` and `String.replaceAll` (85), `WeakRef` (84), `Array.at` (92), `Object.hasOwn` (93) |
| Web APIs | Service workers, `ResizeObserver`, `IntersectionObserver`, async clipboard | `Blob.text()` (76), `replaceChildren` (86), `structuredClone` (98), `AbortSignal.timeout` (103), view transitions (111) |
| CSS layout | Grid with `gap`, sticky position, custom properties | `gap` in flexbox (84), `aspect-ratio` (88), `inset` (87), `min()`/`max()`/`clamp()` (79), container queries (105), `dvh`/`svh` units (108) |
| CSS other | `prefers-reduced-motion` | `prefers-color-scheme` and `backdrop-filter` (76), `:is()`/`:where()` (88), `:focus-visible` (86), `:has()` (105), `@layer` (99), nesting (112), `color-mix()` (111) |
| HTML | `<dialog>` | `loading="lazy"` on images (77) |

- `?.` and `??` are syntax errors here: one of them stops the whole script from loading.
- Set the build target to `chrome74` in esbuild, Vite or Babel. That converts syntax only; add polyfills for missing built-ins.
- Build tools do not fix flexbox `gap`. Use margins or CSS grid.
- `prefers-color-scheme` never matches. Pass the theme into the page from native code.
- With `androidx.webkit`, check `WebViewFeature.isFeatureSupported()` before every optional call.
- The engine has years of unpatched security holes. Load only your own or trusted content, and keep sign-ins out of it. `[D]`
- The stock browser is built on WebView, so opening links there likely has the same limits. `[D]`
- Bundling GeckoView gives a modern engine at a high cost: a Gecko browser on this tablet measured 143 MB PSS for its main process plus 37 MB for one tab process. `[M]`
- Prefer native UI over WebView where practical.

**Key APK paths (for inspection or `adb pull`)** `[M]`

| Package | Path |
|---|---|
| Framework | `/system/framework/framework-res.apk`, `/system/framework/mediatek-res.apk` |
| Vendor overlay | `/vendor/overlay/FrameworkResOverlay/FrameworkResOverlay.apk` |
| SystemUI | `/product/priv-app/MtkSystemUI/MtkSystemUI.apk` |
| Settings | `/product/priv-app/MtkSettings/MtkSettings.apk` |
| Settings provider | `/system/priv-app/MtkSettingsProvider/MtkSettingsProvider.apk` |
| Stock launcher (Quickstep 10, Go recents) | `/product/priv-app/MtkLauncher3GoIconRecents/MtkLauncher3GoIconRecents.apk` |
| Package installer | `/system/priv-app/PackageInstaller/PackageInstaller.apk` |
| Permission controller | `/system/priv-app/PermissionController/PermissionController.apk` |
| DuraSpeed | `/product/priv-app/DuraSpeed/DuraSpeed.apk` |
| AOSP keyboard | `/product/app/LatinIME/LatinIME.apk` |

SystemUI, Settings and the launcher are MediaTek builds. AOSP source is a guide, not an exact match.

---

## 12. Owner's live setup that affects other apps

Treat all of this as changeable state `[M]`.

- **Home app:** the owner's own launcher. The stock launcher still provides Recents.
- **Keyboard:** `app.swoop.keyboard`. AOSP Latin and Gboard are also enabled.
- **Accessibility services on:** two, both the owner's own apps (their ids are left out of this public repository on purpose).
- **The custom launcher changes system state by mode and lock state:**
  - animator, transition and window scales switch between 1.0 and 0
  - pop-up (heads-up) notifications switch on and off
  - the VPN is turned off at screen-off, so connections drop
  - battery saver, Wi-Fi and Bluetooth icons change
- **Quick Settings tiles:** Wi-Fi, battery saver, one custom tile.
- **Reserved global settings keys, do not touch:** `tj_banners_original`, `tj_launcher_world`, `tj_radio_icons_original`.

---

## 13. Performance budgets and reference numbers

**Targets for any app on this tablet**

| Metric | Limit | Basis |
|---|---|---|
| Installed size | under 40 MB | Go guideline `[P]` |
| PSS | 90 MB or less (games 150 MB) | Go guideline `[P]` |
| Cold start | under 5 s | Go guideline `[P]`; aim far lower |
| Frame time | under 15.3 ms | 65.3 Hz panel `[M]` |

**Real measurements from one compiled, sideloaded app (the custom launcher)** `[M]`

| Metric | Value |
|---|---|
| PSS / RSS | 64 MB / 119 MB |
| Process fork to end of `Application.onCreate` | 218 ms (`onCreate` itself 42 ms) |
| Building one dense settings screen | 497 ms |
| Frame time p50 / p90 / p95 / p99 | 11 / 25 / 65 / 750 ms |
| Janky frames | 21.7% of 4,238 |
| Reading another app's accessibility tree | 22 to 78 ms average, about 800 ms worst |

Frames have little headroom here: the median is 11 ms of a 15.3 ms budget even in a tuned app.

**Optimization rules for this hardware**
- Enable R8 and resource shrinking. Keep dependencies few; each adds start time and memory.
- Do not use `largeHeap`. Size caches from `memoryClass` and clear them in `onTrimMemory()`.
- Limit CPU-heavy parallelism to 2 or 3 threads so the UI and render threads keep a core.
- Do the minimum in `Application.onCreate`; initialize everything else lazily.
- Avoid blur, large shadows, stacked transparency and full-screen redraws.
- Use lazy lists with stable keys and content types. Bound every list and cache.
- Avoid per-second or per-frame text changes over large areas; each one also wakes the accessibility services.
- Stream and parse large data off the main thread. Do not hold whole responses as strings.
- No polling, wake locks or services while off screen unless the user asked for them.

---

## 14. Testing

**Closest emulator setup** `[D]`: API 29 `x86` (32-bit) image, 4 cores, 2048 MB RAM, 600x1024 at 170 dpi, 128 MB VM heap, no front camera, `ro.config.low_ram=true` in the image's `build.prop`, font scale 1.2, three-button navigation. Its gyroscope, compass, light and proximity sensors work, unlike the tablet's, so motion features must be tested on the tablet. A PC runs it far faster than the MT8168, so use it for correctness and before/after comparison, not absolute speed. This image cannot be relied on to run `armeabi-v7a` libraries; add an `x86` build of native code for debug only.

**Test matrix:** portrait and landscape; font scale 1.2 and 1.3; animator scale 0 and 1; battery saver on; process killed in background and restored; no network and VPN dropping; nearly full storage; sensors that exist but never report.

**Measure on the tablet**

```sh
PKG=your.package
adb shell cmd package compile -m speed-profile -f $PKG
adb shell am force-stop $PKG
adb shell am start -W -n $PKG/.MainActivity
adb shell dumpsys meminfo $PKG
adb shell dumpsys gfxinfo $PKG
```

**Still unknown.** Do not guess these.

- True battery capacity: the two readings disagree.
- FM radio reception.
- Real GPU clock: 800 MHz is a public figure, not a measurement.
- Silent sensors: based on one 3-second test. Re-check in any sensor app before writing them off for good.

---

## 15. Settings screens reference

Use only for apps that open system Settings. Prefix every name with `android.settings.`

**Confirmed to open a screen** `[M]`
`SETTINGS`, `WIFI_SETTINGS`, `BLUETOOTH_SETTINGS`, `DISPLAY_SETTINGS`, `SOUND_SETTINGS`, `APPLICATION_SETTINGS`, `MANAGE_ALL_APPLICATIONS_SETTINGS`, `INTERNAL_STORAGE_SETTINGS`, `MEMORY_CARD_SETTINGS`, `BATTERY_SAVER_SETTINGS`, `DATE_SETTINGS`, `LOCALE_SETTINGS`, `ACCESSIBILITY_SETTINGS`, `CAPTIONING_SETTINGS`, `SECURITY_SETTINGS`, `PRIVACY_SETTINGS`, `DEVICE_INFO_SETTINGS`, `INPUT_METHOD_SETTINGS`, `HARD_KEYBOARD_SETTINGS`, `VOICE_INPUT_SETTINGS`, `NOTIFICATION_SETTINGS`, `ZEN_MODE_SETTINGS`, `WIRELESS_SETTINGS`, `AIRPLANE_MODE_SETTINGS`, `NFC_SETTINGS`, `ADD_ACCOUNT_SETTINGS`, `SYNC_SETTINGS`, `HOME_SETTINGS`

**Differs from what the name suggests** `[M]`
- `USER_SETTINGS`: nothing opens (single-user device).
- `BLUETOOTH_SETTINGS`: opens the Connected devices page.
- `AIRPLANE_MODE_SETTINGS` and `WIRELESS_SETTINGS`: open the Network page.
- `NFC_SETTINGS`: opens advanced connected-device options.
- `HOME_SETTINGS`: handled by PermissionController, not Settings.

**Declared by the Settings app, not individually tested** `[M]`
`APPLICATION_DETAILS_SETTINGS`, `APPLICATION_DEVELOPMENT_SETTINGS`, `APP_NOTIFICATION_SETTINGS`, `CHANNEL_NOTIFICATION_SETTINGS`, `APP_BATTERY_SETTINGS`, `APP_MEMORY_USAGE`, `APP_OPEN_BY_DEFAULT_SETTINGS`, `IGNORE_BATTERY_OPTIMIZATION_SETTINGS`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `BATTERY_SAVER_SCHEDULE_SETTINGS`, `USAGE_ACCESS_SETTINGS`, `MANAGE_UNKNOWN_APP_SOURCES`, `action.MANAGE_WRITE_SETTINGS`, `LOCATION_SOURCE_SETTINGS`, `LOCATION_SCANNING_SETTINGS`, `DATA_USAGE_SETTINGS`, `DATA_SAVER_SETTINGS`, `IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS`, `VPN_SETTINGS`, `WIFI_IP_SETTINGS`, `WIFI_SAVED_NETWORK_SETTINGS`, `WIFI_TETHER_SETTINGS`, `CAST_SETTINGS`, `NIGHT_DISPLAY_SETTINGS`, `DREAM_SETTINGS`, `TTS_SETTINGS`, `WEBVIEW_SETTINGS`, `USER_DICTIONARY_SETTINGS`, `INPUT_METHOD_SUBTYPE_SETTINGS`, `ACTION_PRINT_SETTINGS`, `REQUEST_SET_AUTOFILL_SERVICE`, `panel.action.INTERNET_CONNECTIVITY`, `panel.action.WIFI`, `panel.action.VOLUME`, `panel.action.NFC`

**Declared but blocked or ineffective on this device** `[P]`
`action.MANAGE_OVERLAY_PERMISSION`, `ACTION_NOTIFICATION_LISTENER_SETTINGS`, `PICTURE_IN_PICTURE_SETTINGS`, `VR_LISTENER_SETTINGS`

Of the Settings app's 260 activities, 205 are exported and can be started by component name (some may still need a permission); 55 are private and throw `SecurityException`. Always wrap launches in `try/catch` and fall back to `android.settings.SETTINGS`.

---

## 16. Public sources for `[P]` items

- Go edition limits: https://developer.android.com/guide/topics/androidgo
- Go size, memory and start targets: https://developer.android.com/docs/quality-guidelines/build-for-billions/device-capacity
- Android 10 changes for all apps: https://developer.android.com/about/versions/10/behavior-changes-all
- Android 10 changes for apps targeting 29+: https://developer.android.com/about/versions/10/behavior-changes-10
- Notification listener limit: https://developer.android.com/reference/android/service/notification/NotificationListenerService
- WebView feature support: https://github.com/mdn/browser-compat-data
- MT8168B exact variant (clock range, GPU units): https://devcheck.app/socs/mediatek/mt8168b
- MT8168 family specs: https://www.notebookcheck.net/MediaTek-MT8168-Processor-Benchmarks-and-Specs.483534.0.html
- MT8168 Geekbench 6: https://www.cpu-monkey.com/en/cpu-mediatek_mt8168
