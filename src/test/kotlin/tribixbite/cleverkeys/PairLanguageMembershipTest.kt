package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.autocorrect.SecondaryBypassEval

/**
 * Multilingual lookup audit A.3 / D11, D12 (2026-11-30): the learned pair's language
 * ([WordPredictor.ngramLanguageOf], filed and read through `ContextModel.languageFor`) over the
 * SHIPPED lists, which share 12% of the English and 30% of the French surfaces.
 *
 * Presence-only membership let one shared word decide: `the` is in the French list (rank 88), so
 * `the → château` was filed French, and `très` is in the English list (rank 204) while `c'est`
 * was in neither list as typed (dictionaries store `cest`), so `c'est → très` was filed English.
 * Now an apostrophe form is looked up through its apostrophe-free key (the rule
 * [LearnableWordPolicy] uses) and a word in both lists belongs to the one that ranks it
 * [WordPredictor.PAIR_LANGUAGE_MARGIN_STEPS] or more steps more common; otherwise to neither.
 *
 * Mock tier (android.util.Log), real shipped dictionaries ([MultilingualTypingFixture]).
 */
class PairLanguageMembershipTest {

    companion object {
        private lateinit var enFr: WordPredictor
        private lateinit var frEn: WordPredictor
        private lateinit var enEs: WordPredictor

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            SecondaryBypassEval.setUpClass()
            enFr = MultilingualTypingFixture.predictor("en", "fr")
            frEn = MultilingualTypingFixture.predictor("fr", "en")
            enEs = MultilingualTypingFixture.predictor("en", "es")
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() = SecondaryBypassEval.tearDownClass()
    }

    private fun language(p: WordPredictor, vararg words: String): String? = p.ngramLanguageOf(words.toList())

    @Test
    fun aFrenchPairWithAnElisionIsFrench() {
        assertWithMessage("en+fr: c'est → très").that(language(enFr, "c'est", "très")).isEqualTo("fr")
        assertWithMessage("en+fr: c’est (curly) → très").that(language(enFr, "c’est", "très")).isEqualTo("fr")
        assertWithMessage("fr+en: c'est → très (French primary)").that(language(frEn, "c'est", "très")).isEqualTo("fr")
    }

    /** `the` is English by 64+ steps although the French list holds it: a mixed pair, so the active language. */
    @Test
    fun aSharedEnglishFunctionWordNoLongerVotesForTheSecondary() {
        assertWithMessage("en+fr: the → château").that(language(enFr, "the", "château")).isNull()
        assertWithMessage("en+fr: the → fenêtre").that(language(enFr, "the", "fenêtre")).isNull()
        assertWithMessage("en+es: también → the").that(language(enEs, "también", "the")).isNull()
        assertWithMessage("fr+en: the → house is English").that(language(frEn, "the", "house")).isEqualTo("en")
    }

    /** The r35 cases stay as they were. */
    @Test
    fun clearPairsKeepTheirLanguage() {
        assertWithMessage("en+fr: merci → beaucoup").that(language(enFr, "merci", "beaucoup")).isEqualTo("fr")
        assertWithMessage("en+fr: the → house").that(language(enFr, "the", "house")).isEqualTo("en")
        assertWithMessage("en+es: muchas → gracias").that(language(enEs, "muchas", "gracias")).isEqualTo("es")
    }
}
