package tribixbite.cleverkeys.stt

import android.content.SharedPreferences
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.stt.MicPermissionGate.RequestOutcome

/**
 * [MicPermissionAnswer]: how the answer to a microphone request is recorded for Settings and the
 * keyboard (mock tier: the shared preferences are a mockk backed by a map).
 *
 * 2026-12-09 finding: dismissing the system prompt with Back after a voice-pack import made
 * Settings report "Microphone access is blocked". Android records no denial for a dismissal, so
 * `shouldShowRequestPermissionRationale` stays false before and after, the same as after a
 * "don't ask again". Only a rationale that was true before the request and is false after it (the
 * denial that made the block), or a block the app already remembered (Android answered at once,
 * showing nothing), is a block.
 */
class MicPermissionAnswerTest {

    /** The stored preferences, read and written through the mock below. */
    private val stored = mutableMapOf<String, Boolean>()
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        val editor = mockk<SharedPreferences.Editor>()
        every { editor.putBoolean(any(), any()) } answers {
            stored[firstArg()] = secondArg()
            editor
        }
        every { editor.apply() } returns Unit
        prefs = mockk {
            every { getBoolean(any(), any()) } answers { stored[firstArg()] ?: secondArg() }
            every { edit() } returns editor
        }
    }

    private val blockedPref get() = stored[VoicePacks.PREF_PERMISSION_BLOCKED]

    @Test
    fun dismissingTheFirstPromptWithBackIsNotABlock() {
        // Never asked before (no rationale), prompt shown, Back: no grant, still no rationale.
        val outcome = MicPermissionAnswer.record(prefs, granted = false, rationaleBefore = false, rationaleAfter = false)
        assertWithMessage("outcome of a dismissed first prompt").that(outcome).isEqualTo(RequestOutcome.DENIED)
        assertThat(outcome.offersAppSettings).isFalse()
        assertWithMessage("remembered block after a dismissal").that(blockedPref).isFalse()
    }

    @Test
    fun aFirstDenialLeavesThePromptAvailable() {
        val outcome = MicPermissionAnswer.record(prefs, granted = false, rationaleBefore = false, rationaleAfter = true)
        assertThat(outcome).isEqualTo(RequestOutcome.DENIED)
        assertThat(blockedPref).isFalse()
    }

    @Test
    fun dismissingWithBackAfterAnEarlierDenialIsNotABlock() {
        // The rationale is true from the first denial; a dismissal leaves it true.
        val outcome = MicPermissionAnswer.record(prefs, granted = false, rationaleBefore = true, rationaleAfter = true)
        assertThat(outcome).isEqualTo(RequestOutcome.DENIED)
        assertThat(blockedPref).isFalse()
    }

    @Test
    fun theDenialThatTurnsTheRationaleOffIsABlock() {
        // Second denial (Android 11+) or "don't ask again" ticked (Android 10 and older).
        val outcome = MicPermissionAnswer.record(prefs, granted = false, rationaleBefore = true, rationaleAfter = false)
        assertThat(outcome).isEqualTo(RequestOutcome.BLOCKED)
        assertThat(outcome.offersAppSettings).isTrue()
        assertThat(blockedPref).isTrue()
    }

    @Test
    fun anAlreadyRememberedBlockStaysBlockedWhenAndroidAnswersAtOnce() {
        // An explicit Settings action asks even when blocked; Android answers "denied" with no
        // prompt and no rationale. The block the app remembered still holds: explain it again.
        stored[VoicePacks.PREF_PERMISSION_BLOCKED] = true
        val outcome = MicPermissionAnswer.record(prefs, granted = false, rationaleBefore = false, rationaleAfter = false)
        assertThat(outcome).isEqualTo(RequestOutcome.BLOCKED)
        assertThat(blockedPref).isTrue()
    }

    @Test
    fun aGrantClearsARememberedBlock() {
        stored[VoicePacks.PREF_PERMISSION_BLOCKED] = true
        // The rationale read after a grant is meaningless and must not matter.
        for (after in listOf(false, true)) {
            val outcome = MicPermissionAnswer.record(prefs, granted = true, rationaleBefore = false, rationaleAfter = after)
            assertThat(outcome).isEqualTo(RequestOutcome.GRANTED)
            assertThat(blockedPref).isFalse()
        }
    }
}
