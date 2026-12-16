# Review of YT Lite 1.17.4 (M28, released as 1.17.5 = milestone `m28-review`)

Asked for by the user on 2026-12-16 ("Have a separate worker do a thorough review of my yt lite app on github and make any improvements").
Target device: the user's Android 10 Go tablet (MT8168, armeabi-v7a, little memory, no Play services), unlimited internet.

How it was done:
1. Three reviewers read the code by area: playback and link extraction; Home ranking and Most viewed sorting; speed, memory, battery and code health. They left out what M24 to M27 already did or left out on purpose (HANDOFF Done lines).
2. Every finding was checked in the code before anything was changed (the user's rule "Do not assume correctness"). Findings that did not hold up, or whose fix would change something the user would notice, are listed below and not built.
3. A separate fresh reviewer read the whole diff afterwards. Its findings were checked in the code the same way, and the ones that held up were fixed (section D).
4. Built and tested by GitHub CI (unit tests + release APK). There is no Android SDK or emulator in the cloud container, and youtube.com cannot be reached from it, so **nothing here was run on a device or against live YouTube**. The tablet is the only real test.

## A. Built (by severity)

### High
- **P1. A refused player request stopped the whole fallback chain.** `InnerTube.call` turned every HTTP error into `YtError.Kind.NETWORK`, and `YouTube.device()` stops trying other clients on NETWORK. So one client answering 400/403/404 meant "can't play" although the next client might have played it. Now 4xx (other than 408 and 429) is `Kind.OTHER`, so the next client is asked; 5xx, 408, 429 and no connection stay NETWORK. (`InnerTube.kt` call; `YouTube.kt` device)
- **P2. Refused links (403) were fetched again from the same client for up to about 4 minutes behind a spinner.** `AndroidPlayer.recover` asked `YouTube.stream(id)` each time, which returns the same first client. Now each refusal asks for fresh links, a client whose *fresh* links were refused is skipped on the next ask (`YouTube.stream(id, avoid)`), and once every client was refused the error and its Try again button show. The first refusal is not held against the client (links that ran out or a new network are refused too, and fresh links from the same client then play). (`AndroidPlayer.kt` recover; `YouTube.kt` stream/device/clientNames)
- **S1. A YouTube playlist that lists one video twice crashed the app** once saved to the library (Compose crashes on two equal list keys). Saving now keeps one copy; a list saved earlier is keyed by place and id; the first page of any paged list and later pages drop repeated ids; the Watch page's related list drops repeated ids. (`ChannelScreens.kt` Save to library; `LibraryScreens.kt` LocalListScreen; `Components.kt` Pager; `WatchScreen.kt` related)
- **R1. Home treated channels you are NOT subscribed to as subscriptions.** `Feed.channel` also fetches liked and neighbour channels for Home's own rows, and `Feed.cached()` returned all of them, so Home (and the Shorts feed) gave them the subscription bonus. `Feed.cached()` now returns subscribed channels only (the Subscriptions screen and the bell already filtered this way). (`Recommend.kt` Feed)

### Medium
- **R2. Home's subscription uploads were fetched once and never again in a run,** and on a cold start they were fetched before the searches instead of beside them. Now they are asked again when the last full ask is over 30 minutes old, beside the other searches, and with something already kept Home waits at most 6 s for them. (`Recommend.kt` home)
- **R3. A video found by many pools gained without limit** (+0.15 on top of the last total each time: a video listed beside ten watched videos gained 1.5 and pushed everything else down). Now: its best score plus 0.15 for each other pool, two at most. (`Recommend.kt` rank)
- **P3. A caption track nobody looks at could hurt playback.** With captions off, a standby track (often a machine translation) is side-loaded for the CC button; YouTube refuses translations now and then (429). A refused standby track is now dropped (the video is rebuilt at the same place, once) and not loaded again in this run. (`AndroidPlayer.kt` onLoadError, dropStandbyCaption, loadNow)
- **P5/S3. Every Home press threw away the JavaScript link solver** (seconds to rebuild on this chip) and the prefetched links: `onTrimMemory` treated level 20 (UI hidden) as "memory low". Now level 20 only drops the pictures; the solver goes only when memory really runs short (10, 15, 60+); level 40 drops the cheap caches and keeps the solver. (`TubeApp.kt` onTrimMemory)
- **P7. Up to a second of every video's end was cut off.** The DASH manifest's length came from `lengthSeconds` (rounded down) and the player stops there. It now uses the streams' own `approxDurationMs` when it agrees with `lengthSeconds`. (`Dash.kt`, `Models.kt` Format.durationMs, `YouTube.kt` format)
- **P8. Back from casting (or a codec or quality change) with old links, the video failed a few seconds later.** `Playback.replay` reused the old links; links that run out within 15 minutes are now asked afresh first, and a quality picked with the change is applied after the reload. (`Playback.kt` replay, playWithCodec, settingsChanged)
- **R11. A pull to refresh while the connection was bad gave a thinner Home.** `clearCache` threw the kept searches away, and a failed search then gave nothing. They are now marked as run out instead, so a failed search still gives its last answer. (`Recommend.kt` clearCache)
- **R6 (part). Most viewed on the topic pages** (Live and the topics under More): the one switch every list shares now shows there too and sorts the pages loaded so far (it reads a few pages at once, up to 150 videos). This is the user's own standing wish (view-count sorting on every list).
- **R7. Past the sorting cap, a newly loaded page was sorted in above what was on the screen.** Sorted lists (channel tabs sorted here, YouTube playlists, topic pages) now sort the first part only and add later pages below. (`ViewSort.kt` sortByViewsFirst)
- **P4. A link the solver failed to unlock was used anyway.** An `n` answer equal to the challenge, or the solver's `enhanced_except_` error text, gives a throttled or refused link; such a link is now left out like an unanswered one, so the next client is tried. (`Cipher.kt` urls)

### Low
- **P10.** The TV client's answer (hundreds of KB) was unlocked and parsed on the main thread; now on Dispatchers.Default. (`YouTube.kt` tv)
- **S4.** At 5000 resume points, every save (each 15 s while playing) sorted all of them on the main thread; now trimmed to 4500 once past 5000. (`Store.kt` savePosition)
- **S5.** The screenshot copy into Pictures ran on the main thread; now on the IO dispatcher. (`PlayerExtras.kt`)

## B. Checked and left out (and why)
- **R9. Videos of 3 minutes or less dropped from Home's view-count searches.** Real (short songs are dropped), but Shorts can be up to 3 minutes and search results do not always mark them, so loosening this would let Shorts into Home. Left as is.
- **P6. Live DVR playlist up to 7200 lines, re-read every 1 to 5 s.** Real CPU cost, but the fix shortens how far back you can rewind a live stream: a choice for the user (C).
- **P9. "Read further ahead" capped by heap/6** (about 21 MB on this tablet, the same as without it). Real; raising it trades memory on a 1 GB device: a choice (C).
- **R4. The first 12 Home cards count as shown whether or not you scrolled to them.** Real but needs the UI to report what was on screen; small effect; left for a later round.
- **S6, S7, S8, P11, R10** (byte-wise reads in Mux, the shared download progress throttle, controls recomposing every 500 ms, the QuickJS timeout, the channel card's place in a sorted merge): small or not confirmed; left out.
- **Review D7 (trade-off kept):** with P4, a video only the TV client can play now fails over to the next client instead of playing throttled (about 50 KB/s, which stalls) when the solver fails. Kept on purpose.

## C. Choices for the user (not built: each changes something you would notice)
1. **Shorts keep playing with the app in the background** (Background play is on by default, so a Short loops with the screen off, holding the wake and Wi-Fi locks). Suggest: pause Shorts when the app leaves the screen, whatever Background play says.
2. **A fresh Home replaces the list under your finger** when it arrives while you scroll. Suggest: a small "New videos" pill at the top that swaps when tapped.
3. **Most viewed on the Watch page's related list / Up next, History and Downloads.** Watch later, Liked videos and your own playlists already have it in their sort menu; History, Downloads and the related list do not. Sorting related would also change what plays next; suggest: sort the related list shown, keep Up next in YouTube's order.
4. **Search pages after the first are not ranked by relevance like the first.** Suggest: rank each new page on its own (the order of what you already saw does not move).
5. **"Read further ahead"**: raise the memory cap from 1/6 to 1/4 of the app's memory (about 32 MB here) so the setting does something on this tablet, or reword the setting. Suggest: raise it.
6. **Live rewind window**: keep 2 hours (more work for the chip every few seconds) or cap it at about 40 to 80 minutes depending on the stream. Suggest: keep 2 hours unless live streams stutter.

## D. The separate review of the changes (all checked in the code)
- First refusal was held against a client that was fine (links that ran out, new network) -> fixed (not counted until fresh links from it fail).
- The "every client refused" check compared menu names with client names -> fixed (`YouTube.clientNames()`).
- A refused standby caption came back on the next load -> fixed (remembered for this run).
- A quality pinned after a delayed replay was lost -> fixed (`replay(..., after)`).
- Later pages could still hold one id twice (comments list keyed by id) -> fixed.
- Home could wait on a full subscription refresh every 30 minutes -> capped at 6 s when something is kept.
- Kept on purpose: see B, "Review D7".
- Its other checks found nothing wrong (DASH length text, 4xx kinds for other callers, Feed callers, rank, clearCache, LocalListScreen keys, TopicScreen).

## E. Tablet checklist for 1.17.5
1. Play a few videos to the very end: the last second plays (P7).
2. Press Home during a video and come back: the next video starts as quickly as before (P5).
3. Turn captions off and play a video in another language: it plays without a stop (P3).
4. Save a YouTube playlist to your library and open it (S1).
5. Home: the subscription uploads you see are only from channels you follow, and new uploads appear without restarting the app (R1, R2).
6. Live tab with Most viewed on: sorted, and scrolling down adds below (R6, R7).
7. Cast a video and stop casting after a while: it continues on the tablet (P8).
