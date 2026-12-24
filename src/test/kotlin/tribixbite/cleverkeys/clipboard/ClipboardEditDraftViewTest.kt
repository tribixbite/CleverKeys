package tribixbite.cleverkeys.clipboard

import android.content.Context
import android.text.Editable
import android.text.Spannable
import android.text.TextWatcher
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkClass
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.slot
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.ClipboardEntry
import tribixbite.cleverkeys.ClipboardHistoryService
import tribixbite.cleverkeys.ClipboardHistoryView
import tribixbite.cleverkeys.ClipboardTab
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.EditEntryResult
import tribixbite.cleverkeys.R

/**
 * Persistent inline edits (maintainer 2026-11-29): "if the user has tapped edit for any
 * todo/clipboard/pinned entry, it should stay active/in edit mode (including edits) until the
 * user presses x or check" — across pane close/reopen, another pane opening, keyboard hide, app
 * switch and rotation (which can recreate the view).
 *
 * Drives the REAL ClipboardHistoryView edit API and `ClipboardEntriesAdapter.getView`: an edit
 * is suspended into a [ClipboardEditDraft] (the view leaves edit mode, so typing goes to the
 * app), and a FRESH view (a recreated pane) resumes it once its tab's rows load: same row, text,
 * caret and page; filters cannot hide it; the list moves to its page. A row gone meanwhile ends
 * the draft; a row whose text changed resumes with the "changed" error.
 */
class ClipboardEditDraftViewTest {

    private val objenesis = ObjenesisStd()
    private lateinit var service: ClipboardHistoryService
    private lateinit var view: ClipboardHistoryView
    private lateinit var adapter: android.widget.BaseAdapter
    private lateinit var context: Context
    private lateinit var rowView: View
    private lateinit var parent: ViewGroup
    private lateinit var field: EditText
    private val widgets = mutableMapOf<Int, View>()
    private val fieldTexts = mutableListOf<String>()
    private val labels = mutableListOf<String>()
    private val watcher = slot<TextWatcher>()
    private var entered = 0
    private var exited = 0
    private var ended = 0

    private val huge = "abcdefghij".repeat(52_400)  // 524,000 chars → 20,000-char pages
    private val pageSize = ClipboardEditPages.PAGE_MAX_CHARS
    private val pageCount = (huge.length + pageSize - 1) / pageSize

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        setGlobalConfig(objenesis.newInstance(Config::class.java))
        service = mockk(relaxed = true)
        context = mockk(relaxed = true)
        every { context.getString(R.string.clipboard_edit_page, *anyVararg()) } answers {
            @Suppress("UNCHECKED_CAST")
            val args = (it.invocation.args[1] as Array<Any?>)
            "Page ${args[0]} of ${args[1]}"
        }
        every { context.getString(R.string.clipboard_entry_preview_truncated, *anyVararg()) } returns "NOTE"
        buildRow()
    }

    @After
    fun teardown() {
        setGlobalConfig(null)
        unmockkAll()
    }

    // ---------------------------------------------------------------- fixtures

    private fun entry(content: String, rowId: Long, ts: Long = 1_700_000_000_000L + rowId, private: Boolean = false) =
        spyk(ClipboardEntry(content = content, timestamp = ts, isPrivate = private, rowId = rowId)) {
            every { getFormattedText(any(), any(), any()) } returns mockk<Spannable>(relaxed = true)
            every { getFormattedTodoText(any(), any(), any(), any(), any()) } returns mockk<Spannable>(relaxed = true)
        }

    /** A view with [entries] loaded on [tab] — or, with `loaded = false`, one still loading. */
    private fun buildView(entries: List<ClipboardEntry>, tab: ClipboardTab = ClipboardTab.HISTORY, loaded: Boolean = true) {
        view = spyk(objenesis.newInstance(ClipboardHistoryView::class.java))
        every { view.context } returns context
        every { view.invalidate() } just runs
        every { view.childCount } returns 0  // no attached rows: the field lookup uses its cache
        view.setField("service", service)
        view.setField("searchFilter", "")
        view.setField("history", emptyList<ClipboardEntry>())
        view.setField("filteredHistory", emptyList<ClipboardEntry>())
        view.setField("paginatedHistory", emptyList<ClipboardEntry>())
        view.setField("expandedStates", mutableMapOf<Long, Boolean>())
        view.setField("currentTab", tab)
        view.setField("statusFilterActive", true)
        view.setField("tagFilterSelected", emptySet<String>())
        val cacheClass = Class.forName("tribixbite.cleverkeys.ClipboardHistoryView\$thumbnailCache\$1")
        view.setField("thumbnailCache", mockkClass(cacheClass.kotlin, relaxed = true))
        view.setField("animatedCache", mutableMapOf<String, Boolean>())
        view.setField("deleteActionDelegate", mockk<View.AccessibilityDelegate>(relaxed = true))
        view.setField("pageFirstDelegate", mockk<View.AccessibilityDelegate>(relaxed = true))
        view.setField("pageLastDelegate", mockk<View.AccessibilityDelegate>(relaxed = true))
        val adapterClass = Class.forName("tribixbite.cleverkeys.ClipboardHistoryView\$ClipboardEntriesAdapter")
        adapter = spyk(objenesis.newInstance(adapterClass) as android.widget.BaseAdapter)
        every { adapter.notifyDataSetChanged() } just runs
        adapter.setField("this\$0", view)
        view.setField("clipboardAdapter", adapter)
        every { view.reloadInBackground() } just runs
        every { view.parent } returns null
        // Counted per view: a test that recreates the view counts the new one's callbacks only.
        entered = 0; exited = 0; ended = 0
        view.onEditModeEntered = { entered++ }
        view.onEditModeExited = { exited++ }
        view.onEditDraftEnded = { ended++ }
        if (loaded) view.acceptLoadedHistory(entries, tab)
    }

    private inline fun <reified T : View> widget(id: Int): T =
        mockk<T>(relaxed = true).also { widgets[id] = it }

    private fun buildRow() {
        parent = mockk(relaxed = true)
        rowView = mockk(relaxed = true)
        every { rowView.findViewById<TextView>(R.id.clipboard_entry_text) } returns widget(R.id.clipboard_entry_text)
        field = widget(R.id.clipboard_entry_edit_field)
        every { rowView.findViewById<EditText>(R.id.clipboard_entry_edit_field) } returns field
        every { field.setText(any<CharSequence>()) } answers { fieldTexts += firstArg<CharSequence>().toString() }
        every { field.addTextChangedListener(capture(watcher)) } just runs
        // A relaxed mock's parent chain never ends; the view's "is this row in my list" walk
        // (activeEditingEditText) would follow it forever.
        every { field.parent } returns null
        every { rowView.findViewById<TextView>(R.id.clipboard_entry_edit_error) } returns widget(R.id.clipboard_entry_edit_error)
        val label = widget<TextView>(R.id.clipboard_entry_edit_page_label)
        every { rowView.findViewById<TextView>(R.id.clipboard_entry_edit_page_label) } returns label
        every { label.text = any() } answers { labels += firstArg<CharSequence>().toString() }
        every { rowView.findViewById<TextView>(R.id.clipboard_entry_private_badge) } returns widget(R.id.clipboard_entry_private_badge)
        every { rowView.findViewById<TextView>(R.id.clipboard_entry_provenance) } returns widget(R.id.clipboard_entry_provenance)
        every { rowView.findViewById<CheckBox>(R.id.clipboard_entry_select) } returns widget(R.id.clipboard_entry_select)
        every { rowView.findViewById<FrameLayout>(R.id.clipboard_entry_thumbnail_container) } returns widget(R.id.clipboard_entry_thumbnail_container)
        every { rowView.findViewById<ImageView>(R.id.clipboard_entry_thumbnail) } returns widget(R.id.clipboard_entry_thumbnail)
        every { rowView.findViewById<ImageView>(R.id.clipboard_entry_play_badge) } returns widget(R.id.clipboard_entry_play_badge)
        for (id in intArrayOf(
            R.id.clipboard_entry_primary_buttons, R.id.clipboard_entry_edit_buttons,
            R.id.clipboard_entry_delete_row, R.id.clipboard_entry_secondary_buttons,
            R.id.clipboard_entry_edit_pager,
        )) {
            every { rowView.findViewById<LinearLayout>(id) } returns widget(id)
        }
        for (id in intArrayOf(
            R.id.clipboard_entry_expand, R.id.clipboard_entry_edit, R.id.clipboard_entry_paste,
            R.id.clipboard_entry_addpin, R.id.clipboard_entry_unpin, R.id.clipboard_entry_addtodo,
            R.id.clipboard_entry_done, R.id.clipboard_entry_status, R.id.clipboard_entry_tags,
            R.id.clipboard_entry_save, R.id.clipboard_entry_cancel, R.id.clipboard_entry_delete,
            R.id.clipboard_entry_edit_page_prev, R.id.clipboard_entry_edit_page_next,
        )) {
            every { rowView.findViewById<View>(id) } returns widget<View>(id)
        }
    }

    /** Bind the row at [pos] of the current page, as ListView does. */
    private fun render(pos: Int = 0): View = adapter.getView(pos, rowView, parent)

    /** What the user's typing does: the field's watcher reports its new text. */
    private fun type(newText: String) {
        val editable = mockk<Editable>(relaxed = true)
        every { editable.toString() } returns newText
        watcher.captured.afterTextChanged(editable)
    }

    private fun paginated(): List<ClipboardEntry> {
        @Suppress("UNCHECKED_CAST")
        return view.getField("paginatedHistory") as List<ClipboardEntry>
    }

    /** Edit [rows] row [pos] on [tab], type [typed], put the caret at [caret], then suspend. */
    private fun suspendedEdit(rows: List<ClipboardEntry>, pos: Int, typed: String, caret: Int,
                              tab: ClipboardTab = ClipboardTab.HISTORY): ClipboardEditDraft {
        buildView(rows, tab)
        view.edit_entry(pos)
        render(pos)
        type(typed)
        view.setField("editingCursorPosition", caret)
        return view.suspendEdit()!!
    }

    // ---------------------------------------------------------------- tests

    @Test
    fun suspendingLeavesEditModeButKeepsTheEdit() {
        val rows = listOf(entry("first clip", 1), entry("second clip", 2))
        val draft = suspendedEdit(rows, pos = 1, typed = "second clip, edited", caret = 6)

        assertWithMessage("typing must reach the app while the pane is hidden")
            .that(view.isEditing()).isFalse()
        assertThat(draft.tab).isEqualTo(ClipboardTab.HISTORY)
        assertThat(draft.rowId).isEqualTo(2L)
        assertThat(draft.originalContent).isEqualTo("second clip")
        assertThat(draft.fieldText).isEqualTo("second clip, edited")
        assertThat(draft.selectionEnd).isEqualTo(6)
        assertWithMessage("a suspension is not the end of the session").that(ended).isEqualTo(0)
        assertWithMessage("the chrome unlocks with the pane gone").that(exited).isEqualTo(1)
        verify(exactly = 0) { service.editEntryContent(any(), any(), any(), any()) }
    }

    @Test
    fun aRecreatedViewResumesTheSameRowTextAndCaret() {
        val rows = listOf(entry("first clip", 1), entry("second clip", 2))
        val draft = suspendedEdit(rows, pos = 1, typed = "second clip, edited", caret = 6)

        // Rotation / theme rebuild: a new view, the pane opening on the draft's tab, rows loading.
        fieldTexts.clear()
        buildView(rows, loaded = false)
        view.resumeEdit(draft)
        assertWithMessage("nothing to bind before the rows load").that(view.isEditing()).isFalse()
        view.acceptLoadedHistory(rows, ClipboardTab.HISTORY)

        assertThat(view.isEditing()).isTrue()
        assertWithMessage("the pane chrome locks again").that(entered).isEqualTo(1)
        render(1)
        assertThat(fieldTexts.last()).isEqualTo("second clip, edited")
        verify { field.setSelection(6) }
        assertWithMessage("the other row is not the edited one").that(view.getField("editingRowId")).isEqualTo(2L)

        // And it saves where it was opened.
        every { service.editEntryContent(any(), any(), any(), any()) } returns EditEntryResult.Success
        view.save_edit()
        verify(exactly = 1) { service.editEntryContent("second clip", "second clip, edited", ClipboardTab.HISTORY, 2L) }
        assertWithMessage("Save ends the draft").that(ended).isEqualTo(1)
    }

    @Test
    fun cancelEndsTheDraft() {
        val rows = listOf(entry("a clip", 1))
        val draft = suspendedEdit(rows, pos = 0, typed = "a clip!", caret = 7)
        buildView(rows)
        view.resumeEdit(draft)

        view.cancelEdit()

        assertThat(view.isEditing()).isFalse()
        assertThat(ended).isEqualTo(1)
    }

    /**
     * Saga r33 (release 3b072b373): while one row is being edited (or a resumed draft is), a
     * second row's edit pencil looked enabled and a tap on it silently did nothing (the listener
     * ignores it while editing). It is dimmed and not clickable, as the edit lock dims the tabs;
     * its contentDescription is untouched. Save / Cancel give it back.
     */
    @Test
    fun otherRowsEditPencilsAreDisabledWhileAnEditIsActive() {
        val rows = listOf(entry("first clip", 1), entry("second clip", 2))
        buildView(rows)
        val pencil = widgets.getValue(R.id.clipboard_entry_edit)

        render(1)
        verify { pencil.isEnabled = true }
        verify { pencil.alpha = 1.0f }

        view.edit_entry(0)
        render(1)
        verify { pencil.isEnabled = false }
        verify { pencil.isClickable = false }
        verify { pencil.alpha = 0.3f } // the edit lock's dim of the tabs and search box
        verify(exactly = 0) { pencil.contentDescription = any() }

        view.cancelEdit()
        render(1)
        verify(atLeast = 2) { pencil.isEnabled = true }
        verify(atLeast = 2) { pencil.alpha = 1.0f }

        // A resumed draft locks them the same way.
        val draft = suspendedEdit(rows, pos = 0, typed = "first clip!", caret = 3)
        buildView(rows)
        view.resumeEdit(draft)
        render(1)
        verify(atLeast = 2) { pencil.isEnabled = false }
    }

    @Test
    fun aRowDeletedMeanwhileEndsTheDraft() {
        val rows = listOf(entry("keep", 1), entry("gone", 2))
        val draft = suspendedEdit(rows, pos = 1, typed = "gone, edited", caret = 4)

        buildView(listOf(rows[0]))
        view.resumeEdit(draft)

        assertThat(view.isEditing()).isFalse()
        assertThat(ended).isEqualTo(1)
        assertThat(entered).isEqualTo(0)
    }

    @Test
    fun aRowWhoseTextChangedResumesWithTheChangedError() {
        val rows = listOf(entry("old text", 5))
        val draft = suspendedEdit(rows, pos = 0, typed = "old text, mine", caret = 3)

        buildView(listOf(entry("newer text", 5)))
        view.resumeEdit(draft)

        assertThat(view.isEditing()).isTrue()
        assertThat(view.getField("editingErrorRes")).isEqualTo(R.string.clipboard_edit_changed)
        render(0)
        assertWithMessage("the user's text, not the row's").that(fieldTexts.last()).isEqualTo("old text, mine")
        // Save stays keyed on the text as opened: the newer row is never silently overwritten.
        every { service.editEntryContent(any(), any(), any(), any()) } returns EditEntryResult.EntryChanged
        view.save_edit()
        verify { service.editEntryContent("old text", "old text, mine", ClipboardTab.HISTORY, any()) }
        assertThat(view.isEditing()).isTrue()
    }

    @Test
    fun aRowReinsertedUnderANewIdIsFoundByItsText() {
        val rows = listOf(entry("same text", 3))
        val draft = suspendedEdit(rows, pos = 0, typed = "same text+", caret = 10)

        buildView(listOf(entry("other", 8), entry("same text", 9)))
        view.resumeEdit(draft)

        assertThat(view.isEditing()).isTrue()
        assertThat(view.getField("editingRowId")).isEqualTo(9L)
    }

    @Test
    fun aPagedEditResumesOnItsPageWithItsUnsavedPages() {
        val rows = listOf(entry(huge, 1))
        buildView(rows, ClipboardTab.PINNED)
        view.edit_entry(0)
        render()
        type("FIRST" + huge.substring(0, pageSize))   // unsaved edit on page 1 (overflows by 5)
        view.editPageNext()
        render()
        view.editPageNext()
        render()
        val page3 = huge.substring(pageSize, 2 * pageSize)
        assertThat(fieldTexts.last()).isEqualTo(page3)
        type(page3.replaceFirst("abc", "MID"))
        view.setField("editingCursorPosition", 3)
        val draft = view.suspendEdit()!!

        fieldTexts.clear(); labels.clear()
        buildView(rows, ClipboardTab.PINNED)
        view.resumeEdit(draft)
        render()

        assertWithMessage("the field holds the page the user was on, with its edit")
            .that(fieldTexts.last()).isEqualTo(page3.replaceFirst("abc", "MID"))
        assertThat(labels.last()).isEqualTo("Page 3 of ${pageCount + 1}")
        verify { field.setSelection(3) }
        every { service.editEntryContent(any(), any(), any(), any()) } returns EditEntryResult.Success
        view.save_edit()
        val expected = "FIRST" + huge.substring(0, pageSize) + page3.replaceFirst("abc", "MID") +
            huge.substring(2 * pageSize)
        verify(exactly = 1) { service.editEntryContent(huge, expected, ClipboardTab.PINNED, any()) }
    }

    @Test
    fun aFilterCannotHideTheResumedRow() {
        // The pane keeps its date / size / private-only filters across a close; a To-do's status
        // filter resets to "active" on reopen. Neither may hide the row being edited.
        val rows = listOf(entry("active todo", 1), entry("done todo", 2))
        val draft = suspendedEdit(rows, pos = 1, typed = "done todo, edited", caret = 4, tab = ClipboardTab.TODOS)

        buildView(rows, ClipboardTab.TODOS, loaded = false)
        view.setField("privateOnlyFilter", true)     // neither row is private
        view.resumeEdit(draft)
        view.acceptLoadedHistory(rows, ClipboardTab.TODOS)

        assertThat(paginated().map { it.rowId }).containsExactly(2L)
        render(0)
        assertThat(fieldTexts.last()).isEqualTo("done todo, edited")
    }

    @Test
    fun theListMovesToThePageHoldingTheResumedRow() {
        val rows = (1..150L).map { entry("clip $it", it) }
        val draft = suspendedEdit(rows, pos = 20, typed = "clip 21 edited", caret = 2)
        // The draft row is at index 20 of the list; reopen with it moved to index 120.
        val reordered = rows.filterNot { it.rowId == 21L }.toMutableList().apply { add(120, entry("clip 21", 21)) }

        buildView(reordered)
        view.resumeEdit(draft)

        assertThat(view.getField("currentPage")).isEqualTo(1)
        assertThat(paginated().indexOfFirst { it.rowId == 21L }).isEqualTo(20)
    }

    @Test
    fun aDraftForAnotherTabWaitsAndIsDroppedOnATabChange() {
        val rows = listOf(entry("pinned clip", 1))
        val draft = suspendedEdit(rows, pos = 0, typed = "pinned clip!", caret = 3, tab = ClipboardTab.PINNED)

        buildView(rows, ClipboardTab.HISTORY)
        view.resumeEdit(draft)
        assertWithMessage("a History load never resumes a Pinned draft").that(view.isEditing()).isFalse()
        assertThat(view.hasPendingDraft()).isTrue()
        assertWithMessage("the manager still holds it").that(ended).isEqualTo(0)
    }

    @Test
    fun aPrivateRowsDraftStaysPrivate() {
        val rows = listOf(entry("secret", 4, private = true))
        val draft = suspendedEdit(rows, pos = 0, typed = "secret2", caret = 7)

        assertThat(draft.isPrivate).isTrue()
        buildView(rows)
        view.resumeEdit(draft)
        assertWithMessage("the cut/copy confirmation still applies after a resume")
            .that(view.getField("editingIsPrivate")).isEqualTo(true)
    }

    /**
     * r39 (Note10+ twice, Pixel 2/2 after a rotation): Chrome's empty textarea latched
     * auto-capitalisation's Shift, the user tapped a row's pencil and typed `x`: `r39 edit oneX`.
     * The pane's "an inline field owns typing" report (which drops that Shift,
     * KeyEventHandler.onInlineFieldOpened) ran from onEditModeEntered, BEFORE the view was editing,
     * so the handler saw no inline field and kept the Shift; the same for a draft resumed after a
     * rotation. The view now reports it once the edit is live, for a new edit and a resumed one.
     */
    @Test
    fun theEditFieldReportsThatItOwnsTypingOnceTheEditIsLive() {
        val rows = listOf(entry("r39 edit one", 1), entry("second clip", 2))
        buildView(rows)
        val editingWhenReported = mutableListOf<Boolean>()
        view.onEditFieldOwnsTyping = { editingWhenReported += view.isEditing() }

        view.edit_entry(0)
        assertWithMessage("a new edit reports once, with the edit live")
            .that(editingWhenReported).containsExactly(true)

        // A rotation: the edit is suspended and a recreated view resumes it once its rows load.
        render(0)
        val draft = view.suspendEdit()!!
        buildView(rows, loaded = false)
        editingWhenReported.clear()
        view.onEditFieldOwnsTyping = { editingWhenReported += view.isEditing() }
        view.resumeEdit(draft)
        view.acceptLoadedHistory(rows, ClipboardTab.HISTORY)
        assertWithMessage("a resumed edit reports once, with the edit live")
            .that(editingWhenReported).containsExactly(true)
    }

    // ---------------------------------------------------------------- helpers

    private fun setGlobalConfig(config: Config?) {
        val f = Config::class.java.getDeclaredField("_globalConfig")
        f.isAccessible = true
        f.set(null, config)
    }

    private fun Any.findField(name: String): java.lang.reflect.Field {
        var cls: Class<*>? = javaClass
        while (cls != null) {
            cls.declaredFields.firstOrNull { it.name == name }?.let { it.isAccessible = true; return it }
            cls = cls.superclass
        }
        throw AssertionError("field '$name' not found on ${javaClass.name} — renamed or removed; re-point this test")
    }

    private fun Any.setField(name: String, value: Any?) = findField(name).set(this, value)

    private fun Any.getField(name: String): Any? = findField(name).get(this)
}
