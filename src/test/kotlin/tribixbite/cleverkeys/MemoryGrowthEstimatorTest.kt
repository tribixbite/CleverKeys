package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * [MemoryGrowthEstimator] against the series measured on the GitHub API 34 emulator (run
 * 48715514126, develop `b07c5ec53`) and on the Galaxy Note10+ (API 31, 2026-12-11), the `MEM` lines
 * of `ImeMemoryLeakInstrumentedTest`, and against synthetic series with a known retention. Shown:
 * (1) one-sided noise of the size CI saw does not count, (2) a one-time step that settles early
 * (the lazily built CTC engine) does not count, (3) a retention far smaller than the 18 MiB
 * dictionary one still does.
 */
class MemoryGrowthEstimatorTest {

    private fun mib(vararg values: Double): List<Long> = values.map { (it * MIB).toLong() }

    private fun growthMib(values: List<Long>): Double = MemoryGrowthEstimator.estimate(values).floorGrowthBytes / MIB

    /** Emulator B1 show/hide: the warm sample, then 30 measured cycles (Java live, MiB). */
    private val emulatorB1 = mib(
        34.4, 39.3, 47.7, 43.2, 66.2, 67.2, 52.0, 54.8, 48.3, 50.3, 55.8, 58.0, 53.6, 52.1, 55.0, 55.5,
        55.0, 54.4, 60.8, 55.8, 57.4, 65.8, 58.9, 53.7, 50.6, 53.6, 66.6, 66.3, 61.0, 62.2, 55.1,
    )

    /** Emulator B8 rotation: warm, then 10 cycles (Java live). */
    private val emulatorB8 = mib(36.4, 43.3, 46.8, 57.4, 49.0, 50.3, 50.0, 68.4, 51.0, 50.9, 50.3)

    /** Emulator B3 language switches: never hides the keyboard, so no noise (Java live). */
    private val emulatorB3 = mib(*DoubleArray(11) { 67.4 })

    /** Note10+ B1 native live: the CTC engine built during cycles 2-3, flat after. */
    private val note10B1Native = mib(17.5, 17.5, 17.5, *DoubleArray(28) { if (it % 7 == 3) 34.8 else 34.7 })

    @Test
    fun theOldEndpointFigureFailedB1OnNoiseWhichTheFloorDoesNotCount() {
        val e = MemoryGrowthEstimator.estimate(emulatorB1)
        assertWithMessage("old last − first").that(e.endpointGrowthBytes / MIB).isWithin(0.05).of(20.7)
        assertWithMessage("window = a third of 31").that(e.window).isEqualTo(10)
        // Middle third (samples 10-19) floor 52.1, last third floor 50.6.
        assertWithMessage("floor growth").that(e.floorGrowthBytes / MIB).isWithin(0.05).of(-1.5)
        assertWithMessage("the rise of cycles 1-8 shows as the settling step").that(e.settlingStepBytes / MIB).isWithin(0.05).of(52.1 - 34.4)
        // The spikes, clustered late, still tilt the median slope: why it is logged, not asserted.
        assertWithMessage("Theil–Sen from the middle third").that(e.theilSenSlopeBytes / MIB).isWithin(0.01).of(0.294)
    }

    @Test
    fun b8AndB3AreFlatAndSoIsB1WithTheLongerWarmUp() {
        assertWithMessage("B8 as run").that(growthMib(emulatorB8)).isWithin(0.05).of(1.3)
        assertWithMessage("B8 after a 10-cycle warm-up").that(growthMib(emulatorB8.drop(5))).isWithin(0.05).of(-0.7)
        assertWithMessage("B1 after a 11-cycle warm-up").that(growthMib(emulatorB1.drop(6))).isWithin(0.05).of(-3.8)
        val flat = MemoryGrowthEstimator.estimate(emulatorB3)
        assertWithMessage("B3 floor").that(flat.floorGrowthBytes).isEqualTo(0L)
        assertWithMessage("B3 slope").that(flat.theilSenSlopeBytes).isEqualTo(0.0)
    }

    @Test
    fun aOneTimeStepEarlyInTheMeasuredCyclesIsNotALeak() {
        // The Note10+ failure: 17.2 MiB "native growth" by last − first, against a 4 MiB budget.
        val e = MemoryGrowthEstimator.estimate(note10B1Native)
        assertWithMessage("old last − first").that(e.endpointGrowthBytes / MIB).isWithin(0.05).of(17.2)
        assertWithMessage("floor growth").that(e.floorGrowthBytes / MIB).isWithin(0.05).of(0.0)
        assertWithMessage("the step is reported, not asserted").that(e.settlingStepBytes / MIB).isWithin(0.05).of(17.2)
    }

    @Test
    fun aRetentionUnderTheNoiseIsStillCaughtBecauseNoiseCanOnlyAdd() {
        // 30 cycles, 0.5 MiB kept per cycle, and B1-sized one-sided spikes (+5..+15 MiB) in 40 % of
        // the samples, late-heavy as on CI.
        val spikes = mapOf(3 to 12.0, 4 to 13.0, 11 to 6.0, 17 to 7.0, 20 to 9.0, 21 to 11.0, 23 to 5.0,
            25 to 14.0, 26 to 15.0, 27 to 8.0, 28 to 9.0, 30 to 6.0)
        val series = mib(*DoubleArray(31) { i -> 50.0 + 0.5 * i + (spikes[i] ?: 0.0) })
        // Middle-third minimum: sample 10 (55); last-third minimum: sample 22, the first unspiked
        // one there (61): 12 cycles of 0.5 MiB apart.
        assertWithMessage("floor growth of a 0.5 MiB/cycle retention").that(growthMib(series)).isWithin(0.05).of(6.0)

        // The dictionary retention the B9 budget exists for: 18 MiB per recreation, 7 samples, with
        // 15 MiB spikes in every other one.
        val retained = mib(*DoubleArray(7) { i -> 52.0 + 18.0 * i + if (i % 2 == 1) 15.0 else 0.0 })
        assertWithMessage("18 MiB per cycle").that(growthMib(retained)).isWithin(0.05).of(157.0 - 88.0)
    }

    @Test
    fun aSpikeInEverySampleOfTheLastThirdIsGrowthBecauseItWasHeldThatLong() {
        val series = mib(50.0, 50.0, 50.0, 50.0, 50.0, 50.0, 60.0, 60.0, 60.0)
        assertWithMessage("held for the last third").that(growthMib(series)).isWithin(0.01).of(10.0)
    }

    @Test
    fun fewerThanThreeSamplesIsAnError() {
        assertThrows(IllegalArgumentException::class.java) { MemoryGrowthEstimator.estimate(mib(1.0, 2.0)) }
    }

    @Test
    fun gcSettlingStopsAtTwoAgreeingPassesAndRecordsTheFloor() {
        // A finalizer chain freeing in two steps, then stable.
        val readings = ArrayDeque(mib(60.0, 55.0, 52.0, 52.1, 40.0))
        val settled = MemoryGrowthEstimator.settleGc { readings.removeFirst() }
        assertWithMessage("passes").that(settled.passes).isEqualTo(4)
        assertWithMessage("stable").that(settled.stable).isTrue()
        assertWithMessage("floor").that(settled.floorBytes / MIB).isWithin(0.01).of(52.0)
        assertWithMessage("the fifth reading is never taken").that(readings.size).isEqualTo(1)
    }

    @Test
    fun gcSettlingGivesUpAtTheCapAndSaysSo() {
        // Another thread allocating while the sample is taken: every reading moves by > 256 KiB.
        val readings = ArrayDeque(mib(60.0, 64.0, 58.0, 63.0, 57.5, 62.0, 99.0))
        val settled = MemoryGrowthEstimator.settleGc { readings.removeFirst() }
        assertWithMessage("passes").that(settled.passes).isEqualTo(MemoryGrowthEstimator.DEFAULT_MAX_GC_PASSES)
        assertWithMessage("not stable").that(settled.stable).isFalse()
        assertWithMessage("floor over all passes").that(settled.floorBytes / MIB).isWithin(0.01).of(57.5)
        assertThrows(IllegalArgumentException::class.java) { MemoryGrowthEstimator.settleGc(maxPasses = 1) { 0L } }
    }

    private companion object {
        const val MIB = 1_048_576.0
    }
}
