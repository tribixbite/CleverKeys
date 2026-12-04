package tribixbite.cleverkeys

import android.app.Instrumentation
import android.content.Context
import android.content.IntentFilter
import android.os.SystemClock
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * UT-6 regression: tapping "Select Keyboard" on the FRE splash soft-reset a device.
 *
 * showInputMethodPicker() is a binder call into system_server; on some OEM ROMs it
 * crashes InputMethodManagerService when issued from an unfocused window or before
 * the IME is enabled. LauncherActivity.launchInputMethodPicker() therefore must
 * never issue the call in those states — it routes to the IME settings Activity
 * instead.
 *
 * The test leaves the device's IME state alone and pins the branch that state selects:
 * not enabled (or unfocused) → the IME settings intent, caught by a blocking
 * [Instrumentation.ActivityMonitor] so Settings never opens; enabled and focused → the
 * picker, observed as the activity losing window focus to the system dialog (dismissed with
 * Back). CI and the phones enable CleverKeys before a run, so there the picker branch runs;
 * the settings branch runs on an image where CleverKeys is installed but not enabled.
 */
@RunWith(AndroidJUnit4::class)
class LauncherSelectKeyboardSafetyTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<LauncherActivity>()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun selectKeyboard_tap_takesTheBranchTheGuardSelects() {
        // The launcher screen animates continuously (matrix background), so Compose
        // never reaches idle — idle-synced interaction throws ComposeNotIdleException.
        // Take manual clock control and advance past initial composition instead.
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.mainClock.advanceTimeBy(2_000)
        val activity = composeTestRule.activity
        val enabled = activity.isCleverKeysEnabledCompat()
        val focusedAtClick = activity.hasWindowFocus()
        // Blocking monitor: a matching startActivity is counted and NOT launched.
        val settingsMonitor = instrumentation.addMonitor(
            IntentFilter(Settings.ACTION_INPUT_METHOD_SETTINGS), null, true
        )
        try {
            // The card's own click action (the Card merges its text into one clickable node).
            // Invoked through semantics, not an injected touch: under the manual clock the
            // scroll and the touch position could disagree, and the touch then lands elsewhere.
            composeTestRule.onNodeWithText("Select Keyboard").performScrollTo()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeTestRule.mainClock.advanceTimeBy(500)
            if (!enabled || !focusedAtClick) {
                val deadline = SystemClock.uptimeMillis() + 5_000
                while (settingsMonitor.hits == 0 && SystemClock.uptimeMillis() < deadline) {
                    composeTestRule.mainClock.advanceTimeBy(100)
                    SystemClock.sleep(100)
                }
                assertEquals(
                    "enabled=$enabled focused=$focusedAtClick: IME settings must be opened instead of the picker",
                    1, settingsMonitor.hits
                )
            } else {
                // The picker is a system_server dialog: it takes window focus from the activity.
                val deadline = SystemClock.uptimeMillis() + 5_000
                while (activity.hasWindowFocus() && SystemClock.uptimeMillis() < deadline) {
                    composeTestRule.mainClock.advanceTimeBy(100)
                    SystemClock.sleep(100)
                }
                val pickerShown = !activity.hasWindowFocus()
                if (pickerShown) UiDevice.getInstance(instrumentation).pressBack()
                assertTrue("enabled and focused: the input method picker must be shown", pickerShown)
                assertEquals("the picker branch must not open IME settings", 0, settingsMonitor.hits)
            }
            assertFalse(activity.isDestroyed)
        } finally {
            instrumentation.removeMonitor(settingsMonitor)
        }
    }

    @Test
    // Name kept: the hash-pinned v1.0.4 row of docs/RELEASE_RECORD.md links to it (ReleaseRecordDriftTest).
    fun selectKeyboard_guard_checksEnabledStateBeforePicker() {
        val activity = composeTestRule.activity
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val actuallyEnabled = imm.enabledInputMethodList.any { it.packageName == activity.packageName }
        assertEquals("guard must match real IME enablement", actuallyEnabled, activity.isCleverKeysEnabledCompat())
    }
}
