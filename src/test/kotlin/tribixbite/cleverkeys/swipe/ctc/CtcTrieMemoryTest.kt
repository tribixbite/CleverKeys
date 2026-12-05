package tribixbite.cleverkeys.swipe.ctc

import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Memory cost of the CTC lexicon trie's child storage (2026-12-05 memory audit, Saga heap dump:
 * the English trie is 17.4 MiB of the keyboard's ~51 MiB live Java heap, the largest single owner).
 *
 * A node used to carry two parallel arrays for its children: a `CharArray` of edge characters and
 * an `Array<CtcTrieNode?>`. Both were allocated for every node with at least one child, although
 * 127,695 of the English trie's 230,445 nodes have exactly ONE child, and the edge character is
 * already the child's own [CtcTrieNode.incomingChar]. Measured on ART that is ~5.5 MiB of the
 * 17 MiB (English) spent on child bookkeeping a single-child node does not need.
 *
 * The contract pinned here: building the shipped English lexicon allocates little beyond the
 * nodes themselves. It is measured on the JVM running the test (HotSpot's per-thread allocation
 * counter), as a ratio to the size of a bare node on the same JVM, so the bound does not depend on
 * object-layout details that differ between HotSpot and ART:
 *  - parallel arrays for every internal node: ~1.62 x the bare nodes;
 *  - no edge-character array and a sole child held directly: ~1.09 x.
 *
 * Beam behaviour (child order, lookup, word reconstruction) is pinned by [CtcModuleTest],
 * `CtcParityTest` and the replay tests; the representation change must leave them untouched.
 */
class CtcTrieMemoryTest {

    private val asset = File("src/main/assets/dictionaries/en_enhanced.json")
    private val alphabet = CharArray(26) { 'a' + it }

    @Test
    fun theEnglishTrieAllocatesLittleBeyondItsNodes() {
        val mx = AllocationCounter.forCurrentThread()
        assumeTrue("per-thread allocation counting is unavailable on this JVM", mx != null)

        // Inputs are built BEFORE the measured section, so only the trie's own allocations count.
        val words = LinkedHashMap<String, Double>()
        asset.inputStream().use { CtcEnLexiconJson.readPairs(it) }.forEach { (w, f) -> words[w] = f }

        // Size of one bare node on this JVM (no children), averaged over many.
        val sample = 20_000
        val keep = arrayOfNulls<CtcTrieNode>(sample)
        val before = mx!!.allocatedBytes()
        for (i in 0 until sample) keep[i] = CtcTrieNode(i, 0, 'a', 1, null)
        val nodeBytes = (mx!!.allocatedBytes() - before).toDouble() / sample

        val start = mx!!.allocatedBytes()
        val trie = CtcLexiconTrie.loadFromFrequencyMap(alphabet, words)
        val trieBytes = (mx!!.allocatedBytes() - start).toDouble()

        val ratio = trieBytes / trie.nodeCount / nodeBytes
        assertWithMessage(
            "English trie: ${trie.nodeCount} nodes, ${"%.1f".format(trieBytes / 1048576)} MiB " +
                "allocated, ${"%.0f".format(nodeBytes)} B per bare node, ratio ${"%.3f".format(ratio)}; " +
                "child bookkeeping must stay a small share of the trie"
        ).that(ratio).isAtMost(1.30)
        // Keep both alive to the end so neither allocation is optimised away.
        assertWithMessage("sample kept").that(keep[sample - 1]).isNotNull()
    }

    /**
     * HotSpot's per-thread allocation counter (`com.sun.management.ThreadMXBean`), reached by
     * reflection: unit tests compile against android.jar, which has no `java.lang.management`.
     */
    private class AllocationCounter(private val bean: Any, private val read: java.lang.reflect.Method, private val tid: Long) {
        fun allocatedBytes(): Long = read.invoke(bean, tid) as Long

        companion object {
            fun forCurrentThread(): AllocationCounter? = runCatching {
                val bean = Class.forName("java.lang.management.ManagementFactory")
                    .getMethod("getThreadMXBean").invoke(null)
                val api = Class.forName("com.sun.management.ThreadMXBean")
                if (!api.isInstance(bean)) return null
                if (api.getMethod("isThreadAllocatedMemorySupported").invoke(bean) != true) return null
                api.getMethod("setThreadAllocatedMemoryEnabled", Boolean::class.javaPrimitiveType).invoke(bean, true)
                AllocationCounter(bean, api.getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType),
                    Thread.currentThread().id)
            }.getOrNull()
        }
    }

    @Test
    fun childLookupOrderAndCountSurviveEveryRepresentation() {
        // A node goes leaf -> one child -> several children -> grown array; every step must keep
        // insertion order, by-character lookup and the count.
        val trie = CtcLexiconTrie(alphabet)
        val order = "qwertyuiopasdfghjklzxcvbnm"
        for ((i, ch) in order.withIndex()) {
            trie.insert("a$ch", (i + 1).toDouble())
            val a = trie.root.childAt(0)
            assertWithMessage("count after ${i + 1} children").that(a.childCount).isEqualTo(i + 1)
            assertWithMessage("order after ${i + 1} children")
                .that((0 until a.childCount).map { a.childAt(it).incomingChar })
                .isEqualTo(order.take(i + 1).toList())
            for (seen in order.take(i + 1)) {
                assertWithMessage("lookup of '$seen' after ${i + 1} children")
                    .that(a.childFor(seen)?.word()).isEqualTo("a$seen")
            }
            val absent = order.drop(i + 1).firstOrNull()
            if (absent != null) {
                assertWithMessage("absent '$absent' after ${i + 1} children")
                    .that(a.childFor(absent)).isNull()
            }
        }
        val leaf = trie.root.childAt(0).childAt(0)
        assertWithMessage("a leaf has no children").that(leaf.childCount).isEqualTo(0)
        assertWithMessage("a leaf finds nothing").that(leaf.childFor('a')).isNull()
    }
}
