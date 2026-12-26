package tribixbite.cleverkeys

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The screens of `settingsTheme`, whose `fitsSystemWindows` pads the window for the system bars.
 *
 * Saga, API 34 (2026-12-25): Settings asked Compose for the same padding again. At rest Compose saw
 * none (the window had taken it), but the keyboard's inset animation is dispatched past that padding
 * with the bars still in it, and Compose kept them: the page sat one status bar lower for good.
 *
 * Run on API 34 and on 35 or later: whether the theme's padding still applies is the system's choice.
 * The page's end above the navigation bar: [SettingsLastRowInsetsTest].
 */
@RunWith(AndroidJUnit4::class)
class SettingsThemeInsetsInstrumentedTest {

    @get:Rule
    val showImeWithHardKeyboard = ShowImeWithHardKeyboardRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var device: UiDevice
    private var originalIme = ""

    @Before
    fun setUp() {
        device = UiDevice.getInstance(instrumentation)
        originalIme = ImeTestSupport.selectCleverKeys()
    }

    @After
    fun tearDown() = ImeTestSupport.restoreIme(originalIme)

    private fun within(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(100L)
        }
        return condition()
    }

    private fun insets(scenario: ActivityScenario<out Activity>, type: Int): Insets {
        var result = Insets.NONE
        scenario.onActivity { result = ViewCompat.getRootWindowInsets(it.window.decorView)!!.getInsets(type) }
        return result
    }

    private fun awaitKeyboard(scenario: ActivityScenario<out Activity>) {
        ImeTestSupport.awaitKeyboard(
            "the keyboard", 15_000L, ::within, { "ime=${insets(scenario, WindowInsetsCompat.Type.ime())}" },
        ) { insets(scenario, WindowInsetsCompat.Type.ime()).bottom > 0 }
        settle()
    }

    private fun closeKeyboard(scenario: ActivityScenario<out Activity>) {
        scenario.onActivity { activity ->
            activity.getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
        }
        assertTrue("the keyboard closes", within(5_000L) { insets(scenario, WindowInsetsCompat.Type.ime()).bottom == 0 })
        settle()
    }

    /** Past the end of the keyboard's inset animation, whose last frame is what stuck. */
    private fun settle() {
        Thread.sleep(1_200L)
        device.waitForIdle()
    }

    private fun boundsOf(textRes: Int): Rect {
        val text = context.getString(textRes)
        val found = device.wait(Until.findObject(By.text(text)), 5_000L)
        assertNotNull("'$text' on screen", found)
        return found!!.visibleBounds
    }

    /** Visits the nodes of the active window, when it is the app's: the screen, never the keyboard. */
    private fun forEachNodeOfTheScreen(visit: (AccessibilityNodeInfo) -> Unit) {
        fun walk(node: AccessibilityNodeInfo) {
            visit(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let(::walk)
        }
        instrumentation.uiAutomation.rootInActiveWindow?.takeIf { it.packageName == context.packageName }?.let(::walk)
    }

    /**
     * The field being typed in. Not `By.focused(true).pkg(...)`: the keyboard under test has the
     * screen's package, and a view of its window can be focused too (CI, 2026-12-25).
     */
    private fun focusedField(): Rect? {
        var bounds: Rect? = null
        forEachNodeOfTheScreen { if (it.isFocused && it.isEditable) bounds = Rect().also(it::getBoundsInScreen) }
        return bounds
    }

    /** Where each text of the app's window that appears once is on screen. */
    private fun texts(): Map<String, Rect> {
        val seen = mutableListOf<Pair<String, Rect>>()
        forEachNodeOfTheScreen { node ->
            val text = node.text
            if (!text.isNullOrBlank() && node.isVisibleToUser) seen += text.toString() to Rect().also(node::getBoundsInScreen)
        }
        return seen.groupBy({ it.first }, { it.second }).filterValues { it.size == 1 }.mapValues { it.value.single() }
    }

    @Test
    fun settingsStayClearOfTheBarsAndTheKeyboard() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            val before = boundsOf(R.string.settings_title)
            val statusBar = insets(scenario, WindowInsetsCompat.Type.statusBars()).top
            assertTrue("a status bar to keep clear of", statusBar > 0)
            assertTrue("the header $before is below the status bar ($statusBar)", before.top >= statusBar)

            device.findObject(By.text(context.getString(R.string.settings_search_hint))).click()
            awaitKeyboard(scenario)
            val keyboardTop = device.displayHeight - insets(scenario, WindowInsetsCompat.Type.ime()).bottom
            var field: Rect? = null
            assertTrue("the focused search field", within(5_000L) { focusedField().also { field = it } != null })
            assertTrue("the field $field is above the keyboard ($keyboardTop)", field!!.bottom <= keyboardTop)
            assertTrue("the field $field is below the status bar", field!!.top >= statusBar)

            closeKeyboard(scenario)
            assertEquals("the header after the keyboard opened and closed", before, boundsOf(R.string.settings_title))
        }
    }

    /**
     * Every other screen of the theme that stays open (BackupRestoreActivity acts and finishes):
     * opening and closing the keyboard moves nothing.
     */
    @Test
    fun noScreenOfTheThemeMovesWhenTheKeyboardOpensAndCloses() {
        val screens = listOf(
            GeometricSettingsActivity::class.java, CtcSettingsActivity::class.java,
            OpenSourceLicensesActivity::class.java, DictionaryManagerActivity::class.java,
            LayoutManagerActivity::class.java, ThemeSettingsActivity::class.java,
            ExtraKeysConfigActivity::class.java, ShortSwipeCustomizationActivity::class.java,
            ShortSwipeCalibrationActivity::class.java, SwipeDebugActivity::class.java,
        )
        val faults = mutableListOf<String>()
        for (screen in screens) {
            val name = screen.simpleName
            try {
                ActivityScenario.launch<Activity>(Intent(context, screen)).use { scenario ->
                    settle()
                    // A field of the test's own: most of these screens have none to open the keyboard from.
                    scenario.onActivity { activity ->
                        val field = EditText(activity)
                        activity.addContentView(field, FrameLayout.LayoutParams(200, 100))
                        field.requestFocus()
                    }
                    closeKeyboard(scenario) // where the screen opened it itself
                    val before = texts()
                    scenario.onActivity { activity ->
                        activity.getSystemService(InputMethodManager::class.java).showSoftInput(activity.currentFocus, 0)
                    }
                    awaitKeyboard(scenario)
                    closeKeyboard(scenario)
                    val after = texts()
                    val common = before.keys intersect after.keys
                    if (common.isEmpty()) faults += "$name: no text to compare"
                    val moved = common.filter { before[it]!!.top != after[it]!!.top }
                    if (moved.isNotEmpty()) faults += "$name: " + moved.take(3).joinToString { "'$it' ${before[it]} -> ${after[it]}" }
                }
            } catch (e: Throwable) {
                faults += "$name: ${e.message?.lineSequence()?.first()}"
            }
        }
        assertTrue(faults.joinToString("\n", "screens:\n"), faults.isEmpty())
    }
}
