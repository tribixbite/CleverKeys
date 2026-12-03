package tribixbite.cleverkeys

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/**
 * The SHIPPED emoji keyword table (`assets/emoji_keywords.tsv`, 9,909 rows) through the real
 * [EmojiKeywordIndex] loader (audit 2026-12-02, H15: no test referenced this asset at all).
 *
 * `EmojiKeywordIndexLazyLoadTest` and `EmojiKeywordIndexLifecycleTest` feed the loader a four-line
 * fixture. The loader skips a row it cannot split and logs nothing, so a damaged table (a row
 * without its tab after a merge, a keyword with a trailing space that no query can reach, a row
 * that lost its emojis) ships as an emoji search that quietly finds less.
 *
 * Mock tier: `Log` and a mocked `Context` whose `AssetManager` serves the file from
 * `src/main/assets`. [EmojiKeywordIndex] is a process singleton, reset by reflection around each
 * test as the lazy-load test does.
 */
class EmojiKeywordAssetIntegrityTest {

    private val asset = File("src/main/assets/emoji_keywords.tsv")

    /** The file's rows, read without the loader: keyword to its emojis, in file order. */
    private val rows: List<Pair<String, List<String>>> by lazy {
        asset.readLines(Charsets.UTF_8).map { it.substringBefore('\t') to it.substringAfter('\t', "").split(',') }
    }

    /** Keyword (as the trie stores it, lowercase) to every emoji any of its rows lists, in order. */
    private val expected: Map<String, List<String>> by lazy {
        val merged = LinkedHashMap<String, MutableList<String>>()
        for ((keyword, emojis) in rows) merged.getOrPut(keyword.lowercase()) { mutableListOf() }.addAll(emojis)
        merged.mapValues { it.value.distinct() }
    }

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        resetIndex()

        val assets = mockk<AssetManager>()
        every { assets.open(any()) } answers { FileInputStream(File("src/main/assets", firstArg<String>())) }
        val context = mockk<Context>()
        every { context.applicationContext } returns context
        every { context.assets } returns assets

        EmojiKeywordIndex.prewarm(context)
        runBlocking { withTimeout(30_000) { EmojiKeywordIndex.awaitReady() } }
    }

    @After
    fun tearDown() {
        resetIndex()
        unmockkAll()
    }

    @Test
    fun theShippedTableLoads() {
        assertWithMessage("the index is ready after loading the shipped asset").that(EmojiKeywordIndex.isReady()).isTrue()
        // The class doc promises "9,800+ keywords"; a truncated asset still loads without error.
        assertWithMessage("rows in ${asset.name}").that(rows.size).isAtLeast(9_800)
    }

    @Test
    fun everyRowIsOneTheLoaderCanRead() {
        val malformed = asset.readLines(Charsets.UTF_8).withIndex().filter { (_, line) ->
            val parts = line.split('\t')
            parts.size != 2 ||
                parts[0].isBlank() ||
                // search() trims and lowercases the QUERY, insert() does neither to the keyword's
                // edges: a keyword with a space at either end is stored where no query arrives.
                parts[0] != parts[0].trim() ||
                parts[1].split(',').any { it.isEmpty() || it != it.trim() }
        }.map { (index, line) -> "line ${index + 1}: '$line'" }
        // The loader drops a row without a tab silently (`if (tabIndex > 0)`).
        assertWithMessage("rows that are not keyword<TAB>emoji[,emoji…]").that(malformed.take(10)).isEmpty()
    }

    @Test
    fun theLoaderKeepsEveryKeywordOfTheFile() {
        // getStats() counts trie nodes that hold emojis: one per distinct lowercase keyword.
        val keywordsLoaded = Regex("""Keywords: (\d+)""").find(EmojiKeywordIndex.getStats())?.groupValues?.get(1)?.toInt()
        assertWithMessage("keywords the loaded index holds against distinct keywords in the file")
            .that(keywordsLoaded).isEqualTo(expected.size)
    }

    @Test
    fun searchingAnyKeywordReturnsItsOwnEmojisFirst() {
        // Typing a whole keyword must show that keyword's emojis before those of longer keywords
        // sharing the prefix (`fire` before `fire engine`), and must show all of them: the widest
        // keyword lists 53, inside the limit used here.
        val wrong = ArrayList<String>()
        for ((keyword, emojis) in expected) {
            val found = EmojiKeywordIndex.search(keyword, limit = 100)
            if (found.take(emojis.size) != emojis) {
                wrong += "'$keyword': file lists $emojis, search starts with ${found.take(emojis.size)}"
                if (wrong.size == 5) break
            }
        }
        assertWithMessage("keywords whose own emojis are not the head of their search result").that(wrong).isEmpty()
        assertThat(expected.values.maxOf { it.size }).isAtMost(100)
    }

    @Test
    fun everydaySearchesFindTheEmojiPeopleMean() {
        val everyday = mapOf(
            "fire" to "🔥",
            "pump" to "🎃", // prefix of `pumpkin`
            "cat" to "🐱",
            "thumbs" to "👍",
            "smile" to "😀",
            "Fire Engine" to "🚒", // queries are case-insensitive and may hold a space
        )
        for ((query, emoji) in everyday) {
            assertWithMessage("search(\"$query\")").that(EmojiKeywordIndex.search(query)).contains(emoji)
        }
        assertWithMessage("a query no keyword starts with").that(EmojiKeywordIndex.search("zzqx")).isEmpty()
    }

    /** Back to a never-loaded process: no trie, not loaded, no job. */
    private fun resetIndex() {
        (field("loadJob").get(EmojiKeywordIndex) as Job?)?.let { runBlocking { it.join() } }
        field("rootNode").set(EmojiKeywordIndex, null)
        field("isLoaded").set(EmojiKeywordIndex, false)
        field("loadJob").set(EmojiKeywordIndex, null)
    }

    private fun field(name: String) = EmojiKeywordIndex::class.java.getDeclaredField(name).apply { isAccessible = true }
}
