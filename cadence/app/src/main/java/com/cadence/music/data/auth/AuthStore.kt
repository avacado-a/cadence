package com.cadence.music.data.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.authDataStore: DataStore<Preferences> by preferencesDataStore(name = "cadence_auth")

@Serializable
data class AuthSession(
    val cookie: String = "",
    val sapisid: String = "",
    val visitorData: String = "",
    val authUser: String = "0",
    val accountName: String = "",
    val accountEmail: String = "",
    val avatarUrl: String = "",
) {
    val isSignedIn: Boolean get() = cookie.isNotBlank() && sapisid.isNotBlank()
}

object AuthHashUtil {
    fun computeSapisidHash(sapisid: String, timestampSeconds: Long = System.currentTimeMillis() / 1000L, origin: String = "https://music.youtube.com"): String {
        val input = "$timestampSeconds $sapisid $origin"
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "SAPISIDHASH ${timestampSeconds}_$hex"
    }

    fun extractSapisidFromCookie(cookie: String): String {
        val pairs = cookie.split(";").map { it.trim() }
        for (pair in pairs) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val key = pair.substring(0, idx).trim()
                val value = pair.substring(idx + 1).trim()
                if (key == "SAPISID" || key == "__Secure-3PAPISID") {
                    return value
                }
            }
        }
        return ""
    }
}

class AuthStore(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }
    private val keyAlias = "CadenceAuthKeyV1"
    private val encryptedSessionKey = stringPreferencesKey("encrypted_session")
    private val visitorDataKey = stringPreferencesKey("visitor_data")

    private val _session = MutableStateFlow(AuthSession())
    val session: StateFlow<AuthSession> = _session.asStateFlow()

    suspend fun initialize() {
        val prefs = context.authDataStore.data.first()
        val encrypted = prefs[encryptedSessionKey]
        val visitor = prefs[visitorDataKey].orEmpty()
        if (!encrypted.isNullOrBlank()) {
            val decrypted = runCatching { decrypt(encrypted) }.getOrNull()
            if (!decrypted.isNullOrBlank()) {
                val parsed = runCatching { json.decodeFromString<AuthSession>(decrypted) }.getOrNull()
                if (parsed != null) {
                    _session.value = if (parsed.visitorData.isBlank() && visitor.isNotBlank()) {
                        parsed.copy(visitorData = visitor)
                    } else parsed
                    return
                }
            }
        }
        if (visitor.isNotBlank()) {
            _session.value = AuthSession(visitorData = visitor)
        }
    }

    suspend fun saveSession(newSession: AuthSession) {
        val encoded = json.encodeToString(newSession)
        val encrypted = encrypt(encoded)
        context.authDataStore.edit { prefs ->
            prefs[encryptedSessionKey] = encrypted
            if (newSession.visitorData.isNotBlank()) {
                prefs[visitorDataKey] = newSession.visitorData
            }
        }
        _session.value = newSession
    }

    suspend fun updateVisitorData(visitorData: String) {
        if (visitorData.isBlank()) return
        context.authDataStore.edit { prefs ->
            prefs[visitorDataKey] = visitorData
        }
        val current = _session.value
        if (current.visitorData != visitorData) {
            val updated = current.copy(visitorData = visitorData)
            if (updated.isSignedIn) {
                saveSession(updated)
            } else {
                _session.value = updated
            }
        }
    }

    suspend fun clearSession() {
        val visitor = _session.value.visitorData
        context.authDataStore.edit { prefs ->
            prefs.remove(encryptedSessionKey)
        }
        _session.value = AuthSession(visitorData = visitor)
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        keyGenerator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return keyGenerator.generateKey()
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(cipherText: String): String {
        val combined = Base64.decode(cipherText, Base64.NO_WRAP)
        val iv = combined.copyOfRange(0, 12)
        val encrypted = combined.copyOfRange(12, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }
}
