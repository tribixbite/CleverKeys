package tribixbite.cleverkeys

import android.Manifest
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/**
 * A locale or font-size change through a SHOWN keyboard (audit 2026-12-09 row 28). Rotation and
 * night mode already run through the real service (`ModifierStateAcrossResetsInstrumentedTest`,
 * `NightModeKeyboardHeightInstrumentedTest`); these two inputs take the same restart path
 * (`CleverKeysService.onConfigurationChanged` → the platform's input restart → `onStartInputView`)
 * and had no test.
 *
 *  - Font size: the system font scale reaches the service, and the key view keeps its height and
 *    row height (key sizes come from the keyboard-height setting, not from `sp`).
 *  - Locale: a system locale change reaches the service, and the Enter key's action label for a
 *    search field is read again in the new language ("Suchen"), with the keyboard still shown.
 *
 * Real IME, real field ([ClipboardEditTestActivity] hosting an [EditText]; the activity is
 * recreated by both changes, so the field is focused again after each, as an app restores it).
 * Leaves no trace: the font scale, the system locales, the keyboard package's app locales and the
 * IME are restored. The font-scale test skips (logged `SKIPPED:` for the CI grep) where the
 * platform does not deliver the scale to the input method's process; the system locale is always
 * delivered, so there a missing delivery fails.
 */
@RunWith(AndroidJUnit4::class)
class LocaleAndFontScaleChangeInstrumentedTest {

    @get:Rule
    val showImeWithHardKeyboard = ShowImeWithHardKeyboardRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)
        ).bufferedReader().use { it.readText().trim() }

    /** Polls [condition] on the main thread every 100 ms; false at the deadline. */
    private fun within(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            var ok = false
            instrumentation.runOnMainSync { ok = condition() }
            if (ok) return true
            Thread.sleep(100L)
        }
        return false
    }

    private fun state(): String {
        var s = ""
        instrumentation.runOnMainSync {
            val service = CleverKeysService.getInstance()
            s = "shown=${service?.isInputViewShown} height=${keyboard()?.height} " +
                "locale=${service?.resources?.configuration?.locales?.get(0)} " +
                "fontScale=${service?.resources?.configuration?.fontScale} actionLabel=${runCatching { Config.globalConfig().actionLabel }.getOrNull()}"
        }
        return s
    }

    private fun waitFor(what: String, first: Boolean = false, condition: () -> Boolean) =
        ImeTestSupport.awaitKeyboard(what, 15_000L, ::within, ::state, rerequest = first, condition = condition)

    private fun keyboardIn(view: View): Keyboard2View? {
        if (view is Keyboard2View) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) keyboardIn(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun keyboard(): Keyboard2View? =
        CleverKeysService.getInstance()?.window?.window?.decorView?.let(::keyboardIn)

    private fun shown(): Boolean =
        CleverKeysService.getInstance()?.isInputViewShown == true && (keyboard()?.height ?: 0) > 0

    /** A search field in [scenario]'s activity, focused, with the keyboard asked for. */
    private fun focusSearchField(scenario: ActivityScenario<ClipboardEditTestActivity>) {
        lateinit var editor: EditText
        scenario.onActivity { activity ->
            editor = EditText(activity).apply {
                inputType = EditorInfo.TYPE_CLASS_TEXT
                imeOptions = EditorInfo.IME_ACTION_SEARCH
            }
            activity.setContentView(editor)
            editor.requestFocus()
            activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        scenario.onActivity { activity ->
            activity.getSystemService(InputMethodManager::class.java).showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    /** The key view's height and row height, read on the main thread. */
    private fun keyGeometry(): Pair<Int, Float> {
        var g: Pair<Int, Float>? = null
        instrumentation.runOnMainSync {
            val kb = requireNotNull(keyboard()) { "no keyboard view" }
            g = kb.height to requireNotNull(kb.geometryParams()).rowHeight
        }
        return requireNotNull(g)
    }

    @Test
    fun aFontSizeChangeReachesTheShownKeyboardAndKeepsItsKeySizes() {
        val originalScale = shell("settings get system font_scale")
        var originalIme = ""
        try {
            shell("settings put system font_scale 1.0")
            originalIme = ImeTestSupport.selectCleverKeys()
            ActivityScenario.launch(ClipboardEditTestActivity::class.java).use { scenario ->
                focusSearchField(scenario)
                waitFor("keyboard shown", first = true) { shown() }
                Thread.sleep(1_500L)
                val before = keyGeometry()
                Log.i(TAG, "font scale 1.0: ${state()} geometry=$before")

                shell("settings put system font_scale 1.3")
                val delivered = within(10_000L) {
                    CleverKeysService.getInstance()?.resources?.configuration?.fontScale == 1.3f
                }
                if (!delivered) Log.e(TAG, "SKIPPED: font scale 1.3 never reached the keyboard service (${state()})")
                assumeTrue("the platform delivers the font scale to the input method", delivered)

                focusSearchField(scenario)
                waitFor("keyboard shown after the font-size change") { shown() }
                Thread.sleep(1_500L)
                val after = keyGeometry()
                Log.i(TAG, "font scale 1.3: ${state()} geometry=$after")
                assertEquals("key view height after the font-size change (${state()})", before.first, after.first)
                assertEquals("row height after the font-size change (${state()})", before.second, after.second, 0.01f)
            }
        } finally {
            if (originalScale.toFloatOrNull() != null) shell("settings put system font_scale $originalScale")
            else shell("settings delete system font_scale")
            ImeTestSupport.restoreIme(originalIme)
        }
    }

    /** The system locales before the locale test changed them; put back by [restoreSystemLocales]. */
    private var originalSystemLocales: LocaleList? = null

    /** The keyboard package's per-app locales ("" = none) before the locale test cleared them. */
    private var originalAppLocales: String? = null

    /**
     * A SYSTEM locale change (Settings > System > Languages) reaches the shown keyboard: the
     * service's resources turn German and the Enter key's action label for a search field is read
     * again in German ("Suchen"), with the keyboard still shown.
     *
     * Why the system locale and not the keyboard's per-app locale: the per-app variant
     * (`cmd locale set-app-locales`, i.e. `LocaleManager.setApplicationLocales`) skipped on CI API 34
     * on every run ("the app locale de-DE never reached the keyboard service", `a2ab34f41`): Android
     * does not deliver an app-locale override to the input method's configuration. It was replaced
     * by this test (coverage audit 2026-12-09 row 28).
     *
     * How the locale is changed (no shell command does it: `cmd locale` sets app locales only, and
     * `settings put system system_locales` is read at boot, not pushed as a configuration):
     * [SystemLocales.set] calls `com.android.internal.app.LocalePicker.updateLocales`, the call the
     * Settings app makes. It is `@UnsupportedAppUsage` with no `maxTargetSdk` (the "unsupported"
     * non-SDK list, reflectively callable at any target SDK), and it calls
     * `IActivityManager.updatePersistentConfigurationWithAttribution` from framework code, which
     * needs CHANGE_CONFIGURATION and WRITE_SETTINGS: both held by the shell, adopted for the call
     * through `UiAutomation.adoptShellPermissionIdentity`. `@After` puts the original list back and
     * reads it back.
     */
    @Test
    fun aSystemLocaleChangeRereadsTheActionLabelOfTheShownKeyboard() {
        val pkg = context.packageName
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // A per-app locale would override the system one: none while the test runs.
            // "Locales for <pkg> for user 0 are [en-US,de]" -> "en-US,de"; "[]" when none is set.
            originalAppLocales = shell("cmd locale get-app-locales $pkg").substringAfter('[', "").substringBefore(']', "").trim()
            shell("cmd locale set-app-locales $pkg")
        }
        val original = SystemLocales.get()
        originalSystemLocales = original
        Log.i(TAG, "system locales before the test: ${original.toLanguageTags()}")

        val search = R.string.key_action_search
        fun labelIn(locale: Locale): String =
            context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) }).getString(search)
        val german = labelIn(Locale.GERMANY)
        val english = labelIn(Locale.US)
        assumeTrue("the two labels differ", english != german)

        var originalIme = ""
        try {
            setSystemLocales(LocaleList(Locale.US))
            originalIme = ImeTestSupport.selectCleverKeys()
            ActivityScenario.launch(ClipboardEditTestActivity::class.java).use { scenario ->
                focusSearchField(scenario)
                waitFor("keyboard shown", first = true) { shown() }
                waitFor("English action label \"$english\"") { Config.globalConfig().actionLabel == english }

                setSystemLocales(LocaleList(Locale.GERMANY))
                val delivered = within(20_000L) {
                    CleverKeysService.getInstance()?.resources?.configuration?.locales?.get(0)?.language == "de"
                }
                assertTrue("the system locale de-DE reached the keyboard service (${state()})", delivered)

                // The activity is recreated by the change: focus the field again, as an app restores it.
                focusSearchField(scenario)
                waitFor("keyboard shown after the locale change") { shown() }
                waitFor("German action label \"$german\"") { Config.globalConfig().actionLabel == german }
                Log.i(TAG, "de-DE: ${state()}")
            }
        } finally {
            ImeTestSupport.restoreIme(originalIme)
        }
    }

    /** Sets the system locales and waits until the system reports them (the change is asynchronous). */
    private fun setSystemLocales(locales: LocaleList) {
        withShellPermissions { SystemLocales.set(locales) }
        val reported = within(20_000L) { SystemLocales.get().toLanguageTags() == locales.toLanguageTags() }
        assertTrue("system locales ${locales.toLanguageTags()} applied (now ${SystemLocales.get().toLanguageTags()})", reported)
    }

    private fun withShellPermissions(block: () -> Unit) {
        instrumentation.uiAutomation.adoptShellPermissionIdentity(
            Manifest.permission.CHANGE_CONFIGURATION,
            Manifest.permission.WRITE_SETTINGS,
        )
        try {
            block()
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }

    /** Leaves no trace: the system locales and the keyboard's per-app locales, read back. */
    @After
    fun restoreSystemLocales() {
        val pkg = context.packageName
        originalAppLocales?.let { app ->
            if (app.isEmpty()) shell("cmd locale set-app-locales $pkg")
            else shell("cmd locale set-app-locales $pkg --locales $app")
        }
        val original = originalSystemLocales ?: return
        withShellPermissions { SystemLocales.set(original) }
        val restored = within(20_000L) { SystemLocales.get().toLanguageTags() == original.toLanguageTags() }
        Log.i(TAG, "system locales restored to ${SystemLocales.get().toLanguageTags()} (wanted ${original.toLanguageTags()})")
        assertTrue("system locales restored to ${original.toLanguageTags()} (now ${SystemLocales.get().toLanguageTags()})", restored)
    }

    /**
     * The system locale list, read and written the way Settings does (`LocalePicker`, a hidden class:
     * by reflection). Both methods are `@UnsupportedAppUsage` without `maxTargetSdk` on API 24–35,
     * so the non-SDK interface checks allow them; [set] needs the shell permissions (see the test).
     */
    private object SystemLocales {
        private val picker: Class<*> by lazy { Class.forName("com.android.internal.app.LocalePicker") }

        fun get(): LocaleList = picker.getMethod("getLocales").invoke(null) as LocaleList

        fun set(locales: LocaleList) {
            try {
                picker.getMethod("updateLocales", LocaleList::class.java).invoke(null, locales)
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw e.targetException
            }
        }
    }

    private companion object {
        const val TAG = "LocaleFontScaleTest"
    }
}
