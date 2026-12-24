package tribixbite.cleverkeys

import android.content.Context
import android.content.res.Resources
import android.graphics.PointF
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.swipe.CtcAdapterHarness
import tribixbite.cleverkeys.swipe.CtcAdapterHarness.Companion.setField
import tribixbite.cleverkeys.swipe.CtcEngineAdapter
import tribixbite.cleverkeys.swipe.GeometricEngineAdapter
import java.io.File
import java.nio.file.Files

/**
 * Swipe-result order and loss in [InputCoordinator] (robustness audit 2026-12-10):
 *
 * - **F11.** Two quick swipes with a slow first decode: the first word used to be dropped,
 *   because every engine callback dropped a result that was no longer the newest swipe's. The
 *   requirement (review 2026-11-14 M16) was ORDER, not loss: both words now commit, in the order
 *   they were swiped, whichever decode finishes first.
 * - **F10.** In a password field with "Swipe on Password Fields" off, a swipe that reaches the
 *   coordinator is not decoded at all: it types its first letter (through the same result
 *   pipeline, whose password guard types only that letter).
 * - **F8.** The coordinator no longer re-reads the live `swipe_typing_enabled` at the swipe's
 *   end; the touch layer's verdict, under the snapshot the gesture captured, stands.
 *
 * Mock tier, the [InputCoordinatorCtcFallthroughTest] harness: the real coordinator and router,
 * a CTC adapter spy whose decode is recorded, and a recording result delegate.
 */
class InputCoordinatorSwipeOrderTest {

    private lateinit var filesDir: File
    private lateinit var config: Config
    private lateinit var coordinator: InputCoordinator
    private lateinit var ctc: CtcEngineAdapter
    private lateinit var delegate: SuggestionHandler
    private val resources = mockk<Resources>(relaxed = true)
    private val ic = mockk<InputConnection>(relaxed = true)

    /** The onResult callback of each CTC decode, in dispatch order. */
    private val pending = ArrayList<(PredictionResult) -> Unit>()
    /** The prediction lists the coordinator handed to the result pipeline, in order. */
    private val committed = ArrayList<List<String>>()
    /** The active layout's language, which the dictionary manager reports. */
    private var dictionaryLanguage = "en"
    /** The ML capture's registered keys the coordinator offered at each commit, in order. */
    private val capturedKeys = ArrayList<List<String>?>()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        config = mockk(relaxed = true)
        config.swipe_typing_enabled = true
        config.swipe_engine_mode = "ctc"
        config.active_secondary_language = null
        config.primary_language = "en"
        config.swipe_on_password_fields = false
        mockkObject(Config.Companion)
        every { Config.globalConfig() } returns config
        every { Config.globalConfigOrNull() } returns config

        val view = mockk<Keyboard2View>(relaxed = true)
        val latin = mockk<KeyboardData>(relaxed = true)
        every { latin.script } returns "latin"
        every { latin.name } returns "latn_qwerty_us"
        every { view.getKeyboard() } returns latin
        every { view.geometryParams() } returns mockk(relaxed = true)
        every { view.width } returns 1000
        every { view.height } returns 300
        mockkObject(KeyboardGeometry)
        every { KeyboardGeometry.computeKeyRects(any<KeyboardData>(), any()) } returns emptyList()

        filesDir = Files.createTempDirectory("ck-swipe-order").toFile()
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns filesDir
        ctc = spyk(CtcAdapterHarness(context).adapter())
        every { ctc.supportsLayout(any(), any(), any(), any(), any()) } returns true
        every { ctc.hasLexiconSource(any()) } returns true
        every { ctc.isModelPermanentlyUnavailable(any()) } returns false
        every { ctc.decodeAsync(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            pending += arg<(PredictionResult) -> Unit>(9)
        }

        val dictionaries = mockk<DictionaryManager>(relaxed = true)
        every { dictionaries.getCurrentLanguage() } answers { dictionaryLanguage }
        val predictions = mockk<PredictionCoordinator>(relaxed = true)
        every { predictions.getDictionaryManager() } returns dictionaries

        delegate = mockk(relaxed = true)
        every {
            delegate.handleSwipePredictionResults(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } answers {
            committed += firstArg<List<String>?>().orEmpty()
            capturedKeys += coordinator.getCurrentSwipeData()?.getRegisteredKeys()
        }

        coordinator = ObjenesisStd().newInstance(InputCoordinator::class.java)
        coordinator.setField("config", config)
        coordinator.setField("contextTracker", PredictionContextTracker())
        coordinator.setField("predictionCoordinator", predictions)
        coordinator.setField("keyboardViewProvider", { view })
        coordinator.setField("ctcAdapter", ctc)
        coordinator.setField("geometricAdapter", mockk<GeometricEngineAdapter>(relaxed = true))
        coordinator.setField("swipeResultDelegate", delegate)
    }

    @After
    fun tearDown() {
        filesDir.deleteRecursively()
        unmockkAll()
    }

    private val path = listOf(PointF(50f, 100f), PointF(140f, 100f), PointF(240f, 100f))
    private val times = listOf(0L, 80L, 160L)

    private fun letterKey(c: Char): KeyboardData.Key = KeyboardData.Key.EMPTY.withKeyValue(0, KeyValue.makeCharKey(c))

    private fun textField(variation: Int = InputType.TYPE_TEXT_VARIATION_NORMAL): EditorInfo =
        ObjenesisStd().newInstance(EditorInfo::class.java).apply {
            packageName = "com.example.app"
            inputType = InputType.TYPE_CLASS_TEXT or variation
        }

    private fun swipe(
        editor: EditorInfo = textField(),
        keys: List<KeyboardData.Key> = listOf(letterKey('w'), letterKey('e')),
        control: InputCoordinator.SwipeCommitControl? = null,
    ) =
        coordinator.handleSwipeTyping(
            swipedKeys = keys, swipePath = path, timestamps = times,
            ic = ic, editorInfo = editor, resources = resources, control = control,
        )

    private fun result(word: String) = PredictionResult(listOf(word), listOf(100))

    /** F11: the first decode finishes after the second swipe started; both words commit, in order. */
    @Test
    fun aSlowFirstDecode_isCommittedBeforeTheSecondSwipesWord() {
        swipe(); swipe()
        assertWithMessage("both swipes dispatched a decode").that(pending).hasSize(2)
        pending[0](result("one"))
        pending[1](result("two"))
        assertWithMessage("words committed").that(committed).containsExactly(listOf("one"), listOf("two")).inOrder()
    }

    /** F11: the second decode finishes FIRST; its word waits for the first word. */
    @Test
    fun aFasterSecondDecode_waitsForTheFirst() {
        swipe(); swipe()
        pending[1](result("two"))
        assertWithMessage("the second word must wait for the first").that(committed).isEmpty()
        pending[0](result("one"))
        assertWithMessage("words committed").that(committed).containsExactly(listOf("one"), listOf("two")).inOrder()
    }

    /** F11: a first swipe that ends with nothing to commit does not hold the second back. */
    @Test
    fun anEmptyFirstDecode_releasesTheSecondWord() {
        swipe(); swipe()
        pending[1](result("two"))
        pending[0](PredictionResult(emptyList(), emptyList()))
        assertWithMessage("the second word commits once the first resolved")
            .that(committed.last()).isEqualTo(listOf("two"))
    }

    /**
     * Change audit 2026-12-18, finding 7: with two swipes queued, the first word is stored with
     * ITS trace. The capture used to be a field written at dispatch, so the first commit read
     * the second swipe's trace.
     */
    @Test
    fun queuedSwipes_eachCommitCarriesItsOwnTrace() {
        swipe(keys = listOf(letterKey('w'), letterKey('e')))
        swipe(keys = listOf(letterKey('t'), letterKey('o')))
        pending[0](result("we"))
        pending[1](result("to"))
        assertWithMessage("the registered keys of the capture offered with each word")
            .that(capturedKeys).containsExactly(listOf("w", "e"), listOf("t", "o")).inOrder()
    }

    /**
     * Change audit 2026-12-18, finding 9: a swipe the commit order abandoned as stale (another
     * swipe claimed after 10 s) still acknowledges its control when its decode answers late, or
     * a continuous phrase waiting on it stalls.
     */
    @Test
    fun aStaleAbandonedSwipe_stillCompletesItsControlWhenItsDecodeAnswers() {
        var clock = 0L
        coordinator.setField("_commitOrder", SwipeCommitOrder(nowMs = { clock }))
        val completions = ArrayList<String?>()
        val control = InputCoordinator.SwipeCommitControl(isCurrent = { true }, complete = { completions += it })
        swipe(control = control)
        clock += SwipeCommitOrder.DEFAULT_STALE_AFTER_MS + 1_000L
        swipe()
        pending[1](result("two"))
        assertWithMessage("the second word does not wait for the stale first swipe")
            .that(committed).containsExactly(listOf("two"))
        assertWithMessage("not yet acknowledged: its decode has not answered").that(completions).isEmpty()

        pending[0](result("one"))
        assertWithMessage("the late first word is not committed").that(committed).containsExactly(listOf("two"))
        assertWithMessage("the stale swipe's control is acknowledged once").that(completions).containsExactly(null)
    }

    /**
     * F8 (with F11): the coordinator trusts the gesture's verdict. A swipe the touch layer
     * classified as a word under its snapshot is decoded and committed even when the LIVE
     * setting flipped before its end (turning on "short swipes only" does that).
     */
    @Test
    fun aLiveSwipeTypingFlip_afterTheGesture_doesNotDropTheSwipe() {
        config.swipe_typing_enabled = false
        swipe()
        assertWithMessage("decodes dispatched").that(pending).hasSize(1)
        pending[0](result("we"))
        assertWithMessage("committed").that(committed).containsExactly(listOf("we"))
    }

    /** F10: a password field without the opt-in is never decoded; the first letter is typed. */
    @Test
    fun aPasswordFieldWithoutTheOptIn_isNotDecoded_andTypesTheFirstLetter() {
        swipe(textField(InputType.TYPE_TEXT_VARIATION_PASSWORD))
        verify(exactly = 0) { ctc.decodeAsync(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        assertWithMessage("committed").that(committed).containsExactly(listOf("w"))
    }

    /** F10 control: with the opt-in on, a password field decodes as any other field. */
    @Test
    fun aPasswordFieldWithTheOptIn_isDecoded() {
        config.swipe_on_password_fields = true
        swipe(textField(InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertWithMessage("decodes dispatched").that(pending).hasSize(1)
    }

    // ------------------------------------------------------------------ audit M-17 and M-14

    /** What the service reports as the bound input; a change of field replaces both. */
    private fun bindInput(connection: InputConnection, editor: EditorInfo): (InputConnection, EditorInfo) -> Unit {
        var live: Pair<InputConnection?, EditorInfo?> = connection to editor
        coordinator.setCurrentInputProvider { live }
        return { newConnection, newEditor -> live = newConnection to newEditor }
    }

    private fun control(completions: MutableList<String?>) =
        InputCoordinator.SwipeCommitControl(isCurrent = { true }, complete = { completions += it })

    /**
     * M-17: the letter of a password-field swipe waited for an earlier decode and was then typed
     * without looking at the field again, so it landed wherever the user had moved to.
     */
    @Test
    fun passwordFallbackDropsCommitWhenFieldChangedBeforeTurn() {
        val password = textField(InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val moveTo = bindInput(ic, password)
        val completions = ArrayList<String?>()
        swipe()
        swipe(password, control = control(completions))
        assertWithMessage("the letter waits for the first swipe").that(committed).isEmpty()

        moveTo(mockk(relaxed = true), textField())
        pending[0](result("one"))

        assertWithMessage("nothing is typed into the new field").that(committed).isEmpty()
        assertWithMessage("the phrase is not left waiting").that(completions).containsExactly(null)
    }

    /** The same swipe with the field unchanged still types its letter. */
    @Test
    fun passwordFallbackStillTypesItsLetterInTheSameField() {
        val password = textField(InputType.TYPE_TEXT_VARIATION_PASSWORD)
        bindInput(ic, password)
        val completions = ArrayList<String?>()
        swipe(password, control = control(completions))
        assertThat(committed).containsExactly(listOf("w"))
        assertWithMessage("a password letter is never reported as a word").that(completions).containsExactly(null)
    }

    /**
     * M-17: the one-key `i`/`a` of a continuous phrase is an English word. It was decided by the
     * preference, not by the language the active layout is bound to, and not checked at its turn.
     */
    @Test
    fun continuousSingleKeyUsesBoundLayoutLanguageAndChecksFieldStaleness() {
        val oneKey = listOf(letterKey('i'))
        // English primary, a French-bound layout: decoded like any French swipe.
        dictionaryLanguage = "fr"
        swipe(keys = oneKey, control = control(ArrayList()))
        assertWithMessage("a French layout's segment is decoded").that(pending).hasSize(1)
        assertThat(committed).isEmpty()
        pending[0](PredictionResult(emptyList(), emptyList()))
        committed.clear()

        // French primary, an English-bound layout: the word itself.
        config.primary_language = "fr"
        dictionaryLanguage = "en"
        swipe(keys = oneKey, control = control(ArrayList()))
        assertWithMessage("no decode on an English layout").that(pending).hasSize(1)
        assertThat(committed).containsExactly(listOf("i"))
        committed.clear()

        // Behind a slow swipe, in a field that is gone when its turn comes.
        val editor = textField()
        val moveTo = bindInput(ic, editor)
        val completions = ArrayList<String?>()
        swipe(editor)
        swipe(editor, keys = oneKey, control = control(completions))
        moveTo(mockk(relaxed = true), textField())
        pending[1](result("one"))
        assertThat(committed).isEmpty()
        assertThat(completions).containsExactly(null)
    }

    /**
     * M-14: the statistics screen's "predictions" and "average time" had no writer. A decode that
     * answers is one prediction, except where nothing may be recorded about the field.
     */
    @Test
    fun completedDecodeRecordsPerformanceStatsAndSkipsPasswordOrIncognito() {
        val recorded = ArrayList<Long>()
        coordinator.performanceStatsRecorder = { recorded += it }

        swipe()
        assertWithMessage("nothing before the decode answers").that(recorded).isEmpty()
        pending[0](result("one"))
        assertWithMessage("one decode, one record").that(recorded).hasSize(1)
        assertThat(recorded.single()).isAtLeast(0L)

        config.swipe_on_password_fields = true
        swipe(textField(InputType.TYPE_TEXT_VARIATION_PASSWORD))
        pending[1](result("secret"))
        swipe(textField().apply { imeOptions = 0x1000000 /* IME_FLAG_NO_PERSONALIZED_LEARNING */ })
        pending[2](result("private"))
        assertWithMessage("password and private fields leave no trace").that(recorded).hasSize(1)

        val geometric = mockk<GeometricEngineAdapter>(relaxed = true)
        every { geometric.decodeAsync(any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            arg<(PredictionResult) -> Unit>(7)(result("two"))
        }
        coordinator.setField("geometricAdapter", geometric)
        config.swipe_engine_mode = "geometric"
        swipe()
        assertWithMessage("the geometric engine counts too").that(recorded).hasSize(2)
    }
}
