package tribixbite.cleverkeys

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compose UI tests for ShortSwipeCalibrationActivity.
 *
 * Smoke tests only — calibration involves live touch sensing that the
 * Compose test framework can't simulate accurately.
 */
@RunWith(AndroidJUnit4::class)
class ShortSwipeCalibrationActivityComposeTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ShortSwipeCalibrationActivity>()

    @Test
    fun activity_launches() {
        composeTestRule.onNodeWithText("Short Swipe Calibration", substring = true)
            .assertIsDisplayed()
    }

    /**
     * Audit 2026-12-24 H-11: opened from the launcher before the keyboard service ever ran, there is
     * no global Config, and saving threw a NullPointerException. Reset writes through the same save.
     */
    @Test
    fun launchesAndSavesWithoutInitializedGlobalConfig() {
        val field = Config::class.java.getDeclaredField("_globalConfig").apply { isAccessible = true }
        val previous = field.get(null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = DirectBootAwarePreferences.get_shared_preferences(context)
        val keys = listOf("short_gesture_min_distance", "short_gesture_max_distance")
        val saved = prefs.all.filterKeys { it in keys }
        try {
            field.set(null, null)
            prefs.edit().putInt(keys[0], 40).putInt(keys[1], 110).commit()
            composeTestRule.activityRule.scenario.recreate()

            composeTestRule.onNodeWithText("Short Swipe Calibration", substring = true).assertIsDisplayed()
            composeTestRule.onNodeWithContentDescription(
                context.getString(R.string.calibration_reset_defaults_desc)).performClick()
            composeTestRule.waitForIdle()

            assertEquals(Defaults.SHORT_GESTURE_MIN_DISTANCE, prefs.getInt(keys[0], -1))
            assertEquals(Defaults.SHORT_GESTURE_MAX_DISTANCE, prefs.getInt(keys[1], -1))
        } finally {
            field.set(null, previous)
            prefs.edit().apply {
                for (key in keys) (saved[key] as? Int)?.let { putInt(key, it) } ?: remove(key)
            }.commit()
        }
    }
}
