package tribixbite.cleverkeys

import android.content.Context
import android.graphics.Color
import android.view.ContextThemeWrapper
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.theme.KeyboardColorScheme
import tribixbite.cleverkeys.theme.darkKeyboardColorScheme
import tribixbite.cleverkeys.theme.lightKeyboardColorScheme
import tribixbite.cleverkeys.theme.ThemeProvider

/**
 * Tests for issue #92: Custom background color ignored in custom themes.
 *
 * Root cause: Custom/decorative themes use Config.getThemeId() which maps to
 * R.style.CleverKeysDark. The XML attribute ?attr/colorKeyboard in that style
 * is hardcoded to #1E1030. The custom KeyboardColorScheme.keyboardBackground
 * is stored in Theme.colorNavBar (for system nav bar) but never applied to
 * the actual keyboard view background.
 *
 * Fix: Theme.colorKeyboardBackground must be populated from the color scheme
 * in the runtime constructor, and Keyboard2View must apply it programmatically
 * when using runtime themes.
 */
@RunWith(AndroidJUnit4::class)
class CustomThemeBackgroundTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
    }

    // ── Color scheme data integrity ─────────────────────────────────────

    @Test
    fun testDarkColorSchemeHasNonTransparentBackground() {
        val scheme = darkKeyboardColorScheme()
        val bg = scheme.keyboardBackground
        assertNotEquals("Dark scheme background should not be transparent",
            ComposeColor.Transparent, bg)
        // Default dark background is #1E1E1E
        assertEquals("Dark scheme background should be near-black",
            0xFF1E1E1E.toInt(), composeColorToArgb(bg))
    }

    @Test
    fun testLightColorSchemeHasNonTransparentBackground() {
        val scheme = lightKeyboardColorScheme()
        val bg = scheme.keyboardBackground
        assertNotEquals("Light scheme background should not be transparent",
            ComposeColor.Transparent, bg)
        // Default light background is Grey 200 (#EEEEEE)
        assertEquals("Light scheme background should be Grey 200",
            0xFFEEEEEE.toInt(), composeColorToArgb(bg))
    }

    // ── Theme runtime constructor ───────────────────────────────────────

    @Test
    fun testThemeNavBarMatchesKeyboardBackground() {
        // Theme.colorNavBar is set from keyboardBackground (for system nav bar)
        val customBg = ComposeColor(0xFF00FF00)  // Green
        val scheme = darkKeyboardColorScheme().copy(keyboardBackground = customBg)
        val theme = Theme(context, scheme)

        val expectedArgb = Color.argb(255, 0, 255, 0)
        assertEquals("Theme.colorNavBar should match keyboardBackground",
            expectedArgb, theme.colorNavBar)
    }

    @Test
    fun testThemeKeyboardBackgroundFromRuntimeScheme() {
        // BUG #92 (fixed): the runtime constructor must populate Theme.colorKeyboardBackground
        // from the color scheme's keyboardBackground, so Keyboard2View can apply it.
        val customBg = ComposeColor(0xFFFF0000)  // Red
        val scheme = darkKeyboardColorScheme().copy(keyboardBackground = customBg)
        val theme = Theme(context, scheme)

        val expectedArgb = Color.argb(255, 255, 0, 0)

        // colorKeyboardBackground should expose the custom background color
        // so Keyboard2View can apply it programmatically
        assertNotEquals(
            "Theme.colorKeyboardBackground should not be 0 for runtime themes",
            0, theme.colorKeyboardBackground)
        assertEquals(
            "Theme.colorKeyboardBackground should match custom scheme's keyboardBackground",
            expectedArgb, theme.colorKeyboardBackground)
    }

    @Test
    fun testThemeKeyboardBackgroundNonZeroForGreenScheme() {
        // Different color to verify it's not coincidentally matching
        val customBg = ComposeColor(0xFF00CC00)  // Dark green
        val scheme = darkKeyboardColorScheme().copy(keyboardBackground = customBg)
        val theme = Theme(context, scheme)

        val expectedArgb = Color.argb(255, 0, 204, 0)
        assertEquals(
            "Theme.colorKeyboardBackground should match dark green background",
            expectedArgb, theme.colorKeyboardBackground)
    }

    // ── XML theme constructor ───────────────────────────────────────────

    @Test
    fun testCleverKeysDarkHasHardcodedBackground() {
        // CleverKeysDark theme has colorKeyboard=#1E1030: the base every runtime theme
        // inflates with, which is why the runtime colour must be applied programmatically.
        val themedCtx = ContextThemeWrapper(context, R.style.CleverKeysDark)
        val ta = themedCtx.obtainStyledAttributes(intArrayOf(R.attr.colorKeyboard))
        val xmlBg = try { ta.getColor(0, 0) } finally { ta.recycle() }

        assertEquals("CleverKeysDark colorKeyboard should be #1E1030",
            Color.parseColor("#1E1030"), xmlBg)
    }

    @Test
    fun testCustomThemeGetsCleverKeysDarkXmlBase() {
        // Runtime themes (custom_*, decorative_*) take the CleverKeysDark base style whatever
        // the system mode, so the XML-resolved colorKeyboard is always #1E1030 for them.
        assertEquals(R.style.CleverKeysDark, Config.builtInThemeStyleId("custom_x", systemLight = false))
        assertEquals(R.style.CleverKeysDark, Config.builtInThemeStyleId("custom_x", systemLight = true))
        assertEquals(R.style.CleverKeysDark, Config.builtInThemeStyleId("decorative_x", systemLight = true))
    }

    // ── Helper ──────────────────────────────────────────────────────────

    private fun composeColorToArgb(color: ComposeColor): Int {
        return Color.argb(
            (color.alpha * 255).toInt(),
            (color.red * 255).toInt(),
            (color.green * 255).toInt(),
            (color.blue * 255).toInt()
        )
    }
}
