package app.ytlite.ui

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import app.ytlite.engine.Account
import app.ytlite.engine.Quality
import app.ytlite.engine.ScrollGate
import app.ytlite.engine.Stream
import app.ytlite.engine.Sys
import app.ytlite.engine.Video
import app.ytlite.engine.YouTube
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import kotlin.coroutines.CoroutineContext

/**
 * Settings → About → Performance test: the measuring Claude asks for (see HANDOFF.md, "M6 measurement protocol"), done by the app itself, so
 * the person only sends the finished report. It scrolls the lists, opens two videos (one at 30 frames a second, one at 60), plays the 60 fps one
 * under each decoder setting, and writes down how many frames the window and the video decoder dropped, what the late frames spent their time
 * on, how long the first picture took, the memory, the heat. Nothing here changes a stored setting, and nothing it opens or searches is
 * remembered ([app.ytlite.data.Store.quiet]).
 *
 * Every part is its own step with its own time limit ([PerfRunner]): one that fails or runs over is written into the report and the test goes
 * on. The report is kept in a file after every step, so a test that is cut short still leaves what it had.
 *
 * Scrolling is done by the app (the list's own scrollBy, a step a frame), not by an injected touch: it exercises composing, layout, drawing
 * and the GPU the way a finger does, but not the touch handling nor the touch boost the tablet may give a finger: the last step ([fingerFlicks])
 * is the one exception and asks for a real finger. The two videos are found by searching and looking at the formats each offers, then kept
 * ([VIDEOS_FILE]) so every later test plays the same two.
 */
class PerfTest(private val app: AppState) {
    private val platform get() = app.platform
    private val store get() = app.store

    /** the page asking "Run the test?" is open */
    var asking by mutableStateOf(false)
    var running by mutableStateOf(false); private set
    /** "5 of 18: Home, scrolling slowly" */
    var status by mutableStateOf(""); private set
    var stepNo by mutableIntStateOf(0); private set
    var stepTotal by mutableIntStateOf(0); private set
    /** the report of the test that just ended; its page shows it until it is closed */
    var result by mutableStateOf<String?>(null)

    private var job: Job? = null
    private var writer: Job? = null
    @Volatile private var stopWhy: String? = null

    // what the test keeps while it goes
    private val phases = mutableListOf<PerfPhase>()
    private val failures = mutableListOf<String>()
    private var peakMb = 0
    private var tempStart: Double? = null
    private var tempMax: Double? = null
    private var startedAt = 0L
    private var startNow = DeviceNow()
    private var readyAfterMs = -1L
    private var picks = Picks()
    /** a video's streams were answered once since the app started: the link solver is read */
    private var streamsWarm = false
    /** the page whose list the test scrolls: Home, or a search where Home has no list */
    private var page: Screen = Screen.Home
    private var pageNote = ""
    /** the CPU and GPU clocks read once a second while the test runs (when, reading): each part takes the readings of its own time */
    private val clockLog = ArrayList<Pair<Long, ClockReading>>()
    private var clocker: Job? = null
    private var clockFacts = ""
    /** how long the steps of the last slow scroll took, until the part that scrolled it has been written down */
    private var scrollSteps: StepTimes? = null
    /** the head line about screen readers (what makes Compose walk the whole screen tree), read at the start */
    private var readers = ""
    /** a sentence a part's body wants in its note, taken by [phase] when the part is written down */
    private var partNote = ""
    /** the head line about the compilation of the app's code (is the baseline profile in effect), read at the start */
    private var compiled = ""
    /** the graphics chip's timings, read at the start (Platform.gpuProbe) */
    private var gpu = ""
    /** the last step wants the person's finger on the list: the banner then takes no touch and says what to do (PerfTestUi.kt) */
    var handsOn by mutableStateOf(false); private set
    /** what the banner says during that step; "" the rest of the time (it shows [status]) */
    var ask by mutableStateOf(""); private set

    private class Picks(val a: String? = null, val b: String? = null)

    /** what the picture comparison learned, and the runner that drives it (made by its first pass; its cache folder goes in [restore]) */
    private var pictureLog = PictureLog()
    private var pictureRun: PictureRun? = null
    /** the parts that were chosen when the test started (the dialog's boxes cannot change while it runs, but the report should not depend on that) */
    private var ranSpeed = true
    private var ranPictures = true

    /** Start is pressed: [ctx] is the one of the page's own scope, which carries the frame clock the scrolling waits on */
    fun start(ctx: CoroutineContext) {
        if (running) return
        val clock = ctx[MonotonicFrameClock]
        if (clock == null) { app.toast(tr("The test can't start from here")); return }
        if (app.casting.link != null) { app.toast(tr("Stop casting first")); return }
        if (!doSpeed && !doPictures) return
        asking = false
        result = null
        phases.clear(); failures.clear()
        runCatching { pictureRun?.clean() }
        pictureRun = null; pictureLog = PictureLog(); ranSpeed = doSpeed; ranPictures = doPictures
        peakMb = 0; tempStart = null; tempMax = null; readyAfterMs = -1L; pageNote = ""; picks = Picks(); stopWhy = null
        synchronized(clockLog) { clockLog.clear() }
        clockFacts = ""; scrollSteps = null; readers = ""; partNote = ""; compiled = ""; gpu = ""
        handsOn = false; ask = ""
        startedAt = Sys.monoMs()
        running = true
        status = tr("Starting…")
        // UNDISPATCHED: the body (and so its try / finish) is entered here and now, so no Stop, Back or onStop can cancel it before it starts
        job = app.scope.launch(clock, start = CoroutineStart.UNDISPATCHED) {
            var why = "finished"
            try {
                val steps = steps()
                stepTotal = steps.size
                PerfRunner(
                    onStep = { i, title -> stepNo = i + 1; status = "${i + 1} / ${steps.size}: " + title },
                    onFail = { title, because -> failures += "$title: $because" },
                    // replaced by finish(): a file that still says this was left by a test the app did not get to the end of
                    afterStep = { save(text("interrupted: the app was closed or stopped by Android before the test ended; this is what it had until then")) },
                    restore = { restore() },
                ).run(steps)
            } catch (e: CancellationException) {
                why = "stopped: " + (stopWhy ?: "cancelled")
            } catch (e: Throwable) {
                why = "stopped by an error: " + (e::class.simpleName ?: "error") + (e.message?.let { ": " + it.take(160) } ?: "")
            }
            withContext(NonCancellable) { finish(why) }
        }
    }

    /** the Stop button, Back, or the app leaving the screen */
    fun stop(why: String) {
        if (!running) return
        stopWhy = why
        job?.cancel()
    }

    /** the saved report of the last test, or null when there is none */
    suspend fun lastSaved(): String? = withContext(Sys.IO) {
        runCatching { FileSystem.SYSTEM.read(platform.dataDir / REPORT_FILE) { readUtf8() } }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    // ------------------------------------------------------------------------------------------------ the steps

    /** the parts the person chose in the start dialog (Settings -> About -> Performance test): the speed measurements, the picture comparison, and whether its pictures are kept */
    var doSpeed by mutableStateOf(true)
    var doPictures by mutableStateOf(true)
    var keepPictures by mutableStateOf(true)

    private fun steps(): List<PerfStep> {
        val speed = doSpeed
        val pictures = doPictures
        val out = ArrayList<PerfStep>()
        out += PerfStep("Getting ready", 30_000) { prepare() }
        if (speed) out += listSteps()
        // video A is needed by both; video B (60 fps) only by the speed measurements
        out += PerfStep("Finding the test videos", 240_000) { pickVideos(needB = speed) }
        if (speed) out += videoSteps()
        if (pictures) out += pictureSteps()
        if (speed) out += lastSteps()
        return out
    }

    private fun listSteps(): List<PerfStep> = listOf(
        PerfStep("Waiting for the list on Home", 90_000) { findList() },
        PerfStep("Sitting still on the list page (10 s)", 30_000) { idle() },
        PerfStep("Scrolling slowly, first pass (15 s)", 45_000) { scrollPass("Scrolling slowly, first pass (pictures still arriving)", tabsMove = false) },
        PerfStep("Scrolling slowly, tabs stay (15 s)", 45_000) { scrollPass(PerfTitles.STAY, tabsMove = false) },
        PerfStep("Scrolling slowly, tabs hide and show (15 s)", 45_000) { scrollPass(PerfTitles.HIDE_SHOW, tabsMove = true) },
        PerfStep("Fast flicks (about 15 s)", 60_000) { flickPass(PerfTitles.FLICKS, 6) },
        PerfStep("Search results (about 30 s)", 120_000) { searchPass() },
        PerfStep("Where the time goes, scrolling watched from inside (about 50 s)", 150_000) { profile() },
        // the same list again under other conditions, after everything above so that what came before them is the same as in the report before
        PerfStep("Scrolling slowly, tabs stay, a second time (15 s)", 60_000) { stayAgain() },
        PerfStep("Scrolling slowly, tabs hidden all the time (15 s)", 60_000) { hiddenAllTheTime() },
        PerfStep("Fast flicks again, then with the scroll boost, then with the CPU held busy (about 45 s)", 150_000) { flicksHeld() },
    )

    private fun videoSteps(): List<PerfStep> = listOf(
        PerfStep("Video A in the video page (60 s)", 150_000) { videoA1() },
        PerfStep("Video A full screen (30 s)", 70_000) { videoA2() },
        PerfStep("Video A in the mini player, list scrolling (about 30 s)", 100_000) { videoA3() },
        PerfStep("Video A opened again from the mini player (10 s)", 45_000) { videoA4() },
        // 60 fps video B (1.13.0): the 1.12.0 report settled the rest (the paced release lifted the own renderer from 90 % to 99-100 % of the released pictures, the
        // processor hold gave nothing, the TextureView shows at most about 40 a second), so only the parts that guard it stay: the own renderer as a person gets it (the
        // ladder at work) in the video page and full screen, and the SurfaceView, which shows every picture, as the reference. The other pacing rungs and the TextureView
        // can be forced again with videoB(..., pace = GlPace.OFF / LEAD / HOLD) and videoB("...", gl = false) when a build changes them.
        PerfStep("Video B (60 fps), own sharp picture, automatic (the ladder at work, 45 s)", 130_000) { videoB("own sharp picture, H.264, automatic", async = false, other = false, half = HalfRate.OFF, codec = "h264", even = true, gl = true, pace = GlPace.AUTO) },
        PerfStep("Video B, H.264, the other video picture (45 s)", 130_000) { videoB("", async = false, other = true, half = HalfRate.OFF, codec = "h264", even = true) },
        // the way a video is mostly watched: full screen
        PerfStep("Video B (60 fps) full screen, own sharp picture, automatic (30 s)", 110_000) { videoB("own sharp picture, H.264, automatic", async = false, other = false, full = true, half = HalfRate.OFF, codec = "h264", even = true, gl = true, pace = GlPace.AUTO) },
    )

    /**
     * The picture comparison (1.14.0): video A paused on the same frames under different settings, stills read back and measured ([PictureRun]). Two passes, one for each way
     * the picture can reach the screen that a still can be read from; the first also reads the reference's decoded frames, the second is set against the first's stills.
     */
    private fun pictureSteps(): List<PerfStep> = listOf(
        PerfStep("Pictures: the sharper video picture (TextureView), video page and full screen (about 3 minutes)", 480_000) { picturePass(PicturePath.TEXTURE) },
        PerfStep("Pictures: the own sharp picture, video page and full screen (about 3 minutes)", 480_000) { picturePass(PicturePath.OWN) },
    )

    private suspend fun picturePass(path: String) {
        val a = picks.a ?: throw PerfSkip("no 30 fps test video was found")
        // the page the video opens over: the app's own first page (the speed test's `page` is only set once its list steps have run)
        val run = pictureRun ?: PictureRun(app, { id -> openAndWait(id) }, { closeVideo() }, { app.stack.clear(); app.stack.add(homeRoot) }, pictureLog).also { pictureRun = it }
        run.keep = keepPictures
        try {
            run.pass(path, a)
        } finally {
            // what a video part that comes after this one expects: the switches as Settings say (the pass forced the sharper picture, no half rate, no even timing), the memory
            // looked at while the decoder is still there, a cancellation or timeout not replaced by a failure of closing the video
            runCatching { sample() }
            runCatching { if (app.fullscreen) app.setFull(false) }
            runCatching { closeVideo() }
            runCatching { playerSwitchesBack() }
        }
    }

    private fun lastSteps(): List<PerfStep> = listOf(
        // last, so that no video part before it has seen video B opened once already (its streams, its connection): they stay as they were in the report before
        PerfStep("Opening video B, watched from inside (about 10 s)", 60_000) { openBWatched() },
        // the only step that needs the person, so it is the last: nothing before it waits for anyone, and when nobody comes it is skipped and the report is whole
        PerfStep("Your turn: flick the list with your finger (about 1 minute)", 330_000) { fingerFlicks() },
    )

    private val homeRoot: Screen get() = if (store.settings.value.homeOff) Screen.Subs else Screen.Home

    private suspend fun prepare() {
        platform.keepScreenOn(true)
        // the person's own video is closed first, with the resume point it has earned (the store is quiet only from the next line on)
        app.playback.close()
        store.quiet = true
        // the scroll boost is off in every part that does not say it is on (the parts of 1.5.0 had none; the numbers stay comparable)
        app.scrollBoostForced = false
        if (app.fullscreen) app.setFull(false)
        app.ahead.clear(); app.lastMove = 0
        app.stack.clear(); app.stack.add(homeRoot)
        app.perfBars?.invoke(true)
        startNow = withContext(Sys.IO) { platform.deviceNow() }
        tempStart = startNow.temperatureC; tempMax = startNow.temperatureC
        peakMb = withContext(Sys.IO) { platform.memoryMb() }
        clockFacts = withContext(Sys.IO) { runCatching { platform.clockFacts() }.getOrDefault("") }
        readers = withContext(Sys.IO) { runCatching { platform.screenReaders() }.getOrDefault("") }
        compiled = withContext(Sys.IO) { runCatching { platform.compilation() }.getOrDefault("") }
        gpu = withContext(Sys.IO) { runCatching { platform.gpuProbe() }.getOrDefault("") }
        // the clocks, once a second, on a thread of their own: reading two small files costs no frame anything
        clocker?.cancel()
        clocker = app.scope.launch(Sys.IO) {
            while (isActive) {
                runCatching { platform.clocks() }.getOrNull()?.let { r -> synchronized(clockLog) { if (clockLog.size < CLOCK_LOG_MAX) clockLog += Sys.monoMs() to r } }
                delay(1000)
            }
        }
        delay(500)
    }

    /** what the clocks were while the part that began at [t0] ran; null when none could be read */
    private fun clocksSince(t0: Long): ClockStats? = ClockStats.of(synchronized(clockLog) { clockLog.filter { it.first >= t0 }.map { it.second } })

    /**
     * the memory and the heat, looked at between the measured parts (never during one: the memory figure takes the app's memory lock, which would
     * show up as late frames); [dev] when the caller has the tablet's state already
     */
    private fun sample(dev: DeviceNow = platform.deviceNow()) {
        runCatching {
            val mb = platform.memoryMb()
            if (mb > peakMb) peakMb = mb
            dev.temperatureC?.let { t -> if (tempMax == null || t > tempMax!!) tempMax = t }
        }
    }

    /** Home's list, or, where Home shows none (switched off, asking for topics first, not loaded), a search's: the rest of the test scrolls that one */
    private suspend fun findList() {
        val t0 = Sys.monoMs()
        var g = if (store.settings.value.homeOff) null else awaitList(60_000)
        if (g != null) {
            page = Screen.Home
        } else {
            pageNote = if (store.settings.value.homeOff) "Home is switched off in Settings" else "Home showed no list within 60 s"
            page = Screen.Search(LIST_QUERY)
            app.stack.clear(); app.stack.add(page)
            g = awaitList(25_000)
        }
        readyAfterMs = Sys.monoMs() - t0
        phases += PerfPhase(
            "The list the test scrolls", seconds = (readyAfterMs / 1000).toInt(),
            note = (if (g != null) "The list (${if (page == Screen.Home) "Home" else "a search"}) was ready ${seconds(readyAfterMs)} after the test began." else "No list appeared.") +
                (if (pageNote.isNotEmpty()) " $pageNote, so a search is used." else ""),
        )
        if (g == null) throw PerfSkip("no list showed within the time (network?)")
    }

    private suspend fun idle() {
        awaitList(10_000) ?: throw PerfSkip("the list was gone")
        phase("Sitting still on the list page") { delay(10_000) }
    }

    /** the tabs slide away only with "Hide the tabs while scrolling" on (App.kt: `autoHide`); with it off nothing the test does to them shows */
    private fun barsCanHide(): Boolean = TOUCH && store.settings.value.autoHideNav

    private suspend fun scrollPass(title: String, tabsMove: Boolean) {
        val g = awaitList(15_000) ?: throw PerfSkip("the list was gone")
        rewind(g)
        // a part that was meant to move the tabs and cannot is named for what it was, so that no comparison reads it as one in which they moved
        val named = if (tabsMove && title == PerfTitles.HIDE_SHOW && !barsCanHide()) PerfTitles.HIDE_SHOW_STUCK else title
        phase(named, scrolling = true) { slowScroll(g, 15_000, tabsMove) }
    }

    private suspend fun flickPass(title: String, n: Int) {
        val g = awaitList(15_000) ?: throw PerfSkip("the list was gone")
        rewind(g)
        phase(title, scrolling = true) { flickScroll(g, n, tabsMove = true) }
    }

    private suspend fun searchPass() {
        // the page in front is replaced on the next frame, not now: until then PerfScroll still holds the list being left, so it is told apart
        val leaving = PerfScroll.target
        app.go(Screen.Search(SEARCH_QUERY))
        val g = awaitList(60_000, except = leaving) ?: throw PerfSkip("the search showed no list within 60 s")
        rewind(g)
        phase("Search results, scrolling slowly", scrolling = true) { slowScroll(g, 15_000, tabsMove = true) }
        rewind(g)
        phase("Search results, fast flicks", scrolling = true) { flickScroll(g, 4, tabsMove = true) }
    }

    /**
     * the same three scrolls again with a sampler looking at the UI thread's stack every 20 ms: what it spends its time on is in the report beside
     * the frame times. Run on a list whose pictures are already in the cache, so what is seen is the app's own work and not the network's.
     */
    private suspend fun profile() {
        val g = backOnList()
        rewind(g)
        phase("Watched from inside: scrolling slowly, tabs stay in place", scrolling = true, profiled = true) { slowScroll(g, 12_000, tabsMove = false) }
        rewind(g)
        phase("Watched from inside: scrolling slowly, tabs hide and show", scrolling = true, profiled = true) { slowScroll(g, 12_000, tabsMove = true) }
        rewind(g)
        phase("Watched from inside: fast flicks, tabs hide and show", scrolling = true, profiled = true) { flickScroll(g, 5, tabsMove = true) }
    }

    /** the list the test scrolls (Home, or the search standing in for it) in front again after the pages in between */
    private suspend fun backOnList(): PerfList {
        // the list of the page left is told apart, unless the page in front is the one asked for (then nothing is replaced)
        val leaving = PerfScroll.target.takeIf { app.current != page }
        app.stack.clear(); app.stack.add(page)
        return awaitList(30_000, except = leaving) ?: throw PerfSkip("the list was gone")
    }

    /**
     * The slow scroll with the tabs staying in place, once more, after the one with the tabs hiding and showing: the first report had "stay" at
     * three times the late frames of "hide and show" and could not tell the tabs from the order the passes ran in. Equal to the first "stay" pass
     * if the tabs on the screen are what costs the frames; as low as the others if it was warming up.
     */
    private suspend fun stayAgain() {
        val g = backOnList()
        rewind(g)
        phase(PerfTitles.STAY_AGAIN, scrolling = true) { slowScroll(g, 15_000, tabsMove = false) }
    }

    /** the slow scroll with the tabs (the top bar and the bottom bar) hidden the whole time: nothing of them is drawn, and they never move */
    private suspend fun hiddenAllTheTime() {
        if (!barsCanHide()) throw PerfSkip("\"Hide the tabs while scrolling\" is off in Settings, so the tabs cannot be hidden")
        val g = backOnList()
        rewind(g)
        app.perfBars?.invoke(false)
        try {
            delay(800)      // the bars slide out
            phase(PerfTitles.HIDDEN, scrolling = true) { slowScroll(g, 15_000, tabsMove = false) }
        } finally {
            app.perfBars?.invoke(true)
        }
    }

    /**
     * The scroll boost forced on or off ([AppState.scrollBoostForced]) for the parts that must run one way or the other. The app asks for the boost
     * only when a list starts to move, so a list that is moving right now (a finger flicking across the border of two parts) is told at once, or the
     * first second or so of the part would carry the label of the part before it.
     */
    private fun boost(forced: Boolean?) {
        app.scrollBoostForced = forced
        if (ScrollGate.isMoving) runCatching { platform.boostCpu(app.scrollBoostOn()) }
    }

    /**
     * The fast flicks again, three ways in a row: plain, with the app's own scroll boost (what a person gets with the setting at its default), and with
     * one low-priority thread keeping a core busy all the time ([Platform.holdCpu]): a scroll the app makes itself gets none of the touch boost a finger's
     * does, and the flick parts ran at about 1.1 GHz of 2.0. They follow each other, not minutes apart, because the order of the parts alone moved the
     * slow scrolls' numbers before (the flicks of the first part are minutes earlier): a big drop from the plain one to the boosted or the held one, with
     * the clock up, says the clock was part of the cause. The plain part and the boosted one are next to each other; the held one is a part later (the
     * report says "a little apart"). The boost's own hold only lasts while a list moves; the held part's is the test's own and lasts the whole part.
     */
    private suspend fun flicksHeld() {
        val g = backOnList()
        rewind(g)
        phase(PerfTitles.FLICKS_AGAIN, scrolling = true) { flickScroll(g, 6, tabsMove = true) }
        // the app's own boost on its own: the same flicks with the clock held up only while the list moves (what a person gets with the setting at its default)
        rewind(g)
        boost(true)
        try {
            phase(PerfTitles.FLICKS_BOOSTED, scrolling = true) { flickScroll(g, 6, tabsMove = true) }
        } finally {
            boost(false)
        }
        rewind(g)
        platform.holdCpu(true)
        try {
            delay(1500)     // the governor follows the load within a few tens of ms; the clocks line says what it did
            phase(PerfTitles.FLICKS_HELD, scrolling = true) { flickScroll(g, 6, tabsMove = true) }
        } finally {
            platform.holdCpu(false)
        }
    }

    // ------------------------------------------------------------------------------------------------ the videos

    private suspend fun pickVideos(needB: Boolean = true) {
        val saved = readPicks()
        var a = saved.a?.takeIf { fits(it, thirty = true) }
        // a test of the pictures alone has no use for the 60 fps video: the one kept is looked at only when it is needed
        var b = saved.b?.takeIf { needB && fits(it, thirty = false) }
        // each video is kept the moment it is found: a search for the other that runs out of time must not lose it (the later steps use `picks`)
        picks = Picks(a, b)
        if (a == null) { a = find(A_QUERIES, thirty = true, not = b); picks = Picks(a, b); if (a != null) writePicks(Picks(a, saved.b)) }
        if (b == null && needB) { b = find(B_QUERIES, thirty = false, not = a); picks = Picks(a, b); if (b != null) writePicks(picks) }
        phases += PerfPhase(
            if (needB) "The two test videos" else "The test video", seconds = 0,
            note = "A (has a 720p H.264 picture at 30 fps or less): ${a ?: "none found"}. " + (if (needB) "B (has a 720p H.264 picture at 50 fps or more): ${b ?: "none found"}. " else "B (60 fps) was not needed for this test. ") +
                "The two are picked by those H.264 pictures; the codec that is played is the one Settings asks for (${store.settings.value.codec.ifEmpty { "automatic" }})." +
                (if (a == saved.a && (!needB || b == saved.b)) (if (needB) " Both were kept from an earlier test." else " It was kept from an earlier test.") else ""),
        )
        if (a == null || (needB && b == null)) throw PerfSkip("found: A ${a ?: "none"}" + (if (needB) ", B ${b ?: "none"}" else "") + " (the steps of a missing one are skipped)")
    }

    private suspend fun fits(id: String, thirty: Boolean): Boolean {
        val s = streamOf(id) ?: return false
        return suits(s, thirty)
    }

    private fun suits(s: Stream, thirty: Boolean): Boolean {
        if (s.lengthSec < (if (thirty) 240 else 120)) return false
        return if (thirty) PerfPick.isThirty(s, app.player::plays) else PerfPick.isSixty(s, app.player::plays)
    }

    private suspend fun find(queries: List<String>, thirty: Boolean, not: String?): String? {
        var probed = 0
        for (q in queries) {
            val found = try {
                YouTube.search(q, YouTube.Filter.VIDEOS).items
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                continue
            }
            for (v in found.filterIsInstance<Video>().filter { !it.live && !it.short && !it.members && it.id != not }.take(8)) {
                if (probed++ >= 24) return null
                val s = streamOf(v.id) ?: continue
                if (suits(s, thirty)) return v.id
            }
        }
        return null
    }

    /**
     * a video's streams (what the player would be handed), or null when YouTube says no or does not answer in time: 20 s, but the first
     * answer of a freshly started app waits for the link solver to be read (the sign-in check showed that taking its time), so it gets 60 s
     */
    private suspend fun streamOf(id: String): Stream? = try {
        withTimeout(if (streamsWarm) 20_000L else 60_000L) { Streams.get(app.scope, id) }.also { streamsWarm = true }
    } catch (e: TimeoutCancellationException) {
        // this probe's own limit gives null; the step's limit (the same exception type, thrown into this coroutine) must go on up
        currentCoroutineContext().ensureActive()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun videoA1() {
        val a = picks.a ?: throw PerfSkip("no 30 fps test video was found")
        app.stack.clear(); app.stack.add(page)
        val t0 = Sys.monoMs()
        platform.perfBegin()
        var first = -1L
        var note = ""
        try {
            first = openAndWait(a)
            note = if (first < 0) noPicture() else playFor(60)
        } finally {
            record("Video A (30 fps) in the video page", a, "", t0, null, first, note)
        }
    }

    private suspend fun videoA2() {
        val a = openVideoA()
        val before = stats(a)
        val t0 = Sys.monoMs()
        platform.perfBegin()
        var note = ""
        try {
            app.setFull(true)
            note = playFor(30)
        } finally {
            record("Video A (30 fps) full screen", a, "", t0, before, null, note)
            app.setFull(false)
        }
        delay(1500)
    }

    private suspend fun videoA3() {
        val a = openVideoA()
        app.back(false)                   // the video page folds into the mini player
        delay(1500)
        val g = awaitList(30_000) ?: throw PerfSkip("no list behind the mini player")
        rewind(g)
        val before = stats(a)
        val t0 = Sys.monoMs()
        scrollSteps = null
        platform.perfBegin()
        var note = ""
        try {
            slowScroll(g, 15_000, tabsMove = true)
            flickScroll(g, 4, tabsMove = true)
            note = "The video played in the mini player the whole time."
        } finally {
            record("Scrolling the list while video A plays in the mini player", a, "", t0, before, null, note, scrolling = true)
        }
    }

    private suspend fun videoA4() {
        val a = openVideoA()
        val before = stats(a)
        val t0 = Sys.monoMs()
        platform.perfBegin()
        var note = ""
        try {
            app.go(Screen.Watch(a))       // the mini player opens into the video page again
            note = playFor(10)
        } finally {
            record("Video A opened again from the mini player", a, "", t0, before, null, note)
            closeVideo()
        }
    }

    /**
     * What the UI thread does while a video page opens: the first frames of every video part took 130 to 300 ms and nothing said what in. The
     * sampler watches from the press on until four seconds after it (the page sliding in, its first composition, the player being prepared).
     */
    private suspend fun openBWatched() {
        val b = picks.b ?: throw PerfSkip("no 60 fps test video was found")
        closeVideo()
        // the parts before this one forced their own settings (the last of them left the own renderer on or off as its own settings said): opening a video here is what the person gets
        app.player.setGlPicture(store.settings.value.glPicture)
        app.player.setGlPace(GlPace.AUTO)
        app.stack.clear(); app.stack.add(page)
        delay(1500)
        phase("Opening video B, watched from inside (the first 4 s after the press)", profiled = true) {
            val t0 = Sys.monoMs()
            val first = openAndWait(b, limitMs = 20_000)
            partNote = if (first >= 0) "The first picture came ${seconds(first)} after the press." else noPicture(20)
            delay((4000 - (Sys.monoMs() - t0)).coerceAtLeast(300))
        }
        closeVideo()
    }

    // ------------------------------------------------------------------------------------------------ the person's turn

    /**
     * The last step, the only one that needs a person: a real finger on the list, three times 15 s with the scroll boost forced off, on, off. A scroll
     * the app makes by itself gets none of the touch boost the tablet may give a finger, so the programmatic flicks cannot say whether the processor's
     * clock lags under a real one; this can (the clock of the parts without the boost), and whether the app's boost adds anything to a finger's flicks.
     * It waits [FINGER_WAIT_MS] for the first touch; when nobody comes it is skipped and the report is whole without it. Nothing a finger does here is
     * remembered ([app.ytlite.data.Store.quiet]): a card that is touched opens a video that is closed again, and the list is brought back.
     */
    private suspend fun fingerFlicks() {
        if (!TOUCH) throw PerfSkip("this device has no touch screen")
        startPlace(listAgain())
        PerfTouch.seen = false
        PerfTouch.waiting = true
        handsOn = true
        app.toast(tr("Your turn: flick the list with your finger"))
        // a buzz as well, for a person who looked away (a tablet without a vibration motor says no and nothing happens)
        runCatching { platform.vibrate(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress) }
        try {
            // short: the banner shows three lines of 12 sp beside the Stop button
            ask = tr("Your turn: flick the list with your finger, as you normally scroll. Waits 3 min. Back or Stop ends the test.")
            val t0 = Sys.monoMs()
            while (!PerfTouch.seen && Sys.monoMs() - t0 < FINGER_WAIT_MS) delay(50)
            if (!PerfTouch.seen) throw PerfSkip("nobody touched the tablet within ${FINGER_WAIT_MS / 60_000} minutes (this is the one step that needs a person)")
            PerfTouch.waiting = false
            val modes = listOf(PerfTitles.FINGER_PLAIN to false, PerfTitles.FINGER_BOOSTED to true, PerfTitles.FINGER_PLAIN_AGAIN to false)
            for ((i, m) in modes.withIndex()) fingerPart(i + 1, modes.size, m.first, m.second)
        } finally {
            PerfTouch.waiting = false
            handsOn = false
            ask = ""
            boost(false)
        }
    }

    /**
     * The list of the page in front with nothing open over it. A card touched in the middle of the flicking opened a video, whole or folded into the
     * mini player (back arrow), and that video would go on playing under the parts that follow: it is closed first.
     */
    private suspend fun listAgain(): PerfList {
        if (app.current == page && app.playback.video == null) PerfScroll.target?.takeIf { it.ready }?.let { return it }
        closeVideo()
        return backOnList()
    }

    /**
     * Where the person starts: the list a little way down (two screens), so that a first flick downward is a scroll and never the pull from the top
     * that reloads the page (a feed that reloads in the middle of the first part is not what the part is for).
     */
    private suspend fun startPlace(g: PerfList) {
        rewind(g)
        g.state.animateScrollBy(g.height() * 2f, tween(600, easing = LinearOutSlowInEasing))
        delay(400)
    }

    /** one part of the finger step: the frames of the window, how long the list really moved, and the clock; the person goes on flicking across parts */
    private suspend fun fingerPart(n: Int, of: Int, title: String, withBoost: Boolean) {
        // a card touched in the middle of the flicking opened a video: it is closed and the list brought back before the next part
        val brought = app.current != page || app.playback.video != null || PerfScroll.target?.ready != true
        val g = listAgain()
        if (brought) startPlace(g)
        boost(withBoost)
        phase(title, scrolling = true) {
            val t0 = Sys.monoMs()
            var looks = 0
            var moving = 0
            var cut = -1L
            while (true) {
                val left = FINGER_PART_MS - (Sys.monoMs() - t0)
                if (left <= 0) break
                ask = tr("Your turn, part") + " $n / $of: " + tr("keep flicking the list up and down") + " (${(left + 999) / 1000} s)"
                if (app.current != page || app.playback.video != null) { cut = Sys.monoMs() - t0; break }
                delay(100)
                looks++
                if (g.state.isScrollInProgress) moving++
            }
            partNote = "Flicked by a person's finger; the test switched the scroll boost ${if (withBoost) "ON" else "OFF"} for this part. " +
                "The list was moving in $moving of $looks looks taken every 0.1 s (about ${moving / 10} s of ${FINGER_PART_MS / 1000})." +
                if (cut >= 0) " The page was left or a video was opened after ${cut / 1000} s (a card or a tab was touched), so this part is shorter." else ""
        }
    }

    /**
     * [gl]: the own renderer for this part (true), never (false: the part is the same whatever Settings says), or as Settings says (null);
     * [pace]: how its pictures are paced ([GlPace.AUTO], [GlPace.OFF], [GlPace.LEAD] or [GlPace.HOLD]), only for the own renderer
     */
    private suspend fun videoB(config: String, async: Boolean, other: Boolean, full: Boolean = false, half: String? = null, codec: String? = null, even: Boolean? = null, gl: Boolean? = false, pace: String = GlPace.AUTO) {
        val b = picks.b ?: throw PerfSkip("no 60 fps test video was found")
        if (async && !app.player.canAsyncDecode) throw PerfSkip("Smoother video decoding does not exist on this Android version")
        if (gl == true && !app.player.canGlPicture) throw PerfSkip("the own sharp picture does not exist on this Android version")
        if (other && !app.player.canPickSurface) throw PerfSkip("the choice of video picture does not exist on this Android version")
        val (texture, named) = pictureFor(store.settings.value.textureSurface, other)
        val config = if (named != null && codec != null) "$named, ${codec.uppercase()}" else named ?: config
        closeVideo()
        // the two settings are set for this run only (the player's own switches; the stored settings are never written) and put back at the end
        app.player.setAsyncDecode(async)
        app.player.setTextureSurface(texture)
        // 60 fps on the sharper picture: every picture, every second one, or what Settings says (automatic: it may switch on after a few seconds)
        app.player.setHalfRate(half ?: store.settings.value.halfRate)
        // the codec this part plays (as a codec picked in the video's own menu: the faster-decoder rule leaves it alone) and the picture timing
        app.playback.codecFor = codec?.let { b to it }
        app.player.setEvenTiming(even ?: store.settings.value.evenTiming)
        app.player.setGlPicture(gl ?: store.settings.value.glPicture)
        app.player.setGlPace(pace)
        app.stack.clear(); app.stack.add(page)
        delay(1000)
        val t0 = Sys.monoMs()
        platform.perfBegin()
        var first = -1L
        var note = ""
        try {
            first = openAndWait(b)
            if (full && first >= 0) app.setFull(true)
            note = if (first < 0) noPicture() else playFor(if (full) 30 else 45)
        } finally {
            record(if (full) "Video B (60 fps) full screen" else "Video B (60 fps) in the video page", b, config, t0, null, first, note)
            if (full) runCatching { app.setFull(false) }
            closeVideo()
            app.playback.codecFor = null
        }
    }

    /** video A, still open from the step before; the steps that follow the first one need it */
    private fun openVideoA(): String {
        val a = picks.a ?: throw PerfSkip("no 30 fps test video was found")
        if (app.playback.video?.id != a) throw PerfSkip("video A was not open (the step before it did not complete)")
        if ((stats(a)?.firstPictureAt ?: 0L) == 0L) throw PerfSkip("video A showed no picture in the first step")
        return a
    }

    /** the video's counters now: a part of a video is the difference of two readings */
    private fun stats(id: String): PlaybackStats? = app.player.playbackStats()?.takeIf { it.videoId == id }

    /** opens [id] as a card press does (its streams asked for now, the page slides in) and waits for its first picture: ms, or -1 */
    private suspend fun openAndWait(id: String, limitMs: Long = 60_000): Long {
        Streams.forget(id)
        val t0 = Sys.monoMs()
        app.playback.open(Video(id, ""), emptyList(), 0)
        app.go(Screen.Watch(id))
        while (Sys.monoMs() - t0 < limitMs) {
            val st = app.player.playbackStats()
            if (st != null && st.videoId == id && st.firstPictureAt != 0L) return st.firstPictureAt - t0
            if (app.playback.error != null && app.playback.video?.id == id) return -1
            delay(200)
        }
        return -1
    }

    private fun noPicture(waitedS: Int = 60): String = "No picture came" + (app.playback.error?.let { ": " + it.take(120).replace('\n', ' ') } ?: " within $waitedS s") + "."

    /** plays on for [seconds]; says why when it could not (an error, the end of the video) */
    private suspend fun playFor(seconds: Int): String {
        val end = Sys.monoMs() + seconds * 1000L
        while (Sys.monoMs() < end) {
            delay(500)
            val st = app.player.state.value
            val e = st.error
            if (e != null) return "The player reported an error: " + e.take(120).replace('\n', ' ')
            if (st.ended) return "The video ended before the time was up."
        }
        return ""
    }

    private fun closeVideo() {
        app.playback.close()
        if (app.fullscreen) app.setFull(false)
        if (app.current is Screen.Watch) app.back(false)
    }

    // ------------------------------------------------------------------------------------------------ scrolling

    /** the list of the page in front, once it has something on it (and is not [except], the one of the page just left): null after [limitMs] */
    private suspend fun awaitList(limitMs: Long, except: PerfList? = null): PerfList? {
        val t0 = Sys.monoMs()
        while (Sys.monoMs() - t0 < limitMs) {
            val g = PerfScroll.target
            if (g != null && g !== except && g.ready) return g
            delay(250)
        }
        return null
    }

    /** back to the top with the tabs showing, and a moment for the pictures that arrive there: every pass starts from the same place */
    private suspend fun rewind(g: PerfList) {
        g.toTop()
        app.perfBars?.invoke(true)
        delay(1200)
    }

    private suspend fun slowScroll(g: PerfList, ms: Long, tabsMove: Boolean) {
        // one screenful in about two seconds: a slow drag of a finger; each step is taken inside the frame that draws it (PerfScrolling.slow)
        val speed = g.height() * 0.45f
        // how long each step took on the UI thread (the list measuring, laying out and composing what comes into view), for the part's report
        val took = LongArray(STEP_LOG_MAX)
        var n = 0
        // a finger on the list shuts the lookups' gate (ScrollGate): this moves the list without one, so it does it itself
        ScrollGate.begin()
        try {
            PerfScrolling.slow(
                ms, speed, inFrame = { body -> withFrameNanos { body(it) } },
                by = { px ->
                    val t = System.nanoTime()
                    val got = g.state.dispatchRawDelta(px)
                    if (n < took.size) took[n++] = System.nanoTime() - t
                    got
                },
                turned = { down -> if (tabsMove) app.perfBars?.invoke(!down) },
            )
        } finally {
            ScrollGate.end()
            scrollSteps = StepTimes.of(took, n)
        }
    }

    private suspend fun flickScroll(g: PerfList, n: Int, tabsMove: Boolean) {
        PerfScrolling.flicks(
            n, distance = { g.height() * 4f }, canForward = { g.state.canScrollForward },
            flick = { px -> g.state.animateScrollBy(px, tween(700, easing = LinearOutSlowInEasing)) },
            pause = { delay(1200) },
            turned = { down -> if (tabsMove) app.perfBars?.invoke(!down) },
        )
    }

    // ------------------------------------------------------------------------------------------------ recording

    /** a part of the test that is only the window drawing: the frames it took are the result */
    private suspend fun phase(title: String, config: String = "", scrolling: Boolean = false, profiled: Boolean = false, body: suspend () -> Unit) {
        val t0 = Sys.monoMs()
        scrollSteps = null; partNote = ""
        platform.perfBegin()
        if (profiled) platform.profileBegin()
        var done = false
        try {
            body()
            done = true
        } finally {
            // the window's frame count closes first: putting the profile together (sorting its counts, on this thread) is work of the test, not a frame of the part
            val f = platform.perfEnd()
            val profile = if (profiled) platform.profileEnd() else null
            phases += PerfPhase(
                title, ((Sys.monoMs() - t0) / 1000).toInt(), frames = f, config = config, scrolling = scrolling,
                steps = scrollSteps.also { scrollSteps = null }, clocks = clocksSince(t0), profile = profile,
                note = listOf(if (done) "" else "This part was cut short.", partNote).filter { it.isNotEmpty() }.joinToString(" "),
            )
            partNote = ""
            sample()
        }
    }

    /** a part with a video playing: its frames, the player's counters since [before], and the state of the tablet at the end */
    private fun record(title: String, id: String, config: String, t0: Long, before: PlaybackStats?, firstMs: Long?, note: String, scrolling: Boolean = false) {
        val frames = platform.perfEnd()
        val now = stats(id)
        val dev = platform.deviceNow()
        sample(dev)
        phases += PerfPhase(
            title, ((Sys.monoMs() - t0) / 1000).toInt(), frames = frames, video = now?.since(before), videoId = id, firstPictureMs = firstMs,
            config = config, scrolling = scrolling, steps = scrollSteps.also { scrollSteps = null }, clocks = clocksSince(t0),
            note = (note + " The tablet then: " + dev.text + ".").trim(),
        )
    }

    // ------------------------------------------------------------------------------------------------ the end

    /** the player's own switches as Settings say: the video parts and the picture comparison force others while they run */
    private fun playerSwitchesBack() {
        val s = store.settings.value
        app.player.setAsyncDecode(s.asyncDecode)
        app.player.setTextureSurface(s.textureSurface)
        app.player.setHalfRate(s.halfRate)
        app.player.setEvenTiming(s.evenTiming)
        app.player.setGlPicture(s.glPicture)
        app.player.setGlPace(GlPace.AUTO)
        app.playback.codecFor = null
    }

    /** everything the test changed, put back (also after a failure or the Stop button) */
    private suspend fun restore() {
        // the two things that keep running by themselves first: nothing below may be able to leave them going
        clocker?.cancel(); clocker = null
        runCatching { platform.holdCpu(false) }
        runCatching { platform.profileEnd() }
        runCatching { closeVideo() }
        runCatching { if (app.fullscreen) app.setFull(false) }
        runCatching { pictureRun?.clean() }
        // the run's stills and decoded frames (up to about 10 MB of planes) are not kept for the life of the process; the report reads [pictureLog], not the run
        pictureRun = null
        runCatching { playerSwitchesBack() }
        runCatching { app.perfBars?.invoke(true) }
        store.quiet = false
        runCatching { platform.keepScreenOn(false) }
        runCatching { platform.perfEnd() }
        // the boost goes back to what Settings says, and the app stops listening for the person's finger
        app.scrollBoostForced = null
        PerfTouch.waiting = false
        // back where the test was started from
        runCatching { app.ahead.clear(); app.stack.clear(); app.stack.add(homeRoot); app.go(Screen.Settings) }
    }

    private suspend fun finish(why: String) {
        try {
            val tail = withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { platform.diagnostics() }.getOrDefault("") }
            val end = withContext(Sys.IO) { runCatching { platform.deviceNow() }.getOrNull() }
            val text = runCatching { text(why, end, tail) }.getOrElse { "The performance test ended ($why), but its report could not be put together: " + (it::class.simpleName ?: "error") }
            runCatching { writer?.join() }
            withContext(Sys.IO) { writeReport(text) }
            result = text
            app.toast(tr("Performance test finished"))
        } finally {
            // whatever went wrong above, the banner (whose scrim takes every touch) must go
            handsOn = false
            ask = ""
            running = false
            status = ""
            job = null
        }
    }

    // ------------------------------------------------------------------------------------------------ the report

    private fun text(how: String, end: DeviceNow? = null, tail: String = ""): String {
        val set = store.settings.value
        val took = (Sys.monoMs() - startedAt).coerceAtLeast(0) / 1000
        val head = buildString {
            append("YT Lite performance test, version ").append(platform.version).append(", ")
                .append(java.time.LocalDateTime.now().withNano(0).toString().replace('T', ' ')).append(" (the tablet's own time)\n")
            append("How it ended: ").append(how).append(", after ").append(took / 60).append(" min ").append(took % 60).append(" s.\n")
            append("Tablet at the start: ").append(startNow.text.ifEmpty { "?" }).append(".\n")
            if (end != null) append("Tablet at the end: ").append(end.text.ifEmpty { "?" }).append(".\n")
            if (tempStart != null && tempMax != null) append("Battery temperature: ").append(tempStart).append(" °C at the start, ").append(tempMax).append(" °C the highest.\n")
            if (clockFacts.isNotEmpty()) append(clockFacts).append('\n')
            if (readers.isNotEmpty()) append(readers).append('\n')
            if (compiled.isNotEmpty()) append(compiled).append('\n')
            if (gpu.isNotEmpty()) append(gpu)
            append("Settings in force: quality ").append(Quality.label(set.quality)).append(", codec ").append(set.codec.ifEmpty { "automatic" })
                .append("; hide the tabs while scrolling ").append(if (set.autoHideNav) "on" else "off")
                .append("; smoother video decoding ").append(if (set.asyncDecode) "on" else "off")
                .append("; sharper video picture ").append(if (set.textureSurface) "on (TextureView)" else "off (SurfaceView)")
                .append("; 60 fps videos ").append(when (set.halfRate) { HalfRate.ON -> "every second picture"; HalfRate.OFF -> "every picture"; else -> "automatic" })
                .append("; even picture timing ").append(if (set.evenTiming) "on" else "off")
                .append("; own sharp picture ").append(if (set.glPicture) "on" else "off")
                .append("; faster decoder for 60 fps ").append(if (set.fastDecoder60) "on" else "off")
                .append("; ambient mode ").append(if (set.ambient) "on" else "off")
                .append("; captions ").append(if (set.captions) "on" else "off")
                .append("; hide the bars ").append(if (set.hideBars) "on" else "off")
                .append("; scroll boost ").append(when (set.scrollBoost) { null -> "automatic (" + (if (platform.lowRam) "on" else "off") + " on this device)"; true -> "on"; false -> "off" })
                .append("; DeArrow ").append(if (set.dearrow) "on" else "off")
                .append("; smart downloads ").append(if (set.smartDownloads) "on" else "off")
                .append("; auto-save channels ").append(set.autoSave.size)
                .append("; signed in to YouTube ").append(if (Account.signedIn.value) "yes" else "no").append(".\n")
            if (ranSpeed) append("The test scrolled the lists itself (the app moved them, not a finger) and played video A (720p, 30 fps) and video B (720p, 60 fps), with the scroll boost forced off ")
                .append("except in the parts that say it was on, and remembered nothing; its last step asked for a finger on the list.\n")
            else append("Only the picture comparison was run (no scrolling, no 60 fps video, no finger step).\n")
            if (!ranPictures) append("The picture comparison was left out.\n")
            if (readyAfterMs >= 0) append("The list was ready ").append(seconds(readyAfterMs)).append(" after the test began.\n")
        }
        return PerfReport.build(head, phases.toList(), failures.toList(), peakMb, tail, PerfPictures.text(pictureLog))
    }

    /** written after every step; one write at a time, in order, off the main thread */
    private fun save(text: String) {
        val before = writer
        writer = app.scope.launch(Sys.IO) {
            before?.join()
            writeReport(text)
        }
    }

    private fun writeReport(text: String) {
        runCatching { FileSystem.SYSTEM.write(platform.dataDir / REPORT_FILE) { writeUtf8(text) } }
    }

    private suspend fun readPicks(): Picks = withContext(Sys.IO) {
        val t = runCatching { FileSystem.SYSTEM.read(platform.dataDir / VIDEOS_FILE) { readUtf8() } }.getOrNull() ?: return@withContext Picks()
        fun id(key: String) = Regex("(?m)^$key=([A-Za-z0-9_-]{11})\\s*$").find(t)?.groupValues?.get(1)
        Picks(id("a"), id("b"))
    }

    private suspend fun writePicks(p: Picks) = withContext(Sys.IO) {
        runCatching { FileSystem.SYSTEM.write(platform.dataDir / VIDEOS_FILE) { writeUtf8("a=${p.a ?: ""}\nb=${p.b ?: ""}\n") } }
        Unit
    }

    private fun seconds(ms: Long): String = "${ms / 1000}.${(ms % 1000) / 100} s"

    companion object {
        const val REPORT_FILE = "perftest-last.txt"
        /** the picture a run of video B uses, and its name in the report: the stored one, or with [other] the opposite (the sharper TextureView vs the lighter SurfaceView) */
        fun pictureFor(stored: Boolean, other: Boolean): Pair<Boolean, String?> {
            val texture = stored != other
            return texture to if (other) (if (texture) "Sharper video picture (TextureView)" else "Lighter video picture (SurfaceView)") else null
        }
        const val VIDEOS_FILE = "perftest-videos.txt"
        /** most readings of the clocks kept (one a second: 25 minutes) and most scroll steps timed in one part (5 minutes at 60 a second) */
        private const val CLOCK_LOG_MAX = 1500
        private const val STEP_LOG_MAX = 20_000
        /** the finger step: how long it waits for the first touch, and each of its three parts */
        private const val FINGER_WAIT_MS = 180_000L
        private const val FINGER_PART_MS = 15_000L
        /** the search whose results are scrolled where Home has no list */
        private const val LIST_QUERY = "tech reviews"
        private const val SEARCH_QUERY = "science documentary"
        /** a normal video at 30 frames a second (or less) at 720p, four minutes or longer */
        private val A_QUERIES = listOf("nature documentary", "how it's made", "cooking recipe", "travel vlog", "history documentary")
        /** a normal video with a 720p picture at 60 frames a second */
        private val B_QUERIES = listOf("60fps gameplay", "1080p 60fps gameplay no commentary", "60 fps sports highlights", "60fps drone footage", "60fps racing game")
    }
}

/**
 * Whether a finger has touched the screen since the performance test's last step began to wait for one. The activity tells it from
 * dispatchTouchEvent (the first thing a touch meets, whatever sits on top of the list); outside that step [waiting] is false and a touch only
 * reads one flag.
 */
object PerfTouch {
    @Volatile var waiting = false
    @Volatile var seen = false

    /** a finger went down */
    fun down() { if (waiting) seen = true }
}
