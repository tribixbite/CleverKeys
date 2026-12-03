package tribixbite.cleverkeys.autocorrect

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * A typed apostrophe word is never rewritten into a different word and never loses its apostrophe
 * (2026-12-01: French only `i'm` + space → `ibm`, `can't` → `tant`; English only `c'est` → `best`,
 * `j'ai` → `jai`). The guard's own cases, and [SpaceCommitResolver] obeying it with a scripted
 * autocorrect; the real lists and the handler are `TypedContractionKeptTest` and
 * `WordIdentityMatrixTest` (mock tier).
 *
 * Pure JVM.
 */
class TypedApostropheGuardTest {

    /** The contractions "of the active languages" in these cases. */
    private val known = setOf("don't", "c'est", "l'école", "i'm", "you're")
    private val isKnown = { w: String -> w.lowercase().replace('’', '\'') in known }

    private fun allows(typed: String, corrected: String, possessiveLanguage: Boolean = true) =
        TypedApostropheGuard.allows(typed, corrected, possessiveLanguage, isKnown)

    @Test
    fun aWordTypedWithoutAnApostropheIsNotGuarded() {
        // Autocorrect decides as before: a typo, an alias key becoming its contraction, anything.
        for ((typed, corrected) in listOf("teh" to "the", "dont" to "don't", "cest" to "c'est", "im" to "il")) {
            assertWithMessage("`$typed` → `$corrected`").that(allows(typed, corrected)).isTrue()
        }
    }

    @Test
    fun aCorrectionThatDropsTheApostropheIsRefused() {
        // The reported cases: a neighbour of the apostrophe-free spelling, or that spelling itself.
        for ((typed, corrected) in listOf(
            "i'm" to "ibm", "can't" to "tant", "c'est" to "best", "j'ai" to "jai", "qu'il" to "quill",
            "l'homme" to "homme", "don't" to "dont", "c’est" to "best", "C'est" to "Best",
        )) {
            assertWithMessage("`$typed` → `$corrected`").that(allows(typed, corrected)).isFalse()
        }
    }

    @Test
    fun aCorrectionToAContractionOfAnActiveLanguageIsAllowed() {
        for ((typed, corrected) in listOf(
            "dom't" to "don't", "do'nt" to "don't", "c'esst" to "c'est", "l'ecole" to "l'école",
            "L'ecole" to "L'école", "c’esst" to "c’est", "y'oure" to "you're",
        )) {
            assertWithMessage("`$typed` → `$corrected`").that(allows(typed, corrected)).isTrue()
        }
    }

    @Test
    fun aCorrectionToAnApostropheWordThatIsNoKnownContractionIsRefused() {
        assertThat(allows("j'ia", "j'ai")).isFalse()
        assertThat(allows("can't", "c'ant")).isFalse()
    }

    @Test
    fun aPossessiveKeepsItsSuffixWhileItsBaseIsCorrected() {
        for ((typed, corrected) in listOf(
            "embeer's" to "ember's", "teh's" to "the's", "Teh's" to "The's", "rivesr'" to "rivers'", "embeer’s" to "ember’s",
        )) {
            assertWithMessage("`$typed` → `$corrected`").that(allows(typed, corrected)).isTrue()
        }
    }

    /** French only: `she's` became `se's`, `geht's` `gent's`. A final `'s` is a possessive in English only. */
    @Test
    fun outsideEnglishAPossessiveBaseIsNotCorrected() {
        for ((typed, corrected) in listOf("she's" to "se's", "geht's" to "gent's", "embeer's" to "amber's")) {
            assertWithMessage("`$typed` → `$corrected`").that(allows(typed, corrected, possessiveLanguage = false)).isFalse()
        }
        // A contraction of an active language is still reachable there.
        assertThat(allows("c'esst", "c'est", possessiveLanguage = false)).isTrue()
    }

    @Test
    fun aChangedSuffixOrANonPossessiveSuffixIsNotAPossessiveBaseCorrection() {
        assertThat(allows("embeer's", "ember'd")).isFalse()
        assertThat(allows("cna't", "cat't")).isFalse()
        assertThat(allows("j'ai", "k'ai")).isFalse()
    }

    // ── SpaceCommitResolver obeys it ──────────────────────────────────────────────

    private fun resolve(
        typed: String,
        correction: String,
        possessiveLanguage: Boolean = true,
        known: (String) -> Boolean = isKnown,
    ): SpaceCommit =
        SpaceCommitResolver.resolve(
            possessiveLanguage = possessiveLanguage,
            typed = typed,
            autocorrectEnabled = true,
            inTerminal = false,
            stemUnmerged = false,
            resumed = false,
            capitalizeI = { it },
            isKnownContraction = known,
            isNonProse = { false },
            autoCorrect = { correction },
        )

    @Test
    fun spaceKeepsAnUnknownApostropheWordWhateverAutocorrectAnswers() {
        for ((typed, correction) in listOf("i'm" to "ibm", "c'est" to "best", "can't" to "tant", "j'ai" to "jai")) {
            val commit = resolve(typed, correction) { false }
            assertWithMessage("`$typed` (autocorrect says `$correction`)").that(commit.commit).isEqualTo(typed)
            assertWithMessage("`$typed` kind").that(commit.kind).isEqualTo(SpaceCommit.Kind.KEEP)
        }
    }

    @Test
    fun spaceStillCorrectsATypoOfAKnownContractionAndAPossessiveBase() {
        assertThat(resolve("dom't", "don't").commit).isEqualTo("don't")
        assertThat(resolve("L'ecole", "l'école").commit).isEqualTo("L'école")
        assertThat(resolve("embeer's", "ember's") { false }.commit).isEqualTo("ember's")
        assertThat(resolve("teh", "the") { false }.commit).isEqualTo("the")
        assertThat(resolve("dont", "don't").commit).isEqualTo("don't")
    }

    @Test
    fun spaceKeepsATypedPossessiveOutsideEnglish() {
        assertThat(resolve("she's", "se's", possessiveLanguage = false) { false }.commit).isEqualTo("she's")
        assertThat(resolve("teh", "the", possessiveLanguage = false) { false }.commit).isEqualTo("the")
    }

    /** The refusal must not cost an editor read: the non-prose probe runs only for a correction that will fire. */
    @Test
    fun aRefusedCorrectionDoesNotReadTheEditor() {
        var probed = false
        SpaceCommitResolver.resolve(
            typed = "c'est", autocorrectEnabled = true, inTerminal = false, stemUnmerged = false, resumed = false,
            capitalizeI = { it }, isKnownContraction = { false }, isNonProse = { probed = true; false },
            autoCorrect = { "best" },
        )
        assertThat(probed).isFalse()
    }
}
