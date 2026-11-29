package tribixbite.cleverkeys.contextaware

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import tribixbite.cleverkeys.persist.DebouncedPersister
import tribixbite.cleverkeys.persist.LearnedDataStorage
import tribixbite.cleverkeys.persist.SharedPrefsLearnedStorage
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledExecutorService

/**
 * Efficient storage and retrieval of trigram (three-word sequence) data for
 * context-aware prediction and next-word generation (audit 2026-08-06 §1.3-D/§4.2).
 *
 * Mirrors [BigramStore]'s discipline exactly:
 * - PROCESS-WIDE SINGLETON ([getInstance]) — one writer, no clobber.
 * - LANGUAGE-KEYED entries, persisted per language (`trigrams_json_<lang>` in the
 *   `trigram_store` SharedPreferences file).
 * - Dirty-flag + debounced write-back via [DebouncedPersister] — never a write per
 *   keystroke; lifecycle call sites [flush]/[requestFlush] checkpoint explicitly.
 * - PRIVACY: this store has no learn decision of its own — the ONLY production
 *   write path is [ContextModel.recordSequence], which is reached exclusively
 *   through the gated learning funnel (`LearningGate.learnCommittedWord`), so the
 *   master `on_device_learning_enabled` gate and the per-feature
 *   `context_aware_predictions_enabled` gate both apply before any mutation here.
 *
 * Internal layout: prefix "word1 word2" → List<TrigramEntry> sorted by
 * conditional probability P(word3 | word1, word2), with per-prefix and per-language
 * caps to bound storage (trigrams fan out faster than bigrams, hence the smaller
 * per-context cap).
 */
class TrigramStore internal constructor(
    private val storage: LearnedDataStorage,
    debounceMs: Long = DebouncedPersister.DEFAULT_DEBOUNCE_MS,
    maxDelayMs: Long = DebouncedPersister.DEFAULT_MAX_DELAY_MS,
    scheduler: ScheduledExecutorService = DebouncedPersister.sharedScheduler()
) {
    companion object {
        private const val PREFS_NAME = "trigram_store"
        internal const val KEY_PREFIX = "trigrams_json_"
        const val DEFAULT_MIN_FREQUENCY = 2 // Ignore single occurrences (same floor as bigrams)
        private const val MAX_TRIGRAMS_PER_PREFIX = 10 // Established continuations guaranteed per prefix
        private const val MAX_TOTAL_TRIGRAMS = 10000 // Overall storage limit (per language)

        /** W3 grace slots per prefix — see [BigramStore] / [ContinuationBudget]. */
        private const val GRACE_SLOTS_PER_PREFIX = 3

        /** Hard per-prefix bound: established cap + grace slots. */
        internal const val MAX_RETAINED_PER_PREFIX = MAX_TRIGRAMS_PER_PREFIX + GRACE_SLOTS_PER_PREFIX

        internal val CONTINUATION_LIMITS = ContinuationBudget.Limits(
            establishedCap = MAX_TRIGRAMS_PER_PREFIX,
            graceSlots = GRACE_SLOTS_PER_PREFIX,
            promotionFrequency = DEFAULT_MIN_FREQUENCY,
            halfLifeObservations = ContinuationBudget.DEFAULT_HALF_LIFE_OBSERVATIONS
        )

        /** Batch prune target — same rationale as BigramStore's PRUNE_TARGET_FRACTION. */
        private const val PRUNE_TARGET_FRACTION = 0.9

        /** Sentinel for an entry loaded without persisted recency. */
        private const val UNKNOWN_LAST_SEEN = -1
        private const val KEY_LAST_SEEN = "seen"

        /**
         * Language-wide recency — mirror of [BigramStore]'s: the per-language commit clock at
         * the blob root and each entry's tick of last observation. Additive fields; blobs
         * without them load as "fresh" ([restoreClock]).
         */
        private const val KEY_CLOCK = "clock"
        private const val KEY_GLOBAL_SEEN = "tick"
        private const val UNKNOWN_GLOBAL_SEEN = -1L

        /**
         * Persisted-blob format version (ARC-080) — the mirror of
         * [BigramStore]'s, with the totals keyed by the composite `"word1 word2"`
         * prefix instead of a single context word.
         *
         * v1 (implicit, no marker) was a BARE JSON ARRAY of entries, which could
         * not express [LanguageTrigrams.prefixFrequencies]; [loadInto] rebuilt each
         * denominator as the sum of the SURVIVING entries. Since
         * [MAX_TRIGRAMS_PER_PREFIX] is only 10, a busy prefix loses most of its
         * observations to the cap and the reconstructed denominator was far too
         * small, inflating every survivor at the next observation after a restart.
         *
         * Version detection is STRUCTURAL — a bare array is v1 — so blobs already on
         * users' devices keep loading with exactly their previous behaviour. The
         * backup payload ([exportToJson]/[importFromJson]) is a separate, still
         * array-shaped contract and is deliberately untouched.
         */
        private const val FORMAT_VERSION = 2
        private const val KEY_VERSION = "version"
        private const val KEY_ENTRIES = "entries"
        private const val KEY_TOTALS = "totals"

        @Volatile
        private var instance: TrigramStore? = null

        /** Process-wide singleton backed by the `trigram_store` SharedPreferences file. */
        @JvmStatic
        fun getInstance(context: Context): TrigramStore {
            return instance ?: synchronized(this) {
                instance ?: TrigramStore(
                    SharedPrefsLearnedStorage(
                        context.applicationContext
                            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    )
                ).also { instance = it }
            }
        }

        internal fun storageKey(language: String): String =
            KEY_PREFIX + BigramStore.normalizeLanguage(language)

        /** Composite in-RAM key for the two-word prefix. */
        private fun prefixKey(word1: String, word2: String): String = "$word1 $word2"
    }

    /** Per-language in-RAM trigram tables. */
    private class LanguageTrigrams {
        // "word1 word2" → entries sorted by probability desc
        val trigramMap: ConcurrentHashMap<String, MutableList<TrigramEntry>> = ConcurrentHashMap()

        // "word1 word2" → total observed continuations (denominator for probability)
        val prefixFrequencies: ConcurrentHashMap<String, Int> = ConcurrentHashMap()

        /**
         * Language-wide commit clock: +1 per [recordTrigram] in this language, persisted with
         * the blob; stamped as [TrigramEntry.globalSeen] and aged by the language-wide cap
         * ([pruneIfNeeded]). Guarded by the store lock (`synchronized(this)`).
         */
        var clock: Long = 0L
    }

    private val languages: ConcurrentHashMap<String, LanguageTrigrams> = ConcurrentHashMap()

    /**
     * Serializes [forLanguage]'s table CONSTRUCTION (see the once-only note there).
     * Deliberately NOT `this`: the build path touches only local state and
     * `storage`, so it is never held while waiting on the data lock — no
     * lock-order cycle with [writeDirtyLanguages]/[clear], which hold `this`.
     */
    private val loadLock = Any()

    /**
     * Languages with unflushed in-RAM changes (drained by writeDirtyLanguages()).
     *
     * HISTORICAL API-21 NOTE: `ConcurrentHashMap.newKeySet()` is API 24 (Java 8) and
     * was avoided while `minSdk` was 21; legal since ARC-113 raised `minSdk` to 24.
     * [Collections.newSetFromMap] over a [ConcurrentHashMap] is API 9 and returns
     * the same concurrent, weakly consistent Set view `newKeySet()` would — retained
     * as-is, behavior-identical.
     */
    private val dirtyLanguages: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    private val persister = DebouncedPersister(debounceMs, maxDelayMs, scheduler) {
        writeDirtyLanguages()
    }

    private var minFrequency: Int = DEFAULT_MIN_FREQUENCY

    /**
     * Get (lazily loading from storage) the table for a language.
     *
     * ONCE-ONLY CONSTRUCTION: this used to be `languages.computeIfAbsent(lang) { … }`,
     * a Java 8 default method — API 24 — replaced while `minSdk` was 21 (it threw
     * `NoSuchMethodError` on Android 5.0–6.0; legal again since ARC-113 raised the
     * floor to 24). The double-checked [loadLock] reproduces
     * `computeIfAbsent`'s once-only CONSTRUCTION guarantee, which matters even
     * though this build path is side-effect free: Kotlin's `getOrPut` (the
     * tempting one-liner) is a get-then-`put`, so a second builder would REPLACE
     * a table another thread already holds and drop its records — see the same
     * note on [BigramStore.forLanguage], whose build additionally deletes the
     * legacy blob and must therefore never run twice.
     */
    private fun forLanguage(language: String): LanguageTrigrams {
        val lang = BigramStore.normalizeLanguage(language)
        languages[lang]?.let { return it }
        synchronized(loadLock) {
            languages[lang]?.let { return it }
            val data = LanguageTrigrams()
            storage.getString(storageKey(lang))?.let { loadInto(data, it) }
            languages[lang] = data
            return data
        }
    }

    /**
     * Record a trigram occurrence from user typing.
     * Increments frequency, recalculates conditional probability, and marks the
     * store dirty for the debounced write-back.
     */
    // Conservative process-local version: any store mutation expires outstanding receipts.
    // Persistence flushes and reads leave it unchanged. All access holds the store monitor.
    private var mutationVersion: Long = 0

    internal class IncrementReceipt internal constructor(
        internal val owner: TrigramStore, internal val version: Long,
        internal val language: String, internal val word1: String, internal val word2: String, internal val word3: String
    ) {
        internal var consumed = false
    }

    internal fun receiptVersion(): Long = synchronized(this) { mutationVersion }

    internal fun isReceiptCurrent(receipt: IncrementReceipt): Boolean = synchronized(this) {
        receipt.owner === this && !receipt.consumed && receipt.version == mutationVersion
    }

    /** Consume only this recorded increment; never search for an older matching observation. */
    internal fun rollbackReceipt(receipt: IncrementReceipt): Boolean = synchronized(this) {
        if (!isReceiptCurrent(receipt)) return false
        receipt.consumed = true
        unrecordTrigram(receipt.language, receipt.word1, receipt.word2, receipt.word3)
    }

    fun recordTrigram(language: String, word1: String, word2: String, word3: String) {
        recordTrigramWithReceipt(language, word1, word2, word3)
    }

    internal fun recordTrigramWithReceipt(language: String, word1: String, word2: String, word3: String): IncrementReceipt? {
        val w1 = TrigramEntry.normalizeWord(word1)
        val w2 = TrigramEntry.normalizeWord(word2)
        val w3 = TrigramEntry.normalizeWord(word3)
        if (w1.isEmpty() || w2.isEmpty() || w3.isEmpty()) return null
        if (w2 == w3) return null // Skip immediate self-references ("very very")

        val lang = BigramStore.normalizeLanguage(language)
        val data = forLanguage(lang)
        val key = prefixKey(w1, w2)

        val receipt = synchronized(this) {
            mutationVersion++
            // Language-wide position of this observation (cross-prefix recency, global cap).
            val tick = ++data.clock
            // Saturating, as in BigramStore (follow-up review 2026-11-15).
            val prefixFreq = BigramStore.saturatingAdd(data.prefixFrequencies[key] ?: 0, 1)
            data.prefixFrequencies[key] = prefixFreq

            val entries = data.trigramMap.getOrPut(key) { mutableListOf() }
            val existing = entries.find { it.word3 == w3 }
            // lastSeen = prefixFreq: this observation's position in the prefix's history.
            val touched = if (existing != null) {
                entries.remove(existing)
                existing.copy(frequency = BigramStore.saturatingAdd(existing.frequency, 1), lastSeen = prefixFreq, globalSeen = tick)
            } else {
                TrigramEntry(
                    word1 = w1, word2 = w2, word3 = w3,
                    frequency = 1,
                    probability = 0f, // Recomputed below with every sibling
                    lastSeen = prefixFreq,
                    globalSeen = tick
                )
            }
            entries.add(touched)

            // W3: bound the prefix without ever evicting the entry just recorded.
            ContinuationBudget.enforce(
                entries, touched, prefixFreq, CONTINUATION_LIMITS,
                frequencyOf = { it.frequency }, lastSeenOf = { it.lastSeen }
            )

            // Re-normalize siblings against the updated prefix total, then sort.
            val renormalized = entries.map {
                it.copy(probability = TrigramEntry.calculateProbability(it.frequency, prefixFreq))
            }
            entries.clear()
            entries.addAll(renormalized)
            entries.sortByDescending { it.probability }

            pruneIfNeeded(data, key, w3)
            IncrementReceipt(this, mutationVersion, lang, w1, w2, w3)
        }

        dirtyLanguages.add(lang)
        persister.markDirty()
        return receipt
    }

    /**
     * Get predicted third words given a two-word prefix, ranked by probability.
     *
     * @param minProbability floor below which entries are dropped (default 1%)
     */
    fun getPredictions(
        language: String,
        word1: String,
        word2: String,
        maxResults: Int = 10,
        minProbability: Float = 0.01f
    ): List<TrigramEntry> {
        val key = prefixKey(TrigramEntry.normalizeWord(word1), TrigramEntry.normalizeWord(word2))
        val entries = forLanguage(language).trigramMap[key] ?: return emptyList()
        synchronized(this) {
            return entries
                .filter { it.frequency >= minFrequency && it.probability >= minProbability }
                .take(maxResults)
        }
    }

    /** Get P(word3 | word1, word2) in a language, or 0 if the trigram is unknown. */
    fun getProbability(language: String, word1: String, word2: String, word3: String): Float {
        val key = prefixKey(TrigramEntry.normalizeWord(word1), TrigramEntry.normalizeWord(word2))
        val w3 = TrigramEntry.normalizeWord(word3)
        val entries = forLanguage(language).trigramMap[key] ?: return 0f
        synchronized(this) {
            return entries.find { it.word3 == w3 }?.probability ?: 0f
        }
    }

    /**
     * Probability with the min-frequency confidence floor applied: 0 when the
     * trigram has been observed fewer than [setMinimumFrequency] times (L2,
     * review 2026-08-06). [getProbability] stays RAW; the boost path
     * (`ContextModel.getContextBoost`) must use this so a once-seen trigram
     * can't claim the near-max 4× boost off a single observation.
     */
    fun getConfidentProbability(language: String, word1: String, word2: String, word3: String): Float {
        val key = prefixKey(TrigramEntry.normalizeWord(word1), TrigramEntry.normalizeWord(word2))
        val w3 = TrigramEntry.normalizeWord(word3)
        val entries = forLanguage(language).trigramMap[key] ?: return 0f
        synchronized(this) {
            val entry = entries.find { it.word3 == w3 } ?: return 0f
            return if (entry.frequency >= minFrequency) entry.probability else 0f
        }
    }

    /**
     * Is this language's table already resident in RAM? A peek that must NOT load — see
     * [BigramStore.isLanguageLoaded] for why the swipe rescoring path needs it.
     */
    fun isLanguageLoaded(language: String): Boolean =
        // BigramStore.normalizeLanguage, NOT TrigramEntry.normalizeWord — `forLanguage` keys the
        // map with the former, and the two differ (normalizeLanguage maps "" to "en"). Using the
        // word normalizer here would report a loaded language as cold and silently disable
        // rescoring for it forever.
        languages.containsKey(BigramStore.normalizeLanguage(language))

    /**
     * The confident trigram entry for `w1 w2 -> w3`, or null.
     *
     * Same floor as [getConfidentProbability], but returns the ENTRY so a caller can also read
     * `frequency` — which the swipe rescorer needs for the stricter rank-1 promotion floors.
     * Non-loading: returns null rather than building the table.
     */
    fun getConfidentEntry(
        language: String,
        word1: String,
        word2: String,
        word3: String,
    ): TrigramEntry? {
        if (!isLanguageLoaded(language)) return null
        val key = prefixKey(TrigramEntry.normalizeWord(word1), TrigramEntry.normalizeWord(word2))
        val w3 = TrigramEntry.normalizeWord(word3)
        val entries = forLanguage(language).trigramMap[key] ?: return null
        synchronized(this) {
            val entry = entries.find { it.word3 == w3 } ?: return null
            return if (entry.frequency >= minFrequency) entry else null
        }
    }

    /**
     * Inverse of [recordTrigram] (autocorrect-undo rollback, 2026-08-06): decrement
     * ONE observation of `(word1 word2 → word3)`. Removes the entry at frequency 0
     * and renormalizes surviving siblings against the reduced prefix total —
     * mirror of [BigramStore.unrecordBigram]. No-op when the trigram is unknown.
     *
     * @return true if an observation was removed
     */
    fun unrecordTrigram(language: String, word1: String, word2: String, word3: String): Boolean {
        val w1 = TrigramEntry.normalizeWord(word1)
        val w2 = TrigramEntry.normalizeWord(word2)
        val w3 = TrigramEntry.normalizeWord(word3)
        if (w1.isEmpty() || w2.isEmpty() || w3.isEmpty()) return false

        val lang = BigramStore.normalizeLanguage(language)
        val data = forLanguage(lang)
        val key = prefixKey(w1, w2)

        synchronized(this) {
            mutationVersion++
            val entries = data.trigramMap[key] ?: return false
            val existing = entries.find { it.word3 == w3 } ?: return false

            entries.remove(existing)
            if (existing.frequency > 1) {
                entries.add(existing.copy(frequency = existing.frequency - 1))
            }

            val newTotal = maxOf(0, (data.prefixFrequencies[key] ?: 0) - 1)
            if (newTotal <= 0 || entries.isEmpty()) {
                if (entries.isEmpty()) data.trigramMap.remove(key)
                if (newTotal <= 0) {
                    data.prefixFrequencies.remove(key)
                } else {
                    data.prefixFrequencies[key] = newTotal
                }
            } else {
                data.prefixFrequencies[key] = newTotal
                val renormalized = entries.map {
                    it.copy(probability = TrigramEntry.calculateProbability(it.frequency, newTotal))
                }
                entries.clear()
                entries.addAll(renormalized)
                entries.sortByDescending { it.probability }
            }
        }

        dirtyLanguages.add(lang)
        persister.markDirty()
        return true
    }

    /**
     * Cascade for a user-initiated learned-phrase delete (ARC-004): remove EVERY trigram
     * whose bigram tail is `(word1 → word2)` — i.e. every entry `(·, word1) → word2` —
     * so the deleted continuation cannot keep surfacing via the trigram path.
     *
     * [BigramStore.removeBigram] alone is not enough: `ContextModel` prefers trigram
     * evidence, so after deleting `want → to` the stored `(i, want) → to` would still
     * suggest "to" for the context `[i, want]`. Unlike [unrecordTrigram] (one observation),
     * this removes the whole entry — the user said "never suggest this", not "one less".
     *
     * The prefix `(word1, word2) → ·` trigrams are deliberately kept: they predict what
     * follows the phrase, they do not suggest word2 itself.
     *
     * @return number of trigram entries removed (across all matching prefixes)
     */
    fun removeContinuationsOf(language: String, word1: String, word2: String): Int {
        val w1 = TrigramEntry.normalizeWord(word1)
        val w2 = TrigramEntry.normalizeWord(word2)
        if (w1.isEmpty() || w2.isEmpty()) return 0

        val lang = BigramStore.normalizeLanguage(language)
        val data = forLanguage(lang)
        val tailSuffix = " $w1"
        var removed = 0

        synchronized(this) {
            mutationVersion++
            // Snapshot keys: we mutate the map inside the loop.
            for (key in data.trigramMap.keys.toList()) {
                if (!key.endsWith(tailSuffix)) continue
                val entries = data.trigramMap[key] ?: continue
                val entry = entries.find { it.word3 == w2 } ?: continue

                entries.remove(entry)
                removed++

                // Rescale: the removed entry's observations no longer count toward the
                // prefix total — same discipline as removeBigram/unrecordTrigram.
                val newTotal = maxOf(0, (data.prefixFrequencies[key] ?: 0) - entry.frequency)
                if (newTotal <= 0 || entries.isEmpty()) {
                    if (entries.isEmpty()) data.trigramMap.remove(key)
                    if (newTotal <= 0) {
                        data.prefixFrequencies.remove(key)
                    } else {
                        data.prefixFrequencies[key] = newTotal
                    }
                } else {
                    data.prefixFrequencies[key] = newTotal
                    val renormalized = entries.map {
                        it.copy(probability = TrigramEntry.calculateProbability(it.frequency, newTotal))
                    }
                    entries.clear()
                    entries.addAll(renormalized)
                    entries.sortByDescending { it.probability }
                }
            }
        }

        if (removed > 0) {
            dirtyLanguages.add(lang)
            persister.markDirty()
            // Same L4 rationale as BigramStore.removeBigram: a user-initiated delete
            // must not sit in the debounce window — process death would resurrect it.
            persister.requestFlush()
        }
        return removed
    }

    /**
     * Typo-hygiene purge — mirror of [BigramStore.purgeEntries] (scheduling and policy in
     * [ContextModel.purgeUnlearnable]). Removed observations leave their prefix's total the
     * same way [removeContinuationsOf] does, then the store is flushed promptly.
     *
     * @return number of entries removed
     */
    fun purgeEntries(language: String, shouldPurge: (TrigramEntry) -> Boolean): Int {
        val lang = BigramStore.normalizeLanguage(language)
        val data = forLanguage(lang)
        var removed = 0
        synchronized(this) {
            mutationVersion++
            for (key in data.trigramMap.keys.toList()) {
                val entries = data.trigramMap[key] ?: continue
                val doomed = entries.filter(shouldPurge)
                if (doomed.isEmpty()) continue
                entries.removeAll(doomed.toSet())
                removed += doomed.size

                val newTotal = maxOf(0, (data.prefixFrequencies[key] ?: 0) - doomed.sumOf { it.frequency })
                if (newTotal <= 0 || entries.isEmpty()) {
                    if (entries.isEmpty()) data.trigramMap.remove(key)
                    if (newTotal <= 0) {
                        data.prefixFrequencies.remove(key)
                    } else {
                        data.prefixFrequencies[key] = newTotal
                    }
                } else {
                    data.prefixFrequencies[key] = newTotal
                    val renormalized = entries.map {
                        it.copy(probability = TrigramEntry.calculateProbability(it.frequency, newTotal))
                    }
                    entries.clear()
                    entries.addAll(renormalized)
                    entries.sortByDescending { it.probability }
                }
            }
        }
        if (removed > 0) {
            dirtyLanguages.add(lang)
            persister.markDirty()
            persister.requestFlush()
        }
        return removed
    }

    /** Total number of unique trigrams stored for a language. */
    fun getTotalTrigramCount(language: String): Int {
        synchronized(this) {
            return forLanguage(language).trigramMap.values.sumOf { it.size }
        }
    }

    /**
     * Clear all trigram data for one language (user-initiated reset).
     * Persists the removal immediately.
     */
    fun clear(language: String) {
        val lang = BigramStore.normalizeLanguage(language)
        // M1 (review 2026-08-06): storage removal INSIDE the serialize+write lock —
        // see BigramStore.clear for the interleaving this forbids.
        synchronized(this) {
            mutationVersion++
            val data = forLanguage(lang)
            data.trigramMap.clear()
            data.prefixFrequencies.clear()
            dirtyLanguages.remove(lang)
            storage.remove(storageKey(lang))
        }
    }

    /** Clear ALL learned trigram data across every language, including persisted blobs. */
    fun clearAll() {
        // M1: same lock discipline as [clear].
        synchronized(this) {
            mutationVersion++
            languages.values.forEach {
                it.trigramMap.clear()
                it.prefixFrequencies.clear()
            }
            dirtyLanguages.clear()
            storage.keys().filter { it.startsWith(KEY_PREFIX) }.forEach { storage.remove(it) }
        }
    }

    /** Languages with learned trigram data (loaded in RAM or persisted). */
    fun getKnownLanguages(): Set<String> {
        val fromStorage = storage.keys()
            .filter { it.startsWith(KEY_PREFIX) }
            .map { it.removePrefix(KEY_PREFIX) }
        return (languages.keys + fromStorage).toSet()
    }

    /** Set minimum frequency threshold for surfacing trigrams in predictions. */
    fun setMinimumFrequency(minFreq: Int) {
        minFrequency = maxOf(1, minFreq)
    }

    /** @return true if there are unflushed in-RAM changes. */
    fun isDirty(): Boolean = persister.isDirty()

    /** Synchronously flush unflushed changes to storage. Idempotent; no-op when clean. */
    fun flush() = persister.flush()

    /** Asynchronously flush on the persistence thread. No-op when clean. */
    fun requestFlush() = persister.requestFlush()

    /**
     * Language-wide cap — mirror of [BigramStore]'s: batch-prune to [PRUNE_TARGET_FRACTION]
     * of [MAX_TOTAL_TRIGRAMS], evicting the lowest frequency-discounted-by-age score on the
     * language-wide clock ([ContinuationBudget.globalVictims]), never the trigram recorded in
     * the current call ([keepPrefix] → [keepWord3]). Caller holds the lock. Replaced the
     * probability ordering on 2026-09-26, for the reason in BigramStore's `pruneIfNeeded`
     * (a busy prefix's continuations were evicted first, whatever their recency).
     */
    private fun pruneIfNeeded(data: LanguageTrigrams, keepPrefix: String? = null, keepWord3: String? = null) {
        val totalCount = data.trigramMap.values.sumOf { it.size }
        if (totalCount <= MAX_TOTAL_TRIGRAMS) return

        val target = (MAX_TOTAL_TRIGRAMS * PRUNE_TARGET_FRACTION).toInt()
        val victims = ContinuationBudget.globalVictims(
            entries = data.trigramMap.values.asSequence().flatten(),
            count = totalCount - target,
            clock = data.clock,
            halfLifeCommits = ContinuationBudget.DEFAULT_GLOBAL_HALF_LIFE_COMMITS,
            isKept = { it.word3 == keepWord3 && prefixKey(it.word1, it.word2) == keepPrefix },
            frequencyOf = { it.frequency },
            globalSeenOf = { it.globalSeen },
            tieBreak = { it.probability }
        ).groupBy { prefixKey(it.word1, it.word2) }

        for ((key, doomed) in victims) {
            val entries = data.trigramMap[key] ?: continue
            entries.removeAll(doomed.toSet())
            if (entries.isEmpty()) data.trigramMap.remove(key)
        }
    }

    /** Serialize and write every dirty language's table to storage. */
    private fun writeDirtyLanguages() {
        val toWrite = dirtyLanguages.toList()
        dirtyLanguages.removeAll(toWrite.toSet())

        var failure: Exception? = null
        for (lang in toWrite) {
            val data = languages[lang] ?: continue
            try {
                // M1: serialize+write under ONE lock (shared with [clear]/[clearAll])
                // so a forget can never be resurrected by an in-flight flush; an
                // empty table maps to key removal. See BigramStore.writeDirtyLanguages.
                synchronized(this) {
                    if (data.trigramMap.isEmpty()) {
                        storage.remove(storageKey(lang))
                    } else {
                        storage.putString(storageKey(lang), serialize(data))
                    }
                }
            } catch (e: Exception) {
                // L9: re-add so the persister's dirty-restore retry finds it.
                dirtyLanguages.add(lang)
                failure = e
            }
        }
        failure?.let { throw it }
    }

    /**
     * Serialize a language table to the persisted [FORMAT_VERSION] blob.
     * Caller holds the lock.
     */
    private fun serialize(data: LanguageTrigrams): String {
        val entries = JSONArray()
        data.trigramMap.values.flatten().forEach { entry ->
            entries.put(
                JSONObject().apply {
                    put("word1", entry.word1)
                    put("word2", entry.word2)
                    put("word3", entry.word3)
                    put("frequency", entry.frequency)
                    put("probability", entry.probability.toDouble())
                    put(KEY_LAST_SEEN, entry.lastSeen) // W3 recency (additive field)
                    put(KEY_GLOBAL_SEEN, entry.globalSeen) // language-wide recency (additive)
                }
            )
        }

        // ARC-080: the TRUE denominators, which the entry list cannot express once
        // MAX_TRIGRAMS_PER_PREFIX has dropped continuations. Only prefixes that still
        // have entries are written — see BigramStore.serialize for why the orphans
        // are dropped rather than persisted.
        val totals = JSONObject()
        for ((key, total) in data.prefixFrequencies) {
            if (data.trigramMap.containsKey(key)) totals.put(key, total)
        }

        return JSONObject().apply {
            put(KEY_VERSION, FORMAT_VERSION)
            put(KEY_ENTRIES, entries)
            put(KEY_TOTALS, totals)
            put(KEY_CLOCK, data.clock)
        }.toString()
    }

    /**
     * Load a persisted JSON blob into a language table. Invalid JSON falls back to empty.
     *
     * Accepts BOTH persisted formats (ARC-080): the v2 object, whose recorded
     * [LanguageTrigrams.prefixFrequencies] are restored verbatim, and the v1 bare
     * array written before ARC-080, whose denominators fall back to the sum of the
     * surviving entries exactly as they always did.
     */
    private fun loadInto(data: LanguageTrigrams, jsonString: String) {
        try {
            val entriesArray: JSONArray
            val persistedTotals: JSONObject?
            val persistedClock: Long
            when (val root = JSONTokener(jsonString).nextValue()) {
                is JSONArray -> {
                    entriesArray = root
                    persistedTotals = null
                    persistedClock = 0L
                }
                is JSONObject -> {
                    // Lenient rather than an exact version match, so a blob written by
                    // a future version still yields its entries.
                    entriesArray = root.optJSONArray(KEY_ENTRIES) ?: JSONArray()
                    persistedTotals = root.optJSONObject(KEY_TOTALS)
                    persistedClock = root.optLong(KEY_CLOCK, 0L)
                }
                else -> throw JSONException("unrecognized trigram blob root: ${root?.javaClass}")
            }

            data.trigramMap.clear()
            data.prefixFrequencies.clear()
            data.clock = 0L

            for (i in 0 until entriesArray.length()) {
                val obj = entriesArray.getJSONObject(i)
                val entry = TrigramEntry(
                    word1 = obj.getString("word1"),
                    word2 = obj.getString("word2"),
                    word3 = obj.getString("word3"),
                    frequency = obj.getInt("frequency"),
                    probability = obj.getDouble("probability").toFloat(),
                    lastSeen = obj.optInt(KEY_LAST_SEEN, UNKNOWN_LAST_SEEN),
                    globalSeen = obj.optLong(KEY_GLOBAL_SEEN, UNKNOWN_GLOBAL_SEEN)
                )
                val key = prefixKey(entry.word1, entry.word2)
                data.trigramMap.getOrPut(key) { mutableListOf() }.add(entry)
                // Sum of survivors — the v1 denominator, and the floor for the v2 one.
                data.prefixFrequencies[key] = BigramStore.saturatingAdd(data.prefixFrequencies[key] ?: 0, entry.frequency)
            }

            if (persistedTotals != null) {
                restoreTotals(data, persistedTotals)
            }

            // Pre-W3 blobs carry no recency: treat every entry as just seen.
            for ((key, list) in data.trigramMap) {
                val total = data.prefixFrequencies[key] ?: 0
                list.replaceAll { if (it.lastSeen == UNKNOWN_LAST_SEEN) it.copy(lastSeen = total) else it }
            }
            restoreClock(data, persistedClock)

            data.trigramMap.values.forEach { it.sortByDescending { e -> e.probability } }
        } catch (e: Exception) {
            data.trigramMap.clear()
            data.prefixFrequencies.clear()
            data.clock = 0L
        }
    }

    /**
     * Restore the language-wide clock (max of the persisted value and the newest entry tick,
     * so it stays monotonic) and stamp tick-less entries — every blob written before the clock
     * existed — as FRESH at that clock. Mirror of [BigramStore]'s `restoreClock`, which
     * documents why "fresh" is the right default. Loading-only; no lock needed.
     */
    private fun restoreClock(data: LanguageTrigrams, persistedClock: Long) {
        val newestTick = data.trigramMap.values.asSequence().flatten().maxOfOrNull { it.globalSeen } ?: 0L
        data.clock = maxOf(persistedClock, newestTick, 0L)
        val now = data.clock
        for (list in data.trigramMap.values) {
            list.replaceAll { if (it.globalSeen == UNKNOWN_GLOBAL_SEEN) it.copy(globalSeen = now) else it }
        }
    }

    /**
     * Replace the sum-of-survivors denominators with the persisted ones and
     * renormalize against them (ARC-080) — mirror of [BigramStore.restoreTotals],
     * including the clamp that stops a truncated or edited blob producing a
     * conditional probability above 1. Reached only from [loadInto] while the table
     * is still under construction ([loadLock], not yet published).
     */
    private fun restoreTotals(data: LanguageTrigrams, persistedTotals: JSONObject) {
        for ((key, entries) in data.trigramMap) {
            val survivorSum = data.prefixFrequencies[key] ?: 0
            val total = maxOf(persistedTotals.optInt(key, 0), survivorSum)

            data.prefixFrequencies[key] = total
            val renormalized = entries.map {
                it.copy(probability = TrigramEntry.calculateProbability(it.frequency, total))
            }
            entries.clear()
            entries.addAll(renormalized)
        }
    }

    /**
     * Export one language's trigram data as a JSON string for backup (ARC-022).
     *
     * Same array-of-objects shape [serialize] persists, pretty-printed — the mirror of
     * [BigramStore.exportToJson]. Consumed by `BackupRestoreManager.buildDictionariesJson`
     * under the `learned_trigrams_by_language` key.
     */
    fun exportToJson(language: String): String {
        synchronized(this) {
            val json = JSONArray()
            forLanguage(language).trigramMap.values.flatten().forEach { entry ->
                json.put(
                    JSONObject().apply {
                        put("word1", entry.word1)
                        put("word2", entry.word2)
                        put("word3", entry.word3)
                        put("frequency", entry.frequency)
                        put("probability", entry.probability.toDouble())
                    }
                )
            }
            return json.toString(2) // Pretty print with 2-space indent (matches BigramStore)
        }
    }

    /**
     * Import trigram data for one language from a JSON string (ARC-022).
     *
     * IMPORT WINS, exactly like [BigramStore.importFromJson] (Saga r32, 2026-11-29: re-importing
     * a backup used to ADD its counts and doubled every learned triple): a triple the payload
     * carries takes the payload's count, one only this store knows is kept, payload rows that
     * normalize to the same triple are summed first, an existing entry keeps its own recency and
     * a new one counts as seen now. Conditional probabilities are then recomputed against the
     * adjusted prefix totals and both caps ([MAX_TRIGRAMS_PER_PREFIX], [MAX_TOTAL_TRIGRAMS]) are
     * re-enforced. Importing the same backup again changes nothing.
     *
     * Applies the same record-time guards as [recordTrigram] so a hand-edited or hostile
     * backup cannot inject entries the learning path would never produce: empty words are
     * dropped, non-positive frequencies are dropped, and `word2 == word3` self-references
     * are dropped.
     *
     * Entries are validated one at a time BEFORE any mutation: a malformed entry (not an
     * object, a missing word, a non-numeric frequency) is skipped like a guard-rejected one,
     * and every valid entry is merged, re-normalized and checkpointed. A payload that is not a
     * JSON array at all changes nothing — an absent/garbage section must never fail an import.
     *
     * @return the number of entries merged, so the backup restore can report entries it did
     *   not restore (audit M2, 2026-10-20; this used to return nothing).
     */
    fun importFromJson(language: String, jsonString: String): Int {
        val lang = BigramStore.normalizeLanguage(language)
        val json = try {
            JSONArray(jsonString)
        } catch (e: JSONException) {
            return 0
        }
        val accepted = ArrayList<Pair<Triple<String, String, String>, Int>>(json.length())
        for (i in 0 until json.length()) {
            val obj = json.optJSONObject(i) ?: continue
            val parsed = try {
                Triple(
                    TrigramEntry.normalizeWord(obj.getString("word1")),
                    TrigramEntry.normalizeWord(obj.getString("word2")),
                    TrigramEntry.normalizeWord(obj.getString("word3")),
                ) to obj.getInt("frequency")
            } catch (e: JSONException) {
                continue
            }
            val (words, frequency) = parsed
            val (w1, w2, w3) = words
            if (w1.isEmpty() || w2.isEmpty() || w3.isEmpty() || frequency <= 0) continue
            if (w2 == w3) continue // Same guard recordTrigram applies
            // Clamp a huge count (review 2026-11-14: Int.MAX_VALUE entries summed negative).
            accepted += words to frequency.coerceAtMost(BigramStore.MAX_IMPORTED_FREQUENCY)
        }
        if (accepted.isEmpty()) return 0
        // One count per triple: payload rows that normalize to the same triple are summed.
        val imported = LinkedHashMap<Triple<String, String, String>, Int>(accepted.size)
        for ((words, frequency) in accepted) {
            imported[words] = BigramStore.saturatingAdd(imported[words] ?: 0, frequency)
                .coerceAtMost(BigramStore.MAX_IMPORTED_FREQUENCY)
        }
        val data = forLanguage(lang)

        synchronized(this) {
            mutationVersion++
            for ((words, frequency) in imported) {
                val (w1, w2, w3) = words
                val key = prefixKey(w1, w2)
                val entries = data.trigramMap.getOrPut(key) { mutableListOf() }
                val existing = entries.find { it.word3 == w3 }
                // Import wins: the prefix total moves by the difference to the stored count.
                data.prefixFrequencies[key] = BigramStore.importWinsTotal(
                    data.prefixFrequencies[key] ?: 0, existing?.frequency ?: 0, frequency
                )
                if (existing != null) {
                    entries.remove(existing)
                    entries.add(existing.copy(frequency = frequency))
                } else {
                    // A new entry counts as seen NOW (backup payload has no recency):
                    // the prefix total, and the language clock's current tick.
                    val seen = data.prefixFrequencies[key] ?: 0
                    entries.add(TrigramEntry(w1, w2, w3, frequency, 0f, lastSeen = seen, globalSeen = data.clock))
                }
            }

            // Enforce the per-prefix budget, then recompute probabilities against the
            // merged prefix totals.
            for ((key, entries) in data.trigramMap) {
                val total = data.prefixFrequencies[key] ?: continue
                ContinuationBudget.enforce(
                    entries, null, total, CONTINUATION_LIMITS,
                    frequencyOf = { it.frequency }, lastSeenOf = { it.lastSeen }
                )
                val recomputed = entries.map {
                    it.copy(probability = TrigramEntry.calculateProbability(it.frequency, total))
                }
                entries.clear()
                entries.addAll(recomputed)
                entries.sortByDescending { it.probability }
            }
            pruneIfNeeded(data)
        }

        dirtyLanguages.add(lang)
        persister.markDirty()
        // Synchronous checkpoint: an import is a user-initiated bulk write that must
        // survive process death immediately (same rationale as BigramStore.importFromJson).
        persister.flush()
        return accepted.size
    }
}
