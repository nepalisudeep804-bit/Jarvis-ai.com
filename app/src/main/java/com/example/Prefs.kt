package com.example

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class AssistantCharacter(val id: String) {
  JARVIS("jarvis"),
  SONIC("sonic"),
  ROCKY("rocky");

  fun next(): AssistantCharacter {
    return when (this) {
      JARVIS -> SONIC
      SONIC -> ROCKY
      ROCKY -> JARVIS
    }
  }

  companion object {
    fun fromId(raw: String?): AssistantCharacter {
      return when {
        raw.equals(SONIC.id, ignoreCase = true) -> SONIC
        raw.equals(ROCKY.id, ignoreCase = true) -> ROCKY
        else -> JARVIS
      }
    }
  }
}

/**
 * Manages user preferences: Jarvis & Sonic names, user name, active character,
 * Gemini Live voices, wake word mode, and API key.
 * API key is encrypted at rest using Android Keystore AES-256-GCM and never logged.
 */
class Prefs(context: Context) {
  private val prefs: SharedPreferences =
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  var apiKey: String
    get() {
      val encrypted = prefs.getString(KEY_API_KEY_ENC, "").orEmpty()
      if (encrypted.isBlank()) return ""
      val decrypted = decrypt(encrypted)
      AppLog.setRedactedSecret(decrypted)
      return decrypted
    }
    set(value) {
      val trimmed = value.trim()
      AppLog.setRedactedSecret(trimmed)
      if (trimmed.isEmpty()) {
        prefs.edit().remove(KEY_API_KEY_ENC).apply()
      } else {
        prefs.edit().putString(KEY_API_KEY_ENC, encrypt(trimmed)).apply()
      }
    }

  var assistantName: String
    get() = prefs.getString(KEY_ASSISTANT_NAME, DEFAULT_NAME)?.takeIf { it.isNotBlank() } ?: DEFAULT_NAME
    set(value) {
      val clean = value.trim().take(32).ifBlank { DEFAULT_NAME }
      prefs.edit().putString(KEY_ASSISTANT_NAME, clean).apply()
    }

  var voiceName: String
    get() = prefs.getString(KEY_VOICE_NAME, DEFAULT_VOICE)?.takeIf { it.isNotBlank() } ?: DEFAULT_VOICE
    set(value) {
      val clean = if (value in AVAILABLE_VOICES) value else DEFAULT_VOICE
      prefs.edit().putString(KEY_VOICE_NAME, clean).apply()
    }

  var wakeWordEnabled: Boolean
    get() = prefs.getBoolean(KEY_WAKE_WORD_ENABLED, false)
    set(value) {
      prefs.edit().putBoolean(KEY_WAKE_WORD_ENABLED, value).apply()
    }

  var activeCharacter: AssistantCharacter
    get() = AssistantCharacter.fromId(prefs.getString(KEY_ACTIVE_CHARACTER, AssistantCharacter.JARVIS.id))
    set(value) {
      prefs.edit().putString(KEY_ACTIVE_CHARACTER, value.id).apply()
    }

  var sonicName: String
    get() =
      prefs.getString(KEY_SONIC_NAME, DEFAULT_SONIC_NAME)
        ?.takeIf { it.isNotBlank() } ?: DEFAULT_SONIC_NAME
    set(value) {
      val clean = value.trim().take(32).ifBlank { DEFAULT_SONIC_NAME }
      prefs.edit().putString(KEY_SONIC_NAME, clean).apply()
    }

  var sonicVoiceName: String
    get() =
      prefs.getString(KEY_SONIC_VOICE_NAME, DEFAULT_SONIC_VOICE)
        ?.takeIf { it.isNotBlank() } ?: DEFAULT_SONIC_VOICE
    set(value) {
      val clean = if (value in AVAILABLE_VOICES) value else DEFAULT_SONIC_VOICE
      prefs.edit().putString(KEY_SONIC_VOICE_NAME, clean).apply()
    }

  var rockyName: String
    get() =
      prefs.getString(KEY_ROCKY_NAME, DEFAULT_ROCKY_NAME)
        ?.takeIf { it.isNotBlank() } ?: DEFAULT_ROCKY_NAME
    set(value) {
      val clean = value.trim().take(32).ifBlank { DEFAULT_ROCKY_NAME }
      prefs.edit().putString(KEY_ROCKY_NAME, clean).apply()
    }

  var rockyVoiceName: String
    get() =
      prefs.getString(KEY_ROCKY_VOICE_NAME, DEFAULT_ROCKY_VOICE)
        ?.takeIf { it.isNotBlank() } ?: DEFAULT_ROCKY_VOICE
    set(value) {
      val clean = if (value in AVAILABLE_VOICES) value else DEFAULT_ROCKY_VOICE
      prefs.edit().putString(KEY_ROCKY_VOICE_NAME, clean).apply()
    }

  var userName: String
    get() = prefs.getString(KEY_USER_NAME, "").orEmpty().trim()
    set(value) {
      val clean = value.trim().take(32)
      prefs.edit().putString(KEY_USER_NAME, clean).apply()
    }

  fun currentAssistantName(): String {
    return when (activeCharacter) {
      AssistantCharacter.SONIC -> sonicName
      AssistantCharacter.ROCKY -> rockyName
      AssistantCharacter.JARVIS -> assistantName
    }
  }

  fun currentVoiceName(): String {
    return when (activeCharacter) {
      AssistantCharacter.SONIC -> sonicVoiceName
      AssistantCharacter.ROCKY -> rockyVoiceName
      AssistantCharacter.JARVIS -> voiceName
    }
  }

  private fun getOrCreateKey(): SecretKey {
    val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    if (existing != null) return existing

    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
    val spec =
      KeyGenParameterSpec.Builder(
          KEY_ALIAS,
          KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    generator.init(spec)
    return generator.generateKey()
  }

  private fun encrypt(plainText: String): String {
    return try {
      val cipher = Cipher.getInstance(TRANSFORMATION)
      cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
      val iv = cipher.iv
      val cipherText = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
      val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
      val ctB64 = Base64.encodeToString(cipherText, Base64.NO_WRAP)
      "$ivB64:$ctB64"
    } catch (e: Exception) {
      AppLog.e(TAG, "Encryption failed", e)
      ""
    }
  }

  private fun decrypt(payload: String): String {
    return try {
      val parts = payload.split(":", limit = 2)
      if (parts.size != 2) return ""
      val iv = Base64.decode(parts[0], Base64.NO_WRAP)
      val cipherText = Base64.decode(parts[1], Base64.NO_WRAP)
      val cipher = Cipher.getInstance(TRANSFORMATION)
      cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
      String(cipher.doFinal(cipherText), Charsets.UTF_8)
    } catch (e: Exception) {
      AppLog.e(TAG, "Decryption failed", e)
      ""
    }
  }

  companion object {
    private const val TAG = "Prefs"
    private const val PREFS_NAME = "jarvis_prefs"
    private const val KEY_API_KEY_ENC = "api_key_enc"
    private const val KEY_ASSISTANT_NAME = "assistant_name"
    private const val KEY_VOICE_NAME = "voice_name"
    private const val KEY_WAKE_WORD_ENABLED = "wake_word_enabled"
    private const val KEY_ACTIVE_CHARACTER = "active_character"
    private const val KEY_SONIC_NAME = "sonic_name"
    private const val KEY_SONIC_VOICE_NAME = "sonic_voice_name"
    private const val KEY_ROCKY_NAME = "rocky_name"
    private const val KEY_ROCKY_VOICE_NAME = "rocky_voice_name"
    private const val KEY_USER_NAME = "user_name"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "jarvis_api_key_aes"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    const val DEFAULT_NAME = "Jarvis"
    const val DEFAULT_VOICE = "Aoede"
    const val DEFAULT_SONIC_NAME = "Sonic"
    const val DEFAULT_SONIC_VOICE = "Aoede"
    const val DEFAULT_ROCKY_NAME = "Rocky"
    const val DEFAULT_ROCKY_VOICE = "Puck"

    val AVAILABLE_VOICES =
      listOf("Aoede", "Puck", "Charon", "Kore", "Fenrir", "Zephyr", "Leda", "Orus")

    val FEMALE_VOICES = listOf("Aoede", "Leda", "Kore", "Zephyr")
    val SONIC_RECOMMENDED_VOICES =
      listOf("Aoede", "Leda", "Kore", "Zephyr", "Puck", "Charon", "Fenrir", "Orus")

    fun voiceLabel(voice: String): String {
      return if (voice in FEMALE_VOICES) "$voice (Female)" else voice
    }

    fun maskKey(key: String): String {
      val trimmed = key.trim()
      if (trimmed.isEmpty()) return ""
      if (trimmed.length <= 4) return "•".repeat(trimmed.length)
      return "•".repeat(trimmed.length - 4) + trimmed.takeLast(4)
    }
  }
}
