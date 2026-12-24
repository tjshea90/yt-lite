package app.ytlite.android

import app.ytlite.engine.KeptPlayer
import java.io.File
import java.security.MessageDigest

/**
 * The player scripts [QuickSolver] has preprocessed (half a minute of a small core's work each), in [dir]: each under the hash of the script it
 * came from, and a note which player the last one used was. Two of them: while YouTube changes its player it hands out the old and the new one in
 * turn, and each turn cost another first read.
 */
internal class KeptScripts(private val dir: File) {
    private fun file(key: String) = File(dir, "player-$key.js")
    private val note = File(dir, "current.txt")

    fun key(playerJs: String): String =
        MessageDigest.getInstance("SHA-256").digest(playerJs.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    /** the kept script, only when it is whole (it ends with the marker the page adds: a string that long can be cut on its way out of QuickJS) */
    fun read(key: String): String? =
        runCatching { file(key).takeIf { it.isFile }?.readText()?.takeIf { it.endsWith(END) } }.getOrNull()

    fun write(key: String, pre: String) {
        if (!pre.endsWith(END)) return      // (cut: of no use, and it must not take the place of a good one)
        runCatching {
            dir.mkdirs()
            put(file(key), pre)
            // two scripts stay: this one and the one used last (this one may turn out to be no good), else the newest; the rest is half a file or older
            val used = last()?.first?.let(::file)
            val keep = dir.listFiles().orEmpty().filter { it.name.endsWith(".js") }
                .sortedWith(compareByDescending<File> { it == file(key) }.thenByDescending { it == used }.thenByDescending { it.lastModified() }).take(KEEP)
            dir.listFiles().orEmpty().forEach { if (it !in keep && it != note) it.delete() }
        }
    }

    fun delete(key: String) { runCatching { file(key).delete() } }

    /** the script kept under [key] is [player] */
    fun remember(key: String, player: KeptPlayer) {
        runCatching { if (file(key).isFile) put(note, "$key ${player.id} ${player.sts} ${player.currentAt}") }
    }

    /** the player used last, and the key of its script, while that is there */
    fun last(): Pair<String, KeptPlayer>? = runCatching {
        val f = note.takeIf { it.isFile }?.readText()?.trim()?.split(' ') ?: return null
        (f[0] to KeptPlayer(f[1], f[2].toInt(), f[3].toLong())).takeIf { f.size == 4 && file(f[0]).isFile }
    }.getOrNull()

    /** whole or not at all: a kill half way leaves the one before */
    private fun put(to: File, text: String) {
        val tmp = File(dir, to.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(to)) tmp.delete()
    }

    companion object {
        const val END = "//th-end"
        private const val KEEP = 2
    }
}
