package tribixbite.cleverkeys

import android.util.Log
import org.junit.Assume.assumeTrue

/**
 * Log markers that make an instrumented test's outcome readable from logcat, where the runs on
 * CI (`.github/scripts/emulator-ci.sh`) and on the LAN phones (`scripts/device-suite.sh`) count
 * them. The orchestrator's summary prints neither a skipped count nor which tests did their real
 * work, so without these a test whose precondition was missing (the voice pack absent from the
 * test APK, an allocator that reports no native heap) passes as green and nobody can tell.
 *
 *  - `SKIPPED: <reason>` ([assumeLogged]), at error level: the test assumed false and did nothing.
 *  - `RAN: <what>` ([logRan]), at info level: the test got past every assumption and is about to
 *    assert on real data. Written once per test method, just before its assertions.
 *
 * Moved here from `stt/VoiceInputInstrumentedTest.kt` (2026-12-10) when the memory tests started
 * using it too.
 */

/**
 * [assumeTrue] that also logs `SKIPPED: <reason>` under [tag] at error level: the orchestrator
 * summary prints no skipped count, so without the line a skip is invisible (test audit 2026-12-03).
 */
internal fun assumeLogged(tag: String, reason: String, condition: Boolean) {
    if (!condition) Log.e(tag, "SKIPPED: $reason")
    assumeTrue(reason, condition)
}

/**
 * Logs `RAN: <what>` under [tag]: the test's preconditions held and it is asserting on real data
 * (the counterpart of [assumeLogged]'s `SKIPPED:`). [what] names the test and the input it ran
 * with, e.g. `VoiceEngineRelease voicepack-moonshine-v2-tiny-en.zip`.
 */
internal fun logRan(tag: String, what: String) {
    Log.i(tag, "RAN: $what")
}
