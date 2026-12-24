package tribixbite.cleverkeys

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.stt.VoiceFieldKind
import tribixbite.cleverkeys.stt.VoiceTextOp

/**
 * [VoiceInputBridge]: which kind of field dictation is writing to, and what each kind receives
 * (audit 2026-12-09 row 9; voice spec FR-5, `.claude/skills/ime-key-routing/SKILL.md`).
 *
 *  - precedence: an open inline field (clipboard/emoji search) > password > terminal or remote
 *    (blind) > text. A password app with a clipboard search open dictates into the search; a
 *    password field in a terminal app is still a password field;
 *  - a password field receives nothing, and its refusal is said on the bar's password notice
 *    (the bar ignores ordinary messages in password mode);
 *  - a blind field (Termux, RustDesk, any TYPE_NULL editor) gets only committed words: the
 *    bridge drops composing operations even if the planner emitted them, and never reads it;
 *  - an inline field gets final words written into the panel's own field; the app's editor is
 *    never touched.
 *
 * Mock tier (EditorInfo, InputConnection).
 */
class VoiceInputBridgeTest {

    private val ic = mockk<InputConnection>(relaxed = true)
    private val bar = mockk<SuggestionBar>(relaxed = true)
    private val config = ObjenesisStd().newInstance(Config::class.java).apply {
        custom_terminal_packages = setOf("com.example.myshell")
    }

    private fun bridge(
        editor: EditorInfo?,
        inline: InlineTextTarget? = null,
    ) = VoiceInputBridge(
        context = mockk<Context>(relaxed = true),
        prefsProvider = { mockk(relaxed = true) },
        editorInfo = { editor },
        inputConnection = { ic },
        inlineTarget = { inline },
        suggestionBar = { bar },
        announcer = { null },
        config = { config },
        onExternalEdit = {},
    )

    private fun editor(inputType: Int, pkg: String = "com.example.notes"): EditorInfo =
        ObjenesisStd().newInstance(EditorInfo::class.java).apply {
            this.inputType = inputType
            this.packageName = pkg
        }

    private val text = InputType.TYPE_CLASS_TEXT
    private val password = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    private val webPassword = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
    private val pin = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD

    /** An inline field holding [content] with the caret at [caret]; records its replacements. */
    private class FakeInline(var content: String, var caret: Int, val accept: Boolean = true) : InlineTextTarget {
        val replaced = mutableListOf<Triple<Int, Int, String>>()
        override val field: InlineField get() = InlineField.values().first()
        override fun state(): InlineFieldState = InlineFieldState(content, caret, caret, 1L)
        override fun replace(start: Int, end: Int, text: String): Boolean {
            if (!accept) return false
            replaced += Triple(start, end, text)
            content = content.substring(0, start) + text + content.substring(end)
            caret = start + text.length
            return true
        }
    }

    // ---------------------------------------------------------------- fieldKind

    @Test
    fun fieldKindFollowsThePrecedenceInlinePasswordBlindText() {
        val inline = FakeInline("", 0)
        assertWithMessage("an open inline field wins over the app's password field")
            .that(bridge(editor(password), inline).fieldKind()).isEqualTo(VoiceFieldKind.INLINE)
        assertWithMessage("an open inline field wins over a terminal")
            .that(bridge(editor(text, "com.termux"), inline).fieldKind()).isEqualTo(VoiceFieldKind.INLINE)

        assertWithMessage("a password field in a terminal app is still a password field")
            .that(bridge(editor(password, "com.termux")).fieldKind()).isEqualTo(VoiceFieldKind.PASSWORD)
        for ((name, type) in listOf("text password" to password, "web password" to webPassword, "PIN" to pin)) {
            assertWithMessage(name).that(bridge(editor(type)).fieldKind()).isEqualTo(VoiceFieldKind.PASSWORD)
        }

        assertWithMessage("a terminal (built-in list)")
            .that(bridge(editor(text, "com.termux")).fieldKind()).isEqualTo(VoiceFieldKind.BLIND)
        assertWithMessage("RustDesk (remote input)")
            .that(bridge(editor(text, "com.carriez.flutter_hbb")).fieldKind()).isEqualTo(VoiceFieldKind.BLIND)
        assertWithMessage("a TYPE_NULL editor in any app")
            .that(bridge(editor(InputType.TYPE_NULL)).fieldKind()).isEqualTo(VoiceFieldKind.BLIND)
        assertWithMessage("a package the user listed as a terminal (Config.custom_terminal_packages)")
            .that(bridge(editor(text, "com.example.myshell")).fieldKind()).isEqualTo(VoiceFieldKind.BLIND)

        assertWithMessage("an ordinary text field")
            .that(bridge(editor(text)).fieldKind()).isEqualTo(VoiceFieldKind.TEXT)
    }

    // ----------------------------------------------------------------- password

    @Test
    fun aPasswordFieldReceivesNothing() {
        val b = bridge(editor(password))
        val ops = listOf(VoiceTextOp.SetComposing("hunter"), VoiceTextOp.Commit("hunter2"), VoiceTextOp.ClearComposing)

        assertWithMessage("apply to a password field reports failure").that(b.apply(VoiceFieldKind.PASSWORD, ops)).isFalse()
        assertWithMessage("a password field is never read").that(b.textBefore(VoiceFieldKind.PASSWORD)).isNull()
        confirmVerified(ic)
    }

    @Test
    fun theRefusalIsSaidOnThePasswordNoticeInPasswordMode() {
        every { bar.isInPasswordMode() } returns true
        bridge(editor(password)).message("Voice input is off in password fields")
        verify(exactly = 1) { bar.showPasswordModeNotice("Voice input is off in password fields", 3_500L) }
        verify(exactly = 0) { bar.showTemporaryMessage(any(), any(), any()) }
    }

    @Test
    fun outsidePasswordModeAMessageIsAnOrdinaryBarMessage() {
        every { bar.isInPasswordMode() } returns false
        bridge(editor(text)).message("No voice pack")
        verify(exactly = 1) { bar.showTemporaryMessage("No voice pack", 3_500L, true) }
        verify(exactly = 0) { bar.showPasswordModeNotice(any(), any()) }
    }

    // -------------------------------------------------------------------- blind

    @Test
    fun aBlindFieldGetsOnlyCommittedWordsEvenIfComposingOpsArrive() {
        val b = bridge(editor(text, "com.termux"))
        val ops = listOf(
            VoiceTextOp.SetComposing("hel"),
            VoiceTextOp.ClearComposing,
            VoiceTextOp.Commit("hello "),
            VoiceTextOp.SetComposing("wor"),
        )

        assertWithMessage("applied").that(b.apply(VoiceFieldKind.BLIND, ops)).isTrue()

        verifyOrder {
            ic.beginBatchEdit()
            ic.commitText("hello ", 1)
            ic.endBatchEdit()
        }
        verify(exactly = 0) { ic.setComposingText(any(), any()) }
        verify(exactly = 0) { ic.finishComposingText() }
        assertWithMessage("a blind field is never read (RustDesk reads placeholder text)")
            .that(b.textBefore(VoiceFieldKind.BLIND)).isNull()
        verify(exactly = 0) { ic.getTextBeforeCursor(any(), any()) }
    }

    @Test
    fun aTextFieldGetsTheComposingTailAndItsClear() {
        val b = bridge(editor(text))
        b.apply(
            VoiceFieldKind.TEXT,
            listOf(VoiceTextOp.SetComposing("hel"), VoiceTextOp.ClearComposing, VoiceTextOp.Commit("hello ")),
        )
        verifyOrder {
            ic.beginBatchEdit()
            ic.setComposingText("hel", 1)
            ic.setComposingText("", 1)
            ic.finishComposingText()
            ic.commitText("hello ", 1)
            ic.endBatchEdit()
        }
    }

    // ------------------------------------------------------------------- inline

    @Test
    fun anInlineFieldGetsFinalWordsAtItsCaretAndTheAppNothing() {
        val inline = FakeInline("find ", 5)
        val b = bridge(editor(text), inline)

        val applied = b.apply(
            VoiceFieldKind.INLINE,
            listOf(VoiceTextOp.SetComposing("rec"), VoiceTextOp.Commit("recipe"), VoiceTextOp.ClearComposing, VoiceTextOp.Commit(" ideas")),
        )

        assertWithMessage("applied").that(applied).isTrue()
        assertWithMessage("only the commits, each at the caret the previous one left")
            .that(inline.replaced).containsExactly(Triple(5, 5, "recipe"), Triple(11, 11, " ideas")).inOrder()
        assertWithMessage("inline text").that(inline.content).isEqualTo("find recipe ideas")
        assertWithMessage("the text before an inline caret comes from the inline field")
            .that(b.textBefore(VoiceFieldKind.INLINE)).isEqualTo("find recipe ideas")
        confirmVerified(ic)
    }

    @Test
    fun aRefusedInlineWriteOrAClosedInlineFieldReportsFailure() {
        val refusing = FakeInline("x", 1, accept = false)
        assertWithMessage("the field refused the range")
            .that(bridge(editor(text), refusing).apply(VoiceFieldKind.INLINE, listOf(VoiceTextOp.Commit("a"))))
            .isFalse()
        assertWithMessage("the inline field closed before the result arrived")
            .that(bridge(editor(text), inline = null).apply(VoiceFieldKind.INLINE, listOf(VoiceTextOp.Commit("a"))))
            .isFalse()
        confirmVerified(ic)
    }

    // ---------------------------------------------- the field it started in (2026-12-24)

    /** A bridge whose editor, connection and inline field can change under a running dictation. */
    private inner class Live(var editor: EditorInfo?, var conn: InputConnection? = ic, var inline: InlineTextTarget? = null) {
        val bridge = VoiceInputBridge(
            context = mockk<Context>(relaxed = true),
            prefsProvider = { mockk(relaxed = true) },
            editorInfo = { editor },
            inputConnection = { conn },
            inlineTarget = { inline },
            suggestionBar = { bar },
            announcer = { null },
            config = { config },
            onExternalEdit = {},
        )
    }

    private class NamedInline(override val field: InlineField, private val session: Long) : InlineTextTarget {
        val written = StringBuilder()
        override fun state() = InlineFieldState(written.toString(), written.length, written.length, session)
        override fun replace(start: Int, end: Int, text: String): Boolean { written.append(text); return true }
    }

    @Test
    fun aFieldThatBecameAPasswordFieldGetsNoDictatedText() {
        val live = Live(editor(text))
        live.editor = editor(password)
        for (kind in listOf(VoiceFieldKind.TEXT, VoiceFieldKind.BLIND)) {
            assertWithMessage("$kind applied").that(live.bridge.apply(kind, listOf(VoiceTextOp.Commit("secret")))).isFalse()
        }
        confirmVerified(ic)
    }

    @Test
    fun theAppGetsNoDictatedTextWhileAnInlineFieldOwnsTyping() {
        val live = Live(editor(text), inline = NamedInline(InlineField.EMOJI_SEARCH, 1))
        assertThat(live.bridge.apply(VoiceFieldKind.TEXT, listOf(VoiceTextOp.Commit("cat")))).isFalse()
        confirmVerified(ic)
        // Only the underline may still go: it adds and removes nothing.
        assertThat(live.bridge.apply(VoiceFieldKind.TEXT, listOf(VoiceTextOp.FinishComposing))).isTrue()
        verify(exactly = 1) { ic.finishComposingText() }
        verify(exactly = 0) { ic.setComposingText(any(), any()) }
    }

    @Test
    fun theFieldTokenChangesWithTheEditorAndItsConnection() {
        val live = Live(editor(text))
        val started = live.bridge.fieldToken(VoiceFieldKind.TEXT)
        assertThat(started).isNotNull()
        assertWithMessage("same field").that(live.bridge.fieldToken(VoiceFieldKind.TEXT)).isEqualTo(started)

        live.conn = mockk(relaxed = true)
        assertWithMessage("another connection").that(live.bridge.fieldToken(VoiceFieldKind.TEXT)).isNotEqualTo(started)
        live.conn = ic
        live.editor = editor(password)
        assertWithMessage("another input type").that(live.bridge.fieldToken(VoiceFieldKind.TEXT)).isNotEqualTo(started)
        live.editor = editor(text, "com.example.other")
        assertWithMessage("another app").that(live.bridge.fieldToken(VoiceFieldKind.TEXT)).isNotEqualTo(started)
        live.conn = null
        assertWithMessage("no connection").that(live.bridge.fieldToken(VoiceFieldKind.TEXT)).isNull()
    }

    @Test
    fun theInlineTokenNamesTheFieldAndItsView() {
        val live = Live(editor(text), inline = NamedInline(InlineField.EMOJI_SEARCH, 1))
        val started = live.bridge.fieldToken(VoiceFieldKind.INLINE)
        assertThat(started).isNotNull()
        live.inline!!.replace(0, 0, "typing in it changes nothing")
        assertWithMessage("same inline field").that(live.bridge.fieldToken(VoiceFieldKind.INLINE)).isEqualTo(started)
        live.inline = NamedInline(InlineField.CLIPBOARD_EDIT, 1)
        assertWithMessage("another field").that(live.bridge.fieldToken(VoiceFieldKind.INLINE)).isNotEqualTo(started)
        live.inline = NamedInline(InlineField.EMOJI_SEARCH, 2)
        assertWithMessage("another view of it").that(live.bridge.fieldToken(VoiceFieldKind.INLINE)).isNotEqualTo(started)
        live.inline = null
        assertWithMessage("closed").that(live.bridge.fieldToken(VoiceFieldKind.INLINE)).isNull()
    }
}
