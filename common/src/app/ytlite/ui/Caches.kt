package app.ytlite.ui

import java.util.concurrent.CopyOnWriteArrayList

/** a map that forgets the one used longest ago past [max] entries (the screens' caches stay small on a 128 MB heap) */
internal fun <K, V> lru(max: Int, onTrim: Boolean = true): MutableMap<K, V> {
    val m = object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > max
    }
    if (onTrim) Caches.register { m.clear() }
    return m
}

/** every screen cache made with [lru], emptied together when Android asks for memory back (TubeApp.onTrimMemory) */
object Caches {
    private val clears = CopyOnWriteArrayList<() -> Unit>()
    internal fun register(f: () -> Unit) { clears.add(f) }
    fun trimAll() { clears.forEach { runCatching(it) } }
}
