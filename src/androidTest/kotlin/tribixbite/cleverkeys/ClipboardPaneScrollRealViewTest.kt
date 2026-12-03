package tribixbite.cleverkeys

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The clipboard pane's scroll position on two paths whose fixes were tested only against a mocked
 * `ScrollView.scrollTo` (ClipboardTabsAndPaneCloseTest, ClipboardPagedEditViewTest). Here the
 * ScrollViews, rows, focus and layout passes are real ([ClipboardEditTestActivity]):
 *
 * - 0b99cc3a6 (Note10+ r33): the History pane reopened scrolled past the newest rows. Its
 *   ScrollView kept the last offset, and a focused view inside it is one ScrollView keeps on
 *   screen. `ClipboardManager.resetSearchOnShow` without a draft now clears that focus and scrolls
 *   to the top.
 * - b152d36bd (r34, Pixel / Saga): a re-bound edit row brought its FIELD into view by focus,
 *   leaving its ✓ / ✕ (7 dp above the field) under the pane's top edge. The bind's posted focus
 *   block now scrolls the controls into view for every edit (`revealEditControls`), not only for a
 *   paged edit's pager.
 */
@RunWith(AndroidJUnit4::class)
class ClipboardPaneScrollRealViewTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var context: Context

    @Before
    fun setup() {
        context = instrumentation.targetContext
        TestConfigHelper.ensureConfigInitialized(context)
        clearTables()
    }

    @After
    fun teardown() = clearTables()

    /** A hosted view's attach-time load reads the REAL tables, so each test starts empty. */
    private fun clearTables() {
        val db = ClipboardDatabase.getInstance(context).writableDatabase
        db.delete("clipboard_entries", null, null)
        db.delete("pinned_entries", null, null)
        db.delete("todo_entries", null, null)
    }

    private fun settle() {
        instrumentation.waitForIdleSync()
        Thread.sleep(300)
        instrumentation.waitForIdleSync()
    }

    private fun setField(obj: Any, name: String, value: Any?) {
        var cls: Class<*>? = obj.javaClass
        while (cls != null) {
            val f = cls.declaredFields.firstOrNull { it.name == name }
            if (f != null) {
                f.isAccessible = true
                f.set(obj, value)
                return
            }
            cls = cls.superclass
        }
        throw AssertionError("no field $name on ${obj.javaClass.name}")
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> getField(obj: Any, name: String): T? {
        var cls: Class<*>? = obj.javaClass
        while (cls != null) {
            val f = cls.declaredFields.firstOrNull { it.name == name }
            if (f != null) {
                f.isAccessible = true
                return f.get(obj) as T?
            }
            cls = cls.superclass
        }
        throw AssertionError("no field $name on ${obj.javaClass.name}")
    }

    /** [view]'s top within [scroll]'s content (the sum of `top` up the parent chain). */
    private fun topIn(scroll: ScrollView, view: View): Int {
        var top = 0
        var v: View = view
        while (true) {
            top += v.top
            val p = v.parent
            if (p === scroll) return top
            v = p as View
        }
    }

    /** The edit field of the row being edited ([ClipboardHistoryView]'s live field). */
    private fun editField(chv: ClipboardHistoryView): EditText {
        val getter = ClipboardHistoryView::class.java.getDeclaredMethod("getActiveEditingEditText")
        getter.isAccessible = true
        return getter.invoke(chv) as EditText
    }

    /**
     * The ✓ / ✕ column of the row being edited. Every row has one (hidden unless editing), so it is
     * looked up inside the edited row: the row is the list's child holding the live field.
     */
    private fun editButtons(chv: ClipboardHistoryView): View {
        var v: View = editField(chv)
        while (v.parent !== chv) v = v.parent as View
        return v.findViewById(R.id.clipboard_entry_edit_buttons)
    }

    // ------------------------------------------------------------------ 0b99cc3a6

    @Test
    fun reopeningThePaneWithoutADraftPutsTheRealScrollViewBackAtTheNewestRow() {
        ActivityScenario.launch(ClipboardEditTestActivity::class.java).use { scenario ->
            lateinit var manager: ClipboardManager
            lateinit var scroll: ScrollView
            lateinit var focusable: View
            scenario.onActivity { activity ->
                manager = ClipboardManager(activity, Config.globalConfig())
                val pane = manager.getClipboardPane(LayoutInflater.from(activity))
                activity.container.addView(pane, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, PANE_PX))
                scroll = pane.findViewById(R.id.clipboard_content_scroll)
                // Content taller than the viewport, whatever History holds on the phone, with a
                // focusable view in it below the fold: a row button the user tapped last time.
                // (ScrollView takes one child: the list goes into a column with that button.)
                val list = scroll.getChildAt(0)
                scroll.removeView(list)
                val column = android.widget.LinearLayout(activity).apply { orientation = android.widget.LinearLayout.VERTICAL }
                column.addView(list, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                list.minimumHeight = PANE_PX * 3
                focusable = android.widget.Button(activity).apply {
                    text = "row button"
                    isFocusableInTouchMode = true
                }
                column.addView(focusable, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PANE_PX))
                column.addView(View(activity), android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PANE_PX * 3))
                scroll.addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            settle()
            instrumentation.runOnMainSync {
                assertTrue("the focusable row takes focus", focusable.requestFocus())
                scroll.scrollTo(0, PANE_PX * 3)
            }
            settle()
            instrumentation.runOnMainSync { assertEquals("scrolled away from the top", PANE_PX * 3, scroll.scrollY) }

            instrumentation.runOnMainSync { manager.resetSearchOnShow() }
            settle()
            // The list grows above the focused view, as new copies do (a re-layout).
            instrumentation.runOnMainSync {
                val list = (scroll.getChildAt(0) as ViewGroup).getChildAt(0)
                list.minimumHeight = PANE_PX * 4
                list.requestLayout()
            }
            settle()
            instrumentation.runOnMainSync {
                assertEquals("the reopened pane shows its newest row (top)", 0, scroll.scrollY)
                assertFalse("no view inside the pane keeps focus", scroll.hasFocus())
            }
        }
    }

    // ------------------------------------------------------------------ b152d36bd

    @Test
    fun aReboundEditRowScrollsItsSaveAndCancelIntoView() {
        // Row 1 is edited; the rows around it make the pane's content taller than its viewport.
        val entries = (0 until 10).map { i ->
            ClipboardEntry(content = "clipboard row $i", timestamp = 1_700_000_010_000L - i * 1_000L)
        }
        ActivityScenario.launch(ClipboardEditTestActivity::class.java).use { scenario ->
            lateinit var chv: ClipboardHistoryView
            lateinit var pane: ScrollView
            scenario.onActivity { activity ->
                val themed = ContextThemeWrapper(activity, R.style.Dark)
                chv = ClipboardHistoryView(themed, null)
                setField(chv, "currentTab", ClipboardTab.HISTORY)
                pane = ScrollView(themed)
                pane.addView(chv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                activity.container.addView(pane, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, PANE_PX))
            }
            settle() // the view's own load replaces the rows on attach; show the test rows after it
            instrumentation.runOnMainSync {
                setField(chv, "paginatedHistory", entries)
                getField<BaseAdapter>(chv, "clipboardAdapter")!!.notifyDataSetChanged()
            }
            settle()
            instrumentation.runOnMainSync { chv.edit_entry(1) }
            settle()

            // Scroll so the field's top is just inside the viewport and ✓ / ✕ (above it) are cut,
            // then take focus off the field: the next bind focuses it again, as a reopened draft's.
            var buttonsTop = 0
            instrumentation.runOnMainSync {
                val field = editField(chv)
                val buttons = editButtons(chv)
                assertTrue("the edit row's ✓ / ✕ column is shown", buttons.isShown)
                val fieldTop = topIn(pane, field)
                buttonsTop = topIn(pane, buttons)
                assertTrue("✓ / ✕ start above the field ($buttonsTop vs $fieldTop)", buttonsTop < fieldTop)
                assertTrue("the field fits the pane", field.height <= PANE_PX)
                field.clearFocus()
                pane.scrollTo(0, fieldTop - 1)
            }
            settle()
            instrumentation.runOnMainSync {
                assertTrue("✓ / ✕ are cut before the re-bind (${pane.scrollY} > $buttonsTop)", pane.scrollY > buttonsTop)
                getField<BaseAdapter>(chv, "clipboardAdapter")!!.notifyDataSetChanged()
            }
            settle()
            instrumentation.runOnMainSync {
                val top = topIn(pane, editButtons(chv)) - pane.paddingTop
                assertTrue(
                    "after the re-bind ✓ / ✕ are fully in view (top $top, scrollY ${pane.scrollY})",
                    top >= pane.scrollY,
                )
            }
        }
    }

    private companion object {
        /** A landscape-sized pane: a few rows tall. */
        const val PANE_PX = 420
    }
}
