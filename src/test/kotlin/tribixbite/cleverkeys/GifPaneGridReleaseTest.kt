package tribixbite.cleverkeys

import android.content.Context
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import androidx.recyclerview.widget.RecyclerView
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.gif.GifGridManager

/**
 * Android 17 memory plan, test B4 / production change P3 (2026-12-10): every GIF pane opening
 * builds a `GifGridManager` with its own `GifThumbnailLoader` (a 32 MB bitmap cache) and coroutine
 * scope, and `GifGridManager.destroy()` had no caller. Each grid must be destroyed exactly once
 * when its pane closes, however it closes, so at most one grid is alive; reopening builds a new
 * one that works.
 *
 * Mock tier, the [KeyboardReceiverPaneHostTest] fixture (Objenesis receiver, relaxed pane
 * doubles), with the grid built through `KeyboardReceiver.gifGridFactory` so no real
 * RecyclerView or thumbnail loader is needed.
 */
class GifPaneGridReleaseTest {

    private val objenesis = org.objenesis.ObjenesisStd()
    private lateinit var keyboard2: CleverKeysService
    private lateinit var receiver: KeyboardReceiver
    private lateinit var gifPane: ViewGroup

    /** Every grid the receiver built, in order. */
    private val grids = mutableListOf<GifGridManager>()
    private val destroyed = mutableMapOf<GifGridManager, Int>()
    private val originalFactory = KeyboardReceiver.gifGridFactory

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        val context = mockk<Context>(relaxed = true)
        keyboard2 = mockk(relaxed = true)
        val clipboardManager = mockk<ClipboardManager>(relaxed = true)
        val clipboardPane = mockk<ViewGroup>(relaxed = true)
        every { clipboardPane.parent } returns null
        every { clipboardManager.getClipboardPane(any()) } returns clipboardPane

        mockkObject(DirectBootManager.Companion)
        val dbm = mockk<DirectBootManager>()
        every { DirectBootManager.getInstance(any()) } returns dbm
        every { dbm.isDeviceLocked } returns false

        mockkObject(Config.Companion)
        val cfg = mockk<Config>(relaxed = true)
        every { Config.globalConfig() } returns cfg
        cfg.gif_enabled = true
        cfg.gif_thumbnail_columns = 3

        // The GIF pane hands out a grid RecyclerView; every other child is absent.
        gifPane = mockk(relaxed = true)
        every { gifPane.parent } returns null
        every { gifPane.findViewById<View>(any()) } returns null
        every { gifPane.findViewById<View>(R.id.gif_grid) } returns mockk<RecyclerView>(relaxed = true)
        every { keyboard2.inflate_view(any()) } returns gifPane

        mockkStatic(SuggestionBarPane::class)
        every { SuggestionBarPane.switchToContentPaneMode(any(), any(), any(), any()) } just Runs
        every { SuggestionBarPane.switchToSuggestionBarMode(any(), any(), any(), any()) } just Runs
        mockkObject(KeyboardReceiver.Companion)
        every { KeyboardReceiver.paneLayoutParams(any()) } returns mockk(relaxed = true)

        KeyboardReceiver.gifGridFactory = { _, _, _ ->
            mockk<GifGridManager>(relaxed = true).also { grid ->
                every { grid.destroy() } answers { destroyed[grid] = (destroyed[grid] ?: 0) + 1 }
                grids += grid
            }
        }

        receiver = objenesis.newInstance(KeyboardReceiver::class.java)
        receiver.setField("context", context)
        receiver.setField("keyboard2", keyboard2)
        receiver.setField("clipboardManager", clipboardManager)
        val paneType = KeyboardReceiver::class.java.getDeclaredField("currentPaneType").apply { isAccessible = true }
        paneType.set(receiver, paneType.type.enumConstants!!.first { (it as Enum<*>).name == "NONE" })
        receiver.setViewReferences(
            mockk<ViewGroup>(relaxed = true), mockk<FrameLayout>(relaxed = true),
            mockk<FrameLayout>(relaxed = true), mockk<HorizontalScrollView>(relaxed = true), 0, 400,
        )
    }

    @After
    fun teardown() {
        KeyboardReceiver.gifGridFactory = originalFactory
        unmockkAll()
    }

    private fun Any.setField(name: String, value: Any?) {
        javaClass.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    }

    private fun live() = grids.filter { (destroyed[it] ?: 0) == 0 }

    @Test
    fun twentyOpenAndCloseCyclesLeaveNoGridAlive() {
        repeat(20) { cycle ->
            receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)
            assertWithMessage("cycle $cycle: one grid alive while the pane is open").that(live()).hasSize(1)
            receiver.handle_event_key(KeyValue.Event.SWITCH_BACK_GIF)
            assertWithMessage("cycle $cycle: no grid alive after the close").that(live()).isEmpty()
        }
        assertWithMessage("a new grid per opening").that(grids).hasSize(20)
        assertWithMessage("each destroyed exactly once").that(destroyed.values.toSet()).containsExactly(1)
    }

    @Test
    fun everyWayThePaneClosesDestroysItsGrid() {
        val closes = listOf<Pair<String, () -> Unit>>(
            "the GIF key again (toggle)" to { receiver.handle_event_key(KeyValue.Event.SWITCH_GIF) },
            "the emoji pane opening over it" to { receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI) },
            "the clipboard pane opening over it" to { receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD) },
            "the keyboard hiding (system close)" to { receiver.resetContentPaneState() },
        )
        for ((how, close) in closes) {
            receiver.resetContentPaneState()
            receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)
            val grid = grids.last()
            close()
            assertWithMessage("closed by $how").that(destroyed[grid]).isEqualTo(1)
            assertWithMessage("nothing alive after $how").that(live()).isEmpty()
        }
    }

    @Test
    fun reopeningAfterACloseBuildsAWorkingGrid() {
        receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)
        receiver.handle_event_key(KeyValue.Event.SWITCH_BACK_GIF)
        receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)

        val reopened = grids.last()
        assertWithMessage("a second grid").that(grids).hasSize(2)
        assertWithMessage("the reopened grid is alive").that(destroyed[reopened]).isNull()
        assertWithMessage("the pane is open").that(receiver.openPaneEvent()).isEqualTo(KeyValue.Event.SWITCH_GIF)
        // The reopened pane's controls drive the NEW grid.
        verify { reopened.onGifSelected = any() }
        verify { reopened.onResultsChanged = any() }
    }

    /** With no pack, or in a tab without GIFs, the pane was blank: only a search said "No GIFs found". */
    @Test
    fun anEmptyTabSaysSoOnceItHasLoaded() {
        var shown = View.VISIBLE // left over from the pane's last use: the view is kept
        val message = mockk<android.widget.TextView>(relaxed = true) {
            every { visibility = any() } answers { shown = firstArg() }
        }
        every { gifPane.findViewById<View>(R.id.gif_no_results) } returns message
        val results = io.mockk.slot<(String, Int) -> Unit>()
        val loading = io.mockk.slot<() -> Unit>()
        KeyboardReceiver.gifGridFactory = { _, _, _ ->
            mockk<GifGridManager>(relaxed = true).also { grid ->
                every { grid.onResultsChanged = capture(results) } just Runs
                every { grid.onLoadStarted = capture(loading) } just Runs
            }
        }
        receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)
        assertWithMessage("while the first view loads").that(shown).isEqualTo(View.GONE)

        results.captured("", 0)
        assertWithMessage("an empty tab").that(shown).isEqualTo(View.VISIBLE)
        loading.captured()
        assertWithMessage("the next tab loading").that(shown).isEqualTo(View.GONE)
        results.captured("", 3)
        assertWithMessage("a tab with GIFs").that(shown).isEqualTo(View.GONE)
        results.captured("zzz", 0)
        assertWithMessage("an empty search").that(shown).isEqualTo(View.VISIBLE)
    }

    /** A runtime theme (DIY) may set any label colour: the message must still be readable. */
    @Test
    fun aRuntimeThemesNoGifsMessageIsReadable() {
        val drawn = mutableListOf<Int>()
        val message = mockk<android.widget.TextView>(relaxed = true) { every { setTextColor(any<Int>()) } answers { drawn += firstArg<Int>() } }
        val pane = mockk<ViewGroup>(relaxed = true)
        every { pane.findViewById<View?>(any()) } returns null
        every { pane.findViewById<View?>(R.id.gif_no_results) } returns message
        val white = 0xFFFFFFFF.toInt()
        val pale = 0xFFDDDDDD.toInt()
        PaneRuntimeTheme.paint(
            pane, PaneRuntimeTheme.Colors(background = white, key = 0xFF222222.toInt(), label = pale, subLabel = pale),
            R.id.gif_search_bar, R.id.gif_group_buttons, R.id.gif_search_input, R.id.gif_grid, R.id.gif_no_results, intArrayOf(),
        )
        assertThat(SuggestionBarPalette.contrastRatio(drawn.last(), white)).isAtLeast(4.5)
    }
}
