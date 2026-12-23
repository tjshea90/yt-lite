# M34 (1.20.0): AI Hub merged report on 1.19.0 (4922379), item by item

Work branch `claude/aihub-access-check-3hocc5`, started at `4922379` (the tip of `claude/speed-profile`). All app changes are in commit `871a834`; the test fixes came after it.
Every change carries an `M34 Fn` comment where it was made. Order: approved in advance, build what checks out, release.

**Not tested on a device: none of this was run on the tablet or an emulator** (the container has neither). "Test" below means a unit test ran and passed; "read" means only checked in the code.

| F | Status | Where, and what was changed | What could break, and why it does not | Cost | Proof |
|---|---|---|---|---|---|
| F1 | BUILT | `Parse.kt` `playlistContinuationOf`, used by `YouTube.playlist()`: the "more" token comes from the section that holds the videos | a page of an unknown shape falls back to the old rule | none | test + live: 314 videos in 4 pages, 0 other things (was 100); a 47-video list ends by itself |
| F2 | BUILT | `Components.kt` `Pager.loadAll` waits for a page already on its way | a failed page still ends it | none (sleeps, no polling) | test |
| F3 | BUILT | `Pager.keepLoading`, used by `AutoLoad`: waits for the first page | ends at `max` or on a failed page | none (sleeps) | test |
| F4 | BUILT | `Playback.kt` `songFailed` / `skipsSong` / `playPause`; `MusicScreens.kt`, `App.kt`: a song that fails stops the old one, says why, has Try again, and is passed over after 4 s only when unavailable for good, at most 5 in a row | never skips for a dropped connection or a sign-in check | none | test of the rule; screen: read |
| F5 | BUILT | `App.kt`: messages are shown over the open video page and in full screen | one host at a time (the page and full screen are never both there) | none | read |
| F6 | BUILT | `PlayerControls.kt` `Track`: the drag calls the current video's functions | same gesture code | none | read |
| F7 | BUILT | `OfflineJvm.kt`: picture and sound stay `.part` until joined, so a retry carries on | parts that cannot be joined are deleted; parts of another quality go after the join | less data on a retry | test |
| F8 | BUILT | `Settings.removedDownloads` (newest 300), `AutoSave.kt`, `Premium.kt`: automatic downloads do not bring back what you removed or cancelled | asking for it by hand clears the mark; smart downloads' own removals do not count | at most 300 ids in settings | test |
| F9 | BUILT | `MainActivity.kt`: leaving full screen by turning also ends the tilt sensor and the swiped brightness | the direction is not touched, so the next turn still works | less battery | read |
| F10 | BUILT | `ShortsScreen.kt`: a Short that arrives after you left the app waits paused | casting plays on | less battery and data | read |
| F11 | BUILT | `OfflineJvm.kt` `moveFolder`: a whole copy counts even if the original can't be deleted. Also found: the put-back after a failed move asked the full disk for room and so put nothing back | files of the app's own video folders only | none | test |
| F12 | BUILT | `OfflineJvm.kt` `abandoned` + the mark file `.downloading`: what a killed download left is cleaned up | only folders named by a video id, not in the list, not running, old enough | one empty file per download | test |
| F13 | BUILT | `Playback.kt` `reopen`, `openFromQueue`: Try again and Up next keep the kind of queue, and songs stay songs | same open path | none | read |
| F14 | BUILT | `Recommend.kt` `rank`: "Not interested" and hidden channels count in Discover too | only takes rows away | none | test |
| F15 | BUILT | `Remote.kt`: with update checks off, a saved client list of an older version no longer hides the newer built-in one | with checks on nothing changed | one small file read | test |
| F16 | BUILT | `AndroidPlayer.kt` recovery: a paused video that is ready ends the wait | playing videos: same rule as before | fewer wake-ups | read |
| F17 | BUILT | `GlPicture.kt` `drawAgain`: a good first draw clears the strike file | same line as after a normal first picture | none | read |
| F18 | BUILT | `ShortsScreen.kt`: a double-tap like saves the title that is known now | - | none | read |
| F19 | BUILT | `People.kt`: Cancel in "add a person" leaves Who's watching open | - | none | read |
| F20 | BUILT | `OfflineJvm.kt`, `Mux.kt`: a download needs room for 2 copies, not 3 (the parts go before the index copy is made) | the joined file is whole before the parts go | a third less space needed | test |
| F21 | BUILT | `ui/Offline.kt`: the download dialog uses the answer the player already has | the download itself still asks for fresh links | one request less | read |
| W1 | BUILT | by F7, F9, F10, F16, F20, F21 | | | see those |

**F1 differs from the report on purpose:** the report wanted the page's own token as the fallback when the video section has none. Live answers (11 playlists, 12 pages) showed that token only ever gives OTHER PLAYLISTS or nothing, so a section without a token is taken as the end of the list.

**Tests:** `M34FixesTest`, and `LivePlaylistTest` (real YouTube, only with `YTLITE_LIVE=1`; run it alone: together with `AccountTest` the sign-in live test meets that test's mock address). `AccountTest.a_sign_out_after_the_vault_was_given_up_on...` failed once in a full run: a race in the test (it looked before the late write had landed), not in the app; it now waits for that write.

**Run on the release build:** 356 tests / 0 failed / 2 skipped (the live ones) · lint 0 errors / 70 warnings / 29 hints · apicheck 235 refs / 0 unreviewed · SpeedProfile check OK (29,122 methods, whole app) · APK 8,090,123 B.
