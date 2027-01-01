package app.ytlite.android

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import app.ytlite.engine.Format
import app.ytlite.engine.Stream
import app.ytlite.ui.PlayOptions
import app.ytlite.ui.VideoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL

/** plays a made-up video over a line that gets weak, and jumps about in it; what happened goes to the log (only in the temporary emulator run) */
class Probe : ComponentActivity() {
    private val base = "http://127.0.0.1:8099"
    private fun say(s: String) { Log.i("PROBE", s) }
    private suspend fun get(p: String) = withContext(Dispatchers.IO) { URL(base + p).readText() }
    private fun now() = SystemClock.elapsedRealtime()

    private fun stream(id: String, w: JSONObject): Stream {
        fun f(itag: Int, mime: String, codecs: String, wd: Int, h: Int, bits: Int): Format {
            val o = w.getJSONObject("$itag"); fun r(k: String) = o.getJSONArray(k).let { it.getLong(0)..it.getLong(1) }
            return Format(itag, "$base/$itag.mp4?$id", mime, codecs, 0 * wd, h, 0, bits, o.getLong("size"), r("init"), r("index"), sampleRate = if (h > 0) 0 else 44100, durationMs = 240_000)
        }
        return Stream(id = id, title = "Test", author = "Test", channelId = "c", lengthSec = 240, views = 0, description = "", keywords = emptyList(), live = false, hls = null,
            video = listOf(f(136, "video/mp4", "avc1.4d401f", 1280, 720, 1_950_000), f(135, "video/mp4", "avc1.4d401e", 854, 480, 950_000), f(133, "video/mp4", "avc1.4d4015", 426, 240, 270_000)),
            audio = listOf(f(140, "audio/mp4", "mp4a.40.2", 0, 0, 130_000)), captions = emptyList(), expiresAt = Long.MAX_VALUE, client = "TEST")
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val p = (application as TubeApp).platform.player
        setContent { p.View(Modifier) }
        lifecycleScope.launch {
            val w = JSONObject(get("/where"))
            for (c in android.media.MediaCodecList(0).codecInfos) if (!c.isEncoder && "video/avc" in c.supportedTypes) c.getCapabilitiesForType("video/avc").videoCapabilities.let { v ->
                say("DECODER ${c.name} hardware ${c.isHardwareAccelerated} ${v.supportedWidths} x ${v.supportedHeights} 720p ${v.isSizeSupported(1280, 720)}") }
            line(p, w, "weak (900 kbit/s for 2 minutes)", "0=8000,30=900,150=8000", 195)
            line(p, w, "very weak (450 kbit/s for 1 minute)", "0=8000,30=450,90=8000", 120)
            line(p, w, "gone for 20 s", "0=8000,30=8,50=8000", 75)
            jumps(p, w)
            say((application as TubeApp).platform.androidPlayer.stats().lines().filter { "wait" in it.lowercase() || "piece" in it.lowercase() || "jump" in it.lowercase() }.joinToString(" / "))
            say("DONE"); finish()
        }
    }

    private suspend fun line(p: VideoPlayer, w: JSONObject, what: String, plan: String, sec: Int) {
        val t0 = now(); get("/line?$plan")
        p.load(stream("line$t0", w), PlayOptions(quality = 720))
        var first = -1L; var waits = 0; var waited = 0L; var was = false; var last = now(); val sizes = ArrayList<String>(); var tag = 0
        while (now() - t0 < sec * 1000L) {
            delay(50)
            val s = p.state.value; val n = now()
            if (first < 0 && s.playing && !s.buffering && s.positionMs > 0) first = n - t0
            if (first >= 0) { if (s.buffering) { waited += n - last; if (!was) { waits++; say("  stopped at ${(n - t0) / 1000} s, position ${s.positionMs / 1000}") } }; was = s.buffering }
            if (s.videoItag != tag) { tag = s.videoItag; sizes += "$tag@${(n - t0) / 1000}s" }
            s.error?.let { say("  error $it") }
            last = n
        }
        say("LINE $what: first picture after $first ms; stopped $waits times, $waited ms in all; position ${p.state.value.positionMs / 1000} s; shown $sizes")
    }

    private suspend fun jumps(p: VideoPlayer, w: JSONObject) {
        get("/line?0=6000")
        p.load(stream("jump", w), PlayOptions(quality = 720))
        val near = p.javaClass.methods.firstOrNull { it.name == "seekNear" }
        delay(20_000)
        for ((what, to, scrub) in listOf(Triple("+10 s", 10_000L, false), Triple("+10 s", 10_000L, false), Triple("-10 s", -10_000L, false), Triple("-10 s", -10_000L, false),
            Triple("bar, far", 150_000L, true), Triple("bar, back", 60_500L, true), Triple("bar, far", 203_300L, true), Triple("-10 s", -10_000L, false))) {
            val t = now(); val target = if (scrub) to else p.state.value.positionMs + to
            if (scrub && near != null) near.invoke(p, target) else p.seekTo(target)
            var at = -1L; var saw = false
            while (now() - t < 15_000) { val s = p.state.value; if (s.buffering) saw = true else if (s.playing && (saw || now() - t > 200)) { at = if (saw) now() - t else 0; break }; delay(10) }
            say("JUMP $what: plays again after $at ms (at ${p.state.value.positionMs} for $target)")
            delay(6_000)
        }
    }
}
