package tribixbite.cleverkeys.stt

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.os.Bundle
import android.widget.Toast
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.startActivityFromKeyboard

/**
 * A transparent activity that shows the system microphone prompt for the keyboard.
 *
 * An `InputMethodService` cannot request a runtime permission (only an Activity can), so — as
 * AOSP LatinIME's `PermissionsActivity` does — the keyboard starts this, it asks, records the
 * answer and finishes; the app the user was typing in comes back. It is only ever started after
 * [MicPermissionGate] decided REQUEST_PERMISSION, i.e. once the user has opted in to voice input
 * (maintainer rule 2026-10-29).
 *
 * The answer is read by [MicPermissionGate.afterRequest] — the same reading as Settings — and
 * written to the shared preferences the keyboard reads:
 *  - GRANTED → [VoicePacks.PREF_PERMISSION_BLOCKED] cleared; with [EXTRA_ENABLE] also
 *    [VoicePacks.PREF_ENABLED] = true;
 *  - BLOCKED (this denial turned the rationale off, or Android answered at once while the app
 *    already remembered a block; a prompt dismissed with Back is NOT a block) →
 *    PREF_PERMISSION_BLOCKED = true and the same explanation as Settings, with "Open app settings"
 *    (the keyboard's next press then explains in the bar instead of re-launching this);
 *  - DENIED → a short toast; voice input stays as it was.
 */
class MicPermissionActivity : Activity() {

    /**
     * `shouldShowRequestPermissionRationale` just before the request: with the value after the
     * answer it tells "don't ask again" from a prompt dismissed with Back ([MicPermissionAnswer]).
     * Kept across a recreation while the prompt is up.
     */
    private var rationaleBefore = false

    /** The "blocked" explanation while it shows: this activity is invisible without it. */
    private var blockedDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            if (VoicePacks.hasMicPermission(this)) {
                record(granted = true)
                finish()
                return
            }
            rationaleBefore = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_CODE)
        } else {
            rationaleBefore = savedInstanceState.getBoolean(STATE_RATIONALE_BEFORE, false)
            // The dialog went with the old instance; without it this one would cover the screen
            // unseen. With Android's own prompt up there is nothing to show: its answer comes here.
            if (savedInstanceState.getBoolean(STATE_EXPLAINING_BLOCKED, false)) explainBlocked()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_RATIONALE_BEFORE, rationaleBefore)
        outState.putBoolean(STATE_EXPLAINING_BLOCKED, blockedDialog != null)
    }

    override fun onDestroy() {
        blockedDialog?.let {
            it.setOnDismissListener(null) // closing it here is not the user's answer
            it.dismiss()
        }
        blockedDialog = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CODE) return
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        val outcome = record(granted)
        if (outcome.offersAppSettings) {
            explainBlocked()
            return
        }
        if (!granted) Toast.makeText(this, R.string.voice_permission_denied, Toast.LENGTH_LONG).show()
        close()
    }

    /** Android will not show the prompt again: the Settings explanation, offering App info. */
    private fun explainBlocked() {
        blockedDialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.voice_permission_blocked_title)
            .setMessage(R.string.voice_permission_blocked_steps)
            .setPositiveButton(R.string.voice_open_app_settings) { _, _ ->
                try {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (e: Exception) {
                    android.util.Log.w("MicPermission", "No App info screen", e)
                }
            }
            .setNegativeButton(R.string.common_cancel, null)
            .setOnDismissListener {
                blockedDialog = null
                close()
            }
            .show()
    }

    private fun close() {
        finish()
        overridePendingTransition(0, 0)
    }

    private fun record(granted: Boolean): MicPermissionGate.RequestOutcome {
        val prefs = DirectBootAwarePreferences.get_shared_preferences(this)
        val outcome = MicPermissionAnswer.record(
            prefs,
            granted = granted,
            rationaleBefore = rationaleBefore,
            rationaleAfter = !granted && shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO),
        )
        if (outcome.turnsVoiceOn && intent.getBooleanExtra(EXTRA_ENABLE, false)) {
            prefs.edit().putBoolean(VoicePacks.PREF_ENABLED, true).apply()
        }
        Config.globalConfigOrNull()?.let { it.voice_input_enabled = VoicePacks.isEnabled(prefs) }
        return outcome
    }

    companion object {
        private const val REQUEST_CODE = 0x5717
        private const val STATE_RATIONALE_BEFORE = "rationale_before"
        private const val STATE_EXPLAINING_BLOCKED = "explaining_blocked"

        /** Boolean: turn voice input on when the permission is granted. */
        const val EXTRA_ENABLE = "tribixbite.cleverkeys.stt.ENABLE_ON_GRANT"

        /** Start from a non-activity context (the keyboard service). */
        fun start(context: Context, enableOnGrant: Boolean) {
            context.startActivityFromKeyboard(
                Intent(context, MicPermissionActivity::class.java)
                    .putExtra(EXTRA_ENABLE, enableOnGrant)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            )
        }
    }
}
