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

    /** Press [keyCode]'s key event with Ctrl held (the state `updateMetaState` leaves behind). */
    private fun ctrl(keyCode: Int, shift: Boolean = false): List<String> {
        log.clear()
        val shiftMeta = if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        handler.setField("metaState", KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or shiftMeta)
        handler.key_up(KeyValue.keyeventKey("k", keyCode, 0), Pointers.Modifiers.EMPTY, false)
        return log.filter { !it.startsWith("is") && !it.startsWith("get") }
    }

    private fun pasteKey(): List<String> = editingKey("paste")

    /** Press [keyCode]'s key event with Shift latched or held, or with no modifier. */
    private fun navigationKey(keyCode: Int, shift: Boolean): List<String> {
        log.clear()
        handler.setField("metaState", if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0)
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
        handler.setField("metaState", if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0)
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
}
