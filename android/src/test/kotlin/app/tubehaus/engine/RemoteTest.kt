package app.tubehaus.engine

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
}
