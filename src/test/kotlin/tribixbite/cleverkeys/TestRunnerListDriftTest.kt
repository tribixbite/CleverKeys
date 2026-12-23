package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * Drift detection for the hand-maintained test-runner lists in `build.gradle`.
 *
 * ARM64 Termux can't use Gradle's `testDebugUnitTest` (disabled), so tests are
 * executed by two custom [JavaExec] tasks that pass an EXPLICIT list of
 * fully-qualified class names to JUnitCore:
 *
 *   - `runPureTests`  → `def pureTestClasses = [ … ]`
 *   - `runMockTests`  → `def mockTestClasses = [ … ]`
 *
 * Because those lists are literal arrays, a newly-added test class is
 * silently NEVER RUN until someone remembers to register it. This test scans
 * `src/test/` for every `*Test` class AND every other class that declares a
 * `@Test` method, and asserts each is registered in one of the two runner
 * lists, acknowledged as unrunnable, or listed as an opt-in tool. The `@Test`
 * scan was added 2026-12-02 (repo health audit H9): six opt-in evals named
 * `*Eval`/`*Benchmark`/`*Export` were invisible to the old `*Test`-only regex,
 * so a regression test with such a name would have vanished the same way.
 *
 * **When this test fails**, fix the underlying registration — do not suppress
 * it by padding [knownUnrunnable]. The legitimate actions are:
 *
 *   - Add the class to `pureTestClasses` (pure JVM, no android.jar) or
 *     `mockTestClasses` (needs android.jar stubs) in `build.gradle`.
 *   - If the class genuinely cannot run under either runner (e.g. it needs a
 *     real Android runtime / Robolectric), add it to [knownUnrunnable] with a
 *     comment explaining why.
 *
 * Runs with the project root as CWD (same convention as
 * `backup/SettingsDefaultsDriftTest`).
 */
class TestRunnerListDriftTest {

    // Classes that exist under src/test but cannot be executed by either
    // JUnitCore runner (they require a real Android runtime / instrumentation
    // and only compile as reference material). Fully-qualified.
    private val knownUnrunnable = setOf<String>(
        // ComposeKeyTest was deleted 2026-09-03: its cases run for real as
        // androidTest ComposeKeySequenceInstrumentedTest (ew-cli green 0c570be1).
        // IntegrationTest was deleted with SwipeInput (B-2, 2026-09-07): it was
        // Robolectric-only reference material whose sole production subject is gone.
    )

    // Measurement and replay tools: they declare `@Test` so `-PtestClass=` can run
    // them on demand, and their names deliberately avoid `*Test` so no runner list
    // picks them up (slow, need local corpora, or write files). Each one names the
    // doc it feeds. Adding a class here is a decision that it must NOT gate builds.
    private val optInTools = setOf(
        // docs/eval/2026-12-23-accentless-typing.md
        "tribixbite.cleverkeys.autocorrect.AccentlessTypingEval",
        // Per-keystroke completion scoring timing; manual perf measurement.
        "tribixbite.cleverkeys.CompletionScoringBenchmark",
        // Exports CTC raw-trace replays for offline analysis (writes files). Its file sits in
        // gesture/ but declares the root package (a directory-only grouping).
        "tribixbite.cleverkeys.CtcRawTraceReplayExport",
        // docs/eval/2026-10-18-channel-autocorrect-ranking.md
        "tribixbite.cleverkeys.autocorrect.ChannelRankingEval",
        // docs/eval/2026-12-22-context-autocorrect.md
        "tribixbite.cleverkeys.autocorrect.ContextAutocorrectEval",
        // docs/eval/2026-10-11-dropped-double-autocorrect.md
        "tribixbite.cleverkeys.autocorrect.DroppedDoubleAutocorrectEval",
        // docs/eval/2026-10-11-dropped-double-margin.md
        "tribixbite.cleverkeys.autocorrect.DroppedDoubleMarginEval",
        // docs/eval/2026-11-26-secondary-bypass-gate.md
        "tribixbite.cleverkeys.autocorrect.SecondaryBypassEval",
        // docs/eval/2026-12-21-keyboard-bench.md, miss diagnosis: decodes the bench's missed
        // replay swipes on the JVM and writes build/kbbench-miss-diagnosis/decodes.jsonl.
        "tribixbite.cleverkeys.swipe.KbBenchMissDiagnosisTest",
        // docs/eval/2026-12-22-swipe-context-and-tolerance.md: dumps held-out swipe slates with
        // their sentence contexts for the weight sweep (scripts/swipe_context_sweep.py).
        "tribixbite.cleverkeys.swipe.SwipeSentenceContextEval",
    )

    // Matches an array literal element: a single-quoted FQCN in build.gradle.
    private val classLiteral = Regex("""'([\w.]+)'""")

    // Locates `def <name> = [ … ]` and captures everything up to the closing
    // bracket. DOT_MATCHES_ALL so the multi-line array body is captured.
    private fun runnerArray(name: String): Set<String> {
        val gradle = File("build.gradle")
        check(gradle.exists()) {
            "build.gradle not found at ${gradle.absolutePath} — drift test must run with project root as CWD."
        }
        val text = gradle.readText()
        val block = Regex("""def\s+$name\s*=\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
            .find(text)
        check(block != null) { "Runner array `def $name = [` not found in build.gradle." }
        return classLiteral.findAll(block.groupValues[1])
            .map { it.groupValues[1] }
            .toSortedSet()
    }

    // Walks src/test and returns the fully-qualified names of every `*Test` class
    // plus every other class whose body (up to the next class declaration in the
    // file) contains a `@Test` annotation.
    private fun scanTestClasses(): Set<String> {
        val testRoot = File("src/test")
        check(testRoot.exists()) {
            "Source dir not found at ${testRoot.absolutePath} — drift test must run with project root as CWD."
        }
        val packagePattern = Regex("""^package ([\w.]+)""", RegexOption.MULTILINE)
        val classPattern = Regex(
            """^\s*(?:internal |private |open )?class (\w+Test)\b""",
            RegexOption.MULTILINE,
        )
        // A TOP-LEVEL plain class declaration (column 0). Nested helper classes are
        // indented and must not match: a nested class declared above more @Test methods
        // would otherwise take those tests and cut its outer class's segment short.
        // data/enum/sealed/annotation/abstract classes and interfaces never match.
        val anyClassPattern = Regex(
            """^(?:internal |open |public )?class (\w+)\b""",
            RegexOption.MULTILINE,
        )

        val found = sortedSetOf<String>()
        testRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val text = file.readText()
                val pkg = packagePattern.find(text)?.groupValues?.get(1)
                classPattern.findAll(text).forEach { match ->
                    val simpleName = match.groupValues[1]
                    found += if (pkg != null) "$pkg.$simpleName" else simpleName
                }
                if ("@Test" in text) {
                    val decls = anyClassPattern.findAll(text).toList()
                    decls.forEachIndexed { i, match ->
                        val end = decls.getOrNull(i + 1)?.range?.first ?: text.length
                        if ("@Test" in text.substring(match.range.last, end)) {
                            val simpleName = match.groupValues[1]
                            found += if (pkg != null) "$pkg.$simpleName" else simpleName
                        }
                    }
                }
            }

        check(found.size > 50) {
            "scanTestClasses found only ${found.size} classes — regex is broken, not a real pass."
        }
        return found
    }

    @Test
    fun everyTestClassIsRegisteredInARunnerList() {
        val all = scanTestClasses()
        val pure = runnerArray("pureTestClasses")
        val mock = runnerArray("mockTestClasses")

        val unregistered = all - (pure + mock + knownUnrunnable + optInTools)

        assertThat(unregistered).isEmpty()
    }

    @Test
    fun runnerListsContainNoStaleOrDuplicateEntries() {
        val onDisk = scanTestClasses()
        val pure = runnerArray("pureTestClasses")
        val mock = runnerArray("mockTestClasses")

        // A class in BOTH runner lists would run twice (and android.jar
        // ordering differs) — almost certainly a copy-paste error.
        assertThat(pure intersect mock).isEmpty()

        // Every registered class must actually exist on disk (no stale entries
        // left behind after a rename/delete).
        assertThat(pure - onDisk).isEmpty()
        assertThat(mock - onDisk).isEmpty()

        // knownUnrunnable must reference real files, and must not overlap the
        // runner lists (an entry can't be both "can't run" and "registered").
        assertThat(knownUnrunnable - onDisk).isEmpty()
        assertThat(knownUnrunnable intersect (pure + mock)).isEmpty()

        // optInTools must exist (scan finds them through their @Test methods) and
        // must not also be registered: a tool in a runner list gates every build.
        assertThat(optInTools - onDisk).isEmpty()
        assertThat(optInTools intersect (pure + mock)).isEmpty()
    }
}
