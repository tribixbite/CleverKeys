package tribixbite.cleverkeys.stt.gemini

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Configuration and Keystore-wrapped API key storage for Gemini Live Transcribe
 * (`gemini-transcribe-live-1` over `BidiGenerateContent` v1beta).
 *
 * All preference keys here are listed in `SettingsValidation.INTERNAL_KEYS` so they are never
 * exported in settings backups. The API key lives in its own app-private SharedPreferences file
 * (`ck_gemini_api_key`), which is excluded from Android Auto Backup and device transfer by the
 * allowlists in `backup_rules.xml` and `data_extraction_rules.xml`, and is wrapped at rest with
 * an Android Keystore AES-256-GCM key (mirroring `BackupPassphraseStore`).
 */
object GeminiVoiceConfig {
    private const val TAG = "GeminiVoiceConfig"

    /** Current real-time streaming speech-to-text model (v1beta BidiGenerateContent). */
    const val MODEL = "gemini-transcribe-live-1"
    /** Current real-time speech translation model (v1beta BidiGenerateContent). */
    const val TRANSLATE_MODEL = "gemini-4-live-translate"
    /** Fast text translation model used in 2-Step Accurate mode (v1beta Interactions API). */
    const val TEXT_TRANSLATE_MODEL = "gemini-3.5-flash-lite"
    const val SAMPLE_RATE = 16_000

    /** Internal prefs keys (never exported). */
    const val PREF_ENABLED = "voice_gemini_enabled"
    const val PREF_MODE = "voice_gemini_mode"
    const val PREF_LANGUAGE = "voice_gemini_language"
    const val PREF_TRANSLATE_ENABLED = "voice_gemini_translate_enabled"
    const val PREF_TRANSLATE_TARGET = "voice_gemini_translate_target"
    const val PREF_TRANSLATE_ENGINE = "voice_gemini_translate_engine"
    const val PREF_TRANSLATE_STYLE = "voice_gemini_translate_style"

    const val MODE_SMART = "SMART"
    const val MODE_VERBATIM = "VERBATIM"

    const val ENGINE_LIVE = "LIVE"
    const val ENGINE_TWO_STEP = "TWO_STEP"

    const val STYLE_CASUAL = "CASUAL"
    const val STYLE_FORMAL = "FORMAL"

    const val DEFAULT_ENABLED = false
    const val DEFAULT_MODE = MODE_SMART
    const val DEFAULT_LANGUAGE = ""
    const val DEFAULT_TRANSLATE_ENABLED = true
    const val DEFAULT_TRANSLATE_TARGET = "en"
    const val DEFAULT_TRANSLATE_ENGINE = ENGINE_TWO_STEP
    const val DEFAULT_TRANSLATE_STYLE = STYLE_CASUAL

    /** Dedicated app-private prefs file for the Keystore-wrapped API key. */
    const val KEY_PREFS_NAME = "ck_gemini_api_key"
    private const val KEY_ALIAS = "ck_gemini_api_key_wrap"
    private const val PREF_KEY_CIPHERTEXT = "gemini_api_key_ciphertext"
    private const val PREF_KEY_IV = "gemini_api_key_iv"

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val AES_GCM_TRANSFORM = "AES/GCM/NoPadding"
    private const val WRAP_KEY_BITS = 256
    private const val WRAP_TAG_BITS = 128

    /** Common language hints shown in Settings → Voice input (empty string = auto-detect). */
    val LANGUAGE_OPTIONS: List<Pair<String, String>> = listOf(
        "" to "Auto-detect (88 languages)",
        "ms-MY" to "Bahasa Melayu (ms-MY)",
        "en-US" to "English US (en-US)",
        "en-GB" to "English UK (en-GB)",
        "id-ID" to "Bahasa Indonesia (id-ID)",
        "zh-CN" to "中文 Simplified (cmn-Hans-CN)",
        "ta-IN" to "தமிழ் Tamil (ta-IN)",
        "ar-EG" to "العربية Arabic (ar-EG)",
        "ja-JP" to "日本語 Japanese (ja-JP)",
        "ko-KR" to "한국어 Korean (ko-KR)",
    )

    /** Target languages shown in Settings → Voice input for 2s hold-to-translate. */
    val TRANSLATE_TARGET_OPTIONS: List<Pair<String, String>> = listOf(
        "en" to "English (en)",
        "ms" to "Bahasa Melayu (ms)",
        "id" to "Bahasa Indonesia (id)",
        "zh" to "中文 Chinese (zh)",
        "ta" to "தமிழ் Tamil (ta)",
        "ar" to "العربية Arabic (ar)",
        "ja" to "日本語 Japanese (ja)",
        "ko" to "한국어 Korean (ko)",
        "th" to "ไทย Thai (th)",
        "fr" to "Français French (fr)",
        "es" to "Español Spanish (es)",
        "de" to "Deutsch German (de)",
    )

    fun isEnabled(prefs: SharedPreferences): Boolean = try {
        prefs.getBoolean(PREF_ENABLED, DEFAULT_ENABLED)
    } catch (_: ClassCastException) {
        DEFAULT_ENABLED
    }

    fun transcriptionMode(prefs: SharedPreferences): String = try {
        when (prefs.getString(PREF_MODE, DEFAULT_MODE)) {
            MODE_VERBATIM -> MODE_VERBATIM
            else -> MODE_SMART
        }
    } catch (_: ClassCastException) {
        DEFAULT_MODE
    }

    fun languageCode(prefs: SharedPreferences): String = try {
        prefs.getString(PREF_LANGUAGE, DEFAULT_LANGUAGE)?.trim().orEmpty()
    } catch (_: ClassCastException) {
        DEFAULT_LANGUAGE
    }

    fun isTranslateEnabled(prefs: SharedPreferences): Boolean = try {
        prefs.getBoolean(PREF_TRANSLATE_ENABLED, DEFAULT_TRANSLATE_ENABLED)
    } catch (_: ClassCastException) {
        DEFAULT_TRANSLATE_ENABLED
    }

    fun translateTargetCode(prefs: SharedPreferences): String = try {
        prefs.getString(PREF_TRANSLATE_TARGET, DEFAULT_TRANSLATE_TARGET)
            ?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_TRANSLATE_TARGET
    } catch (_: ClassCastException) {
        DEFAULT_TRANSLATE_TARGET
    }

    fun translateEngine(prefs: SharedPreferences): String = try {
        when (prefs.getString(PREF_TRANSLATE_ENGINE, DEFAULT_TRANSLATE_ENGINE)) {
            ENGINE_LIVE -> ENGINE_LIVE
            else -> ENGINE_TWO_STEP
        }
    } catch (_: ClassCastException) {
        DEFAULT_TRANSLATE_ENGINE
    }

    fun translateStyle(prefs: SharedPreferences): String = try {
        when (prefs.getString(PREF_TRANSLATE_STYLE, DEFAULT_TRANSLATE_STYLE)) {
            STYLE_FORMAL -> STYLE_FORMAL
            else -> STYLE_CASUAL
        }
    } catch (_: ClassCastException) {
        DEFAULT_TRANSLATE_STYLE
    }

    fun hasApiKey(context: Context): Boolean = try {
        keyPrefs(context).contains(PREF_KEY_CIPHERTEXT) &&
            keyPrefs(context).contains(PREF_KEY_IV)
    } catch (e: Exception) {
        Log.w(TAG, "Cannot inspect Gemini API key store (locked?)", e)
        false
    }

    /** True when Gemini Live is switched on and an API key is stored on this device. */
    fun isReady(context: Context, prefs: SharedPreferences): Boolean =
        isEnabled(prefs) && hasApiKey(context)

    /**
     * Save (or clear if blank) the Gemini API key wrapped with an Android Keystore AES-256-GCM key.
     * Throws on Keystore error so the UI never silently downgrades to plaintext.
     */
    fun setApiKey(context: Context, rawKey: String) {
        val trimmed = rawKey.trim()
        val store = keyPrefs(context)
        if (trimmed.isEmpty()) {
            clearApiKey(context)
            return
        }
        val secretKey = getOrCreateKey()
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val ciphertext = cipher.doFinal(trimmed.toByteArray(StandardCharsets.UTF_8))
        val iv = cipher.iv
        val ok = store.edit()
            .putString(PREF_KEY_CIPHERTEXT, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .putString(PREF_KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .commit()
        if (!ok) {
            throw IllegalStateException("Failed to persist wrapped Gemini API key")
        }
    }

    /** Decrypt and return the stored Gemini API key, or null when missing or unreadable. */
    fun getApiKey(context: Context): String? = try {
        val store = keyPrefs(context)
        val ctB64 = store.getString(PREF_KEY_CIPHERTEXT, null) ?: return null
        val ivB64 = store.getString(PREF_KEY_IV, null) ?: return null
        val secretKey = loadExistingKey() ?: return null
        val ciphertext = Base64.decode(ctB64, Base64.NO_WRAP)
        val iv = Base64.decode(ivB64, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(WRAP_TAG_BITS, iv))
        val plain = cipher.doFinal(ciphertext)
        String(plain, StandardCharsets.UTF_8).takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to unwrap Gemini API key", e)
        null
    }

    fun clearApiKey(context: Context) {
        try {
            keyPrefs(context).edit()
                .remove(PREF_KEY_CIPHERTEXT)
                .remove(PREF_KEY_IV)
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear Gemini API key", e)
        }
    }

    private fun keyPrefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(KEY_PREFS_NAME, Context.MODE_PRIVATE)

    private fun loadExistingKey(): SecretKey? {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        return ks.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun getOrCreateKey(): SecretKey {
        loadExistingKey()?.let { return it }
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) { "Keystore AES-GCM requires API 23+" }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(WRAP_KEY_BITS)
            .setUserAuthenticationRequired(false)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }
}
