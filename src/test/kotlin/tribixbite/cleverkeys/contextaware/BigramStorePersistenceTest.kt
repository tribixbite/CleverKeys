package tribixbite.cleverkeys.contextaware

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tribixbite.cleverkeys.persist.InMemoryLearnedStorage
import tribixbite.cleverkeys.persist.LearnedDataStorage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Pure-JVM persistence tests for the language-keyed singleton [BigramStore]
 * (audit 2026-08-06 §1: the P0 "learns in RAM, forgets on restart" fix).
 *
 * Uses [InMemoryLearnedStorage]; constructing a NEW store over the same storage
 * simulates process death + restart.
 */
class BigramStorePersistenceTest {

    private val scheduler = ScheduledThreadPoolExecutor(1)

    // Long debounce by default so tests control flushing explicitly.
    private fun newStore(
        storage: InMemoryLearnedStorage,
        debounceMs: Long = 60_000,
        maxDelayMs: Long = 120_000
    ) = BigramStore(storage, debounceMs, maxDelayMs, scheduler)

    @After
    fun tearDown() {
        scheduler.shutdownNow()
        scheduler.awaitTermination(2, TimeUnit.SECONDS)
    }

    private fun waitUntil(timeoutMs: Long = 3000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue("condition not met within ${timeoutMs}ms", condition())
    }

    // ---------------------------------------------------------------- round-trip

    @Test
    fun `record then flush survives process restart`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)

        repeat(3) { store.recordBigram("en", "i", "want") }
        repeat(2) { store.recordBigram("en", "want", "to") }
        store.recordBigram("en", "want", "food")
        store.flush()

        // "Process restart": fresh store over the same storage
        val revived = newStore(storage)
        assertEquals(3, revived.getTotalBigramCount("en"))
        assertEquals(store.getProbability("en", "i", "want"), revived.getProbability("en", "i", "want"), 1e-6f)
        assertEquals(store.getProbability("en", "want", "to"), revived.getProbability("en", "want", "to"), 1e-6f)

        val predictions = revived.getPredictions("en", "want", minProbability = 0f)
        assertEquals("to", predictions.first().word2) // freq 2 beats freq 1
        assertEquals(2, predictions.first().frequency)
    }

    @Test
    fun `unflushed records are LOST on process death - the P0 bug scenario`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage) // debounce far in the future, never fires

        repeat(5) { store.recordBigram("en", "hello", "world") }
        assertTrue(store.isDirty())

        // No flush → process dies → restart sees nothing. This is exactly why the
        // lifecycle flush sites exist.
        val revived = newStore(storage)
        assertEquals(0, revived.getTotalBigramCount("en"))
    }

    @Test
    fun `debounced write-back persists without explicit flush`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage, debounceMs = 60, maxDelayMs = 2000)

        repeat(4) { store.recordBigram("en", "good", "morning") }
        waitUntil { !store.isDirty() && storage.getString("bigrams_json_en") != null }

        val revived = newStore(storage)
        assertEquals(4, revived.getAllBigrams("en", "good").first().frequency)
    }

    // ------------------------------------------------------------ debounce coalescing

    @Test
    fun `many records coalesce into a bounded number of storage writes`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage, debounceMs = 80, maxDelayMs = 5000)

        // 50 rapid records — a per-keystroke saver would issue ~50 writes
        repeat(50) { i ->
            store.recordBigram("en", "w$i", "next")
        }
        // Wait for the completed write (isDirty clears before the write lands)
        waitUntil { storage.getString("bigrams_json_en")?.contains("w49") == true }

        assertTrue(
            "expected coalesced writes (got ${storage.putCount.get()})",
            storage.putCount.get() <= 2
        )
    }

    // ---------------------------------------------------------------- language keying

    @Test
    fun `languages are isolated - en records invisible to fr`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)

        repeat(2) { store.recordBigram("en", "the", "cat") }
        repeat(2) { store.recordBigram("fr", "le", "chat") }
        store.flush()

        assertEquals(0f, store.getProbability("fr", "the", "cat"))
        assertEquals(0f, store.getProbability("en", "le", "chat"))
        assertTrue(store.getPredictions("fr", "the", minProbability = 0f).isEmpty())
        assertEquals(1, store.getTotalBigramCount("en"))
        assertEquals(1, store.getTotalBigramCount("fr"))

        // Isolation survives restart via per-language keys
        val revived = newStore(storage)
        assertEquals("cat", revived.getPredictions("en", "the", minProbability = 0f).first().word2)
        assertEquals("chat", revived.getPredictions("fr", "le", minProbability = 0f).first().word2)
        assertTrue(storage.keys().contains("bigrams_json_en"))
        assertTrue(storage.keys().contains("bigrams_json_fr"))
        assertEquals(setOf("en", "fr"), revived.getKnownLanguages())
    }

    @Test
    fun `blank language normalizes to en`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)
        store.recordBigram("", "a", "b")
        store.recordBigram("EN ", "a", "b")
        assertEquals(2, store.getAllBigrams("en", "a").first().frequency)
    }

    // ---------------------------------------------------------------- legacy migration

    @Test
    fun `legacy un-keyed blob migrates into first-loaded language and is deleted`() {
        val storage = InMemoryLearnedStorage()
        storage.seed(
            "bigrams_json",
            """[{"word1":"i","word2":"am","frequency":7,"probability":1.0}]"""
        )

        val store = newStore(storage)
        // First language to load (the primary in production) receives the legacy data
        assertEquals(7, store.getAllBigrams("en", "i").first().frequency)
        assertNull("legacy blob must be deleted after migration", storage.getString("bigrams_json"))

        // Migration itself marks dirty so the data survives even with no new records
        store.flush()
        val revived = newStore(storage)
        assertEquals(7, revived.getAllBigrams("en", "i").first().frequency)

        // A second language does NOT re-import the (deleted) legacy data
        assertEquals(0, revived.getTotalBigramCount("fr"))
    }

    /**
     * Final pre-tag audit (2026-11-28, low): the migration removed the legacy key at once but left
     * the new key to the debounced write (5–30 s later). A process that died in that window (the
     * keyboard killed right after its first start on 2.0) lost the user's 1.5 bigrams for good.
     * The new key must be on storage before the legacy one goes, with no flush in between.
     */
    @Test
    fun `legacy migration survives a process death before the debounced write`() {
        val storage = InMemoryLearnedStorage()
        storage.seed(
            "bigrams_json",
            """[{"word1":"i","word2":"am","frequency":7,"probability":1.0}]"""
        )

        val store = newStore(storage) // debounce far in the future, never fires
        assertEquals(7, store.getAllBigrams("en", "i").first().frequency)
        assertNull("legacy blob is removed after migration", storage.getString("bigrams_json"))

        // Process death: no flush. A fresh store over the same storage still has the pair.
        val revived = newStore(storage)
        assertEquals(
            "the migrated pair must already be on storage under the new key",
            7, revived.getAllBigrams("en", "i").firstOrNull()?.frequency ?: 0
        )
    }

    // ---------------------------------------------------------------- corruption fallback

    @Test
    fun `corrupted persisted JSON falls back to empty store`() {
        val storage = InMemoryLearnedStorage()
        storage.seed("bigrams_json_en", "{not valid json][")

        val store = newStore(storage)
        assertEquals(0, store.getTotalBigramCount("en"))
        // Still usable for new learning afterwards
        store.recordBigram("en", "a", "b")
        assertEquals(1, store.getTotalBigramCount("en"))
    }

    // ---------------------------------------------------------------- clear semantics

    @Test
    fun `clear removes one language RAM and storage, others untouched`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)
        store.recordBigram("en", "a", "b")
        store.recordBigram("fr", "c", "d")
        store.flush()

        store.clear("en")
        assertEquals(0, store.getTotalBigramCount("en"))
        assertNull(storage.getString("bigrams_json_en"))
        assertEquals(1, store.getTotalBigramCount("fr"))

        val revived = newStore(storage)
        assertEquals(0, revived.getTotalBigramCount("en"))
        assertEquals(1, revived.getTotalBigramCount("fr"))
    }

    @Test
    fun `clearAll wipes every language and persisted key`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)
        store.recordBigram("en", "a", "b")
        store.recordBigram("fr", "c", "d")
        store.flush()

        store.clearAll()
        assertEquals(0, store.getTotalBigramCount("en"))
        assertEquals(0, store.getTotalBigramCount("fr"))
        assertTrue(storage.keys().none { it.startsWith("bigrams_json") })
    }

    // ---------------------------------------------------------------- removeBigram (learned-data manager)

    @Test
    fun `removeBigram deletes entry, rescales siblings, and persists`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)
        repeat(3) { store.recordBigram("en", "want", "to") }
        repeat(1) { store.recordBigram("en", "want", "food") }

        assertTrue(store.removeBigram("en", "want", "food"))
        assertFalse(store.removeBigram("en", "want", "food")) // already gone

        val remaining = store.getAllBigrams("en", "want")
        assertEquals(1, remaining.size)
        assertEquals("to", remaining.first().word2)
        // 3 of 3 remaining occurrences → probability rescales to 1.0
        assertEquals(1.0f, remaining.first().probability, 1e-6f)

        store.flush()
        val revived = newStore(storage)
        assertEquals(1, revived.getAllBigrams("en", "want").size)
    }

    // ---------------------------------------------------------------- import/export

    @Test
    fun `export import round-trip via direct merge`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)
        repeat(5) { store.recordBigram("en", "i", "am") }
        repeat(2) { store.recordBigram("en", "i", "was") }
        val exported = store.exportToJson("en")

        val storage2 = InMemoryLearnedStorage()
        val imported = newStore(storage2)
        imported.importFromJson("en", exported)

        assertEquals(5, imported.getAllBigrams("en", "i").first { it.word2 == "am" }.frequency)
        assertEquals(2, imported.getAllBigrams("en", "i").first { it.word2 == "was" }.frequency)
        // Import recomputes true conditional probabilities from merged totals
        // (recordBigram leaves sibling probabilities stale, so compare against the
        // exact conditional, not the live store's value): P(am|i) = 5/7.
        assertEquals(5f / 7f, imported.getProbability("en", "i", "am"), 1e-6f)

        // Import persists immediately (user-initiated action)
        val revived = newStore(storage2)
        assertEquals(5, revived.getAllBigrams("en", "i").first { it.word2 == "am" }.frequency)
    }

    /**
     * Saga r32 (2026-11-29): Export Full Backup then Import Full Backup of the same file doubled
     * every learned pair (`moved → to` 22 → 44), because the import ADDED the backup's counts to
     * the store's. Backup merge imports are import-wins (CHANGELOG 2.0.0): a pair the backup
     * carries takes the backup's count; a pair only the device knows stays as it is.
     */
    @Test
    fun `import wins - a pair in the backup takes the backup's count, a local-only pair stays`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)
        repeat(2) { store.recordBigram("en", "i", "am") }
        store.recordBigram("en", "i", "was")

        store.importFromJson(
            "en",
            """[{"word1":"i","word2":"am","frequency":3,"probability":1.0}]"""
        )
        val byWord2 = store.getAllBigrams("en", "i").associate { it.word2 to it.frequency }
        assertEquals(mapOf("am" to 3, "was" to 1), byWord2)
        // The context total follows: P(am|i) = 3 / (3 + 1).
        assertEquals(0.75f, store.getProbability("en", "i", "am"), 1e-6f)
        assertEquals(0.25f, store.getProbability("en", "i", "was"), 1e-6f)
    }

    @Test
    fun `importing a backup of the same store is idempotent`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)
        repeat(22) { store.recordBigram("en", "moved", "to") }
        repeat(3) { store.recordBigram("en", "moved", "on") }
        repeat(5) { store.recordBigram("en", "i", "am") }
        val backup = store.exportToJson("en")

        store.importFromJson("en", backup)
        store.importFromJson("en", backup)

        val moved = store.getAllBigrams("en", "moved").associate { it.word2 to it.frequency }
        assertEquals(mapOf("to" to 22, "on" to 3), moved)
        assertEquals(5, store.getAllBigrams("en", "i").single().frequency)
        assertEquals(22f / 25f, store.getProbability("en", "moved", "to"), 1e-6f)
        // And it is what a restart reads back.
        val revived = newStore(storage)
        assertEquals(22, revived.getAllBigrams("en", "moved").first { it.word2 == "to" }.frequency)
    }

    /**
     * Review 2026-11-14 (Stores, low): a backup carrying huge per-entry frequencies used to
     * overflow the Int context total (two entries of Int.MAX_VALUE summed to -2), so every
     * conditional probability of that context came out negative or zero. Frequencies are capped
     * per entry and totals saturate, so the imported context keeps sane probabilities.
     */
    @Test
    fun `huge imported frequencies never overflow the context total`() {
        val store = newStore(InMemoryLearnedStorage())
        store.recordBigram("en", "i", "am")
        val max = Int.MAX_VALUE
        store.importFromJson(
            "en",
            """[{"word1":"i","word2":"am","frequency":$max},{"word1":"i","word2":"was","frequency":$max}]"""
        )
        val entries = store.getAllBigrams("en", "i")
        assertEquals(2, entries.size)
        for (e in entries) {
            assertTrue("frequency of ${e.word2} must stay positive: ${e.frequency}", e.frequency > 0)
            val p = store.getProbability("en", "i", e.word2)
            assertTrue("P(${e.word2}|i) must be in (0, 1]: $p", p > 0f && p <= 1f)
        }
        // Both pairs were imported at the same capped size, so they are equally likely.
        assertEquals(store.getProbability("en", "i", "am"), store.getProbability("en", "i", "was"), 0.01f)
    }

    /**
     * Follow-up review 2026-11-15: the import saturates, but LOADING summed the context total with
     * a plain `+`, so a store an older import already filled with huge frequencies re-wrapped the
     * total negative on every start.
     */
    @Test
    fun `huge stored frequencies never overflow the context total on load`() {
        val storage = InMemoryLearnedStorage()
        val max = Int.MAX_VALUE
        storage.seed(
            "bigrams_json_en",
            """[{"word1":"i","word2":"am","frequency":$max,"probability":0.5},
                {"word1":"i","word2":"was","frequency":$max,"probability":0.5}]"""
        )
        val store = newStore(storage)
        // Probabilities are stored; the loaded total is what the next observation divides by.
        store.recordBigram("en", "i", "am")
        for (w in listOf("am", "was")) {
            val p = store.getProbability("en", "i", w)
            assertTrue("P($w|i) must be in (0, 1]: $p", p > 0f && p <= 1f)
        }
    }

    @Test
    fun `invalid import JSON is ignored`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)
        store.recordBigram("en", "a", "b")
        store.importFromJson("en", "not json at all")
        assertEquals(1, store.getTotalBigramCount("en"))
    }

    // ---------------------------------------------------------------- stats

    @Test
    fun `statistics are per-language`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)
        store.recordBigram("en", "a", "b")
        store.recordBigram("en", "a", "c")
        store.recordBigram("fr", "x", "y")

        val en = store.getStatistics("en")
        assertEquals(2, en.totalBigrams)
        assertEquals(1, en.uniqueContextWords)
        assertEquals("a" to 2, en.topContextWords.first())

        val fr = store.getStatistics("fr")
        assertEquals(1, fr.totalBigrams)
    }

    // ------------------------------------------------- backup import (M2, 2026-10-20)

    /**
     * A malformed entry in the middle of a backup section must cost only that entry. Before
     * 2026-10-20 the first throw aborted the loop mid-merge: entries before it stayed in
     * memory with stale probabilities, entries after it were lost, nothing was persisted,
     * and the caller still counted the whole section as restored.
     */
    @Test
    fun `import skips a malformed entry and still applies and persists the valid ones`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)
        val payload = """
            [
              {"word1":"i","word2":"want","frequency":3,"probability":1.0},
              42,
              {"word1":"no","frequency":1,"probability":1.0},
              {"word1":"see","word2":"you","frequency":"many","probability":1.0},
              {"word1":"see","word2":"you","frequency":2,"probability":1.0}
            ]
        """.trimIndent()

        // The return value is what the backup restore reports as restored: valid entries only.
        assertEquals(2, store.importFromJson("en", payload))

        assertEquals(2, store.getTotalBigramCount("en"))
        assertEquals(1.0f, store.getProbability("en", "i", "want"), 1e-6f)
        assertEquals(1.0f, store.getProbability("en", "see", "you"), 1e-6f)
        // Persisted by the import's own checkpoint, without an explicit flush.
        assertEquals(2, newStore(storage).getTotalBigramCount("en"))
    }

    // ------------------------------------------------- concurrent first touch

    /**
     * The lazy per-language table must be built exactly ONCE even when several
     * threads touch a brand-new language simultaneously.
     *
     * Guards the double-checked replacement for `ConcurrentHashMap#computeIfAbsent`
     * (written while `minSdk` was 21, when the API-24 default method was illegal;
     * retained since ARC-113 raised the floor to 24): Kotlin's `getOrPut` is
     * the tempting one-liner and is a get-then-`put`, so a second builder
     * REPLACES the table a first thread is already recording into and those
     * records vanish from the store.
     */
    @Test
    fun `concurrent first touch of a new language loses no records`() {
        val storage = InMemoryLearnedStorage()
        val store = newStore(storage)
        val threads = 4
        val perThread = 15 // < MAX_BIGRAMS_PER_WORD (20), so nothing is capped away
        val rounds = 10    // 10 never-seen languages ⇒ 10 independent first-touch races
        val barrier = CyclicBarrier(threads)

        val workers = (0 until threads).map { t ->
            thread {
                for (r in 0 until rounds) {
                    barrier.await() // all threads enter language "l$r" together
                    repeat(perThread) { i -> store.recordBigram("l$r", "w$t", "x$i") }
                }
            }
        }
        workers.forEach { it.join(30_000) }

        for (r in 0 until rounds) {
            assertEquals("language l$r", threads * perThread, store.getTotalBigramCount("l$r"))
            assertEquals("language l$r", threads, store.getContextWordCount("l$r"))
        }
    }

    /**
     * Same race, on the side-effecting path: the legacy un-keyed blob is loaded
     * and then DELETED during construction, so a duplicated construction could
     * lose it entirely (one thread deletes the key, the other's empty table wins).
     */
    /**
     * The construction of the "en" table has SIDE EFFECTS — it loads the legacy
     * un-keyed blob and then DELETES it — so running it twice can lose the
     * migration outright: the second builder reads a legacy key that is already
     * gone and its empty table can win the publish race.
     *
     * [ConstructionRaceGate] forces that interleaving deterministically instead
     * of hoping a thread scheduler produces it: with a correct once-only
     * construction the second thread never reaches storage at all, which is what
     * `keyedReads == 1` asserts.
     */
    @Test
    fun `a forced construction race still migrates the legacy blob exactly once`() {
        val backing = InMemoryLearnedStorage()
        backing.seed(
            BigramStore.LEGACY_KEY_BIGRAMS,
            """[{"word1":"i","word2":"am","frequency":4,"probability":1.0}]"""
        )
        val gate = ConstructionRaceGate(backing, "bigrams_json_en")
        val store = BigramStore(gate, 60_000, 120_000, scheduler)
        val start = CountDownLatch(1)

        val workers = (0 until 2).map {
            thread {
                start.await()
                // getContextWordCount reaches forLanguage WITHOUT holding the data
                // lock — the same unsynchronized entry recordBigram/getPredictions
                // use, and therefore the path where the construction can race.
                store.getContextWordCount("en")
            }
        }
        start.countDown()
        workers.forEach { it.join(10_000) }

        assertEquals("the language table must be built exactly once", 1, gate.keyedReads.get())
        assertEquals(1, store.getTotalBigramCount("en"))
        assertEquals(4, store.getAllBigrams("en", "i").first().frequency)
        assertNull(backing.getString(BigramStore.LEGACY_KEY_BIGRAMS))
    }

    /**
     * Holds every thread that reaches [gatedKey] until a second one arrives (or
     * [gateMs] elapses), turning the lazy-construction race from "maybe, if the
     * scheduler cooperates" into a deterministic interleaving. A correct
     * implementation makes the second arrival impossible, so the gate times out.
     */
    private class ConstructionRaceGate(
        private val delegate: InMemoryLearnedStorage,
        private val gatedKey: String,
        private val gateMs: Long = 400
    ) : LearnedDataStorage {
        /** How many threads reached storage for the gated language's own key. */
        val keyedReads = AtomicInteger(0)
        private val bothInside = CountDownLatch(2)

        override fun getString(key: String): String? {
            if (key == gatedKey) {
                keyedReads.incrementAndGet()
                bothInside.countDown()
                bothInside.await(gateMs, TimeUnit.MILLISECONDS)
            }
            return delegate.getString(key)
        }

        override fun putString(key: String, value: String) = delegate.putString(key, value)
        override fun remove(key: String) = delegate.remove(key)
        override fun keys(): Set<String> = delegate.keys()
    }
}
