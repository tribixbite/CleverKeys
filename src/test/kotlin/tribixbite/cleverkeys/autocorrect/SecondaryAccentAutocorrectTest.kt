package tribixbite.cleverkeys.autocorrect

import com.google.common.truth.Truth.assertWithMessage
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.ShippedTapDictionary
import tribixbite.cleverkeys.WordPredictor

/**
 * r35 finding 5 (Saga/Pixel en+es, Note10+ en+fr, release dda17669d): a secondary-language word
 * typed without its accent was corrected to an English word (`tambien` → `ambien`, `tres` →
 * `trees`) and `también` / `très` / `fenêtre` were never offered, while the same word typed in the
 * PRIMARY language comes back accented: the primary's autocorrect sweep reads an accent variant as
 * the cheapest edit (FuzzyPrefixMatcher.ACCENT_VARIANT_COST; KeyAdjacency maps é onto e), and the
 * secondary dictionary never reached the sweep, only step 1's exact-spelling bypass.
 *
 * Over the shipped dictionaries (src/main/assets/dictionaries/{en,es,fr}_enhanced.bin), as
 * [SecondaryBypassMarginTest]. Mock tier (android.util.Log, Trace).
 */
class SecondaryAccentAutocorrectTest {

    companion object {
        private lateinit var enEs: WordPredictor
        private lateinit var enFr: WordPredictor
        private lateinit var esEn: WordPredictor
        private lateinit var frEn: WordPredictor

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            SecondaryBypassEval.setUpClass()
            val en1 = ShippedTapDictionary.withContractionAliases()
            enEs = SecondaryBypassEval.predictor("en", en1.dictionary, en1.prefixIndex, en1.aliases, "es")
            val en2 = ShippedTapDictionary.withContractionAliases()
            enFr = SecondaryBypassEval.predictor("en", en2.dictionary, en2.prefixIndex, en2.aliases, "fr")
            val (es, esPrefix) = SecondaryBypassEval.primaryDictionary("es")
            esEn = SecondaryBypassEval.predictor("es", es, esPrefix, emptyMap(), "en")
            val (fr, frPrefix) = SecondaryBypassEval.primaryDictionary("fr")
            frEn = SecondaryBypassEval.predictor("fr", fr, frPrefix, emptyMap(), "en")
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() = SecondaryBypassEval.tearDownClass()
    }

    private val tuning = AutocorrectTuning.DEFAULT

    /** The primary-language behaviour the secondary must match (passes before the fix). */
    @Test
    fun anUnaccentedPrimaryWordIsCorrectedToItsAccentedSpelling() {
        assertWithMessage("es primary: tambien").that(esEn.autoCorrect("tambien", tuning)).isEqualTo("también")
        assertWithMessage("fr primary: fenetre").that(frEn.autoCorrect("fenetre", tuning)).isEqualTo("fenêtre")
        assertWithMessage("fr primary: tres").that(frEn.autoCorrect("tres", tuning)).isEqualTo("très")
    }

    @Test
    fun anUnaccentedSecondaryWordIsCorrectedToItsAccentedSpelling() {
        assertWithMessage("en+es: tambien").that(enEs.autoCorrect("tambien", tuning)).isEqualTo("también")
        assertWithMessage("en+fr: fenetre").that(enFr.autoCorrect("fenetre", tuning)).isEqualTo("fenêtre")
        assertWithMessage("en+fr: tres").that(enFr.autoCorrect("tres", tuning)).isEqualTo("très")
        assertWithMessage("capitalised as typed").that(enEs.autoCorrect("Tambien", tuning)).isEqualTo("También")
    }

    /** English words and English typos are untouched by the secondary's accent twins. */
    @Test
    fun primaryWordsAndPrimaryTyposAreUnchanged() {
        for (w in listOf("the", "cafe", "resume", "trees", "tree", "entre")) {
            assertWithMessage("en+fr keeps the English word $w").that(enFr.autoCorrect(w, tuning)).isEqualTo(w)
            assertWithMessage("en+es keeps the English word $w").that(enEs.autoCorrect(w, tuning)).isEqualTo(w)
        }
        assertWithMessage("en+es: teh").that(enEs.autoCorrect("teh", tuning)).isEqualTo("the")
        assertWithMessage("en+fr: teh").that(enFr.autoCorrect("teh", tuning)).isEqualTo("the")
        assertWithMessage("en+es: an English word is never accented").that(enEs.autoCorrect("the", tuning)).isEqualTo("the")
    }
}
