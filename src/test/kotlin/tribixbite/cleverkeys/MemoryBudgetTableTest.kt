package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Test
import tribixbite.cleverkeys.MemoryBudgetTable.Metric
import tribixbite.cleverkeys.MemoryBudgetTable.Venue
import java.io.File

/**
 * [MemoryBudgetTable]: the parser's rules, and that the checked-in table
 * (`src/androidTest/assets/memory-budgets.tsv`, read by the instrumented memory tests from their
 * APK and by `scripts/memory-suite.sh`) parses and has a budget at both venues for every check
 * the tests make. A missing row would throw inside an instrumented test on CI, minutes later and
 * one shard at a time; here it fails on every push. Runs from the project root.
 */
class MemoryBudgetTableTest {

    private val header = MemoryBudgetTable.COLUMNS.joinToString("\t")

    private fun table(vararg rows: String) = MemoryBudgetTable.parse((listOf("# comment", header) + rows).joinToString("\n"))

    @Test
    fun aVenueRowWinsOverTheAllRowAndTheAllRowIsTheFallback() {
        val t = table(
            "A1.x\tcounted\tall\t100\tbasis a",
            "A1.x\tcounted\temulator\t300\tbasis e",
            "A1.x\tjava_live\tall\t56.5\tbasis j",
        )
        assertWithMessage("emulator row").that(t.budget("A1.x", Metric.COUNTED, Venue.EMULATOR).limitMib).isEqualTo(300.0)
        assertWithMessage("phone falls back to all").that(t.budget("A1.x", Metric.COUNTED, Venue.PHONE).limitMib).isEqualTo(100.0)
        val java = t.budget("A1.x", Metric.JAVA_LIVE, Venue.PHONE)
        assertWithMessage("fractional MiB in bytes").that(java.limitBytes).isEqualTo((56.5 * 1_048_576).toLong())
        assertWithMessage("basis kept").that(java.basis).isEqualTo("basis j")
        assertThrows(IllegalArgumentException::class.java) { t.budget("A1.x", Metric.NATIVE_LIVE, Venue.PHONE) }
        assertThrows(IllegalArgumentException::class.java) { t.budget("A9.none", Metric.COUNTED, Venue.ALL) }
    }

    @Test
    fun everyMalformedTableIsRejectedWithItsLineNumber() {
        fun rejected(text: String): String =
            assertThrows(IllegalArgumentException::class.java) { MemoryBudgetTable.parse(text) }.message.orEmpty()
        assertWithMessage("no header").that(rejected("# only a comment\n")).contains("no header")
        assertWithMessage("wrong header").that(rejected("id\tmetric\tlimit\n")).contains("line 1")
        assertWithMessage("cells").that(rejected("$header\nA1.x\tcounted\tall\t100\n")).contains("line 2")
        assertWithMessage("metric").that(rejected("$header\nA1.x\theap\tall\t100\tb\n")).contains("unknown metric 'heap'")
        assertWithMessage("venue").that(rejected("$header\nA1.x\tcounted\tlab\t100\tb\n")).contains("unknown venue 'lab'")
        assertWithMessage("number").that(rejected("$header\nA1.x\tcounted\tall\tlots\tb\n")).contains("not a number")
        assertWithMessage("positive").that(rejected("$header\nA1.x\tcounted\tall\t0\tb\n")).contains("positive")
        assertWithMessage("infinite").that(rejected("$header\nA1.x\tcounted\tall\tInfinity\tb\n")).contains("finite")
        assertWithMessage("NaN").that(rejected("$header\nA1.x\tcounted\tall\tNaN\tb\n")).contains("finite")
        assertWithMessage("basis").that(rejected("$header\nA1.x\tcounted\tall\t10\t \n")).contains("empty basis")
        assertWithMessage("duplicate").that(rejected("$header\nA1.x\tcounted\tall\t10\tb\nA1.x\tcounted\tall\t20\tc\n")).contains("duplicate")
    }

    @Test
    fun theCheckedInTableParsesAndCoversEveryCheckTheTestsMake() {
        val file = File(TABLE)
        check(file.isFile) { "run from the project root ($TABLE missing)" }
        val t = MemoryBudgetTable.parse(file.readText())
        for ((id, metric) in REQUIRED) {
            for (venue in listOf(Venue.EMULATOR, Venue.PHONE)) {
                assertWithMessage("$id ${metric.key} at ${venue.key}").that(runCatching { t.budget(id, metric, venue) }.isSuccess).isTrue()
            }
        }
        val asked = REQUIRED.map { it.first }.toSet()
        assertWithMessage("rows no test reads (delete them or add the check)").that(t.budgets.map { it.id }.filter { it !in asked && it !in DEVICE_SCRIPT_ROWS }.toSet()).isEmpty()
    }

    private companion object {
        const val TABLE = "src/androidTest/assets/memory-budgets.tsv"

        /**
         * Every (id, metric) an instrumented memory test passes to `MemoryBudgets.assertWithin`
         * (androidTest `memory/`). Keep in step with those tests.
         */
        val REQUIRED = listOf(
            "A1.hiddenEnglish" to Metric.JAVA_LIVE,
            "A1.hiddenEnglish" to Metric.COUNTED,
            "A2.typingEnglish" to Metric.JAVA_LIVE,
            "A2.typingEnglish" to Metric.NATIVE_LIVE,
            "A2.typingEnglish" to Metric.COUNTED,
            "A2.typingBilingualWithScene" to Metric.JAVA_LIVE,
            "A2.typingBilingualWithScene" to Metric.NATIVE_LIVE,
            "A2.typingBilingualWithScene" to Metric.COUNTED,
            "E1.ctcSessionRelease" to Metric.NATIVE_GROWTH,
            "E1.sessionCreateClose" to Metric.NATIVE_GROWTH,
            "B1.showHide" to Metric.JAVA_GROWTH,
            "B1.showHide" to Metric.NATIVE_GROWTH,
            "B1.showHide" to Metric.COUNTED_GROWTH,
            "B3.languageSwitches" to Metric.JAVA_GROWTH,
            "B3.languageSwitches" to Metric.NATIVE_GROWTH,
            "B3.languageSwitches" to Metric.COUNTED_GROWTH,
            "B8.rotation" to Metric.JAVA_GROWTH,
            "B8.rotation" to Metric.NATIVE_GROWTH,
            "B8.rotation" to Metric.COUNTED_GROWTH,
            "B9.serviceRecreation" to Metric.JAVA_GROWTH,
            "B9.serviceRecreation" to Metric.NATIVE_GROWTH,
            "B9.serviceRecreation" to Metric.COUNTED_GROWTH,
        )

        /** Rows only `scripts/memory-suite.sh` reads (A6: the 4 GB tier's memory.peak warning). */
        val DEVICE_SCRIPT_ROWS = setOf("A6.tier4")
    }
}
