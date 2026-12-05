package tribixbite.cleverkeys

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The emoji keyword index's retained size, and its search results against the original
 * map-per-node trie (2026-12-05 memory audit).
 *
 * Once the emoji pane has opened, [EmojiKeywordIndex] stays loaded for the life of the process.
 * Its original form, one `LinkedHashMap` and one `ArrayList` per trie node (36,253 nodes from a
 * 324 KB TSV), retained 7.66 MiB on the Saga (docs/audit/2026-11-26-memory-analysis.md,
 * candidate 5). The same trie flattened into preorder arrays answers the same searches from a few
 * hundred KiB.
 *
 *  - [theLoadedIndexRetainsUnderTwoAndAHalfMiB]: measured on this JVM after GC; the map-per-node
 *    trie retains several times the bound here as it does on ART.
 *  - [everySearchEqualsTheOriginalTrie]: [OriginalTrie] below is the pre-change implementation,
 *    kept verbatim as the oracle. Every prefix of every shipped keyword, at both limits the app
 *    uses, must return the same emojis in the same order.
 *
 * Mock tier (`Log`, a mocked `Context`/`AssetManager` that serves the real asset).
 */
class EmojiKeywordIndexMemoryTest {

    private val asset = File("src/main/assets/emoji_keywords.tsv")
    private lateinit var context: Context

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        resetIndex()
        val assets = mockk<AssetManager>()
        every { assets.open(any()) } answers { asset.inputStream() }
        context = mockk()
        every { context.applicationContext } returns context
        every { context.assets } returns assets
    }

    @After
    fun tearDown() {
        resetIndex()
        unmockkAll()
    }

    @Test
    fun theLoadedIndexRetainsUnderTwoAndAHalfMiB() {
        val before = usedAfterGc()
        EmojiKeywordIndex.prewarm(context)
        runBlocking { withTimeout(30_000) { EmojiKeywordIndex.awaitReady() } }
        assertWithMessage("loaded").that(EmojiKeywordIndex.isReady()).isTrue()
        val retained = usedAfterGc() - before
        assertWithMessage("retained by the loaded index: ${"%.2f".format(retained / 1048576.0)} MiB")
            .that(retained).isLessThan(5L * 1024 * 1024 / 2)
        // Still answering after the measurement, so the index was not collected early.
        assertWithMessage("search after the measurement").that(EmojiKeywordIndex.search("fire")).isNotEmpty()
    }

    @Test
    fun everySearchEqualsTheOriginalTrie() {
        val oracle = OriginalTrie()
        asset.forEachLine { line ->
            val tab = line.indexOf('\t')
            if (tab > 0) oracle.insert(line.substring(0, tab), line.substring(tab + 1).split(','))
        }
        EmojiKeywordIndex.prewarm(context)
        runBlocking { withTimeout(30_000) { EmojiKeywordIndex.awaitReady() } }

        val queries = LinkedHashSet<String>()
        asset.forEachLine { line ->
            val tab = line.indexOf('\t')
            if (tab > 0) {
                val keyword = line.substring(0, tab)
                for (end in 1..keyword.length) queries.add(keyword.substring(0, end))
            }
        }
        // Case and surrounding blanks are normalised; blank and unknown queries find nothing.
        queries.addAll(listOf("FIRE", "  Pump ", "zzzzq", "", "   ", "é"))
        var compared = 0
        for (q in queries) {
            for (limit in intArrayOf(60, 50, 1)) {
                assertWithMessage("search(\"$q\", $limit)")
                    .that(EmojiKeywordIndex.search(q, limit))
                    .isEqualTo(oracle.search(q, limit))
                compared++
            }
        }
        assertWithMessage("queries compared").that(compared).isGreaterThan(30_000)
    }

    /** The pre-2026-12-05 index, verbatim apart from being an instance: the oracle. */
    private class OriginalTrie {
        private class TrieNode {
            val children = mutableMapOf<Char, TrieNode>()
            val emojis = mutableListOf<String>()
        }

        private val root = TrieNode()

        fun insert(keyword: String, emojis: List<String>) {
            var node = root
            for (char in keyword.lowercase()) {
                node = node.children.getOrPut(char) { TrieNode() }
            }
            node.emojis.addAll(emojis)
        }

        fun search(query: String, limit: Int = 50): List<String> {
            if (query.isBlank()) return emptyList()
            val normalizedQuery = query.lowercase().trim()
            val results = mutableSetOf<String>()
            var node: TrieNode = root
            for (char in normalizedQuery) {
                val child = node.children[char] ?: return emptyList()
                node = child
            }
            collectEmojis(node, results, limit * 2)
            return results.take(limit).toList()
        }

        private fun collectEmojis(node: TrieNode, results: MutableSet<String>, limit: Int) {
            if (results.size >= limit) return
            results.addAll(node.emojis.take(limit - results.size))
            for (child in node.children.values) {
                if (results.size >= limit) break
                collectEmojis(child, results, limit)
            }
        }
    }

    private fun usedAfterGc(): Long {
        val rt = Runtime.getRuntime()
        repeat(4) {
            System.gc()
            Thread.sleep(60)
        }
        return rt.totalMemory() - rt.freeMemory()
    }

    /** Back to a never-loaded process: no table, not loaded, no load in flight. */
    private fun resetIndex() = EmojiKeywordIndex.release()
}
