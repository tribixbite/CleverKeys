package tribixbite.cleverkeys

import android.content.Context
import android.os.Handler
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import java.io.File

/**
 * r37 (Saga .83 and Note10+, release 2ccf4fd8d): with the clipboard pane's search field (or an
 * entry's edit field) owning typing, every rotation made the next letter a capital: `clip` + `x`
 * typed `clipX`, a Pinned search typed `Todo`. Logcat (`build/nov30-r37-note10/logcat-r2-todo.txt`):
 * after each rotation the Chrome textarea's input restart ran auto-capitalisation for the APP's
 * caret (`cursorCapsMode=8192`, a sentence start) and latched Shift, the pane came back with its
 * search, and the next rotation carried that Shift as a held modifier (`rotation: put back 1 held
 * modifier(s)`, `modifiers=true`).
 *
 * Pinned, mock tier:
 *  - auto-capitalisation never latches Shift while an inline field owns typing, and drops the
 *    latch it made when one takes typing over ([KeyEventHandler] with a real [Autocapitalisation]);
 *    outside one it latches as before, and a Shift the user latched stays;
 *  - a rotation carries only what the user latched or locked ([Pointers.userHeldModifiers]; the
 *    service and the pane wiring are pinned by source, as RotationUserInputWiringTest does).
 */
class InlineFieldAutocapShiftTest {

    private lateinit var recv: KeyEventHandler.IReceiver
    private lateinit var conn: InputConnection
    private lateinit var handler: KeyEventHandler
    private var searchMode = false
    private var editMode = false

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        mockkStatic(TextUtils::class)
        every { TextUtils.isEmpty(any()) } answers { (firstArg<CharSequence?>()?.length ?: 0) == 0 }

        val config = mockk<Config>(relaxed = true)
        config.autocapitalisation = true
        mockkObject(Config.Companion)
        every { Config.globalConfig() } returns config
        every { Config.globalConfigOrNull() } returns config

        conn = mockk(relaxed = true)
        // The app's caret is at a sentence start (Chrome textarea, `cursorCapsMode=8192`).
        every { conn.getCursorCapsMode(any()) } returns InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        recv = mockk(relaxed = true)
        every { recv.getHandler() } returns mockk<Handler>(relaxed = true)
        every { recv.getCurrentInputConnection() } returns conn
        every { recv.getContext() } returns mockk<Context>(relaxed = true)
        every { recv.isClipboardSearchMode() } answers { searchMode }
        every { recv.isClipboardEditMode() } answers { editMode }
        handler = KeyEventHandler(recv)
    }

    @After
    fun teardown() = unmockkAll()

    /** The app's sentence field as the field's (re)start after a rotation reports it. */
    private fun sentenceField(): EditorInfo = ObjenesisStd().newInstance(EditorInfo::class.java).apply {
        packageName = "com.android.chrome"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        initialCapsMode = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    }

    @Test
    fun outsideAnInlineFieldTheSentenceStartLatchesShift() {
        handler.started(sentenceField())
        verify { recv.set_shift_state(true, false) }
    }

    @Test
    fun theAppsSentenceStartNeverLatchesShiftIntoTheClipboardSearch() {
        searchMode = true
        handler.started(sentenceField())
        handler.onKeyboardReset() // the configuration refresh's restoreAutoCapitalisation
        verify(exactly = 0) { recv.set_shift_state(true, any()) }
        verify { recv.set_shift_state(false, false) }
    }

    /**
     * r39 (Note10+, Pixel): Chrome's empty textarea latched Shift (the field's restart), then the
     * user opened a row's edit field without a key press: once the edit is live its report drops
     * that Shift, and a restart during the edit (a rotation) never latches it again.
     */
    @Test
    fun anEntryEditDropsTheAppsSentenceStartShiftAndARestartNeverRelatchesIt() {
        handler.started(sentenceField())
        verify(exactly = 1) { recv.set_shift_state(true, false) }

        editMode = true
        handler.onInlineFieldOpened()
        verify(exactly = 1) { recv.set_shift_state(false, false) }

        handler.started(sentenceField())  // the rotation's restart, the edit still live
        handler.onKeyboardReset()
        verify(exactly = 1) { recv.set_shift_state(true, false) }
    }

        /** Source wiring: the rotation carry, the pane reopen and the clipboard's inline-field hooks. */
    @Test
    fun theRotationCarriesOnlyTheUsersModifiersAndTheReopenedSearchDropsAutocapsShift() {
        val service = File("src/main/kotlin/tribixbite/cleverkeys/CleverKeysService.kt").readText()
        // The live path's super call, not the retired-service guard's (KotlinSourceScan.withoutDestroyedGuard).
        val onConfig = KotlinSourceScan.withoutDestroyedGuard(
            service.substringAfter("override fun onConfigurationChanged(").substringAfter("{"), "onConfigurationChanged",
        ).substringBefore("super.onConfigurationChanged(")
        assertWithMessage("the carry takes the user's modifiers only")
            .that(onConfig).contains("_rotationModifiers.onConfigurationChanged(\n            currentEditorRef(), _keyboardView.userHeldModifiers()")
        val reopen = service.substringAfter("private fun reopenRotationPane()").substringBefore("\n    }\n")
        assertWithMessage("the reopened pane's restored search drops auto-capitalisation's Shift")
            .that(reopen).contains("onInlineFieldOpened()")

        val clipboard = File("src/main/kotlin/tribixbite/cleverkeys/clipboard/ClipboardManager.kt").readText()
        assertWithMessage("search tap, rotated search restore, a live edit and the tag field each report the inline field")
            .that(Regex("""onInlineFieldOpened\?\.invoke\(\)""").findAll(clipboard).count()).isEqualTo(4)
        // r39 (`oneX`): the edit reports once it is live, not from onEditModeEntered (before it is).
        assertWithMessage("the edit field reports through onEditFieldOwnsTyping")
            .that(clipboard).contains("clipboardHistoryView?.onEditFieldOwnsTyping = { onInlineFieldOpened?.invoke() }")
        val entered = clipboard.substringAfter("clipboardHistoryView?.onEditModeEntered = {").substringBefore("\n            }")
        assertWithMessage("onEditModeEntered runs before the edit is live and must not report it")
            .that(entered).doesNotContain("onInlineFieldOpened")
        val receiver = File("src/main/kotlin/tribixbite/cleverkeys/KeyboardReceiver.kt").readText()
        assertWithMessage("the receiver routes it to the service")
            .that(receiver).contains("clipboardManager.setOnInlineFieldOpened { keyboard2.onInlineFieldOpened() }")
    }
}
