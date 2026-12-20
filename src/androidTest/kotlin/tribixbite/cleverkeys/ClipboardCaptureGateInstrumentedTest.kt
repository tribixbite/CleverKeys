package tribixbite.cleverkeys

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * GH #211 device check: what Android's clipboard delivers to the SELECTED keyboard reaches
 * History once, and nothing reaches it with History off, for a sensitive clip, or while another
 * keyboard is selected.
 *
 * No activity of this app is in front during a copy. With one focused, Android would deliver
 * clip changes to this process because it has focus, whatever keyboard is selected, and the
 * default-IME gate that #211 changed (`ClipboardHistoryService.registerClipboardListener` →
 * `IMEStatusHelper.isDefaultIME`) would not be what is being tested. Here a copy reaches the
 * keyboard only as the default input method (API 29+), the way a copy made in another app does.
 *
 * Every negative case carries a positive control after it: an ordinary clip that must be recorded,
 * so a listener that was never registered cannot pass the test, and the negative clip is checked
 * again after the control was seen (it cannot just have been slow). Removes only its own rows.
 */
@RunWith(AndroidJUnit4::class)
class ClipboardCaptureGateInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    private val database get() = ClipboardDatabase.getInstance(context)
    private var originalIme = ""
    private val created = mutableListOf<String>()

    /** A unique clip text for this test, removed again in [tearDown]. */
    private fun text(tag: String): String =
        "ck gate $tag ${SystemClock.uptimeMillis()}".also { created += it }

    /** Rows of the History tab holding exactly [content]. */
    private fun rowsOf(content: String): Int = database.getActiveClipboardEntries().count { it.content == content }

    private fun within(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(50L)
        }
        return condition()
    }

    /** A copy made with no activity of this app in front (see the class comment). */
    private fun copy(content: String, sensitive: Boolean = false) {
        val clip = ClipData.newPlainText("ck-gate", content)
        if (sensitive) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        instrumentation.runOnMainSync { clipboard.setPrimaryClip(clip) }
    }

    /** Copies an ordinary clip and requires History to record it (the listener is live). */
    private fun assertControlRecorded(what: String) {
        val control = text("control")
        copy(control)
        assertTrue("$what: the ordinary control clip never reached History", within(5_000L) { rowsOf(control) == 1 })
    }

    private fun setHistoryEnabled(enabled: Boolean) {
        DirectBootAwarePreferences.get_shared_preferences(context).edit()
            .putBoolean("clipboard_history_enabled", enabled).commit()
    }

    @Before
    fun setUp() {
        // Before API 29 every registered listener receives every clip change: no gate to test.
        assumeTrue("the default-IME clipboard gate exists from API 29", Build.VERSION.SDK_INT >= 29)
        TestConfigHelper.ensureConfigInitialized(context)
        setHistoryEnabled(true)
        originalIme = ImeTestSupport.selectCleverKeys()
        // The system binds the selected keyboard at once; its onCreate registers the listener.
        assertTrue("CleverKeys' service never started", within(10_000L) { CleverKeysService.getInstance() != null })
        assertControlRecorded("setup")
    }

    @After
    fun tearDown() {
        setHistoryEnabled(true)
        ImeTestSupport.restoreIme(originalIme)
        val history = ClipboardHistoryService.get_service(context)
        instrumentation.runOnMainSync { created.forEach { history?.removeHistoryEntry(it) } }
    }

    @Test
    fun anOrdinaryCopyIsRecordedOnceAndAKeyboardShowDoesNotAddItAgain() {
        val clip = text("ordinary")
        copy(clip)
        assertTrue("the copy never reached History", within(5_000L) { rowsOf(clip) == 1 })
        // A keyboard show runs the catch-up read of the current clip (Saga report 2026-10-07):
        // a clip already observed must not be recorded a second time.
        val history = requireNotNull(ClipboardHistoryService.get_service(context))
        instrumentation.runOnMainSync { history.onKeyboardShown() }
        Thread.sleep(1_000L)
        assertEquals("one copy, one History row", 1, rowsOf(clip))
    }

    @Test
    fun nothingIsRecordedWithHistoryOff() {
        setHistoryEnabled(false)
        val clip = text("history-off")
        copy(clip)
        Thread.sleep(1_500L)
        assertEquals("History off recorded a copy", 0, rowsOf(clip))
        setHistoryEnabled(true)
        assertControlRecorded("after History was turned back on")
        assertEquals("the copy made with History off appeared later", 0, rowsOf(clip))
    }

    @Test
    fun aSensitiveClipIsNotRecorded() {
        // ClipDescription extras (IS_SENSITIVE) exist from API 33.
        assumeTrue("IS_SENSITIVE needs API 33", Build.VERSION.SDK_INT >= 33)
        val clip = text("sensitive")
        copy(clip, sensitive = true)
        Thread.sleep(1_500L)
        assertEquals("a clip marked IS_SENSITIVE was recorded", 0, rowsOf(clip))
        assertControlRecorded("after the sensitive clip")
        assertEquals("the sensitive clip appeared later", 0, rowsOf(clip))
    }

    @Test
    fun nothingIsRecordedWhileAnotherKeyboardIsSelected() {
        val component = ImeTestSupport.component
        val other = ImeTestSupport.shell("ime list -s").lines().map { it.trim() }
            .firstOrNull { it.isNotEmpty() && it != component }
        assumeTrue("no other enabled keyboard to select", other != null)
        val out = ImeTestSupport.shell("ime set $other")
        assertTrue("ime set $other did not select it: '$out'", "selected" in out)
        assertTrue(
            "the other keyboard did not stay selected",
            within(3_000L) { ImeTestSupport.defaultIme() == other },
        )
        val clip = text("other-keyboard")
        copy(clip)
        Thread.sleep(1_500L)
        assertEquals("a copy made while $other was selected reached CleverKeys' History", 0, rowsOf(clip))
        // Selecting CleverKeys again may record that clip through the registration catch-up
        // (designed: a copy made while no listener was registered is not lost); only the time
        // while the other keyboard was selected is under test here.
    }
}
