package com.tonbiattack.noisemesh.sync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Stores the sensor bearer token; production implementations protect it with Android Keystore. */
interface SecretStore {
    fun saveToken(token: String)
    fun loadToken(): String?
    fun clearToken()
}

class InMemorySecretStore : SecretStore {
    private var token: String? = null
    override fun saveToken(token: String) {
        this.token = token
    }

    override fun loadToken(): String? = token
    override fun clearToken() {
        token = null
    }
}

/**
 * Encrypts the sensor token with an AES-256-GCM key held in Android Keystore and keeps only the
 * ciphertext/IV in private SharedPreferences. The key never leaves the Keystore; backup is
 * disabled in the manifest so the ciphertext does not get restored onto another device.
 */
class KeystoreSecretStore(context: Context) : SecretStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun getOrCreateKey(): SecretKey {
        val store = keyStore()
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    override fun saveToken(token: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        prefs.edit()
            .putString(KEY_CIPHERTEXT, Base64.encodeToString(combined, Base64.NO_WRAP))
            .commit()
    }

    override fun loadToken(): String? {
        val encoded = prefs.getString(KEY_CIPHERTEXT, null) ?: return null
        return try {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= IV_BYTES) return null
            val iv = combined.copyOfRange(0, IV_BYTES)
            val ciphertext = combined.copyOfRange(IV_BYTES, combined.size)
            val key = keyStore().getKey(ALIAS, null) as? SecretKey ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Exception) {
            // Key invalidated or corrupt ciphertext: treat as not paired and require pairing again.
            null
        }
    }

    override fun clearToken() {
        prefs.edit().remove(KEY_CIPHERTEXT).commit()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "noise_mesh_sensor_token_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val PREFS_NAME = "noise_mesh_secret"
        private const val KEY_CIPHERTEXT = "sensor_token_gcm"
    }
}
