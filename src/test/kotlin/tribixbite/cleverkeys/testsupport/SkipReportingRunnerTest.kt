package tribixbite.cleverkeys.testsupport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

/**
 * The runner behind `runPureTests` / `runMockTests` must say how many tests skipped and which
 * (audit H10): JUnitCore prints `OK (3 tests)` for a class in which two of three tests bailed out
 * of a failed assumption. Each case runs the real runner over the fixture classes below.
 */
class SkipReportingRunnerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** One passing test, one assumption skip, one @Ignore. Not named *Test: never listed in build.gradle. */
    class MixedFixture {
        @Test fun passes() = assertEquals(4, 2 + 2)

        @Test fun needsAbsentCorpus() {
            assumeTrue("corpus not\n  installed", false)
        }

        @Ignore("switched off")
        @Test fun ignored() = Unit
    }

    /** The whole class skips before any test starts. */
    class ClassLevelSkipFixture {
        companion object {
            @JvmStatic
            @BeforeClass
            fun requirePack() {
                assumeTrue("pack missing", false)
            }
        }

        @Test fun neverStarts() = Unit
    }

    class FailingFixture {
        @Test fun fails() = assertEquals("expected", "actual")
    }

    private fun run(
        vararg classes: Class<*>,
        maxSkips: Int? = null,
        report: File? = null,
        extraNames: List<String> = emptyList(),
    ): Pair<SkipReportingRunner.Outcome, String> {
        val buffer = ByteArrayOutputStream()
        val outcome = SkipReportingRunner.run(
            classes.map { it.name } + extraNames, PrintStream(buffer, true, "UTF-8"), maxSkips, report,
        )
        return outcome to buffer.toString("UTF-8")
    }

    @Test
    fun `a run prints the skip count and every skipped test with its reason`() {
        val (outcome, text) = run(MixedFixture::class.java)

        assertEquals("a skip is not a failure", 0, outcome.exitCode)
        assertTrue(text, "Skipped tests: 2 (1 by a failed assumption, 1 @Ignore); 1 of 3 ran their assertions" in text)
        val fixture = MixedFixture::class.java.name
        // The multi-line assumption message is folded to one line so the list stays one per test.
        assertTrue(text, "  SKIPPED [assumption] $fixture#needsAbsentCorpus: corpus not installed" in text)
        assertTrue(text, "  SKIPPED [ignored] $fixture#ignored: switched off" in text)
        assertFalse("a passing test is not listed", "#passes" in text)
        // JUnitCore's own summary is still there: the count line is an addition, not a replacement.
        assertTrue(text, "OK (2 tests)" in text)
    }

    @Test
    fun `a class skipped in BeforeClass is listed once and none of its tests count as run`() {
        val (outcome, text) = run(ClassLevelSkipFixture::class.java)

        assertEquals(0, outcome.exitCode)
        assertEquals(
            listOf(SkipReportingRunner.Skip(SkipReportingRunner.SkipKind.ASSUMPTION, ClassLevelSkipFixture::class.java.name, "pack missing")),
            outcome.skips,
        )
        assertTrue(text, "Skipped tests: 1 (1 by a failed assumption, 0 @Ignore); 0 of 0 ran their assertions" in text)
    }

    @Test
    fun `a run with no skips says zero`() {
        val (outcome, text) = run(FailingFixture::class.java)

        assertTrue(text, "Skipped tests: 0 (0 by a failed assumption, 0 @Ignore); 1 of 1 ran their assertions" in text)
        assertFalse(text, "SKIPPED [" in text)
        assertEquals("a failing test still fails the run", 1, outcome.exitCode)
    }

    @Test
    fun `more skips than the cap fail the run, the cap itself does not`() {
        val (atCap, _) = run(MixedFixture::class.java, maxSkips = 2)
        assertEquals("2 skips against a cap of 2", 0, atCap.exitCode)

        val (over, text) = run(MixedFixture::class.java, maxSkips = 1)
        assertEquals("2 skips against a cap of 1", 1, over.exitCode)
        assertTrue(text, "FAILED: 2 skipped tests exceed the cap of 1" in text)
    }

    @Test
    fun `the report file holds one tab-separated line per skip and is rewritten each run`() {
        val report = File(tmp.root, "nested/skips.tsv")
        run(MixedFixture::class.java, ClassLevelSkipFixture::class.java, report = report)

        val fixture = MixedFixture::class.java.name
        assertEquals(
            setOf(
                "assumption\t$fixture#needsAbsentCorpus\tcorpus not installed",
                "ignored\t$fixture#ignored\tswitched off",
                "assumption\t${ClassLevelSkipFixture::class.java.name}\tpack missing",
            ),
            report.readLines().toSet(),
        )

        // A later run without skips must not leave the earlier run's lines behind.
        run(FailingFixture::class.java, report = report)
        assertEquals("", report.readText())
    }

    @Test
    fun `an unknown class name fails the run but the other classes still run`() {
        val (outcome, text) = run(MixedFixture::class.java, extraNames = listOf("tribixbite.cleverkeys.NoSuchTestClass"))

        assertEquals(1, outcome.exitCode)
        assertEquals(listOf("tribixbite.cleverkeys.NoSuchTestClass"), outcome.missingClasses)
        assertTrue(text, "Could not find class: tribixbite.cleverkeys.NoSuchTestClass" in text)
        assertEquals("the resolvable class ran", 2, outcome.result.runCount)
    }
}
