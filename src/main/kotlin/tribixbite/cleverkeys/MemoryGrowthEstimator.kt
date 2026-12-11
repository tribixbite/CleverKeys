package tribixbite.cleverkeys

/**
 * How the leak loops of the Android 17 memory suite (plan
 * docs/plans/2026-12-09-android17-memory-limits-test-plan.md §3.2, `ImeMemoryLeakInstrumentedTest`)
 * turn a series of per-cycle samples into one growth figure, and how a single sample settles its
 * garbage collection. Pure JVM; `MemoryGrowthEstimatorTest` pins both against the series CI
 * measured. Like [MemoryBudgetTable] it has no production caller.
 *
 * ## Why the growth is the floor of the last third minus the floor of the middle third
 *
 * The first version took `last − first` of single samples. On the GitHub API 34 emulator (run
 * 48715514126, develop `b07c5ec53`) B1's Java live after a GC jumped between 39 and 67 MiB from one
 * show/hide cycle to the next, while B3, which never hides the keyboard, read 67.4 MiB in all 11
 * samples. The noise is therefore not the GC or the counter: it is memory that the cycle's own work
 * still holds when the sample is taken (async work started by the show, objects waiting on a
 * finalizer or a system_server reference) and that a later sample no longer has.
 *
 * Noise of that kind is ONE-SIDED: it can only add to a sample. A retained allocation, on the other
 * hand, is present in every sample taken after it. So the low envelope (the floor) of a window of
 * samples carries the retention and sheds the noise.
 *
 * Why the MIDDLE third and not the first: a one-time step early in the measured cycles is not a
 * leak. The Galaxy Note10+ (API 31, 2026-12-11) showed it in B1 and B8: native live 17.5 MiB for
 * the first samples, then 34.7 MiB flat to the end (Java fell 25 MiB at the same sample): the CTC
 * trie and ORT session, built lazily by the keyboard-show prewarm after the warm-up had ended. A
 * first-third baseline counts that 17 MiB as growth; a middle-third one does not, as long as the
 * step lands in the first third. The harness also primes the swipe engine before warming up, so
 * the step should not happen at all; the estimator is the second line. So the growth is
 * `min(last third) − min(middle third)`:
 *  - a retention of r bytes per cycle raises it by at least r × (the cycles between the two
 *    minima), at least 1 and typically `n / 3` cycles apart: 30 cycles at 0.5 MiB still give
 *    ~5 MiB, an 18 MiB-per-cycle dictionary retention gives at least 18;
 *  - a spike in any number of samples cannot raise it, unless EVERY sample of the last third is
 *    raised (then the "noise" is in fact held for a third of the run, which deserves the failure);
 *  - a step that settles in the first third is not counted; one in the middle or last third is.
 * [Estimate.settlingStepBytes] (middle − first) is logged so a step is visible either way.
 *
 * The Theil–Sen slope (median of the pairwise slopes) was the alternative. It is robust to up to
 * ~29 % of samples being outliers, but in B1 about 40 % of the samples sit 5–15 MiB above the floor
 * and they cluster in the second half, which tilts the median slope (+0.44 MiB/cycle on the run
 * above, +0.37 after the first 10 cycles, while the floor is flat after cycle 8). It is still
 * computed (over the samples from the middle third on, so an early step does not tilt it either)
 * and logged, as a diagnostic, never asserted.
 *
 * The figure is NOT scaled to "per N cycles": scaling would multiply the noise of two minima by
 * 1.5. Budgets for growth metrics are ceilings on this floor difference.
 */
object MemoryGrowthEstimator {

    /** The growth figures of one series. All sizes in bytes. */
    data class Estimate(
        /** `min(last window) − min(middle window)`: the asserted growth. */
        val floorGrowthBytes: Long,
        val firstFloorBytes: Long,
        val middleFloorBytes: Long,
        val lastFloorBytes: Long,
        /** Samples per window (a third of the series, at least 1). */
        val window: Int,
        /** Median pairwise slope from the middle window on, bytes per sample step; diagnostic only. */
        val theilSenSlopeBytes: Double,
        /** `last − first` of single samples, the old figure; diagnostic only. */
        val endpointGrowthBytes: Long,
    ) {
        /** `min(middle window) − min(first window)`: a step that settled early (not asserted). */
        val settlingStepBytes: Long get() = middleFloorBytes - firstFloorBytes

        /** One line for the CI log (`MEM_GROWTH`). */
        fun describe(): String =
            "floor=${mib(floorGrowthBytes)} (middle third ${mib(middleFloorBytes)}, last third ${mib(lastFloorBytes)}, window $window) " +
                "settlingStep=${mib(settlingStepBytes)} " +
                "theilSen=${String.format(java.util.Locale.ROOT, "%+.2f", theilSenSlopeBytes / MIB)}MiB/cycle endpoints=${mib(endpointGrowthBytes)}"
    }

    /**
     * Estimates the growth of [values] (one per sample, in sample order; the first is the
     * post-warm-up baseline). Needs at least three samples, so that the two windows are distinct.
     */
    fun estimate(values: List<Long>): Estimate {
        require(values.size >= 3) { "a growth estimate needs at least three samples, got ${values.size}" }
        val window = values.size / 3
        // Centred: for 31 samples and a window of 10, samples 10..19.
        val middleStart = (values.size - window) / 2
        val first = values.subList(0, window).min()
        val middle = values.subList(middleStart, middleStart + window).min()
        val last = values.subList(values.size - window, values.size).min()
        return Estimate(
            floorGrowthBytes = last - middle,
            firstFloorBytes = first,
            middleFloorBytes = middle,
            lastFloorBytes = last,
            window = window,
            theilSenSlopeBytes = theilSenSlope(values.subList(middleStart, values.size)),
            endpointGrowthBytes = values.last() - values.first(),
        )
    }

    /** The median of `(v[j] − v[i]) / (j − i)` over all pairs i < j; 0 for fewer than two values. */
    fun theilSenSlope(values: List<Long>): Double {
        if (values.size < 2) return 0.0
        val slopes = ArrayList<Double>(values.size * (values.size - 1) / 2)
        for (i in values.indices) for (j in i + 1 until values.size) slopes += (values[j] - values[i]).toDouble() / (j - i)
        slopes.sort()
        val mid = slopes.size / 2
        return if (slopes.size % 2 == 1) slopes[mid] else (slopes[mid - 1] + slopes[mid]) / 2.0
    }

    /** The result of [settleGc]. */
    data class GcSettle(
        /** The lowest live reading over the passes: the figure a sample records. */
        val floorBytes: Long,
        /** The last pass's reading. */
        val lastBytes: Long,
        val passes: Int,
        /** Whether two consecutive passes agreed within the tolerance before the cap. */
        val stable: Boolean,
    )

    /**
     * Runs [pass] (one GC + finalization + settle, returning the live bytes after it) until two
     * consecutive readings are within [toleranceBytes] of each other, at most [maxPasses] times,
     * and returns the floor. Objects that need a finalizer or a reference-queue daemon to run
     * between two collections (Cleaner-backed natives, FinalizerReference chains) are gone by the
     * second or third pass; work still running on another thread shows up as readings that keep
     * moving, which [GcSettle.stable] = false records.
     */
    fun settleGc(maxPasses: Int = DEFAULT_MAX_GC_PASSES, toleranceBytes: Long = DEFAULT_GC_TOLERANCE_BYTES, pass: () -> Long): GcSettle {
        require(maxPasses >= 2) { "settling needs at least two passes to compare, got $maxPasses" }
        var previous = pass()
        var floor = previous
        var passes = 1
        while (passes < maxPasses) {
            val current = pass()
            passes++
            floor = minOf(floor, current)
            if (kotlin.math.abs(current - previous) <= toleranceBytes) return GcSettle(floor, current, passes, stable = true)
            previous = current
        }
        return GcSettle(floor, previous, passes, stable = false)
    }

    /** The brief's settle rule: two consecutive passes within 256 KiB, at most 6 passes. */
    const val DEFAULT_GC_TOLERANCE_BYTES = 256L * 1024L
    const val DEFAULT_MAX_GC_PASSES = 6

    private const val MIB = 1_048_576.0

    private fun mib(bytes: Long): String = String.format(java.util.Locale.ROOT, "%.1fMiB", bytes / MIB)
}
