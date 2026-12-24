package tribixbite.cleverkeys

import android.graphics.Rect
import android.os.Build
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd

/**
 * Audit 2026-12-24 H-9: `View.setSystemGestureExclusionRects` takes rectangles in the VIEW's own
 * coordinates. [Keyboard2View] passed its position in the parent, so below the suggestion strip or
 * a content pane the excluded area started that far down and the top keys kept the back gesture.
 *
 * Harness: a real view allocated without its constructor, its fields set explicitly (the
 * [Keyboard2ViewContinuousLifecycleTest] idiom); the exclusion [Rect] is a recorder.
 */
class Keyboard2ViewGestureExclusionTest {

    private lateinit var view: Keyboard2View
    private val rect = mockk<Rect>(relaxed = true)
    private var originalSdk = 0

    @Before
    fun setUp() {
        originalSdk = Build.VERSION.SDK_INT
        ForcedSdkInt.set(Build.VERSION_CODES.Q)
        val config = mockk<Config>(relaxed = true)
        every { config.snapshot } returns testConfigSnapshot(marginTop = 10f)
        view = spyk(ObjenesisStd().newInstance(Keyboard2View::class.java))
        every { view.systemGestureExclusionRects = any() } just runs
        setField("_config", config)
        setField("_gestureExclusionRect", rect)
        setField("_marginLeft", 12f)
        setField("_marginRight", 8f)
        setField("_marginBottom", 20f)
    }

    @After
    fun tearDown() {
        ForcedSdkInt.set(originalSdk)
        unmockkAll()
    }

    /** The keyboard 700 px down in its window, under a content pane: 1080 x 700 px of view. */
    @Test
    fun theExclusionRectIsInTheViewsOwnCoordinates() {
        layout(0, 700, 1_080, 1_400)
        verify(exactly = 1) { rect.set(12, 10, 1_072, 680) }
        verify(exactly = 1) { view.systemGestureExclusionRects = listOf(rect) }
    }

    @Test
    fun aViewSmallerThanItsMarginsGivesAnEmptyRectNotAnInvertedOne() {
        layout(0, 700, 5, 705)
        verify(exactly = 1) { rect.set(12, 10, 12, 10) }
    }

    @Test
    fun aThemePreviewExcludesNothing() {
        setField("_previewMode", true)
        layout(0, 700, 1_080, 1_400)
        verify(exactly = 0) { view.systemGestureExclusionRects = any() }
    }

    private fun layout(left: Int, top: Int, right: Int, bottom: Int) {
        val int = Int::class.javaPrimitiveType
        Keyboard2View::class.java
            .getDeclaredMethod("onLayout", Boolean::class.javaPrimitiveType, int, int, int, int)
            .apply { isAccessible = true }
            .invoke(view, true, left, top, right, bottom)
    }

    private fun setField(name: String, value: Any?) =
        Keyboard2View::class.java.getDeclaredField(name).apply { isAccessible = true }.set(view, value)
}
