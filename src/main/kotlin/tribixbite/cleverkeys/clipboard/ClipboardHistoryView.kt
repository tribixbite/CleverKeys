package tribixbite.cleverkeys

import android.app.AlertDialog
import android.content.ClipData
// NOTE: android.content.ClipboardManager is imported with alias to avoid shadowing by
// tribixbite.cleverkeys.ClipboardManager (same-package takes priority in Kotlin resolution).
import android.content.ClipboardManager as SystemClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AttributeSet
import android.util.LruCache
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tribixbite.cleverkeys.clipboard.ClipboardBulkPlans
import tribixbite.cleverkeys.clipboard.ClipboardPaneFilters
import tribixbite.cleverkeys.clipboard.ClipboardCleanResult
import tribixbite.cleverkeys.clipboard.ClipboardCopyResult
import tribixbite.cleverkeys.clipboard.ClipboardPendingDeletion
import tribixbite.cleverkeys.clipboard.ClipboardEditCaret
import tribixbite.cleverkeys.clipboard.ClipboardEditDraft
import tribixbite.cleverkeys.clipboard.ClipboardEditField
import tribixbite.cleverkeys.clipboard.PrivateTextGuard
import tribixbite.cleverkeys.clipboard.ClipboardEditLineJump
import tribixbite.cleverkeys.clipboard.ClipboardEditPages
import tribixbite.cleverkeys.clipboard.ClipboardPreviewPolicy
import tribixbite.cleverkeys.clipboard.ClipboardReorderPolicy
import tribixbite.cleverkeys.clipboard.ClipboardSwipePolicy
import tribixbite.cleverkeys.clipboard.ClipboardSwipeTracker
import tribixbite.cleverkeys.clipboard.ClipboardProvenance
import tribixbite.cleverkeys.clipboard.ClipboardSelection
import tribixbite.cleverkeys.clipboard.ClipboardSelectionHolder
import java.util.regex.PatternSyntaxException

/**
 * Clipboard tab types for the unified clipboard view.
 */
enum class ClipboardTab {
    HISTORY,  // Recent clipboard history (default)
    PINNED,   // Pinned items
    TODOS     // To-do items
}

class ClipboardHistoryView(ctx: Context, attrs: AttributeSet?) : NonScrollListView(ctx, attrs),
    ClipboardHistoryService.OnClipboardHistoryChange {

    private var history: List<ClipboardEntry> = emptyList()
    private var filteredHistory: List<ClipboardEntry> = emptyList()
    private var paginatedHistory: List<ClipboardEntry> = emptyList()
    private var searchFilter = ""
    private var regexMode = false
    private var searchRegexError = false
    private val service: ClipboardHistoryService?
    private val clipboardAdapter: ClipboardEntriesAdapter

    // Current tab mode
    private var currentTab = ClipboardTab.HISTORY

    // Callback for visual feedback when an item is added to another tab (pulse animation).
    // Second param: pulse count (1 = success, 3 = duplicate/already exists)
    var onItemAddedToTab: ((ClipboardTab, Int) -> Unit)? = null

    // #130: runtime theme colors (custom_/decorative_ themes), pushed by ClipboardManager
    // when it paints the pane chrome. Entry rows are adapter-inflated under the base XML
    // style, whose ?attr/color* values are wrong for runtime themes — getView overrides
    // row colors from here. Null for XML-style themes (the rows' own ?attr resolution is
    // already correct) and nulls again when the pane is re-inflated after a theme change.
    var runtimeColors: ClipboardPaneThemePolicy.RuntimeColors? = null

    // Track expanded state: row id -> isExpanded (survives reorder/delete), by [expandedKey].
    // Not the timestamp, which rows of one import can share, nor the content string, which would
    // keep large clipboard entries in memory just for expand/collapse tracking.
    private val expandedStates = mutableMapOf<Long, Boolean>()

    /** [entry]'s key in [expandedStates]; an entry without a row id (none the pane shows) by its time. */
    private fun expandedKey(entry: ClipboardEntry): Long = if (entry.rowId > 0) entry.rowId else entry.timestamp

    // LRU cache for decoded media thumbnails. Keyed by the media file ([mediaKey]).
    // 80×80 ARGB_8888 = ~25KB per bitmap. 30 entries ≈ 750KB — well within limits.
    // Avoids re-decoding BitmapFactory.decodeByteArray on every getView() scroll.
    private val thumbnailCache = object : LruCache<String, Bitmap>(30) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1  // count-based, not byte-based
    }

    /** What [entry]'s cached picture depends on: its file, or its row when it names none. */
    private fun mediaKey(entry: ClipboardEntry): String = entry.mediaPath ?: "row ${expandedKey(entry)}"

    // D-6: memo for the play badge's animation check, keyed by the media file. The real
    // detector (ClipboardMediaManager.isAnimated) reads ~30 header bytes per file — cheap,
    // but getView runs per scroll frame, so resolve once per file ([bindPlayBadge]). Cleared with the
    // thumbnail cache on tab switch.
    private val animatedCache = mutableMapOf<String, Boolean>()

    // #156 / ARC-011: memo for PackageManager label lookups behind the provenance line.
    // getView() runs per scroll frame, and getApplicationInfo() is a binder round-trip; the
    // distinct source-package set is tiny (apps the user privately copies from), so an
    // unbounded map is bounded in practice. A null VALUE is a cached "not installed" — hence
    // containsKey rather than getOrPut, which would re-query on every frame for that case.
    private val appLabelCache = mutableMapOf<String, String?>()

    /**
     * Resolve a package name to its user-visible app label, or `null` when the app is not
     * installed (the caller then shows the raw package name so attribution survives uninstall).
     *
     * API 30+ package-visibility filtering makes `NameNotFoundException` also mean "installed but
     * not visible to us". We deliberately do NOT widen the manifest `<queries>` (let alone request
     * QUERY_ALL_PACKAGES) to close that: a keyboard enumerating installed apps to prettify a label
     * is a worse trade than the raw-package fallback, and the two packages that actually reach
     * this path are ones the platform already makes visible — the app that launched our
     * PROCESS_TEXT activity (entry point B) and the app whose editor the IME is bound to
     * (entry point A). Either way the entry stays attributable, which is what design §6.3 needs.
     */
    private fun resolveAppLabel(pkg: String): String? {
        if (appLabelCache.containsKey(pkg)) return appLabelCache[pkg]
        val label = try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
        appLabelCache[pkg] = label
        return label
    }

    /**
     * The provenance text for [entry], or `null` when the row has no provenance to show
     * (pre-V5 rows and ordinary OS-clipboard captures carry a null `source_package`).
     */
    private fun provenanceText(entry: ClipboardEntry): String? {
        val label = ClipboardProvenance.label(
            sourcePackage = entry.sourcePackage,
            directLaunchLabel = context.getString(R.string.clipboard_provenance_direct_launch),
            resolveAppLabel = ::resolveAppLabel,
        ) ?: return null
        return context.getString(R.string.clipboard_provenance_via, label)
    }

    // Date filter state
    private var dateFilterEnabled = false
    private var dateFilterBefore = false // true = before date, false = after date
    private var dateFilterTimestamp = 0L

    // Tag filter — entry must have at least one (OR) or all (AND) selected tags. Empty = show all.
    private var tagFilterSelected: Set<String> = emptySet()
    private var tagFilterMatchAll = false  // false=OR (any tag), true=AND (all tags)

    /**
     * Each tab's own tag filter (selected tags, AND mode), kept when the user leaves the tab and
     * given back when they return (maintainer 2026-11-30: a filter stays until the user clears
     * it). The tab shown now holds its live value in [tagFilterSelected] / [tagFilterMatchAll].
     * Created on first use: Objenesis-built test views skip field initializers.
     */
    private var tagFiltersByTabField: MutableMap<ClipboardTab, Pair<Set<String>, Boolean>>? = null
    private val tagFiltersByTab: MutableMap<ClipboardTab, Pair<Set<String>, Boolean>>
        get() = tagFiltersByTabField ?: HashMap<ClipboardTab, Pair<Set<String>, Boolean>>().also { tagFiltersByTabField = it }

    // Todo status filter — entry status must be in enabled set. Defaults: active only.
    private var statusFilterActive = true
    private var statusFilterPlanned = false
    private var statusFilterCompleted = false

    // #156 Private-only filter — when true, only entries with isPrivate (🔒) are shown.
    // Available on all three tabs (COPY semantics propagate is_private to pinned/todo entries).
    // Like the date filter, it persists across tab switches (private entries can live on any tab);
    // it is only reset via clearAllFilters().
    private var privateOnlyFilter = false

    private var sizeMinimum = 0L
    private var sizeMaximum: Long? = null
    private var dataReady = false
    var onResultsChanged: (() -> Unit)? = null

    /** Current inclusive payload-size bounds; kept across tabs, reset by Clear filters. */
    fun getSizeFilter(): Pair<Long, Long?> = sizeMinimum to sizeMaximum

    fun setSizeFilter(minimum: Long, maximum: Long?) {
        require(minimum >= 0 && (maximum == null || maximum >= minimum))
        sizeMinimum = minimum
        sizeMaximum = maximum
        applyFilter()
    }

    fun isResultsReady(): Boolean = dataReady && !bulkRunning
    fun resultSummary(): Pair<Int, Long> = filteredHistory.size to filteredHistory.sumOf { it.sizeBytes }

    // ─── Persistent selection (2026-10-07) ───
    // The selection lives in a ClipboardSelectionHolder owned by the service-scoped
    // ClipboardManager, which attaches it to every newly inflated view: it survives search,
    // filter and page changes, view/pane recreation (theme change, rotation, keyboard hide,
    // field and app switches) and ends ONLY on Deselect all/Exit selection or a completed bulk
    // action. Scoped to one tab (row ids are per table). Holds row ids and versions only.
    // Nullable + lazily created so Objenesis-built test views and a standalone view still work.
    private var holder: ClipboardSelectionHolder? = null
    private val selectionHolder: ClipboardSelectionHolder
        get() = holder ?: ClipboardSelectionHolder().also { holder = it }
    private val selection: ClipboardSelection? get() = holder?.selection
    private val holderObserver: () -> Unit = {
        selectionChanged()
        loadDataAsync()
    }

    /** A confirmed bulk action (delete, copy, merge, clean) is executing on the holder. */
    private val bulkRunning: Boolean get() = holder?.running == true

    /**
     * Share the service-scoped selection [newHolder]. Called by ClipboardManager right after
     * inflating the pane, so a recreated view comes back in selection mode with the same rows.
     */
    fun attachSelectionHolder(newHolder: ClipboardSelectionHolder) {
        if (holder === newHolder) return
        holder?.let { if (it.observer === holderObserver) it.observer = null }
        holder = newHolder
        if (viewScope != null) newHolder.observer = holderObserver  // attached to a window
        selectionChanged()
    }

    /** Tab the active selection belongs to, or null when not selecting. */
    fun selectionTab(): ClipboardTab? = selection?.tab

    /** Whether selection mode is active. */
    fun isSelecting(): Boolean = selection != null

    /** Number of selected rows in the current tab (0 outside selection mode). */
    fun selectedCount(): Int = selection?.size ?: 0

    /** Whether [entry] is selected in its current version. */
    fun isEntrySelected(entry: ClipboardEntry): Boolean = selection?.isSelected(entry) == true

    /**
     * Enter selection mode for the current tab. Refused while an entry is being edited or a
     * bulk action runs. Expanded rows collapse: selection rows show a checkbox, not actions.
     */
    fun startSelection(): Boolean {
        if (isEditing() || bulkRunning) return false
        commitPendingDeletion(ClipboardPendingDeletion.CommitReason.SELECTION)
        if (selection?.tab != currentTab) {
            selectionHolder.start(currentTab)
            expandedStates.clear()
            selectionChanged()
        }
        return true
    }

    /** Leave selection mode, forgetting every selected row. No-op when not selecting. */
    fun endSelection() {
        if (selection == null) return
        selectionHolder.end()
        selectionChanged()
    }

    /** Toggle one row by identity (never by list position, which reloads can shift). */
    fun toggleSelection(entry: ClipboardEntry) {
        val current = selection ?: return
        if (bulkRunning) return
        current.toggle(entry)
        selectionChanged()
    }

    /**
     * Add every row matching the current search and filters, on ALL pages. Returns the number
     * newly selected; 0 while results are still loading or a bulk action runs, because the
     * matching list would not yet describe what the user sees.
     */
    fun selectAllMatching(): Int {
        val current = selection ?: return 0
        if (!dataReady || bulkRunning) return 0
        val added = current.selectAll(filteredHistory)
        selectionChanged()
        return added
    }

    /** Remove every row matching the current search and filters (all pages) from the selection. */
    fun deselectAllMatching(): Int {
        val current = selection ?: return 0
        if (bulkRunning) return 0
        val removed = current.deselectAll(filteredHistory)
        selectionChanged()
        return removed
    }

    /** Deselect everything, including rows the current search or filters hide. */
    fun clearSelection() {
        val current = selection ?: return
        if (bulkRunning) return
        current.clear()
        selectionChanged()
    }

    /** How much of the current matching list (all pages) is selected. */
    fun matchingCoverage(): ClipboardSelection.Coverage =
        selection?.coverage(filteredHistory) ?: ClipboardSelection.Coverage.NONE

    /**
     * The confirmation scope for every bulk action: the selected rows of the tab's complete
     * loaded data that are unchanged since selection, regardless of the current search, filters
     * or page. Null while loading, editing, running or when nothing selected still exists.
     */
    fun selectionSnapshot(): ClipboardDeleteSnapshot? {
        val current = selection ?: return null
        if (!dataReady || bulkRunning || isEditing() || current.tab != currentTab) return null
        return current.resolve(history).takeIf { it.entries.isNotEmpty() }
    }

    private fun selectionChanged() {
        clipboardAdapter.notifyDataSetChanged()
        onResultsChanged?.invoke()
    }

    /**
     * Run a confirmed bulk action on the holder: the work starts on IO at once and is not tied
     * to this view, so a keyboard hide or pane teardown right after confirming can neither
     * cancel it nor lose its result. Success ends selection mode; a failure keeps it.
     */
    private fun <T> runBulk(work: () -> Result<T>, completed: (Result<T>) -> Unit) {
        if (bulkRunning || isEditing()) return
        commitPendingDeletion(ClipboardPendingDeletion.CommitReason.BULK_ACTION)
        if (selectionHolder.runConfirmed(work, completed)) onResultsChanged?.invoke()
    }

    private fun unavailable(): Result<Nothing> = Result.failure(IllegalStateException("Clipboard unavailable"))

    /** Delete the frozen [snapshot] by row identity in one transaction. */
    fun deleteSnapshot(snapshot: ClipboardDeleteSnapshot, completed: (Result<Int>) -> Unit) {
        val svc = service
        runBulk({ svc?.deleteSnapshot(snapshot) ?: unavailable() }, completed)
    }

    /** Add to Pinned / Add to Todos: copy the frozen [snapshot] rows into [target]. */
    fun copySelectionTo(target: ClipboardTab, snapshot: ClipboardDeleteSnapshot, completed: (Result<ClipboardCopyResult>) -> Unit) {
        val svc = service
        runBulk({ svc?.copyEntriesTo(target, snapshot.entries) ?: unavailable() }, completed)
    }

    /** Merge: store the confirmed [plan] as one new History clipping. */
    fun mergeSelection(plan: ClipboardBulkPlans.MergePlan, completed: (Result<Unit>) -> Unit) {
        val svc = service
        runBulk({ svc?.addMergedClip(plan) ?: unavailable() }, completed)
    }

    /**
     * Put a merged clipping on the OS clipboard, so the system paste and a paste shortcut give
     * it too. A private merge goes through the same confirm-before-expose dialog as copying a
     * private row (#156); the capture of our own write only moves the stored copy to the top
     * (the history's duplicate rule), so nothing is stored twice.
     */
    fun placeMergedOnSystemClipboard(text: String, isPrivate: Boolean) {
        if (isPrivate) {
            confirmPrivateExposure(text)
        } else {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? SystemClipboardManager
            runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("CleverKeys", text)) }
                .onFailure { android.util.Log.w("ClipboardHistory", "Merged clip not copied: " + it.message) }
        }
    }

    /** Clean: apply the confirmed [plan]'s edits in place to [tab]'s rows. */
    fun cleanSelection(tab: ClipboardTab, plan: ClipboardBulkPlans.CleanPlan, completed: (Result<ClipboardCleanResult>) -> Unit) {
        val svc = service
        runBulk({ svc?.applyClean(tab, plan) ?: unavailable() }, completed)
    }

    // ─── Swipe to delete (GH #175 part 2, 2026-10-21) ───
    // A swiped row is hidden at once and deleted when the undo window ends or something changes
    // what the user is looking at. The pending row lives in the service-scoped ClipboardManager
    // (ClipboardPendingDeletion), which attaches it here like the selection holder; this view
    // only hides the row, commits it on its own triggers (tab switch, search/filter change,
    // selection, edit, bulk action) and renders the gesture. Nullable: Objenesis-built test
    // views and a standalone view have none, and then rows are deleted at once (no undo).
    private var pendingDeletion: ClipboardPendingDeletion? = null

    /** Share the manager's pending deletion. Called right after the pane is inflated. */
    fun attachPendingDeletion(newPending: ClipboardPendingDeletion) {
        pendingDeletion = newPending
    }

    /** Whether [entry] of the current tab is hidden by a pending deletion. */
    private fun isPendingDeletion(entry: ClipboardEntry): Boolean =
        pendingDeletion?.hides(currentTab, entry.content, entry.rowId) == true

    /** Delete the pending row now because of [reason]; a no-op when nothing is pending. */
    private fun commitPendingDeletion(reason: ClipboardPendingDeletion.CommitReason) {
        pendingDeletion?.commitNow(reason)
    }

    /**
     * Swipe-to-delete and the accessibility "Delete" action: hide [entry] from the current tab
     * and offer Undo, deleting it for real later (ClipboardPendingDeletion). Refused in
     * selection mode, during an edit and while a bulk action runs. Without an attached pending
     * deletion the row is deleted at once through the same path. Returns whether it was taken.
     */
    fun deferDelete(entry: ClipboardEntry): Boolean {
        if (!ClipboardSwipePolicy.deleteActionAllowed(
                selecting = selection != null,
                editing = isEditing(),
                // The tag panel replaces this list (content scroll GONE), so no row is reachable.
                tagMode = false,
                bulkRunning = bulkRunning,
            )
        ) return false
        val pending = pendingDeletion
        if (pending == null) {
            service?.removeFromTab(currentTab, entry.content, entry.rowId)
            expandedStates.remove(expandedKey(entry))
            loadDataAsync()
        } else {
            expandedStates.remove(expandedKey(entry))
            // Its timestamp is the row's version: a re-copy bumps it (review 2026-11-14 M26).
            pending.begin(currentTab, entry.content, version = entry.timestamp, rowId = entry.rowId)
        }
        return true
    }

    /**
     * The manager forwards every pending-deletion change here. Hidden or restored rows only
     * need a refilter (page and expand state kept). A committed row is also dropped from the
     * loaded rows at once, so it does not flash back before the reload the delete triggers.
     */
    fun onPendingDeletionChanged(change: ClipboardPendingDeletion.Change, pending: ClipboardPendingDeletion.Pending) {
        if (change == ClipboardPendingDeletion.Change.COMMITTED && pending.tab == currentTab) {
            history = history.filterNot { pending.matches(currentTab, it.content, it.rowId) }
        }
        applyFilter(resetView = false)
    }

    // ─── Reordering Pinned and To-dos rows (2026-10-27) ───
    // A drag handle on each row (drag it), and TalkBack's "Move up / Move down / Move to top"
    // custom actions. Both end in moveEntryTo: the service writes the midpoint between the
    // two VISIBLE neighbours (ClipboardReorderPolicy, ClipboardDatabase.moveEntry) and the list
    // shows the new order at once; the change notification's reload then confirms it.

    /** Invoked when the dimmed handle is touched while a search or filter pauses reordering. */
    var onReorderUnavailable: (() -> Unit)? = null

    /**
     * Shows a short message about the last action in the pane itself (its result line, a polite
     * live region). Not a Toast: Android 13+ does not show an input method's Toasts. Nor the
     * suggestion bar: the open pane takes the bar's place on screen.
     */
    var onPaneMessage: ((String) -> Unit)? = null

    /**
     * A search, date, size, private-only or tag filter is active. The status filter is not
     * counted: it is the To-dos default view and hidden statuses keep their order.
     */
    // The casts read the fields as nullable on purpose: getView asks on every row, and views
    // built by Objenesis in host tests skip property initializers, leaving these null.
    @Suppress("USELESS_CAST")
    private fun hasNonStatusFilter(): Boolean =
        (searchFilter as String?)?.isNotEmpty() == true || dateFilterEnabled || privateOnlyFilter ||
            (tagFilterSelected as Set<String>?)?.isNotEmpty() == true || sizeMinimum > 0 || sizeMaximum != null

    /** Whether rows show the drag handle and accept moves right now. */
    fun reorderAvailability(): ClipboardReorderPolicy.Availability {
        val hidden = ClipboardReorderPolicy.availability(
            isHistory = currentTab == ClipboardTab.HISTORY,
            selecting = selection != null,
            editing = isEditing(),
            bulkRunning = bulkRunning,
            filtered = false,
        ) == ClipboardReorderPolicy.Availability.HIDDEN
        if (hidden) return ClipboardReorderPolicy.Availability.HIDDEN
        return ClipboardReorderPolicy.availability(
            isHistory = false, selecting = false, editing = false, bulkRunning = false,
            filtered = hasNonStatusFilter(),
        )
    }

    /**
     * Move [entry] to [targetIndex] of the current results (all pages, in display order).
     * Refused unless reordering is AVAILABLE and the results are loaded; a drop where the row
     * already is writes nothing. On success the loaded rows are reordered at once.
     *
     * @return true when the service changed the order.
     */
    fun moveEntryTo(entry: ClipboardEntry, targetIndex: Int): Boolean {
        if (!dataReady || reorderAvailability() != ClipboardReorderPolicy.Availability.AVAILABLE) return false
        val visible = filteredHistory
        val (afterId, beforeId) = ClipboardReorderPolicy.neighbours(visible.map { it.rowId }, entry.rowId, targetIndex)
            ?: return false
        val after = afterId?.let { id -> visible.first { it.rowId == id } }
        val before = beforeId?.let { id -> visible.first { it.rowId == id } }
        if (service?.moveInTab(currentTab, entry, after, before) != true) {
            loadDataAsync()  // the view was stale (refused): show the database's order
            return false
        }
        // Same visible order as the database's write: between the neighbours, or past the end of
        // the whole table (hidden rows included) for an open end.
        val reordered = history.filterNot { it.rowId == entry.rowId }.toMutableList()
        val at = when {
            after != null && before != null -> reordered.indexOfFirst { it.rowId == after.rowId } + 1
            before == null -> reordered.size
            else -> 0
        }
        reordered.add(at, entry)
        history = reordered
        applyFilter(resetView = false)
        return true
    }

    /** TalkBack moves offered for [entry]'s row (none unless reordering is available). */
    fun moveActionsFor(entry: ClipboardEntry): List<ClipboardReorderPolicy.MoveAction> {
        if (reorderAvailability() != ClipboardReorderPolicy.Availability.AVAILABLE) return emptyList()
        val index = filteredHistory.indexOfFirst { it.rowId == entry.rowId }
        return ClipboardReorderPolicy.moveActions(index, filteredHistory.size)
    }

    /** Run one TalkBack move on [entry] and announce its new place. */
    fun performMoveAction(entry: ClipboardEntry, action: ClipboardReorderPolicy.MoveAction): Boolean {
        if (action !in moveActionsFor(entry)) return false
        val index = filteredHistory.indexOfFirst { it.rowId == entry.rowId }
        if (!moveEntryTo(entry, ClipboardReorderPolicy.targetIndex(action, index))) return false
        val now = filteredHistory.indexOfFirst { it.rowId == entry.rowId }
        announceForAccessibility(context.getString(R.string.clipboard_reorder_moved, now + 1, filteredHistory.size))
        return true
    }

    /**
     * Custom actions (action id, label resource) for an accessibility host: the row text
     * carries Delete (entry in the [R.id.clipboard_entry_delete] tag) and the moves (entry in
     * the [R.id.clipboard_entry_drag_handle] tag); the handle carries the moves only.
     */
    internal fun rowAccessibilityActions(host: View): List<Pair<Int, Int>> = buildList {
        if (host.getTag(R.id.clipboard_entry_delete) is ClipboardEntry) add(R.id.clipboard_entry_delete to R.string.common_delete)
        val movable = host.getTag(R.id.clipboard_entry_drag_handle) as? ClipboardEntry ?: return@buildList
        for (action in moveActionsFor(movable)) add(accessibilityIdFor(action) to moveLabelFor(action))
    }

    // Pagination state
    private var currentPage = 0
    private var onPaginationChangeListener: ((needsPagination: Boolean, currentPage: Int, totalPages: Int) -> Unit)? = null

    // ─── Inline edit state ───
    // Original content before editing — used as identity key to find entry across list rebuilds.
    // Non-null means edit mode is active. Replaces position-based tracking (Bug #2).
    private var editingOriginalContent: String? = null
    // In-progress text that the user is typing — preserved across view recreation (Bug #3).
    // Initialized to DB content on edit_entry(), updated by TextWatcher.
    private var editingInProgressText: String? = null
    // #156: whether the entry currently being edited is private (is_private). Set in edit_entry(),
    // cleared in cancelEdit(). Gates cutFromEditText() so cutting a private entry's selection can't
    // silently leak its plaintext to the OS clipboard — it routes through the same
    // confirm-before-expose dialog copyEntryToSystemClipboard uses.
    private var editingIsPrivate: Boolean = false
    // D-7: string resource of the current save_edit failure, rendered inline in the edit row
    // (Toasts are invisible in IME context — .claude/skills/ime-visual-feedback/SKILL.md). Non-null only while an
    // edit session is showing an error; cleared on text change, cancel, and successful save.
    private var editingErrorRes: Int? = null
    // Cursor position preserved across view recycling — updated after every text op
    private var editingCursorPosition: Int? = null
    // Reference to the active EditText widget for key routing (insertEditText/backspaceEditText)
    private var editingEditText: EditText? = null
    // TextWatcher reference — tracked to prevent accumulation on view recycling.
    // Removed from old EditText before adding to new one in getView().
    private var editingTextWatcher: android.text.TextWatcher? = null
    // Undo/redo for the edit session (Ctrl+Z / Ctrl+Y / the undo & redo keys). Our own history
    // because every routed edit is a setText(), which wipes the platform's (InlineEditHistory).
    // Exists only while a session is active (created in edit_entry, dropped in cancelEdit); a
    // suspended session (ClipboardEditDraft, pane closed) keeps it in memory only, never on disk,
    // so a private entry's text never outlives its edit and no memory is held between sessions.
    private var editingHistory: InlineEditHistory? = null
    // Identifies the edit session for swipe ownership (InlineSwipeSession): a word swiped in
    // one session is never rewritten in a later one that happens to hold the same text.
    // A page change starts a new one too (the field then holds other text).
    private var editingSession = 0L
    // Paged editing (todo 22, 2026-10-26): non-null while editing an entry too long to edit
    // whole. The field (and editingInProgressText) then hold only the current page; the
    // session keeps the working copy with the other pages' edits. Save splices the page in
    // and writes the full text once. Null for entries that fit one page (unchanged editor).
    private var editingPages: ClipboardEditPages.Session? = null
    // TalkBack labels for the pager buttons' long-press (first / last page). Created on first
    // paged bind; Objenesis-built test views inject their own (the stub constructor throws).
    private var pageFirstDelegate: View.AccessibilityDelegate? = null
    private var pageLastDelegate: View.AccessibilityDelegate? = null
    // Row id of the entry being edited (0 = none, or a row without one). The edited row is found
    // by it first, so a draft resumed onto a row whose text changed meanwhile still binds there.
    private var editingRowId: Long = 0
    // Persistent edits (maintainer 2026-11-29): a suspended edit handed back by ClipboardManager
    // when the pane reopens, resumed once a load of its tab lands ([tryResumeDraft]).
    private var pendingDraft: ClipboardEditDraft? = null
    // The selection a resumed draft had, applied once to the live (attached) field: a re-bind
    // only restores the caret ([editingCursorPosition]), which is what every other bind wants.
    private var pendingEditSelection: Pair<Int, Int>? = null

    // Dynamic lookup for the editing EditText — resilient to stale references from
    // ListView scrap view measurement passes. When Enter inserts a newline, the EditText
    // height changes → ListView.measureHeightOfChildren() calls getView() with a SCRAP
    // view → if that scrap steals editingEditText, all subsequent key routing goes to an
    // invisible detached view. This property detects stale references via windowToken
    // (null = detached) and falls back to scanning live children for the visible EditText.
    private val activeEditingEditText: EditText?
        get() {
            // Not in edit mode — no searching needed, avoid unnecessary child iteration
            if (!isEditing()) return null

            // Fast path: current reference is still attached, visible, and valid.
            // CRITICAL: Must check visibility == VISIBLE, not just windowToken.
            // When loadDataAsync() completes during edit mode, notifyDataSetChanged()
            // redistributes scrap views. The cached editField may get recycled to a
            // different list position (visibility=GONE) while a NEW editField becomes
            // the visible edit widget. Without the visibility check, setText() goes to
            // the invisible recycled view — user sees nothing.
            // The window token alone cannot tell: ListView takes recycled rows out with
            // detachViewFromParent, which keeps it, so a detached copy of the editor still
            // looked live. Typed text then went into that copy (and was saved) while the editor
            // on screen never changed (To-dos tab, Saga 2026-10-25). Require the row to be in
            // this list now.
            editingEditText?.let { et ->
                if (et.visibility == VISIBLE && et.windowToken != null && isInThisList(et)) return et
            }
            // Slow path: reference is stale, recycled, or detached. Search live children.
            for (i in 0 until childCount) {
                val child = getChildAt(i) ?: continue
                val et = child.findViewById<EditText>(R.id.clipboard_entry_edit_field)
                if (et != null && et.visibility == VISIBLE && et.windowToken != null) {
                    editingEditText = et
                    return et
                }
            }
            // No attached editing view found — return cached reference (callers null-check)
            return editingEditText
        }

    /** True while [view] sits in a row that is a child of this list (not a detached recycled row). */
    private fun isInThisList(view: View): Boolean {
        var parent = view.parent
        while (parent != null) {
            if (parent === this) return true
            parent = parent.parent
        }
        return false
    }

    // Callbacks for edit mode transitions — used by ClipboardManager to lock/unlock UI controls
    var onEditModeEntered: (() -> Unit)? = null
    var onEditModeExited: (() -> Unit)? = null
    // The edit is live and its field owns typing (a new edit or a resumed draft). Called AFTER the
    // edit state is set, unlike onEditModeEntered: r39, the "inline field opened" report ran from
    // onEditModeEntered while isEditing() was still false, so the app's auto-capitalisation Shift
    // (Chrome's empty textarea) stayed latched and `one` + `x` typed `oneX`.
    var onEditFieldOwnsTyping: (() -> Unit)? = null
    // The edit session ENDED (Save, Cancel, its row deleted, or a resumed draft whose row is
    // gone): ClipboardManager forgets the suspended draft. Not invoked by [suspendEdit].
    var onEditDraftEnded: (() -> Unit)? = null

    // ─── Tag panel callback ───
    // Invoked when user taps tags button — ClipboardManager shows inline tag panel
    var onTagPanelRequested: ((entry: ClipboardEntry, tab: ClipboardTab) -> Unit)? = null

    // Coroutine scope tied to window attach/detach lifecycle (IME has no ViewLifecycleOwner)
    private var viewScope: CoroutineScope? = null
    // Current async load job — cancelled on new load to prevent stale data
    private var loadJob: Job? = null

    companion object {
        const val ITEMS_PER_PAGE = 100

        /**
         * Alpha of another row's edit pencil while an edit (or a resumed draft) is active: the
         * dim `ClipboardManager.setEditModeLockUI` gives the tabs and the search box.
         */
        const val EDIT_LOCKED_ALPHA = 0.3f

        /**
         * Keeps a vertical drag inside a scrollable edit field away from the pane's ScrollView.
         * The paged field is capped to the pane ([fitEditFieldHeight]); without this the pane
         * intercepted the drag, scrolled the pager and Save / Cancel out of sight and the field's
         * text never moved (Saga landscape, 2026-10-27). Returns false: the field still handles
         * the event (caret, selection, its own scrolling). A companion object, so Objenesis-built
         * test views share it and recycled rows allocate nothing.
         */
        private object EditFieldScrollTouch : View.OnTouchListener {
            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val action = event.actionMasked
                if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) &&
                    (v.canScrollVertically(1) || v.canScrollVertically(-1))
                ) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                return false
            }
        }

        /** Characters of a clipping named in its selection checkbox's accessible label. */
        private const val SELECTION_LABEL_CHARS = 80

        /** Alpha of the label-colour tint behind a selected row (0x33 ≈ 20%). */
        private const val SELECTED_ROW_ALPHA = 0x33

        /** VelocityTracker units: pixels per second. */
        private const val VELOCITY_UNITS_PER_SECOND = 1000

        /** Duration of the spring-back of a swipe that did not commit. */
        private const val SPRING_BACK_MS = 150L

        /** #130: every clipboardEntryButton in clipboard_history_entry.xml (tinted via colorLabel). */
        private val ENTRY_BUTTON_IDS = intArrayOf(
            R.id.clipboard_entry_expand, R.id.clipboard_entry_edit, R.id.clipboard_entry_paste,
            R.id.clipboard_entry_addpin, R.id.clipboard_entry_unpin, R.id.clipboard_entry_addtodo,
            R.id.clipboard_entry_done, R.id.clipboard_entry_status, R.id.clipboard_entry_tags,
            R.id.clipboard_entry_save, R.id.clipboard_entry_cancel, R.id.clipboard_entry_delete,
            R.id.clipboard_entry_edit_page_prev, R.id.clipboard_entry_edit_page_next,
            R.id.clipboard_entry_drag_handle,
        )

        /** clipboard_history_entry.xml's android:maxLines for the edit field (single-page edits). */
        private const val EDIT_FIELD_MAX_LINES = 50

        /** Pager row: 32dp buttons + 4dp top margin (clipboard_history_entry.xml). */
        private const val PAGER_ROW_DP = 36

        /**
         * The edit field's top margin from the `clipboardEntry` style (styles.xml), used only
         * when the field carries no [ViewGroup.MarginLayoutParams] to read it from.
         */
        private const val EDIT_FIELD_TOP_MARGIN_DP = 14

        /** Opacity of the drag handle while a search or filter pauses reordering. */
        const val REORDER_HANDLE_DIMMED_ALPHA = 0.3f

        /** Extra width (dp) on each side of the 24dp handle icon that still starts a drag. */
        private const val REORDER_HANDLE_SLOP_DP = 10

        /** Height (dp) of the bands at the top and bottom of the pane that auto-scroll a drag. */
        private const val REORDER_EDGE_DP = 40

        /** Fastest auto-scroll (dp per frame), reached with the finger at the pane's edge. */
        private const val REORDER_MAX_SCROLL_DP = 12

        /** Elevation (dp) of the dragged row, so it draws above the rows it passes. */
        private const val REORDER_DRAG_ELEVATION_DP = 8

        /** Thickness (dp) of the drop-position line. */
        private const val REORDER_DROP_LINE_DP = 3

        /** The TalkBack move behind an accessibility action id, or null for any other id. */
        fun moveActionForId(id: Int): ClipboardReorderPolicy.MoveAction? = when (id) {
            R.id.clipboard_entry_move_up -> ClipboardReorderPolicy.MoveAction.UP
            R.id.clipboard_entry_move_down -> ClipboardReorderPolicy.MoveAction.DOWN
            R.id.clipboard_entry_move_top -> ClipboardReorderPolicy.MoveAction.TOP
            else -> null
        }

        /** Accessibility action id of a TalkBack move. */
        fun accessibilityIdFor(action: ClipboardReorderPolicy.MoveAction): Int = when (action) {
            ClipboardReorderPolicy.MoveAction.UP -> R.id.clipboard_entry_move_up
            ClipboardReorderPolicy.MoveAction.DOWN -> R.id.clipboard_entry_move_down
            ClipboardReorderPolicy.MoveAction.TOP -> R.id.clipboard_entry_move_top
        }

        /** Label resource of a TalkBack move. */
        fun moveLabelFor(action: ClipboardReorderPolicy.MoveAction): Int = when (action) {
            ClipboardReorderPolicy.MoveAction.UP -> R.string.clipboard_move_up
            ClipboardReorderPolicy.MoveAction.DOWN -> R.string.clipboard_move_down
            ClipboardReorderPolicy.MoveAction.TOP -> R.string.clipboard_move_to_top
        }

        /** Map MIME type to a fallback drawable icon when no thumbnail BLOB is available */
        fun getMimeTypeIcon(mimeType: String): Int = when {
            mimeType.startsWith("image/") -> R.drawable.ic_media_image
            mimeType.startsWith("video/") -> R.drawable.ic_media_video
            mimeType == "application/pdf" -> R.drawable.ic_media_pdf
            else -> R.drawable.ic_media_file
        }

        /** Delegates to [ClipboardSearchUtils.expandGlobShorthand] */
        fun expandGlobShorthand(query: String): String =
            ClipboardSearchUtils.expandGlobShorthand(query)
    }

    init {
        service = ClipboardHistoryService.get_service(ctx)
        clipboardAdapter = ClipboardEntriesAdapter()
        // Start with empty data — actual load deferred to onAttachedToWindow (async, off UI thread)
        history = emptyList()
        filteredHistory = emptyList()
        adapter = clipboardAdapter
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        // Register listener here (not init) to prevent singleton→view memory leak
        service?.setOnClipboardHistoryChange(this)
        // This view is now the one a finishing bulk action refreshes.
        holder?.observer = holderObserver
        loadDataAsync()
    }

    override fun onDetachedFromWindow() {
        // A gesture cannot survive the window; the pending row itself lives in the manager.
        abandonRowSwipe(springBack = false)
        reorderDrag?.let { finishReorderDrag(it, commit = false) }
        // Unregister to break singleton→view reference and stop receiving callbacks
        service?.setOnClipboardHistoryChange(null)
        holder?.let { if (it.observer === holderObserver) it.observer = null }
        loadJob?.cancel()
        loadJob = null
        viewScope?.cancel()
        viewScope = null
        super.onDetachedFromWindow()
    }

    /**
     * Switch to a different tab and update the displayed content.
     */
    fun setTab(tab: ClipboardTab) {
        // A row swiped on the tab being left is deleted now: its undo offer belongs to that tab.
        commitPendingDeletion(ClipboardPendingDeletion.CommitReason.TAB_SWITCH)
        // Cancel any in-progress edit before switching tabs (safety — tab clicks
        // are guarded in ClipboardManager, but direct callers like resetSearchOnShow need this)
        cancelEdit()
        // A draft waiting to resume belongs to its own tab; the manager still holds it.
        if (pendingDraft?.tab != tab) pendingDraft = null
        // A selection names one table's rows: switching to ANOTHER tab ends it; re-targeting the
        // selection's own tab (pane reopen) keeps it.
        if (selection != null && selection?.tab != tab) endSelection()
        expandedStates.clear()
        thumbnailCache.evictAll()
        animatedCache.clear()  // D-6: same lifecycle as the thumbnail cache
        // Filters stay until the user clears them (maintainer 2026-11-30; r36/r37 the To-dos status
        // went back to Active on a tab switch and on the pane reopen, which re-targets the list
        // here). Tags are per tab: the tab left keeps its set, the tab entered gets its own back.
        // The status filter applies to To-dos only and is kept as it is. Search text, regex,
        // date, size and private-only are pane-wide, as before.
        val leaving = currentTab as ClipboardTab?
        if (leaving != null) tagFiltersByTab[leaving] = (tagFilterSelected as Set<String>? ?: emptySet()) to tagFilterMatchAll
        currentTab = tab
        val entered = tagFiltersByTab[tab]
        tagFilterSelected = entered?.first ?: emptySet()
        tagFilterMatchAll = entered?.second ?: false
        loadDataAsync()
    }

    /**
     * Get the current tab.
     */
    fun getCurrentTab(): ClipboardTab = currentTab

    /** Filter clipboard history by search text */
    fun setSearchFilter(filter: String?) {
        searchFilter = filter?.lowercase() ?: ""
        applyFilter()
    }

    /** Toggle regex search mode — when enabled, search filter is interpreted as regex */
    fun setRegexMode(enabled: Boolean) {
        regexMode = enabled
        applyFilter()
    }

    /** Whether regex search mode is currently active */
    fun isRegexMode(): Boolean = regexMode

    /** Whether the current regex pattern has a syntax error */
    fun hasRegexError(): Boolean = searchRegexError

    private fun applyFilter(resetView: Boolean = true) {
        // resetView=true means the search or filter criteria changed: the results the undo
        // offer described are gone, so a swiped row is deleted now (reloads pass false).
        if (resetView) commitPendingDeletion(ClipboardPendingDeletion.CommitReason.FILTER_CHANGE)
        // A row awaiting its deferred delete is hidden from every result and count.
        val source = if (pendingDeletion?.pending?.tab == currentTab) history.filterNot(::isPendingDeletion) else history

        // Pre-compile regex once per filter pass (not per entry)
        val compiledRegex: Regex? = if (regexMode && searchFilter.isNotEmpty()) {
            try {
                val pattern = expandGlobShorthand(searchFilter)
                searchRegexError = false
                Regex(pattern, RegexOption.IGNORE_CASE)
            } catch (e: PatternSyntaxException) {
                searchRegexError = true
                null  // invalid regex → match nothing
            }
        } else {
            searchRegexError = false
            null
        }

        // Apply both search and date filters (searches ALL items)
        val filtered = source.filter { entry ->
            // The row being edited always stays listed: a resumed draft's row may not match the
            // filters the pane kept (date, size, private-only; a To-do's status), and hiding it
            // would leave edit mode on with no field to type into (maintainer 2026-11-29).
            if (isEditingEntry(entry)) return@filter true
            if (!ClipboardSizePolicy.matches(entry.sizeBytes, sizeMinimum, sizeMaximum)) return@filter false
            // Apply search filter
            if (searchFilter.isNotEmpty()) {
                if (regexMode) {
                    // Regex mode: use compiled pattern or reject all on syntax error
                    if (compiledRegex == null || !compiledRegex.containsMatchIn(entry.content)) {
                        return@filter false
                    }
                } else {
                    // Plain text mode: case-insensitive substring match
                    if (!entry.content.lowercase().contains(searchFilter)) {
                        return@filter false
                    }
                }
            }

            // Apply date filter
            if (dateFilterEnabled) {
                if (dateFilterBefore) {
                    // Show entries before the selected date
                    if (entry.timestamp >= dateFilterTimestamp) {
                        return@filter false
                    }
                } else {
                    // Show entries after the selected date
                    if (entry.timestamp < dateFilterTimestamp) {
                        return@filter false
                    }
                }
            }

            // Private-only filter (#156 — all tabs). Additional AND predicate: keep only 🔒 entries.
            if (privateOnlyFilter && !entry.isPrivate) {
                return@filter false
            }

            // Tag filter (PINNED/TODOS tabs — when tags are selected)
            if (tagFilterSelected.isNotEmpty()) {
                if (entry.tags.isEmpty()) {
                    // Entries with no tags don't match any tag filter
                    return@filter false
                }
                val matches = if (tagFilterMatchAll) {
                    tagFilterSelected.all { it in entry.tags }  // AND: must have all
                } else {
                    entry.tags.any { it in tagFilterSelected }  // OR: any match
                }
                if (!matches) return@filter false
            }

            // Status filter (TODOS tab only — filter by active/planned/completed)
            if (currentTab == ClipboardTab.TODOS) {
                val status = entry.todoStatus ?: TodoEntry.STATUS_ACTIVE
                val passes = when (status) {
                    TodoEntry.STATUS_ACTIVE -> statusFilterActive
                    TodoEntry.STATUS_PLANNED -> statusFilterPlanned
                    TodoEntry.STATUS_COMPLETED -> statusFilterCompleted
                    else -> statusFilterActive  // unknown status treated as active
                }
                if (!passes) return@filter false
            }

            true
        }

        // If no filters are active, show all history (skip filter pass optimization)
        // Status filter is active when not ALL three statuses are enabled (truly "show all").
        // The default state (only active=true) IS a filter — it hides planned/completed items.
        val hasStatusFilter = currentTab == ClipboardTab.TODOS &&
            !(statusFilterActive && statusFilterPlanned && statusFilterCompleted)
        filteredHistory = if (searchFilter.isEmpty() && !dateFilterEnabled &&
            tagFilterSelected.isEmpty() && !hasStatusFilter && !privateOnlyFilter && sizeMinimum == 0L && sizeMaximum == null) {
            source
        } else {
            filtered
        }

        // Reset to first page when filter changes (but not on data reloads)
        if (resetView) {
            currentPage = 0
        }
        applyPagination(clearExpandedStates = resetView)
    }

    private fun applyPagination(clearExpandedStates: Boolean = false) {
        // Rows are about to be rebound: a drag in progress would follow the wrong entry.
        reorderDrag?.let { finishReorderDrag(it, commit = false) }
        val totalItems = filteredHistory.size
        val totalPages = getTotalPages()

        // Ensure current page is valid
        if (currentPage >= totalPages) {
            currentPage = maxOf(0, totalPages - 1)
        }

        // Apply pagination only if more than ITEMS_PER_PAGE
        paginatedHistory = if (totalItems > ITEMS_PER_PAGE) {
            val startIndex = currentPage * ITEMS_PER_PAGE
            val endIndex = minOf(startIndex + ITEMS_PER_PAGE, totalItems)
            filteredHistory.subList(startIndex, endIndex)
        } else {
            filteredHistory
        }

        // Only clear expanded states on tab/page/filter change — not on action reloads
        // (pin, todo, delete). This prevents entries from collapsing after an action.
        if (clearExpandedStates) {
            expandedStates.clear()
        }
        // Prune expanded states for entries no longer visible on this page
        expandedStates.keys.retainAll(paginatedHistory.map { expandedKey(it) }.toSet())
        thumbnailCache.evictAll()
        animatedCache.keys.retainAll(paginatedHistory.mapNotNull { it.mediaPath }.toSet())  // D-6: drop rows that left the page

        // Notify listener about pagination state
        onPaginationChangeListener?.invoke(
            totalItems > ITEMS_PER_PAGE,
            currentPage + 1,  // 1-indexed for display
            totalPages
        )

        clipboardAdapter.notifyDataSetChanged()
        onResultsChanged?.invoke()
        invalidate()
    }

    /** Set listener for pagination state changes */
    fun setOnPaginationChangeListener(listener: (needsPagination: Boolean, currentPage: Int, totalPages: Int) -> Unit) {
        onPaginationChangeListener = listener
    }

    /** Get total number of pages */
    fun getTotalPages(): Int {
        val total = filteredHistory.size
        return if (total <= ITEMS_PER_PAGE) 1 else (total + ITEMS_PER_PAGE - 1) / ITEMS_PER_PAGE
    }

    /** Go to previous page */
    fun previousPage() {
        if (currentPage > 0) {
            currentPage--
            applyPagination(clearExpandedStates = true)
        }
    }

    /** Go to next page */
    fun nextPage() {
        if (currentPage < getTotalPages() - 1) {
            currentPage++
            applyPagination(clearExpandedStates = true)
        }
    }

    /** Check if there's a previous page */
    fun hasPreviousPage(): Boolean = currentPage > 0

    /** Check if there's a next page */
    fun hasNextPage(): Boolean = currentPage < getTotalPages() - 1

    /**
     * Pin or unpin the entry at index [pos] (position in current page).
     * Carries media fields (mimeType, thumbnailBlob, mediaPath) through COPY semantics.
     */
    fun pin_entry(pos: Int) {
        // D-10: an async reload can shrink the paginated list between a row's render and
        // its click dispatch — a stale position must be a no-op, not an IME crash.
        val entry = paginatedHistory.getOrNull(pos) ?: return

        when (currentTab) {
            ClipboardTab.HISTORY -> {
                // Pin from history (COPY — history entry stays)
                val svc = service ?: return
                val added = svc.pinEntry(entry.content, entry.timestamp,
                    entry.mimeType, entry.thumbnailBlob, entry.mediaPath,
                    entry.isPrivate, entry.sourcePackage)
                onItemAddedToTab?.invoke(ClipboardTab.PINNED, if (added) 1 else 3)
            }
            ClipboardTab.PINNED -> {
                // Unpin from pinned tab: this row only (by id), never a same-named row of the other kind
                service?.removeFromTab(ClipboardTab.PINNED, entry.content, entry.rowId)
            }
            ClipboardTab.TODOS -> {
                // Pin todo item (can be both pinned and todo)
                val svc = service ?: return
                val added = svc.pinEntry(entry.content, entry.timestamp,
                    entry.mimeType, entry.thumbnailBlob, entry.mediaPath,
                    entry.isPrivate, entry.sourcePackage)
                onItemAddedToTab?.invoke(ClipboardTab.PINNED, if (added) 1 else 3)
            }
        }
        loadDataAsync()
    }

    /**
     * Add or remove entry from todos at index [pos] (position in current page).
     * Carries media fields through COPY semantics.
     */
    fun todo_entry(pos: Int) {
        // D-10: bounds-guard stale click positions (see pin_entry).
        val entry = paginatedHistory.getOrNull(pos) ?: return

        when (currentTab) {
            ClipboardTab.HISTORY, ClipboardTab.PINNED -> {
                // Add to todos (COPY — original entry stays)
                val svc = service ?: return
                val added = svc.addToTodo(entry.content, entry.timestamp,
                    entry.mimeType, entry.thumbnailBlob, entry.mediaPath,
                    entry.isPrivate, entry.sourcePackage)
                // Single pulse = added, triple pulse = already exists
                onItemAddedToTab?.invoke(ClipboardTab.TODOS, if (added) 1 else 3)
            }
            ClipboardTab.TODOS -> {
                // Remove from todos: this row only (by id), never a same-named row of the other kind
                service?.removeFromTab(ClipboardTab.TODOS, entry.content, entry.rowId)
            }
        }
        loadDataAsync()
    }

    /**
     * Delete the specified entry from the current tab's backing store (position in current page).
     * In edit mode it is always the EDITED row, found by its id ([isEditingEntry]): the editor's
     * trash button is bound with a position, and a Cut or Copy inside the editor inserts a row
     * above the edited one, so that position named the new row (audit 2026-12-02).
     */
    fun delete_entry(pos: Int) {
        val entry = if (isEditing()) {
            paginatedHistory.firstOrNull(::isEditingEntry) ?: history.firstOrNull(::isEditingEntry) ?: run {
                cancelEdit()  // the edited row is already gone: nothing else may be deleted for it
                return
            }
        } else {
            // D-10: bounds-guard stale click positions (see pin_entry).
            paginatedHistory.getOrNull(pos) ?: return
        }
        // Always exit edit mode when deleting — the entry being edited is removed,
        // and list positions shift. Without this, isEditing() stays true and blocks all UI.
        if (isEditing()) {
            endEdit(rebindNow = false)  // the deleted row would show once more before the reload
        }
        // Same per-tab service path as the swipe's deferred delete (media files cleaned up there),
        // by the row's id: a content key also matched a same-named row of the other kind.
        service?.removeFromTab(currentTab, entry.content, entry.rowId)
        expandedStates.remove(expandedKey(entry))
        loadDataAsync()
    }

    // ─── Inline edit mode ───

    /** Whether an entry is currently being edited inline */
    fun isEditing(): Boolean = editingOriginalContent != null

    /** Enter inline edit mode for the entry at [pos] (position in current page) */
    fun edit_entry(pos: Int) {
        if (pos < 0 || pos >= paginatedHistory.size) return
        val entry = paginatedHistory[pos]
        // Media entries cannot be edited inline. Entries too long to edit whole are edited a
        // page at a time (ClipboardEditPages, todo 22): the field never holds the whole text.
        if (entry.isMedia) return
        // Edit mode locks the pane; a swiped row is deleted before it starts.
        commitPendingDeletion(ClipboardPendingDeletion.CommitReason.EDIT)

        // Bug #1 fix: clear search mode before entering edit (mutual exclusion)
        onEditModeEntered?.invoke()

        editingOriginalContent = entry.content
        editingRowId = entry.rowId
        // The service keeps this row from count/size pruning while it is open or a draft.
        service?.setEditDraftRow(currentTab, entry.rowId)
        pendingDraft = null
        pendingEditSelection = null
        val pages = if (ClipboardEditPages.needsPaging(entry.content)) ClipboardEditPages.Session(entry.content) else null
        editingPages = pages
        if (pages != null) {
            editingInProgressText = pages.pageText()
            editingCursorPosition = 0  // a paged entry opens at the top of page 1
        } else {
            editingInProgressText = entry.content
            editingCursorPosition = entry.content.length
        }
        editingHistory = InlineEditHistory()
        editingSession++
        // #156: remember the entry's privacy so cutFromEditText() can gate the OS-clipboard write.
        editingIsPrivate = entry.isPrivate
        // Re-render to show EditText + save/cancel buttons for this entry
        clipboardAdapter.notifyDataSetChanged()
        onEditFieldOwnsTyping?.invoke()
    }

    /** Commit the edited content to the database and exit edit mode */
    fun save_edit() {
        val oldContent = editingOriginalContent ?: return
        // editingInProgressText is guaranteed non-null during active edit (set in edit_entry,
        // updated by TextWatcher + direct sync in text manipulation methods).
        val fieldText = editingInProgressText ?: return
        // Paged: splice the current page into the working copy; ONE update of the full text.
        // The update writes the edited row only (editingRowId), and only while it still holds
        // oldContent (the entry as opened): a row changed meanwhile is refused (EntryChanged)
        // instead of overwritten, and a same-named image row or identical row is never touched.
        val newContent = editingPages?.fullText(fieldText) ?: fieldText

        when (service?.editEntryContent(oldContent, newContent, currentTab, editingRowId)) {
            is EditEntryResult.Success -> {
                // Timestamp key doesn't change when content is edited — no migration needed
                endEdit(rebindNow = false)  // the loaded row still holds the old text: wait for the reload
            }
            // D-7: every failure keeps the edit session ALIVE. The old path Toasted (invisible
            // inside the IME window — .claude/skills/ime-visual-feedback/SKILL.md) and then unconditionally
            // cancelEdit()ed, silently discarding the user's in-progress edit. Instead the
            // error renders inline in the edit row and the user can fix or deliberately cancel.
            is EditEntryResult.DuplicateConflict -> showEditError(R.string.clipboard_edit_duplicate)
            is EditEntryResult.InvalidContent -> showEditError(R.string.clipboard_edit_invalid)
            is EditEntryResult.TooLarge -> showEditError(R.string.clipboard_edit_too_large)
            is EditEntryResult.EntryChanged -> showEditError(R.string.clipboard_edit_changed)
            is EditEntryResult.Error, null -> showEditError(R.string.clipboard_edit_error)
        }
    }

    /** D-7: surface a save_edit failure inline (clipboard_entry_edit_error) without leaving edit mode. */
    private fun showEditError(messageRes: Int) {
        editingErrorRes = messageRes
        clipboardAdapter.notifyDataSetChanged()
    }

    /** Discard edits and exit edit mode: the session ENDS (Cancel, a save, a delete). */
    fun cancelEdit() = endEdit(rebindNow = true)

    /**
     * End the edit session. [rebindNow]: bind the rows again at once from what is loaded, so the
     * edit field goes without waiting for the reload (which reads the database); otherwise it
     * stays until the reload lands. A private entry's field guards its text until then either way
     * ([onEditFieldMenuItem], ClipboardEditField.guardsPrivateText).
     */
    private fun endEdit(rebindNow: Boolean) {
        if (editingOriginalContent == null) return
        clearEditState()
        service?.setEditDraftRow(null, 0)  // the session is over: its row may be pruned again
        // Notify ClipboardManager to re-enable search/tabs/pagination UI
        onEditModeExited?.invoke()
        // ...and to forget the suspended copy of this session: only ✓ / ✕ (or the row going) end it.
        onEditDraftEnded?.invoke()
        if (rebindNow) clipboardAdapter.notifyDataSetChanged()
        // Reload data to pick up any changes that were suppressed during edit
        loadDataAsync()
    }

    /** Drop every piece of edit state and the field's listeners (shared by cancel and suspend). */
    private fun clearEditState() {
        // A private field stays on screen until its row is bound again: leave it no selection,
        // which also closes its text toolbar (looked up while the session is still live).
        val privateField = if (editingIsPrivate) activeEditingEditText else null
        editingOriginalContent = null
        editingRowId = 0
        pendingEditSelection = null
        editingInProgressText = null
        editingPages = null
        editingHistory = null
        editingCursorPosition = null
        editingIsPrivate = false
        editingErrorRes = null
        // Remove TextWatcher via tag-based cleanup (matches getView tag management).
        // Also try field-based removal as belt-and-suspenders.
        editingEditText?.let { et ->
            @Suppress("UNCHECKED_CAST")
            (et.getTag(R.id.clipboard_entry_edit_field) as? android.text.TextWatcher)?.let {
                et.removeTextChangedListener(it)
                et.setTag(R.id.clipboard_entry_edit_field, null)
            }
            editingTextWatcher?.let { et.removeTextChangedListener(it) }
        }
        editingTextWatcher = null
        editingEditText = null
        privateField?.let { it.setSelection(it.selectionEnd.coerceAtLeast(0)) }
    }

    // ── Persistent edits (maintainer 2026-11-29) ─────────────────────────
    // "it should stay active/in edit mode (including edits) until the user presses x or check":
    // the pane going away suspends the session into a ClipboardEditDraft that ClipboardManager
    // keeps (service-scoped, like the selection), and the next opening resumes it here.

    /** Whether [entry] is the row being edited: by row id when both have one, else by the opened text. */
    private fun isEditingEntry(entry: ClipboardEntry): Boolean {
        val original = editingOriginalContent ?: return false
        if (editingRowId > 0 && entry.rowId > 0) return entry.rowId == editingRowId
        return entry.content == original
    }

    /**
     * Leave edit mode WITHOUT ending the session and return it as a draft (null when not
     * editing). Afterwards this view is not editing, so key routing ([isEditing]) sends typing
     * to the app while the pane is hidden. Unlocks the pane chrome ([onEditModeExited]); a resume
     * locks it again. Does not invoke [onEditDraftEnded] and does not reload.
     */
    fun suspendEdit(): ClipboardEditDraft? {
        val original = editingOriginalContent ?: run {
            // A draft handed over but not resumed yet goes back unchanged (the manager still has it).
            pendingDraft = null
            return null
        }
        val text = editingInProgressText ?: original
        // The live field's selection when it shows this text; else the tracked caret.
        val live = activeEditingEditText?.takeIf { it.visibility == VISIBLE && it.text?.toString() == text }
        val caret = (editingCursorPosition ?: text.length).coerceIn(0, text.length)
        val start = live?.selectionStart?.takeIf { it in 0..text.length } ?: caret
        val end = live?.selectionEnd?.takeIf { it in 0..text.length } ?: caret
        val draft = ClipboardEditDraft(
            tab = currentTab,
            rowId = editingRowId,
            originalContent = original,
            isPrivate = editingIsPrivate,
            fieldText = text,
            selectionStart = start,
            selectionEnd = end,
            pages = editingPages,
            history = editingHistory,
            errorRes = editingErrorRes,
        )
        clearEditState()
        onEditModeExited?.invoke()
        clipboardAdapter.notifyDataSetChanged()
        return draft
    }

    /**
     * Resume [draft] once a load of its tab has landed (the pane just reopened, so a fresh load
     * is under way). The caller has already put this view on the draft's tab.
     */
    fun resumeEdit(draft: ClipboardEditDraft) {
        pendingDraft = draft
        tryResumeDraft()
    }

    /** Whether a handed-over draft is waiting for its tab's rows. */
    fun hasPendingDraft(): Boolean = pendingDraft != null

    /**
     * Turn [pendingDraft] back into the live session when this view holds a load of its tab:
     * the same row (by id, else by text), text, caret/selection, page, undo history and error;
     * the pane chrome locks again ([onEditModeEntered]) and key routing returns to the field.
     * Filters never hide the row ([isEditingEntry] in [applyFilter]) and the list moves to the
     * page holding it; the field takes focus on bind, which scrolls the pane to it.
     *
     * A row that is gone (deleted, expired, cleared, now media) ends the draft
     * ([onEditDraftEnded]). A row whose text changed meanwhile resumes with the
     * `clipboard_edit_changed` error: Save stays keyed on the text as opened, so it is refused
     * rather than overwriting the newer text, and the user can still copy their edit or cancel.
     */
    private fun tryResumeDraft() {
        val draft = pendingDraft ?: return
        if (!dataReady || draft.tab != currentTab || isEditing()) return
        pendingDraft = null
        val entry = draft.locate(history)
        if (entry == null) {
            service?.setEditDraftRow(null, 0)
            onEditDraftEnded?.invoke()
            return
        }
        // The same mutual exclusion edit_entry applies (search off, tag panel closed, chrome dim).
        commitPendingDeletion(ClipboardPendingDeletion.CommitReason.EDIT)
        onEditModeEntered?.invoke()
        editingOriginalContent = draft.originalContent
        editingRowId = entry.rowId
        service?.setEditDraftRow(currentTab, entry.rowId)
        editingPages = draft.pages
        val text = draft.fieldText
        editingInProgressText = text
        editingCursorPosition = draft.selectionEnd.coerceIn(0, text.length)
        pendingEditSelection = (draft.selectionStart.coerceIn(0, text.length) to editingCursorPosition!!)
            .takeIf { it.first != it.second }
        editingHistory = draft.history ?: InlineEditHistory()
        // A new swipe-ownership session: a word swiped before the suspension is not rewritten.
        editingSession++
        editingIsPrivate = draft.isPrivate || entry.isPrivate
        editingErrorRes = if (entry.content != draft.originalContent) R.string.clipboard_edit_changed else draft.errorRes
        expandedStates.clear()
        // Re-filter with the row pinned visible, then show the page that holds it.
        applyFilter(resetView = false)
        val index = filteredHistory.indexOfFirst { isEditingEntry(it) }
        if (index >= 0 && index / ITEMS_PER_PAGE != currentPage) {
            currentPage = index / ITEMS_PER_PAGE
            applyPagination()
        }
        // A resumed draft (after a rotation or a pane reopen) owns typing again: the restart's
        // auto-capitalisation Shift for the app's caret goes (r39, Pixel 2/2: `onexY`).
        onEditFieldOwnsTyping?.invoke()
    }

    // ── Paged editing (todo 22, 2026-10-26) ──────────────────────────────
    // Every move first splices the field's text into the session's working copy, so unsaved
    // edits are kept across pages (no prompt); Save writes them all, Cancel drops them all.

    /** Show the next page of a paged edit (no-op on the last page or when not paged). */
    fun editPageNext() = moveEditPage(caretAtEnd = false) { s, t -> s.next(t) }

    /** Show the previous page; its caret goes to the end, next to where the user came from. */
    fun editPagePrevious() = moveEditPage(caretAtEnd = true) { s, t -> s.previous(t) }

    fun editPageFirst() = moveEditPage(caretAtEnd = false) { s, t -> s.first(t) }

    fun editPageLast() = moveEditPage(caretAtEnd = false) { s, t -> s.last(t) }

    /**
     * Apply [move] to the paged session with the field's current text, then bind the new
     * page. The undo history and swipe ownership belong to one page's text, so both restart.
     */
    private inline fun moveEditPage(caretAtEnd: Boolean, move: (ClipboardEditPages.Session, String) -> Boolean) {
        val pages = editingPages ?: return
        val fieldText = editingInProgressText ?: return
        if (!move(pages, fieldText)) return
        val page = pages.pageText()
        editingInProgressText = page
        editingCursorPosition = if (caretAtEnd) page.length else 0
        editingHistory = InlineEditHistory()
        editingSession++
        editingErrorRes = null
        clipboardAdapter.notifyDataSetChanged()
    }

    /** "Page N of M" and prev/next state for the row being edited; GONE unless paged. */
    private fun bindEditPager(row: View) {
        val pager = row.findViewById<View?>(R.id.clipboard_entry_edit_pager) ?: return
        val pages = editingPages
        if (pages == null) {
            pager.visibility = GONE
            return
        }
        pager.visibility = VISIBLE
        (row.findViewById<View?>(R.id.clipboard_entry_edit_page_label) as? TextView)?.text =
            context.getString(R.string.clipboard_edit_page, pages.pageIndex + 1, pages.pageCount)
        val prev = row.findViewById<View?>(R.id.clipboard_entry_edit_page_prev)
        val next = row.findViewById<View?>(R.id.clipboard_entry_edit_page_next)
        val hasPrev = pages.pageIndex > 0
        val hasNext = pages.pageIndex < pages.pageCount - 1
        prev?.apply {
            isEnabled = hasPrev
            alpha = if (hasPrev) 1.0f else 0.3f
            setOnClickListener { editPagePrevious() }
            setOnLongClickListener { editPageFirst(); true }
            accessibilityDelegate = pageFirstDelegate
                ?: PageJumpDelegate(R.string.clipboard_edit_page_first).also { pageFirstDelegate = it }
        }
        next?.apply {
            isEnabled = hasNext
            alpha = if (hasNext) 1.0f else 0.3f
            setOnClickListener { editPageNext() }
            setOnLongClickListener { editPageLast(); true }
            accessibilityDelegate = pageLastDelegate
                ?: PageJumpDelegate(R.string.clipboard_edit_page_last).also { pageLastDelegate = it }
        }
    }

    /**
     * A paged field is capped to the pane's visible height minus everything between the
     * field's top and the pager's top, so the pager and Save/Cancel stay on screen and the field
     * scrolls its own text. Otherwise the pane's ScrollView, on focusing a field taller than
     * itself, aligns the field's top with its own and scrolls the pager out of sight (Saga
     * 2026-10-26). On focus the ScrollView aligns a field that fits with the viewport's BOTTOM,
     * so the space above it must hold the pager row AND the field's own top margin: subtracting
     * only the pager row cut the pager by about half its height (Saga 144 landscape,
     * 2026-10-27, todo 22).
     *
     * Single-page edits are capped the same way, without the pager row (Note10+ r33,
     * 2026-11-29): a ~7,900-character entry under the paging threshold filled a field of the
     * XML's [EDIT_FIELD_MAX_LINES] lines, taller than the pane; the caret scroll took the row's
     * top — ✓ / ✕ / the trash, in the button column there — above the viewport, and drags inside
     * the scrollable field ([EditFieldScrollTouch]) never scrolled the pane back. A field that
     * fits is aligned with the viewport's bottom on focus, so its row's top stays visible, and
     * the focused field scrolls its own text to the caret ("Focus and long entries"). Before the
     * pane is laid out (no viewport) a single-page field gets the line cap; the next bind fits it.
     */
    private fun fitEditFieldHeight(editField: EditText) {
        val paged = editingPages != null
        val viewport = contentViewportHeight()
        if (viewport <= 0) {
            // Not laid out yet; the next bind fits it. maxLines and maxHeight replace each other
            // in TextView, so a recycled field is reset to the line cap here.
            if (!paged) editField.maxLines = EDIT_FIELD_MAX_LINES
            return
        }
        val density = resources.displayMetrics.density
        val pagerRow = if (paged) (PAGER_ROW_DP * density).toInt() else 0
        val fieldTopMargin = (editField.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin
            ?: (EDIT_FIELD_TOP_MARGIN_DP * density).toInt()
        editField.maxHeight = (viewport - pagerRow - fieldTopMargin).coerceAtLeast(editField.lineHeight * 2)
    }

    /**
     * Scrolls the pane back up when the editor's controls are above its visible top, so they are
     * fully in view: the pager row ("Page N of M", prev / next) of a paged edit (todo 22) and the
     * ✓ / ✕ buttons of every edit, whichever starts higher.
     *
     * Paged: on the Saga in landscape the pane's viewport (~204 px) is smaller than the pager
     * row + the field's top margin + the field's two-line minimum, so [fitEditFieldHeight] cannot
     * make everything fit, and the ScrollView's focus scroll (field bottom at the viewport bottom)
     * cut the pager in half. Showing the pager first costs only the field's lower edge, and the
     * field scrolls its own text.
     *
     * Every edit (r34, 2026-11-29, Pixel / Saga: reopening the pane on a suspended draft): the
     * focus scroll brings only the FIELD into view, and the button column starts above it (its
     * 7 dp top margin against the field's 14 dp), so ✓ / ✕ sat partly under the pane's header.
     * [fitEditFieldHeight] caps the field to the viewport minus that top margin, so with the
     * buttons' top at the viewport's top the whole field, and the caret it scrolls to, still fits.
     *
     * Positions are summed up the parent chain (`top` of each view up to the ScrollView's child);
     * none of those views scrolls itself, the list being a [NonScrollListView]. A control not in
     * the pane (a detached scrap row) is skipped.
     */
    internal fun revealEditControls(row: View) {
        val scroll = reorderScrollParent() ?: return
        val tops = listOfNotNull(
            row.findViewById<View?>(R.id.clipboard_entry_edit_pager)?.takeIf { it.visibility == VISIBLE },
            row.findViewById<View?>(R.id.clipboard_entry_edit_buttons),
        ).mapNotNull { offsetInScrollContent(it, scroll) }
        val top = tops.minOrNull() ?: return
        // The visible content starts paddingTop below scrollY (the ScrollView clips to padding).
        val target = top - scroll.paddingTop
        if (target < scroll.scrollY) scroll.scrollTo(scroll.scrollX, target.coerceAtLeast(0))
    }

    /** [view]'s top within [scroll]'s content, or null when [view] is not inside it. */
    private fun offsetInScrollContent(view: View, scroll: android.widget.ScrollView): Int? {
        var top = 0
        var v: View = view
        while (true) {
            top += v.top
            val p = v.parent
            if (p === scroll) return top
            v = p as? View ?: return null
        }
    }

    /** Inner height of the pane's ScrollView holding this list, or 0 when there is none. */
    private fun contentViewportHeight(): Int {
        var p = parent
        while (p != null) {
            if (p is android.widget.ScrollView) return p.height - p.paddingTop - p.paddingBottom
            p = p.parent
        }
        return 0
    }

    /** Names a pager button's long-press for TalkBack ("First page" / "Last page"). */
    private inner class PageJumpDelegate(private val labelRes: Int) : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK, context.getString(labelRes)))
        }
    }

    // ── IME-owned EditText manipulation ──────────────────────────────────
    // Android IMEs cannot use editable.replace()/editable.delete()/dispatchKeyEvent()
    // on their own EditText views — those APIs are unreliable when the IME owns the view.
    // All methods use setText() + setSelection() pattern (same as tag/search modes).

    /** Insert text at cursor/selection in the active edit field (called by key routing).
     *  Trusts et.selectionStart/End first (reliable with textMultiLine inputType),
     *  falls back to editingCursorPosition only for view-recycling recovery. */
    fun insertEditText(text: String) = replaceEditSelection(text, InlineEditHistory.EditKind.TYPING)

    /** Replace the selection (or insert at the caret) with [text], recorded as a [kind] edit. */
    private fun replaceEditSelection(text: String, kind: InlineEditHistory.EditKind) {
        activeEditingEditText?.let { et ->
            val before = editSnapshotOf(et)
            val oldText = et.text.toString()
            // Trust EditText selection first (reliable regardless of inputType), tracked cursor as fallback
            val selStart = et.selectionStart
            val selEnd = et.selectionEnd
            val hasValidSelection = selStart >= 0 && selEnd >= 0
            val lo = if (hasValidSelection) minOf(selStart, selEnd) else
                (editingCursorPosition ?: oldText.length)
            val hi = if (hasValidSelection) maxOf(selStart, selEnd) else lo
            val safeLo = lo.coerceIn(0, oldText.length)
            val safeHi = hi.coerceIn(0, oldText.length)

            // Replace selection range (or insert at cursor when lo==hi)
            val newText = oldText.substring(0, safeLo) + text + oldText.substring(safeHi)
            val newCursorPos = (safeLo + text.length).coerceIn(0, newText.length)

            et.setText(newText)
            et.setSelection(newCursorPos)
            editingCursorPosition = newCursorPos
            // Direct sync — resilient to missing TextWatcher (e.g., recycled view without guard entry)
            editingInProgressText = newText
            editingHistory?.record(before, InlineEditHistory.Snapshot(newText, newCursorPos, newCursorPos), kind)
        }
    }

    /**
     * The edit field's text and selection for swipe typing (InlineSwipeSession), or null when
     * no entry is being edited or no field is attached.
     */
    fun editFieldState(): InlineFieldState? {
        val et = activeEditingEditText ?: return null
        val snapshot = editSnapshotOf(et)
        return InlineFieldState(
            snapshot.text, snapshot.selectionStart, snapshot.selectionEnd, editingSession
        )
    }

    /**
     * Replace [start, end) of the edit field with [text] and put the caret after it — a swiped
     * word, its bar replacement or its backspace undo. Recorded as its own step in the editor's
     * undo history (a swiped word is one deliberate edit, unlike merged per-letter typing).
     * False when no field is attached or the range is outside the text.
     */
    fun replaceEditRange(start: Int, end: Int, text: String): Boolean {
        val et = activeEditingEditText ?: return false
        val before = editSnapshotOf(et)
        if (start < 0 || start > end || end > before.text.length) return false
        val newText = before.text.substring(0, start) + text + before.text.substring(end)
        val caret = start + text.length
        et.setText(newText)
        et.setSelection(caret)
        editingCursorPosition = caret
        // Direct sync — resilient to missing TextWatcher (see replaceEditSelection)
        editingInProgressText = newText
        editingHistory?.record(before, InlineEditHistory.Snapshot(newText, caret, caret), InlineEditHistory.EditKind.OTHER)
        return true
    }

    /** Handle backspace in the active edit field (called by key routing).
     *  If selection exists, deletes selected range. Otherwise deletes char before cursor. */
    fun backspaceEditText() {
        activeEditingEditText?.let { et ->
            val oldText = et.text.toString()
            if (oldText.isEmpty()) return
            val before = editSnapshotOf(et)

            // Trust EditText selection first, tracked cursor as fallback
            val selStart = et.selectionStart
            val selEnd = et.selectionEnd
            val hasSelection = selStart >= 0 && selEnd >= 0 && selStart != selEnd

            val newText: String
            val newCursorPos: Int

            if (hasSelection) {
                // Delete selected range (e.g., after selectAll)
                val lo = minOf(selStart, selEnd).coerceIn(0, oldText.length)
                val hi = maxOf(selStart, selEnd).coerceIn(0, oldText.length)
                newText = oldText.removeRange(lo, hi)
                newCursorPos = lo.coerceIn(0, newText.length)
            } else {
                // No selection — delete character before cursor
                val cursor = (if (selStart >= 0) selStart else
                    (editingCursorPosition ?: oldText.length)).coerceIn(0, oldText.length)
                if (cursor <= 0) return
                val start = ClipboardEditCaret.stepBack(oldText, cursor)  // an emoji goes whole
                newText = oldText.removeRange(start, cursor)
                newCursorPos = start
            }

            val caret = newCursorPos.coerceIn(0, newText.length)
            et.setText(newText)
            et.setSelection(caret)
            editingCursorPosition = caret
            editingInProgressText = newText
            // Deleting a selection is its own step; consecutive single-char backspaces merge.
            val kind = if (hasSelection) InlineEditHistory.EditKind.OTHER else InlineEditHistory.EditKind.DELETION
            editingHistory?.record(before, InlineEditHistory.Snapshot(newText, caret, caret), kind)
        }
    }

    /** Paste system clipboard content into the active edit field */
    fun pasteToEditText() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? SystemClipboardManager
        val pasteText = clipboard?.primaryClip?.getItemAt(0)?.text?.toString() ?: return
        replaceEditSelection(pasteText, InlineEditHistory.EditKind.OTHER)
    }

    /** Cut selected text from the edit field to system clipboard.
     *  Requires active selection (e.g., from selectAll) — no-op if no selection.
     *
     *  #156 privacy gate: when editing a PRIVATE (is_private) entry, the cut selection must NOT be
     *  written to the OS clipboard silently — that would leak plaintext to the foreground app and
     *  other clipboard managers, defeating private copy. Instead the OS-clipboard write is routed
     *  through the SAME confirm-before-expose dialog copyEntryToSystemClipboard() uses. The text
     *  removal from the edit field always happens (cut semantics are preserved regardless of the
     *  clipboard decision); only the OS write is deferred behind the user's confirmation. Non-private
     *  entries keep the immediate, unchanged copy-to-OS-clipboard behavior. */
    fun cutFromEditText() {
        activeEditingEditText?.let { et ->
            val before = editSnapshotOf(et)
            val lo = minOf(before.selectionStart, before.selectionEnd)
            val hi = maxOf(before.selectionStart, before.selectionEnd)
            if (lo == hi) return

            exposeEditSelection(before.text.substring(lo, hi))

            // Text removal is unconditional — cut still removes the selection from the field
            // whether or not the private-entry OS-clipboard write is confirmed.
            val newText = before.text.removeRange(lo, hi)
            et.setText(newText)
            et.setSelection(lo)
            editingCursorPosition = lo
            editingInProgressText = newText
            editingHistory?.record(before, InlineEditHistory.Snapshot(newText, lo, lo), InlineEditHistory.EditKind.OTHER)
        }
    }

    /**
     * Copy the edit field's selection to the system clipboard (Ctrl+C / the copy key). No-op
     * without a selection, like any text field. It is an ordinary copy: the clipboard listener
     * records it as a new history entry exactly as it does a copy made in any app (and as the
     * editor's cut already did). Same #156 privacy gate as [cutFromEditText].
     */
    fun copyFromEditText() {
        activeEditingEditText?.let { et ->
            val snapshot = editSnapshotOf(et)
            val lo = minOf(snapshot.selectionStart, snapshot.selectionEnd)
            val hi = maxOf(snapshot.selectionStart, snapshot.selectionEnd)
            if (lo != hi) exposeEditSelection(snapshot.text.substring(lo, hi))
        }
    }

    /** Undo the last edit in the active edit field (Ctrl+Z / the undo key). */
    fun undoEditText() = restoreEditStep { editingHistory?.undo(it) }

    /** Redo the last undone edit in the active edit field (Ctrl+Shift+Z / Ctrl+Y / the redo key). */
    fun redoEditText() = restoreEditStep { editingHistory?.redo(it) }

    /** Apply the snapshot [step] returns for the field's current state; no-op when it has none. */
    private inline fun restoreEditStep(step: (InlineEditHistory.Snapshot) -> InlineEditHistory.Snapshot?) {
        activeEditingEditText?.let { et ->
            val target = step(editSnapshotOf(et)) ?: return
            val start = target.selectionStart.coerceIn(0, target.text.length)
            val end = target.selectionEnd.coerceIn(0, target.text.length)
            et.setText(target.text)
            et.setSelection(start, end)
            editingCursorPosition = end
            editingInProgressText = target.text
        }
    }

    /**
     * The field's text and selection, clamped to the text. A detached/recycled EditText can
     * report -1; the tracked cursor is the fallback, as in the edit methods above.
     */
    private fun editSnapshotOf(et: EditText): InlineEditHistory.Snapshot {
        val text = et.text.toString()
        val fallback = (editingCursorPosition ?: text.length).coerceIn(0, text.length)
        val start = et.selectionStart.let { if (it >= 0) it.coerceIn(0, text.length) else fallback }
        val end = et.selectionEnd.let { if (it >= 0) it.coerceIn(0, text.length) else start }
        return InlineEditHistory.Snapshot(text, start, end)
    }

    /**
     * Put [selected] (cut or copied from the edit field) on the OS clipboard. #156 privacy gate:
     * when editing a PRIVATE (is_private) entry the write must NOT happen silently — that would
     * leak plaintext to the foreground app and other clipboard managers, defeating private copy —
     * so it goes through the same confirm-before-expose dialog as [copyEntryToSystemClipboard].
     * Non-private entries are written immediately.
     */
    private fun exposeEditSelection(selected: String) {
        if (editingIsPrivate) {
            confirmPrivateExposure(selected)
        } else {
            // The fragment is the user's clip from here on: captured as a History row above the
            // entry, and never replaced by the entry's Save (maintainer 2026-11-26).
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? SystemClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("CleverKeys", selected))
        }
    }

    /**
     * Word moves, word selection and select word / line in the active edit field — the same
     * [tribixbite.cleverkeys.EditorTextNavigation] rules the app-facing commands use, over the
     * whole text (the IME owns it). A selection change is not a text edit: nothing is recorded
     * in the undo history. False when there is no field or no word to select.
     */
    fun navigateEditText(command: tribixbite.cleverkeys.EditorTextNavigation.Command): Boolean {
        val et = activeEditingEditText ?: return false
        val snapshot = editSnapshotOf(et)
        val window = tribixbite.cleverkeys.EditorTextWindow.ofWholeText(snapshot.text, snapshot.selectionStart, snapshot.selectionEnd)
        val plan = tribixbite.cleverkeys.EditorTextNavigation.plan(command, window)
            as? tribixbite.cleverkeys.EditorTextNavigation.Plan.Select ?: return false
        et.setSelection(plan.start, plan.end)
        editingCursorPosition = plan.end
        return true
    }

    /** Select all text in the active edit field */
    fun selectAllEditText() {
        activeEditingEditText?.let { et ->
            et.selectAll()
            // Track end-of-text so view recycling has a safe fallback position
            editingCursorPosition = et.text.length
        }
    }

    /**
     * The end that stays put (the anchor) of the selection the last [extendEditSelection] made,
     * and that selection. It is the anchor only while the field's selection is still that one.
     */
    private var shiftSelectionAnchor: Int? = null
    private var shiftSelectionRange: Pair<Int, Int>? = null

    /**
     * The selection the last End key left with its free end ([wrapEndHead]) at the end of a line
     * that wraps inside a word. That offset is also the next line's first, where the Layout puts
     * it and TextView draws the caret; while the selection is still this one, the keyboard's
     * Home, End, up and down treat it as the end of the line ABOVE ([ClipboardEditLineJump]).
     */
    private var wrapEndSelection: Pair<Int, Int>? = null
    private var wrapEndHead: Int = -1

    /** [offset] when it is the wrapped line end the last End key left in the selection [lo]..[hi]. */
    private fun heldLineEnd(offset: Int, lo: Int, hi: Int): Int? =
        offset.takeIf { wrapEndHead == offset && wrapEndSelection == (lo to hi) }

    /** Remember (or forget) that [target], now the free end of [lo]..[hi], is a wrapped line's end. */
    private fun holdLineEnd(target: ClipboardEditLineJump.Target?, lo: Int, hi: Int) {
        if (target != null && target.endOfWrappedLine) {
            wrapEndSelection = lo to hi
            wrapEndHead = target.offset
        } else {
            wrapEndSelection = null
            wrapEndHead = -1
        }
    }

    /**
     * The index of the visual line [offset] is on in the selection [lo]..[hi] (the line above for
     * a held wrapped line end, [heldLineEnd]); null without a laid-out text.
     */
    private fun visualLineIndex(et: EditText, offset: Int, lo: Int, hi: Int): Int? {
        val layout = et.layout ?: return null
        val length = et.text?.length ?: return null
        if (layout.lineCount <= 0 || offset < 0 || offset > length) return null
        val layoutLine = layout.getLineForOffset(offset)
        return ClipboardEditLineJump.lineOf(offset, layoutLine, layout.getLineStart(layoutLine), heldLineEnd(offset, lo, hi))
    }

    /**
     * Where Home ([toEnd] false) or End takes the free end [offset] of the selection [lo]..[hi]:
     * the start or end of its VISUAL line (maintainer decision D7, 2026-12-01; rules in
     * [ClipboardEditLineJump]). A field with no layout yet falls back to the logical line.
     */
    private fun lineJumpTarget(et: EditText, text: String, offset: Int, lo: Int, hi: Int, toEnd: Boolean): ClipboardEditLineJump.Target {
        val layout = et.layout
        val line = visualLineIndex(et, offset, lo, hi)
        if (layout == null || line == null) {
            val logical = if (toEnd) text.indexOf('\n', offset).let { if (it == -1) text.length else it }
            else text.lastIndexOf('\n', offset - 1) + 1
            return ClipboardEditLineJump.Target(logical, endOfWrappedLine = false)
        }
        val start = layout.getLineStart(line).coerceIn(0, text.length)
        val end = layout.getLineEnd(line).coerceIn(start, text.length)
        val shape = ClipboardEditLineJump.Line(
            start = start,
            end = end,
            isLast = line == layout.lineCount - 1,
            lastChar = if (end > start) text[end - 1] else null,
        )
        return if (toEnd) ClipboardEditLineJump.end(shape) else ClipboardEditLineJump.home(shape)
    }

    /**
     * Shift + an arrow, Home or End in the active edit field: the selection's free end moves and
     * the other stays, as in an app's field (maintainer's phones 2026-12-01: Shift + arrow only
     * moved the caret here, because [dispatchKeyToEditText] has no meta state). Left / right move
     * by one character, up / down by one visual line, Home / End to the visual line's ends
     * ([lineJumpTarget]; the logical line's until D7, 2026-12-01).
     */
    fun extendEditSelection(keyCode: Int) = moveSelectionHead { et, text, head, lo, hi ->
        when (keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> ClipboardEditLineJump.Target(ClipboardEditCaret.stepBack(text, head), false)
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> ClipboardEditLineJump.Target(ClipboardEditCaret.stepForward(text, head), false)
            android.view.KeyEvent.KEYCODE_DPAD_UP ->
                visualLineNeighbour(et, head, up = true, lo, hi)?.let { ClipboardEditLineJump.Target(it, false) }
            android.view.KeyEvent.KEYCODE_DPAD_DOWN ->
                visualLineNeighbour(et, head, up = false, lo, hi)?.let { ClipboardEditLineJump.Target(it, false) }
            android.view.KeyEvent.KEYCODE_MOVE_HOME -> lineJumpTarget(et, text, head, lo, hi, toEnd = false)
            android.view.KeyEvent.KEYCODE_MOVE_END -> lineJumpTarget(et, text, head, lo, hi, toEnd = true)
            else -> null
        }
    }

    /**
     * Document Start / Document End (the nav key's corners, `doc_home` / `doc_end`) and Ctrl +
     * Home / End in the active edit field: the caret goes to the whole entry's start or end;
     * with [select] (Shift) the selection's free end goes there and the other end stays
     * (maintainer decision D7, 2026-12-01; these keys did nothing in the editor before).
     */
    fun jumpEditToDocumentEdge(toEnd: Boolean, select: Boolean) {
        if (select) {
            moveSelectionHead { _, text, _, _, _ -> ClipboardEditLineJump.Target(if (toEnd) text.length else 0, false) }
            return
        }
        val et = activeEditingEditText ?: return
        val edge = if (toEnd) et.text?.length ?: return else 0
        et.setSelection(edge)
        holdLineEnd(null, edge, edge)
        editingCursorPosition = edge
    }

    /**
     * Move the free end of the active edit field's selection to where [target] says (null = no
     * move) and keep the other end.
     *
     * The field's selection is always written lower end first (the rest of this class reads it
     * so), so which end is free is remembered here: the end the last call moved, as long as the
     * selection is still the one it left; for any other selection, and for a caret, the upper end.
     */
    private inline fun moveSelectionHead(
        target: (et: EditText, text: String, head: Int, lo: Int, hi: Int) -> ClipboardEditLineJump.Target?,
    ) {
        val et = activeEditingEditText ?: return
        val text = et.text?.toString() ?: return
        val selStart = et.selectionStart
        val selEnd = et.selectionEnd
        if (selStart < 0 || selEnd < 0) return
        val lo = minOf(selStart, selEnd).coerceIn(0, text.length)
        val hi = maxOf(selStart, selEnd).coerceIn(0, text.length)
        val anchor = shiftSelectionAnchor?.takeIf { shiftSelectionRange == (lo to hi) && (it == lo || it == hi) } ?: lo
        val head = if (anchor == lo) hi else lo
        val moved = target(et, text, head, lo, hi) ?: return
        val newHead = moved.offset.coerceIn(0, text.length)
        val newLo = minOf(anchor, newHead)
        val newHi = maxOf(anchor, newHead)
        et.setSelection(newLo, newHi)
        shiftSelectionAnchor = anchor
        shiftSelectionRange = newLo to newHi
        holdLineEnd(moved.takeIf { it.offset == newHead }, newLo, newHi)
        editingCursorPosition = newHi
    }

    /**
     * The offset one visual line above or below [offset] (the free end of the selection
     * [lo]..[hi]) at the same horizontal position; the text's start or end from the first or last
     * line; null without a layout. From a held wrapped line end ([heldLineEnd]) the move leaves
     * from that line's visible end, not from the start of the line below it.
     */
    private fun visualLineNeighbour(et: EditText, offset: Int, up: Boolean, lo: Int, hi: Int): Int? {
        val layout = et.layout ?: return null
        val line = visualLineIndex(et, offset, lo, hi) ?: return null
        val target = if (up) line - 1 else line + 1
        if (target < 0) return 0
        if (target >= layout.lineCount) return et.text?.length ?: return null
        val x = if (line == layout.getLineForOffset(offset)) {
            layout.getPrimaryHorizontal(offset)
        } else if (layout.getParagraphDirection(line) == android.text.Layout.DIR_RIGHT_TO_LEFT) {
            layout.getLineLeft(line)
        } else {
            layout.getLineRight(line)
        }
        return layout.getOffsetForHorizontal(target, x)
    }

    /**
     * Up / down for a caret the End key left at a wrapped line's end ([heldLineEnd]): one visual
     * line from THAT line. False for any other caret or a selection (the platform's move runs).
     */
    private fun moveFromHeldLineEnd(et: EditText, up: Boolean): Boolean {
        val caret = et.selectionStart
        if (caret < 0 || caret != et.selectionEnd || heldLineEnd(caret, caret, caret) == null) return false
        val target = visualLineNeighbour(et, caret, up, caret, caret) ?: return false
        et.setSelection(target)
        holdLineEnd(null, target, target)
        editingCursorPosition = target
        return true
    }

    /** Handle arrow keys, Enter, Home, End in the active edit field.
     *  Manual cursor manipulation — dispatchKeyEvent() is a no-op on IME-owned EditText. */
    fun dispatchKeyToEditText(keyCode: Int) {
        activeEditingEditText?.let { et ->
            val text = et.text.toString()
            // Trust EditText selection first (reliable with textMultiLine), tracked cursor as fallback
            val selStart = et.selectionStart
            val selEnd = et.selectionEnd
            val hasSelection = selStart >= 0 && selEnd >= 0 && selStart != selEnd
            val cursorPos = if (selStart >= 0) selStart.coerceIn(0, text.length) else
                (editingCursorPosition ?: text.length).coerceIn(0, text.length)
            val start = if (hasSelection) selStart.coerceIn(0, text.length) else cursorPos
            val end = if (hasSelection) selEnd.coerceIn(0, text.length) else cursorPos

            when (keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_LEFT -> {
                    // Collapse selection to start, or move one character back (a surrogate pair
                    // is one character: ClipboardEditCaret).
                    val newPos = if (hasSelection) minOf(start, end) else ClipboardEditCaret.stepBack(text, start)
                    et.setSelection(newPos)
                    editingCursorPosition = newPos
                }
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    // Collapse selection to end, or move one character forward
                    val newPos = if (hasSelection) maxOf(start, end) else ClipboardEditCaret.stepForward(text, end)
                    et.setSelection(newPos)
                    editingCursorPosition = newPos
                }
                // Up / down move one VISUAL line, as in an app's text field ([moveByVisualLine]).
                // The logical-line fallback below only knows '\n': in a URL that wraps it sent up
                // to offset 0 and down to the end (maintainer 2026-11-26). It stays for a field
                // that has no layout yet.
                android.view.KeyEvent.KEYCODE_DPAD_UP -> if (!moveFromHeldLineEnd(et, up = true) && !moveByVisualLine(et, up = true)) {
                    // Use cursor position (collapse selection if any)
                    val pos = if (hasSelection) minOf(start, end) else start
                    val lineStart = text.lastIndexOf('\n', pos - 1) + 1
                    if (lineStart > 0) {
                        val prevLineEnd = lineStart - 1
                        val prevLineStart = text.lastIndexOf('\n', prevLineEnd - 1) + 1
                        val offset = pos - lineStart
                        val newPos = (prevLineStart + offset).coerceAtMost(prevLineEnd)
                        et.setSelection(newPos)
                        editingCursorPosition = newPos
                    } else {
                        et.setSelection(0)
                        editingCursorPosition = 0
                    }
                }
                android.view.KeyEvent.KEYCODE_DPAD_DOWN -> if (!moveFromHeldLineEnd(et, up = false) && !moveByVisualLine(et, up = false)) {
                    // Use cursor position (collapse selection if any)
                    val pos = if (hasSelection) maxOf(start, end) else start
                    var lineEnd = text.indexOf('\n', pos)
                    if (lineEnd != -1) {
                        val lineStart = text.lastIndexOf('\n', pos - 1) + 1
                        val offset = pos - lineStart
                        val nextLineStart = lineEnd + 1
                        var nextLineEnd = text.indexOf('\n', nextLineStart)
                        if (nextLineEnd == -1) nextLineEnd = text.length
                        val newPos = (nextLineStart + offset).coerceAtMost(nextLineEnd)
                        et.setSelection(newPos)
                        editingCursorPosition = newPos
                    } else {
                        et.setSelection(text.length)
                        editingCursorPosition = text.length
                    }
                }
                android.view.KeyEvent.KEYCODE_ENTER -> {
                    insertEditText("\n")
                }
                // Home / End go to the ends of the VISUAL line, as in an app's text field
                // (maintainer decision D7, 2026-12-01; before, the logical line's, which is the
                // whole entry for a URL that wraps). A selection collapses first: Home from its
                // start, End from its end.
                android.view.KeyEvent.KEYCODE_MOVE_HOME, android.view.KeyEvent.KEYCODE_MOVE_END -> {
                    val toEnd = keyCode == android.view.KeyEvent.KEYCODE_MOVE_END
                    val lo = minOf(start, end)
                    val hi = maxOf(start, end)
                    val target = lineJumpTarget(et, text, if (toEnd) hi else lo, lo, hi, toEnd)
                    val newPos = target.offset.coerceIn(0, text.length)
                    et.setSelection(newPos)
                    holdLineEnd(target.takeIf { it.offset == newPos }, newPos, newPos)
                    editingCursorPosition = newPos
                }
            }
        }
    }

    /**
     * The edit field's caret moved to [end] (ClipboardEditField.selectionListener): a tap, a
     * handle drag, a long press, or the keyboard's own setText / setSelection. It becomes the
     * caret a re-bind puts back. Ignored outside an edit, and for a cleared selection (-1).
     */
    /** Put a resumed draft's selection range on the live field (once; [pendingEditSelection]). */
    private fun applyPendingEditSelection(editField: EditText) {
        val (start, end) = pendingEditSelection ?: return
        pendingEditSelection = null
        val length = editField.text?.length ?: return
        if (start > length || end > length) return
        editField.setSelection(start, end)
        editingCursorPosition = end
    }

    private fun onEditFieldSelectionChanged(end: Int) {
        if (!isEditing() || end < 0) return
        editingCursorPosition = end
    }

    /**
     * The edit field's text toolbar / context menu action [id] (ClipboardEditField.textMenuHandler):
     * Cut, Copy and Paste run the editor's own [cutFromEditText] / [copyFromEditText] /
     * [pasteToEditText], so they keep its rules — the #156 confirmation before a private entry's
     * text reaches Android's clipboard (the platform's copy and cut skipped it) and one undo step.
     * The cut / copied fragment stays on Android's clipboard after Save. Copy then collapses the
     * selection to its end, as the platform's does, which also closes the toolbar. Share on a
     * PRIVATE entry asks first ([confirmPrivateShare], #156): the platform's Share would hand the
     * text to the share sheet unasked; on any other entry it stays the platform's. The text
     * classifier's assist item on a PRIVATE entry is swallowed (API 26–27 send it here; the field
     * also hides it and the PROCESS_TEXT items, ClipboardEditField.guardsPrivateText). Everything
     * else (select all, an ordinary entry's assist item) stays the platform's: false.
     *
     * [boundPrivate]: the field was bound for a PRIVATE entry's edit. Once that edit is over the
     * field may still be on screen, its row not bound again yet, and there is nothing left to ask
     * with: every action is swallowed, so none falls through to the platform's own.
     */
    private fun onEditFieldMenuItem(id: Int, boundPrivate: Boolean): Boolean {
        if (boundPrivate && !editingIsPrivate) return true
        if (!isEditing()) return false
        return when (id) {
            android.R.id.cut -> {
                cutFromEditText()
                true
            }
            android.R.id.copy -> {
                copyFromEditText()
                activeEditingEditText?.let { it.setSelection(it.selectionEnd.coerceAtLeast(0)) }
                true
            }
            android.R.id.paste, android.R.id.pasteAsPlainText -> {
                pasteToEditText()
                true
            }
            android.R.id.shareText -> {
                if (!editingIsPrivate) return false
                activeEditingEditText?.let { et ->
                    val snapshot = editSnapshotOf(et)
                    val lo = minOf(snapshot.selectionStart, snapshot.selectionEnd)
                    val hi = maxOf(snapshot.selectionStart, snapshot.selectionEnd)
                    // Collapse to the end, as the platform's Share does; it also closes the toolbar.
                    et.setSelection(hi)
                    if (lo != hi) confirmPrivateShare(snapshot.text.substring(lo, hi))
                }
                // Consumed either way: the platform's own Share must never run on a private entry.
                true
            }
            // The classifier's Call / Open / Translate would hand a private selection to another app.
            PrivateTextGuard.TEXT_ASSIST_ID -> editingIsPrivate
            else -> false
        }
    }

    /**
     * Ask before handing private [text] (the edit field's selection) to the share sheet (#156);
     * shares it only on confirmation, through the IME's own chooser ([TextActionLauncher.share]).
     * Internal so the JVM test can stand in for the dialog (ClipboardEditCutFollowTest).
     */
    internal fun confirmPrivateShare(text: String) {
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.private_share_expose_dialog_title)
            .setMessage(R.string.private_share_expose_dialog_message)
            .setPositiveButton(R.string.private_share_expose_dialog_confirm) { _, _ ->
                TextActionLauncher.share(context, text) { message -> onPaneMessage?.invoke(message) }
            }
            .setNegativeButton(R.string.private_copy_expose_dialog_cancel, null)
            .create()
        Utils.show_dialog_on_ime(dialog, windowToken, this)
    }

    /**
     * Move the field's caret one visual line [up] or down with the platform's own vertical
     * movement (`Selection.moveUp` / `moveDown`, what ArrowKeyMovementMethod runs for DPAD_UP /
     * DOWN in any EditText): the same column on the line above or below, the text's start from
     * the first line and its end from the last, a selection collapsed first. False when the field
     * has no laid-out text yet (the caller falls back to logical lines).
     */
    private fun moveByVisualLine(et: EditText, up: Boolean): Boolean {
        val layout = et.layout ?: return false
        if (layout.lineCount <= 0) return false
        val text = et.text ?: return false
        if (up) android.text.Selection.moveUp(text, layout) else android.text.Selection.moveDown(text, layout)
        editingCursorPosition = et.selectionEnd.coerceIn(0, text.length)
        return true
    }

    /** Send the specified entry to the editor (position in current page). */
    fun paste_entry(pos: Int) {
        // D-10: bounds-guard stale click positions (see pin_entry).
        val entry = paginatedHistory.getOrNull(pos) ?: return
        if (entry.isMedia && entry.mediaPath != null) {
            // Media entry — use commitContent to send to target app. The private marker
            // rides along so the handler can refuse the system-clipboard fallback (ARC-001).
            val success = ClipboardHistoryService.pasteMedia(
                entry.mimeType, entry.mediaPath, entry.isPrivate
            )
            if (!success) {
                val msg = if (entry.isPrivate) {
                    R.string.clipboard_paste_media_private_refused
                } else {
                    R.string.clipboard_paste_media_unsupported
                }
                onPaneMessage?.invoke(context.getString(msg))
            }
        } else {
            // Text entry — use standard commitText path
            ClipboardHistoryService.paste(entry.content)
        }
    }

    /**
     * #156 read-path gating (design §5.5): move a stored entry's text onto the OS clipboard.
     * For a NON-private entry this copies immediately. For a PRIVATE entry it asks first — copying
     * a privately-copied clip to the system clipboard exposes it to the foreground app and other
     * clipboard managers, which is exactly what private copy exists to prevent. The confirm dialog
     * doubles as the discoverability moment for what "private" means. Single owner of the
     * confirm-if-private branch so any future "copy entry" affordance inherits the rule.
     */
    fun copyEntryToSystemClipboard(entry: ClipboardEntry) {
        val clip = systemClipFor(entry) ?: return
        if (entry.isPrivate) {
            confirmPrivateExposure(clip)
        } else {
            writeToSystemClipboard(clip)
        }
    }

    /**
     * What copying [entry] puts on the OS clipboard. A media row copies its FILE as a content
     * URI ([ClipboardMediaManager.systemClipFor], the clip the media paste falls back to); its
     * text is only the file-name label, which a long-press used to copy as text/plain (audit
     * 2026-12-03). Null (with a message) when the media file is gone.
     */
    private fun systemClipFor(entry: ClipboardEntry): ClipData? {
        val mediaPath = entry.mediaPath
        if (!entry.isMedia || mediaPath == null) return ClipData.newPlainText("CleverKeys", entry.content)
        val clip = try {
            ClipboardMediaManager(context).systemClipFor(mediaPath, entry.mimeType)
        } catch (e: Exception) {
            android.util.Log.w("ClipboardHistoryView", "Media copy failed: ${e.message}")
            null
        }
        if (clip == null) onPaneMessage?.invoke(context.getString(R.string.io_error_file_not_found))
        return clip
    }

    /** Ask before putting private [text] on the OS clipboard; writes it only on confirmation. */
    private fun confirmPrivateExposure(text: String) =
        confirmPrivateExposure(ClipData.newPlainText("CleverKeys", text))

    /** Ask before putting a private [clip] on the OS clipboard; writes it only on confirmation. */
    private fun confirmPrivateExposure(clip: ClipData) {
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.private_copy_expose_dialog_title)
            .setMessage(R.string.private_copy_expose_dialog_message)
            .setPositiveButton(R.string.private_copy_expose_dialog_confirm) { _, _ ->
                writeToSystemClipboard(clip)
            }
            .setNegativeButton(R.string.private_copy_expose_dialog_cancel, null)
            .create()
        Utils.show_dialog_on_ime(dialog, windowToken, this)
    }

    /** Actually place [clip] on the OS clipboard + confirm to the user. Only reached after the
     *  private-entry confirmation (or directly for non-private entries). */
    private fun writeToSystemClipboard(clip: ClipData) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as SystemClipboardManager
        clipboard.setPrimaryClip(clip)
        onPaneMessage?.invoke(context.getString(R.string.common_copied_to_clipboard))
    }

    override fun on_clipboard_history_change() {
        // Suppress reload during inline edit to prevent view recreation that would
        // overwrite the user's in-progress text. Deferred reload fires on cancelEdit/save_edit.
        if (isEditing()) return
        // Skip if not attached — onAttachedToWindow will load fresh data
        if (viewScope != null) {
            loadDataAsync()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        if (visibility == VISIBLE) {
            // Suppress reload during edit — same guard as on_clipboard_history_change().
            // Window visibility changes during keyboard redraw would otherwise trigger
            // view recreation that resets the EditText cursor and accumulates TextWatchers.
            if (!isEditing()) {
                loadDataAsync()
            }
        }
    }

    /**
     * Loads clipboard data asynchronously off the UI thread.
     * Cancels any in-flight load to prevent stale data from a previous request
     * overwriting fresher results (e.g., rapid tab switching).
     *
     * #71: This was previously synchronous in update_data(), causing 2-3s UI freezes
     * with large clipboard histories.
     */
    private fun loadDataAsync() {
        // Also the guard that makes listener callbacks from a running action's IO thread inert.
        if (bulkRunning) return
        dataReady = false
        onResultsChanged?.invoke()
        loadJob?.cancel()
        val loadingTab = currentTab
        loadJob = viewScope?.launch {
            var entries = withContext(Dispatchers.IO) {
                val database = ClipboardDatabase.getInstance(context)
                when (loadingTab) {
                    ClipboardTab.HISTORY -> service?.clearExpiredAndGetHistory() ?: emptyList()
                    ClipboardTab.PINNED -> database.getPinnedEntries()
                    ClipboardTab.TODOS -> database.getTodoEntries()
                }.map { service?.measureEntry(it) ?: it }
            }
            // Filter out media entries when text-only mode is active
            if (Config.globalConfig().clipboard_text_only) {
                entries = entries.filter { !it.isMedia }
            }
            acceptLoadedHistory(entries, loadingTab)
        }
    }

    /**
     * Main-thread completion of a load: atomically replace the tab's rows, drop selected rows
     * that vanished or changed, and refilter without resetting page or expand state. Rows of
     * [loadedTab] only reconcile a selection of that same tab, and a load for a tab the view
     * has already left is discarded.
     */
    @androidx.annotation.VisibleForTesting
    internal fun acceptLoadedHistory(entries: List<ClipboardEntry>, loadedTab: ClipboardTab = currentTab) {
        if (loadedTab != currentTab) return
        history = entries
        dataReady = true
        selection?.takeIf { it.tab == loadedTab }?.reconcile(entries)
        // resetView=false: preserve page position and expand states on data reload
        applyFilter(resetView = false)
        tryResumeDraft()
    }

    /**
     * Reload data without updating the UI — used by tag panel to keep backing data fresh
     * so the entry list is current when the panel closes.
     */
    fun reloadInBackground() {
        loadDataAsync()
    }

    /**
     * Force a full data reload and UI update — used by ClipboardManager when tag panel closes.
     * Public wrapper for loadDataAsync().
     */
    fun loadDataForce() {
        loadDataAsync()
    }

    /** Date filter methods */
    fun isDateFilterEnabled(): Boolean = dateFilterEnabled

    fun isDateFilterBefore(): Boolean = dateFilterBefore

    fun getDateFilterTimestamp(): Long = dateFilterTimestamp

    fun setDateFilter(timestamp: Long, isBefore: Boolean) {
        dateFilterEnabled = true
        dateFilterTimestamp = timestamp
        dateFilterBefore = isBefore
        applyFilter()
    }

    fun clearDateFilter() {
        dateFilterEnabled = false
        dateFilterTimestamp = 0
        dateFilterBefore = false
        applyFilter()
    }

    // ─── Private-only filter methods (#156 — all tabs) ───

    /** Enable/disable the private-only filter (show only 🔒 entries). */
    fun setPrivateOnlyFilter(enabled: Boolean) {
        privateOnlyFilter = enabled
        applyFilter()
    }

    /** Whether the private-only filter is currently active. */
    fun isPrivateOnlyFilter(): Boolean = privateOnlyFilter

    // ─── Tag filter methods ───

    /** Set which tags to filter by and whether to match all (AND) or any (OR) */
    fun setTagFilter(selected: Set<String>, matchAll: Boolean) {
        tagFilterSelected = selected
        tagFilterMatchAll = matchAll
        applyFilter()
    }

    /** Currently selected tag filter set */
    fun getTagFilter(): Set<String> = tagFilterSelected

    /** Whether tag filter uses AND (true) or OR (false) semantics */
    fun isTagFilterMatchAll(): Boolean = tagFilterMatchAll

    // ─── Status filter methods (TODOS tab) ───

    /** Set which todo statuses are visible */
    fun setStatusFilter(active: Boolean, planned: Boolean, completed: Boolean) {
        statusFilterActive = active
        statusFilterPlanned = planned
        statusFilterCompleted = completed
        applyFilter()
    }

    /** Current status filter state: (active, planned, completed) */
    fun getStatusFilter(): Triple<Boolean, Boolean, Boolean> =
        Triple(statusFilterActive, statusFilterPlanned, statusFilterCompleted)

    // ─── Combined filter operations ───

    /** Clear all filters (date + private-only + tags + status) and reset to defaults */
    fun clearAllFilters() {
        dateFilterEnabled = false
        dateFilterTimestamp = 0
        dateFilterBefore = false
        sizeMinimum = 0L
        sizeMaximum = null
        privateOnlyFilter = false
        tagFilterSelected = emptySet()
        tagFilterMatchAll = false
        statusFilterActive = true
        statusFilterPlanned = false
        statusFilterCompleted = false
        // Every tab's tags: Clear filters clears what the user set anywhere in the pane.
        tagFiltersByTabField?.clear()
        applyFilter()
    }

    /**
     * Every filter the pane holds (the shown tab's [filterState] plus the other tabs' tags), for the
     * manager to give a rebuilt view (theme change, [ClipboardManager.cleanup]): a filter stays
     * until the user clears it.
     */
    internal fun paneFilters(): ClipboardPaneFilters {
        val byTab = HashMap(tagFiltersByTabField ?: emptyMap<ClipboardTab, Pair<Set<String>, Boolean>>())
        byTab[currentTab] = tagFilterSelected to tagFilterMatchAll
        return ClipboardPaneFilters(filterState(), byTab)
    }

    /** Puts back [saved] from [paneFilters] on this (new) view, for the tab it shows. */
    internal fun restorePaneFilters(saved: ClipboardPaneFilters) {
        tagFiltersByTab.clear()
        tagFiltersByTab.putAll(saved.tagsByTab)
        val own = saved.tagsByTab[currentTab]
        restoreFilters(saved.current.copy(tags = own?.first ?: emptySet(), tagsMatchAll = own?.second ?: false))
    }

    /**
     * The filter settings, for the manager to carry across a rotation's close and reopen
     * ([tribixbite.cleverkeys.clipboard.ClipboardRotationCarry]); [restoreFilters] puts them back.
     */
    internal fun filterState(): tribixbite.cleverkeys.clipboard.ClipboardListFilters =
        tribixbite.cleverkeys.clipboard.ClipboardListFilters(
            dateEnabled = dateFilterEnabled, dateBefore = dateFilterBefore, dateTimestamp = dateFilterTimestamp,
            tags = tagFilterSelected, tagsMatchAll = tagFilterMatchAll,
            statusActive = statusFilterActive, statusPlanned = statusFilterPlanned,
            statusCompleted = statusFilterCompleted,
            privateOnly = privateOnlyFilter, sizeMinimum = sizeMinimum, sizeMaximum = sizeMaximum,
        )

    /**
     * Puts back [filters] from [filterState] (all of them, then one re-filter): a rotation's
     * reopen (on a view that may have been rebuilt) and [restorePaneFilters].
     */
    internal fun restoreFilters(filters: tribixbite.cleverkeys.clipboard.ClipboardListFilters) {
        dateFilterEnabled = filters.dateEnabled
        dateFilterBefore = filters.dateBefore
        dateFilterTimestamp = filters.dateTimestamp
        tagFilterSelected = filters.tags
        tagFilterMatchAll = filters.tagsMatchAll
        statusFilterActive = filters.statusActive
        statusFilterPlanned = filters.statusPlanned
        statusFilterCompleted = filters.statusCompleted
        privateOnlyFilter = filters.privateOnly
        sizeMinimum = filters.sizeMinimum
        sizeMaximum = filters.sizeMaximum
        applyFilter()
    }

    /** Whether any filter is active (non-default state) — used for filter icon tinting */
    fun hasActiveFilters(): Boolean {
        if (sizeMinimum > 0 || sizeMaximum != null) return true
        if (dateFilterEnabled) return true
        if (privateOnlyFilter) return true
        if (tagFilterSelected.isNotEmpty()) return true
        // D-3: the status filter is "active" whenever any status is hidden — INCLUDING the
        // default active-only state. applyFilter's hasStatusFilter uses the same predicate
        // ("the default state IS a filter": it drops planned/completed rows), and the icon
        // tint must agree or a status-cycled todo vanishes with no indicator.
        if (currentTab == ClipboardTab.TODOS) {
            if (!(statusFilterActive && statusFilterPlanned && statusFilterCompleted)) return true
        }
        return false
    }

    /**
     * D-6: the play badge for media that is ACTUALLY animated, per the header-parsing detector
     * (memoized per file). The old heuristic, `gif || (webp && mediaPath != null)`, badged every
     * WebP, because mediaPath is set for all saved media. In an attached pane the file is read on
     * IO, and the badge appears when it is known, if [badge]'s row still shows this file.
     */
    private fun bindPlayBadge(badge: ImageView, entry: ClipboardEntry) {
        val mime = entry.mimeType
        val path = entry.mediaPath?.takeIf { mime == "image/gif" || mime == "image/webp" }
        badge.tag = path
        if (path == null) {
            badge.visibility = GONE
            return
        }
        val known = animatedCache[path]
        val reader = service
        val scope = viewScope
        if (known == null && scope != null) {
            badge.visibility = GONE
            scope.launch {
                val animated = withContext(Dispatchers.IO) { reader?.isMediaAnimated(path, mime) ?: false }
                animatedCache[path] = animated
                if (animated && badge.tag == path) badge.visibility = VISIBLE
            }
            return
        }
        val animated = known ?: (reader?.isMediaAnimated(path, mime) ?: false).also { animatedCache[path] = it }
        badge.visibility = if (animated) VISIBLE else GONE
    }

    /**
     * Cycle todo status: active → planned → completed → active.
     * Updates via service (which notifies DB + triggers UI refresh).
     */
    private fun cycleTodoStatus(entry: ClipboardEntry) {
        val next = when (entry.todoStatus) {
            TodoEntry.STATUS_ACTIVE -> TodoEntry.STATUS_PLANNED
            TodoEntry.STATUS_PLANNED -> TodoEntry.STATUS_COMPLETED
            TodoEntry.STATUS_COMPLETED -> TodoEntry.STATUS_ACTIVE
            else -> TodoEntry.STATUS_ACTIVE
        }
        service?.setTodoStatus(entry.content, next, entry.rowId)
        loadDataAsync()
    }

    // ─── Swipe-to-delete gesture (GH #175 part 2) ───
    // Observed in dispatchTouchEvent, so it sees every event whether a row's text/button or the
    // list itself took the DOWN. Nothing changes until ClipboardSwipePolicy classifies the drag
    // as horizontal past the touch slop: taps, long-presses and vertical scrolling are exactly
    // as before. Once horizontal, the children get a CANCEL (no click or long-press fires), the
    // parent ScrollView is told not to intercept, and the row follows the finger.
    private var swipeTracker: ClipboardSwipeTracker? = null
    private var swipeVelocity: VelocityTracker? = null
    private var swipeRow: View? = null
    private var swipeEntry: ClipboardEntry? = null
    private var swipeClaimed = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // A drag on a row's reorder handle owns the whole gesture (no swipe, click or scroll).
        if (handleReorderTouch(ev)) return true
        // A new touch decides anew which line a caret at a wrap belongs to ([holdTouchedLineEnd]).
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) holdLineEnd(null, 0, 0)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> beginRowSwipe(ev)
            MotionEvent.ACTION_POINTER_DOWN ->
                // A second finger is a pinch or a mistake: a claimed swipe springs back.
                if (swipeTracker?.active == true) {
                    val claimed = swipeClaimed
                    abandonRowSwipe(springBack = true)
                    if (claimed) return true
                }
            MotionEvent.ACTION_MOVE -> if (moveRowSwipe(ev)) return true
            MotionEvent.ACTION_UP -> if (swipeClaimed) {
                finishRowSwipe(ev)
                return true
            }
            MotionEvent.ACTION_CANCEL -> if (swipeClaimed) {
                abandonRowSwipe(springBack = true)
                return true
            }
        }
        val handled = super.dispatchTouchEvent(ev)
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            abandonRowSwipe(springBack = false)
        }
        if (action == MotionEvent.ACTION_UP) holdTouchedLineEnd(ev)
        return handled
    }

    /**
     * A touch that ended on the edit field with the caret at the first offset of a line the text
     * wrapped onto inside a word, and the finger on the line ABOVE: the user put the caret at
     * that line's end (a tap or a caret drag there, `ClipboardEditField` / `SoftWrapTap`), so
     * the keyboard's Home, End, up and down treat it as that line's ([heldLineEnd]). A finger on
     * the caret's own line (a tap at that line's start) leaves it there.
     */
    private fun holdTouchedLineEnd(ev: MotionEvent) {
        val et = activeEditingEditText ?: return
        val layout = et.layout ?: return
        val text = et.text ?: return
        val caret = et.selectionStart
        if (caret <= 0 || caret != et.selectionEnd || caret > text.length || layout.lineCount < 2) return
        val location = IntArray(2).also { et.getLocationOnScreen(it) }
        val x = ev.rawX - location[0]
        val y = ev.rawY - location[1]
        if (x < 0 || x > et.width || y < 0 || y > et.height) return
        val caretLine = layout.getLineForOffset(caret)
        val touchLine = layout.getLineForVertical((y - et.totalPaddingTop + et.scrollY).toInt())
        val atLineEnd = ClipboardEditLineJump.touchLeftLineEnd(
            caret = caret,
            caretLine = caretLine,
            caretLineStart = layout.getLineStart(caretLine),
            touchLine = touchLine,
            charBefore = text[caret - 1],
        )
        if (atLineEnd) holdLineEnd(ClipboardEditLineJump.Target(caret, endOfWrappedLine = true), caret, caret)
    }

    /** Start tracking a possible swipe on the row under the finger, if a swipe may start now. */
    private fun beginRowSwipe(ev: MotionEvent) {
        abandonRowSwipe(springBack = false)
        val allowed = ClipboardSwipePolicy.swipeAllowed(
            settingEnabled = Config.globalConfig().clipboard_swipe_delete_enabled,
            selecting = selection != null,
            editing = isEditing(),
            tagMode = false,  // the tag panel replaces this list; no row is reachable
            bulkRunning = bulkRunning,
        )
        if (!allowed) return
        val pos = pointToPosition(ev.x.toInt(), ev.y.toInt())
        if (pos == INVALID_POSITION) return
        val entry = paginatedHistory.getOrNull(pos) ?: return
        val row = getChildAt(pos - firstVisiblePosition) ?: return
        val tracker = swipeTracker ?: ClipboardSwipeTracker(
            touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
            flingVelocity = ClipboardSwipePolicy.flingVelocityPx(resources.displayMetrics.density),
        ).also { swipeTracker = it }
        tracker.down(ev.rawX, ev.rawY)
        swipeRow = row
        swipeEntry = entry
        swipeVelocity = (swipeVelocity ?: VelocityTracker.obtain()).also {
            it.clear()
            it.addMovement(ev)
        }
    }

    /** Feed a move; returns true when the move belongs to a claimed swipe (consumed here). */
    private fun moveRowSwipe(ev: MotionEvent): Boolean {
        val tracker = swipeTracker?.takeIf { it.active } ?: return false
        val row = swipeRow ?: return false
        swipeVelocity?.addMovement(ev)
        if (tracker.move(ev.rawX, ev.rawY)) {
            swipeClaimed = true
            // From now on neither the ScrollView nor any ancestor may steal the gesture.
            parent?.requestDisallowInterceptTouchEvent(true)
            // Cancel the children's pending click / long-press / pressed state.
            val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
        }
        if (swipeClaimed) {
            row.translationX = tracker.dx
            row.alpha = ClipboardSwipePolicy.alpha(tracker.dx, row.width.toFloat())
            return true
        }
        // Classified vertical: stop watching so the scroll proceeds untouched.
        if (tracker.axis == ClipboardSwipePolicy.Axis.VERTICAL) abandonRowSwipe(springBack = false)
        return false
    }

    /** Release of a claimed swipe: commit past the threshold or on a fling, else spring back. */
    private fun finishRowSwipe(ev: MotionEvent) {
        val tracker = swipeTracker
        val row = swipeRow
        val entry = swipeEntry
        val velocity = swipeVelocity
        var velocityX = 0f
        if (velocity != null) {
            velocity.addMovement(ev)
            velocity.computeCurrentVelocity(VELOCITY_UNITS_PER_SECOND)
            velocityX = velocity.xVelocity
        }
        val commit = tracker != null && row != null &&
            tracker.release(velocityX, row.width.toFloat())
        // The row is hidden by the refilter; getView resets the recycled row's offset.
        if (commit && entry != null && deferDelete(entry)) {
            resetRowSwipeState()
        } else {
            abandonRowSwipe(springBack = true)
        }
    }

    /** Drop the gesture; a claimed row animates back into place when [springBack]. */
    private fun abandonRowSwipe(springBack: Boolean) {
        val row = swipeRow
        if (springBack && swipeClaimed && row != null) {
            row.animate().translationX(0f).alpha(1f).setDuration(SPRING_BACK_MS).start()
        }
        swipeTracker?.cancel()
        resetRowSwipeState()
    }

    private fun resetRowSwipeState() {
        swipeRow = null
        swipeEntry = null
        swipeClaimed = false
        swipeVelocity?.recycle()
        swipeVelocity = null
    }

    // ─── Reorder drag (2026-10-27) ───
    // A DOWN on a row's visible handle (icon ± REORDER_HANDLE_SLOP_DP, full row height) starts
    // the drag at once — no long press, so it never competes with long-press copy, and the
    // swipe tracker never sees the gesture. The pane's ScrollView is told not to intercept; the
    // row follows the finger (raised, opaque), a line marks where it will land, and holding it
    // within REORDER_EDGE_DP of the pane's top or bottom scrolls the pane. Release writes the
    // move through moveEntryTo; CANCEL (or a data change mid-drag) puts the row back unchanged.
    // On a dimmed handle (search or filter active) the gesture only explains why, and is
    // swallowed so the row does not also expand.

    /** One drag in progress: [index] is the row's position in the current page. */
    private class ReorderDrag(
        val entry: ClipboardEntry,
        val row: View,
        val index: Int,
        val startRawY: Float,
        val startScrollY: Int,
        var lastRawY: Float,
        var dropIndex: Int,
    )

    private var reorderDrag: ReorderDrag? = null

    /** A dimmed-handle gesture is being swallowed until its UP / CANCEL. */
    private var reorderTouchSwallowed = false

    // Lazily created: Objenesis-built test views skip property initializers.
    private var autoScrollRunnable: Runnable? = null
    private var dropLinePaint: android.graphics.Paint? = null

    /** Show, dim or hide the row's [handle] and bind its TalkBack moves for [entry]. */
    private fun bindReorderHandle(handle: View?, textView: TextView, entry: ClipboardEntry) {
        val availability = reorderAvailability()
        if (availability == ClipboardReorderPolicy.Availability.HIDDEN) {
            handle?.visibility = GONE
        } else {
            handle?.visibility = VISIBLE
            handle?.alpha = if (availability == ClipboardReorderPolicy.Availability.AVAILABLE) 1f
                else REORDER_HANDLE_DIMMED_ALPHA
        }
        bindMoveAccessibilityActions(
            textView, handle, entry.takeIf { availability == ClipboardReorderPolicy.Availability.AVAILABLE }
        )
    }

    /**
     * Route a touch to the reorder drag. Returns true when the event belongs to a drag (or to
     * a swallowed dimmed-handle gesture) and must not reach the rows or the swipe tracker.
     */
    private fun handleReorderTouch(ev: MotionEvent): Boolean {
        val drag = reorderDrag
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                reorderTouchSwallowed = false
                if (drag != null) finishReorderDrag(drag, commit = false)
                val (pos, row) = reorderHandleHit(ev) ?: return false
                when (reorderAvailability()) {
                    ClipboardReorderPolicy.Availability.AVAILABLE -> startReorderDrag(pos, row, ev)
                    ClipboardReorderPolicy.Availability.FILTERED -> {
                        reorderTouchSwallowed = true
                        onReorderUnavailable?.invoke()
                    }
                    ClipboardReorderPolicy.Availability.HIDDEN -> return false
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (drag == null) return reorderTouchSwallowed
                drag.lastRawY = ev.rawY
                updateReorderDrag(drag)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (drag != null) {
                    finishReorderDrag(drag, commit = ev.actionMasked == MotionEvent.ACTION_UP)
                    return true
                }
                val swallowed = reorderTouchSwallowed
                reorderTouchSwallowed = false
                return swallowed
            }
            // A second finger during a drag is ignored; the first one still owns the row.
            else -> return drag != null || reorderTouchSwallowed
        }
    }

    /** The (page position, row) whose visible handle is under the touch, or null. */
    private fun reorderHandleHit(ev: MotionEvent): Pair<Int, View>? {
        val pos = pointToPosition(ev.x.toInt(), ev.y.toInt())
        if (pos == INVALID_POSITION || paginatedHistory.getOrNull(pos) == null) return null
        val row = getChildAt(pos - firstVisiblePosition) ?: return null
        val handle = row.findViewById<View?>(R.id.clipboard_entry_drag_handle) ?: return null
        if (handle.visibility != VISIBLE) return null
        val slop = REORDER_HANDLE_SLOP_DP * resources.displayMetrics.density
        val left = row.left + handle.left - slop
        val right = row.left + handle.right + slop
        return if (ev.x in left..right) pos to row else null
    }

    private fun startReorderDrag(pos: Int, row: View, ev: MotionEvent) {
        abandonRowSwipe(springBack = false)
        // From the DOWN on, the pane's ScrollView must not turn this gesture into a scroll.
        parent?.requestDisallowInterceptTouchEvent(true)
        val density = resources.displayMetrics.density
        row.animate().cancel()
        row.translationZ = REORDER_DRAG_ELEVATION_DP * density
        row.setBackgroundColor(dragRowColor())
        row.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        reorderDrag = ReorderDrag(
            entry = paginatedHistory[pos], row = row, index = pos,
            startRawY = ev.rawY, startScrollY = reorderScrollParent()?.scrollY ?: 0,
            lastRawY = ev.rawY, dropIndex = pos - firstVisiblePosition,
        )
        invalidate()
    }

    /** Follow the finger, recompute the drop slot and keep the edge auto-scroll going. */
    private fun updateReorderDrag(drag: ReorderDrag) {
        val scrollDelta = (reorderScrollParent()?.scrollY ?: 0) - drag.startScrollY
        val row = drag.row
        val dy = ClipboardReorderPolicy.dragOffset(drag.lastRawY - drag.startRawY + scrollDelta, row.top, row.bottom, height)
        row.translationY = dy
        val count = childCount
        val tops = List(count) { getChildAt(it).top }
        val bottoms = List(count) { getChildAt(it).bottom }
        drag.dropIndex = ClipboardReorderPolicy.dropIndex(
            tops, bottoms, drag.index - firstVisiblePosition, row.top + dy + row.height / 2f
        )
        invalidate()
        scheduleReorderAutoScroll(drag)
    }

    /** Pixels the pane should scroll this frame for the finger's place in it. */
    private fun reorderAutoScrollStep(drag: ReorderDrag, scroll: android.widget.ScrollView): Int {
        val location = IntArray(2)
        scroll.getLocationOnScreen(location)
        val density = resources.displayMetrics.density
        val step = ClipboardReorderPolicy.autoScrollStep(
            fingerY = drag.lastRawY - location[1],
            viewportHeight = scroll.height.toFloat(),
            edge = REORDER_EDGE_DP * density,
            maxStep = REORDER_MAX_SCROLL_DP * density,
        )
        return if (step != 0 && scroll.canScrollVertically(step)) step else 0
    }

    private fun scheduleReorderAutoScroll(drag: ReorderDrag) {
        val runnable = autoScrollRunnable ?: Runnable { stepReorderAutoScroll() }.also { autoScrollRunnable = it }
        removeCallbacks(runnable)
        val scroll = reorderScrollParent() ?: return
        if (reorderAutoScrollStep(drag, scroll) != 0) postOnAnimation(runnable)
    }

    /** One auto-scroll frame; [updateReorderDrag] schedules the next while still at an edge. */
    private fun stepReorderAutoScroll() {
        val drag = reorderDrag ?: return
        val scroll = reorderScrollParent() ?: return
        val step = reorderAutoScrollStep(drag, scroll)
        if (step == 0) return
        scroll.scrollBy(0, step)
        updateReorderDrag(drag)
    }

    /** Put the dragged row back; with [commit], move its entry to the drop slot. */
    private fun finishReorderDrag(drag: ReorderDrag, commit: Boolean) {
        autoScrollRunnable?.let { removeCallbacks(it) }
        reorderDrag = null
        val row = drag.row
        row.translationY = 0f
        row.translationZ = 0f
        row.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        invalidate()
        if (!commit) return
        val offset = pageOffset()
        val from = drag.index - firstVisiblePosition
        if (drag.dropIndex != from) moveEntryTo(drag.entry, offset + drag.dropIndex)
    }

    /** Index in [filteredHistory] of the current page's first row. */
    private fun pageOffset(): Int = if (filteredHistory.size > ITEMS_PER_PAGE) currentPage * ITEMS_PER_PAGE else 0

    /** The pane's ScrollView around this list, which a drag auto-scrolls. */
    private fun reorderScrollParent(): android.widget.ScrollView? {
        var p = parent
        while (p != null) {
            if (p is android.widget.ScrollView) return p
            p = p.parent
        }
        return null
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        super.dispatchDraw(canvas)
        val drag = reorderDrag ?: return
        // The drop line: above the row the dragged one will precede (below the last row).
        val from = drag.index - firstVisiblePosition
        if (drag.dropIndex == from) return  // dropping where it started
        val others = (0 until childCount).filter { it != from }.map { getChildAt(it) }
        if (others.isEmpty()) return
        val y = if (drag.dropIndex < others.size) others[drag.dropIndex].top else others.last().bottom
        val half = REORDER_DROP_LINE_DP * resources.displayMetrics.density / 2f
        val paint = dropLinePaint ?: android.graphics.Paint().also { dropLinePaint = it }
        paint.color = labelColor()
        canvas.drawRect(0f, y - half, width.toFloat(), y + half, paint)
    }

    /**
     * TalkBack equivalent of the swipe: a "Delete" custom action on the row's text, which is the
     * row's focus stop, through the same deferred path (Undo appears in the result row). Not
     * gated by the swipe setting: that setting prevents accidental swipes, and a custom action
     * is always deliberate. One delegate per list, shared by every row; the row's entry rides in
     * the text view's tag, rebound on every getView, so a recycled row never acts on another
     * entry. [entry] null removes the action (edit and selection rows have their own deletes).
     */
    private fun bindDeleteAccessibilityAction(textView: TextView, entry: ClipboardEntry?) {
        textView.setTag(R.id.clipboard_entry_delete, entry)
        bindRowAccessibilityDelegate(textView)
    }

    /**
     * Reordering's accessibility equivalent: "Move up / Move down / Move to top" on the row
     * text and on the handle, for [entry] (null removes them). Which moves are offered is
     * decided when TalkBack asks, from the current results.
     */
    private fun bindMoveAccessibilityActions(textView: TextView, handle: View?, entry: ClipboardEntry?) {
        textView.setTag(R.id.clipboard_entry_drag_handle, entry)
        bindRowAccessibilityDelegate(textView)
        handle?.setTag(R.id.clipboard_entry_drag_handle, entry)
        handle?.let { bindRowAccessibilityDelegate(it) }
    }

    /** The shared delegate on [host] while it carries an entry tag; none otherwise. */
    private fun bindRowAccessibilityDelegate(host: View) {
        val tagged = host.getTag(R.id.clipboard_entry_delete) is ClipboardEntry ||
            host.getTag(R.id.clipboard_entry_drag_handle) is ClipboardEntry
        host.accessibilityDelegate = if (!tagged) null
            else deleteActionDelegate ?: RowActionDelegate().also { deleteActionDelegate = it }
    }

    // Created on first bind (Objenesis-built test views inject their own).
    private var deleteActionDelegate: View.AccessibilityDelegate? = null

    /** Adds the row's custom actions ([rowAccessibilityActions]) and runs them. */
    private inner class RowActionDelegate : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            for ((id, label) in rowAccessibilityActions(host)) {
                info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(id, context.getString(label)))
            }
        }

        override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
            val toDelete = host.getTag(R.id.clipboard_entry_delete) as? ClipboardEntry
            if (action == R.id.clipboard_entry_delete && toDelete != null) return deferDelete(toDelete)
            val move = moveActionForId(action)
            val toMove = host.getTag(R.id.clipboard_entry_drag_handle) as? ClipboardEntry
            if (move != null && toMove != null) return performMoveAction(toMove, move)
            return super.performAccessibilityAction(host, action, args)
        }
    }

    /**
     * #130: paints one entry row with the active runtime theme's colors. Rows inflate
     * under the base XML style (wrong ?attr values for runtime themes), so the label
     * color is applied to the entry text and every action button's background tint
     * (the buttons are plain Views styled with `?attr/colorLabel` backgroundTint), and
     * the sub-label color to the provenance line. No-op when no runtime theme is active.
     */
    private fun applyRuntimeRowColors(row: View, textView: TextView, provenanceView: TextView) {
        val rc = runtimeColors ?: return
        if (rc.label != 0) {
            textView.setTextColor(rc.label)
            val tint = android.content.res.ColorStateList.valueOf(rc.label)
            for (id in ENTRY_BUTTON_IDS) {
                row.findViewById<View?>(id)?.backgroundTintList = tint
            }
        }
        if (rc.subLabel != 0) {
            provenanceView.setTextColor(rc.subLabel)
            (row.findViewById<View?>(R.id.clipboard_entry_edit_page_label) as? TextView)?.setTextColor(rc.subLabel)
        }
    }

    /**
     * Render one row in selection mode. Every tap target on the row toggles the same identity
     * (the entry object captured here, never a list position). The checkbox carries the
     * accessible name and checked state, so the text is hidden from TalkBack to avoid a
     * second, action-less focus stop for the same clipping.
     */
    private fun bindSelectionRow(
        row: View,
        entry: ClipboardEntry,
        textView: TextView,
        selectBox: CheckBox,
        thumbnailContainer: View,
    ) {
        val checked = isEntrySelected(entry)
        selectBox.visibility = VISIBLE
        selectBox.isChecked = checked
        selectBox.contentDescription =
            context.getString(
                R.string.clipboard_select_entry_descr,
                ClipboardPreviewPolicy.cut(entry.content, SELECTION_LABEL_CHARS, maxLines = 1).text
            )
        runtimeColors?.label?.takeIf { it != 0 }?.let {
            selectBox.buttonTintList = android.content.res.ColorStateList.valueOf(it)
        }
        val toggle = View.OnClickListener { toggleSelection(entry) }
        selectBox.setOnClickListener(toggle)
        textView.setOnClickListener(toggle)
        thumbnailContainer.setOnClickListener(toggle)
        // Long-press copies in normal mode; in selection mode it must not leak a clip to the
        // OS clipboard by accident, so it toggles like a tap.
        textView.setOnLongClickListener { toggleSelection(entry); true }
        textView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        textView.maxLines = if (entry.isMedia) 2 else 1
        textView.ellipsize = android.text.TextUtils.TruncateAt.END
        // Selected rows are tinted as well as checked, so the state is not colour-only
        // or checkbox-only.
        row.setBackgroundColor(if (checked) selectedRowColor() else android.graphics.Color.TRANSPARENT)
    }

    /** Return a (possibly recycled) row to its non-selection state. */
    private fun resetSelectionRow(row: View, textView: TextView, selectBox: CheckBox) {
        selectBox.visibility = GONE
        selectBox.setOnClickListener(null)
        textView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        row.setBackgroundColor(android.graphics.Color.TRANSPARENT)
    }

    /** "Showing the first N of M characters…" for an expanded row whose preview was cut. */
    private fun truncationNote(content: String, preview: ClipboardPreviewPolicy.Preview): String {
        val (shown, total) = ClipboardPreviewPolicy.codePointCounts(content, preview)
        val numbers = java.text.NumberFormat.getIntegerInstance()
        return context.getString(
            R.string.clipboard_entry_preview_truncated, numbers.format(shown), numbers.format(total)
        )
    }

    /** Translucent label colour (runtime theme aware) behind selected rows. */
    private fun selectedRowColor(): Int =
        androidx.core.graphics.ColorUtils.setAlphaComponent(labelColor(), SELECTED_ROW_ALPHA)

    /** The effective label colour (runtime theme aware); also the reorder drop line. */
    private fun labelColor(): Int = themeColor(R.attr.colorLabel, runtimeColors?.label ?: 0, android.graphics.Color.WHITE)

    /**
     * Opaque keyboard background behind a dragged row, so the rows it passes do not show through.
     * Forced opaque: theme keyboard colours may be translucent (Saga 2026-10-27, the lifted row
     * showed the text of the row under it).
     */
    private fun dragRowColor(): Int = androidx.core.graphics.ColorUtils.setAlphaComponent(
        themeColor(R.attr.colorKeyboard, runtimeColors?.keyboardBackground ?: 0, android.graphics.Color.DKGRAY), 0xFF
    )

    private fun themeColor(attr: Int, runtimeColor: Int, fallback: Int): Int {
        val typed = android.util.TypedValue()
        val xml = if (context.theme.resolveAttribute(attr, typed, true)) typed.data else null
        return ClipboardPaneThemePolicy.effectiveColor(
            isRuntimeTheme = runtimeColors != null,
            runtimeColor = runtimeColor,
            xmlResolved = xml,
            fallback = fallback
        )
    }

    inner class ClipboardEntriesAdapter : BaseAdapter() {
        override fun getCount(): Int = paginatedHistory.size

        override fun getItem(pos: Int): Any = paginatedHistory[pos]

        /**
         * Out-of-range positions get [android.widget.AdapterView.INVALID_ROW_ID] instead of a
         * throw. ListView asks for ids at positions it remembered earlier: a `FocusSelector`
         * posted by a layout runs `setSelectionFromTop(pos)` → `getItemId(pos)` without checking
         * the count, so deleting the only row while it is being edited (rows now empty, the
         * relayout not yet run) threw IndexOutOfBounds on the main thread and took the keyboard
         * down (CI instrumented run 47429130978, ClipboardLongEntryEditTest, 2026-12-04).
         */
        override fun getItemId(pos: Int): Long =
            paginatedHistory.getOrNull(pos)?.hashCode()?.toLong()
                ?: android.widget.AdapterView.INVALID_ROW_ID

        override fun getView(pos: Int, v: View?, parent: ViewGroup): View {
            val view = v ?: View.inflate(context, R.layout.clipboard_history_entry, null)
            // A recycled row may carry a swipe offset or a running spring-back: rebind upright,
            // except the row the finger is dragging right now (its next move re-applies it).
            if (view !== swipeRow || !swipeClaimed) {
                view.animate().cancel()
                view.translationX = 0f
                view.alpha = 1f
            }
            // Same for a reorder drag's lift and offset, except on the row being dragged.
            if (view !== reorderDrag?.row) {
                view.translationY = 0f
                view.translationZ = 0f
            }

            val entry = paginatedHistory[pos]
            val text = entry.content
            val textView = view.findViewById<TextView>(R.id.clipboard_entry_text)
            val editField = view.findViewById<EditText>(R.id.clipboard_entry_edit_field)
            // D-7: inline save_edit failure line (Toasts are invisible in IME context)
            val editErrorView = view.findViewById<TextView>(R.id.clipboard_entry_edit_error)
            val expandButton = view.findViewById<View>(R.id.clipboard_entry_expand)
            val editButton = view.findViewById<View>(R.id.clipboard_entry_edit)
            val primaryButtons = view.findViewById<LinearLayout>(R.id.clipboard_entry_primary_buttons)
            val editButtons = view.findViewById<LinearLayout>(R.id.clipboard_entry_edit_buttons)
            val deleteRow = view.findViewById<LinearLayout>(R.id.clipboard_entry_delete_row)
            val secondaryButtons = view.findViewById<LinearLayout>(R.id.clipboard_entry_secondary_buttons)
            val thumbnailContainer = view.findViewById<FrameLayout>(R.id.clipboard_entry_thumbnail_container)
            val thumbnailView = view.findViewById<ImageView>(R.id.clipboard_entry_thumbnail)
            val playBadge = view.findViewById<ImageView>(R.id.clipboard_entry_play_badge)
            // #156: 🔒 badge — VISIBLE only for entries copied privately (never on the OS clipboard).
            val privateBadge = view.findViewById<TextView>(R.id.clipboard_entry_private_badge)
            // #156 / ARC-011: "Private copy · via <app>" — expanded rows only (design §8).
            val provenanceView = view.findViewById<TextView>(R.id.clipboard_entry_provenance)

            // Secondary row buttons (shown on tap-expand, tab-specific)
            val pinButton = view.findViewById<View>(R.id.clipboard_entry_addpin)
            val unpinButton = view.findViewById<View>(R.id.clipboard_entry_unpin)
            val todoButton = view.findViewById<View>(R.id.clipboard_entry_addtodo)
            val doneButton = view.findViewById<View>(R.id.clipboard_entry_done)
            val statusButton = view.findViewById<View>(R.id.clipboard_entry_status)
            val tagsButton = view.findViewById<View>(R.id.clipboard_entry_tags)
            // Delete is in the edit_buttons row (only visible during edit mode)
            val deleteButton = view.findViewById<View>(R.id.clipboard_entry_delete)
            // Selection-mode checkbox (GONE outside selection mode)
            val selectBox = view.findViewById<CheckBox>(R.id.clipboard_entry_select)
            // Reorder handle (Pinned / To-dos, normal mode only; 2026-10-27)
            val dragHandle = view.findViewById<View?>(R.id.clipboard_entry_drag_handle)

            // #130: under a runtime theme, override the row's base-style ?attr colors
            // (entry text + button tints) with the active theme's — same colors the pane
            // chrome and the keyboard itself use. Runs on every getView so recycled rows
            // are correct too. No-op for XML-style themes (runtimeColors == null).
            applyRuntimeRowColors(view, textView, provenanceView)

            // Bug #2 fix: match by content identity, not list position — survives list shifts
            val isEditingThis = isEditingEntry(entry)

            // Rows bind a bounded preview, never the full text (Saga 2026-10-26, todo 22 a):
            // a TextView line-breaks ALL of its text even when it shows one ellipsized line, so
            // ~0.5 MB entries blocked the main thread ~50 s per bind (pane open, Select mode)
            // and a tap meanwhile was an ANR. Select mode always shows rows collapsed. Paste,
            // copy and the editor still use entry.content.
            val isExpanded = selection == null && expandedStates[expandedKey(entry)] == true
            val preview = ClipboardPreviewPolicy.forRow(text, isExpanded)
            val previewNote = if (isExpanded && preview.truncated) truncationNote(text, preview) else null

            // ── Edit mode: show EditText + save/cancel, hide normal UI ──
            if (isEditingThis) {
                textView.visibility = GONE
                editField.visibility = VISIBLE
                primaryButtons.visibility = GONE
                editButtons.visibility = VISIBLE
                deleteRow.visibility = VISIBLE
                secondaryButtons.visibility = GONE
                thumbnailContainer.visibility = GONE
                playBadge.visibility = GONE
                privateBadge.visibility = GONE  // #156: hidden during edit
                provenanceView.visibility = GONE  // ARC-011: hidden during edit
                // Edit and selection are mutually exclusive; reset recycled selection rows.
                resetSelectionRow(view, textView, selectBox)
                bindDeleteAccessibilityAction(textView, null)  // edit mode has its own delete
                dragHandle?.visibility = GONE  // no reordering while editing
                bindMoveAccessibilityActions(textView, dragHandle, null)

                // D-7: render any pending save failure inline; cleared when the user types.
                val errRes = editingErrorRes
                if (errRes != null) {
                    editErrorView.setText(errRes)
                    editErrorView.visibility = VISIBLE
                } else {
                    editErrorView.visibility = GONE
                }

                // Paged edit: "Page N of M" + prev/next above the field (GONE otherwise).
                bindEditPager(view)
                fitEditFieldHeight(editField)
                // The capped field scrolls its own text: a drag inside it must not scroll the pane.
                editField.setOnTouchListener(EditFieldScrollTouch)

                // The previous bind's TextWatcher comes off BEFORE this bind's setText. setText
                // always notifies the watchers (even with unchanged text), and that watcher's
                // "the user typed, retire the error" branch cleared editingErrorRes and hid the
                // line in the same re-bind showEditError uses to show it: every refused save
                // looked like a dead checkmark (maintainer 2026-11-26). Tag-based, so a recycled
                // field never accumulates watchers.
                @Suppress("UNCHECKED_CAST")
                (editField.getTag(R.id.clipboard_entry_edit_field) as? android.text.TextWatcher)?.let {
                    editField.removeTextChangedListener(it)
                    editField.setTag(R.id.clipboard_entry_edit_field, null)
                }

                // Bug #3 fix: use in-progress text (not DB content) to survive view recreation.
                // Always set text+visibility — needed for correct height during measurement.
                // Never the full text of a paged entry: only its current page (todo 22).
                val displayText = editingInProgressText ?: text
                // The caret to put back, read BEFORE setText: the field reports every selection
                // change (ClipboardEditField.selectionListener), setText's reset to 0 included.
                val cursorPos = editingCursorPosition ?: displayText.length
                editField.setText(displayText)

                // Restore cursor after setText (which resets to 0). Must run on EVERY
                // getView call, not just first render — ListView re-getViews after height
                // changes and the cursor would jump to 0 without this.
                editField.setSelection(cursorPos.coerceIn(0, displayText.length))
                // From here on the field's own caret moves (a tap, a handle drag, a long press)
                // are the tracked caret too, so the next re-bind keeps them (maintainer
                // 2026-11-26: a refused save's re-bind put the caret back where the keyboard had
                // last moved it).
                (editField as? ClipboardEditField)?.selectionListener = { _, end -> onEditFieldSelectionChanged(end) }
                // The field's text toolbar (long press, double tap, the Paste bubble) cuts, copies
                // and pastes through the editor's own paths ([onEditFieldMenuItem]).
                val boundPrivate = editingIsPrivate
                (editField as? ClipboardEditField)?.textMenuHandler = { id -> onEditFieldMenuItem(id, boundPrivate) }
                // A private entry's selection leaves the IME only through those confirmations:
                // no other app's toolbar action, no text classifier, no drag out (#156).
                (editField as? ClipboardEditField)?.guardsPrivateText = editingIsPrivate

                // Save button state — reflects current content on every render
                val saveButton = view.findViewById<View>(R.id.clipboard_entry_save)
                // A paged entry may be saved with a blank page when other pages hold text
                // (othersBlank is computed per page move, not per keystroke).
                val othersHaveText = editingPages?.othersBlank == false
                val canSaveNow = othersHaveText || displayText.isNotBlank()
                saveButton.isEnabled = canSaveNow
                saveButton.alpha = if (canSaveNow) 1.0f else 0.3f

                // Click listeners: setOnClickListener replaces previous, no accumulation.
                // Must be set on every getView because ListView may provide a recycled view
                // with different button widget instances than the initial render.
                saveButton.setOnClickListener { save_edit() }
                view.findViewById<View>(R.id.clipboard_entry_cancel).setOnClickListener { cancelEdit() }
                deleteButton.setOnClickListener { delete_entry(pos) }

                // TextWatcher: tag-based management prevents accumulation on view recycling. The
                // previous bind's watcher on THIS editField was removed above, before setText;
                // add this bind's (it captures this row's save button and error line).
                val watcher = object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: android.text.Editable?) {
                        editingInProgressText = s?.toString()
                        // D-7: the user is addressing the failed save — retire the error line.
                        if (editingErrorRes != null) {
                            editingErrorRes = null
                            editErrorView.visibility = GONE
                        }
                        // NOTE: Do NOT update editingCursorPosition here.
                        // setText() resets cursor to 0 before our setSelection() corrects it.
                        // The TextWatcher fires between those two calls, capturing the wrong
                        // position (0). Cursor is tracked explicitly in insertEditText/backspace/etc.
                        val canSave = othersHaveText || !s.isNullOrBlank()
                        saveButton.isEnabled = canSave
                        saveButton.alpha = if (canSave) 1.0f else 0.3f
                    }
                }
                editField.addTextChangedListener(watcher)
                editField.setTag(R.id.clipboard_entry_edit_field, watcher)
                editingTextWatcher = watcher

                // CRITICAL: Only cache editingEditText on first real render.
                // ListView.measureHeightOfChildren() calls getView() with SCRAP views for
                // height calculation after a newline changes the EditText height.
                // activeEditingEditText property recovers from stale scrap references,
                // but preventing the theft in the first place is the primary defense.
                if (editingEditText == null) {
                    editingEditText = editField
                }

                // Long entries (soak bug 2026-10-25): the row grows with its text inside the
                // pane's ScrollView, and TextView only scrolls its caret into view
                // (bringPointIntoView → requestRectangleOnScreen → the ScrollView) and draws it
                // while it has focus. Unfocused, a caret past the pane's bottom took every typed
                // character out of sight. View focus inside the IME window does not take window
                // focus from the app, so the keyboard stays up (tapping the field already focused
                // it on device). Posted, so a scrap measurement view (never attached) is skipped.
                // The keyboard is the input method: focusing must not ask the platform for one
                // (showSoftInputOnFocus has no public XML attribute).
                editField.showSoftInputOnFocus = false
                editField.post {
                    // A resumed draft's selection range, once, on the field the user sees.
                    if (editField === activeEditingEditText) applyPendingEditSelection(editField)
                    if (editField === activeEditingEditText && !editField.isFocused) {
                        editField.requestFocus()
                        // The focus scroll brings the field into view, not the controls above it:
                        // the pager of a paged edit (todo 22) and ✓ / ✕, which a reopened draft
                        // left partly under the pane's header (r34). Posted again so it runs
                        // after any layout the focus scroll waits for.
                        editField.post { revealEditControls(view) }
                    }
                }

                return view
            }

            // ── Normal mode: standard rendering ──
            textView.visibility = VISIBLE
            editField.visibility = GONE
            view.findViewById<View?>(R.id.clipboard_entry_edit_pager)?.visibility = GONE  // recycled edit rows
            editErrorView.visibility = GONE  // D-7: recycled edit rows must not leak the error line
            primaryButtons.visibility = VISIBLE
            editButtons.visibility = GONE
            deleteRow.visibility = GONE
            // #156: 🔒 badge on entries copied privately (marker travels through pin/todo copies).
            privateBadge.visibility = if (entry.isPrivate) VISIBLE else GONE

            // Clean up TextWatcher from recycled edit views. If this view was previously
            // used for editing (scrap or real), the watcher's lambda captures saveButton
            // and adapter context — remove it to prevent minor memory retention.
            @Suppress("UNCHECKED_CAST")
            (editField.getTag(R.id.clipboard_entry_edit_field) as? android.text.TextWatcher)?.let {
                editField.removeTextChangedListener(it)
                editField.setTag(R.id.clipboard_entry_edit_field, null)
            }
            // Nor may a recycled editor field report caret moves or menu actions for the row
            // being edited.
            (editField as? ClipboardEditField)?.let {
                it.selectionListener = null
                it.textMenuHandler = null
                it.guardsPrivateText = false
            }

            // ── Media thumbnail rendering ──
            if (entry.isMedia) {
                thumbnailContainer.visibility = VISIBLE
                if (entry.hasThumbnail) {
                    // Use LRU cache to avoid re-decoding on every scroll
                    val bitmap = thumbnailCache.get(mediaKey(entry))
                        ?: BitmapFactory.decodeByteArray(
                            entry.thumbnailBlob, 0, entry.thumbnailBlob!!.size
                        )?.also { thumbnailCache.put(mediaKey(entry), it) }
                    thumbnailView.setImageBitmap(bitmap)
                    thumbnailView.scaleType = ImageView.ScaleType.CENTER_CROP
                } else {
                    // No thumbnail — show MIME-type fallback icon
                    thumbnailView.setImageResource(getMimeTypeIcon(entry.mimeType))
                    thumbnailView.scaleType = ImageView.ScaleType.CENTER_INSIDE
                }
                bindPlayBadge(playBadge, entry)

                // For media entries, show MIME label + filename instead of content body
                textView.text = entry.getFormattedText(context, preview.text, previewNote)
            } else {
                thumbnailContainer.visibility = GONE
                playBadge.tag = null  // a recycled media row's pending animation check ends here
                playBadge.visibility = GONE

                // ── Todo status visual indicator (prefix + strikethrough) ──
                if (currentTab == ClipboardTab.TODOS && entry.todoStatus != null) {
                    val prefix = TodoEntry.statusPrefix(entry.todoStatus, context.resources)
                    // Strikethrough on the shown text when completed; the metadata suffix and
                    // any truncation note dimmed. #130: the effective sub-label color is the
                    // runtime theme's value when one is active (the ?attr below resolves to the
                    // base style for runtime themes), else the theme attr, else a system fallback.
                    textView.text = entry.getFormattedTodoText(context, prefix, preview.text, previewNote) {
                        val typed = android.util.TypedValue()
                        context.theme.resolveAttribute(R.attr.colorSubLabel, typed, true)
                        ClipboardPaneThemePolicy.effectiveColor(
                            isRuntimeTheme = runtimeColors != null,
                            runtimeColor = runtimeColors?.subLabel ?: 0,
                            xmlResolved = typed.data.takeIf { it != 0 },
                            fallback = androidx.core.content.ContextCompat.getColor(
                                context, android.R.color.secondary_text_dark
                            )
                        )
                    }
                } else {
                    textView.text = entry.getFormattedText(context, preview.text, previewNote)
                }
            }

            // ── Selection mode: checkbox + whole-row toggle, no per-entry actions ──
            if (selection != null) {
                bindSelectionRow(view, entry, textView, selectBox, thumbnailContainer)
                bindDeleteAccessibilityAction(textView, null)  // bulk delete only in selection mode
                dragHandle?.visibility = GONE  // rows toggle in selection mode; no reordering
                bindMoveAccessibilityActions(textView, dragHandle, null)
                primaryButtons.visibility = GONE
                secondaryButtons.visibility = GONE
                deleteRow.visibility = GONE
                provenanceView.visibility = GONE
                return view
            }
            resetSelectionRow(view, textView, selectBox)
            // ── Swipe-to-delete's accessibility equivalent (GH #175 part 2) ──
            bindDeleteAccessibilityAction(textView, entry)
            // ── Reorder handle + TalkBack moves (2026-10-27) ──
            bindReorderHandle(dragHandle, textView, entry)

            // ── Expand state: single tap toggles text expansion + secondary row ──
            val isMultiLine = text.contains("\n")

            // Set maxLines based on expanded state (applies to all entries)
            if (isExpanded) {
                textView.maxLines = Int.MAX_VALUE
                textView.ellipsize = null
            } else {
                textView.maxLines = if (entry.isMedia) 2 else 1
                textView.ellipsize = android.text.TextUtils.TruncateAt.END
            }

            // Expand chevron shown for multi-line text AND media rows — rotates as visual
            // indicator. Media rows keep delete/provenance/secondary actions behind
            // expansion, so the chevron is the visible cue that the row expands at all.
            if (isMultiLine || entry.isMedia) {
                expandButton.visibility = VISIBLE
                expandButton.rotation = if (isExpanded) 180f else 0f
            } else {
                expandButton.visibility = GONE
            }

            // Show edit button for text entries only (media entries cannot be edited inline).
            // Entries too long to edit whole open a page at a time (ClipboardEditPages).
            editButton.visibility = if (!entry.isMedia) VISIBLE else GONE
            editButton.setOnClickListener {
                if (!isEditing()) edit_entry(pos)
            }
            // One edit at a time: while another row is being edited (or a draft was resumed) this
            // pencil is dimmed like the locked tabs and does not take taps, which the listener
            // above ignores anyway (Saga r33, 2026-11-29: it looked enabled and silently did
            // nothing). Disabled, not hidden: the row keeps its layout and TalkBack still names
            // it (its contentDescription is untouched) and reads it as disabled. Rows rebind on
            // every edit start / end (notifyDataSetChanged), so the state follows the session.
            // setOnClickListener makes a view clickable again: this has to come after it.
            val editLocked = isEditing()
            editButton.isEnabled = !editLocked
            editButton.isClickable = !editLocked
            editButton.alpha = if (editLocked) EDIT_LOCKED_ALPHA else 1.0f

            // ── Secondary buttons: VISIBLE when expanded, GONE otherwise ──
            secondaryButtons.visibility = if (isExpanded && !isEditingThis) VISIBLE else GONE

            // ── Media delete affordance (maintainer report 2026-09, no GH issue) ──
            // Media rows cannot enter edit mode (edit_entry returns early for isMedia) —
            // and edit mode was the ONLY surface exposing the delete row, leaving media
            // entries undeletable from the UI. Deletion needs no edit precondition, so an
            // expanded media row shows the delete row directly. delete_entry routes per-tab
            // (history remove / unpin / un-todo) and the service deletes the on-disk media
            // file iff no other tab's COPY still references it. Text rows keep the existing
            // idiom: delete stays behind edit mode's deliberate friction.
            if (entry.isMedia) {
                deleteRow.visibility = if (isExpanded) VISIBLE else GONE
                deleteButton.setOnClickListener {
                    if (!isEditing()) delete_entry(pos)
                }
            }

            // ── #156 / ARC-011: provenance line, expanded rows only ──
            // The private-copy threat review (§6.2/§6.3/§6.6) accepted the content-injection
            // risk of the exported PROCESS_TEXT activity BECAUSE the entry detail names the
            // app that produced the row. Rendering it here is what makes that acceptance true.
            // Null source_package (pre-V5 rows, ordinary OS-clipboard captures) → no line at all.
            val provenance = if (isExpanded) provenanceText(entry) else null
            if (provenance != null) {
                provenanceView.text = provenance
                provenanceView.visibility = VISIBLE
            } else {
                provenanceView.visibility = GONE
            }

            // ── Tab-aware button visibility in secondary row ──
            // Delete is NOT here — it's gated behind edit mode in the edit_buttons row
            val cfg = Config.globalConfig()
            when (currentTab) {
                ClipboardTab.HISTORY -> {
                    // History: pin (if enabled), todo (if enabled)
                    pinButton.visibility = if (cfg.clipboard_pinned_enabled) VISIBLE else GONE
                    unpinButton.visibility = GONE
                    todoButton.visibility = if (cfg.clipboard_todo_enabled) VISIBLE else GONE
                    doneButton.visibility = GONE
                    statusButton.visibility = GONE
                    tagsButton.visibility = GONE
                }
                ClipboardTab.PINNED -> {
                    // Pinned: unpin, todo (if enabled), tags
                    pinButton.visibility = GONE
                    unpinButton.visibility = VISIBLE
                    todoButton.visibility = if (cfg.clipboard_todo_enabled) VISIBLE else GONE
                    doneButton.visibility = GONE
                    statusButton.visibility = GONE
                    tagsButton.visibility = VISIBLE
                }
                ClipboardTab.TODOS -> {
                    // Todos: done (mark completed), status cycle, tags
                    pinButton.visibility = GONE
                    unpinButton.visibility = GONE
                    todoButton.visibility = GONE
                    doneButton.visibility = VISIBLE
                    statusButton.visibility = VISIBLE
                    tagsButton.visibility = VISIBLE
                    // Status button alpha reflects current state
                    statusButton.alpha = when (entry.todoStatus) {
                        TodoEntry.STATUS_ACTIVE -> 1.0f
                        TodoEntry.STATUS_PLANNED -> 0.7f
                        TodoEntry.STATUS_COMPLETED -> 0.4f
                        else -> 1.0f
                    }
                }
            }

            // ── Click handlers ──

            // Tap text to toggle expand/collapse (all entries, not just multi-line)
            textView.setOnClickListener {
                expandedStates[expandedKey(entry)] = !isExpanded
                notifyDataSetChanged()
            }

            // Expand chevron also toggles
            expandButton.setOnClickListener {
                expandedStates[expandedKey(entry)] = !isExpanded
                notifyDataSetChanged()
            }

            // The thumbnail is a media row's natural tap target — same toggle as the text.
            // Harmless for text rows (the container is GONE and receives no taps).
            thumbnailContainer.setOnClickListener {
                expandedStates[expandedKey(entry)] = !isExpanded
                notifyDataSetChanged()
            }

            // Long-press copies the entry to the system clipboard (a media row: its file).
            // #156: routed through copyEntryToSystemClipboard, which confirms first for private
            // entries so the user can't accidentally leak a privately-copied clip to the OS.
            textView.setOnLongClickListener {
                if (isEditing()) return@setOnLongClickListener true  // Block during edit
                copyEntryToSystemClipboard(entry)
                true
            }

            // Primary row: paste
            view.findViewById<View>(R.id.clipboard_entry_paste).setOnClickListener {
                if (!isEditing()) paste_entry(pos)
            }

            // Secondary row: all guarded against edit mode
            pinButton.setOnClickListener {
                if (!isEditing()) pin_entry(pos)
            }
            unpinButton.setOnClickListener {
                // On PINNED tab, pin_entry() already unpins
                if (!isEditing()) pin_entry(pos)
            }
            todoButton.setOnClickListener {
                if (!isEditing()) todo_entry(pos)
            }
            doneButton.setOnClickListener {
                if (!isEditing()) {
                    // Toggle between active and completed
                    val newStatus = if (entry.todoStatus == TodoEntry.STATUS_COMPLETED)
                        TodoEntry.STATUS_ACTIVE else TodoEntry.STATUS_COMPLETED
                    service?.setTodoStatus(entry.content, newStatus, entry.rowId)
                    loadDataAsync()
                }
            }
            statusButton.setOnClickListener {
                if (!isEditing()) cycleTodoStatus(entry)
            }
            tagsButton.setOnClickListener {
                if (!isEditing()) {
                    onTagPanelRequested?.invoke(entry, currentTab)
                }
            }

            return view
        }
    }
}
