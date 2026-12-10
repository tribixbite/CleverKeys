package tribixbite.cleverkeys.memory

import android.os.Debug
import android.os.Process
import android.util.Log
import tribixbite.cleverkeys.MemcgReader

/**
 * One memory reading of the instrumented process (which, for a test of the keyboard, IS the
 * keyboard's process: the instrumentation runs inside the app), in the plan's units
 * (docs/plans/2026-12-09-android17-memory-limits-test-plan.md §3, conventions):
 *
 *  - **Java live**: `Runtime` used after two GC + finalization passes.
 *  - **Native live**: `Debug.getNativeHeapAllocatedSize()` (not RSS, which keeps pages the
 *    allocator freed). 0 where the allocator does not report it (GrapheneOS's hardened_malloc):
 *    tests skip native assertions then, logged.
 *  - **Counted**: anon + shmem + swap ([MemcgReader]) of the package UID's cgroup where its
 *    files are readable (Android 17 phones), else of the process's own cgroup, else
 *    RssAnon + RssShmem + VmSwap of `/proc/self/status`, else `Debug.MemoryInfo` total PSS minus
 *    its graphics row. [countedSource] says which; the four are NOT comparable with each other, so
 *    a growth assertion requires the same source at both ends ([growthOf]).
 *  - **Graphics**: `summary.graphics` of `Debug.MemoryInfo`, logged only: the limiter does not
 *    count it and an emulator's figure is its software renderer's.
 *
 * Heap-probe rule (`.claude/skills/device-testing.md`): this holds no reference to any app object;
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
    ) {
        /** One line for logcat and the CI log (emulator-ci.sh prints lines with ` MEM `). */
        fun line(): String =
            "MEM $stage java=${mib(javaLiveBytes)} native=${mib(nativeLiveBytes)} " +
                "counted=${mib(countedBytes)}(${countedSource.name.lowercase()}) " +
                "current=${cgroupCurrentBytes?.let(::mib) ?: "n/a"} high=${cgroupHighBytes?.let { if (it == MemcgReader.UNLIMITED) "max" else mib(it) } ?: "n/a"} " +
                "graphics=${mib(graphicsBytes)} pss=${mib(totalPssBytes)} " +
                "events=${cgroupEvents.filterKeys { it in setOf("high", "max", "oom", "oom_kill") }}"
    }

    private val reader by lazy { MemcgReader(uid = Process.myUid(), pid = Process.myPid()) }

    /** Takes a [Sample] labelled [stage] after a full GC, and logs its [Sample.line]. Not on the main thread. */
    fun sample(stage: String): Sample {
        val runtime = Runtime.getRuntime()
        repeat(2) {
            runtime.gc()
            System.runFinalization()
            Thread.sleep(SETTLE_MS)
        }
        val javaLive = runtime.totalMemory() - runtime.freeMemory()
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
        ).also { Log.i(TAG, it.line()) }
    }

    /**
     * last − first of [value] over [samples]; fails when the counted figure changed source between
     * them (a reading that fell back mid-test compares two different things).
     */
    fun growthOf(samples: List<Sample>, value: (Sample) -> Long): Long {
        require(samples.size >= 2) { "growth needs at least two samples, got ${samples.size}" }
        val sources = samples.map { it.countedSource }.toSet()
        check(sources.size == 1) { "counted memory changed source during the test: $sources" }
        return value(samples.last()) - value(samples.first())
    }

    /** Bytes as MiB with one decimal, for messages. */
    fun mib(bytes: Long): String = String.format(java.util.Locale.ROOT, "%.1fMiB", bytes / 1_048_576.0)

    /** Pause between GC passes so finalizers and the reference queue settle (CtcImportedPack's 120 ms). */
    private const val SETTLE_MS = 120L
}
