package app.ytlite.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.ytlite.engine.TokenVault
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The account's tokens: AES-256-GCM encrypted with a key that stays inside the Android Keystore (never in the app's files),
 * written to the app's private storage. Nothing is logged. When the Keystore misbehaves (some cheap tablets do after an update)
 * [load] answers null and the person signs in again; [save] says false and the sign-in then lasts only until the app closes.
 * Never called from the main thread (the account code keeps it off it and gives up on a Keystore that does not answer).
 */
class Vault(private val file: File, private val keys: Keys = KeystoreKeys) : TokenVault {
    /** where the keys are (the tests have plain ones) */
    interface Keys {
        fun has(alias: String): Boolean
        fun get(alias: String): SecretKey?
        /** a new key under [alias], in place of one that is there */
        fun make(alias: String): SecretKey
        fun delete(alias: String)
    }

    private object KeystoreKeys : Keys {
        private val store: KeyStore get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        override fun has(alias: String) = store.containsAlias(alias)
        override fun get(alias: String) = store.getKey(alias, null) as? SecretKey
        override fun delete(alias: String) = store.deleteEntry(alias)
        override fun make(alias: String): SecretKey {
            val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            g.init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return g.generateKey()
        }
    }

    /** the saved text and the key it opens with: GCM says for sure whether a key fits. Never makes a key */
    private fun open(): Pair<String, String>? {
        if (!file.isFile) return null
        val b = file.readBytes()
        for (alias in ALIASES) runCatching {
            val key = keys.get(alias) ?: return@runCatching null
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, b, 0, IV))
            alias to String(c.doFinal(b, IV, b.size - IV), Charsets.UTF_8)
        }.getOrNull()?.let { return it }
        return null
    }

    @Synchronized override fun load(): String? = runCatching { open()?.second }.getOrNull()

    override fun save(value: String?): Boolean {
        // forgetting needs no key, so it never waits behind a Keystore call that is stuck
        if (value == null) {
            // M32 F7: the count and the deletes under one short lock with keep's last check and rename (no Keystore call inside it),
            // so a save that passed its check cannot rename its file in after this; true only when the file is really gone
            synchronized(commit) {
                wiped.incrementAndGet()
                runCatching { file.delete() }
                runCatching { File(file.parentFile, file.name + ".tmp").delete() }
                return !file.exists()
            }
        }
        return keep(value)
    }

    /** M32 F7: held for microseconds, never across a Keystore call */
    private val commit = Any()

    /** counts forgettings: a save that started before one must not bring the tokens back */
    private val wiped = java.util.concurrent.atomic.AtomicInteger()

    @Synchronized private fun keep(value: String): Boolean = runCatching {
        val mark = wiped.get()
        val there = ALIASES.filter { a -> runCatching { keys.has(a) }.getOrDefault(true) }
        var used = ""
        var out: ByteArray? = null
        // M32 F7: twice with the same key (a passing Keystore error must not cost the key and the saved sign-in)
        for (a in there) { out = tryEncrypt(value, a) ?: tryEncrypt(value, a); if (out != null) { used = a; break } }
        if (out == null) {
            // no key yet, or the one there will not encrypt (some tablets lose or invalidate it). M39: the new one gets the other name and the old one goes only when the new
            // file is in its place: it was deleted first, and when the new one failed too the sign-in was lost
            val opens = if (there.size == ALIASES.size) runCatching { open()?.first }.getOrNull() else there.firstOrNull()
            used = ALIASES.first { it != opens }
            out = encrypt(value, keys.make(used))
        }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(checkNotNull(out))
        synchronized(commit) {
            if (mark != wiped.get()) { tmp.delete(); return@runCatching false }
            check(tmp.renameTo(file))
        }
        for (a in there) if (a != used) runCatching { keys.delete(a) }
        true
    }.getOrDefault(false)

    private fun tryEncrypt(value: String, alias: String): ByteArray? = runCatching { keys.get(alias)?.let { encrypt(value, it) } }.getOrNull()

    private fun encrypt(value: String, key: SecretKey): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key)
        return c.iv + c.doFinal(value.toByteArray(Charsets.UTF_8))
    }

    private companion object {
        val ALIASES = listOf("ytlite-account", "ytlite-account-b")
        const val IV = 12
    }
}
