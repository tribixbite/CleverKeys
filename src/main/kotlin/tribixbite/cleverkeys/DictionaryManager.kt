package tribixbite.cleverkeys

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.Locale

/**
 * The active prediction language and the user's custom words for it.
 *
 * v1.2.2: Uses same storage as CustomDictionarySource (custom_words_{lang} in DirectBootAwarePreferences)
 * so words added here appear in Dictionary Manager UI and can be deleted.
 *
 * ## What this class is NOT (ARC-079, 2026-08-29)
 *
 * It used to also keep a per-language [WordPredictor] cache, retaining one predictor for each
 * of the up-to-4 configured language slots so a slot toggle would not pay an async reload.
 * Each of those predictors loaded a **full dictionary** — the same ~5-10 MB
 * `PredictionCoordinator` had already loaded for the language actually being typed in — and
 * **no consumer ever read a prediction out of them**: nothing here handed a predictor out, and
 * every consumer gets theirs from `PredictionCoordinator.getWordPredictor()`. The cache's only
 * readers were its own bookkeeping (`isLoading`/`flushLearnedData`/`cleanup`) plus a
 * `preloadLanguages()` with zero callers. It also started a redundant UserDictionary
 * ContentObserver per cached language.
 *
 * The learned data those predictors appeared to protect is not per-instance: `ContextModel`
 * goes through `BigramStore`/`TrigramStore.getInstance`, and `PersonalizationEngine` through
 * `UserVocabulary.getInstance` — process singletons. So the coordinator's single predictor
 * flushes exactly the same stores, and the deletion loses no user learning. See
 * `PredictionCoordinatorLifecycleTest` for the surviving flush/teardown contract and
 * `LearningWiringDriftTest` for the residency pin that keeps a predictor out of this class.
 */
class DictionaryManager(private val context: Context) {

    // Use DirectBootAwarePreferences for consistency with CustomDictionarySource
    private val prefs: SharedPreferences = DirectBootAwarePreferences.get_shared_preferences(context)
    private val gson = Gson()
    // Replaced, never changed ([mutateUserWords]): the prediction worker reads both without a lock.
    @Volatile private var userWords: Set<String> = emptySet()
    @Volatile private var currentLanguage: String = "en"

    /** The case-folded [folded] view of the exact set [source]. */
    private class FoldedUserWords(val source: Set<String>, val folded: Set<String>)

    /**
     * Case-folded shadow of [userWords] — a READ-SIDE view, never the storage.
     *
     * [userWords] keeps exact, case-sensitive membership: a user who added both `Foo` and `foo`
     * owns two entries, removing one leaves the other, and both persist verbatim. This view
     * exists so [isUserWordIgnoringCase] can answer "did the user claim ANY casing of this
     * string?" as a set lookup, without changing what is stored, added, removed or written back.
     *
     * It names the set it was made from, so it is stale as soon as [mutateUserWords] publishes
     * another one, even when a reader stores it after that. `null` means "not computed", which is
     * also the state of a freshly allocated instance.
     */
    @Volatile private var foldedUserWordsCache: FoldedUserWords? = null

    init {
        // Pre-v1.1.86 GLOBAL custom_words/disabled_words → the per-language `_en` keys.
        // Re-homed here 2026-08-18: this ran inside OptimizedVocabulary's load, which is
        // being deleted with the neural engine. It must run BEFORE migrateLegacyCustomWords
        // below, because that one CREATES custom_words_<lang> and this one skips whenever
        // custom_words_en already exists — reversing the order would strand every
        // pre-v1.1.86 user's custom and disabled words. Idempotent (version-flagged).
        LanguagePreferenceKeys.migrateToLanguageSpecific(prefs)

        // Migrate legacy custom words BEFORE loading (one-time migration)
        migrateLegacyCustomWords()
        setLanguage(Locale.getDefault().language)
        loadUserWords()
    }

    /**
     * Migrate custom words from legacy storage format to new format.
     *
     * Legacy format (pre-v1.2.2):
     *   - SharedPreferences file: "user_dictionary"
     *   - Key: "user_words"
     *   - Format: StringSet
     *
     * New format (v1.2.2+):
     *   - SharedPreferences: DirectBootAwarePreferences
     *   - Key: "custom_words_{lang}" (e.g., "custom_words_en")
     *   - Format: JSON map {"word": frequency}
     *
     * This migration runs once and clears the legacy data after successful migration.
     */
    private fun migrateLegacyCustomWords() {
        try {
            val legacyPrefs = context.getSharedPreferences("user_dictionary", Context.MODE_PRIVATE)
            val legacyWords = legacyPrefs.getStringSet("user_words", null)

            if (legacyWords.isNullOrEmpty()) {
                // No legacy data to migrate
                return
            }

            Log.i(TAG, "Found ${legacyWords.size} legacy custom words to migrate")

            // Migrate to the default language (usually "en", but use system locale)
            val migrationLang = Locale.getDefault().language
            val targetKey = LanguagePreferenceKeys.customWordsKey(migrationLang)

            // Load any existing words in the new format
            val existingJson = prefs.getString(targetKey, null)
            val existingWords: MutableMap<String, Int> = if (existingJson != null) {
                try {
                    val type = object : TypeToken<MutableMap<String, Int>>() {}.type
                    gson.fromJson(existingJson, type) ?: mutableMapOf()
                } catch (e: Exception) {
                    mutableMapOf()
                }
            } else {
                mutableMapOf()
            }

            // Merge legacy words (don't overwrite existing words with same key)
            var migratedCount = 0
            for (word in legacyWords) {
                if (!existingWords.containsKey(word)) {
                    // Wave U2: user-added words default to the top of the 1..255
                    // stored scale — the legacy set had no frequencies, and these
                    // are words the user explicitly claimed.
                    existingWords[word] = UserWordFrequency.DEFAULT
                    migratedCount++
                }
            }

            // Save merged words to new format
            prefs.edit()
                .putString(targetKey, gson.toJson(existingWords))
                .apply()

            // Clear legacy data after successful migration
            legacyPrefs.edit()
                .remove("user_words")
                .apply()

            Log.i(TAG, "Migrated $migratedCount legacy words to '$targetKey' (${existingWords.size} total)")

        } catch (e: Exception) {
            Log.e(TAG, "Failed to migrate legacy custom words", e)
        }
    }

    /**
     * Set the active prediction language.
     *
     * Pure bookkeeping since ARC-079: it records the language and swaps in that language's
     * user-word set. The dictionary behind it is loaded by the ONE predictor the process
     * owns — `PredictionCoordinator.reloadWordPredictorDictionary` / `setConfig` call
     * `wordPredictor.loadDictionaryAsync(...)` and this method together, so there is no path
     * that moves the active language without reloading the serving dictionary.
     *
     * Callers rely on this being SYNCHRONOUS: `PreferenceUIUpdateHandler` re-warms the swipe
     * engine immediately afterwards and the prewarm reads [getCurrentLanguage].
     */
    fun setLanguage(languageCode: String?) {
        val code = languageCode ?: "en"
        val languageChanged = currentLanguage != code
        currentLanguage = code

        // Reload user words if language changed
        if (languageChanged) {
            loadUserWords()
        }
    }

    /**
     * Add a word to the user dictionary for current language.
     * Uses same storage as CustomDictionarySource so words appear in Dictionary Manager.
     *
     * @return true when [word] was NEW to the store (exact case, against a fresh read — so a word
     *   another writer stored since load counts as already present). The IME's undoable
     *   "Added … to dictionary" confirmation offers its undo only for a true add, so an undo can
     *   never remove a word the user already had.
     */
    fun addUserWord(word: String?): Boolean = addUserWord(word, currentLanguage)

    /** [addUserWordOutcome] into the active language's list. */
    fun addUserWordOutcome(word: String?): UserWordAdd = addUserWordOutcome(word, currentLanguage)

    /**
     * [addUserWord] into [language]'s `custom_words_<language>` list, which need not be the
     * active one: in multi-language mode a word added while Auto-Detect has switched to the
     * secondary language belongs to the secondary's list (2026-11-26, Pixel: `parcero` typed in
     * Spanish with English + Spanish landed in CUSTOM [EN]). The in-memory set follows only when
     * [language] is the active language; the secondary's predictors read the stored list.
     */
    fun addUserWord(word: String?, language: String): Boolean =
        addUserWordOutcome(word, language) == UserWordAdd.ADDED

    /** What [addUserWordOutcome] did. */
    enum class UserWordAdd {
        /** The word was new to the store and is stored now. */
        ADDED,

        /** The word was already stored (or empty): nothing changed. */
        NOT_NEW,

        /**
         * The stored list could not be parsed, so nothing was written (pre-tag audit 2026-11-28):
         * writing "empty + the word" over it would delete every stored word.
         */
        REFUSED_UNREADABLE_LIST,
    }

    /**
     * [addUserWord] that tells a refused add ([UserWordAdd.REFUSED_UNREADABLE_LIST]) apart from a
     * word that was already stored, so a caller can say the add failed.
     * The suggestion bar's add paths (SuggestionHandler.addWordFromBar, the swipe "Prefer" add)
     * show R.string.dict_error_add_word for a refusal.
     */
    fun addUserWordOutcome(word: String?, language: String): UserWordAdd {
        if (word.isNullOrEmpty()) return UserWordAdd.NOT_NEW
        val inserted = persistUserWords(language, added = setOf(word))
            ?: return UserWordAdd.REFUSED_UNREADABLE_LIST
        val isNew = word in inserted
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Added '$word' to custom words for '$language' (new=$isNew)")
        return if (isNew) UserWordAdd.ADDED else UserWordAdd.NOT_NEW
    }

    /**
     * Remove a word from the user dictionary
     */
    fun removeUserWord(word: String) {
        removeUserWord(word, currentLanguage)
    }

    /** [removeUserWord] from [language]'s list (the undo of [addUserWord] with a language). */
    fun removeUserWord(word: String, language: String) {
        persistUserWords(language, removed = setOf(word))
    }

    /** Is [word] stored, exactly, in [language]'s list (a fresh read; any language)? */
    fun isUserWord(word: String, language: String): Boolean =
        if (language == currentLanguage) isUserWord(word)
        else word in readStoredWordMap(LanguagePreferenceKeys.customWordsKey(language)).orEmpty()

    /**
     * The swipe priority of personal-dictionary word [word] (any casing), or null when [word]
     * is not a personal-dictionary word at all. Read fresh from the store, so a level set in
     * the Dictionary Manager is seen immediately. Used by the "Prefer … when swiping?" offer to
     * decide whether there is still a level to raise to ([SwipeCorrectionPolicy.offerLevel]).
     */
    fun getSwipePriority(word: String): SwipePriority? {
        val stored = storedUserWordFor(word) ?: return null
        val map = SwipePriority.parseMap(
            prefs.getString(LanguagePreferenceKeys.swipePriorityKey(currentLanguage), null)
        )
        return map[stored] ?: SwipePriority.NORMAL
    }

    /**
     * Set the swipe priority of personal-dictionary word [word] (matched in any casing; the
     * level is stored under the casing the dictionary holds). [SwipePriority.NORMAL] removes
     * the entry.
     *
     * @return false (nothing written) when [word] is not a personal-dictionary word — a level
     *   only ever applies to a word the user owns.
     */
    fun setSwipePriority(word: String, priority: SwipePriority): Boolean {
        val stored = storedUserWordFor(word) ?: return false
        val key = LanguagePreferenceKeys.swipePriorityKey(currentLanguage)
        val updated = SwipePriority.withLevel(SwipePriority.parseMap(prefs.getString(key, null)), stored, priority)
        val editor = prefs.edit()
        if (updated.isEmpty()) editor.remove(key) else editor.putString(key, SwipePriority.toJson(updated))
        editor.apply()
        return true
    }

    /** The stored spelling of [word] in the FRESHLY read store: exact first, then case-folded. */
    private fun storedUserWordFor(word: String): String? {
        val keys = readStoredWordMap(getCustomWordsKey()).orEmpty().keys
        if (word in keys) return word
        val folded = word.lowercase(Locale.ROOT)
        return keys.firstOrNull { it.lowercase(Locale.ROOT) == folded }
    }

    /**
     * Check if a word is in the user dictionary, EXACTLY as stored.
     *
     * This is the storage's own semantics and the right question for "is this string, as
     * written, one the user added". For "did the user claim this word at all", which is what a
     * destructive rewrite must ask, use [isUserWordIgnoringCase].
     */
    fun isUserWord(word: String): Boolean = word in userWords

    /**
     * True when the user dictionary holds [word] in ANY casing.
     *
     * The one consumer is `SuggestionHandler.replaceModeContractionFor`, guard #4 of the
     * contraction system: a REPLACE-mode mapping SUBSTITUTES the display form and takes the
     * typed word's slot, so it must not fire on a word the user added by hand. That question is
     * about the word, not about its casing — someone who added `DONT` in caps has claimed the
     * string just as firmly as someone who added `dont`, and rewriting either to `don't`
     * destroys it in its own slot.
     *
     * It reads [foldedUserWordsCache] rather than folding the set on every lookup because the
     * call sits on the typing hot path (every prediction, every keystroke); the fold is built
     * once per mutation of the set, which happens only when the user adds, removes or clears a
     * word, or the active language reloads.
     *
     * **Why [Locale.ROOT] and not the user's locale.** Locale-sensitive case pairs — Turkish
     * dotless `ı`/`I`, Lithuanian accented `i` — would make the fold disagree with itself
     * depending on the device locale, so `Foo` could be found under one locale and missed under
     * another for the SAME stored set. `Locale.ROOT` is deterministic, and the languages that
     * ship REPLACE-mode contraction data (en, fr, it, de, nl) contain no such pair, so nothing
     * is lost by it. Do not "fix" this into a per-locale fold: it would make the answer depend
     * on state that is not the word set.
     */
    fun isUserWordIgnoringCase(word: String): Boolean =
        word.lowercase(Locale.ROOT) in foldedUserWords()

    /**
     * Clear the user dictionary — the whole store, including entries other writers
     * added since our last load. "Clear" is the one mutation whose scope is
     * legitimately everything, so it bypasses the fresh-read merge by declaring the
     * stored map empty.
     */
    fun clearUserDictionary() {
        persistUserWords(clearStored = true)
    }

    /**
     * Publish a changed copy of [userWords]; a set a reader holds never changes, and the derived
     * case-folded view of the old one is stale from then on. The lock is the writers' only.
     *
     * Every write to the set goes through here so the two cannot drift. A new write site that
     * skipped it would leave [isUserWordIgnoringCase] describing the previous contents —
     * protecting a word the user deleted, or failing to protect one they just added — with no
     * behavioural test necessarily noticing, which is why `ContractionUserWordGuardTest` also
     * pins this structurally.
     */
    private fun mutateUserWords(block: MutableSet<String>.() -> Unit) {
        synchronized(this) { userWords = LinkedHashSet(userWords).apply(block) }
    }

    /** The case-folded view, rebuilt on first read after any mutation. */
    private fun foldedUserWords(): Set<String> {
        val words = userWords
        foldedUserWordsCache?.let { if (it.source === words) return it.folded }
        return words.mapTo(HashSet<String>(words.size * 2)) { it.lowercase(Locale.ROOT) }
            .also { foldedUserWordsCache = FoldedUserWords(words, it) }
    }

    /**
     * Get the custom words key for current language.
     * Uses LanguagePreferenceKeys for consistency with CustomDictionarySource.
     */
    private fun getCustomWordsKey(): String {
        return LanguagePreferenceKeys.customWordsKey(currentLanguage)
    }

    /**
     * Load user words from preferences (JSON format matching CustomDictionarySource)
     */
    private fun loadUserWords() {
        // An unreadable list shows no words in RAM and stays on disk as it is.
        val stored = readStoredWordMap(getCustomWordsKey()).orEmpty()

        // Clear + repopulate is ONE mutation: readers see the previous language's words or this
        // one's, never an empty set in between.
        mutateUserWords {
            clear()
            addAll(stored.keys)
        }
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Loaded ${userWords.size} custom words for '$currentLanguage'")
    }

    /**
     * The stored word→frequency map for [key], freshly read; empty when absent, null when a stored
     * value cannot be parsed (pre-tag audit 2026-11-28: it read as empty, and the next write
     * replaced the user's whole list). Readers treat null as no words; writers refuse.
     */
    private fun readStoredWordMap(key: String): Map<String, Int>? {
        val jsonString = prefs.getString(key, null) ?: return emptyMap()
        return try {
            val type = object : TypeToken<MutableMap<String, Int>>() {}.type
            gson.fromJson<MutableMap<String, Int>>(jsonString, type) ?: emptyMap()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse custom words JSON ($key); it is kept as stored", e)
            null
        }
    }

    /**
     * The ONE write path to `custom_words_<lang>`: apply this mutation's delta on top of a
     * FRESH read of the store, adopt the result in RAM, persist it.
     *
     * C-4 (2026-09-06 audit, P1): the store has other writers — `CustomDictionarySource`
     * (Dictionary Manager UI) and backup import — and the old `saveUserWords` rewrote the
     * whole pref from the in-RAM [userWords] set, which is loaded only at construction and
     * on language change. Any word another writer added since then was silently DELETED by
     * the next IME-side add, and any word they deleted was resurrected. Membership is
     * therefore rebuilt as `freshStoredKeys + added − removed`: stale RAM never
     * contributes, so both stomp directions are closed. [userWords] is then synced to the
     * merged result (through [mutateUserWords], so the contraction guard's folded view
     * follows), which also lets `isUserWordIgnoringCase` see foreign adds at the next
     * mutation instead of the next language switch.
     *
     * Wave U2 (preserved here): frequencies already stored are KEPT — only words new to
     * the store get [UserWordFrequency.DEFAULT]. Removal is exact-case, matching the
     * set's case-sensitive membership contract (see [foldedUserWordsCache] KDoc).
     *
     * @param clearStored treat the store as empty regardless of its contents — the
     *   "clear everything" semantics of [clearUserDictionary], the one whole-store scope.
     * @return the words of [added] that were NOT in the freshly read store (the true inserts), or
     *   null when the stored list is unreadable and nothing was written
     */
    private fun persistUserWords(
        language: String = currentLanguage,
        added: Set<String> = emptySet(),
        removed: Set<String> = emptySet(),
        clearStored: Boolean = false,
    ): Set<String>? {
        val key = LanguagePreferenceKeys.customWordsKey(language)
        // An unparsable stored list is never overwritten (pre-tag audit 2026-11-28); only "clear
        // everything" ([clearStored]), which discards the contents by design, still writes.
        val stored: Map<String, Int> = if (clearStored) emptyMap() else readStoredWordMap(key) ?: run {
            Log.e(TAG, "Refusing to write $key: the stored list is unreadable")
            return null
        }
        val merged = LinkedHashSet(stored.keys).apply {
            addAll(added)
            removeAll(removed)
        }
        // The in-memory set mirrors the ACTIVE language only; another language's list is read
        // from the store by its consumers (the secondary dictionary, the swipe lexicon).
        if (language == currentLanguage) {
            mutateUserWords {
                clear()
                addAll(merged)
            }
        }
        val wordsMap = merged.associateWith { stored[it] ?: UserWordFrequency.DEFAULT }
        val editor = prefs.edit().putString(key, gson.toJson(wordsMap))
        // A word that leaves the store leaves its swipe priority too (same editor, so the two
        // keys can never disagree on disk): re-adding it later starts at NORMAL.
        val priorityKey = LanguagePreferenceKeys.swipePriorityKey(language)
        val priorities = SwipePriority.parseMap(prefs.getString(priorityKey, null))
        val kept = priorities.filterKeys { it in merged }
        if (kept.size != priorities.size) {
            if (kept.isEmpty()) editor.remove(priorityKey) else editor.putString(priorityKey, SwipePriority.toJson(kept))
        }
        editor.apply()
        return added.filterTo(HashSet()) { it !in stored && it !in removed }
    }

    /**
     * Get the current language code
     */
    fun getCurrentLanguage(): String? = currentLanguage

    // ARC-079 (2026-08-29) — deleted with the per-language predictor cache:
    //
    //   isLoading()             had no production caller (one instrumented smoke test only);
    //                           load state belongs to the serving predictor, which consumers
    //                           reach via PredictionCoordinator.getWordPredictor().
    //   preloadLanguages()      had NO callers at all — it existed solely to warm the cache.
    //   getConfiguredLanguages() served only the cache's eviction retention set.
    //   flushLearnedData()      \ both fanned out to cached predictors that were never fed a
    //   cleanup()               / word; the coordinator flushes the same singleton stores.
    //
    // PredictionCoordinator.flushLearnedData/shutdown are now the sole learned-data
    // checkpoints (PredictionCoordinatorLifecycleTest).

    companion object {
        private const val TAG = "DictionaryManager"
    }
}
