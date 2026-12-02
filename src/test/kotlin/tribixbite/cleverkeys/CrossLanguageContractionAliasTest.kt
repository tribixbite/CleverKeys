package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import io.mockk.unmockkAll
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.autocorrect.AutocorrectTuning
import tribixbite.cleverkeys.autocorrect.SecondaryBypassEval
import java.io.File

/**
 * Multilingual lookup audit A.1 / D1, D2 (2026-11-30): ONE contraction authority on the tap path.
 *
 * `WordPredictor` reads `contractions_<primary>.json` into its own alias map for autocorrect
 * step 0 and the sweep's re-route, with no notion of the other active language, while
 * [ContractionManager.loadTypingMappings] demotes the keys that are words of that language
 * (`contraction_collisions_<lang>.json`). Measured on the shipped files: 180 French REPLACE keys are
 * English list words, so a French + English user typing `my`, `love`, `day`, `men` got `m'y`,
 * `l'ove`, `d'ay`, `m'en`; an English + German user's `im` became `I'm`, an English + French
 * user's `dont` became `don't`, although the bar had already demoted them. The predictor now asks
 * the typing mappings ([ContractionDemotions]) before it rewrites a key.
 *
 * Mock tier, real shipped dictionaries and contraction files ([MultilingualTypingFixture]).
 */
class CrossLanguageContractionAliasTest {

    companion object {
        private val tuning = AutocorrectTuning.DEFAULT

        @JvmStatic
        @BeforeClass
        fun setUpClass() = SecondaryBypassEval.setUpClass()

        @JvmStatic
        @AfterClass
        fun tearDownClass() {
            SecondaryBypassEval.tearDownClass()
            unmockkAll()
        }
    }

    private fun keeps(primary: String, secondary: String?, vararg words: String) {
        val s = MultilingualTypingFixture.wired(primary, secondary)
        for (w in words) {
            assertWithMessage("${s.label}: typed `$w` + space").that(s.predictor.autoCorrect(w, tuning)).isEqualTo(w)
        }
    }

    private fun rewrites(primary: String, secondary: String?, word: String, expected: String) {
        val s = MultilingualTypingFixture.wired(primary, secondary)
        assertWithMessage("${s.label}: typed `$word` + space").that(s.predictor.autoCorrect(word, tuning)).isEqualTo(expected)
    }

    @Test
    fun aFrenchAliasKeyThatIsAWordOfTheOtherActiveLanguageIsKept() {
        keeps("fr", "en", "my", "love", "day", "men", "ten", "lost")
        keeps("fr", "es", "los", "del")
        keeps("fr", "de", "das", "den")
    }

    @Test
    fun anEnglishAliasKeyThatIsAWordOfTheOtherActiveLanguageIsKept() {
        keeps("en", "de", "im")
        keeps("en", "fr", "dont")
    }

    /**
     * 2026-12-01 (maintainer decision D1, `ForeignLeakDriftTest`): `im` left the French, Spanish,
     * Italian, Portuguese and Swedish lists and `cest` the English one, so the membership-only
     * collision guard no longer keeps them in those pairs. German `im` and French `dont` are real
     * words and stay demoted.
     */
    @Test
    fun aKeyThatIsNoLongerAListWordOfTheOtherLanguageIsRewrittenAgain() {
        for (other in listOf("fr", "es", "it", "pt", "sv")) rewrites("en", other, "im", "I'm")
        rewrites("fr", "en", "cest", "c'est")
        keeps("en", "de", "im")
        keeps("en", "fr", "dont")
        // `jai` was reviewed with `cest` and KEPT in the English list (the name Jai, jai alai; AOSP
        // lists it), so French + English still demotes the French key and keeps the typed word.
        keeps("fr", "en", "jai")
    }

    /** The demotion is per language pair: monolingual users keep every REPLACE rewrite. */
    @Test
    fun aMonolingualUserKeepsEveryRewrite() {
        rewrites("fr", null, "my", "m'y")
        rewrites("en", null, "im", "I'm")
        rewrites("en", null, "dont", "don't")
        // A key the other language does not hold is still rewritten in the pair.
        rewrites("en", "de", "dont", "don't")
        rewrites("fr", "en", "jusqua", "jusqu'à")
    }

    /** The composition root wires the authority (otherwise the rule above never runs on a device). */
    @Test
    fun theComponentGraphWiresTheTypingMappingsIntoThePredictor() {
        val graph = File("src/main/kotlin/tribixbite/cleverkeys/wiring/KeyboardComponentGraph.kt").readText()
        assertWithMessage("KeyboardComponentGraph wires the demotions")
            .that(graph).contains("predictionCoordinator.setContractionDemotions(contractionManager)")
        val coordinator = File("src/main/kotlin/tribixbite/cleverkeys/PredictionCoordinator.kt").readText()
        assertWithMessage("PredictionCoordinator hands them to each predictor it builds")
            .that(coordinator).contains("setContractionDemotions(contractionDemotions)")
    }
}
