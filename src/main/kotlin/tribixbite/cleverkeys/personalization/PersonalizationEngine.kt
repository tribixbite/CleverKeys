package tribixbite.cleverkeys.personalization

import android.content.Context
import android.util.Log

/**
 * Personalization engine for adaptive word prediction.
 *
 * Coordinates user vocabulary tracking and personalized scoring to improve prediction
 * accuracy based on individual typing patterns. Integrates with WordPredictor to boost
 * predictions for frequently used words.
 *
 * Features:
 * - Automatic learning from user's typing behavior
 * - Frequency-based and recency-based scoring
 * - Privacy-preserving (all data stored locally)
 * - Configurable learning aggression levels
 * - Automatic cleanup of stale data
 *
 * Example:
 * ```kotlin
 * val engine = PersonalizationEngine(context)
 * engine.setEnabled(true)
 * engine.setLearningAggression(LearningAggression.BALANCED)
 *
 * // During typing:
 * engine.recordWordTyped("kotlin")
 *
 * // During prediction:
 * val boost = engine.getPersonalizationBoost("kotlin") // 0.0-4.0
 * ```
 */
class PersonalizationEngine(private val context: Context) {
    companion object {
        private const val TAG = "PersonalizationEngine"

        // SharedPreferences keys
        private const val PREFS_NAME = "personalization_settings"
        private const val PREF_ENABLED = "personalization_enabled"
        private const val PREF_AGGRESSION = "learning_aggression"

        // Boost multipliers based on aggression level
        private const val CONSERVATIVE_MULTIPLIER = 0.5f
        private const val BALANCED_MULTIPLIER = 1.0f
        private const val AGGRESSIVE_MULTIPLIER = 1.5f
    }

    /**
     * Learning aggression levels determine how strongly personalization affects predictions.
     *
     * - CONSERVATIVE: 50% of calculated boost (subtle personalization)
     * - BALANCED: 100% of calculated boost (recommended default)
     * - AGGRESSIVE: 150% of calculated boost (strong personalization)
     */
    enum class LearningAggression(val multiplier: Float) {
        CONSERVATIVE(CONSERVATIVE_MULTIPLIER),
        BALANCED(BALANCED_MULTIPLIER),
        AGGRESSIVE(AGGRESSIVE_MULTIPLIER)
    }

    // User vocabulary tracker — process-wide singleton (2026-08-06 persistence fix:
    // per-engine instances over the same prefs file clobbered each other's saves)
    private val vocabulary: UserVocabulary = UserVocabulary.getInstance(context)

    // Settings
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var enabled: Boolean = prefs.getBoolean(PREF_ENABLED, true)

    /**
     * May the BOOST be read (learning-toggle audit G3, 2026-11-29)? Separate from [enabled], which
     * since then gates RECORDING only: a user who turned learning off can keep the boost from
     * what was learned. Synced by `WordPredictor.setConfig` (either "use learned data" switch on);
     * each call site also applies its own switch and the field. False until that first sync, so
     * an engine nobody configured boosts nothing.
     */
    @Volatile
    private var boostEnabled: Boolean = false
    private var aggression: LearningAggression = storedAggression()

    /**
     * The stored aggression, or BALANCED when it is absent, unknown (a newer build's value, a
     * hand-edited file) or not a string. `valueOf` used to throw here and take the whole engine
     * down with it (review 2026-11-14, pre-existing).
     */
    private fun storedAggression(): LearningAggression {
        val stored = try {
            prefs.getString(PREF_AGGRESSION, null)
        } catch (e: ClassCastException) {
            null
        }
        return LearningAggression.values().firstOrNull { it.name == stored } ?: LearningAggression.BALANCED
    }

    init {
        Log.d(TAG, "PersonalizationEngine initialized (enabled=$enabled, aggression=$aggression)")
    }

    /**
     * Enable or disable personalization.
     *
     * When disabled, no learning occurs. The boost is read under its own flag since 2026-11-29
     * ([setBoostEnabled]).
     *
     * SESSION-ONLY (L8, review 2026-08-06): the caller passes the master-ANDed
     * result of the real preferences (`WordPredictor.setConfig` →
     * `LearningGate.canLearnPersonalization`), so persisting it here rewrote a
     * REDUNDANT derived source of truth into `personalization_enabled` — e.g.
     * master-off froze the engine pref at `false` even after the user re-enabled
     * the master. The engine flag now lives in RAM only; the persisted pref is
     * kept solely as the conservative initial state until the first setConfig sync.
     */
    fun setEnabled(enabled: Boolean) {
        this.enabled = enabled
        Log.d(TAG, "Personalization enabled=$enabled (session-only)")
    }

    /** Session-only read gate for [getPersonalizationBoost] / [explainBoost]; see [boostEnabled]. */
    fun setBoostEnabled(enabled: Boolean) {
        boostEnabled = enabled
    }

    /**
     * Check if personalization is enabled.
     */
    fun isEnabled(): Boolean = enabled

    /**
     * Set learning aggression level.
     *
     * Controls how strongly personalization affects prediction scores.
     */
    fun setLearningAggression(aggression: LearningAggression) {
        this.aggression = aggression
        prefs.edit().putString(PREF_AGGRESSION, aggression.name).apply()
        Log.d(TAG, "Learning aggression set to $aggression")
    }

    /**
     * Get current learning aggression level.
     */
    fun getLearningAggression(): LearningAggression = aggression

    /**
     * Record that the user typed a word.
     *
     * If personalization is enabled, adds/updates the word in user vocabulary.
     * No-op if personalization is disabled.
     */
    private var lastIncrementReceipt: UserVocabulary.IncrementReceipt? = null

    fun recordWordTyped(word: String, timestamp: Long = System.currentTimeMillis()) {
        lastIncrementReceipt = null
        lastIncrementReceipt = recordWordTypedWithReceipt(word, timestamp)
    }

    internal fun latestIncrementReceipt(): UserVocabulary.IncrementReceipt? = lastIncrementReceipt

    internal fun recordWordTypedWithReceipt(
        word: String, timestamp: Long = System.currentTimeMillis()
    ): UserVocabulary.IncrementReceipt? {
        if (!enabled || word.length < 2) return null
        return vocabulary.recordWordUsageWithReceipt(word, timestamp)
    }

    // The predictor acquires context-store locks before this vocabulary lock. No editor calls
    // are made under these locks; they only protect validation and in-memory learning updates.
    internal fun learningLock(): Any = vocabulary

    internal fun receiptVersion(): Long = vocabulary.receiptVersion()

    internal fun isReceiptCurrent(receipt: UserVocabulary.IncrementReceipt): Boolean =
        vocabulary.isReceiptCurrent(receipt)

    internal fun rollbackReceipt(receipt: UserVocabulary.IncrementReceipt): Boolean =
        enabled && vocabulary.rollbackReceipt(receipt)

    /**
     * Inverse of [recordWordTyped] for a commit the user rejected (swipe replaced from the
     * bar, backspace undo, autocorrect undo — `WordPredictor.rollbackCommittedWord`).
     * No-op while disabled, mirroring the record: a word whose record was suppressed is
     * never decremented.
     *
     * @return true if one usage was removed
     */
    fun unrecordWordTyped(word: String): Boolean {
        if (!enabled) return false
        if (word.isEmpty() || word.length < 2) return false
        return vocabulary.unrecordWordUsage(word)
    }

    /**
     * Record multiple words typed in sequence.
     *
     * Convenience method for batch recording.
     */
    fun recordWordsTyped(words: List<String>, timestamp: Long = System.currentTimeMillis()) {
        if (!enabled) {
            return
        }

        words.forEach { word ->
            recordWordTyped(word, timestamp)
        }
    }

    /**
     * Get personalization boost for a word.
     *
     * Returns:
     * - 0.0 if personalization is disabled
     * - 0.0 if word is not in user vocabulary
     * - 0.0-6.0 based on usage frequency, recency, and aggression level
     *
     * Boost calculation:
     * 1. Base boost = vocabulary.getPersonalizationBoost(word) // 0.0-4.0
     * 2. Adjusted boost = base boost * aggression.multiplier
     * 3. Return adjusted boost
     */
    fun getPersonalizationBoost(
        word: String,
        currentTime: Long = System.currentTimeMillis()
    ): Float {
        if (!boostEnabled) {
            return 0.0f
        }

        val baseBoost = vocabulary.getPersonalizationBoost(word, currentTime)
        return baseBoost * aggression.multiplier
    }

    /**
     * Check if a word is in the user's vocabulary.
     */
    fun hasWord(word: String): Boolean {
        return vocabulary.hasWord(word)
    }

    /**
     * Get usage statistics for a word.
     */
    fun getWordUsage(word: String): UserWordUsage? {
        return vocabulary.getWordUsage(word)
    }

    /**
     * Get top N most frequently used words.
     */
    fun getTopWords(limit: Int = 100): List<UserWordUsage> {
        return vocabulary.getTopWords(limit)
    }

    /**
     * Get vocabulary size.
     */
    fun getVocabularySize(): Int {
        return vocabulary.size()
    }

    /**
     * Clean up stale words from vocabulary.
     *
     * Returns number of words removed.
     */
    fun cleanupStaleWords(): Int {
        return vocabulary.cleanupStaleWords()
    }

    /**
     * Clear all personalization data.
     *
     * Useful for user privacy reset or testing.
     */
    fun clearAllData() {
        vocabulary.clearAll()
        Log.d(TAG, "All personalization data cleared")
    }

    /**
     * Remove a single word from the user's learned vocabulary
     * (learned-data manager per-word delete).
     *
     * @return true if the word was present and removed
     */
    fun removeWord(word: String): Boolean {
        return vocabulary.removeWord(word)
    }

    /**
     * Checkpoint learned vocabulary to persistent storage (async flush of the
     * debounced write-back). No-op when clean. Called from lifecycle boundaries.
     */
    fun persist() {
        vocabulary.requestFlush()
    }

    /**
     * Export personalization data to JSON.
     */
    fun exportData(): String {
        return vocabulary.exportToJson()
    }

    /**
     * Import personalization data from JSON.
     *
     * Returns number of words imported.
     */
    fun importData(json: String): Int {
        return vocabulary.importFromJson(json)
    }

    /**
     * Get statistics about personalization.
     */
    fun getStats(): PersonalizationStats {
        val vocabStats = vocabulary.getStats()

        return PersonalizationStats(
            enabled = enabled,
            aggression = aggression,
            vocabularySize = vocabStats.totalWords,
            averageUsageCount = vocabStats.averageUsageCount,
            mostUsedWord = vocabStats.mostUsedWord,
            recentlyUsedCount = vocabStats.recentlyUsedCount
        )
    }

    /**
     * Get detailed explanation of boost calculation for a word (for debugging).
     */
    fun explainBoost(word: String, currentTime: Long = System.currentTimeMillis()): BoostExplanation {
        if (!boostEnabled) {
            return BoostExplanation(
                word = word,
                enabled = false,
                inVocabulary = false,
                usageCount = 0,
                frequencyScore = 0.0f,
                recencyScore = 0.0f,
                baseBoost = 0.0f,
                aggression = null,
                aggressionMultiplier = 0.0f,
                finalBoost = 0.0f,
                explanation = "Personalization is disabled"
            )
        }

        val usage = vocabulary.getWordUsage(word)

        if (usage == null) {
            return BoostExplanation(
                word = word,
                enabled = true,
                inVocabulary = false,
                usageCount = 0,
                frequencyScore = 0.0f,
                recencyScore = 0.0f,
                baseBoost = 0.0f,
                aggression = aggression,
                aggressionMultiplier = aggression.multiplier,
                finalBoost = 0.0f,
                explanation = "Word not in user vocabulary"
            )
        }

        val frequencyScore = usage.getFrequencyScore()
        val recencyScore = usage.getRecencyScore(currentTime)
        val baseBoost = usage.getPersonalizationBoost(currentTime)
        val finalBoost = baseBoost * aggression.multiplier

        val explanation = buildString {
            append("Used ${usage.usageCount} times\n")
            append("Frequency score: ${"%.2f".format(frequencyScore)}\n")
            append("Recency score: ${"%.2f".format(recencyScore)}\n")
            append("Base boost: ${"%.2f".format(baseBoost)}\n")
            append("Aggression: $aggression (${aggression.multiplier}x)\n")
            append("Final boost: ${"%.2f".format(finalBoost)}")
        }

        return BoostExplanation(
            word = word,
            enabled = true,
            inVocabulary = true,
            usageCount = usage.usageCount,
            frequencyScore = frequencyScore,
            recencyScore = recencyScore,
            baseBoost = baseBoost,
            aggression = aggression,
            aggressionMultiplier = aggression.multiplier,
            finalBoost = finalBoost,
            explanation = explanation
        )
    }
}

/**
 * Statistics about personalization engine.
 */
data class PersonalizationStats(
    val enabled: Boolean,
    val aggression: PersonalizationEngine.LearningAggression,
    val vocabularySize: Int,
    val averageUsageCount: Double,
    val mostUsedWord: UserWordUsage?,
    val recentlyUsedCount: Int
) {
    override fun toString(): String {
        return buildString {
            append("PersonalizationStats(\n")
            append("  enabled=$enabled\n")
            append("  aggression=$aggression\n")
            append("  vocabularySize=$vocabularySize\n")
            append("  averageUsageCount=${"%.1f".format(averageUsageCount)}\n")
            append("  mostUsedWord=${mostUsedWord?.word} (${mostUsedWord?.usageCount} uses)\n")
            append("  recentlyUsedCount=$recentlyUsedCount\n")
            append(")")
        }
    }
}

/**
 * Detailed explanation of boost calculation for debugging.
 */
data class BoostExplanation(
    val word: String,
    val enabled: Boolean,
    val inVocabulary: Boolean,
    val usageCount: Int,
    val frequencyScore: Float,
    val recencyScore: Float,
    val baseBoost: Float,
    val aggression: PersonalizationEngine.LearningAggression?,
    val aggressionMultiplier: Float,
    val finalBoost: Float,
    val explanation: String
) {
    override fun toString(): String {
        return "BoostExplanation for '$word':\n$explanation"
    }
}
