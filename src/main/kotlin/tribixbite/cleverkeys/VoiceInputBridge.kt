package tribixbite.cleverkeys

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import tribixbite.cleverkeys.stt.MicPermissionActivity
import tribixbite.cleverkeys.stt.VoiceFieldKind
import tribixbite.cleverkeys.stt.VoiceHost
import tribixbite.cleverkeys.stt.VoiceTextOp

/**
 * [VoiceHost] over the keyboard service: classifies the focused field with the keyboard's own
 * routing rules and applies dictation through the same channels typing uses.
 *
 * Field kinds (docs/specs/voice-input.md FR-5, `.claude/skills/ime-key-routing/SKILL.md`):
 *  - an active inline field (clipboard search/editor/tag, emoji/GIF search) → INLINE, written
 *    through [InlineTextTarget] (the app behind the panel is never touched);
 *  - a password field → PASSWORD (refused);
 *  - `TerminalUtils.isTerminalApp` (terminals, RustDesk, any TYPE_NULL editor) → BLIND: only
 *    `commitText` of final words, never a composing span or a read;
 *  - otherwise TEXT: composing tail + committed words.
 */
internal class VoiceInputBridge(
    override val context: Context,
    private val prefsProvider: () -> SharedPreferences,
    private val editorInfo: () -> EditorInfo?,
    private val inputConnection: () -> InputConnection?,
    private val inlineTarget: () -> InlineTextTarget?,
    private val suggestionBar: () -> SuggestionBar?,
    private val announcer: () -> View?,
    private val config: () -> Config?,
    private val onExternalEdit: () -> Unit,
) : VoiceHost {

    override val prefs: SharedPreferences get() = prefsProvider()

    override fun fieldKind(): VoiceFieldKind {
        if (inlineTarget() != null) return VoiceFieldKind.INLINE
        val info = editorInfo()
        if (SuggestionBar.isPasswordField(info)) return VoiceFieldKind.PASSWORD
        if (TerminalUtils.isTerminalApp(info, config()?.custom_terminal_packages)) return VoiceFieldKind.BLIND
        return VoiceFieldKind.TEXT
    }

    override fun textBefore(kind: VoiceFieldKind): String? = when (kind) {
        VoiceFieldKind.INLINE -> inlineTarget()?.state()?.let { it.text.substring(0, it.lo) }
        // Null when the editor does not answer (busy, timed out, connection gone): the context is
        // UNKNOWN, not an empty field, so the planner keeps the engine's casing instead of
        // treating it as a sentence start (review 2026-11-14).
        VoiceFieldKind.TEXT -> inputConnection()?.getTextBeforeCursor(TEXT_BEFORE_CHARS, 0)?.toString()
        // Never read a blind field: RustDesk's hidden field reads placeholder text.
        VoiceFieldKind.BLIND, VoiceFieldKind.PASSWORD -> null
    }

    override fun trailingSpace(): Boolean = config()?.auto_space_after_suggestion ?: false

    /**
     * The app field: its connection (one per started input, so a new field has another even in the
     * same view) and the editor's identity and input type. By value, except the connection.
     */
    private data class AppField(val connection: InputConnection, val packageName: String?, val fieldId: Int, val inputType: Int)

    /** One of the keyboard's own fields, and which view or entry of it. */
    private data class OwnField(val field: InlineField, val session: Long)

    override fun fieldToken(kind: VoiceFieldKind): Any? = when (kind) {
        VoiceFieldKind.INLINE -> inlineTarget()?.let { target -> target.state()?.let { OwnField(target.field, it.session) } }
        VoiceFieldKind.TEXT, VoiceFieldKind.BLIND -> {
            val ic = inputConnection()
            val info = editorInfo()
            if (ic == null || info == null) null else AppField(ic, info.packageName, info.fieldId, info.inputType)
        }
        VoiceFieldKind.PASSWORD -> null
    }

    override fun apply(kind: VoiceFieldKind, ops: List<VoiceTextOp>): Boolean {
        if (ops.isEmpty()) return true
        return when (kind) {
            VoiceFieldKind.INLINE -> applyInline(ops)
            VoiceFieldKind.TEXT, VoiceFieldKind.BLIND -> applyToApp(kind, ops)
            VoiceFieldKind.PASSWORD -> false
        }
    }

    private fun applyToApp(kind: VoiceFieldKind, ops: List<VoiceTextOp>): Boolean {
        val ic = inputConnection() ?: return false
        // Asked again on every write, whatever was true when the dictation started: never into a
        // password field, nor into the app behind one of the keyboard's own fields. Dropping the
        // underline writes nothing, so it stays allowed.
        val writes = ops.any { it != VoiceTextOp.FinishComposing }
        if (writes && (SuggestionBar.isPasswordField(editorInfo()) || inlineTarget() != null)) return false
        // Mutating IC calls report the IPC, not the editor (CLAUDE.md 2026-10-21), so their
        // results carry no information; only a missing connection means the field is gone.
        ic.beginBatchEdit()
        try {
            for (op in ops) when (op) {
                is VoiceTextOp.Commit -> ic.commitText(op.text, 1)
                // A blind field never gets a composing span (the planner never emits one there;
                // this is the backstop).
                is VoiceTextOp.SetComposing -> if (kind == VoiceFieldKind.TEXT) ic.setComposingText(op.text, 1)
                VoiceTextOp.ClearComposing -> if (kind == VoiceFieldKind.TEXT) {
                    ic.setComposingText("", 1)
                    ic.finishComposingText()
                }
                VoiceTextOp.FinishComposing -> if (kind == VoiceFieldKind.TEXT) ic.finishComposingText()
            }
        } finally {
            ic.endBatchEdit()
        }
        return true
    }

    private fun applyInline(ops: List<VoiceTextOp>): Boolean {
        val target = inlineTarget() ?: return false
        for (op in ops) {
            if (op !is VoiceTextOp.Commit) continue // inline fields get final words only
            val state = target.state() ?: return false
            if (!target.replace(state.lo, state.hi, op.text)) return false
        }
        return true
    }

    override fun showListening(
        loading: Boolean,
        pendingText: String,
        onStop: () -> Unit,
        onCancel: () -> Unit,
        translateTargetCode: String?,
        onSwitchTranslateTarget: ((String) -> Unit)?,
    ) {
        val label = when {
            loading && translateTargetCode != null -> {
                val targetName = tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.TRANSLATE_TARGET_OPTIONS
                    .firstOrNull { it.first == translateTargetCode }
                    ?.second?.substringBefore(" (") ?: translateTargetCode.uppercase()
                context.getString(R.string.voice_gemini_translating_to, targetName)
            }
            loading && tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.isEnabled(prefs) ->
                context.getString(R.string.voice_status_connecting)
            loading -> context.getString(R.string.voice_status_loading)
            else -> ""
        }
        suggestionBar()?.showVoiceStatus(
            status = label,
            pending = pendingText,
            stopDescription = context.getString(R.string.voice_stop_descr),
            cancelDescription = context.getString(R.string.voice_cancel_descr),
            onStop = onStop,
            onCancel = onCancel,
            translateTargetCode = translateTargetCode,
            onSwitchTranslateTarget = onSwitchTranslateTarget,
        )
    }

    override fun updateAudioLevel(level: Float) {
        suggestionBar()?.updateVoiceAudioLevel(level)
    }

    override fun showSaving() {
        suggestionBar()?.showVoiceSaving(context.getString(R.string.voice_status_saving))
    }

    override fun hideListening() {
        suggestionBar()?.clearVoiceStatus()
    }

    override fun message(text: String) {
        val bar = suggestionBar() ?: return
        // The bar ignores messages in password mode, and the password refusal is said exactly
        // there: it was silent (Saga 2026-10-29).
        if (bar.isInPasswordMode()) bar.showPasswordModeNotice(text, MESSAGE_MILLIS)
        else bar.showTemporaryMessage(text, MESSAGE_MILLIS, clearAfter = true)
    }

    override fun announce(text: String) {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        if (am?.isEnabled == true) announcer()?.announceForAccessibility(text)
    }

    override fun requestMicPermission() = MicPermissionActivity.start(context, enableOnGrant = false)

    override fun openVoiceSettings() {
        context.startActivityFromKeyboard(
            Intent(context, SettingsActivity::class.java)
                .putExtra(SettingsActivity.EXTRA_SCROLL_TO, SettingsActivity.SCROLL_TO_VOICE_INPUT)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    override fun openAppSystemSettings() {
        context.startActivityFromKeyboard(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    override fun language(): String? = config()?.activeLanguages()?.primary

    override fun onFieldEditedExternally() = onExternalEdit()

    companion object {
        /** Enough context to decide a leading space and sentence case. */
        private const val TEXT_BEFORE_CHARS = 64
        private const val MESSAGE_MILLIS = 3_500L
    }
}
