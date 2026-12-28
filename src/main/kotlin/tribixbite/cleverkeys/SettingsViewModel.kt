package tribixbite.cleverkeys

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import tribixbite.cleverkeys.ml.SwipeMLData
import tribixbite.cleverkeys.ml.SwipeMLDataStore

/**
 * Holds transient UI state for [SettingsActivity] across configuration changes (rotation, fold).
 *
 * **Why a ViewModel?**
 * Android destroys and recreates the Activity on every configuration change.  Compose
 * `mutableStateOf` fields declared directly on an Activity are torn down with it, so
 * any in-progress UI state — section expansion, open dialogs, search query, data-viewer
 * paging — is silently reset to its default on rotation.  A ViewModel survives the
 * Activity recreation cycle, giving the user a seamless experience.
 *
 * **Scope: what's here vs what stays on the Activity**
 * Only *transient* state lives here: values produced by user interaction that have no
 * natural re-derivation after recreation.  Specifically:
 *  - Section/panel expansion flags (19 vars) — collapse/expand is a pure UI gesture.
 *  - Settings search query + highlighted-setting pulse (2 vars).
 *  - Dialog and viewer visibility flags (9 vars) and the pending plaintext-export choice (1 var).
 *  - Collected-data viewer paging/content, refresh counter and perf-stats summary (7 vars).
 *  - Import-in-progress status strings for GIF packs and language packs (3 vars).
 *  - Test-keyboard panel state (2 vars).
 *
 * **What intentionally stays on the Activity:**
 *  - 139 prefs-backed vars — [SettingsPersistence.loadCurrentSettings] re-reads them
 *    from SharedPreferences in every `onCreate`, so they already survive rotation.
 *  - 4 recomputed-on-create vars (`installedGifPacks`, `gifStorageUsed`,
 *    `installedLanguagePacks`, `clipboardCustomRulesStatus`) — refreshed by helper
 *    functions called from `loadCurrentSettings`.
 *  - The [BackupRestoreViewModel] handles import-preview plan state separately (predates
 *    this ViewModel and is kept distinct to avoid merge churn).
 */
class SettingsViewModel : ViewModel() {

    // ── Section / panel expansion flags ──────────────────────────────────────

    var wordPredictionAdvancedExpanded by mutableStateOf(false)
    /** Activities section at top, expanded by default. */
    var activitiesSectionExpanded by mutableStateOf(true)
    var multiLangSectionExpanded by mutableStateOf(false)
    var privacySectionExpanded by mutableStateOf(false)
    /** Collapsed by default — Activities is primary entry point. */
    var swipeTypingSectionExpanded by mutableStateOf(false)
    /** No longer default-expanded since Theme moved to Activities. */
    var appearanceSectionExpanded by mutableStateOf(false)
    var swipeTrailSectionExpanded by mutableStateOf(false)
    var inputSectionExpanded by mutableStateOf(false)
    var swipeCorrectionsSectionExpanded by mutableStateOf(false)
    var gestureTuningSectionExpanded by mutableStateOf(false)
    var accessibilitySectionExpanded by mutableStateOf(false)
    var clipboardSectionExpanded by mutableStateOf(false)
    var gifSectionExpanded by mutableStateOf(false)
    var backupRestoreSectionExpanded by mutableStateOf(false)
    var advancedSectionExpanded by mutableStateOf(false)
    var infoSectionExpanded by mutableStateOf(false)
    var helpSectionExpanded by mutableStateOf(false)
    var voiceSectionExpanded by mutableStateOf(false)

    // ── Test keyboard panel (#1134) ───────────────────────────────────────────

    var testKeyboardExpanded by mutableStateOf(false)
    var testKeyboardText by mutableStateOf("")

    // ── Settings search ───────────────────────────────────────────────────────

    var settingsSearchQuery by mutableStateOf("")
    /** Highlighted setting ID for pulse animation after scroll-to. */
    var highlightedSettingId by mutableStateOf<String?>(null)

    // ── Dialog / viewer visibility ────────────────────────────────────────────

    var showCollectedDataViewer by mutableStateOf(false)
    var showPerfStatsViewer by mutableStateOf(false)
    var showGifRemoveAllDialog by mutableStateOf(false)
    var showGifRemovePackDialog by mutableStateOf<String?>(null)
    var showLanguagePackDialog by mutableStateOf(false)
    /** "Delete collected swipe data?" and "Reset all settings?" (platform dialogs until L-28). */
    var showDeleteCollectedDataDialog by mutableStateOf(false)
    var showResetAllSettingsDialog by mutableStateOf(false)
    /** The voice pack whose removal is being confirmed, while its dialog shows. */
    var showVoiceRemovePackDialog by mutableStateOf<PendingVoicePackRemoval?>(null)
    /** The "Android will not ask again" explanation after a microphone request was refused without a prompt. */
    var voiceBlockedDialogShown by mutableStateOf(false)

    /**
     * Stage B: the NEXT export writes a PLAINTEXT file (the "Export unencrypted…" opt-out), see
     * `SettingsActivity.consumePlaintextOptOut`. Set before the file picker opens and read when it
     * returns, so it must outlive a rotation in between (M-50: the export came back encrypted).
     */
    var pendingPlaintextExport by mutableStateOf(false)

    /**
     * The GIF "replace installed pack?" prompt, shown while non-null. DATA, not a dialog or a
     * callback: this VM outlives the activity across a rotation, and the Settings content (not
     * the collapsible GIF section) renders it, so the prompt survives both; the live activity
     * turns a confirm into `performGifPackImport(uri, replaceExisting = true)`.
     */
    var pendingGifReplace by mutableStateOf<PendingGifReplace?>(null)

    /** The "still pictures only, import anyway?" prompt; data here like [pendingGifReplace]. */
    var pendingGifPreviewImport by mutableStateOf<PendingGifPreviewImport?>(null)

    /**
     * The "import this pack?" prompt for a ZIP from another app; data here like [pendingGifReplace].
     * It owns the private copy of that ZIP until the user agrees to the import.
     */
    internal var pendingExternalPackImport by mutableStateOf<PendingExternalPackImport?>(null)
        private set

    /** Ask about [pending]. A pack still being asked about is dropped: the newer share counts. */
    internal fun offerExternalPackImport(pending: PendingExternalPackImport) {
        dismissExternalPackImport()
        pendingExternalPackImport = pending
    }

    /** The user said no, or can no longer answer. */
    fun dismissExternalPackImport() {
        pendingExternalPackImport?.staged?.close()
        pendingExternalPackImport = null
    }

    /**
     * The user said yes to [shown]: true when that is still the pack asked about, and the caller
     * then owns its copy. False for a second tap, or when another share took its place meanwhile.
     */
    internal fun takeExternalPackImport(shown: PendingExternalPackImport): Boolean {
        if (pendingExternalPackImport !== shown) return false
        pendingExternalPackImport = null
        return true
    }

    /** Settings was left for good (not a rotation). */
    override fun onCleared() = dismissExternalPackImport()

    // ── Collected-data viewer paging and content ──────────────────────────────

    var collectedDataList by mutableStateOf<List<SwipeMLData>>(emptyList())
    var collectedDataStats by mutableStateOf<SwipeMLDataStore.DataStatistics?>(null)
    var collectedDataSearchQuery by mutableStateOf("")
    var collectedDataCurrentPage by mutableIntStateOf(0)
    var collectedDataTotalCount by mutableIntStateOf(0)
    /** Bumped after the store was emptied, so Privacy reads its totals again. */
    var collectedRefreshKey by mutableIntStateOf(0)

    // ── Performance stats viewer ──────────────────────────────────────────────

    var perfStatsSummary by mutableStateOf("")

    // ── Import-in-progress status (GIF / language pack) ──────────────────────

    var gifImportInProgress by mutableStateOf(false)
    // ARC-075: typed, so the settings section branches on the variant instead of matching
    // English message text (`startsWith("Error")`).
    var gifImportStatus by
        mutableStateOf<tribixbite.cleverkeys.ui.settings.io.GifImportStatus?>(null)
    // Typed like gifImportStatus: the variant, not the message text, picks the colour.
    var languagePackImportStatus by
        mutableStateOf<tribixbite.cleverkeys.ui.settings.io.LanguagePackImportStatus?>(null)
}

/** An installed voice pack ([id], shown as [name]) the user asked to remove. */
data class PendingVoicePackRemoval(val id: String, val name: String)

/** A GIF pack import that found [packId] ([name]) already installed: [uri] is the file to replace it with. */
data class PendingGifReplace(val uri: Uri, val packId: String, val name: String)

/**
 * Picked GIF packs that hold only still previews ([names], from [uris]), waiting for the user's
 * yes. [earlier] is what the same import reported for the other files picked with them.
 */
data class PendingGifPreviewImport(
    val uris: List<Uri>,
    val names: List<String>,
    val earlier: List<tribixbite.cleverkeys.ui.settings.io.GifImportStatus> = emptyList(),
)

/**
 * A pack ZIP another app handed to Settings, waiting for the user's yes: [staged], the private copy
 * the import will read, the [kind], [id] and [name] its manifest claims, and [replacesName], the
 * installed pack it would replace (null when it is new). [previewOnly]: the import found that none
 * of its GIFs can be sent, and asks again saying so.
 */
internal data class PendingExternalPackImport(
    val staged: tribixbite.cleverkeys.ui.settings.io.StagedPackFile,
    val kind: tribixbite.cleverkeys.ui.settings.io.PackArchiveKind,
    val id: String,
    val name: String,
    val replacesName: String?,
    val previewOnly: Boolean = false,
)
