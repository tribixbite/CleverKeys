package tribixbite.cleverkeys

import android.os.Handler
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.lang.reflect.Field
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import tribixbite.cleverkeys.customization.ShortSwipeMapping

/**
 * The space-bar caret slider ([Pointers.Sliding]) brings the caret back where it started when the
 * finger comes back to where it went down.
 *
 * Pixel 8 Pro r32 (2026-11-29, `build/nov29-r32-pixel/`): caret at 40, slide left 160 px and back to
 * the start point → caret 50; slide right 160 px and back from 20 → 10. One-way slides moved 2
 * characters per 160 px either way. The slide starts only after `swipe_dist_px` of travel (the
 * lead-in, ~124 px there) and that lead-in was never counted on the way out, but all of it was
 * counted on the way back past the start; the speed gain built up on the way out then multiplied
 * the return as well.
 *
 * Driven through the real [Pointers.onTouchDown] / [Pointers.onTouchMove] / [Pointers.onTouchUp]
 * with the Pixel's default distances, on a space key with cursor_left (W) and cursor_right (E), as
 * the bundled bottom row has. Harness as in [ModifierLongPressLockTest].
 */
class SpaceBarSliderReversalTest {

    private val objenesis = ObjenesisStd()
    private lateinit var pointers: Pointers
    private lateinit var handler: RecordingHandler

    private val space = KeyValue.getKeyByName("space")
    private val spaceKey = KeyboardData.Key.EMPTY
        .withKeyValue(0, space)
        .withKeyValue(INDEX_W, KeyValue.getKeyByName("cursor_left"))
        .withKeyValue(INDEX_E, KeyValue.getKeyByName("cursor_right"))

    /** The test's clock, read by [Pointers.clockForTest]: one move per frame. */
    private var clockMs = 10_000L

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0

        handler = RecordingHandler()
        pointers = objenesis.newInstance(Pointers::class.java)
        val config = mockk<Config>(relaxed = true)
        // Pixel 8 Pro defaults: swipe_dist 23 → 124 px, slider sensitivity 30% → 40 px, smoothing
        // 0.6, max speed 6 (Config.refresh).
        every { config.snapshot } returns testConfigSnapshot(
            swipe_dist_px = PIXEL_SWIPE_DIST_PX,
            slide_step_px = PIXEL_SLIDE_STEP_PX,
            slider_speed_smoothing = 0.6f,
            slider_speed_max = 6f,
        )
        val recognizer = mockk<EnhancedSwipeGestureRecognizer>(relaxed = true)
        every { recognizer.isSwipeTyping() } returns false
        pointers.setField("_ptrs", ArrayList<Pointers.Pointer>())
        pointers.setField("_config", config)
        pointers.setField("_handler", handler)
        pointers.setField("_longpress_handler", mockk<Handler>(relaxed = true))
        pointers.setField("_swipeRecognizer", recognizer)
        pointers.setField("_gestureClassifier", GestureClassifier())
        val swipeManager = mockk<ShortSwipeCustomizationManager>()
        every { swipeManager.getMapping(any(), any()) } returns null
        pointers.setField("_customSwipeManager", swipeManager)
        pointers.setField("clockForTest", { clockMs })
    }

    @After
    fun tearDown() = unmockkAll()

    // ------------------------------------------------------------------ drivers

    /** Moves the finger from [fromX] to [toX] in [stepPx] steps, one per 16 ms frame. */
    private fun moveTo(fromX: Float, toX: Float, stepPx: Float) {
        val dir = if (toX >= fromX) 1f else -1f
        var x = fromX
        while ((toX - x) * dir > 0f) {
            x = if ((toX - x) * dir < stepPx) toX else x + dir * stepPx
            clockMs += FRAME_MS
            pointers.onTouchMove(x, Y, FINGER)
        }
    }

    /** Down at [START_X], out by [outPx] (negative = left), back to [START_X], up; returns the caret's net move. */
    private fun slideOutAndBack(outPx: Float, outStep: Float, backStep: Float = outStep): Int {
        pointers.onTouchDown(START_X, Y, FINGER, spaceKey)
        moveTo(START_X, START_X + outPx, outStep)
        val atTurn = handler.caretMoves()
        moveTo(START_X + outPx, START_X, backStep)
        pointers.onTouchUp(FINGER)
        assertWithMessage("the slide moved the caret on the way out (${outPx} px)").that(atTurn).isNotEqualTo(0)
        return handler.caretMoves()
    }

    // ------------------------------------------------------------------ the fix

    @Test
    fun slidingLeftAndBackToTheStartReturnsTheCaret() {
        assertWithMessage("caret net move, left 240 px and back (device, 160 px: +10)")
            .that(slideOutAndBack(-240f, 8f)).isEqualTo(0)
    }

    @Test
    fun slidingRightAndBackToTheStartReturnsTheCaret() {
        assertWithMessage("caret net move, right 240 px and back (device, 160 px: −10)")
            .that(slideOutAndBack(240f, 8f)).isEqualTo(0)
    }

    @Test
    fun aFastSlideAndAFastReturnCancelOut() {
        // 40 px a frame: the speed gain is at its cap both ways.
        assertThat(slideOutAndBack(-480f, 40f)).isEqualTo(0)
        handler.holds.clear()
        assertThat(slideOutAndBack(480f, 40f)).isEqualTo(0)
    }

    @Test
    fun aFastFlingAndASlowReturnCancelOut() {
        // The speed of the way back does not matter: the caret follows where the finger is.
        assertThat(slideOutAndBack(-480f, outStep = 40f, backStep = 4f)).isEqualTo(0)
        handler.holds.clear()
        assertThat(slideOutAndBack(480f, outStep = 4f, backStep = 40f)).isEqualTo(0)
    }

    @Test
    fun severalTurnsStillEndWhereTheyStarted() {
        pointers.onTouchDown(START_X, Y, FINGER, spaceKey)
        moveTo(START_X, START_X - 400f, 24f)
        val far = handler.caretMoves()
        moveTo(START_X - 400f, START_X - 200f, 6f)
        moveTo(START_X - 200f, START_X - 400f, 12f)
        assertWithMessage("back at the far point: the caret where it was there").that(handler.caretMoves()).isEqualTo(far)
        moveTo(START_X - 400f, START_X, 30f)
        pointers.onTouchUp(FINGER)
        assertThat(handler.caretMoves()).isEqualTo(0)
    }

    @Test
    fun passingTheStartMovesTheCaretTheOtherWay() {
        pointers.onTouchDown(START_X, Y, FINGER, spaceKey)
        moveTo(START_X, START_X - 240f, 8f)
        moveTo(START_X - 240f, START_X + 120f, 8f)
        assertWithMessage("120 px right of the press point: 3 slide steps right")
            .that(handler.caretMoves()).isAtLeast(3)
        moveTo(START_X + 120f, START_X, 8f)
        pointers.onTouchUp(FINGER)
        assertThat(handler.caretMoves()).isEqualTo(0)
    }

    @Test
    fun oneWaySlidesStaySymmetric() {
        pointers.onTouchDown(START_X, Y, FINGER, spaceKey)
        moveTo(START_X, START_X - 240f, 8f)
        pointers.onTouchUp(FINGER)
        val left = handler.caretMoves()
        handler.holds.clear()
        pointers.onTouchDown(START_X, Y, FINGER, spaceKey)
        moveTo(START_X, START_X + 240f, 8f)
        pointers.onTouchUp(FINGER)
        val right = handler.caretMoves()
        assertThat(left).isLessThan(0)
        assertThat(right).isEqualTo(-left)
    }

    // ------------------------------------------------------------------ harness

    private class RecordingHandler : Pointers.IPointerEventHandler {
        /** Every slider event the slide sent ([KeyValue.Kind.Slider] with its signed repeat). */
        val holds = mutableListOf<KeyValue>()

        /**
         * The caret's net move in characters, right positive: a cursor_left slider's positive
         * repeat moves left, its negative repeat right (KeyEventHandler.handleSlider).
         */
        fun caretMoves(): Int = holds.sumOf { kv ->
            when (kv.getSlider()) {
                KeyValue.Slider.Cursor_left -> -kv.getSliderRepeat()
                KeyValue.Slider.Cursor_right -> kv.getSliderRepeat()
                else -> 0
            }
        }

        override fun modifyKey(k: KeyValue?, mods: Pointers.Modifiers): KeyValue? = k
        override fun onPointerDown(k: KeyValue?, isSwipe: Boolean) {}
        override fun onPointerUp(k: KeyValue?, mods: Pointers.Modifiers) {}
        override fun onPointerFlagsChanged(hapticEvent: HapticEvent?) {}
        override fun onPointerHold(k: KeyValue, mods: Pointers.Modifiers) {
            if (k.getKind() == KeyValue.Kind.Slider) holds += k
        }
        override fun onSwipeMove(x: Float, y: Float, recognizer: ImprovedSwipeGestureRecognizer) {}
        override fun onSwipeEnd(recognizer: ImprovedSwipeGestureRecognizer) {}
        override fun isShiftLocked(): Boolean = false
        override fun isPointWithinKey(x: Float, y: Float, key: KeyboardData.Key): Boolean = true
        override fun isPointWithinKeyWithTolerance(x: Float, y: Float, key: KeyboardData.Key, tolerance: Float) = true
        override fun getKeyHypotenuse(key: KeyboardData.Key): Float = 180f
        override fun getKeyWidth(key: KeyboardData.Key): Float = 600f
        override fun onCustomShortSwipe(mapping: ShortSwipeMapping) {}
    }

    /** Sets a declared field anywhere up the class chain. */
    private fun Any.setField(name: String, value: Any?) {
        var type: Class<*>? = javaClass
        var field: Field? = null
        while (type != null && field == null) {
            field = type.declaredFields.firstOrNull { it.name == name }
            type = type.superclass
        }
        requireNotNull(field) { "no field $name on ${javaClass.name}" }.apply { isAccessible = true }.set(this, value)
    }

    private companion object {
        const val FINGER = 0
        const val START_X = 700f
        const val Y = 100f
        const val FRAME_MS = 16L
        const val PIXEL_SWIPE_DIST_PX = 124f
        const val PIXEL_SLIDE_STEP_PX = 40f
        /** KeyboardData.Key.keys index of the W and E corners (Pointers.DIRECTION_TO_INDEX). */
        const val INDEX_W = 5
        const val INDEX_E = 6
    }
}
