package tribixbite.cleverkeys.contextaware

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tribixbite.cleverkeys.persist.InMemoryLearnedStorage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Pure-JVM tests for [TrigramStore] (Task C trigram activation): the same
 * persistence/singleton/language-keying discipline as [BigramStore] —
 * round-trip through storage, process-death survival, language isolation,
 * debounce coalescing, corruption fallback, caps, and clear semantics.
 */
class TrigramStorePersistenceTest {

    private val scheduler = ScheduledThreadPoolExecutor(1)
    private val storage = InMemoryLearnedStorage()
    private val store = TrigramStore(storage, 60_000, 120_000, scheduler)

    @After
    fun tearDown() {
        scheduler.shutdownNow()
        scheduler.awaitTermination(2, TimeUnit.SECONDS)
    }

    private fun record(times: Int, lang: String, w1: String, w2: String, w3: String) {
        repeat(times) { store.recordTrigram(lang, w1, w2, w3) }
    }

    // ------------------------------------------------------------- recording

    @Test
    fun `records trigrams with conditional probability over the prefix`() {
        record(3, "en", "i", "want", "to")
        record(1, "en", "i", "want", "food")

        assertEquals(2, store.getTotalTrigramCount("en"))
        assertEquals(0.75f, store.getProbability("en", "i", "want", "to"), 1e-6f)
        assertEquals(0.25f, store.getProbability("en", "i", "want", "food"), 1e-6f)
    }

    @Test
    fun `normalizes case and skips empty or self-repeating words`() {
        store.recordTrigram("en", "I", "Want", "To")
        assertTrue(store.getProbability("en", "i", "want", "to") > 0f)

        store.recordTrigram("en", "a", "very", "very") // w2 == w3 skipped
        store.recordTrigram("en", "", "x", "y")
        assertEquals(1, store.getTotalTrigramCount("en"))
    }

    @Test
    fun `getPredictions ranks by probability and honors the frequency floor`() {
        record(4, "en", "want", "to", "go")
        record(2, "en", "want", "to", "see")
        record(1, "en", "want", "to", "hapax") // below DEFAULT_MIN_FREQUENCY

        val predictions = store.getPredictions("en", "want", "to")
        assertEquals(listOf("go", "see"), predictions.map { it.word3 })
        assertTrue(predictions[0].probability > predictions[1].probability)
    }

    // ------------------------------------- learned-phrase delete cascade (ARC-004)

    @Test
    fun `removeContinuationsOf removes the deleted bigram's trigram echoes across all prefixes`() {
        // Two different prefixes both ending in "want", both continuing to "to".
        record(3, "en", "i", "want", "to")
        record(2, "en", "we", "want", "to")
        record(2, "en", "i", "want", "food")

        val removed = store.removeContinuationsOf("en", "want", "to")

        assertEquals(2, removed)
        assertEquals(0f, store.getProbability("en", "i", "want", "to"), 0f)
        assertEquals(0f, store.getProbability("en", "we", "want", "to"), 0f)
        // The sibling survives and is renormalized to own the whole prefix mass.
        assertEquals(1.0f, store.getProbability("en", "i", "want", "food"), 1e-6f)
        // The deleted continuation no longer appears in predictions for either prefix.
        assertTrue(store.getPredictions("en", "i", "want", minProbability = 0f)
            .none { it.word3 == "to" })
        assertTrue(store.getPredictions("en", "we", "want", minProbability = 0f).isEmpty())
    }

    @Test
    fun `removeContinuationsOf keeps trigrams where the pair is the PREFIX, not the tail`() {
        // (want, to) -> go predicts what follows the phrase; it does not suggest "to".
        record(3, "en", "want", "to", "go")
        record(2, "en", "i", "want", "to")

        store.removeContinuationsOf("en", "want", "to")

        assertEquals(0f, store.getProbability("en", "i", "want", "to"), 0f)
        assertTrue(store.getProbability("en", "want", "to", "go") > 0f)
    }

    @Test
    fun `removeContinuationsOf is a no-op for unknown pairs and normalizes case`() {
        record(3, "en", "i", "want", "to")

        assertEquals(0, store.removeContinuationsOf("en", "need", "to"))
        assertEquals(1, store.removeContinuationsOf("en", "Want", "To"))
        assertEquals(0f, store.getProbability("en", "i", "want", "to"), 0f)
    }

    @Test
    fun `removeContinuationsOf persists - a fresh store over the same storage stays clean`() {
        record(3, "en", "i", "want", "to")
        store.removeContinuationsOf("en", "want", "to")
        store.flush()

        val revived = TrigramStore(storage, 60_000, 120_000, scheduler)
        assertEquals(0f, revived.getProbability("en", "i", "want", "to"), 0f)
    }

    // ----------------------------------------------------------- persistence

    @Test
    fun `round-trip - flush then a fresh store over the same storage sees the data`() {
        record(3, "en", "good", "morning", "sunshine")
        record(2, "en", "see", "you", "tomorrow")
        store.flush()

        val revived = TrigramStore(storage, 60_000, 120_000, scheduler)
        assertEquals(2, revived.getTotalTrigramCount("en"))
        assertEquals(
            store.getProbability("en", "good", "morning", "sunshine"),
            revived.getProbability("en", "good", "morning", "sunshine"),
            1e-6f
        )
        assertEquals(3, revived.getPredictions("en", "good", "morning").single().frequency)
    }

    @Test
    fun `debounce coalescing - many records produce zero writes until flush`() {
        repeat(100) { i -> store.recordTrigram("en", "w$i", "x$i", "y$i") }
        assertEquals(0, storage.putCount.get())
        assertTrue(store.isDirty())

        store.flush()
        assertEquals(1, storage.putCount.get())
        assertFalse(store.isDirty())

        // Clean flush is a no-op
        store.flush()
        assertEquals(1, storage.putCount.get())
    }

    @Test
    fun `huge stored frequencies never overflow the prefix total on load`() {
        // Follow-up review 2026-11-15: loading summed with a plain `+` (the import saturates).
        val max = Int.MAX_VALUE
        storage.seed(
            TrigramStore.storageKey("en"),
            """[{"word1":"i","word2":"want","word3":"to","frequency":$max,"probability":0.5},
                {"word1":"i","word2":"want","word3":"it","frequency":$max,"probability":0.5}]"""
        )
        // Probabilities are stored; the loaded total is what the next observation divides by.
        record(1, "en", "i", "want", "to")
        for (w in listOf("to", "it")) {
            val p = store.getProbability("en", "i", "want", w)
            assertTrue("P($w|i want) must be in (0, 1]: $p", p > 0f && p <= 1f)
        }
    }

    @Test
    fun `corrupted persisted JSON falls back to an empty table`() {
        storage.seed(TrigramStore.storageKey("en"), "{not json[")
        assertEquals(0, store.getTotalTrigramCount("en"))
        // And the store remains usable
        record(2, "en", "a", "b", "c")
        assertEquals(1, store.getTotalTrigramCount("en"))
    }

    // ------------------------------------------------------ language keying

    @Test
    fun `languages are isolated in RAM and in storage`() {
        record(2, "en", "the", "big", "cat")
        record(2, "fr", "le", "grand", "chat")
        store.flush()

        assertEquals(0f, store.getProbability("en", "le", "grand", "chat"), 1e-6f)
        assertEquals(0f, store.getProbability("fr", "the", "big", "cat"), 1e-6f)
        assertTrue(storage.keys().contains(TrigramStore.storageKey("en")))
        assertTrue(storage.keys().contains(TrigramStore.storageKey("fr")))
        assertEquals(setOf("en", "fr"), store.getKnownLanguages())
    }

    @Test
    fun `blank language normalizes to en`() {
        record(2, "", "a", "b", "c")
        assertTrue(store.getProbability("en", "a", "b", "c") > 0f)
    }

    // ----------------------------------------------------------------- clear

    @Test
    fun `clear wipes one language including its persisted blob`() {
        record(2, "en", "a", "b", "c")
        record(2, "fr", "x", "y", "z")
        store.flush()

        store.clear("en")
        assertEquals(0, store.getTotalTrigramCount("en"))
        assertEquals(1, store.getTotalTrigramCount("fr"))
        assertFalse(storage.keys().contains(TrigramStore.storageKey("en")))
        assertTrue(storage.keys().contains(TrigramStore.storageKey("fr")))
    }

    @Test
    fun `clearAll wipes every language and every persisted blob`() {
        record(2, "en", "a", "b", "c")
        record(2, "de", "x", "y", "z")
        store.flush()

        store.clearAll()
        assertEquals(0, store.getTotalTrigramCount("en"))
        assertEquals(0, store.getTotalTrigramCount("de"))
        assertTrue(storage.keys().none { it.startsWith("trigrams_json_") })
    }

    // ------------------------------------------------------------------ caps

    @Test
    fun `per-prefix cap keeps the most probable continuations`() {
        // A dominant continuation first, then 15 fillers — the per-prefix bound
        // (10 established + 3 grace slots, W3 2026-09-26) must hold and the dominant
        // entry must survive. Eviction is frequency aged by recency (ContinuationBudget);
        // a brand-new continuation is never evicted in the call that records it —
        // see NgramContinuationLearnabilityTest.
        repeat(20) { store.recordTrigram("en", "fixed", "prefix", "top") }
        for (i in 1..15) {
            repeat(3) { store.recordTrigram("en", "fixed", "prefix", "word$i") }
        }
        val entries = store.getPredictions("en", "fixed", "prefix", maxResults = 50, minProbability = 0f)
        assertTrue("cap enforced, got ${entries.size}", entries.size <= TrigramStore.MAX_RETAINED_PER_PREFIX)
        assertEquals("top", entries.first().word3)
        assertEquals(20, entries.first().frequency)
    }

    // ------------------------------------------- backup export/import (ARC-022)

    /**
     * The field names below are a FORMAT CONTRACT, not an implementation detail:
     * `BackupRestoreManager.buildDictionariesJson` embeds this array verbatim under
     * `learned_trigrams_by_language`, and [TrigramStore.importFromJson] on a different
     * device is what has to read it back. Renaming a key here silently breaks migration.
     */
    @Test
    fun `exportToJson emits the backup payload's field names`() {
        record(3, "en", "i", "want", "to")

        val arr = org.json.JSONArray(store.exportToJson("en"))
        assertEquals(1, arr.length())
        val obj = arr.getJSONObject(0)
        assertEquals("i", obj.getString("word1"))
        assertEquals("want", obj.getString("word2"))
        assertEquals("to", obj.getString("word3"))
        assertEquals(3, obj.getInt("frequency"))
        assertEquals(1.0, obj.getDouble("probability"), 1e-6)
    }

    @Test
    fun `export then import into a fresh store reproduces frequencies and probabilities`() {
        record(3, "en", "i", "want", "to")
        record(1, "en", "i", "want", "food")
        record(2, "en", "see", "you", "tomorrow")

        val payload = store.exportToJson("en")

        val destination = TrigramStore(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)
        destination.importFromJson("en", payload)

        assertEquals(3, destination.getTotalTrigramCount("en"))
        assertEquals(0.75f, destination.getProbability("en", "i", "want", "to"), 1e-6f)
        assertEquals(0.25f, destination.getProbability("en", "i", "want", "food"), 1e-6f)
        assertEquals(1.0f, destination.getProbability("en", "see", "you", "tomorrow"), 1e-6f)
        assertEquals(
            3,
            destination.getPredictions("en", "i", "want", minProbability = 0f)
                .single { it.word3 == "to" }.frequency
        )
    }

    /**
     * Saga r32 (2026-11-29): re-importing a backup doubled every learned triple. Import wins: a
     * triple the backup carries takes the backup's count; one only the device knows stays.
     */
    @Test
    fun `import wins - a triple in the backup takes the backup's count and renormalizes the prefix`() {
        // Destination already knows the phrase twice and one the backup lacks; the backup saw
        // "i want to" four times and "i want food" twice.
        val destination = TrigramStore(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)
        repeat(2) { destination.recordTrigram("en", "i", "want", "to") }
        // Twice: getPredictions hides a once-seen triple (the min-frequency floor).
        repeat(2) { destination.recordTrigram("en", "i", "want", "it") }

        record(4, "en", "i", "want", "to")
        record(2, "en", "i", "want", "food")
        destination.importFromJson("en", store.exportToJson("en"))

        // 4 (imported, not 2 + 4) for "to", 2 for "food", 2 local "it"; prefix total 8.
        val merged = destination.getPredictions("en", "i", "want", minProbability = 0f)
            .associate { it.word3 to it.frequency }
        assertEquals(mapOf("to" to 4, "food" to 2, "it" to 2), merged)
        assertEquals(0.5f, destination.getProbability("en", "i", "want", "to"), 1e-6f)
        assertEquals(0.25f, destination.getProbability("en", "i", "want", "food"), 1e-6f)
    }

    @Test
    fun `importing a backup of the same store is idempotent`() {
        record(22, "en", "moved", "to", "the")
        record(3, "en", "moved", "to", "a")
        val backup = store.exportToJson("en")

        store.importFromJson("en", backup)
        store.importFromJson("en", backup)

        val counts = store.getPredictions("en", "moved", "to", minProbability = 0f)
            .associate { it.word3 to it.frequency }
        assertEquals(mapOf("the" to 22, "a" to 3), counts)
        assertEquals(22f / 25f, store.getProbability("en", "moved", "to", "the"), 1e-6f)
    }

    @Test
    fun `import persists immediately - a fresh store over the same storage sees it`() {
        record(3, "en", "good", "morning", "sunshine")
        val payload = store.exportToJson("en")

        val destinationStorage = InMemoryLearnedStorage()
        TrigramStore(destinationStorage, 60_000, 120_000, scheduler)
            .importFromJson("en", payload)

        // No explicit flush: an import is a bulk user-initiated write and checkpoints itself.
        val revived = TrigramStore(destinationStorage, 60_000, 120_000, scheduler)
        assertEquals(1, revived.getTotalTrigramCount("en"))
        assertTrue(revived.getProbability("en", "good", "morning", "sunshine") > 0f)
    }

    @Test
    fun `import drops entries the learn path would never produce`() {
        val hostile = """
            [
              {"word1":"a","word2":"very","word3":"very","frequency":9,"probability":1.0},
              {"word1":"","word2":"x","word3":"y","frequency":9,"probability":1.0},
              {"word1":"i","word2":"want","word3":"","frequency":9,"probability":1.0},
              {"word1":"i","word2":"want","word3":"to","frequency":0,"probability":1.0},
              {"word1":"i","word2":"want","word3":"food","frequency":-5,"probability":1.0},
              {"word1":"i","word2":"want","word3":"pizza","frequency":4,"probability":1.0}
            ]
        """.trimIndent()

        store.importFromJson("en", hostile)

        assertEquals(1, store.getTotalTrigramCount("en"))
        assertEquals(1.0f, store.getProbability("en", "i", "want", "pizza"), 1e-6f)
    }

    @Test
    fun `import normalizes case so a mixed-case backup lands on the lowercase entry`() {
        record(2, "en", "i", "want", "to")

        store.importFromJson(
            "en",
            """[{"word1":"I","word2":"Want","word3":"To","frequency":3,"probability":1.0}]"""
        )

        // One entry (the case folded onto the stored one), at the backup's count (import wins).
        assertEquals(1, store.getTotalTrigramCount("en"))
        assertEquals(
            3,
            store.getPredictions("en", "i", "want", minProbability = 0f).single().frequency
        )
    }

    @Test
    fun `import enforces the per-prefix cap`() {
        val entries = (1..25).joinToString(",") { i ->
            """{"word1":"fixed","word2":"prefix","word3":"w$i","frequency":$i,"probability":1.0}"""
        }
        store.importFromJson("en", "[$entries]")

        val kept = store.getPredictions("en", "fixed", "prefix", maxResults = 50, minProbability = 0f)
        assertEquals(TrigramStore.MAX_RETAINED_PER_PREFIX, kept.size)
        // Bulk import: every entry competes on frequency → the most frequent survive.
        assertEquals("w25", kept.first().word3)
    }

    @Test
    fun `import of invalid JSON is a no-op, not a wipe`() {
        record(3, "en", "i", "want", "to")

        assertEquals(0, store.importFromJson("en", "{not json["))

        assertEquals(1, store.getTotalTrigramCount("en"))
        assertEquals(1.0f, store.getProbability("en", "i", "want", "to"), 1e-6f)
    }

    /**
     * M2 (2026-10-20): one malformed entry costs only itself. The old loop aborted at the
     * first throw — later entries lost, earlier ones merged with stale probabilities and
     * never persisted.
     */
    @Test
    fun `import skips a malformed entry and still applies and persists the valid ones`() {
        val payload = """
            [
              {"word1":"i","word2":"want","word3":"to","frequency":3,"probability":1.0},
              "not an object",
              {"word1":"i","word2":"want","frequency":1,"probability":1.0},
              {"word1":"see","word2":"you","word3":"soon","frequency":"lots","probability":1.0},
              {"word1":"see","word2":"you","word3":"soon","frequency":2,"probability":1.0}
            ]
        """.trimIndent()

        // The return value is what the backup restore reports as restored: valid entries only.
        assertEquals(2, store.importFromJson("en", payload))

        assertEquals(2, store.getTotalTrigramCount("en"))
        assertEquals(1.0f, store.getProbability("en", "i", "want", "to"), 1e-6f)
        assertEquals(1.0f, store.getProbability("en", "see", "you", "soon"), 1e-6f)
        val revived = TrigramStore(storage, 60_000, 120_000, scheduler)
        assertEquals(2, revived.getTotalTrigramCount("en"))
    }

    @Test
    fun `import is language-keyed - a backup restored under fr never leaks into en`() {
        record(3, "en", "i", "want", "to")
        val payload = store.exportToJson("en")

        val destination = TrigramStore(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)
        destination.importFromJson("fr", payload)

        assertTrue(destination.getProbability("fr", "i", "want", "to") > 0f)
        assertEquals(0f, destination.getProbability("en", "i", "want", "to"), 0f)
    }

    @Test
    fun `export of an unknown language is an empty array, not a crash`() {
        assertEquals(0, org.json.JSONArray(store.exportToJson("de")).length())
    }

    // ------------------------------------------------- concurrent first touch

    /**
     * The lazy per-language table must be built exactly ONCE even when several
     * threads touch a brand-new language simultaneously.
     *
     * Guards the double-checked replacement for `ConcurrentHashMap#computeIfAbsent`
     * (written while `minSdk` was 21, when the API-24 default method was illegal;
     * retained since ARC-113 raised the floor to 24): a plain
     * get-then-`putIfAbsent` race would hand the losing threads a table that is
     * then discarded, silently dropping everything they recorded into it.
     */
    @Test
    fun `concurrent first touch of a new language loses no records`() {
        val threads = 6
        val perThread = 8 // < MAX_TRIGRAMS_PER_PREFIX (10), so nothing is capped away
        val start = CountDownLatch(1)

        val workers = (0 until threads).map { t ->
            thread {
                start.await()
                repeat(perThread) { i -> store.recordTrigram("sv", "w$t", "v$t", "x$i") }
            }
        }
        start.countDown()
        workers.forEach { it.join(10_000) }

        assertEquals(threads * perThread, store.getTotalTrigramCount("sv"))
    }

    /**
     * Review 2026-11-14 (Stores, low): huge per-entry frequencies in a backup overflowed the
     * Int prefix total negative, zeroing or negating every probability of that prefix.
     */
    @Test
    fun `huge imported frequencies never overflow the prefix total`() {
        record(1, "en", "i", "want", "to")
        val max = Int.MAX_VALUE
        store.importFromJson(
            "en",
            """[{"word1":"i","word2":"want","word3":"to","frequency":$max},""" +
                """{"word1":"i","word2":"want","word3":"food","frequency":$max}]"""
        )
        for (w3 in listOf("to", "food")) {
            val p = store.getProbability("en", "i", "want", w3)
            assertTrue("P($w3|i want) must be in (0, 1]: $p", p > 0f && p <= 1f)
        }
        assertEquals(
            store.getProbability("en", "i", "want", "to"),
            store.getProbability("en", "i", "want", "food"),
            0.01f,
        )
    }
}
