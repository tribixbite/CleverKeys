package tribixbite.cleverkeys

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Integration tests for Config settings: a stored preference must reach its Config field
 * through [Config.refresh], and a missing one must resolve to the shipped [Defaults] value.
 *
 * Every test edits the GLOBAL config's own preferences ([Config.globalPrefs]) through
 * [withPrefs], which restores the previous stored values and refreshes again afterwards, so
 * no test leaks a setting into the next. Writing a `@JvmField var` and reading it back (what
 * the toggle tests here used to do) only tested Kotlin field assignment.
 */
@RunWith(AndroidJUnit4::class)
class ConfigIntegrationTest {

    private lateinit var context: Context
    private lateinit var config: Config

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        // Fail ALL tests loudly if unavailable (ARC-044).
        assertTrue(
            "Config must initialize for this suite to be meaningful",
            TestConfigHelper.ensureConfigInitialized(context)
        )
        config = Config.globalConfig()
    }

    /**
     * Applies [edit] to the global config's preferences, re-reads them with [Config.refresh],
     * runs [block], then puts every key [edit] touched back as it was and refreshes again.
     */
    private fun withPrefs(edit: SharedPreferences.Editor.() -> Unit, block: (Config) -> Unit) {
        val prefs = Config.globalPrefs()
        val before = prefs.all.toMap()
        val touched = mutableSetOf<String>()
        // Record which keys the edit touches by diffing the stored map after it lands.
        prefs.edit().apply(edit).commit()
        val after = prefs.all
        (before.keys + after.keys).filterTo(touched) { before[it] != after[it] }
        try {
            config.refresh(context.resources, null)
            block(config)
        } finally {
            prefs.edit().apply {
                for (key in touched) {
                    when (val v = before[key]) {
                        null -> remove(key)
                        is Boolean -> putBoolean(key, v)
                        is Int -> putInt(key, v)
                        is Long -> putLong(key, v)
                        is Float -> putFloat(key, v)
                        is String -> putString(key, v)
                        is Set<*> -> putStringSet(key, v.filterIsInstance<String>().toSet())
                    }
                }
            }.commit()
            config.refresh(context.resources, null)
        }
    }

    /** Stores [key] = true, then false, and asserts [field] follows each through refresh. */
    private fun assertBooleanPrefReachesConfig(key: String, field: (Config) -> Boolean) {
        withPrefs({ putBoolean(key, true) }) { assertTrue("$key=true must reach Config", field(it)) }
        withPrefs({ putBoolean(key, false) }) { assertFalse("$key=false must reach Config", field(it)) }
    }

    // =========================================================================
    // Basic config tests
    // =========================================================================

    @Test
    fun testConfigAvailable() {
        assertSame(
            "Setup's config must be the global singleton",
            config, Config.globalConfig()
        )
    }

    // =========================================================================
    // Stored toggles reach their Config field
    // =========================================================================

    @Test
    fun testAutocapitalizationToggle() =
        assertBooleanPrefReachesConfig("autocapitalisation") { it.autocapitalisation }

    @Test
    fun testSwipeTypingToggle() =
        assertBooleanPrefReachesConfig("swipe_typing_enabled") { it.swipe_typing_enabled }

    @Test
    fun testSwipeMinDistance() {
        val distance = config.swipe_min_distance_percent
        assertTrue("Swipe min distance should be positive", distance > 0)
    }

    /** The master haptic switch is stored as `vibration_enabled`, not `haptic_enabled`. */
    @Test
    fun testHapticEnabledToggle() =
        assertBooleanPrefReachesConfig("vibration_enabled") { it.haptic_enabled }

    @Test
    fun testHapticKeyPress() =
        assertBooleanPrefReachesConfig("haptic_key_press") { it.haptic_key_press }

    @Test
    fun testAutoCorrectionEnabled() =
        assertBooleanPrefReachesConfig("autocorrect_enabled") { it.autocorrect_enabled }

    // =========================================================================
    // Keyboard layout settings
    // =========================================================================

    /** The stored height for the current orientation becomes [Config.keyboardHeightPercent]. */
    @Test
    fun testKeyboardHeightPercent() {
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val key = KeyboardHeightPrefs.outerKey(landscape)
        withPrefs({ putInt(key, 42) }) {
            assertEquals("$key=42 must reach Config", 42, it.keyboardHeightPercent)
        }
        // Out of range is clamped to the slider's range, never stored as-is.
        withPrefs({ putInt(key, 999) }) {
            assertEquals(SettingsRanges.KEYBOARD_HEIGHT.last, it.keyboardHeightPercent)
        }
    }

    // =========================================================================
    // Tap settings
    // =========================================================================

    @Test
    fun testTapDurationThreshold() {
        val threshold = config.tap_duration_threshold
        assertTrue("Tap duration should be positive", threshold > 0)
    }

    // =========================================================================
    // Theme settings
    // =========================================================================

    /** `theme` is declared `= 0`; refresh must resolve it to a real style resource. */
    @Test
    fun testThemeId() {
        assertNotEquals("Theme resource id must be resolved", 0, config.theme)
    }

    @Test
    fun testThemeName() {
        assertTrue("Theme name must be a non-blank identifier", config.themeName.isNotBlank())
    }

    // =========================================================================
    // Longpress settings
    // =========================================================================

    @Test
    fun testLongpressTimeout() {
        withPrefs({ putInt("longpress_timeout", 432) }) { assertEquals(432L, it.longPressTimeout) }
        withPrefs({ remove("longpress_timeout") }) {
            assertEquals(Defaults.LONGPRESS_TIMEOUT.toLong(), it.longPressTimeout)
        }
    }

    @Test
    fun testLongpressInterval() {
        withPrefs({ putInt("longpress_interval", 77) }) { assertEquals(77, it.longPressInterval) }
        withPrefs({ remove("longpress_interval") }) {
            assertEquals(Defaults.LONGPRESS_INTERVAL.toLong(), it.longPressInterval)
        }
    }

    // =========================================================================
    // Defaults: a missing preference resolves to the shipped default
    // =========================================================================

    @Test
    fun testWordPredictionEnabled() {
        withPrefs({ remove("word_prediction_enabled") }) {
            assertEquals(Defaults.WORD_PREDICTION_ENABLED, it.word_prediction_enabled)
        }
        assertBooleanPrefReachesConfig("word_prediction_enabled") { it.word_prediction_enabled }
    }

    @Test
    fun testSuggestionBarOpacity() {
        val opacity = config.suggestion_bar_opacity
        assertTrue("Opacity should be between 0 and 100", opacity in 0..100)
    }

    @Test
    fun testShortGesturesEnabled() {
        withPrefs({ remove("short_gestures_enabled") }) {
            assertEquals(Defaults.SHORT_GESTURES_ENABLED, it.short_gestures_enabled)
        }
        assertBooleanPrefReachesConfig("short_gestures_enabled") { it.short_gestures_enabled }
    }

    @Test
    fun testShortGestureMinDistance() {
        withPrefs({ putInt("short_gesture_min_distance", 37) }) {
            assertEquals(37, it.short_gesture_min_distance.v)
        }
        withPrefs({ remove("short_gesture_min_distance") }) {
            assertEquals(Defaults.SHORT_GESTURE_MIN_DISTANCE, it.short_gesture_min_distance.v)
        }
    }

    // =========================================================================
    // Multi-language settings
    // =========================================================================

    /** With no layout bound to a language, the user's stored primary language is active. */
    @Test
    fun testPrimaryLanguage() {
        withPrefs({ putString(LanguagePrefs.PRIMARY, "fr") }) {
            assertEquals("fr", it.primary_language)
        }
        withPrefs({ remove(LanguagePrefs.PRIMARY) }) {
            assertEquals(Defaults.PRIMARY_LANGUAGE, it.primary_language)
        }
    }

    /** Stored as `pref_auto_detect_language`. */
    @Test
    fun testAutoDetectLanguage() {
        withPrefs({ remove("pref_auto_detect_language") }) {
            assertEquals(Defaults.AUTO_DETECT_LANGUAGE, it.auto_detect_language)
        }
        assertBooleanPrefReachesConfig("pref_auto_detect_language") { it.auto_detect_language }
    }

    // =========================================================================
    // Swipe trail settings
    // =========================================================================

    @Test
    fun testSwipeTrailEnabled() {
        withPrefs({ remove("swipe_trail_enabled") }) {
            assertEquals(Defaults.SWIPE_TRAIL_ENABLED, it.swipe_trail_enabled)
        }
        assertBooleanPrefReachesConfig("swipe_trail_enabled") { it.swipe_trail_enabled }
    }

    @Test
    fun testSwipeTrailWidth() {
        val width = config.swipe_trail_width
        assertTrue("Trail width should be positive", width > 0)
    }

    // =========================================================================
    // Swipe sensitivity settings
    // =========================================================================

    @Test
    fun testSwipeMinKeyDistanceHasValue() {
        val minKeyDistance = config.swipe_min_key_distance
        assertTrue("Swipe min key distance should be positive", minKeyDistance > 0)
    }

    @Test
    fun testSwipeMinDwellTimeHasValue() {
        withPrefs({ putInt("swipe_min_dwell_time", 23) }) { assertEquals(23L, it.swipe_min_dwell_time) }
        withPrefs({ remove("swipe_min_dwell_time") }) {
            assertEquals(Defaults.SWIPE_MIN_DWELL_TIME.toLong(), it.swipe_min_dwell_time)
        }
    }

    // The swipe sensitivity presets' values are pinned by the pure
    // SwipeSensitivityPresetsTest against the real table (2026-11-24); the four tests that
    // stood here compared local constants and kept passing while Medium drifted off the defaults.
}
