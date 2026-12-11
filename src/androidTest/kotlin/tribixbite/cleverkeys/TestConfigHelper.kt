package tribixbite.cleverkeys

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import java.io.Closeable

/**
 * Helper to initialize Config for instrumented tests.
 * Provides a real Config instance without requiring the full keyboard service.
 */
object TestConfigHelper {

    private var initialized = false

    /**
     * Initialize Config.globalConfig() for testing.
     * Safe to call multiple times - only initializes once.
     *
     * @return true if Config is now available, false if initialization failed
     */
    @Synchronized
    fun ensureConfigInitialized(context: Context): Boolean {
        if (initialized) return true

        val ok = try {
            // Check if already initialized by another test
            try {
                Config.globalConfig()
                initialized = true
                return true
            } catch (e: NullPointerException) {
                // Not initialized yet, continue
            }

            // Create test SharedPreferences
            val prefs = context.getSharedPreferences(
                "cleverkeys_test_prefs",
                Context.MODE_PRIVATE
            )

            // Initialize with defaults
            initializeDefaultPrefs(prefs)

            // Initialize Config
            Config.initGlobalConfig(
                prefs = prefs,
                res = context.resources,
                handler = null,  // No key event handler needed for tests
                foldableUnfolded = null
            )

            initialized = true
            true
        } catch (e: Exception) {
            android.util.Log.e("TestConfigHelper", "Failed to initialize Config", e)
            false
        }
        // The helper promises English (test audit 2026-12-03: it used to write the dead key
        // `primary_language`, so the language followed whatever Config derived). Thrown as an
        // Error, outside the catch above, so a wrong language fails the caller loudly.
        if (ok) {
            val language = Config.globalConfig().primary_language
            if (language != "en") throw AssertionError("TestConfigHelper: primary_language is '$language', expected 'en'")
        }
        return ok
    }

    /**
     * Set default preferences to ensure Config works correctly. Every key here is one Config
     * reads, written with the type it reads (test audit 2026-12-03: `haptic_enabled`,
     * `keyboard_height_percent`, `primary_language`, `auto_detect_language` and `margin_*` had no
     * reader, and `theme` / `swipe_min_distance` were stored as Int where Config reads a String /
     * Float). Margins and keyboard height are left at their defaults: writing zero margins here
     * would move the keys of every swipe and render class that uses this helper.
     */
    private fun initializeDefaultPrefs(prefs: SharedPreferences) {
        prefs.edit().apply {
            // Essential defaults
            putBoolean("swipe_typing_enabled", true)
            putBoolean(VIBRATION_ENABLED, true)
            putBoolean("autocapitalisation", true)
            putBoolean("autocorrect_enabled", true)
            putBoolean("word_prediction_enabled", true)
            putBoolean("swipe_trail_enabled", true)

            // Swipe settings
            putInt("swipe_min_distance_percent", 19) // 20 px on the reference 108 px key (F3)
            putFloat("swipe_trail_width", 8f)

            // Swipe engine settings
            putString("swipe_engine_mode", "ctc")
            putInt("ctc_beam_width", 100)
            putInt("onnx_xnnpack_threads", 2)

            // Tap settings
            putInt("tap_duration_threshold", 200)

            // Longpress settings
            putInt("longpress_timeout", 300)
            putInt("longpress_interval", 100)

            // Language: English only, no automatic switching.
            putString(LanguagePrefs.PRIMARY, "en")
            putBoolean("pref_auto_detect_language", false)

            // Theme: the built-in default look, by name.
            putString("theme", Defaults.THEME)

            // Short gestures
            putBoolean("short_gestures_enabled", true)
            putInt("short_gesture_min_distance", 10)

            // Suggestion bar
            putInt("suggestion_bar_opacity", 100)

            apply()
        }
    }

    /** The haptic master switch as Config reads it (`Config.haptic_enabled`). */
    const val VIBRATION_ENABLED = "vibration_enabled"

    /**
     * Writes zero left, right and bottom margins in both orientations (outer and inner screen),
     * in the percent form Config reads, with `margin_prefs_version` set so Config's one-time
     * dp-to-percent migration leaves them alone. For render fixtures that want the keyboard to
     * span the full width; the bare `margin_left` / `margin_right` keys they used before have no
     * reader (test audit 2026-12-03).
     */
    fun putZeroMargins(editor: SharedPreferences.Editor): SharedPreferences.Editor {
        editor.putInt("margin_prefs_version", 1)
        for (base in listOf(MarginPrefKeys.LEFT, MarginPrefKeys.RIGHT, MarginPrefKeys.BOTTOM)) {
            for (key in MarginPrefKeys.allOf(base)) editor.putInt(key, 0)
        }
        return editor
    }

    /**
     * Asserts that the boolean preference [key] is what sets [field]: for false, true and false
     * again, commit the value to a private prefs file, [Config.refresh], and read the field. Fails
     * when Config reads another key, ignores the stored value or inverts it (the old toggle tests
     * wrote the field and read the same field back). Replaces the global Config with one built on
     * that file; under the orchestrator each test has its own process, and the file is cleared
     * afterwards.
     */
    fun assertBooleanPrefDrives(context: Context, key: String, field: (Config) -> Boolean) {
        val prefs = context.getSharedPreferences("cleverkeys_pref_drives_field_test", Context.MODE_PRIVATE)
        try {
            org.junit.Assert.assertTrue(prefs.edit().clear().commit())
            Config.initGlobalConfig(prefs, context.resources, null, null)
            val config = Config.globalConfig()
            for (value in listOf(false, true, false)) {
                org.junit.Assert.assertTrue(prefs.edit().putBoolean(key, value).commit())
                config.refresh(context.resources, null)
                org.junit.Assert.assertEquals("Config after $key=$value", value, field(config))
            }
        } finally {
            prefs.edit().clear().commit()
        }
    }

    /**
     * Get Config if available, null otherwise.
     */
    fun getConfigOrNull(context: Context): Config? {
        return if (ensureConfigInitialized(context)) {
            try {
                Config.globalConfig()
            } catch (e: Exception) {
                null
            }
        } else {
            null
        }
    }

    /**
     * Sizes the keyboard as in PORTRAIT whatever the display's rotation, for render tests that
     * measure the portrait keyboard: build Config and the views from [context], from before
     * [Config.initGlobalConfig] until the drawing is done, then [close].
     *
     * 2026-11-23, Galaxy Note10+ / One UI, classes run in one `am instrument` process: after
     * LayoutManagerLandscapeAddLayoutTest or ExtraKeysConfigActivityComposeTest requested
     * landscape, the phone (auto-rotate on) stayed at ROTATION_90 once the activity finished, the
     * target context's configuration stayed landscape, and Config sized the keyboard for
     * landscape (characters ×1.25, the landscape height percent of a short screen):
     * LookHintOverlapRenderTest found '?123' over its 'Ctrl' hint and LookKeyMarksShowcaseTest's
     * fixed Shift-cell fractions sampled no ink. emulator.wtf starts each test on a portrait
     * emulator, so neither had been seen.
     *
     * Both halves are needed. [context] carries a portrait Configuration (Config reads its
     * `orientation`), but `createConfigurationContext` keeps the display's landscape
     * DisplayMetrics, and Config measures the height percent against those whenever
     * [Config.screenSize] (the IME service's display-size hook) is unset. So until [close] that
     * hook answers the portrait form of the size Config would have used: the previous hook's
     * answer, else the DisplayMetrics size. On a portrait display both are unchanged.
     */
    class PortraitKeyboardSizing(base: Context) : Closeable {
        val context: Context = base.createConfigurationContext(
            Configuration(base.resources.configuration).apply {
                if (orientation != Configuration.ORIENTATION_PORTRAIT) {
                    orientation = Configuration.ORIENTATION_PORTRAIT
                    val landscapeWidthDp = screenWidthDp
                    screenWidthDp = screenHeightDp
                    screenHeightDp = landscapeWidthDp
                }
            }
        )

        private val previousScreenSize = Config.screenSize

        init {
            val dm = base.resources.displayMetrics
            val size = previousScreenSize?.invoke() ?: ScreenSize(dm.widthPixels, dm.heightPixels)
            val portrait = ScreenSize(minOf(size.width, size.height), maxOf(size.width, size.height))
            Config.screenSize = { portrait }
        }

        /** Restores the previous [Config.screenSize] hook. */
        override fun close() {
            Config.screenSize = previousScreenSize
        }
    }
}
