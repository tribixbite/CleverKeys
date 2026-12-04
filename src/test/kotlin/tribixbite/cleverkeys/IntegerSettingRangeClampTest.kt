package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import tribixbite.cleverkeys.backup.PrefValue
import tribixbite.cleverkeys.backup.SETTINGS_DEFAULTS
import tribixbite.cleverkeys.backup.ScreenMetrics
import tribixbite.cleverkeys.backup.SettingsImportPlanBuilder
import tribixbite.cleverkeys.backup.SettingsValidation
import tribixbite.cleverkeys.backup.SkipKind
import java.io.File

/**
 * Pre-tag A9 (lane C finding 1, 2026-12-04): ten integer settings had no backup-import range and
 * were read with a bare `safeGetInt`, so a hand-edited or damaged backup's
 * `tap_duration_threshold: -1` or `autocorrect_prefix_length: 100000` was written as it stood and
 * reached the gesture and autocorrect code. Both ends are pinned here:
 *
 *  1. Import: each key's validation range is exactly what its settings control offers (literal on
 *     purpose: the VALUE is pinned, not just that two sites agree), and a value outside it is a
 *     visible skipped row, never a write.
 *  2. Stored value: every reader that turns the preference into behaviour clamps into that range,
 *     so a value stored before the range existed cannot reach the code either (the readers'
 *     behaviour on a stored value: [IntegerSettingStoredClampTest]).
 *
 * Pure tier.
 */
class IntegerSettingRangeClampTest {

    /**
     * Key → the range its settings control offers today (source of truth; a legacy wider
     * slider is the import envelope in [importRanges]).
     */
    private val sliderRanges: Map<String, IntRange> = mapOf(
        "tap_duration_threshold" to 50..500,               // GestureTuningSection, every release since 1.0
        "double_space_threshold" to 200..800,              // GestureTuningSection since 1.2.9
        "swipe_min_dwell_time" to 0..50,                   // SwipeSensitivityPresets.MIN_DWELL_RANGE
        "subkey_popover_neutral_width" to 20..150,         // Defaults.SUBKEY_POPOVER_NEUTRAL_MIN..MAX
        "subkey_popover_neutral_height" to 20..150,
        "selection_delete_vertical_threshold" to 20..80,   // GestureTuningSection
        "personalization_max_words" to 1000..20000,        // LearningDataSection (steps of 500)
        "autocorrect_max_length_diff" to 0..5,             // AutoCorrectionSection
        "autocorrect_prefix_length" to 0..4,               // AutoCorrectionSection
        "geo_max_results" to 3..15,                        // GeometricSettingsActivity (GeoKnobRanges)
    )

    /**
     * What an import accepts and what a stored value is clamped to: the slider's range, except
     * `double_space_threshold`, whose XML settings screen and v1.0–v1.2.x Compose slider offered
     * 0–1000 ms (SettingsRanges.ImportEnvelope, the audit-M9 rule: a value an older build stored
     * must still restore).
     */
    private val importRanges: Map<String, IntRange> =
        sliderRanges + ("double_space_threshold" to 0..1000)

    /** Key → the shared constant each reader must clamp with. */
    private val clampConstants: Map<String, String> = mapOf(
        "tap_duration_threshold" to "SettingsRanges.TAP_DURATION_THRESHOLD",
        "double_space_threshold" to "SettingsRanges.ImportEnvelope.DOUBLE_SPACE_THRESHOLD",
        "swipe_min_dwell_time" to "SettingsRanges.SWIPE_MIN_DWELL_TIME",
        "subkey_popover_neutral_width" to "SettingsRanges.SUBKEY_POPOVER_NEUTRAL_PERCENT",
        "subkey_popover_neutral_height" to "SettingsRanges.SUBKEY_POPOVER_NEUTRAL_PERCENT",
        "selection_delete_vertical_threshold" to "SettingsRanges.SELECTION_DELETE_VERTICAL_THRESHOLD",
        "personalization_max_words" to "SettingsRanges.PERSONALIZATION_MAX_WORDS",
        "autocorrect_max_length_diff" to "SettingsRanges.AUTOCORRECT_MAX_LENGTH_DIFF",
        "autocorrect_prefix_length" to "SettingsRanges.AUTOCORRECT_PREFIX_LENGTH",
        "geo_max_results" to "GeoKnobRanges.MAX_RESULTS",
    )

    private val screen = ScreenMetrics(1080, 2400, 3.0f)

    // ── 1. Backup import ──

    @Test
    fun theSharedConstantsHoldTheControlsRanges() {
        // The constants the slider, the validator and the readers share, against the literals.
        assertThat(SettingsRanges.TAP_DURATION_THRESHOLD).isEqualTo(sliderRanges["tap_duration_threshold"])
        assertThat(SettingsRanges.DOUBLE_SPACE_THRESHOLD).isEqualTo(sliderRanges["double_space_threshold"])
        assertThat(SettingsRanges.ImportEnvelope.DOUBLE_SPACE_THRESHOLD).isEqualTo(importRanges["double_space_threshold"])
        assertThat(SettingsRanges.SWIPE_MIN_DWELL_TIME).isEqualTo(sliderRanges["swipe_min_dwell_time"])
        assertThat(SettingsRanges.SUBKEY_POPOVER_NEUTRAL_PERCENT).isEqualTo(sliderRanges["subkey_popover_neutral_width"])
        assertThat(SettingsRanges.SELECTION_DELETE_VERTICAL_THRESHOLD).isEqualTo(sliderRanges["selection_delete_vertical_threshold"])
        assertThat(SettingsRanges.PERSONALIZATION_MAX_WORDS).isEqualTo(sliderRanges["personalization_max_words"])
        assertThat(SettingsRanges.AUTOCORRECT_MAX_LENGTH_DIFF).isEqualTo(sliderRanges["autocorrect_max_length_diff"])
        assertThat(SettingsRanges.AUTOCORRECT_PREFIX_LENGTH).isEqualTo(sliderRanges["autocorrect_prefix_length"])
        assertThat(GeoKnobRanges.MAX_RESULTS).isEqualTo(sliderRanges["geo_max_results"])
    }

    @Test
    fun eachKeyImportsExactlyItsRange() {
        for ((key, range) in importRanges) {
            assertWithMessage("$key: import range").that(SettingsValidation.intRangeFor(key)).isEqualTo(range)
        }
    }

    @Test
    fun anOutOfRangeImportIsASkippedRowNotAWrite() {
        for ((key, range) in importRanges) {
            val default = (SETTINGS_DEFAULTS.getValue(key) as PrefValue.IntV).v
            for (outside in listOf(Int.MIN_VALUE, -1, range.first - 1, range.last + 1, 100_000, Int.MAX_VALUE)) {
                if (outside in range) continue // -1 or 100000 can lie inside a wide range
                val plan = SettingsImportPlanBuilder.fromJson(
                    """{"preferences":{"$key":$outside}}""", mapOf(key to default), screen, SETTINGS_DEFAULTS,
                )
                assertWithMessage("$key=$outside (outside $range) must not be written")
                    .that(plan.changes.map { it.key }).doesNotContain(key)
                assertWithMessage("$key=$outside must be a visible INVALID_VALUE row")
                    .that(plan.parseSkippedKeys.any { it.key == key && it.kind == SkipKind.INVALID_VALUE })
                    .isTrue()
            }
        }
    }

    // ── 2. A value already stored out of range ──
    // The SharedPreferences-backed readers are exercised in IntegerSettingStoredClampTest (mock
    // tier: the pure runner has no android.jar); Config.refresh is pinned by source here.

    /**
     * `Config.refresh` needs Android `Resources`, so (like `ConfigMistypedPrefDriftTest`) its
     * reads are pinned by source: each key is read through `safeGetIntIn` with its constant.
     * The same holds for the settings screen's state, which would otherwise show (and, on a
     * nudge of the slider, keep) a value the keyboard does not use.
     */
    @Test
    fun everyReaderClampsThroughTheSharedConstant() {
        val sources = listOf(
            "Config.kt",
            "ui/settings/SettingsPersistence.kt",
        ).associateWith { File("src/main/kotlin/tribixbite/cleverkeys/$it").readText() }
        val offenders = mutableListOf<String>()
        for ((file, text) in sources) {
            // Whitespace collapsed so a call wrapped over two lines reads as one. Two shapes: a
            // read naming the key, and a change-handler branch (`"key" -> { x = Config.read(prefs, key, …) }`).
            val flat = text.replace(Regex("""\s+"""), " ")
            for ((key, constant) in clampConstants) {
                val named = Regex("""safeGetInt(?:In)?\((?:_prefs|prefs), "$key", [^)]*\)""")
                val branch = Regex(""""$key" -> \{ \w+ = Config\.(safeGetInt(?:In)?\(prefs, key, [^)]*\))""")
                val reads = named.findAll(flat).map { it.value }.toList() +
                    branch.findAll(flat).map { it.groupValues[1] }.toList()
                if (file == "Config.kt" && reads.isEmpty()) offenders += "$file: no read of $key found"
                for (read in reads) {
                    if (!read.startsWith("safeGetIntIn(") || !read.contains(constant)) {
                        offenders += "$file: $read (expected safeGetIntIn with $constant)"
                    }
                }
            }
        }
        assertWithMessage("integer settings read without their range clamp").that(offenders).isEmpty()
    }
}
