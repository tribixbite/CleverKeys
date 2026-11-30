package tribixbite.cleverkeys.clipboard

import tribixbite.cleverkeys.ClipboardTab

/**
 * The entry list's filter settings, as the filter dialog sets them: date, tags, To-do status,
 * private-only and payload size. Taken from and put back on a `ClipboardHistoryView`
 * (`filterState` / `restoreFilters`) when a rotation closes and reopens the pane; the view itself
 * may be rebuilt in between, and `setTab` resets the tag and status filters even on the same tab.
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
 * What the clipboard pane shows besides its rows, carried across a rotation: the tab, the search
 * box (its text, whether typing goes into it, regex mode) and the list's [filters].
 */
internal data class ClipboardPaneViewState(
    val tab: ClipboardTab,
    val searchText: String,
    val searchMode: Boolean,
    val regexMode: Boolean,
    val filters: ClipboardListFilters?,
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
 * resources before the input restart). The reopen gets the state back only within [windowMs] of
 * that close: the service reopens a rotation's pane only inside its show guard's window
 * (`RotationShowGuard.WINDOW_MS`), so a later opening is the user's own and starts fresh, as does
 * every close and reopen in one orientation. A pane that stayed open through a rotation and was
 * then closed by the user within the window also gets its search back on a quick reopen; that is
 * the same pane session continuing, not lost state.
 *
 * Not carried: two rotations back to the opening orientation within one close (the orientations
 * then match). Pure and main-thread confined, like the manager that drives it.
 *
 * @param S the carried state; the manager uses [ClipboardPaneViewState].
 * @param windowMs how long after the rotation's close its reopen may come.
 */
internal class ClipboardRotationCarry<S : Any>(private val windowMs: Long) {

    /** The orientation the pane was opened in, while it is open; null while closed. */
    private var openedInOrientation: Int? = null

    /** The state taken at a rotation's close, until the next reopen. */
    private var carried: S? = null

    /** When [carried] was taken (monotonic milliseconds). */
    private var closedAtMs = 0L

    /** The pane opened in [orientation] (`Configuration.orientation`). */
    fun onShown(orientation: Int) {
        openedInOrientation = orientation.takeIf { it != UNKNOWN_ORIENTATION }
    }

    /**
     * The pane closed at [nowMs] in [orientation]. A close in another orientation than the
     * opening one is a rotation's, and [state] is taken now (before the close clears the box);
     * any other close drops what an earlier one kept.
     */
    fun onHidden(orientation: Int, nowMs: Long, state: () -> S?) {
        val opened = openedInOrientation
        openedInOrientation = null
        carried = if (opened != null && orientation != UNKNOWN_ORIENTATION && orientation != opened) state() else null
        closedAtMs = nowMs
    }

    /** The pane reopens at [nowMs]: the carried state when this is the rotation's reopen, else null. Once. */
    fun take(nowMs: Long): S? {
        val state = carried ?: return null
        carried = null
        return state.takeIf { nowMs - closedAtMs in 0..windowMs }
    }

    companion object {
        /** `Configuration.ORIENTATION_UNDEFINED`: no orientation known, so nothing is carried. */
        const val UNKNOWN_ORIENTATION = 0
    }
}
