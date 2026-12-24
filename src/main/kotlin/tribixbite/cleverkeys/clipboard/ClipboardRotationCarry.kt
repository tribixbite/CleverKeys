package tribixbite.cleverkeys.clipboard

import tribixbite.cleverkeys.ClipboardTab

/**
 * The entry list's filter settings, as the filter dialog sets them: date, tags, To-do status,
 * private-only and payload size. Taken from and put back on a `ClipboardHistoryView`
 * (`filterState` / `restoreFilters`) when a rotation closes and reopens the pane; the view itself
 * may be rebuilt in between. Since 2026-11-30 `setTab` keeps every filter (tags per tab).
 */
internal data class ClipboardListFilters(
    val dateEnabled: Boolean,
    val dateBefore: Boolean,
    val dateTimestamp: Long,
    val tags: Set<String>,
    val tagsMatchAll: Boolean,
    val statusActive: Boolean,
    val statusPlanned: Boolean,
    val statusCompleted: Boolean,
    val privateOnly: Boolean,
    val sizeMinimum: Long,
    val sizeMaximum: Long?,
)

/**
 * Every clipboard pane filter, for a rebuilt view (theme change): [current] is the shown tab's
 * [ClipboardListFilters], [tagsByTab] each tab's own tag set and AND mode. In memory only, like
 * the size filter has always been: a filter lasts until the user clears it or the keyboard
 * process ends.
 */
internal data class ClipboardPaneFilters(
    val current: ClipboardListFilters,
    val tagsByTab: Map<ClipboardTab, Pair<Set<String>, Boolean>>,
)

/**
 * The inline tag panel open on an entry, carried across a rotation (Pixel r40): the entry's
 * [content] and [rowId] (it is looked up again on the reopen, for its current tags) and the
 * [typedTag] typed into the new-tag field but not added yet.
 */
internal data class ClipboardTagPanelState(
    val content: String,
    val typedTag: String,
    val rowId: Long = 0,
)

/**
 * What the clipboard pane shows besides its rows, carried across a rotation: the tab, the search
 * box (its text, whether typing goes into it, regex mode), the list's [filters] and an open
 * [tagPanel] (null when none; the search box then carries no text, since the panel's header
 * borrows it).
 */
internal data class ClipboardPaneViewState(
    val tab: ClipboardTab,
    val searchText: String,
    val searchMode: Boolean,
    val regexMode: Boolean,
    val filters: ClipboardListFilters?,
    val tagPanel: ClipboardTagPanelState? = null,
)

/**
 * Carries the clipboard pane's view state across the close and reopen a rotation causes (Pixel
 * r34, 2026-11-29: a To-dos search for `fill` was gone after a rotation while the edit beside it,
 * a suspended draft, came back). A rotation reaches the pane as a close (`resetSearchOnHide`: the
 * rotated app's input restart finishes the input view) and, once the keyboard is back, a reopen
 * (`resetSearchOnShow`, the service's `RotationPaneRestore`). Until now every reopen started
 * fresh: empty search box, History (or the draft's / selection's tab), default filters.
 *
 * The pane has no rotation signal of its own, so a close counts as the rotation's when the
 * orientation then differs from the one the pane was opened in (the platform updates the
 * resources before the input restart). That close starts the rotation's window ([windowMs]; the
 * service reopens a rotation's pane only inside its show guard's window,
 * `RotationShowGuard.WINDOW_MS`). Within it (Pixel / Note10+ r35, 2026-11-30):
 * - every reopen gets the state back, and every further SYSTEM close of the reopened pane takes
 *   the state it shows then (the carried one, or what the user changed it to). Chrome closes and
 *   reopens the pane more than once per rotation: the rotation's reset, Chrome hiding the
 *   keyboard, the show guard bringing it back;
 * - a close of a pane that is not open is nothing: the clipboard opener clears every pane's
 *   routing state (`KeyboardReceiver.closeCurrentPaneRoutingState`) right before it shows the
 *   pane, and that dropped the carry before the reopen could take it (the r35 bug);
 * - the user's own close ([onHidden] `byUser`: the close button, the clipboard key, another pane)
 *   ends it, so their next opening starts fresh.
 * After the window, and for every close and reopen in one orientation outside one, the pane starts
 * fresh as before.
 *
 * A rotation the open pane stays open through reaches the carry from the service ([onRotated]):
 * the pane takes that orientation as its own, and a system close within the window after it is
 * that rotation's (Saga .83 r39: Chrome hid the keyboard at the third rotation of a session, in
 * the orientation the pane had been reopened in). Pure and main-thread confined, like the manager
 * that drives it.
 *
 * @param S the carried state; the manager uses [ClipboardPaneViewState].
 * @param windowMs how long after the rotation's close its reopens may come.
 */
internal class ClipboardRotationCarry<S : Any>(private val windowMs: Long) {

    /** The orientation the pane was opened in, while it is open; null while closed. */
    private var openedInOrientation: Int? = null

    /** The state taken at a rotation's (system) close, until the next reopen. */
    private var carried: S? = null

    /** When the rotation's window started (monotonic milliseconds), while one is running; else null. */
    private var rotationClosedAtMs: Long? = null

    /** The last rotation the open pane stayed open through ([onRotated]); null while closed or none. */
    private var rotatedWhileOpenAtMs: Long? = null

    /** The pane opened in [orientation] (`Configuration.orientation`). */
    fun onShown(orientation: Int) {
        openedInOrientation = orientation.takeIf { it != UNKNOWN_ORIENTATION }
        rotatedWhileOpenAtMs = null
    }

    /**
     * The screen rotated to [orientation] at [nowMs] (the service's `onConfigurationChanged`).
     * While the pane is open it stays open through the rotation's reset in most apps (no close,
     * no reopen), so the carry would keep the orientation it was opened in and miss the rotation:
     * Saga .83 r39, a pane reopened in landscape stayed open through the rotation back to portrait,
     * and Chrome's hide at the next rotation to landscape closed it in "its" orientation, after the
     * first rotation's window, which dropped the search and the tab. The pane now takes the new
     * orientation as its own, and a system close within [windowMs] of this is a rotation's. A
     * rotation while the pane is closed is nothing to the carry.
     */
    fun onRotated(orientation: Int, nowMs: Long) {
        if (openedInOrientation == null) return
        if (orientation != UNKNOWN_ORIENTATION) openedInOrientation = orientation
        rotatedWhileOpenAtMs = nowMs
    }

    /**
     * The pane closed at [nowMs] in [orientation]; [byUser] is true for the user's own close.
     * [state] is asked now (before the close clears the box) when this close is a rotation's: in
     * another orientation than the opening one, or a system close inside a running rotation's
     * window. A close of a pane that is not open changes nothing (see the class comment); the
     * user's close, or any other, drops what an earlier one kept.
     */
    fun onHidden(orientation: Int, nowMs: Long, byUser: Boolean = false, state: () -> S?) {
        val opened = openedInOrientation ?: return
        openedInOrientation = null
        val rotatedAt = rotatedWhileOpenAtMs
        rotatedWhileOpenAtMs = null
        // A rotation's close: in another orientation than the pane's (a rotation the service did
        // not report), or within the window of one the pane stayed open through ([onRotated]).
        val rotated = !byUser && (
            (orientation != UNKNOWN_ORIENTATION && orientation != opened) ||
                rotatedAt?.let { nowMs - it in 0..windowMs } == true
            )
        val inWindow = !byUser && rotationClosedAtMs?.let { nowMs - it in 0..windowMs } == true
        when {
            rotated -> {
                rotationClosedAtMs = nowMs
                carried = state()
            }
            inWindow -> carried = state()
            else -> {
                rotationClosedAtMs = null
                carried = null
            }
        }
    }

    /**
     * The pane reopens at [nowMs]: the carried state when this is a reopen within the rotation's
     * window, else null. Each carried state is returned once; a later system close in the window
     * takes the pane's state again.
     */
    fun take(nowMs: Long): S? {
        val state = carried ?: return null
        carried = null
        val start = rotationClosedAtMs ?: return null
        if (nowMs - start !in 0..windowMs) {
            rotationClosedAtMs = null
            return null
        }
        return state
    }

    companion object {
        /** `Configuration.ORIENTATION_UNDEFINED`: no orientation known, so nothing is carried. */
        const val UNKNOWN_ORIENTATION = 0
    }
}
