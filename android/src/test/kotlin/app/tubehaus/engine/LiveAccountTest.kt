package app.tubehaus.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The sign-in against YouTube itself, with no account: the TV page's client is read, a device code is asked for and polled
 * once (it can't be approved here, so the answer is "pending"). Skipped unless `TUBEHAUS_LIVE=1`:
 * `TUBEHAUS_LIVE=1 ./gradlew :android:testDebugUnitTest --tests '*LiveAccountTest*' -i`. Prints no code and no secret.
 */
class LiveAccountTest {
    @Test fun the_TV_sign_in_gives_a_device_code_and_it_is_pending() {
        assumeTrue("set TUBEHAUS_LIVE=1 to talk to YouTube", System.getenv("TUBEHAUS_LIVE") == "1")
        runBlocking {
            Account.resetForTest(null)
            val d = Account.begin()
            println("live sign-in: code length ${d.userCode.length}, page ${d.url}, interval ${d.intervalSec} s, client id ends ...${d.clientId.takeLast(24)}")
            assertTrue("a code people can type", d.userCode.length in 8..16)
            assertTrue(d.url.startsWith("https://www.google.com/"))
            assertTrue(d.clientId.endsWith(".apps.googleusercontent.com"))
            assertEquals(Poll.PENDING, Account.poll(d))
            println("live sign-in: poll -> PENDING (as expected before approval)")
        }
    }
}
