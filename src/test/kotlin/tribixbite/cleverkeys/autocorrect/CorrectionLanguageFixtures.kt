package tribixbite.cleverkeys.autocorrect

import tribixbite.cleverkeys.MultilingualTypingFixture
import tribixbite.cleverkeys.SuggestionHandler
import tribixbite.cleverkeys.WordPredictor
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader
import java.io.File

/**
 * Real predictors and the real space decision for the correction-language tests
 * ([InactiveLanguageCorrectionTest], [CorrectionLanguageDriftTest]). A predictor is
 * [MultilingualTypingFixture.wired]: each bundled list loaded as `PredictionCoordinator` loads it
 * (aliases merged, origin table installed, the secondary's index and keys) and wired to the
 * typing [tribixbite.cleverkeys.ContractionManager] for the same pair. The space decision is
 * [SpaceCommitResolver.resolve] with the real I-word rule ([IWordCapital]) and the typing
 * mappings' known-contraction test.
 *
 * Mock tier: the caller runs [SecondaryBypassEval.setUpClass] first and
 * [SecondaryBypassEval.tearDownClass] after.
 */
object CorrectionLanguageFixtures {

    /** Every language that bundles a list (the drift test iterates them). */
    val BUNDLED = listOf("en", "de", "es", "fr", "it", "pt", "sv")

    private const val ASSETS = "src/main/assets/dictionaries"

    /** The setup behind each predictor [predictor] returned, for [spaceCommit]. */
    private val setups = java.util.IdentityHashMap<WordPredictor, MultilingualTypingFixture.Setup>()

    /** [language]'s shipped origin table ([MultilingualTypingFixture.origins]). */
    fun origins(language: String): WordOrigins = MultilingualTypingFixture.origins(language)

    /**
     * A predictor for a user with [primaryLang] and [secondaryLang] (null: none) active, and
     * [userWords] as their own words (lowercase; the loader merges them into the list, so they
     * must be list words here).
     */
    fun predictor(primaryLang: String, secondaryLang: String? = null, userWords: Set<String> = emptySet()): WordPredictor {
        val setup = MultilingualTypingFixture.wired(primaryLang, secondaryLang)
        WordPredictor::class.java.getDeclaredField("customAndUserWords").apply { isAccessible = true }
            .set(setup.predictor, userWords)
        setups[setup.predictor] = setup
        return setup.predictor
    }

    /**
     * [p] with [origins] installed instead of its shipped table, the gate republished as a
     * dictionary load does (the reachability baseline uses [WordOrigins.NONE]).
     */
    fun withOrigins(p: WordPredictor, origins: WordOrigins): WordPredictor {
        WordPredictor::class.java.getDeclaredField("wordOrigins").apply { isAccessible = true }.set(p, origins)
        WordPredictor::class.java.getDeclaredMethod("refreshCorrectionGate").apply { isAccessible = true }.invoke(p)
        return p
    }

    /** What space commits for [typed] with [p]: the production resolver, I-word rule included. */
    fun spaceCommit(p: WordPredictor, typed: String): SpaceCommit {
        val languages = p.correctionLanguages()
        val contractions = setups[p]?.contractions
        return SpaceCommitResolver.resolve(
            typed = typed,
            autocorrectEnabled = true,
            inTerminal = false,
            stemUnmerged = false,
            resumed = false,
            capitalizeI = { IWordCapital.apply(it, enabled = true, languages = languages) },
            isKnownContraction = { w ->
                contractions != null && SuggestionHandler.typedFormIsKnownContraction(w, contractions, p)
            },
            isNonProse = { false },
            autoCorrect = { p.autoCorrect(it, AutocorrectTuning.DEFAULT) },
            possessiveLanguage = "en" in languages,
        )
    }

    /** [lang]'s list words in rank order (most frequent first), lowercase, a-z only, 3+ letters. */
    fun topWords(lang: String, n: Int): List<String> {
        val entries = File("$ASSETS/${lang}_enhanced.bin").inputStream().use { CkdtDictionaryReader.readEntries(it) }
        return entries.asSequence()
            .map { it.word.lowercase() to it.rank }
            .filter { (w, _) -> w.length >= 3 && w.all { it in 'a'..'z' } }
            .sortedBy { it.second }
            .map { it.first }
            .distinct()
            .take(n)
            .toList()
    }
}
