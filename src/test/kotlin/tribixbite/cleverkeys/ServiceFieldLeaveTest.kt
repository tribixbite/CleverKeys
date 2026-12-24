package tribixbite.cleverkeys

import android.content.BroadcastReceiver
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.Runs
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.After
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.minimize.KeyboardMinimizer
import tribixbite.cleverkeys.minimize.MinimizedStyle
import tribixbite.cleverkeys.stt.VoiceInputController
import tribixbite.cleverkeys.testsupport.FrameworkStubBodies

/**
 * What [CleverKeysService] does when the keyboard is hidden, the field is left or the service
 * dies, driven through the service's own overrides (audit 2026-12-09 rows 2, 31 and 35).
 *
 * Each callee is tested on its own elsewhere; these pin that the SERVICE calls it:
 *  - the microphone stops with the keyboard (voice spec FR-8): `onWindowHidden` and
 *    `onFinishInputView` cancel the session, `onDestroy` releases the controller;
 *  - leaving a field resets the key view, forgets the password text the eye toggle showed,
 *    drops a pending cursor sync and clears the prediction context (typing "t" in app A and "h"
 *    in app B must not predict from "th"), after the typed word was flushed to learning;
 *  - `onDestroy` unregisters both broadcast receivers it registered in `onCreate`;
 *  - fullscreen (extract) mode stays off.
 *
 * Mock tier; the service is real ([ImeServiceHarness]).
 */
class ServiceFieldLeaveTest {

    private val harness = ImeServiceHarness()
    private val service get() = harness.service

    @After
    fun tearDown() = unmockkAll()

    // ------------------------------------------------------------------ voice (row 2)

    @Test
    fun hidingTheKeyboardStopsTheMicrophone() {
        val voice = mockk<VoiceInputController>(relaxed = true)
        harness.set("_voiceInput", voice)

        service.onWindowHidden()

        verify(exactly = 1) { voice.cancel() }
        verify(exactly = 0) { voice.release() }
    }

    @Test
    fun leavingTheFieldStopsTheMicrophone() {
        val voice = mockk<VoiceInputController>(relaxed = true)
        harness.set("_voiceInput", voice)

        service.onFinishInputView(true)

        verify(exactly = 1) { voice.cancel() }
    }

    @Test
    fun aDestroyedServiceReleasesTheVoiceControllerAndForgetsIt() {
        val voice = mockk<VoiceInputController>(relaxed = true)
        harness.set("_voiceInput", voice)
        stubTeardownHelpers()

        service.onDestroy()

        verify(exactly = 1) { voice.release() }
        assertWithMessage("a released controller (its thread is gone) must not be reused")
            .that(harness.get<VoiceInputController?>("_voiceInput")).isNull()
    }

    @Test
    fun withNoVoiceSessionHidingAndLeavingStillWork() {
        // The controller exists only after the first voice key press.
        service.onWindowHidden()
        service.onFinishInputView(false)
        verify(exactly = 1) { harness.contextTracker.clearAll() }
    }

    // ------------------------------------------------------ field-leave resets (row 31)

    @Test
    fun leavingTheFieldResetsTheKeyView() {
        service.onFinishInputView(true)
        // Held modifiers, a pressed key and a swipe in progress belong to the old field.
        verify(exactly = 1) { harness.keyboardView.reset() }
    }

    @Test
    fun leavingTheFieldForgetsThePasswordTheEyeToggleShowed() {
        service.onFinishInputView(true)
        verify(exactly = 1) { harness.suggestionBar.clearPasswordText() }
    }

    /**
     * Audit 2026-12-24 H-8: `clearSuggestions` returns early in password mode, where the chips
     * matter most, so the field's autofill chips are dropped on their own.
     */
    @Test
    fun leavingFieldClearsInlineAutofillEvenInPasswordMode() {
        every { harness.suggestionBar.isInPasswordMode() } returns true
        service.onFinishInputView(true)
        verify(exactly = 1) { harness.suggestionBar.setInlineAutofillView(null) }
    }

    @Test
    fun leavingTheFieldDropsAPendingCursorSync() {
        service.onFinishInputView(true)
        // A sync posted for the old field would read the next field's text.
        verify(exactly = 1) { harness.inputCoordinator.cancelPendingCursorSync() }
    }

    @Test
    fun leavingTheFieldClearsThePredictionContextAfterLearningTheLastWord() {
        val ic = mockk<InputConnection>(relaxed = true)
        harness.inputConnection = ic

        service.onFinishInputView(true)

        // Typing "t" in app A then "h" in app B must not predict from "th".
        verify(exactly = 1) { harness.contextTracker.clearAll() }
        // W5: the word typed right before leaving is learned BEFORE the tracker is cleared.
        verifyOrder {
            harness.suggestionHandler.flushTypedWordOnFinishInput(ic)
            harness.contextTracker.clearAll()
        }
    }

    // ---------------------------------------------------------- onDestroy (row 35)

    @Test
    fun aDestroyedServiceUnregistersBothReceivers() {
        val theme = mockk<BroadcastReceiver>(relaxed = true)
        val packs = mockk<BroadcastReceiver>(relaxed = true)
        harness.set("_themeChangeReceiver", theme)
        harness.set("_languagePacksReceiver", packs)
        stubTeardownHelpers()

        service.onDestroy()

        val unregistered = FrameworkStubBodies.callsOf("unregisterReceiver").map { it.args.single() }
        assertWithMessage("receivers unregistered by onDestroy").that(unregistered).containsExactly(theme, packs)
        assertWithMessage("theme receiver forgotten").that(harness.get<BroadcastReceiver?>("_themeChangeReceiver")).isNull()
        assertWithMessage("packs receiver forgotten").that(harness.get<BroadcastReceiver?>("_languagePacksReceiver")).isNull()
    }

    /** Audit 2026-12-24, M-4: what a retired service still led to after [CleverKeysService.onDestroy]. */
    @Test
    fun onDestroyClosesOpenContentPaneClearsBridgeAndReleasesMinimizer() {
        val frame = mockk<ViewGroup>(relaxed = true)
        val button = mockk<View>(relaxed = true)
        every { button.parent } returns frame
        val minimizer = KeyboardMinimizer<View>(show = {}, createMinimized = { button })
        minimizer.resolve(mockk(relaxed = true))
        minimizer.minimize(MinimizedStyle.FAB) {}
        harness.set("_minimizer", minimizer)
        val bridge = mockk<KeyEventReceiverBridge>(relaxed = true)
        harness.set("_receiverBridge", bridge)
        stubTeardownHelpers()

        service.onDestroy()

        verify(exactly = 1) { harness.receiver.resetContentPaneState() }
        verify(exactly = 1) { bridge.clearReceiver() }
        verify(exactly = 1) { frame.removeView(button) }
        assertWithMessage("minimized style").that(minimizer.style).isNull()
        assertWithMessage("minimized view").that(minimizer.minimized).isNull()
    }

    // ------------------------------------------------------------ fullscreen (row 35)

    @Test
    fun fullscreenModeIsNeverUsed() {
        // Landscape would otherwise give the platform's extract-text editor over the app.
        assertWithMessage("onEvaluateFullscreenMode").that(service.onEvaluateFullscreenMode()).isFalse()
    }

    /** onDestroy's manager teardown and the Direct Boot singleton, which this test does not cover. */
    private fun stubTeardownHelpers() {
        harness.set("_configManager", mockk<ConfigurationManager>(relaxed = true))
        harness.set("_clipboardManager", mockk<ClipboardManager>(relaxed = true))
        harness.set("_debugLoggingManager", mockk<DebugLoggingManager>(relaxed = true))
        mockkConstructor(CleanupHandler::class)
        every { anyConstructed<CleanupHandler>().cleanup() } just Runs
        mockkObject(DirectBootManager.Companion)
        every { DirectBootManager.getInstance(any()) } returns mockk(relaxed = true)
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
