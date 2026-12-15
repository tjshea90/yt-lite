package app.ytlite.android

import android.content.Context
import java.io.File

/**
 * The last crash, kept for the account report: time, thread, then the class names and the first 12 frames of the
 * exception and up to two causes. NO message text (it can hold a link, a token or an id). Chains to the old handler.
 */
object CrashTrail {
    private const val FILE = "last-crash.txt"

    fun install(app: Context) {
        val old = Thread.getDefaultUncaughtExceptionHandler()
        val dir = app.filesDir
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            runCatching {
                val sb = StringBuilder()
                sb.append(java.util.Date()).append(" thread ").append(th.name).append('\n')
                var c: Throwable? = e
                var n = 0
                while (c != null && n < 3) {
                    sb.append(if (n == 0) "" else "caused by ").append(c.javaClass.name).append('\n')
                    c.stackTrace.take(12).forEach { sb.append("  at ").append(it).append('\n') }
                    c = c.cause; n++
                }
                File(dir, FILE).writeText(sb.toString())
            }
            old?.uncaughtException(th, e)
        }
    }

    fun report(app: Context): String = runCatching {
        val f = File(app.filesDir, FILE)
        if (f.exists()) "Last crash:\n" + f.readText().take(3000) else ""
    }.getOrDefault("")
}
