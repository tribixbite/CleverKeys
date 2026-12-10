package tribixbite.cleverkeys

import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The one-time move of pre-v1.1.86 global user words to the English keys
 * ([LanguagePreferenceKeys.migrateToLanguageSpecific], called by `DictionaryManager` and by backup
 * import): `custom_words` → `custom_words_en`, `disabled_words` → `disabled_words_en`, never over
 * an English list that already exists, and only once (test-coverage audit 2026-12-09, row 32).
 *
 * Mock tier, not pure: the migration logs through `android.util.Log`. The preferences are the
 * shared in-memory [MockSharedPreferences].
 */
class LanguagePreferenceKeysMigrationTest {

    private val prefs = MockSharedPreferences()

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.i(any(), any<String>()) } returns 0
    }

    @After
    fun teardown() = unmockkAll()

    private fun legacy(custom: String? = null, disabled: Set<String>? = null) {
        prefs.edit().apply {
            custom?.let { putString("custom_words", it) }
            disabled?.let { putStringSet("disabled_words", it) }
        }.commit()
    }

    @Test
    fun legacyGlobalWordsMoveToTheEnglishKeys() {
        legacy(custom = """{"grok":200,"yeet":120}""", disabled = setOf("teh", "adn"))

        val migrated = LanguagePreferenceKeys.migrateToLanguageSpecific(prefs)

        assertThat(migrated).isTrue()
        assertThat(prefs.getString(LanguagePreferenceKeys.customWordsKey("en"), null))
            .isEqualTo("""{"grok":200,"yeet":120}""")
        assertThat(prefs.getStringSet(LanguagePreferenceKeys.disabledWordsKey("en"), null))
            .containsExactly("teh", "adn")
        assertWithMessage("the migration is recorded").that(LanguagePreferenceKeys.needsMigration(prefs)).isFalse()
    }

    /** A user who already has an English list (e.g. restored from a newer backup) keeps it. */
    @Test
    fun anExistingEnglishListIsNeverOverwritten() {
        legacy(custom = """{"old":10}""", disabled = setOf("oldoff"))
        prefs.edit()
            .putString(LanguagePreferenceKeys.customWordsKey("en"), """{"new":255}""")
            .putStringSet(LanguagePreferenceKeys.disabledWordsKey("en"), setOf("newoff"))
            .commit()

        LanguagePreferenceKeys.migrateToLanguageSpecific(prefs)

        assertThat(prefs.getString(LanguagePreferenceKeys.customWordsKey("en"), null)).isEqualTo("""{"new":255}""")
        assertThat(prefs.getStringSet(LanguagePreferenceKeys.disabledWordsKey("en"), null)).containsExactly("newoff")
    }

    /** Empty legacy values create no English keys (an empty `{}` / set is not a list worth copying). */
    @Test
    fun emptyLegacyValuesCreateNoEnglishKeys() {
        legacy(custom = "{}", disabled = emptySet())

        assertThat(LanguagePreferenceKeys.migrateToLanguageSpecific(prefs)).isTrue()

        assertThat(prefs.contains(LanguagePreferenceKeys.customWordsKey("en"))).isFalse()
        assertThat(prefs.contains(LanguagePreferenceKeys.disabledWordsKey("en"))).isFalse()
        assertThat(LanguagePreferenceKeys.needsMigration(prefs)).isFalse()
    }

    /**
     * Once done, never again: the user may delete every English word afterwards, and a second run
     * must not bring the legacy list back.
     */
    @Test
    fun theMigrationRunsOnlyOnce() {
        legacy(custom = """{"grok":200}""")
        assertThat(LanguagePreferenceKeys.migrateToLanguageSpecific(prefs)).isTrue()
        prefs.edit().remove(LanguagePreferenceKeys.customWordsKey("en")).commit()

        val again = LanguagePreferenceKeys.migrateToLanguageSpecific(prefs)

        assertThat(again).isFalse()
        // (MockSharedPreferences keeps a removed key as a null value, so read the value.)
        assertWithMessage("the deleted English list stays deleted")
            .that(prefs.getString(LanguagePreferenceKeys.customWordsKey("en"), null)).isNull()
    }

    @Test
    fun aFreshInstallOnlyRecordsTheVersion() {
        assertThat(LanguagePreferenceKeys.needsMigration(prefs)).isTrue()

        assertThat(LanguagePreferenceKeys.migrateToLanguageSpecific(prefs)).isTrue()

        assertThat(prefs.all.keys).containsExactly("lang_pref_migration_version")
    }
}
