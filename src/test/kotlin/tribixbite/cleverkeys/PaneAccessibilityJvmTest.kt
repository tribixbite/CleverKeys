package tribixbite.cleverkeys

import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.TextView
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import org.w3c.dom.Element
import tribixbite.cleverkeys.gif.GifCategory
import tribixbite.cleverkeys.gif.GifGroupButtonsBar
import tribixbite.cleverkeys.testsupport.FrameworkStubBodies
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * TalkBack and Switch Access act on a view with `performClick()`, never with a touch, and read its
 * content description (audit 2026-12-24). The GIF and emoji category tabs listened to touches only
 * and could not be used that way; the emoji tabs and the pagers' arrows announced their glyph.
 *
 * Mock tier: the tabs' own code runs, their framework superclasses are recorded
 * ([FrameworkStubBodies]); the layouts are read as XML. Real views: `PaneAccessibilityTest` (androidTest).
 */
class PaneAccessibilityJvmTest {

    private lateinit var context: Context
    /** Mocked before the stubs are installed: mocking a View afterwards puts the stub bodies back. */
    private lateinit var emojiGrid: EmojiGridView
    private val clickListeners = HashMap<Any, View.OnClickListener?>()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        context = mockk(relaxed = true)
        emojiGrid = mockk(relaxed = true)
        mockkStatic(ViewConfiguration::class)
        every { ViewConfiguration.get(any()) } returns mockk { every { scaledTouchSlop } returns 8 }
        mockkObject(EmojiCompatGlyphs)
        every { EmojiCompatGlyphs.process(any()) } answers { firstArg() }

        FrameworkStubBodies.clear()
        FrameworkStubBodies.install(
            listOf(
                Context::class.java, ContextWrapper::class.java, ContextThemeWrapper::class.java,
                View::class.java, TextView::class.java, Button::class.java,
            )
        )
        FrameworkStubBodies.answer("getString") { _, args -> "label ${args[0]}" }
        // What the platform does with a click listener.
        FrameworkStubBodies.answer("setOnClickListener") { self, args ->
            clickListeners[self!!] = args[0] as View.OnClickListener?
            null
        }
        FrameworkStubBodies.answer("performClick") { self, _ ->
            clickListeners[self!!]?.let { it.onClick(self as View); true } ?: false
        }
    }

    @After
    fun tearDown() {
        unmockkAll()
        // Before the next test's mocks: MockK cannot record a call on a redefined Context.
        FrameworkStubBodies.uninstall()
    }

    private fun descriptionOf(view: View): Any? =
        FrameworkStubBodies.callsOf("setContentDescription").lastOrNull { it.self === view }?.args?.single()

    private fun isMadeFocusable(view: View): Boolean =
        FrameworkStubBodies.callsOf("setFocusable").any { it.self === view && it.args == listOf<Any?>(true) }

    private fun event(action: Int): MotionEvent = mockk {
        every { this@mockk.action } returns action
        every { x } returns 5f
        every { y } returns 5f
    }

    @Test
    fun aGifCategoryTabActsOnAClickAsOnATap() {
        val bar = ObjenesisStd().newInstance(GifGroupButtonsBar::class.java)
        val chosen = mutableListOf<GifCategory>()
        var searchCleared = 0
        bar.onCategoryChanged = { chosen += it }
        bar.setOnCategorySelectedListener { searchCleared++ }
        val tab = bar.GifGroupButton(context, GifCategory.ALL)

        tab.performClick()
        assertWithMessage("categories chosen by a click").that(chosen).containsExactly(GifCategory.ALL)
        assertThat(searchCleared).isEqualTo(1)

        tab.onTouch(tab, event(MotionEvent.ACTION_DOWN))
        tab.onTouch(tab, event(MotionEvent.ACTION_UP))
        assertWithMessage("a tap chooses once").that(chosen).hasSize(2)
        assertWithMessage("focusable").that(isMadeFocusable(tab)).isTrue()
        assertThat(descriptionOf(tab)).isEqualTo("label ${R.string.gif_category_all}")
    }

    @Test
    fun anEmojiTabActsOnAClick() {
        val bar = ObjenesisStd().newInstance(EmojiGroupButtonsBar::class.java)
        EmojiGroupButtonsBar::class.java.getDeclaredField("emojiGrid").apply { isAccessible = true }.set(bar, emojiGrid)
        val tab = bar.EmojiGroupButton(context, 3, "x")
        tab.performClick()
        verify(exactly = 1) { emojiGrid.setEmojiGroup(3) }
        assertWithMessage("focusable").that(isMadeFocusable(tab)).isTrue()
    }

    /** Recent and each group of `emojis.txt` (its last line lists where the groups start) has its own name. */
    @Test
    fun everyEmojiTabHasItsOwnName() {
        val groups = File("res/raw/emojis.txt").readLines().last { it.isNotBlank() }.trim().split(" ").size
        val bar = ObjenesisStd().newInstance(EmojiGroupButtonsBar::class.java)
        val names = (EmojiGridView.GROUP_LAST_USE until groups).map { descriptionOf(bar.EmojiGroupButton(context, it, "x")) }
        assertWithMessage("tabs without a name").that(names.count { it == null }).isEqualTo(0)
        assertThat(names).containsNoDuplicates()
        assertThat(names).hasSize(groups + 1)
    }

    private fun layoutViews(layout: String): Map<String, Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("res/layout/$layout.xml")).getElementsByTagName("*")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .filter { it.hasAttribute("android:id") }
            .associateBy { it.getAttribute("android:id").substringAfter("/") }
    }

    @Test
    fun thePagersArrowsSayWhatTheyDo() {
        val arrows = listOf("gif_pane", "clipboard_pane").flatMap { layout ->
            layoutViews(layout).filterKeys { it.endsWith("page_prev") || it.endsWith("page_next") }.toList()
        }
        assertThat(arrows).hasSize(4)
        for ((id, view) in arrows) {
            assertWithMessage(id).that(view.getAttribute("android:contentDescription")).isEqualTo(
                if (id.endsWith("prev")) "@string/clipboard_edit_page_previous" else "@string/clipboard_edit_page_next"
            )
        }
    }

    /** 48dp to touch where the pane has the room; a landscape pane is only about 120dp tall. */
    @Test
    fun theGifPagerIsTallEnoughToTouch() {
        val bar = layoutViews("gif_pane").getValue("gif_pagination_bar")
        assertThat(bar.getAttribute("android:layout_height")).isEqualTo("48dp")
        assertWithMessage("a phone held upright").that(PanePagerArrows.barHeightDp(800)).isEqualTo(48)
        assertWithMessage("the same phone in landscape").that(PanePagerArrows.barHeightDp(411)).isEqualTo(28)
    }

    /** H-28: the names were the enum's English ones in every UI language. */
    @Test
    fun everyGifTabHasItsOwnNameFromTheResources() {
        val bar = ObjenesisStd().newInstance(GifGroupButtonsBar::class.java)
        val names = GifCategory.entries.map { descriptionOf(bar.GifGroupButton(context, it)) }
        assertThat(names).containsExactlyElementsIn(GifCategory.entries.map { "label ${it.labelRes}" }).inOrder()
        assertThat(names).containsNoDuplicates()
    }

    /** The colours of `res/values/themes.xml`: theme -> attribute -> value, parents and `?attr` resolved. */
    private fun themeColour(theme: String, attr: String): String? {
        val styles = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("res/values/themes.xml")).getElementsByTagName("style")
        val style = (0 until styles.length).map { styles.item(it) as Element }
            .firstOrNull { it.getAttribute("name") == theme } ?: return null
        val items = style.getElementsByTagName("item")
        val own = (0 until items.length).map { items.item(it) as Element }
            .firstOrNull { it.getAttribute("name") == attr }?.textContent?.trim()
        return when {
            own == null -> themeColour(style.getAttribute("parent"), attr)
            own.startsWith("?") -> themeColour(theme, own.removePrefix("?").removePrefix("attr/"))
            else -> own
        }
    }

    /** The whole pane says it when a tab is empty, so it must be readable text, and TalkBack must say it. */
    @Test
    fun theNoGifsMessageIsReadableInEveryThemeAndAnnounced() {
        val message = layoutViews("gif_pane").getValue("gif_no_results")
        val textAttr = message.getAttribute("android:textColor").removePrefix("?attr/")
        val backAttr = message.getAttribute("android:background").removePrefix("?attr/")
        val styles = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("res/values/themes.xml")).getElementsByTagName("style")
        var checked = 0
        for (i in 0 until styles.length) {
            val theme = (styles.item(i) as Element).getAttribute("name")
            // Material You's colours are the system's, known only on a device.
            val text = themeColour(theme, textAttr)?.takeIf { it.startsWith("#") } ?: continue
            val back = themeColour(theme, backAttr)?.takeIf { it.startsWith("#") } ?: continue
            assertWithMessage("$theme: $text on $back").that(contrast(text, back)).isAtLeast(4.5)
            checked++
        }
        assertWithMessage("themes checked").that(checked).isAtLeast(12)
        assertThat(message.getAttribute("android:accessibilityLiveRegion")).isEqualTo("polite")
    }

    private fun contrast(a: String, b: String): Double {
        fun argb(hex: String) = 0xFF000000.toInt() or hex.removePrefix("#").toInt(16)
        return SuggestionBarPalette.contrastRatio(argb(a), argb(b))
    }
}
