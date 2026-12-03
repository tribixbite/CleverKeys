package tribixbite.cleverkeys

import android.content.res.Configuration
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The keyboard window is as tall as its content after a rotation made while the keyboard was
 * hidden ([WindowHeightRefit]; Saga r34, 2026-11-29). The device case: the keyboard up in Chrome,
 * rotate to landscape (Chrome hides it), rotate back to portrait while it is hidden, show it again:
 * the window came back at the landscape height (760 px around 886 px of content), the bottom row
 * off screen, 4/4 trials. Hiding and showing it again fixed it.
 *
 * Here: shown in portrait (the reference height), rotated to landscape and shown there (the
 * window takes the landscape height), hidden, rotated back to portrait while hidden, shown again.
 * The window must then hold its whole content and be as tall as before the rotation. Real IME,
 * real field ([ImeFieldKeepWindowTestActivity]: the field's window survives the rotation, so
 * nothing but the test shows the keyboard), real rotation (`user_rotation` with auto-rotate off,
 * [UserRotation]). Leaves no trace: the keyboard and the rotation settings are restored.
 */
@RunWith(AndroidJUnit4::class)
class KeyboardHeightAfterHiddenRotationInstrumentedTest {

    @get:Rule
    val showImeWithHardKeyboard = ShowImeWithHardKeyboardRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private var originalIme = ""

    private val rotation by lazy { UserRotation(::shell, ::orientation, ::within, TAG) }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)
        ).bufferedReader().use { it.readText().trim() }

    /** Polls [condition] on the main thread; false at the deadline. */
    private fun within(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            var ok = false
            instrumentation.runOnMainSync { ok = condition() }
            if (ok) return true
            Thread.sleep(50L)
        }
        return false
    }

    /** A wait on the shown keyboard; the timeout message carries [ImeTestSupport.diagnostics]. */
    private fun waitFor(what: String, timeoutMs: Long = 15_000L, condition: () -> Boolean) =
        ImeTestSupport.awaitKeyboard(what, timeoutMs, ::within, ::state, rerequest = false, condition = condition)

    /** The keyboard's first show in a test: may re-request once while no service exists ([ImeTestSupport]). */
    private fun waitForKeyboard(condition: () -> Boolean) =
        ImeTestSupport.awaitKeyboard("the keyboard", 15_000L, ::within, ::state, condition = condition)

    private fun service(): CleverKeysService? = CleverKeysService.getInstance()

    private fun decor(): View? = service()?.window?.window?.decorView

    private fun keyboardIn(view: View): Keyboard2View? {
        if (view is Keyboard2View) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) keyboardIn(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun keyboard(): Keyboard2View? = decor()?.let(::keyboardIn)

    private fun shown(): Boolean = service()?.isInputViewShown == true && (keyboard()?.height ?: 0) > 0

    private fun orientation(): Int = service()?.resources?.configuration?.orientation ?: Configuration.ORIENTATION_UNDEFINED

    /**
     * The IME window's height and the height its content needs: the keyboard view's bottom edge
     * inside the window (its measured height does not depend on the window: Keyboard2View sizes
     * itself from the configuration).
     */
    private data class Fit(val windowHeight: Int, val contentBottom: Int) {
        val holdsContent: Boolean get() = contentBottom <= windowHeight
    }

    private fun fit(): Fit {
        var f = Fit(0, 0)
        instrumentation.runOnMainSync {
            val kb = keyboard()
            val window = decor()
            if (kb != null && window != null) {
                val at = IntArray(2).also { kb.getLocationInWindow(it) }
                f = Fit(window.height, at[1] + kb.measuredHeight)
            }
        }
        return f
    }

    private fun state(): String {
        var s = ""
        instrumentation.runOnMainSync {
            s = "shown=${service()?.isInputViewShown} window=${decor()?.height} keyboard=${keyboard()?.height}/" +
                "${keyboard()?.measuredHeight} orientation=${orientation()}"
        }
        return s
    }

    @Before
    fun setUp() {
        originalIme = ImeTestSupport.selectCleverKeys()
    }

    @After
    fun tearDown() {
        rotation.restore()
        ImeTestSupport.restoreIme(originalIme)
    }

    @Test
    fun theWindowHoldsTheKeyboardAfterARotationWhileHidden() {
        ActivityScenario.launch(ImeFieldKeepWindowTestActivity::class.java).use { scenario ->
            fun show() = scenario.onActivity { activity ->
                activity.getSystemService(InputMethodManager::class.java).showSoftInput(activity.field, 0)
            }
            waitForKeyboard { shown() }
            rotation.requirePortrait()
            // Let the window settle (insets, relayout) before reading the reference.
            Thread.sleep(SETTLE_MS)
            val portrait = fit()
            Log.i(TAG, "portrait before: $portrait ${state()}")
            assertTrue("the window holds the keyboard before any rotation: $portrait ${state()}", portrait.holdsContent)

            // Landscape, shown: the window takes the landscape height.
            rotation.toLandscape { state() }
            show()
            waitFor("the keyboard in landscape") { shown() && orientation() == Configuration.ORIENTATION_LANDSCAPE }
            Thread.sleep(SETTLE_MS)
            Log.i(TAG, "landscape: ${fit()} ${state()}")

            // Hidden (long enough for the platform to remove the IME surface, 500 ms), then
            // rotated back to portrait while hidden.
            instrumentation.runOnMainSync { service()!!.requestHideSelf(0) }
            waitFor("the keyboard hidden") { service()?.isInputViewShown != true }
            Thread.sleep(SETTLE_MS)
            rotation.restore()
            waitFor("portrait again") { orientation() == Configuration.ORIENTATION_PORTRAIT }
            Thread.sleep(SETTLE_MS)

            show()
            waitFor("the keyboard shown again in portrait") { shown() }
            Thread.sleep(SETTLE_MS)
            val after = fit()
            Log.i(TAG, "portrait after: $after ${state()}")
            assertTrue(
                "after a rotation while hidden the window must hold the keyboard (was the landscape " +
                    "height on the Saga): $after, before the rotation $portrait; ${state()}",
                after.holdsContent,
            )
            assertTrue(
                "the window is as tall as before the rotation: $after vs $portrait; ${state()}",
                after.windowHeight == portrait.windowHeight,
            )
        }
    }

    /**
     * Saga r35 (6 of 31 trials): the same rotation while hidden, then the keyboard shown in ANOTHER
     * app's window (Settings search). The IME window and its buffer were right (886 px) but the
     * system's show animation, started while the window still had the landscape height, left the
     * keyboard drawn 126 px low (the insets animation leash at 2400 − 760). [WindowHeightRefit] now
     * sets the window's height before the window is shown, so the show starts at the right one.
     * Here the second window is [ImeFieldTestActivity], launched after the rotation; besides the
     * fit, the IME inset that window is given must be the keyboard window's height (an inset taken
     * from the stale height is the 760 px one).
     */
    @Test
    fun theWindowHoldsTheKeyboardWhenAnotherWindowShowsItAfterARotationWhileHidden() {
        var portrait = Fit(0, 0)
        ActivityScenario.launch(ImeFieldKeepWindowTestActivity::class.java).use { scenario ->
            waitForKeyboard { shown() }
            rotation.requirePortrait()
            Thread.sleep(SETTLE_MS)
            portrait = fit()
            assertTrue("the window holds the keyboard before any rotation: $portrait ${state()}", portrait.holdsContent)

            rotation.toLandscape { state() }
            scenario.onActivity { activity ->
                activity.getSystemService(InputMethodManager::class.java).showSoftInput(activity.field, 0)
            }
            waitFor("the keyboard in landscape") { shown() && orientation() == Configuration.ORIENTATION_LANDSCAPE }
            Thread.sleep(SETTLE_MS)

            instrumentation.runOnMainSync { service()!!.requestHideSelf(0) }
            waitFor("the keyboard hidden") { service()?.isInputViewShown != true }
            Thread.sleep(SETTLE_MS)
            rotation.restore()
            waitFor("portrait again") { orientation() == Configuration.ORIENTATION_PORTRAIT }
            Thread.sleep(SETTLE_MS)
        }
        // Another activity, another window: its field asks for the keyboard (SOFT_INPUT_STATE_ALWAYS_VISIBLE).
        ActivityScenario.launch(ImeFieldTestActivity::class.java).use { other ->
            waitFor("the keyboard shown in the other window") { shown() }
            Thread.sleep(SETTLE_MS)
            val after = fit()
            var imeInset = -1
            var navInset = 0
            other.onActivity { activity ->
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    val insets = activity.window.decorView.rootWindowInsets
                    imeInset = insets?.getInsets(android.view.WindowInsets.Type.ime())?.bottom ?: -1
                    navInset = insets?.getInsets(android.view.WindowInsets.Type.navigationBars())?.bottom ?: 0
                }
            }
            Log.i(TAG, "other window after: $after imeInset=$imeInset ${state()}")
            assertTrue("the window holds the keyboard in the other window: $after; ${state()}", after.holdsContent)
            assertTrue(
                "the window is as tall as before the rotation: $after vs $portrait; ${state()}",
                after.windowHeight == portrait.windowHeight,
            )
            if (imeInset >= 0) {
                // Within the navigation bar's height: how much of the IME frame an app window's
                // inset counts depends on the app window's own bounds.
                assertTrue(
                    "the other window's IME inset follows the keyboard window's height (not the " +
                        "landscape one): inset $imeInset, nav $navInset, window ${after.windowHeight}; ${state()}",
                    kotlin.math.abs(imeInset - after.windowHeight) <= navInset,
                )
            }
        }
    }

    private companion object {
        const val TAG = "HiddenRotationHeight"
        const val SETTLE_MS = 1_500L
    }
}
