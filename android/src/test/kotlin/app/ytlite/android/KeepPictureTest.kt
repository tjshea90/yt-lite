package app.ytlite.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.io.IOException

/** A screenshot that could not be copied leaves no empty gallery row and no temporary file. */
class KeepPictureTest {
    private fun png() = File.createTempFile("shot", ".png").apply { writeText("png"); deleteOnExit() }
    private val dropped = mutableListOf<String>()

    @Test fun aFilledRowIsKept() {
        val f = png()
        assertEquals("row", keepPicture(f, { "row" }, { _, from -> from.readText() == "png" }, { dropped += it }))
        assertEquals(emptyList<String>(), dropped)
        assertFalse(f.exists())
    }

    @Test fun aRowThatWasNotFilledIsDropped() {
        val f = png()
        assertNull(keepPicture(f, { "row" }, { _, _ -> false }, { dropped += it }))
        assertEquals(listOf("row"), dropped)
        assertFalse(f.exists())
    }

    @Test fun aCopyThatThrowsDropsTheRowToo() {
        val f = png()
        runCatching { keepPicture(f, { "row" }, { _, _ -> throw IOException("full") }, { dropped += it }) }
        assertEquals(listOf("row"), dropped)
        assertFalse(f.exists())
    }

    @Test fun noRowNoFile() {
        val f = png()
        assertNull(keepPicture<String>(f, { null }, { _, _ -> true }, { dropped += it }))
        assertFalse(f.exists())
    }
}
