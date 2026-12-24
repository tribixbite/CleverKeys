package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Audit M-53: file, database and large in-memory work started from Settings and the dictionary
 * manager ran on the main thread, a coroutine without a dispatcher being the main thread. With
 * thousands of stored swipes the privacy section and its exports stalled the screen, and sorting
 * the 98k-word list dropped frames on every keystroke of a search.
 *
 * Source scan: the code is `SettingsActivity` extensions and a Fragment over Android stores. The
 * size limit of the custom rules file is tested by behaviour in `SettingsClipboardHandlersTest`.
 */
class SettingsIoOffMainDriftTest {

    private val root = "src/main/kotlin/tribixbite/cleverkeys/"

    /** The [call] sites of [path] that lie in no `withContext(Dispatchers.IO/Default) { … }` block. */
    private fun onMainThread(path: String, call: String): List<String> {
        val source = SourceScan.read(root + path)
        val blocks = Regex("""(withContext|offMainThenMain)\(Dispatchers\.(IO|Default)\)\s*\{""").findAll(source)
            .map { it.range.first..(it.range.first + it.value.length + SourceScan.functionBody(source.substring(it.range.first), it.value.substringBefore("(")).length) }
            .toList()
        val sites = Regex(Regex.escape(call)).findAll(source).map { it.range.first }.toList()
        check(sites.isNotEmpty()) { "$call not found in $path: re-point this test." }
        return sites.filter { site -> blocks.none { site in it } }
            .map { "$path:${source.substring(0, it).count { c -> c == '\n' } + 1}" }
    }

    @Test
    fun theCollectedSwipeStoreIsReadAndExportedOffTheMainThread() {
        val offenders = listOf(
            "ui/settings/io/SettingsPrivacyDataHandlers.kt",
            "ui/settings/io/SettingsSwipeDataHandlers.kt",
            "ui/settings/sections/PrivacySection.kt",
        ).flatMap { onMainThread(it, "SwipeMLDataStore.getInstance(") }
        assertWithMessage("swipe store used on the main thread").that(offenders).isEmpty()
    }

    @Test
    fun theExportDocumentsAreWrittenOffTheMainThread() {
        val offenders = listOf("SettingsPrivacyDataHandlers.kt", "SettingsSwipeDataHandlers.kt")
            .flatMap { onMainThread("ui/settings/io/$it", "SafOutput.open(") }
        assertWithMessage("a document provider written to on the main thread").that(offenders).isEmpty()
    }

    @Test
    fun theDictionaryListIsSortedOffTheMainThread() {
        val source = SourceScan.read(root + "WordListFragment.kt")
        val filter = SourceScan.functionBody(source, "fun filter(query: String")
        val sort = filter.indexOf("sortWordsForDisplay(")
        check(sort > 0) { "filter() no longer sorts: re-point this test." }
        val offMain = filter.lastIndexOf("withContext(Dispatchers.Default)", sort)
        assertWithMessage("sortWordsForDisplay over the whole dictionary on the main thread").that(offMain).isAtLeast(0)
        val block = SourceScan.functionBody(filter.substring(offMain), "withContext")
        assertWithMessage("the sort is inside that block").that(block).contains("sortWordsForDisplay(")
    }

    @Test
    fun theCustomRulesFileIsReadBoundedAndNotWhileSettingsLoads() {
        val handlers = SourceScan.read(root + "ui/settings/io/SettingsClipboardHandlers.kt")
        val picked = SourceScan.functionBody(handlers, "fun SettingsActivity.handleCustomRulesPicked(")
        assertWithMessage("the picked document is read whole, whatever its size").that(picked).doesNotContain("readText()")
        val persistence = SourceScan.read(root + "ui/settings/SettingsPersistence.kt")
        assertWithMessage("opening Settings reads and parses the rules file on the main thread")
            .that(persistence).doesNotContain("recomputeCustomRulesStatus()")
    }
}
