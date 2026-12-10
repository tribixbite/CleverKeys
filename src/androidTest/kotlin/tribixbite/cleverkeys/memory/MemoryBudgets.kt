package tribixbite.cleverkeys.memory

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import tribixbite.cleverkeys.ImeTestSupport
import tribixbite.cleverkeys.MemoryBudgetTable
import tribixbite.cleverkeys.MemoryBudgetTable.Metric
import tribixbite.cleverkeys.MemoryBudgetTable.Venue

/**
 * The checked-in budget table (`src/androidTest/assets/memory-budgets.tsv`, parsed by
 * [MemoryBudgetTable]) as the instrumented memory tests use it: read once from the test APK, the
 * venue chosen by the device ([ImeTestSupport.isEmulator]), and one assertion helper that names the
 * budget's basis in its failure message and logs every check (`MEM_BUDGET`), pass or fail, so a CI
 * log shows how close each figure came.
 */
internal object MemoryBudgets {

    private const val ASSET = "memory-budgets.tsv"

    val table: MemoryBudgetTable by lazy {
        val text = InstrumentationRegistry.getInstrumentation().context.assets.open(ASSET)
            .bufferedReader().use { it.readText() }
        MemoryBudgetTable.parse(text)
    }

    /** The GitHub / emulator.wtf images, or a real phone. */
    val venue: Venue get() = if (ImeTestSupport.isEmulator()) Venue.EMULATOR else Venue.PHONE

    /**
     * Asserts [actualBytes] ≤ the [metric] budget of [id] for this venue; [context] is appended to
     * the failure (the samples behind the figure).
     */
    fun assertWithin(id: String, metric: Metric, actualBytes: Long, context: String = "") {
        val budget = table.budget(id, metric, venue)
        val ok = actualBytes <= budget.limitBytes
        Log.i(
            MemcgProbe.TAG,
            "MEM_BUDGET $id ${metric.key} ${MemcgProbe.mib(actualBytes)} <= ${budget.limitMib}MiB " +
                "(${budget.venue.key}): ${if (ok) "ok" else "OVER"}",
        )
        assertTrue(
            "$id: ${metric.key} ${MemcgProbe.mib(actualBytes)} is over its ${budget.limitMib} MiB budget " +
                "(${budget.venue.key} row of $ASSET; basis: ${budget.basis}). $context",
            ok,
        )
    }
}
