package tribixbite.cleverkeys

import android.content.SharedPreferences
import android.util.Log
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Pre-tag Fable audit (2026-11-28, LOW): [CustomDictionarySource] read an unparsable stored
 * custom-word list as empty, and the next add, edit or delete in the Dictionary Manager wrote
 * that empty-plus-one list over it, deleting every stored word. An unparsable list is now kept:
 * it reads as no words, and every write is refused with an exception the screen reports.
 */
class CustomDictionarySourceUnparsableTest {

    private lateinit var prefs: SharedPreferences
    private lateinit var editor: SharedPreferences.Editor

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        prefs = mockk(relaxed = true)
        editor = mockk(relaxed = true)
        every { prefs.edit() } returns editor
        every { editor.putString(any(), any()) } returns editor
        every { prefs.getString("custom_words_en", any()) } returns "{not json"
    }

    @After
    fun tearDown() = unmockkAll()

    private val source get() = CustomDictionarySource(prefs, "en")

    @Test
    fun anUnparsableListReadsAsNoWords() {
        assertThat(runBlocking { source.getAllWords() }).isEmpty()
    }

    @Test
    fun addingToAnUnparsableListIsRefusedAndWritesNothing() {
        val thrown = runCatching { runBlocking { source.addWord("zazen", 150) } }.exceptionOrNull()
        assertThat(thrown).isNotNull()
        verify(exactly = 0) { editor.putString("custom_words_en", any()) }
    }

    @Test
    fun editingOrDeletingInAnUnparsableListIsRefused() {
        assertThat(runCatching { runBlocking { source.deleteWord("zazen") } }.exceptionOrNull()).isNotNull()
        assertThat(runCatching { runBlocking { source.updateWord("a", "b", 150) } }.exceptionOrNull()).isNotNull()
        assertThat(runCatching { runBlocking { source.raiseLegacyFrequencies(listOf("a")) } }.exceptionOrNull())
            .isNotNull()
        verify(exactly = 0) { editor.putString("custom_words_en", any()) }
    }

    @Test
    fun aParsableListStillTakesWrites() {
        every { prefs.getString("custom_words_en", any()) } returns """{"kept":150}"""
        runBlocking { source.addWord("zazen", 150) }
        verify(exactly = 1) { editor.putString("custom_words_en", match { "kept" in it && "zazen" in it }) }
    }
}
