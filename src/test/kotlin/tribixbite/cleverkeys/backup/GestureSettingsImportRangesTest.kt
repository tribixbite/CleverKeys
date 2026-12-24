package tribixbite.cleverkeys.backup

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import tribixbite.cleverkeys.Defaults
import tribixbite.cleverkeys.SettingsRanges

/**
 * Robustness audit 2026-12-10, S5/S6: gesture and trail floats that were imported at any value
 * and read unclamped now have one range each (slider, import check, Config read clamp);
 * `swipe_dist` refuses 0; Min Distance never exceeds Max Distance. Pure.
 */
class GestureSettingsImportRangesTest {

    private val floats = mapOf(
        "swipe_min_key_distance" to (SettingsRanges.SWIPE_MIN_KEY_DISTANCE to Defaults.SWIPE_MIN_KEY_DISTANCE),
        "swipe_noise_threshold" to (SettingsRanges.SWIPE_NOISE_THRESHOLD to Defaults.SWIPE_NOISE_THRESHOLD),
        "swipe_high_velocity_threshold" to (SettingsRanges.SWIPE_HIGH_VELOCITY_THRESHOLD to Defaults.SWIPE_HIGH_VELOCITY_THRESHOLD),
        "slider_speed_smoothing" to (SettingsRanges.SLIDER_SPEED_SMOOTHING to Defaults.SLIDER_SPEED_SMOOTHING),
        "slider_speed_max" to (SettingsRanges.SLIDER_SPEED_MAX to Defaults.SLIDER_SPEED_MAX),
        "selection_delete_vertical_speed" to (SettingsRanges.SELECTION_DELETE_VERTICAL_SPEED to Defaults.SELECTION_DELETE_VERTICAL_SPEED),
        "swipe_trail_width" to (SettingsRanges.SWIPE_TRAIL_WIDTH to Defaults.SWIPE_TRAIL_WIDTH),
        "swipe_trail_glow_radius" to (SettingsRanges.SWIPE_TRAIL_GLOW_RADIUS to Defaults.SWIPE_TRAIL_GLOW_RADIUS),
    )

    @Test
    fun everyDefault_liesInItsRange() {
        for ((key, rd) in floats) {
            assertWithMessage(key).that(rd.second in rd.first).isTrue()
        }
    }

    @Test
    fun theImport_acceptsTheRangeAndRefusesOutsideItAndNaN() {
        for ((key, rd) in floats) {
            val (range, default) = rd
            assertWithMessage("$key default").that(SettingsValidation.validate(key, PrefValue.FloatV(default))).isNull()
            assertWithMessage("$key below").that(SettingsValidation.validate(key, PrefValue.FloatV(range.start - 1f))).isNotNull()
            assertWithMessage("$key above").that(SettingsValidation.validate(key, PrefValue.FloatV(range.endInclusive + 1f))).isNotNull()
            assertWithMessage("$key NaN").that(SettingsValidation.validate(key, PrefValue.FloatV(Float.NaN))).isNotNull()
        }
        // The divisor case from the audit: a 0 vertical speed made the repeat delay infinite.
        assertThat(SettingsValidation.validate("selection_delete_vertical_speed", PrefValue.FloatV(0f))).isNotNull()
    }

    @Test
    fun swipeDist_refusesZeroAndHugeValues() {
        assertThat(SettingsValidation.validate("swipe_dist", PrefValue.Str("23"))).isNull()
        assertThat(SettingsValidation.validate("swipe_dist", PrefValue.Str("0"))).isNotNull()
        assertThat(SettingsValidation.validate("swipe_dist", PrefValue.Str("400"))).isNotNull()
    }

    @Test
    fun minDistance_neverExceedsMaxDistance() {
        assertThat(SettingsRanges.consistentShortGestureMin(60, 50)).isEqualTo(50)
        assertThat(SettingsRanges.consistentShortGestureMin(28, 140)).isEqualTo(28)
    }

    /**
     * Audit M-55: these five were imported at any value, NaN included, and reached the decoders and
     * the predictor unclamped. The ranges are the ones their sliders have offered since 1.0, so no
     * backup the app wrote loses a value.
     */
    @Test
    fun theFivePreviouslyUnvalidatedFloatsRejectOutOfRangeAndNaN() {
        val ranges = mapOf(
            "geo_frequency_weight" to Triple(0f, 0.4f, Defaults.GEO_FREQUENCY_WEIGHT),
            "geo_endpoint_inset_kw" to Triple(0f, 0.8f, Defaults.GEO_ENDPOINT_INSET_KW),
            "personalization_weight" to Triple(0f, 2f, Defaults.PERSONALIZATION_WEIGHT),
            "pref_language_detection_sensitivity" to Triple(0.4f, 0.9f, Defaults.LANGUAGE_DETECTION_SENSITIVITY),
            "pref_secondary_prediction_weight" to Triple(0.5f, 1.5f, Defaults.SECONDARY_PREDICTION_WEIGHT),
        )
        for ((key, r) in ranges) {
            val (low, high, default) = r
            for (ok in listOf(low, high, default)) {
                assertWithMessage("$key $ok").that(SettingsValidation.validate(key, PrefValue.FloatV(ok))).isNull()
            }
            for (bad in listOf(low - 0.1f, high + 0.1f, Float.NaN, Float.POSITIVE_INFINITY)) {
                assertWithMessage("$key $bad").that(SettingsValidation.validate(key, PrefValue.FloatV(bad))).isNotNull()
            }
        }
    }

    @Test
    fun sliderSensitivityRefusesZeroAndValuesAbove100() {
        for (ok in listOf("1", "30", "100")) {
            assertWithMessage(ok).that(SettingsValidation.validate("slider_sensitivity", PrefValue.Str(ok))).isNull()
        }
        for (bad in listOf("0", "101", "999999", "99999999999999", "NaN", "")) {
            assertWithMessage(bad).that(SettingsValidation.validate("slider_sensitivity", PrefValue.Str(bad))).isNotNull()
        }
    }

    /**
     * Every 1.x slider went down to 0, which the reader has always used as 1. A backup's "0" is a
     * value the app wrote, so it imports as the 1 it means instead of being skipped.
     */
    @Test
    fun aLegacySliderSensitivityOfZeroImportsAsOne() {
        val plan = SettingsImportPlanBuilder.fromJson(
            """{"preferences":{"slider_sensitivity":"0"}}""",
            mapOf("slider_sensitivity" to "30"),
            ScreenMetrics(width = 1080, height = 2400, density = 3.0f),
        )
        assertThat(plan.parseSkippedKeys).isEmpty()
        assertThat(plan.changes.single().proposed).isEqualTo(PrefValue.Str("1"))
    }
}
