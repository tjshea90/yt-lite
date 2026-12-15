package app.ytlite.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import okio.FileSystem
import okio.Path
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The app's files are written 400 ms after a change, and all of them again whenever the screen goes off. The second must not rewrite
 * a file that is as it was (six files, the library up to ~1 MB, on the main thread, on every Home press).
 */
class JsonFileTest {
    private val fs = FileSystem.SYSTEM
    private lateinit var dir: Path
    /** a scope that is over before it starts: the delayed save never runs, only [JsonFile.flushNow] writes in these tests */
    private val noBackgroundSave = CoroutineScope(Job().also { it.cancel() })

    @Before fun makeDir() {
        dir = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "ytlite-jsonfile-test-${System.nanoTime()}"
        fs.createDirectories(dir)
    }

    @After fun removeDir() { fs.deleteRecursively(dir) }

    private fun file(name: String = "settings.json") = JsonFile(dir / name, Settings.serializer(), Settings(), noBackgroundSave)

    @Test fun a_flush_writes_a_change_once_and_then_nothing() {
        val f = file()
        f.update { it.copy(longBuffer = true) }
        f.flushNow()
        assertTrue("the change is written", fs.exists(dir / "settings.json"))
        assertTrue(fs.read(dir / "settings.json") { readUtf8() }.contains("\"longBuffer\":true"))

        // the file is as the value is: another flush has nothing to say (the file is taken away to see that it stays away)
        fs.delete(dir / "settings.json")
        f.flushNow()
        assertFalse("a clean file is not rewritten", fs.exists(dir / "settings.json"))

        // a new change is written again
        // (a value that is not the default: a default is not written)
        f.update { it.copy(longBuffer = false, glPicture = false) }
        f.flushNow()
        assertTrue(fs.read(dir / "settings.json") { readUtf8() }.contains("\"glPicture\":false"))
    }

    @Test fun a_file_that_was_read_is_not_rewritten_by_the_first_flush() {
        fs.write(dir / "settings.json") { writeUtf8("""{"longBuffer":true}""") }
        val f = file()
        assertTrue(f.value.longBuffer)
        fs.delete(dir / "settings.json")
        f.flushNow()
        assertFalse("what was read from the file is what it holds", fs.exists(dir / "settings.json"))
    }

    @Test fun a_value_never_written_is_written_by_the_first_flush() {
        // nothing on disk yet: the first flush makes the file (the default settings are "{}")
        val f = file()
        f.flushNow()
        assertEquals("{}", fs.read(dir / "settings.json") { readUtf8() })
    }

    @Test fun taking_another_persons_file_in_writes_it_and_a_flush_after_is_quiet() {
        val f = file()
        f.update { it.copy(longBuffer = true) }
        f.flushNow()
        fs.write(dir / "other.json") { writeUtf8("""{"glPicture":false}""") }
        f.takeFrom(dir / "other.json")
        assertFalse(f.value.glPicture)
        assertTrue(fs.read(dir / "settings.json") { readUtf8() }.contains("\"glPicture\":false"))
        fs.delete(dir / "settings.json")
        f.flushNow()
        assertFalse(fs.exists(dir / "settings.json"))
    }

    @Test fun a_file_that_could_not_be_read_is_never_written_over() {
        // a directory where the file should be: reading it fails with an IOException (not a bad file)
        fs.createDirectories(dir / "settings.json")
        val f = file()
        f.update { it.copy(longBuffer = true) }
        f.flushNow()
        assertTrue("still what it was", fs.metadataOrNull(dir / "settings.json")?.isDirectory == true)
    }
}
