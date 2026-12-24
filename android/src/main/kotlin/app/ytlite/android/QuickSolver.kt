package app.ytlite.android

import android.content.Context
import app.ytlite.engine.JsSolver
import app.ytlite.engine.KeptPlayer
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.Executors

/**
 * yt-dlp's EJS solver (assets yt.solver.*.min.js) in QuickJS, a small JavaScript engine that is part of the app: for a tablet whose
 * system WebView is too old for the solver's script (the Android 10 image keeps the WebView it shipped with when there is no Play
 * Store to update it) or has none. Same answers as [WebSolver], slower to start: an interpreter on a small core reads YouTube's
 * 2-3 MB player script (`fastpre.js` shortens that from most of a minute to seconds). Therefore
 *  - the preprocessed player is kept in the cache folder ([KeptScripts]): the later app starts only compile it, and while YouTube has a newer
 *    one the kept one goes on until that has been read (M37, see [app.ytlite.engine.Cipher]);
 *  - it is compiled once and every answer is a call (milliseconds), not the whole player compiled again;
 *  - everything runs on one thread of its own with a deep stack (the parser goes deep; a pool thread has about 1 MB),
 *    and the engine is given back after a while without use or when the system is short of memory.
 * Made and used only when a video needs the TV client (see [app.ytlite.engine.Cipher]).
 */
class QuickSolver(private val context: Context) : JsSolver {
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var tid = 0
    @Volatile private var urgent = false
    private fun priority(on: Boolean) = if (on) android.os.Process.THREAD_PRIORITY_DEFAULT else android.os.Process.THREAD_PRIORITY_BACKGROUND
    private val thread by lazy {
        // in the background group: reading a player takes seconds of one of four small cores, and the picture, the sound and scrolling come first
        // (except while a person waits for the answer on the account page: [interactive])
        Executors.newSingleThreadExecutor { r ->
            Thread(null, { tid = android.os.Process.myTid(); android.os.Process.setThreadPriority(priority(urgent)); r.run() }, "quick-solver", STACK_THREAD)
                .apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }

    override fun interactive(on: Boolean) {
        urgent = on
        val t = tid
        if (t != 0) runCatching { android.os.Process.setThreadPriority(t, priority(on)) }
    }
    private var engine: QuickJs? = null
    private var idle: Job? = null
    @Volatile private var playerLoaded = false
    @Volatile private var cacheKey: String? = null

    override val name: String get() = "QuickJS"
    @Volatile private var how = ""
    override val detail: String get() = how

    /** the preprocessed players (a few MB) */
    private val scripts by lazy { KeptScripts(File(context.cacheDir, "ejs")) }

    private fun asset(name: String) = context.assets.open(name).use { it.readBytes().decodeToString() }

    // ------------------------------------------------------------------ the engine

    /** the engine with the solver's scripts in it; made at first use, and again after it was given back; null when QuickJS can't run here */
    private suspend fun engine(): QuickJs? {
        engine?.let { return it }
        // M32 F17: quickjs-kt 1.0.5 runs evaluate() on the CALLER's thread (the dispatcher given to create() is only for async callbacks):
        // every engine call is put on [thread] here, the 24 MB stack the 16 MB JS stack limit needs, never the main thread or a 1 MB pool thread.
        // 1.0.5 cannot interrupt a native eval: a timeout leaves this thread busy and the next call waits behind it.
        val q = try { withContext(thread) { QuickJs.create(thread) } } catch (e: CancellationException) { throw e } catch (e: Throwable) { return null }    // no library for this processor, or it would not start
        return try { withContext(thread) {
            q.memoryLimit = MEMORY
            q.maxStackSize = STACK_JS
            q.function("__cacheSet") { a ->
                val pre = a.getOrNull(0) as? String
                val k = cacheKey
                if (pre != null && k != null) scripts.write(k, pre)
                Unit
            }
            val src = withContext(Dispatchers.IO) {
                asset("yt.solver.lib.min.js") + GLUE + asset("yt.solver.core.min.js") + "\n;" + asset("fastpre.js") + "\n;" + DRIVER
            }
            q.evaluate<Any?>(src, "solver.js", false)
            engine = q
            q
        } } catch (e: CancellationException) {
            withContext(NonCancellable + thread) { runCatching { q.close() } }
            throw e
        } catch (e: Throwable) {
            withContext(thread) { runCatching { q.close() } }
            null
        }
    }

    private suspend fun drop() {
        val e = engine
        engine = null
        playerLoaded = false
        if (e != null) withContext(NonCancellable + thread) { runCatching { e.close() } }
    }

    /** the engine is given back after [IDLE_MS] without use */
    @Synchronized private fun touch() {
        idle?.cancel()
        idle = scope.launch { delay(IDLE_MS); lock.withLock { drop() } }
    }

    override fun holdsPlayer(): Boolean { val v = playerLoaded; if (v) touch(); return v }

    override fun trim() { scope.launch { lock.withLock { idle?.cancel(); drop() } } }

    // ------------------------------------------------------------------ the solver

    /** one try at loading: [player] is preprocessed (slow), [pre] the preprocessed script from the cache; true when the n function is there */
    private suspend fun attempt(q: QuickJs, player: String?, pre: String?): Boolean {
        val code = withContext(Dispatchers.Default) {
            "__thLoad(" + (player?.let { JsonPrimitive(it).toString() } ?: "null") + "," + (pre?.let { JsonPrimitive(it).toString() } ?: "null") + ")"
        }
        return try {
            val r = withTimeoutOrNull(LOAD_MS) { withContext(thread) { q.evaluate<Any?>(code, "load.js", false) } }
            (((r as? Number)?.toInt() ?: 0) and 1) != 0
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            false
        }
    }

    override suspend fun load(playerJs: String): Boolean = lock.withLock {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val q = engine() ?: run { how = "QuickJS did not start"; return@withLock false }
        playerLoaded = false
        val k = withContext(Dispatchers.Default) { scripts.key(playerJs) }
        cacheKey = k
        var ok = false
        val kept = withContext(Dispatchers.IO) { scripts.read(k) }
        if (kept != null) {
            ok = attempt(q, null, kept)
            // a cut or stale copy: forget it and start from the script
            if (!ok) withContext(Dispatchers.IO) { scripts.delete(k) }
        }
        val fromKept = ok
        if (!ok) ok = attempt(q, playerJs, null)
        how = (if (!ok) "failed" else if (fromKept) "kept copy" else "first read of this player (kept for the next start)") +
            ", " + (android.os.SystemClock.elapsedRealtime() - t0) + " ms"
        if (!ok) { drop(); return@withLock false }
        playerLoaded = true
        touch()
        true
    }

    override suspend fun kept(): KeptPlayer? = withContext(Dispatchers.IO) { scripts.last()?.second }

    /** M37: the player used last, from its kept copy: no script from YouTube, nothing to preprocess */
    override suspend fun loadKept(): Boolean = lock.withLock {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val (k, pre) = withContext(Dispatchers.IO) { scripts.last()?.first?.let { k -> scripts.read(k)?.let { k to it } } } ?: return@withLock false
        val q = engine() ?: return@withLock false
        playerLoaded = false
        cacheKey = k
        // a cut or stale copy: forgotten, and the script itself is read
        if (!attempt(q, null, pre)) { withContext(Dispatchers.IO) { scripts.delete(k) }; return@withLock false }
        how = "kept copy, " + (android.os.SystemClock.elapsedRealtime() - t0) + " ms"
        playerLoaded = true
        touch()
        true
    }

    override suspend fun remember(player: KeptPlayer) { val k = cacheKey ?: return; withContext(Dispatchers.IO) { scripts.remember(k, player) } }

    override suspend fun solve(n: List<String>, sig: List<String>): Map<String, String>? = lock.withLock {
        val q = engine ?: return@withLock null
        if (!playerLoaded) return@withLock null
        touch()
        val code = "__thSolve(${JsonArray(n.map { JsonPrimitive(it) })},${JsonArray(sig.map { JsonPrimitive(it) })})"
        val r = try {
            withTimeoutOrNull(SOLVE_MS) { withContext(thread) { q.evaluate<Any?>(code, "solve.js", false) } } as? String
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        } ?: return@withLock null
        runCatching { Json.parseToJsonElement(r).jsonObject.mapValues { it.value.jsonPrimitive.content } }.getOrNull()
    }

    private companion object {
        const val IDLE_MS = 15 * 60_000L          // the engine's memory is small once loaded; the next load costs seconds
        const val LOAD_MS = 180_000L              // an interpreter on a small core: the first preprocess of a new player is the long one
        const val SOLVE_MS = 30_000L
        const val MEMORY = 256L shl 20
        const val STACK_JS = 16L shl 20
        const val STACK_THREAD = 24L shl 20

        /** yt-dlp's solver in QuickJS: astring writing into a list, not one string grown a piece at a time (minutes → seconds) */
        const val GLUE = "\n;var meriyah=lib.meriyah,astring={generate:function(a,o){var w={p:[],write:function(s){this.p.push(s)}};" +
            "lib.astring.generate(a,Object.assign({},o,{output:w}));return w.p.join(\"\")}};\n"

        /**
         * The page side: __thLoad preprocesses the player (unless the preprocessed script is given) and compiles it once; 1 = the n
         * function is there, 2 = the signature function is. __thSolve answers challenges with those functions: JSON {"n:<c>": .., "sig:<c>": ..},
         * a challenge that can't be solved is left out.
         */
        const val DRIVER = """
var __thR = null;
function __thLoad(player, pre) {
  var fresh = !pre;
  if (fresh) {
    var o = jsc({ type: "player", player: player, requests: [], output_preprocessed: true });
    pre = o.preprocessed_player;
  }
  var r = { n: null, sig: null };
  Function("_result", pre)(r);
  __thR = r;
  if (fresh && r.n && typeof __cacheSet === "function") __cacheSet(pre + "\n//th-end");
  return (r.n ? 1 : 0) + (r.sig ? 2 : 0);
}
function __thSolve(ns, sigs) {
  var out = {};
  for (var i = 0; i < ns.length; i++) { try { var a = __thR.n(ns[i]); if (typeof a === "string") out["n:" + ns[i]] = a; } catch (e) {} }
  for (var j = 0; j < sigs.length; j++) { try { var b = __thR.sig(sigs[j]); if (typeof b === "string") out["sig:" + sigs[j]] = b; } catch (e) {} }
  return JSON.stringify(out);
}
"""
    }
}
