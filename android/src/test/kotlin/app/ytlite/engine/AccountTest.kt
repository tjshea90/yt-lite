package app.ytlite.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The sign-in against a local server that answers the way YouTube's TV sign-in did when this was written (checked live, without
 * an account, on 2026-12-02): the TV page and its script, the device code, the token polling and refresh. What this cannot show is
 * how YouTube answers an approved code and a Premium account: that needs the real tablet and account.
 */
class AccountTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val vault = MemVault()

    private class MemVault : TokenVault {
        var data: String? = null
        override fun load(): String? = data
        override fun save(value: String?): Boolean { data = value; return true }
    }

    private fun now() = System.currentTimeMillis() / 1000

    @Before fun setUp() {
        server = MockWebServer().also { it.start() }
        val base = server.url("/").toString().trimEnd('/')
        Account.resetForTest(vault)
        Account.tvPageUrl = "$base/tv"
        Account.originBase = base
        Account.oauthBase = "$base/o/oauth2"
        Account.revokeUrl = "$base/revoke"
        InnerTube.baseUrl = base
        // a saved visitor identity, so InnerTube doesn't go and ask for one
        val f = tmp.newFile("identity.json")
        f.writeText("""{"visitorData":"VISITOR","at":${now()}}""")
        InnerTube.identityFile = f.toOkioPath()
        vault.data = null
    }

    @After fun tearDown() {
        InnerTube.baseUrl = null
        runCatching { server.shutdown() }
    }

    private fun seed(access: String, refresh: String, expSec: Long) {
        vault.data = """{"v":1,"access":"$access","refresh":"$refresh","exp":$expSec,"cid":"cid.apps.googleusercontent.com","sec":"sec","scope":"s","since":${now()}}"""
        Account.resetForTest(vault)
    }

    @Test fun reads_the_TV_client_from_the_page_and_asks_for_a_code() {
        runBlocking {
            server.enqueue(MockResponse().setBody("""<html><script id="base-js" src="/s/_/kabuki/_/js/k=x/m=base"></script></html>"""))
            server.enqueue(MockResponse().setBody("""var a={clientId:"123-abc.apps.googleusercontent.com",Tq:"SECRETSECRETSECRET1234",scopes:"http://gdata.youtube.com https://www.googleapis.com/auth/youtube-paid-content"};"""))
            server.enqueue(MockResponse().setBody("""{"device_code":"DC","user_code":"ABCD-EFGH-IJKL","verification_url":"https://www.google.com/device","expires_in":1800,"interval":5}"""))
            val d = Account.begin()
            assertEquals("ABCD-EFGH-IJKL", d.userCode)
            assertEquals("https://www.google.com/device", d.url)
            assertEquals(5, d.intervalSec)
            assertEquals("/tv", server.takeRequest().path)
            assertEquals("/s/_/kabuki/_/js/k=x/m=base", server.takeRequest().path)
            val req = server.takeRequest()
            assertEquals("/o/oauth2/device/code", req.path)
            val body = parse(req.body.readUtf8())
            assertEquals("123-abc.apps.googleusercontent.com", body.at("client_id").str)
            assertTrue(body.at("scope").str!!.contains("youtube-paid-content"))
            assertEquals("ytlr::", body.at("model_name").str)
            assertNotNull(body.at("device_id").str)
        }
    }

    @Test fun a_changed_TV_script_is_an_error_not_a_crash() {
        runBlocking {
            server.enqueue(MockResponse().setBody("""<script id="base-js" src="/s/x/m=base"></script>"""))
            server.enqueue(MockResponse().setBody("""var nothing="here";"""))
            val e = assertThrows(YtError::class.java) { runBlocking { Account.begin() } }
            assertTrue(e.message!!.contains("changed"))
        }
    }

    @Test fun polling_waits_then_keeps_the_tokens_in_the_vault() {
        runBlocking {
            val d = DeviceCode("DC", "CODE", "https://www.google.com/device", Sys.nowMs() + 60_000, 5, "cid.apps.googleusercontent.com", "sec")
            server.enqueue(MockResponse().setBody("""{"error":"authorization_pending","error_description":"Precondition Required"}"""))
            server.enqueue(MockResponse().setBody("""{"error":"slow_down"}"""))
            server.enqueue(MockResponse().setBody("""{"access_token":"AT1","refresh_token":"RT1","expires_in":3600,"scope":"s","token_type":"Bearer"}"""))
            assertEquals(Poll.PENDING, Account.poll(d))
            assertFalse(Account.isSignedIn)
            assertEquals(Poll.SLOW_DOWN, Account.poll(d))
            assertEquals(Poll.DONE, Account.poll(d))
            assertTrue(Account.isSignedIn)
            assertEquals("AT1", Account.bearer())
            assertTrue(vault.data!!.contains("RT1"))
            val b = parse(server.takeRequest().body.readUtf8())
            assertEquals("DC", b.at("code").str)
            assertEquals("http://oauth.net/grant_type/device/1.0", b.at("grant_type").str)
        }
    }

    @Test fun a_declined_or_expired_code_is_told_apart() {
        runBlocking {
            val d = DeviceCode("DC", "CODE", "u", Sys.nowMs() + 60_000, 5, "cid", "sec")
            server.enqueue(MockResponse().setBody("""{"error":"access_denied"}"""))
            server.enqueue(MockResponse().setBody("""{"error":"expired_token"}"""))
            assertEquals(Poll.DENIED, Account.poll(d))
            assertEquals(Poll.EXPIRED, Account.poll(d))
            assertEquals(Poll.EXPIRED, Account.poll(DeviceCode("DC", "CODE", "u", Sys.nowMs() - 1, 5, "cid", "sec")))
            assertFalse(Account.isSignedIn)
        }
    }

    @Test fun an_expired_token_is_renewed_once_and_kept() {
        runBlocking {
            seed("OLD", "RT1", now() - 10)
            server.enqueue(MockResponse().setBody("""{"access_token":"NEW","expires_in":3600,"token_type":"Bearer"}"""))
            assertEquals("NEW", Account.bearer())
            val b = parse(server.takeRequest().body.readUtf8())
            assertEquals("refresh_token", b.at("grant_type").str)
            assertEquals("RT1", b.at("refresh_token").str)
            // the answer had no new refresh token: the old one stays
            assertTrue(vault.data!!.contains("NEW") && vault.data!!.contains("RT1"))
            assertEquals("NEW", Account.bearer())
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun a_revoked_grant_signs_out_for_good() {
        runBlocking {
            seed("OLD", "RT1", now() - 10)
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant","error_description":"Bad Request"}"""))
            assertNull(Account.bearer())
            assertFalse(Account.isSignedIn)
            assertNull(vault.data)
        }
    }

    @Test fun no_network_keeps_using_a_token_that_still_has_time() {
        runBlocking {
            seed("STILL-GOOD", "RT1", now() + 60)   // inside the 2 minutes where a renewal is tried
            server.shutdown()
            assertEquals("STILL-GOOD", Account.bearer())
            assertTrue(Account.isSignedIn)
        }
    }

    @Test fun the_token_goes_with_the_TV_client_only_and_a_401_gets_one_fresh_token() {
        runBlocking {
            seed("AT", "RT1", now() + 3600)
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401}}"""))
            server.enqueue(MockResponse().setBody("""{"access_token":"AT2","expires_in":3600}"""))
            server.enqueue(MockResponse().setBody("""{"playabilityStatus":{"status":"OK"}}"""))
            val d = InnerTube.call("player", mapOf("videoId" to "abc"), Clients.TV, authenticated = true)
            assertEquals("OK", d.at("playabilityStatus.status").str)
            val r1 = server.takeRequest()
            val r2 = server.takeRequest()
            val r3 = server.takeRequest()
            assertTrue(r1.path!!.startsWith("/youtubei/v1/player"))
            assertEquals("Bearer AT", r1.getHeader("Authorization"))
            assertEquals("/o/oauth2/token", r2.path)
            assertEquals("Bearer AT2", r3.getHeader("Authorization"))
            // any other client never gets it
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            InnerTube.call("player", mapOf("videoId" to "abc"), Clients.WEB)
            assertNull(server.takeRequest().getHeader("Authorization"))
        }
    }

    @Test fun a_TV_call_not_marked_authenticated_sends_no_token_even_when_signed_in() {
        runBlocking {
            seed("AT", "RT1", now() + 3600)
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            InnerTube.call("player", mapOf("videoId" to "abc"), Clients.TV)
            assertNull(server.takeRequest().getHeader("Authorization"))
        }
    }

    @Test fun signed_out_the_TV_client_sends_no_token() {
        runBlocking {
            server.enqueue(MockResponse().setBody("""{"ok":true}"""))
            InnerTube.call("player", mapOf("videoId" to "abc"), Clients.TV, authenticated = true)
            assertNull(server.takeRequest().getHeader("Authorization"))
        }
    }

    @Test fun premium_is_remembered_with_the_sign_in_and_forgotten_with_it() {
        runBlocking {
            seed("AT", "RT1", now() + 3600)
            assertFalse(Account.premium)
            Account.sawPremium()
            assertTrue(Account.premium)
            // kept on another thread (the Keystore is never asked on the caller's)
            val end = System.currentTimeMillis() + 5_000
            while (vault.data?.contains("\"prem\":true") != true && System.currentTimeMillis() < end) Thread.sleep(20)
            assertTrue(vault.data!!.contains("\"prem\":true"))
            // the app starts again: the sign-in and what it learned come back from the vault
            Account.resetForTest(vault)
            assertTrue(Account.isSignedIn)
            assertTrue(Account.premium)
            // a renewal of the token keeps it
            vault.data = vault.data!!.replace(Regex("\"exp\":\\d+"), "\"exp\":${now() - 10}")
            Account.resetForTest(vault)
            server.enqueue(MockResponse().setBody("""{"access_token":"NEW","expires_in":3600,"token_type":"Bearer"}"""))
            assertEquals("NEW", Account.bearer())
            assertTrue(Account.premium)
            assertTrue(vault.data!!.contains("\"prem\":true"))
            // another account signing in starts without it
            val d = DeviceCode("DC", "CODE", "u", Sys.nowMs() + 60_000, 5, "cid.apps.googleusercontent.com", "sec")
            server.enqueue(MockResponse().setBody("""{"access_token":"AT9","refresh_token":"RT9","expires_in":3600,"scope":"s"}"""))
            assertEquals(Poll.DONE, Account.poll(d))
            assertFalse(Account.premium)
            assertTrue(vault.data!!.contains("\"prem\":false"))
            // signing out forgets everything
            Account.sawPremium()
            Account.signOut(revoke = false)
            assertFalse(Account.premium)
            assertNull(vault.data)
        }
    }

    // ---- the screen must never wait on the vault (the Android Keystore): the sign-in froze the page on the tablet

    /** a vault that does not answer until [gate] opens, as a stuck Keystore does */
    private class StuckVault : TokenVault {
        val gate = CountDownLatch(1)
        @Volatile var savedOn: String? = null
        override fun load(): String? { gate.await(30, TimeUnit.SECONDS); return null }
        override fun save(value: String?): Boolean { savedOn = Thread.currentThread().name; gate.await(30, TimeUnit.SECONDS); return true }
    }

    private fun approved() = MockResponse().setBody("""{"access_token":"AT1","refresh_token":"RT1","expires_in":3600,"scope":"s"}""")
    private fun pending() = MockResponse().setBody("""{"error":"authorization_pending","error_description":"Precondition Required"}""")

    @Test fun a_vault_that_does_not_answer_is_given_up_on_and_the_sign_in_goes_on_in_memory() {
        val stuck = StuckVault()
        Account.resetForTest(stuck)
        Account.vaultPatienceMs = 300
        runBlocking {
            val d = DeviceCode("DC", "CODE", "u", Sys.nowMs() + 60_000, 5, "cid.apps.googleusercontent.com", "sec")
            server.enqueue(approved())
            val t0 = System.currentTimeMillis()
            assertEquals(Poll.DONE, Account.poll(d))
            assertTrue("the poll waited " + (System.currentTimeMillis() - t0) + " ms for the vault", System.currentTimeMillis() - t0 < 5_000)
            // signed in, in memory: the player and the screens use it at once
            assertTrue(Account.isSignedIn)
            assertEquals("AT1", Account.bearer())
            assertTrue(Account.trailText(), Account.trailText().contains("did not answer"))
        }
        // the vault was never asked on the caller's thread (on the tablet that is the main thread)
        assertTrue(stuck.savedOn.toString(), stuck.savedOn!!.startsWith("DefaultDispatcher-worker"))
        // slow, not stuck: when it finishes, the flag follows
        stuck.gate.countDown()
        val end = System.currentTimeMillis() + 3_000
        while (!Account.kept && System.currentTimeMillis() < end) Thread.sleep(20)
        assertTrue(Account.kept)
    }

    @Test fun a_page_closed_while_the_tokens_are_being_kept_does_not_lose_them() {
        // YouTube hands the tokens over once: when they are in, keeping them is not cancelled with the page
        val stuck = StuckVault()
        Account.resetForTest(stuck)
        Account.vaultPatienceMs = 10_000
        val d = DeviceCode("DC", "CODE", "u", Sys.nowMs() + 60_000, 5, "cid.apps.googleusercontent.com", "sec")
        server.enqueue(approved())
        runBlocking {
            val job = launch(Dispatchers.Default) { Account.poll(d) }
            val end = System.currentTimeMillis() + 5_000
            while (stuck.savedOn == null && System.currentTimeMillis() < end) delay(10)
            assertNotNull("the vault was asked", stuck.savedOn)
            job.cancel()                 // the page is closed now
            stuck.gate.countDown()
            job.join()
        }
        assertTrue(Account.isSignedIn)
        assertTrue(Account.signedIn.value)
        assertTrue(Account.kept)
    }

    @Test fun a_screen_asking_if_signed_in_does_not_wait_for_the_vault_to_load() {
        val stuck = StuckVault()
        Account.resetForTest(stuck)
        val t0 = System.currentTimeMillis()
        assertFalse(Account.signedIn.value)
        assertTrue("it waited " + (System.currentTimeMillis() - t0) + " ms", System.currentTimeMillis() - t0 < 1_000)
        // let the background load finish before the next test starts over (isSignedIn joins it)
        stuck.gate.countDown()
        assertFalse(Account.isSignedIn)
    }

    @Test fun the_sign_in_log_says_what_happened_and_holds_no_secret() {
        runBlocking {
            server.enqueue(MockResponse().setBody("""<html><script id="base-js" src="/s/_/kabuki/_/js/k=x/m=base"></script></html>"""))
            server.enqueue(MockResponse().setBody("""var a={clientId:"123-abc.apps.googleusercontent.com",Tq:"SECRETSECRETSECRET1234",scopes:"s"};"""))
            server.enqueue(MockResponse().setBody("""{"device_code":"DEVICECODE9","user_code":"ABCD-EFGH-IJKL","verification_url":"https://www.google.com/device","expires_in":1800,"interval":5}"""))
            val d = Account.begin()
            server.enqueue(pending()); server.enqueue(pending())
            server.enqueue(MockResponse().setBody("""{"access_token":"ACCESSTOKEN7","refresh_token":"REFRESHTOKEN7","expires_in":3600,"scope":"s"}"""))
            assertEquals(Poll.PENDING, Account.poll(d))
            assertEquals(Poll.PENDING, Account.poll(d))
            assertEquals(Poll.DONE, Account.poll(d))
            val log = Account.trailText()
            assertTrue(log, log.contains("code received"))
            assertTrue(log, log.contains("authorization_pending"))
            assertTrue(log, log.contains("approved on try 3"))
            // the same "not yet" every five seconds is one line, not a page
            assertEquals(log, 1, Regex("authorization_pending").findAll(log).count())
            for (secret in listOf("ACCESSTOKEN7", "REFRESHTOKEN7", "SECRETSECRETSECRET1234", "DEVICECODE9", "ABCD-EFGH-IJKL")) assertFalse(secret, log.contains(secret))
        }
    }

    @Test fun the_log_is_short_however_long_the_waiting() {
        runBlocking {
            val d = DeviceCode("DC", "CODE", "u", Sys.nowMs() + 600_000, 5, "cid", "sec")
            repeat(30) { i ->
                server.enqueue(MockResponse().setBody(if (i % 2 == 0) """{"error":"authorization_pending"}""" else """{"error":"slow_down"}"""))
                Account.poll(d)
            }
            // every change of answer is a line, but never more than the 24 kept
            assertTrue(Account.trailText().lines().size <= 24)
        }
    }

    @Test fun slow_down_adds_five_seconds_up_to_twenty() {
        assertEquals(10_000L, Account.nextWaitMs(5_000, Poll.SLOW_DOWN))
        assertEquals(20_000L, Account.nextWaitMs(18_000, Poll.SLOW_DOWN))
        assertEquals(20_000L, Account.nextWaitMs(20_000, Poll.SLOW_DOWN))
        assertEquals(5_000L, Account.nextWaitMs(5_000, Poll.PENDING))
    }

    @Test fun an_access_token_without_a_refresh_token_is_no_sign_in_and_says_so() {
        runBlocking {
            val d = DeviceCode("DC", "CODE", "u", Sys.nowMs() + 60_000, 5, "cid", "sec")
            server.enqueue(MockResponse().setBody("""{"access_token":"AT1","expires_in":3600}"""))
            assertEquals(Poll.FAILED, Account.poll(d))
            assertFalse(Account.isSignedIn)
            assertTrue(Account.trailText(), Account.trailText().contains("without a refresh token"))
        }
    }
    // M32 F7: a sign-out while the vault is still writing the new sign-in wins: nothing is left in the vault, the screens say signed out
    /** a vault whose writing of a sign-in waits for [gate]; deleting never waits (Vault.save(null) is a file delete) */
    private class SlowWriteVault : TokenVault {
        val gate = CountDownLatch(1)
        @Volatile var data: String? = null
        @Volatile var writing = false
        @Volatile var written = false
        override fun load(): String? = data
        override fun save(value: String?): Boolean {
            if (value == null) { data = null; return true }
            writing = true
            gate.await(30, TimeUnit.SECONDS)
            data = value
            written = true
            return true
        }
    }

    private fun signOutWhileKeeping(patienceMs: Long) {
        val v = SlowWriteVault()
        Account.resetForTest(v)
        Account.vaultPatienceMs = patienceMs
        val d = DeviceCode("DC", "CODE", "u", Sys.nowMs() + 60_000, 5, "cid.apps.googleusercontent.com", "sec")
        server.enqueue(approved())
        runBlocking {
            val job = launch(Dispatchers.Default) { Account.poll(d) }
            val end = System.currentTimeMillis() + 5_000
            while (!v.writing && System.currentTimeMillis() < end) delay(10)
            assertTrue("the vault was asked", v.writing)
            if (patienceMs < 1000) job.join()     // the patience ran out first: signed in, in memory
            Account.signOut(revoke = false)
            v.gate.countDown()                     // the late write lands after the sign-out
            job.join()
        }
        val end = System.currentTimeMillis() + 3_000
        // the late write has landed first (looking before it did, the check below could meet it on its way: a failure now and then)
        while (!v.written && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue("the late write landed", v.written)
        while (v.data != null && System.currentTimeMillis() < end) Thread.sleep(20)
        assertNull("nothing is left to sign in with at the next start", v.data)
        assertFalse(Account.isSignedIn)
        assertFalse(Account.signedIn.value)
    }

    @Test fun a_sign_out_while_the_vault_writes_leaves_nothing_behind() = signOutWhileKeeping(10_000)

    @Test fun a_sign_out_after_the_vault_was_given_up_on_leaves_nothing_behind() = signOutWhileKeeping(300)

    // ---- M39 F5: what comes back from a renewal that hung belongs to the sign-in it was asked for

    private fun renewal() = MockResponse().setBodyDelay(600, TimeUnit.MILLISECONDS).setBody("""{"access_token":"AT-late","refresh_token":"RT-late","expires_in":3600}""")
    private fun saved() = vault.data

    /** [meanwhile] happens while a renewal of the sign-in "AT0" is under way; then what the vault holds */
    private fun whileRenewing(answer: MockResponse, meanwhile: suspend () -> Unit): String? = runBlocking {
        seed("AT0", "RT0", now() - 10)
        server.enqueue(answer)
        val r = kotlinx.coroutines.CompletableDeferred<String?>()
        val j = launch(Dispatchers.IO) { r.complete(Account.bearer()) }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        meanwhile()
        j.join()
        delay(100)
        r.await()
    }

    @Test fun signed_out_during_a_renewal_stays_signed_out() {
        assertNull(whileRenewing(renewal()) { Account.signOut(revoke = false) })
        assertFalse(Account.isSignedIn); assertFalse(Account.signedIn.value); assertNull(saved())
    }

    @Test fun signed_in_anew_during_a_renewal_keeps_the_new_sign_in() {
        fun test(late: MockResponse) {
            whileRenewing(late) {
                Account.signOut(revoke = false)
                server.enqueue(approved())
                assertEquals(Account.Poll.DONE, Account.poll(DeviceCode("DC", "U", "u", System.currentTimeMillis() + 60_000, 5, "cid", "sec")))
                server.takeRequest(5, TimeUnit.SECONDS)
            }
            assertTrue(Account.isSignedIn); assertTrue(Account.signedIn.value)
            assertTrue(saved(), "AT1" in saved()!! && "late" !in saved()!!)
        }
        test(renewal())
        test(MockResponse().setBodyDelay(600, TimeUnit.MILLISECONDS).setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
    }

    @Test fun premium_seen_during_a_renewal_does_not_write_the_old_tokens_back() {
        assertEquals("AT-late", whileRenewing(renewal()) { Account.sawPremium() })
        assertTrue(saved(), "AT-late" in saved()!! && "\"prem\":true" in saved()!!)
    }
}
