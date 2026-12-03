package app.ytlite.engine

import coil3.ComponentRegistry
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * The few things the shared code needs from the system, Java's way (Android and the desktop).
 * iOS has its own Sys.kt with the same names (common/ios).
 */
object Sys {
    fun nowMs(): Long = System.currentTimeMillis()

    /** a clock that only runs forward (the wall clock jumps when the network sets it): for timing how long something took */
    fun monoMs(): Long = System.nanoTime() / 1_000_000L

    /** for blocking work: files, and the network on the desktop/Android */
    val IO: CoroutineDispatcher = Dispatchers.IO

    /** "2026-10-28T12:00:00+00:00" → epoch seconds */
    fun isoSeconds(s: String): Long? = runCatching { java.time.OffsetDateTime.parse(s).toEpochSecond() }.getOrNull()

    /** "2026-10-28", for file names */
    fun today(): String = java.time.LocalDate.now().toString()
    /** the hour of the day here, 0..23 */
    fun hour(): Int = java.time.LocalTime.now().hour

    /** "en-US" → "English (United States)" (or "영어(미국)" when [lang] is "ko") */
    fun languageName(code: String, lang: String): String =
        Locale.forLanguageTag(code).getDisplayName(Locale(lang)).ifEmpty { code }

    fun <K : Any, V : Any> concurrentMap(): MutableMap<K, V> = ConcurrentHashMap()

    /** images come through the app's one HTTP client */
    fun imageNetwork(b: ComponentRegistry.Builder) {
        b.add(OkHttpNetworkFetcherFactory(callFactory = { Net.client }))
    }
}

/** a lock for a few lines of blocking code (a file write) */
class SysLock {
    fun <T> run(block: () -> T): T = synchronized(this) { block() }
}
