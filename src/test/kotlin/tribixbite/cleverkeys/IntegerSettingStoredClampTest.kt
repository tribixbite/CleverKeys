package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import tribixbite.cleverkeys.personalization.UserVocabulary

/**
 * Pre-tag A9, the stored-value half of [IntegerSettingRangeClampTest]: a value stored out of its
 * setting's range (before the import range existed, or written by hand) reaches the code as the
 * nearest end of the range. Uses [TypedFakePreferences], so a value stored as Float or text (an
 * older import) goes through the same type recovery as on a device.
 *
 * Mock tier (needs android.jar's SharedPreferences interface on the classpath).
 */
class IntegerSettingStoredClampTest {

    @Test
    fun safeGetIntInClampsWhateverTypeTheValueWasStoredAs() {
        val prefs = TypedFakePreferences(
            mapOf(
                "low_int" to -1,
                "high_int" to 100_000,
                "high_float" to 9_999f,   // JSON imports usually store numbers as Float
                "low_string" to " -40 ",  // an older import's numeric text
                "inside" to 300,
            ),
        )
        val range = 50..500
        assertThat(Config.safeGetIntIn(prefs, "low_int", 150, range)).isEqualTo(50)
        assertThat(Config.safeGetIntIn(prefs, "high_int", 150, range)).isEqualTo(500)
        assertThat(Config.safeGetIntIn(prefs, "high_float", 150, range)).isEqualTo(500)
        assertThat(Config.safeGetIntIn(prefs, "low_string", 150, range)).isEqualTo(50)
        assertThat(Config.safeGetIntIn(prefs, "inside", 150, range)).isEqualTo(300)
        assertThat(Config.safeGetIntIn(prefs, "absent", 150, range)).isEqualTo(150)
    }

    @Test
    fun theStoredVocabularyCapIsClampedToTheSlidersRange() {
        // UserVocabulary reads the cap straight from the store (no Config in the process after a
        // headless restore), so it clamps on its own.
        val range = 1000..20000 // LearningDataSection's slider
        for ((stored, expected) in listOf(-5 to range.first, 1 to range.first, 999 to range.first,
            7_500 to 7_500, 20_001 to range.last, Int.MAX_VALUE to range.last)) {
            val prefs = TypedFakePreferences(mapOf(UserVocabulary.PREF_MAX_WORDS to stored))
            assertWithMessage("stored cap $stored").that(UserVocabulary.storedCap(prefs)).isEqualTo(expected)
        }
    }

    /** Audit M-55: the only one of the three clipboard limits read without its range. */
    @Test
    fun clipboardTotalSizeMbIsClampedOnRead() {
        fun read(stored: Any) =
            ClipboardHistoryLimits.fromSettings(TypedFakePreferences(mapOf("clipboard_size_limit_mb" to stored))).totalSizeMb
        assertThat(read(-5)).isEqualTo(0)
        assertThat(read(9_999)).isEqualTo(100)
        assertThat(read(0)).isEqualTo(0)      // unlimited, as imported
        assertThat(read(55)).isEqualTo(55)
    }

    /** NaN passes `coerceIn` unchanged, so a clamp alone does not stop it. */
    @Test
    fun coerceInFiniteReplacesNaNWithFallback() {
        assertThat(Float.NaN.coerceInFinite(0f..1f, 0.5f)).isEqualTo(0.5f)
        assertThat(GeoKnobRanges.clampFrequencyWeight(Float.NaN)).isEqualTo(Defaults.GEO_FREQUENCY_WEIGHT)
        assertThat(GeoKnobRanges.clampEndpointInsetKw(Float.NaN)).isEqualTo(Defaults.GEO_ENDPOINT_INSET_KW)
        assertThat(GeoKnobRanges.clampFrequencyWeight(9f)).isEqualTo(0.4f)
        assertThat(GeoKnobRanges.clampEndpointInsetKw(-1f)).isEqualTo(0f)
    }
}
