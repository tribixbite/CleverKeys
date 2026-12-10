package tribixbite.cleverkeys.stt

import android.content.SharedPreferences

/**
 * Records the answer to one microphone request in the shared preferences the keyboard reads
 * ([VoicePacks.PREF_PERMISSION_BLOCKED]). Settings (switch, pack import) and the keyboard's
 * [MicPermissionActivity] both end their request here, so the two read an answer the same way
 * ([MicPermissionGate.afterRequest]); `MicPermissionAnswerTest` drives it (mock tier).
 *
 * The caller reads `shouldShowRequestPermissionRationale` twice: just before it launches the
 * request ([rationaleBefore]) and once the answer arrives ([rationaleAfter]). The pair is what
 * tells a real "don't ask again" from the prompt being dismissed with Back, which Android does
 * not record as a denial (2026-12-09 finding).
 */
object MicPermissionAnswer {

    /**
     * @param prefs the keyboard's shared preferences (DirectBootAwarePreferences)
     * @param granted the request's result
     * @param rationaleBefore `shouldShowRequestPermissionRationale` read before the request
     * @param rationaleAfter the same, read after the answer (ignored when [granted])
     * @return the outcome, already written to [prefs]
     */
    fun record(
        prefs: SharedPreferences,
        granted: Boolean,
        rationaleBefore: Boolean,
        rationaleAfter: Boolean,
    ): MicPermissionGate.RequestOutcome {
        val outcome = MicPermissionGate.afterRequest(
            granted = granted,
            rationaleBefore = rationaleBefore,
            rationaleAfter = !granted && rationaleAfter,
            rememberedBlocked = VoicePacks.isPermissionBlocked(prefs),
        )
        prefs.edit().putBoolean(VoicePacks.PREF_PERMISSION_BLOCKED, outcome.blocked).apply()
        return outcome
    }
}
