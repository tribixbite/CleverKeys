package tribixbite.cleverkeys

import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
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
 * The service half of `bf5d090b4` (Note10+ r18, 2026-11-26: an "Added “X” to dictionary"
 * confirmation stayed on the bar about three minutes). The bar refuses `clearSuggestions` while a
 * message shows, so the keyboard drops a live message itself: when it hides
 * (`onFinishInputView`) and when it is shown for a new field (`onStartInputView`, not a restart).
 * [SuggestionBarMessageTeardownTest] and `SuggestionBarMessageTeardownJvmTest` cover the bar's own
 * half; until 2026-12-05 these two service calls were pinned only by a source scan
 * (`CoreImeHygieneDriftTest`).
 *
 * Real IME, real field ([ImeFieldTestActivity] plus a second field added here). A field change
 * while shown runs `onFinishInputView` first (InputMethodService.doFinishInput), so each case
 * reaches exactly one of the two calls: the hide reaches `onFinishInputView`; a message put on the
 * bar while the keyboard is hidden reaches only `onStartInputView` when the keyboard comes back
 * for another field. Leaves no trace: the IME and `show_ime_with_hard_keyboard` are restored.
 */
@RunWith(AndroidJUnit4::class)
class BarMessageServiceTeardownInstrumentedTest {

    @get:Rule
    val showImeWithHardKeyboard = ShowImeWithHardKeyboardRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var originalIme = ""

    @Before
    fun setUp() {
        originalIme = ImeTestSupport.selectCleverKeys()
    }

    @After
    fun tearDown() {
        ImeTestSupport.restoreIme(originalIme)
    }

    private fun service(): CleverKeysService? = CleverKeysService.getInstance()

    /** Polls [condition] on the main thread every 50 ms; false at the deadline. */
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

    /** The bar the service writes to (`_suggestionBar`). */
    private fun serviceBar(svc: CleverKeysService): SuggestionBar? =
        CleverKeysService::class.java.getDeclaredField("_suggestionBar")
            .apply { isAccessible = true }.get(svc) as SuggestionBar?

    private fun barsIn(view: View, out: MutableList<SuggestionBar>) {
        if (view is SuggestionBar) out.add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) barsIn(view.getChildAt(i), out)
    }

    /** The service's bar and every bar in the IME window: what the user can see now or at the next show. */
    private fun allBars(): List<SuggestionBar> {
        val svc = service() ?: return emptyList()
        val found = mutableListOf<SuggestionBar>()
        serviceBar(svc)?.let(found::add)
        svc.window?.window?.decorView?.let { barsIn(it, found) }
        return found.distinct()
    }

    /** The probe's message view is among [bar]'s children (another message would not count). */
    private fun showsProbe(bar: SuggestionBar): Boolean =
        (0 until bar.childCount).any { (bar.getChildAt(it) as? TextView)?.text?.contains(PROBE_WORD) == true }

    private fun probeGone(): Boolean = allBars().none(::showsProbe)

    private fun state(): String {
        var s = ""
        instrumentation.runOnMainSync {
            val svc = service()
            s = "shown=${svc?.isInputViewShown} field=${svc?.currentInputEditorInfo?.fieldId} " +
                "bars=${allBars().map { "message=${it.isShowingMessage()} children=${it.childCount}" }}"
        }
        return s
    }

    private fun awaitShown(what: String, fieldId: Int? = null) =
        ImeTestSupport.awaitKeyboard(what, 15_000L, ::within, ::state) {
            val svc = service()
            svc?.isInputViewShown == true && (fieldId == null || svc.currentInputEditorInfo?.fieldId == fieldId)
        }

    private fun hideKeyboard() {
        instrumentation.runOnMainSync { service()!!.requestHideSelf(0) }
        assertTrue("the keyboard hides: ${state()}", within(15_000L) { service()?.isInputViewShown == false })
    }

    /** Puts [PROBE] on the service's bar for a minute, as a dictionary confirmation does. */
    private fun showProbe() {
        instrumentation.runOnMainSync {
            val bar = requireNotNull(serviceBar(requireNotNull(service()))) { "no suggestion bar" }
            bar.showTemporaryMessage(PROBE, MESSAGE_MS, clearAfter = true)
        }
        assertTrue("the probe message is on the bar: ${state()}", within(2_000L) { !probeGone() })
    }

    /** [ImeFieldTestActivity] with a second field below its own; returns the second field's id. */
    private fun addSecondField(scenario: ActivityScenario<ImeFieldTestActivity>): Int {
        var id = View.NO_ID
        scenario.onActivity { activity ->
            val first = activity.field
            (first.parent as ViewGroup).removeView(first)
            val second = EditText(activity).apply {
                this.id = View.generateViewId()
                inputType = InputType.TYPE_CLASS_TEXT
            }
            activity.setContentView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(first)
                addView(second)
            })
            first.requestFocus()
            // The window kept its focus, so its always-visible soft input state asks nothing now:
            // the field asks for the keyboard itself (emulator.wtf run 7f693b52, 2026-12-05).
            first.post { activity.getSystemService(InputMethodManager::class.java).showSoftInput(first, 0) }
            id = second.id
        }
        return id
    }

    @Test
    fun aMessageOnTheBarLeavesWhenTheKeyboardHides() {
        ActivityScenario.launch(ImeFieldTestActivity::class.java).use {
            awaitShown("the keyboard in the field")
            showProbe()
            hideKeyboard()
            assertTrue(
                "a hide (onFinishInputView) drops the live message; it must not wait out its $MESSAGE_MS ms: ${state()}",
                within(2_000L, ::probeGone),
            )
        }
    }

    @Test
    fun aMessageLeftWhileHiddenIsGoneWhenTheKeyboardShowsForAnotherField() {
        ActivityScenario.launch(ImeFieldTestActivity::class.java).use { scenario ->
            val secondId = addSecondField(scenario)
            awaitShown("the keyboard in the first field")
            hideKeyboard()
            // Hidden: onFinishInputView has run, so only the next field's onStartInputView can drop it.
            showProbe()
            scenario.onActivity { activity -> activity.findViewById<EditText>(secondId).requestFocus() }
            // The input start for the focused field comes first (asynchronously); a show request
            // for a view the input method manager does not serve yet is dropped (CI run
            // 47566754382: the keyboard never came back).
            assertTrue(
                "input started for the second field while hidden: ${state()}",
                within(10_000L) { service()?.currentInputEditorInfo?.fieldId == secondId },
            )
            scenario.onActivity { activity ->
                activity.getSystemService(InputMethodManager::class.java)
                    .showSoftInput(activity.findViewById(secondId), 0)
            }
            awaitShown("the keyboard in the second field", secondId)
            assertTrue(
                "the keyboard shown for a new field (onStartInputView) drops the old field's message: ${state()}",
                within(2_000L, ::probeGone),
            )
        }
    }

    private companion object {
        const val PROBE_WORD = "zqxprobe"
        const val PROBE = "Added “$PROBE_WORD” to dictionary"
        /** Long enough that only the keyboard's own teardown can end it within the test. */
        const val MESSAGE_MS = 60_000L
    }
}
