package tribixbite.cleverkeys

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.customization.SwipeDirection
import tribixbite.cleverkeys.prefs.LayoutsPreference
import tribixbite.cleverkeys.minimize.MinimizedKeyboardView
import tribixbite.cleverkeys.minimize.MinimizedStyle

/**
 * Render-truth test for the #171 overlay defect: when a custom short-swipe mapping
 * occupies a sublabel slot, [Keyboard2View.onDraw] must draw ONLY the custom glyph
 * there — not the layout's default glyph underneath it (the reporter's screenshot
 * shows "!" painted on top of the still-visible default "~" on `q`'s NW corner).
 *
 * Drives the REAL view: a standalone [Keyboard2View] (same fixture as
 * `KeyboardAccessibilityInstrumentedTest`), the qwerty layout (whose `q` carries the
 * only "~" in the layout, at nw), the real singleton
 * [ShortSwipeCustomizationManager], and a bitmap-backed [RecordingCanvas] whose
 * drawText overloads record every string the frame paints.
 */
@RunWith(AndroidJUnit4::class)
class Keyboard2ViewCustomMappingRenderTest {

    private lateinit var context: Context
    private lateinit var view: Keyboard2View
    private lateinit var manager: ShortSwipeCustomizationManager

    /** "±" appears nowhere in latn_qwerty_us, so its draw count isolates the custom glyph. */
    private val customGlyph = "±"

    private class NoopHandler : Config.IKeyEventHandler {
        override fun key_down(key: KeyValue?, isSwipe: Boolean) {}
        override fun key_up(key: KeyValue?, mods: Pointers.Modifiers, isKeyRepeat: Boolean) {}
        override fun mods_changed(mods: Pointers.Modifiers) {}
    }

    /** Records every string any drawText overload paints; still really draws (software canvas). */
    private class RecordingCanvas(bitmap: Bitmap) : Canvas(bitmap) {
        val texts = mutableListOf<String>()

        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            texts += text
            super.drawText(text, x, y, paint)
        }

        override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) {
            texts += text.substring(start, end)
            super.drawText(text, start, end, x, y, paint)
        }

        override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) {
            texts += text.subSequence(start, end).toString()
            super.drawText(text, start, end, x, y, paint)
        }

        override fun drawText(text: CharArray, index: Int, count: Int, x: Float, y: Float, paint: Paint) {
            texts += String(text, index, count)
            super.drawText(text, index, count, x, y, paint)
        }
    }

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        manager = ShortSwipeCustomizationManager.getInstance(context)
        runBlocking { manager.loadMappings() }
        // The fixture owns q:NW for the duration of the test.
        runBlocking { manager.removeMapping("q", SwipeDirection.NW) }

        val prefs = context.getSharedPreferences("cleverkeys_render_test_prefs", Context.MODE_PRIVATE)
        // Only keys Config reads (test audit 2026-12-03, todo A7): the haptics master switch is
        // `vibration_enabled`, and the margins are the per-orientation percent keys behind
        // `margin_prefs_version` (TestConfigHelper.putZeroMargins). The bare `margin_left` /
        // `margin_right` / `margin_top` / `margin_bottom` this fixture wrote before have no reader,
        // so the "zero margins" were really the 1 % / 5 % defaults.
        val editor = prefs.edit()
            .putBoolean("swipe_typing_enabled", false)
            .putBoolean("short_gestures_enabled", true)
            .putBoolean("haptic_enabled", false)
            .putInt("margin_left", 0)
            .putInt("margin_right", 0)
            .putInt("margin_top", 0)
            .putInt("margin_bottom", 0)
        editor.commit()
        Config.initGlobalConfig(prefs, context.resources, NoopHandler(), null)
        // Fixture precondition: no side or bottom margin.
        // Fails if the fixture's margin keys stop being the ones Config reads.
        val config = Config.globalConfig()
        assertEquals("fixture left margin", 0f, config.margin_left, 0f)
        assertEquals("fixture right margin", 0f, config.margin_right, 0f)
        assertEquals("fixture bottom margin", 0f, config.margin_bottom, 0f)
        ComposeKeyData.initialize(context)

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            view = Keyboard2View(context)
            val layout = LayoutsPreference.layoutOfString(context.resources, "latn_qwerty_us")
            assertNotNull("qwerty layout must load", layout)
            view.setKeyboard(layout!!)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }
    }

    @After
    fun tearDown() {
        runBlocking { manager.removeMapping("q", SwipeDirection.NW) }
    }

    private fun drawFrame(): List<String> {
        val canvas = RecordingCanvas(Bitmap.createBitmap(1080, 600, Bitmap.Config.ARGB_8888))
        InstrumentationRegistry.getInstrumentation().runOnMainSync { view.draw(canvas) }
        return canvas.texts
    }

    @Test
    fun minimizedFabMirrorsTouchableBoundsAndRejectsOutsideTouches() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val minimized = MinimizedKeyboardView(context)
            minimized.bind(MinimizedStyle.FAB, null)
            minimized.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST))
            minimized.layout(0, 0, 1080, minimized.measuredHeight)
            val ltr = Rect().also(minimized::touchableArea)
            assertTrue(ltr.centerX() > 540)
            var expansions = 0
            minimized.onExpand = { expansions++ }
            val outside = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 540f, ltr.centerY().toFloat(), 0)
            try { org.junit.Assert.assertFalse(minimized.onTouchEvent(outside)) } finally { outside.recycle() }
            // RTL is decided by FabSide (system locale, per-app locale or configuration), not
            // the view's own layoutDirection, which stays LTR inside the real input window.
            val rtlMinimized = MinimizedKeyboardView(context)
            rtlMinimized.isRtl = { true }
            rtlMinimized.bind(MinimizedStyle.FAB, null)
            rtlMinimized.layoutDirection = View.LAYOUT_DIRECTION_LTR  // the input window's case
            rtlMinimized.onExpand = { expansions++ }
            rtlMinimized.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST))
            rtlMinimized.layout(0, 0, 1080, rtlMinimized.measuredHeight)
            val rtl = Rect().also(rtlMinimized::touchableArea)
            assertTrue(rtl.centerX() < 540)
            // Pixel rectangles truncate fractional-density edges independently.
            assertTrue(kotlin.math.abs(ltr.width() - rtl.width()) <= 1)
            assertTrue(kotlin.math.abs(1080 - ltr.centerX() - rtl.centerX()) <= 1)
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
                val event = MotionEvent.obtain(0, 1, action, rtl.centerX().toFloat(), rtl.centerY().toFloat(), 0)
                try { rtlMinimized.onTouchEvent(event) } finally { event.recycle() }
            }
            assertEquals(0, expansions)
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(2, 3, action, rtl.centerX().toFloat(), rtl.centerY().toFloat(), 0)
                try { assertTrue(rtlMinimized.onTouchEvent(event)) } finally { event.recycle() }
            }
            assertEquals(1, expansions)
        }
    }

    @Test
    fun minimizedBarReservesNavigationInsetAndExpandsAcrossItsWidth() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val minimized = MinimizedKeyboardView(context)
            minimized.bind(MinimizedStyle.BAR, null)
            val density = context.resources.displayMetrics.density
            ViewCompat.dispatchApplyWindowInsets(minimized, WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 42)).build())
            minimized.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST))
            minimized.layout(0, 0, 1080, minimized.measuredHeight)
            assertEquals((30 * density + 42).toInt(), minimized.measuredHeight)
            val bounds = Rect().also(minimized::touchableArea)
            assertEquals(1080, bounds.width())
            assertEquals(minimized.measuredHeight, bounds.height())
            var expansions = 0
            minimized.onExpand = { expansions++ }
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(0, 1, action, 2f, 2f, 0)
                try { assertTrue(minimized.onTouchEvent(event)) } finally { event.recycle() }
            }
            assertEquals(1, expansions)
        }
    }

    @Test
    fun compactCustomLayoutUsesNormalRowHeightButExplicitNumpadOptsIn() {
        val config = Config.globalConfig()
        config.screenHeightPixels = 1600
        config.keyboardHeightPercent = 25
        config.scale_numpad_height = true
        val compact = KeyboardData.load_string_exn("<keyboard bottom_row=\"false\"><row><key key0=\"a\"/></row></keyboard>")
        val numeric = KeyboardData.load_string_exn("<keyboard bottom_row=\"false\" numpad_height=\"true\"><row><key key0=\"1\"/></row></keyboard>")
        val theme = Theme(context, null)
        assertEquals(400f / 3.95f, Theme.Computed(theme, config, 100f, compact).row_height, 0.001f)
        assertEquals(400f, Theme.Computed(theme, config, 100f, numeric).row_height, 0.001f)
        config.scale_numpad_height = false
        assertEquals(400f / 3.95f, Theme.Computed(theme, config, 100f, numeric).row_height, 0.001f)
    }

    /** Fixture sanity: with no custom mapping, the default "~" is painted exactly once. */
    @Test
    fun withoutCustomMapping_defaultNwGlyphIsDrawn() {
        val texts = drawFrame()
        assertEquals("the qwerty default nw \"~\" on q must be drawn", 1, texts.count { it == "~" })
        assertEquals("the custom glyph must not appear yet", 0, texts.count { it == customGlyph })
    }

    /**
     * #171 (render half): with a custom mapping on q:NW, the frame must contain the
     * custom glyph and must NOT contain the overridden default "~" — the two were
     * previously painted overlaid in the same slot.
     */
    @Test
    fun customMapping_replacesDefaultGlyph_notOverlaid() {
        runBlocking {
            manager.setMapping(ShortSwipeMapping.textInput("q", SwipeDirection.NW, customGlyph, "!"))
        }

        val texts = drawFrame()

        assertEquals("the custom glyph must be drawn once", 1, texts.count { it == customGlyph })
        assertEquals(
            "#171: the overridden default \"~\" must NOT be drawn under the custom glyph",
            0, texts.count { it == "~" }
        )
    }

    /** Only the covered slot is hidden: q's OTHER defaults (sw "`") keep rendering. */
    @Test
    fun customMapping_hidesOnlyItsOwnSlot() {
        runBlocking {
            manager.setMapping(ShortSwipeMapping.textInput("q", SwipeDirection.NW, customGlyph, "!"))
        }

        val texts = drawFrame()

        assertTrue(
            "q's uncovered sw default \"`\" must still be drawn",
            texts.count { it == "`" } >= 1
        )
        assertEquals("the custom glyph must be drawn once", 1, texts.count { it == customGlyph })
    }
}
