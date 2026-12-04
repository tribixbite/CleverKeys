package tribixbite.cleverkeys.testsupport

import org.junit.internal.TextListener
import org.junit.runner.Description
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.Result
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import java.io.File
import java.io.PrintStream
import kotlin.system.exitProcess

/**
 * Entry point of the `runPureTests` / `runMockTests` Gradle tasks (repo-health audit H10).
 *
 * `org.junit.runner.JUnitCore.main` prints `OK (N tests)` for a run in which any number of tests
 * ended in a failed `assumeTrue`: a missing language pack or corpus turns a test into a silent
 * pass, and nothing says how many did. This runner keeps JUnitCore's output and exit status and
 * adds, after its summary, the number of tests that did not run their assertions and their names.
 *
 * System properties (the Gradle tasks bridge `-PskipReport` / `-PmaxSkips` to them):
 *  - `ck.skipReport`: a file that receives one line per skipped test (`kind<TAB>name<TAB>reason`),
 *    so a sharded run can be summed afterwards. Overwritten on every run.
 *  - `ck.maxSkips`: the run fails (exit 1) when more tests than this were skipped. Unset: no cap.
 */
object SkipReportingRunner {

    /** Why a test did not execute its assertions. */
    enum class SkipKind { ASSUMPTION, IGNORED }

    /** One skipped test: [name] is `Class#method`, or the class name for a class-level skip. */
    data class Skip(val kind: SkipKind, val name: String, val reason: String)

    /** What one run produced; [exitCode] is what `main` hands to the JVM. */
    data class Outcome(
        val result: Result,
        val skips: List<Skip>,
        val missingClasses: List<String>,
        val capExceeded: Boolean,
    ) {
        val exitCode: Int
            get() = if (result.wasSuccessful() && missingClasses.isEmpty() && !capExceeded) 0 else 1
    }

    /** Collects assumption failures and `@Ignore`d tests; JUnit's TextListener prints neither. */
    internal class SkipListener : RunListener() {
        private val collected = ArrayList<Skip>()

        val skips: List<Skip> get() = synchronized(collected) { collected.toList() }

        override fun testAssumptionFailure(failure: Failure) {
            add(SkipKind.ASSUMPTION, failure.description, failure.message)
        }

        override fun testIgnored(description: Description) {
            add(SkipKind.IGNORED, description, description.getAnnotation(org.junit.Ignore::class.java)?.value)
        }

        private fun add(kind: SkipKind, description: Description, reason: String?) {
            // A class-level skip (assumption in @BeforeClass, @Ignore on the class) has no method.
            val name = description.methodName?.let { "${description.className}#$it" } ?: description.className
            // One line per skip in the report file: fold a multi-line assumption message.
            val oneLine = reason.orEmpty().replace(Regex("\\s+"), " ").trim()
            synchronized(collected) { collected.add(Skip(kind, name, oneLine)) }
        }
    }

    /**
     * Builds and formats one stack trace while the stack is shallow, so the JDK classes that
     * format stack traces (`StackTraceElement$HashedModules` and friends) are initialised here
     * and not deep inside a test.
     *
     * Why (CI, 2026-12-03, twice in mock shard 1 on JDK 17 x86_64, never on this ARM64 box): a
     * test near the stack limit was the first code to format a trace, the class initialiser ran
     * out of stack, and a JVM marks a class whose initialiser failed as unusable for good. Every
     * later stack trace in the JVM then threw `NoClassDefFoundError: Could not initialize class
     * java.lang.StackTraceElement$HashedModules`: 34 tests failed (MockK records call sites with
     * stack traces) and JUnit died printing the first failure, so the run said nothing useful.
     */
    internal fun warmStackTraceFormatting() {
        // HashedModules is consulted only for frames of NAMED modules (java.base), so a trace of
        // classpath frames alone does not initialise it (the first version of this fix did just
        // that and shard 1 failed again, run 47304913881). Initialise it by name, then format a
        // trace that does hold java.base frames (Thread.getStackTrace).
        runCatching { Class.forName("java.lang.StackTraceElement\$HashedModules", true, null) }
            .exceptionOrNull()
            ?.takeIf { it !is ClassNotFoundException } // a JDK without the class has nothing to warm
            ?.let { throw IllegalStateException("StackTraceElement\$HashedModules failed to initialise at runner start", it) }
        Thread.currentThread().stackTrace.forEach { it.toString() }
    }

    /**
     * Runs [classNames] like JUnitCore does and prints the skip summary to [out].
     * A name that does not resolve is reported and fails the run; the other classes still run,
     * which is what JUnitCore does with its `initializationError`.
     */
    fun run(classNames: List<String>, out: PrintStream, maxSkips: Int?, reportFile: File?): Outcome {
        warmStackTraceFormatting()
        val missing = ArrayList<String>()
        val classes = classNames.mapNotNull { name ->
            try {
                Class.forName(name)
            } catch (e: ClassNotFoundException) {
                missing.add(name)
                null
            }
        }

        val core = JUnitCore()
        val listener = SkipListener()
        core.addListener(TextListener(out))
        core.addListener(listener)
        val result = core.run(Request.classes(*classes.toTypedArray()))

        val skips = listener.skips
        val assumption = skips.count { it.kind == SkipKind.ASSUMPTION }
        val ignored = skips.size - assumption
        // JUnit counts a test whose own assumption failed as run; a class-level skip (failed
        // assumption in @BeforeClass) never starts its tests, so it is not in runCount at all.
        val ran = result.runCount - skips.count { it.kind == SkipKind.ASSUMPTION && '#' in it.name }
        out.println("Skipped tests: ${skips.size} ($assumption by a failed assumption, $ignored @Ignore); " +
            "$ran of ${result.runCount + ignored} ran their assertions")
        for (skip in skips) {
            val reason = if (skip.reason.isEmpty()) "" else ": ${skip.reason}"
            out.println("  SKIPPED [${skip.kind.name.lowercase()}] ${skip.name}$reason")
        }
        for (name in missing) out.println("Could not find class: $name")

        val capExceeded = maxSkips != null && skips.size > maxSkips
        if (capExceeded) {
            out.println("FAILED: ${skips.size} skipped tests exceed the cap of $maxSkips (ck.maxSkips)")
        }

        if (reportFile != null) {
            reportFile.absoluteFile.parentFile?.mkdirs()
            reportFile.writeText(skips.joinToString("") { "${it.kind.name.lowercase()}\t${it.name}\t${it.reason}\n" })
        }
        return Outcome(result, skips, missing, capExceeded)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val maxSkips = System.getProperty("ck.maxSkips")?.trim()?.takeIf { it.isNotEmpty() }?.toInt()
        val reportFile = System.getProperty("ck.skipReport")?.takeIf { it.isNotBlank() }?.let(::File)
        val outcome = run(args.toList(), System.out, maxSkips, reportFile)
        // exitProcess, as JUnitCore.main does: a test that leaves a non-daemon thread behind
        // must not keep the Gradle task alive.
        exitProcess(outcome.exitCode)
    }
}
