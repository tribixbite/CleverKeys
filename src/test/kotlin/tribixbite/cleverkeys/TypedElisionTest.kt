package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.autocorrect.AutocorrectTuning
import tribixbite.cleverkeys.autocorrect.SecondaryBypassEval

/**
 * Multilingual lookup audit A.4 / D4, D5 (2026-11-30): a French or Italian elision is a RULE (a
 * closed set of clitics, an apostrophe, a word of the language), not only a table. 7,633 of the
 * 25,578 French and 1,040 of the 22,238 Italian display forms carry an accent and none ships its
 * unaccented spelling, so `l'ecole` (accent left out, as `ecole` is for `école`) was neither known
 * nor corrected, and forms missing from the tables (`qu'à`, `l'œil`) were swept by autocorrect.
 *
 * Rule ([ElisionRule], [WordPredictor.elisionReading]): a typed `clitic'word` is a word when the
 * clitic is in the language's closed set and the remainder is a word of that (active) language; when
 * the remainder is only the accent-free spelling of one, space corrects to it (`l'ecole` →
 * `l'école`). Mock tier, shipped dictionaries ([MultilingualTypingFixture]).
 */
class TypedElisionTest {

    companion object {
        private val tuning = AutocorrectTuning.DEFAULT
        private lateinit var enFr: WordPredictor
        private lateinit var frOnly: WordPredictor
        private lateinit var enIt: WordPredictor

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            SecondaryBypassEval.setUpClass()
            enFr = MultilingualTypingFixture.predictor("en", "fr")
            frOnly = MultilingualTypingFixture.predictor("fr", null)
            enIt = MultilingualTypingFixture.predictor("en", "it")
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() = SecondaryBypassEval.tearDownClass()
    }

    @Test
    fun anElisionTypedWithoutItsAccentIsCorrectedToTheAccentedWord() {
        for ((p, label) in listOf(enFr to "en+fr", frOnly to "fr")) {
            assertWithMessage("$label: l'ecole").that(p.autoCorrect("l'ecole", tuning)).isEqualTo("l'école")
            assertWithMessage("$label: c'etait").that(p.autoCorrect("c'etait", tuning)).isEqualTo("c'était")
            assertWithMessage("$label: d'etre").that(p.autoCorrect("d'etre", tuning)).isEqualTo("d'être")
            assertWithMessage("$label: L'ecole (case kept)").that(p.autoCorrect("L'ecole", tuning)).isEqualTo("L'école")
            assertWithMessage("$label: l’ecole (curly kept)").that(p.autoCorrect("l’ecole", tuning)).isEqualTo("l’école")
        }
        assertWithMessage("en+it: l'universita").that(enIt.autoCorrect("l'universita", tuning)).isEqualTo("l'università")
    }

    /**
     * M-13: with French as the primary language only the table's own forms were restored; the
     * same word through the secondary language already was.
     */
    @Test
    fun primaryAndSecondaryFrenchRestoreArbitraryVowelElisions() {
        for ((p, label) in listOf(enFr to "en+fr", frOnly to "fr")) {
            for ((typed, word) in listOf("j'etais" to "j'étais", "l'ame" to "l'âme", "l'idees" to "l'idées", "J'etais" to "J'étais")) {
                assertWithMessage("$label: $typed").that(p.autoCorrect(typed, tuning)).isEqualTo(word)
            }
        }
    }

    /** Not an elision: an English contraction or a clitic of no active language is left to autocorrect. */
    @Test
    fun englishAndForeignCliticsAreNotElisions() {
        assertWithMessage("en+fr: don't kept").that(enFr.autoCorrect("don't", tuning)).isEqualTo("don't")
        // `dell'` is Italian only: with French active it is not an elision.
        assertWithMessage("en+fr: dell'ecole is no French elision").that(enFr.autoCorrect("dell'ecole", tuning)).isNotEqualTo("dell'école")
    }
}
