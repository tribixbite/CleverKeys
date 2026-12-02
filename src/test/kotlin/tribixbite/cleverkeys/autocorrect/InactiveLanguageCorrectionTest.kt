package tribixbite.cleverkeys.autocorrect

import com.google.common.truth.Truth.assertWithMessage
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.autocorrect.CorrectionLanguageFixtures.predictor
import tribixbite.cleverkeys.autocorrect.CorrectionLanguageFixtures.spaceCommit

/**
 * r48 (2026-12-01, Note10+ and Saga .83): with ONLY French, Italian, Portuguese or Spanish active,
 * `TEH` + space committed `THE`. No English data was loaded: `the` is an entry of those lists
 * themselves (byte rank 88 / 89 / 80 / 64 of 255), so the primary sweep proposed it. A probe found
 * 26 such rows (`yuo` → `you`, `wiht` → `with`, `thsi` → `this`, it `adn` → `and`, `taht` →
 * `that`). Fixed structurally (`CorrectionTargets`): a list word whose origin language is not
 * active is never a correction target. The lists themselves did not change.
 *
 * Mock tier: the shipped lists, aliases and origin tables through [CorrectionLanguageFixtures],
 * the space decision through the real [SpaceCommitResolver].
 */
class InactiveLanguageCorrectionTest {

    companion object {
        /** The four lists the device round saw it in. */
        private val LANGS = listOf("fr", "es", "it", "pt")

        /** The probe's typos of English function words. */
        private val TYPOS = listOf("TEH", "teh", "Teh", "adn", "yuo", "wiht", "taht", "thsi")

        /** English function words that are no word of fr/es/it/pt. */
        private val ENGLISH_ONLY = setOf("the", "and", "you", "with", "that", "this")

        @JvmStatic
        @BeforeClass
        fun setUpClass() = SecondaryBypassEval.setUpClass()

        @JvmStatic
        @AfterClass
        fun tearDownClass() = SecondaryBypassEval.tearDownClass()
    }

    /** The cause, unchanged on purpose: the lists still hold `the` (people swipe it), tagged English. */
    @Test
    fun theListsStillHoldTheEnglishWord() {
        for (lang in LANGS) {
            assertWithMessage("$lang list holds `the`, origin English")
                .that(predictor(lang).correctionSourceOf("the")).isEqualTo(CorrectionSource.Lexicon("en"))
        }
    }

    /** The bug: an English correction with English inactive. */
    @Test
    fun anEnglishCorrectionIsNeverCommittedWhenEnglishIsNotActive() {
        val failures = ArrayList<String>()
        for (lang in LANGS) {
            val p = predictor(lang)
            for (typed in TYPOS) {
                val commit = spaceCommit(p, typed)
                println("[$lang only] `$typed` + space -> ${commit.kind} `${commit.commit}`")
                if (commit.commit.lowercase() in ENGLISH_ONLY) failures += "$lang: `$typed` -> `${commit.commit}`"
            }
        }
        assertWithMessage("English words committed as corrections with English inactive").that(failures).isEmpty()
    }

    /**
     * The device's exact case. `TEH` no longer becomes `THE`; each language's own nearest word
     * wins instead (a native correction, which the fix leaves alone): French the elision `t'en`
     * (key `ten`, h→n), Spanish and Italian `te`, Portuguese `tem`.
     */
    @Test
    fun capitalTehBecomesTheLanguagesOwnWordNotTheEnglishOne() {
        val expected = mapOf("fr" to "T'EN", "es" to "TE", "it" to "TE", "pt" to "TEM")
        for (lang in LANGS) {
            val commit = spaceCommit(predictor(lang), "TEH")
            assertWithMessage("$lang only: TEH + space").that(commit)
                .isEqualTo(SpaceCommit(SpaceCommit.Kind.AUTOCORRECT, expected.getValue(lang)))
        }
    }

    /** With English active beside them, the English correction is the user's again. */
    @Test
    fun withEnglishActiveTheCorrectionIsMade() {
        for (lang in LANGS) {
            val p = predictor(lang, secondaryLang = "en")
            assertWithMessage("$lang+en: TEH").that(spaceCommit(p, "TEH").commit).isEqualTo("THE")
            assertWithMessage("$lang+en: teh").that(spaceCommit(p, "teh").commit).isEqualTo("the")
        }
    }

    /** English alone: the classic corrections, contractions and the I-word capital. */
    @Test
    fun englishAloneKeepsItsCorrections() {
        val en = predictor("en")
        assertWithMessage("en: teh").that(spaceCommit(en, "teh").commit).isEqualTo("the")
        assertWithMessage("en: TEH").that(spaceCommit(en, "TEH").commit).isEqualTo("THE")
        assertWithMessage("en: dont").that(spaceCommit(en, "dont").commit).isEqualTo("don't")
        assertWithMessage("en: im").that(spaceCommit(en, "im").commit).isEqualTo("I'm")
        assertWithMessage("en: i").that(spaceCommit(en, "i")).isEqualTo(SpaceCommit(SpaceCommit.Kind.CAPITALIZE_I, "I"))
    }

    /** Typing the English word itself in French is not a typo: it stays. */
    @Test
    fun theEnglishWordTypedInFullIsKept() {
        val fr = predictor("fr")
        for (w in listOf("the", "THE", "with", "you")) {
            assertWithMessage("fr only: $w").that(spaceCommit(fr, w)).isEqualTo(SpaceCommit(SpaceCommit.Kind.KEEP, w))
        }
    }

    /** The user's own word is always a target, whatever its origin. */
    @Test
    fun theUsersOwnWordIsAlwaysATarget() {
        val fr = predictor("fr", userWords = setOf("with"))
        assertWithMessage("fr only, `with` in the user's dictionary: wiht").that(spaceCommit(fr, "wiht").commit).isEqualTo("with")
        assertWithMessage("fr only: its source").that(fr.correctionSourceOf("with")).isEqualTo(CorrectionSource.UserData)
    }

    /** Native words of the list still correct: French `tres` → `très`, `aujourdhui`-style typos. */
    @Test
    fun nativeCorrectionsStillWork() {
        val fr = predictor("fr")
        assertWithMessage("fr only: tres").that(spaceCommit(fr, "tres").commit).isEqualTo("très")
        assertWithMessage("fr only: bonjuor").that(spaceCommit(fr, "bonjuor").commit).isEqualTo("bonjour")
        val it = predictor("it")
        assertWithMessage("it only: grazei").that(spaceCommit(it, "grazei").commit).isEqualTo("grazie")
    }

    /** Italian `i` is an article (`i libri`): no English capital without English. */
    @Test
    fun italianAloneLeavesTheArticleI() {
        val it = predictor("it")
        assertWithMessage("it only: i").that(spaceCommit(it, "i")).isEqualTo(SpaceCommit(SpaceCommit.Kind.KEEP, "i"))
        val itEn = predictor("it", secondaryLang = "en")
        assertWithMessage("it+en: i").that(spaceCommit(itEn, "i").commit).isEqualTo("I")
    }
}
