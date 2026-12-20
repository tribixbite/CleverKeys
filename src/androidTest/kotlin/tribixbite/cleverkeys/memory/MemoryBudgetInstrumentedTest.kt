package tribixbite.cleverkeys.memory

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.LanguageDisplayNames
import tribixbite.cleverkeys.LanguagePrefs
import tribixbite.cleverkeys.MemoryBudgetTable.Metric
import tribixbite.cleverkeys.ShowImeWithHardKeyboardRule
import tribixbite.cleverkeys.logRan
import tribixbite.cleverkeys.theme.KeyboardLooks

/**
 * Android 17 memory plan §3.1, A1 and A2 (docs/plans/2026-12-09-android17-memory-limits-test-plan.md):
 * the keyboard's steady state in the units the memory limiter counts, against the checked-in
 * budget table (`src/androidTest/assets/memory-budgets.tsv`, [MemoryBudgets]).
 *
 *  - A1 [hiddenEnglish]: English only, the keyboard shown, its dictionary loaded, then hidden for
 *    30 s (what a keyboard spends most of its life as: plan §2.1's first row).
 *  - A2 [typingEnglish]: English only, 30 word swipes and 100 taps through the keyboard view.
 *  - A2 [typingBilingualWithScene]: English + German with the CleverKeys Aurora scene, the same
 *    workload over words of both languages (plan §2.1's "en + de, Aurora" row).
 *
 * Each asserts Java live, counted (anon + shmem + swap of the UID cgroup where readable, else of
 * `/proc/self/status`; [MemcgProbe]) and, for A2, native live. The budgets are per venue: the
 * GitHub emulators run the DEBUG build, JIT-compiled, x86_64, and their counted figure comes from
 * `/proc/self/status` (API 34–36 images have no app memcg), which includes anonymous pages
 * inherited from Zygote that a phone's cgroup charges to Zygote; so the emulator rows are looser
 * and the phone rows follow the plan. Every row is marked with its basis in the table; the
 * provisional ones are to be replaced by 1.25 × the median of the first three runs (plan §3).
 *
 * Logs `RAN:` once the keyboard is up, `MEM <stage> …` for each sample and `MEM_BUDGET …` for each
 * check (printed by emulator-ci.sh and device-suite.sh). Runs where the orchestrator gives each
 * test a fresh process and data (CI, device-suite.sh): the figures are the process's whole state,
 * so a run without `clearPackageData` after other tests in the same process measures them too.
 * Leaves no trace: IME, preferences and the hardware-keyboard setting are restored.
 */
@RunWith(AndroidJUnit4::class)
class MemoryBudgetInstrumentedTest {

    @get:Rule
    val showImeWithHardKeyboard = ShowImeWithHardKeyboardRule()

    private val ime = ImeMemoryHarness(TAG)

    @Before
    fun setUp() {
        ime.setPrefs(
            LanguagePrefs.PRIMARY to "en",
            LanguagePrefs.SECONDARY to LanguageDisplayNames.NONE,
            LanguagePrefs.MULTILANG to false,
        )
    }

    @After
    fun tearDown() = ime.close()

    @Test
    fun hiddenEnglish() {
        ime.open()
        logRan(TAG, "MemoryBudgetInstrumentedTest#hiddenEnglish venue=${MemoryBudgets.venue.key}")
        ime.hide()
        Thread.sleep(HIDDEN_SETTLE_MS)
        val s = MemcgProbe.sample("A1.hiddenEnglish")
        MemoryBudgets.assertWithin(A1, Metric.JAVA_LIVE, s.javaLiveBytes, s.line())
        MemoryBudgets.assertWithin(A1, Metric.COUNTED, s.countedBytes, s.line())
    }

    @Test
    fun typingEnglish() {
        ime.open()
        logRan(TAG, "MemoryBudgetInstrumentedTest#typingEnglish venue=${MemoryBudgets.venue.key}")
        val committed = ime.typeWorkload(ENGLISH_WORDS, SWIPES, TAPS)
        assertTyped()
        ime.requireDecodesDelivered(A2_EN, SWIPES, committed)
        assertTypingBudgets(A2_EN, MemcgProbe.sample(A2_EN))
    }

    @Test
    fun typingBilingualWithScene() {
        ime.setPrefs(
            LanguagePrefs.SECONDARY to "de",
            LanguagePrefs.MULTILANG to true,
            "theme" to KeyboardLooks.AURORA,
        )
        ime.open()
        // The secondary dictionary loads after the first frame (PredictionCoordinator); wait for
        // the keyboard to report it before typing, so the figure includes it.
        val bilingual = ime.within(30_000L) { tribixbite.cleverkeys.CleverKeysService.getInstance()?.getConfig()?.activeLanguages()?.secondary == "de" }
        check(bilingual) { "German never became the secondary language (${ime.state()})" }
        logRan(TAG, "MemoryBudgetInstrumentedTest#typingBilingualWithScene venue=${MemoryBudgets.venue.key}")
        val committed = ime.typeWorkload(ENGLISH_WORDS.zip(GERMAN_WORDS) { a, b -> listOf(a, b) }.flatten(), SWIPES, TAPS)
        assertTyped()
        ime.requireDecodesDelivered(A2_DE, SWIPES, committed)
        assertTypingBudgets(A2_DE, MemcgProbe.sample(A2_DE))
    }

    /** The workload reached the field: the taps alone type [TAPS] characters. */
    private fun assertTyped() {
        val typed = ime.fieldText().length
        check(typed >= TAPS / 2) { "the workload typed only $typed characters (${ime.state()})" }
    }

    private fun assertTypingBudgets(id: String, s: MemcgProbe.Sample) {
        MemoryBudgets.assertWithin(id, Metric.JAVA_LIVE, s.javaLiveBytes, s.line())
        MemoryBudgets.assertWithin(id, Metric.COUNTED, s.countedBytes, s.line())
        // hardened_malloc (GrapheneOS) reports no native heap: plan §3.8 caveat 2.
        if (s.nativeLiveBytes > 0) {
            MemoryBudgets.assertWithin(id, Metric.NATIVE_LIVE, s.nativeLiveBytes, s.line())
        } else {
            android.util.Log.e(TAG, "SKIPPED: $id native live: the allocator reports no native heap")
        }
    }

    private companion object {
        const val TAG = "MemoryBudgetIT"
        const val A1 = "A1.hiddenEnglish"
        const val A2_EN = "A2.typingEnglish"
        const val A2_DE = "A2.typingBilingualWithScene"

        /** Plan A1: "counted + Java live 30 s after hide". */
        const val HIDDEN_SETTLE_MS = 30_000L

        /** Plan A2: "after 30 synthetic swipes + 100 taps". */
        const val SWIPES = 30
        const val TAPS = 100

        val ENGLISH_WORDS = listOf("hello", "world", "keyboard", "people", "about", "there", "would", "thanks", "today", "where")
        /** Typeable on QWERTY without umlauts or ß. */
        val GERMAN_WORDS = listOf("hallo", "danke", "wasser", "heute", "abend", "zeit", "nicht", "gerne", "morgen", "leben")
    }
}
