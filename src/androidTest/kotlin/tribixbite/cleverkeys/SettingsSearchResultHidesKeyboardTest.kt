package tribixbite.cleverkeys

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Note10+ r33 (fixed in f9e3473d6): a Settings search result that lands on a row of the same page
 * ("reset all", "wiki", "Key Repeat Enabled") scrolled to the row while the search field kept its
 * focus and the soft keyboard stayed open over it; the row showed only after Back. The result's
 * click now clears the field's focus and hides the keyboard before it scrolls.
 *
 * The fix was pinned only by a source scan (SettingsSearchRowCoverageTest). Here: the real
 * activity, the real CleverKeys keyboard (set as the IME for the test and restored afterwards),
 * the search typed with key events ([SettingsSearchTest]'s method: Compose's field ignores
 * `setText`), an in-page result tapped; the keyboard must be hidden afterwards.
 */
@RunWith(AndroidJUnit4::class)
class SettingsSearchResultHidesKeyboardTest {

    @get:Rule
    val showImeWithHardKeyboard = ShowImeWithHardKeyboardRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var device: UiDevice
    private var originalIme = ""

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }

    private fun keyboardShown(): Boolean {
        var shown = false
        instrumentation.runOnMainSync { shown = CleverKeysService.getInstance()?.isInputViewShown == true }
        return shown
    }

    private fun within(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(100L)
        }
        return condition()
    }

    @Before
    fun setUp() {
        device = UiDevice.getInstance(instrumentation)
        originalIme = ImeTestSupport.selectCleverKeys()
        context.startActivity(
            Intent(context, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        device.wait(Until.hasObject(By.text("CleverKeys Settings")), 5_000L)
    }

    @After
    fun tearDown() {
        device.pressBack()
        device.pressBack()
        ImeTestSupport.restoreIme(originalIme)
    }

    @Test
    fun anInPageResultHidesTheKeyboardBeforeItLands() {
        // The hint is a resource ("Search settings…", with an ellipsis character): the old literal
        // "Search settings..." never matched and every run waited out its 5 s first lookup.
        val hint = context.getString(R.string.settings_search_hint)
        val searchField = device.wait(Until.findObject(By.text(hint)), 5_000L)
        assertNotNull("the Settings search field '$hint'", searchField)
        searchField!!.click()
        ImeTestSupport.awaitKeyboard(
            "the keyboard for the search field", 10_000L, ::within, { "shown=${keyboardShown()}" },
        ) { keyboardShown() }

        for (c in "key repeat") {
            if (c == ' ') device.pressKeyCode(KeyEvent.KEYCODE_SPACE)
            else device.pressKeyCode(KeyEvent.KEYCODE_A + (c - 'a'))
            Thread.sleep(30L)
        }
        val result = device.wait(Until.findObject(By.text("Key Repeat Enabled")), 5_000L)
        assertNotNull("the in-page result 'Key Repeat Enabled'", result)
        assertTrue("the keyboard is still up before the tap", keyboardShown())

        result!!.click()
        assertTrue(
            "after an in-page search result the keyboard is hidden (it stayed over the landing row, Note10+ r33)",
            within(5_000L) { !keyboardShown() },
        )
        // The landing row is on screen, not under the keyboard.
        assertNotNull(
            "the landing row is visible",
            device.wait(Until.findObject(By.textContains("Key Repeat")), 3_000L),
        )
    }
}
