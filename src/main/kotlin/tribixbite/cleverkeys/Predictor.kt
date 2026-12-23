package tribixbite.cleverkeys

import android.content.Context
import tribixbite.cleverkeys.contextaware.ContextContinuation
import tribixbite.cleverkeys.personalization.BoostExplanation
import tribixbite.cleverkeys.swipe.SwipeContextRescorer

/** An opaque, process-local identity for one committed word; never reconstructed from its spelling. */
class LearningCommit internal constructor(
    internal val owner: Any, internal val id: Long, internal val epoch: Long
)

/** An applied context-only replacement also returns a fresh handle when learning is disabled. */
sealed interface LearningCommitReplacement {
    data class Applied(val commit: LearningCommit) : LearningCommitReplacement
    data object Invalidated : LearningCommitReplacement
}

/**
 * The word-prediction contract the IME actually consumes (ARC-048 / 5-architecture.md R6).
 *
 * [WordPredictor] is a 2,600-line concrete class that used to implement nothing, so no
 * consumer could be exercised against a stand-in and every test that wanted a predictor had
 * to load a real dictionary on a real device. This interface is the beachhead: it is
 * deliberately NOT "every public member of WordPredictor" — it is exactly the surface the
 * consumers call, derived from
 *
 * ```
 * rg -o 'predictor\??\.\w+|wordPredictor\??\.\w+' SuggestionHandler.kt PredictionCoordinator.kt \
 *    Keyboard2View.kt
 * ```
 * (DictionaryManager was a fourth caller until ARC-079 deleted its predictor cache.)
 *
 * Anything WordPredictor exposes that no consumer calls (scoring internals, dictionary
 * bookkeeping, `isReady`, the `signalReloadNeeded` companion) stays off the interface on
 * purpose: widening it later is cheap, narrowing it is not.
 *
 * The members are grouped by the phase that calls them, because the phases have different
 * lifetimes and a fake usually only needs one group:
 *
 * | Group | Called by | Notes |
 * |---|---|---|
 * | Lifecycle | `PredictionCoordinator` | dictionary load/unload, persistence, teardown |
 * | Query | `SuggestionHandler` | per-keystroke; must be cheap |
 * | Context/learning | `SuggestionHandler` | word commit, undo, sentence boundary |
 * | Next word | `SuggestionHandler` → `NextWordPredictor` | learned + shipped-seed continuations |
 * | Provenance | `SuggestionHandler` (inspection sheet) | debug/explain only, nullable |
 *
 * Default argument values live HERE rather than on the override: Kotlin forbids an override
 * from restating a default, and callers that omit the argument resolve it through this
 * declaration, so behaviour is unchanged for both interface-typed and `WordPredictor`-typed
 * receivers.
 *
 * Implemented by [WordPredictor] (production) — pinned by `PredictorContractTest`.
 */
interface Predictor {

    // ---- Lifecycle -------------------------------------------------------------------

    /** Push the live [Config]; also re-syncs the personalization/learning master gates. */
    fun setConfig(config: Config)

    /** Load [language]'s primary dictionary off the caller's thread; [callback] on completion. */
    fun loadDictionaryAsync(context: Context, language: String, callback: Runnable?)

    /**
     * Load [language]'s secondary dictionary off the caller's thread; [callback] on the main
     * thread when the attempt finishes (whether or not a dictionary was loaded).
     *
     * Issue #179: this replaced the blocking `loadSecondaryDictionary(...): Boolean` on the
     * interface — the only consumers were `PredictionCoordinator`'s IME-create and pref-change
     * paths, both on the MAIN thread, and for a multilang user with an imported language pack
     * the blocking form parsed the whole pack inside `onCreate`. `"none"`/empty unloads
     * immediately (a pair of field writes), preserving the old call's toggle-off semantics.
     */
    fun loadSecondaryDictionaryAsync(language: String, callback: Runnable? = null)

    /** Drop the secondary dictionary and its index (memory reclaim on language switch). */
    fun unloadSecondaryDictionary()

    /** @return true while a dictionary load is in flight — suggestions are not meaningful yet. */
    fun isLoading(): Boolean

    /** Re-read the user's custom words / disabled words after an external edit. */
    fun reloadCustomAndUserWords()

    /** Flush learned data (context LM bigrams + personalization) to disk. */
    fun persistLearnedData()

    /** Detach the UserDictionary observer — call before dropping the instance. */
    fun stopObservingDictionaryChanges()

    /** Terminal lifecycle release; implementations with background loads must cancel them. */
    fun shutdown() = stopObservingDictionaryChanges()

    // ---- Query -----------------------------------------------------------------------

    /** Rank dictionary candidates for the typed [keySequence] under [context]. */
    fun predictWordsWithContext(
        keySequence: String,
        context: List<String>
    ): WordPredictor.PredictionResult

    /** Best-effort single-word correction of [typedWord]; returns [typedWord] when none applies. */
    fun autoCorrect(typedWord: String): String

    /**
     * [autoCorrect] of a word that follows [previousWord] in its sentence, which may decide between
     * two plausible corrections. An implementation without a language model ignores it.
     */
    fun autoCorrectAfter(typedWord: String, previousWord: String): String = autoCorrect(typedWord)

    /** @return true if [word] is in the loaded (primary or secondary) dictionary. */
    fun isInDictionary(word: String): Boolean

    /**
     * [isInDictionary] for a caller that knows the active field's incognito flag. Since D2
     * (2026-11-29) no learned signal admits a word, so the flag no longer changes the answer; the
     * overload stays for its callers.
     */
    fun isInDictionary(word: String, fieldAllowsPersonalizedLearning: Boolean): Boolean

    /**
     * THE combined-dictionary predicate (D2/D5, 2026-11-29; [LearnableWordPolicy]): [word] is a
     * word of the active dictionaries right now — bundled, custom and Android user-dictionary
     * words of the primary and the loaded secondary language, minus disabled words, with the
     * apostrophe and hyphen rules. Every learn path records only such words, and learned data
     * about a word is used only while this holds.
     */
    fun isInCombinedDictionary(word: String): Boolean

    /** @return true if the user has explicitly disabled [word] from suggestions. */
    fun isWordDisabled(word: String): Boolean

    /**
     * [isWordDisabled] for a word of [language]: the primary's list for the loaded dictionary's
     * language, the loaded secondary's (with the primary's) for the secondary, else that
     * language's stored list. Live: [reloadDisabledWords] refreshes every set it reads.
     */
    fun isWordDisabled(word: String, language: String): Boolean = isWordDisabled(word)

    /**
     * Re-read the disabled words of the primary and the loaded secondary language now (the
     * service's preference listener calls it for any `disabled_words_<lang>` change).
     */
    fun reloadDisabledWords() {}

    /** Restore user-dictionary casing ("iPhone", proper nouns) over lowercase storage forms. */
    fun applyUserWordCaseToList(words: List<String>): List<String>

    // ---- Context / learning ----------------------------------------------------------

    /**
     * Record a committed [word] as context, and learn from it when the field permits.
     * [fieldAllowsPersonalizedLearning] is the per-field incognito gate, NOT the master pref.
     */
    fun addWordToContext(word: String?, fieldAllowsPersonalizedLearning: Boolean = true)

    /** Capture immediately after [addWordToContext]; later commits supersede this identity. */
    fun latestLearningCommit(): LearningCommit? = null

    /** Advisory check only; [replaceLearningCommit] validates again under the learning-store locks. */
    fun canReplaceLearningCommit(
        commit: LearningCommit, fieldAllowsPersonalizedLearning: Boolean = true
    ): Boolean = false

    /** Replace the exact latest commit once, without searching the context window by word. */
    fun replaceLearningCommit(
        commit: LearningCommit, replacement: String, fieldAllowsPersonalizedLearning: Boolean = true
    ): LearningCommitReplacement = LearningCommitReplacement.Invalidated

    /**
     * Undo the exact latest commit's learn once, restoring the learn window to what it was
     * before it, when [commit] is still the newest commit and no store changed since. True when
     * the learn was reversed; false (nothing touched) for any other handle.
     */
    fun rollbackLearningCommit(
        commit: LearningCommit, fieldAllowsPersonalizedLearning: Boolean = true
    ): Boolean = false

    /**
     * The secondary language Auto-Detect has actually switched the NEXT-WORD language to, or
     * null while the next-word language is the loaded primary's (or detection is not running).
     * Decides which personal-dictionary list a word added from the bar goes to.
     */
    fun autoDetectedSecondaryLanguage(): String? = null

    /**
     * The typing mappings' cross-language contraction demotions (audit A.1): the alias rewrite of
     * autocorrect obeys them. No-op for a predictor without contraction aliases.
     */
    fun setContractionDemotions(demotions: ContractionDemotions?) {}

    /**
     * [word] is a French / Italian elision of an active language exactly as typed (`qu'à`,
     * `l'œil`, `dell'anno`): its clitic is in the language's closed set and the rest is a word of
     * that language ([ElisionRule], audit A.4). False for a predictor without that knowledge.
     */
    fun isKnownElision(word: String): Boolean = false

    /**
     * The languages autocorrect may correct into: the loaded dictionary's and the loaded
     * secondary's, as base subtags (`autocorrect/CorrectionTargets.kt`). Empty means "not known"
     * (a predictor without dictionaries); callers read that as English, the behaviour before.
     */
    fun correctionLanguages(): Set<String> = emptySet()

    /**
     * An identity that changes whenever what [autoCorrect] corrects into may have changed: a
     * dictionary load, a secondary load or unload (pre-tag audit P5, 2026-12-02). Part of the
     * space-commit memo's key with [correctionLanguages] in order, so neither a primary/secondary
     * swap nor a same-language reload serves an older correction. Null: not tracked.
     */
    fun correctionStateToken(): Any? = null

    /** A new input session started (a new field, or the app restarted its input). */
    fun onInputSessionChanged() {}

    /**
     * Does the learn window end with [word]? A rollback that takes it from the live window leaves
     * the window as the editor's text before it, so the window need not be closed.
     */
    fun learnWindowEndsWith(word: String): Boolean = false

    /** The learn window's last word (lowercase), or null when it is empty. */
    fun learnWindowLastWord(): String? = null

    /** Undo a learn performed by [addWordToContext] (autocorrect reverted by the user). */
    fun rollbackCommittedWord(word: String, fieldAllowsPersonalizedLearning: Boolean = true)

    /** Clear the rolling context window (input-session boundary). */
    fun clearContext()

    /** Mark a sentence boundary so the next word is not conditioned on the previous one. */
    fun onSentenceBoundary()

    /**
     * The learn window may be another field's: close it like a sentence boundary AND forget the
     * commit records, so no later rollback can reach that field's learning.
     */
    fun forgetLearnWindow() = onSentenceBoundary()

    /** Reset transient prediction state without touching learned data. */
    fun reset()

    // ---- Next word -------------------------------------------------------------------

    /** Learned continuations of [contextWords]; empty when the learning gates are closed. */
    fun getNextWordCandidates(
        contextWords: List<String>,
        maxResults: Int = 10
    ): List<ContextContinuation>

    /** Shipped (not learned) continuations used only to fill slots the learned store could not. */
    fun getStaticNextWordSeed(
        contextWords: List<String>,
        maxResults: Int
    ): List<StaticBigramSeed.Continuation>

    /** Personalization boost (0..6) for [word]; 0 when personalization is off or unknown. */
    fun getPersonalizationBoostFor(word: String): Float

    /** Per-word context evidence for swipe rescoring; null when the gates are closed or cold. */
    fun getSwipeContextEvidence(
        words: List<String>,
        contextWords: List<String>
    ): List<SwipeContextRescorer.Evidence>?

    // ---- Provenance (inspection sheet) -----------------------------------------------

    /** Score breakdown for the suggestion inspection sheet; null when unavailable. */
    fun explainScore(word: String, keySequence: String, context: List<String>): ScoreBreakdown?

    /** Personalization breakdown for the inspection sheet; null when unavailable. */
    fun explainPersonalization(word: String): BoostExplanation?

    // ---- Active field (learned-data reads) --------------------------------------------

    /**
     * The active field's facts the learned-data READ gate needs (learning-toggle audit G3,
     * 2026-11-29; [LearningGate.canReadLearned]): whether it allows personalized learning (false =
     * a private / incognito field) and whether it is a password field. Pushed by
     * `SuggestionHandler` at every field start. Until the first push the field counts as an
     * ordinary one. Default: ignored (a predictor without learned stores).
     */
    fun setLearnedReadField(fieldAllowsPersonalizedLearning: Boolean, passwordField: Boolean) {}
}
