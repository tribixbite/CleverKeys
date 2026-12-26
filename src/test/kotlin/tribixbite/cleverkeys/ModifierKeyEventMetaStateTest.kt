package tribixbite.cleverkeys

import android.os.Handler
import android.text.InputType
import android.util.Log
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import java.lang.reflect.Field
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd

/**
 * The key events that tell the editor a modifier went down or up carry the meta state a hardware
 * keyboard gives them: a modifier's DOWN includes its own bit, its UP no longer does.
 *
 * Maintainer 2026-11-23, RustDesk: after Shift or Ctrl was used once, the remote machine saw it
 * held for all later input. The UP for KEYCODE_CTRL_LEFT went out with META_CTRL_ON still set.
 * Flutter (RustDesk's UI) keeps its modifier state in step with each event's meta state: an UP of
 * Left-Ctrl whose meta state still says "Ctrl" made it synthesise a press of Right-Ctrl, which
 * nothing released while the typing arrived as text (Flutter `KeyEmbedderResponder`
 * synchronizePressingKey; Flutter added a virtual-keyboard exception on 2026-04-29, #185292,
 * after RustDesk's builds). A physical keyboard clears the bit on the UP; so do we now.
 *
 * The modifier's own events are not edits, so auto-capitalisation is not told about them: with
 * the bit cleared, the Shift key's UP would otherwise read as typing and latch Shift again.
 *
 * Inline fields (ime F7, pre-tag audit 2026-12-02, r49 Saga): a modifier used while the clipboard
 * search / entry editor / tag entry or the emoji / GIF search owns typing belongs to that field,
 * and the app behind the panel saw its DOWN/UP pair (Chrome logged a `Shift` keydown for a capital
 * typed into the clipboard search). The pair now stays in the keyboard, with one hard exception
 * that the tests below pin from both sides: the app gets a modifier's UP exactly when it got that
 * modifier's DOWN, whichever of the two owned typing at each moment, and no event the app
 * receives names a modifier it did not see go down.
 *
 * Mock tier: [KeyEventHandler] allocated without its constructor, the private `postKeyEvent`
 * (the one place a KeyEvent is built and sent) replaced by a recorder (android.jar's KeyEvent
 * constructor is a stub).
 */
class ModifierKeyEventMetaStateTest {

    private data class Sent(val action: Int, val code: Int, val meta: Int)

    private val sent = mutableListOf<Sent>()
    private lateinit var handler: KeyEventHandler
    private val autocap = mockk<Autocapitalisation>(relaxed = true)

    /** Relaxed: every inline-field mode answers false until a test opens one. */
    private val recv = mockk<KeyEventHandler.IReceiver>(relaxed = true)

    private val shift = KeyValue.getKeyByName("shift")
    private val ctrl = KeyValue.getKeyByName("ctrl")
    private val alt = KeyValue.getKeyByName("alt")
    private val meta = KeyValue.getKeyByName("meta")

    private fun mods(vararg held: KeyValue): Pointers.Modifiers =
        Pointers.Modifiers.ofArray(arrayOf<KeyValue?>(*held), held.size)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        handler = spyk(ObjenesisStd().newInstance(KeyEventHandler::class.java).apply {
            setField("mods", Pointers.Modifiers.EMPTY)
            setField("autocap", autocap)
            setField("recv", recv)
        })
        every { handler["postKeyEvent"](any<Int>(), any<Int>(), any<Int>()) } answers {
            sent += Sent(arg(0), arg(1), arg(2))
            true
        }
    }

    @After
    fun tearDown() = unmockkAll()

    private fun up(code: Int) = sent.single { it.action == KeyEvent.ACTION_UP && it.code == code }
    private fun down(code: Int) = sent.single { it.action == KeyEvent.ACTION_DOWN && it.code == code }

    @Test
    fun ctrlsUpNoLongerSaysCtrlIsHeld() {
        handler.mods_changed(mods(ctrl))
        handler.mods_changed(Pointers.Modifiers.EMPTY)

        assertWithMessage("Ctrl's DOWN carries Ctrl")
            .that(down(KeyEvent.KEYCODE_CTRL_LEFT).meta and KeyEvent.META_CTRL_ON).isEqualTo(KeyEvent.META_CTRL_ON)
        assertWithMessage("Ctrl's UP must not: a Flutter app then presses Right-Ctrl for good")
            .that(up(KeyEvent.KEYCODE_CTRL_LEFT).meta and CTRL_BITS).isEqualTo(0)
    }

    @Test
    fun shiftAltAndMetaGoUpTheSameWay() {
        for ((kv, code, bits) in listOf(
            Triple(shift, KeyEvent.KEYCODE_SHIFT_LEFT, SHIFT_BITS),
            Triple(alt, KeyEvent.KEYCODE_ALT_LEFT, ALT_BITS),
            Triple(meta, KeyEvent.KEYCODE_META_LEFT, META_BITS),
        )) {
            sent.clear()
            handler.mods_changed(mods(kv))
            handler.mods_changed(Pointers.Modifiers.EMPTY)
            assertWithMessage("${kv.getString()} DOWN").that(down(code).meta and bits).isNotEqualTo(0)
            assertWithMessage("${kv.getString()} UP").that(up(code).meta and bits).isEqualTo(0)
        }
    }

    @Test
    fun releasingCtrlWhileShiftStaysKeepsShiftInTheUp() {
        handler.mods_changed(mods(shift, ctrl))
        handler.mods_changed(mods(shift))

        val ctrlUp = up(KeyEvent.KEYCODE_CTRL_LEFT)
        assertThat(ctrlUp.meta and CTRL_BITS).isEqualTo(0)
        assertWithMessage("Shift is still held").that(ctrlUp.meta and KeyEvent.META_SHIFT_ON).isEqualTo(KeyEvent.META_SHIFT_ON)
    }

    @Test
    fun aLetterTypedWithCtrlHeldStillCarriesCtrl() {
        handler.mods_changed(mods(ctrl))
        handler.send_key_down_up(KeyEvent.KEYCODE_A)
        val a = sent.filter { it.code == KeyEvent.KEYCODE_A }
        assertThat(a).hasSize(2)
        assertThat(a.all { (it.meta and KeyEvent.META_CTRL_ON) != 0 }).isTrue()
    }

    @Test
    fun autoCapitalisationHearsTheLetterButNotTheModifier() {
        handler.mods_changed(mods(shift))
        handler.send_key_down_up(KeyEvent.KEYCODE_A)
        handler.mods_changed(Pointers.Modifiers.EMPTY)
        verify(exactly = 1) { autocap.event_sent(KeyEvent.KEYCODE_A, any()) }
        verify(exactly = 0) { autocap.event_sent(KeyEvent.KEYCODE_SHIFT_LEFT, any()) }
    }

    // ---------------------------------------------------------------------------------------
    // Inline fields (ime F7)
    // ---------------------------------------------------------------------------------------

    /** The five inline fields, each as the receiver flag that says it owns typing. */
    private val inlineFields: List<Pair<String, (Boolean) -> Unit>> = listOf(
        "clipboard search" to { open -> every { recv.isClipboardSearchMode() } returns open },
        "clipboard entry editor" to { open -> every { recv.isClipboardEditMode() } returns open },
        "clipboard tag entry" to { open -> every { recv.isClipboardTagMode() } returns open },
        "emoji search" to { open -> every { recv.isEmojiPaneOpen() } returns open },
        "GIF search" to { open -> every { recv.isGifPaneOpen() } returns open },
    )

    private fun openClipboardSearch() = every { recv.isClipboardSearchMode() } returns true
    private fun closeClipboardSearch() = every { recv.isClipboardSearchMode() } returns false

    @Test
    fun aModifierUsedInsideAnInlineFieldNeverReachesTheAppBehindIt() {
        for ((field, setOpen) in inlineFields) {
            setOpen(true)
            for (kv in listOf(shift, ctrl, alt, meta)) {
                // What a capital letter or a chord does: the modifier goes down before the key
                // and up after it (KeyEventHandler.key_up brackets the key the same way).
                handler.mods_changed(mods(kv))
                handler.mods_changed(Pointers.Modifiers.EMPTY)
                assertWithMessage("${kv.getString()} pressed and released in the $field must not send the app a key event")
                    .that(sent).isEmpty()
            }
            setOpen(false)
        }
    }

    /**
     * The other half of F7, and the reason a plain "send nothing while a field is open" is wrong:
     * Ctrl locked in the app, then the clipboard pane's search opened, then Ctrl released. Without
     * its UP the app holds Ctrl for all later input (the 2026-11-23 stuck modifier).
     */
    @Test
    fun aModifierTheAppSawGoDownStillGetsItsUpAfterAnInlineFieldOpens() {
        for ((kv, code, bits) in listOf(
            Triple(ctrl, KeyEvent.KEYCODE_CTRL_LEFT, CTRL_BITS),
            Triple(shift, KeyEvent.KEYCODE_SHIFT_LEFT, SHIFT_BITS),
            Triple(alt, KeyEvent.KEYCODE_ALT_LEFT, ALT_BITS),
            Triple(meta, KeyEvent.KEYCODE_META_LEFT, META_BITS),
        )) {
            sent.clear()
            handler.mods_changed(mods(kv))
            openClipboardSearch()
            handler.mods_changed(Pointers.Modifiers.EMPTY)
            closeClipboardSearch()

            assertWithMessage("${kv.getString()}: the app saw the DOWN, so it must get the UP although a field opened in between")
                .that(sent.map { it.action to it.code })
                .containsExactly(KeyEvent.ACTION_DOWN to code, KeyEvent.ACTION_UP to code).inOrder()
            assertWithMessage("${kv.getString()} UP no longer names the modifier").that(sent.last().meta and bits).isEqualTo(0)
        }
    }

    /**
     * Ctrl held from the app, the field opens, Shift is pressed for a capital in the field, Ctrl
     * is released. The app never saw Shift go down, so Ctrl's UP must not say Shift is held: a
     * Flutter app would press Shift itself and nothing would release it.
     */
    @Test
    fun anUpSentToTheAppNeverNamesAModifierPressedInsideTheField() {
        handler.mods_changed(mods(ctrl))
        openClipboardSearch()
        handler.mods_changed(mods(ctrl, shift))
        handler.mods_changed(mods(shift))
        handler.mods_changed(Pointers.Modifiers.EMPTY)

        assertWithMessage("only Ctrl's own pair reaches the app; Shift lived and died in the field")
            .that(sent.map { it.action to it.code })
            .containsExactly(
                KeyEvent.ACTION_DOWN to KeyEvent.KEYCODE_CTRL_LEFT,
                KeyEvent.ACTION_UP to KeyEvent.KEYCODE_CTRL_LEFT,
            ).inOrder()
        assertWithMessage("Ctrl's UP names a Shift the app never saw go down")
            .that(up(KeyEvent.KEYCODE_CTRL_LEFT).meta).isEqualTo(0)
    }

    /** Pressed in the field, released after the pane closed: the app saw no DOWN, so it gets no UP. */
    @Test
    fun aModifierPressedInTheFieldAndReleasedAfterItClosedSendsNoOrphanUp() {
        openClipboardSearch()
        handler.mods_changed(mods(shift))
        closeClipboardSearch()
        handler.mods_changed(Pointers.Modifiers.EMPTY)

        assertWithMessage("an UP without a DOWN reached the app").that(sent).isEmpty()
    }

    /**
     * Ctrl locked while the field was open and still locked when the pane closes: the next key
     * goes to the app with Ctrl in its meta state, so the app must first see Ctrl go down (else a
     * Flutter app presses it itself and our later UP, which we would not send, never releases it).
     */
    @Test
    fun aModifierStillHeldWhenTheFieldClosesGoesDownBeforeTheNextKeyAndUpAfterIt() {
        openClipboardSearch()
        handler.mods_changed(mods(ctrl))
        assertThat(sent).isEmpty()
        closeClipboardSearch()

        // The next key press: key_up brings the modifiers up to date before it sends the key.
        handler.mods_changed(mods(ctrl))
        handler.send_key_down_up(KeyEvent.KEYCODE_A)
        handler.mods_changed(Pointers.Modifiers.EMPTY)

        assertWithMessage("Ctrl DOWN, the key with Ctrl, Ctrl UP: in that order, once each")
            .that(sent.map { it.action to it.code })
            .containsExactly(
                KeyEvent.ACTION_DOWN to KeyEvent.KEYCODE_CTRL_LEFT,
                KeyEvent.ACTION_DOWN to KeyEvent.KEYCODE_A,
                KeyEvent.ACTION_UP to KeyEvent.KEYCODE_A,
                KeyEvent.ACTION_UP to KeyEvent.KEYCODE_CTRL_LEFT,
            ).inOrder()
        assertThat(sent[0].meta and CTRL_BITS).isEqualTo(CTRL_BITS)
        assertThat(sent[1].meta and KeyEvent.META_CTRL_ON).isEqualTo(KeyEvent.META_CTRL_ON)
        assertThat(sent[3].meta).isEqualTo(0)
    }

    /**
     * A system key (volume, media) still goes to the app from behind an inline field
     * (InlineFieldKeyPolicy). It carries the modifiers the APP saw, not a Shift latched for the field.
     */
    @Test
    fun aSystemKeySentFromBehindAnInlineFieldCarriesOnlyTheModifiersTheAppSaw() {
        handler.mods_changed(mods(ctrl))
        openClipboardSearch()
        handler.mods_changed(mods(ctrl, shift))
        sent.clear()

        handler.send_key_down_up(KeyEvent.KEYCODE_VOLUME_UP)

        assertThat(sent.map { it.code }).containsExactly(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_UP)
        for (event in sent) {
            assertWithMessage("Ctrl was pressed in the app and is still held").that(event.meta and CTRL_BITS).isEqualTo(CTRL_BITS)
            assertWithMessage("Shift was pressed in the field: the app never saw it").that(event.meta and SHIFT_BITS).isEqualTo(0)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Chords the keyboard synthesises (audit 2026-12-24, H-10)
    // ---------------------------------------------------------------------------------------

    private fun sequence() = sent.map { Triple(it.action, it.code, it.meta) }

    private fun chord(code: Int, meta: Int) {
        handler.send_key_down_up(code, meta)
    }

    /**
     * A chord no held modifier explains (delete_last_word's Ctrl+Backspace in a terminal): the app
     * sees Ctrl go down first and up last, as from a hardware keyboard. Without the pair Flutter
     * pressed Ctrl itself from the meta state and nothing ever released it.
     */
    @Test
    fun aSynthesisedChordPressesAndReleasesItsModifierAroundTheKey() {
        chord(KeyEvent.KEYCODE_W, CTRL_BITS)

        assertThat(sequence()).containsExactly(
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, CTRL_BITS),
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_W, CTRL_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_W, CTRL_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0),
        ).inOrder()
        verify(exactly = 1) { autocap.event_sent(any(), any()) }
    }

    @Test
    fun aTwoModifierChordNestsItsModifiers() {
        chord(KeyEvent.KEYCODE_Z, CTRL_BITS or SHIFT_BITS)

        assertThat(sequence()).containsExactly(
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, CTRL_BITS),
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, CTRL_BITS or SHIFT_BITS),
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, CTRL_BITS or SHIFT_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_Z, CTRL_BITS or SHIFT_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, CTRL_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0),
        ).inOrder()
    }

    /** Latched and locked modifiers alike: the app saw their DOWN, so the sequence is the old one. */
    @Test
    fun aModifierTheAppAlreadySawIsNeitherPressedAgainNorReleasedByAChord() {
        handler.mods_changed(mods(ctrl))
        sent.clear()

        chord(KeyEvent.KEYCODE_A, CTRL_BITS)

        assertThat(sequence()).containsExactly(
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, CTRL_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, CTRL_BITS),
        ).inOrder()

        sent.clear()
        handler.mods_changed(Pointers.Modifiers.EMPTY)
        assertWithMessage("its own release still reaches the app").that(sequence())
            .containsExactly(Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0))
    }

    @Test
    fun aChordKeepsAModifierTheUserHolds() {
        handler.mods_changed(mods(shift))
        sent.clear()

        chord(KeyEvent.KEYCODE_V, CTRL_BITS or SHIFT_BITS)

        assertThat(sequence()).containsExactly(
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, CTRL_BITS or SHIFT_BITS),
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_V, CTRL_BITS or SHIFT_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_V, CTRL_BITS or SHIFT_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, SHIFT_BITS),
        ).inOrder()
    }

    /**
     * Shift locked, then Undo: an app that keeps its own record of the keys (a remote desktop) saw
     * Ctrl+Shift+Z, a redo (audit 2026-12-25, 2.6).
     */
    @Test
    fun aHeldModifierTheChordDoesNotHaveIsReleasedAroundIt() {
        handler.mods_changed(mods(shift))
        sent.clear()

        chord(KeyEvent.KEYCODE_Z, CTRL_BITS)

        assertThat(sequence()).containsExactly(
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0),
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, CTRL_BITS),
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, CTRL_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_Z, CTRL_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0),
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, SHIFT_BITS),
        ).inOrder()
        verify(exactly = 0) { autocap.event_sent(KeyEvent.KEYCODE_SHIFT_LEFT, any()) }

        sent.clear()
        handler.mods_changed(Pointers.Modifiers.EMPTY)
        assertWithMessage("the lock is still the app's to see end").that(sequence())
            .containsExactly(Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0))
    }

    /** Several held, one of them in the chord: that one stays down, the others come back in reverse. */
    @Test
    fun onlyTheModifiersOutsideTheChordAreReleasedAndTheyNest() {
        handler.mods_changed(mods(ctrl, alt, shift))
        sent.clear()

        chord(KeyEvent.KEYCODE_DPAD_LEFT, CTRL_BITS)

        assertThat(sequence()).containsExactly(
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ALT_LEFT, CTRL_BITS or SHIFT_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, CTRL_BITS),
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, CTRL_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT, CTRL_BITS),
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, CTRL_BITS or SHIFT_BITS),
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ALT_LEFT, CTRL_BITS or SHIFT_BITS or ALT_BITS),
        ).inOrder()
    }

    /** Selecting with a held Shift: the arrow's own meta state has it, so it is never released. */
    @Test
    fun shiftAndAnArrowKeepsShiftDown() {
        handler.mods_changed(mods(shift))
        sent.clear()
        handler.send_key_down_up(KeyEvent.KEYCODE_DPAD_RIGHT)

        assertThat(sequence()).containsExactly(
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, SHIFT_BITS),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT, SHIFT_BITS),
        ).inOrder()
    }

    /** Plain keys, a held Shift included, keep today's two events: terminals count on them. */
    @Test
    fun aKeyWithoutModifiersSendsOnlyItself() {
        handler.mods_changed(mods(shift))
        sent.clear()
        chord(KeyEvent.KEYCODE_DEL, 0)

        assertThat(sequence()).containsExactly(
            Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, 0),
            Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL, 0),
        ).inOrder()
    }

    private fun backspaceWith(held: Pointers.Modifiers, pkg: String): List<Int> {
        // Backspace asks for its two undo settings; both are off in a bare mock.
        mockkObject(Config.Companion)
        val config = mockk<Config>(relaxed = true)
        every { Config.globalConfig() } returns config
        every { Config.globalConfigOrNull() } returns config
        every { recv.getCurrentEditorInfo() } returns ObjenesisStd().newInstance(EditorInfo::class.java).apply {
            packageName = pkg
            inputType = InputType.TYPE_CLASS_TEXT
        }
        handler.mods_changed(held)
        sent.clear()
        handler.key_up(KeyValue.getKeyByName("backspace"), held, false)
        return sent.filter { it.code == KeyEvent.KEYCODE_DEL }.map { it.meta }
    }

    /** rc.4, Note10+: a Compose field ignores Shift+Backspace, so Shift after `abc. ` ate the first press. */
    @Test
    fun aShiftForTheNextLetterIsNotPartOfBackspace() {
        assertThat(backspaceWith(mods(shift), "com.example.notes")).containsExactly(0, 0)
        // Auto-capitalisation sees a plain deletion and asks the editor again.
        verify { autocap.event_sent(KeyEvent.KEYCODE_DEL, 0) }
    }

    @Test
    fun terminalsAndChordsKeepTheirShiftOnBackspace() {
        assertWithMessage("a terminal").that(backspaceWith(mods(shift), "com.termux")).containsExactly(SHIFT_BITS, SHIFT_BITS)
        assertWithMessage("Ctrl+Shift").that(backspaceWith(mods(ctrl, shift), "com.example.notes"))
            .containsExactly(CTRL_BITS or SHIFT_BITS, CTRL_BITS or SHIFT_BITS)
        assertWithMessage("Ctrl").that(backspaceWith(mods(ctrl), "com.example.notes")).containsExactly(CTRL_BITS, CTRL_BITS)
    }

    /** No connection: nobody saw the DOWN, so nothing is recorded as held in the app. */
    @Test
    fun aChordWithNoConnectionLeavesNoModifierBehind() {
        every { handler["postKeyEvent"](any<Int>(), any<Int>(), any<Int>()) } answers { false }
        chord(KeyEvent.KEYCODE_W, CTRL_BITS)
        every { handler["postKeyEvent"](any<Int>(), any<Int>(), any<Int>()) } answers {
            sent += Sent(arg(0), arg(1), arg(2))
            true
        }

        chord(KeyEvent.KEYCODE_A, 0)
        assertThat(sequence().map { it.second }).containsExactly(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_A)
    }

    // ---------------------------------------------------------------------------------------
    // Macros (audit 2026-12-24, L-3): their steps run 33 ms apart, so the world can change
    // between two of them.
    // ---------------------------------------------------------------------------------------

    /** The macro steps posted and not run yet. */
    private val steps = ArrayDeque<Runnable>()

    /** Auto-capitalisation as the macros and the field start leave it. */
    private var autocapOn = true

    private fun editor(pkg: String, id: Int): EditorInfo = ObjenesisStd().newInstance(EditorInfo::class.java).apply {
        packageName = pkg
        fieldId = id
        inputType = InputType.TYPE_CLASS_TEXT
    }

    private fun prepareMacros(info: EditorInfo) {
        val main = mockk<Handler>(relaxed = true)
        every { main.postDelayed(any(), any()) } answers { steps += firstArg<Runnable>(); true }
        every { recv.getHandler() } returns main
        every { recv.getCurrentEditorInfo() } returns info
        every { autocap.pause() } answers { autocapOn.also { autocapOn = false } }
        every { autocap.unpause(any()) } answers { autocapOn = firstArg() }
    }

    /** The user or the app opens [info]; its auto-capitalisation starts [on]. */
    private fun startField(info: EditorInfo, on: Boolean) {
        every { recv.getCurrentEditorInfo() } returns info
        every { autocap.started(any(), any()) } answers { autocapOn = on }
        handler.started(info)
    }

    private fun macro(vararg codes: Int): KeyValue =
        KeyValue.makeMacro("m", Array(codes.size) { KeyValue.keyeventKey("k", codes[it], 0) }, 0)

    private fun runStep() = steps.removeFirst().run()
    private fun runAllSteps() { while (steps.isNotEmpty()) runStep() }
    private fun codesPressed() = sent.filter { it.action == KeyEvent.ACTION_DOWN }.map { it.code }

    @Test
    fun macroAbortsRemainingStepsAndLeavesAutocapToTheNewAppsField() {
        prepareMacros(editor("com.example.notes", 1))
        handler.key_up(macro(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_C), Pointers.Modifiers.EMPTY, false)
        startField(editor("com.example.bank", 7), on = false)
        runAllSteps()

        assertWithMessage("the rest of the macro was typed into another app").that(codesPressed()).containsExactly(KeyEvent.KEYCODE_A)
        assertWithMessage("the new field has no auto-capitalisation; the macro's end turned it on").that(autocapOn).isFalse()
    }

    /** The switch may be noticed by the step before the framework starts the new field. */
    @Test
    fun aMacroStepStopsWhenTheConnectionIsAlreadyAnotherApps() {
        prepareMacros(editor("com.example.notes", 1))
        handler.key_up(macro(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_B), Pointers.Modifiers.EMPTY, false)
        every { recv.getCurrentEditorInfo() } returns editor("com.example.bank", 7)
        runAllSteps()

        assertThat(codesPressed()).containsExactly(KeyEvent.KEYCODE_A)
        assertWithMessage("auto-capitalisation is not left paused").that(autocapOn).isTrue()
    }

    /** One-time-code boxes move the focus after every digit: another field of the same app goes on. */
    @Test
    fun aMacroOverOneTimeCodeBoxesFillsThemAll() {
        prepareMacros(editor("com.example.notes", 1))
        handler.key_up(macro(KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3), Pointers.Modifiers.EMPTY, false)
        startField(editor("com.example.notes", 2), on = false)
        runStep()
        startField(editor("com.example.notes", 3), on = false)
        runAllSteps()

        assertThat(codesPressed()).containsExactly(KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3).inOrder()
        assertWithMessage("a code box has no auto-capitalisation").that(autocapOn).isFalse()
    }

    /** A login macro (name, Tab, password) moves on by itself: the field it opens gets the rest. */
    @Test
    fun aMacroThatTabsToTheNextFieldKeepsGoingThere() {
        prepareMacros(editor("com.example.notes", 1))
        handler.key_up(macro(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_C), Pointers.Modifiers.EMPTY, false)
        runStep()
        startField(editor("com.example.notes", 2), on = true)
        runAllSteps()

        assertThat(codesPressed()).containsExactly(
            KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_C).inOrder()
        assertWithMessage("the new field's auto-capitalisation runs again at the end").that(autocapOn).isTrue()
    }

    /** An app that restarts its own field on every change (React Native) must not cut a macro short. */
    @Test
    fun aRestartOfTheSameFieldKeepsTheMacroAndItsAutocapPause() {
        prepareMacros(editor("com.example.notes", 1))
        handler.key_up(macro(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_C), Pointers.Modifiers.EMPTY, false)
        startField(editor("com.example.notes", 1), on = true)
        assertWithMessage("auto-capitalisation stays paused for the steps left").that(autocapOn).isFalse()
        runAllSteps()

        assertThat(codesPressed()).containsExactly(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_C).inOrder()
        assertThat(autocapOn).isTrue()
    }

    /**
     * A macro runs without the modifiers the user holds. They were pressed again after its first
     * step, so every later step released and pressed them, and an app that tracks modifiers saw a
     * burst of Ctrl taps; a cursor slider step even ran with them held.
     */
    @Test
    fun macroKeepsUserModifiersQuietAcrossDelayedSteps() {
        prepareMacros(editor("com.example.notes", 1))
        handler.mods_changed(mods(ctrl))
        handler.key_up(macro(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_C), mods(ctrl), false)
        handler.mods_changed(mods(ctrl)) // Keyboard2View after the release: the lock is still on
        runAllSteps()

        val ctrlEvents = sent.filter { it.code == KeyEvent.KEYCODE_CTRL_LEFT }.map { it.action }
        assertWithMessage("Ctrl: held, released for the macro, held again after it").that(ctrlEvents)
            .containsExactly(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP, KeyEvent.ACTION_DOWN).inOrder()
        assertWithMessage("no step carries Ctrl")
            .that(sent.filter { it.code != KeyEvent.KEYCODE_CTRL_LEFT }.all { it.meta == 0 }).isTrue()
        assertThat(sent.last().code).isEqualTo(KeyEvent.KEYCODE_CTRL_LEFT)
    }

    /** A latched Ctrl is spent by the macro key: it must not come back when the macro ends. */
    @Test
    fun aModifierReleasedDuringAMacroStaysReleased() {
        prepareMacros(editor("com.example.notes", 1))
        handler.mods_changed(mods(ctrl))
        handler.key_up(macro(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_B), mods(ctrl), false)
        handler.mods_changed(Pointers.Modifiers.EMPTY)
        runAllSteps()

        assertThat(sent.filter { it.code == KeyEvent.KEYCODE_CTRL_LEFT }.map { it.action })
            .containsExactly(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).inOrder()
    }

    /** The second macro found auto-capitalisation paused by the first, and paused it for good. */
    @Test
    fun overlappingMacrosBothFinishAndAutocapComesBack() {
        prepareMacros(editor("com.example.notes", 1))
        handler.key_up(macro(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_B), Pointers.Modifiers.EMPTY, false)
        handler.key_up(macro(KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_D), Pointers.Modifiers.EMPTY, false)
        runAllSteps()

        assertThat(codesPressed()).containsExactly(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_D)
        assertWithMessage("auto-capitalisation after both macros").that(autocapOn).isTrue()
    }

    private fun Any.setField(name: String, value: Any?) {
        var type: Class<*>? = javaClass
        var field: Field? = null
        while (type != null && field == null) {
            field = type.declaredFields.firstOrNull { it.name == name }
            type = type.superclass
        }
        requireNotNull(field) { "no field $name on ${javaClass.name}" }.apply { isAccessible = true }.set(this, value)
    }

    private companion object {
        const val CTRL_BITS = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        const val SHIFT_BITS = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        const val ALT_BITS = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        const val META_BITS = KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON
    }
}
