package tribixbite.cleverkeys

import android.app.Dialog
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.testsupport.FrameworkStubBodies

/**
 * The height the service gives the keyboard window before a show ([WindowHeightRefit]), driven
 * through the real `onWindowShown`.
 *
 * The keyboard's first show can come before its window's first traversal (the platform sends the
 * window's token and the show request as async messages; before Android 11 the window is not even
 * added until the show). Its views are attached to nothing then, and `Keyboard2View` knows the
 * navigation bar inset only once attached (`onAttachedToWindow`, `onApplyWindowInsets`,
 * `rootWindowInsets`). After a rotation made while hidden the height was set before that show too,
 * from a measure without the bar: 760 px on the Saga for an 886 px keyboard, and the show started
 * from exactly that. Same numbers as the keyboard drawn 126 px low there (.83, 2026-12-24: strip
 * top at 1640 = 2400 - 760, first show after an install and a turn back to portrait).
 */
class ServiceFirstShowHeightTest {

    private val harness = ImeServiceHarness()
    private val service get() = harness.service
    private val attributes = ObjenesisStd().newInstance(WindowManager.LayoutParams::class.java).apply { height = WRAP_CONTENT }
    private val column: LinearLayout = mockk(relaxed = true)
    private var attached = false

    @Before
    fun setUp() {
        mockkStatic(View.MeasureSpec::class)
        every { View.MeasureSpec.makeMeasureSpec(any(), any()) } returns 0
        val window: Window = mockk(relaxed = true)
        every { window.attributes } returns attributes
        // The frame of the last shown layout, in landscape; 0 for a window never shown.
        every { window.decorView.height } answers { if (attached) LANDSCAPE_WINDOW else 0 }
        val dialog: Dialog = mockk(relaxed = true)
        every { dialog.window } returns window
        FrameworkStubBodies.answer("getWindow") { _, _ -> dialog }
        every { harness.resources.displayMetrics } returns
            ObjenesisStd().newInstance(android.util.DisplayMetrics::class.java).apply {
                density = 2.625f; widthPixels = 1_080; heightPixels = 2_400
            }

        val strip: View = mockk(relaxed = true)
        every { strip.measuredHeight } returns STRIP
        val keyboard: View = mockk(relaxed = true)
        every { keyboard.measuredHeight } answers { ROWS + if (attached) NAVIGATION_BAR else 0 }
        every { column.orientation } returns LinearLayout.VERTICAL
        every { column.isAttachedToWindow } answers { attached }
        every { column.childCount } returns 2
        every { column.getChildAt(0) } returns strip
        every { column.getChildAt(1) } returns keyboard
        harness.set("_shownInputView", column)
    }

    @After
    fun tearDown() = unmockkAll()

    private fun refit() = harness.get<WindowHeightRefit>("_windowRefit")

    @Test
    fun aWindowNeverShownIsNotGivenAHeightMeasuredWithoutTheNavigationBar() {
        refit().onConfigurationChanged(windowVisible = false)

        service.onWindowShown()

        assertWithMessage("window height before the first show (the platform measures it with its insets)")
            .that(attributes.height).isEqualTo(WRAP_CONTENT)
        verify(exactly = 0) { column.measure(any(), any()) }
        assertWithMessage("the change is spent: the next show is an ordinary one").that(refit().wantsHeightBeforeShow).isFalse()
        assertWithMessage("the layouts after the show are still checked").that(refit().isArmed).isTrue()
    }

    /** The case the height is for (Saga r35): shown before, turned while hidden. */
    @Test
    fun aWindowShownBeforeGetsTheHeightOfItsContent() {
        attached = true
        refit().onConfigurationChanged(windowVisible = false)

        service.onWindowShown()

        assertWithMessage("window height before the show").that(attributes.height).isEqualTo(STRIP + ROWS + NAVIGATION_BAR)
    }

    companion object {
        private const val WRAP_CONTENT = -2

        // The Saga's portrait keyboard: 105 + 655 = 760 px, 886 px with the navigation bar.
        private const val STRIP = 105
        private const val ROWS = 655
        private const val NAVIGATION_BAR = 126
        private const val LANDSCAPE_WINDOW = 670

        @JvmStatic
        @BeforeClass
        fun installFramework() = ImeServiceHarness.installFramework()

        @JvmStatic
        @AfterClass
        fun uninstallFramework() = ImeServiceHarness.uninstallFramework()
    }
}
