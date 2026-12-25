package tribixbite.cleverkeys

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.customization.ActionType
import tribixbite.cleverkeys.customization.KeyMagnifierView
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.customization.SwipeDirection
import tribixbite.cleverkeys.theme.CleverKeysTheme

/**
 * The magnified key of the per-key dialog (Saga, 2026-12-25: the direction letters were drawn over
 * the symbols already assigned). No direction letter may touch the key, whatever is assigned and
 * however large the font, and the key's own labels may not touch each other.
 */
@RunWith(AndroidJUnit4::class)
class DirectionPadLayoutTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var context: Context
    private val tapped = mutableListOf<SwipeDirection>()

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
    }

    private fun key() = KeyboardData.Key(
        MutableList<KeyValue?>(9) { null }.also { it[0] = KeyValue.getKeyByName("d") }, null, 0, 1f, 0f, null)

    private fun text(direction: SwipeDirection, label: String) =
        direction to ShortSwipeMapping("d", direction, label, ActionType.TEXT, label)

    private fun show(mappings: Map<SwipeDirection, ShortSwipeMapping>, fontScale: Float) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                CleverKeysTheme {
                    DirectionPad("d", key(), 1.1f, mappings) { tapped += it }
                }
            }
        }
        compose.waitForIdle()
    }

    /** Where the key itself is drawn, in the window: the view less its own 10% margin. */
    private fun keyBounds(): Rect {
        var bounds = Rect.Zero
        onView(isAssignableFrom(KeyMagnifierView::class.java)).check { view, _ ->
            val at = IntArray(2).also(view::getLocationInWindow)
            val margin = view.width * 0.1f
            bounds = Rect(at[0] + margin, at[1] + margin, at[0] + view.width - margin, at[1] + view.height - margin)
        }
        return bounds
    }

    private fun letter(direction: SwipeDirection) = compose.onAllNodesWithText(
        context.getString(swipeDirectionShortRes(direction)), useUnmergedTree = true)[0]

    private fun assertLettersClearOfTheKey() {
        val key = keyBounds()
        assertTrue("the key keeps a readable size: $key", key.width > 80 * context.resources.displayMetrics.density)
        val letters = SwipeDirection.entries.associateWith { letter(it).fetchSemanticsNode().boundsInWindow }
        for ((direction, bounds) in letters) {
            assertTrue("$direction letter $bounds is drawn", bounds.width > 0 && bounds.height > 0)
            assertTrue("$direction letter $bounds is on the key $key", !bounds.overlaps(key))
        }
        val all = letters.toList()
        for (i in all.indices) for (j in 0 until i) {
            assertTrue("${all[i]} meets ${all[j]}", !all[i].second.overlaps(all[j].second))
        }
    }

    @Test
    fun theLettersOfEmptyDirectionsAreBesideTheKey() {
        show(emptyMap(), 1f)
        assertLettersClearOfTheKey()
    }

    @Test
    fun theLettersOfAssignedDirectionsAreBesideTheKeyAtTheLargestFont() {
        show(SwipeDirection.entries.associate { text(it, "WWWW") }, 2f)
        assertLettersClearOfTheKey()
    }

    /** All of the pad's area takes taps, the letters' margin included. */
    @Test
    fun aTapOnALetterChoosesItsDirection() {
        show(emptyMap(), 1f)
        for (direction in SwipeDirection.entries) {
            letter(direction).fetchSemanticsNode().boundsInRoot.center.let { at ->
                compose.onRoot().performTouchInput { click(at) }
            }
        }
        compose.waitForIdle()
        assertEquals(SwipeDirection.entries.toList(), tapped)
    }

    /** Long labels on every direction: none runs into another on the magnified key. */
    @Test
    fun theKeysOwnLabelsDoNotOverlap() {
        val drawn = mutableListOf<Pair<String, RectF>>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = KeyMagnifierView(context)
            view.setKey(key(), SwipeDirection.entries.associate { text(it, "WWWW") }, 1.1f)
            view.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2_000, View.MeasureSpec.AT_MOST))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(object : Canvas(bitmap) {
                override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                    val width = paint.measureText(text)
                    val left = when (paint.textAlign) {
                        Paint.Align.LEFT -> x
                        Paint.Align.RIGHT -> x - width
                        else -> x - width / 2
                    }
                    drawn += text to RectF(left, y + paint.ascent(), left + width, y + paint.descent())
                }
            })
        }
        assertEquals("labels drawn: the letter and eight directions", 9, drawn.size)
        for (i in drawn.indices) for (j in 0 until i) {
            assertTrue("${drawn[i]} meets ${drawn[j]}", !RectF.intersects(drawn[i].second, drawn[j].second))
        }
    }
}
