package tribixbite.cleverkeys

import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.autocorrect.AutocorrectMemo

/**
 * N-f (Note10+ r41, 2026-11-30): [SuggestionHandler.reconcileTypedWordWithEditor], which the
 * service runs on a show request with no new input start. After the N1 blur the keyboard held
 * `Xyz` as the word in progress while the Chrome field stayed empty; a tap brought the page back
 * with only a show request, and the next letter predicted `xyzq` and went in lowercase.
 *
 * Harness: a real [SuggestionHandler] (Objenesis, like [SuggestionHandlerOwnedCallbackTest]) with
 * the real [PredictionContextTracker] and an InputConnection double answering reads from a buffer.
 */
class SuggestionHandlerTypedWordReconcileTest {
    private val objenesis = ObjenesisStd()
    private lateinit var tracker: PredictionContextTracker
    private lateinit var bar: SuggestionBar
    private lateinit var info: EditorInfo
    private lateinit var handler: SuggestionHandler

    /** The editor's text before the caret; null models a read the connection did not answer. */
    private var before: String? = ""
    private var reads = 0
    private lateinit var ic: InputConnection

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        val config = mockk<Config>(relaxed = true)
        every { config.snapshot } returns testConfigSnapshot()
        tracker = PredictionContextTracker()
        bar = mockk(relaxed = true)
        info = objenesis.newInstance(EditorInfo::class.java).apply {
            packageName = "com.android.chrome"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        ic = mockk(relaxed = true)
        every { ic.getTextBeforeCursor(any(), any()) } answers {
            reads++
            before?.let { it.substring(maxOf(0, it.length - firstArg<Int>())) }
        }
        handler = objenesis.newInstance(SuggestionHandler::class.java).apply {
            setField("contextTracker", tracker)
            setField("predictionCoordinator", mockk<PredictionCoordinator>(relaxed = true))
            setField("suggestionBar", bar)
            setField("autocorrectMemo", AutocorrectMemo())
            setField("config", config)
            setField("contractionManager", mockk<ContractionManager>(relaxed = true))
            setField("keyeventhandler", mockk<KeyEventHandler>(relaxed = true))
            setField("predictionTasks", mockk<PredictionTaskRunner>(relaxed = true))
        }
    }

    @After
    fun teardown() { unmockkAll() }

    private fun Any.setField(name: String, value: Any?) {
        var type: Class<*>? = javaClass
        while (type != null) {
            runCatching { type!!.getDeclaredField(name) }.getOrNull()?.let {
                it.isAccessible = true; it.set(this, value); return
            }
            type = type.superclass
        }
        error("no field $name")
    }

    @Test
    fun aWordTheBlurredPageDroppedIsForgotten() {
        tracker.appendToCurrentWord("Xyz")
        before = "" // the field stayed empty
        assertThat(handler.reconcileTypedWordWithEditor(ic, info)).isTrue()
        assertThat(tracker.getCurrentWord()).isEmpty()
        verify { bar.clearSuggestions() }
    }

    @Test
    fun aWordTheEditorHoldsIsKept() {
        tracker.appendToCurrentWord("wor")
        before = "hello wor"
        assertThat(handler.reconcileTypedWordWithEditor(ic, info)).isFalse()
        assertThat(tracker.getCurrentWord()).isEqualTo("wor")
        verify(exactly = 0) { bar.clearSuggestions() }
    }

    @Test
    fun anUnansweredReadKeepsTheWord() {
        tracker.appendToCurrentWord("Xyz")
        before = null
        assertThat(handler.reconcileTypedWordWithEditor(ic, info)).isFalse()
        assertThat(tracker.getCurrentWord()).isEqualTo("Xyz")
    }

    @Test
    fun noWordReadsNothing() {
        assertThat(handler.reconcileTypedWordWithEditor(ic, info)).isFalse()
        assertThat(reads).isEqualTo(0)
    }

    @Test
    fun aTerminalKeepsItsKeystrokeTrackedWord() {
        // A terminal reads "" whatever was typed (PredictionContextTracker.synchronizeWithCursor).
        info.packageName = "com.termux"
        tracker.appendToCurrentWord("ls")
        before = ""
        assertThat(handler.reconcileTypedWordWithEditor(ic, info)).isFalse()
        assertThat(tracker.getCurrentWord()).isEqualTo("ls")
        assertThat(reads).isEqualTo(0)
    }
}
