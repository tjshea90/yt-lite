package app.tubehaus.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.tubehaus.engine.TokenVault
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

    @Synchronized override fun save(value: String?): Boolean = runCatching {
        if (value == null) {
            file.delete()
        } else {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            val out = c.iv + c.doFinal(value.toByteArray(Charsets.UTF_8))
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeBytes(out)
            check(tmp.renameTo(file))
        }
        true
    }.getOrDefault(false)

    private companion object {
        const val ALIAS = "tubehaus-go-account"
        const val IV = 12
    }
}
