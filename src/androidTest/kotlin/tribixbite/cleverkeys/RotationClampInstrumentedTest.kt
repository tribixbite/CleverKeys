package tribixbite.cleverkeys

import android.content.res.Configuration
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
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
 * N1 (Note10+ r41, Saga .83 r41/r42): with the keyboard and a content pane up, rotating to
 * landscape left the keyboard window at its PORTRAIT height until its first rotated layout, and
 * when the app laid out first it got a page 0 px tall (Chrome blurred it and dropped every edit).
 * The chain of fixes was pinned only by source scans (RotationHeightClampWiringTest):
 *
 * - af034b5fd: a rotation while shown clamps the window to the new screen ([RotationHeightClamp])
 *   before the input restart, and an open pane is capped to what the keyboard leaves;
 * - 18cd9b577: the clamp is held through the restart (which resets the window to WRAP_CONTENT and
 *   reopened the pane uncapped) and released only after the pane is capped ([RotationClampHold]);
 * - 4cb3fb9ad / b33f94c16: the rotation's connection probe and show guard
 *   ([RotationShowGuard], pure-tested; they need Chrome's inactive connection, not reproducible
 *   with an in-process field).
 *
 * Here, with the real keyboard, a real content pane (clipboard, at 70 % so the cap binds) and a
 * real rotation ([UserRotation]; the setting and the rotation are restored afterwards):
 * the open pane must be capped to what the landscape keyboard leaves (af034b5fd's cap), and the
 * app's window must keep the height the policy reserves for it at every layout.
 * [ImeFieldKeepWindowTestActivity] keeps its window across the rotation, as Chrome does.
 *
 * Limit: the clamp-before-restart and the hold (the race against ANOTHER process's first layout)
 * cannot be reproduced here: the test's window and the keyboard share one process and one main
 * thread, so the app never lays out between the rotation and the keyboard's first rotated layout.
 * With af034b5fd and 18cd9b577 neutralised the app-height method still passed on the Saga; it is
 * kept as a guard on the user-visible outcome, and those two halves stay pinned by
 * RotationHeightClampWiringTest / RotationClampHoldTest.
 */
@RunWith(AndroidJUnit4::class)
class RotationClampInstrumentedTest {

    @get:Rule
    val showImeWithHardKeyboard = ShowImeWithHardKeyboardRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var originalIme = ""
    private var originalPanePercent: Int? = null
    private val prefs by lazy { DirectBootAwarePreferences.get_shared_preferences(context) }
    private val rotation by lazy { UserRotation(::shell, ::orientation, ::within, TAG) }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }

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

    private fun service(): CleverKeysService? = CleverKeysService.getInstance()
    private fun decor(): View? = service()?.window?.window?.decorView
    private fun orientation(): Int = service()?.resources?.configuration?.orientation ?: Configuration.ORIENTATION_UNDEFINED
    private fun landscape(): Boolean = orientation() == Configuration.ORIENTATION_LANDSCAPE

    private fun keyboardIn(view: View): Keyboard2View? {
        if (view is Keyboard2View) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) keyboardIn(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun shown(): Boolean = service()?.isInputViewShown == true && (decor()?.let(::keyboardIn)?.height ?: 0) > 0

    /** The clipboard pane is open above the keys (its search box is on screen). */
    private fun paneOpen(): Boolean =
        decor()?.findViewById<View>(R.id.clipboard_search)?.let { it.isShown && it.height > 0 } == true

    private fun state(): String {
        var s = ""
        instrumentation.runOnMainSync {
            s = "shown=${service()?.isInputViewShown} window=${decor()?.height} " +
                "lp=${service()?.window?.window?.attributes?.height} pane=${paneOpen()} orientation=${orientation()}"
        }
        return s
    }

    /** One layout of a window, while the keyboard service's configuration was [landscape] or not. */
    private data class Layout(val landscape: Boolean, val height: Int)

    /** Records every layout of [view]'s window until [stop]. */
    private inner class LayoutRecorder(private val view: View) : ViewTreeObserver.OnGlobalLayoutListener {
        val layouts = mutableListOf<Layout>()
        init { view.viewTreeObserver.addOnGlobalLayoutListener(this) }
        override fun onGlobalLayout() { layouts += Layout(landscape(), view.height) }
        fun stop() { if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnGlobalLayoutListener(this) }
    }

    @Before
    fun setUp() {
        originalIme = ImeTestSupport.selectCleverKeys()
        // A pane tall enough that the landscape keyboard cannot keep all of it (default ~ 30 %).
        originalPanePercent = if (prefs.contains(PANE_KEY)) prefs.getInt(PANE_KEY, 0) else null
        assertTrue(prefs.edit().putInt(PANE_KEY, 70).commit())
    }

    @After
    fun tearDown() {
        rotation.restore()
        val edit = prefs.edit()
        originalPanePercent?.let { edit.putInt(PANE_KEY, it) } ?: edit.remove(PANE_KEY)
        edit.commit()
        ImeTestSupport.restoreIme(originalIme)
    }

    /**
     * Shows the keyboard with the clipboard pane in portrait, rotates to landscape while recording
     * both windows' layouts, waits for the rotation to settle and hands the recordings to [check]
     * with the settled keyboard window height and the app's minimum height for the landscape
     * screen ([RotationHeightClamp.minAppHeight]).
     */
    private fun rotateWithAPaneOpen(check: (ime: List<Layout>, app: List<Layout>, settledIme: Int, minApp: Int, pane: PaneFit) -> Unit) {
        ActivityScenario.launch(ImeFieldKeepWindowTestActivity::class.java).use { scenario ->
            // The first show may re-request once while no service exists ([ImeTestSupport]).
            ImeTestSupport.awaitKeyboard("the keyboard", within = ::within, state = ::state) { shown() }
            rotation.requirePortrait()
            instrumentation.runOnMainSync { service()!!.triggerKeyboardEvent(KeyValue.Event.SWITCH_CLIPBOARD) }
            waitFor("the clipboard pane") { paneOpen() }
            Thread.sleep(SETTLE_MS)
            Log.i(TAG, "portrait with the pane: ${state()}")

            lateinit var imeRecorder: LayoutRecorder
            lateinit var appRecorder: LayoutRecorder
            var appRoot: View? = null
            instrumentation.runOnMainSync { imeRecorder = LayoutRecorder(decor()!!) }
            scenario.onActivity { activity ->
                appRoot = activity.window.decorView.findViewById(android.R.id.content)
                appRecorder = LayoutRecorder(appRoot!!)
            }
            try {
                rotation.toLandscape { state() }
                waitFor("the keyboard in landscape") { shown() && landscape() }
                Thread.sleep(SETTLE_MS)
            } finally {
                instrumentation.runOnMainSync { imeRecorder.stop(); appRecorder.stop() }
            }
            var settled = 0
            var minApp = 0
            var pane = PaneFit(0, 0, 0)
            instrumentation.runOnMainSync {
                settled = decor()!!.height
                val metrics = service()!!.resources.displayMetrics
                // The app window's full height in landscape (its decor view).
                val usable = appRoot!!.rootView.height
                minApp = RotationHeightClamp.minAppHeight(usable, metrics.density)
                val svc = service()!!
                val maxIme = CleverKeysService::class.java.getDeclaredMethod("maxImeHeightNow")
                    .apply { isAccessible = true }.invoke(svc) as Int
                val keyboardHeight = decor()?.let(::keyboardIn)?.height ?: 0
                val receiver = CleverKeysService::class.java.getDeclaredField("_receiver")
                    .apply { isAccessible = true }.get(svc)!!
                val container = receiver.javaClass.getDeclaredField("contentPaneContainer")
                    .apply { isAccessible = true }.get(receiver) as View
                pane = PaneFit(container.height, RotationHeightClamp.paneHeightCap(maxIme, keyboardHeight, metrics.density), maxIme)
            }
            Log.i(TAG, "landscape settled: ${state()} ime=${imeRecorder.layouts} app=${appRecorder.layouts} minApp=$minApp pane=$pane")
            check(imeRecorder.layouts.toList(), appRecorder.layouts.toList(), settled, minApp, pane)
        }
    }

    /** The open pane's real height in landscape, the cap the policy gives it, and maxImeHeight. */
    private data class PaneFit(val height: Int, val cap: Int, val maxIme: Int)

    /**
     * af034b5fd: after a rotation an open content pane is no taller than what the landscape
     * keyboard leaves ([RotationHeightClamp.paneHeightCap]); it kept the setting's height, so
     * keyboard + pane overran the screen the app needs (Saga .83: 565 + 324 px over 859 px).
     */
    @Test
    fun anOpenPaneIsCappedToWhatTheLandscapeKeyboardLeaves() {
        rotateWithAPaneOpen { _, _, settled, _, pane ->
            assertTrue("the pane and its cap are known: $pane", pane.height > 0 && pane.cap > 0)
            assertTrue(
                "the open pane is ${pane.height} px in landscape, over the ${pane.cap} px the keyboard " +
                    "leaves (keyboard window $settled px, max ${pane.maxIme} px)",
                pane.height <= pane.cap,
            )
        }
    }

    /**
     * The user-visible half of N1: during the rotation the app's window keeps at least the height
     * [RotationHeightClamp] reserves for it (max(96 dp, 25 %) of the landscape screen), within half
     * of it: the status and navigation bars come off the app's content too, and the failure this
     * catches is a page 0 px tall (Chrome under the keyboard's portrait height).
     */
    @Test
    fun theAppKeepsItsMinimumHeightAtEveryLayoutDuringTheRotation() {
        rotateWithAPaneOpen { _, app, _, minApp, _ ->
            val laidOut = app
            assertTrue("the app was laid out during the rotation ($app)", laidOut.isNotEmpty())
            val shortest = laidOut.minOf { it.height }
            assertTrue(
                "the app's content was laid out at $shortest px during the rotation, under the " +
                    "$minApp px the clamp keeps for it (half of it allowed); layouts: $app",
                shortest >= minApp / 2,
            )
        }
    }

    private companion object {
        const val TAG = "RotationClamp"
        const val SETTLE_MS = 1_500L
        const val PANE_KEY = "clipboard_pane_height_percent"
    }
}
