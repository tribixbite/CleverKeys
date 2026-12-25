package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * What the emoji and GIF panes' own rows leave for the grid in landscape (Pixel 8 Pro and Saga,
 * 2026-12-24). With the keyboard under it the pane gets [RotationHeightClamp.PANE_FLOOR_DP], 96 dp;
 * a 40 dp search row, a 26 dp row of tabs and a 1 dp line left 29 dp, less than one emoji row.
 */
class PaneRowFitTest {

    private fun root(layout: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("res/layout/$layout.xml")).documentElement

    private fun children(parent: Element): List<Element> =
        (0 until parent.childNodes.length).mapNotNull { parent.childNodes.item(it) as? Element }

    /** The height of a pane row on a phone in landscape, in dp; 0 for the grid's weighted share. */
    private fun rowDp(row: Element): Int = when {
        // Search and tabs side by side there: the taller of the two.
        row.tagName.endsWith(".PaneHeaderLayout") -> children(row).maxOf(::rowDp)
        row.getAttribute("android:visibility") == "gone" -> 0
        else -> row.getAttribute("android:layout_height").let { height ->
            if (height == "wrap_content") TAB_ROW_DP else height.removeSuffix("dp").toInt()
        }
    }

    private fun gridDp(layout: String): Int =
        RotationHeightClamp.PANE_FLOOR_DP.toInt() - children(root(layout)).sumOf(::rowDp)

    @Test
    fun aWholeEmojiRowFitsTheLowestLandscapePane() {
        assertWithMessage("dp left for the emoji grid").that(gridDp("emoji_pane")).isAtLeast(EMOJI_ROW_DP)
    }

    @Test
    fun theGifPaneLeavesItsGridAsMuch() {
        assertWithMessage("dp left for the GIF grid").that(gridDp("gif_pane")).isAtLeast(EMOJI_ROW_DP)
    }

    @Test
    fun searchAndTabsShareARowOnlyOnAPhoneInLandscape() {
        assertWithMessage("Pixel 8 Pro, landscape").that(PaneHeaderLayout.isOneRow(948, 448)).isTrue()
        assertWithMessage("Saga, landscape").that(PaneHeaderLayout.isOneRow(869, 411)).isTrue()
        assertWithMessage("the same phone upright").that(PaneHeaderLayout.isOneRow(411, 869)).isFalse()
        assertWithMessage("a tablet has room for both rows").that(PaneHeaderLayout.isOneRow(1280, 800)).isFalse()
        assertWithMessage("half of a split screen is too narrow").that(PaneHeaderLayout.isOneRow(430, 411)).isFalse()
    }

    private companion object {
        /** A tab at the default font size: 18 sp of text. Measured on the Pixel 8 Pro. */
        const val TAB_ROW_DP = 26

        /** An emoji cell: 28 dp of text (37 dp a line) and 8 dp of padding. Measured there: 45.4 dp. */
        const val EMOJI_ROW_DP = 46
    }
}
