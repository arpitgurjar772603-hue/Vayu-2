package com.example.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Stores API keys and quota metadata using standard AndroidX EncryptedSharedPreferences
 * (AES256-SIV key encryption + AES256-GCM value encryption backed by Android Keystore).
 * Lazily initialized so Application startup stays fast and JVM Robolectric tests do not fail
 * before a secret is actually read or written.
 */
open class KeystoreSecretStorage(
    private val context: Context
) {
    private val encryptedPrefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    @Synchronized
    open fun putSecret(key: String, value: String): Result<Unit> {
        return runCatching {
            val ok = encryptedPrefs.edit().putString(key, value).commit()
            if (!ok) error("Encrypted storage commit returned false")
        }
    }

    @Synchronized
    open fun getSecret(key: String): String? {
        return runCatching {
            encryptedPrefs.getString(key, null)
        }.getOrNull()
    }

    @Synchronized
    fun removeSecret(key: String) {
        runCatching {
            encryptedPrefs.edit().remove(key).apply()
        }
    }

    @Synchronized
    fun clearAll() {
        runCatching {
            encryptedPrefs.edit().clear().apply()
        }
    }

    companion object {
        const val PREFS_NAME = "vayu_encrypted_keys"
    }
}
