package tribixbite.cleverkeys

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented tests for DictionaryManager.
 * Tests user dictionary, custom words, and language-specific dictionaries.
 */
@RunWith(AndroidJUnit4::class)
class DictionaryManagerTest {

    private lateinit var context: Context
    private lateinit var manager: DictionaryManager
    private lateinit var prefs: android.content.SharedPreferences

    /**
     * The device's own user-word lists, cleared for the test and put back after it with
     * `commit()` (the orchestrator kills the process right after a test, which can lose an
     * `apply()`). Before (audit 2026-12-03 §3): `clearUserDictionary` wiped the device's list for
     * good, `lowercaseword`/`word1`/`word2`/`Dangle` stayed behind, and a value another test left
     * in `custom_words_en` (a JSON array the store refuses to overwrite) failed
     * testSetLanguageScopesUserWords on CI.
     */
    private val snapshot = mutableMapOf<String, String?>()

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        prefs = DirectBootAwarePreferences.get_shared_preferences(context)
        val edit = prefs.edit()
        for (language in LANGUAGES) {
            val key = LanguagePreferenceKeys.customWordsKey(language)
            snapshot[key] = prefs.getString(key, null)
            edit.remove(key)
        }
        @Suppress("ApplySharedPref")
        assertTrue("user words cleared for the test", edit.commit())
        manager = DictionaryManager(context)
        // The constructor follows the device locale; every case below means English unless it
        // switches itself, whatever the image's language.
        manager.setLanguage("en")
    }

    @After
    fun cleanup() {
        val edit = prefs.edit()
        for ((key, value) in snapshot) if (value == null) edit.remove(key) else edit.putString(key, value)
        @Suppress("ApplySharedPref")
        assertTrue("the device's user words restored", edit.commit())
    }

    /** The stored English word list, as the store writes it (a JSON object word → frequency). */
    private fun storedEnglish(): org.json.JSONObject =
        org.json.JSONObject(prefs.getString(LanguagePreferenceKeys.customWordsKey("en"), null) ?: "{}")

    // =========================================================================
    // Basic word management tests
    // =========================================================================

    @Test
    fun testAddUserWord() {
        val testWord = "testword123"
        manager.addUserWord(testWord)

        assertTrue("Word should be added", manager.isUserWord(testWord))
    }

    @Test
    fun testRemoveUserWord() {
        val testWord = "testword123"
        manager.addUserWord(testWord)
        manager.removeUserWord(testWord)

        assertFalse("Word should be removed", manager.isUserWord(testWord))
    }

    // =========================================================================
    // Case preservation tests (Issue #72)
    // =========================================================================

    @Test
    fun testProperNounCasePreserved() {
        val properNoun = "ProperNounTest"
        manager.addUserWord(properNoun)

        // Findable as written, NOT as a lower-cased copy, and stored with its capitals: a store
        // that lower-cased on write and on lookup passed the first check alone.
        assertTrue(manager.isUserWord(properNoun))
        assertFalse("the lower-case form is a different word", manager.isUserWord(properNoun.lowercase()))
        assertTrue("stored with its capitals: ${storedEnglish()}", storedEnglish().has(properNoun))
    }

    @Test
    fun testLowercaseWordStaysLowercase() {
        val word = "lowercaseword"
        manager.addUserWord(word)

        assertTrue(manager.isUserWord(word))
        assertFalse("not capitalised on the way in", manager.isUserWord("Lowercaseword"))
        assertTrue("stored as typed: ${storedEnglish()}", storedEnglish().has(word))
    }

    // =========================================================================
    // Language switching tests
    // =========================================================================

    @Test
    fun testSetLanguageEnglish() {
        manager.setLanguage("en")
        assertEquals("en", manager.getCurrentLanguage())
    }

    @Test
    fun testSetLanguageSpanish() {
        manager.setLanguage("es")
        assertEquals("es", manager.getCurrentLanguage())
    }

    @Test
    fun testSetLanguageFrench() {
        manager.setLanguage("fr")
        assertEquals("fr", manager.getCurrentLanguage())
    }

    @Test
    fun testSetLanguageNull() {
        manager.setLanguage("fr")
        manager.setLanguage(null)
        // Should default to "en"
        assertEquals("en", manager.getCurrentLanguage())
    }

    // =========================================================================
    // Clear dictionary tests
    // =========================================================================

    @Test
    fun testClearUserDictionary() {
        manager.addUserWord("word1")
        manager.addUserWord("word2")
        assertTrue("precondition: both added", manager.isUserWord("word1") && manager.isUserWord("word2"))

        manager.clearUserDictionary()

        assertFalse(manager.isUserWord("word1"))
        assertFalse(manager.isUserWord("word2"))
        assertEquals("the stored list is empty", 0, storedEnglish().length())
    }

    // =========================================================================
    // Language switching
    // =========================================================================

    /**
     * ARC-079 removed `isLoading()` (and the per-language predictor cache behind it): load
     * state belongs to the one predictor the process owns, reached through
     * `PredictionCoordinator.getWordPredictor()`. What the manager still owns is the active
     * language and the user-word set scoped to it, so that is what this covers on device.
     */
    @Test
    fun testSetLanguageScopesUserWords() {
        val original = manager.getCurrentLanguage()
        try {
            manager.setLanguage("en")
            manager.addUserWord("testword123")
            assertTrue("Word should be present in its own language", manager.isUserWord("testword123"))

            manager.setLanguage("fr")
            assertFalse(
                "An English custom word must not be treated as user-owned in French",
                manager.isUserWord("testword123")
            )

            manager.setLanguage("en")
            assertTrue("Switching back restores the language's words", manager.isUserWord("testword123"))
        } finally {
            manager.setLanguage("en")
            manager.removeUserWord("testword123")
            manager.setLanguage(original)
        }
    }

    // =========================================================================
    // Edge cases
    // =========================================================================

    @Test
    fun testAddEmptyWord() {
        // Should handle gracefully
        manager.addUserWord("")
        // Empty word should not be added
        assertFalse(manager.isUserWord(""))
    }

    @Test
    fun testAddNullWord() {
        // Refused, not crashed on, and nothing written.
        assertFalse("a null word is not added", manager.addUserWord(null))
        assertEquals("nothing stored", 0, storedEnglish().length())
    }

    @Test
    fun testRemoveNonexistentWord() {
        // Removing a word that is not there leaves the list exactly as it was.
        assertTrue(manager.addUserWord("keptword"))
        val before = storedEnglish().toString()
        manager.removeUserWord("nonexistentword12345")
        assertEquals("the stored list is unchanged", before, storedEnglish().toString())
        assertTrue("the other word is still there", manager.isUserWord("keptword"))
    }

    // =========================================================================
    // Precondition for SuggestionHandler.replaceModeContractionFor (2026-08-20)
    // =========================================================================

    /**
     * `replaceModeContractionFor` refuses to REPLACE a word the user added by hand, and since
     * 2026-08-29 it decides that with the single case-folded [DictionaryManager.isUserWordIgnoringCase]
     * (it used to probe [DictionaryManager.isUserWord] in three casings, which missed a word
     * stored as `DAngle`). This pins the behaviour that decision depends on, against real
     * on-device SharedPreferences.
     *
     * It matters because the shipped French REPLACE table holds ~18k `d'X` aliases — `dangle`,
     * `dalliance` and so on — that are ordinary strings someone may add as a name or a term of
     * art. If the lookup ever stopped matching the stored form, the guard would silently become
     * a no-op and the contraction file would start rewriting user-owned words again.
     *
     * `dangle` is used deliberately: it is a real `contractions_fr.json` key (`d'angle`), so
     * this is the actual collision shape rather than a synthetic one. It is also inert — no
     * other test types near it — per the orchestrator state-leak rules in the ew-cli skill.
     */
    @Test
    fun isUserWordMatchesTheFormsTheContractionGuardChecks() {
        val stored = "Dangle"
        try {
            manager.addUserWord(stored)

            assertTrue(
                "exact form must match — this is the common case, since custom words and the " +
                    "predictions that surface them come from the same prefs entry",
                manager.isUserWord(stored)
            )
            assertTrue(
                "the capitalised form must match too",
                manager.isUserWord(stored.lowercase().replaceFirstChar { it.uppercaseChar() })
            )
            assertTrue(
                "the folded lookup the guard actually calls must match EVERY casing — this is " +
                    "the one that turned the guard from case-partial into total",
                manager.isUserWordIgnoringCase(stored.uppercase())
            )
            assertTrue(
                "…including the all-lowercase form the decoder normally produces",
                manager.isUserWordIgnoringCase(stored.lowercase())
            )
            assertFalse(
                "a word that was never added must NOT report as user-owned, or the guard " +
                    "would suppress every contraction rather than just the user's own",
                manager.isUserWordIgnoringCase("notaddedbyanyone98765")
            )
            assertFalse(
                "a word that was never added must NOT report as user-owned, or the guard " +
                    "would suppress every contraction rather than just the user's own",
                manager.isUserWord("notaddedbyanyone98765")
            )
        } finally {
            manager.removeUserWord(stored)
        }
        assertFalse("cleanup must leave no residue for later tests", manager.isUserWord(stored))
        assertFalse(
            "cleanup must leave no residue in the folded view either",
            manager.isUserWordIgnoringCase(stored)
        )
    }

    private companion object {
        /** Every language whose user-word list a case here may write (the device locale's too). */
        val LANGUAGES = listOf("en", "fr", "es", java.util.Locale.getDefault().language).distinct()
    }
}
