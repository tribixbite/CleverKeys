package tribixbite.cleverkeys

import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The common-word tables of [LanguageDetector] (audit L-10). A language's word score is its
 * matches divided by the length of its list, so a word listed twice counts twice in one language
 * and takes the place of another word. French had `et` twice.
 */
class LanguageDetectorPatternsTest {

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun noLanguageListsACommonWordTwice() {
        val field = LanguageDetector::class.java.getDeclaredField("languageCommonWords").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val tables = field.get(LanguageDetector()) as Map<String, Array<String>>

        assertThat(tables.keys).containsAtLeast("en", "es", "fr", "pt", "de", "sv")
        for ((language, words) in tables) {
            assertWithMessage(language).that(words.toList()).containsNoDuplicates()
            assertWithMessage("$language: every list has the same weight").that(words.size).isEqualTo(20)
        }
    }
}
