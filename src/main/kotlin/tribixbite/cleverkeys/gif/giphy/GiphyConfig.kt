package tribixbite.cleverkeys.gif.giphy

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
 * Configuration and Keystore-wrapped API key storage for online GIPHY GIF search.
 *
 * The toggle key (`gif_giphy_enabled`) is listed in `SettingsValidation.INTERNAL_KEYS` so it is
 * never exported in settings backups. The API key lives in its own app-private SharedPreferences
 * file (`ck_giphy_api_key`), excluded from Android Auto Backup and device transfer by the
 * allowlists in `backup_rules.xml` and `data_extraction_rules.xml`, and is wrapped at rest with
 * an Android Keystore AES-256-GCM key (mirroring `GeminiVoiceConfig`).
 */
object GiphyConfig {
    private const val TAG = "GiphyConfig"

    /** Internal prefs key (never exported). */
    const val PREF_ENABLED = "gif_giphy_enabled"
    const val DEFAULT_ENABLED = false

    /** Dedicated app-private prefs file for the Keystore-wrapped GIPHY API key. */
    const val KEY_PREFS_NAME = "ck_giphy_api_key"
    private const val KEY_ALIAS = "ck_giphy_api_key_wrap"
    private const val PREF_KEY_CIPHERTEXT = "giphy_api_key_ciphertext"
    private const val PREF_KEY_IV = "giphy_api_key_iv"

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val AES_GCM_TRANSFORM = "AES/GCM/NoPadding"
    private const val WRAP_KEY_BITS = 256
    private const val WRAP_TAG_BITS = 128

    fun isEnabled(prefs: SharedPreferences): Boolean = try {
        prefs.getBoolean(PREF_ENABLED, DEFAULT_ENABLED)
    } catch (_: ClassCastException) {
        DEFAULT_ENABLED
    }

    fun hasApiKey(context: Context): Boolean = try {
        val store = keyPrefs(context)
        store.contains(PREF_KEY_CIPHERTEXT) && store.contains(PREF_KEY_IV)
    } catch (e: Exception) {
        Log.w(TAG, "Cannot inspect GIPHY API key store (locked?)", e)
        false
    }

    /** True when online GIPHY search is enabled and an API key is saved on this device. */
    fun isReady(context: Context, prefs: SharedPreferences): Boolean =
        isEnabled(prefs) && hasApiKey(context)

    /**
     * Save (or clear if blank) the GIPHY API key wrapped with an Android Keystore AES-256-GCM key.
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
            throw IllegalStateException("Failed to persist wrapped GIPHY API key")
        }
    }

    /** Decrypt and return the stored GIPHY API key, or null when missing or unreadable. */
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
        Log.e(TAG, "Failed to unwrap GIPHY API key", e)
        null
    }

    fun clearApiKey(context: Context) {
        try {
            keyPrefs(context).edit()
                .remove(PREF_KEY_CIPHERTEXT)
                .remove(PREF_KEY_IV)
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear GIPHY API key", e)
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
