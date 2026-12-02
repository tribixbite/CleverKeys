package tribixbite.cleverkeys

import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.autocorrect.SecondaryBypassEval
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Opt-in micro-benchmark for pre-tag audit P1 (2026-12-02): one `predictInternal` call (through
 * [WordPredictor.predictWordsWithContext]) on the per-candidate reference path
 * (`perCandidateContextScoring = true`) against the per-prediction path, for one- and two-letter
 * prefixes, en and en+fr, with and without a previous word, over a full learned store
 * ([CompletionScoringFixture]).
 *
 * Primary metric: bytes allocated per call (`com.sun.management.ThreadMXBean`), which a loaded
 * box does not distort. Secondary: thread CPU time per call, reported as median and range over
 * [ROUNDS] rounds whose order alternates (reference first on even rounds).
 *
 * NOT registered in a tier: run with `scripts/gradle-guard.sh runMockTests
 * -PtestClass=CompletionScoringBenchmark` and read the printed table.
 */
class CompletionScoringBenchmark {

    companion object {
        private val scheduler = ScheduledThreadPoolExecutor(1)
        private const val WARMUP = 30
        private const val ITERATIONS = 40
        private const val ROUNDS = 6

        @JvmStatic
        @BeforeClass
        fun setUpClass() = SecondaryBypassEval.setUpClass()

        @JvmStatic
        @AfterClass
        fun tearDownClass() {
            SecondaryBypassEval.tearDownClass()
            scheduler.shutdownNow()
            scheduler.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    // The test classpath compiles against android.jar, which has no java.lang.management: reach the
    // host JVM's HotSpot ThreadMXBean reflectively (the tests run on a desktop JVM).
    private val mx: Any = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)!!
    private val sunMx = Class.forName("com.sun.management.ThreadMXBean")
    private val allocatedBytes = sunMx.getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
    private val cpuTime = Class.forName("java.lang.management.ThreadMXBean").getMethod("getCurrentThreadCpuTime")

    private fun allocated(tid: Long): Long = allocatedBytes.invoke(mx, tid) as Long
    private fun cpu(): Long = cpuTime.invoke(mx) as Long

    private class Sample(val bytes: Long, val cpuNs: Long)

    private fun measure(p: WordPredictor, reference: Boolean, prefix: String, context: List<String>): Sample {
        p.perCandidateContextScoring = reference
        @Suppress("DEPRECATION") val tid = Thread.currentThread().id
        val b0 = allocated(tid)
        val c0 = cpu()
        repeat(ITERATIONS) { p.predictWordsWithContext(prefix, context) }
        val c1 = cpu()
        val b1 = allocated(tid)
        return Sample((b1 - b0) / ITERATIONS, (c1 - c0) / ITERATIONS)
    }

    @Test
    fun benchmark() {
        val rows = StringBuilder()
        rows.appendLine("| setup | prefix | context | alloc/call before | alloc/call after | CPU ms before median [min-max] | CPU ms after median [min-max] |")
        rows.appendLine("|---|---|---|---|---|---|---|")
        for ((primary, secondary) in listOf("en" to null, "en" to "fr")) {
            val p = CompletionScoringFixture.predictor(primary, secondary, scheduler)
            val label = if (secondary == null) primary else "$primary+$secondary"
            for (prefix in listOf("t", "th", "p", "pr")) for (context in listOf(emptyList(), listOf("the"))) {
                repeat(WARMUP) { p.perCandidateContextScoring = it % 2 == 0; p.predictWordsWithContext(prefix, context) }
                val before = ArrayList<Sample>()
                val after = ArrayList<Sample>()
                for (round in 0 until ROUNDS) {
                    if (round % 2 == 0) {
                        before += measure(p, true, prefix, context); after += measure(p, false, prefix, context)
                    } else {
                        after += measure(p, false, prefix, context); before += measure(p, true, prefix, context)
                    }
                }
                rows.appendLine(
                    "| $label | $prefix | ${if (context.isEmpty()) "none" else context.joinToString(" ")} | " +
                        "${kib(before)} | ${kib(after)} | ${cpuMs(before)} | ${cpuMs(after)} |"
                )
            }
        }
        println("CompletionScoringBenchmark (iterations=$ITERATIONS, rounds=$ROUNDS, alternating)\n$rows")
    }

    private fun kib(s: List<Sample>): String = "%.1f KiB".format(s.map { it.bytes }.sorted()[s.size / 2] / 1024.0)

    private fun cpuMs(s: List<Sample>): String {
        val ms = s.map { it.cpuNs / 1e6 }.sorted()
        return "%.2f [%.2f-%.2f]".format(ms[ms.size / 2], ms.first(), ms.last())
    }
}
