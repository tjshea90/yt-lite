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
class Vault(private val file: File) : TokenVault {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return g.generateKey()
    }

    @Synchronized override fun load(): String? = runCatching {
        if (!file.isFile) null
        else {
            val b = file.readBytes()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, IV))
            String(c.doFinal(b, IV, b.size - IV), Charsets.UTF_8)
        }
    }.getOrNull()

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
        val out = try {
            encrypt(value)
        } catch (e: Exception) {
            // M32 F7: once more with the same key first (a passing Keystore error must not cost the key and the saved sign-in)
            try { encrypt(value) } catch (e2: Exception) {
                // the stored key will not encrypt (some tablets lose or invalidate it): a new one. What it protected is replaced right now
                runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
                encrypt(value)
            }
        }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(out)
        synchronized(commit) {
            if (mark != wiped.get()) { tmp.delete(); return@runCatching false }
            check(tmp.renameTo(file))
        }
        true
    }.getOrDefault(false)

    private fun encrypt(value: String): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return c.iv + c.doFinal(value.toByteArray(Charsets.UTF_8))
    }

    private companion object {
        const val ALIAS = "ytlite-account"
        const val IV = 12
    }
}
