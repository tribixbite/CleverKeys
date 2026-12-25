package tribixbite.cleverkeys

import android.content.Context
import android.util.Log
import kotlinx.coroutines.*
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Lazy-loaded Trie-based emoji keyword index for fast prefix search.
 *
 * Features:
 * - 9,800+ keywords from Discord/Twemoji, Slack, GitHub, Google Noto, CLDR
 * - Prefix matching: "fi" finds "fire", "fireworks", "fish", etc.
 * - Background loading on IO thread, started when the emoji pane opens ([EmojiGridView]), not
 *   at keyboard start: a user who never searches emoji should not pay for it (2026-11-26 memory
 *   analysis, candidate 5)
 * - Compact: the trie is built at load, then flattened into preorder arrays ([Table]); the
 *   map-per-node trie it replaces retained 7.66 MiB once loaded (2026-12-05 memory audit)
 * - [release] drops it (memory trim); the next [prewarm] loads it again
 *
 * Usage:
 *   EmojiKeywordIndex.prewarm(context)  // When the emoji pane opens; idempotent
 *   val results = EmojiKeywordIndex.search("pump")  // Returns ["🎃", ...]
 *
 * Thread-safety: the table is built privately on the IO thread and published through volatile
 * fields; [prewarm] and [release] are synchronized, and a load publishes only if no [release]
 * came after it started.
 *
 * @since v1.2.6
 */
object EmojiKeywordIndex {
    private const val TAG = "EmojiKeywordIndex"
    private const val ASSET_FILE = "emoji_keywords.tsv"

    @Volatile private var table: Table? = null
    @Volatile private var loadJob: Job? = null
    @Volatile private var isLoaded = false

    /** Bumped by [release] and [cancel]; a load started under an older value must not publish. */
    private var generation = 0

    /**
     * Build-time trie node: children in insertion order, emojis in file order. Lives only while
     * a load runs; [Table.flatten] turns the finished trie into arrays.
     */
    private class BuildNode(val char: Char) {
        val children = ArrayList<BuildNode>(2)
        val emojis = ArrayList<String>(0)

        fun child(c: Char): BuildNode {
            for (child in children) if (child.char == c) return child
            return BuildNode(c).also { children.add(it) }
        }
    }

    /**
     * The trie in preorder. Node 0 is the root; node `i`'s subtree is `i until subtreeEnd[i]`,
     * its first child (if any) is `i + 1` and the sibling after child `c` is `subtreeEnd[c]`.
     * So a DFS visiting children in insertion order is a plain index loop, which is exactly the
     * order the map-per-node trie's search collected emojis in.
     *
     * Node `i`'s emojis are `emojis[emojiStart[i] until emojiStart[i + 1]]`; equal emoji strings
     * share one instance.
     */
    private class Table(
        private val edgeChar: CharArray,
        private val subtreeEnd: IntArray,
        private val emojiStart: IntArray,
        private val emojis: Array<String>,
    ) {
        val nodeCount: Int get() = edgeChar.size

        /** Preorder index of the node [query] leads to, or -1. */
        fun find(query: String): Int {
            var node = 0
            for (c in query) {
                var child = node + 1
                val end = subtreeEnd[node]
                while (child < end && edgeChar[child] != c) child = subtreeEnd[child]
                if (child >= end) return -1
                node = child
            }
            return node
        }

        /**
         * Emojis of [node]'s subtree in preorder into [results] until it holds [cap]: from each
         * node at most `cap - results.size` (counted before the node), as the original did.
         */
        fun collect(node: Int, results: MutableSet<String>, cap: Int) {
            for (i in node until subtreeEnd[node]) {
                if (results.size >= cap) return
                val from = emojiStart[i]
                val take = minOf(emojiStart[i + 1] - from, cap - results.size)
                for (k in from until from + take) results.add(emojis[k])
            }
        }

        fun keywordCount(): Int = (0 until nodeCount).count { emojiStart[it + 1] > emojiStart[it] }

        companion object {
            fun flatten(root: BuildNode): Table {
                // Preorder walk with an explicit stack (keywords can be long; no recursion).
                val order = ArrayList<BuildNode>()
                val stack = ArrayDeque<BuildNode>()
                stack.addLast(root)
                while (stack.isNotEmpty()) {
                    val n = stack.removeLast()
                    order.add(n)
                    for (k in n.children.indices.reversed()) stack.addLast(n.children[k])
                }
                val count = order.size
                val index = HashMap<BuildNode, Int>(count * 2)
                for (i in 0 until count) index[order[i]] = i
                val edgeChar = CharArray(count) { order[it].char }
                val subtreeEnd = IntArray(count)
                // Children come after their parent in preorder: fill from the end.
                for (i in count - 1 downTo 0) {
                    val n = order[i]
                    subtreeEnd[i] = if (n.children.isEmpty()) i + 1 else subtreeEnd[index.getValue(n.children.last())]
                }
                val emojiStart = IntArray(count + 1)
                for (i in 0 until count) emojiStart[i + 1] = emojiStart[i] + order[i].emojis.size
                val shared = HashMap<String, String>()
                val emojis = arrayOfNulls<String>(emojiStart[count])
                var k = 0
                for (n in order) for (e in n.emojis) emojis[k++] = shared.getOrPut(e) { e }
                @Suppress("UNCHECKED_CAST")
                return Table(edgeChar, subtreeEnd, emojiStart, emojis as Array<String>)
            }
        }
    }

    /** Told when a load ends ([addLoadListener]). Copy-on-write: it is read on the loading thread. */
    private val loadListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    /**
     * [listener] runs, on the loading thread, each time a load ends, whether it published an index,
     * failed or was cancelled. The open pane repeats its search then: a pane opens with the word
     * before the cursor already in its search bar, which is before a first load can end.
     */
    fun addLoadListener(listener: () -> Unit) {
        loadListeners.add(listener)
    }

    fun removeLoadListener(listener: () -> Unit) {
        loadListeners.remove(listener)
    }

    /** True while a load runs: a search that finds nothing now may find something after it. */
    fun isLoading(): Boolean = !isLoaded && loadJob?.isActive == true

    /**
     * Start loading the keyword index in background, unless it is loaded or loading.
     * Called when the emoji pane opens, so the data is ready by the time the user types a query
     * into its search bar. Assets are read through the APPLICATION context, so the background
     * load never keeps the caller's (view or service) context alive.
     */
    @Synchronized
    fun prewarm(context: Context) {
        if (isLoaded || loadJob?.isActive == true) return // a cancelled load is not active
        val appContext = context.applicationContext ?: context
        val startedIn = generation

        val job = CoroutineScope(Dispatchers.IO).launch {
            try {
                val start = System.currentTimeMillis()
                val root = BuildNode(Char(0))
                var lineCount = 0

                appContext.assets.open(ASSET_FILE).use { inputStream ->
                    BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
                        reader.forEachLine { line ->
                            // Format: keyword\temoji1,emoji2,emoji3
                            val tabIndex = line.indexOf('\t')
                            if (tabIndex > 0) {
                                val keyword = line.substring(0, tabIndex)
                                val emojis = line.substring(tabIndex + 1)
                                insert(root, keyword, emojis.split(','))
                                lineCount++
                            }
                        }
                    }
                }

                val built = Table.flatten(root)
                if (!publish(built, startedIn)) return@launch
                val elapsed = System.currentTimeMillis() - start
                Log.d(TAG, "Loaded $lineCount keywords (${built.nodeCount} nodes) in ${elapsed}ms")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load emoji keywords", e)
            }
        }
        loadJob = job
        // After the job ended, so isLoading() is already false when a listener asks.
        job.invokeOnCompletion { loadListeners.forEach { it() } }
    }

    /** Publishes [built] unless [release] or [cancel] ran since the load started; true when published. */
    @Synchronized
    private fun publish(built: Table, startedIn: Int): Boolean {
        if (generation != startedIn) return false
        table = built
        isLoaded = true
        return true
    }

    /**
     * Insert a keyword with its associated emojis into the build trie.
     */
    private fun insert(root: BuildNode, keyword: String, emojis: List<String>) {
        var node = root
        for (char in keyword.lowercase()) {
            node = node.child(char)
        }
        node.emojis.addAll(emojis)
    }

    /**
     * Search for emojis matching a keyword prefix.
     * Returns emojis where keyword starts with query (prefix match).
     *
     * @param query The search query (e.g., "pump" finds "pumpkin" → 🎃)
     * @param limit Maximum results to return
     * @return List of matching emoji strings, ordered by relevance
     */
    fun search(query: String, limit: Int = 50): List<String> {
        if (query.isBlank()) return emptyList()

        val index = table
        if (index == null) {
            Log.w(TAG, "Search called before index loaded")
            return emptyList()
        }

        val node = index.find(query.lowercase().trim())
        if (node < 0) return emptyList()

        // Emojis of the prefix node and its descendants (prefix matches), in trie order.
        val results = LinkedHashSet<String>()
        index.collect(node, results, limit * 2)

        return results.take(limit).toList()
    }

    /**
     * Check if the index is ready for searching.
     */
    fun isReady(): Boolean = isLoaded

    /**
     * Wait for loading to complete (for testing or guaranteed availability).
     */
    suspend fun awaitReady() {
        loadJob?.join()
    }

    /**
     * Cancel the in-flight background load, if any.
     *
     * Called from the owner's teardown ([CleverKeysService.onDestroy] via
     * [CleanupHandler.cleanup]) so the prewarm coroutine scope isn't left running
     * past service death. Idempotent and null-safe: a no-op when nothing is loading
     * or the load already completed. Callers of [awaitReady] must tolerate the join
     * completing early via cancellation (the only production consumer, [search], gates
     * on [isReady] and returns empty until the index is populated). See R-6.
     *
     * The load has no suspension point, so it runs on after the cancel: the bumped generation is
     * what stops it from publishing.
     */
    @Synchronized
    fun cancel() {
        generation++
        loadJob?.cancel()
    }

    /**
     * Drops the loaded index and cancels a load in flight, which then publishes nothing
     * (`CleverKeysService.onTrimMemory` at UI_HIDDEN and above, and service teardown). The next
     * [prewarm], when the emoji pane opens again, loads it anew; until that load finishes, the
     * pane's search gets the name-table results, as it does on a first open.
     */
    @Synchronized
    fun release() {
        generation++
        loadJob?.cancel()
        loadJob = null
        table = null
        isLoaded = false
    }

    /**
     * Get stats about the loaded index (for debugging).
     */
    fun getStats(): String {
        val index = table ?: return "Not loaded"
        return "Nodes: ${index.nodeCount}, Keywords: ${index.keywordCount()}"
    }
}
