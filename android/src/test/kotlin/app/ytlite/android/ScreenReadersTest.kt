package app.ytlite.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the performance test's head says about the accessibility services that are switched on, and about the compilation of the app's code: the
 * words that are made of the numbers Android hands over (the numbers themselves need a tablet).
 */
class ScreenReadersTest {
    @Test fun a_service_that_reads_everything_is_told_with_what_it_asked_for() {
        // generic feedback, every event type, may read the window's content, asks for views marked not important, follows the other windows
        val s = ScreenReaders.service("com.example.helper/.Watcher", feedback = 16, events = -1, capabilities = 1, flags = 2 or 64, packages = null, ours = "io.example.app")
        assertEquals(
            "com.example.helper/.Watcher (feedback: generic; events: all event types; may read the window's content: yes; " +
                "asks for views marked not important too: yes; follows the other windows: yes; touch exploration: no; for: all apps)", s,
        )
    }

    @Test fun a_narrow_service_says_how_narrow() {
        // spoken feedback, only window state changes (32) and scrolls (4096), no content, one named app that is not this one
        val s = ScreenReaders.service("a/.B", feedback = 1, events = 32 or 4096, capabilities = 0, flags = 0, packages = listOf("other.app"), ours = "io.example.app")
        assertTrue(s, s.contains("feedback: spoken; events: 2 event type(s) (scrolls);"))
        assertTrue(s, s.contains("may read the window's content: no;"))
        assertTrue(s, s.endsWith("for: 1 named app(s), not this one)"))
        // the same with content changes among them, and this app among the named
        val t = ScreenReaders.service("a/.B", feedback = 1 or 32, events = 2048 or 4096 or 1, capabilities = 1, flags = 4, packages = listOf("io.example.app", "x"), ours = "io.example.app")
        assertTrue(t, t.contains("feedback: spoken/braille; events: 3 event type(s) (screen content changes and scrolls);"))
        assertTrue(t, t.contains("touch exploration: yes;"))
        assertTrue(t, t.endsWith("for: 2 named app(s), this one among them)"))
        val u = ScreenReaders.service("a/.B", feedback = 0, events = 2048, capabilities = 0, flags = 0, packages = emptyList(), ours = "o")
        assertTrue(u, u.contains("feedback: none; events: 1 event type(s) (screen content changes);"))
        assertTrue(u, u.endsWith("for: all apps)"))
    }

    @Test fun the_compilation_line_says_what_it_means_for_the_first_scrolls() {
        val compiled = Compilation.describe(code = 1, compiled = true, enqueued = false)
        assertTrue(compiled, compiled.startsWith("compiled with the baseline profile"))
        val waiting = Compilation.describe(code = 2, compiled = false, enqueued = true)
        assertTrue(waiting, waiting.contains("waits to be compiled") && waiting.contains("idle and charging"))
        // 0: the profile is in the app and nothing was installed from it yet (not "no profile was found": that is 327680)
        val notYet = Compilation.describe(code = 0, compiled = false, enqueued = false)
        assertTrue(notYet, notYet.startsWith("the baseline profile is in the app, but Android has not installed it yet (result code 0)") && notYet.contains("idle and charging"))
        assertFalse(notYet, notYet.contains("no baseline profile"))
        assertTrue(Compilation.describe(code = 327680, compiled = false, enqueued = false).startsWith("this build has no baseline profile in it (result code 327680)"))
        val other = Compilation.describe(code = 524288, compiled = false, enqueued = false)
        assertTrue(other, other.contains("result code 524288"))
        assertFalse(other, other.startsWith("compiled"))
    }
}
