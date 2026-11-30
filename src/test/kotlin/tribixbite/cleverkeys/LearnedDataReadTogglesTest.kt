package tribixbite.cleverkeys

import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.contextaware.BigramStore
import tribixbite.cleverkeys.contextaware.ContextModel
import tribixbite.cleverkeys.contextaware.TrigramStore
import tribixbite.cleverkeys.persist.InMemoryLearnedStorage
import tribixbite.cleverkeys.personalization.PersonalizationEngine
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Learning-toggle audit G3 (maintainer decisions 2026-11-29): "Learn From My Typing" and the
 * per-model learn switches decide what is WRITTEN; four separate switches decide what already
 * learned data is READ:
 *
 *  - `next_word_use_learned` (default on): the learned next-word tier (learned continuations and
 *    the personalization re-rank);
 *  - `completions_use_learned` (default on): prefix completions and the provenance sheet — the
 *    learned context boost, the personalization boost, the selection-history multiplier — and
 *    the swipe rescoring evidence;
 *  - `*_incognito` (default off): the same, in a private (incognito) field, on top of the main
 *    switch;
 *  - a password field never reads learned data.
 *
 * Before 2026-11-29 every one of these reads also needed the master: a user who learned, then
 * turned learning off, lost all of it at once. Driven through the REAL [WordPredictor] read
 * methods over real n-gram stores holding data, so an assertion against empty stores cannot pass
 * an ungated implementation.
 */
class LearnedDataReadTogglesTest {

    private val objenesis = ObjenesisStd()
    private val scheduler = ScheduledThreadPoolExecutor(1)
    private lateinit var config: Config
    private lateinit var predictor: WordPredictor

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        config = objenesis.newInstance(Config::class.java)
        config.context_source = Defaults.CONTEXT_SOURCE
        config.personalization_weight = Defaults.PERSONALIZATION_WEIGHT
        config.prediction_frequency_scale = Defaults.PREDICTION_FREQUENCY_SCALE
        config.prediction_context_boost = Defaults.PREDICTION_CONTEXT_BOOST
        config.primary_language = "en"
        config.context_aware_predictions_enabled = true
        config.personalized_learning_enabled = true
        setReads(master = false, nextWord = true, completions = true)

        val bigrams = BigramStore(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)
        val trigrams = TrigramStore(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)
        val model = ContextModel(bigrams, trigrams, "en")
        repeat(5) { model.recordSequence(listOf("going", "home")) }
        assertWithMessage("precondition: the learned store holds data")
            .that(model.getContextBoost("home", listOf("going"))).isGreaterThan(1.0f)

        val engine = mockk<PersonalizationEngine>(relaxed = true)
        every { engine.getPersonalizationBoost(any(), any()) } returns 2.0f
        val adaptation = mockk<UserAdaptationManager>(relaxed = true)
        every { adaptation.getAdaptationMultiplier(any()) } returns 1.5f

        predictor = objenesis.newInstance(WordPredictor::class.java)
        predictor.setField("config", config)
        predictor.setField("currentLanguage", "en")
        // `going` is a dictionary word too: learned pairs are read only through combined-dictionary
        // context words (D2, 2026-11-29).
        predictor.setField("dictionary", AtomicReference(mutableMapOf("home" to 120, "going" to 110)))
        predictor.setField("contextModel", model)
        predictor.setField("personalizationEngine", engine)
        predictor.setField("adaptationManager", adaptation)
        predictor.setField("bigramModel", null)
    }

    @After
    fun teardown() {
        unmockkAll()
        scheduler.shutdownNow()
        scheduler.awaitTermination(2, TimeUnit.SECONDS)
    }

    private fun setReads(
        master: Boolean = config.on_device_learning_enabled,
        nextWord: Boolean = config.next_word_use_learned,
        completions: Boolean = config.completions_use_learned,
        nextWordIncognito: Boolean = config.next_word_use_learned_incognito,
        completionsIncognito: Boolean = config.completions_use_learned_incognito,
    ) {
        config.on_device_learning_enabled = master
        config.next_word_use_learned = nextWord
        config.completions_use_learned = completions
        config.next_word_use_learned_incognito = nextWordIncognito
        config.completions_use_learned_incognito = completionsIncognito
    }

    private fun Any.setField(name: String, value: Any?) {
        var c: Class<*>? = javaClass
        while (c != null) {
            val f = c.declaredFields.firstOrNull { it.name == name }
            if (f != null) {
                f.isAccessible = true
                f.set(this, value)
                return
            }
            c = c.superclass
        }
        error("no field $name")
    }

    /** The completion reads, as the provenance sheet sees them. */
    private fun completionsUseLearned(): Boolean {
        val b = predictor.explainScore("home", "ho", listOf("going"))!!
        val learned = listOf(b.adaptationMultiplier > 1.0f, b.dynamicContextBoost > 1.0f, b.personalizationBoost > 0f)
        assertWithMessage("all three completion reads move together: $b").that(learned.distinct()).hasSize(1)
        return learned.first()
    }

    /** The next-word learned reads. */
    private fun nextWordUsesLearned(): Boolean {
        val candidates = predictor.getNextWordCandidates(listOf("going"), 5).map { it.word }
        val boost = predictor.getPersonalizationBoostFor("home")
        assertWithMessage("both next-word reads move together").that(candidates.isNotEmpty()).isEqualTo(boost > 0f)
        return candidates.isNotEmpty()
    }

    @Test
    fun learnedDataIsUsedWithLearningOff() {
        setReads(master = false)
        assertThat(completionsUseLearned()).isTrue()
        assertThat(nextWordUsesLearned()).isTrue()
        assertThat(predictor.explainPersonalization("home")).isNotNull()
    }

    @Test
    fun theCompletionsSwitchClosesOnlyCompletionReads() {
        setReads(master = true, completions = false)
        assertThat(completionsUseLearned()).isFalse()
        assertThat(predictor.explainPersonalization("home")).isNull()
        assertThat(predictor.getSwipeContextEvidence(listOf("home"), listOf("going"))).isNull()
        assertThat(nextWordUsesLearned()).isTrue()
    }

    @Test
    fun theNextWordSwitchClosesOnlyNextWordReads() {
        setReads(master = true, nextWord = false)
        assertThat(nextWordUsesLearned()).isFalse()
        assertThat(completionsUseLearned()).isTrue()
    }

    @Test
    fun aPrivateFieldReadsLearnedDataOnlyWithItsOwnSwitch() {
        predictor.setLearnedReadField(fieldAllowsPersonalizedLearning = false, passwordField = false)
        assertThat(completionsUseLearned()).isFalse()
        assertThat(nextWordUsesLearned()).isFalse()

        setReads(completionsIncognito = true)
        assertThat(completionsUseLearned()).isTrue()
        assertThat(nextWordUsesLearned()).isFalse()

        setReads(nextWordIncognito = true)
        assertThat(nextWordUsesLearned()).isTrue()

        // The private-field switch adds to the main one; it does not replace it.
        setReads(completions = false, nextWord = false)
        assertThat(completionsUseLearned()).isFalse()
        assertThat(nextWordUsesLearned()).isFalse()

        // Back in an ordinary field the private-field switches play no part.
        predictor.setLearnedReadField(fieldAllowsPersonalizedLearning = true, passwordField = false)
        setReads(completions = true, nextWord = true, completionsIncognito = false, nextWordIncognito = false)
        assertThat(completionsUseLearned()).isTrue()
        assertThat(nextWordUsesLearned()).isTrue()
    }

    @Test
    fun aPasswordFieldNeverReadsLearnedData() {
        setReads(master = true, nextWord = true, completions = true, nextWordIncognito = true, completionsIncognito = true)
        predictor.setLearnedReadField(fieldAllowsPersonalizedLearning = true, passwordField = true)
        assertThat(completionsUseLearned()).isFalse()
        assertThat(nextWordUsesLearned()).isFalse()
    }
}
