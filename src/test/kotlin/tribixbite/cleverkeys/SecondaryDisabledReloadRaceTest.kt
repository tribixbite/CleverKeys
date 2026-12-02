package tribixbite.cleverkeys

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Pins `c189b4846` (Fable review 2026-11-26, finding 5): [WordPredictor.reloadDisabledWords]
 * reads the published secondary language, reads that language's disabled list from preferences
 * OUTSIDE the predictor's lock, and writes it back only while that language is still the
 * published one. A secondary load that publishes another language in between keeps its own list.
 *
 * The interleaving is made deterministic at the preference read: while the reload reads French's
 * list, a second thread publishes German with its list (`publishSecondary`, the one step every
 * secondary load and unload takes) and finishes before the read returns. Without the guard the
 * reload wrote French's list over German's.
 *
 * Mock tier (`Log`, `DirectBootAwarePreferences`); the predictor is an Objenesis instance with
 * the fields the reload and the publish read.
 */
class SecondaryDisabledReloadRaceTest {

    private val objenesis = ObjenesisStd()
    private lateinit var predictor: WordPredictor
    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0

        prefs = mockk(relaxed = true)
        every { prefs.getStringSet(any(), any()) } returns emptySet()
        every { prefs.getString(any(), any()) } returns "{}"
        // A @JvmStatic method: mockkStatic on the function, as PrivacyManagerTest does.
        mockkStatic(DirectBootAwarePreferences::get_shared_preferences)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns prefs

        val config = objenesis.newInstance(Config::class.java)
        predictor = objenesis.newInstance(WordPredictor::class.java)
        predictor.setField("context", mockk<Context>(relaxed = true))
        predictor.setField("config", config)
        predictor.setField("currentLanguage", "en")
        predictor.setField("dictionaryLanguageOrNull", "en")
        predictor.setField("customAndUserWords", emptySet<String>())
        predictor.setField("disabledWords", mutableSetOf<String>())
        predictor.setField("userWordOriginalCase", ConcurrentHashMap<String, String>())
        predictor.publish(NormalizedPrefixIndex(), "fr", setOf("old"))
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun `a secondary published during the reload keeps its own disabled list`() {
        every { prefs.getStringSet(LanguagePreferenceKeys.disabledWordsKey("fr"), any()) } answers {
            // Inside the reload's read of French's list: German is published, and done, first.
            thread(name = "secondary-load") { predictor.publish(NormalizedPrefixIndex(), "de", setOf("bier")) }.join()
            setOf("merci")
        }

        predictor.reloadDisabledWords()

        assertWithMessage("published language").that(predictor.field("secondaryLanguageCode")).isEqualTo("de")
        assertWithMessage("German's disabled list, not French's read from before the publish")
            .that(predictor.field("secondaryDisabledWords")).isEqualTo(setOf("bier"))
    }

    @Test
    fun `with no publish in between the reload writes the fresh list`() {
        every { prefs.getStringSet(LanguagePreferenceKeys.disabledWordsKey("fr"), any()) } returns setOf("merci")

        predictor.reloadDisabledWords()

        assertWithMessage("French's fresh list").that(predictor.field("secondaryDisabledWords")).isEqualTo(setOf("merci"))
    }

    // ── fixtures ────────────────────────────────────────────────────────────────────────

    /** `WordPredictor.publishSecondary` (private): index, language and disabled list in one step. */
    private fun WordPredictor.publish(index: NormalizedPrefixIndex?, language: String, disabled: Set<String>) {
        val method = WordPredictor::class.java.getDeclaredMethod(
            "publishSecondary", NormalizedPrefixIndex::class.java, String::class.java, Set::class.java
        )
        method.isAccessible = true
        method.invoke(this, index, language, disabled)
    }

    private fun Any.field(name: String): Any? {
        val f = WordPredictor::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(this)
    }

    private fun Any.setField(name: String, value: Any?) {
        val f = WordPredictor::class.java.getDeclaredField(name)
        f.isAccessible = true
        f.set(this, value)
    }
}
