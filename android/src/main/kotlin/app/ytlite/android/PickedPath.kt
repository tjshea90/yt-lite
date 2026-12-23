package app.ytlite.android

import java.io.File

private const val EXTERNAL = "com.android.externalstorage.documents"
private const val DOWNLOADS = "com.android.providers.downloads.documents"

/** a folder in the Downloads place that only the media database knows the file path of ("msd:123") */
internal fun isMediaStoreId(id: String) = id.startsWith("msd:") || id.startsWith("msf:")

/**
 * The plain file path behind a folder picked in Android's folder picker, or null when there is none to be had (downloads are plain
 * files). Each of the picker's places has its own kind of id:
 * the tablet's storage and cards "primary:Movies" and "1A2B-3C4D:Videos" ("home:" is its Documents place);
 * the Downloads place (read in Android 10's DownloadStorageProvider) "downloads" for itself, and "raw:/storage/emulated/0/Download/x" or
 * "msd:123" (a media database row, [mediaPath] looks its path up) for the folders in it. [volumeRoot] is where a card is mounted.
 */
internal fun pickedPath(
    authority: String?, id: String, primary: File, downloads: File, documents: File,
    mediaPath: (Long) -> String?, volumeRoot: (String) -> File = { File("/storage/$it") },
): String? {
    if (authority == DOWNLOADS) return when {
        id == "downloads" -> downloads.path
        id.startsWith("raw:") -> id.removePrefix("raw:").takeIf { it.startsWith("/") }
        isMediaStoreId(id) -> id.substringAfter(':').toLongOrNull()?.let(mediaPath)?.takeIf { it.startsWith("/") }
        else -> null
    }
    val volume = id.substringBefore(':')
    val rel = id.substringAfter(':', "")
    val base = when {
        volume.equals("primary", ignoreCase = true) -> primary
        authority == EXTERNAL && volume == "home" -> documents
        else -> volumeRoot(volume)
    }
    return if (rel.isEmpty()) base.path else File(base, rel).path
}
