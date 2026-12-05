package tribixbite.cleverkeys

import android.content.Context
import android.content.SharedPreferences
import android.os.IBinder
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.MockKVerificationScope
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.minimize.MinimizedStyle
import tribixbite.cleverkeys.stt.VoicePackManager
import tribixbite.cleverkeys.stt.VoicePacks

/**
 * [KeyboardReceiver.handle_event_key] beyond the pane hosting [KeyboardReceiverPaneHostTest]
 * pins: which service action each command event reaches, the IME-switch keys, the voice keys'
 * "built-in voice ready" fact, the locked-device clipboard refusal, pane toggling, and the
 * rotation-time pane sizing (cap, suspend/resume) the service drives.
 *
 * Mock tier, same harness as [KeyboardReceiverPaneHostTest]: the receiver is allocated without
 * its constructor (a real one needs a Keyboard2View, whose companion builds a RectF the
 * android.jar stub refuses) and its collaborators are injected.
 */
class KeyboardReceiverEventRoutingTest {

    private val objenesis = ObjenesisStd()

    private lateinit var context: Context
    private lateinit var service: CleverKeysService
    private lateinit var view: Keyboard2View
    private lateinit var clipboardManager: ClipboardManager
    private lateinit var subtypeManager: SubtypeManager
    private lateinit var imm: InputMethodManager
    private lateinit var deviceLock: DirectBootManager
    private lateinit var config: Config
    private lateinit var receiver: KeyboardReceiver

    private lateinit var container: FrameLayout
    private lateinit var topPane: FrameLayout
    private lateinit var scrollView: HorizontalScrollView

    /** Every height SuggestionBarPane.switchToContentPaneMode was given, in order. */
    private val contentPaneHeights = ArrayList<Int>()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        context = mockk(relaxed = true)
        service = mockk(relaxed = true)
        view = mockk(relaxed = true)
        clipboardManager = mockk(relaxed = true)
        imm = mockk(relaxed = true)
        // A mock SubtypeManager cannot stub its constructor-initialised `inputMethodManager` val
        // (MockK reports no call recorded); allocate one and set the field instead.
        subtypeManager = objenesis.newInstance(SubtypeManager::class.java)
        subtypeManager.setField("inputMethodManager", imm)

        mockkObject(DirectBootManager.Companion)
        deviceLock = mockk()
        every { DirectBootManager.getInstance(any()) } returns deviceLock
        every { deviceLock.isDeviceLocked } returns false

        mockkObject(Config.Companion)
        config = mockk(relaxed = true)
        every { Config.globalConfig() } returns config
        config.gif_enabled = true
        config.gif_thumbnail_columns = 3

        val pane = mockk<ViewGroup>(relaxed = true)
        every { pane.parent } returns null
        every { pane.findViewById<View>(any()) } returns null
        every { service.inflate_view(any()) } returns pane
        val clipboardPane = mockk<ViewGroup>(relaxed = true)
        every { clipboardPane.parent } returns null
        every { clipboardManager.getClipboardPane(any()) } returns clipboardPane

        mockkStatic(SuggestionBarPane::class)
        every { SuggestionBarPane.switchToContentPaneMode(any(), any(), any(), any()) } answers {
            contentPaneHeights += arg<Int>(3)
        }
        every { SuggestionBarPane.switchToSuggestionBarMode(any(), any(), any(), any()) } just Runs
        mockkObject(KeyboardReceiver.Companion)
        every { KeyboardReceiver.paneLayoutParams(any()) } returns mockk(relaxed = true)

        receiver = objenesis.newInstance(KeyboardReceiver::class.java)
        receiver.setField("context", context)
        receiver.setField("keyboard2", service)
        receiver.setField("keyboardViewProvider", { view })
        receiver.setField("clipboardManager", clipboardManager)
        receiver.setField("subtypeManager", subtypeManager)
        receiver.setField("layoutManager", mockk<LayoutManager>(relaxed = true))
        seedPaneTypeNone()

        container = mockk(relaxed = true)
        topPane = mockk(relaxed = true)
        scrollView = mockk(relaxed = true)
    }

    @After
    fun tearDown() = unmockkAll()

    private fun wirePane(paneHeight: Int = 400) {
        receiver.setViewReferences(mockk(relaxed = true), container, topPane, scrollView, 0, paneHeight)
    }

    // ── Command events: each reaches its one service action ─────────────────────────────

    /**
     * Each command event reaches exactly the service action its key names and none of the
     * others: a swapped branch (Next theme stepping back, the floating button opening the bar)
     * is a wrong action the user sees at once.
     */
    @Test
    fun eachCommandEventReachesItsOwnServiceActionOnly() {
        val actions: List<Pair<String, MockKVerificationScope.() -> Unit>> = listOf(
            "minimize bar" to { service.minimizeKeyboard(MinimizedStyle.BAR) },
            "minimize fab" to { service.minimizeKeyboard(MinimizedStyle.FAB) },
            "hide" to { service.hideKeyboardByUser() },
            "theme +1" to { service.cycleTheme(1) },
            "theme -1" to { service.cycleTheme(-1) },
            "scene motion" to { service.toggleSceneMotion() },
            "true black" to { service.toggleTrueBlack() },
            "voice input" to { service.onVoiceInputKey() },
        )
        val events = listOf(
            KeyValue.Event.MINIMIZE_BAR, KeyValue.Event.MINIMIZE_FAB, KeyValue.Event.HIDE_KEYBOARD,
            KeyValue.Event.THEME_NEXT, KeyValue.Event.THEME_PREVIOUS, KeyValue.Event.TOGGLE_SCENE_MOTION,
            KeyValue.Event.TOGGLE_TRUE_BLACK, KeyValue.Event.VOICE_INPUT,
        )
        for ((i, event) in events.withIndex()) {
            io.mockk.clearMocks(service, answers = false, recordedCalls = true, childMocks = false)
            receiver.handle_event_key(event)
            for ((j, action) in actions.withIndex()) {
                val (name, call) = action
                try {
                    verify(exactly = if (i == j) 1 else 0, verifyBlock = call)
                } catch (e: AssertionError) {
                    throw AssertionError("$event: expected ${if (i == j) "one" else "no"} '$name' call", e)
                }
            }
        }
    }

    /** The action key performs the editor's action first, then tells the service a submit happened. */
    @Test
    fun theActionKeyPerformsTheEditorsActionThenReportsTheSubmit() {
        val ic = mockk<InputConnection>(relaxed = true)
        every { service.currentInputConnection } returns ic
        every { service.actionId } returns 6 // EditorInfo.IME_ACTION_DONE
        receiver.handle_event_key(KeyValue.Event.ACTION)
        verifyOrder {
            ic.performEditorAction(6)
            service.onEditorSubmit()
        }
    }

    @Test
    fun capsLockLatchesAndLocksShift() {
        receiver.handle_event_key(KeyValue.Event.CAPS_LOCK)
        verify(exactly = 1) { view.set_shift_state(true, true) }
    }

    @Test
    fun ctrlLockLocksTheCtrlModifierOnTheLiveView() {
        val locked = slot<KeyValue>()
        every { view.lockModifier(capture(locked)) } just Runs
        receiver.handle_event_key(KeyValue.Event.CTRL_LOCK)
        assertThat(locked.captured).isEqualTo(KeyValue.getKeyByName("ctrl"))
    }

    // ── Input-method switching ──────────────────────────────────────────────────────────

    @Test
    fun thePickerKeyOpensTheSystemInputMethodPicker() {
        receiver.handle_event_key(KeyValue.Event.CHANGE_METHOD_PICKER)
        verify(exactly = 1) { imm.showInputMethodPicker() }
    }

    /**
     * Below API 28 the switch goes through InputMethodManager with the window token; without a
     * token (no input view yet) nothing is switched rather than crashing. API 27 is forced, not
     * assumed: in CI's shared mock JVM an earlier class can leave SDK_INT at another value (CI
     * run 47473413011 failed here while the class alone passed).
     */
    @Test
    fun belowApi28TheSwitchKeyUsesTheTokenAndSkipsWithoutOne() {
        val token = mockk<IBinder>()
        val before = android.os.Build.VERSION.SDK_INT
        ForcedSdkInt.set(27)
        try {
            every { service.getConnectionToken() } returns token
            receiver.handle_event_key(KeyValue.Event.CHANGE_METHOD_AUTO)
            verify(exactly = 1) { imm.switchToLastInputMethod(token) }
            verify(exactly = 0) { service.switchToNextInputMethod(any()) }

            every { service.getConnectionToken() } returns null
            receiver.handle_event_key(KeyValue.Event.CHANGE_METHOD_AUTO)
            verify(exactly = 1) { imm.switchToLastInputMethod(any()) }
            verify(exactly = 0) { service.switchToNextInputMethod(any()) }
        } finally {
            ForcedSdkInt.set(before)
        }
    }

    @Test
    fun fromApi28TheSwitchKeyGoesToTheNextInputMethod() {
        val before = android.os.Build.VERSION.SDK_INT
        ForcedSdkInt.set(28)
        try {
            receiver.handle_event_key(KeyValue.Event.CHANGE_METHOD_AUTO)
        } finally {
            ForcedSdkInt.set(before)
        }
        verify(exactly = 1) { service.switchToNextInputMethod(false) }
        verify(exactly = 0) { imm.switchToLastInputMethod(any()) }
    }

    // ── Voice keys: the built-in voice's readiness ───────────────────────────────────────

    private fun builtInVoiceFor(enabled: Boolean, packs: Int, event: KeyValue.Event): VoiceImeSwitcher.BuiltInVoice {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { Config.globalPrefs() } returns prefs
        mockkObject(VoicePacks)
        every { VoicePacks.isEnabled(prefs) } returns enabled
        val manager = mockk<VoicePackManager>()
        every { manager.installedPacks() } returns List(packs) { mockk() }
        every { VoicePacks.manager(any()) } returns manager
        every { context.getString(R.string.voice_chooser_builtin) } returns "CleverKeys voice"
        // @JvmStatic members of a plain object compile to static methods: mockkStatic intercepts them.
        mockkStatic(VoiceImeSwitcher::class)
        val builtIn = slot<VoiceImeSwitcher.BuiltInVoice>()
        every { VoiceImeSwitcher.onVoiceTypingKey(any(), any(), any(), capture(builtIn)) } just Runs
        every { VoiceImeSwitcher.onVoiceChooserKey(any(), any(), any(), capture(builtIn)) } just Runs
        receiver.handle_event_key(event)
        return builtIn.captured
    }

    /**
     * The mic key offers the built-in voice only when it is switched on AND a pack is installed;
     * either missing routes to a system voice IME (or the message naming what is missing).
     */
    @Test
    fun theBuiltInVoiceIsReadyOnlyWhenSwitchedOnWithAPackInstalled() {
        assertThat(builtInVoiceFor(enabled = true, packs = 1, KeyValue.Event.SWITCH_VOICE_TYPING).ready).isTrue()
        assertThat(builtInVoiceFor(enabled = false, packs = 1, KeyValue.Event.SWITCH_VOICE_TYPING).ready).isFalse()
        assertThat(builtInVoiceFor(enabled = true, packs = 0, KeyValue.Event.SWITCH_VOICE_TYPING).ready).isFalse()
    }

    /** The long press (chooser) gets the same entry: its label, and starting it is the voice key. */
    @Test
    fun theChooserEntryIsLabelledAndStartsTheBuiltInVoice() {
        val builtIn = builtInVoiceFor(enabled = true, packs = 2, KeyValue.Event.SWITCH_VOICE_TYPING_CHOOSER)
        assertThat(builtIn.ready).isTrue()
        assertThat(builtIn.label).isEqualTo("CleverKeys voice")
        verify(exactly = 0) { service.onVoiceInputKey() }
        builtIn.start()
        verify(exactly = 1) { service.onVoiceInputKey() }
    }

    // ── Clipboard on a locked device ────────────────────────────────────────────────────

    /** The clipboard holds private text: on the lock screen its key opens nothing. */
    @Test
    fun theClipboardPaneNeverOpensOnALockedDevice() {
        wirePane()
        every { deviceLock.isDeviceLocked } returns true
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        verify(exactly = 0) { clipboardManager.getClipboardPane(any()) }
        verify(exactly = 0) { container.addView(any()) }
        assertThat(receiver.openPaneEvent()).isNull()

        every { deviceLock.isDeviceLocked } returns false
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        assertThat(receiver.openPaneEvent()).isEqualTo(KeyValue.Event.SWITCH_CLIPBOARD)
    }

    // ── Pane keys toggle ────────────────────────────────────────────────────────────────

    /** A pane's own key closes it again (back to the suggestion bar, auto-caps asked again). */
    @Test
    fun eachPaneKeyClosesItsOwnOpenPane() {
        wirePane()
        for (event in listOf(KeyValue.Event.SWITCH_EMOJI, KeyValue.Event.SWITCH_CLIPBOARD, KeyValue.Event.SWITCH_GIF)) {
            io.mockk.clearMocks(service, answers = false, recordedCalls = true, childMocks = false)
            receiver.handle_event_key(event)
            assertWithMessage("$event opens its pane").that(receiver.openPaneEvent()).isEqualTo(event)
            receiver.handle_event_key(event)
            assertWithMessage("$event pressed again closes it").that(receiver.openPaneEvent()).isNull()
            verify(exactly = 1) { service.restoreAutoCapitalisation() }
        }
        verify(exactly = 3) { SuggestionBarPane.switchToSuggestionBarMode(topPane, container, scrollView, 0) }
    }

    /** Another pane's key switches panes; it does not close everything. */
    @Test
    fun anotherPanesKeySwitchesToThatPane() {
        wirePane()
        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        assertThat(receiver.openPaneEvent()).isEqualTo(KeyValue.Event.SWITCH_CLIPBOARD)
        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        assertThat(receiver.openPaneEvent()).isEqualTo(KeyValue.Event.SWITCH_EMOJI)
        verify(exactly = 0) { SuggestionBarPane.switchToSuggestionBarMode(any(), any(), any(), any()) }
    }

    /** The clipboard pane's own ✕ (its close callback) closes the pane like the key does. */
    @Test
    fun theClipboardPanesCloseCallbackClosesThePane() {
        val onClose = slot<() -> Unit>()
        every { clipboardManager.setOnCloseCallback(capture(onClose)) } just Runs
        wirePane()
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        onClose.captured()
        assertThat(receiver.openPaneEvent()).isNull()
        verify(exactly = 1) { SuggestionBarPane.switchToSuggestionBarMode(topPane, container, scrollView, 0) }
    }

    /** An inline field (clipboard search, entry edit) taking typing tells the service. */
    @Test
    fun theClipboardsInlineFieldOpeningReachesTheService() {
        val onOpened = slot<() -> Unit>()
        every { clipboardManager.setOnInlineFieldOpened(capture(onOpened)) } just Runs
        wirePane()
        verify(exactly = 0) { service.onInlineFieldOpened() }
        onOpened.captured()
        verify(exactly = 1) { service.onInlineFieldOpened() }
    }

    // ── Pane height cap (N1) ────────────────────────────────────────────────────────────

    /**
     * The service's cap after a shown layout: an open pane taller than the cap is cut to it at
     * once, and grows back to its setting's height when the cap is lifted.
     */
    @Test
    fun anOpenPaneFollowsTheHeightCapDownAndBackUp() {
        wirePane(paneHeight = 400)
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        assertThat(contentPaneHeights).containsExactly(400)

        receiver.setPaneHeightCap(300)
        assertThat(receiver.effectivePaneHeight()).isEqualTo(300)
        assertThat(contentPaneHeights.last()).isEqualTo(300)

        receiver.setPaneHeightCap(0)
        assertThat(receiver.effectivePaneHeight()).isEqualTo(400)
        assertThat(contentPaneHeights).containsExactly(400, 300, 400).inOrder()
    }

    /** A cap above the pane's height, or one set while no pane is open, lays nothing out. */
    @Test
    fun aCapThatChangesNothingOrAClosedPaneCausesNoResize() {
        wirePane(paneHeight = 400)
        receiver.setPaneHeightCap(250)
        assertThat(contentPaneHeights).isEmpty()
        // The next pane opens at the capped height.
        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        assertThat(contentPaneHeights).containsExactly(250)
        receiver.setPaneHeightCap(250)
        receiver.setPaneHeightCap(-5) // negative = none
        assertThat(contentPaneHeights).containsExactly(250, 400).inOrder()
    }

    /** A rotation drops the old screen's cap without a layout pass of its own. */
    @Test
    fun clearingTheCapForARotationDoesNotResizeTheOpenPane() {
        wirePane(paneHeight = 400)
        receiver.setPaneHeightCap(300)
        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        receiver.clearPaneHeightCap()
        assertThat(contentPaneHeights).containsExactly(300)
        assertThat(receiver.effectivePaneHeight()).isEqualTo(400)
    }

    // ── Pane layout suspended for a rotation ─────────────────────────────────────────────

    @Test
    fun suspendingTakesAnOpenPaneOutOfLayoutAndResumeBringsItBack() {
        wirePane()
        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        receiver.suspendOpenPaneLayout()
        verify(exactly = 1) { container.visibility = View.GONE }
        receiver.resumeOpenPaneLayout()
        verify(exactly = 1) { container.visibility = View.VISIBLE }
        // A second resume has nothing to put back.
        receiver.resumeOpenPaneLayout()
        verify(exactly = 1) { container.visibility = View.VISIBLE }
        // The pane stayed open throughout.
        assertThat(receiver.openPaneEvent()).isEqualTo(KeyValue.Event.SWITCH_EMOJI)
    }

    @Test
    fun suspendingWithNoPaneOpenTouchesNothing() {
        wirePane()
        receiver.suspendOpenPaneLayout()
        receiver.resumeOpenPaneLayout()
        verify(exactly = 0) { container.visibility = any() }
    }

    /** A pane opened while a rotation had the container out of layout is shown, not left hidden. */
    @Test
    fun aPaneOpenedWhileSuspendedIsShown() {
        wirePane()
        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        receiver.suspendOpenPaneLayout()
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        verify(exactly = 1) { container.visibility = View.VISIBLE }
    }

    // ── Plumbing ────────────────────────────────────────────────────────────────────────

    private fun Any.setField(name: String, value: Any?) {
        val field = javaClass.getDeclaredField(name)
        field.isAccessible = true
        field.set(this, value)
    }

    /** currentPaneType's initializer (`PaneType.NONE`) does not run under Objenesis. */
    private fun seedPaneTypeNone() {
        val field = KeyboardReceiver::class.java.getDeclaredField("currentPaneType")
        field.isAccessible = true
        field.set(receiver, field.type.enumConstants!!.first { (it as Enum<*>).name == "NONE" })
    }
}
