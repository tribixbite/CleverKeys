package tribixbite.cleverkeys.swipe

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assume
import org.junit.Test

/**
 * The ONNX swipe replay tests must RUN on CI, not skip.
 *
 * Every CTC replay test starts with `assumeTrue(CtcReplayEngine.ortAvailable())`, which is right
 * on a box without a loadable ONNX Runtime but hides a broken setup as a pass: until 2026-12-03
 * `runPureTests` pointed `onnxruntime.native.path` at the Android arm64 library on every host,
 * so on CI's x86_64 runner all 53 replay tests skipped and the run still printed OK. This test is
 * the tripwire for that: on CI (GitHub Actions sets `CI=true`) ONNX Runtime must load. Off CI it
 * has nothing to check, so it skips rather than duplicate the replay tests' own assumption.
 */
class OrtLoadsOnCiTest {

    @Test
    fun onnxRuntimeLoadsOnCiSoTheSwipeReplayTestsRun() {
        Assume.assumeTrue("not a CI run (CI env var unset)", System.getenv("CI") == "true")
        val failure = runCatching { ai.onnxruntime.OrtEnvironment.getEnvironment() }.exceptionOrNull()
        assertWithMessage(
            "ONNX Runtime must load on CI, or every CTC replay test silently skips " +
                "(onnxruntime.native.path=${System.getProperty("onnxruntime.native.path")}): $failure",
        ).that(failure).isNull()
    }
}
