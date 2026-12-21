package tribixbite.cleverkeys.memory

import android.os.Debug
import android.os.Process
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import tribixbite.cleverkeys.MemcgReader
import tribixbite.cleverkeys.MemoryGrowthEstimator

/**
 * One memory reading of the instrumented process (which, for a test of the keyboard, IS the
 * keyboard's process: the instrumentation runs inside the app), in the plan's units
 * (docs/plans/2026-12-09-android17-memory-limits-test-plan.md §3, conventions):
 *
 *  - **Java live**: the floor of `Runtime` used over GC + finalization passes repeated until two
 *    consecutive passes agree within 256 KiB (at most 6; [MemoryGrowthEstimator.settleGc]), taken
 *    after the main looper is idle. [Sample.gcPasses] / [Sample.gcStable] say how it went: an
 *    unstable sample means another thread kept allocating or freeing while it was taken.
 *  - **Native live**: `Debug.getNativeHeapAllocatedSize()` (not RSS, which keeps pages the
 *    allocator freed). 0 where the allocator does not report it (GrapheneOS's hardened_malloc):
 *    tests skip native assertions then, logged.
 *  - **Counted**: anon + shmem + swap ([MemcgReader]) of the package UID's cgroup where its
 *    files are readable (Android 17 phones), else of the process's own cgroup, else
 *    RssAnon + RssShmem + VmSwap of `/proc/self/status`, else `Debug.MemoryInfo` total PSS minus
 *    its graphics row. [countedSource] says which; the four are NOT comparable with each other, so
 *    a growth assertion requires the same source across the series ([growthOf]).
 *  - **Graphics**: `summary.graphics` of `Debug.MemoryInfo`, logged only: the limiter does not
 *    count it and an emulator's figure is its software renderer's.
 *
 * Heap-probe rule (`.claude/skills/device-testing/SKILL.md`): this holds no reference to any app object;
 * callers read service state on the main thread and keep only primitives.
 */
internal object MemcgProbe {

    const val TAG = "MemcgProbe"

    /** Where [Sample.countedBytes] came from, best first. */
    enum class CountedSource { MEMCG_UID, MEMCG_PROCESS, PROC_STATUS, PSS }

    data class Sample(
        val stage: String,
        val javaLiveBytes: Long,
        val nativeLiveBytes: Long,
        val countedBytes: Long,
        val countedSource: CountedSource,
        /** `memory.current` of the cgroup [countedSource] names (page cache included); null off memcg. */
        val cgroupCurrentBytes: Long?,
        /** `memory.high` of the UID cgroup ([MemcgReader.UNLIMITED] for `max`); null off memcg. */
        val cgroupHighBytes: Long?,
        /** `memory.events` of the UID cgroup (`high`, `max`, `oom_kill`, …); empty off memcg. */
        val cgroupEvents: Map<String, Long>,
        val graphicsBytes: Long,
        val totalPssBytes: Long,
        /** GC passes the Java figure took ([MemoryGrowthEstimator.settleGc]). */
        val gcPasses: Int = 0,
        /** Whether the last two passes agreed within 256 KiB. */
        val gcStable: Boolean = true,
    ) {
        /** One line for logcat and the CI log (emulator-ci.sh prints lines with ` MEM `). */
        fun line(): String =
            "MEM $stage java=${mib(javaLiveBytes)} gc=$gcPasses${if (gcStable) "" else "(unstable)"} native=${mib(nativeLiveBytes)} " +
                "counted=${mib(countedBytes)}(${countedSource.name.lowercase()}) " +
                "current=${cgroupCurrentBytes?.let(::mib) ?: "n/a"} high=${cgroupHighBytes?.let { if (it == MemcgReader.UNLIMITED) "max" else mib(it) } ?: "n/a"} " +
                "graphics=${mib(graphicsBytes)} pss=${mib(totalPssBytes)} " +
                "events=${cgroupEvents.filterKeys { it in setOf("high", "max", "oom", "oom_kill") }}"
    }

    private val reader by lazy { MemcgReader(uid = Process.myUid(), pid = Process.myPid()) }

    /**
     * Takes a [Sample] labelled [stage] once the main looper is idle and the Java heap has settled
     * under repeated GCs, and logs its [Sample.line]. Not on the main thread.
     */
    fun sample(stage: String): Sample {
        // Work the cycle posted to the main thread (view traversals, the keyboard's own posts) runs
        // first; what it allocates is then either kept or garbage, not in flight.
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        val runtime = Runtime.getRuntime()
        val settled = MemoryGrowthEstimator.settleGc {
            runtime.gc()
            System.runFinalization()
            Thread.sleep(SETTLE_MS)
            runtime.totalMemory() - runtime.freeMemory()
        }
        val javaLive = settled.floorBytes
        val nativeLive = Debug.getNativeHeapAllocatedSize()
        val info = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        val graphicsKb = info.getMemoryStat("summary.graphics")?.toLongOrNull() ?: 0L
        val pssKb = info.totalPss.toLong()

        val uidCg = reader.readUid()
        val processCg = reader.readProcess()
        val status = reader.readProcStatus()
        val (counted, source, current) = when {
            uidCg?.countedBytes != null -> Triple(uidCg.countedBytes!!, CountedSource.MEMCG_UID, uidCg.currentBytes)
            processCg?.countedBytes != null -> Triple(processCg.countedBytes!!, CountedSource.MEMCG_PROCESS, processCg.currentBytes)
            status?.countedBytes != null -> Triple(status.countedBytes!!, CountedSource.PROC_STATUS, null)
            else -> Triple((pssKb - graphicsKb).coerceAtLeast(0L) * 1024L, CountedSource.PSS, null)
        }
        return Sample(
            stage = stage,
            javaLiveBytes = javaLive,
            nativeLiveBytes = nativeLive,
            countedBytes = counted,
            countedSource = source,
            cgroupCurrentBytes = current,
            cgroupHighBytes = uidCg?.highBytes,
            cgroupEvents = uidCg?.events.orEmpty(),
            graphicsBytes = graphicsKb * 1024L,
            totalPssBytes = pssKb * 1024L,
            gcPasses = settled.passes,
            gcStable = settled.stable,
        ).also { Log.i(TAG, it.line()) }
    }

    /**
     * The growth of [value] over [samples] by [MemoryGrowthEstimator.estimate]: the floor of the
     * last third minus the floor of the middle third (its KDoc says why not `last − first`). Fails
     * when the counted figure changed source within the series (a reading that fell back mid-test
     * compares two different things), whichever value is asked for, so every figure of a series
     * comes from the same kind of reading.
     */
    fun growthOf(samples: List<Sample>, value: (Sample) -> Long): MemoryGrowthEstimator.Estimate {
        require(samples.size >= 3) { "growth needs at least three samples, got ${samples.size}" }
        val sources = samples.map { it.countedSource }.toSet()
        check(sources.size == 1) { "counted memory changed source during the test: $sources" }
        return MemoryGrowthEstimator.estimate(samples.map(value))
    }

    /** Bytes as MiB with one decimal, for messages. */
    fun mib(bytes: Long): String = String.format(java.util.Locale.ROOT, "%.1fMiB", bytes / 1_048_576.0)

    /** Pause between GC passes so finalizers and the reference queue settle (CtcImportedPack's 120 ms). */
    private const val SETTLE_MS = 120L
}
