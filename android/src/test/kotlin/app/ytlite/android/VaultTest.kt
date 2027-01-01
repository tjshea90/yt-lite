package app.ytlite.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.SecureRandom
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** M39 F4: a Keystore that refuses must not cost the sign-in that is saved. Plain AES keys stand for the Keystore's */
class VaultTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Plain : Vault.Keys {
        val keys = LinkedHashMap<String, SecretKey>()
        /** keys that can be listed but not used */
        val broken = HashSet<String>()
        var refusals = 0
        var makeFails = false
        var gets = 0
        override fun has(alias: String) = alias in keys
        override fun get(alias: String): SecretKey? {
            gets++
            if (alias in broken || refusals > 0) { refusals--; throw java.security.InvalidKeyException("no") }
            return keys[alias]
        }
        override fun make(alias: String): SecretKey {
            if (makeFails) throw java.security.ProviderException("no")
            broken -= alias
            return SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES").also { keys[alias] = it }
        }
        override fun delete(alias: String) { keys -= alias }
    }

    private val keys = Plain()
    private val file by lazy { File(tmp.root, "account") }
    private val vault get() = Vault(file, keys)

    @Test fun what_is_saved_is_read_again_and_the_file_does_not_show_it() {
        assertNull(vault.load()); assertTrue("looking makes no key", keys.keys.isEmpty())
        assertTrue(vault.save("secret")); assertEquals("secret", vault.load())
        assertFalse("secret" in file.readBytes().decodeToString())
        assertTrue(vault.save("newer")); assertEquals("newer", vault.load()); assertEquals(1, keys.keys.size)
        assertTrue(vault.save(null)); assertFalse(file.exists()); assertNull(vault.load())
    }

    @Test fun one_refusal_costs_nothing() {
        vault.save("a"); keys.refusals = 1
        assertTrue(vault.save("b")); assertEquals("b", vault.load()); assertEquals(setOf("ytlite-account"), keys.keys.keys)
    }

    @Test fun two_refusals_and_no_new_key_leave_the_old_sign_in_readable() {
        vault.save("old"); keys.refusals = 2; keys.makeFails = true
        assertFalse(vault.save("new"))
        assertEquals("old", vault.load())
    }

    @Test fun a_new_file_that_can_not_take_its_place_leaves_the_old_one_readable() {
        vault.save("old"); keys.refusals = 2
        File(tmp.root, "account.tmp").mkdirs()          // the new one can't be written
        assertFalse(vault.save("new"))
        assertEquals("old", vault.load())
        // and the next time it can: the key that opens the old file is not the one that is replaced
        File(tmp.root, "account.tmp").deleteRecursively()
        assertTrue(vault.save("new")); assertEquals("new", vault.load()); assertEquals(1, keys.keys.size)
    }

    @Test fun a_key_that_is_lost_is_replaced_by_one_under_the_other_name_and_back() {
        vault.save("a"); keys.broken += "ytlite-account"
        assertTrue(vault.save("b")); assertEquals("b", vault.load()); assertEquals(setOf("ytlite-account-b"), keys.keys.keys)
        keys.broken += "ytlite-account-b"
        assertTrue(vault.save("c")); assertEquals("c", vault.load()); assertEquals(setOf("ytlite-account"), keys.keys.keys)
    }

    @Test fun a_forgetting_during_a_save_wins() {
        vault.save("a")
        lateinit var v: Vault
        val k = object : Vault.Keys by keys { override fun get(alias: String): SecretKey? { v.save(null); return keys.get(alias) } }
        v = Vault(file, k)
        assertFalse(v.save("b")); assertFalse(file.exists())
    }

    @Test fun who_gets_the_media_session() {
        assertTrue(mayControl(10_050, 10_050, false)); assertTrue("a headset button", mayControl(-1, 10_050, false)); assertTrue(mayControl(1_000, 10_050, true))
        assertFalse("another app", mayControl(10_051, 10_050, false))
    }
}
