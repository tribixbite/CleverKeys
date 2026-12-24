package tribixbite.cleverkeys

import android.text.InputType
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.Runs
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.stt.VoiceInputController
import tribixbite.cleverkeys.theme.KeyboardViewThemeTracker

/**
 * What [CleverKeysService.onStartInputView] sets up for each new field, driven through the real
 * override (audit 2026-12-09 rows 8, 10 and the voice half of row 2):
 *
 *  - a number, phone or date field shows the numeric layout the user chose (PIN pad or numpad;
 *    "normal" keeps the letters), and the next text field puts the letters back;
 *  - a password field turns password mode on in BOTH the suggestion bar (eye toggle, no
 *    suggestions) and the suggestion handler (no prediction, no learning); the next ordinary field
 *    turns both off;
 *  - a dictation still running belongs to the old field: the new field RELEASES it
 *    (`onFieldChanged`, no text written) and never cancels it, because cancel clears the
 *    composing text through the connection that is already the new field's. This backs the
 *    source scan `VoiceSessionMachineTest#theServiceReleasesOnANewFieldInsteadOfCancelling`
 *    (kept for its RELEASE_RECORD anchor) with behaviour.
 *
 * The layout decision is the real [LayoutManager.refresh_special_layout] and special-layout state,
 * reached through the real [LayoutBridge]; only the XML loads are stubbed (sentinel layouts).
 * The prediction-view inflation (`PredictionViewSetup`) is stubbed. Mock tier ([ImeServiceHarness]).
 */
class ServiceFieldStartTest {

    private val harness = ImeServiceHarness()
    private val service get() = harness.service

    private val textLayout = mockk<KeyboardData>(relaxed = true)
    private val pinLayout = mockk<KeyboardData>(relaxed = true)
    private val numpadLayout = mockk<KeyboardData>(relaxed = true)
    private lateinit var config: Config

    @Before
    fun setUp() {
        config = harness.get("_config")
        val layouts = spyk(LayoutManager(service, config, textLayout))
        every { layouts.loadPinentry(R.raw.pin) } returns pinLayout
        every { layouts.loadNumpad(R.raw.numeric) } returns numpadLayout
        every { layouts.current_layout_unmodified() } returns textLayout
        // @JvmStatic on an object: the static entry point is what production calls.
        mockkStatic(LayoutModifier::class)
        every { LayoutModifier.modify_layout(any()) } answers { firstArg() }
        harness.set("_layoutManager", layouts)
        harness.set("_layoutBridge", LayoutBridge(layouts) { harness.keyboardView })

        // The view was inflated with the current theme (no rebuild), and the receiver exists.
        harness.set("_viewTheme", mockk<KeyboardViewThemeTracker>(relaxed = true))
        val graph = mockk<KeyboardComponentGraph>(relaxed = true)
        every { graph.createReceiverIfNeeded(any(), any(), any()) } returns harness.receiver
        harness.set("_graph", graph)

        mockkObject(ClipboardHistoryService.Companion)
        every { ClipboardHistoryService.on_keyboard_shown() } just Runs
        mockkConstructor(PredictionViewSetup::class)
        every { anyConstructed<PredictionViewSetup>().setupPredictionViews(any(), any(), any(), any(), any()) } returns
            PredictionViewSetup.SetupResult(detachedViewMock(), harness.suggestionBar, null, null, null, null)
    }

    @After
    fun tearDown() = unmockkAll()

    private fun start(inputType: Int, restarting: Boolean = false) {
        val info = ImeServiceHarness.editor(inputType)
        harness.editorInfo = info
        service.onStartInputView(info, restarting)
    }

    /** The layout the last `setKeyboard` call put on the key view. */
    private fun shownLayout(): KeyboardData {
        val shown = mutableListOf<KeyboardData>()
        verify(atLeast = 1) { harness.keyboardView.setKeyboard(capture(shown)) }
        return shown.last()
    }

    // ------------------------------------------------------------ numeric layouts (row 8)

    @Test
    fun numberPhoneAndDateFieldsShowThePinPadWhenItIsChosen() {
        config.selected_number_layout = NumberLayout.PIN
        for ((name, type) in listOf(
            "number" to InputType.TYPE_CLASS_NUMBER,
            "phone" to InputType.TYPE_CLASS_PHONE,
            "date" to InputType.TYPE_CLASS_DATETIME,
            "PIN" to (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD),
        )) {
            clearMocks(harness.keyboardView, answers = false)
            start(type)
            assertWithMessage("$name field, PIN chosen").that(shownLayout()).isSameInstanceAs(pinLayout)
        }
    }

    @Test
    fun numberFieldsShowTheNumpadWhenItIsChosen() {
        config.selected_number_layout = NumberLayout.NUMBER
        start(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        assertWithMessage("number field, numpad chosen").that(shownLayout()).isSameInstanceAs(numpadLayout)
    }

    @Test
    fun theNormalChoiceKeepsTheLettersInANumberField() {
        config.selected_number_layout = NumberLayout.NORMAL
        start(InputType.TYPE_CLASS_PHONE)
        assertWithMessage("phone field, normal chosen").that(shownLayout()).isSameInstanceAs(textLayout)
    }

    @Test
    fun aTextFieldAfterANumberFieldGetsTheLettersBack() {
        config.selected_number_layout = NumberLayout.PIN
        start(InputType.TYPE_CLASS_NUMBER)
        assertWithMessage("number field first").that(shownLayout()).isSameInstanceAs(pinLayout)

        clearMocks(harness.keyboardView, answers = false)
        start(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        assertWithMessage("the email field after it").that(shownLayout()).isSameInstanceAs(textLayout)
        assertWithMessage("and the special layout is gone, so a later redraw keeps the letters")
            .that(service.current_layout()).isSameInstanceAs(textLayout)
    }

    // -------------------------------------------------------- password wiring (row 10)

    @Test
    fun aPasswordFieldTurnsPasswordModeOnInTheBarAndTheHandlerAndTheNextFieldOff() {
        start(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        verify(exactly = 1) { harness.suggestionBar.setPasswordMode(true) }
        verify(exactly = 1) { harness.suggestionHandler.setPasswordMode(true) }

        start(InputType.TYPE_CLASS_TEXT)
        verifyOrder {
            harness.suggestionBar.setPasswordMode(true)
            harness.suggestionBar.setPasswordMode(false)
        }
        verifyOrder {
            harness.suggestionHandler.setPasswordMode(true)
            harness.suggestionHandler.setPasswordMode(false)
        }
    }

    @Test
    fun aNumericPinFieldIsAPasswordFieldToo() {
        config.selected_number_layout = NumberLayout.PIN
        start(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        verify(exactly = 1) { harness.suggestionBar.setPasswordMode(true) }
        verify(exactly = 1) { harness.suggestionHandler.setPasswordMode(true) }
    }

    // ------------------------------------------------ cursor sync (audit 2026-12-24, L-1)

    /** A restart does not run onFinishInputView, which is where the pending sync was dropped. */
    @Test
    fun restartingInputViewCancelsPendingCursorSync() {
        start(InputType.TYPE_CLASS_TEXT, restarting = true)
        verify(exactly = 1) { harness.inputCoordinator.cancelPendingCursorSync() }
    }

    // --------------------------------------------------------------- voice (row 2)

    @Test
    fun aNewFieldReleasesTheDictationWithoutCancellingIt() {
        val voice = mockk<VoiceInputController>(relaxed = true)
        harness.set("_voiceInput", voice)

        start(InputType.TYPE_CLASS_TEXT)

        verify(exactly = 1) { voice.onFieldChanged() }
        verify(exactly = 0) { voice.cancel() }
        verify(exactly = 0) { voice.release() }
    }

    /**
     * Audit 2026-12-24: the connection is the new editor's from `onStartInput` on, and an editor
     * without an input view never reaches `onStartInputView`.
     */
    @Test
    fun aNewEditorReleasesTheDictationBeforeItsViewStarts() {
        val voice = mockk<VoiceInputController>(relaxed = true)
        harness.set("_voiceInput", voice)

        service.onStartInput(ImeServiceHarness.editor(InputType.TYPE_CLASS_TEXT), true)
        verify(exactly = 0) { voice.onFieldChanged() }
        service.onStartInput(ImeServiceHarness.editor(InputType.TYPE_CLASS_TEXT), false)
        verify(exactly = 1) { voice.onFieldChanged() }
        verify(exactly = 0) { voice.cancel() }
    }

    /** What the user does to the field while dictating reaches the dictation (audit 2026-12-24). */
    @Test
    fun selectionsSwipesAndInlineFieldsReachTheDictation() {
        val voice = mockk<VoiceInputController>(relaxed = true)
        harness.set("_voiceInput", voice)

        service.onUpdateSelection(5, 5, 2, 7, -1, -1)
        verify(exactly = 1) { voice.onSelectionChanged(2, 7, -1) }

        service.handleSwipeTyping(emptyList(), emptyList(), emptyList())
        verify(exactly = 1) { voice.onManualEdit() }

        service.onInlineFieldOpened()
        service.onInlineSearchOpened()
        service.onInlineFieldsClosed()
        verify(exactly = 3) { voice.onInlineFieldsChanged() }
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun installFramework() = ImeServiceHarness.installFramework()

        @JvmStatic
        @AfterClass
        fun uninstallFramework() = ImeServiceHarness.uninstallFramework()
    }
}
