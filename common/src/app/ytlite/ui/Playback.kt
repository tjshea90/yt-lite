package app.ytlite.ui

import app.ytlite.engine.SponsorBlock
import app.ytlite.engine.Sys
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.ytlite.engine.Caption
import app.ytlite.engine.Chapter
import app.ytlite.engine.Storyboard
import app.ytlite.engine.chaptersIn
import app.ytlite.engine.Details
import app.ytlite.engine.Stream
import app.ytlite.engine.Video
import app.ytlite.engine.YouTube
import app.ytlite.engine.YtError
import app.ytlite.rec.Learn
import app.ytlite.data.SongMeta
import app.ytlite.engine.Music
import app.ytlite.engine.Song
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * What is playing: loads a video's streams and its watch page, resumes where you left off,
 * keeps the history and resume point up to date, learns from how much you watched and
 * plays the next one (your queue, else the top related video).
 */
class Playback(private val app: AppState) {
    companion object {
        const val END = -1L; const val CHAPTER = -2L

        /**
         * The pure part of [reviveAt]: [canLoad] (the screen has the video and its stream and nothing is loading, failed or live) and a player that is
         * [PlayerState.idle] on video [id]. The player's own position wins when it moved, else the saved one ([savedSec], seconds; null: none), else the start.
         */
        fun reviveStart(id: String, canLoad: Boolean, st: PlayerState, savedSec: Long?, music: Boolean): Long? {
            if (!canLoad || !st.idle || st.videoId != id) return null
            if (st.positionMs > 0) return st.positionMs
            return if (music) 0L else (savedSec ?: 0L) * 1000
        }
    }

    var video by mutableStateOf<Video?>(null)
        private set
    var stream by mutableStateOf<Stream?>(null)
        private set
    var details by mutableStateOf<Details?>(null)
        private set
    var error by mutableStateOf<String?>(null)
    /** the error is YouTube's age check, which needs a signed-in account: the player offers YouTube instead */
    var errorAge by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    /** videos to play after this one (a playlist you started) */
    var queue by mutableStateOf<List<Video>>(emptyList())
        internal set
    /** a video ended on its own: the one about to start, counted down on the player (5 s) */
    var upNext by mutableStateOf<Video?>(null)
    private var upNextJob: Job? = null
    /** the countdown's "Cancel": the video stays at its end */
    fun cancelUpNext() { upNextJob?.cancel(); upNextJob = null; upNext = null }
    /** "Play now" */
    fun playUpNext() { val n = upNext ?: return; cancelUpNext(); goNext(n) }
    private fun goNext(n: Video) {
        open(n, rest(n), implicit = queueImplicit)
        if (app.current is Screen.Watch) app.stack[app.stack.size - 1] = Screen.Watch(n.id)
    }
    /** "Up next" when there is no queue */
    val next: Video?
        get() = if (music) (songs.getOrNull(songAt + 1) ?: songs.firstOrNull()?.takeIf { repeat == 1 })?.video()
        else queue.firstOrNull() ?: round.firstOrNull()?.takeIf { loopList && round.size > 1 } ?: details?.related?.filterIsInstance<Video>()?.firstOrNull { !it.live && !it.short }

    /** the playlist or queue that was started, all of it: "Repeat playlist" (#91) starts it again after the last one */
    private var round: List<Video> = emptyList()
    var loopList by mutableStateOf(false)
    /** the videos after [n]: the queue, or the whole list again when it starts over */
    private fun rest(n: Video): List<Video> =
        if (queue.isEmpty() && loopList && round.firstOrNull()?.id == n.id) round.drop(1)
        else queue.drop(if (queue.firstOrNull()?.id == n.id) 1 else 0)

    // ------------------------------------------------------------------ music
    /** what plays came from the music tab: the cover instead of the picture, songs one after another */
    var music by mutableStateOf(false)
        private set
    /** the music queue, the songs already heard included (so Previous works); [songAt] is the one playing */
    var songs by mutableStateOf<List<Song>>(emptyList())
        private set
    var songAt by mutableStateOf(0)
        private set
    val song: Song? get() = if (music) songs.getOrNull(songAt) else null
    /** 0 off, 1 the whole queue, 2 this song */
    var repeat by mutableStateOf(0)
    var shuffle by mutableStateOf(false)
        private set
    /** M34 F4: songs in a row that could not be played and were passed over by themselves; a run of them ends, see [skipsSong] */
    private var songFails = 0
    private var songSkip: Job? = null
    /** the queue comes from a radio and grows by itself near its end */
    private var radio = false
    /** "Watch video" in music: this song with its picture */
    var withVideo by mutableStateOf(false)
        private set

    /** A-B repeat: the part between [abA] and [abB] (ms) plays over and over; -1 when not set */
    var abA by mutableStateOf(-1L)
        private set
    var abB by mutableStateOf(-1L)
        private set

    /** the transcript was asked for (the player's menu, the button under the video): the watch page opens it */
    var transcriptAsked by mutableStateOf(false)
    /** a word to search the transcript for when it opens */
    var transcriptSearch by mutableStateOf("")
    /** chapters made from the captions (ui/Smart.kt) for a video without its own, by video id */
    var autoChapters by mutableStateOf<Pair<String, List<Chapter>>>("" to emptyList())

    /** the sound panel (ui/Sound.kt) is open */
    var soundOpen by mutableStateOf(false)

    /** "Loop video": this one plays again from the start; off again for the next video */
    var loop by mutableStateOf(false)
        private set
    /** full screen only: the picture fills the screen, its edges cut off (spread two fingers, or the menu); stays on from video to video until full screen ends */
    var fillScreen by mutableStateOf(false)
    /** the sleep timer: when it pauses (epoch ms), [END] for the end of this video, 0 when off */
    var sleepAt by mutableStateOf(0L)
        private set
    private var sleepJob: Job? = null

    /** SponsorBlock: the parts of this video people marked (empty while switched off or unknown) */
    var segments by mutableStateOf<List<SponsorBlock.Segment>>(emptyList())
        private set
    /** the part playing now that isn't skipped by itself, or the highlight near the start: the player offers a button */
    var skippable by mutableStateOf<SponsorBlock.Segment?>(null)
        private set
    /** the part just skipped by itself: the player says so for a few seconds, with Undo */
    var justSkipped by mutableStateOf<SponsorBlock.Segment?>(null)
        private set
    private val skipped = HashSet<String>()
    /** where the last check found the player: was the part played into, or jumped into */
    private var lastSponsorPos = -1L
    private var noticeJob: Job? = null

    /** the button: past the part, or to the highlight */
    fun skipSegment() {
        val s = skippable ?: return
        skipped += s.uuid
        skippable = null
        player.seekTo(if (s.category == SponsorBlock.HIGHLIGHT) s.startMs else s.endMs)
    }

    /** back to where the skipped part began; it then plays through */
    fun undoSkip() {
        val s = justSkipped ?: return
        justSkipped = null
        player.seekTo(s.startMs)
    }

    private fun sponsorCheck(st: PlayerState) {
        val set = store.settings.value
        if (!set.sponsor || segments.isEmpty()) { skippable = null; return }
        val pos = st.positionMs
        // where parts overlap, one skipped by itself wins
        val hits = segments.filter { it.category != SponsorBlock.HIGHLIGHT && pos >= it.startMs && pos < it.endMs - 300 }
        val seg = hits.firstOrNull { it.category in set.sponsorCats && it.uuid !in skipped } ?: hits.firstOrNull()
        val before = lastSponsorPos
        // only where it played (and the first reading): a jump while paused, then Play, is a jump into the part, not playing into it
        if (st.playing || before < 0) lastSponsorPos = pos
        if (seg != null && seg.category in set.sponsorCats && seg.uuid !in skipped) {
            if (!st.playing) return
            // skipped by itself only when playing ran into it: a jump into the part (the seek bar, a time in the
            // description) means it is wanted, and the button offers the skip instead (#118)
            if (before !in (seg.startMs - 3000)..pos) {
                skipped += seg.uuid
                skippable = seg
                return
            }
            skipped += seg.uuid
            skippable = null
            player.seekTo(seg.endMs)
            justSkipped = seg
            noticeJob?.cancel()
            noticeJob = app.scope.launch { delay(5000); justSkipped = null }
            return
        }
        // the highlight: offered in the first 20 seconds, while it is still ahead
        val hl = segments.firstOrNull { it.category == SponsorBlock.HIGHLIGHT && it.uuid !in skipped && pos < it.startMs - 2000 && pos < 20_000 }
        // a part jumped into (or played again after Undo) keeps its button
        skippable = seg?.takeIf { it.category !in set.sponsorCats || it.uuid in skipped } ?: hl
    }

    fun loopVideo(on: Boolean) { loop = on; player.setLoop(on) }

    /** pause after [minutes]; [END] at the end of this video; 0 turns the timer off */
    fun sleep(minutes: Int) {
        sleepJob?.cancel()
        sleepAt = when { minutes == 0 -> 0L; minutes == -2 -> CHAPTER; minutes < 0 -> END; else -> Sys.nowMs() + minutes * 60_000L }
        if (minutes > 0) sleepJob = app.scope.launch {
            delay(minutes * 60_000L)
            player.pause(); sleepAt = 0L
            app.toast(tr("Sleep timer: paused"))
        }
    }

    /** the video's chapters: YouTube's, or the ones written in its description */
    val chapters: List<Chapter>
        get() = details?.chapters?.takeIf { it.isNotEmpty() } ?: stream?.let { s ->
            if (chapterCache.first != s.id) chapterCache = s.id to chaptersIn(s.description)
            chapterCache.second
        }.orEmpty().ifEmpty { autoChapters.takeIf { it.first == video?.id && store.settings.value.smart }?.second ?: emptyList() }
    private var chapterCache: Pair<String, List<Chapter>> = "" to emptyList()

    /** the pictures the seek bar shows while dragging */
    val storyboard: Storyboard?
        get() = stream?.let { s ->
            if (boardCache.first != s.id) boardCache = s.id to Storyboard.parse(s.storyboard)
            boardCache.second
        }
    private var boardCache: Pair<String, Storyboard?> = "" to null

    private var job: Job? = null
    private var watchedMs = 0L          // the furthest point reached, for learning
    private var prefetched = false      // the next video was asked for ahead (Streams)
    private var learned = false
    private var endHandled = false
    private val player get() = app.player
    private val store get() = app.store

    init {
        app.scope.launch {
            store.settings.state.map { listOf(it.soundNorm, it.soundVideo, it.eqOn, it.eqGains, it.soundWidth, it.soundBalance, it.nightSound) }
                .distinctUntilChanged().drop(1).collect { soundChanged() }
        }
        // follow the player: save the resume point now and then, react to the end
        app.scope.launch {
            var lastSave = 0L
            var wasActive = false
            player.state.collectLatest { s ->
                val v = video ?: return@collectLatest
                if (s.videoId != v.id) return@collectLatest
                if (s.positionMs > watchedMs) watchedMs = s.positionMs
                if (!prefetched && s.durationMs > 0 && s.positionMs > s.durationMs - 20_000 && !store.settings.value.calm) {
                    prefetched = true
                    next?.let { n -> if (!app.platform.metered() || queue.isNotEmpty() || music) Streams.prefetch(app.scope, n.id) }
                }
                sponsorCheck(s)
                if (abB > 0 && s.playing && s.positionMs >= abB) player.seekTo(abA.coerceAtLeast(0))
                val now = Sys.nowMs()
                // every save re-encodes and rewrites the whole library file (history and resume points, up to ~1 MB) on a tablet whose flash and
                // four small cores are also feeding the player: every 30 s while it plays (it was 5, then 15), and at once when it is paused (not for a
                // stall to buffer), when the app leaves the screen ([saveResume]) and when another video opens ([finishCurrent])
                val active = s.playing || s.buffering
                val paused = wasActive && !active && !s.ended && s.positionMs > 0
                wasActive = active
                if ((s.playing && now - lastSave > 30_000) || paused) {
                    lastSave = now
                    saveResume()
                }
                // playing again after an end (replayed, sought back, the player reopened it): the next end counts
                // too; before, a video that had "ended" once never went on to the next one again (#186)
                if (!s.ended && endHandled && (s.playing || s.buffering)) endHandled = false
                if (s.ended && !endHandled) { endHandled = true; runCatching { onEnded() } }
            }
        }
    }

    /** [implicit]: [newQueue] is the list the video was tapped in (Home's feed), not a playlist: it goes on only with Autoplay, after the countdown (M32 F10) */
    fun open(v: Video, newQueue: List<Video> = emptyList(), startSec: Long? = null, implicit: Boolean = false) {
        openVideo(v, newQueue, startSec, asSong = false, implicit = implicit)
    }

    /** M32 F10: the queue is the feed the video was tapped in, see [open] */
    private var queueImplicit = false

    private fun openVideo(v: Video, newQueue: List<Video>, startSec: Long?, asSong: Boolean, implicit: Boolean = false) {
        if (upNextJob?.isActive == true && upNext?.id != v.id) cancelUpNext()
        upNext = null
        songSkip?.cancel(); songSkip = null
        finishCurrent()
        // M32 F11: the video that was playing stops now, not when the new one's stream arrives (or never, if it fails);
        // not between songs (the media notification would flicker) and not for the same video opened again
        if (!asSong && video != null && video?.id != v.id) player.pause()
        if (!asSong) { music = false; songs = emptyList(); songAt = 0; radio = false }
        withVideo = false
        abA = -1L; abB = -1L
        video = v
        // a queue made by hand (#59) keeps going when another video is opened on the way, and as it plays;
        // a playlist's list replaces it
        val mine = ownQueue && !asSong && newQueue.all { n -> queue.any { it.id == n.id } }
        queue = (if (mine && newQueue.isEmpty()) queue else newQueue).filter { it.id != v.id }
        ownQueue = mine && queue.isNotEmpty()
        queueImplicit = implicit && !mine && !asSong
        when {
            asSong -> { round = emptyList(); loopList = false }
            // going on through the same list keeps all of it; another list replaces it
            !mine && newQueue.isNotEmpty() -> if (!(round.any { it.id == v.id } && queue.all { q -> round.any { it.id == q.id } })) round = listOf(v) + queue
            mine -> if (round.none { it.id == v.id }) round = listOf(v) + queue else round = round + queue.filter { q -> round.none { it.id == q.id } }
            round.none { it.id == v.id } -> { round = emptyList(); loopList = false }
        }
        stream = null
        details = null
        error = null; errorAge = false
        loading = true
        watchedMs = 0
        prefetched = false
        learned = false
        endHandled = false
        loop = false
        segments = emptyList(); skippable = null; justSkipped = null; skipped.clear(); lastSponsorPos = -1L
        job?.cancel()
        job = app.scope.launch {
            // (not while the performance test runs: a skipped segment would be a seek in the middle of a measurement)
            if (store.settings.value.sponsor && !store.quiet) launch {
                val s = SponsorBlock.segments(v.id, store.settings.value.sponsorCats)
                if (video?.id == v.id) segments = s
            }
            launch {
                try {
                    val d = Infos.get(app.scope, v.id)
                    if (video?.id == v.id) {
                        details = d
                        // a video opened from a link or a notification knows only its id; if it then won't play,
                        // this is where its title and channel come from
                        video?.let { cur ->
                            if (cur.title.isEmpty() || cur.author.isEmpty()) video = cur.copy(
                                title = cur.title.ifEmpty { d.title }, author = cur.author.ifEmpty { d.author },
                                channelId = cur.channelId.ifEmpty { d.channelId },
                            )
                        }
                        Learn.rememberRelated(store, v.id, d.related.filterIsInstance<Video>())
                    }
                } catch (_: Exception) {}
            }
            try {
                // a saved copy plays from the device, also without internet
                val s = app.offline.stream(v.id) ?: Streams.get(app.scope, v.id)
                if (video?.id != v.id) return@launch
                stream = s
                songFails = 0
                // the player response knows the exact title, channel and length
                video = v.copy(
                    title = s.title.ifEmpty { v.title }, author = s.author.ifEmpty { v.author },
                    channelId = s.channelId.ifEmpty { v.channelId }, lengthSec = s.lengthSec.takeIf { it > 0 } ?: v.lengthSec,
                    views = if (s.views > 0) s.views else v.views, live = s.live,
                )
                // songs start from the top; a video where you left it
                // M32 F8: an answer that comes after the app left the screen does not start the sound in the background (unless
                // Background play is on, it is music, or a TV plays it); the page shows it paused when the app comes back
                val bg = app.platform.appOnScreen || store.settings.value.backgroundPlay || asSong || music || player.target.value !== player.local
                start(s, startSec ?: if (asSong) null else store.position(v.id), autoplay = bg)
            } catch (e: YtError) {
                errorAge = e.kind == YtError.Kind.AGE
                error = when (e.kind) {
                    YtError.Kind.LOGIN -> tr(BOT_CHECK)
                    YtError.Kind.AGE -> tr("This video has an age check, and YouTube only shows it to a signed-in account. You can watch it on YouTube.")
                    else -> e.message
                }
                // in a playlist or the queue, one that can't play here gives way to the next after a moment
                if ((e.kind == YtError.Kind.AGE || e.kind == YtError.Kind.UNAVAILABLE) && queue.isNotEmpty()) {
                    error = (error ?: "") + "\n" + tr("Moving on to the next video")
                    val at = v.id
                    app.scope.launch { delay(4000); if (video?.id == at && error != null && queue.isNotEmpty()) skipNext() }
                }
                if (asSong && coroutineContext[kotlinx.coroutines.Job]?.isActive != false) songFailed(v, e.kind)
            } catch (e: Exception) {
                // a cancellation from inside (a timeout) while this video is still the one wanted is no reason
                // to show "StandaloneCoroutine was cancelled" (#94)
                if (e is kotlinx.coroutines.CancellationException && coroutineContext[kotlinx.coroutines.Job]?.isActive == false) throw e
                error = if (e is kotlinx.coroutines.CancellationException) tr("The server didn't answer") else e.message ?: e.toString()
                if (asSong) songFailed(v, null)
            } finally {
                // a job cancelled by the next open (or the same video opened again) ends after that one began:
                // it leaves the spinner and the error to the job that replaced it
                if (coroutineContext[kotlinx.coroutines.Job]?.isActive != false) loading = false
            }
        }
    }

    /**
     * M34 F4: the song that was asked for can't be played ([error] is set). The one before it stops (it went on under the new title), a message says
     * why, and one that is unavailable for good gives way to the next song after a moment. stop(), not pause(): a paused player would keep a Play
     * button (the notification's too) that brings back the wrong song.
     */
    private fun songFailed(v: Video, kind: YtError.Kind?) {
        if (!music || video?.id != v.id) return
        player.stop()
        app.toast(error?.ifEmpty { null } ?: tr("Couldn't play this song"))
        if (!skipsSong(kind, songAt, songs.size, songFails)) return
        songSkip = app.scope.launch {
            delay(4000)
            if (music && video?.id == v.id && error != null) { songFails++; playSongAt(songAt + 1) }
        }
    }

    /** the music player's play button: a song that failed has nothing to resume, so it is asked for again */
    fun playPause() {
        if (music && error != null) retry() else if (player.state.value.playing) player.pause() else player.play()
    }

    /** the same video again from [posMs] on whichever player is in use now (casting started or stopped) */
    /** the codec this video plays with instead of the one in Settings (picked with a quality only it reaches) */
    var codecFor by mutableStateOf<Pair<String, String>?>(null)   // M32 F15: state, so the player's sheet shows it

    /** the codec family playing now: this video's own pick, else Settings' (empty: the device's choice) */
    fun codecNow(): String = codecFor?.takeIf { it.first == stream?.id }?.second ?: store.settings.value.codec

    /** plays this video with codec [c] at [height] (a quality the codec playing doesn't reach) */
    fun playWithCodec(c: String, height: Int) {
        val s = stream ?: return
        codecFor = s.id to c
        replay(player.state.value.positionMs) { player.setHeight(height) }
    }

    /** Settings' quality or codec changed: the video playing now follows at once (#166); a quality picked in the
     *  player stays across a codec change */
    fun settingsChanged(keepHeight: Boolean) {
        val s = stream ?: return
        if (s.live || s.video.isEmpty()) return
        val st = player.state.value
        val h = if (keepHeight && st.heightPicked) st.height else 0   // M39: the quality of Settings is loaded as such again, not held like a picked one
        codecFor = null
        replay(st.positionMs, autoplay = st.playing || st.buffering) { if (h > 0) player.setHeight(h) }
    }

    private var replayJob: Job? = null
    /** [after]: run once the video is loaded again (a height pinned after the load) */
    fun replay(posMs: Long, autoplay: Boolean = true, after: () -> Unit = {}) {
        val s = stream ?: return
        endHandled = false
        replayJob?.cancel()
        // M28: back from casting, or the app back after a long while: links that run out within 15 minutes (YouTube's
        // last for about 6 hours) are asked afresh first, else the video failed a few seconds after it came back
        if (s.client == "offline" || s.live || s.expiresAt - Sys.nowMs() / 1000 > 15 * 60) { start(s, posMs / 1000, autoplay); after(); return }
        replayJob = app.scope.launch {
            val f = try { Streams.get(app.scope, s.id) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            if (stream !== s) return@launch
            if (f != null) stream = f
            start(f ?: s, posMs / 1000, autoplay)
            after()
        }
    }

    /**
     * Where [revive] would start, in ms, or null when there is nothing to bring back: this screen still has a video and its stream, nothing is loading
     * or failed, it is no live stream, and the player is IDLE on this very video (the service stops it when the app is swiped away, but the process
     * and this state outlive that, so the page showed the video with a play button that did nothing: "it doesn't load").
     */
    fun reviveAt(): Long? {
        val v = video ?: return null
        val s = stream ?: return null
        val can = !loading && error == null && !s.live && s.video.isNotEmpty()
        return reviveStart(v.id, can, player.state.value, if (music) null else store.position(v.id), music)
    }

    /** loads the video this screen shows again where it stood when the player was stopped under it; [autoplay] false: paused there (the app only came back on screen) */
    fun revive(autoplay: Boolean) {
        val at = reviveAt() ?: return
        replay(at, autoplay)
    }

    private fun start(s: Stream, startSec: Long?, autoplay: Boolean = true) {
        val set = store.settings.value
        val choice = captionChoice(s)
        player.load(
            s,
            PlayOptions(
                startMs = (startSec ?: 0) * 1000,
                maxHeight = heightCap(s, set.quality),
                quality = set.quality,
                autoplay = autoplay,
                speed = if (music) 1f else speedFor(video?.channelId ?: s.channelId),
                audioOnly = music && set.musicAudioOnly && !withVideo,
                codec = codecFor?.takeIf { it.first == s.id }?.second ?: set.codec,
                fastDecoder = codecFor?.takeIf { it.first == s.id } == null,
                audioQuality = set.audioQuality,
                captions = choice?.first?.takeIf { set.captions || s.client == "offline" },
                captionLang = set.captionLang.ifEmpty { lang() },
                standbyCaption = choice?.first,
                standbyTranslate = choice?.second,
                volume = set.volume,
                title = s.title, artist = s.author,
                artwork = video?.thumbHigh ?: "",
                sessionArtwork = video?.thumbSmall ?: "",
                loop = loop,   // a reload (another quality or codec) keeps looping, as the menu says
            ),
        )
        player.setSound(soundFor(set, s, music))
    }

    /** the sound settings changed: the video playing now hears them at once */
    fun soundChanged() = player.setSound(soundFor(store.settings.value, stream, music))

    private fun lang() = "en"

    /** the track in [want], else one that YouTube can translate into it */
    /** what the captions button shows: the track in your caption language, or YouTube's translation into it */
    fun captionChoice(s: Stream? = stream): Pair<Caption, String?>? {
        val want = store.settings.value.captionLang.ifEmpty { lang() }
        val c = pickCaption(s?.captions ?: return null, want) ?: return null
        return c to want.takeIf { c.lang.substringBefore('-') != it && s.client != "offline" }
    }

    fun pickCaption(list: List<Caption>, want: String): Caption? =
        list.firstOrNull { it.lang.substringBefore('-') == want && !it.auto }
            ?: list.firstOrNull { it.lang.substringBefore('-') == want }
            ?: list.firstOrNull { !it.auto } ?: list.firstOrNull()

    fun retry() { video?.let { Streams.forget(it.id); reopen(null) } }

    /** M34 F13: the same video or song again, with its queue as it was: a feed's queue stays one ([queueImplicit]), and the songs stay */
    private fun reopen(startSec: Long?) {
        val v = video ?: return
        if (music) { val wv = withVideo; openVideo(v, emptyList(), startSec, asSong = true); withVideo = wv }   // (it loads later on this thread)
        else openVideo(v, queue, startSec, asSong = false, implicit = queueImplicit)
    }

    /** M34 F13: a row of "Up next" was tapped: the rest of the same queue follows it, of the same kind */
    fun openFromQueue(i: Int): Video? = queue.getOrNull(i)?.also { open(it, queue.drop(i + 1), implicit = queueImplicit) }

    /** plays this and the next videos the [method] way ("" the usual order), from where this one is */
    fun playWith(method: String) {
        store.settings.update { it.copy(playMethod = method) }
        YouTube.force = method
        Streams.clear()
        reopen(player.state.value.positionMs / 1000)
    }

    private fun onEnded() {
        val v = video ?: return
        // what is kept at the end must never stand in the way of what plays next (#186)
        runCatching { learnNow() }
        runCatching { store.savePosition(v, v.lengthSec.toLong(), v.lengthSec.toLong()) }
        if (sleepAt == END || sleepAt == CHAPTER) { sleepAt = 0L; app.toast(tr("Sleep timer: paused")); return }
        if (music) {
            app.scope.launch {
                delay(300)
                if (video?.id != v.id) return@launch
                when {
                    repeat == 2 -> { endHandled = false; player.seekTo(0); player.play() }
                    songAt + 1 < songs.size -> playSongAt(songAt + 1)
                    repeat == 1 && songs.isNotEmpty() -> playSongAt(0)
                }
            }
            return
        }
        if (app.store.settings.value.calm) return       // calm mode: nothing starts by itself
        // M32 F10: the feed a video was tapped in goes on only with Autoplay (a playlist or a queue you made always does)
        if (!app.store.settings.value.autoplay && (queue.isEmpty() || queueImplicit) && !(loopList && round.size > 1)) return
        val n = next ?: return
        // a playlist goes straight on; a suggestion (or the next card of the feed) is counted down first, so it can be stopped
        val wait = if ((queue.isNotEmpty() && !queueImplicit) || TV) 800L else UP_NEXT_MS
        upNextJob?.cancel()
        upNextJob = app.scope.launch {
            if (wait > 800L) upNext = n
            Streams.prefetch(app.scope, n.id)
            delay(wait)
            upNext = null; upNextJob = null
            if (video?.id == v.id) goNext(n)
        }
    }

    private fun learnNow() {
        val v = video ?: return
        if (learned || app.store.noHistory || app.store.settings.value.learnOff) return
        learned = true
        val len = (v.lengthSec.takeIf { it > 0 } ?: (player.state.value.durationMs / 1000).toInt()).toDouble()
        Learn.learn(
            store, v, stream?.keywords ?: emptyList(), watchedMs / 1000.0, len,
            liked = store.inList("likes", v.id), disliked = store.inList("dislikes", v.id),
        )
    }

    /** the resume point of the video that is open, as the player has it now: while it plays this runs every 15 s, and when it pauses or the app leaves the screen */
    fun saveResume() {
        val v = video ?: return
        val s = player.state.value
        if (s.videoId != v.id || s.positionMs <= 0) return
        store.savePosition(v.copy(lengthSec = v.lengthSec.takeIf { it > 0 } ?: (s.durationMs / 1000).toInt()), s.positionMs / 1000, s.durationMs / 1000)
    }

    private fun finishCurrent() {
        val v = video ?: return
        val s = player.state.value
        if (s.videoId == v.id && s.positionMs > 0) store.savePosition(v, s.positionMs / 1000, s.durationMs / 1000)
        if (watchedMs > 0) learnNow()
    }

    /** close the video entirely */
    fun close() {
        cancelUpNext()
        songSkip?.cancel(); songSkip = null
        finishCurrent()
        job?.cancel()
        queueGen++; radioJob?.cancel()
        player.stop()
        video = null; stream = null; details = null; error = null; errorAge = false; queue = emptyList(); ownQueue = false
        round = emptyList(); loopList = false
        segments = emptyList(); skippable = null; justSkipped = null
        music = false; songs = emptyList(); songAt = 0; radio = false; abA = -1L; abB = -1L
    }

    fun skipNext() {
        if (music) { if (songAt + 1 < songs.size) playSongAt(songAt + 1) else if (repeat == 1 && songs.isNotEmpty()) playSongAt(0); return }
        val n = next ?: return
        open(n, rest(n), implicit = queueImplicit)
        if (app.current is Screen.Watch) app.stack[app.stack.size - 1] = Screen.Watch(n.id)
    }

    // ------------------------------------------------------------------ speed per channel
    /** the speed this channel's videos start at: the one you chose for it, else your usual speed */
    fun speedFor(channelId: String): Float {
        val set = store.settings.value
        // M32 F14: with "Remember the speed for each channel" off, the saved channel speeds are kept but not used
        return if (set.speedPerChannel) set.channelSpeed[channelId] ?: set.speed else set.speed
    }

    /** the speed picked in the player: kept for this channel (or for everything, by Settings) */
    fun setSpeed(x: Float) {
        player.setSpeed(x)
        if (music) return
        val cid = video?.channelId.orEmpty()
        store.settings.update { set ->
            if (set.speedPerChannel && cid.isNotEmpty()) {
                set.copy(channelSpeed = if (x == set.speed) set.channelSpeed - cid else set.channelSpeed + (cid to x))
            } else set.copy(speed = x)
        }
    }

    // ------------------------------------------------------------------ A-B repeat
    /** first press: A here; second: B here, and the part repeats; third: off */
    fun abStep() {
        val pos = player.state.value.positionMs
        when {
            abB > 0 -> { abA = -1L; abB = -1L; app.toast(tr("A-B repeat off")) }
            abA >= 0 && pos > abA + 500 -> { abB = pos; app.toast(tr("Repeating {a} to {b}").replace("{a}", durationMs(abA)).replace("{b}", durationMs(abB))) }
            else -> { abA = pos; app.toast(tr("A set at {t}. Choose A-B repeat again where it should end.").replace("{t}", durationMs(pos))) }
        }
    }

    fun abOff() { abA = -1L; abB = -1L }

    // ------------------------------------------------------------------ music
    /** plays [list] from [at] as music; [radio]: when it runs low, songs like the last one are added */
    fun playSongs(list: List<Song>, at: Int = 0, radio: Boolean = false, shuffled: Boolean = false) {
        if (list.isEmpty()) return
        var l = list
        var i = at.coerceIn(0, list.size - 1)
        // M32 F13: only the song at [i] is taken out (List.minus took every copy of an equal song away)
        if (shuffled) { l = shuffledFrom(l, i); i = 0 }
        // M32 F13: a radio still asking for the queue that was replaced adds nothing to this one
        queueGen++; radioJob?.cancel()
        music = true; songs = l; songAt = i; this.radio = radio; shuffle = shuffled
        songFails = 0
        playSongAt(i)
        // a single song: its radio follows it
        if (radio && l.size < 3) moreRadio()
    }

    /** one song, then songs like it */
    fun playRadio(s: Song) = playSongs(listOf(s), 0, radio = true)

    fun playSongAt(i: Int) {
        val s = songs.getOrNull(i) ?: return
        songAt = i
        music = true
        store.rememberSong(s.meta())
        openVideo(s.video(), emptyList(), null, asSong = true)
        if (radio && songs.size - i <= 3) moreRadio()
    }

    fun previous() {
        if (!music) { player.seekTo(0); return }
        // as music players do: a song more than a few seconds in starts over, else the one before
        if (player.state.value.positionMs > 4000 || songAt == 0) player.seekTo(0) else playSongAt(songAt - 1)
    }

    fun toggleShuffle() {
        if (!music) return
        shuffle = !shuffle
        if (shuffle) {
            val head = songs.take(songAt + 1)
            songs = head + songs.drop(songAt + 1).shuffled()
        }
    }

    /** the queue's songs after this one, to reorder or remove (the Up next list) */
    fun removeSong(i: Int) {
        if (i == songAt || i !in songs.indices) return
        songs = songs.toMutableList().also { it.removeAt(i) }
        if (i < songAt) songAt--
    }

    /** "Play next" on a song: right after the one playing */
    fun playNext(s: Song) {
        if (!music || songs.isEmpty()) { playSongs(listOf(s)); return }
        val rest = songs.filterIndexed { j, x -> j <= songAt || x.id != s.id }
        songs = rest.take(songAt + 1) + s + rest.drop(songAt + 1)
    }

    /** the queue was made by hand with Play next / Add to queue (#59): it stays until it has played or playback stops */
    var ownQueue by mutableStateOf(false)

    /** full screen locked: touches don't reach the controls until the lock is tapped */
    var locked by mutableStateOf(false)

    /** a video's ⋮ menu: right after the one playing (nothing playing: it plays now) */
    fun queueNext(v: Video) {
        if (video == null || music) { app.watch(v); return }
        // the rest of the list this video was opened from is not a queue you made: yours starts here (#66)
        val mine = if (ownQueue) queue else emptyList()
        queue = listOf(v) + mine.filter { it.id != v.id }
        ownQueue = true
    }

    fun queueAdd(v: Video) {
        if (video == null || music) { app.watch(v); return }
        val mine = if (ownQueue) queue else emptyList()
        queue = if (mine.any { it.id == v.id }) mine else mine + v
        ownQueue = true
    }

    /** the queue reordered by hand (#85): dragged by its handle, or Move up / Move down */
    fun moveInQueue(from: Int, to: Int) {
        val v = queue.getOrNull(from) ?: return      // M39: by its place: a video can be in the queue twice, and both used to move or go
        val rest = queue.filterIndexed { i, _ -> i != from }
        queue = rest.take(to.coerceIn(0, rest.size)) + v + rest.drop(to.coerceIn(0, rest.size))
        ownQueue = true
    }

    /** the queue in a new order; what plays now stays */
    fun shuffleQueue() {
        if (queue.size < 2) return
        queue = queue.shuffled()
        ownQueue = true
    }

    /** the queue made by hand, gone; the list this video came from isn't brought back */
    fun clearQueue() {
        queue = emptyList()
        ownQueue = false
    }

    fun unqueueAt(i: Int) {
        if (i !in queue.indices) return
        queue = queue.filterIndexed { at, _ -> at != i }
        if (queue.isEmpty()) ownQueue = false
    }

    fun addToQueue(s: Song) {
        if (!music || songs.isEmpty()) { playSongs(listOf(s)); return }
        if (songs.drop(songAt + 1).none { it.id == s.id }) songs = songs + s
    }

    private var radioJob: Job? = null
    /** M32 F13: counts replaced music queues (playSongs, close) */
    private var queueGen = 0
    private fun moreRadio() {
        if (radioJob?.isActive == true) return
        val seed = songs.lastOrNull() ?: return
        val gen = queueGen
        radioJob = app.scope.launch {
            val more = runCatching { Music.radio(seed.id) }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; emptyList() }
            if (gen != queueGen || !music) return@launch
            val have = songs.map { it.id }.toHashSet()
            val add = more.filter { it.id !in have }
            if (add.isNotEmpty()) songs = songs + add
        }
    }

    /** music: the same song with its picture ("Watch video"), from where it is */
    fun showVideo() {
        if (!music || withVideo) return
        withVideo = true
        replay(player.state.value.positionMs)
    }

    /** music: back to the song alone after [showVideo], from where it is (the sound only when that is set) */
    fun hideVideo() {
        if (!music || !withVideo) return
        withVideo = false
        replay(player.state.value.positionMs, autoplay = player.state.value.playing)
    }
}

fun Song.meta() = SongMeta(id, title, artist, artistId, album, albumId, lengthSec, art)
fun SongMeta.song() = Song(id, title, artist, artistId, album, albumId, len, art)

/** how long a suggested next video is counted down on the player before it starts */
const val UP_NEXT_MS = 5000L

/** the quality cap [q] (1080 for 1080p; 0: none) as a frame height for [s]: a quality names a picture's short
 *  side, so a vertical one (a Short at 1080p is 1080x1920) may be as tall as its shape makes it */
fun heightCap(s: Stream, q: Int): Int {
    if (q <= 0) return Int.MAX_VALUE
    val f = s.video.filter { it.width > 0 && it.height > it.width }.maxByOrNull { it.height } ?: return q
    return q * f.height / f.width
}

/**
 * M34 F4: whether a song that failed with [kind] gives way to the next one by itself: only one YouTube won't play here at all (an age check,
 * unavailable), never for a dropped connection or a sign-in check (the next would fail too), and after five in a row it stops (a radio never ends)
 */
internal fun skipsSong(kind: YtError.Kind?, at: Int, size: Int, fails: Int): Boolean =
    (kind == YtError.Kind.AGE || kind == YtError.Kind.UNAVAILABLE) && at + 1 < size && fails < 5

/** M32 F13: the song at [i] first, then every OTHER entry in a random order (a song that is in the list twice keeps its second copy) */
internal fun <T> shuffledFrom(list: List<T>, i: Int, rnd: kotlin.random.Random = kotlin.random.Random): List<T> =
    listOf(list[i]) + list.filterIndexed { j, _ -> j != i }.shuffled(rnd)
