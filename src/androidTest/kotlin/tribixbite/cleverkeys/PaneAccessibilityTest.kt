package tribixbite.cleverkeys

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.gif.GifCategory
import tribixbite.cleverkeys.gif.GifGroupButtonsBar

/**
 * The emoji, GIF and clipboard panes' tabs and page arrows as an accessibility service meets them
 * (audit 2026-12-24): each is focusable, has a name of its own, and acts on `performClick()`.
 */
@RunWith(AndroidJUnit4::class)
class PaneAccessibilityTest {

    /** The clipboard pane's list reads the settings while it loads. */
    @Before
    fun setUp() {
        TestConfigHelper.ensureConfigInitialized(InstrumentationRegistry.getInstrumentation().targetContext)
    }

    private fun withPane(layout: Int, block: (ViewGroup) -> Unit) {
        ActivityScenario.launch(ClipboardEditTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val themed = ContextThemeWrapper(activity, R.style.CleverKeysDark)
                val pane = LayoutInflater.from(themed).inflate(layout, null) as ViewGroup
                activity.setContentView(pane)
                block(pane)
            }
        }
    }

    private fun children(group: ViewGroup): List<View> = (0 until group.childCount).map(group::getChildAt)

    private fun assertNamedAndClickable(views: List<View>) {
        for (v in views) {
            assertTrue("focusable: ${v.contentDescription}", v.isFocusable)
            assertTrue("clickable: ${v.contentDescription}", v.isClickable && v.hasOnClickListeners())
        }
        val names = views.map { it.contentDescription?.toString().orEmpty() }
        assertTrue("every one has a name: $names", names.none { it.isBlank() })
        assertEquals("the names differ: $names", names.size, names.toSet().size)
    }

    @Test
    fun theGifTabsAreNamedAndActOnAClick() = withPane(R.layout.gif_pane) { pane ->
        val bar = pane.findViewById<GifGroupButtonsBar>(R.id.gif_group_buttons)
        val chosen = mutableListOf<GifCategory>()
        bar.onCategoryChanged = { chosen += it }
        val tabs = children(bar.getChildAt(0) as ViewGroup)
        assertNamedAndClickable(tabs)
        tabs[1].performClick()
        assertEquals(listOf(GifCategory.ALL), chosen)
    }

    @Test
    fun theEmojiTabsAreNamedAndActOnAClick() = withPane(R.layout.emoji_pane) { pane ->
        val tabs = children(pane.findViewById<EmojiGroupButtonsBar>(R.id.emoji_group_buttons))
        // A group this system cannot draw at all (the newest emoji on an older one) has no tab.
        val paint = EmojiGlyphCache.cellPaint(pane.context)
        val drawable = (0 until Emoji.getNumGroups()).count { g -> Emoji.getEmojisByGroup(g).any { EmojiGlyphCache.isRenderable(it, paint) } }
        assertTrue("groups drawn: $drawable", drawable >= Emoji.getNumGroups() - 1)
        assertEquals("Recent and one tab per group", drawable + 1, tabs.size)
        assertNamedAndClickable(tabs)
        val grid = pane.findViewById<EmojiGridView>(R.id.emoji_grid)
        tabs[3].performClick()
        // The grid leaves out what this system cannot draw, so compare members, not the count.
        val shown = (0 until grid.adapter.count).map { grid.adapter.getItem(it) }
        assertTrue("the third group's emoji, not ${shown.size} others",
            shown.isNotEmpty() && Emoji.getEmojisByGroup(2).toSet<Any?>().containsAll(shown))
    }

    @Test
    fun thePageArrowsHaveNamesAndSayWhenThereIsNoPage() {
        for ((layout, prevId, nextId) in listOf(
            Triple(R.layout.gif_pane, R.id.gif_page_prev, R.id.gif_page_next),
            Triple(R.layout.clipboard_pane, R.id.clipboard_page_prev, R.id.clipboard_page_next),
        )) withPane(layout) { pane ->
            val prev = pane.findViewById<View>(prevId)
            val next = pane.findViewById<View>(nextId)
            assertEquals(pane.context.getString(R.string.clipboard_edit_page_previous), prev.contentDescription)
            assertEquals(pane.context.getString(R.string.clipboard_edit_page_next), next.contentDescription)
            PanePagerArrows.setAvailable(prev, false)
            PanePagerArrows.setAvailable(next, true)
            assertEquals(false to true, prev.isEnabled to next.isEnabled)
        }
    }
}
