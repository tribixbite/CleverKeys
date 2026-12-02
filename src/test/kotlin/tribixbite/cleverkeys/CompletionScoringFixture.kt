package tribixbite.cleverkeys

import tribixbite.cleverkeys.contextaware.BigramStore
import tribixbite.cleverkeys.contextaware.ContextModel
import tribixbite.cleverkeys.contextaware.TrigramStore
import tribixbite.cleverkeys.persist.InMemoryLearnedStorage
import java.util.concurrent.ScheduledExecutorService

/**
 * A shipped-dictionary [WordPredictor] (en, or en+fr) with a FULL learned store, for the
 * completion-scoring equivalence test and benchmark (pre-tag audit P1, 2026-12-02).
 *
 * The learned data is synthetic and deterministic (no personal data): for each of the
 * [CONTEXT_WORDS] most frequent words of each language, the next [FOLLOWERS] list words in
 * frequency order are recorded as its continuations twice (the store's confidence floor is 2), and
 * each pair of consecutive context words gets trigram continuations the same way. That fills the
 * bigram store to its per-word cap, as a long-used keyboard's is, so most first letters have
 * learned followers in the prefix bucket.
 *
 * Mock tier: callers run [tribixbite.cleverkeys.autocorrect.SecondaryBypassEval.setUpClass] first.
 */
internal object CompletionScoringFixture {
    const val CONTEXT_WORDS = 300
    const val FOLLOWERS = 24

    /** A predictor for [primary] (+ [secondary]) wired to a filled [ContextModel] as `setContext` wires it. */
    fun predictor(primary: String, secondary: String?, scheduler: ScheduledExecutorService): WordPredictor {
        val p = MultilingualTypingFixture.predictor(primary, secondary)
        val config = p.field("config") as Config
        config.completions_use_learned = true
        config.context_aware_predictions_enabled = true
        config.context_source = Defaults.CONTEXT_SOURCE
        config.personalization_weight = Defaults.PERSONALIZATION_WEIGHT
        val bigrams = BigramStore(InMemoryLearnedStorage(), 600_000, 1_200_000, scheduler)
        val trigrams = TrigramStore(InMemoryLearnedStorage(), 600_000, 1_200_000, scheduler)
        val model = ContextModel(bigrams, trigrams, primary)
        model.ngramLanguage = { p.ngramLanguageOf(it) }
        model.ngramLanguages = { p.ngramStoreLanguages() }
        for (lang in listOfNotNull(primary, secondary)) fill(bigrams, trigrams, lang, topWords(lang))
        p.setField("contextModel", model)
        p.setField("bigramModel", null)
        return p
    }

    /** [language]'s shipped list in frequency order (primary map for [language]). */
    fun topWords(language: String): List<String> {
        val (dict, _, _) = MultilingualTypingFixture.primaryWithAliases(language)
        return dict.entries.sortedByDescending { it.value }.map { it.key }.filter { w -> w.all { it.isLetter() } }
    }

    private fun fill(bigrams: BigramStore, trigrams: TrigramStore, language: String, words: List<String>) {
        val contexts = words.take(CONTEXT_WORDS)
        for ((i, w1) in contexts.withIndex()) {
            val followers = words.subList(i + 1, i + 1 + FOLLOWERS)
            repeat(2) { for (w2 in followers) bigrams.recordBigram(language, w1, w2) }
            if (i + 1 < contexts.size) {
                val w2 = contexts[i + 1]
                repeat(2) { for (w3 in followers.take(10)) trigrams.recordTrigram(language, w1, w2, w3) }
            }
        }
    }

    fun Any.field(name: String): Any? {
        val f = WordPredictor::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(this)
    }

    fun Any.setField(name: String, value: Any?) {
        val f = WordPredictor::class.java.getDeclaredField(name)
        f.isAccessible = true
        f.set(this, value)
    }
}
