package com.example.data

import android.content.Context
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-based vault encryption using PBKDF2WithHmacSHA256 + AES/GCM/NoPadding (256-bit).
 * The derived SecretKey stays strictly in memory for the active session and is wiped on lock.
 * Also supports encrypted JSON backup export/import for phone switching.
 */
class VaultCrypto(context: Context? = null) {

    private val prefs = context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val rng = SecureRandom()

    @Volatile
    private var sessionKey: SecretKey? = null

    fun isPasswordConfigured(): Boolean {
        val p = prefs ?: return false
        return !p.getString(KEY_VERIFIER, null).isNullOrBlank() &&
            !p.getString(KEY_SALT, null).isNullOrBlank()
    }

    fun isUnlocked(): Boolean = sessionKey != null

    fun setupPassword(password: String): Pair<Boolean, String> {
        if (password.length < 4) return false to "Password kam se kam 4 akshar ka hona chahiye."
        val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
        val key = deriveKey(password.toCharArray(), salt)
        val verifier = encryptWithKey(VERIFIER_PLAIN, key)
        prefs?.edit()
            ?.putString(KEY_SALT, b64Encode(salt))
            ?.putString(KEY_VERIFIER, verifier)
            ?.apply()
        sessionKey = key
        return true to "Vault password set & unlocked"
    }

    fun unlock(password: String): Boolean {
        val p = prefs ?: return false
        val saltB64 = p.getString(KEY_SALT, null) ?: return false
        val verifier = p.getString(KEY_VERIFIER, null) ?: return false
        return runCatching {
            val salt = b64Decode(saltB64)
            val candidate = deriveKey(password.toCharArray(), salt)
            val plain = decryptWithKey(verifier, candidate)
            if (plain == VERIFIER_PLAIN) {
                sessionKey = candidate
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun lock() {
        sessionKey = null
    }

    fun removePassword(currentPassword: String): Boolean {
        if (!unlock(currentPassword)) return false
        prefs?.edit()?.remove(KEY_SALT)?.remove(KEY_VERIFIER)?.apply()
        sessionKey = null
        return true
    }

    fun encryptForSession(plainText: String): String? {
        val key = sessionKey ?: return null
        return runCatching { encryptWithKey(plainText, key) }.getOrNull()
    }

    fun decryptForSession(cipherText: String): String? {
        val key = sessionKey ?: return null
        return runCatching { decryptWithKey(cipherText, key) }.getOrNull()
    }

    /**
     * Encrypts an arbitrary backup JSON string using a user-supplied backup password
     * so it can be restored safely on a new phone.
     */
    fun encryptBackup(plainJson: String, password: String): String {
        require(password.length >= 4) { "Password must be at least 4 characters" }
        val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
        val key = deriveKey(password.toCharArray(), salt)
        val payload = encryptWithKey(plainJson, key)
        return "$BACKUP_HEADER:${b64Encode(salt)}:$payload"
    }

    fun decryptBackup(encryptedEnvelope: String, password: String): String {
        val parts = encryptedEnvelope.trim().split(":")
        require(parts.size == 4 && parts[0] == BACKUP_HEADER) {
            "Invalid Vayu encrypted backup format"
        }
        val salt = b64Decode(parts[1])
        val payload = "${parts[2]}:${parts[3]}"
        val key = deriveKey(password.toCharArray(), salt)
        return decryptWithKey(payload, key)
    }

    private fun deriveKey(password: CharArray, salt: ByteArray): SecretKey {
        val spec = PBEKeySpec(password, salt, PBKDF2_ITERATIONS, KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val bytes = factory.generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(bytes, "AES")
    }

    private fun encryptWithKey(plainText: String, key: SecretKey): String {
        val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        val ct = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return "${b64Encode(iv)}:${b64Encode(ct)}"
    }

    private fun decryptWithKey(payload: String, key: SecretKey): String {
        val parts = payload.split(":")
        require(parts.size == 2) { "Invalid encrypted payload" }
        val iv = b64Decode(parts[0])
        val ct = b64Decode(parts[1])
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    private fun b64Encode(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(bytes)

    private fun b64Decode(str: String): ByteArray =
        Base64.getDecoder().decode(str)

    companion object {
        private const val PREFS_NAME = "vayu_vault_meta"
        private const val KEY_SALT = "vault_salt"
        private const val KEY_VERIFIER = "vault_verifier"
        private const val VERIFIER_PLAIN = "VAYU_VAULT_OK_V1"
        private const val BACKUP_HEADER = "VAYU_ENC_V1"
        private const val PBKDF2_ITERATIONS = 120_000
        private const val KEY_BITS = 256
        private const val SALT_BYTES = 16
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
