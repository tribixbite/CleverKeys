package tribixbite.cleverkeys

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The two swipe-engine tuning screens open and their first slider persists what it is set to
 * (coverage audit 2026-12-09 row 30): `CtcSettingsActivity` (beam width → `ctc_beam_width`) and
 * `GeometricSettingsActivity` (maximum suggestions → `geo_max_results`). Nothing launched either
 * before; a crash on open would have been found by a user.
 *
 * Each test restores the preferences it touched (the screens write their other knobs too, with
 * their current values).
 */
@RunWith(AndroidJUnit4::class)
class SwipeEngineSettingsActivitiesLaunchTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs: SharedPreferences get() = DirectBootAwarePreferences.get_shared_preferences(context)

    /** A Compose slider: a node with a progress range. */
    private val slider = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    @Before
    fun setUp() {
        TestConfigHelper.ensureConfigInitialized(context)
    }

    /** Runs [block] and puts [keys] back as they were (absent keys removed). */
    private fun restoring(vararg keys: String, block: () -> Unit) {
        val saved = keys.associateWith { prefs.all[it] }
        try {
            block()
        } finally {
            val edit = prefs.edit()
            for ((key, value) in saved) when (value) {
                null -> edit.remove(key)
                is Int -> edit.putInt(key, value)
                is Float -> edit.putFloat(key, value)
                else -> error("unexpected type for $key: $value")
            }
            edit.commit()
        }
    }

    /** Sets the first slider on screen to [value] the way an accessibility service would. */
    private fun setFirstSlider(value: Float) {
        val node = compose.onAllNodes(slider).onFirst()
        node.performScrollTo().assertIsDisplayed()
        node.performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        compose.waitForIdle()
    }

    @Test
    fun ctcSettingsOpensAndTheBeamWidthSliderPersists() = restoring("ctc_beam_width", "onnx_xnnpack_threads") {
        // A value on the slider's 10-wide steps, away from the default (100).
        val target = 150
        ActivityScenario.launch(CtcSettingsActivity::class.java).use {
            compose.waitForIdle()
            assertTrue("both knobs are sliders", compose.onAllNodes(slider).fetchSemanticsNodes().size >= 2)
            setFirstSlider(target.toFloat())
            assertEquals(target, prefs.getInt("ctc_beam_width", -1))
        }
    }

    @Test
    fun geometricSettingsOpensAndTheMaxSuggestionsSliderPersists() = restoring(
        "geo_max_results", "geo_frequency_weight", "geo_endpoint_inset_kw",
    ) {
        val target = if (Defaults.GEO_MAX_RESULTS == 12) 7 else 12
        ActivityScenario.launch(GeometricSettingsActivity::class.java).use {
            compose.waitForIdle()
            assertTrue("the three knobs are sliders", compose.onAllNodes(slider).fetchSemanticsNodes().size >= 3)
            setFirstSlider(target.toFloat())
            assertEquals(target, prefs.getInt("geo_max_results", -1))
        }
    }
}
