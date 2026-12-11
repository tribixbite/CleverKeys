package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Pins how `CleverKeysService` uses [RotationHeightClamp] and [TypedWordReconcile] (N1 / N-f,
 * r40-r41 2026-11-30). The policies are pure and tested on their own ([RotationHeightClampTest],
 * [TypedWordReconcileTest]); the service cannot be constructed in a JVM test, so this reads its
 * source, comments stripped (the approach of [WindowHeightRefitWiringTest]).
 *
 * N1: at a rotation the window manager lays the app out under the keyboard window's OLD height
 * until the keyboard's first rotated draw; when that draw came after Chrome's, Chrome's page was
 * 0 px tall and blurred. The contract: a rotation while shown sets the window's exact height,
 * clamped for the new screen, and the input restart and configuration refresh (the slow part)
 * are posted, so that layout reaches the window manager first; an open content pane is capped
 * after every shown layout. N-f: a show request without a new input start drops a tracked word
 * the editor does not hold.
 */
class RotationHeightClampWiringTest {

    private val service: String by lazy {
        val f = File(KotlinSourceScan.sourceRoot, "CleverKeysService.kt")
        assertWithMessage("expected ${f.path} (run from the project root)").that(f.isFile).isTrue()
        KotlinSourceScan.stripComments(f.readText())
    }

    private val receiver: String by lazy {
        val f = File(KotlinSourceScan.sourceRoot, "KeyboardReceiver.kt")
        assertWithMessage("expected ${f.path}").that(f.isFile).isTrue()
        KotlinSourceScan.stripComments(f.readText())
    }

    /** The body of the function declared by [signature] in [source]: from its opening brace to the matching one. */
    private fun body(signature: Regex, source: String = service): String {
        val m = signature.find(source)
        assertWithMessage("declaration $signature").that(m).isNotNull()
        val open = source.indexOf('{', m!!.range.last)
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return source.substring(open + 1, i)
            }
        }
        throw AssertionError("unbalanced braces after $signature")
    }

    private fun at(body: String, pattern: String): Int =
        Regex(pattern).find(body)?.range?.first ?: -1

    @Test
    fun aRotationWhileShownClampsTheWindowBeforeTheRestart() {
        val changed = KotlinSourceScan.withoutDestroyedGuard(body(Regex("""\boverride\s+fun\s+onConfigurationChanged\s*\(""")), "onConfigurationChanged")
        val clamp = at(changed, """(?<![\w.])clampWindowForRotation\s*\(\s*newConfig\s*\)""")
        val superCall = at(changed, """\bsuper\.onConfigurationChanged\s*\(""")
        assertWithMessage("onConfigurationChanged clamps the window for the new screen").that(clamp).isAtLeast(0)
        assertWithMessage("before super's input restart").that(clamp).isLessThan(superCall)
        // Posting a clamped change's restart is PendingConfigRestart's (PendingConfigRestartTest); the
        // service hands it the clamp, and the restart whose super call comes after it.
        assertWithMessage("the restart and the refresh go through the restart queue, which posts a clamped one")
            .that(changed).containsMatch("""_pendingConfigChange\.onConfigurationChanged\s*\(""")
        assertWithMessage("with this rotation's clamp")
            .that(changed).containsMatch("""clamp\s*=\s*\{\s*clampWindowForRotation\s*\(\s*newConfig\s*\)\s*\}""")
        val clampFun = body(Regex("""\bprivate\s+fun\s+clampWindowForRotation\s*\("""))
        assertWithMessage("the height comes from the policy, for the shown window and its current height")
            .that(clampFun).containsMatch("""RotationHeightClamp\.shouldClampAtRotation\s*\(\s*isTileWindowVisible\s*\(\s*\)""")
        assertWithMessage("and is set on the IME window")
            .that(clampFun).containsMatch("""WindowLayoutUtils\.updateLayoutHeightOf\s*\(""")
    }

    /**
     * Pre-tag latency audit 2026-12-02: the pane cap read `WindowManager.maximumWindowMetrics` (a
     * binder call) after every layout of the IME window. It is read once per screen configuration
     * ([ScreenHeightCache], [ScreenHeightCacheTest]) and dropped at every configuration change,
     * before the rotation clamp asks for the new screen's height.
     */
    @Test
    fun theUsableScreenHeightIsReadOncePerScreenConfiguration() {
        val usable = body(Regex("""\bprivate\s+fun\s+usableScreenHeight\s*\("""))
        assertWithMessage("the height comes from the cache, keyed by the configuration")
            .that(usable).containsMatch("""_usableScreenHeight\.get\s*\(\s*key\s*\)\s*\{\s*readUsableScreenHeight\s*\(\s*\)\s*\}""")
        assertWithMessage("the key is read from the configuration only")
            .that(usable).containsMatch("""ScreenHeightCache\.Key\s*\(\s*config\.orientation\s*,\s*config\.screenWidthDp\s*,\s*config\.screenHeightDp\s*,\s*config\.densityDpi\s*\)""")
        val read = body(Regex("""\bprivate\s+fun\s+readUsableScreenHeight\s*\("""))
        assertWithMessage("the window-metrics read is behind the cache").that(read).contains("usableScreenHeightApi30(")
        val changed = KotlinSourceScan.withoutDestroyedGuard(body(Regex("""\boverride\s+fun\s+onConfigurationChanged\s*\(""")), "onConfigurationChanged")
        val invalidate = at(changed, """_usableScreenHeight\.invalidate\s*\(\s*\)""")
        assertWithMessage("a configuration change drops it").that(invalidate).isAtLeast(0)
        assertWithMessage("before the rotation clamp reads the new screen")
            .that(invalidate).isLessThan(at(changed, """(?<![\w.])clampWindowForRotation\s*\(\s*newConfig\s*\)"""))
    }

    /**
     * Pre-tag audit 2026-12-02 (`9c061c11e`): a second configuration change before a clamped
     * rotation's posted restart ran left both queued (a stale configuration applied, one more input
     * restart), and the first one's run cleared the field that named the second, which onDestroy
     * then could not remove. The bookkeeping is [PendingConfigRestart], behavioural in
     * [PendingConfigRestartTest]; this pins only that the service hands it the Handler and its
     * superseded-clamp release.
     */
    @Test
    fun aLaterChangeSupersedesAPostedRestart() {
        assertWithMessage("the restart queue posts on, and removes from, the service's Handler")
            .that(service).containsMatch(
                """PendingConfigRestart\s*\(\s*post\s*=\s*\{\s*_handler\.post\s*\(\s*it\s*\)\s*\}\s*,\s*remove\s*=\s*\{\s*_handler\.removeCallbacks\s*\(\s*it\s*\)\s*\}"""
            )
        val changed = KotlinSourceScan.withoutDestroyedGuard(body(Regex("""\boverride\s+fun\s+onConfigurationChanged\s*\(""")), "onConfigurationChanged")
        assertWithMessage("a superseding rotation that needs no clamp ends the superseded one's hold")
            .that(changed).containsMatch("""endSupersededClamp\s*=\s*::endSupersededRotationClamp""")
    }

    @Test
    fun theClampIsReleasedAfterTheRestartAndAPendingRestartDiesWithTheService() {
        val changed = KotlinSourceScan.withoutDestroyedGuard(body(Regex("""\boverride\s+fun\s+onConfigurationChanged\s*\(""")), "onConfigurationChanged")
        val superCall = at(changed, """\bsuper\.onConfigurationChanged\s*\(""")
        val release = at(changed, """(?<![\w.])releaseRotationClamp\s*\(""")
        assertWithMessage("the window goes back to WRAP_CONTENT after the restart").that(release).isGreaterThan(superCall)
        val destroy = body(Regex("""\boverride\s+fun\s+onDestroy\s*\("""))
        assertWithMessage("onDestroy drops a restart still posted")
            .that(destroy).containsMatch("""_pendingConfigChange\.cancel\s*\(\s*\)""")
    }

    @Test
    fun everyShownLayoutCapsAnOpenPane() {
        val check = body(Regex("""\bprivate\s+fun\s+checkWindowHeight\s*\("""))
        assertWithMessage("the layout check caps the pane")
            .that(check).containsMatch("""(?<![\w.])updatePaneHeightCap\s*\(""")
        val cap = body(Regex("""\bprivate\s+fun\s+updatePaneHeightCap\s*\("""))
        assertWithMessage("from the policy, with the keyboard's height")
            .that(cap).containsMatch("""RotationHeightClamp\.paneHeightCap\s*\(""")
        assertWithMessage("handed to the receiver")
            .that(cap).containsMatch("""_receiver\?\.setPaneHeightCap\s*\(""")
        val show = body(Regex("""\bprivate\s+fun\s+showContentPane\s*\("""), receiver)
        assertWithMessage("a pane opens at the capped height")
            .that(show).containsMatch("""effectivePaneHeight\s*\(\s*\)""")
    }

    @Test
    fun aShowRequestWithoutAnInputStartReconcilesTheTypedWord() {
        val requested = body(Regex("""\boverride\s+fun\s+onShowInputRequested\s*\("""))
        val reconcile = at(requested, """_suggestionHandler\.reconcileTypedWordWithEditor\s*\(\s*currentInputConnection""")
        assertWithMessage("onShowInputRequested checks the tracked word against the editor").that(reconcile).isAtLeast(0)
        assertWithMessage("only for a view already shown (no onStartInputView follows)")
            .that(requested).containsMatch("""\bisInputViewShown\b""")
        assertWithMessage("a dropped word asks auto-capitalisation again")
            .that(at(requested, """(?<![\w.])restoreAutoCapitalisation\s*\(""")).isGreaterThan(reconcile)
    }

    // N1 residual (r42 2026-12-01, Saga .83 / Note10+ build/nov30-r42-*).

    @Test
    fun theRestartsResetOfTheHeightIsUndoneUntilTheNewKeyboardHasCappedThePane() {
        val changed = KotlinSourceScan.withoutDestroyedGuard(body(Regex("""\boverride\s+fun\s+onConfigurationChanged\s*\(""")), "onConfigurationChanged")
        val superCall = at(changed, """\bsuper\.onConfigurationChanged\s*\(""")
        val restartDone = at(changed, """_rotationClampHold\.onRestartDone\s*\(""")
        assertWithMessage("after the restart (its window show reset the height) the hold decides")
            .that(restartDone).isGreaterThan(superCall)
        val clampFun = body(Regex("""\bprivate\s+fun\s+clampWindowForRotation\s*\("""))
        assertWithMessage("the clamp starts the hold").that(clampFun).containsMatch("""_rotationClampHold\.onClamped\s*\(""")
        val check = body(Regex("""\bprivate\s+fun\s+checkWindowHeight\s*\("""))
        val layout = at(check, """_rotationClampHold\.onShownLayout\s*\(""")
        assertWithMessage("a shown layout of the new keyboard ends the hold").that(layout).isAtLeast(0)
        assertWithMessage("before any refit of the held window")
            .that(layout).isLessThan(at(check, """_windowRefit\.onLayout\s*\("""))
        val hidden = body(Regex("""\boverride\s+fun\s+onWindowHidden\s*\("""))
        assertWithMessage("a hide releases a held height")
            .that(hidden).containsMatch("""_rotationClampHold\.onHiddenOrExpired\s*\(""")
        val destroy = body(Regex("""\boverride\s+fun\s+onDestroy\s*\("""))
        assertWithMessage("the hold's timeout dies with the service")
            .that(destroy).containsMatch("""_handler\.removeCallbacks\s*\(\s*_rotationClampExpiry\s*\)""")
    }

    @Test
    fun theOpenPaneIsNotLaidOutWhileTheClampedWindowHoldsTheOldViews() {
        // Saga r42: emoji pane 3/13 blurred, its two slowest clamped draws (40, 48 ms against 14-36 ms)
        // among them; the clamped traversal re-laid the portrait emoji grid out at the new width.
        val clampFun = body(Regex("""\bprivate\s+fun\s+clampWindowForRotation\s*\("""))
        assertWithMessage("the clamp takes the open pane out of its layout")
            .that(clampFun).containsMatch("""_receiver\?\.suspendOpenPaneLayout\s*\(""")
        val changed = KotlinSourceScan.withoutDestroyedGuard(body(Regex("""\boverride\s+fun\s+onConfigurationChanged\s*\(""")), "onConfigurationChanged")
        assertWithMessage("the restart brings it back")
            .that(at(changed, """_receiver\?\.resumeOpenPaneLayout\s*\(""")).isGreaterThan(at(changed, """\bsuper\.onConfigurationChanged\s*\("""))
        val release = body(Regex("""\bprivate\s+fun\s+releaseRotationClamp\s*\("""))
        assertWithMessage("and every release of the clamp")
            .that(release).containsMatch("""_receiver\?\.resumeOpenPaneLayout\s*\(""")
        val suspend = body(Regex("""\bfun\s+suspendOpenPaneLayout\s*\("""), receiver)
        assertThat(suspend).containsMatch("""View\.GONE""")
        val show = body(Regex("""\bprivate\s+fun\s+showContentPane\s*\("""), receiver)
        assertWithMessage("a pane opened while suspended is laid out")
            .that(show).containsMatch("""resumeOpenPaneLayout\s*\(""")
    }

    @Test
    fun aRotationReadsTheEditorsConnectionAndALostOneEndsItsShow() {
        val changed = KotlinSourceScan.withoutDestroyedGuard(body(Regex("""\boverride\s+fun\s+onConfigurationChanged\s*\(""")), "onConfigurationChanged")
        assertWithMessage("after the restart's reads the connection is probed")
            .that(at(changed, """(?<![\w.])probeRotationConnection\s*\(""")).isGreaterThan(at(changed, """\bsuper\.onConfigurationChanged\s*\("""))
        val hidden = body(Regex("""\boverride\s+fun\s+onWindowHidden\s*\("""))
        val probe = at(hidden, """(?<![\w.])probeRotationConnection\s*\(""")
        assertWithMessage("and at the app's hide, before the guard decides").that(probe).isAtLeast(0)
        assertThat(probe).isLessThan(at(hidden, """_rotationGuard\.onWindowHidden\s*\("""))
        val probeFun = body(Regex("""\bprivate\s+fun\s+probeRotationConnection\s*\("""))
        assertThat(probeFun).containsMatch("""getTextBeforeCursor\s*\(""")
        assertThat(probeFun).containsMatch("""RotationShowGuard\.readSaysConnectionLost\s*\(""")
        assertThat(probeFun).containsMatch("""_rotationGuard\.onConnectionLost\s*\(""")
        // r43 (Saga .83 / Note10+): a hide 16-28 s after a rotation still ran the probe. Only the
        // guard's own window counts, and the guard's own clock decides it.
        assertWithMessage("the probe runs only inside the guard's window")
            .that(probeFun).containsMatch("""_rotationGuard\.isGuarding\s*\(""")
        assertThat(probeFun).doesNotContainMatch("""_rotationGuard\.isArmed\b""")
        assertWithMessage("the hide's log line is the rotation's only inside the window")
            .that(hidden).containsMatch("""val\s+guarded\s*=\s*_rotationGuard\.isGuarding\s*\(""")
        // r43 D (Pixel / Saga .83): Settings' relaunch answered inactive from its OLD window and
        // its new window kept `te`; dropping the word there made the IME forget what the field
        // still holds. The probe only marks; the word goes when the guard ends with the connection
        // still lost (no recreated window replaced it).
        assertWithMessage("the probe itself drops nothing")
            .that(probeFun).doesNotContainMatch("""dropTrackedWord\s*\(""")
        val tick = body(Regex("""\bprivate\s+val\s+_rotationShowTick\s*="""))
        assertWithMessage("a word typed for the lost page is dropped when the guard ends on it")
            .that(tick).containsMatch("""lastHideWasForALostConnection[\s\S]{0,400}_suggestionHandler\.dropTrackedWord\s*\(""")
    }
}
