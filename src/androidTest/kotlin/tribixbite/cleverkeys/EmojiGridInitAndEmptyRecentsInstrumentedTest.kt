package tribixbite.cleverkeys

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The emoji grid as the pane opens, closes and is searched (audit 2026-12-24, M-30, M-31, L-16):
 * nothing used yet must not mean nothing shown, the grid must know which category it shows, and
 * what was tapped just before the pane closes must not be lost. Real views, real preferences.
 */
@RunWith(AndroidJUnit4::class)
class EmojiGridInitAndEmptyRecentsInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val prefs get() = context.getSharedPreferences("emoji_last_use", Context.MODE_PRIVATE)
    private var saved: Set<String>? = null

    @Before
    fun setUp() {
        TestConfigHelper.ensureConfigInitialized(context)
        Emoji.init(context.resources)
        saved = prefs.getStringSet(KEY, null)?.toSet()
        prefs.edit().remove(KEY).commit()
    }

    @After
    fun tearDown() {
        prefs.edit().apply { saved?.let { putStringSet(KEY, it) } ?: remove(KEY) }.commit()
    }

    private fun pane(base: Context = context): ViewGroup =
        View.inflate(ContextThemeWrapper(base, R.style.CleverKeysDark), R.layout.emoji_pane, null) as ViewGroup

    private fun grid(pane: ViewGroup): EmojiGridView = pane.findViewById(R.id.emoji_grid)

    private fun shownGroup(grid: EmojiGridView): Int =
        EmojiGridView::class.java.getDeclaredField("shownGroup").apply { isAccessible = true }.getInt(grid)

    /**
     * Galaxy S8+, 2026-12-26: a cell reused after a wide face drew the next emoji outside itself.
     * What a cell draws must depend on its emoji alone, never on a scroll position.
     */
    @Test
    fun aReusedCellDrawsItsEmojiLikeANewOne() = instrumentation.runOnMainSync {
        val density = context.resources.displayMetrics.density
        val width = (45 * density).toInt()
        val height = (48 * density).toInt()
        fun draw(cell: EmojiGridView.EmojiView): Bitmap {
            cell.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            cell.layout(0, 0, width, height)
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { cell.draw(Canvas(it)) }
        }
        // With layout params, as the grid gives every cell: TextView reads them when its text changes.
        fun cell() = EmojiGridView.EmojiView(ContextThemeWrapper(context, R.style.emojiGridButton))
            .apply { layoutParams = AbsListView.LayoutParams(width, height) }
        val group = Emoji.getEmojisByGroup(0)
        val widest = (0 until Emoji.getNumGroups()).flatMap { Emoji.getEmojisByGroup(it) }
            .maxByOrNull { it.kv().getString().length }!!
        val blank = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
            cell().apply { text = "" }.let { empty ->
                empty.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                empty.layout(0, 0, width, height)
                empty.draw(Canvas(bitmap))
            }
        }
        val reused = cell()
        for (emoji in group.take(12)) {
            reused.setEmoji(widest)
            draw(reused)
            reused.setEmoji(emoji)
            val expected = draw(cell().apply { setEmoji(emoji) })
            val name = emoji.kv().getString()
            assertTrue("$name is drawn", !expected.sameAs(blank))
            assertTrue("$name looks the same in a reused cell", draw(reused).sameAs(expected))
            assertEquals("$name: the cell does not scroll", 0, reused.scrollX)
        }
    }

    @Test
    fun withNothingUsedYetThePaneOpensOnTheFirstCategory() = instrumentation.runOnMainSync {
        val pane = pane()
        val grid = grid(pane)
        assertEquals("the category the new grid says it shows", 0, shownGroup(grid))
        val smileys = grid.adapter.count
        assertTrue("the new grid shows emoji", smileys > 0)

        val manager = EmojiSearchManager().apply { initialize(pane); onPaneOpened(null) }
        assertEquals("emoji once the pane is open", smileys, grid.adapter.count)

        manager.appendToSearch("smile")
        assertNotEquals("a search shows its own results", smileys, grid.adapter.count)
        manager.clearSearch()
        assertEquals("emoji once the search is cleared", smileys, grid.adapter.count)
        manager.appendToSearch("a")
        manager.backspaceSearch()
        assertEquals("emoji once the query is deleted", smileys, grid.adapter.count)
    }

    @Test
    fun withRecentEmojiThePaneOpensOnThem() {
        prefs.edit().putStringSet(KEY, setOf("3-😀", "1-😂")).commit()
        instrumentation.runOnMainSync {
            val pane = pane()
            EmojiSearchManager().apply { initialize(pane); onPaneOpened(null) }
            val shown = (0 until grid(pane).adapter.count).map { (grid(pane).adapter.getItem(it) as Emoji).kv().getString() }
            assertEquals(listOf("😀", "😂"), shown)
        }
    }

    /** The recents are written half a second after a tap; a pane closed before that lost them to the next one. */
    @Test
    fun anEmojiTappedJustBeforeThePaneClosesIsRemembered() {
        ActivityScenario.launch(ClipboardEditTestActivity::class.java).use { scenario ->
            lateinit var tapped: String
            lateinit var grid: EmojiGridView
            scenario.onActivity { activity ->
                val pane = pane(activity)
                activity.setContentView(pane)
                grid = grid(pane)
            }
            instrumentation.waitForIdleSync() // attached and laid out
            scenario.onActivity { activity ->
                tapped = (grid.adapter.getItem(1) as Emoji).kv().getString()
                grid.onItemClick(grid, grid, 1, 1)
                activity.setContentView(View(activity))
                assertEquals(setOf("1-$tapped"), prefs.getStringSet(KEY, emptySet()))
            }
        }
    }

    /** A tap can name a position the list lost to a search result that landed under the finger. */
    @Test
    fun aTapOutsideTheListIsIgnored() = instrumentation.runOnMainSync {
        val grid = grid(pane())
        for (pos in listOf(-1, grid.adapter.count)) grid.onItemClick(grid, grid, pos, pos.toLong())
    }

    @Test
    fun aTwoCharacterTextFaceIsSizedAndNamedLikeTheOthers() = instrumentation.runOnMainSync {
        val grid = grid(pane())
        grid.setEmojiGroup(0)
        val emoji = grid.adapter.getView(0, null, grid) as TextView
        grid.setEmojiGroup(Emoji.getNumGroups() - 1)
        val faces = (0 until grid.adapter.count).associateBy { (grid.adapter.getItem(it) as Emoji).kv().getString() }
        for (face in listOf(":)", ":D", "<3")) {
            val cell = grid.adapter.getView(faces.getValue(face), null, grid) as TextView
            assertTrue("$face is smaller than an emoji: ${cell.textSize} of ${emoji.textSize}", cell.textSize < emoji.textSize)
            assertTrue("$face has a spoken name", !cell.contentDescription.isNullOrBlank())
        }
    }

    /** The newest category is all missing glyphs on a phone that cannot draw it: no tab for it. */
    @Test
    fun everyCategoryTabShowsAnEmojiThePhoneCanDrawAndOpensEmoji() = instrumentation.runOnMainSync {
        val pane = pane()
        val bar = pane.findViewById<EmojiGroupButtonsBar>(R.id.emoji_group_buttons)
        for (i in 1 until bar.childCount) { // 0 is Recent, empty here
            val tab = bar.getChildAt(i) as TextView
            tab.performClick()
            assertTrue("tab $i (${tab.contentDescription}) opens an empty grid", grid(pane).adapter.count > 0)
            val symbol = tab.text.toString()
            // A text face is drawn character by character: no font has one glyph for all of `:)`.
            val isFace = tab.contentDescription == pane.context.getString(R.string.emoji_tab_emoticons)
            assertTrue("tab $i (${tab.contentDescription}) shows a missing glyph: $symbol",
                EmojiGlyphSupport.hasDisplayGlyph(symbol, isFace) { EmojiCompatGlyphs.supports(it) || tab.paint.hasGlyph(it) })
        }
    }

    /** The pane as low as a phone in landscape makes it (Pixel 8 Pro and Saga, 2026-12-24). */
    @Test
    fun aWholeEmojiRowFitsTheLowestLandscapePane() = instrumentation.runOnMainSync {
        fun laidOut(widthDp: Int, heightDp: Int, screenHeightDp: Int): ViewGroup {
            val screen = Configuration(context.resources.configuration).apply {
                screenWidthDp = widthDp
                this.screenHeightDp = screenHeightDp
            }
            val pane = pane(context.createConfigurationContext(screen))
            val density = pane.resources.displayMetrics.density
            fun exactly(dp: Int) = View.MeasureSpec.makeMeasureSpec((dp * density).toInt(), View.MeasureSpec.EXACTLY)
            pane.measure(exactly(widthDp), exactly(heightDp))
            pane.layout(0, 0, pane.measuredWidth, pane.measuredHeight)
            return pane
        }
        fun tabs(pane: ViewGroup): View = pane.findViewById(R.id.emoji_group_buttons)
        fun search(pane: ViewGroup): View = pane.findViewById(R.id.emoji_search_bar)

        val low = laidOut(widthDp = 860, heightDp = RotationHeightClamp.PANE_FLOOR_DP.toInt(), screenHeightDp = 411)
        val cell = grid(low).adapter.getView(0, null, grid(low))
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        cell.measure(any, any)
        assertTrue("an emoji row is ${cell.measuredHeight} px, the grid ${grid(low).height} px", cell.measuredHeight <= grid(low).height)
        assertEquals("the tabs are beside the search field", search(low).top, tabs(low).top)
        assertTrue("both have a width", search(low).width > 0 && tabs(low).width > search(low).width)

        val upright = laidOut(widthDp = 411, heightDp = 260, screenHeightDp = 860)
        assertEquals("upright, the tabs are under the search field", search(upright).bottom, tabs(upright).top)
        assertEquals("across the pane", upright.width, tabs(upright).width)
    }

    private companion object {
        const val KEY = "emoji_last_use"
    }
}
