package tribixbite.cleverkeys.ui.settings.io

import android.Manifest
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.ResourcesResultText
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.stt.MicPermissionAnswer
import tribixbite.cleverkeys.stt.MicPermissionGate
import tribixbite.cleverkeys.stt.VoicePackImportFailure
import tribixbite.cleverkeys.stt.VoicePackManager
import tribixbite.cleverkeys.stt.VoicePacks
import tribixbite.cleverkeys.ui.settings.saveSetting

/**
 * The Voice input section's import/permission plumbing (docs/specs/voice-input.md FR-6/FR-7).
 * Typed outcome so the section paints failures in the error colour in any language (the
 * ARC-075 rule the GIF import follows).
 */
sealed interface VoiceImportStatus {
    val message: String

    data class Ok(override val message: String) : VoiceImportStatus
    data class Failed(override val message: String) : VoiceImportStatus
}

private const val TAG = "SettingsVoice"

/** What the microphone request was for, so its result can finish the job. */
private enum class PendingMicPurpose { ENABLE, AFTER_IMPORT }

private var pendingMicPurpose: PendingMicPurpose? = null

/**
 * `shouldShowRequestPermissionRationale` just before the open request was launched. With the
 * value read after the answer it tells "don't ask again" from a prompt dismissed with Back
 * ([MicPermissionAnswer]).
 */
private var micRationaleBeforeRequest = false

/** Saved-state keys for the request flags below (they must survive process death). */
private const val STATE_MIC_PURPOSE = "voice_pending_mic_purpose"
private const val STATE_MIC_RATIONALE_BEFORE = "voice_mic_rationale_before"
private const val STATE_WAITING_FOR_APP_SETTINGS = "voice_waiting_after_app_settings"

/**
 * The user was turning voice input on when the blocked explanation sent them to App info: back in
 * Settings, a granted permission finishes the job (MicPermissionGate.turnOnAfterAppSettings).
 */
private var waitingToEnableAfterAppSettings = false

/**
 * Keep what the open microphone request (or the App info round trip) is for across process death
 * (review 2026-11-14, low). Both live in process globals, which a rotation keeps but a process
 * death does not: Android can kill Settings while its permission prompt or App info is in front,
 * and the recreated activity then got the result with no purpose and left voice input off
 * although the user had just granted the microphone.
 */
internal fun saveVoicePermissionState(outState: Bundle) {
    outState.putString(STATE_MIC_PURPOSE, pendingMicPurpose?.name)
    outState.putBoolean(STATE_MIC_RATIONALE_BEFORE, micRationaleBeforeRequest)
    outState.putBoolean(STATE_WAITING_FOR_APP_SETTINGS, waitingToEnableAfterAppSettings)
}

/** Called from onCreate with a non-null saved state, before any result is delivered (onStart). */
internal fun restoreVoicePermissionState(savedState: Bundle) {
    pendingMicPurpose = savedState.getString(STATE_MIC_PURPOSE)
        ?.let { name -> PendingMicPurpose.entries.firstOrNull { it.name == name } }
    micRationaleBeforeRequest = savedState.getBoolean(STATE_MIC_RATIONALE_BEFORE, false)
    waitingToEnableAfterAppSettings = savedState.getBoolean(STATE_WAITING_FOR_APP_SETTINGS, false)
}

/**
 * Mirror the process-wide voice-pack import ([VoicePackImportTracker]) into this activity while
 * it is started, and make the opt-in microphone request a successful import calls for — once,
 * from whichever Settings activity is in front when the import ends. The activity registers
 * with the tracker in [observeSettingsImports], which calls this.
 */
internal fun observeVoicePackImport(activity: SettingsActivity) {
    with(activity) {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Not the current value: what was removed while Settings was away, onResume reads.
                launch { VoicePackImportTracker.shared.removals.drop(1).collect { refreshVoiceInputState(this@with) } }
                VoicePackImportTracker.shared.state.collect { state ->
                    voiceImportInProgress = state.inProgress
                    voiceImportStatus = state.status
                    if (state.micRequestPending && VoicePackImportTracker.shared.consumeMicRequest()) {
                        refreshVoiceInputState(this@with)
                        askForMicAfterImport(this@with)
                    }
                }
            }
        }
    }
}

/** The PACK_IMPORTED opt-in moment: enable at once, or ask for the microphone first. */
private fun askForMicAfterImport(activity: SettingsActivity) {
    with(activity) {
        val prefs = tribixbite.cleverkeys.DirectBootAwarePreferences.get_shared_preferences(this)
        when (MicPermissionGate.decide(MicPermissionGate.Trigger.PACK_IMPORTED, VoicePacks.facts(this, prefs))) {
            MicPermissionGate.Decision.PROCEED -> setVoiceEnabled(this, true)
            else -> {
                launchMicRequest(this, PendingMicPurpose.AFTER_IMPORT)
            }
        }
    }
}

/**
 * Show the system microphone prompt for [purpose], noting the rationale state first: the result
 * compares it with the state after the answer ([onMicPermissionResult]).
 */
private fun launchMicRequest(activity: SettingsActivity, purpose: PendingMicPurpose) {
    with(activity) {
        pendingMicPurpose = purpose
        micRationaleBeforeRequest = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }
}

/** App info for CleverKeys (Permissions → Microphone), the only place left once Android stops asking. */
internal fun openMicAppSettings(activity: SettingsActivity, toEnable: Boolean) {
    with(activity) {
        waitingToEnableAfterAppSettings = toEnable
        voiceBlockedDialogShown = false
        try {
            startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "No App info screen", e)
            waitingToEnableAfterAppSettings = false
        }
    }
}

/** Re-read the voice state (packs, switch, permission) — on resume and after every change. */
internal fun refreshVoiceInputState(activity: SettingsActivity) {
    with(activity) {
        val prefs = tribixbite.cleverkeys.DirectBootAwarePreferences.get_shared_preferences(this)
        val granted = VoicePacks.hasMicPermission(this)
        // A granted permission always wins over a remembered "don't ask again" (it goes stale when
        // the user changes the permission in system settings).
        if (granted && VoicePacks.isPermissionBlocked(prefs)) {
            prefs.edit().putBoolean(VoicePacks.PREF_PERMISSION_BLOCKED, false).apply()
        }
        if (MicPermissionGate.turnOnAfterAppSettings(waitingToEnableAfterAppSettings, granted)) {
            setVoiceEnabled(this, true)
        }
        waitingToEnableAfterAppSettings = false
        // An enabled switch whose permission was revoked in system settings stays on: the keyboard
        // asks again on the next key press (MicPermissionGate KEY_PRESS), which is an opt-in moment.
        voiceInputEnabled = VoicePacks.isEnabled(prefs)
        voicePermissionBlocked = !granted && VoicePacks.isPermissionBlocked(prefs)
        voiceGeminiEnabled = tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.isEnabled(prefs)
        voiceGeminiHasKey = tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.hasApiKey(this)
        voiceGeminiMode = tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.transcriptionMode(prefs)
        voiceGeminiLanguage = tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.languageCode(prefs)
        voiceGeminiTranslateEnabled = tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.isTranslateEnabled(prefs)
        voiceGeminiTranslateTarget = tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.translateTargetCode(prefs)
        voiceGeminiTranslateEngine = tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.translateEngine(prefs)
        voiceGeminiTranslateStyle = tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.translateStyle(prefs)
        lifecycleScope.launch {
            val (ok, unsupported) = withContext(Dispatchers.IO) {
                val m = VoicePacks.manager(this@with)
                m.installedPacks() to m.unsupportedPacks()
            }
            installedVoicePacks = ok
            unsupportedVoicePacks = unsupported
        }
    }
}

/** Toggle Gemini Live Transcribe mode (cloud streaming via user's API key). */
internal fun onGeminiEnabledChanged(activity: SettingsActivity, on: Boolean) {
    with(activity) {
        voiceGeminiEnabled = on
        saveSetting(tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.PREF_ENABLED, on)
    }
}

/** Change Gemini transcription mode (`SMART` or `VERBATIM`). */
internal fun onGeminiModeChanged(activity: SettingsActivity, mode: String) {
    with(activity) {
        voiceGeminiMode = mode
        saveSetting(tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.PREF_MODE, mode)
    }
}

/** Change optional Gemini BCP-47 language hint (empty = auto-detect). */
internal fun onGeminiLanguageChanged(activity: SettingsActivity, langCode: String) {
    with(activity) {
        voiceGeminiLanguage = langCode
        saveSetting(tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.PREF_LANGUAGE, langCode)
    }
}

/** Toggle 1-second hold-to-translate on the suggestion bar mic button. */
internal fun onGeminiTranslateEnabledChanged(activity: SettingsActivity, on: Boolean) {
    with(activity) {
        voiceGeminiTranslateEnabled = on
        saveSetting(tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.PREF_TRANSLATE_ENABLED, on)
    }
}

/** Change target language code for Gemini translation (e.g. "en", "ms", "id"). */
internal fun onGeminiTranslateTargetChanged(activity: SettingsActivity, langCode: String) {
    with(activity) {
        voiceGeminiTranslateTarget = langCode
        saveSetting(tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.PREF_TRANSLATE_TARGET, langCode)
    }
}

/** Change translation engine (`LIVE` or `TWO_STEP`). */
internal fun onGeminiTranslateEngineChanged(activity: SettingsActivity, engine: String) {
    with(activity) {
        voiceGeminiTranslateEngine = engine
        saveSetting(tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.PREF_TRANSLATE_ENGINE, engine)
    }
}

/** Change translation style for 2-Step Accurate mode (`CASUAL` / Santai or `FORMAL`). */
internal fun onGeminiTranslateStyleChanged(activity: SettingsActivity, style: String) {
    with(activity) {
        voiceGeminiTranslateStyle = style
        saveSetting(tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.PREF_TRANSLATE_STYLE, style)
    }
}

/** Wrap and save the Gemini API key in the Android Keystore off the main thread. */
internal fun saveGeminiApiKey(activity: SettingsActivity, rawKey: String, onDone: (Boolean) -> Unit) {
    val appContext = activity.applicationContext
    activity.lifecycleScope.launch {
        val ok = withContext(Dispatchers.IO) {
            try {
                tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.setApiKey(appContext, rawKey)
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save Gemini API key", e)
                false
            }
        }
        activity.voiceGeminiHasKey = tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.hasApiKey(appContext)
        onDone(ok)
    }
}

/** Delete the stored Gemini API key from this device. */
internal fun clearGeminiApiKey(activity: SettingsActivity) {
    val appContext = activity.applicationContext
    tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.clearApiKey(appContext)
    activity.voiceGeminiHasKey = false
}

/** The switch was flipped. ON goes through the gate: it may ask for the microphone first. */
internal fun onVoiceSwitchChanged(activity: SettingsActivity, on: Boolean) {
    with(activity) {
        if (!on) {
            setVoiceEnabled(this, false)
            return
        }
        val prefs = tribixbite.cleverkeys.DirectBootAwarePreferences.get_shared_preferences(this)
        when (MicPermissionGate.decide(MicPermissionGate.Trigger.SETTINGS_TOGGLE_ON, VoicePacks.facts(this, prefs))) {
            MicPermissionGate.Decision.PROCEED -> setVoiceEnabled(this, true)
            else -> {
                // Always REQUEST_PERMISSION here: the switch asks Android even when the app
                // remembers a block; a real block is answered at once and explained by the result.
                launchMicRequest(this, PendingMicPurpose.ENABLE)
            }
        }
    }
}

/** The system prompt answered (Settings' own request). */
internal fun onMicPermissionResult(activity: SettingsActivity, granted: Boolean) {
    with(activity) {
        val purpose = pendingMicPurpose
        pendingMicPurpose = null
        val prefs = tribixbite.cleverkeys.DirectBootAwarePreferences.get_shared_preferences(this)
        // A dismissal with Back is not a block (Android records no denial); see MicPermissionAnswer.
        val outcome = MicPermissionAnswer.record(
            prefs,
            granted = granted,
            rationaleBefore = micRationaleBeforeRequest,
            rationaleAfter = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO),
        )
        micRationaleBeforeRequest = false
        voicePermissionBlocked = outcome.blocked
        when {
            // Both opt-in moments end with voice input on.
            outcome.turnsVoiceOn -> if (purpose != null) setVoiceEnabled(this, true)
            outcome.offersAppSettings -> {
                // Android answered without showing anything: say why and offer App info. The
                // switch stays off until the permission is granted.
                setVoiceEnabled(this, false)
                voiceBlockedDialogShown = true
            }
            else -> {
                setVoiceEnabled(this, false)
                Toast.makeText(this, R.string.voice_permission_denied, Toast.LENGTH_LONG).show()
            }
        }
    }
}

private fun setVoiceEnabled(activity: SettingsActivity, on: Boolean) {
    with(activity) {
        voiceInputEnabled = on
        saveSetting(VoicePacks.PREF_ENABLED, on)
        Config.globalConfigOrNull()?.voice_input_enabled = on
    }
}

/**
 * Import a voice pack, picked here or confirmed from another app: off the main thread, then (opt-in moment) ask for the mic.
 *
 * Runs in [VoicePackImportTracker], not this activity's scope, so a rotation mid-import keeps the
 * status and the follow-up request ([observeVoicePackImport]). The work holds the application
 * context and this activity's Resources (for the message language), never the activity.
 */
internal fun performVoicePackImport(activity: SettingsActivity, source: PackSource) {
    val appContext = activity.applicationContext
    val res = activity.resources
    val started = VoicePackImportTracker.shared.start(res.getString(R.string.voice_importing)) {
        val result = try {
            val input = source.open(appContext)
                ?: return@start VoiceImportStatus.Failed(
                    res.getString(
                        R.string.voice_import_failed,
                        VoicePackImportFailure.Io(tribixbite.cleverkeys.IoFailureReason.FILE_NOT_FOUND, "Cannot open $source")
                            .render(ResourcesResultText(res)),
                    )
                ) to false
            VoicePacks.manager(appContext).import(input, source.expectedId)
        } catch (e: Exception) {
            Log.e(TAG, "Voice pack import failed", e)
            VoicePackManager.ImportResult.Error(VoicePackImportFailure.fromException(e))
        } finally {
            source.close()
        }
        when (result) {
            is VoicePackManager.ImportResult.Success ->
                VoiceImportStatus.Ok(res.getString(R.string.voice_import_success, result.manifest.name)) to true
            is VoicePackManager.ImportResult.Error -> {
                Log.w(TAG, "Voice pack import refused: ${result.failure.logMessage}")
                val reason = result.failure.render(ResourcesResultText(res))
                VoiceImportStatus.Failed(res.getString(R.string.voice_import_failed, reason)) to false
            }
        }
    }
    if (!started) {
        // Only a shared pack gets here: the import button is off while another operation runs.
        source.close()
        Toast.makeText(activity, R.string.voice_pack_busy, Toast.LENGTH_LONG).show()
    }
}

/**
 * Remove an installed (or unsupported) pack, once its removal was confirmed.
 *
 * Runs in [VoicePackImportTracker] like an import (L-24): a rotation cannot drop it, an import
 * cannot run beside it, and [observeVoicePackImport] reads the pack list again when it ends.
 */
internal fun removeVoicePack(activity: SettingsActivity, id: String) {
    val appContext = activity.applicationContext
    val started = VoicePackImportTracker.shared.startRemoval {
        if (!VoicePacks.manager(appContext).remove(id)) Log.w(TAG, "Voice pack $id was not removed")
    }
    if (!started) Toast.makeText(activity, R.string.voice_pack_busy, Toast.LENGTH_LONG).show()
}

/** The pack's NOTICE.txt + LICENSE for the notice dialog (IO). */
internal suspend fun readVoicePackNotice(activity: SettingsActivity, id: String): String = withContext(Dispatchers.IO) {
    val m = VoicePacks.manager(activity)
    listOfNotNull(m.readNotice(id), m.readLicense(id)).joinToString("\n\n")
}
