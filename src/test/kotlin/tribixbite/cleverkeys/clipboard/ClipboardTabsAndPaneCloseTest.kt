package tribixbite.cleverkeys.clipboard

import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.ClipboardHistoryView
import tribixbite.cleverkeys.ClipboardManager
import tribixbite.cleverkeys.ClipboardTab
import tribixbite.cleverkeys.EmojiGridView
import tribixbite.cleverkeys.EmojiGroupButtonsBar
import tribixbite.cleverkeys.EmojiSearchManager
import tribixbite.cleverkeys.R
import java.io.File

/**
 * Two v1.2.8 release-record rows about the content panes' chrome.
 *
 * | note | anchor |
 * |---|---|
 * | "History, Pinned and Todos tabs with icons" | `clipboard/PinnedEntry.kt#PinnedEntry` |
 * | "Close buttons for the emoji and clipboard panes (#80)" | `emoji/EmojiSearchManager.kt#setOnCloseCallback` |
 *
 * Both were PRESENT-UNTESTED. Each has a behavioural half and a presentational half, and they
 * are pinned differently on purpose:
 *
 *  - **Behaviour** (which tab is active, what a close tap does) runs through the real
 *    `ClipboardManager` / `EmojiSearchManager` bodies with mocked views.
 *  - **Presence of the chrome itself** — three tab icons and a close button in each pane — is a
 *    layout fact, so it is asserted against the checked-in XML. That is what a `findViewById`
 *    returning null would silently break: the manager keeps working, the button simply is not
 *    there, and no behavioural test notices.
 */
class ClipboardTabsAndPaneCloseTest {

    private val objenesis = ObjenesisStd()

    private lateinit var history: ImageView
    private lateinit var pinned: ImageView
    private lateinit var todos: ImageView
    private lateinit var listView: ClipboardHistoryView

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        history = mockk(relaxed = true)
        pinned = mockk(relaxed = true)
        todos = mockk(relaxed = true)
        listView = mockk(relaxed = true)
        every { listView.isEditing() } returns false
        every { listView.hasActiveFilters() } returns false
        every { listView.suspendEdit() } returns null
        every { listView.resultSummary() } returns (0 to 0L)
    }

    @After
    fun teardown() = unmockkAll()

    // ------------------------------------------------------------------ fixtures

    /**
     * A ClipboardManager with only the tab wiring seeded. `getClipboardPane` inflates a layout
     * (an android.jar stub) so the constructor and initialisation path are skipped with
     * Objenesis; `switchToTab` and `updateTabHighlighting` then run for real.
     */
    private fun manager(startTab: ClipboardTab = ClipboardTab.HISTORY): ClipboardManager {
        val mgr = objenesis.newInstance(ClipboardManager::class.java)
        mgr.setField("tabHistory", history)
        mgr.setField("tabPinned", pinned)
        mgr.setField("tabTodos", todos)
        mgr.setField("clipboardHistoryView", listView)
        mgr.setField("currentTab", startTab)
        mgr.setField("tagMode", false)
        mgr.setField("selectionHolder", ClipboardSelectionHolder())
        return mgr
    }

    private fun ClipboardManager.switchTo(tab: ClipboardTab) =
        ClipboardManager::class.java
            .getDeclaredMethod("switchToTab", ClipboardTab::class.java)
            .apply { isAccessible = true }
            .invoke(this, tab)

    // ------------------------------------------------- the three tabs, and only three

    @Test
    fun theClipboardHasExactlyTheThreeAnnouncedTabsInOrder() {
        assertWithMessage(
            "the v1.2.8 note names History, Pinned and Todos. Adding a fourth tab or reordering " +
                "them changes a persisted ordinal-free enum but also the pane the user sees."
        ).that(ClipboardTab.values().map { it.name })
            .containsExactly("HISTORY", "PINNED", "TODOS").inOrder()
    }

    @Test
    fun switchingTabRetargetsTheListAndMovesTheHighlight() {
        val mgr = manager(startTab = ClipboardTab.HISTORY)

        mgr.switchTo(ClipboardTab.PINNED)

        assertThat(mgr.getCurrentTab()).isEqualTo(ClipboardTab.PINNED)
        verify(exactly = 1) { listView.setTab(ClipboardTab.PINNED) }
        // Active tab is fully opaque, the other two are dimmed — the only visual cue for
        // which list is on screen.
        verify { pinned.alpha = 1.0f }
        verify { history.alpha = 0.5f }
        verify { todos.alpha = 0.5f }
    }

    @Test
    fun everyTabCanBeReachedAndCarriesTheHighlightWithIt() {
        val mgr = manager(startTab = ClipboardTab.HISTORY)

        mgr.switchTo(ClipboardTab.TODOS)
        assertThat(mgr.getCurrentTab()).isEqualTo(ClipboardTab.TODOS)
        verify { todos.alpha = 1.0f }

        mgr.switchTo(ClipboardTab.HISTORY)
        assertThat(mgr.getCurrentTab()).isEqualTo(ClipboardTab.HISTORY)
        verify(exactly = 1) { listView.setTab(ClipboardTab.HISTORY) }
        verify { history.alpha = 1.0f }
    }

    @Test
    fun retappingTheActiveTabIsANoOp() {
        val mgr = manager(startTab = ClipboardTab.PINNED)

        mgr.switchTo(ClipboardTab.PINNED)

        // Re-tapping the current tab must not rebuild the list — it would reset scroll
        // position and cancel an in-progress edit for no reason.
        verify(exactly = 0) { listView.setTab(any()) }
        assertThat(mgr.getCurrentTab()).isEqualTo(ClipboardTab.PINNED)
    }

    @Test
    fun switchingTabCancelsAnInProgressEdit() {
        val mgr = manager(startTab = ClipboardTab.HISTORY)

        mgr.switchTo(ClipboardTab.TODOS)

        // The edited entry belongs to the tab being left; carrying the edit across would apply
        // it to a row that is no longer on screen.
        verify(exactly = 1) { listView.cancelEdit() }
    }

    @Test
    fun thePaneLayoutShipsAllThreeTabIconsAndACloseButton() {
        val layout = File("res/layout/clipboard_pane.xml")
        assertWithMessage("expected ${layout.path} (run from project root)")
            .that(layout.isFile).isTrue()
        val xml = layout.readText()

        for ((id, icon) in listOf(
            "tab_history" to "ic_tab_history",
            "tab_pinned" to "ic_tab_pinned",
            "tab_todos" to "ic_tab_todos",
        )) {
            assertWithMessage("clipboard_pane.xml must declare @+id/$id — findViewById returns " +
                "null otherwise and the tab silently disappears")
                .that(xml).contains("@+id/$id")
            assertWithMessage("the note says 'tabs with icons'; @drawable/$icon is $id's")
                .that(xml).contains("@drawable/$icon")
        }

        assertWithMessage("#80: the clipboard pane needs its own close button")
            .that(xml).contains("@+id/clipboard_close_button")
    }

    // ------------------------------------- selection mode lifetime (2026-10-07)

    @Test
    fun switchingTabEndsSelection() {
        // A selection holds one table's row ids; carrying it into another tab would make
        // those ids name unrelated rows.
        val mgr = manager(startTab = ClipboardTab.HISTORY)

        mgr.switchTo(ClipboardTab.TODOS)

        verify { listView.endSelection() }
    }

    @Test
    fun tabTapsAreRefusedWhileSelecting() {
        val mgr = manager(startTab = ClipboardTab.PINNED)
        every { listView.isSelecting() } returns true
        val canSwitch = ClipboardManager::class.java.getDeclaredMethod("canSwitchTabs")
            .apply { isAccessible = true }

        assertThat(canSwitch.invoke(mgr) as Boolean).isFalse()
        every { listView.isSelecting() } returns false
        assertThat(canSwitch.invoke(mgr) as Boolean).isTrue()
    }

    @Test
    fun hidingThePaneDismissesAPendingConfirmationButKeepsTheSelection() {
        // resetSearchOnHide is reached on pane close, pane switch, keyboard hide and the input
        // restart a rotation causes (onFinishInputView). An IME-attached confirmation cannot
        // outlive its window, so it is dismissed — but the selection itself must survive and
        // come back when the pane reopens (maintainer request 2026-10-07).
        val mgr = manager()
        val confirmation = mockk<android.app.AlertDialog>(relaxed = true)
        mgr.setField("bulkDialog", confirmation)

        mgr.resetSearchOnHide()

        verify { confirmation.dismiss() }
        verify(exactly = 0) { listView.endSelection() }
        verify(exactly = 0) { listView.clearSelection() }
    }

    @Test
    fun explicitExitEndsSelectionAndDismissesAPendingConfirmation() {
        val mgr = manager()
        val confirmation = mockk<android.app.AlertDialog>(relaxed = true)
        mgr.setField("bulkDialog", confirmation)

        mgr.exitSelectionMode()

        verify { confirmation.dismiss() }
        verify(exactly = 1) { listView.endSelection() }
    }

    /**
     * Maintainer 2026-11-18: "the outcome text for cleaning and merging eg 'Nothing to clean.
     * 1 needs no cleaning' persists to future clipboard openings. it should clear on clipboard
     * close or if multiselect is exited."
     */
    @Test
    fun closingThePaneClearsTheBulkResultLine() {
        val mgr = manager()
        val line = mockk<TextView>(relaxed = true)
        mgr.setField("bulkFeedback", line)
        mgr.setField("lastBulkFeedback", "Nothing to clean. 1 needs no cleaning.")

        mgr.resetSearchOnHide()

        assertWithMessage("the next opening must not render it").that(mgr.bulkFeedbackText()).isNull()
        verify { line.visibility = View.GONE }
    }

    @Test
    fun exitingSelectionClearsTheBulkResultLine() {
        val mgr = manager()
        val line = mockk<TextView>(relaxed = true)
        mgr.setField("bulkFeedback", line)
        mgr.setField("lastBulkFeedback", "Merged 2 clippings into a new History clipping.")

        mgr.exitSelectionMode()

        assertThat(mgr.bulkFeedbackText()).isNull()
        verify { line.visibility = View.GONE }
    }

    /** A confirmed action that finishes after the pane closed reports to nobody. */
    @Test
    fun aResultArrivingAfterTheCloseIsDropped() {
        val mgr = manager()
        val sinkMethod = ClipboardManager::class.java.getDeclaredMethod("feedbackSink").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val before = sinkMethod.invoke(mgr) as (CharSequence) -> Unit

        mgr.resetSearchOnHide()
        before("Cleaned 1 clipping.")
        assertWithMessage("a result from a closed opening").that(mgr.bulkFeedbackText()).isNull()

        // An action started in the new opening still reports.
        @Suppress("UNCHECKED_CAST")
        val after = sinkMethod.invoke(mgr) as (CharSequence) -> Unit
        after("Cleaned 2 clippings.")
        assertThat(mgr.bulkFeedbackText()?.toString()).isEqualTo("Cleaned 2 clippings.")
    }

    @Test
    fun reopeningThePaneReturnsToTheSelectionsTab() {
        // The pane normally reopens on History; with a selection alive it must reopen on the
        // selection's tab so the checkboxes, count and selection bar come back.
        val mgr = manager(startTab = ClipboardTab.HISTORY)
        val holder = ClipboardSelectionHolder()
        holder.start(ClipboardTab.TODOS)
        mgr.setField("selectionHolder", holder)
        mgr.setField("config", config(todosEnabled = true))

        mgr.resetSearchOnShow()

        verify(exactly = 1) { listView.setTab(ClipboardTab.TODOS) }
        assertThat(mgr.getCurrentTab()).isEqualTo(ClipboardTab.TODOS)
        assertThat(holder.selection).isNotNull()
    }

    @Test
    fun aSelectionOnATabDisabledMeanwhileEndsOnReopen() {
        // The Todos tab was switched off in Settings while the pane was closed: its rows cannot
        // be shown, so the selection cannot be restored and ends (documented exception).
        val mgr = manager(startTab = ClipboardTab.HISTORY)
        val holder = ClipboardSelectionHolder()
        holder.start(ClipboardTab.TODOS)
        mgr.setField("selectionHolder", holder)
        mgr.setField("config", config(todosEnabled = false))

        mgr.resetSearchOnShow()

        verify(exactly = 1) { listView.setTab(ClipboardTab.HISTORY) }
        assertThat(holder.selection).isNull()
    }

    /**
     * Note10+ r33 (screenshots 161c/183c/184c): after new copies the History pane reopened
     * scrolled PAST the newest rows. The pane's ScrollView kept its old scroll offset (and a
     * focused row inside it, which ScrollView keeps on screen when the list grows above it): no
     * open path reset either. A reopen without a draft starts at the top (newest row).
     */
    @Test
    fun reopeningThePaneWithoutADraftShowsTheNewestRow() {
        val mgr = manager(startTab = ClipboardTab.HISTORY)
        mgr.setField("config", config(todosEnabled = true))
        val scroll = mockk<android.widget.ScrollView>(relaxed = true)
        val focused = mockk<android.view.View>(relaxed = true)
        every { scroll.findFocus() } returns focused
        mgr.setField("contentScroll", scroll)

        mgr.resetSearchOnShow()

        verify { scroll.scrollTo(0, 0) }
        verify { focused.clearFocus() }
    }

    /** With a draft the view scrolls to the edited row itself: the top reset must not fight it. */
    @Test
    fun reopeningThePaneWithADraftLeavesTheScrollToTheResumedRow() {
        val mgr = manager(startTab = ClipboardTab.TODOS)
        mgr.setField("config", config(todosEnabled = true))
        every { listView.suspendEdit() } returns todoDraft()
        mgr.resetSearchOnHide()
        val scroll = mockk<android.widget.ScrollView>(relaxed = true)
        mgr.setField("contentScroll", scroll)

        mgr.resetSearchOnShow()

        verify(exactly = 0) { scroll.scrollTo(any(), any()) }
    }

    // ------------------------------------- persistent inline edits (2026-11-29)

    /** A suspended To-dos edit, as ClipboardHistoryView.suspendEdit hands it over. */
    private fun todoDraft() = ClipboardEditDraft(
        tab = ClipboardTab.TODOS, rowId = 7, originalContent = "buy milk", isPrivate = false,
        fieldText = "buy oat milk", selectionStart = 7, selectionEnd = 7,
    )

    @Test
    fun hidingThePaneSuspendsAnEditInsteadOfCancellingIt() {
        // Maintainer 2026-11-29: "it should stay active/in edit mode (including edits) until the
        // user presses x or check" — pane close, another pane opening, keyboard hide and the
        // rotation's input restart all reach resetSearchOnHide.
        val mgr = manager(startTab = ClipboardTab.TODOS)
        every { listView.suspendEdit() } returns todoDraft()

        mgr.resetSearchOnHide()

        verify(exactly = 0) { listView.cancelEdit() }
        verify(exactly = 1) { listView.suspendEdit() }
    }

    @Test
    fun reopeningThePaneResumesTheSuspendedEditOnItsTab() {
        val mgr = manager(startTab = ClipboardTab.TODOS)
        mgr.setField("config", config(todosEnabled = true))
        val draft = todoDraft()
        every { listView.suspendEdit() } returns draft
        mgr.resetSearchOnHide()

        mgr.resetSearchOnShow()

        verify(exactly = 1) { listView.setTab(ClipboardTab.TODOS) }
        verify(exactly = 1) { listView.resumeEdit(draft) }
        assertThat(mgr.getCurrentTab()).isEqualTo(ClipboardTab.TODOS)
    }

    @Test
    fun aThemeRebuildSuspendsTheEditForTheNewPane() {
        // cleanup() runs for a theme change (the pane is re-inflated) and at keyboard shutdown.
        val mgr = manager(startTab = ClipboardTab.TODOS)
        mgr.setField("config", config(todosEnabled = true))
        val draft = todoDraft()
        every { listView.suspendEdit() } returns draft

        mgr.cleanup()
        val fresh = mockk<ClipboardHistoryView>(relaxed = true)
        every { fresh.suspendEdit() } returns null
        every { fresh.isEditing() } returns false
        mgr.setField("clipboardHistoryView", fresh)
        mgr.resetSearchOnShow()

        verify(exactly = 0) { listView.cancelEdit() }
        verify(exactly = 1) { fresh.resumeEdit(draft) }
    }

    @Test
    fun anEditOnATabDisabledMeanwhileIsDroppedOnReopen() {
        val mgr = manager(startTab = ClipboardTab.TODOS)
        mgr.setField("config", config(todosEnabled = false))
        every { listView.suspendEdit() } returns todoDraft()
        mgr.resetSearchOnHide()

        mgr.resetSearchOnShow()

        verify(exactly = 1) { listView.setTab(ClipboardTab.HISTORY) }
        verify(exactly = 0) { listView.resumeEdit(any()) }
    }

    @Test
    fun anEndedEditIsNotResumed() {
        // Save / Cancel (or the row going) report through onEditDraftEnded; the next opening
        // is a plain one on History.
        val mgr = manager(startTab = ClipboardTab.TODOS)
        mgr.setField("config", config(todosEnabled = true))
        every { listView.suspendEdit() } returns todoDraft()
        mgr.resetSearchOnHide()
        val keeper = mgr.getField("editDraftKeeperField") as ClipboardEditDraftKeeper
        keeper.discard()

        mgr.resetSearchOnShow()

        verify(exactly = 1) { listView.setTab(ClipboardTab.HISTORY) }
        verify(exactly = 0) { listView.resumeEdit(any()) }
    }

    // ------------------------------------- the pane's search across a rotation (r34)

    /** A settable `Configuration` behind the manager's context, for the orientation it reads. */
    private fun ClipboardManager.inOrientation(orientation: Int): android.content.res.Configuration {
        val cfg = objenesis.newInstance(android.content.res.Configuration::class.java)
        cfg.orientation = orientation
        val res = mockk<android.content.res.Resources>(relaxed = true)
        every { res.configuration } returns cfg
        val ctx = mockk<android.content.Context>(relaxed = true)
        every { ctx.resources } returns res
        setField("context", ctx)
        return cfg
    }

    /** A search box whose text is readable back, the way the manager writes it. */
    private class Box(val view: TextView) {
        var text: CharSequence = ""
    }

    private fun ClipboardManager.withSearchBox(): Box {
        val tv = mockk<TextView>(relaxed = true)
        val box = Box(tv)
        every { tv.text } answers { box.text }
        every { tv.setText(any<CharSequence>()) } answers { box.text = firstArg() }
        setField("clipboardSearchBox", tv)
        return box
    }

    private val plannedOnly = ClipboardListFilters(
        dateEnabled = false, dateBefore = false, dateTimestamp = 0L, tags = setOf("work"),
        tagsMatchAll = false, statusActive = false, statusPlanned = true, statusCompleted = false,
        privateOnly = false, sizeMinimum = 0L, sizeMaximum = null,
    )

    /**
     * Pixel r34 (`build/nov29-r34-pixel/103`→`104`): a To-dos search for `fill` was gone after a
     * rotation (the pane reopened with "Tap to search…", Results 39), while the edit beside it, a
     * suspended draft, came back. The rotation closes the pane (the rotated app's input restart)
     * and reopens it; the reopen now puts the tab, the search box and the filters back.
     */
    @Test
    fun aRotationKeepsThePanesTabSearchAndFilters() {
        val mgr = manager(startTab = ClipboardTab.HISTORY)
        mgr.setField("config", config(todosEnabled = true))
        val cfg = mgr.inOrientation(PORTRAIT)
        val box = mgr.withSearchBox()
        mgr.resetSearchOnShow()  // opened in portrait
        mgr.switchTo(ClipboardTab.TODOS)
        box.text = "fill"
        every { listView.isRegexMode() } returns false
        every { listView.filterState() } returns plannedOnly

        cfg.orientation = LANDSCAPE
        mgr.resetSearchOnHide()  // the rotation's input restart
        mgr.resetSearchOnShow()  // RotationPaneRestore reopens it

        assertThat(mgr.getCurrentTab()).isEqualTo(ClipboardTab.TODOS)
        verify { listView.setTab(ClipboardTab.TODOS) }
        verify { listView.restoreFilters(plannedOnly) }
        verify { listView.setSearchFilter("fill") }
        assertThat(box.text.toString()).isEqualTo("fill")
    }

    /** The screenshot's case: the search comes back beside the resumed draft on its tab. */
    @Test
    fun aRotationKeepsTheSearchBesideAResumedEdit() {
        val mgr = manager(startTab = ClipboardTab.HISTORY)
        mgr.setField("config", config(todosEnabled = true))
        val cfg = mgr.inOrientation(PORTRAIT)
        val box = mgr.withSearchBox()
        mgr.resetSearchOnShow()
        mgr.switchTo(ClipboardTab.TODOS)
        box.text = "fill"
        every { listView.filterState() } returns plannedOnly
        val draft = todoDraft()
        every { listView.suspendEdit() } returns draft

        cfg.orientation = LANDSCAPE
        mgr.resetSearchOnHide()
        mgr.resetSearchOnShow()

        verify { listView.resumeEdit(draft) }
        verify { listView.setSearchFilter("fill") }
        assertThat(box.text.toString()).isEqualTo("fill")
    }

    /** History and Pinned searches come back the same way. */
    @Test
    fun aRotationKeepsAHistoryOrPinnedSearch() {
        for (tab in listOf(ClipboardTab.HISTORY, ClipboardTab.PINNED)) {
            val mgr = manager(startTab = ClipboardTab.HISTORY)
            mgr.setField("config", config(todosEnabled = true))
            val cfg = mgr.inOrientation(LANDSCAPE)
            val box = mgr.withSearchBox()
            mgr.resetSearchOnShow()
            if (tab != ClipboardTab.HISTORY) mgr.switchTo(tab)
            box.text = "r34"
            every { listView.filterState() } returns plannedOnly

            cfg.orientation = PORTRAIT
            mgr.resetSearchOnHide()
            mgr.resetSearchOnShow()

            assertWithMessage("$tab").that(mgr.getCurrentTab()).isEqualTo(tab)
            assertWithMessage("$tab").that(box.text.toString()).isEqualTo("r34")
        }
    }

    /**
     * Pixel / Note10+ r35 (logcat-n9-rot-t1.txt): in Chrome the pane stays open through the
     * rotation's reset, Chrome then hides the keyboard (the system close, in the new orientation),
     * the show guard brings it back and RotationPaneRestore reopens the pane through the clipboard
     * opener, whose routing-state clear calls [ClipboardManager.resetSearchOnHide] on the already
     * closed pane before [ClipboardManager.resetSearchOnShow]. Repeated once more for an app that
     * hides the keyboard twice. The tab, search and filters survive every reopen.
     */
    @Test
    fun aRotationsStateSurvivesTheOpenersCloseAndEveryReopenInItsWindow() {
        val mgr = manager(startTab = ClipboardTab.HISTORY)
        mgr.setField("config", config(todosEnabled = true))
        val cfg = mgr.inOrientation(PORTRAIT)
        val box = mgr.withSearchBox()
        mgr.resetSearchOnShow()  // opened in portrait
        mgr.switchTo(ClipboardTab.TODOS)
        box.text = "alpha"
        every { listView.isRegexMode() } returns false
        every { listView.filterState() } returns plannedOnly

        cfg.orientation = LANDSCAPE
        repeat(2) { round ->
            mgr.resetSearchOnHide()               // the app hides the keyboard: onFinishInputView
            mgr.resetSearchOnHide(byUser = true)  // the opener's routing clear, pane already closed
            mgr.resetSearchOnShow()               // the rotation's pane reopened

            assertWithMessage("reopen ${round + 1}").that(mgr.getCurrentTab()).isEqualTo(ClipboardTab.TODOS)
            assertWithMessage("reopen ${round + 1}").that(box.text.toString()).isEqualTo("alpha")
        }
        verify(exactly = 2) { listView.restoreFilters(plannedOnly) }
    }

    /** The user's own close of the reopened pane ends the carry: the next opening starts fresh. */
    @Test
    fun theUsersCloseAfterARotationsReopenStartsTheNextOpeningFresh() {
        val mgr = manager(startTab = ClipboardTab.HISTORY)
        mgr.setField("config", config(todosEnabled = true))
        val cfg = mgr.inOrientation(PORTRAIT)
        val box = mgr.withSearchBox()
        mgr.resetSearchOnShow()
        mgr.switchTo(ClipboardTab.TODOS)
        box.text = "alpha"
        every { listView.filterState() } returns plannedOnly

        cfg.orientation = LANDSCAPE
        mgr.resetSearchOnHide()
        mgr.resetSearchOnShow()
        assertThat(mgr.getCurrentTab()).isEqualTo(ClipboardTab.TODOS)

        mgr.resetSearchOnHide(byUser = true)  // the close button / clipboard key
        mgr.resetSearchOnShow()
        assertThat(mgr.getCurrentTab()).isEqualTo(ClipboardTab.HISTORY)
        assertThat(box.text.toString()).isEmpty()
    }

    /**
     * Saga .83 r39 (5/5 sessions): a Pinned search `clip`; the rotations the pane stays open
     * through reach the manager from the service ([ClipboardManager.onOrientationChanged]), so
     * Chrome's hide at a later rotation, in the orientation the pane was opened in, is still that
     * rotation's close: the tab, search and filters come back instead of History and an empty box.
     */
    @Test
    fun aRotationThePaneStaysOpenThroughStillCarriesItsStateToTheNextReopen() {
        val mgr = manager(startTab = ClipboardTab.HISTORY)
        mgr.setField("config", config(todosEnabled = true))
        val cfg = mgr.inOrientation(LANDSCAPE)
        val box = mgr.withSearchBox()
        mgr.resetSearchOnShow()  // opened in landscape
        mgr.switchTo(ClipboardTab.PINNED)
        box.text = "clip"
        every { listView.isRegexMode() } returns false
        every { listView.filterState() } returns plannedOnly

        cfg.orientation = PORTRAIT
        mgr.onOrientationChanged(PORTRAIT)   // rotated, the pane stays open
        cfg.orientation = LANDSCAPE
        mgr.onOrientationChanged(LANDSCAPE)  // rotated back
        mgr.resetSearchOnHide()              // Chrome hides the keyboard
        mgr.resetSearchOnHide(byUser = true) // the opener's routing clear, pane already closed
        mgr.resetSearchOnShow()              // the show guard's reopen

        assertThat(mgr.getCurrentTab()).isEqualTo(ClipboardTab.PINNED)
        assertThat(box.text.toString()).isEqualTo("clip")
        verify { listView.restoreFilters(plannedOnly) }
    }

    /** Any other close and reopen still starts fresh: empty search box, History. */
    @Test
    fun aCloseAndReopenInOneOrientationStillStartFresh() {
        val mgr = manager(startTab = ClipboardTab.HISTORY)
        mgr.setField("config", config(todosEnabled = true))
        mgr.inOrientation(PORTRAIT)
        val box = mgr.withSearchBox()
        mgr.resetSearchOnShow()
        mgr.switchTo(ClipboardTab.TODOS)
        box.text = "fill"
        every { listView.filterState() } returns plannedOnly

        mgr.resetSearchOnHide()
        mgr.resetSearchOnShow()

        assertThat(mgr.getCurrentTab()).isEqualTo(ClipboardTab.HISTORY)
        assertThat(box.text.toString()).isEmpty()
        verify(exactly = 0) { listView.restoreFilters(any()) }
    }

    private fun config(todosEnabled: Boolean) = mockk<tribixbite.cleverkeys.Config>(relaxed = true).apply {
        clipboard_pinned_enabled = true
        clipboard_todo_enabled = todosEnabled
    }

    @Test
    fun reopeningWithoutASelectionStartsOnHistory() {
        val mgr = manager(startTab = ClipboardTab.PINNED)
        mgr.setField("selectionHolder", ClipboardSelectionHolder())

        mgr.resetSearchOnShow()

        verify(exactly = 1) { listView.setTab(ClipboardTab.HISTORY) }
        assertThat(mgr.getCurrentTab()).isEqualTo(ClipboardTab.HISTORY)
    }

    @Test
    fun rebuildingThePaneKeepsTheSelection() {
        // cleanup() runs on every theme change (the pane is re-inflated); the selection is not
        // view state and must survive it.
        val mgr = manager()
        val holder = ClipboardSelectionHolder()
        holder.start(ClipboardTab.HISTORY)
        mgr.setField("selectionHolder", holder)
        mgr.setField("config", mockk<tribixbite.cleverkeys.Config>(relaxed = true))
        every { listView.resultSummary() } returns (0 to 0L)
        every { listView.isResultsReady() } returns false
        val confirmation = mockk<android.app.AlertDialog>(relaxed = true)
        mgr.setField("bulkDialog", confirmation)

        mgr.cleanup()

        verify { confirmation.dismiss() }
        verify(exactly = 0) { listView.endSelection() }
        assertThat(holder.selection).isNotNull()
    }

    // ----------------------------------------------------- #80: the close buttons

    @Test
    fun theEmojiPaneCloseButtonInvokesTheRegisteredCallback() {
        val closeButton = mockk<ImageButton>(relaxed = true)
        val listener = slot<View.OnClickListener>()
        every { closeButton.setOnClickListener(capture(listener)) } returns Unit

        val pane = emojiPane(closeButton)
        val manager = EmojiSearchManager()
        var closed = 0
        manager.setOnCloseCallback { closed++ }
        manager.initialize(pane)

        assertWithMessage("initialize() must wire the close button, or #80 does nothing")
            .that(listener.isCaptured).isTrue()

        listener.captured.onClick(closeButton)

        assertWithMessage("one tap on the close chevron returns the user to the keyboard")
            .that(closed).isEqualTo(1)
    }

    @Test
    fun theEmojiPaneCloseButtonIsInertUntilACallbackIsRegistered() {
        val closeButton = mockk<ImageButton>(relaxed = true)
        val listener = slot<View.OnClickListener>()
        every { closeButton.setOnClickListener(capture(listener)) } returns Unit

        val manager = EmojiSearchManager()
        manager.initialize(emojiPane(closeButton))

        // No callback registered: tapping must be a no-op, not an NPE, because the pane is
        // inflated before the service hands over its hide-pane lambda.
        listener.captured.onClick(closeButton)
    }

    @Test
    fun theClipboardPaneCloseButtonIsWiredToTheSameCallbackSurface() {
        // The clipboard wiring lives inside getClipboardPane, which inflates a layout and so
        // cannot run under runMockTests. The public surface is asserted here and the wiring is
        // pinned at the source; the real inflated click is covered on-device.
        val mgr = manager()
        var closed = 0
        mgr.setOnCloseCallback { closed++ }

        val field = ClipboardManager::class.java.declaredFields
            .firstOrNull { it.name == "onCloseCallback" }
        assertWithMessage("ClipboardManager.onCloseCallback was renamed — re-point this guard")
            .that(field).isNotNull()
        field!!.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (field.get(mgr) as () -> Unit).invoke()
        assertThat(closed).isEqualTo(1)

        val source = File("src/main/kotlin/tribixbite/cleverkeys/clipboard/ClipboardManager.kt")
        assertWithMessage("expected ${source.path} (run from project root)")
            .that(source.isFile).isTrue()
        val text = source.readText()
        assertWithMessage(
            "the inflated clipboard_close_button must invoke the registered callback (#80)"
        ).that(text.replace(Regex("\\s+"), " "))
            .contains("findViewById<ImageButton>(R.id.clipboard_close_button)?.setOnClickListener { onCloseCallback?.invoke() }")
    }

    // ------------------------------------------------------------------ fixtures

    /** An emoji pane whose findViewById answers with mocks, close button included. */
    private fun emojiPane(closeButton: ImageButton): ViewGroup {
        val pane = mockk<ViewGroup>(relaxed = true)
        every { pane.findViewById<EditText>(R.id.emoji_search_input) } returns mockk(relaxed = true)
        every { pane.findViewById<ImageButton>(R.id.emoji_search_clear) } returns mockk(relaxed = true)
        every { pane.findViewById<ImageButton>(R.id.emoji_close_button) } returns closeButton
        every { pane.findViewById<TextView>(R.id.emoji_no_results) } returns mockk(relaxed = true)
        every { pane.findViewById<EmojiGridView>(R.id.emoji_grid) } returns mockk(relaxed = true)
        every { pane.findViewById<EmojiGroupButtonsBar>(R.id.emoji_group_buttons) } returns mockk(relaxed = true)
        return pane
    }

    private fun Any.getField(name: String): Any? =
        javaClass.declaredFields.first { it.name == name }.apply { isAccessible = true }.get(this)

    private fun Any.setField(name: String, value: Any?) {
        val field = javaClass.declaredFields.firstOrNull { it.name == name }
        assertWithMessage(
            "field '$name' not found on ${javaClass.simpleName} — it was renamed or removed; " +
                "declared: ${javaClass.declaredFields.map { it.name }}"
        ).that(field).isNotNull()
        field!!.isAccessible = true
        field.set(this, value)
    }

    private companion object {
        /** `Configuration.ORIENTATION_PORTRAIT` / `_LANDSCAPE`. */
        const val PORTRAIT = 1
        const val LANDSCAPE = 2
    }
}
