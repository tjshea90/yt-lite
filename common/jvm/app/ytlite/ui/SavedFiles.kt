package app.ytlite.ui

import java.io.File

/**
 * M36: the finished downloads lie in the chosen folder itself, named after the video ("Title.mp4"). That folder may be Downloads or
 * Movies, with other apps' files and yours in it, so nothing here writes over, moves or deletes a file this app did not make.
 */
internal object SavedFiles {
    /** a download's folder before M36, and its working folder in the app's own storage since: the video's 11-character id */
    val ID_FOLDER = Regex("[A-Za-z0-9_-]{11}")

    /** what a file is called while it is copied to another storage (see [move]) */
    private const val COPYING = ".ytlite-"

    /** [title] as a file name without its ending: no character a storage card refuses, not hidden, not too long; "" when nothing is left of it */
    fun name(title: String): String {
        val clean = title.map { if (it < ' ' || it == '\u007f' || it in "/\\:*?\"<>|") ' ' else it }.joinToString("")
            .replace(Regex("\\s+"), " ").trim().trimStart('.').trim()
        // a name may have 255 bytes (a letter up to 4 of them), and the ending and a number go behind it
        val out = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < clean.length) {
            val c = clean.codePointAt(i)
            bytes += if (c < 0x80) 1 else if (c < 0x800) 2 else if (c < 0x10000) 3 else 4
            if (bytes > 180) break
            out.appendCodePoint(c); i += Character.charCount(c)
        }
        return out.toString().trimEnd(' ', '.')
    }

    /** a new, empty file of our own in [folder] for the video [title]: when the name is taken, by whoever, "Title (2)" and so on */
    fun claim(folder: File, title: String, id: String, ext: String): File {
        for (base in listOf(name(title), id).filter { it.isNotEmpty() }) for (n in 1..200) {
            val f = File(folder, if (n == 1) "$base.$ext" else "$base ($n).$ext")
            // (made only if it is not there, in one step; a name this storage refuses throws: then the id)
            val made = try { f.createNewFile() } catch (e: java.io.IOException) { break }
            if (made) return f
        }
        error("no name in $folder")
    }

    /**
     * [from] takes the place of [to], a file of our own (see [claim]): renamed, or on another storage copied when [room] has space for that
     * many bytes. False: nothing has changed. A whole copy counts also when the original can't be deleted.
     */
    fun move(from: File, to: File, room: (Long) -> Boolean = { true }, rename: (File, File) -> Boolean = File::renameTo, delete: (File) -> Boolean = File::delete): Boolean {
        if (rename(from, to)) return true
        val size = from.length()
        if (!from.isFile || !room(size)) return false
        // under a hidden name until it is whole: a copy cut short is never taken for the video
        val tmp = File(to.parentFile, "$COPYING${to.name.hashCode().toUInt()}-${System.nanoTime()}.tmp")
        try {
            from.copyTo(tmp)
            if (tmp.length() != size || !tmp.renameTo(to)) return false
        } catch (e: java.io.IOException) { return false } finally { tmp.delete() }
        runCatching { delete(from) }
        return true
    }

    /** a copy [move] did not finish, untouched since [old] (ms) */
    fun isLeftCopy(f: File, old: Long) = f.isFile && f.name.startsWith(COPYING) && f.name.endsWith(".tmp") && f.lastModified() < old

    /** deletes what this app put in [d], the folder a video had before M36 (named by its [id]), and the folder when that leaves it empty */
    fun clearOld(d: File, id: String) {
        for (f in d.listFiles().orEmpty()) if (f.isFile && isOurs(f.name, id)) f.delete()
        d.delete()                          // (does nothing while anything else is in it)
    }

    private fun isOurs(name: String, id: String) = name == ".seekable" || name == Offline.UNFINISHED || name == "captions.vtt" ||
        listOf(id, "video", "audio").any { b -> listOf("mp4", "m4a", "webm").any { name == "$b.$it" || name.startsWith("$b.$it.") } }
}
