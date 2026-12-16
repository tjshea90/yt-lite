# YT Lite 1.17.6: the six choices and a code and speed round (M29, 2026-12-16)

The user asked (Claude Duet, 2026-12-16): "Build all of the suggestions then do another round for code and speed optimizations".
The six suggestions are section C of `docs/REVIEW-1.17.4.md`. Every speed finding was checked in the code before it was
changed; a separate fresh review of the whole diff followed, and its findings were checked and fixed too. Built and tested
by GitHub CI only: nothing here was run on the tablet or against live YouTube.

## A. The six choices, as built
1. **Shorts pause when the app leaves the screen**, whatever Background play says (`MainActivity.onStop`: the Shorts screen on top and
   the player not playing the Watch video). Music and a normal video keep following Background play.
2. **"New videos" button on Home** (`HomeScreen.kt`): a fresh Home that loads by itself (on opening, or after 30 minutes away) while the
   list has been dragged during this visit waits behind the button; a tap swaps it in and goes back to the top. Not dragged: it swaps at
   once, as before. A refresh you ask for (pull down, the chip again) always swaps at once.
3. **Most viewed** (the one switch for every list) now also orders the Watch page's related videos (only the order shown: what plays
   next stays YouTube's pick), History (one list, most viewed first, instead of the day headings) and Downloads (a download now keeps its
   view count; one saved before 1.17.6 uses the history's count). The chip is over each of them.
4. **Search, Most viewed**: each later page is ranked on its own like the first (on-topic videos first, by views); what you already saw
   does not move.
5. **Read further ahead** may use up to a quarter of the app's memory (about 32 MB on this tablet instead of 21 MB). Without it, nothing
   changes (24 MB, at most a sixth).
6. **Live rewind** stays at 2 hours (no change).

## B. Speed round: built (14, each checked in the code first)
- Page, card and video-details fades are drawn straight onto the screen, not into an extra page-sized buffer each frame.
- A resume point saved every 30 s no longer rebuilds the 3000-entry history when the video is already first (its time is refreshed
  hourly); History, Subscriptions and your lists then skip their filtering and sorting on each save.
- History headings: the clock and date read once per list, not once per entry.
- Subscriptions and Watch later / Liked / playlists: filtering, the search box and sorting happen only when they change; titles are
  lowercased once; title sorts compare without copies.
- Phone-style Home: the cards keep one queue list, so the spinner or a new page no longer recomposes every card mid-fling.
- Lyrics card: four readings a second instead of one per frame.
- Shorts: the three pages kept around the one on screen no longer recompose twice a second; only the progress bar follows the position.
- Player clock: the quality and audio-language lists are worked out only when the tracks change, not twice a second.
- Player reads that stall give up after 10 s (was 30 s) and are asked again while the read-ahead lasts; live streams and the app's own
  live-rewind server keep 30 s.
- Descriptions and posts: links found once per text, not on every recomposition.
- Fade watched videos: one set of watched ids instead of a scan of 3000 per card.
- Subscription cards waiting for their length: each reads only its own entry, so one channel's answer no longer redraws them all.
- Watch page lists (comments, related) mark their row kinds, so rows are reused while scrolling.

## C. Speed round: left out, with reasons
- Warm the link solver at start (Premium sign-in only): pressing a card already starts it; warming at every start costs a 2-3 MB
  download and seconds of compiling while you scroll Home.
- Solver memory copies while loading: real but brief; fixing it changes the kept copy's format, not safe to test here.
- Wi-Fi lock only in the background: not sure of Android 10's behaviour; a wrong guess stalls background play.
- Ask two player clients at once: more requests per visitor, which can bring the bot check.
- DeArrow partial parse, parsing answers from the byte stream, one walk per page instead of three, parallel video+audio download,
  asynchronous MediaCodec, standby caption after the first frame: small or unproven gains, or a risk on MediaTek decoders.
- One text selection area per comment: removing it would take away selecting comment text.
- Resume points in a file of their own (the library file is still rewritten every 30 s while playing): a data move, left for later.

## D. The separate review (all checked in the code)
- A refresh asked for while Home was already loading could end up behind the button -> fixed (that result is shown at once).
- Switching Discover or the profile during a Home load could show or save the old mode's results (older than this round) -> fixed
  (such a result is thrown away and loaded again).
- The history's watch time was no longer refreshed while a video stayed first -> fixed (refreshed hourly).
- History with Most viewed on showed a lone heading when empty -> fixed.
- The 10 s read timeout could break live streams and the live-rewind server -> fixed (they keep 30 s).
- Kept: during a fade, overlapping parts of a card blend a little for 400 ms (the cost of skipping the buffer). If it shows, the page
  fade can go back to the buffer and keep the cards' fades.

## E. Tablet checklist for 1.17.6
1. Open a Short, press Home: it stops (with Background play on too). A normal video still plays on in the background.
2. Open the app, scroll Home at once: a "New videos" button may appear at the top; tap it: new videos, back at the top.
3. Turn on Most viewed on a video page's related list, in History and in Downloads: each is sorted; Up next still plays YouTube's pick.
4. Search something broad with View count order and scroll to page 2 and 3: on-topic videos first on each new page.
5. With Read further ahead on, play a long video: no crash or stutter after several minutes.
6. Scroll Home, Subscriptions and History, and swipe Shorts: as smooth or smoother than 1.17.5; tab changes fade normally.
7. Play a live stream for a few minutes and rewind it: no new errors.
