package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class EmojiSuggestionProviderTest {

    @Test
    fun suggestForWord_matchesMalayAndEnglishKeywords() {
        assertThat(EmojiSuggestionProvider.suggestForWord("gembira")).contains("😀")
        assertThat(EmojiSuggestionProvider.suggestForWord("sayang")).contains("❤️")
        assertThat(EmojiSuggestionProvider.suggestForWord("makan")).contains("🍽️")
        assertThat(EmojiSuggestionProvider.suggestForWord("kopi")).containsExactly("☕")
        assertThat(EmojiSuggestionProvider.suggestForWord("happy")).contains("😀")
        assertThat(EmojiSuggestionProvider.suggestForWord("fire")).containsExactly("🔥")
    }

    @Test
    fun suggestForWord_stripsRawPrefixAndPunctuationAndCase() {
        assertThat(EmojiSuggestionProvider.suggestForWord("raw:Kopi!")).containsExactly("☕")
    }

    @Test
    fun suggestForSlate_usesTypedWordThenTopPlainWordAndSkipsAddToDictPrompt() {
        assertThat(EmojiSuggestionProvider.suggestForSlate("sayang", listOf("saya", "sayang"))).contains("❤️")
        assertThat(EmojiSuggestionProvider.suggestForSlate(null, listOf("raw:kopi", "kopek"))).containsExactly("☕")
        assertThat(EmojiSuggestionProvider.suggestForSlate("happy", listOf("dict_add:happy"))).isEmpty()
        assertThat(EmojiSuggestionProvider.suggestForSlate("happy", emptyList())).isEmpty()
    }

    @Test
    fun suggestionModel_roundTripsEmojiWire() {
        val chip = Suggestion.Emoji("🔥")
        assertThat(chip.wire).isEqualTo("emoji:🔥")
        assertThat(Suggestion.parse(chip.wire)).isEqualTo(chip)
        assertThat(routeSuggestionSelection(chip.wire)).isEqualTo(SelectionRoute.Emoji("🔥"))
    }

    @Test
    fun isRealEmoji_filtersAsciiKaomoji() {
        assertThat(EmojiSuggestionProvider.isRealEmoji("🔥")).isTrue()
        assertThat(EmojiSuggestionProvider.isRealEmoji("❤️")).isTrue()
        assertThat(EmojiSuggestionProvider.isRealEmoji("XD")).isFalse()
        assertThat(EmojiSuggestionProvider.isRealEmoji(":)")).isFalse()
    }

    @Test
    fun insertAtColumn_placesEmojiAtColumn3AndPreservesHighlight() {
        val words = listOf("happy", "happier", "happily", "happiness")
        val res = EmojiSuggestionProvider.insertAtColumn(words, listOf("😀", "😄"), highlightIndex = 0)
        assertThat(res.suggestions).containsExactly(
            "happy", "happier", "emoji:😀", "emoji:😄", "happily", "happiness"
        ).inOrder()
        assertThat(res.insertIndex).isEqualTo(2)
        assertThat(res.insertedCount).isEqualTo(2)
        assertThat(res.highlightIndex).isEqualTo(0)
    }

    @Test
    fun insertAtColumn_shortListAppendsAndShiftsHighlightAtOrAfterInsertIndex() {
        val single = EmojiSuggestionProvider.insertAtColumn(listOf("kopi"), listOf("☕"), highlightIndex = 0)
        assertThat(single.suggestions).containsExactly("kopi", "emoji:☕").inOrder()
        assertThat(single.insertIndex).isEqualTo(1)

        val shifted = EmojiSuggestionProvider.insertAtColumn(listOf("a", "b", "c"), listOf("🔥"), highlightIndex = 2)
        assertThat(shifted.suggestions).containsExactly("a", "b", "emoji:🔥", "c").inOrder()
        assertThat(shifted.highlightIndex).isEqualTo(3)
    }
}
