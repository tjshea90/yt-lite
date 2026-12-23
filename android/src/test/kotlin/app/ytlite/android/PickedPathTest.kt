package app.ytlite.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** M35: the folders Android's picker hands over, each place with its own kind of id, as plain file paths. */
class PickedPathTest {
    private val primary = File("/storage/emulated/0")
    private val downloads = File(primary, "Download")
    private val documents = File(primary, "Documents")
    private val storage = "com.android.externalstorage.documents"
    private val dl = "com.android.providers.downloads.documents"
    private var asked: Long? = null

    private fun path(authority: String?, id: String, media: String? = null) =
        pickedPath(authority, id, primary, downloads, documents, { asked = it; media })

    @Test fun the_downloads_place_and_its_folders() {
        assertEquals("/storage/emulated/0/Download", path(dl, "downloads"))
        assertEquals("/storage/emulated/0/Download/YT", path(dl, "raw:/storage/emulated/0/Download/YT"))
        assertEquals("/storage/emulated/0/Download/Videos", path(dl, "msd:123", "/storage/emulated/0/Download/Videos"))
        assertEquals(123L, asked)
        assertNull("the database can't be read", path(dl, "msd:123"))
        assertNull(path(dl, "raw:Download"))
        assertNull(path(dl, "msd:abc"))
        assertNull("a single downloaded file's number", path(dl, "57"))
    }

    @Test fun the_tablets_storage_and_a_card() {
        assertEquals("/storage/emulated/0", path(storage, "primary:"))
        assertEquals("/storage/emulated/0/Download/YT", path(storage, "primary:Download/YT"))
        assertEquals("/storage/emulated/0/Movies", path(storage, "Primary:Movies"))
        assertEquals("/storage/emulated/0/Documents/x", path(storage, "home:x"))
        assertEquals("/storage/1A2B-3C4D/Videos", path(storage, "1A2B-3C4D:Videos"))
        assertEquals("/storage/1A2B-3C4D", path(storage, "1A2B-3C4D:"))
    }

    @Test fun another_provider_is_read_as_before() {
        assertEquals("/storage/emulated/0/a", path("some.files.app", "primary:a"))
    }
}
