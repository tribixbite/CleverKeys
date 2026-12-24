package tribixbite.cleverkeys.backup.crypto

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.annotation.RequiresApi
import java.security.KeyStore
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the user's backup passphrase in app-private [SharedPreferences],
 * wrapped at rest with an Android Keystore AES-GCM key (design §4.2, Option C).
 *
 * The real security boundary is the OS sandbox — a zero-permission app cannot
 * read another app's private prefs. The Keystore wrap is defense-in-depth: it
 * keeps the passphrase off disk in cleartext even if the prefs file is exfiltrated
 * by a root/backup-extraction attacker who cannot use the (non-exportable)
 * Keystore key. API 21/22 could not wrap with AES-GCM and therefore used an explicit,
 * user-visible app-private fallback; since ARC-113 raised `minSdk` to 24 that legacy
 * branch is unreachable on any supported device (kept as dead-safe belt-and-braces).
 * API 23+ fails closed on any Keystore/provider error: modern devices must never
 * silently downgrade a stored secret to reversible base64.
 *
 * The wrapping key uses `setUserAuthenticationRequired(false)` because the store
 * must be usable headlessly (Termux `am start` automation) and after reboot without
 * a user unlock gesture.
 *
 * This is the ONLY file in the `crypto` package that touches Android APIs; keep it
 * thin so the format + cipher + KDF layers stay pure-JVM and `runPureTests`-able.
 */
open class BackupPassphraseStore(
    private val context: Context,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) {

    enum class ProtectionState {
        NOT_SET,
        ANDROID_KEYSTORE,
        LEGACY_APP_PRIVATE,
    }

    class StorageUnavailableException(message: String, cause: Throwable? = null) :
        IllegalStateException(message, cause)

    companion object {
        private const val TAG = "BackupPassphraseStore"

        /** Dedicated app-private prefs file — kept separate from the main config prefs. */
        const val PREFS_NAME = "ck_backup_passphrase"

        /** Android Keystore alias for the AES-GCM wrapping key. */
        const val KEY_ALIAS = "ck_backup_pp_wrap"

        /**
         * Base64 of the Keystore-wrapped passphrase ciphertext.
         * Load-bearing: added to [tribixbite.cleverkeys.backup.SettingsValidation.INTERNAL_KEYS]
         * so it is NEVER exported (exporting the wrapped passphrase inside the settings
         * backup it protects would be circular).
         */
        const val PREF_CIPHERTEXT = "backup_passphrase_ciphertext"

        /** Base64 of the GCM IV used for the wrap. Internal — never exported. */
        const val PREF_IV = "backup_passphrase_iv"

        /**
         * `"true"` when [PREF_CIPHERTEXT] holds a Keystore-wrapped value, `"false"`
         * when it holds a plain base64 fallback (Keystore unavailable). Lets
         * [getPassphrase] pick the right unwrap path across app restarts.
         */
        private const val PREF_WRAPPED = "backup_passphrase_wrapped"

        private const val AES_GCM_TRANSFORM = "AES/GCM/NoPadding"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val WRAP_KEY_BITS = 256
        private const val WRAP_TAG_BITS = 128
        private const val WRAP_IV_LEN = 12
    }

    private val prefs: SharedPreferences by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    /** `true` if a backup passphrase has been set. */
    open fun hasPassphrase(): Boolean =
        prefs.contains(PREF_CIPHERTEXT)

    /**
     * `true` when a passphrase is saved but cannot be unwrapped any more (Keystore key lost or
     * invalidated). Nobody can type a password the app is unable to compare, so Settings then
     * offers to replace or remove it without asking for it. Uses the Keystore: not for the main
     * thread.
     */
    open fun isPassphraseUnreadable(): Boolean {
        if (!hasPassphrase()) return false
        val stored = getPassphrase() ?: return true
        Arrays.fill(stored, '\u0000')
        return false
    }

    /** Current at-rest protection, suitable for Settings and headless diagnostics. */
    open fun protectionState(): ProtectionState {
        if (!hasPassphrase()) return ProtectionState.NOT_SET
        return if (prefs.getString(PREF_WRAPPED, "false") == "true") {
            ProtectionState.ANDROID_KEYSTORE
        } else {
            ProtectionState.LEGACY_APP_PRIVATE
        }
    }

    /**
     * Return the stored passphrase as a fresh [CharArray], or `null` if none is set
     * or the stored value cannot be unwrapped (corrupt prefs / Keystore key lost after
     * a fingerprint reset). The caller owns the returned array and should zero it after
     * use (best-effort — JVM string interning etc. mean this is hygiene, not a guarantee).
     */
    open fun getPassphrase(): CharArray? {
        if (!hasPassphrase()) return null
        val ciphertextB64 = prefs.getString(PREF_CIPHERTEXT, null) ?: return null
        val wrapped = prefs.getString(PREF_WRAPPED, "false") == "true"

        return try {
            val plaintextBytes = if (wrapped) {
                val ivB64 = prefs.getString(PREF_IV, null)
                    ?: throw IllegalStateException("wrapped passphrase missing IV")
                unwrapWithKeystore(
                    Base64.decode(ciphertextB64, Base64.NO_WRAP),
                    Base64.decode(ivB64, Base64.NO_WRAP),
                )
            } else {
                Base64.decode(ciphertextB64, Base64.NO_WRAP)
            }
            val chars = bytesToChars(plaintextBytes)
            Arrays.fill(plaintextBytes, 0.toByte())
            chars
        } catch (e: Exception) {
            Log.e(TAG, "Failed to recover stored backup passphrase", e)
            null
        }
    }

    /**
     * Persist [passphrase], overwriting any previous value. The caller's array is
     * copied (not retained); this method does not zero the caller's array.
     */
    @SuppressLint("NewApi") // sdkInt mirrors Build.VERSION.SDK_INT in production; injectable for JVM tests.
    open fun setPassphrase(passphrase: CharArray) {
        val plaintextBytes = charsToBytes(passphrase)
        try {
            val editor = prefs.edit()
            if (sdkInt >= Build.VERSION_CODES.M) {
                val wrapped = try {
                    wrapReplacingDeadKey(plaintextBytes)
                } catch (e: Exception) {
                    Log.e(TAG, "Keystore wrap failed; refusing insecure persistence", e)
                    throw StorageUnavailableException(
                        "Android Keystore could not protect the backup password. " +
                            "The password was not saved.",
                        e,
                    )
                }
                editor
                    .putString(PREF_CIPHERTEXT, Base64.encodeToString(wrapped.ciphertext, Base64.NO_WRAP))
                    .putString(PREF_IV, Base64.encodeToString(wrapped.iv, Base64.NO_WRAP))
                    .putString(PREF_WRAPPED, "true")
            } else {
                // API 21/22 could not create the required Keystore AES-GCM key. Unreachable
                // since minSdk 24 (ARC-113); retained as the explicit legacy state exposed by
                // protectionState() — modern failures never enter it.
                Log.w(
                    TAG,
                    "API $sdkInt lacks Keystore AES-GCM; storing the backup " +
                        "password in app-private storage with legacy protection.",
                )
                editor
                    .putString(PREF_CIPHERTEXT, Base64.encodeToString(plaintextBytes, Base64.NO_WRAP))
                    .remove(PREF_IV)
                    .putString(PREF_WRAPPED, "false")
            }
            if (!editor.commit()) {
                throw StorageUnavailableException("Backup password storage failed")
            }
        } finally {
            Arrays.fill(plaintextBytes, 0.toByte())
        }
    }

    /** Remove the stored passphrase and, best-effort, delete the Keystore wrapping key. */
    open fun clear() {
        prefs.edit()
            .remove(PREF_CIPHERTEXT)
            .remove(PREF_IV)
            .remove(PREF_WRAPPED)
            .apply()
        try {
            deleteWrapKey()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete Keystore wrapping key (ignored): ${e.message}")
        }
    }

    // ── Keystore wrap/unwrap ────────────────────────────────────────────────

    protected class Wrapped(val ciphertext: ByteArray, val iv: ByteArray)

    /**
     * [wrapWithKeystore], and once more with a new key when the present one can neither wrap nor
     * read the saved passphrase: such a key (invalidated, or damaged) would refuse every new
     * password too. A key that still reads the saved passphrase is never deleted.
     */
    @RequiresApi(Build.VERSION_CODES.M)
    private fun wrapReplacingDeadKey(plaintext: ByteArray): Wrapped = try {
        wrapWithKeystore(plaintext)
    } catch (e: Exception) {
        if (hasPassphrase() && !isPassphraseUnreadable()) throw e
        Log.w(TAG, "Keystore wrapping key unusable; replacing it", e)
        deleteWrapKey()
        wrapWithKeystore(plaintext)
    }

    /** Delete the wrapping key, if there is one. Open like the wrap calls: a JVM test has no Keystore. */
    protected open fun deleteWrapKey() {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
    }

    /**
     * Wrap [plaintext] with the Keystore AES-GCM key. The caller gates API 23 and
     * converts any provider error into a fail-closed [StorageUnavailableException].
     */
    @RequiresApi(Build.VERSION_CODES.M)
    protected open fun wrapWithKeystore(plaintext: ByteArray): Wrapped {
        val key = getOrCreateWrapKey()
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv // Keystore generates a fresh random IV per init
        val ciphertext = cipher.doFinal(plaintext)
        return Wrapped(ciphertext, iv)
    }

    protected open fun unwrapWithKeystore(ciphertext: ByteArray, iv: ByteArray): ByteArray {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val key = ks.getKey(KEY_ALIAS, null) as? SecretKey
            ?: throw IllegalStateException("Keystore wrapping key '$KEY_ALIAS' not found")
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(WRAP_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    // KeyGenParameterSpec + Keystore AES-GCM require API 23 (M). The only caller,
    // tryWrapWithKeystore(), returns null on SDK_INT < M before reaching here, so this
    // path never executes below API 23 — @RequiresApi lets lint see that guarantee.
    @RequiresApi(Build.VERSION_CODES.M)
    private fun getOrCreateWrapKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(WRAP_KEY_BITS)
            // Must be usable headlessly + after reboot without a user unlock.
            .setUserAuthenticationRequired(false)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    // ── CharArray <-> ByteArray (UTF-8) without going through String ────────

    private fun charsToBytes(chars: CharArray): ByteArray {
        val byteBuffer = Charsets.UTF_8.encode(java.nio.CharBuffer.wrap(chars))
        val bytes = ByteArray(byteBuffer.remaining())
        byteBuffer.get(bytes)
        // Best-effort scrub of the intermediate buffer's backing array.
        if (byteBuffer.hasArray()) Arrays.fill(byteBuffer.array(), 0.toByte())
        return bytes
    }

    private fun bytesToChars(bytes: ByteArray): CharArray {
        val charBuffer = Charsets.UTF_8.decode(java.nio.ByteBuffer.wrap(bytes))
        val chars = CharArray(charBuffer.remaining())
        charBuffer.get(chars)
        if (charBuffer.hasArray()) Arrays.fill(charBuffer.array(), '\u0000')
        return chars
    }
}
