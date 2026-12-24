package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Test

/**
 * Pins the published secondary-language weighting promise:
 *
 * | version | published note |
 * |---|---|
 * | v1.1.95 | "Configurable secondary language weight slider (0.5x-1.5x)" |
 * | v1.1.97 | "Secondary language mode with weighted predictions" |
 *
 * ## What the promise decomposes into
 *
 * A user turning that slider expects three things to line up, and every one of them is a
 * different file:
 *
 *  - the slider's **range** is 0.5x–1.5x — `MultiLanguageSection`;
 *  - the value it writes is the value the predictor **reads** — one preference key shared by
 *    `MultiLanguageSection` (write), `Config` (read), `SettingsDefaults` (backup/restore) and
 *    `SettingsPersistence` (settings-screen load). A typo in any one of them makes the slider
 *    a silent no-op, which is exactly the kind of break no compiler catches;
 *  - the value **weights** secondary-dictionary candidates — `WordPredictor` multiplies the
 *    unified score by it before the candidates are sorted.
 *
 * The default (0.9x) is below 1.0 on purpose: with no user input, a secondary-language word
 * has to beat a primary-language word by more than 11% to outrank it.
 *
 * The slider is pinned by reading its source (it needs Compose). The weighting itself is
 * behavioural in [SecondaryLanguagePredictionTest] (mock tier), which runs the real predictor and
 * shows the same pair of words swap places between the slider's ends. The test that stood here
 * for it multiplied a test-local number by the constant (test-coverage audit 2026-12-09, quality
 * trap) and was removed; the remaining source pin stays for its release-record anchor.
 */
class SecondaryPredictionWeightTest {

    private companion object {
        const val PREF_KEY = "pref_secondary_prediction_weight"

        /** The announced slider bounds. */
        const val MIN_WEIGHT = 0.5f
        const val MAX_WEIGHT = 1.5f

        val SECTION = File(
            "src/main/kotlin/tribixbite/cleverkeys/ui/settings/sections/MultiLanguageSection.kt"
        )
        val PREDICTOR = File("src/main/kotlin/tribixbite/cleverkeys/WordPredictor.kt")
        val PERSISTENCE = File(
            "src/main/kotlin/tribixbite/cleverkeys/ui/settings/SettingsPersistence.kt"
        )
        val BACKUP_DEFAULTS = File(
            "src/main/kotlin/tribixbite/cleverkeys/backup/SettingsDefaults.kt"
        )
        val CONFIG = File("src/main/kotlin/tribixbite/cleverkeys/Config.kt")
    }

    @Test
    fun defaultWeight_isZeroPointNine_andSitsInsideTheAnnouncedSliderRange() {
        assertThat(Defaults.SECONDARY_PREDICTION_WEIGHT).isEqualTo(0.9f)
        assertThat(Defaults.SECONDARY_PREDICTION_WEIGHT).isAtLeast(MIN_WEIGHT)
        assertThat(Defaults.SECONDARY_PREDICTION_WEIGHT).isAtMost(MAX_WEIGHT)
        // Below 1.0 == secondary candidates are demoted by default, not promoted.
        assertThat(Defaults.SECONDARY_PREDICTION_WEIGHT).isLessThan(1.0f)
    }

    @Test
    fun slider_exposesTheAnnouncedZeroPointFiveToOnePointFiveRange() {
        val src = SECTION.readText()
        assertThat(src).contains("valueRange = SettingsRanges.SECONDARY_PREDICTION_WEIGHT")
        assertThat(SettingsRanges.SECONDARY_PREDICTION_WEIGHT).isEqualTo(0.5f..1.5f)
        // 0.05x granularity, which is what the "%.2f" read-out displays. The slider takes the
        // increment; `steps = 20` used to stand here and gave 21 stops of 0.0476 (sliderSteps).
        assertThat(src).contains("increment = 0.05f")
        assertThat(src).contains("saveSetting(\"$PREF_KEY\", secondaryPredictionWeight)")
    }

    @Test
    fun onePreferenceKey_isSharedByTheWriterTheReaderAndBackupRestore() {
        // Writer (settings slider), reader (Config.refresh), settings-screen loader, and the
        // backup/restore default table must all name the same key.
        assertThat(SECTION.readText()).contains(PREF_KEY)
        assertThat(CONFIG.readText()).contains(
            "safeGetFloat(_prefs, \"$PREF_KEY\", Defaults.SECONDARY_PREDICTION_WEIGHT)"
        )
        assertThat(PERSISTENCE.readText()).contains(PREF_KEY)
        assertThat(BACKUP_DEFAULTS.readText()).contains(
            "\"$PREF_KEY\" to PrefValue.FloatV(Defaults.SECONDARY_PREDICTION_WEIGHT)"
        )
    }

    /**
     * Source pin, kept because `docs/RELEASE_RECORD.md` (v1.1.97 "weighted secondary
     * predictions") anchors this method. It shows only that the expression exists; the
     * behaviour is [SecondaryLanguagePredictionTest.theSecondaryWeightDecidesWhetherASecondaryWordOutranksAnEquallyCommonPrimaryOne].
     */
    @Test
    fun predictor_multipliesSecondaryDictionaryScoresByTheConfiguredWeight() {
        val src = PREDICTOR.readText()
        // The fallback keeps the announced behaviour when Config is not yet initialised.
        assertThat(src).contains(
            "config?.secondary_prediction_weight ?: Defaults.SECONDARY_PREDICTION_WEIGHT"
        )
        assertThat(src).contains("(baseScore * secondaryWeight).toInt()")
    }
}
