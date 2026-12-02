package app.ytlite.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The one file the app fetches outside Google (clients.json, from its own repository): it must parse, or an update would be ignored. */
class RemoteTest {
    private val file = listOf("../clients.json", "clients.json").map(::File).first { it.isFile }

    @Test fun theCheckedInClientListParses() {
        val list = Remote.clients(file.readText())
        assertNotNull(list)
        assertTrue(list!!.size >= 2)
        for (c in list) {
            assertTrue(c.name, c.name.isNotEmpty() && c.version.isNotEmpty() && c.userAgent.isNotEmpty() && c.id > 0)
        }
        // names are unique: the player picks a client by name
        assertEquals(list.size, list.map { it.name }.distinct().size)
    }

    @Test fun aListWithoutPlayersIsRefused() {
        assertNull(Remote.clients("""{"players": []}"""))
        assertNull(Remote.clients("{}"))
    }

    @Test fun aPlayerMissingAFieldIsLeftOut() {
        val list = Remote.clients("""{"players": [{"name": "A", "version": "1", "id": 1}, {"name": "B", "version": "2", "id": 2, "userAgent": "ua", "extra": {"osName": "x", "androidSdkVersion": 30}}]}""")
        assertEquals(listOf("B"), list!!.map { it.name })
        assertEquals(30, list.first().extra["androidSdkVersion"])
        assertEquals("x", list.first().extra["osName"])
    }

    @Test fun textThatCouldSplitAHeaderOrIsAbsurdlyLongIsLeftOut() {
        val bad = "ua\\nX-Injected: 1"   // JSON: a line break inside the user agent
        val long = "x".repeat(500)
        val list = Remote.clients("""{"players": [
            {"name": "A", "version": "1", "id": 1, "userAgent": "$bad"},
            {"name": "B", "version": "1", "id": 0, "userAgent": "ua"},
            {"name": "C", "version": "$long", "id": 3, "userAgent": "ua"},
            {"name": "D", "version": "1", "id": 4, "userAgent": "ua", "extra": {"osName": "x\ny"}}]}""")
        assertEquals(listOf("D"), list!!.map { it.name })
        assertEquals("xy", list.first().extra["osName"])
    }

    @Test fun onlyTheFirstDozenPlayersAreKept() {
        val many = (1..30).joinToString(",") { """{"name": "P$it", "version": "1", "id": $it, "userAgent": "ua"}""" }
        assertEquals(12, Remote.clients("""{"players": [$many]}""")!!.size)
    }
}
