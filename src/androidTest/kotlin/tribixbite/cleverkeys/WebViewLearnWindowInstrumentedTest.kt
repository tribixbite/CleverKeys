package tribixbite.cleverkeys

import android.content.Intent
import android.os.Build
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.WebViewTextareaTestActivity.Companion.TEXTAREA_A
import tribixbite.cleverkeys.WebViewTextareaTestActivity.Companion.TEXTAREA_B

/**
 * The learn window in a real WebView with two textareas, through the real keyboard service
 * (test-gap audit 2026-11-28, item 11). WebView textareas all report the same package, field id
 * and input type, so the keyboard must tell them apart by their text (the mock harness models
 * this with `chromeField()`; Note10+ r21/r22 found cross-field pairs on devices).
 *
 *  1. `red fix ` in textarea a, a tap on textarea b, `toy box `: no `fix → toy`, while
 *     `red → fix` and `toy → box` are learned (positive controls, final Fable audit M4).
 *  2. `blue car ` in textarea a, the page clears it from JavaScript, `now here `: no `car → now`
 *     and no `blue → now` (the cleared words' learn window is closed), while `blue → car` and
 *     `now → here` are learned.
 *
 * The page runs in its own process (`:webviewtest`), as any app the keyboard types into does; in
 * the keyboard's process each InputConnection call into the WebView timed out (2 s, 27–57 per run)
 * and no word was assembled (Note10+ and Saga, 2026-11-28). So the test reaches the page only from
 * outside it: an Intent launches it, UiAutomator taps the textareas and reads their text (each is
 * an accessibility node whose view id is its HTML id), and a broadcast makes the page clear a
 * textarea from JavaScript. The keyboard service and the learned stores are in this process (the
 * app's main one) and are read directly ([RealServiceLearning]), which also restores the keyboard
 * and learning preferences.
 */
@RunWith(AndroidJUnit4::class)
class WebViewLearnWindowInstrumentedTest {

    private companion object {
        const val TAG = "WebViewLearnTest"
    }

    /** The page's aria-label for each textarea id (WebViewTextareaTestActivity's HTML). */
    private val ARIA_LABEL = mapOf(TEXTAREA_A to "textarea a", TEXTAREA_B to "textarea b")


    @get:Rule
    val showImeWithHardKeyboard = ShowImeWithHardKeyboardRule()

    private val live = RealServiceLearning()
    private val device: UiDevice = UiDevice.getInstance(live.instrumentation)

    @Before
    fun setUp() = live.setUp()

    @After
    fun tearDown() {
        try {
            closePage()
        } finally {
            live.tearDown()
        }
    }

    /** Sends [action] to the page's process (its receiver is not exported: this app's uid only). */
    private fun sendToPage(action: String, configure: Intent.() -> Unit = {}) {
        live.context.sendBroadcast(Intent(action).setPackage(live.context.packageName).apply(configure))
    }

    /**
     * Textarea [id]'s accessibility node, or null while the page has not built it. Found afresh
     * on each call: WebView replaces its nodes as the page changes.
     */
    private fun textarea(id: String): UiObject2? =
        device.findObject(By.res(id))
            // WebView 124 (GitHub's API 35 image, runs 47227810960 and 47233425975) did not report
            // the HTML id as the node's view id: neither textarea was found in 45 s although the
            // page had loaded and had focus. 113 (API 34) and 133 (API 36) do. The page also gives
            // each textarea an aria-label, which WebView reports as the content description.
            ?: device.findObject(By.desc(ARIA_LABEL.getValue(id)))
            // WebView 124 exposes neither (run 47238994109: two EditText nodes, res=null
            // desc=null). The page is fixed, so screen order names them: A above B. Only when
            // the page shows exactly its two fields, so a stray field cannot be taken for one.
            ?: byScreenOrder(id)

    /** Textarea [id] as the first (A) or second (B) of exactly two EditText nodes, top to bottom. */
    private fun byScreenOrder(id: String): UiObject2? = try {
        val fields = device.findObjects(By.clazz("android.widget.EditText")).sortedBy { it.visibleBounds.top }
        if (fields.size == 2) fields[if (id == TEXTAREA_A) 0 else 1] else null
    } catch (_: StaleObjectException) {
        null
    }

    /** Reads [read] from textarea [id]'s node; null while it is absent or was just replaced. */
    private fun <T> readTextarea(id: String, read: (UiObject2) -> T): T? = try {
        textarea(id)?.let(read)
    } catch (_: StaleObjectException) {
        null
    }

    /** Textarea [id]'s text as its node reports it; "" for an empty one. */
    private fun textOf(id: String): String? = readTextarea(id) { it.text ?: "" }

    /** Launches the page in its own process and waits until both textareas are on screen. */
    private fun openPage() {
        // In touch mode, as a phone is after a touch. Outside it (where key events leave a device
        // until its next touch) the WebView takes the window's initial focus and focuses the
        // page's first field itself (AwContents.requestFocus → focusFirstNode), so textarea a can
        // be focused, and the keyboard bound to it, before any tap. The tests are about a person
        // tapping into the page; on CI that other start failed 1 run in 3 (runs 47456408200,
        // 47478700494; reproduced by run 47483808161). tapInto() copes with it as well.
        live.instrumentation.setInTouchMode(true)
        live.context.startActivity(
            Intent(live.context, WebViewTextareaTestActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        // A precondition, not the behaviour under test: WebView's first page in a freshly started
        // `:webviewtest` process (data cleared before every test) can take over 15 s on a CI
        // emulator (GitHub API 35, run 47227810960: both tests timed out here with the activity
        // focused and the keyboard bound).
        try {
            live.waitFor("the page's two textareas on screen", timeoutMs = 45_000L) {
                textarea(TEXTAREA_A) != null && textarea(TEXTAREA_B) != null
            }
        } catch (e: AssertionError) {
            // Say what the page did expose, so the next red run names the cause.
            val fields = device.findObjects(By.clazz("android.widget.EditText"))
                .map { runCatching { "res=${it.resourceName} desc=${it.contentDescription} text=${it.text}" }.getOrDefault("stale") }
            throw AssertionError("${e.message} [EditText nodes: $fields]", e)
        }
    }

    /** Finishes the page (if it is open) and waits for it to leave the screen. */
    private fun closePage() {
        if (textarea(TEXTAREA_A) == null) return
        sendToPage(WebViewTextareaTestActivity.ACTION_FINISH)
        live.waitFor("the page closed") { textarea(TEXTAREA_A) == null }
    }

    /** The keyboard's current EditorInfo (Chrome's input restart for a new textarea replaces it). */
    private fun editorInfo(): EditorInfo? = live.onMain { live.service()?.currentInputEditorInfo }

    /**
     * Taps textarea [id] and waits until the keyboard is bound to it: the node is focused, the
     * keyboard is shown, its input is this textarea's and its connection reads this textarea's
     * text (the tap lands below the text, so the caret is at its end). Conditions, not a settle
     * time (final Fable audit M4).
     *
     * "Its input is this textarea's": when the tap moves the focus, Chrome restarts the input and
     * the keyboard gets a new EditorInfo. A tap on the textarea that already has the focus moves
     * nothing, so Chrome only shows the keyboard and its EditorInfo stays the one it got when the
     * textarea took the focus; then that EditorInfo is accepted. Either way it must be a text
     * field's (not TYPE_NULL: the launcher's or the page's before a field has the focus).
     */
    private fun tapInto(id: String) {
        val infoBefore = editorInfo()
        val focusedBefore = readTextarea(id) { it.isFocused } == true
        val tapped = readTextarea(id) { it.click(); true } == true
        if (!tapped) throw AssertionError("textarea $id not on screen to tap")
        Log.i(TAG, "tapInto($id): tapped; focused before: $focusedBefore; EditorInfo before: ${infoBefore?.let { describe(it) } ?: "none"}")
        var last: Binding? = null
        live.waitFor("textarea $id focused with the keyboard bound to it", 15_000L, { "last $last" }) {
            val now = binding(id, infoBefore, focusedBefore)
            // Each change is logged, so a red run's logcat shows which clause never held, and when.
            if (now != last) Log.i(TAG, "tapInto($id): $now")
            last = now
            now.bound
        }
        // Words typed before the dictionary loads are not learned ([RealServiceLearning.awaitPredictorReady]).
        live.awaitPredictorReady()
    }

    /**
     * One reading of every clause [tapInto] waits for, plus which textarea the page reports
     * focused and the keyboard's EditorInfo, so a timeout names the clause that never held.
     */
    private data class Binding(
        val nodeFocused: Boolean?,
        val focusedA: Boolean?,
        val focusedB: Boolean?,
        val shown: Boolean,
        val fieldEditorInfo: Boolean,
        val editor: String,
        val nodeText: String?,
        val editorText: String,
    ) {
        val bound: Boolean
            get() = nodeFocused == true && shown && fieldEditorInfo && nodeText != null && editorText == nodeText
    }

    /** One [Binding] reading; [focusedBefore]: textarea [id] had the focus before the tap. */
    private fun binding(id: String, infoBefore: EditorInfo?, focusedBefore: Boolean): Binding {
        val info = editorInfo()
        return Binding(
            nodeFocused = readTextarea(id) { it.isFocused },
            focusedA = readTextarea(TEXTAREA_A) { it.isFocused },
            focusedB = readTextarea(TEXTAREA_B) { it.isFocused },
            shown = live.shown(),
            fieldEditorInfo = info != null && info.inputType != InputType.TYPE_NULL &&
                (info !== infoBefore || focusedBefore),
            editor = info?.let { describe(it) } ?: "none",
            nodeText = textOf(id),
            editorText = live.editorText(),
        )
    }

    /** The EditorInfo fields that tell two WebView fields' input sessions apart. */
    private fun describe(info: EditorInfo): String {
        val toolType = if (Build.VERSION.SDK_INT >= 34) " tool=${info.initialToolType}" else ""
        return "type=0x${Integer.toHexString(info.inputType)} sel=${info.initialSelStart}..${info.initialSelEnd}$toolType " +
            "id=${System.identityHashCode(info).toString(16)}"
    }

    // TODO(webview-learn): TEMPORARY repeat for CI flake diagnosis; remove before merge.
    @Test
    fun aTextareaClearedRepeat1() = aTextareaClearedFromJavaScriptClosesTheLearnWindow()

    // TODO(webview-learn): TEMPORARY repeat for CI flake diagnosis; remove before merge.
    @Test
    fun aTextareaClearedRepeat2() = aTextareaClearedFromJavaScriptClosesTheLearnWindow()

    // TODO(webview-learn): TEMPORARY repeat for CI flake diagnosis; remove before merge.
    @Test
    fun aTextareaClearedRepeat3() = aTextareaClearedFromJavaScriptClosesTheLearnWindow()

    // TODO(webview-learn): TEMPORARY repeat for CI flake diagnosis; remove before merge.
    @Test
    fun aTextareaClearedRepeat4() = aTextareaClearedFromJavaScriptClosesTheLearnWindow()

    // TODO(webview-learn): TEMPORARY repeat for CI flake diagnosis; remove before merge.
    @Test
    fun aTextareaClearedRepeat5() = aTextareaClearedFromJavaScriptClosesTheLearnWindow()

    @Test
    fun switchingTextareasFormsNoCrossPair() {
        openPage()
        tapInto(TEXTAREA_A)
        // Baselines once the keyboard service exists (M4: read before, they had no service).
        val baseline = live.bigram("fix", "toy")
        val sameFieldBaseline = live.bigram("red", "fix")
        val controlBaseline = live.bigram("toy", "box")
        live.type("red fix ")
        // Positive control in a (M4): a pair in one textarea IS learned, so the cross-field
        // check below cannot pass with learning off.
        live.waitForBigram("red", "fix", sameFieldBaseline + 1, " in a")
        tapInto(TEXTAREA_B)
        live.type("toy box ")
        // And in b: `toy → box` is learned at `box`'s commit, after `toy`'s (the one that
        // would pair it with a's `fix`), so once it is there that pair has been decided.
        live.waitForBigram("toy", "box", controlBaseline + 1, " in b")

        assertEquals("no fix → toy across two textareas", baseline, live.bigram("fix", "toy"))
    }

    @Test
    fun aTextareaClearedFromJavaScriptClosesTheLearnWindow() {
        openPage()
        tapInto(TEXTAREA_A)
        val baselines = listOf("blue", "car").associateWith { live.bigram(it, "now") }
        val sameFieldBaseline = live.bigram("blue", "car")
        val controlBaseline = live.bigram("now", "here")
        live.type("blue car ")
        // Positive control before the clear (M4): this textarea learns.
        live.waitForBigram("blue", "car", sameFieldBaseline + 1)
        sendToPage(WebViewTextareaTestActivity.ACTION_CLEAR) {
            putExtra(WebViewTextareaTestActivity.EXTRA_TEXTAREA_ID, TEXTAREA_A)
        }
        // Empty on the page and through the keyboard's connection, with the textarea still focused.
        live.waitFor("textarea a cleared by the page") {
            textOf(TEXTAREA_A) == "" && readTextarea(TEXTAREA_A) { it.isFocused } == true &&
                live.editorText().isEmpty()
        }
        live.type("now here ")
        // And after it: `now → here` is learned at `here`'s commit, after `now`'s (the one
        // that would pair `now` with a cleared word), so those pairs have been decided.
        live.waitForBigram("now", "here", controlBaseline + 1)

        for ((word, baseline) in baselines) {
            assertEquals("no $word → now after the page cleared the textarea", baseline, live.bigram(word, "now"))
        }
    }
}
