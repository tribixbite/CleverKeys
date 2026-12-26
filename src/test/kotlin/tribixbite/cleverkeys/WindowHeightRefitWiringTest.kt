package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Pins how `CleverKeysService` feeds [WindowHeightRefit] (Saga r34, 2026-11-29). The policy is
 * pure and tested on its own ([WindowHeightRefitTest]); the service cannot be constructed in a
 * JVM test, so this reads its source, comments stripped, calls anchored at word boundaries (the
 * same approach as [RotationUserInputWiringTest]).
 *
 * The bug: rotated while the keyboard was hidden, the keyboard came back in a window left at the
 * height it had before the rotation (760 px, the landscape height, for 886 px of portrait
 * content). The IME window is WRAP_CONTENT (WindowLayoutUtils), so its height is whatever the
 * window manager last gave it; once the content was measured to fit that stale height nothing
 * asked for another layout until the keyboard was hidden and shown again. The contract: every
 * configuration change arms the check, and every layout of the IME window runs it, asking the
 * shown input view for a new layout when the window is shorter than its content.
 */
class WindowHeightRefitWiringTest {

    private val service: String by lazy {
        val f = File(KotlinSourceScan.sourceRoot, "CleverKeysService.kt")
        assertWithMessage("expected ${f.path} (run from the project root)").that(f.isFile).isTrue()
        KotlinSourceScan.stripComments(f.readText())
    }

    /** The body of the function declared by [signature]: from its opening brace to the matching one. */
    private fun body(signature: Regex): String {
        val m = signature.find(service)
        assertWithMessage("declaration $signature in CleverKeysService.kt").that(m).isNotNull()
        val open = service.indexOf('{', m!!.range.last)
        var depth = 0
        for (i in open until service.length) {
            when (service[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return service.substring(open + 1, i)
            }
        }
        throw AssertionError("unbalanced braces after $signature")
    }

    private val keyboardView: String by lazy {
        val f = File(KotlinSourceScan.sourceRoot, "Keyboard2View.kt")
        assertWithMessage("expected ${f.path} (run from the project root)").that(f.isFile).isTrue()
        KotlinSourceScan.stripComments(f.readText())
    }

    /** As [body], in [source]. */
    private fun bodyIn(source: String, signature: Regex): String {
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

    private fun calls(body: String, call: String): Boolean =
        Regex("""(?<![\w.])${Regex.escape(call)}\s*\(""").containsMatchIn(body)

    @Test
    fun everyConfigurationChangeArmsTheCheck() {
        val changed = body(Regex("""\boverride\s+fun\s+onConfigurationChanged\s*\("""))
        assertWithMessage("onConfigurationChanged arms the window height check")
            .that(calls(changed, "_windowRefit.onConfigurationChanged")).isTrue()
    }

    @Test
    fun theImeWindowsLayoutsRunTheCheckOnTheShownInputView() {
        val set = body(Regex("""\boverride\s+fun\s+setInputView\s*\("""))
        assertWithMessage("setInputView remembers the view it shows, for the check")
            .that(set).containsMatch("""(?<![\w.])_shownInputView\s*=\s*shown\b""")
        assertWithMessage("setInputView installs the layout listener on the IME window")
            .that(calls(set, "installWindowRefit")).isTrue()
        val install = body(Regex("""\bprivate\s+fun\s+installWindowRefit\s*\("""))
        assertWithMessage("the listener goes on the IME window's decor view")
            .that(install).containsMatch("""(?<![\w.])window\?\.window\?\.decorView\b""")
        assertWithMessage("the listener is added to the IME window's view tree")
            .that(install).containsMatch("""\.viewTreeObserver\.addOnGlobalLayoutListener\s*\(\s*_windowRefitListener\s*\)""")
        val check = body(Regex("""\bprivate\s+fun\s+checkWindowHeight\s*\("""))
        assertWithMessage("the check reads the shown state, the content's wanted height and the height the window gives the view")
            .that(check).containsMatch("""_windowRefit\.onLayout\s*\(\s*isTileWindowVisible\s*\(\s*\)\s*,\s*wanted\s*,\s*inWindow\s*\)""")
        assertWithMessage("measured from the shown view")
            .that(check).containsMatch("""val\s+wanted\s*=\s*wantedHeight\s*\(\s*view\s*\)""")
        assertWithMessage("measured from the shown view")
            .that(check).containsMatch("""val\s+inWindow\s*=\s*heightInWindow\s*\(\s*view\s*\)""")
        // Pre-tag latency audit 2026-12-02: the check runs on every layout pass; the two heights
        // (a list and an IntArray each time) are measured only while a change armed it.
        val armed = Regex("""if\s*\(\s*_windowRefit\.isArmed\s*\)""").find(check)?.range?.first ?: -1
        assertWithMessage("the heights are measured only while the check is armed").that(armed).isAtLeast(0)
        assertWithMessage("the heights are measured only while the check is armed")
            .that(armed).isLessThan(Regex("""wantedHeight\s*\(\s*view\s*\)""").find(check)!!.range.first)
        assertWithMessage("a window shorter than its content gets a new layout of the shown view")
            .that(check).containsMatch("""view\.requestLayout\s*\(""")
    }

    /**
     * Saga r35: a configuration change made while hidden gets the window's height set before the
     * window is shown. `onWindowShown` runs before the platform's `mWindow.show()`
     * (InputMethodService.showWindowInner), so the height goes there; the change records whether
     * the keyboard was shown; the first shown layout and a hide give WRAP_CONTENT back.
     */
    @Test
    fun aChangeWhileHiddenSetsTheWindowHeightBeforeTheShow() {
        val changed = body(Regex("""\boverride\s+fun\s+onConfigurationChanged\s*\("""))
        assertWithMessage("the change tells the check whether the keyboard was shown")
            .that(changed).containsMatch("""_windowRefit\.onConfigurationChanged\s*\(\s*isTileWindowVisible\s*\(\s*\)\s*\)""")
        val shown = body(Regex("""\boverride\s+fun\s+onWindowShown\s*\("""))
        assertWithMessage("onWindowShown sets the height before the window is shown")
            .that(calls(shown, "setWindowHeightBeforeShow")).isTrue()
        val set = body(Regex("""\bprivate\s+fun\s+setWindowHeightBeforeShow\s*\("""))
        assertWithMessage("the height comes from the policy, asked with the measured content and the window's height")
            .that(set).containsMatch("""_windowRefit\.heightToSetBeforeShow\s*\(\s*wanted\s*,\s*window\.decorView\.height\s*\)""")
        assertWithMessage("and is set on the IME window")
            .that(calls(set, "WindowLayoutUtils.updateLayoutHeightOf")).isTrue()
        // Minecraft landscape resize (Saga .83, 2026-12-19): no measure at the display's width on
        // an ordinary re-show, and a real layout after the one that does run.
        val guard = Regex("""if\s*\(\s*!\s*_windowRefit\.wantsHeightBeforeShow\s*\)\s*return""").find(set)?.range?.first ?: -1
        assertWithMessage("an ordinary show returns before measuring").that(guard).isAtLeast(0)
        assertWithMessage("an ordinary show returns before measuring")
            .that(guard).isLessThan(Regex("""view\.measure\s*\(""").find(set)!!.range.first)
        assertWithMessage("the display-width measure is followed by a real layout")
            .that(set).containsMatch("""view\.measure\s*\([\s\S]*view\.requestLayout\s*\(\s*\)""")
        val check = body(Regex("""\bprivate\s+fun\s+checkWindowHeight\s*\("""))
        assertWithMessage("the first shown layout releases it")
            .that(check).containsMatch("""_windowRefit\.releaseHeightAfterLayout\s*\(\s*isTileWindowVisible\s*\(\s*\)\s*\)""")
        val hidden = body(Regex("""\boverride\s+fun\s+onWindowHidden\s*\("""))
        assertWithMessage("a hide releases it")
            .that(hidden).containsMatch("""_windowRefit\.releaseHeightOnHide\s*\(\s*\)\s*\)\s*wrapWindowHeight\s*\(""")
    }

    /**
     * Note10+ first show (Samsung gesture navigation without the hint, 2026-12-01): the
     * navigation bar inset reaches the keyboard view after the window was sized without it, with
     * no configuration change, and the bottom row sat at the screen edge under the system's bar.
     * The contract: every change of the insets the view pads its keys by reaches the service,
     * which arms the same window-height check; a theme preview (not the IME window) never does.
     */
    @Test
    fun aChangeOfTheKeyboardsInsetsArmsTheCheck() {
        val apply = bodyIn(keyboardView, Regex("""\bprivate\s+fun\s+applySystemBarInsets\s*\("""))
        assertWithMessage("a dispatched inset change is reported")
            .that(calls(apply, "noteInsetsChanged")).isTrue()
        assertWithMessage("after the early return for unchanged insets")
            .that(apply.indexOf("noteInsetsChanged")).isGreaterThan(apply.indexOf("_insets_bottom = insets.bottom"))
        val measure = bodyIn(keyboardView, Regex("""\boverride\s+fun\s+onMeasure\s*\("""))
        assertWithMessage("insets recovered inside a measure pass are reported when they changed")
            .that(measure).containsMatch("""if\s*\(\s*changed\s*\)\s*noteInsetsChanged\s*\(""")
        val note = bodyIn(keyboardView, Regex("""\bprivate\s+fun\s+noteInsetsChanged\s*\("""))
        assertWithMessage("the view tells the service, never from a theme preview")
            .that(note).containsMatch("""if\s*\(\s*!_previewMode\s*\)\s*_keyboard2\?\.onKeyboardInsetsChanged\s*\(""")
        val changed = body(Regex("""\bfun\s+onKeyboardInsetsChanged\s*\("""))
        assertWithMessage("the service arms the window height check")
            .that(calls(changed, "_windowRefit.onInsetsChanged")).isTrue()
    }

    /**
     * The minimized bar pads itself for the navigation bar too (Note10+, 2026-12-26): rotated back
     * to portrait, the inset came after the window was sized, the bar stayed 78 px instead of
     * 204, inside the system's gesture strip, and no tap reached it.
     */
    @Test
    fun aChangeOfTheMinimizedViewsInsetsArmsTheCheck() {
        val f = File(KotlinSourceScan.sourceRoot, "minimize/MinimizedKeyboardView.kt")
        val minimized = KotlinSourceScan.stripComments(f.readText())
        val listener = bodyIn(minimized, Regex("""\bsetOnApplyWindowInsetsListener\b"""))
        assertWithMessage("a changed inset is reported after the new layout is asked for")
            .that(listener).containsMatch("""requestLayout\s*\(\s*\)[\s\S]*onInsetsChanged\?\.invoke\s*\(""")
        assertWithMessage("the service arms the same check for the minimized view")
            .that(service).containsMatch(
                """MinimizedKeyboardView\s*\(\s*this\s*\)\.apply\s*\{[\s\S]{0,80}\bonInsetsChanged\s*=\s*::onKeyboardInsetsChanged"""
            )
    }
}
