package tribixbite.cleverkeys.autocorrect

import com.google.common.truth.Truth.assertWithMessage
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.AccentNormalizer
import tribixbite.cleverkeys.WordPredictor

/**
 * A word of the user's language typed without its accents becomes the accented word, also when it
 * has a doubled letter (`idee` → `idée`, `musee` → `musée`).
 *
 * Regression, found by the 2026-12-22 French phone bench. Step 1.4 of `autoCorrect` (2026-07-13,
 * English only when written) reads a doubled letter as a stuck key and wins outright, so `musee`
 * became `muse`. `idee` and `annee` were spared only because the French list held those misspellings;
 * the 2026-11-21 accent cleanup removed them and nothing re-tested what a typed `idee` then became.
 * The accent tests that existed used words without a doubled letter (`tambien`, `fenetre`, `tres`).
 *
 * Over the shipped dictionaries, so a list rebuild that exposes a new word fails here.
 * Mock tier (android.util.Log, Trace).
 */
class AccentlessTypingAutocorrectTest {

    companion object {
        /** Every bundled language whose words carry accents. */
        private val LANGS = listOf("fr", "de", "es", "it", "pt", "sv")
        private val predictors = HashMap<String, WordPredictor>()
        private val lists = HashMap<String, Map<String, Int>>()

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            SecondaryBypassEval.setUpClass()
            for (lang in LANGS) {
                val (dict, prefix) = SecondaryBypassEval.primaryDictionary(lang)
                lists[lang] = dict
                predictors[lang] = SecondaryBypassEval.predictor(lang, dict, prefix, emptyMap(), "none")
            }
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() = SecondaryBypassEval.tearDownClass()
    }

    private val tuning = AutocorrectTuning.DEFAULT

    private fun correct(lang: String, typed: String) = predictors.getValue(lang).autoCorrect(typed, tuning)

    @Test
    fun aDoubledLetterOfAnAccentedWordIsNotAStuckKey() {
        for ((typed, word) in listOf(
            "idee" to "idée", "musee" to "musée", "annee" to "année", "donnees" to "données",
            "entree" to "entrée", "Idee" to "Idée",
        )) {
            assertWithMessage("fr: $typed").that(correct("fr", typed)).isEqualTo(word)
        }
    }

    /** The commoner neighbour that used to win: `et`, `dea`, `verte`, and in the other languages. */
    @Test
    fun anAccentLeftOutIsNotAWrongKey() {
        for ((lang, typed, word) in listOf(
            Triple("fr", "ete", "été"), Triple("fr", "deja", "déjà"), Triple("fr", "verite", "vérité"),
            Triple("fr", "bebe", "bébé"), Triple("fr", "Deja", "Déjà"),
            Triple("de", "geschaft", "geschäft"), Triple("de", "schoner", "schöner"),
            Triple("es", "jovenes", "jóvenes"), Triple("it", "verra", "verrà"),
            Triple("pt", "acao", "ação"), Triple("sv", "forstar", "förstår"),
        )) {
            assertWithMessage("$lang: $typed").that(correct(lang, typed)).isEqualTo(word)
        }
    }

    /**
     * M-13: `ss` for `ß` is answered before the accents are looked at, so `musse` became the noun
     * `Muße` instead of the far commoner `müsse`. The commoner reading wins either way.
     */
    @Test
    fun theCommonerOfASharpSAndAnUmlautReadingWins() {
        for ((typed, word) in listOf("musse" to "müsse", "Musse" to "Müsse", "strasse" to "straße", "grosse" to "große")) {
            assertWithMessage("de: $typed").that(correct("de", typed)).isEqualTo(word)
        }
    }

    /** One slip in a far commoner word explains the letters better than a rare accented word. */
    @Test
    fun aFarCommonerWordOneSlipAwayStillWins() {
        for ((lang, typed, accented) in listOf(
            Triple("fr", "ble", "blé"), Triple("sv", "sok", "sök"), Triple("de", "soder", "söder"),
            Triple("es", "lio", "lío"), Triple("it", "peru", "perù"),
        )) {
            assertWithMessage("$lang: $typed").that(correct(lang, typed)).isNotEqualTo(accented)
        }
    }

    /** A word typed as the list has it stays, accented twin or not. */
    @Test
    fun aListWordWithAnAccentedTwinIsKept() {
        for ((lang, word) in listOf("fr" to "ou", "fr" to "la", "fr" to "pres", "es" to "como", "de" to "schon")) {
            assertWithMessage("$lang: $word").that(correct(lang, word)).isEqualTo(word)
        }
    }

    /** The step this narrows still does its job: no accented word is spelled by these letters. */
    @Test
    fun aStuckKeyIsStillCollapsed() {
        assertWithMessage("fr: maisoon").that(correct("fr", "maisoon")).isEqualTo("maison")
        assertWithMessage("fr: bonjjour").that(correct("fr", "bonjjour")).isEqualTo("bonjour")
        assertWithMessage("de: Garteen").that(correct("de", "Garteen")).isEqualTo("Garten")
    }

    /**
     * Every accented word of every bundled list whose accent-free spelling has a doubled letter
     * that, reduced to one, is another list word: autocorrect takes that letter away only when the
     * shorter word is far more common ([WordPredictor.PRIMARY_ACCENT_TWIN_MARGIN_STEPS]: French
     * `nee` is `ne`, not `née`).
     */
    @Test
    fun noAccentedWordOfAShippedListLosesItsDoubledLetter() {
        for (lang in LANGS) {
            val list = lists.getValue(lang)
            val exposed = list.keys.map { AccentNormalizer.normalize(it) to it }
                .filter { (bare, word) -> bare != word && bare.length == word.length && bare !in list }
                .map { it.first }.distinct()
                .filter { bare -> collapses(bare).any { it in list } }
            val best = list.keys.groupBy { AccentNormalizer.normalize(it) }.mapValues { (_, v) -> v.maxOf { list.getValue(it) } }
            val margin = WordPredictor.PRIMARY_ACCENT_TWIN_MARGIN_STEPS.toLong() * list.values.max()
            val lost = exposed.map { it to correct(lang, it).lowercase() }.filter { (bare, out) ->
                out in collapses(bare) && (list.getValue(out) - best.getValue(bare)).toLong() * 255 <= margin
            }
            assertWithMessage("$lang: ${lost.size} of ${exposed.size} accented words lose a letter, e.g. ${lost.take(8)}")
                .that(lost).isEmpty()
        }
    }

    /** The Russian and Ukrainian packs on their shipped boards, layout letters installed. */
    private fun packCorrector(lang: String, board: String): (String) -> String {
        val (dict, prefix) = AccentlessTypingEval.packDictionary(lang)
        val predictor = SecondaryBypassEval.predictor(lang, dict, prefix, emptyMap(), "none")
        KeyAdjacency.setLayoutLetters(AccentlessTypingEval.layoutLetters(board))
        return { predictor.autoCorrect(it, tuning) }
    }

    /**
     * `й` and `ї` have a key of their own, far from `и` and `і`, so a typed `и` beside `т`/`м` is a
     * neighbour slip (`неи` = `нет`) and never `й` with its breve left out. `ё` sits on `е`'s key and
     * is restored, also in a word that has a (typed) `й`.
     */
    @Test
    fun russianAdjacentITyposAreNotHijackedToShortI() {
        try {
            val ru = packCorrector("ru", "cyrl_jcuken_ru")
            for ((typed, word) in listOf("неи" to "нет", "чеи" to "чем")) {
                assertWithMessage("ru: $typed").that(ru(typed)).isEqualTo(word)
            }
            for ((typed, hijacked) in listOf("этои" to "этой", "тои" to "той", "всеи" to "всей", "самои" to "самой", "знаи" to "знай")) {
                assertWithMessage("ru: $typed").that(ru(typed)).isNotEqualTo(hijacked)
            }
        } finally {
            KeyAdjacency.setLayoutLetters(emptyMap())
        }
    }

    @Test
    fun aLeftOutYoIsStillRestored() {
        // A fixture list: the shipped pack lists both spellings of most ё words, which keeps the typed one.
        val dict = hashMapOf("ещё" to 900_000, "зелёный" to 700_000, "её" to 950_000, "еж" to 5_500)
        val ru = SecondaryBypassEval.predictor("ru", dict, HashMap(), emptyMap(), "none")
        for ((typed, word) in listOf("еще" to "ещё", "зеленый" to "зелёный")) {
            assertWithMessage("ru: $typed").that(ru.autoCorrect(typed, tuning)).isEqualTo(word)
        }
    }

    /** Counts the full passes made over the list. */
    private class CountingList(base: Map<String, Int>) : HashMap<String, Int>(base) {
        var passes = 0
        override val entries: MutableSet<MutableMap.MutableEntry<String, Int>>
            get() { passes++; return super.entries }
    }

    /** Step 6 looks the accented spelling up; the correction sweep is the only pass per word (H-13). */
    @Test
    fun theAccentStepMakesNoPassOverTheListPerWord() {
        for (lang in listOf("he", "fr")) {
            val (dict, prefix) = if (lang == "he") AccentlessTypingEval.packDictionary(lang) else SecondaryBypassEval.primaryDictionary(lang)
            val counting = CountingList(dict)
            val predictor = AccentlessTypingEval.publishCorrectionGate(
                SecondaryBypassEval.predictor(lang, counting, prefix, emptyMap(), "none"))
            val words = if (lang == "he") listOf("אבגדהו", "אבגדה", "תודהה") else listOf("musee", "donnees", "bonjuor")
            for (word in words) assertWithMessage("precondition: '$word' is no $lang word").that(dict).doesNotContainKey(word)
            predictor.autoCorrect(words[0], tuning) // builds whatever is cached per list
            for (word in words.drop(1)) {
                counting.passes = 0
                predictor.autoCorrect(word, tuning)
                assertWithMessage("$lang: passes over the list for '$word'").that(counting.passes).isAtMost(1)
            }
        }
    }

    private fun collapses(word: String): Set<String> =
        (0 until word.length - 1).filter { word[it] == word[it + 1] }.mapTo(HashSet()) { word.removeRange(it, it + 1) }
}
