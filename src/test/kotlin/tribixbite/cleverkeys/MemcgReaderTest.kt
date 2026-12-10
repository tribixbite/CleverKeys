package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [MemcgReader] against fake `/sys/fs/cgroup` and `/proc/self` trees laid out as the phones lay
 * them out (Android 17 memory plan §0, §1.2): the Pixel 8 Pro's API 37 layout
 * `apps/uid_<uid>/pid_<pid>`, the older `uid_<uid>/pid_<pid>`, a kernel without the memory
 * controller, and files refused to the reader. The figures are the Pixel's of 2026-12-09.
 */
class MemcgReaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val cgroup get() = File(tmp.root, "sys/fs/cgroup")
    private val proc get() = File(tmp.root, "proc/self")

    private fun write(file: File, text: String) {
        file.parentFile!!.mkdirs()
        file.writeText(text)
    }

    /** The Pixel's UID cgroup (plan §0) and a process cgroup under it. */
    private fun pixelTree(parent: String = "apps/") {
        val uid = File(cgroup, "${parent}uid_10200")
        write(File(uid, "memory.current"), "708976640\n")
        write(File(uid, "memory.peak"), "1004687360\n")
        write(File(uid, "memory.high"), "4294967296\n")
        write(File(uid, "memory.max"), "max\n")
        write(File(uid, "memory.swap.current"), "1048576\n")
        write(File(uid, "memory.stat"), "anon 98566144\nfile 610271232\nkernel 12000000\nshmem 4096\nfile_mapped 1000\npgfault 77\n")
        write(File(uid, "memory.events"), "low 0\nhigh 3\nmax 0\noom 0\noom_kill 0\n")
        val pid = File(uid, "pid_4321")
        write(File(pid, "memory.current"), "600000000\n")
        write(File(pid, "memory.stat"), "anon 50000000\nshmem 0\n")
        write(File(proc, "cgroup"), "0::/${parent}uid_10200/pid_4321\n")
    }

    private fun reader(uid: Int? = 10200, pid: Int? = 4321) = MemcgReader(cgroup, proc, uid, pid)

    @Test
    fun theApi37LayoutIsFoundThroughProcSelfCgroup() {
        pixelTree()
        val r = reader()
        assertWithMessage("own path").that(r.ownCgroupPath()).isEqualTo("/apps/uid_10200/pid_4321")
        val uid = r.readUid()!!
        assertWithMessage("scope").that(uid.scope).isEqualTo(MemcgReader.Scope.UID)
        assertWithMessage("path").that(uid.path).endsWith("apps/uid_10200")
        assertWithMessage("current").that(uid.currentBytes).isEqualTo(708_976_640L)
        assertWithMessage("peak").that(uid.peakBytes).isEqualTo(1_004_687_360L)
        assertWithMessage("high").that(uid.highBytes).isEqualTo(4_294_967_296L)
        assertWithMessage("max is unlimited").that(uid.maxBytes).isEqualTo(MemcgReader.UNLIMITED)
        assertWithMessage("anon").that(uid.anonBytes).isEqualTo(98_566_144L)
        assertWithMessage("file").that(uid.fileBytes).isEqualTo(610_271_232L)
        // anon + shmem + swap: the part only a kill frees; the 582 MiB of page cache is not in it.
        assertWithMessage("counted").that(uid.countedBytes).isEqualTo(98_566_144L + 4_096L + 1_048_576L)
        assertWithMessage("events").that(uid.events).containsExactly("low", 0L, "high", 3L, "max", 0L, "oom", 0L, "oom_kill", 0L)

        val process = r.readProcess()!!
        assertWithMessage("process scope").that(process.scope).isEqualTo(MemcgReader.Scope.PROCESS)
        assertWithMessage("process current").that(process.currentBytes).isEqualTo(600_000_000L)
        assertWithMessage("absent files are null").that(process.peakBytes).isNull()
        assertWithMessage("process counted without swap file").that(process.countedBytes).isEqualTo(50_000_000L)
    }

    @Test
    fun theOlderRootLayoutIsFoundToo() {
        pixelTree(parent = "")
        assertWithMessage("uid cgroup at the root").that(reader().readUid()?.path).endsWith("cgroup/uid_10200")
    }

    @Test
    fun withoutACgroupV2LineTheKnownLayoutsAreTriedWithUidAndPid() {
        pixelTree()
        write(File(proc, "cgroup"), "4:memory:/\n3:cpuset:/foreground\n")
        val r = reader()
        assertWithMessage("no v2 line").that(r.ownCgroupPath()).isNull()
        assertWithMessage("uid by layout").that(r.readUid()?.currentBytes).isEqualTo(708_976_640L)
        assertWithMessage("process by layout").that(r.readProcess()?.currentBytes).isEqualTo(600_000_000L)
        assertWithMessage("no uid to guess with").that(reader(uid = null).readUid()).isNull()
    }

    @Test
    fun aCgroupWithoutMemoryFilesReadsAsNothing() {
        // Android 12 on a v1 memcg kernel: the uid/pid freezer directories exist, the memory files do not.
        File(cgroup, "uid_10200/pid_4321").mkdirs()
        write(File(proc, "cgroup"), "0::/uid_10200/pid_4321\n")
        assertWithMessage("uid").that(reader().readUid()).isNull()
        assertWithMessage("process").that(reader().readProcess()).isNull()
    }

    @Test
    fun aRefusedFileIsNullAndTheRestIsStillRead() {
        pixelTree()
        val stat = File(cgroup, "apps/uid_10200/memory.stat")
        assumeFalse("running as root: file modes do not refuse reads", stat.setReadable(false) && stat.canRead())
        try {
            val uid = reader().readUid()!!
            assertWithMessage("current still read").that(uid.currentBytes).isEqualTo(708_976_640L)
            assertWithMessage("stat refused").that(uid.stat).isEmpty()
            assertWithMessage("no counted figure without anon").that(uid.countedBytes).isNull()
        } finally {
            stat.setReadable(true)
        }
    }

    @Test
    fun procStatusGivesThePerProcessFallback() {
        write(
            File(proc, "status"),
            "Name:\ttribixbite.cleverkeys\nVmRSS:\t  300000 kB\nRssAnon:\t  120000 kB\nRssFile:\t  170000 kB\n" +
                "RssShmem:\t     500 kB\nVmSwap:\t    2048 kB\nThreads:\t42\n",
        )
        val status = reader().readProcStatus()!!
        assertWithMessage("RssAnon").that(status.rssAnonBytes).isEqualTo(120_000L * 1024)
        assertWithMessage("RssFile").that(status.rssFileBytes).isEqualTo(170_000L * 1024)
        assertWithMessage("counted").that(status.countedBytes).isEqualTo((120_000L + 500L + 2_048L) * 1024)
        assertWithMessage("no status file").that(MemcgReader(cgroup, File(tmp.root, "nowhere")).readProcStatus()).isNull()
    }

    @Test
    fun theParsersRejectWhatTheyCannotRead() {
        assertWithMessage("max").that(MemcgReader.parseLimit("max\n")).isEqualTo(MemcgReader.UNLIMITED)
        assertWithMessage("number").that(MemcgReader.parseLimit(" 42 \n")).isEqualTo(42L)
        assertWithMessage("garbage").that(MemcgReader.parseLimit("12 MB")).isNull()
        assertWithMessage("malformed stat lines are skipped").that(MemcgReader.parseFlatKeyed("anon 1\nbroken\nfile x\nshmem 2 3\n\nswap 4"))
            .containsExactly("anon", 1L, "swap", 4L)
        assertWithMessage("v1 only").that(MemcgReader.parseCgroupV2Path("1:cpu:/\n2:memory:/apps\n")).isNull()
        assertWithMessage("v2 among v1").that(MemcgReader.parseCgroupV2Path("1:cpu:/\n0::/uid_1/pid_2\n")).isEqualTo("/uid_1/pid_2")
    }
}
