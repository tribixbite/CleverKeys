package tribixbite.cleverkeys

import android.os.Handler
import android.content.Context
import android.content.ClipboardManager
import android.content.ClipData
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * KeyEventHandler's side of the learn-funnel bookkeeping (learning-system audit 2026-09-26,
 * W2 / W5): the events only this class can see are reported to [KeyEventHandler.LearningHooks].
 *
 *  - W5: Enter (a key event) and the IME action (an editor action) end the typed word without
 *    passing through `handle_text_typed`, so the learn funnel never saw that word. The boundary
 *    must be reported BEFORE the newline/action is sent, while the editor still ends with it.
 *  - W2: the #110 backspace undos delete a swiped word / revert an autocorrect — the rejected
 *    word must be reported so its learn is rolled back.
 *
 * The hook's RECEIVER behaviour (what gets learned / rolled back) is covered against the real
 * learn funnel in [LearningFunnelBookkeepingTest].
 *
 * Setup note: `sendKeyevent` constructs an android.view.KeyEvent, whose android.jar stub
 * constructor throws. It returns before that when the InputConnection is null, so the Enter
 * tests hand the hook the connection and every later lookup null.
 */
class KeyEventHandlerLearningHooksTest {

    @Test
    fun customTerminalPackageUsesDirectClipboardPasteForBothKeyRoutes() {
        val context = mockk<Context>()
        val clipboard = mockk<ClipboardManager>()
        val clip = mockk<ClipData>()
        val item = mockk<ClipData.Item>()
        every { context.getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard
        every { clipboard.primaryClip } returns clip
        every { clip.itemCount } returns 1
        every { clip.getItemAt(0) } returns item
        every { item.coerceToText(context) } returns "terminal-paste-fixture"
        every { recv.getContext() } returns context
        val editor = mockk<EditorInfo>(relaxed = true).apply {
            packageName = "org.custom.shell"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        every { recv.getCurrentEditorInfo() } returns editor
        every { Config.globalConfigOrNull() } returns config
        config.custom_terminal_packages = setOf("org.custom.shell")
        release("paste")
        // The mapping route (todo 12, 2026-10-12): a COMMAND mapping names the same editing key
        // and Keyboard2View presses it into this handler — the executor keeps no paste copy.
        val mapping = tribixbite.cleverkeys.customization.ShortSwipeMapping(
            keyCode = "m", direction = tribixbite.cleverkeys.customization.SwipeDirection.SW,
            displayText = "📋", actionType = tribixbite.cleverkeys.customization.ActionType.COMMAND,
            actionValue = "paste"
        )
        val mappedKey = tribixbite.cleverkeys.customization.CommandRouting.editingValue(mapping)
        org.junit.Assert.assertEquals(KeyValue.getKeyByName("paste"), mappedKey)
        handler.key_up(mappedKey, Pointers.Modifiers.EMPTY, false)
        verify(exactly = 2) { conn.commitText("terminal-paste-fixture", 1) }
        verify(exactly = 0) { conn.performContextMenuAction(android.R.id.paste) }

        config.custom_terminal_packages = emptySet()
        every { conn.performContextMenuAction(android.R.id.paste) } returns true
        release("paste")
        handler.key_up(mappedKey, Pointers.Modifiers.EMPTY, false)
        verify(exactly = 2) { conn.performContextMenuAction(android.R.id.paste) }
        verify(exactly = 2) { conn.commitText("terminal-paste-fixture", 1) }
        // Editor siblings must not inherit the custom package's behavior.
        config.custom_terminal_packages = setOf("org.custom.shell.child")
        release("paste")
        verify(exactly = 3) { conn.performContextMenuAction(android.R.id.paste) }
    }

    private lateinit var recv: KeyEventHandler.IReceiver
    private lateinit var conn: InputConnection
    private lateinit var hooks: KeyEventHandler.LearningHooks
    private lateinit var handler: KeyEventHandler
    private lateinit var config: Config

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        mockkObject(Config.Companion)
        config = mockk(relaxed = true)
        config.backspace_undo_swipe = true
        config.backspace_undo_autocorrect = true
        every { Config.globalConfig() } returns config

        conn = mockk(relaxed = true)
        // A relaxed mock answers false, which on a real IME-side connection means the IPC was
        // refused; clipboard pastes then retry and report an incomplete paste (2026-10-25).
        every { conn.commitText(any(), any()) } returns true
        recv = mockk(relaxed = true)
        every { recv.getHandler() } returns mockk<Handler>(relaxed = true)
        every { recv.isClipboardTagMode() } returns false
        every { recv.isClipboardEditMode() } returns false
        every { recv.isClipboardSearchMode() } returns false
        every { recv.isEmojiPaneOpen() } returns false
        every { recv.isGifPaneOpen() } returns false
        every { recv.getLastAutocorrectOriginalWord() } returns null
        every { recv.getLastAutoInsertedWord() } returns null
        every { recv.getCurrentInputConnection() } returns conn
        // An ordinary text field: an unset inputType is 0 = TYPE_NULL, a blind-field signal since 2026-10-13.
        every { recv.getCurrentEditorInfo() } returns mockk<EditorInfo>(relaxed = true).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }

        hooks = mockk(relaxed = true)
        handler = KeyEventHandler(recv)
        handler.learningHooks = hooks
    }

    @After
    fun teardown() = unmockkAll()

    private fun release(name: String) =
        handler.key_up(KeyValue.getKeyByName(name), Pointers.Modifiers.EMPTY, false)

    // ================================================================ D4

    /**
     * D4 (maintainer, 2026-11-29): every key that types, deletes, moves the caret, edits or
     * submits ends a dismissable bar prompt BEFORE it acts, and so do pastes and media commits
     * from the clipboard pane. The connection is null so no android.view.KeyEvent is built.
     */
    @Test
    fun everyWritingOrMovingKeyDismissesTheBarPromptFirst() {
        every { recv.getCurrentInputConnection() } returns null
        val keys = listOf(
            KeyValue.makeStringKey("a"), KeyValue.makeStringKey("\uD83D\uDE00"), KeyValue.makeStringKey(" "),
            KeyValue.makeStringKey(","), KeyValue.getKeyByName("backspace"), KeyValue.getKeyByName("enter"),
            KeyValue.getKeyByName("left"), KeyValue.getKeyByName("action"), KeyValue.getKeyByName("paste"),
            KeyValue.getKeyByName("delete_last_word"), KeyValue.getKeyByName("cursor_left"),
        )
        for (key in keys) {
            io.mockk.clearMocks(hooks, answers = false)
            runCatching { handler.key_up(key, Pointers.Modifiers.EMPTY, false) }
            verify(atLeast = 1) { hooks.dismissBarPrompt() }
        }
        io.mockk.clearMocks(hooks, answers = false)
        handler.key_down(KeyValue.getKeyByName("cursor_left"), false)
        verify(atLeast = 1) { hooks.dismissBarPrompt() }
    }

    @Test
    fun aClipboardPanePasteDismissesTheBarPrompt() {
        every { recv.getCurrentInputConnection() } returns null
        handler.paste_from_clipboard_pane("pasted")
        verify(exactly = 1) { hooks.dismissBarPrompt() }
        io.mockk.clearMocks(hooks, answers = false)
        handler.paste_media_from_clipboard_pane("image/png", "media/x.png", isPrivate = false)
        verify(exactly = 1) { hooks.dismissBarPrompt() }
    }

    /**
     * Every keyboard paste reports itself before the text lands (r35 chip, r36 autocorrect): the
     * paste key, a clipboard-pane entry, and Ctrl+V / Ctrl+Shift+V sent to the app as a key event.
     * Ctrl+C and a plain `v` do not.
     */
    @Test
    fun everyKeyboardPasteReportsItself() {
        val ctrl = Pointers.Modifiers.ofArray(arrayOf<KeyValue?>(KeyValue.getKeyByName("ctrl")), 1)
        val ctrlV = KeyValue.keyeventKey("v", android.view.KeyEvent.KEYCODE_V, 0)
        val ctrlC = KeyValue.keyeventKey("c", android.view.KeyEvent.KEYCODE_C, 0)

        release("paste")
        verify(exactly = 1) { hooks.onTextPasted() }
        verify(exactly = 1) { conn.performContextMenuAction(android.R.id.paste) }
        io.mockk.clearMocks(hooks, answers = false)
        handler.paste_from_clipboard_pane("pasted")
        verify(exactly = 1) { hooks.onTextPasted() }

        // The chords go out as key events; with no connection no android.view.KeyEvent is built.
        every { recv.getCurrentInputConnection() } returns null
        io.mockk.clearMocks(hooks, answers = false)
        runCatching { handler.key_up(ctrlV, ctrl, false) }
        verify(exactly = 1) { hooks.onTextPasted() }

        io.mockk.clearMocks(hooks, answers = false)
        runCatching { handler.key_up(ctrlC, ctrl, false) }
        runCatching { handler.key_up(ctrlV, Pointers.Modifiers.EMPTY, false) }
        verify(exactly = 0) { hooks.onTextPasted() }
    }

    @Test
    fun modifiersAndLayoutEventsKeepTheBarPrompt() {
        every { recv.getCurrentInputConnection() } returns null
        for (name in listOf("shift", "switch_numeric", "switch_emoji", "config")) {
            runCatching { handler.key_up(KeyValue.getKeyByName(name), Pointers.Modifiers.EMPTY, false) }
        }
        verify(exactly = 0) { hooks.dismissBarPrompt() }
    }

    /**
     * A dictation keeps its underlined words before a key replaces them (audit 2026-12-24), so the
     * report comes before the text; keys that change no text report nothing.
     */
    @Test
    fun aUserEditIsReportedBeforeItReachesTheEditor() {
        val order = mutableListOf<String>()
        handler.onUserEdit = { order += "edit" }
        every { recv.handle_text_typed(any()) } answers { order += "typed"; Unit }
        handler.key_up(KeyValue.getKeyByName("x"), Pointers.Modifiers.EMPTY, false)
        org.junit.Assert.assertEquals(listOf("edit", "typed"), order)

        order.clear()
        for (name in listOf("shift", "switch_numeric", "switch_emoji", "voice_input")) {
            runCatching { handler.key_up(KeyValue.getKeyByName(name), Pointers.Modifiers.EMPTY, false) }
        }
        org.junit.Assert.assertEquals(emptyList<String>(), order)

        every { recv.getCurrentInputConnection() } returns null
        handler.paste_from_clipboard_pane("pasted")
        org.junit.Assert.assertEquals("edit", order.firstOrNull())
    }

    // ================================================================ W5

    @Test
    fun enterReportsAWordBoundaryWithTheLiveConnection() {
        every { recv.getCurrentInputConnection() } returnsMany listOf(conn, null)

        release("enter")

        verify(exactly = 1) { hooks.onEditorWordBoundary(conn) }
    }

    /**
     * Fable audit 2026-11-26: every soft Enter reported a submit to the rotation show guard,
     * which then let an app's hide stand. In a multi-line field (a chat composer) Enter inserts
     * a newline, so a rotation after one hid the keyboard for good. Enter is a submit only where
     * it performs the editor action: a single-line field that has not opted out of it.
     */
    @Test
    fun enterIsASubmitOnlyWhereItPerformsTheEditorAction() {
        every { recv.getCurrentInputConnection() } returns null
        val chat = mockk<EditorInfo>(relaxed = true).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        every { recv.getCurrentEditorInfo() } returns chat
        release("enter")
        verify(exactly = 0) { recv.onEditorSubmit() }

        val search = mockk<EditorInfo>(relaxed = true).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        every { recv.getCurrentEditorInfo() } returns search
        release("enter")
        verify(exactly = 1) { recv.onEditorSubmit() }

        val noEnterAction = mockk<EditorInfo>(relaxed = true).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        }
        every { recv.getCurrentEditorInfo() } returns noEnterAction
        release("enter")
        verify(exactly = 1) { recv.onEditorSubmit() }
    }

    @Test
    fun theImeActionReportsTheBoundaryBeforePerformingTheAction() {
        release("action")

        verifyOrder {
            hooks.onEditorWordBoundary(conn)
            recv.handle_event_key(KeyValue.Event.ACTION)
        }
    }

    @Test
    fun otherKeysReportNoBoundary() {
        every { recv.getCurrentInputConnection() } returns null
        release("tab")
        release("a")

        verify(exactly = 0) { hooks.onEditorWordBoundary(any()) }
    }

    // ================================================================ W2

    @Test
    fun backspaceSwipeUndoReportsTheRejectedWord() {
        every { recv.getLastAutoInsertedWord() } returns "got"
        every { conn.getTextBeforeCursor(any(), any()) } returns "got "

        release("backspace")

        verify { conn.deleteSurroundingText(4, 0) }
        verify(exactly = 1) { hooks.onSwipeWordUndone("got", conn) }
        verify(exactly = 0) { hooks.onAutocorrectUndone(any(), any(), any(), any(), any()) }
    }

    /**
     * Pre-tag audit 2026-12-27, 3.1: `hello ` swiped before `world`, `world` selected, Backspace
     * deleted `hello ` and left the selection. With text selected Backspace deletes the selection.
     */
    @Test
    fun backspaceWithTextSelectedUndoesNeitherASwipeNorAnAutocorrect() {
        every { recv.getLastAutoInsertedWord() } returns "hello"
        every { conn.getTextBeforeCursor(any(), any()) } returns "hello "
        every { conn.getSelectedText(any()) } returns "world"
        // The ordinary Backspace builds an android.view.KeyEvent, a stub here (see the class note).
        runCatching { release("backspace") }

        every { recv.getLastAutocorrectOriginalWord() } returns "helo"
        runCatching { release("backspace") }

        verify(exactly = 0) { conn.deleteSurroundingText(any(), any()) }
        verify(exactly = 0) { conn.commitText(any(), any()) }
        verify(exactly = 0) { hooks.onSwipeWordUndone(any(), any()) }
        verify(exactly = 0) { hooks.onAutocorrectUndone(any(), any(), any(), any(), any()) }
    }

    @Test
    fun backspaceAutocorrectUndoReportsCorrectionAndOriginal() {
        every { recv.getLastAutocorrectOriginalWord() } returns "teh"
        every { recv.getLastAutoInsertedWord() } returns "the"
        every { conn.getTextBeforeCursor(any(), any()) } returns "the "

        release("backspace")

        verify { conn.commitText("teh ", 1) }
        // The editor rides along so the restored word gets a placement (Note10+ F4, 2026-11-26).
        verify(exactly = 1) { hooks.onAutocorrectUndone("the", "teh", true, conn, any()) }
        verify(exactly = 0) { hooks.onSwipeWordUndone(any(), any()) }
    }

    @Test
    fun anAutocorrectUndoWithoutTrailingSpaceReportsAnOpenWord() {
        every { recv.getLastAutocorrectOriginalWord() } returns "teh"
        every { recv.getLastAutoInsertedWord() } returns "the"
        every { conn.getTextBeforeCursor(any(), any()) } returns "the"

        release("backspace")

        verify(exactly = 1) { hooks.onAutocorrectUndone("the", "teh", false, conn, any()) }
    }

    @Test
    fun anOrdinaryBackspaceReportsNothing() {
        every { recv.getCurrentInputConnection() } returns null

        release("backspace")

        verify(exactly = 0) { hooks.onSwipeWordUndone(any(), any()) }
        verify(exactly = 0) { hooks.onAutocorrectUndone(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { hooks.onEditorWordBoundary(any()) }
    }
}
