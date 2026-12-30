package tribixbite.cleverkeys.swipe

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/** [SwipeLanguageChoice]: a board the primary is not written in is swiped in the secondary. */
class SwipeLanguageChoiceTest {

    /** #31 / discussion #9: English primary, Russian secondary, ЙЦУКЕН. */
    @Test
    fun aCyrillicBoardUnderEnglishIsSwipedInTheRussianSecondary() {
        val c = SwipeLanguageChoice.choose("cyrillic", "en", "ru")
        assertThat(c.language).isEqualTo("ru")
        assertWithMessage("no English word can be swiped there, so nothing is merged").that(c.secondary).isNull()
        assertThat(c.labels(2)).containsExactly("ru", "ru")
    }

    @Test
    fun aLatinBoardUnderRussianIsSwipedInTheEnglishSecondary() {
        assertThat(SwipeLanguageChoice.choose("latin", "ru", "en").language).isEqualTo("en")
    }

    @Test
    fun aBoardThePrimaryIsWrittenInKeepsThePrimaryAndItsSecondary() {
        for ((script, primary, secondary) in listOf(
            Triple("latin", "en", "ru"), Triple("latin", "en", "fr"),
            Triple("cyrillic", "ru", "en"), Triple("cyrillic", "uk", "ru"),
        )) {
            val c = SwipeLanguageChoice.choose(script, primary, secondary)
            assertWithMessage("$primary+$secondary on $script").that(c.language).isEqualTo(primary)
            assertThat(c.secondary).isEqualTo(secondary)
            assertWithMessage("an unlabelled slate, as before").that(c.labels(3)).isNull()
        }
    }

    /** Serbian is written in both, so it is never replaced on either board. */
    @Test
    fun aLanguageWrittenInTwoScriptsStaysOnBothBoards() {
        assertThat(SwipeLanguageChoice.choose("cyrillic", "sr", "ru").language).isEqualTo("sr")
        assertThat(SwipeLanguageChoice.choose("latin", "sr", "en").language).isEqualTo("sr")
    }

    @Test
    fun nothingChangesWithoutASecondaryThatFitsOrWithAnythingUnknown() {
        assertThat(SwipeLanguageChoice.choose("cyrillic", "en", null).language).isEqualTo("en")
        assertThat(SwipeLanguageChoice.choose("cyrillic", "en", "fr").language).isEqualTo("en")
        assertThat(SwipeLanguageChoice.choose(null, "en", "ru").language).isEqualTo("en")
        assertThat(SwipeLanguageChoice.choose(" ", "en", "ru").language).isEqualTo("en")
        assertThat(SwipeLanguageChoice.choose("shavian", "en", "ru").language).isEqualTo("en")
        assertWithMessage("unknown primary").that(SwipeLanguageChoice.choose("cyrillic", "qqq", "ru").language).isEqualTo("qqq")
        assertWithMessage("unknown secondary").that(SwipeLanguageChoice.choose("cyrillic", "en", "qqq").language).isEqualTo("en")
    }

    @Test
    fun regionSubtagsAndTheArabicScriptBoardsAreUnderstood() {
        assertThat(SwipeLanguageChoice.choose("Cyrillic", "en-GB", "ru_RU").language).isEqualTo("ru_RU")
        assertThat(SwipeLanguageChoice.choose("persian", "en", "fa").language).isEqualTo("fa")
        assertThat(SwipeLanguageChoice.choose("urdu", "en", "ur").language).isEqualTo("ur")
        assertThat(SwipeLanguageChoice.choose("arabic", "fa", "en").language).isEqualTo("fa")
    }

    /** Every language with a published pack must be in the table, or its users keep the bug. */
    @Test
    fun everyPublishedPackHasAKnownScript() {
        val packs = File("scripts/dictionaries").list().orEmpty()
            .mapNotNull { Regex("^langpack-([a-z]{2,3})\\.zip$").find(it)?.groupValues?.get(1) }
        assertThat(packs).contains("ru")
        val boards = listOf("latin", "cyrillic", "arabic", "greek", "hebrew")
        for (pack in packs) {
            // Swiping it as the secondary of a primary written in none of these scripts.
            assertWithMessage("$pack has no script in SwipeLanguageChoice")
                .that(boards.any { SwipeLanguageChoice.choose(it, "ko", pack).usesSecondary }).isTrue()
        }
    }
}
