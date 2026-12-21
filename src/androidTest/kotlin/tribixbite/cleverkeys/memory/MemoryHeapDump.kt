package tribixbite.cleverkeys.memory

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import java.io.File
import java.io.OutputStream
import java.util.zip.GZIPOutputStream

/**
 * Heap dumps for the memory suite's leak loops, written where CI can pull them after the run.
 *
 * Why not the app's external files dir (as `CtcImportedPackInstrumentedTest`'s `-e ctcHeapDump 1`
 * does): CI runs under the orchestrator with `clearPackageData`, which wipes the app's data, external
 * dir included, before the NEXT test, so a dump written by one test is gone before the shard ends.
 * The dump goes instead to the test services' output storage ([TestStorage], on the device
 * `/sdcard/googletest/test_outputfiles/`), which is not the app's and survives the whole run;
 * `.github/scripts/emulator-ci.sh` pulls [DIR] from there and `instrumented-full.yml` uploads it.
 * Where the test services are not installed (a plain `am instrument` on a phone) it falls back to the
 * app's external files dir and says so in the log line.
 *
 * Size: ART's dump of this process is 120-270 MB (boot image and zygote heaps included). It is
 * written raw to the app's cache dir (Debug.dumpHprofData takes a path), then gzipped into the
 * output (gzip took a 125 MB emulator dump to 35 MB) and the raw file deleted.
 *
 * Analyse with `python3 tools/hprof_retention.py <name>.hprof.gz`: GC root paths of every
 * CleverKeysService, the bytes the retired ones retain and by which of their fields, and the app
 * heap census.
 *
 * Heap-probe rule (`.claude/skills/device-testing/SKILL.md`): call it from a test frame that holds only
 * weak references and primitives, or the dump shows the test as the root.
 */
internal object MemoryHeapDump {

    /** Subdirectory of the test output storage (and of the fallback dir). */
    const val DIR = "memory-heapdumps"

    /** `-e memHeapDump 1`: dump at the end of every leak loop, failed or not. */
    val requested: Boolean
        get() = InstrumentationRegistry.getArguments().getString("memHeapDump") == "1"

    /**
     * Dumps the heap as `<DIR>/<name>.hprof.gz` and logs one `MEM_HEAPDUMP` line with where it
     * went. Never throws: a dump that fails must not replace the test's own failure.
     */
    fun write(name: String, reason: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val raw = File(instrumentation.targetContext.cacheDir, "$name.hprof")
        try {
            val started = SystemClock.uptimeMillis()
            Debug.dumpHprofData(raw.absolutePath)
            val rawBytes = raw.length()
            val (out, where) = openOutput("$DIR/$name.hprof.gz")
            GZIPOutputStream(out, BUFFER).use { gz -> raw.inputStream().use { it.copyTo(gz, BUFFER) } }
            Log.i(
                MemcgProbe.TAG,
                "MEM_HEAPDUMP $name reason=$reason raw=${MemcgProbe.mib(rawBytes)} " +
                    "where=$where tookMs=${SystemClock.uptimeMillis() - started}",
            )
        } catch (e: Throwable) {
            Log.e(MemcgProbe.TAG, "MEM_HEAPDUMP $name failed (reason=$reason)", e)
        } finally {
            raw.delete()
        }
    }

    /** The test services' output file, else a file in the app's external files dir. */
    private fun openOutput(path: String): Pair<OutputStream, String> = try {
        TestStorage().openOutputFile(path) to "test-storage:/sdcard/googletest/test_outputfiles/$path"
    } catch (e: Exception) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(requireNotNull(context.getExternalFilesDir(null)) { "no external files dir" }, path)
        file.parentFile?.mkdirs()
        Log.w(MemcgProbe.TAG, "MEM_HEAPDUMP test storage unavailable (${e.javaClass.simpleName}: ${e.message}); writing to the app's dir")
        file.outputStream() to "app:${file.absolutePath}"
    }

    private const val BUFFER = 1 shl 16
}
