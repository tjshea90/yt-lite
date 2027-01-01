# M39 (1.21.0): AI Hub merged report on 1.20.4 (d26930c), item by item

Work branch `claude/aihub-access-check-b6y52l`, started at `d26930c`. Changes carry an `M39` comment where they were made. All approved in advance; nothing was left out.

**Not tested on the tablet, not against the real YouTube.** "Test" = a unit test that ran and passed; "read" = only checked in the code; "Android 10" = seen on GitHub's emulator with a made-up video over a slowed-down line (numbers below).

| Item | Status | Where, and what was changed | What could break, and why it does not | Cost | Proof |
|---|---|---|---|---|---|
| W1 | BUILT | F32, F33, F35, F36, F2, F23 | see those | see those | see those |
| W2 | BUILT | F33, F34, F35, F32, F2 | see those | see those | see those |
| F1 | BUILT | `YouTube.kt`/`Xtags`: the loop over a format's label always moves on | same result for whole labels | none | test |
| F2 | BUILT | `Playback.kt` + `Platform.kt` `againOptions`, `AndroidPlayer.kt` `seekWanted`/`picked`: a reconnect starts at the jump that was asked for, with the captions, language, speed and quality of now | an ordinary load is unchanged | none | test |
| F3 | BUILT | `Playback.kt`: Loop is handed on with a reload | only a loop that was on | none | test |
| F4 | BUILT | `Vault.kt`: a key that refuses is replaced under a second name; the old key goes only when the new file is in place | the file's format is the same; 1.20.4's sign-in opens with its key as before | none | 7 tests with plain keys; the real Keystore: no |
| F5 | BUILT | `Account.kt`: tokens count only for the sign-in they were asked for; a late answer neither signs in, nor out, nor overwrites | the ordinary sign-in, renewal and sign-out tests still pass | none | 4 cases against a local server |
| F6 | BUILT | `CastServer.kt`: a later piece that is not the one asked for ends the answer | the first answer may still be the whole file | none | test |
| F7 | BUILT (second check: RISKY) | `CastServer.kt` `sweep`: above 2048 addresses, pieces of a broadcast nobody listed or asked for in 10 minutes go | a live playlist is read every few seconds and hands out each piece it holds anew, so what can still be asked for counts as used; playlists, captions, files and ordinary videos never go | one look a minute, only above 2048 | test with 3000 pieces; a TV: no |
| F8 | BUILT | Cast state changed in one step; the heartbeat uses the clock that is never set back | same messages | none | test |
| F9 | BUILT (second check: RISKY) | `PlaybackService.kt` `mayControl`: the session only for this app, apps with the system's media permission, and Media3's stand-in for a headset button | read in Media3 1.7.1: the lock screen, notification and Bluetooth use the platform session and never ask here; the button's stand-in has no uid. Android Auto style browsing was never declared | none | test of the rule; headset on the tablet: no |
| F10 | BUILT | `MainActivity.kt`: what is to be saved waits in a private file while the file picker is open | gone when answered or after an hour | one small write per export | read |
| F11 | BUILT | `KeepPicture`: a failed screenshot removes its entry | a good one is unchanged | none | test |
| F12 | BUILT | `MuxIndex.restore` drops the second copy when the finished one is whole; `mendAll` passes over a video there is no room for | a shorter file keeps its copy; passed over = tried at the next start | none | test of the copy; the room: read |
| F13 | BUILT | `OfflineJvm.kt` `SpaceClaims`: a download counts what the others still have to write | alone it is the same rule as before | a folder listing per start of a download | test |
| F14 | BUILT | `ShortsScreen.kt`: one request per Short (a swipe no longer cancels it), an error says so instead of an endless wheel, watch time = what was played (`PlayedTime`) | taste learns from played time, not from a pause | fewer requests | test of the time; the rest: read |
| F15 | BUILT | `MusicScreens.kt`: an overtaken search writes nothing; the same words after a failure ask again | - | none | read |
| F16 | BUILT | `Playback.kt`: a jump into a sponsor part while paused stays there on Play, as a jump while playing does | playing into a part still skips it | none | test of both |
| F17 | BUILT | `Playback.moveInQueue/unqueueAt/openFromQueue` + the rows of `WatchScreen.kt` work by place | a place that is gone does nothing | none | test (A, B, A) |
| F18 | BUILT | the playback method is read anew at a change of person | - | none | read |
| F19 | BUILT | `ChannelScreens.kt`: "No Shorts in lists" holds in a channel's shelves and search | rows with other videos keep them | none | test of the shelves |
| F20 | BUILT | "Don't recommend this channel" also leaves it out beside the video | - | none | read |
| F21 | BUILT | `Components.kt`: Undo after Unsubscribe keeps a muted bell muted | only if it was muted | none | read |
| F22 | BUILT | `GlPicture.kt`: old graphics errors are read away at most 16 times, not without end | a healthy driver has none or one | none | read |
| F23 | BUILT | `Vtt.linesOf`, `Smart.kt` `lineFree`: captions are cleaned once, and the summary card waits until 15 s are loaded (20 s at most) | the card comes a little later on a weak line | less work in the first seconds | test |
| F24 | BUILT | pages that do not show the position no longer follow it (`VideoPlayer.only`) | same values | fewer redraws | read |
| F25 | BUILT | the music library's lists are made when their source changes | - | less work | read |
| F26 | BUILT | the Up next card redraws once a second | - | less work | read |
| F27 | BUILT | the lyrics clock rests in the background | starts again on return | less battery | read |
| F28 | BUILT | the bell asks when its time has come, not at each slide of the bar | - | fewer requests | read |
| F29 | BUILT | `Streams.kt` `FirstComments`: the card and the list share one answer for 5 minutes | cleared with the other kept answers and at a change of person; a failure is not kept | 4 pages of text at most | test |
| F30 | BUILT | `Remote.kt`: the small files of the fix check are written off the main thread | same files | none | read |
| F31 | BUILT | the pattern for music rows is made once | - | none | read |
| F32 | BUILT (second check: RISKY) | `LineRule.kt` (the rule), `LineSelection.kt` (Media3's side): the quality of Settings steps down for the next pieces before the buffer is empty and comes back; a piece that would come too late is given up for a smaller one | a quality picked in the menu is held; Auto keeps Media3's own; a refused address still fails at once and asks for new links; pieces that do not join are never mixed | a few sums per piece (every 2 to 5 s) | 17 tests (`LineRuleTest`, `WaitsTest`), and Android 10: EMU |
| F33 | BUILT (second check: RISKY) | `AndroidPlayer.kt`: loads again at 30 s ahead (15), starts with 1 s, goes on with 2 s after a stop, keeps 11 s behind | the size limit in bytes of the buffer is unchanged | no more memory than the old limit | Android 10: EMU |
| F34 | BUILT (second check: RISKY) | `VideoPlayer.seekNear` for the two seek bars: lands on a whole picture close by; exact jumps (buttons, chapters, captions) stay exact | the exact rule is put back in a `finally`; `SwitchPlayer` forwards it (test) | none | Android 10: EMU |
| F35 | BUILT | `Waits.kt`: two lines in the account report: stops, waits after jumps, line speed, pieces per height | only added at the end | counters | tests |
| F36 | BUILT | `OfflineJvm.needsLine`: downloads step aside below 35 s ahead | they go on as soon as there is more | downloads are slower beside a video on a weak line | test |
| F37 | BUILT | the report counts a missed refresh by the screen's real rate | - | none | test |
| F38 | BUILT | `apicheck.py` sees new classes and field writes | 4 guarded classes added to its list | none | run: 0 unreviewed |
| F39 | BUILT (second check said WRONG; it was right) | the unused `captionFile` and the committed `tools/__pycache__/*.pyc` are gone; `git ls-files` listed the file at `d26930c` | - | smaller | read |
| R2-23 | BUILT (second check: ACTUALLY REAL) | `OfflineJvm.kt` `moving-to`, `bringBack`: a folder move that Android cut off is put right at the next start, or when it is asked for again | runs only when the mark is there | one tiny file during a move | test with a cut-off move |
