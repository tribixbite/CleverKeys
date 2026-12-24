package tribixbite.cleverkeys

import android.content.ClipData
import android.content.Context
import android.util.Log
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import java.lang.reflect.Proxy

/**
 * While one of the IME's own inline fields owns typing (clipboard entry editor, clipboard
 * search, tag entry, emoji / GIF search), keyboard shortcuts and paste must act on THAT field
 * and never on the app hidden behind the panel (Saga 2026-10-13: Ctrl+V with the clipboard
 * editor open pasted into the Chrome textarea behind it, while a custom-swipe paste correctly
 * went to the editor).
 *
 * A Ctrl/Alt/Meta-modified letter reaches [KeyEventHandler.key_up] as a key EVENT
 * (KeyModifier.applyCtrl), not as text, so the [KeyEventHandler] text routing chain never saw
 * it. Harness: a real [KeyEventHandler] (Objenesis + spy so `send_key_down_up`, whose
 * android.jar `KeyEvent` constructor throws "Stub!", records instead) and a recording receiver.
 */
class InlineFieldShortcutTest {

    private val objenesis = ObjenesisStd()
    private val log = mutableListOf<String>()
    /** The meta state of each key event sent to the app, in order. */
    private val sentMeta = mutableListOf<Int>()

    /** Which inline field is active; null = none (typing goes to the app). */
    private var mode: String? = null
    /** What the clipboard entry editor reports as its text and selection (inlineFieldState). */
    private var editState: InlineFieldState? = null

    private lateinit var handler: KeyEventHandler

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        val context = mockk<Context>(relaxed = true)
        val clipItem = mockk<ClipData.Item>()
        every { clipItem.coerceToText(any()) } returns "clip"
        val clip = mockk<ClipData>()
        every { clip.itemCount } returns 1
        every { clip.getItemAt(0) } returns clipItem
        val clipboard = mockk<android.content.ClipboardManager>(relaxed = true)
        every { clipboard.primaryClip } returns clip
        every { context.getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard

        val editorInfo = objenesis.newInstance(EditorInfo::class.java).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        val inputConnection = recordingProxy(InputConnection::class.java, "app.") { name ->
            when (name) {
                "getTextBeforeCursor", "getTextAfterCursor" -> ""
                else -> true
            }
        }
        val receiver = recordingProxy(KeyEventHandler.IReceiver::class.java, "") { name ->
            when (name) {
                "getCurrentInputConnection" -> inputConnection
                "getCurrentEditorInfo" -> editorInfo
                "getContext" -> context
                "isClipboardEditMode" -> mode == "edit"
                "isClipboardSearchMode" -> mode == "search"
                "isClipboardTagMode" -> mode == "tag"
                "isEmojiPaneOpen" -> mode == "emoji"
                "isGifPaneOpen" -> mode == "gif"
                "inlineFieldState" -> if (mode == "edit") editState else null
                "replaceInInlineField" -> true
                else -> null
            }
        }
        handler = spyk(objenesis.newInstance(KeyEventHandler::class.java).apply {
            setField("recv", receiver)
            setField("autocap", mockk<Autocapitalisation>(relaxed = true))
            setField("mods", Pointers.Modifiers.EMPTY)
        })
        every { handler.send_key_down_up(any()) } answers { log += "app.keyDownUp(${firstArg<Int>()})" }
        every { handler.send_key_down_up(any(), any()) } answers {
            log += "app.keyDownUp(${firstArg<Int>()})"
            sentMeta += secondArg<Int>()
        }
    }

    @After
    fun teardown() {
        unmockkAll()
    }

    /**
     * Plants the state `updateMetaState` leaves behind while [meta]'s modifiers are held. With no
     * inline field the app saw them go down, so `appMetaState` holds them too; with a field open
     * they were pressed in the field and the app saw nothing (ime F7, 2026-12-03). Setting
     * `metaState` alone is a state the handler cannot reach, and it would now send the app the
     * modifiers' DOWN before the key.
     */
    private fun holdModifiers(meta: Int) {
        handler.setField("metaState", meta)
        handler.setField("appMetaState", if (mode == null) meta else 0)
    }

    /** Press [keyCode]'s key event with Ctrl held (the state `updateMetaState` leaves behind). */
    private fun ctrl(keyCode: Int, shift: Boolean = false): List<String> {
        log.clear()
        val shiftMeta = if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        holdModifiers(KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or shiftMeta)
        handler.key_up(KeyValue.keyeventKey("k", keyCode, 0), Pointers.Modifiers.EMPTY, false)
        return log.filter { !it.startsWith("is") && !it.startsWith("get") }
    }

    private fun pasteKey(): List<String> = editingKey("paste")

    /** Press [keyCode]'s key event with Shift latched or held, or with no modifier. */
    private fun navigationKey(keyCode: Int, shift: Boolean): List<String> {
        log.clear()
        holdModifiers(if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0)
        handler.key_up(KeyValue.keyeventKey("k", keyCode, 0), Pointers.Modifiers.EMPTY, false)
        return log.filter { !it.startsWith("is") && !it.startsWith("get") }
    }

    /**
     * Saga .83 and Note10+, 2026-12-01: Shift (latched or locked) + the keyboard's arrow key only
     * MOVED the caret in the clipboard entry editor, 5/5, while the same keys selected in a Chrome
     * textarea. The editor's key dispatch carried the key code alone, so Shift was dropped.
     */
    @Test
    fun shiftWithAnArrowHomeOrEndInTheClipboardEditorExtendsItsSelection() {
        mode = "edit"
        for (keyCode in listOf(
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END,
        )) {
            assertEquals(listOf("extendClipboardEditSelection($keyCode)"), navigationKey(keyCode, shift = true))
            assertEquals(listOf("dispatchKeyToClipboardEdit($keyCode)"), navigationKey(keyCode, shift = false))
        }
        // Shift + Enter stays a line break in the editor.
        assertEquals(
            listOf("dispatchKeyToClipboardEdit(${KeyEvent.KEYCODE_ENTER})"),
            navigationKey(KeyEvent.KEYCODE_ENTER, shift = true),
        )
    }

    /**
     * Maintainer decision D7, 2026-12-01: the nav key's Document Start / End corners (`doc_home`,
     * `doc_end`) go to the whole entry's start / end in the clipboard entry editor and select to
     * it with Shift. They were swallowed there before (Ctrl+Home / Ctrl+End reach only the app).
     */
    @Test
    fun documentStartAndEndInTheClipboardEditorJumpToTheEntrysEnds() {
        mode = "edit"
        assertEquals(listOf("jumpClipboardEditToEdge(false,false)"), editingKey("doc_home"))
        assertEquals(listOf("jumpClipboardEditToEdge(true,false)"), editingKey("doc_end"))
        assertEquals(listOf("jumpClipboardEditToEdge(false,true)"), editingKey("doc_home", shift = true))
        assertEquals(listOf("jumpClipboardEditToEdge(true,true)"), editingKey("doc_end", shift = true))
    }

    /**
     * Ctrl + Home / End (Ctrl with the Shift key's Home / End corners, or with Fn + an arrow) is
     * the same jump: it was read as a plain Home / End, the line's ends.
     */
    @Test
    fun ctrlHomeAndEndInTheClipboardEditorJumpToTheEntrysEnds() {
        mode = "edit"
        assertEquals(listOf("jumpClipboardEditToEdge(false,false)"), ctrl(KeyEvent.KEYCODE_MOVE_HOME))
        assertEquals(listOf("jumpClipboardEditToEdge(true,false)"), ctrl(KeyEvent.KEYCODE_MOVE_END))
        assertEquals(listOf("jumpClipboardEditToEdge(false,true)"), ctrl(KeyEvent.KEYCODE_MOVE_HOME, shift = true))
        assertEquals(listOf("jumpClipboardEditToEdge(true,true)"), ctrl(KeyEvent.KEYCODE_MOVE_END, shift = true))
        // Ctrl + an arrow is not a document jump.
        assertEquals(
            listOf("dispatchKeyToClipboardEdit(${KeyEvent.KEYCODE_DPAD_LEFT})"),
            ctrl(KeyEvent.KEYCODE_DPAD_LEFT),
        )
    }

    /** With no inline field the same keys still go to the app as Ctrl+Home / Ctrl+End. */
    @Test
    fun documentStartAndEndOutsideTheEditorStillGoToTheApp() {
        mode = null
        assertEquals(listOf("app.keyDownUp(${KeyEvent.KEYCODE_MOVE_HOME})"), editingKey("doc_home").filter { it.startsWith("app.keyDownUp") })
        assertEquals(listOf("app.keyDownUp(${KeyEvent.KEYCODE_MOVE_END})"), editingKey("doc_end").filter { it.startsWith("app.keyDownUp") })
        assertTrue(editingKey("doc_home").none { it.startsWith("jumpClipboardEditToEdge") })
        // The other inline fields stay modal: nothing reaches the app or an editor.
        for (field in listOf("search", "tag", "emoji", "gif")) {
            mode = field
            assertEquals("doc_home in $field", emptyList<String>(), editingKey("doc_home"))
        }
    }

    /**
     * r47 Note10+ (2026-12-01): with Shift latched, Document Start / End in an app's field (Chrome)
     * only moved the caret: the Ctrl+Home / Ctrl+End sent carried the Ctrl bits alone. A held
     * Shift must ride along so the app selects to the document's edge, as a hardware keyboard's
     * Shift+Ctrl+Home does.
     */
    @Test
    fun documentStartAndEndWithShiftSelectInTheApp() {
        mode = null
        sentMeta.clear()
        editingKey("doc_home", shift = true)
        editingKey("doc_end", shift = true)
        assertEquals(2, sentMeta.size)
        for (meta in sentMeta) {
            assertTrue("Shift reaches the app ($meta)", (meta and KeyEvent.META_SHIFT_ON) != 0)
            assertTrue("Ctrl still makes it the document's edge ($meta)", (meta and KeyEvent.META_CTRL_ON) != 0)
        }
        sentMeta.clear()
        editingKey("doc_home")
        assertEquals("without Shift it only moves", 0, sentMeta.single() and KeyEvent.META_SHIFT_ON)
    }

    /** Press the layout editing key named [name] (paste, undo, redo, copy …), Shift held or not. */
    private fun editingKey(name: String, shift: Boolean = false): List<String> {
        log.clear()
        holdModifiers(if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0)
        handler.key_up(KeyValue.getKeyByName(name), Pointers.Modifiers.EMPTY, false)
        return log.filter { !it.startsWith("is") && !it.startsWith("get") }
    }

    @Test
    fun ctrlShortcutsInTheClipboardEditorActOnTheEditor() {
        mode = "edit"
        assertEquals(listOf("pasteToClipboardEdit()"), ctrl(KeyEvent.KEYCODE_V))
        assertEquals(listOf("cutFromClipboardEdit()"), ctrl(KeyEvent.KEYCODE_X))
        assertEquals(listOf("selectAllClipboardEdit()"), ctrl(KeyEvent.KEYCODE_A))
        // Pixel 2026-10-14: Ctrl+Z/Y/C act on the editor like in any text field.
        assertEquals(listOf("undoClipboardEdit()"), ctrl(KeyEvent.KEYCODE_Z))
        assertEquals(listOf("redoClipboardEdit()"), ctrl(KeyEvent.KEYCODE_Y))
        assertEquals(listOf("redoClipboardEdit()"), ctrl(KeyEvent.KEYCODE_Z, shift = true))
        assertEquals(listOf("copyFromClipboardEdit()"), ctrl(KeyEvent.KEYCODE_C))
        // Shortcuts without an editor equivalent are swallowed: never sent to the app behind.
        assertEquals(emptyList<String>(), ctrl(KeyEvent.KEYCODE_W))
        assertEquals(emptyList<String>(), ctrl(KeyEvent.KEYCODE_S))
    }

    @Test
    fun undoRedoAndCopyEditingKeysInTheClipboardEditorActOnTheEditor() {
        mode = "edit"
        assertEquals(listOf("undoClipboardEdit()"), editingKey("undo"))
        assertEquals(listOf("redoClipboardEdit()"), editingKey("redo"))
        assertEquals(listOf("copyFromClipboardEdit()"), editingKey("copy"))
    }

    @Test
    fun undoAndCopyShortcutsInTheOtherInlineFieldsStaySwallowed() {
        for (field in listOf("search", "tag", "emoji", "gif")) {
            mode = field
            assertEquals(field, emptyList<String>(), ctrl(KeyEvent.KEYCODE_Z))
            assertEquals(field, emptyList<String>(), ctrl(KeyEvent.KEYCODE_Y))
            assertEquals(field, emptyList<String>(), ctrl(KeyEvent.KEYCODE_C))
            assertEquals(field, emptyList<String>(), editingKey("undo"))
            assertEquals(field, emptyList<String>(), editingKey("copy"))
        }
    }

    @Test
    fun ctrlVInASearchFieldPastesTheClipIntoThatField() {
        mode = "search"
        assertEquals(listOf("appendToClipboardSearch(clip)"), ctrl(KeyEvent.KEYCODE_V))
        assertEquals(emptyList<String>(), ctrl(KeyEvent.KEYCODE_W))
    }

    @Test
    fun thePasteKeyInASearchOrTagFieldPastesIntoThatField() {
        mode = "emoji"
        assertEquals(listOf("appendToEmojiSearch(clip)"), pasteKey())
        mode = "gif"
        assertEquals(listOf("appendToGifSearch(clip)"), pasteKey())
        mode = "tag"
        assertEquals(listOf("insertToClipboardTag(clip)"), pasteKey())
        mode = "search"
        assertEquals(listOf("appendToClipboardSearch(clip)"), pasteKey())
    }

    @Test
    fun withNoInlineFieldCtrlVStillGoesToTheApp() {
        mode = null
        assertEquals(listOf("app.keyDownUp(${KeyEvent.KEYCODE_V})"), ctrl(KeyEvent.KEYCODE_V).filter { it.startsWith("app.keyDownUp") })
    }

    // ------------------------------------ non-text keys behind an inline field (2026-12-02)

    /** Press the layout key named [name] (`action`, a slider …) with no modifier. */
    private fun press(key: KeyValue): List<String> {
        log.clear()
        holdModifiers(0)
        handler.key_up(key, Pointers.Modifiers.EMPTY, false)
        return log.filter { !it.startsWith("is") && !it.startsWith("get") && !it.startsWith("inlineFieldState") }
    }

    private fun keyEvent(keyCode: Int): List<String> = press(KeyValue.keyeventKey("k", keyCode, 0))

    /**
     * Pre-tag audit 2026-12-02: with the clipboard entry editor open, the IME action (Go /
     * Search / Send: the Enter key of a single-line action field) ran performEditorAction on the
     * app behind the panel, and Forward Delete, Tab, Esc and the page keys went to the app as key
     * events. The editor is multi-line: the action and Enter break the line, Tab inserts a tab
     * (as a multi-line EditText does), Delete removes the character after the caret (a surrogate
     * pair as one) or the selection, and the keys with no meaning there are swallowed.
     */
    @Test
    fun nonTextKeysInTheClipboardEditorActOnTheEditorOrAreSwallowed() {
        mode = "edit"
        assertEquals(listOf("dispatchKeyToClipboardEdit(${KeyEvent.KEYCODE_ENTER})"), press(KeyValue.getKeyByName("action")))
        assertEquals(listOf("insertToClipboardEdit(\t)"), keyEvent(KeyEvent.KEYCODE_TAB))

        editState = InlineFieldState("ab\uD83D\uDE00c", 2, 2, 7L)
        assertEquals(listOf("replaceInInlineField(CLIPBOARD_EDIT,2,4,)"), keyEvent(KeyEvent.KEYCODE_FORWARD_DEL))
        editState = InlineFieldState("abcd", 3, 1, 7L)
        assertEquals(listOf("replaceInInlineField(CLIPBOARD_EDIT,1,3,)"), keyEvent(KeyEvent.KEYCODE_FORWARD_DEL))
        editState = InlineFieldState("abcd", 4, 4, 7L)
        assertEquals("Delete at the end deletes nothing", emptyList<String>(), keyEvent(KeyEvent.KEYCODE_FORWARD_DEL))
        editState = null
        assertEquals("no editor view: nothing", emptyList<String>(), keyEvent(KeyEvent.KEYCODE_FORWARD_DEL))

        for (keyCode in SWALLOWED_IN_EVERY_FIELD) {
            assertEquals("key $keyCode in the editor", emptyList<String>(), keyEvent(keyCode))
        }
    }

    /**
     * The clipboard search, tag entry and emoji / GIF search fields are one-line and append-only
     * (no caret of their own) and have no submit: the action, Enter, Tab, Delete, the arrows,
     * Home / End and the page keys do nothing there. Before, every one of them reached the app
     * (Chrome's URL bar navigated, its caret moved, Delete removed a character of its text).
     */
    @Test
    fun nonTextKeysInTheSearchAndTagFieldsNeverReachTheApp() {
        for (field in listOf("search", "tag", "emoji", "gif")) {
            mode = field
            assertEquals("action in $field", emptyList<String>(), press(KeyValue.getKeyByName("action")))
            for (keyCode in SWALLOWED_IN_EVERY_FIELD + listOf(
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_FORWARD_DEL,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END,
            )) {
                assertEquals("key $keyCode in $field", emptyList<String>(), keyEvent(keyCode))
            }
        }
    }

    /** The space-bar caret slider and the selection sliders move nothing in an append-only field. */
    @Test
    fun cursorSlidersInTheSearchAndTagFieldsMoveNothing() {
        for (field in listOf("search", "tag", "emoji", "gif")) {
            mode = field
            for (slider in KeyValue.Slider.values()) {
                assertEquals("$slider in $field", emptyList<String>(), press(KeyValue.sliderKey(slider, 2)))
            }
        }
    }

    /**
     * Keys aimed at the system or the media session, not at a text field (media, volume,
     * brightness, the app-launch keys), still go out behind an inline field: a play / pause key
     * on the keyboard must keep working while the user searches the clipboard.
     */
    @Test
    fun systemAndMediaKeysStillGoOutBehindAnInlineField() {
        for (field in listOf("edit", "search", "tag", "emoji", "gif")) {
            mode = field
            for (keyCode in listOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_CALCULATOR)) {
                assertEquals("key $keyCode in $field", listOf("app.keyDownUp($keyCode)"),
                    keyEvent(keyCode).filter { it.startsWith("app.keyDownUp") })
            }
        }
    }

    /** With no inline field the same keys and the action still reach the app unchanged. */
    @Test
    fun withNoInlineFieldNonTextKeysStillGoToTheApp() {
        mode = null
        for (keyCode in SWALLOWED_IN_EVERY_FIELD + listOf(KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_DPAD_LEFT)) {
            assertEquals("key $keyCode", listOf("app.keyDownUp($keyCode)"), keyEvent(keyCode).filter { it.startsWith("app.keyDownUp") })
        }
        assertTrue(press(KeyValue.getKeyByName("action")).contains("handle_event_key(ACTION)"))
    }

    /**
     * Audit 2026-12-24, L-4: Alt+V, Meta+C or Ctrl+Alt+X is not Ctrl+V/C/X. The inline fields ran
     * the Ctrl shortcut for any of them; as an app would, they now ignore the chord, and it still
     * never reaches the app behind the panel.
     */
    @Test
    fun altAndMetaChordsAreSwallowedWithoutRunningCtrlShortcuts() {
        val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val alt = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        val meta = KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
        for (field in listOf("edit", "search", "tag", "emoji", "gif")) {
            mode = field
            for (held in listOf(alt, meta, ctrl or alt, ctrl or meta)) {
                for (code in listOf(KeyEvent.KEYCODE_V, KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_C,
                    KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_Z, KeyEvent.KEYCODE_Y)) {
                    log.clear()
                    holdModifiers(held)
                    handler.key_up(KeyValue.keyeventKey("k", code, 0), Pointers.Modifiers.EMPTY, false)
                    assertEquals("key $code with meta $held in $field", emptyList<String>(),
                        log.filter { !it.startsWith("is") && !it.startsWith("get") })
                }
            }
        }
    }

    /** A proxy that logs every call as `prefix + name(args)` and answers via [answer]. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> recordingProxy(type: Class<T>, prefix: String, answer: (String) -> Any?): T =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            log += prefix + method.name + "(" + (args?.joinToString(",") ?: "") + ")"
            val value = answer(method.name)
            when {
                value != null -> value
                method.returnType == Boolean::class.javaPrimitiveType -> false
                method.returnType == Int::class.javaPrimitiveType -> 0
                else -> null
            }
        } as T

    private fun Any.setField(name: String, value: Any?) {
        var cls: Class<*>? = javaClass
        while (cls != null) {
            try {
                val f = cls.getDeclaredField(name)
                f.isAccessible = true
                f.set(this, value)
                return
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        error("no field $name")
    }

    private companion object {
        /** Keys with no meaning in any inline field: swallowed in all five. */
        val SWALLOWED_IN_EVERY_FIELD = listOf(
            KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_INSERT, KeyEvent.KEYCODE_F5, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SCROLL_LOCK,
        )
    }
}
