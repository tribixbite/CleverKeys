package tribixbite.cleverkeys

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.langpack.LanguagePackManager
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException

/**
 * Dictionary Manager's out-of-memory retry (field OOM 2026-11-18; test-coverage audit 2026-12-09,
 * row 26): [MainDictionarySource] retries a load that ran out of memory once, and a second
 * failure reaches the word list as a [DictionaryLoadException] carrying the "out of memory"
 * string instead of an empty "No words found" list. Nothing is cached by a failed attempt, and
 * the one-language-at-a-time turn is released, so reopening the tab loads.
 *
 * Mock tier, the [MainDictionarySourceSpellingTest] fixture: the real source over a German JSON
 * list (the bundled fallback path); the asset read is where the allocation fails.
 */
class MainDictionarySourceMemoryRetryTest {

    private val prefs = MockSharedPreferences()
    private val context = mockk<Context>(relaxed = true)
    private val germanJson = """{"haus": 250, "straße": 240, "gross": 150}"""

    /** How many reads of the list still run out of memory. */
    private var failingReads = 0
    private var reads = 0

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        mockkStatic(DirectBootAwarePreferences::class)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns prefs
        mockkObject(LanguagePackManager.Companion)
        every { LanguagePackManager.getInstance(any()) } throws IllegalStateException("no packs in this test")
        val assets = mockk<AssetManager>()
        every { assets.open(any()) } answers {
            val name = firstArg<String>()
            if (name != "dictionaries/de_enhanced.json") throw FileNotFoundException(name)
            reads++
            if (failingReads > 0) {
                failingReads--
                throw OutOfMemoryError("test: Failed to allocate the word list")
            }
            ByteArrayInputStream(germanJson.toByteArray())
        }
        every { context.assets } returns assets
        every { context.getString(R.string.dict_error_out_of_memory) } returns "Not enough memory to load this dictionary"
        MainDictionarySource.invalidateCache()
    }

    @After
    fun teardown() {
        MainDictionarySource.invalidateCache()
        unmockkAll()
    }

    private fun source() = MainDictionarySource(context, DisabledDictionarySource(prefs, "de"), "de")

    @Test
    fun oneOutOfMemoryIsRetriedAndTheListLoads() = runBlocking<Unit> {
        failingReads = 1

        val words = source().getAllWords()

        assertWithMessage("the retry read the list again").that(reads).isEqualTo(2)
        assertThat(words.map { it.word }).containsExactly("haus", "straße", "gross")
    }

    @Test
    fun aSecondOutOfMemoryIsTheListsLoadingErrorNotAnEmptyList() {
        failingReads = 2

        val error = assertThrows(DictionaryLoadException::class.java) {
            runBlocking { source().getAllWords() }
        }

        assertThat(error).hasMessageThat().isEqualTo("Not enough memory to load this dictionary")
        assertThat(error).hasCauseThat().isInstanceOf(OutOfMemoryError::class.java)
        assertWithMessage("retried exactly once").that(reads).isEqualTo(2)
    }

    /** The failed load cached nothing and released its turn: opening the tab again loads the list. */
    @Test
    fun afterTheErrorReopeningTheTabLoads() = runBlocking<Unit> {
        failingReads = 2
        runCatching { source().getAllWords() }

        val words = withTimeout(10_000) { source().getAllWords() }

        assertThat(words.map { it.word }).containsExactly("haus", "straße", "gross")
        assertThat(reads).isEqualTo(3)
    }
}
