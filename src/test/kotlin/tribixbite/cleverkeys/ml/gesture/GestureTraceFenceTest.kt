package tribixbite.cleverkeys.ml.gesture

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * The privacy fence of recorded gesture sessions ([GestureTraceFence]; change audit 2026-12-18,
 * "Test gaps": the fence was referenced by no test). Two halves:
 *
 *  - the decision, behaviourally: debug mode AND the bound editor is this app's own;
 *  - its wiring, by source scan, because the service and the view cannot be built off-device:
 *    `CleverKeysService.isGestureTraceRecording` passes both inputs to the fence, the view's
 *    touch-down hook answers from it, and the view re-checks it at release before any payload
 *    is built. `PointersGestureTraceTest` pins that `Pointers` traces nothing when the hook
 *    answers false.
 *
 * Pure tier: `scripts/gradle-guard.sh runPureTests -PtestClass=ml.gesture.GestureTraceFenceTest`.
 */
class GestureTraceFenceTest {

    private val own = "tribixbite.cleverkeys"

    @Test
    fun recordsOnlyInDebugModeInThisAppsOwnField() {
        assertThat(GestureTraceFence.isRecording(debugMode = true, editorPackage = own, ownPackage = own)).isTrue()
    }

    @Test
    fun debugModeOffNeverRecords() {
        assertThat(GestureTraceFence.isRecording(debugMode = false, editorPackage = own, ownPackage = own)).isFalse()
    }

    @Test
    fun anotherAppsFieldNeverRecordsEvenInDebugMode() {
        assertThat(GestureTraceFence.isRecording(debugMode = true, editorPackage = "com.android.chrome", ownPackage = own)).isFalse()
        // A prefix of this package is another app, not ours.
        assertThat(GestureTraceFence.isRecording(debugMode = true, editorPackage = "tribixbite", ownPackage = own)).isFalse()
    }

    @Test
    fun anUnknownEditorFailsClosed() {
        assertThat(GestureTraceFence.isRecording(debugMode = true, editorPackage = null, ownPackage = own)).isFalse()
    }

    /**
     * M-16: this app has fields of its own that are not the test field — the backup password, any
     * field that asks for no learning. They passed the package test.
     */
    @Test
    fun ownPasswordAndIncognitoFieldsNeverRecord() {
        assertThat(GestureTraceFence.isRecording(true, own, own, isPasswordField = true)).isFalse()
        assertThat(GestureTraceFence.isRecording(true, own, own, noPersonalizedLearning = true)).isFalse()
        assertThat(GestureTraceFence.isRecording(true, own, own, isPasswordField = false, noPersonalizedLearning = false)).isTrue()
    }

    // ------------------------------------------------------------------ wiring (source scan)

    private fun source(path: String): String = File("src/main/kotlin/tribixbite/cleverkeys/$path").readText()

    /** The body of the first `fun <signature>` in [src], up to the next member declaration. */
    private fun body(src: String, signature: String): String {
        val start = src.indexOf(signature)
        assertWithMessage("`$signature` not found").that(start).isAtLeast(0)
        val rest = src.substring(start + signature.length)
        val end = Regex("""\n\s*(?:override |private |internal |public )?fun |\n\s*/\*\*""").find(rest)?.range?.first ?: rest.length
        return rest.substring(0, end)
    }

    @Test
    fun theServicePassesDebugModeAndTheBoundEditorToTheFence() {
        val fn = body(source("CleverKeysService.kt"), "fun isGestureTraceRecording(): Boolean")
        assertWithMessage("isGestureTraceRecording must decide through GestureTraceFence:\n$fn")
            .that(fn).contains("GestureTraceFence.isRecording(")
        assertWithMessage("first conjunct: the debug mode").that(fn).contains("debugMode = _debugLoggingManager.isDebugMode()")
        assertWithMessage("second conjunct: the bound editor's package").that(fn)
            .contains("editorPackage = currentInputEditorInfo?.packageName")
        assertWithMessage("compared with this app's package").that(fn).contains("ownPackage = packageName")
        assertWithMessage("password fields").that(fn).contains("isPasswordField = SuggestionBar.isPasswordField(")
        assertWithMessage("fields that forbid learning").that(fn).contains("LearningGate.fieldAllowsPersonalizedLearning(")
    }

    @Test
    fun theViewAnswersTouchDownFromTheServiceAndRechecksAtRelease() {
        val view = source("Keyboard2View.kt")
        assertWithMessage("touch-down hook").that(body(view, "override fun gestureTraceActive(): Boolean"))
            .contains("isGestureTraceRecording() == true")
        val traced = body(view, "override fun onGestureTraced(")
        val recheck = traced.indexOf("if (!service.isGestureTraceRecording()) return")
        assertWithMessage("onGestureTraced must re-check the fence at release:\n$traced").that(recheck).isAtLeast(0)
        assertWithMessage("the re-check comes before the payload is built or sent")
            .that(recheck).isLessThan(traced.indexOf("GestureTraceJson.build("))
    }
}
