package tribixbite.cleverkeys

/**
 * The memory budgets of the Android 17 memory suite, parsed from the one checked-in table
 * `src/androidTest/assets/memory-budgets.tsv` that the instrumented memory tests read from their
 * test APK and `scripts/memory-suite.sh` reads from the repository (plan
 * docs/plans/2026-12-09-android17-memory-limits-test-plan.md §3, "Thresholds").
 *
 * Format: tab-separated, `#` starts a comment line, a header row naming the columns
 * `id  metric  venue  limit_mib  basis`:
 *  - `id`: the test row, e.g. `A1.hiddenEnglish` or `B1.showHide` (plan §3.1 / §3.2 numbering);
 *  - `metric`: one of [Metric]'s `key`s;
 *  - `venue`: `emulator`, `phone` or `all`. A lookup for a venue takes that venue's row and falls
 *    back to `all`: the GitHub emulators run a debug build under JIT on x86_64 with a software
 *    renderer, so some figures differ from a phone's and get their own row;
 *  - `limit_mib`: the ceiling in MiB (1,048,576 bytes); growth metrics are ceilings on the
 *    increase over the cycles measured;
 *  - `basis`: where the number comes from (a measurement × 1.25, or *provisional* with the
 *    figure it was derived from). Required: a budget nobody can trace is unreviewable.
 *
 * Pure JVM; `MemoryBudgetTableTest` pins the parser and that the checked-in table parses and
 * covers every budget the tests ask for. Like [MemcgReader] it has no production caller.
 */
class MemoryBudgetTable private constructor(val budgets: List<Budget>) {

    /** What a budget limits. [key] is the `metric` column's spelling. */
    enum class Metric(val key: String) {
        /** Java heap in use after two GC passes. */
        JAVA_LIVE("java_live"),
        /** `Debug.getNativeHeapAllocatedSize()`. */
        NATIVE_LIVE("native_live"),
        /** anon + shmem + swap of the cgroup, else of `/proc/self/status` ([MemcgReader]). */
        COUNTED("counted"),
        /** Growth of [JAVA_LIVE] over the measured cycles: floor of the last third − floor of the middle third ([MemoryGrowthEstimator]). */
        JAVA_GROWTH("java_growth"),
        /** Growth of [NATIVE_LIVE] over the measured cycles: floor of the last third − floor of the middle third ([MemoryGrowthEstimator]). */
        NATIVE_GROWTH("native_growth"),
        /** Growth of [COUNTED] over the measured cycles: floor of the last third − floor of the middle third ([MemoryGrowthEstimator]). */
        COUNTED_GROWTH("counted_growth"),
        /** `memory.peak` of the package UID's cgroup (device script, A6). */
        UID_PEAK("uid_peak"),
        ;

        companion object {
            fun of(key: String): Metric? = entries.firstOrNull { it.key == key }
        }
    }

    /** Where a test runs; picks the venue's row before the `all` row. */
    enum class Venue(val key: String) {
        EMULATOR("emulator"), PHONE("phone"), ALL("all");

        companion object {
            fun of(key: String): Venue? = entries.firstOrNull { it.key == key }
        }
    }

    data class Budget(val id: String, val metric: Metric, val venue: Venue, val limitMib: Double, val basis: String) {
        /** [limitMib] in bytes. */
        val limitBytes: Long get() = (limitMib * MIB).toLong()
    }

    /**
     * The budget for [id] and [metric] at [venue]: that venue's row, else the `all` row.
     * @throws IllegalArgumentException when the table has neither (a test asking for a budget
     *   nobody wrote is a broken test, not a pass)
     */
    fun budget(id: String, metric: Metric, venue: Venue): Budget =
        budgets.firstOrNull { it.id == id && it.metric == metric && it.venue == venue }
            ?: budgets.firstOrNull { it.id == id && it.metric == metric && it.venue == Venue.ALL }
            ?: throw IllegalArgumentException("memory-budgets.tsv has no ${metric.key} budget for $id (venue ${venue.key} or all)")

    companion object {
        const val MIB = 1_048_576.0

        /** The table's column names, in order. */
        val COLUMNS = listOf("id", "metric", "venue", "limit_mib", "basis")

        /**
         * Parses the table. Every problem is reported with its line number and fails the parse:
         * a malformed budget must not turn into a silently missing assertion.
         */
        fun parse(text: String): MemoryBudgetTable {
            val rows = text.lines().withIndex()
                .filter { (_, line) -> line.isNotBlank() && !line.trimStart().startsWith("#") }
            require(rows.isNotEmpty()) { "memory-budgets.tsv: no header row" }
            val header = rows.first().value.split('\t').map { it.trim() }
            require(header == COLUMNS) { "memory-budgets.tsv line ${rows.first().index + 1}: header must be $COLUMNS, was $header" }
            val budgets = rows.drop(1).map { (index, line) ->
                val where = "memory-budgets.tsv line ${index + 1}"
                val cells = line.split('\t').map { it.trim() }
                require(cells.size == COLUMNS.size) { "$where: ${COLUMNS.size} tab-separated cells expected, got ${cells.size}" }
                val (id, metric, venue, limit, basis) = cells
                require(id.isNotEmpty()) { "$where: empty id" }
                val m = requireNotNull(Metric.of(metric)) { "$where: unknown metric '$metric' (${Metric.entries.map { it.key }})" }
                val v = requireNotNull(Venue.of(venue)) { "$where: unknown venue '$venue' (${Venue.entries.map { it.key }})" }
                val mib = requireNotNull(limit.toDoubleOrNull()) { "$where: limit_mib '$limit' is not a number" }
                // `toDoubleOrNull` also reads "Infinity" and "NaN": a limit that can never fail.
                require(mib.isFinite() && mib > 0.0) { "$where: limit_mib must be a positive finite number" }
                require(basis.isNotEmpty()) { "$where: empty basis (say where the number comes from)" }
                Budget(id, m, v, mib, basis)
            }
            val duplicates = budgets.groupBy { Triple(it.id, it.metric, it.venue) }.filterValues { it.size > 1 }.keys
            require(duplicates.isEmpty()) { "memory-budgets.tsv: duplicate rows for $duplicates" }
            return MemoryBudgetTable(budgets)
        }
    }
}
