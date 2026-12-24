package tribixbite.cleverkeys

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Build.VERSION
import android.os.UserManager
import android.widget.Toast
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.coroutines.EmptyCoroutineContext
import tribixbite.cleverkeys.clipboard.ClipboardBulkPlans
import tribixbite.cleverkeys.clipboard.ClipboardCatchUp
import tribixbite.cleverkeys.clipboard.ClipboardCleanResult
import tribixbite.cleverkeys.clipboard.ClipboardCopyResult
import tribixbite.cleverkeys.clipboard.ClipboardThumbnailRepair
import tribixbite.cleverkeys.clipboard.EditedClipFollow
import tribixbite.cleverkeys.clipboard.sanitize.SanitizationConfig
import tribixbite.cleverkeys.clipboard.sanitize.systemClipboardRewrite
import java.nio.charset.StandardCharsets

class ClipboardHistoryService private constructor(ctx: Context) {
    private val _context: Context = ctx.applicationContext
    private val _database: ClipboardDatabase = ClipboardDatabase.getInstance(_context)
    private val _cm: ClipboardManager = _context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private var _pasteCallback: ClipboardPasteCallback? = null
    private var _listener: OnClipboardHistoryChange? = null
    private var _isListenerRegistered = false
    private var _systemListener: ClipboardManager.OnPrimaryClipChangedListener? = null

    /**
     * The last primary-clip set event this service OBSERVED (listener, registration read or
     * keyboard-shown catch-up), recorded before any capture filter runs. The registration read
     * and the catch-up in [onKeyboardShown] record only clips that differ from it, so a skipped
     * clip stays skipped and a history entry the user deleted is not re-added while it is still
     * on the clipboard. Main thread only (listener callbacks and IME lifecycle both run there).
     *
     * Persisted ([ClipboardCatchUp.encode], one string in [LAST_SEEN_PREFS]) so the identity
     * survives an IME switch-away, a process restart and a reboot-free service rebuild: before
     * 2026-10-08 it lived only in memory, the registration read on every `on_startup` saw `null`
     * and re-recorded whatever was on the clipboard — including a clip the user had deleted.
     * Never the clip's content: a set timestamp (API 26+) or a 32-bit content hash (API 24-25).
     * Accessed only through [lastSeenClip].
     */
    private var _lastSeenClip: ClipboardCatchUp.ClipFingerprint? = null

    /**
     * The last set event a capture went past the observed-check with, for
     * [ClipboardCatchUp.isRepeatedSet]. In memory only: the window is half a second. Main thread.
     */
    private var _lastCapturedSet: ClipboardCatchUp.CapturedSet? = null

    /**
     * The row the inline editor has open or a suspended edit draft holds ([EditDraftRow]), once
     * known: null until then, when [editDraftRow] reads it from the draft's disk copy (a process
     * restarted with a draft asleep on disk). Declared before `init`, which reads it.
     */
    @Volatile private var _editDraftRow: EditDraftRowState? = null

    /** Whether [_lastSeenClip] has been read from [LAST_SEEN_PREFS] in this process. */
    private var _lastSeenLoaded = false

    /** [_lastSeenClip], loaded from its pref on first use and written through on every change. */
    private var lastSeenClip: ClipboardCatchUp.ClipFingerprint?
        get() {
            if (!_lastSeenLoaded) {
                lastSeenPrefs()?.let { prefs ->
                    _lastSeenClip = ClipboardCatchUp.decode(prefs.getString(LAST_SEEN_KEY, null))
                    _lastSeenLoaded = true
                }
            }
            return _lastSeenClip
        }
        set(value) {
            _lastSeenLoaded = true
            if (value == _lastSeenClip) return
            _lastSeenClip = value
            lastSeenPrefs()?.edit()?.putString(LAST_SEEN_KEY, ClipboardCatchUp.encode(value))?.apply()
        }

    /**
     * Credential-protected prefs for [lastSeenClip]; null while the device is locked (direct
     * boot), when the clipboard is unreadable anyway — the next read retries. A separate file,
     * so it is outside Auto Backup's allowlist and the settings export.
     */
    private fun lastSeenPrefs(): android.content.SharedPreferences? = try {
        _context.getSharedPreferences(LAST_SEEN_PREFS, Context.MODE_PRIVATE)
    } catch (e: IllegalStateException) {
        null
    }

    // Coroutine scope for IO-dispatched clipboard reads (survives entire service lifetime)
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Media manager for clipboard media file storage and thumbnails
    private val _mediaManager: ClipboardMediaManager by lazy { ClipboardMediaManager(_context) }

    // URL sanitizer config — lazy because Config may not be initialised at construction
    private val _sanitizationConfig: SanitizationConfig by lazy {
        SanitizationConfig(_context)
    }

    /**
     * Receives [SettingsActivity.ACTION_SANITIZATION_RULES_CHANGED] from the settings
     * UI (toggle change, custom-rules import). Drops the cached sanitizer so the next
     * clipboard insert rebuilds it from the stored toggles + on-disk custom file (a toggle change
     * alone already rebuilds it, the cache is keyed on the stored toggles; the custom file's
     * content is what needs this).
     */
    private val _sanitizationRulesReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action == SettingsActivity.ACTION_SANITIZATION_RULES_CHANGED) {
                // Keep the in-memory Config's copy of the toggles current for its other readers;
                // the sanitizer itself reads the stored settings (Fable review 2026-11-26).
                try {
                    Config.globalConfig().reloadSanitizationSettings()
                } catch (e: Exception) {
                    android.util.Log.w("ClipboardHistory", "Config not ready on sanitization rules change", e)
                }
                _sanitizationConfig.rebuild()
            }
        }
    }
    private var _sanitizationReceiverRegistered = false

    /**
     * Listen for sanitization toggle/file changes so the cached ruleset stays fresh (the pattern
     * DictionaryManagerActivity uses for its import receiver). Called by the constructor and by
     * every [registerClipboardListener]: [unregisterClipboardListener] ends the receiver when the
     * keyboard service goes, while this instance stays for the next one, which until the v2.0
     * audit (M-33) never got it back. The rules are read again too, since a change made in
     * between was not heard.
     *
     * Defensive: a failure (LocalBroadcastManager unavailable in an edge/headless context) must
     * not abort the caller. The clipboard store works without the live refresh, and the next
     * registration tries again.
     */
    private fun ensureSanitizationReceiverRegistered() {
        if (_sanitizationReceiverRegistered) return
        try {
            LocalBroadcastManager.getInstance(_context).registerReceiver(
                _sanitizationRulesReceiver,
                IntentFilter(SettingsActivity.ACTION_SANITIZATION_RULES_CHANGED)
            )
            _sanitizationReceiverRegistered = true
            _sanitizationConfig.rebuild()
        } catch (e: Throwable) {
            android.util.Log.w("ClipboardHistory", "Sanitization-rules receiver: ${e.message}")
        }
    }

    init {
        ensureSanitizationReceiverRegistered()
    }

    init {
        // Database and disk work, so on IO: this constructor runs in the keyboard's onCreate.
        serviceScope.launch(Dispatchers.IO) {
            settleExpiredRows()
            // Reconcile media files with DB on startup — delete orphan files not in any table
            sweepOrphanMedia()
            repairMissingThumbnails()
        }

        // Note: Listener registration is deferred to attemptToRegisterListener()
        // which will be called from on_startup() and can be retried when keyboard gains focus
    }

    /** At startup: rescue or delete the History rows past their expiry, by the stored duration. */
    private fun settleExpiredRows() {
        if (storedTtlMs() == Long.MAX_VALUE) {
            rescueExpiredRows()
            return
        }
        // User has a finite duration — clean up expired entries and orphaned media
        val (expired, expiredMediaPaths) = _database.cleanupExpiredEntries()
        for (path in expiredMediaPaths) {
            if (!_database.isMediaPathReferenced(path)) {
                _mediaManager.deleteMedia(path)
            }
        }
        if (expired > 0) endHistoryEditDraftIfRowGone()
    }

    /**
     * "Never expire": give rows with a stale expiry (the default was once 7 days) none, and tell
     * an open pane, which left them out. Deletes nothing.
     */
    private fun rescueExpiredRows() {
        if (_database.rescueExpiredEntries() > 0) notifyHistoryChanged()
    }

    /**
     * Delete the media files no clipboard row references, but only when the database read every
     * table (pre-tag audit 2026-11-28): [ClipboardMediaManager.cleanupOrphans] deletes everything
     * outside the set it is given, so a read error that came back as an empty set deleted every
     * clipboard image at startup. A failed read leaves the files for the next start.
     */
    internal fun sweepOrphanMedia() {
        val referencedPaths = _database.getAllReferencedMediaPaths()
        if (referencedPaths == null) {
            android.util.Log.w("ClipboardHistory", "Media orphan sweep skipped: the database could not list its media references")
            return
        }
        _mediaManager.cleanupOrphans(referencedPaths)
    }

    /**
     * Register clipboard listener for system-wide monitoring.
     * On Android 10+, being the default IME grants clipboard access even when keyboard is hidden.
     * This listener persists for the entire InputMethodService lifetime.
     * Should be called ONCE from InputMethodService.onCreate().
     */
    fun registerClipboardListener() {
        ensureSanitizationReceiverRegistered()
        if (_isListenerRegistered) return

        // On Android 10+ (API 29+), being default IME grants system-wide clipboard access
        if (platformSdk() >= 29 && !isDefaultIme()) {
            android.util.Log.w("ClipboardHistory", "Clipboard access requires this keyboard to be set as default input method")
            // User notification will be handled by settings UI showing clipboard status
            return
        }

        try {
            val listener = SystemListener()
            _cm.addPrimaryClipChangedListener(listener)
            _systemListener = listener
            _isListenerRegistered = true
            android.util.Log.i("ClipboardHistory", "Clipboard listener registered for system-wide monitoring")

            // Record the current clip in case it changed while no listener was registered —
            // unless this service already observed it (persisted [lastSeenClip]), so a clip the
            // user deleted from history is not re-added by an IME switch-back or a restart.
            captureClip(catchUp = true)
        } catch (e: SecurityException) {
            _isListenerRegistered = false
            android.util.Log.e("ClipboardHistory", "Clipboard access denied: " + e.message)
        } catch (e: Exception) {
            _isListenerRegistered = false
            android.util.Log.e("ClipboardHistory", "Failed to register clipboard listener", e)
        }
    }

    /**
     * Keyboard-shown catch-up (Saga report, 2026-10-07). Called from `onStartInputView`.
     *
     * The platform delivers [SystemListener] callbacks to the default IME while its keyboard is
     * hidden, but nothing is delivered while no listener is registered — the IME process was
     * reaped or is restarting, another keyboard was selected, or [registerClipboardListener]
     * bailed at `onCreate` because the default-IME check failed (nothing used to retry it). A
     * copy made in such a gap (e.g. Chrome's selection-toolbar Copy) was lost for good.
     *
     * Here: an unregistered listener is registered again (registration itself reads the current
     * clip); otherwise the current clip is read once and handed to the normal capture path only
     * when it is a set event this service has not observed ([ClipboardCatchUp.shouldRecord]).
     * Every capture filter — password-manager exclusion, IS_SENSITIVE, size limit, dedupe,
     * sanitizer, the history switch — applies unchanged.
     */
    fun onKeyboardShown() {
        if (!_isListenerRegistered) {
            registerClipboardListener()
            return
        }
        if (!storedCapture().historyEnabled) return
        // API 24-25: ClipDescription has no set timestamp, so a catch-up could only tell clips
        // apart by reading the whole clip over Binder on every keyboard show. It is also
        // unnecessary there: before API 29 the platform delivers onPrimaryClipChanged to every
        // registered listener regardless of focus or default-IME status, so a registered
        // listener has already observed every set event. Gaps happen only while no listener is
        // registered, and registration (above) performs the one read that covers them.
        if (platformSdk() < Build.VERSION_CODES.O) return
        captureClip(catchUp = true)
    }

    /**
     * Unregister clipboard listener. Call from InputMethodService.onDestroy().
     * Properly removes the stored listener instance to prevent memory leaks
     * (SystemListener is an inner class holding a reference to this service).
     */
    fun unregisterClipboardListener() {
        // Always tear down the sanitization broadcast receiver, even if the system
        // clipboard listener never registered (e.g. non-default IME path).
        if (_sanitizationReceiverRegistered) {
            try {
                LocalBroadcastManager.getInstance(_context)
                    .unregisterReceiver(_sanitizationRulesReceiver)
            } catch (e: Exception) {
                android.util.Log.w("ClipboardHistory", "Error unregistering sanitization receiver", e)
            }
            _sanitizationReceiverRegistered = false
        }

        if (!_isListenerRegistered) return

        try {
            _systemListener?.let { _cm.removePrimaryClipChangedListener(it) }
            _systemListener = null
            _isListenerRegistered = false
            android.util.Log.i("ClipboardHistory", "Clipboard listener unregistered")
        } catch (e: Exception) {
            android.util.Log.e("ClipboardHistory", "Error cleaning up clipboard listener", e)
        }
    }

    /**
     * Is this keyboard the selected input method? Required for clipboard access on Android 10+.
     * GH #211: not the `DEFAULT_INPUT_METHOD` read alone, which HyperOS 3 masks with the platform
     * keyboard; [IMEStatusHelper.isDefaultIME] also asks the input-method manager and counts our
     * running keyboard service. With another keyboard selected all three say no, so a
     * registration from Settings ([set_history_enabled]) still records nothing.
     */
    private fun isDefaultIme(): Boolean =
        IMEStatusHelper.isDefaultIME(_context, _context.packageName, CleverKeysService::class.java.name)

    /**
     * Get clipboard feature status for user feedback.
     * Returns status message indicating if clipboard monitoring is active.
     */
    fun getClipboardStatus(): String {
        if (!storedCapture().historyEnabled)
            return "Clipboard history disabled in settings"

        if (!_isListenerRegistered) {
            if (platformSdk() >= 29 && !isDefaultIme())
                return "Clipboard access requires setting this keyboard as default input method"
            return "Clipboard monitoring inactive - open keyboard to activate"
        }

        val activeEntries = _database.getActiveEntryCount()
        return String.format(java.util.Locale.ROOT, "Clipboard monitoring active (%d entries)", activeEntries)
    }

    fun clearExpiredAndGetHistory(): List<ClipboardEntry> {
        // Only run time-based cleanup when user has a finite duration set
        val ttlMs = storedTtlMs()
        if (ttlMs != Long.MAX_VALUE) {
            val (expired, expiredMediaPaths) = _database.cleanupExpiredEntries()
            expiredMediaPaths.forEach { mediaPath ->
                if (!_database.isMediaPathReferenced(mediaPath)) {
                    _mediaManager.deleteMedia(mediaPath)
                }
            }
            if (expired > 0) endHistoryEditDraftIfRowGone()
        }
        return try {
            val entries = _database.getActiveClipboardEntries()
            // Issue #71: Original 100-entry limit was for TransactionTooLargeException prevention,
            // but since ClipboardHistoryView accesses service in-process (no IPC), this isn't needed.
            // Respect user's configured limit (0 = unlimited, otherwise use their setting). By Size
            // has no count: the count slider is hidden then, and cutting the list to its stored
            // value hid entries that still counted against the MB budget (Fable audit D1).
            val limits = storedLimits()
            val configLimit = if (limits.bySize) 0 else limits.maxEntries
            if (configLimit > 0 && entries.size > configLimit) {
                entries.take(configLimit)
            } else {
                entries  // Return all entries (unlimited)
            }
        } catch (e: Exception) {
            android.util.Log.e("ClipboardHistory", "Error retrieving clipboard history: ${e.message}")
            emptyList()
        }
    }

    /**
     * Delete one History row (its delete button, the editor's trash icon, a swipe:
     * [removeFromTab]). This will call [on_clipboard_history_change].
     *
     * Android's clipboard is never touched (maintainer decision D5, 2026-12-01: "NEITHER a
     * single-row delete nor a bulk delete empties Android's clipboard"; the Clear Clipboard key,
     * [clearSystemClipboard], does that). From 2025-09-21 until then, deleting the row whose text
     * was Android's current clip also cleared the clipboard, while [deleteSnapshot] never did.
     * The deleted text does not come back while it stays on the clipboard: the catch-up read
     * records only a clip it has not observed ([ClipboardCatchUp]).
     */
    fun removeHistoryEntry(clip: String) {
        // Remove from database — returns media_path if entry had associated media file
        val mediaPath = _database.removeClipboardEntry(clip)
        // Clean up the media file if no other table still references it
        if (mediaPath != null && !_database.isMediaPathReferenced(mediaPath)) {
            _mediaManager.deleteMedia(mediaPath)
        }
        notifyHistoryChanged()
    }

    /**
     * Delete the one row [rowId] of [tab]: a user's delete of a single row when the row's id is
     * known (every row the pane shows carries it). The media file goes only with its own row and
     * only once no row of any table still references it. Content-keyed deletes matched every row
     * with the same text, so deleting a text row named like an image's file also deleted the
     * image row and its file (Saga 2026-12-04). Notifies [on_clipboard_history_change].
     */
    fun removeRowById(tab: ClipboardTab, rowId: Long) {
        val mediaPath = _database.removeEntryById(tab, rowId)
        if (mediaPath != null && !_database.isMediaPathReferenced(mediaPath)) {
            _mediaManager.deleteMedia(mediaPath)
        }
        notifyHistoryChanged()
    }

    /** See [ClipboardDatabase.historyRowTimestamp]. */
    fun historyRowTimestamp(rowId: Long): Long? = _database.historyRowTimestamp(rowId)

    /**
     * D-5: count-mode pruning with media-file cleanup, shared by both store paths.
     * Mirrors the size-mode branch: [ClipboardDatabase.applySizeLimit] surfaces the pruned
     * rows' media paths, and each file is deleted iff no other table's COPY still references
     * it. Previously count mode (the DEFAULT limit type) dropped the rows without cleanup,
     * orphaning on-disk media until the next process start's cleanupOrphans — an IME process
     * routinely lives for days. Internal for direct JVM-test access.
     */
    internal fun pruneByCountAndCleanMedia(maxHistorySize: Int) {
        if (maxHistorySize <= 0) return
        val (_, mediaPaths) = _database.applySizeLimit(maxHistorySize, editDraftHistoryRowId())
        for (path in mediaPaths) {
            if (!_database.isMediaPathReferenced(path)) _mediaManager.deleteMedia(path)
        }
    }

    /**
     * D-6: whether the stored media file is actually animated (GIF NETSCAPE/ANIMEXTS loop
     * marker, WebP VP8X ANIM flag) — header parse only, no decode. Best-effort false on any
     * failure (missing file, traversal-confined path). Used by the pane's play badge, which
     * previously badged EVERY WebP via a `mediaPath != null` heuristic that is vacuously true
     * for saved media.
     */
    fun isMediaAnimated(mediaPath: String, mimeType: String): Boolean = try {
        _mediaManager.isAnimated(_mediaManager.getMediaFile(mediaPath).absolutePath, mimeType)
    } catch (e: Exception) {
        false
    }

    /** Add clipboard entries to the history, skipping consecutive duplicates and
        empty strings. */
    fun addClip(clip: String?) {
        if (!storedCapture().historyEnabled) return
        // OS-listener path: sanitize + optionally rewrite the OS clipboard, non-private insert.
        storeClip(clip, rewriteOsClipboard = true, isPrivate = false, sourcePackage = null)
    }

    /**
     * #156 private-copy write path. Stores [text] directly into the clipboard DB marked private,
     * and — critically — NEVER calls [systemClipboardRewrite]/setPrimaryClip. That is the whole
     * security point: the plaintext must not reach the OS clipboard. Enforced by
     * `PrivateCopyOsClipboardTest` (mock tier: a private copy of a link the sanitizer cleans, with
     * the system-clipboard write-back on, makes no `setPrimaryClip`) and, on a device, by
     * `PrivateCopyEditingKeyTest` (the OS clip still holds its baseline afterwards).
     *
     * Own gate (Decision #4): unlike [addClip], this works even when `clipboard_history_enabled`
     * is false — that pref governs OS-clipboard *monitoring*, and a privacy-focused user may want
     * monitoring off with private copy as the only capture route.
     *
     * @return what became of the text; only [StoreOutcome.STORED] may be reported as copied.
     */
    fun addPrivateClip(text: String?, sourcePackage: String?): StoreOutcome =
        storeClip(text, rewriteOsClipboard = false, isPrivate = true, sourcePackage = sourcePackage)

    /** What [storeClip] did with a text. */
    enum class StoreOutcome {
        /** In the History now (a new row, or the existing row with this text moved to the top). */
        STORED,

        /** Over the per-item limit; the user has been told ([showTooLargeMessage]). */
        TOO_LARGE,

        /** Nothing but whitespace. */
        BLANK,

        /** The capture of the service's own write after an edit, whose row already holds the text. */
        OWN_EDIT,

        /** The database refused it, or there is no service. */
        FAILED,
    }

    /**
     * Shared core of [addClip] and [addPrivateClip]. The two paths differ ONLY in:
     *   - [rewriteOsClipboard]: the private path passes `false`, so the [systemClipboardRewrite]
     *     branch (the only setPrimaryClip caller here) is structurally unreachable for it.
     *   - [isPrivate] / [sourcePackage]: threaded into the DB insert.
     * Size-cap, sanitize, insert and pruning are identical (store hygiene applies to both).
     */
    private fun storeClip(
        clip: String?,
        rewriteOsClipboard: Boolean,
        isPrivate: Boolean,
        sourcePackage: String?
    ): StoreOutcome {
        if (clip == null || clip.trim().isEmpty()) return StoreOutcome.BLANK

        // Our own write after an edit ([followEditOnSystemClipboard]): the edited row already holds
        // exactly this text, and storing it again could only add a trimmed copy beside it.
        val ownEdit = ownEditOnSystemClip
        if (rewriteOsClipboard && ownEdit != null) {
            if (clip == ownEdit) {
                ownEditOnSystemClip = null
                return StoreOutcome.OWN_EDIT
            }
            // The listener runs later and re-reads the clip: a write made before it ran (the
            // editor's own cut right after Save) is what the callback answering OUR write reads.
            // That callback still spends the skip, or a later copy of the edited text (another
            // app's, the user's own) would be dropped once (test-gap audit 2026-11-28, item 5).
            if (ownEditWritten) ownEditOnSystemClip = null
        }

        // The limits come from the stored settings, not the in-memory Config: storeClip is
        // reachable on a cold-start exported-activity path (PROCESS_TEXT / editing-key) where the
        // IME never ran, and after a restore in such a process Config holds the old limits
        // ([storedLimits]). An unset setting reads as its documented default.
        val limits = storedLimits()

        // Check maximum item size limit. The decision is made here and nothing after it can
        // undo it: the Toast used to be shown inside this check's try, whose catch let the clip
        // through, so a capture off the main thread (a text URI is read on IO), where a Toast
        // cannot be shown, stored the refused clip (audit 2026-11-28). Sizing is allocation-free.
        val maxSizeKb = limits.maxItemSizeKb
        if (maxSizeKb > 0) {
            val sizeBytes = ClipboardSizePolicy.utf8Bytes(clip)
            val maxSizeBytes = maxSizeKb * 1024L
            if (sizeBytes > maxSizeBytes) {
                android.util.Log.w("ClipboardHistory", "Clipboard item too large: $sizeBytes bytes (limit: $maxSizeBytes bytes)")
                showTooLargeMessage((sizeBytes / 1024).toInt(), maxSizeKb)
                return StoreOutcome.TOO_LARGE // Don't add to clipboard history
            }
        }

        // Calculate expiry time from user-configured duration (minutes, -1 = never expire)
        val expiryTime = freshExpiryTimestamp()

        // URL sanitization (text/plain only). No-op when all three toggles are off.
        // Sanitizing the *stored* content is store hygiene — applies to private entries too.
        // The switches are the STORED ones, read once for both uses below (Fable review
        // 2026-11-26): Config was stale after a restore without the keyboard, and where it was
        // never built its read threw here, before the insert, and the clip was lost.
        val sanitize = _sanitizationConfig.storedSwitches()
        val processed = _sanitizationConfig.sanitizer(sanitize).process(clip)

        // OS-clipboard rewrite: ONLY on the OS-listener path. If sanitization actually cleaned
        // the URL and the user opted in, overwrite the Android system clipboard so pastes from ANY
        // app deliver the sanitized URL. Idempotent (re-fired listener re-sanitizes → no loop).
        // #156 SECURITY INVARIANT: the private path passes rewriteOsClipboard=false, so this
        // setPrimaryClip-bearing branch never runs for a private copy — plaintext never reaches
        // the OS clipboard. See [systemClipboardRewrite].
        if (rewriteOsClipboard) {
            systemClipboardRewrite(
                original = clip,
                processed = processed,
                enabled = sanitize.rewriteSystemClipboard,
            )?.let { rewriteSystemClipboard(it) }
        }

        // Add to database (handles duplicate detection + sticky-privacy merge automatically)
        val added = _database.addClipboardEntry(processed, expiryTime, isPrivate, sourcePackage)

        if (!added) return StoreOutcome.FAILED
        applyHistoryLimits(limits)
        notifyHistoryChanged()
        return StoreOutcome.STORED
    }

    /**
     * Tell the user a capture was refused for its size, on the main thread ([serviceScope] is
     * `Dispatchers.Main.immediate`: at once on main, posted from IO). Shares the string resource
     * with the PROCESS_TEXT entry point (Finding 10) so both surfaces show identical wording. A
     * failure to show it is logged; the refusal has already been decided by the caller.
     *
     * While the keyboard is on screen the message is the suggestion bar's temporary message
     * ([ClipboardPasteCallback.showClipboardMessage]); otherwise, or when the bar is gone or
     * fails, a Toast. Pixel r31 (2026-11-29): with CleverKeys' notifications off Android
     * suppresses its Toasts ("Suppressing toast ... by user request"), so the refusal was silent.
     */
    private fun showTooLargeMessage(sizeKb: Int, limitKb: Int) {
        serviceScope.launch {
            try {
                val message = _context.getString(R.string.private_copy_too_large, sizeKb, limitKb)
                val inBar = try {
                    _pasteCallback?.showClipboardMessage(message) == true
                } catch (e: Exception) {
                    android.util.Log.w("ClipboardHistory", "Size-limit bar message not shown: " + e.message)
                    false
                }
                if (!inBar) Toast.makeText(_context, message, Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                android.util.Log.w("ClipboardHistory", "Size-limit toast not shown: " + e.message)
            }
        }
    }

    /**
     * The app's settings store (what Settings and a settings import write). Device-protected,
     * so it is readable before the first unlock too.
     */
    private fun storedSettings(): SharedPreferences = DirectBootAwarePreferences.get_shared_preferences(_context)

    /**
     * The History limits as stored NOW. Never the in-memory Config: only the keyboard service's
     * listener refreshes it, so after a full restore in a process without the keyboard it held
     * the old limit type and values and the next capture was pruned by them (pre-tag review
     * 2026-11-25, follow-up to S8). A SharedPreferences read is an in-memory map lookup.
     */
    private fun storedLimits(): ClipboardHistoryLimits = ClipboardHistoryLimits.fromSettings(storedSettings())

    /** The History TTL from the stored Entry Duration ([storedHistoryTtlMs]), same reason. */
    private fun storedTtlMs(): Long = storedHistoryTtlMs(storedSettings())

    /** The expiry a History row copied now gets: now + the stored Entry Duration, or never. */
    private fun freshExpiryTimestamp(): Long {
        val ttlMs = storedTtlMs()
        return if (ttlMs == Long.MAX_VALUE) Long.MAX_VALUE else System.currentTimeMillis() + ttlMs
    }

    /**
     * The capture switches as stored NOW ([ClipboardCaptureSettings]): History on/off, the
     * password-manager and IS_SENSITIVE exclusions and the media toggles and cap. Same reason as
     * [storedLimits]: History turned off by a restore in a process without the keyboard kept
     * capturing while it read Config (Fable audit 2026-11-26).
     */
    private fun storedCapture(): ClipboardCaptureSettings = ClipboardCaptureSettings.fromSettings(storedSettings())

    /**
     * Apply the stored history limit after an insert (based on limit type); [limits] defaults to
     * the stored ones ([storedLimits]).
     */
    private fun applyHistoryLimits(limits: ClipboardHistoryLimits = storedLimits()) {
        if (limits.bySize) {
            // Apply size-based limit (total MB — includes text + thumbnails + media files). It asks
            // the disk for the size of every stored media file, so a capture on the main thread
            // hands it to IO; the pane is told again when it removed rows.
            val maxSizeMB = limits.totalSizeMb
            if (maxSizeMB <= 0) return
            if (isOnMainThread()) {
                serviceScope.launch(Dispatchers.IO) {
                    if (pruneBySizeAndCleanMedia(maxSizeMB) > 0) notifyHistoryChanged()
                }
            } else {
                pruneBySizeAndCleanMedia(maxSizeMB)
            }
        } else {
            // Apply count-based limit (default)
            pruneByCountAndCleanMedia(limits.maxEntries)
        }
    }

    /** The By Size limit, and the files of the rows it removed that no table references. */
    private fun pruneBySizeAndCleanMedia(maxSizeMB: Int): Int {
        val (deleted, mediaPaths) = _database.applySizeLimitBytes(maxSizeMB, _context.filesDir, editDraftHistoryRowId())
        for (path in mediaPaths) {
            if (!_database.isMediaPathReferenced(path)) _mediaManager.deleteMedia(path)
        }
        return deleted
    }

    /** Whether this is the main thread; false where there is none (host tests), so work runs inline. */
    private fun isOnMainThread(): Boolean = try {
        !Dispatchers.Main.immediate.isDispatchNeeded(EmptyCoroutineContext)
    } catch (e: IllegalStateException) {
        false
    }

    // ─── Selection bulk actions (2026-10-07) ───
    // Called on an IO thread by ClipboardSelectionHolder.runConfirmed. They deliberately do NOT
    // call the history-change listener (the list view, which must be touched on the main
    // thread); the holder's observer refreshes the attached view once the action finishes.

    /**
     * Add to Pinned / Add to Todos for a frozen selection: each row is copied with the same
     * per-entry insert the row buttons use ([ClipboardDatabase.pinEntry] /
     * [ClipboardDatabase.addTodoEntry]) — COPY semantics, media fields, privacy marker and
     * provenance travel — and all inserts commit in one transaction. Rows the target already
     * holds are counted, not duplicated; an insert the database refuses is counted as failed.
     */
    fun copyEntriesTo(target: ClipboardTab, entries: List<ClipboardEntry>): Result<ClipboardCopyResult> = runCatching {
        require(target != ClipboardTab.HISTORY) { "History is not a copy target" }
        _database.runInTransaction {
            var added = 0
            var present = 0
            var failed = 0
            for (entry in entries) {
                val exists = if (target == ClipboardTab.PINNED) _database.isPinned(entry.content, entry.mediaPath)
                    else _database.isTodo(entry.content, entry.mediaPath)
                if (exists) { present++; continue }
                val inserted = if (target == ClipboardTab.PINNED) {
                    _database.pinEntry(entry.content, entry.timestamp, entry.mimeType, entry.thumbnailBlob,
                        entry.mediaPath, entry.isPrivate, entry.sourcePackage)
                } else {
                    _database.addTodoEntry(entry.content, entry.timestamp, entry.mimeType, entry.thumbnailBlob,
                        entry.mediaPath, entry.isPrivate, entry.sourcePackage)
                }
                if (inserted) added++ else failed++
            }
            ClipboardCopyResult(added, present, failed)
        }
    }

    /**
     * Merge: store [plan]'s text as ONE new History clipping (private when any source was).
     * The originals are untouched. An explicit user action, so it works even when OS-clipboard
     * monitoring is off; the size limit was enforced by [ClipboardBulkPlans.planMerge] and the
     * normal history limits apply afterwards, exactly as for a capture.
     */
    fun addMergedClip(plan: ClipboardBulkPlans.MergePlan): Result<Unit> = runCatching {
        val expiryTime = freshExpiryTimestamp()
        check(_database.addClipboardEntry(plan.text, expiryTime, plan.isPrivate, null)) {
            "Merged clipping was not stored"
        }
        applyHistoryLimits()
    }

    /**
     * Clean in place: each planned edit goes through [editEntryFollowingClipboard], the inline editor's own
     * validation and per-table update (copies in other tabs stay). A row edited or removed since
     * the confirmation, or whose cleaned text duplicates another row, is counted as failed.
     * (editEntryContent notifies the listener; the list view ignores reloads while the holder
     * reports a running action, so nothing touches it off the main thread.)
     */
    fun applyClean(tab: ClipboardTab, plan: ClipboardBulkPlans.CleanPlan): Result<ClipboardCleanResult> = runCatching {
        // One clipping cleaned is the one the user means to paste: it may fill an EMPTY Android
        // clipboard (cleared an hour after the last copy, maintainer 2026-11-24). Several cleaned
        // at once is tidying up: only the row that IS the system clip follows.
        val fillEmpty = plan.edits.size == 1
        var cleaned = 0
        var onClipboard = false
        for ((entry, text) in plan.edits) {
            val outcome = editEntryFollowingClipboard(entry.content, text, tab, fillEmpty, rowId = entry.rowId)
            if (outcome.result is EditEntryResult.Success) cleaned++
            if (outcome.onSystemClipboard) onClipboard = true
        }
        ClipboardCleanResult(cleaned, plan.unchanged, plan.skippedMedia, plan.edits.size - cleaned, onClipboard)
    }

    /**
     * Replace the system clipboard's primary clip with [sanitized] (the cleaned URL text).
     *
     * Posted to the main thread: `setPrimaryClip` requires a Looper thread and [addClip] may
     * run on `Dispatchers.IO` for content-URI text (see [processClipUri]); `serviceScope` is
     * `Dispatchers.Main.immediate`. Best-effort — Android 10+ throws [SecurityException] when
     * the IME isn't focused, swallowed exactly like the read path in [addCurrentClip].
     *
     * Note: the original clip's label/metadata is not preserved (we only receive the text).
     * For sanitized URLs a neutral label is fine.
     */
    private fun rewriteSystemClipboard(sanitized: String) {
        serviceScope.launch {
            try {
                _cm.setPrimaryClip(ClipData.newPlainText("CleverKeys", sanitized))
            } catch (e: SecurityException) {
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    android.util.Log.d("ClipboardHistory",
                        "Cannot rewrite system clipboard (app not in focus): " + e.message)
                }
            } catch (e: Exception) {
                android.util.Log.w("ClipboardHistory", "System clipboard rewrite failed: " + e.message)
            }
        }
    }

    /** Measure saved payload on IO, never stat files while rendering/filtering on the IME thread. */
    fun measureEntry(entry: ClipboardEntry): ClipboardEntry {
        val mediaBytes = entry.mediaPath?.let { path ->
            // Imported paths are untrusted; the manager enforces containment in clipboard_media.
            runCatching { _mediaManager.getMediaFile(path).length() }.getOrDefault(0L)
        } ?: 0L
        return entry.withSizeBytes(ClipboardSizePolicy.utf8Bytes(entry.content) +
            (entry.thumbnailBlob?.size ?: 0) + mediaBytes)
    }

    /** Confirmed current-tab deletion, retaining shared media and the OS clipboard. Call on IO. */
    fun deleteSnapshot(snapshot: ClipboardDeleteSnapshot): Result<Int> =
        _database.deleteSnapshot(snapshot).map { (count, paths) ->
            for (path in paths) {
                if (!_database.isMediaPathReferenced(path)) _mediaManager.deleteMedia(path)
            }
            count
        }

    fun clearHistory() {
        val result = _database.clearAllEntries()
        // The edited text of a History draft must not outlive the rows it belonged to.
        if (result.isSuccess) endHistoryEditDraft()
        // Clean up media files that are no longer referenced by any table
        result.getOrNull()?.second?.forEach { mediaPath ->
            if (!_database.isMediaPathReferenced(mediaPath)) {
                _mediaManager.deleteMedia(mediaPath)
            }
        }
        notifyHistoryChanged()
    }

    // ─── The inline editor's row (audit 2026-12-02) ───
    // One row at a time is open in the pane's inline editor or held by a suspended edit draft
    // (ClipboardEditDraftKeeper, its disk copy in noBackupFilesDir). The service keeps that row
    // from count/size pruning: a capture — including a Cut or Copy made inside the editor —
    // used to prune it, and the draft was then dropped without a word at the next opening, or a
    // live edit's Save failed for good ("changed meanwhile"). Expiry still removes it (the user's
    // Entry Duration is a retention promise), and clearing History or expiring the row deletes
    // the draft's disk copy here, so its plaintext does not outlive the row.

    /** Which row the editor or a draft holds: [tab] and its row id there. */
    data class EditDraftRow(val tab: ClipboardTab, val rowId: Long)

    /** [row] known (null = none), as opposed to a null [_editDraftRow] = not known yet. */
    private class EditDraftRowState(val row: EditDraftRow?)

    /**
     * The pane's inline editor opened [rowId] on [tab], or a draft of it was kept; null [tab] or
     * a row id of 0 means none (Save, Cancel, a delete, or a draft that ended).
     */
    fun setEditDraftRow(tab: ClipboardTab?, rowId: Long) {
        _editDraftRow = EditDraftRowState(if (tab != null && rowId > 0) EditDraftRow(tab, rowId) else null)
    }

    /** The editor's row; read once from the draft's disk copy when this process has not been told. */
    private fun editDraftRow(): EditDraftRow? {
        _editDraftRow?.let { return it.row }
        val row = editDraftStore()?.readRow()?.let { (tab, id) -> EditDraftRow(tab, id) }?.takeIf { it.rowId > 0 }
        // A set made meanwhile (main thread) wins over this read.
        if (_editDraftRow == null) _editDraftRow = EditDraftRowState(row)
        return _editDraftRow?.row
    }

    /** The History row id pruning must keep, or 0. */
    private fun editDraftHistoryRowId(): Long =
        editDraftRow()?.takeIf { it.tab == ClipboardTab.HISTORY }?.rowId ?: 0L

    /** The draft's disk copy, or null when storage is unavailable (or a test context has none). */
    private fun editDraftStore(): tribixbite.cleverkeys.clipboard.ClipboardEditDraftStore? = try {
        _context.noBackupFilesDir?.takeIf { it.isDirectory }
            ?.let { tribixbite.cleverkeys.clipboard.ClipboardEditDraftStore(java.io.File(it, tribixbite.cleverkeys.clipboard.ClipboardEditDraftStore.FILE_NAME)) }
    } catch (e: RuntimeException) {
        null
    }

    /**
     * A History draft's row is gone: delete the draft's disk copy and stop keeping the row. The
     * keeper's in-memory copy ends at the next pane opening, which no longer finds the row.
     */
    private fun endHistoryEditDraft() {
        if (editDraftRow()?.tab != ClipboardTab.HISTORY) return
        editDraftStore()?.let { store ->
            store.clear()
            // Again behind any write the keeper has queued, which would put the text back.
            tribixbite.cleverkeys.clipboard.ClipboardEditDraftStore.ioExecutor.execute { store.clear() }
        }
        setEditDraftRow(null, 0)
    }

    /** [endHistoryEditDraft] when the History draft's row no longer exists (after expiry). */
    private fun endHistoryEditDraftIfRowGone() {
        val row = editDraftRow()?.takeIf { it.tab == ClipboardTab.HISTORY } ?: return
        if (!_database.historyRowExists(row.rowId)) endHistoryEditDraft()
    }

    /**
     * Regenerate thumbnails that media rows lack — every image of 80 px or less copied under
     * v1.5.0 (see [ClipboardThumbnailRepair]). Runs on IO from the constructor; an open pane is
     * told to reload when anything was stored, so the fallback icon is replaced in place.
     */
    private fun repairMissingThumbnails() {
        try {
            val missing = _database.getMediaPathsMissingThumbnail()
            if (missing.isEmpty()) return
            val outcome = ClipboardThumbnailRepair.repair(
                missing = missing,
                fileExists = { path ->
                    try {
                        _mediaManager.getMediaFile(path).isFile
                    } catch (e: Exception) {
                        false // a path outside the media dir (SecurityException) is never decoded
                    }
                },
                generate = { path, mime -> _mediaManager.generateThumbnail(_mediaManager.getMediaFile(path).absolutePath, mime) },
                store = { path, blob -> _database.setThumbnailForMediaPath(path, blob) },
            )
            android.util.Log.i("ClipboardHistory", "Thumbnail repair: $outcome of ${missing.size} media paths")
            if (outcome.repaired > 0) notifyHistoryChanged()
        } catch (e: Exception) {
            android.util.Log.w("ClipboardHistory", "Thumbnail repair failed: ${e.message}")
        }
    }

    fun setOnClipboardHistoryChange(l: OnClipboardHistoryChange?) {
        _listener = l
    }

    /**
     * Tell the history-change listener (the clipboard pane) on the MAIN thread. History changes
     * also happen on `Dispatchers.IO` — a copied image or text URI is captured there
     * ([processClipUri] → [addMediaClip] / [addClip]) — and the pane's reload touches views.
     * Called from IO it threw "Animators may only be run on Looper threads" after marking the
     * pane not ready, so the pane stayed on "Loading results…" (Saga 2026-10-25). Off the main
     * thread the call is posted; on it, it runs at once as before. The listener is read when the
     * call runs, so a pane detached meanwhile is not called. A listener failure is logged with
     * its stack trace and never aborts the history change that triggered it.
     */
    private fun notifyHistoryChanged() {
        if (_listener == null) return // No pane attached: nothing to tell.
        val main = Dispatchers.Main.immediate
        if (main.isDispatchNeeded(EmptyCoroutineContext)) {
            main.dispatch(EmptyCoroutineContext, Runnable { deliverHistoryChanged() })
        } else {
            deliverHistoryChanged()
        }
    }

    private fun deliverHistoryChanged() {
        try {
            _listener?.on_clipboard_history_change()
        } catch (e: Exception) {
            android.util.Log.e("ClipboardHistory", "Clipboard history listener failed", e)
        }
    }

    /**
     * Pin a clipboard entry (copies to independent pinned_entries table). Returns true if new,
     * false if duplicate. [isPrivate] / [sourcePackage] are the copied row's own (#156); the
     * database also looks the text up and keeps the copy private when either says so.
     */
    fun pinEntry(clip: String, createdTimestamp: Long = System.currentTimeMillis(),
                 mimeType: String = ClipboardEntry.MIME_TEXT_PLAIN,
                 thumbnailBlob: ByteArray? = null, mediaPath: String? = null,
                 isPrivate: Boolean = false, sourcePackage: String? = null): Boolean {
        val added = _database.pinEntry(clip, createdTimestamp, mimeType, thumbnailBlob, mediaPath, isPrivate, sourcePackage)
        if (added) notifyHistoryChanged()
        return added
    }

    /** Unpin a clipboard entry (removes from pinned_entries; history copy unaffected) */
    fun unpinEntry(clip: String) {
        val mediaPath = _database.unpinEntry(clip)
        if (mediaPath != null && !_database.isMediaPathReferenced(mediaPath)) {
            _mediaManager.deleteMedia(mediaPath)
        }
        notifyHistoryChanged()
    }

    /** Check if content is pinned */
    fun isPinned(clip: String): Boolean = _database.isPinned(clip)

    /** Add content to todo list (copies to independent todo_entries table).
     * [isPrivate] / [sourcePackage]: the copied row's own, as for [pinEntry].
     * @return true if added, false if already a todo (duplicate) */
    fun addToTodo(clip: String, createdTimestamp: Long = System.currentTimeMillis(),
                  mimeType: String = ClipboardEntry.MIME_TEXT_PLAIN,
                  thumbnailBlob: ByteArray? = null, mediaPath: String? = null,
                  isPrivate: Boolean = false, sourcePackage: String? = null): Boolean {
        val added = _database.addTodoEntry(clip, createdTimestamp, mimeType, thumbnailBlob, mediaPath, isPrivate, sourcePackage)
        if (added) notifyHistoryChanged()
        return added
    }

    /** Remove content from todo list (removes from todo_entries; history copy unaffected) */
    fun removeFromTodo(clip: String) {
        val mediaPath = _database.removeTodoEntry(clip)
        if (mediaPath != null && !_database.isMediaPathReferenced(mediaPath)) {
            _mediaManager.deleteMedia(mediaPath)
        }
        notifyHistoryChanged()
    }

    /** Update the status (active/planned/completed) of the to-do [rowId]; 0 = the ones holding [clip]. */
    fun setTodoStatus(clip: String, status: String, rowId: Long = 0) {
        val updated = _database.setTodoEntryStatus(clip, status, rowId)
        if (updated) notifyHistoryChanged()
    }

    /**
     * Reorder (2026-10-27): move [moved] of [tab] (Pinned or To-dos) so it sits after [after]
     * and before [before] — the visible rows it was dropped between, null for an open end.
     * Rows are named by their row id; the database plans the write against its own current
     * order and refuses a stale request (see [ClipboardDatabase.moveEntry]).
     *
     * @return true when the order changed.
     */
    fun moveInTab(tab: ClipboardTab, moved: ClipboardEntry, after: ClipboardEntry?, before: ClipboardEntry?): Boolean {
        val written = _database.moveEntry(tab, moved.rowId, after?.rowId, before?.rowId)
        if (written) notifyHistoryChanged()
        return written
    }

    /**
     * Edit the content of a clipboard entry in-place (inline edit).
     * Routes to the correct database table based on [tab].
     * Validates size limit. Content is compared and stored EXACTLY (UT-4):
     * whitespace/newline-only changes are real edits and persist verbatim.
     * COPY semantics: only the entry in the specified tab is modified;
     * copies in other tabs are unaffected. One edited clipping may also go onto Android's
     * clipboard ([followEditOnSystemClipboard]). This is the inline editor's path: on History an
     * edit into another row's text MERGES into that row (maintainer decision 2026-11-26,
     * [ClipboardDatabase.updateHistoryEntryContentMerging]); Pinned and To-dos refuse it.
     *
     * [rowId]: the edited row's id; only that row is written (0 = one text row holding
     * [oldContent]; see ClipboardDatabase.updateEntryContentInTable).
     *
     * @return EditEntryResult indicating success, duplicate conflict, or error
     */
    fun editEntryContent(oldContent: String, newContent: String, tab: ClipboardTab, rowId: Long = 0): EditEntryResult =
        editEntryFollowingClipboard(oldContent, newContent, tab, fillEmptyClipboard = true, mergeHistoryDuplicate = true, rowId = rowId).result

    /** [editEntryContent]'s result, and whether the edited text was put on Android's clipboard. */
    data class EditOutcome(val result: EditEntryResult, val onSystemClipboard: Boolean)

    /**
     * [editEntryContent], with the caller saying whether the edit may fill an EMPTY Android
     * clipboard ([fillEmptyClipboard]: one clipping edited or cleaned) and learning whether the
     * edited text was put there ([EditOutcome.onSystemClipboard]: decided here, written on the
     * main thread just after). [mergeHistoryDuplicate]: a History edit into another row's text
     * merges into it (the inline editor); false keeps the refusal (Clean, which tidies a selection).
     * After a merge the follow is the same: the edited row was the clip, or the clipboard is empty,
     * and the merged text goes there; when the existing row is the clip it already holds that text.
     * [rowId]: the edited row's id, as for [editEntryContent].
     */
    fun editEntryFollowingClipboard(
        oldContent: String,
        newContent: String,
        tab: ClipboardTab,
        fillEmptyClipboard: Boolean,
        mergeHistoryDuplicate: Boolean = false,
        rowId: Long = 0,
    ): EditOutcome {
        // Shared exact-comparison policy (no trim — see ClipboardEditPolicy KDoc)
        when (ClipboardEditPolicy.decide(oldContent, newContent)) {
            is ClipboardEditPolicy.Decision.NoOp -> return EditOutcome(EditEntryResult.Success, false)
            is ClipboardEditPolicy.Decision.Invalid -> return EditOutcome(EditEntryResult.InvalidContent, false)
            is ClipboardEditPolicy.Decision.Apply -> { /* fall through to size check + DB write */ }
        }

        // Validate size limit (stored, as for a capture: [storedLimits])
        val maxSizeKb = storedLimits().maxItemSizeKb
        if (maxSizeKb > 0) {
            if (ClipboardSizePolicy.utf8Bytes(newContent) > maxSizeKb * 1024L) {
                // Its own result and message (Fable audit M5): InvalidContent said "cannot be empty".
                return EditOutcome(EditEntryResult.TooLarge, false)
            }
        }

        // Route to correct table (exact strings — DB layer stores newContent verbatim)
        val result = when (tab) {
            ClipboardTab.HISTORY ->
                if (mergeHistoryDuplicate) _database.updateHistoryEntryContentMerging(oldContent, newContent, freshExpiryTimestamp(), rowId)
                else _database.updateHistoryEntryContent(oldContent, newContent, rowId)
            ClipboardTab.PINNED -> _database.updatePinnedEntryContent(oldContent, newContent, rowId)
            ClipboardTab.TODOS -> _database.updateTodoEntryContent(oldContent, newContent, rowId)
        }

        if (result !is EditEntryResult.Success) return EditOutcome(result, false)
        notifyHistoryChanged()
        return EditOutcome(result, followEditOnSystemClipboard(tab, oldContent, newContent, fillEmptyClipboard))
    }

    /** What [followEditOnSystemClipboard] last put on Android's clipboard; its capture is skipped once. */
    @Volatile
    private var ownEditOnSystemClip: String? = null

    /**
     * [ownEditOnSystemClip] has reached Android's clipboard: the next listener callback answers
     * that write (or a later one that replaced it), so it spends the skip whatever it reads.
     */
    @Volatile
    private var ownEditWritten = false

    /**
     * The edited row was the clip on Android's clipboard, or the clipboard is empty and
     * [fillEmpty]: put the edited text there, so the paste key, the app's own Paste and RustDesk's
     * paste give what the pane shows (maintainer 2026-11-23 and 2026-11-24; [EditedClipFollow]
     * decides; a fragment the editor cut or copied stays, maintainer 2026-11-26). Inline edits and
     * Clean both come through here. True when the text is put.
     */
    private fun followEditOnSystemClipboard(tab: ClipboardTab, oldContent: String, newContent: String, fillEmpty: Boolean): Boolean {
        if (tab != ClipboardTab.HISTORY) return false
        val put = EditedClipFollow.textToPut(
            tab, _database.historyEntryIsPrivate(newContent), readSystemClipForFollow(), oldContent, newContent, fillEmpty,
            storedForm = ::storedFormOf,
        ) ?: return false
        ownEditOnSystemClip = put
        ownEditWritten = false
        serviceScope.launch {
            try {
                _cm.setPrimaryClip(ClipData.newPlainText("CleverKeys", put))
                ownEditWritten = true
            } catch (e: Exception) {
                ownEditOnSystemClip = null
                android.util.Log.w("ClipboardHistory", "Edited clip not put on the system clipboard: " + e.message)
            }
        }
        return true
    }

    /** [text] in the form the History stores a copy of it ([storeClip]: URL-cleaned, trimmed). */
    private fun storedFormOf(text: String): String = _sanitizationConfig.sanitizer().process(text).trim()

    /**
     * Android's clipboard as [EditedClipFollow] needs it. The pane is open in this keyboard, the
     * default IME, so the read is allowed; a null clip is an empty clipboard (the hourly
     * auto-clear calls clearPrimaryClip). A refused read (SecurityException) is [EditedClipFollow.SystemClip.Unknown].
     */
    private fun readSystemClipForFollow(): EditedClipFollow.SystemClip = try {
        val clip = _cm.primaryClip
        val first = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        EditedClipFollow.SystemClip.of(
            itemCount = clip?.itemCount,
            firstText = first?.text?.toString(),
            firstHasNonText = first != null && (first.uri != null || first.intent != null),
        )
    } catch (e: Exception) {
        EditedClipFollow.SystemClip.Unknown
    }

    /** Get all pinned clipboard entries */
    fun getPinnedEntries(): List<ClipboardEntry> {
        return _database.getPinnedEntries()
    }

    /**
     * The Pinned or To-dos row [rowId] (0 = the first one holding [content]) as it is
     * stored now (its tags included), or null
     * when [tab] has no tags or the row is gone. For the tag panel a rotation carries
     * (`ClipboardManager`, Pixel r40): it reopens on the entry's current tags, never a stale copy,
     * or the next add/remove would write the old list back. A synchronous read of one small table,
     * like the panel's own tag lists.
     */
    fun findTaggableEntry(tab: ClipboardTab, content: String, rowId: Long = 0): ClipboardEntry? = when (tab) {
        ClipboardTab.PINNED -> _database.getPinnedEntries()
        ClipboardTab.TODOS -> _database.getTodoEntries()
        ClipboardTab.HISTORY -> emptyList()
    }.firstOrNull { if (rowId > 0) it.rowId == rowId else it.content == content }

    // ─── Tag management wrappers (database methods exist, service exposes + notifies) ───

    /** Set tags for the pinned entry [rowId] (0 = the ones holding [clip]). Returns true if updated. */
    fun setPinnedTags(clip: String, tags: List<String>, rowId: Long = 0): Boolean {
        val updated = _database.setPinnedEntryTags(clip, tags, rowId)
        if (updated) notifyHistoryChanged()
        return updated
    }

    /** Set tags for the todo entry [rowId] (0 = the ones holding [clip]). Returns true if updated. */
    fun setTodoTags(clip: String, tags: List<String>, rowId: Long = 0): Boolean {
        val updated = _database.setTodoEntryTags(clip, tags, rowId)
        if (updated) notifyHistoryChanged()
        return updated
    }

    /** Get all unique tags across pinned entries */
    fun getAllPinnedTags(): Set<String> = _database.getAllPinnedTags()

    /** See [ClipboardDatabase.historyEntryTimestamp]. */
    fun historyEntryTimestamp(content: String): Long? = _database.historyEntryTimestamp(content)

    /** Get all unique tags across todo entries */
    fun getAllTodoTags(): Set<String> = _database.getAllTodoTags()

    /** Get statistics about clipboard storage */
    fun getStorageStats(): String {
        val stats = _database.getStorageStats()

        // Format size in human-readable format (KB/MB)
        val activeSize = formatBytes(stats.activeSizeBytes)
        val pinnedSize = formatBytes(stats.pinnedSizeBytes)

        // Build multi-line summary with active and pinned breakdown
        val sb = StringBuilder()
        sb.append(String.format(java.util.Locale.ROOT, "%d active entries (%s)", stats.activeEntries, activeSize))

        if (stats.pinnedEntries > 0) {
            sb.append(String.format(java.util.Locale.ROOT, "\n%d pinned (%s)", stats.pinnedEntries, pinnedSize))
        }

        return sb.toString()
    }

    /** Format bytes into human-readable string (KB or MB) */
    private fun formatBytes(bytes: Long): String {
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024.0)
            else -> String.format(java.util.Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0))
        }
    }

    fun interface OnClipboardHistoryChange {
        fun on_clipboard_history_change()
    }

    /**
     * Get the package name of the currently running foreground app.
     * Returns null if detection fails or permission not granted.
     */
    @Suppress("DEPRECATION")
    private fun getForegroundAppPackage(): String? {
        return try {
            if (VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                // UsageStatsManager (requires PACKAGE_USAGE_STATS permission). The 5.1+ guard
                // is vestigial — always true at minSdk 24 (ARC-113) — and retained as-is.
                val usageStatsManager = _context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                if (usageStatsManager != null) {
                    val endTime = System.currentTimeMillis()
                    val startTime = endTime - 5000 // Last 5 seconds
                    val usageStats = usageStatsManager.queryUsageStats(
                        UsageStatsManager.INTERVAL_DAILY, startTime, endTime
                    )
                    if (!usageStats.isNullOrEmpty()) {
                        // Find the most recently used app
                        val recentApp = usageStats.maxByOrNull { it.lastTimeUsed }
                        if (recentApp != null && recentApp.lastTimeUsed > startTime) {
                            return recentApp.packageName
                        }
                    }
                }
            }

            // Fallback: Use ActivityManager (deprecated but works on older APIs)
            val activityManager = _context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (activityManager != null) {
                val runningTasks = activityManager.getRunningTasks(1)
                if (!runningTasks.isNullOrEmpty()) {
                    return runningTasks[0].topActivity?.packageName
                }
            }
            null
        } catch (e: SecurityException) {
            // Permission not granted - this is expected, silently return null
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                android.util.Log.d("ClipboardHistory", "Cannot detect foreground app: ${e.message}")
            }
            null
        } catch (e: Exception) {
            android.util.Log.w("ClipboardHistory", "Error detecting foreground app: ${e.message}")
            null
        }
    }

    /**
     * Check if the given package is a known password manager.
     */
    private fun isPasswordManagerApp(packageName: String?): Boolean {
        if (packageName == null) return false
        return Defaults.PASSWORD_MANAGER_PACKAGES.contains(packageName)
    }

    /**
     * Add what is currently in the system clipboard into the history.
     *
     * Reads ClipData metadata on the main thread (fast Binder IPC for small metadata),
     * then dispatches URI content streaming to Dispatchers.IO to prevent ANR.
     *
     * When an item has text, it goes through addClip() as before.
     * When an item has a content:// URI instead:
     * - text MIME: stream text via ContentResolver.openInputStream (bypasses Binder limit)
     * - media MIME: save file via ClipboardMediaManager, store thumbnail in DB
     */
    private fun addCurrentClip() = captureClip(catchUp = false)

    /** Whether a clip carries the platform's IS_SENSITIVE extra (`ClipDescription.EXTRA_IS_SENSITIVE`). */
    private fun isSensitive(description: android.content.ClipDescription?): Boolean {
        val sensitive = description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
        if (sensitive && BuildConfig.ENABLE_VERBOSE_LOGGING) {
            android.util.Log.d("ClipboardHistory", "Skipping sensitive clipboard content (IS_SENSITIVE flag)")
        }
        return sensitive
    }

    /**
     * Shared body of [addCurrentClip] (listener / registration) and the [onKeyboardShown]
     * catch-up. With History off nothing is read or marked (see the first check). Otherwise
     * every read marks the clip OBSERVED in [lastSeenClip] before any filter runs;
     * with [catchUp] (registration read and keyboard-shown catch-up) an already-observed clip is
     * left alone, checked from the description's set time first so that, on API 26+, an
     * unchanged clipboard costs one small description read and never a content fetch.
     */
    private fun captureClip(catchUp: Boolean) {
        try {
            // One stored-settings read per capture ([storedCapture]), never the in-memory Config.
            val capture = storedCapture()
            // History off: nothing is read, recorded or marked observed (audit 2026-12-02,
            // regression from aae329923). The mark made the set-time pre-check below refuse the
            // clip that turning History on records ([set_history_enabled] → [addCurrentClip]),
            // and every copy's whole content crossed Binder only for [addClip] to drop it.
            // D5 still holds: a row deleted while History is off was marked when it was captured,
            // and that mark is untouched here.
            if (!capture.historyEnabled) return
            // Password-manager exclusion (#62, setting `clipboard_exclude_password_managers`)
            if (capture.excludePasswordManagers) {
                val foregroundApp = getForegroundAppPackage()
                if (isPasswordManagerApp(foregroundApp)) {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                        android.util.Log.d("ClipboardHistory", "Skipping clipboard from password manager: $foregroundApp")
                    }
                    // Mark the set event observed from its DESCRIPTION only (API 26+ timestamp),
                    // so the secret never crosses into this process yet a later catch-up in an
                    // ordinary app does not record it. Without a timestamp nothing is marked.
                    clipSetTime(runCatching { _cm.primaryClipDescription }.getOrNull())
                        .takeIf { it > 0 }
                        ?.let { lastSeenClip = ClipboardCatchUp.fingerprint(it, emptyList()) }
                    return // Don't store clipboard from password managers
                }
            }

            // Cheap pre-check (API 26+): the set timestamp is the whole identity and lives in the
            // DESCRIPTION, so an already-observed set event is rejected without fetching its
            // content over Binder (which can be up to the ~1 MB transaction limit). It applies
            // to the LISTENER too (Pixel r31, 2026-11-29): a copy made as the keyboard came up
            // was recorded by the keyboard-shown catch-up and then again by the listener's
            // callback for the same set event, so an over-limit clip was refused twice.
            val described = runCatching { _cm.primaryClipDescription }.getOrNull()
            val describedSetAt = clipSetTime(described)
            if (describedSetAt > 0 && !ClipboardCatchUp.shouldRecord(
                    historyEnabled = true,
                    current = ClipboardCatchUp.fingerprint(describedSetAt, emptyList()),
                    lastSeen = lastSeenClip,
                )
            ) {
                return
            }

            // #86: Android 13+ (API 33): respect the IS_SENSITIVE flag password managers set, a
            // more robust detection than the package list. The flag is in the DESCRIPTION, so a
            // sensitive clip is refused before its content is read into this process; the set
            // event is marked observed like any other.
            val respectSensitive = capture.respectSensitiveFlag &&
                platformSdk() >= Build.VERSION_CODES.TIRAMISU
            if (respectSensitive && isSensitive(described)) {
                if (describedSetAt > 0) {
                    lastSeenClip = ClipboardCatchUp.fingerprint(describedSetAt, emptyList())
                    _lastCapturedSet = ClipboardCatchUp.CapturedSet(describedSetAt, contentHash = null)
                }
                return
            }

            val clip = _cm.primaryClip ?: return
            val itemKeys = clipItemKeys(clip)
            val seen = ClipboardCatchUp.fingerprint(clipSetTime(clip.description), itemKeys)
            // An observed set event is skipped by both paths when it has a set time; without one
            // (API 24-25) only the catch-up skips it, since every listener callback there is a
            // new set event even when the text is the same.
            if (!ClipboardCatchUp.shouldRecord(historyEnabled = true, current = seen, lastSeen = lastSeenClip) &&
                (catchUp || seen.setAtMillis > 0)
            ) {
                return
            }
            lastSeenClip = seen
            // The same content set again within REPEAT_WINDOW_MS is one copy (Pixel r31: Chrome's
            // Ctrl+C arrived as two set events 36 ms apart). Marked observed above either way.
            val previous = _lastCapturedSet
            val current = ClipboardCatchUp.CapturedSet(seen.setAtMillis, itemKeys.hashCode())
            _lastCapturedSet = current
            if (ClipboardCatchUp.isRepeatedSet(previous, current)) return

            // Checked again on what was read: the clip may have been replaced since its
            // description was, and a failed description read tells nothing.
            if (respectSensitive && isSensitive(clip.description)) return

            val count = clip.itemCount
            for (i in 0 until count) {
                val item = clip.getItemAt(i)
                val text = item.text

                if (text != null) {
                    // Standard text content — handle synchronously (already on main, fast)
                    addClip(text.toString())
                } else if (item.uri != null) {
                    // Content URI — dispatch to IO thread to prevent ANR
                    // Android grants temp read access while IME is active; read promptly
                    val uri = item.uri
                    serviceScope.launch(Dispatchers.IO) {
                        processClipUri(uri)
                    }
                }
            }
        } catch (e: SecurityException) {
            // Android 10+ denies clipboard access when app is not in focus
            // This is expected behavior - we can only access clipboard when keyboard is visible
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                android.util.Log.d("ClipboardHistoryService", "Clipboard access denied (app not in focus): " + e.message)
            }
        } catch (e: Exception) {
            // Catches TransactionTooLargeException (Binder IPC limit ~1MB) and other
            // unexpected exceptions from _cm.primaryClip. The clipboard content is too
            // large to cross the Binder boundary — our per-item size limit (clipboard_max_item_size_kb)
            // cannot help because the data never reaches our code.
            android.util.Log.w("ClipboardHistoryService",
                "Clipboard read failed (${e.javaClass.simpleName}): ${e.message?.take(100)}")
        }
    }

    /**
     * Process a content:// URI from the clipboard on IO thread.
     *
     * Routes by MIME type:
     * - text: stream to String, add via addClip() (bypasses Binder IPC limit for large text)
     * - media: save file + thumbnail via ClipboardMediaManager, add via addMediaClip()
     */
    private fun processClipUri(uri: Uri) {
        try {
            val capture = storedCapture()
            if (!capture.historyEnabled) return

            val mimeType = _context.contentResolver.getType(uri) ?: "application/octet-stream"

            if (mimeType.startsWith("text/")) {
                // Text content via URI — stream directly (bypasses Binder ~1MB limit)
                when (val read = readTextFromUri(uri)) {
                    is UriText.Text -> addClip(read.text)
                    // Refused exactly like an over-cap plain clip ([storeClip]): the size message,
                    // nothing stored (Note10+ r29: the reader used to keep a truncated prefix).
                    is UriText.TooLarge -> {
                        android.util.Log.w("ClipboardHistory",
                            "Text URI clip too large: over ${read.limitKb} KB, not stored")
                        showTooLargeMessage(read.sizeKb, read.limitKb)
                    }
                    UriText.Unreadable -> Unit
                }
            } else {
                // Media content (image, video, PDF, etc.) — skip in text-only or media-disabled mode
                if (!capture.capturesMedia) return

                val result = _mediaManager.saveMedia(uri, mimeType, capture.maxMediaBytes) ?: return

                addMediaClip(
                    content = result.displayName,
                    mimeType = result.mimeType,
                    thumbnailBlob = result.thumbnailBlob,
                    mediaPath = result.mediaPath,
                    contentHash = result.contentHash
                )
            }
        } catch (e: SecurityException) {
            // URI permission may have expired (clipboard changed before we read)
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                android.util.Log.d("ClipboardHistory", "URI permission expired: ${e.message}")
            }
        } catch (e: Exception) {
            // With the stack trace: a bare message hid where the failure came from (2026-10-25).
            android.util.Log.w("ClipboardHistory", "Failed to process clip URI", e)
        }
    }

    /** What [readTextFromUri] found behind a text URI. */
    private sealed interface UriText {
        data class Text(val text: String) : UriText

        /** Over the per-item limit: [sizeKb] is the reported size, or a lower bound of it. */
        data class TooLarge(val sizeKb: Int, val limitKb: Int) : UriText

        /** The stream could not be opened or read, or held only whitespace. */
        data object Unreadable : UriText
    }

    /**
     * Read the text behind a content:// URI under the stored `clipboard_max_item_size_kb`.
     *
     * Over the limit is [UriText.TooLarge], never a prefix (Note10+ r29, 2026-11-28: Samsung's
     * clipboard hands a large text clip over as a text URI, and the old reader returned the first
     * maxSizeBytes/2 characters, which were stored as if they were the clip). The limit is in
     * UTF-8 bytes, as for a plain clip ([ClipboardSizePolicy.utf8Bytes]); at most limit + 1 bytes
     * are read to decide, never the whole stream. The reported size is the provider's
     * OpenableColumns.SIZE when it gives one, else the limit + 1 bytes seen.
     */
    private fun readTextFromUri(uri: Uri): UriText {
        val maxSizeKb = storedLimits().maxItemSizeKb
        val limitBytes = if (maxSizeKb > 0) maxSizeKb * 1024L else Long.MAX_VALUE

        return try {
            val inputStream = _context.contentResolver.openInputStream(uri) ?: return UriText.Unreadable
            val bytes = inputStream.use { stream ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0L
                while (total <= limitBytes) {
                    // Never ask for more than one byte past the limit.
                    val want = minOf(buffer.size.toLong(), limitBytes + 1 - total).toInt()
                    val n = stream.read(buffer, 0, want)
                    if (n == -1) break
                    out.write(buffer, 0, n)
                    total += n
                }
                if (total > limitBytes) {
                    // The message names the clip's size. A provider that reports none (Chrome on
                    // the Note10+, r30) is counted to its end without keeping a byte, up to
                    // URI_SIZE_COUNT_CEILING, so the toast does not show the limit as the size.
                    val reported = providerSizeBytes(uri)?.takeIf { it > limitBytes }
                        ?: countRemaining(stream, buffer, total, URI_SIZE_COUNT_CEILING)
                    return UriText.TooLarge((reported / 1024).toInt(), maxSizeKb)
                }
                out.toByteArray()
            }
            val result = String(bytes, StandardCharsets.UTF_8).trim()
            if (result.isEmpty()) UriText.Unreadable else UriText.Text(result)
        } catch (e: Exception) {
            android.util.Log.w("ClipboardHistory", "Failed to read text from URI: ${e.message}")
            UriText.Unreadable
        }
    }

    /**
     * Count the bytes left in [stream] after [already] were read, discarding them into [buffer],
     * and stop at [ceiling] total. Used only to name an over-limit clip's size; nothing is kept,
     * so memory stays at one buffer whatever the clip's size.
     */
    private fun countRemaining(stream: java.io.InputStream, buffer: ByteArray, already: Long, ceiling: Long): Long {
        var total = already
        while (total < ceiling) {
            val n = stream.read(buffer, 0, minOf(buffer.size.toLong(), ceiling - total).toInt())
            if (n == -1) break
            total += n
        }
        return total
    }

    /** The provider's OpenableColumns.SIZE for [uri], when it reports one. */
    private fun providerSizeBytes(uri: Uri): Long? = runCatching {
        _context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)
            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
    }.getOrNull()

    /**
     * Add a media clipboard entry (image, video, PDF, etc.) to the database.
     * Uses content hash for dedup instead of String.hashCode().
     */
    private fun addMediaClip(
        content: String,
        mimeType: String,
        thumbnailBlob: ByteArray?,
        mediaPath: String,
        contentHash: String
    ) {
        if (!storedCapture().historyEnabled) return

        val expiryTime = freshExpiryTimestamp()

        val added = _database.addMediaClipboardEntry(
            content = content,
            expiryTimestamp = expiryTime,
            mimeType = mimeType,
            thumbnailBlob = thumbnailBlob,
            mediaPath = mediaPath,
            contentHash = contentHash
        )

        if (added) {
            // Apply the stored limits (size includes text + thumbnails + media files on disk)
            applyHistoryLimits()

            notifyHistoryChanged()
        }
    }

    /** `ClipDescription.getTimestamp()` (API 26+); 0 when unavailable. */
    @SuppressLint("NewApi") // guarded by platformSdk(), which lint cannot see (a test seam)
    private fun clipSetTime(description: android.content.ClipDescription?): Long =
        if (description != null && platformSdk() >= Build.VERSION_CODES.O) setTimeOf(description) else 0L

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
    private fun setTimeOf(description: android.content.ClipDescription): Long = description.timestamp

    /** Per-item identity for the no-timestamp fingerprint: text, else URI string, else null. */
    private fun clipItemKeys(clip: ClipData): List<String?> =
        (0 until clip.itemCount).map { i ->
            val item = clip.getItemAt(i)
            item.text?.toString() ?: item.uri?.toString()
        }

    inner class SystemListener : ClipboardManager.OnPrimaryClipChangedListener {
        override fun onPrimaryClipChanged() {
            try {
                addCurrentClip()
            } finally {
                spendOwnEditMark()
            }
        }
    }

    /**
     * A listener callback that arrives once our edit's write reached Android's clipboard answers
     * that write (or a later one that replaced it), so the one-shot skip is spent by it whether
     * or not its capture reached [storeClip]. Before (audit 2026-11-28) only [storeClip] spent
     * it, and a callback that captured nothing (History off, a password manager in front, an
     * IS_SENSITIVE clip) left it armed: the next copy of exactly that text was dropped once.
     */
    private fun spendOwnEditMark() {
        if (ownEditWritten) ownEditOnSystemClip = null
    }

    // HistoryEntry class removed - now using SQLite database storage

    interface ClipboardPasteCallback {
        fun paste_from_clipboard_pane(content: String)

        /**
         * Show [message] as the suggestion bar's temporary message when the keyboard is on
         * screen; false when it is not (or there is no bar), and the caller falls back to a
         * Toast. Toasts from CleverKeys are suppressed while its notifications are off (Pixel
         * r31, 2026-11-29), so the bar is preferred whenever the user can see it. Main thread.
         */
        fun showClipboardMessage(message: String): Boolean = false
        /**
         * Paste media content via commitContent (API 25+). Returns true if successful.
         *
         * [isPrivate] threads the entry's #156 private marker to the implementation: for a
         * private entry the system-clipboard fallback MUST fail rather than fall back
         * (design §5.6 / ARC-001) — putting the media URI on the OS clipboard is exactly
         * the exposure private copy exists to prevent.
         */
        fun paste_media_from_clipboard_pane(
            mimeType: String,
            mediaPath: String,
            isPrivate: Boolean,
        ): Boolean = false
    }

    companion object {
        /**
         * Does [defaultIme] (`Settings.Secure.DEFAULT_INPUT_METHOD`) name this build's keyboard?
         * The setting half of the API 29+ gate; since GH #211 the gate itself is
         * [IMEStatusHelper.isDefaultIME], which applies this same rule. An exact component match
         * ([IMEStatusHelper.namesOurIme]): a prefix match on the package let the release build
         * (`tribixbite.cleverkeys`) claim the debug build's selection
         * (`tribixbite.cleverkeys.debug/…`) on a phone with both installed (audit 2026-12-03).
         */
        internal fun isOurDefaultIme(defaultIme: String?, packageName: String): Boolean =
            IMEStatusHelper.namesOurIme(defaultIme, packageName, CleverKeysService::class.java.name)

        /**
         * How far an over-limit text URI is counted to name its size in the refusal message
         * (64 MiB). Past it the message gives this ceiling as a lower bound.
         */
        private const val URI_SIZE_COUNT_CEILING = 64L * 1024 * 1024

        /**
         * The platform level the capture and catch-up branch on (API 24–25: no clip set time;
         * 29+: default-IME access; 33+: the sensitive flag). A seam because host tests cannot
         * force `Build.VERSION.SDK_INT` reliably: once the JIT has compiled the code it may fold
         * the static final as a constant (CLAUDE.md, test-gap audit 2026-11-28 item 6).
         * Production never replaces it.
         */
        @Volatile
        internal var platformSdk: () -> Int = { VERSION.SDK_INT }

        /** Puts [platformSdk] back to the real platform level (host-test teardown). */
        internal fun resetPlatformSdk() {
            platformSdk = { VERSION.SDK_INT }
        }

        /** SharedPreferences file holding only [lastSeenClip] (not backed up, not exported). */
        const val LAST_SEEN_PREFS = "clipboard_last_seen"
        private const val LAST_SEEN_KEY = "last_seen_clip"

        /**
         * Clear Android's clipboard without reading it or initializing the saved-history service.
         * Explicitly assigned command: no database writes, selection edits or bulk-delete behavior.
         * API 21–27 retain one empty text item because native clearing starts at API 28.
         */
        fun clearSystemClipboard(context: Context): Int {
            val cleared = try {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard != null && clearPrimaryClipboard(clipboard)
            } catch (e: Exception) {
                android.util.Log.w("ClipboardHistory", "System clipboard unavailable", e)
                false
            }
            return if (cleared) R.string.system_clipboard_cleared else R.string.system_clipboard_clear_failed
        }

        /** Shared platform operation; production always uses the actual SDK, tests exercise both branches. */
        @SuppressLint("NewApi") // Lint cannot infer the SDK guard through the injected host-test parameter.
        internal fun clearPrimaryClipboard(clipboard: ClipboardManager, sdk: Int = VERSION.SDK_INT): Boolean {
            return try {
                if (sdk >= Build.VERSION_CODES.P) clipboard.clearPrimaryClip()
                else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                true
            } catch (e: Exception) {
                // OEM/Binder failures and profile restrictions must not crash the keyboard.
                android.util.Log.w("ClipboardHistory", "Cannot clear system clipboard", e)
                false
            }
        }

        // Stored callback for deferred initialization
        private var _pendingCallback: ClipboardPasteCallback? = null
        // Only ever holds ctx.applicationContext (assigned in on_startup) and is nulled after
        // deferred init runs — never retains an Activity/Service context.
        @SuppressLint("StaticFieldLeak")
        private var _pendingContext: Context? = null

        /**
         * Check if user has unlocked the device (Direct Boot compatibility).
         */
        private fun isUserUnlocked(ctx: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= 24) {
                val userManager = ctx.getSystemService(Context.USER_SERVICE) as? UserManager
                userManager?.isUserUnlocked ?: true
            } else {
                true // Pre-N doesn't have Direct Boot
            }
        }

        /** Start the service on startup and start listening to clipboard changes.
         *  IMPORTANT: This should be called from InputMethodService.onCreate() to ensure
         *  system-wide clipboard monitoring for the entire service lifetime.
         *
         *  DIRECT BOOT: Clipboard history uses SQLite which requires Credential Encrypted
         *  storage. If the device is locked, initialization is deferred until user unlocks. */
        @JvmStatic
        fun on_startup(ctx: Context, cb: ClipboardPasteCallback) {
            if (isUserUnlocked(ctx)) {
                // Device is unlocked, initialize immediately
                initializeService(ctx, cb)
            } else {
                // Device is locked, defer initialization
                android.util.Log.i("ClipboardHistory", "Device locked - deferring clipboard initialization")
                _pendingCallback = cb
                _pendingContext = ctx.applicationContext
                DirectBootManager.getInstance(ctx).registerUnlockCallback {
                    android.util.Log.i("ClipboardHistory", "Device unlocked - initializing clipboard service")
                    _pendingContext?.let { context ->
                        _pendingCallback?.let { callback ->
                            initializeService(context, callback)
                        }
                    }
                    _pendingCallback = null
                    _pendingContext = null
                }
            }
        }

        /**
         * Actually initialize the clipboard service (called when user is unlocked).
         */
        private fun initializeService(ctx: Context, cb: ClipboardPasteCallback) {
            // One-time repair of limits an old import stored as String (a no-op once they are
            // Int). It ran only when Settings loaded; the service reads them first (audit D6).
            ClipboardHistoryLimits.rewriteStoredTextAsInt(DirectBootAwarePreferences.get_shared_preferences(ctx))
            val service = get_service(ctx)
            if (service != null) {
                service._pasteCallback = cb
                // Register listener immediately on service startup for system-wide monitoring
                service.registerClipboardListener()
            }
        }

        /**
         * Keyboard-shown clipboard catch-up; call from `onStartInputView`. A no-op until the
         * service exists (it is never constructed here — on a locked device it is deferred).
         */
        @JvmStatic
        fun on_keyboard_shown() {
            _service?.onKeyboardShown()
        }

        /** Cleanup and unregister listener. Call from InputMethodService.onDestroy(). */
        @JvmStatic
        fun on_shutdown() {
            _service?.unregisterClipboardListener()
        }

        /** The edit draft was dropped with its keyboard service: its row may be pruned again. */
        internal fun forgetEditDraftRow() {
            _service?.setEditDraftRow(null, 0)
        }

        /** Start the service if it hasn't been started before. Returns [null] if the
            feature is unsupported. Thread-safe via double-checked locking. */
        @JvmStatic
        fun get_service(ctx: Context): ClipboardHistoryService? {
            // minSdk 24 always exceeds the old API<=11 unsupported floor, so no gate is needed.
            return _service ?: synchronized(this) {
                _service ?: ClipboardHistoryService(ctx).also { _service = it }
            }
        }

        /**
         * #156 entry point for both the in-IME "Private copy" action and the PROCESS_TEXT activity.
         * Resolves (or lazily constructs) the singleton service and stores [text] privately.
         * Safe from a bare activity context — the constructor does NOT register the OS-clipboard
         * listener, so this never accidentally starts clipboard monitoring. Returns true only when
         * the text was stored; [privateCopyOutcome] says why not.
         *
         * NEVER touches the OS clipboard (delegates to [addPrivateClip], the no-setPrimaryClip path).
         */
        @JvmStatic
        fun privateCopy(ctx: Context, text: String?, sourcePackage: String?): Boolean =
            privateCopyOutcome(ctx, text, sourcePackage) == StoreOutcome.STORED

        /** [privateCopy] with the reason a text was not stored. */
        @JvmStatic
        fun privateCopyOutcome(ctx: Context, text: String?, sourcePackage: String?): StoreOutcome {
            if (text.isNullOrEmpty()) return StoreOutcome.BLANK
            val service = get_service(ctx) ?: run {
                android.util.Log.w("ClipboardHistory", "privateCopy: service unavailable (unsupported SDK)")
                return StoreOutcome.FAILED
            }
            return service.addPrivateClip(text, sourcePackage)
        }

        /**
         * The History switch changed to [e]; Settings has stored it already. Turning it on takes
         * effect at once: rows a "never expire" duration keeps are rescued, the listener is
         * registered and the current clip recorded, but only while CleverKeys is the selected
         * keyboard ([isDefaultIme], which knows the ROMs that hide it, GH #211). Settings also
         * opens under another keyboard, and before Android 10 the platform would hand this
         * process that keyboard's clips too.
         */
        @JvmStatic
        fun set_history_enabled(e: Boolean) {
            // Null when Settings runs in a process where no keyboard has built the Config.
            Config.globalConfigOrNull()?.set_clipboard_history_enabled(e)
            // Read the @Volatile singleton once: the check and every use see the same instance.
            val service = _service ?: return

            if (e) {
                if (service.storedTtlMs() == Long.MAX_VALUE) {
                    service.serviceScope.launch(Dispatchers.IO) { service.rescueExpiredRows() }
                }
                if (service.isDefaultIme()) {
                    // Deliberately records the current clip (clipboard-system.md, "Deleted clips
                    // across restarts"), whether or not a listener is still registered.
                    service.addCurrentClip()
                    service.registerClipboardListener()
                }
            }
            // NOTE: When disabling, we DO NOT clear history data
            // This preserves user data and allows re-enabling without data loss
            // History will simply stop recording new clipboard changes
        }

        /** Send the given string to the editor (text entries). */
        @JvmStatic
        fun paste(clip: String) {
            // Same read-once idiom as pasteMedia: the callback is replaced on every IME re-init.
            val cb = _service?._pasteCallback
            if (cb != null)
                cb.paste_from_clipboard_pane(clip)
            else
                android.util.Log.w("ClipboardHistory", "Cannot paste - callback not initialized")
        }

        /** Send media content to the editor via commitContent (v4 media entries). */
        @JvmStatic
        fun pasteMedia(mimeType: String, mediaPath: String, isPrivate: Boolean): Boolean {
            val cb = _service?._pasteCallback
            if (cb == null) {
                android.util.Log.w("ClipboardHistory", "Cannot paste media - callback not initialized")
                return false
            }
            return cb.paste_media_from_clipboard_pane(mimeType, mediaPath, isPrivate)
        }

        /**
         * Called from SettingsActivity when the user changes the Entry Duration slider.
         * Re-reads the duration from Config and rescues entries with stale expiry timestamps
         * if the new duration is "never expire". This ensures mid-session changes take
         * effect immediately without requiring a keyboard restart.
         */
        @JvmStatic
        fun onDurationSettingChanged() {
            val service = _service ?: return
            // Re-read fresh config from SharedPreferences
            Config.globalConfig().reloadClipboardDuration()
            val ttlMs = service.storedTtlMs()
            if (ttlMs == Long.MAX_VALUE) {
                service._database.rescueExpiredEntries()
            }
        }

        /** Clipboard history is persistently stored in SQLite database and survives app restarts.
            Entries expire based on clipboard_history_duration config (default: never expire) unless pinned.
            The configurable size limit (clipboard_history_limit) controls maximum entries (0 = unlimited). */
        // getHistoryTtlMs() (the TTL from the in-memory Config) was removed 2026-11-25: every
        // service path now reads the stored Entry Duration ([storedHistoryTtlMs]), so a capture
        // after a restore in a process without the keyboard gets the restored duration.

        /** The preference holding the Entry Duration, in minutes (-1 = never expire). */
        const val PREF_HISTORY_DURATION = "clipboard_history_duration"

        /** A History TTL for an Entry Duration of [durationMinutes]; any negative value means
         *  never expire ([Long.MAX_VALUE]). */
        @JvmStatic
        fun ttlMsForDurationMinutes(durationMinutes: Int): Long =
            if (durationMinutes >= 0) {
                java.util.concurrent.TimeUnit.MINUTES.toMillis(durationMinutes.toLong())
            } else {
                Long.MAX_VALUE
            }

        /**
         * The History TTL from the Entry Duration as STORED in [settings] (the app's settings
         * store, which Settings and a settings import write), not from the in-memory Config.
         * In a process where the keyboard is not running (a restore on a new phone, the headless
         * backup activity, Settings alone) Config still holds the duration from when it was
         * built, or was never built and reads as "never expire"; a full restore imports the
         * settings and then the clipboard, so the restored rows got the old duration (pre-tag
         * review 2026-11-25, S8; the learned-vocabulary cap had the same bug, `UserVocabulary.storedCap`).
         * The safe reader accepts the value whatever type an import stored it as; an unset or
         * unparsable value is the default (never expire).
         */
        @JvmStatic
        fun storedHistoryTtlMs(settings: SharedPreferences): Long {
            val stored = Config.safeGetString(settings, PREF_HISTORY_DURATION, Defaults.CLIPBOARD_HISTORY_DURATION)
            return ttlMsForDurationMinutes(stored.trim().toIntOrNull() ?: Defaults.CLIPBOARD_HISTORY_DURATION_FALLBACK)
        }

        /** The expiry timestamp for a row stored at [now] with [ttlMs] to live: [Long.MAX_VALUE]
         *  for never expire, and saturating rather than overflowing for a huge finite TTL. */
        @JvmStatic
        fun expiryAt(ttlMs: Long, now: Long): Long =
            if (ttlMs == Long.MAX_VALUE || ttlMs > Long.MAX_VALUE - now) Long.MAX_VALUE else now + ttlMs

        // Process-lifetime singleton. The service's own constructor stores only
        // ctx.applicationContext (see `_context`), so this never leaks a shorter-lived context.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var _service: ClipboardHistoryService? = null

        // Deprecated snake_case aliases for Java compatibility
        @Deprecated("Use on_startup", ReplaceWith("on_startup(ctx, cb)"))
        @JvmStatic
        fun onStartup(ctx: Context, cb: ClipboardPasteCallback) = on_startup(ctx, cb)

        @Deprecated("Use on_shutdown", ReplaceWith("on_shutdown()"))
        @JvmStatic
        fun onShutdown() = on_shutdown()

        @Deprecated("Use get_service", ReplaceWith("get_service(ctx)"))
        @JvmStatic
        fun getService(ctx: Context) = get_service(ctx)

        @Deprecated("Use set_history_enabled", ReplaceWith("set_history_enabled(e)"))
        @JvmStatic
        fun setHistoryEnabled(e: Boolean) = set_history_enabled(e)
    }
}

/**
 * Delete [clip] from [tab]'s own table only — what a row's delete does on that tab (the
 * edit-mode / media delete button and GH #175(2) swipe-to-delete). Pinned and Todos are
 * independent COPY tables, so the same text elsewhere stays; each path removes the media
 * file once no table references it, and notifies the listener.
 *
 * An extension rather than a member on purpose: it is pure dispatch onto the three per-tab
 * members, and as a static call it still reaches them on a mocked service, so tests keep
 * verifying the real per-tab delete instead of a stubbed wrapper.
 */
/**
 * Is the row a pending swipe-delete hid still the one swiped? Only History rows carry a version
 * (their timestamp, bumped by a re-copy that de-duplicates into the same row); Pinned and Todos
 * have no re-copy path, so they always count as unchanged. A row already gone counts as unchanged
 * (the delete is then a no-op). Review 2026-11-14 M26.
 */
fun ClipboardHistoryService.isPendingRowUnchanged(p: tribixbite.cleverkeys.clipboard.ClipboardPendingDeletion.Pending): Boolean {
    if (p.tab != ClipboardTab.HISTORY || p.version == null) return true
    // By id when known: a same-content row of the other kind (an image named like the text)
    // must not stand in for the swiped one.
    val now = (if (p.rowId > 0) historyRowTimestamp(p.rowId) else historyEntryTimestamp(p.content)) ?: return true
    return now == p.version
}

fun ClipboardHistoryService.removeFromTab(tab: ClipboardTab, clip: String, rowId: Long = 0) {
    // A known row id deletes exactly that row; 0 (no id) falls back to the content-keyed
    // members, which delete rows of one kind only (ClipboardDatabase.removeEntryByContent).
    if (rowId > 0) {
        removeRowById(tab, rowId)
        return
    }
    when (tab) {
        ClipboardTab.HISTORY -> removeHistoryEntry(clip)
        ClipboardTab.PINNED -> unpinEntry(clip)
        ClipboardTab.TODOS -> removeFromTodo(clip)
    }
}
