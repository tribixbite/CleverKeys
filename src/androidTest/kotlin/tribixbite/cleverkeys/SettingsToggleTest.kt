package tribixbite.cleverkeys

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented tests for settings toggles (#81, #82, #86).
 * Pins the defaults, and that the preference each Settings switch writes is what sets the Config
 * field the keyboard reads ([TestConfigHelper.assertBooleanPrefDrives]: pref, refresh, field).
 *
 * Test audit 2026-12-03: the `_ConfigToggle` cases never initialised Config, caught the
 * NullPointerException `Config.globalConfig()` throws then and passed with no assertion; had they
 * run, they wrote a field and read the same field back. The `_PrefsKey` case wrote a private
 * prefs file and read it back (SharedPreferences, not the app); it is gone.
 */
@RunWith(AndroidJUnit4::class)
class SettingsToggleTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
    }

    // =========================================================================
    // #82: Auto-space after suggestion
    // =========================================================================

    @Test
    fun testAutoSpaceAfterSuggestion_DefaultIsTrue() {
        // Default should be true (add trailing space)
        assertTrue("Default AUTO_SPACE_AFTER_SUGGESTION should be true",
            Defaults.AUTO_SPACE_AFTER_SUGGESTION)
    }

    @Test
    fun testAutoSpaceAfterSuggestion_PrefSetsConfig() {
        TestConfigHelper.assertBooleanPrefDrives(context, "auto_space_after_suggestion") { it.auto_space_after_suggestion }
    }

    // =========================================================================
    // #81: Backspace-only key repeat
    // =========================================================================

    @Test
    fun testKeyRepeatBackspaceOnly_DefaultIsTrue() {
        // 2026-05-15: flipped from false → true. Letter auto-repeat is
        // rarely useful; matches Gboard/SwiftKey UX.
        assertTrue("Default KEYREPEAT_BACKSPACE_ONLY should be true",
            Defaults.KEYREPEAT_BACKSPACE_ONLY)
    }

    @Test
    fun testKeyRepeatBackspaceOnly_PrefSetsConfig() {
        TestConfigHelper.assertBooleanPrefDrives(context, "keyrepeat_backspace_only") { it.keyrepeat_backspace_only }
    }

    // =========================================================================
    // #86: Respect IS_SENSITIVE clipboard flag
    // =========================================================================

    @Test
    fun testClipboardRespectSensitiveFlag_DefaultIsTrue() {
        // Default should be true (respect the flag)
        assertTrue("Default CLIPBOARD_RESPECT_SENSITIVE_FLAG should be true",
            Defaults.CLIPBOARD_RESPECT_SENSITIVE_FLAG)
    }

    @Test
    fun testClipboardRespectSensitiveFlag_PrefSetsConfig() {
        TestConfigHelper.assertBooleanPrefDrives(context, "clipboard_respect_sensitive_flag") { it.clipboard_respect_sensitive_flag }
    }

    // =========================================================================
    // Password Manager Exclusions (#86)
    // =========================================================================

    @Test
    fun testPasswordManagerPackages_ContainsKeePassDXLibre() {
        assertTrue("PASSWORD_MANAGER_PACKAGES should contain KeePassDX Libre",
            Defaults.PASSWORD_MANAGER_PACKAGES.contains("com.kunzisoft.keepass.libre"))
    }

    @Test
    fun testPasswordManagerPackages_ContainsChrome() {
        assertTrue("PASSWORD_MANAGER_PACKAGES should contain Chrome",
            Defaults.PASSWORD_MANAGER_PACKAGES.contains("com.android.chrome"))
    }

    @Test
    fun testPasswordManagerPackages_ContainsFirefox() {
        assertTrue("PASSWORD_MANAGER_PACKAGES should contain Firefox",
            Defaults.PASSWORD_MANAGER_PACKAGES.contains("org.mozilla.firefox"))
    }

    @Test
    fun testPasswordManagerPackages_ContainsBitwarden() {
        assertTrue("PASSWORD_MANAGER_PACKAGES should contain Bitwarden",
            Defaults.PASSWORD_MANAGER_PACKAGES.contains("com.x8bit.bitwarden"))
    }

    @Test
    fun testPasswordManagerPackages_Contains1Password() {
        assertTrue("PASSWORD_MANAGER_PACKAGES should contain 1Password",
            Defaults.PASSWORD_MANAGER_PACKAGES.contains("com.agilebits.onepassword"))
    }

    // =========================================================================
    // Debug Settings Defaults (should be OFF by default)
    // =========================================================================

    // =========================================================================
    // Autocapitalization immediate Config update
    // =========================================================================

    @Test
    fun testAutocapitalization_DefaultIsTrue() {
        // Autocapitalization should be ON by default
        assertTrue("Default AUTOCAPITALISATION should be true",
            Defaults.AUTOCAPITALISATION)
    }

    @Test
    fun testAutocapitalization_PrefSetsConfig() {
        TestConfigHelper.assertBooleanPrefDrives(context, "autocapitalisation") { it.autocapitalisation }
    }

    @Test
    fun testCapitalizeIWords_DefaultIsTrue() {
        // Capitalize I words should be ON by default (#72)
        assertTrue("Default AUTOCAPITALIZE_I_WORDS should be true",
            Defaults.AUTOCAPITALIZE_I_WORDS)
    }

    @Test
    fun testCapitalizeIWords_PrefSetsConfig() {
        TestConfigHelper.assertBooleanPrefDrives(context, "autocapitalize_i_words") { it.autocapitalize_i_words }
    }
}
