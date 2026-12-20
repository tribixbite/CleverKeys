package tribixbite.cleverkeys.memory

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.CleverKeysService
import tribixbite.cleverkeys.Keyboard2View
import tribixbite.cleverkeys.LanguageDisplayNames
import tribixbite.cleverkeys.LanguagePrefs
import tribixbite.cleverkeys.MemoryBudgetTable.Metric
import tribixbite.cleverkeys.ShowImeWithHardKeyboardRule
import tribixbite.cleverkeys.assumeLogged
import tribixbite.cleverkeys.logRan
import java.lang.ref.WeakReference

/**
 * Android 17 memory plan §3.2, leak loops B1, B3, B8 and B9
 * (docs/plans/2026-12-09-android17-memory-limits-test-plan.md): a keyboard that keeps a little
 * of each show, language switch, rotation or service lifetime grows until the memory limiter (or
 * lmkd) kills it, and no steady-state budget sees a slope. Each test runs warm-up cycles first
 * (caches, JIT, the first dictionary and trie builds, and the show-path state that fills over the
 * first ~10 shows on the emulator), then N measured cycles, sampling after every one
 * ([MemcgProbe]), and asserts the growth over the measured samples against the budget table
 * (`memory-budgets.tsv`, rows `B*`): Java live, native live (where the allocator reports it) and
 * counted memory. Growth is the floor of the last third of the samples minus the floor of the
 * middle third ([MemcgProbe.growthOf], `MemoryGrowthEstimator`, which says why): per-sample noise is
 * one-sided (memory still held by the cycle's own work), so it moves single samples but not the
 * floor, which a retention raises; and a one-time step that settles in the first third is not a
 * leak. Every figure is logged (`MEM_GROWTH`) with the Theil–Sen slope, the settling step and the
 * old `last − first`, for comparison.
 *
 * What the first runs showed, and what changed for it (2026-12-11):
 *  - API 34 emulator, CI run 48715514126: B1's Java live swung 39-67 MiB from cycle to cycle and
 *    failed on `last − first`. The logcat shows why: every show prewarmed the CTC engine, and the
 *    next show (~0.6 s later) cancelled the half-built en trie (0.5-0.7 s there) and started it
 *    again: 29 builds, 6 finished, each holding 20-30 MiB of build garbage at sample time. Fixed in
 *    production (a show no longer restarts a warm-up for the same languages:
 *    `PredictionTaskRunner.submitBackgroundUnlessRunning`).
 *  - Galaxy Note10+ (API 31): B1 and B8 failed on NATIVE growth, a single 17 MiB step at the
 *    second measured cycle and flat after: the CTC trie and ORT session, built by that prewarm after
 *    the warm-up had ended. Each loop now [primeSwipeEngine]s before warming up (one swipe decodes,
 *    which builds the engine synchronously), and the estimator ignores an early step anyway.
 *  - Warm-ups (plan §3.2 said 5 for all): B1 12 and B8 10, from the emulator floors (rising for the
 *    first 8 and 4 measured cycles, flat after; part of that was the restarted trie build); B3 5;
 *    B9 3 (each one is a whole service lifetime) with 6 measured, so its thirds are 2 samples.
 *
 * Heap dumps ([MemoryHeapDump]): a loop whose checks fail dumps the heap before rethrowing, and
 * `-e memHeapDump 1` dumps at the end of every loop; CI uploads them (`memory-heapdumps-*`) and
 * `tools/hprof_retention.py` reads them.
 *
 *  - B1 [showHide] (N 30): `onStartInputView` / `onFinishInputView` / `onWindowHidden`; also
 *    asserts that the keyboard views seen across the cycles are not kept: at most
 *    [MAX_LIVE_KEYBOARD_VIEWS] still reachable after a GC.
 *  - B3 [languageSwitches] (N 10 rounds of en → de → fr → en, one swipe in each): the CTC trie
 *    memo and ONNX session LRU, the word predictor's dictionaries.
 *  - B8 [rotation] (N 10): `onConfigurationChanged`, the rotation guards, both backdrop paintings;
 *    the same view-count assertion as B1.
 *  - B9 [serviceRecreation] (N 6): switching to another IME and back destroys the service and
 *    makes a new one; the path that leaked a whole service with its dictionaries twice (2026-09-10,
 *    2026-11-26, 18 MiB per retired service).
 *
 * Retired services (B9): on the API 34 emulator every retired service stays reachable
 * (`retiredAlive=10 total=10` in run 48715514126; 0 of 10 on the Pixel 8 Pro and the Note10+). The
 * root is the framework's, proven on two emulator dumps (docs/audit/2026-09-10-memory-oom-root-cause.md):
 * a JNI global on `WindowOnBackInvokedDispatcher$OnBackInvokedCallbackWrapper` (a binder stub
 * system_server holds until it collects its proxy) → `CallbackRef.mStrongRef` →
 * InputMethodService's back-callback lambda → the service. The app cannot release that reference,
 * so a retired service must be cheap: the budget is what such a shell may cost, and
 * `CleverKeysService.onDestroy` releases its views and engines. The test logs the count
 * (`MEM_RETIRED`) so the slope stays visible.
 *
 * The CI keyboard-binding pitfalls (orchestrator `clearPackageData`, the debug IME left as the
 * default, lost show requests, the late dictionary) are handled by [ImeMemoryHarness] through
 * `ImeTestSupport`. Leaves no trace: IME, rotation, preferences, hardware-keyboard setting restored.
 */
@RunWith(AndroidJUnit4::class)
class ImeMemoryLeakInstrumentedTest {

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
    fun showHide() {
        ime.open()
        primeSwipeEngine()
        logRan(TAG, "ImeMemoryLeakInstrumentedTest#showHide venue=${MemoryBudgets.venue.key}")
        val views = ArrayList<WeakReference<Keyboard2View>>()
        val samples = cycles(B1, warmups = 12, measured = 30) {
            ime.hide()
            ime.show()
            ime.keyboardViewRef()?.let(views::add)
        }
        verified(B1) {
            assertGrowth(B1, samples)
            assertViewsReleased(B1, views)
        }
    }

    @Test
    fun languageSwitches() {
        ime.open()
        logRan(TAG, "ImeMemoryLeakInstrumentedTest#languageSwitches venue=${MemoryBudgets.venue.key}")
        // No priming: every round swipes in each language, so the warm-up builds the engines.
        var swipes = 0
        var committed = 0
        val samples = cycles(B3, warmups = 5, measured = 10) {
            for ((language, word) in LANGUAGE_ROUND) {
                swipes++
                if (switchPrimaryAndSwipe(language, word)) committed++
            }
        }
        Log.i(TAG, "MEM_WORKLOAD $B3 swipes=$swipes committed=$committed")
        // A workload whose decodes deliver nothing passes the budget with lower figures (change
        // audit 2026-12-18): the decoders' per-language state is what B3 measures.
        ime.requireDecodesDelivered(B3, swipes, committed)
        verified(B3) { assertGrowth(B3, samples) }
    }

    @Test
    fun rotation() {
        ime.open()
        ime.requirePortrait()
        primeSwipeEngine()
        logRan(TAG, "ImeMemoryLeakInstrumentedTest#rotation venue=${MemoryBudgets.venue.key}")
        val views = ArrayList<WeakReference<Keyboard2View>>()
        val samples = cycles(B8, warmups = 10, measured = 10) {
            ime.rotateAndBack()
            ime.keyboardViewRef()?.let(views::add)
        }
        verified(B8) {
            assertGrowth(B8, samples)
            assertViewsReleased(B8, views)
        }
    }

    @Test
    fun serviceRecreation() {
        ime.open()
        val other = ime.otherIme()
        assumeLogged(TAG, "B9 needs a second enabled IME to switch to", other != null)
        logRan(TAG, "ImeMemoryLeakInstrumentedTest#serviceRecreation venue=${MemoryBudgets.venue.key} other=$other")
        val retired = ArrayList<WeakReference<CleverKeysService>>()
        // Each new service builds its own engine on its first show; one primed swipe per cycle
        // keeps that build out of the sample (it is not a retention of the retired one).
        primeSwipeEngine()
        val samples = cycles(B9, warmups = 3, measured = 6) {
            ime.serviceRef()?.let(retired::add)
            ime.recreateService(other!!)
            primeSwipeEngine()
        }
        // Counted after the last sample's GC: services that a recreation left reachable.
        Log.i(MemcgProbe.TAG, "MEM_RETIRED $B9 retiredAlive=${ime.alive(retired)} total=${retired.size}")
        // The dump (on failure or request) is taken here, while the retired services are still
        // reachable, so tools/hprof_retention.py can name their root and what they hold.
        verified(B9) { assertGrowth(B9, samples) }
    }

    /**
     * One word swiped and a space, so the swipe engine (CTC trie + ORT session, or geometric
     * index) is built now, synchronously in the decode, and not by a show's background prewarm in
     * the middle of the measured cycles (the Note10+'s 17 MiB native step). Logged; a swipe that
     * commits nothing still ran the decode and built the engine.
     */
    private fun primeSwipeEngine() {
        val committed = ime.swipe(PRIME_WORD)
        ime.tap(" ")
        Log.i(TAG, "MEM_PRIME swipe '$PRIME_WORD' committed=$committed")
    }

    /**
     * Runs [checks]; when one fails, dumps the heap ([MemoryHeapDump]) before rethrowing, and with
     * `-e memHeapDump 1` dumps after they pass too. Call with no strong app reference in the frame.
     */
    private fun verified(id: String, checks: () -> Unit) {
        try {
            checks()
        } catch (e: AssertionError) {
            MemoryHeapDump.write(id, "failed")
            throw e
        }
        if (MemoryHeapDump.requested) MemoryHeapDump.write(id, "requested")
    }

    /**
     * [warmups] unmeasured runs of [cycle], then a sample, then [measured] runs each followed by a
     * sample. Returns the measured samples (the first is the post-warm-up baseline).
     */
    private fun cycles(id: String, warmups: Int, measured: Int, cycle: () -> Unit): List<MemcgProbe.Sample> {
        repeat(warmups) { cycle() }
        val samples = ArrayList<MemcgProbe.Sample>(measured + 1)
        samples += MemcgProbe.sample("$id.warm")
        for (i in 1..measured) {
            cycle()
            samples += MemcgProbe.sample("$id.cycle$i")
        }
        return samples
    }

    /**
     * Java, native (where reported) and counted growth over [samples] ([MemcgProbe.growthOf]), each
     * logged as `MEM_GROWTH` before any is asserted, so a failure on the first metric still leaves
     * the other two in the log.
     */
    private fun assertGrowth(id: String, samples: List<MemcgProbe.Sample>) {
        val trace = samples.joinToString(" ") { "${MemcgProbe.mib(it.javaLiveBytes)}/${MemcgProbe.mib(it.nativeLiveBytes)}/${MemcgProbe.mib(it.countedBytes)}" }
        val unstable = samples.count { !it.gcStable }
        val context = "java/native/counted per sample: $trace; samples whose GC did not settle: $unstable"
        val hasNative = samples.all { it.nativeLiveBytes > 0 }
        val checks = buildList {
            add(Metric.JAVA_GROWTH to MemcgProbe.growthOf(samples) { it.javaLiveBytes })
            if (hasNative) add(Metric.NATIVE_GROWTH to MemcgProbe.growthOf(samples) { it.nativeLiveBytes })
            add(Metric.COUNTED_GROWTH to MemcgProbe.growthOf(samples) { it.countedBytes })
        }
        for ((metric, estimate) in checks) Log.i(MemcgProbe.TAG, "MEM_GROWTH $id ${metric.key} ${estimate.describe()}")
        if (!hasNative) Log.e(TAG, "SKIPPED: $id native growth: the allocator reports no native heap")
        for ((metric, estimate) in checks) MemoryBudgets.assertWithin(id, metric, estimate.floorGrowthBytes, context)
    }

    /**
     * The keyboard views seen across the cycles are released: after the last sample's GC at most
     * [MAX_LIVE_KEYBOARD_VIEWS] are still reachable. A view kept per cycle would leave one per cycle.
     */
    private fun assertViewsReleased(id: String, views: List<WeakReference<Keyboard2View>>) {
        MemcgProbe.sample("$id.views")
        val distinct = ime.distinctLive(views)
        val alive = ime.alive(distinct)
        Log.i(MemcgProbe.TAG, "MEM_VIEWS $id distinctViewsSeen=${distinct.size} alive=$alive")
        assertTrue(
            "$id: $alive of the ${distinct.size} keyboard views seen are still reachable after a GC " +
                "(at most $MAX_LIVE_KEYBOARD_VIEWS: the current one and one the window may not have released yet)",
            alive <= MAX_LIVE_KEYBOARD_VIEWS,
        )
    }

    /**
     * Sets the primary language, waits until the keyboard serves it, and swipes [word] once.
     * Returns whether the swipe committed text ([ImeMemoryHarness.swipe]).
     */
    private fun switchPrimaryAndSwipe(language: String, word: String): Boolean {
        ime.setPrefs(LanguagePrefs.PRIMARY to language)
        val switched = ime.within(15_000L) { CleverKeysService.getInstance()?.getConfig()?.activeLanguages()?.primary == language }
        check(switched) { "the keyboard did not switch to $language (${ime.state()})" }
        check(tribixbite.cleverkeys.ImeTestSupport.awaitPredictorReady()) { "no dictionary after switching to $language (${ime.state()})" }
        val committed = ime.swipe(word)
        ime.tap(" ")
        return committed
    }

    private companion object {
        const val TAG = "ImeMemoryLeakIT"
        const val B1 = "B1.showHide"
        const val B3 = "B3.languageSwitches"
        const val B8 = "B8.rotation"
        const val B9 = "B9.serviceRecreation"

        /** Swiped once before the warm-up ([primeSwipeEngine]); typeable on every Latin layout. */
        const val PRIME_WORD = "hello"

        /** The current view, plus one a window may still reference until its next traversal. */
        const val MAX_LIVE_KEYBOARD_VIEWS = 2

        /** Plan B3: en → de → fr → en, with one decode each (words typeable on QWERTY). */
        val LANGUAGE_ROUND = listOf("en" to "hello", "de" to "danke", "fr" to "merci", "en" to "world")
    }
}
