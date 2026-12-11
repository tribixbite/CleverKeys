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
        assertThat(SettingsRanges.consistentShortGestureMin(28, 141)).isEqualTo(28)
    }
}
