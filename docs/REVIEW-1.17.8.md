# M32 (1.18.0): AI Hub merged report on 1.17.8 (fae605a), item by item

Each line: F-number, BUILT / SKIPPED, what was checked in the code, risk, cost. Filled in as the work goes.


Commits on `claude/aihub-access-check-e612ny` from `fae605a`: `404760c` plan, `412e85f` group A part 1, `ca215e3` group A rest, `ccfee91` group B, `97fe2f4` group C, `cc4db55` group D, `73201d8` group E (tests + one more F7 fix). Every change carries an `M32 Fnn` comment at the place it was made.

## Wishes
| W | Status | Built by |
|---|---|---|
| W1 (made for this tablet: API 29, 32-bit, small memory, no PiP/overlay dependence) | BUILT | F8, F17 (QuickJS off the main thread), F34, F43, F54 checks (apicheck 0 unreviewed; armeabi-v7a only, unchanged) |
| W2 (speed, battery, CPU, RAM) | BUILT | F17, F27-F36, plus F1, F5, F9, F31, F32 |
| W3 (UI and organisation) | FIRST SLICE | F37-F48, F52, F53. Left: a regrouping of the Settings categories; it needs the owner's choice of which rows move (no regrouping was proposed in a checkable form) |
| W4 (bugs, crashes, data loss, security) | BUILT | F1-F26 |

## Fix list
| F | Status | Commit | Note (where, what could break, cost) |
|---|---|---|---|
| F1 | BUILT | 412e85f | Store.kt JsonFile: `fromBackup` keeps a good .bak, `v === onDisk` skips an unchanged write, no `drop(1)`; test M32FixesTest |
| F2 | BUILT | 412e85f | Store.switchPerson all-or-nothing (`readFrom` first), off the main thread in AppState; remove off the main thread; tests: abort + round trip |
| F3 | BUILT | 412e85f | OfflineJvm.moveTo: no overwrite (`takenIn`), space check, `moving` guard, settings flushed, temp write test; MainActivity honours the permission result; test |
| F4 | BUILT | 412e85f | Premium.kt smartPass mutex, re-read settings after the wait, merge ids; manual save takes the id from Smart; AutoSave re-reads |
| F5 | BUILT | 412e85f | cancel keeps an indexed folder, flushNow result toasted, remove captures the folder, .part edge cases, part name with track/drc, pickAudio same container, id guard; test pickAudio |
| F6 | BUILT | 412e85f | MuxIndex.restore puts `x.bak` back; test |
| F7 | BUILT | 412e85f + 73201d8 | Vault delete result + lock; Account.store/sawPremium generation check; retry encrypt once before deleting the key; 73201d8: a vault write that lands AFTER the patience ran out and after a sign-out is now deleted (found while writing the test; the test fails without it) |
| F8 | BUILT | 412e85f | Platform.appOnScreen; a late stream does not autoplay off screen (video, Shorts). Not tested on a device |
| F9 | BUILT | 412e85f | AndroidPlayer: lastPos per video, `intent` for pause during recovery, `lastErr` shown after the last try. Not tested on a device |
| F10 | BUILT | 412e85f | `feedAfter` + implicit queue honours Autoplay Off and gets the countdown; test |
| F11 | BUILT | 412e85f | Playback.openVideo pauses the old video (not songs) |
| F12 | BUILT | 412e85f | chapter sleep timer waits on player state, bound to its video (no 400 ms poll) |
| F13 | BUILT | 412e85f + 73201d8 | `shuffledFrom` keeps duplicates; `queueGen` stops a stale radio; test |
| F14 | BUILT | 412e85f | speedFor honours the switch |
| F15 | BUILT | 412e85f | sheet shows `codecNow()`, Auto clears an override |
| F16 | BUILT | 412e85f | strike kept until GlPicture drew a first picture. Not tested against the Mali driver |
| F17 | BUILT | ca215e3 | QuickSolver: create, setup, evaluate and close on its own 24 MB-stack thread. Not tested on the tablet |
| F18 | BUILT | 412e85f | Cipher: checked only after success, retry in 5 min; test CipherTest |
| F19 | BUILT | 412e85f | Music.albumSongsFirst `distinctBy { it.id }` (no separate test: private, network-driven, and the change is one stdlib call) |
| F20 | BUILT | ca215e3 | CastChannel atomic close, socket closed on a failed handshake, timeout -> IOException. Not tested against a TV; no unit test: the channel opens a TLS socket in its constructor |
| F21 | BUILT | ca215e3 | Cast connect/watch jobs split; a saved file is cast from YouTube online. Not tested against a TV |
| F22 | BUILT | ca215e3 | CastServer: 64 header lines / 64 KB |
| F23 | BUILT | ca215e3 | Storyboard overflow refused; test |
| F24 | BUILT | ca215e3 | cancellation rethrown in Feed/pool/home/link resolving; `shown()` quiet first |
| F25 | BUILT | ca215e3 | notifications marked read only once shown |
| F26 | BUILT | 412e85f | profile import capped at 8 MB (8 KB loop, no readNBytes); export written on IO |
| F27 | BUILT | ccfee91 | one `AutoLoad` helper (no self-cancelling key) |
| F28 | BUILT | 412e85f | Music/Lyrics tree walks on Dispatchers.Default, caches on the caller's thread |
| F29 | BUILT | 412e85f | one 64 KB copy buffer per thread (ThreadLocal) |
| F30 | BUILT | ccfee91 | Transcript list remembered; 4 s after a manual scroll it does not follow |
| F31 | BUILT | ca215e3 | bell collects `Feed.revision` (no 3-minute loop); one shared Semaphore(8) |
| F32 | BUILT | ca215e3 | Feed.cache/impressions/slowPools/Lengths bounded and trimmed on memory pressure |
| F33 | BUILT | ccfee91 | Home id HashSet, 500-item cap |
| F34 | BUILT | ccfee91 | store warmed on a daemon thread (AppState not) |
| F35 | BUILT | ccfee91 | screenshot bitmap recycled after the PNG is written |
| F36 | BUILT | 412e85f | per-download progress throttle |
| F37 | BUILT | 97fe2f4 | Subscriptions: skeleton, error with retry, empty text, group filters, reload key |
| F38 | BUILT | 97fe2f4 | channel tab error with Try again |
| F39 | BUILT | 97fe2f4 | Home footer Try again |
| F40 | BUILT | ccfee91 | comments Try again instead of an endless spinner |
| F41 | BUILT | 97fe2f4 | playlist search stays while a query is active |
| F42 | BUILT | 97fe2f4 | Shorts-only results show the shelf; filtered-empty text |
| F43 | BUILT | 97fe2f4 | Choice value box 2 lines / 200 dp; Disclaimer not clickable; search keywords. Not seen on a screen |
| F44 | BUILT | 97fe2f4 | Hide thumbnails on the Shorts and wide shelves |
| F45 | BUILT | 97fe2f4 | full-screen Transcript leaves full screen and opens the panel |
| F46 | BUILT | 412e85f/ca215e3 | SearchScreen `resolving` spinner, "That didn't open - searching instead" |
| F47 | BUILT | 97fe2f4 | Liked songs header ellipsis. Not seen on a screen |
| F48 | BUILT | 97fe2f4 | "Checking for YouTube fixes" toast |
| F49 | BUILT | 412e85f | Lyrics.lookup found/failed; failure not cached, Try again |
| F50 | BUILT | 412e85f | clearMusicSession on clear history and person switch |
| F51 | BUILT | ccfee91 + cc4db55 | Pager.loadAll (1000 save / 300 play), bulk addToPlaylist, cancellable import |
| F52 | BUILT | cc4db55 | Settings -> Quality -> "Download quality" (offlineHeight); in the release dex |
| F53 | BUILT | cc4db55 | Downloads: "Saved automatically from channels" with Open / Stop; the section is hidden while no channel saves by itself (so its empty text is not shown) |
| F54 | BUILT | 73201d8 | 11 new tests (M32FixesTest 9, CipherTest 1, AccountTest 2 = 12 cases); not built: a Cast timeout test (TLS socket in the constructor) and a music-merge test (private, network); run: 340 tests / 1 skipped / 0 failed, assembleDebug, assembleRelease, lintRelease 0 errors / 66 warnings, apicheck 235 refs / 0 unreviewed, dex strings for the new labels, APK 8,065,674 B (+32,768 B over 1.17.8). `vps emu perf` on goarm: no such tool in this container, not run |
