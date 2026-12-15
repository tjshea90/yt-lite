package app.ytlite.engine

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.concurrent.TimeUnit

/** The one HTTP client of the app: to YouTube and Google from this device (and the one fixes file, see [Remote]). */
object Net {
    /** the platform's own TLS and trust (and so Android's network security config): nothing custom */
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        // subtitles arrive cleaned (Vtt): the player never sees YouTube's repeated lines
        .addInterceptor { chain ->
            val r = chain.proceed(chain.request())
            if (!r.isSuccessful || !Vtt.isCaption(chain.request().url.toString())) return@addInterceptor r
            val text = r.body?.string() ?: ""
            r.newBuilder().body(Vtt.clean(text).toResponseBody("text/vtt".toMediaType())).build()
        }
        .build()

    /** a subtitle track, cleaned, as a file the desktop player can open; null when it can't be fetched */
    fun captionFile(url: String): String? = runCatching {
        if (url.startsWith("file:")) return java.io.File(java.net.URI(url)).takeIf { it.isFile }?.absolutePath
        client.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) return null
            val f = java.io.File.createTempFile("ytlite-subs", ".vtt")
            f.deleteOnExit()
            // the cue settings after the times (YouTube's "align:start position:0%") pin captions where the player's
            // own placement (margin, top or bottom, above the controls) can't move them: the player places them
            f.writeText((r.body?.string() ?: "").replace(Regex("""(?m)^(\S+ --> \S+)[ \t]+.*$"""), "$1"))
            f.absolutePath
        }
    }.getOrNull()

    private val JSON = "application/json".toMediaType()

    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
        // a file saved with a download (its captions)
        if (url.startsWith("file:")) return@withContext java.io.File(java.net.URI(url)).readText()
        val b = Request.Builder().url(url)
        headers.forEach { (k, v) -> b.header(k, v) }
        val call = client.newCall(b.build())
        // a cancelled coroutine (a timeout, a screen left) cancels the call: execute() then throws at once instead of downloading on
        val guard = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
        try {
            call.execute().use { r ->
                val body = r.body?.string() ?: ""
                if (!r.isSuccessful) throw HttpError(r.code, "HTTP ${r.code}")
                body
            }
        } catch (e: java.io.IOException) {
            // call.cancel() makes execute() throw IOException("Canceled"): a cancelled coroutine must stay a cancellation, not a failed request
            ensureActive(); throw e
        } finally { guard.cancel() }
    }

    suspend fun post(url: String, body: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url).post(body.toRequestBody(JSON))
        headers.forEach { (k, v) -> b.header(k, v) }
        val call = client.newCall(b.build())
        val guard = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
        try {
            call.execute().use { r ->
                val text = r.body?.string() ?: ""
                if (!r.isSuccessful) throw HttpError(r.code, "HTTP ${r.code}")
                text
            }
        } catch (e: java.io.IOException) {
            // call.cancel() makes execute() throw IOException("Canceled"): a cancelled coroutine must stay a cancellation, not a failed request
            ensureActive(); throw e
        } finally { guard.cancel() }
    }
}
