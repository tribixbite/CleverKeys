package tribixbite.cleverkeys.personalization

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tribixbite.cleverkeys.persist.InMemoryLearnedStorage
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Pure-JVM tests for [UserVocabulary]'s debounced persistence
 * (audit 2026-08-06 §1.1 / P0: the per-word raw-Thread Gson dump is replaced by
 * dirty-flag + debounced write-back) and the learned-data-manager edit APIs.
 */
class UserVocabularyPersistenceTest {

    private val scheduler = ScheduledThreadPoolExecutor(1)

    private fun newVocab(
        storage: InMemoryLearnedStorage,
        debounceMs: Long = 60_000,
        maxDelayMs: Long = 120_000
    ) = UserVocabulary(storage, debounceMs, maxDelayMs, scheduler)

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

    // Review 2026-11-14 M5: Backup & Restore hands the user_vocabulary section through verbatim,
    // and Gson builds a row without "word" with word == null. The import cleared the table first,
    // threw on that row, and the next flush saved the emptied table over the user's vocabulary.

    @Test
    fun `an import skips malformed rows and keeps the valid ones`() {
        val vocab = newVocab(InMemoryLearnedStorage())
        val json = """[{"word":"kotlin","usageCount":3,"lastUsed":1000},
            {"usageCount":2,"lastUsed":1000},
            {"word":"   ","usageCount":2,"lastUsed":1000},
            {"word":"gradle","usageCount":0,"lastUsed":1000},
            {"word":"termux","usageCount":4,"lastUsed":-5}]"""

        assertEquals(1, vocab.importFromJson(json))
        assertEquals(listOf("kotlin"), vocab.getAllWords().map { it.word })
    }

    /**
     * Final pre-tag audit (2026-11-28, medium): an import kept each row's original `lastUsed`, so
     * a restored vocabulary from an old backup was stale on arrival — the daily cleanup (the first
     * typed word once the process is 24 h old) deleted every word last used over 90 days before
     * the backup, and every one-use word over 30. A restore is the user taking those words back:
     * their staleness counts from the import, and their counts are kept.
     */
    @Test
    fun `a restored old vocabulary survives the first daily cleanup`() {
        val vocab = newVocab(InMemoryLearnedStorage())
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        val json = """[{"word":"kotlin","usageCount":5,"lastUsed":${now - 120 * day},"firstUsed":${now - 400 * day}},
            {"word":"termux","usageCount":1,"lastUsed":${now - 40 * day},"firstUsed":${now - 40 * day}},
            {"word":"gradle","usageCount":3,"lastUsed":${now - 95 * day},"firstUsed":${now - 200 * day}}]"""
        assertEquals(3, vocab.importFromJson(json))
        val cleanupBefore = lastCleanupOf(vocab)

        // A day and an hour later a word is typed: the store's daily cleanup runs (async).
        vocab.recordWordUsage("fresh", timestamp = now + 25 * 3_600_000L)
        waitUntil { lastCleanupOf(vocab) != cleanupBefore }

        val byWord = vocab.getAllWords().associateBy { it.word }
        assertEquals("every restored word survives", setOf("kotlin", "termux", "gradle", "fresh"), byWord.keys)
        assertEquals("counts are kept", 5, byWord.getValue("kotlin").usageCount)
        assertEquals(1, byWord.getValue("termux").usageCount)
        assertEquals(3, byWord.getValue("gradle").usageCount)
        assertEquals("firstUsed is kept", now - 400 * day, byWord.getValue("kotlin").firstUsed)
    }

    /** A row last used AFTER the import time (a clock that ran ahead) keeps its own `lastUsed`. */
    @Test
    fun `an import never moves a row's lastUsed backwards`() {
        val vocab = newVocab(InMemoryLearnedStorage())
        val importTime = 1_000_000_000L
        val json = """[{"word":"kotlin","usageCount":2,"lastUsed":${importTime + 5_000},"firstUsed":10}]"""
        assertEquals(1, vocab.importFromJson(json, importTime))
        assertEquals(importTime + 5_000, vocab.getWordUsage("kotlin")?.lastUsed)
    }

    /**
     * Saga r32 (2026-11-29): re-importing a fresh backup gave all 86 learned words
     * `lastUsed = import time`, flattening the recency the personalization boost ranks by. A
     * restore keeps every row exactly as backed up; the protection against the daily cleanup
     * (above) counts staleness from the import instead of rewriting the rows.
     */
    @Test
    fun `an import keeps each word's backed-up lastUsed and re-importing changes nothing`() {
        val vocab = newVocab(InMemoryLearnedStorage())
        val day = 86_400_000L
        val importTime = 1_000 * day
        val json = """[{"word":"kotlin","usageCount":5,"lastUsed":${importTime - 2 * day},"firstUsed":${importTime - 9 * day}},
            {"word":"termux","usageCount":2,"lastUsed":${importTime - 20 * day},"firstUsed":${importTime - 30 * day}}]"""
        assertEquals(2, vocab.importFromJson(json, importTime))
        val first = vocab.getAllWords().associateBy { it.word }
        assertEquals(importTime - 2 * day, first.getValue("kotlin").lastUsed)
        assertEquals(importTime - 20 * day, first.getValue("termux").lastUsed)

        // The same backup again, an hour later: identical rows.
        assertEquals(2, vocab.importFromJson(vocab.exportToJson(), importTime + 3_600_000L))
        assertEquals(first, vocab.getAllWords().associateBy { it.word })
    }

    /** The import-time grace is stored with the vocabulary, so a restart keeps it. */
    @Test
    fun `a restored old vocabulary survives the cleanup after a restart`() {
        val storage = InMemoryLearnedStorage()
        val day = 86_400_000L
        val importTime = 1_000 * day
        val json = """[{"word":"kotlin","usageCount":5,"lastUsed":${importTime - 120 * day},"firstUsed":${importTime - 400 * day}},
            {"word":"termux","usageCount":1,"lastUsed":${importTime - 40 * day},"firstUsed":${importTime - 40 * day}}]"""
        assertEquals(2, newVocab(storage).importFromJson(json, importTime))

        val revived = newVocab(storage)
        assertEquals(0, revived.cleanupStaleWords(importTime + 25 * 3_600_000L))
        assertEquals(setOf("kotlin", "termux"), revived.getAllWords().map { it.word }.toSet())
        // Staleness still counts from the import: 91 days on, the 120-day-old row goes, and the
        // one-use row went 31 days on.
        assertEquals(2, revived.cleanupStaleWords(importTime + 91 * day))
    }

    private fun lastCleanupOf(vocab: UserVocabulary): Long =
        UserVocabulary::class.java.getDeclaredField("lastCleanup").let { it.isAccessible = true; it.getLong(vocab) }

    @Test
    fun `an import with no valid row leaves the vocabulary untouched`() {
        val vocab = newVocab(InMemoryLearnedStorage())
        requireNotNull(vocab.recordWordUsageWithReceipt("kotlin", 3000))

        assertEquals(0, vocab.importFromJson("""[{"usageCount":2,"lastUsed":1000}]"""))
        assertEquals(listOf("kotlin"), vocab.getAllWords().map { it.word })
    }

    @Test
    fun `receipt reverses only its normalized increment once`() {
        val vocab = newVocab(InMemoryLearnedStorage())
        vocab.recordWordUsage("kotlin", 1000)
        val receipt = requireNotNull(vocab.recordWordUsageWithReceipt(" Kotlin ", 2000))
        assertTrue(vocab.rollbackReceipt(receipt))
        assertFalse(vocab.rollbackReceipt(receipt))
        assertEquals(1, vocab.getWordUsage("kotlin")?.usageCount)
        assertEquals(null, vocab.recordWordUsageWithReceipt("a", 3000))
        // Counts are reversed; timestamp history is deliberately not reconstructed.
        assertEquals(2000L, vocab.getWordUsage("kotlin")?.lastUsed)
    }

    @Test
    fun `receipt cannot touch recreated vocabulary after forget or import`() {
        val vocab = newVocab(InMemoryLearnedStorage())
        val forgotten = requireNotNull(vocab.recordWordUsageWithReceipt("kotlin", 1000))
        vocab.clearAll()
        vocab.recordWordUsage("kotlin", 2000)
        assertFalse(vocab.rollbackReceipt(forgotten))
        val imported = requireNotNull(vocab.recordWordUsageWithReceipt("kotlin", 3000))
        vocab.importFromJson(vocab.exportToJson())
        assertFalse(vocab.rollbackReceipt(imported))
        assertEquals(2, vocab.getWordUsage("kotlin")?.usageCount)
    }

    @Test
    fun `receipt rejects another store and an intervening vocabulary mutation`() {
        val first = newVocab(InMemoryLearnedStorage())
        val second = newVocab(InMemoryLearnedStorage())
        val receipt = requireNotNull(first.recordWordUsageWithReceipt("kotlin", 1000))
        second.recordWordUsage("kotlin", 1000)
        assertFalse(second.rollbackReceipt(receipt))
        first.recordWordUsage("other", 2000)
        assertFalse(first.rollbackReceipt(receipt))
        assertEquals(1, first.getWordUsage("kotlin")?.usageCount)
        assertEquals(1, second.getWordUsage("kotlin")?.usageCount)
    }

    @Test
    fun `record then flush survives process restart`() {
        val storage = InMemoryLearnedStorage()
        val vocab = newVocab(storage)

        repeat(3) { vocab.recordWordUsage("kotlin", timestamp = 1000L + it) }
        vocab.recordWordUsage("gradle", timestamp = 2000L)
        vocab.flush()

        val revived = newVocab(storage)
        assertEquals(2, revived.size())
        assertEquals(3, revived.getWordUsage("kotlin")?.usageCount)
        assertEquals(1, revived.getWordUsage("gradle")?.usageCount)
        assertTrue(revived.hasWord("kotlin"))
    }

    @Test
    fun `unflushed words are lost on process death`() {
        val storage = InMemoryLearnedStorage()
        val vocab = newVocab(storage) // debounce never fires in test time

        vocab.recordWordUsage("ephemeral")
        assertTrue(vocab.isDirty())

        val revived = newVocab(storage)
        assertEquals(0, revived.size())
    }

    @Test
    fun `per-word save storm coalesces into bounded storage writes`() {
        val storage = InMemoryLearnedStorage()
        val vocab = newVocab(storage, debounceMs = 80, maxDelayMs = 5000)

        // 40 committed words in a burst — the old implementation would have
        // spawned 40 threads each serializing the whole vocabulary.
        repeat(40) { i -> vocab.recordWordUsage("word$i") }
        // Wait for the completed write (isDirty clears before the write lands)
        waitUntil { storage.getString("vocabulary_data")?.contains("word39") == true }

        assertTrue(
            "expected coalesced writes (got ${storage.putCount.get()})",
            storage.putCount.get() <= 2
        )

        val revived = newVocab(storage)
        assertEquals(40, revived.size())
    }

    @Test
    fun `debounced write-back persists without explicit flush`() {
        val storage = InMemoryLearnedStorage()
        val vocab = newVocab(storage, debounceMs = 60, maxDelayMs = 2000)

        vocab.recordWordUsage("background")
        waitUntil { storage.getString("vocabulary_data")?.contains("background") == true }

        val revived = newVocab(storage)
        assertTrue(revived.hasWord("background"))
    }

    @Test
    fun `removeWord deletes, marks dirty, and survives flush`() {
        val storage = InMemoryLearnedStorage()
        val vocab = newVocab(storage)
        vocab.recordWordUsage("keepme")
        vocab.recordWordUsage("deleteme")
        vocab.flush()

        assertTrue(vocab.removeWord("deleteme"))
        assertFalse(vocab.removeWord("deleteme")) // already gone
        assertFalse(vocab.removeWord("neverexisted"))

        // NOT `assertTrue(vocab.isDirty())`. That was racy and it was the source of an
        // intermittent failure that only appeared under combined-run load: removeWord calls
        // persister.requestFlush(), which is `scheduler.execute { flush() }` — an ASYNCHRONOUS
        // flush that clears the dirty flag. The assertion was therefore racing the scheduler
        // thread, and lost whenever the machine was busy enough to schedule it first.
        //
        // The production behaviour is correct and deliberate (audit L4: a user-initiated delete
        // flushes promptly so process death inside the debounce window cannot resurrect the
        // word), so the test was wrong, not the code. Assert THAT contract instead — the delete
        // reaches storage on its own, with no explicit flush — which is both deterministic and
        // a stronger statement than "a transient flag was briefly set".
        waitUntil {
            storage.keys().none { key -> storage.getString(key)?.contains("deleteme") == true }
        }

        vocab.flush()

        val revived = newVocab(storage)
        assertTrue(revived.hasWord("keepme"))
        assertFalse(revived.hasWord("deleteme"))
    }

    @Test
    fun `clearAll wipes RAM and storage immediately`() {
        val storage = InMemoryLearnedStorage()
        val vocab = newVocab(storage)
        vocab.recordWordUsage("something")
        vocab.flush()

        vocab.clearAll()
        assertEquals(0, vocab.size())

        val revived = newVocab(storage)
        assertEquals(0, revived.size())
    }

    @Test
    fun `export import round-trip preserves usage data`() {
        val storage = InMemoryLearnedStorage()
        val vocab = newVocab(storage)
        repeat(5) { vocab.recordWordUsage("favorite", timestamp = 10_000L + it) }
        vocab.recordWordUsage("rare", timestamp = 20_000L)

        val json = vocab.exportToJson()

        val storage2 = InMemoryLearnedStorage()
        val imported = newVocab(storage2)
        assertEquals(2, imported.importFromJson(json))
        assertEquals(5, imported.getWordUsage("favorite")?.usageCount)

        // Import persists immediately (user-initiated action)
        val revived = newVocab(storage2)
        assertEquals(2, revived.size())
    }

    @Test
    fun `corrupted persisted JSON falls back to empty vocabulary`() {
        val storage = InMemoryLearnedStorage()
        storage.seed("vocabulary_data", "]]]not json")

        val vocab = newVocab(storage)
        assertEquals(0, vocab.size())
        vocab.recordWordUsage("recovers")
        assertTrue(vocab.hasWord("recovers"))
    }

    @Test
    fun `short words are skipped`() {
        val storage = InMemoryLearnedStorage()
        val vocab = newVocab(storage)
        vocab.recordWordUsage("a")
        vocab.recordWordUsage("")
        assertEquals(0, vocab.size())
        assertFalse(vocab.isDirty())
    }

    @Test
    fun `getTopWords ranks by personalization boost`() {
        val storage = InMemoryLearnedStorage()
        val vocab = newVocab(storage)
        val now = System.currentTimeMillis()
        repeat(10) { vocab.recordWordUsage("frequent", timestamp = now) }
        vocab.recordWordUsage("single", timestamp = now)

        val top = vocab.getTopWords(10)
        assertEquals("frequent", top.first().word)
    }

    /** L-10: while the due cleanup was still running, every further word started another thread. */
    @Test
    fun `a burst of words past the interval starts one cleanup`() {
        val vocab = newVocab(InMemoryLearnedStorage())
        val later = System.currentTimeMillis() + 25 * 3_600_000L
        fun cleanups() = Thread.getAllStackTraces().values.count { frames ->
            frames.any { it.className == UserVocabulary::class.java.name && it.methodName == "cleanupStaleWords" }
        }
        val running: Int
        // The cleanup needs the vocabulary's lock, so while this holds it none can finish.
        synchronized(vocab) {
            repeat(20) { vocab.recordWordUsage("word$it", timestamp = later) }
            waitUntil { cleanups() > 0 }
            Thread.sleep(200)
            running = cleanups()
        }
        assertEquals(1, running)
        val before = lastCleanupOf(vocab)
        waitUntil { cleanups() == 0 }
        Thread.sleep(5)
        // The next due one still runs.
        vocab.recordWordUsage("again", timestamp = later)
        waitUntil { lastCleanupOf(vocab) != before }
    }

    @Test
    fun `an empty vocabulary has an average of zero`() {
        assertEquals(0.0, newVocab(InMemoryLearnedStorage()).getStats().averageUsageCount, 0.0)
    }
}
