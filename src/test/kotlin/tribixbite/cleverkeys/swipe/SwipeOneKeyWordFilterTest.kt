package tribixbite.cleverkeys.swipe

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * A swipe never offers a word typed with one key (maintainer 2026-12-01). The rule itself; the
 * wiring into the swipe-results path is pinned by `SwipeOneKeyWordResultTest` (mock tier).
 *
 * Pure JVM.
 */
class SwipeOneKeyWordFilterTest {

    @Test
    fun aSingleLetterIsAOneKeyWordInEveryAlphabet() {
        // Latin (plain, capital, accented, precomposed and decomposed), Cyrillic, Greek, Hebrew,
        // Arabic, Armenian, Georgian, kana, an Indic independent vowel, and a letter outside the BMP.
        val oneKey = listOf(
            "a", "i", "I", "x", "u", "à", "é", "ø", "ß", "é", "я", "в", "η", "ו", "و", "ի", "ა", "は",
            "अ", "আ", "𐐀",
        )
        for (word in oneKey) {
            assertWithMessage("`$word` is one key").that(SwipeOneKeyWordFilter.isOneKeyWord(word)).isTrue()
        }
    }

    @Test
    fun aRawMarkedOneLetterCandidateIsAOneKeyWordToo() {
        assertThat(SwipeOneKeyWordFilter.isOneKeyWord("raw:a")).isTrue()
        assertThat(SwipeOneKeyWordFilter.isOneKeyWord("raw:as")).isFalse()
    }

    @Test
    fun wordsOfSeveralKeysAreKept() {
        // Two letters; a grapheme of several code points (Bengali ki, Hindi kii, a conjunct, a
        // letter with a mark that has no precomposed form); a Hangul syllable (two jamo keys);
        // an ideograph; and the empty string.
        val kept = listOf(
            "as", "aa", "I'm", "it", "её", "কি", "की", "ক্ষ", "ক্", "x́", "나", "한", "中", "",
        )
        for (word in kept) {
            assertWithMessage("`$word` is not one key").that(SwipeOneKeyWordFilter.isOneKeyWord(word)).isFalse()
        }
    }

    @Test
    fun aDigitSymbolOrEmojiIsNotThisRulesBusiness() {
        for (word in listOf("1", "&", "'", "😀")) {
            assertWithMessage("`$word`").that(SwipeOneKeyWordFilter.isOneKeyWord(word)).isFalse()
        }
    }

    @Test
    fun theSlateLosesItsOneKeyWordsWithTheirScoresAndLanguages() {
        val slate = SwipeOneKeyWordFilter.apply(
            listOf("a", "as", "at", "i", "ass"), listOf(900, 800, 700, 600, 500), listOf("en", "en", "fr", "en", "fr"),
        )
        assertThat(slate.words).containsExactly("as", "at", "ass").inOrder()
        assertThat(slate.scores).containsExactly(800, 700, 500).inOrder()
        assertThat(slate.languages).containsExactly("en", "fr", "fr").inOrder()
        assertThat(slate.removed).isEqualTo(2)
    }

    @Test
    fun aSlateWithoutOneKeyWordsComesBackAsGiven() {
        val words = listOf("as", "at")
        val scores = listOf(2, 1)
        val slate = SwipeOneKeyWordFilter.apply(words, scores, null)
        assertThat(slate.words).isSameInstanceAs(words)
        assertThat(slate.scores).isSameInstanceAs(scores)
        assertThat(slate.languages).isNull()
        assertThat(slate.removed).isEqualTo(0)
    }

    @Test
    fun aSlateOfOnlyOneKeyWordsIsEmpty() {
        val slate = SwipeOneKeyWordFilter.apply(listOf("a", "u"), listOf(2, 1), listOf("en", "en"))
        assertThat(slate.words).isEmpty()
        assertThat(slate.scores).isEmpty()
        assertThat(slate.languages).isEmpty()
    }

    @Test
    fun aListThatWasNeverParallelIsPassedThrough() {
        // The handler drops a languages list of the wrong size itself and tolerates missing scores.
        val scores = listOf(9)
        val languages = listOf("en")
        val slate = SwipeOneKeyWordFilter.apply(listOf("a", "as", "at"), scores, languages)
        assertThat(slate.words).containsExactly("as", "at").inOrder()
        assertThat(slate.scores).isSameInstanceAs(scores)
        assertThat(slate.languages).isSameInstanceAs(languages)
    }
}
