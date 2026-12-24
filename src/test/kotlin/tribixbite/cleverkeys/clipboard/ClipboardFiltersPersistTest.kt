package tribixbite.cleverkeys.clipboard

import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkClass
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.spyk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.ClipboardEntry
import tribixbite.cleverkeys.ClipboardHistoryService
import tribixbite.cleverkeys.ClipboardHistoryView
import tribixbite.cleverkeys.ClipboardTab

/**
 * Maintainer decision 2026-11-30 (r36/r37: the To-dos status filter went back to Active on a tab
 * switch, Pixel `m-tabswitch.png`, and after a manual pane close, Note10+, while the size filter
 * stayed): every clipboard pane filter keeps its value until the user clears it.
 *
 * Scopes stay as they were: size, date and private-only are pane-wide; tags are per tab (each tab
 * has its own tag set); the status filter applies to To-dos only. What changes is that
 * [ClipboardHistoryView.setTab] (a tab switch, and the pane reopen, which re-targets the list at
 * its tab) no longer resets tags and status: the tab left keeps its tags, the tab entered gets its
 * own back. Clear filters ([ClipboardHistoryView.clearAllFilters]) clears every tab. A theme
 * rebuild (a new view) gets them back through [ClipboardHistoryView.paneFilters] /
 * [ClipboardHistoryView.restorePaneFilters], kept by the manager. Not across a process restart:
 * like the size filter, they are in memory (service lifetime).
 *
 * Real view (Objenesis + reflection, the ClipboardHistoryViewStateGuardsTest idiom), mock tier.
 */
class ClipboardFiltersPersistTest {

    private val objenesis = ObjenesisStd()
    private lateinit var view: ClipboardHistoryView

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
    }

    @After
    fun teardown() = unmockkAll()

    private fun buildView(tab: ClipboardTab): ClipboardHistoryView {
        val v = spyk(objenesis.newInstance(ClipboardHistoryView::class.java))
        every { v.context } returns mockk(relaxed = true)
        every { v.parent } returns null
        every { v.invalidate() } just runs
        v.setField("service", mockk<ClipboardHistoryService>(relaxed = true))
        v.setField("paginatedHistory", emptyList<ClipboardEntry>())
        v.setField("currentTab", tab)
        v.setField("expandedStates", mutableMapOf<Long, Boolean>())
        v.setField("tagFilterSelected", emptySet<String>())
        v.setField("statusFilterActive", true)
        v.setField("searchFilter", "")
        val cacheClass = Class.forName("tribixbite.cleverkeys.ClipboardHistoryView\$thumbnailCache\$1")
        v.setField("thumbnailCache", mockkClass(cacheClass.kotlin, relaxed = true))
        v.setField("animatedCache", mutableMapOf<String, Any>())
        val adapterClass = Class.forName("tribixbite.cleverkeys.ClipboardHistoryView\$ClipboardEntriesAdapter")
        val adapter = spyk(objenesis.newInstance(adapterClass) as android.widget.BaseAdapter)
        every { adapter.notifyDataSetChanged() } just runs
        adapter.setField("this\$0", v)
        v.setField("clipboardAdapter", adapter)
        v.acceptLoadedHistory(emptyList())
        return v
    }

    @Test
    fun theTodosStatusFilterSurvivesTabSwitches() {
        view = buildView(ClipboardTab.TODOS)
        view.setStatusFilter(active = false, planned = true, completed = false)
        view.setTab(ClipboardTab.HISTORY)
        view.setTab(ClipboardTab.PINNED)
        view.setTab(ClipboardTab.TODOS)
        assertWithMessage("Planned only, as the user left it").that(view.getStatusFilter())
            .isEqualTo(Triple(false, true, false))
    }

    @Test
    fun tagFiltersStayPerTabAndSurviveTabSwitches() {
        view = buildView(ClipboardTab.PINNED)
        view.setTagFilter(setOf("work"), matchAll = true)
        view.setTab(ClipboardTab.TODOS)
        assertWithMessage("To-dos has its own tag set: none yet").that(view.getTagFilter()).isEmpty()
        view.setTagFilter(setOf("home"), matchAll = false)
        view.setTab(ClipboardTab.PINNED)
        assertWithMessage("Pinned's tags back").that(view.getTagFilter()).containsExactly("work")
        assertWithMessage("with its AND mode").that(view.isTagFilterMatchAll()).isTrue()
        view.setTab(ClipboardTab.TODOS)
        assertWithMessage("To-dos' tags back").that(view.getTagFilter()).containsExactly("home")
        assertWithMessage("with its OR mode").that(view.isTagFilterMatchAll()).isFalse()
    }

    /** The pane reopen (manual close, keyboard hide) re-targets the list at its tab: nothing resets. */
    @Test
    fun aPaneReopenOnTheSameTabKeepsEveryFilter() {
        view = buildView(ClipboardTab.TODOS)
        view.setStatusFilter(active = true, planned = true, completed = true)
        view.setTagFilter(setOf("errand"), matchAll = false)
        view.setSizeFilter(1_024L, null)
        view.setPrivateOnlyFilter(true)
        view.setTab(ClipboardTab.TODOS)
        assertWithMessage("status").that(view.getStatusFilter()).isEqualTo(Triple(true, true, true))
        assertWithMessage("tags").that(view.getTagFilter()).containsExactly("errand")
        assertWithMessage("size").that(view.getSizeFilter()).isEqualTo(1_024L to null)
        assertWithMessage("private only").that(view.isPrivateOnlyFilter()).isTrue()
        assertWithMessage("the filter icon shows them").that(view.hasActiveFilters()).isTrue()
    }

    @Test
    fun clearFiltersClearsEveryTab() {
        view = buildView(ClipboardTab.PINNED)
        view.setTagFilter(setOf("work"), matchAll = true)
        view.setTab(ClipboardTab.TODOS)
        view.setStatusFilter(active = false, planned = false, completed = true)
        view.clearAllFilters()
        assertWithMessage("status back to its default").that(view.getStatusFilter()).isEqualTo(Triple(true, false, false))
        view.setTab(ClipboardTab.PINNED)
        assertWithMessage("Pinned's tags cleared too").that(view.getTagFilter()).isEmpty()
    }

    /** A theme change rebuilds the pane: the new view gets every filter, every tab's tags included. */
    @Test
    fun aRebuiltViewGetsEveryFilterBack() {
        view = buildView(ClipboardTab.PINNED)
        view.setTagFilter(setOf("work"), matchAll = true)
        view.setTab(ClipboardTab.TODOS)
        view.setStatusFilter(active = false, planned = true, completed = true)
        view.setSizeFilter(0L, 4_096L)
        val kept = view.paneFilters()

        val rebuilt = buildView(ClipboardTab.TODOS)
        rebuilt.restorePaneFilters(kept)
        assertWithMessage("status").that(rebuilt.getStatusFilter()).isEqualTo(Triple(false, true, true))
        assertWithMessage("size").that(rebuilt.getSizeFilter()).isEqualTo(0L to 4_096L)
        assertWithMessage("To-dos had no tags").that(rebuilt.getTagFilter()).isEmpty()
        rebuilt.setTab(ClipboardTab.PINNED)
        assertWithMessage("Pinned's tags").that(rebuilt.getTagFilter()).containsExactly("work")
        assertWithMessage("its AND mode").that(rebuilt.isTagFilterMatchAll()).isTrue()
    }

    private fun Any.setField(name: String, value: Any?) {
        var cls: Class<*>? = javaClass
        while (cls != null) {
            val field = cls.declaredFields.firstOrNull { it.name == name }
            if (field != null) {
                field.isAccessible = true
                field.set(this, value)
                return
            }
            cls = cls.superclass
        }
        throw AssertionError("field '$name' not found on ${javaClass.name}")
    }
}
