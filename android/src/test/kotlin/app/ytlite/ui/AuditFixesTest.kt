package app.ytlite.ui

import app.ytlite.engine.Vtt
import app.ytlite.engine.urlEncode
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class AuditFixesTest {
    /** 8 or more caption lines with no text used to leave no passage and throw at wins.last() when the length was unknown */
    @Test fun blankCaptionsGiveAnEmptyResult() {
        val lines = (0 until 10).map { Vtt.Line(it * 1000L, it * 1000L + 900, "  ") }
        val r = Smart.analyze(lines, 0L, true)
        assertTrue(r.chapters.isEmpty())
    }

    @Test fun urlEncodeKeepsTheSafeSet() {
        assertEquals("a-b_c.d*e+f%26g", urlEncode("a-b_c.d*e f&g"))
    }
}
