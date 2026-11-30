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
        private lateinit var enDe: WordPredictor
        private lateinit var enIt: WordPredictor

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
            val en3 = ShippedTapDictionary.withContractionAliases()
            enDe = SecondaryBypassEval.predictor("en", en3.dictionary, en3.prefixIndex, en3.aliases, "de")
            val en4 = ShippedTapDictionary.withContractionAliases()
            enIt = SecondaryBypassEval.predictor("en", en4.dictionary, en4.prefixIndex, en4.aliases, "it")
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

    /**
     * Audit A.2 / D14 (2026-11-30): step 1.1 used to rewrite ANY input that is the accent-free form
     * of a secondary word, however rare the twin and however common the English word one edit
     * away: en+fr `thes` became `thés`, en+de `hor` became `hör`. The twin now yields to a primary
     * correction that outranks it by more than [WordPredictor.SECONDARY_ACCENT_TWIN_MARGIN_STEPS].
     */
    @Test
    fun aRareAccentTwinYieldsToAMuchMoreCommonPrimaryCorrection() {
        for ((p, label, typed, twin) in listOf(
            Quad(enFr, "en+fr", "thes", "thés"),
            Quad(enFr, "en+fr", "spe", "spé"),
            Quad(enFr, "en+fr", "ote", "ôte"),
            Quad(enFr, "en+fr", "tse", "tsé"),
            Quad(enDe, "en+de", "hor", "hör"),
            Quad(enDe, "en+de", "ubt", "übt"),
            Quad(enIt, "en+it", "ando", "andò"),
        )) {
            val out = p.autoCorrect(typed, tuning)
            assertWithMessage("$label: `$typed` is not rewritten to the rare twin `$twin` (got `$out`)")
                .that(out.lowercase()).isNotEqualTo(twin)
        }
    }

    /** The r35 rows stay: a common twin still beats a rare or absent primary correction. */
    @Test
    fun aCommonAccentTwinStillWins() {
        assertWithMessage("en+es: tambien").that(enEs.autoCorrect("tambien", tuning)).isEqualTo("también")
        assertWithMessage("en+fr: tres").that(enFr.autoCorrect("tres", tuning)).isEqualTo("très")
        assertWithMessage("en+fr: fenetre").that(enFr.autoCorrect("fenetre", tuning)).isEqualTo("fenêtre")
        assertWithMessage("en+fr: teh").that(enFr.autoCorrect("teh", tuning)).isEqualTo("the")
    }

    private data class Quad(val p: WordPredictor, val label: String, val typed: String, val twin: String)

    /** Step 1.1's distance test: one substitution, insertion, deletion or adjacent swap. */
    @Test
    fun oneEditApartCountsSwapsAsOneEdit() {
        for ((a, b) in listOf("thes" to "the", "spe" to "sep", "hor" to "for", "ando" to "and", "ote" to "note", "tres" to "trees")) {
            assertWithMessage("$a / $b").that(WordPredictor.isOneEditApart(a, b)).isTrue()
        }
        for ((a, b) in listOf("fenetre" to "centre", "the" to "the", "abc" to "cba", "ab" to "abcd")) {
            assertWithMessage("$a / $b").that(WordPredictor.isOneEditApart(a, b)).isFalse()
        }
    }
}
