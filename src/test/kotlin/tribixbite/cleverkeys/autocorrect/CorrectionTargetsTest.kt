package tribixbite.cleverkeys.autocorrect

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * The choke point's own rules ([CorrectionTargets], [WordOrigins], [CorrectionLanguages],
 * [IWordCapital]) on a hand-made list. Pure JVM. The shipped data and the real predictors are
 * [CorrectionLanguageDriftTest] and [InactiveLanguageCorrectionTest].
 */
class CorrectionTargetsTest {

    private val list = linkedMapOf("de" to 900, "the" to 800, "with" to 700, "thé" to 600, "cest" to 500)
    private val origins = WordOrigins.parse("# comment\n\nthe\ten\nwith\tEN\n".reader().buffered())

    private fun targets(active: Set<String>, userWords: Set<String> = emptySet()) = CorrectionTargets(
        lexicon = list,
        gate = CorrectionGate("fr", origins, active),
        userWords = userWords,
        isAlias = { it == "cest" },
        maxFrequencyOf = { 900 },
    )

    @Test
    fun aWordOfAnInactiveOriginIsNoTarget() {
        val fr = targets(setOf("fr"))
        assertThat(fr["the"]).isNull()
        assertThat(fr["with"]).isNull()
        assertThat(fr["thé"]).isEqualTo(600)
        assertThat(list.keys.filter(fr::admits)).containsExactly("de", "thé", "cest").inOrder()
        assertThat(fr.sweepEntries().map { it.key }).containsExactlyElementsIn(list.keys)
        // Keep-decisions still see the whole list.
        assertThat(fr.isListWord("the")).isTrue()
        assertThat(fr.listFrequency("the")).isEqualTo(800)
    }

    @Test
    fun anActiveOriginAdmitsItsWords() {
        val frEn = targets(setOf("fr", "en"))
        assertThat(frEn["the"]).isEqualTo(800)
        assertThat(list.keys.filter(frEn::admits)).containsExactlyElementsIn(list.keys).inOrder()
    }

    @Test
    fun theUsersOwnWordIsAlwaysAdmitted() {
        val fr = targets(setOf("fr"), userWords = setOf("with"))
        assertThat(fr["with"]).isEqualTo(700)
        assertThat(fr.sourceOf("with")).isEqualTo(CorrectionSource.UserData)
    }

    @Test
    fun anUnknownLanguageSetAdmitsEverything() {
        assertThat(list.keys.filter(targets(emptySet())::admits)).containsExactlyElementsIn(list.keys)
        assertThat(CorrectionGate.OPEN.blocked).isEmpty()
    }

    @Test
    fun theGateBlocksOnlyInactiveOrigins() {
        assertThat(CorrectionGate("fr", origins, setOf("fr")).blocked).containsExactly("the", "with")
        assertThat(CorrectionGate("fr", origins, setOf("fr", "en")).blocked).isEmpty()
        assertThat(targets(setOf("fr")).maxFrequency).isEqualTo(900)
        assertThat(targets(setOf("fr")).language).isEqualTo("fr")
    }

    @Test
    fun sourcesNameTheOriginAliasOrList() {
        val fr = targets(setOf("fr"))
        assertThat(fr.sourceOf("the")).isEqualTo(CorrectionSource.Lexicon("en"))
        assertThat(fr.sourceOf("de")).isEqualTo(CorrectionSource.Lexicon("fr"))
        assertThat(fr.sourceOf("cest")).isEqualTo(CorrectionSource.Alias("fr"))
        assertThat(fr.sourceOf("absent")).isNull()
        assertThat(CorrectionSource.UserData.languageOrNull).isNull()
    }

    @Test
    fun originTablesParseStrictly() {
        assertThat(origins.size).isEqualTo(2)
        assertThat(origins.originOf("with")).isEqualTo("en") // origin codes normalised
        assertThat(WordOrigins.parse("# only comments\n".reader().buffered())).isSameInstanceAs(WordOrigins.NONE)
        assertThrows(IllegalArgumentException::class.java) { WordOrigins.parse("the en\n".reader().buffered()) }
        assertThrows(IllegalArgumentException::class.java) { WordOrigins.parse("the\ten\tx\n".reader().buffered()) }
    }

    @Test
    fun languageCodesReduceToTheirBase() {
        assertThat(CorrectionLanguages.of("pt_BR", "en-GB")).containsExactly("pt", "en").inOrder()
        assertThat(CorrectionLanguages.of("fr", "none")).containsExactly("fr")
        assertThat(CorrectionLanguages.of("fr", null)).containsExactly("fr")
        assertThat(CorrectionLanguages.englishActive(setOf("it"))).isFalse()
        assertThat(CorrectionLanguages.englishActive(setOf("it", "en"))).isTrue()
        assertThat(CorrectionLanguages.englishActive(emptySet())).isTrue()
    }

    @Test
    fun theIWordCapitalNeedsEnglish() {
        assertThat(IWordCapital.apply("i", enabled = true, languages = setOf("it"))).isEqualTo("i")
        assertThat(IWordCapital.apply("i'm", enabled = true, languages = setOf("fr"))).isEqualTo("i'm")
        assertThat(IWordCapital.apply("i", enabled = true, languages = setOf("it", "en"))).isEqualTo("I")
        assertThat(IWordCapital.apply("i've", enabled = true, languages = setOf("en"))).isEqualTo("I've")
        assertThat(IWordCapital.apply("i", enabled = false, languages = setOf("en"))).isEqualTo("i")
        assertThat(IWordCapital.apply("in", enabled = true, languages = setOf("en"))).isEqualTo("in")
        // No language known yet: the behaviour before languages were consulted.
        assertThat(IWordCapital.apply("i", enabled = true, languages = emptySet())).isEqualTo("I")
    }

    private fun twinView(vararg words: String) = CorrectionTargets(
        lexicon = words.withIndex().associateTo(LinkedHashMap()) { (i, word) -> word to 1000 - i },
        gate = CorrectionGate.OPEN, userWords = emptySet(), isAlias = { false }, maxFrequencyOf = { 1000 },
    )

    @Test
    fun accentTwinsAreTheListsSpellingsWithTheMissingAccents() {
        val view = twinView("idée", "élève", "élevé", "eleve", "deja", "déjà", "maïs", "mais", "œuvre", "straße")
        assertThat(view.accentTwinsOf("idee")).containsExactly("idée")
        assertThat(view.accentTwinsOf("deja")).containsExactly("déjà")
        // List order, and a typed accent is never dropped or changed.
        assertThat(view.accentTwinsOf("eleve")).containsExactly("élève", "élevé").inOrder()
        assertThat(view.accentTwinsOf("elève")).containsExactly("élève")
        assertThat(view.accentTwinsOf("élève")).isEmpty()
        assertThat(view.accentTwinsOf("èleve")).isEmpty()
        for (typed in listOf("maïs", "oeuvre", "strasse", "strase", "ide", "idees", "")) {
            assertThat(view.accentTwinsOf(typed)).isEmpty()
        }
    }

    @Test
    fun cyrillicLettersWithTheirOwnKeyHaveNoTwin() {
        val view = twinView("ней", "ещё", "зелёный", "їжа", "ќерка")
        assertThat(view.accentTwinsOf("неи")).isEmpty()
        assertThat(view.accentTwinsOf("іжа")).isEmpty()
        assertThat(view.accentTwinsOf("керка")).isEmpty()
        assertThat(view.accentTwinsOf("еще")).containsExactly("ещё")
        assertThat(view.accentTwinsOf("зеленый")).containsExactly("зелёный")
        assertThat(view.accentTwinsOf("зеленыи")).isEmpty()
    }

    /** A script without accented letters costs nothing per word: its index holds nothing. */
    @Test
    fun aListWithoutAccentedLettersHasAnEmptyIndex() {
        val lists = mapOf(
            "he" to listOf("שלום", "תודה"), "ar" to listOf("مرحبا", "آخر", "مؤمن"), "fa" to listOf("کتاب", "می\u200Cخواهم"),
            "hi" to listOf("क़लम", "नमस्ते"), "en" to listOf("the", "don't"),
        )
        for ((_, words) in lists) {
            assertThat(AccentTwinIndex.of(words.associateWith { 1 }.entries).size).isEqualTo(0)
        }
        assertThat(AccentTwinIndex.of(mapOf("idée" to 1, "the" to 2, "нет" to 3, "ней" to 4).entries).size).isEqualTo(1)
    }

    /** Words whose plain spellings share a String hash ("Aa"/"BB" shape) are told apart. */
    @Test
    fun aHashCollisionIsNoTwin() {
        val a = "ébé"
        val plain = "ebe"
        val collision = "" + (plain[0] + 1) + (plain[1] - 31) + plain[2]
        assertThat(collision.hashCode()).isEqualTo(plain.hashCode())
        assertThat(twinView(a).accentTwinsOf(collision)).isEmpty()
        assertThat(twinView(a).accentTwinsOf(plain)).containsExactly(a)
    }
}
