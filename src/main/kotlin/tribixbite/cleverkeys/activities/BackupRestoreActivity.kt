package tribixbite.cleverkeys

import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import tribixbite.cleverkeys.backup.HeadlessPayloadLimits
import tribixbite.cleverkeys.backup.HeadlessTargetGuard
import tribixbite.cleverkeys.backup.NewIntentsQuestion
import tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore
import tribixbite.cleverkeys.backup.crypto.EncryptedBackupFormat
import tribixbite.cleverkeys.backup.externalTargetVerdict
import tribixbite.cleverkeys.theme.KeyboardTheme
import java.util.concurrent.atomic.AtomicInteger

/**
 * Headless backup/restore Intent target.
 *
 * As of the 2026-05-07 unification (Option 2), the user-visible Compose UI
 * lives inline in [SettingsActivity]'s "💾 Backup & Restore" section. This
 * activity now exists ONLY to service programmatic Intent actions (Termux
 * automation, `am start`, scripts) — it has no UI of its own. When opened
 * without a known action, it redirects to [SettingsActivity] and finishes.
 *
 * Supported intent actions (data URI in `intent.data`, OR `json_base64`
 * extra for content piped inline):
 *   - [ACTION_EXPORT_SETTINGS]
 *   - [ACTION_IMPORT_SETTINGS]
 *   - [ACTION_EXPORT_DICTIONARIES]
 *   - [ACTION_IMPORT_DICTIONARIES]
 *   - [ACTION_EXPORT_CLIPBOARD]
 *   - [ACTION_IMPORT_CLIPBOARD]
 *
 * Each headless invocation toasts its result and `finish()`es. The one thing it can show is a
 * question ([NewIntentsDialog]): a settings import that adds keys starting other apps waits for the
 * user's yes, and leaving the question in any way imports nothing. While it is on screen every
 * other backup action is refused, so the user answers what they are reading. The manifest's
 * `configChanges` keep this instance through a rotation, and the import waiting in it.
 *
 * Backend: [BackupRestoreManager] handles all serialization and validation.
 */
class BackupRestoreActivity : ComponentActivity() {

    companion object {
        private const val TAG = "BackupRestoreActivity"

        /** Broadcast emitted after a successful dictionary import — listened
         *  for by [DictionaryManagerActivity] and the inline preview path. */
        const val ACTION_DICTIONARY_IMPORTED = "tribixbite.cleverkeys.ACTION_DICTIONARY_IMPORTED"

        // #70: Intent actions for programmatic backup/restore (Termux, automation)
        const val ACTION_EXPORT_SETTINGS = "tribixbite.cleverkeys.action.EXPORT_SETTINGS"
        const val ACTION_IMPORT_SETTINGS = "tribixbite.cleverkeys.action.IMPORT_SETTINGS"
        const val ACTION_EXPORT_DICTIONARIES = "tribixbite.cleverkeys.action.EXPORT_DICTIONARIES"
        const val ACTION_IMPORT_DICTIONARIES = "tribixbite.cleverkeys.action.IMPORT_DICTIONARIES"
        const val ACTION_EXPORT_CLIPBOARD = "tribixbite.cleverkeys.action.EXPORT_CLIPBOARD"
        const val ACTION_IMPORT_CLIPBOARD = "tribixbite.cleverkeys.action.IMPORT_CLIPBOARD"

        /**
         * Single source of truth for the localized passphrase protection-state label
         * (CK-150-030). Shared by the headless toast below and the Compose
         * `BackupPasswordBlock` so the two surfaces can never drift apart.
         */
        @androidx.annotation.StringRes
        fun protectionStateLabelRes(state: BackupPassphraseStore.ProtectionState): Int =
            when (state) {
                BackupPassphraseStore.ProtectionState.ANDROID_KEYSTORE ->
                    R.string.backup_protection_state_keystore
                BackupPassphraseStore.ProtectionState.LEGACY_APP_PRIVATE ->
                    R.string.backup_protection_state_legacy
                BackupPassphraseStore.ProtectionState.NOT_SET ->
                    R.string.backup_protection_state_not_set
            }

        /**
         * Test-only override hook. When non-null, the activity uses this
         * Manager instead of constructing its own. Instrumented tests set
         * it in @Before, clear it in @After. NOT thread-safe by design —
         * instrumented tests run sequentially.
         */
        // Test-only hook: non-null ONLY while an instrumented test is running (set in
        // @Before, cleared in @After), so it never retains a context in production.
        @SuppressLint("StaticFieldLeak")
        @androidx.annotation.VisibleForTesting
        var testManagerOverride: BackupRestoreManager? = null

        /**
         * Test-only override for the passphrase store (mirrors [testManagerOverride]).
         */
        // Test-only hook: non-null ONLY while an instrumented test is running (set in
        // @Before, cleared in @After), so it never retains a context in production.
        @SuppressLint("StaticFieldLeak")
        @androidx.annotation.VisibleForTesting
        var testPassphraseStoreOverride: BackupPassphraseStore? = null

        /**
         * In-memory rate-limit: minimum spacing between two headless actions
         * (design §7 residual-risk #5 — cheap KDF/disk-write DoS hardening).
         * Backed by a static timestamp so it survives per-invocation Activity
         * instances (each `am start` creates a fresh Activity).
         */
        const val MIN_HEADLESS_ACTION_SPACING_MS = 2_000L

        @Volatile
        private var lastHeadlessActionMs: Long = 0L

        /** Imports waiting for an answer to their question (see [askAboutNewIntents]). */
        private val questionsOnScreen = AtomicInteger(0)

        /** Test-only: reset the headless rate-limit so sequential instrumented tests
         *  aren't throttled by the static timestamp. */
        @androidx.annotation.VisibleForTesting
        fun resetHeadlessRateLimitForTest() {
            lastHeadlessActionMs = 0L
            headlessClock = android.os.SystemClock::elapsedRealtime
        }

        /**
         * The rate limit's clock (elapsed realtime). Test-only override: on a slow emulator an
         * activity launch alone can outlast the spacing, so a test that relied on the real clock
         * saw its "too soon" second action accepted (CI 2026-12-05, run 47472164991).
         */
        @androidx.annotation.VisibleForTesting
        @Volatile
        var headlessClock: () -> Long = android.os.SystemClock::elapsedRealtime

        /** Pref gating the headless `--es passphrase` IMPORT escape hatch (default off). */
        const val PREF_ALLOW_INTENT_PASSPHRASE = "backup_allow_intent_passphrase"

        private val IMPORT_ACTIONS = setOf(
            ACTION_IMPORT_SETTINGS, ACTION_IMPORT_DICTIONARIES, ACTION_IMPORT_CLIPBOARD,
        )
        private val EXPORT_ACTIONS = setOf(
            ACTION_EXPORT_SETTINGS, ACTION_EXPORT_DICTIONARIES, ACTION_EXPORT_CLIPBOARD,
        )
        private val KNOWN_BACKUP_ACTIONS = IMPORT_ACTIONS + EXPORT_ACTIONS
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var backupRestoreManager: BackupRestoreManager
    private lateinit var passphraseStore: BackupPassphraseStore

    /** ARC-033: the `json_base64` scratch file this invocation wrote, deleted in [onDestroy]. */
    @Volatile
    private var base64TempFile: java.io.File? = null

    /** Asks before a settings import adds keys that start other apps. */
    private val newIntents = NewIntentsQuestion()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            prefs = DirectBootAwarePreferences.get_shared_preferences(this)
            passphraseStore = testPassphraseStoreOverride ?: BackupPassphraseStore(this)
            backupRestoreManager = testManagerOverride ?: BackupRestoreManager(this)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Error initializing", e)
            Toast.makeText(
                this,
                getString(
                    R.string.backup_headless_init_failed,
                    getString(tribixbite.cleverkeys.IoFailureClassifier.classify(e).messageRes),
                ),
                Toast.LENGTH_SHORT
            ).show()
            finish()
            return
        }

        val action = intent.action
        if (savedInstanceState != null && action == ACTION_IMPORT_SETTINGS) {
            // The process died, or the system dropped this activity, while the import ran or
            // asked. Nobody said yes to what a second read of the file would bring.
            android.util.Log.w(TAG, "Headless $action was interrupted; not started again")
            finish()
            return
        }
        val isKnownBackupAction = action in KNOWN_BACKUP_ACTIONS
        // ARC-032: every headless accept/reject below carries the caller's identity so the
        // audit trail can answer "which app drove this backup action?" — previously the log
        // recorded only the action, which is unattributable on an exported component.
        val caller = if (isKnownBackupAction) callerIdentity() else ""

        // Pre-tag audit 2026-11-28 (MEDIUM): a caller-supplied target inside the app's own
        // storage is refused before anything else runs — an export there replaced settings or
        // the clipboard database with ciphertext, an import read the app's own files. Only
        // `intent.data` is checked: the json_base64 scratch file is ours and lives in cacheDir.
        if (isKnownBackupAction) {
            val target = intent.data
            if (target != null) {
                val verdict = externalTargetVerdict(target)
                if (verdict != HeadlessTargetGuard.Verdict.ALLOWED) {
                    android.util.Log.w(TAG, "Headless $action rejected: target refused ($verdict) [$caller]")
                    Toast.makeText(this, R.string.backup_headless_private_target_refused, Toast.LENGTH_LONG).show()
                    finish()
                    return
                }
            }
        }

        if (isKnownBackupAction) {
            // Design §4.3: on the exported-activity path, encryption is MANDATORY.
            // No stored passphrase → fail closed (nothing written, nothing applied).
            if (!passphraseStore.hasPassphrase()) {
                android.util.Log.w(TAG, "Headless $action rejected: no backup password set [$caller]")
                Toast.makeText(this, R.string.backup_headless_no_password, Toast.LENGTH_LONG).show()
                finish()
                return
            }
            if (questionsOnScreen.get() > 0) {
                android.util.Log.w(TAG, "Headless $action refused: an import is waiting for the user's answer [$caller]")
                Toast.makeText(this, R.string.backup_headless_throttled, Toast.LENGTH_SHORT).show()
                finish()
                return
            }
            // Design §7 residual-risk #5: rate-limit consecutive headless actions.
            val now = headlessClock()
            val sinceLast = now - lastHeadlessActionMs
            if (lastHeadlessActionMs != 0L && sinceLast < MIN_HEADLESS_ACTION_SPACING_MS) {
                android.util.Log.w(TAG, "Headless $action throttled (${sinceLast}ms since last) [$caller]")
                Toast.makeText(this, R.string.backup_headless_throttled, Toast.LENGTH_SHORT).show()
                finish()
                return
            }
            lastHeadlessActionMs = now
            // All headless ops run under the mandatory-encryption policy.
            backupRestoreManager.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.HEADLESS_MANDATORY
        }

        // #70: Decode `json_base64` extra to a temp file URI when present —
        // bypasses scoped storage so callers can pipe content inline.
        val fileUri = intent.data
        val importUri = fileUri ?: resolveBase64Extra(intent)
        intent.removeExtra("json_base64")

        // Gated escape hatch: accept `--es passphrase` ONLY for IMPORT, ONLY when the
        // toggle is on. NEVER for export (an attacker-supplied export passphrase would
        // reopen exfiltration — design §4.2). Set as a one-shot manager override.
        val isImport = action in IMPORT_ACTIONS
        if (isImport && prefs.getBoolean(PREF_ALLOW_INTENT_PASSPHRASE, false)) {
            intent.getStringExtra("passphrase")?.let { p ->
                if (p.isNotEmpty()) {
                    android.util.Log.i(TAG, "Using --es passphrase override for $action (toggle on) [$caller]")
                    backupRestoreManager.setImportPassphraseOverride(p.toCharArray())
                }
            }
        }
        // The manager uses the password up when it reads the file, before any question; this
        // activity, which may stay open for the answer, does not keep it either.
        intent.removeExtra("passphrase")

        // Headless IMPORT of anything but an encrypted backup → reject (closes injection). A file
        // the app cannot read is refused too, but said so: it is not a plaintext backup.
        if (isImport && importUri != null) {
            val (gate, readFailure) = sniffHeadlessImport(importUri)
            when (gate) {
                EncryptedBackupFormat.HeadlessImportGate.PROCEED -> Unit
                EncryptedBackupFormat.HeadlessImportGate.NOT_ENCRYPTED -> {
                    android.util.Log.w(TAG, "Headless $action rejected: plaintext payload not accepted [$caller]")
                    Toast.makeText(this, R.string.backup_headless_plaintext_rejected, Toast.LENGTH_LONG).show()
                    finish()
                    return
                }
                EncryptedBackupFormat.HeadlessImportGate.UNREADABLE -> {
                    android.util.Log.w(TAG, "Headless $action rejected: payload unreadable [$caller]", readFailure)
                    val reason = readFailure?.let { sanitizedFailureLabel(it) }
                        ?: getString(R.string.backup_headless_reason_unreadable)
                    Toast.makeText(this, getString(R.string.common_import_failed_detail, reason), Toast.LENGTH_LONG).show()
                    finish()
                    return
                }
            }
        }

        val actionFn: (() -> Unit)? = when (action) {
            ACTION_EXPORT_SETTINGS -> fileUri?.let { { performExport(it) } }
            ACTION_IMPORT_SETTINGS -> importUri?.let { { performImportHeadless(it) } }
            ACTION_EXPORT_DICTIONARIES -> fileUri?.let { { performExportDictionaries(it) } }
            ACTION_IMPORT_DICTIONARIES -> importUri?.let { { performImportDictionariesHeadless(it) } }
            ACTION_EXPORT_CLIPBOARD -> fileUri?.let { { performExportClipboard(it) } }
            ACTION_IMPORT_CLIPBOARD -> importUri?.let { { performImportClipboard(it) } }
            else -> null
        }

        if (actionFn != null) {
            android.util.Log.i(TAG, "Headless $action accepted [$caller]")
            // Before onStart: a small file can be read, and ask its question, sooner than that.
            newIntents.attach(this)
            actionFn()
            // perform* coroutines call finish() in their finally block.
        } else {
            if (isKnownBackupAction) {
                // A known action that carried neither `intent.data` nor a decodable
                // `json_base64` extra — unusable, so it falls through to the redirect.
                android.util.Log.w(TAG, "Headless $action rejected: no payload URI [$caller]")
            }
            // No known action — redirect to the inline section in SettingsActivity.
            // Still reachable after ARC-031 dropped the MAIN/DEFAULT intent-filter: an
            // EXPLICIT component start needs no filter, which covers the in-app
            // SettingsNavigation.openBackupRestore(), a stale launcher shortcut, and a
            // known action that arrived without the URI/base64 payload it needs.
            startActivity(Intent(this, SettingsActivity::class.java).apply {
                putExtra("scroll_to", "backup_restore")
            })
            finish()
        }
    }

    /**
     * ARC-032: who drove this headless invocation, for the log line only.
     *
     * Two sources, deliberately reported separately because they have DIFFERENT trust:
     *  - `callingPackage` is kernel-attested, but non-null ONLY for a `startActivityForResult`
     *    launch. A plain `am start` / `startActivity` reports `unknown` — that is the normal
     *    case for Termux automation, not a red flag.
     *  - `referrer` (API 22+) is a best-effort hint that a caller can SPOOF via
     *    `EXTRA_REFERRER`. It is logged because it is often the only identity available, and
     *    labelled so nobody mistakes it for attestation.
     *
     * This is an AUDIT TRAIL, not an access-control input: nothing branches on the result.
     * The real gates stay `passphraseStore.hasPassphrase()`, the rate limit, and the
     * plaintext-payload refusal. Package names and a referrer URI carry no user content,
     * so this is safe to log unconditionally (no PII gate needed).
     */
    private fun callerIdentity(): String {
        val pkg = callingPackage ?: "unknown"
        val ref = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP_MR1) {
            // getReferrer() reads the intent/extras and can throw on a malformed URI extra;
            // an identity read must never abort the action it is only annotating.
            runCatching { referrer?.toString() }.getOrNull()
        } else {
            null
        }
        return if (ref.isNullOrEmpty()) "caller=$pkg" else "caller=$pkg referrer(unattested)=$ref"
    }

    /**
     * Sanitized failure label for a headless toast (archive-verification incidental,
     * 2026-08-28). Replaces the previous `e.message?.take(60)`.
     *
     * The raw message of a parse failure QUOTES THE OFFENDING INPUT — `org.json` throws
     * `Value <fragment> of type java.lang.String cannot be converted to JSONObject`, which
     * embeds bytes of the imported file. That file arrives on an EXPORTED, caller-supplied
     * `Uri` (or a `json_base64` extra), so its content is not the user's own by
     * construction; and a Toast renders on the DEVICE OWNER's screen over whatever app is
     * foreground. Echoing attacker-chosen bytes there is a display-surface the caller
     * should not get for free.
     *
     * So the toast gets the shared classifier's localized reason ([IoFailureClassifier], as the
     * in-app import and export do). It used to add the exception's class name, which R8 renames
     * in the release build, and its own short reason table missed a wrong password, a newer
     * format and Gson's failures. The full message and stack trace still go to logcat at every
     * call site — developer-visible, not shoulder-visible. Counts and output paths are
     * unaffected: they are our own data.
     */
    private fun sanitizedFailureLabel(e: Throwable): String =
        getString(IoFailureClassifier.classify(e).messageRes)

    /**
     * Toast the actual output path so headless callers see a real file location.
     * [label] is already localized by the caller.
     */
    private fun headlessToast(label: String) {
        val path = backupRestoreManager.lastOutputPath
        val result = if (path != null) getString(R.string.backup_headless_result_with_path, label, path) else label
        val protection = getString(protectionStateLabelRes(passphraseStore.protectionState()))
        val msg = "$result\n" + getString(R.string.backup_protection_status, protection)
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    /**
     * #70: Decode json_base64 intent extra to a temp file, returning its URI.
     * Bypasses scoped storage entirely — caller passes file content inline:
     *   am start -a ...IMPORT_SETTINGS --es json_base64 "$(base64 < backup.json)"
     *
     * ARC-033 — two fixes over the original:
     *  1. BOUNDED. The decode used to be unbounded, so an oversized extra allocated a
     *     decoded buffer and then WROTE it into the app's cache with no ceiling. Both the
     *     encoded and decoded sizes are now checked against [HeadlessPayloadLimits], whose
     *     ceiling is `BackupCrypto.MAX_IN_MEMORY_BYTES` restated — nothing the importer
     *     would have accepted can be rejected here.
     *  2. CLEANED UP. The written file is remembered in [base64TempFile] and deleted in
     *     [onDestroy], mirroring the `finally`-delete discipline the `ck_decrypt_*` temp
     *     files already get in `BackupRestoreManager.decryptToTempFile`. Previously every
     *     inline import left an `import_base64_<ts>.json` in cacheDir FOREVER —
     *     unencrypted backup content, accumulating one file per automation run.
     */
    private fun resolveBase64Extra(intent: Intent): Uri? {
        val b64 = intent.getStringExtra("json_base64") ?: return null
        // Checked BEFORE decode: the decode is what allocates the second buffer.
        if (HeadlessPayloadLimits.base64ExtraExceedsCap(b64.length)) {
            android.util.Log.w(
                TAG,
                "json_base64 extra rejected: ${b64.length} chars exceeds " +
                    "${HeadlessPayloadLimits.MAX_BASE64_CHARS}"
            )
            Toast.makeText(this, R.string.backup_base64_too_large, Toast.LENGTH_LONG).show()
            return null
        }
        return try {
            val decoded = try {
                android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            } catch (e: IllegalArgumentException) {
                throw ClassifiedIoException(IoFailureReason.INVALID_FORMAT, "json_base64 is not base64", e)
            }
            if (HeadlessPayloadLimits.decodedExceedsCap(decoded.size)) {
                android.util.Log.w(
                    TAG,
                    "json_base64 payload rejected: ${decoded.size} decoded bytes exceeds " +
                        "${HeadlessPayloadLimits.MAX_DECODED_BYTES}"
                )
                Toast.makeText(this, R.string.backup_base64_too_large, Toast.LENGTH_LONG).show()
                return null
            }
            val tempFile = java.io.File(cacheDir, "import_base64_${System.currentTimeMillis()}.json")
            tempFile.writeBytes(decoded)
            base64TempFile = tempFile
            Uri.fromFile(tempFile)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to decode json_base64 extra", e)
            Toast.makeText(
                this, getString(R.string.backup_headless_invalid_base64, sanitizedFailureLabel(e)), Toast.LENGTH_LONG
            ).show()
            null
        }
    }

    /**
     * ARC-033: delete the `json_base64` scratch file once this invocation is over.
     *
     * [onDestroy] is the seam because it is the ONE point every path reaches: the perform*
     * coroutines finish() from their `finally`, and so do all four pre-dispatch rejects (no
     * passphrase / throttled / plaintext payload / no payload URI) — the last three of which
     * run AFTER the file has already been written, so a `finally` inside the import functions
     * alone would leak on exactly the hostile paths that matter most. The coroutine's
     * `finish()` precedes this callback, so by the time it runs the import has completed.
     */
    override fun onDestroy() {
        deleteBase64TempFile()
        super.onDestroy()
    }

    private fun deleteBase64TempFile() {
        base64TempFile?.let { file ->
            runCatching { file.delete() }
                .onFailure { android.util.Log.w(TAG, "Could not delete base64 temp file", it) }
            base64TempFile = null
        }
    }

    override fun onStart() {
        super.onStart()
        newIntents.attach(this)
    }

    /** Leaving the question, or the screen going off, is a no; nothing waits behind other apps. */
    override fun onStop() {
        newIntents.detach(this, finishing = true)
        super.onStop()
    }

    /**
     * Ask on screen whether the settings import may add keys that start [intents], and wait. Runs
     * on the import's thread, after the file was read for the only time and before anything is
     * written.
     */
    private fun askAboutNewIntents(intents: List<String>): Boolean {
        deleteBase64TempFile()
        questionsOnScreen.incrementAndGet()
        try {
            runOnUiThread { setContent { KeyboardTheme { NewIntentsDialog(newIntents) } } }
            return newIntents.ask(intents)
        } finally {
            questionsOnScreen.decrementAndGet()
        }
    }

    /**
     * Sniff the leading bytes of [uri] and decide what the headless path does with the payload
     * (design §4.3 — headless plaintext import is refused): a [EncryptedBackupFormat.HeadlessImportGate],
     * plus the exception when the payload could not be read (for the toast and the log).
     *
     * This is DEFENSE-IN-DEPTH only. The load-bearing gate is
     * [BackupRestoreManager.enforceHeadlessEncryptionPolicy], which runs at the same
     * seam that hands bytes to the parser (so it is not TOCTOU-bypassable via a
     * hostile ContentProvider that serves different bytes on separate stream opens).
     * This up-front sniff opens a *separate* stream and only short-circuits obvious
     * plaintext before the manager is even invoked.
     *
     * Returns NOT_ENCRYPTED for:
     *  - PLAINTEXT_JSON / PLAINTEXT_ZIP — legacy plaintext backups (rejected).
     *  - UNKNOWN — an unrecognized/garbage payload (rejected; the manager would reject
     *    it too, but there is no reason to proceed).
     *
     * Returns UNREADABLE for ANY sniff FAILURE (stream throws / null) — **fail CLOSED**: an
     * unsniffable payload is rejected on the headless path. (Previously fail-open, which —
     * combined with the separate-stream TOCTOU — let an attacker throw on this open and serve
     * plaintext on the import read.) Until 2026-11-24 it was reported as plaintext, which
     * misled a user whose file the app could not read (Saga, EACCES on an adb-pushed file).
     *
     * Returns PROCEED ONLY for ENCRYPTED — the sole payload allowed to proceed to
     * the manager's decrypt-and-authenticate step, which is the real gate.
     */
    private fun sniffHeadlessImport(uri: Uri): Pair<EncryptedBackupFormat.HeadlessImportGate, Exception?> {
        return try {
            val head = backupRestoreManager.openInputStreamForSniff(uri)?.use { stream ->
                val buffer = ByteArray(EncryptedBackupFormat.HEADER_LEN)
                var filled = 0
                while (filled < buffer.size) {
                    val read = stream.read(buffer, filled, buffer.size - filled)
                    if (read < 0) break
                    filled += read
                }
                if (filled == buffer.size) buffer else buffer.copyOf(filled)
            }
            EncryptedBackupFormat.headlessImportGate(head) to null
        } catch (e: Exception) {
            // Unsniffable payload → fail CLOSED (reject) — the manager seam is the real
            // gate, but a hostile source that throws here must NOT slip past.
            EncryptedBackupFormat.HeadlessImportGate.UNREADABLE to e
        }
    }

    private fun performExport(uri: Uri) {
        lifecycleScope.launch {
            try {
                val count = withContext(Dispatchers.IO) {
                    backupRestoreManager.exportConfig(uri, prefs)
                }
                headlessToast(getString(R.string.backup_result_settings_exported, count))
                android.util.Log.i(TAG, "Export successful: $count preferences -> $uri")
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Export failed", e)
                headlessToast(getString(R.string.common_export_failed_detail, sanitizedFailureLabel(e)))
            } finally {
                finish()
            }
        }
    }

    /**
     * Headless settings import — preserves legacy `importConfig` semantics
     * (destructive `merge=false` short-swipe REPLACE). Termux automation
     * callers depend on this; the user-visible preview/approval flow lives
     * in [SettingsActivity.performConfigImport]. Only keys that start other apps are asked about
     * ([askAboutNewIntents]).
     */
    private fun performImportHeadless(uri: Uri) {
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    backupRestoreManager.importConfig(uri, prefs, ::askAboutNewIntents)
                }
                if (result.declined) {
                    android.util.Log.i(TAG, "Import declined: it adds keys that start other apps; nothing imported")
                    Toast.makeText(this@BackupRestoreActivity, R.string.backup_intents_declined, Toast.LENGTH_LONG).show()
                    return@launch
                }
                DirectBootAwarePreferences.copy_preferences_to_protected_storage(this@BackupRestoreActivity, prefs)
                // Words a 1.x settings file carried: the keyboard reloads its dictionary.
                if (result.customWordsAdded + result.disabledWordsAdded > 0) {
                    LocalBroadcastManager.getInstance(this@BackupRestoreActivity)
                        .sendBroadcast(Intent(ACTION_DICTIONARY_IMPORTED))
                }
                headlessToast(
                    resources.getQuantityString(
                        R.plurals.backup_headless_settings_imported, result.importedCount, result.importedCount
                    )
                )
                android.util.Log.i(
                    TAG,
                    "Import successful: imported=${result.importedCount}, skipped=${result.skippedCount}"
                )
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Import failed", e)
                headlessToast(getString(R.string.common_import_failed_detail, sanitizedFailureLabel(e)))
            } finally {
                finish()
            }
        }
    }

    private fun performExportDictionaries(uri: Uri) {
        lifecycleScope.launch {
            try {
                val summary = withContext(Dispatchers.IO) {
                    backupRestoreManager.exportDictionaries(uri)
                }
                // Pre-tag audit 2026-11-28: a learned store that could not be read is named.
                val gaps = buildExportGapLines(summary.failedSections, 0, ResourcesResultText(resources))
                headlessToast(
                    (listOf(
                        getString(
                            R.string.backup_headless_dict_exported,
                            summary.customWordsCount, summary.disabledWordsCount,
                        )
                    ) + gaps).joinToString("\n")
                )
                android.util.Log.i(
                    TAG,
                    "Dictionary export: ${summary.customWordsCount} custom + ${summary.disabledWordsCount} disabled across ${summary.languageCount} langs -> $uri"
                )
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Dictionary export failed", e)
                headlessToast(getString(R.string.backup_headless_dict_export_failed, sanitizedFailureLabel(e)))
            } finally {
                finish()
            }
        }
    }

    /**
     * Headless dictionary import — preserves legacy `importDictionaries`
     * semantics (no preview, merge-only via first-writer-wins).
     * The user-visible preview/approval flow lives in
     * [SettingsActivity.performDictionaryImport].
     */
    private fun performImportDictionariesHeadless(uri: Uri) {
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    backupRestoreManager.importDictionaries(uri)
                }
                LocalBroadcastManager.getInstance(this@BackupRestoreActivity)
                    .sendBroadcast(Intent(ACTION_DICTIONARY_IMPORTED))
                headlessToast(
                    resources.getQuantityString(
                        R.plurals.backup_headless_dict_imported,
                        result.disabledWordsImported, result.userWordsImported, result.disabledWordsImported,
                    )
                )
                android.util.Log.i(
                    TAG,
                    "Dict import: userWords=${result.userWordsImported}, disabledWords=${result.disabledWordsImported}"
                )
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Dictionary import failed", e)
                headlessToast(getString(R.string.backup_headless_dict_import_failed, sanitizedFailureLabel(e)))
            } finally {
                finish()
            }
        }
    }

    private fun performExportClipboard(uri: Uri) {
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    backupRestoreManager.exportClipboardHistory(uri)
                }
                // Pre-tag audit 2026-11-28: rows too large to read are left out, and said so.
                val gaps = buildExportGapLines(emptySet(), result.oversizedSkipped, ResourcesResultText(resources))
                headlessToast((listOf(getString(R.string.backup_headless_clipboard_exported)) + gaps).joinToString("\n"))
                android.util.Log.i(TAG, "Clipboard export successful: $uri")
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Clipboard export failed", e)
                headlessToast(getString(R.string.backup_headless_clipboard_export_failed, sanitizedFailureLabel(e)))
            } finally {
                finish()
            }
        }
    }

    private fun performImportClipboard(uri: Uri) {
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    backupRestoreManager.importClipboardHistory(uri)
                }
                headlessToast(
                    resources.getQuantityString(
                        R.plurals.backup_headless_clipboard_imported, result.importedCount, result.importedCount
                    )
                )
                android.util.Log.i(
                    TAG,
                    "Clipboard import: imported=${result.importedCount}, skipped=${result.skippedCount}"
                )
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Clipboard import failed", e)
                headlessToast(getString(R.string.backup_headless_clipboard_import_failed, sanitizedFailureLabel(e)))
            } finally {
                finish()
            }
        }
    }
}
