package tribixbite.cleverkeys.autocorrect

import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.ShippedTapDictionary
import tribixbite.cleverkeys.WordPredictor
import java.util.concurrent.atomic.AtomicReference

/**
 * κ, the channel ranking's maximum correction cost (round 5, eval doc §13; test-coverage audit
 * 2026-12-09, row 15): a correction whose edit cost is ABOVE κ is not made, one AT κ is. Until
 * this class no test named the rule; the slider tests only convert the preference, and the
 * end-to-end autocorrect suite never decides a case on κ (deleting the check leaves it green).
 *
 * Mock tier (`WordPredictor.autoCorrect` logs through `android.util.Log`). The predictor is the
 * [AutoCorrectEndToEndTest] fixture: the device's tap dictionary (`en_enhanced.bin` through the
 * production parser) with the real contraction aliases. The cost of each correction is computed
 * by the production [ChannelEditCost], so the boundary cases sit exactly at and just under it.
 */
class MaxCorrectionCostTest {

    companion object {
        private lateinit var predictor: WordPredictor
        private lateinit var config: Config

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            mockkStatic(Log::class)
            every { Log.d(any(), any()) } returns 0
            every { Log.i(any(), any()) } returns 0
            every { Log.w(any(), any<String>()) } returns 0
            every { Log.e(any(), any()) } returns 0
            every { Log.e(any(), any(), any()) } returns 0

            val loaded = ShippedTapDictionary.withContractionAliases()
            config = org.objenesis.ObjenesisStd().newInstance(Config::class.java)
            predictor = org.objenesis.ObjenesisStd().newInstance(WordPredictor::class.java)
            setField("dictionary", AtomicReference(loaded.dictionary))
            setField("contractionAliases", loaded.aliases)
            setField("customAndUserWords", emptySet<String>())
            setField("disabledWords", mutableSetOf<String>())
            setField("config", config)
            setField("cachedMaxFreqForSize", -1)
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() {
            unmockkStatic(Log::class)
        }

        private fun setField(name: String, value: Any?) {
            val field = WordPredictor::class.java.getDeclaredField(name)
            field.isAccessible = true
            field.set(predictor, value)
        }
    }

    @Before
    fun resetConfig() {
        config.autocorrect_enabled = true
        config.autocorrect_min_word_length = 2
        config.autocorrect_char_match_threshold = 0.65f
        config.autocorrect_max_length_diff = 2
        config.autocorrect_confidence_min_frequency = FrequencyFloor.SLIDER_MIN
        config.autocorrect_prefix_length = 0
        config.swipe_debug_detailed_logging = false
    }

    /** The channel ranking with κ = [kappa], every other weight at its default. */
    private fun withKappa(kappa: Float) = AutocorrectTuning.DEFAULT.copy(
        ranking = AutocorrectRanking.CHANNEL,
        channel = AutocorrectTuning.DEFAULT.channel.copy(maxCorrectionCost = kappa),
    )

    /** What [typed] corrects to with κ off, and that correction's edit cost. */
    private fun uncappedCorrection(typed: String): Pair<String, Float> {
        val corrected = predictor.autoCorrect(typed, withKappa(Float.POSITIVE_INFINITY))
        assertWithMessage("precondition: '$typed' is corrected with κ off").that(corrected).isNotEqualTo(typed)
        return corrected to ChannelEditCost.cost(typed, corrected, AutocorrectTuning.DEFAULT.channel)
    }

    @Test
    fun aCorrectionCostingExactlyKappaIsMade() {
        val (target, cost) = uncappedCorrection("wrold")
        assertThat(target).isEqualTo("world")

        assertThat(predictor.autoCorrect("wrold", withKappa(cost))).isEqualTo("world")
    }

    @Test
    fun aCorrectionCostingMoreThanKappaLeavesTheWordAsTyped() {
        val (_, cost) = uncappedCorrection("wrold")

        assertThat(predictor.autoCorrect("wrold", withKappa(cost - 0.01f))).isEqualTo("wrold")
    }

    /** Two edits apart: corrected with κ off, left alone under a κ between one edit and two. */
    @Test
    fun aFarTypoIsLeftAloneWhileANearOneUnderTheSameKappaIsCorrected() {
        val (farTarget, farCost) = uncappedCorrection("wpqld")
        val (_, nearCost) = uncappedCorrection("wprld")
        assertWithMessage("precondition: the far typo costs more").that(farCost).isGreaterThan(nearCost)
        val kappa = (nearCost + farCost) / 2

        assertWithMessage("far typo (best '$farTarget', cost $farCost) under κ=$kappa")
            .that(predictor.autoCorrect("wpqld", withKappa(kappa))).isEqualTo("wpqld")
        assertWithMessage("near typo (cost $nearCost) under the same κ")
            .that(predictor.autoCorrect("wprld", withKappa(kappa))).isNotEqualTo("wprld")
    }

    @Test
    fun theDefaultKappaIsThreeAndItsSliderTopMeansOff() {
        assertThat(AutocorrectTuning.DEFAULT.channel.maxCorrectionCost).isEqualTo(3.0f)
        assertThat(ChannelWeights.maxCorrectionCostFromPref(ChannelWeights.MAX_CORRECTION_OFF))
            .isEqualTo(Float.POSITIVE_INFINITY)
    }
}
