package tribixbite.cleverkeys

import android.os.Trace
import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkAll
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.autocorrect.FrequencyFloor
import tribixbite.cleverkeys.autocorrect.KeyAdjacency
import tribixbite.cleverkeys.contextaware.BigramStore
import tribixbite.cleverkeys.contextaware.ContextModel
import tribixbite.cleverkeys.contextaware.TrigramStore
import tribixbite.cleverkeys.persist.InMemoryLearnedStorage
import tribixbite.cleverkeys.personalization.PersonalizationEngine
import tribixbite.cleverkeys.personalization.UserVocabulary
import tribixbite.cleverkeys.swipe.SwipeContextRescorer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Every reader of learned data, against the combined-dictionary USE gate (maintainer decision D2,
 * 2026-11-29: "completions should never include words not in combined dictionary"; clarified: the
 * live gate applies to every consumer). A learned-only word, `zorpf` — typed often, recorded in
 * every learned store as data from before the write gate would be — never reaches a slate and never
 * counts as evidence; the dictionary words `zone`/`zoo` keep ranking by learned use.
 *
 * Mock tier: a real [WordPredictor] (Objenesis-allocated, harnessed like [WordPredictorSharpSTest])
 * over a fixed dictionary, with a real [PersonalizationEngine]/[UserVocabulary] and real n-gram
 * stores on in-memory storage. Selection history is a mock answering a multiplier.
 */
class LearnedDataUseGateTest {

    companion object {
        private val scheduler = ScheduledThreadPoolExecutor(1)

        @JvmStatic
        @AfterClass
        fun shutdown() {
            scheduler.shutdownNow()
            scheduler.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    private val objenesis = ObjenesisStd()
    private lateinit var config: Config
    private lateinit var predictor: WordPredictor
    private lateinit var vocabulary: UserVocabulary
    private lateinit var bigramStore: BigramStore
    private lateinit var adaptation: UserAdaptationManager
    private val adaptationMultipliers = HashMap<String, Float>()

    /** Binary-dictionary scale; `zoo` is slightly more common than `zone`. */
    private val dictionary = mapOf(
        "the" to 800_000, "zoo" to 600_000, "zone" to 590_000, "zero" to 400_000, "a" to 790_000,
    )

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.d(any(), any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        mockkStatic(Trace::class)
        every { Trace.beginSection(any()) } just runs
        every { Trace.endSection() } just runs
        KeyAdjacency.resetLayout()

        config = objenesis.newInstance(Config::class.java)
        config.prediction_frequency_scale = Defaults.PREDICTION_FREQUENCY_SCALE
        config.prediction_context_boost = Defaults.PREDICTION_CONTEXT_BOOST
        config.context_source = Defaults.CONTEXT_SOURCE
        config.personalization_weight = Defaults.PERSONALIZATION_WEIGHT
        config.secondary_prediction_weight = Defaults.SECONDARY_PREDICTION_WEIGHT
        config.autocorrect_enabled = true
        config.autocorrect_min_word_length = 2
        config.autocorrect_char_match_threshold = 0.65f
        config.autocorrect_max_length_diff = 2
        config.autocorrect_confidence_min_frequency = FrequencyFloor.SLIDER_MIN
        config.autocorrect_prefix_length = 0
        config.swipe_debug_detailed_logging = false
        config.on_device_learning_enabled = true
        config.context_aware_predictions_enabled = true
        config.personalized_learning_enabled = true
        config.completions_use_learned = true
        config.next_word_use_learned = true
        config.learning_aggression = "BALANCED"

        val dict = HashMap(dictionary)
        val index = HashMap<String, MutableSet<String>>()
        for (w in dict.keys) for (len in 1..minOf(3, w.length)) index.getOrPut(w.substring(0, len)) { HashSet() }.add(w)
        predictor = objenesis.newInstance(WordPredictor::class.java)
        predictor.set("dictionary", AtomicReference<MutableMap<String, Int>>(dict))
        predictor.set("prefixIndex", AtomicReference<MutableMap<String, MutableSet<String>>>(index))
        predictor.set("contractionAliases", emptyMap<String, String>())
        predictor.set("customAndUserWords", emptySet<String>())
        predictor.set("disabledWords", mutableSetOf<String>())
        predictor.set("userWordOriginalCase", ConcurrentHashMap<String, String>())
        predictor.set("config", config)
        predictor.set("cachedMaxFreqForSize", -1)
        predictor.set("secondaryIndex", null)
        predictor.set("secondaryLanguageCode", "none")
        predictor.set("secondaryDisabledWords", emptySet<String>())
        predictor.set("primarySwissSpelling", false)
        predictor.set("currentLanguage", "en")
        predictor.set("dictionaryLanguageOrNull", "en")
        predictor.set("recentWords", mutableListOf<String>())
        predictor.set("languageDetector", null)

        bigramStore = BigramStore(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)
        val model = ContextModel(bigramStore, TrigramStore(InMemoryLearnedStorage(), 60_000, 120_000, scheduler), "en")
        predictor.set("contextModel", model)
        vocabulary = UserVocabulary(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)
        vocabulary.set("lastCleanup", System.currentTimeMillis())
        val engine = objenesis.newInstance(PersonalizationEngine::class.java)
        engine.set("vocabulary", vocabulary)
        engine.set("enabled", true)
        // The session read gate the service opens while a Use Learned Data switch is on.
        engine.set("boostEnabled", true)
        engine.set("prefs", mockk<android.content.SharedPreferences>(relaxed = true))
        engine.set("aggression", tribixbite.cleverkeys.personalization.PersonalizationEngine.LearningAggression.BALANCED)
        predictor.set("personalizationEngine", engine)
        adaptation = mockk(relaxed = true)
        adaptationMultipliers.clear()
        every { adaptation.getAdaptationMultiplier(any()) } answers { adaptationMultipliers[firstArg()] ?: 1.0f }
        predictor.set("adaptationManager", adaptation)

        // Learned data as it stands after much use (and, for `zorpf`, from before the write gate).
        repeat(40) { vocabulary.recordWordUsage("zone") }
        repeat(60) { vocabulary.recordWordUsage("zorpf") }
        repeat(6) { bigramStore.recordBigram("en", "the", "zorpf") }
        repeat(5) { bigramStore.recordBigram("en", "the", "zone") }
        repeat(6) { bigramStore.recordBigram("en", "zorpf", "zone") }
        adaptationMultipliers["zorpf"] = 2.0f
        // Both n-gram tables resident (rescoring skips a cold store rather than load it on a swipe).
        model.getNextWordCandidates(listOf("a", "the"), 1)
    }

    @After
    fun tearDown() = unmockkAll()

    private fun completions(prefix: String, context: List<String> = emptyList()) =
        predictor.predictWordsWithContext(prefix, context).words.map { it.lowercase() }

    // ------------------------------------------------------------------ completions

    /** D2 slate-level pin (coordinator): the order flips with the ranking switch; `zorpf` never shows. */
    @Test
    fun learnedRankingReordersDictionaryCompletionsAndNeverAddsALearnedOnlyWord() {
        config.completions_use_learned = false
        val off = completions("zo")
        config.completions_use_learned = true
        val on = completions("zo")
        assertWithMessage("ranking off: frequency order").that(off.indexOf("zoo")).isLessThan(off.indexOf("zone"))
        assertWithMessage("ranking on: learned use first").that(on.indexOf("zone")).isLessThan(on.indexOf("zoo"))
        assertWithMessage("off: no learned-only word").that(off).doesNotContain("zorpf")
        assertWithMessage("on: no learned-only word").that(on).doesNotContain("zorpf")
        assertWithMessage("its own prefix").that(completions("zor")).doesNotContain("zorpf")
    }

    @Test
    fun aLearnedPairThroughAnOutOfDictionaryContextWordBoostsNothing() {
        val throughDictionary = predictor.explainScore("zone", "zo", listOf("the"))!!.dynamicContextBoost
        val throughLearnedOnly = predictor.explainScore("zone", "zo", listOf("zorpf"))!!.dynamicContextBoost
        assertWithMessage("the → zone boosts zone").that(throughDictionary).isGreaterThan(1.0f)
        assertWithMessage("zorpf → zone is not read").that(throughLearnedOnly).isEqualTo(1.0f)
    }

    // ------------------------------------------------------------------ next word

    @Test
    fun nextWordNeverOffersALearnedOnlyWordNorReadsAPairKeyedOnOne() {
        val gate = NextWordPredictor.TierGate(showStatic = true, useLearned = true, fieldAllowsPersonalizedLearning = true)
        val afterThe = NextWordPredictor.candidatesFor(gate, listOf("the"), predictor).map { it.word }
        assertWithMessage("the → zorpf is stored but not offered").that(afterThe).doesNotContain("zorpf")
        assertWithMessage("the → zone is offered").that(afterThe).contains("zone")
        assertWithMessage("a pair keyed on zorpf is not read")
            .that(predictor.getNextWordCandidates(listOf("zorpf"), 10)).isEmpty()
        assertWithMessage("no personalization re-rank for zorpf").that(predictor.getPersonalizationBoostFor("zorpf")).isEqualTo(0f)
        assertWithMessage("re-rank for zone").that(predictor.getPersonalizationBoostFor("zone")).isGreaterThan(0f)
    }

    // ------------------------------------------------------------------ autocorrect / add prompt

    @Test
    fun selectionHistoryIsNoEvidenceThatAWordIsKnown() {
        assertWithMessage("the add-prompt check: zorpf is not a dictionary word")
            .that(predictor.isInDictionary("zorpf", true)).isFalse()
        val withHistory = predictor.autoCorrect("zorpf")
        adaptationMultipliers.remove("zorpf")
        val withoutHistory = predictor.autoCorrect("zorpf")
        assertWithMessage("autocorrect treats zorpf the same with or without its selection history")
            .that(withHistory).isEqualTo(withoutHistory)
    }

    // ------------------------------------------------------------------ swipe rescoring

    @Test
    fun swipeRescoringEvidenceCountsOnlyDictionaryWords() {
        val evidence = predictor.getSwipeContextEvidence(listOf("zone", "zorpf"), listOf("the"))!!
        assertWithMessage("zone has learned evidence after the").that(evidence[0]).isNotEqualTo(SwipeContextRescorer.Evidence.NONE)
        assertWithMessage("zorpf has none").that(evidence[1]).isEqualTo(SwipeContextRescorer.Evidence.NONE)
        val throughZorpf = predictor.getSwipeContextEvidence(listOf("zone"), listOf("zorpf"))!!
        assertWithMessage("a pair keyed on zorpf is no evidence").that(throughZorpf).containsExactly(SwipeContextRescorer.Evidence.NONE)
    }

    private fun Any.set(name: String, value: Any?) {
        var cls: Class<*>? = javaClass
        while (cls != null) {
            val f = cls.declaredFields.firstOrNull { it.name == name }
            if (f != null) {
                f.isAccessible = true
                f.set(this, value)
                return
            }
            cls = cls.superclass
        }
        error("no field $name on ${javaClass.name}")
    }
}
