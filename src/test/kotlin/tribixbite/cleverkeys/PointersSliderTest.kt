package tribixbite.cleverkeys

import android.os.Handler
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.prefs.ConfigSnapshot
import java.lang.reflect.Field

/**
 * The space-bar cursor slider at pointer level (coverage audit 2026-12-09 row 25): once a swipe
 * on the space bar reaches a slider subkey, [Pointers.Sliding] turns finger travel into
 * `onPointerHold(sliderKey(slider, n))` events. The receiving end is `KeyEventHandlerSliderTest`.
 *
 * Pinned: nothing moves before the first [ConfigSnapshot.slide_step_px] of travel; whole steps
 * are sent and the remainder carried; the initial direction sets the sign (moving back sends
 * negative steps); vertical travel counts at [Pointers.SLIDING_SPEED_VERTICAL_MULT]; the speed
 * multiplier follows the finger's speed with exponential smoothing, capped at
 * [ConfigSnapshot.slider_speed_max]; release retires the pointer and sends no key.
 *
 * Drives the real [Pointers] (constructor-less instance, the `PointersFollowFingerSelectionTest`
 * harness): `startSliding` (private, what the slider-subkey detection calls) then the public
 * `onTouchMove` / `onTouchUp`. Time comes from [Pointers.sliderNowMs].
 */
class PointersSliderTest {

    private lateinit var pointers: Pointers
    private lateinit var handler: FakeHandler
    private lateinit var ptrs: ArrayList<Pointers.Pointer>
    private val realClock = Pointers.sliderNowMs
    private var now = 1_000L

    private val space = KeyValue.getKeyByName("space")
    private val spaceKey: KeyboardData.Key = KeyboardData.Key.EMPTY.withKeyValue(0, space)
    private val cursorRight = KeyValue.sliderKey(KeyValue.Slider.Cursor_right, 1)

    private fun snapshot(smoothing: Float, max: Float = 4f): ConfigSnapshot = testConfigSnapshot(
        slide_step_px = STEP,
        slider_speed_smoothing = smoothing,
        slider_speed_max = max,
    )

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0

        handler = FakeHandler()
        ptrs = ArrayList()
        pointers = allocate(Pointers::class.java)
        setField(pointers, "_handler", handler)
        setField(pointers, "_config", mockk<Config>(relaxed = true))
        setField(pointers, "_longpress_handler", mockk<Handler>(relaxed = true))
        setField(pointers, "_ptrs", ptrs)
        setField(pointers, "_swipeRecognizer", mockk<EnhancedSwipeGestureRecognizer>(relaxed = true))
        Pointers.sliderNowMs = { now }
    }

    @After
    fun tearDown() {
        Pointers.sliderNowMs = realClock
        unmockkStatic(Log::class)
    }

    /** A space-bar pointer at (100, 100) that has entered sliding mode moving [dx], [dy]. */
    private fun startSliding(snap: ConfigSnapshot, dx: Float = 1f, dy: Float = 1f, slider: KeyValue = cursorRight): Pointers.Pointer {
        val ptr = Pointers.Pointer(0, spaceKey, space, 100f, 100f, Pointers.Modifiers.EMPTY, 0, snap)
        ptrs.add(ptr)
        val m = Pointers::class.java.getDeclaredMethod(
            "startSliding", Pointers.Pointer::class.java, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType,
            Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, KeyValue::class.java,
        )
        m.isAccessible = true
        m.invoke(pointers, ptr, 100f, 100f, dx, dy, slider)
        assertThat(ptr.hasFlagsAny(Pointers.FLAG_P_SLIDING)).isTrue()
        return ptr
    }

    private fun moveTo(x: Float, y: Float = 100f, atMs: Long = now + 100) {
        now = atMs
        pointers.onTouchMove(x, y, 0)
    }

    /** The repetitions of the slider events sent so far. */
    private fun steps(): List<Int> = handler.holds.map {
        assertThat(it.getSlider()).isEqualTo(KeyValue.Slider.Cursor_right)
        it.getSliderRepeat()
    }

    @Test
    fun nothingMovesBeforeTheFirstStepOfTravel() {
        val ptr = startSliding(snapshot(smoothing = 0f))

        moveTo(100f + STEP - 1)

        assertThat(handler.holds).isEmpty()
        assertWithMessage("the slide has not started").that(ptr.sliding!!.last_move_ms).isEqualTo(-1L)
    }

    @Test
    fun wholeStepsAreSentAndTheRemainderCarried() {
        // Smoothing 0: the speed multiplier stays 1, so each step is exactly STEP px.
        startSliding(snapshot(smoothing = 0f))

        moveTo(130f)            // 1 step
        moveTo(145f)            // half a step: nothing yet
        assertThat(steps()).containsExactly(1)
        moveTo(160f)            // the carried half plus half: 1
        moveTo(255f)            // 95 px = 3.17 steps: 3, 0.17 carried
        moveTo(285f)            // 30 px + 0.17 carried = 1.17: 1
        assertThat(steps()).containsExactly(1, 1, 3, 1).inOrder()
    }

    @Test
    fun theInitialDirectionSetsTheSignAndMovingBackSendsNegativeSteps() {
        // A slide that started leftwards: moving left is the positive direction.
        startSliding(snapshot(smoothing = 0f), dx = -5f)

        moveTo(70f)             // 30 px left: +1
        moveTo(130f)            // 60 px right: -2
        assertThat(steps()).containsExactly(1, -2).inOrder()
    }

    @Test
    fun verticalTravelCountsAtHalfSpeed() {
        startSliding(snapshot(smoothing = 0f))

        moveTo(100f, y = 160f)  // 60 px down × 0.5 = 1 step
        assertThat(steps()).containsExactly(1)
        assertThat(Pointers.SLIDING_SPEED_VERTICAL_MULT).isEqualTo(0.5f)
    }

    @Test
    fun theSpeedFollowsTheFingerWithSmoothingAndIsCapped() {
        // The slide starts at now = 1 000 ms (startSliding below).
        val ptr = startSliding(snapshot(smoothing = 0.5f, max = 4f))
        val sliding = ptr.sliding!!

        // 30 px in 100 ms since the slide started: instant 30 / 100 + 1 = 1.3; smoothed
        // 1 + (1.3 - 1) × 0.5.
        moveTo(130f, atMs = 1_100)
        assertThat(sliding.speed).isWithin(1e-4f).of(1.15f)
        moveTo(160f, atMs = 1_200)
        assertThat(sliding.speed).isWithin(1e-4f).of(1.225f)
        moveTo(190f, atMs = 1_300)
        assertThat(sliding.speed).isWithin(1e-4f).of(1.2625f)
        // The steps were scaled by the speed before each update: 1, 1.15 (1, 0.15 carried),
        // 0.15 + 1.225 (1).
        assertThat(steps()).containsExactly(1, 1, 1).inOrder()

        // A flick: 300 px in 10 ms is far past the cap.
        moveTo(490f, atMs = 1_310)
        assertThat(sliding.speed).isWithin(1e-4f).of(1.2625f + (4f - 1.2625f) * 0.5f)
    }

    /**
     * 2026-12-09 finding: the first counted move started the clock at that same move, so its
     * interval was 0 ms, its measured speed the cap, and the second step ran near
     * [ConfigSnapshot.slider_speed_max] however slowly the finger moved. The first interval is
     * measured from the slide's start (the event at the position the travel is measured from).
     */
    @Test
    fun theFirstStepIsTimedFromTheSlideStartNotFromItself() {
        val ptr = startSliding(snapshot(smoothing = 1f, max = 4f))  // smoothing 1: speed = instant
        val sliding = ptr.sliding!!

        // A slow start: the first 30 px take 300 ms.
        moveTo(130f, atMs = 1_300)
        assertWithMessage("speed after a 30 px / 300 ms first step")
            .that(sliding.speed).isWithin(1e-4f).of(30f / 300f + 1f)
        assertWithMessage("the slide has started").that(sliding.last_move_ms).isEqualTo(1_300L)

        // So the next 30 px move one step, not the cap's four.
        moveTo(160f, atMs = 1_600)
        assertThat(steps()).containsExactly(1, 1).inOrder()
    }

    /** Two events in the same millisecond: a finite speed (the cap), never a division by zero. */
    @Test
    fun aZeroIntervalReadsAsTheCapNotInfinity() {
        val ptr = startSliding(snapshot(smoothing = 1f, max = 4f))
        moveTo(130f, atMs = 1_000)
        assertThat(ptr.sliding!!.speed).isWithin(1e-4f).of(4f)
    }

    @Test
    fun releaseRetiresThePointerAndSendsNoKey() {
        val ptr = startSliding(snapshot(smoothing = 0f))
        moveTo(160f)
        assertThat(steps()).containsExactly(2)

        pointers.onTouchUp(0)

        assertThat(ptrs).doesNotContain(ptr)
        assertWithMessage("no key press on release").that(handler.ups).isEmpty()
        assertThat(handler.flagEvents.last()).isNull()
        moveTo(400f)
        assertWithMessage("a move after release slides nothing").that(steps()).containsExactly(2)
    }

    /** Records what Pointers reports back to the keyboard view. */
    private class FakeHandler : Pointers.IPointerEventHandler {
        val holds = mutableListOf<KeyValue>()
        val ups = mutableListOf<KeyValue?>()
        val flagEvents = mutableListOf<HapticEvent?>()
        override fun modifyKey(k: KeyValue?, mods: Pointers.Modifiers): KeyValue? = k
        override fun onPointerDown(k: KeyValue?, isSwipe: Boolean) {}
        override fun onPointerUp(k: KeyValue?, mods: Pointers.Modifiers) { ups += k }
        override fun onPointerFlagsChanged(hapticEvent: HapticEvent?) { flagEvents += hapticEvent }
        override fun onPointerHold(k: KeyValue, mods: Pointers.Modifiers) { holds += k }
        override fun onSwipeMove(x: Float, y: Float, recognizer: ImprovedSwipeGestureRecognizer) {}
        override fun onSwipeEnd(recognizer: ImprovedSwipeGestureRecognizer) {}
        override fun isShiftLocked(): Boolean = false
        override fun isPointWithinKey(x: Float, y: Float, key: KeyboardData.Key): Boolean = true
        override fun isPointWithinKeyWithTolerance(x: Float, y: Float, key: KeyboardData.Key, tolerance: Float): Boolean = true
        override fun getKeyHypotenuse(key: KeyboardData.Key): Float = 200f
        override fun getKeyWidth(key: KeyboardData.Key): Float = 120f
        override fun onCustomShortSwipe(mapping: ShortSwipeMapping) {}
    }

    // -- sun.misc.Unsafe seams (same idiom as PointersFollowFingerSelectionTest) --

    private fun unsafe(): Any {
        val field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
        field.isAccessible = true
        return field.get(null)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocate(type: Class<T>): T {
        val u = unsafe()
        return u.javaClass.getMethod("allocateInstance", Class::class.java).invoke(u, type) as T
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val u = unsafe()
        val field: Field = target.javaClass.getDeclaredField(name)
        val offset = u.javaClass.getMethod("objectFieldOffset", Field::class.java).invoke(u, field) as Long
        u.javaClass.getMethod("putObject", Any::class.java, Long::class.javaPrimitiveType, Any::class.java)
            .invoke(u, target, offset, value)
    }

    private companion object {
        const val STEP = 30f
    }
}
