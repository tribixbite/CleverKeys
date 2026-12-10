package tribixbite.cleverkeys

import java.io.File

/**
 * Reads the memory the Android 17 memory limiter charges to this process and its package UID,
 * from the cgroup v2 files the kernel keeps for them, and the per-process fallback in
 * `/proc/self/status` where those files do not exist (Android 16 and older, kernels without the
 * cgroup v2 memory controller) or are refused.
 *
 * Plan: docs/plans/2026-12-09-android17-memory-limits-test-plan.md §1.2, §1.3 and §3
 * ("Counted memory"). Pure JVM (java.io only), so the parsing is pinned by `MemcgReaderTest`
 * against a fake tree; the instrumented memory tests read the real files through it
 * (androidTest `memory/MemcgProbe`). No production caller yet: the diagnostics record of the
 * plan's P1 and the API 37.2 budget listener (P5) are its intended users.
 * TODO(memory plan P1/P5): show the counted figure next to the last exit record once a
 *  diagnostics surface exists.
 *
 * ## What "counted" means here
 *
 * `memory.current` is everything charged to the cgroup, page cache included: on the Pixel 8 Pro
 * (plan §0) 676 MiB of which 582 MiB was file cache left by pack imports, which reclaim drops
 * before any kill. What only a kill can free is anonymous memory, shared memory and swap, the
 * metric Android 17.0's kill rule uses (`anon + shmem` of `memory.stat` plus
 * `memory.swap.current`). [CgroupMemory.countedBytes] and [ProcStatusMemory.countedBytes] are
 * that sum; the steady-state and leak tests budget it.
 *
 * ## Paths
 *
 * The process's own cgroup is the `0::<path>` line of `/proc/self/cgroup` (cgroup v2), e.g.
 * `/apps/uid_10200/pid_4321` on API 37 or `/uid_10200/pid_4321` on older builds; its parent
 * `uid_<uid>` directory is the package UID's cgroup, where the limiter sets `memory.high` and
 * `memory.max`. When `/proc/self/cgroup` has no v2 line, the known layouts are tried with
 * [uid] and [pid].
 *
 * @param cgroupRoot mount point of the cgroup v2 hierarchy
 * @param procSelf this process's `/proc` directory
 * @param uid this process's UID (`android.os.Process.myUid()`), for the layout fallback
 * @param pid this process's PID (`android.os.Process.myPid()`), for the layout fallback
 */
class MemcgReader(
    private val cgroupRoot: File = File("/sys/fs/cgroup"),
    private val procSelf: File = File("/proc/self"),
    private val uid: Int? = null,
    private val pid: Int? = null,
) {

    /** Whose cgroup a [CgroupMemory] describes. */
    enum class Scope { PROCESS, UID }

    /**
     * One cgroup's memory files as read. A file that was absent or refused is null (and absent
     * from [stat] / [events]); a limit of `max` is [UNLIMITED].
     */
    data class CgroupMemory(
        val scope: Scope,
        /** Absolute path of the cgroup directory. */
        val path: String,
        val currentBytes: Long?,
        val peakBytes: Long?,
        val highBytes: Long?,
        val maxBytes: Long?,
        val swapCurrentBytes: Long?,
        /** `memory.stat` rows (bytes, or counts for the event-style rows). */
        val stat: Map<String, Long>,
        /** `memory.events` counters: `low`, `high`, `max`, `oom`, `oom_kill`, … */
        val events: Map<String, Long>,
    ) {
        val anonBytes: Long? get() = stat["anon"]
        val fileBytes: Long? get() = stat["file"]
        val shmemBytes: Long? get() = stat["shmem"]

        /** anon + shmem + swap, or null without `memory.stat`'s `anon` row. */
        val countedBytes: Long?
            get() = anonBytes?.let { it + (shmemBytes ?: 0L) + (swapCurrentBytes ?: 0L) }
    }

    /** The memory rows of `/proc/self/status`, in bytes (the file reports kB). */
    data class ProcStatusMemory(
        val vmRssBytes: Long?,
        val rssAnonBytes: Long?,
        val rssFileBytes: Long?,
        val rssShmemBytes: Long?,
        val vmSwapBytes: Long?,
    ) {
        /**
         * RssAnon + RssShmem + VmSwap: the per-process counterpart of [CgroupMemory.countedBytes].
         * Larger than the cgroup's figure for the same process: it includes anonymous pages
         * inherited from Zygote, which the cgroup charges to Zygote (plan §1.3).
         */
        val countedBytes: Long?
            get() = rssAnonBytes?.let { it + (rssShmemBytes ?: 0L) + (vmSwapBytes ?: 0L) }
    }

    /** This process's cgroup v2 path (`/apps/uid_…/pid_…`), or null when there is none. */
    fun ownCgroupPath(): String? = readText(File(procSelf, "cgroup"))?.let(::parseCgroupV2Path)

    /** The process's own cgroup, when it exists and its `memory.current` is readable. */
    fun readProcess(): CgroupMemory? = processDir()?.let { read(Scope.PROCESS, it) }

    /** The package UID's cgroup (the limiter's unit), when its `memory.current` is readable. */
    fun readUid(): CgroupMemory? = uidDir()?.let { read(Scope.UID, it) }

    /** `/proc/self/status`'s memory rows, or null when the file is unreadable. */
    fun readProcStatus(): ProcStatusMemory? = readText(File(procSelf, "status"))?.let(::parseProcStatus)

    private fun processDir(): File? {
        ownCgroupPath()?.let { path ->
            val dir = File(cgroupRoot, path.trimStart('/'))
            return if (dir.name.startsWith(PID_PREFIX)) dir else null
        }
        return layoutCandidates().map { it.second }.firstOrNull { it.isDirectory }
    }

    private fun uidDir(): File? {
        ownCgroupPath()?.let { path ->
            val dir = File(cgroupRoot, path.trimStart('/'))
            return if (dir.name.startsWith(PID_PREFIX)) dir.parentFile else dir
        }
        return layoutCandidates().map { it.first }.firstOrNull { it.isDirectory }
    }

    /** (uid dir, pid dir) for each known layout, newest first; empty without [uid]. */
    private fun layoutCandidates(): List<Pair<File, File>> {
        val u = uid ?: return emptyList()
        return KNOWN_PARENTS.map { parent ->
            val uidDir = File(cgroupRoot, "$parent$UID_PREFIX$u".trimStart('/'))
            uidDir to File(uidDir, "$PID_PREFIX${pid ?: -1}")
        }
    }

    private fun read(scope: Scope, dir: File): CgroupMemory? {
        val current = readText(File(dir, "memory.current"))?.let(::parseLimit) ?: return null
        return CgroupMemory(
            scope = scope,
            path = dir.path,
            currentBytes = current,
            peakBytes = readText(File(dir, "memory.peak"))?.let(::parseLimit),
            highBytes = readText(File(dir, "memory.high"))?.let(::parseLimit),
            maxBytes = readText(File(dir, "memory.max"))?.let(::parseLimit),
            swapCurrentBytes = readText(File(dir, "memory.swap.current"))?.let(::parseLimit),
            stat = readText(File(dir, "memory.stat"))?.let(::parseFlatKeyed).orEmpty(),
            events = readText(File(dir, "memory.events"))?.let(::parseFlatKeyed).orEmpty(),
        )
    }

    companion object {
        /** A cgroup limit of `max`. */
        const val UNLIMITED = Long.MAX_VALUE

        private const val UID_PREFIX = "uid_"
        private const val PID_PREFIX = "pid_"

        /** Parents of `uid_<uid>` under the cgroup root: API 37's `apps/`, then the older root. */
        private val KNOWN_PARENTS = listOf("/apps/", "/")

        /** The file's text, or null when it is missing or refused (EACCES on older kernels). */
        private fun readText(file: File): String? = try {
            file.readText()
        } catch (e: java.io.IOException) {
            null
        } catch (e: SecurityException) {
            null
        }

        /**
         * The path of the cgroup v2 line (`0::<path>`) of a `/proc/<pid>/cgroup` text; null when
         * the process is in no v2 hierarchy (only `<n>:<controllers>:<path>` v1 lines).
         */
        internal fun parseCgroupV2Path(text: String): String? = text.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("0::") }
            ?.removePrefix("0::")
            ?.takeIf { it.startsWith("/") }

        /** A single-value cgroup file: a byte count, or `max` ([UNLIMITED]); null otherwise. */
        internal fun parseLimit(text: String): Long? {
            val value = text.trim()
            return if (value == "max") UNLIMITED else value.toLongOrNull()
        }

        /** `memory.stat` / `memory.events`: one `key value` pair per line; malformed lines are skipped. */
        internal fun parseFlatKeyed(text: String): Map<String, Long> = buildMap {
            for (line in text.lineSequence()) {
                val parts = line.trim().split(WHITESPACE)
                if (parts.size != 2) continue
                parts[1].toLongOrNull()?.let { put(parts[0], it) }
            }
        }

        /** The memory rows of a `/proc/<pid>/status` text (`RssAnon:   12345 kB`), in bytes. */
        internal fun parseProcStatus(text: String): ProcStatusMemory {
            val kb = HashMap<String, Long>()
            for (line in text.lineSequence()) {
                val name = line.substringBefore(':', "")
                if (name !in STATUS_ROWS) continue
                line.substringAfter(':').trim().split(WHITESPACE).firstOrNull()?.toLongOrNull()?.let { kb[name] = it }
            }
            fun bytes(row: String) = kb[row]?.times(1024L)
            return ProcStatusMemory(
                vmRssBytes = bytes("VmRSS"),
                rssAnonBytes = bytes("RssAnon"),
                rssFileBytes = bytes("RssFile"),
                rssShmemBytes = bytes("RssShmem"),
                vmSwapBytes = bytes("VmSwap"),
            )
        }

        private val STATUS_ROWS = setOf("VmRSS", "RssAnon", "RssFile", "RssShmem", "VmSwap")
        private val WHITESPACE = Regex("\\s+")
    }
}
