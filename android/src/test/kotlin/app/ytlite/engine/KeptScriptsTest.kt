package app.ytlite.engine

import app.ytlite.android.KeptScripts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** M37: the folder of preprocessed player scripts: two of them, whole ones only, and which player was used last. */
class KeptScriptsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir by lazy { File(tmp.root, "ejs") }
    private val kept by lazy { KeptScripts(dir) }
    private fun whole(s: String) = s + "\n" + KeptScripts.END

    @Test fun the_newest_two_stay_and_the_note_says_which_was_last() {
        assertNull(kept.last())
        val keys = listOf("one", "two", "three").map(kept::key)
        assertEquals(32, keys[0].length)
        keys.forEachIndexed { i, k ->
            kept.write(k, whole("script $i"))
            File(dir, "player-$k.js").setLastModified(1_000_000L * (i + 1))
            kept.remember(k, KeptPlayer("0000000$i", 20400 + i, 5L + i))
        }
        assertNull("the oldest went", kept.read(keys[0]))
        assertEquals(whole("script 1"), kept.read(keys[1]))
        assertEquals(whole("script 2"), kept.read(keys[2]))
        assertEquals(keys[2] to KeptPlayer("00000002", 20402, 7), kept.last())
        // back to the one before (YouTube hands out both for a while)
        kept.remember(keys[1], KeptPlayer("00000001", 20401, 9))
        assertEquals(keys[1], kept.last()!!.first)
        assertEquals(3, dir.listFiles()!!.size)
    }

    @Test fun a_cut_script_is_not_read_and_one_that_is_gone_is_not_named() {
        val k = kept.key("x")
        kept.write(k, "half of it")
        assertNull(kept.read(k))
        kept.remember(k, KeptPlayer("aaaaaaaa", 1, 1))
        kept.delete(k)
        assertNull(kept.last())
        kept.remember(k, KeptPlayer("bbbbbbbb", 2, 2))
        assertNull("nothing to remember for a script that is not there", kept.last())
    }

    @Test fun what_an_earlier_version_kept_is_found_and_rubbish_in_the_note_is_no_crash() {
        val k = kept.key("old")
        dir.mkdirs()
        File(dir, "player-$k.js").writeText(whole("old one"))      // (1.20.2 kept one, without a note)
        assertEquals(whole("old one"), kept.read(k))
        assertNull(kept.last())
        for (bad in listOf("", "a b", "$k id notanumber 5", "$k id 1 2 3")) { File(dir, "current.txt").writeText(bad); assertNull(bad, kept.last()) }
        kept.write(kept.key("new"), whole("new one"))
        assertTrue(File(dir, "player-$k.js").isFile)
    }
}
