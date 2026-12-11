package io.github.romanvht.byedpi.utility

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts small secrets (proxy passwords) with an AES-256-GCM key that lives in the Android Keystore,
 * so the key never leaves the secure hardware or system keystore and is not part of any backup.
 *
 * Stored form: `enc:v1:` + Base64(iv + ciphertext + tag). Android 5.x (API 21-22) has no AES keys in the
 * keystore, there secrets stay readable in the app's private storage, which is also what older versions did.
 */
object SecretStore {
    private const val TAG = "SecretStore"
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "byediedpi_secrets"
    private const val PREFIX = "enc:v1:"
    private const val IV_SIZE = 12
    private const val TAG_BITS = 128

    val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M

    fun isEncrypted(value: String): Boolean = value.startsWith(PREFIX)

    /** Returns the value to store. Empty stays empty; without keystore support the value is returned as is. */
    fun encrypt(plain: String): String {
        if (plain.isEmpty() || !isSupported) return plain
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(create = true) ?: return plain)
            val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            PREFIX + Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e(TAG, "Encryption failed", e)
            plain
        }
    }

    /**
     * Returns the secret, or null when it can not be decrypted (key lost, data changed).
     * A value that was never encrypted (older versions, API 21-22) is returned as it is.
     */
    fun decrypt(stored: String): String? {
        if (!isEncrypted(stored)) return stored
        if (!isSupported) return null
        return try {
            val raw = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            if (raw.size <= IV_SIZE) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(create = false) ?: return null, GCMParameterSpec(TAG_BITS, raw, 0, IV_SIZE))
            String(cipher.doFinal(raw, IV_SIZE, raw.size - IV_SIZE), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot decrypt a stored secret: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create || !isSupported) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}
