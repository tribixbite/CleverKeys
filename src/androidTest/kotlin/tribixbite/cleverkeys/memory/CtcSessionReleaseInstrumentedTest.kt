package tribixbite.cleverkeys.memory

import ai.onnxruntime.OrtEnvironment
import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.Defaults
import tribixbite.cleverkeys.MemoryBudgetTable.Metric
import tribixbite.cleverkeys.TestConfigHelper
import tribixbite.cleverkeys.assumeLogged
import tribixbite.cleverkeys.logRan
import tribixbite.cleverkeys.onnx.ModelLoader
import tribixbite.cleverkeys.swipe.CtcDecodeFixture
import tribixbite.cleverkeys.swipe.CtcEngineAdapter
import tribixbite.cleverkeys.swipe.CtcInstalledPacks

/**
 * Android 17 memory plan §3.5, E1 (docs/plans/2026-12-09-android17-memory-limits-test-plan.md,
 * top-10 item 5): the CTC swipe engine gives its native memory back every time the keyboard
 * releases it.
 *
 * Why it matters now: `TRIM_MEMORY_BACKGROUND` calls `InputCoordinator.releaseSwipeEngines`, which
 * detaches both swipe adapters and calls [CtcEngineAdapter.shutdown] on each (closing the ONNX
 * session), and the next swipe builds new ones. The encoder session asks for XNNPACK first
 * (`ModelLoader.tryXnnpack`), and the voice engine's measurements found ORT's XNNPACK allocator to
 * be one process-wide arena that is never freed (274–540 MB left behind, voice engine skill). If
 * the CTC session did the same, every background trim would add an arena: a slope the memory
 * limiter would eventually kill. Two audits left the question open; this answers it.
 *
 *  - [releasingTheSwipeEngineReturnsItsNativeMemoryEveryCycle]: 10 × (new adapter, one decode of
 *    "keyboard", `shutdown()`), as `releaseSwipeEngines` + the next swipe do. After each shutdown:
 *    the adapter holds no live session (`liveModelAssetsForTest()` empty: the session was closed,
 *    not leaked past `SHUTDOWN_AWAIT_MS`) and native live is sampled. Asserts the growth over
 *    cycles 2 to 10 (floor of the last third − floor of the middle third, [MemcgProbe.growthOf]) against `memory-budgets.tsv` row `E1.ctcSessionRelease` (plan: ≤ 4 MiB; a
 *    session is "~3 MB", ten leaked would be 30). Cycle 1 is excluded: it initialises ORT's
 *    process-wide environment, which stays by design.
 *  - [creatingAndClosingTheEncoderSessionLeavesNoArena]: the session alone, created through
 *    [ModelLoader] exactly as the adapter does (XNNPACK first, the thread count from Config) and
 *    closed, 20 times; the execution provider ORT accepted is logged (`CTC_RELEASE … ep=`), so a
 *    run on a phone with XNNPACK says which allocator was measured. XNNPACK packs the weights when
 *    the session is created, which is where an arena would be taken. Row `E1.sessionCreateClose`.
 *
 * Native live = `Debug.getNativeHeapAllocatedSize()` after GC ([MemcgProbe]). Skipped (logged)
 * where the allocator reports no native heap (GrapheneOS's hardened_malloc, plan §3.8 caveat 2).
 * Logs `RAN:`, `MEM …` per sample and `CTC_RELEASE …` per cycle. Needs only the shipped Latin
 * encoder (`models/ctc_swipe_encoder.onnx` in the app APK), not `-PtestModels`.
 */
@RunWith(AndroidJUnit4::class)
class CtcSessionReleaseInstrumentedTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        CtcInstalledPacks.bind(context)
        assertTrue("Config must initialize before a CTC decode", TestConfigHelper.ensureConfigInitialized(context))
    }

    @Test
    fun releasingTheSwipeEngineReturnsItsNativeMemoryEveryCycle() {
        val layout = CtcDecodeFixture.loadLayout(context, "latn_qwerty_us")
        val baseline = MemcgProbe.sample("E1.baseline")
        assumeLogged(TAG, "native heap not reported by this allocator", baseline.nativeLiveBytes > 0)
        logRan(TAG, "CtcSessionReleaseInstrumentedTest#releasingTheSwipeEngineReturnsItsNativeMemoryEveryCycle venue=${MemoryBudgets.venue.key}")
        val afterRelease = ArrayList<MemcgProbe.Sample>(CYCLES)
        for (cycle in 1..CYCLES) {
            val adapter = CtcEngineAdapter(context)
            val loaded: MemcgProbe.Sample
            try {
                val result = CtcDecodeFixture.decodeBlocking(adapter, layout, "keyboard", "en")
                assertTrue("cycle $cycle: the decode returned no candidates", result.words.isNotEmpty())
                assertEquals("cycle $cycle: one live session while loaded", 1, adapter.liveModelAssetsForTest().size)
                loaded = MemcgProbe.sample("E1.cycle$cycle.loaded")
            } finally {
                // What InputCoordinator.releaseSwipeEngines does to the retired CTC adapter.
                adapter.shutdown()
            }
            assertTrue(
                "cycle $cycle: shutdown left ${adapter.liveModelAssetsForTest()} open (the decode thread outlived SHUTDOWN_AWAIT_MS)",
                adapter.liveModelAssetsForTest().isEmpty(),
            )
            val released = MemcgProbe.sample("E1.cycle$cycle.released")
            afterRelease += released
            Log.i(TAG, "CTC_RELEASE adapter cycle=$cycle baseline=${MemcgProbe.mib(baseline.nativeLiveBytes)} " +
                "loaded=${MemcgProbe.mib(loaded.nativeLiveBytes)} released=${MemcgProbe.mib(released.nativeLiveBytes)}")
        }
        val fromSecond = afterRelease.drop(1)
        MemoryBudgets.assertWithin(
            "E1.ctcSessionRelease", Metric.NATIVE_GROWTH,
            MemcgProbe.growthOf(fromSecond) { it.nativeLiveBytes }.floorGrowthBytes,
            "native after each release: ${afterRelease.map { MemcgProbe.mib(it.nativeLiveBytes) }}",
        )
    }

    @Test
    fun creatingAndClosingTheEncoderSessionLeavesNoArena() {
        val env = OrtEnvironment.getEnvironment()
        val threads = try {
            Config.globalConfig().onnx_xnnpack_threads
        } catch (e: Exception) {
            Defaults.ONNX_XNNPACK_THREADS
        }
        val asset = CtcEngineAdapter.modelAssetFor("en")
        val baseline = MemcgProbe.sample("E1.session.baseline")
        assumeLogged(TAG, "native heap not reported by this allocator", baseline.nativeLiveBytes > 0)
        logRan(TAG, "CtcSessionReleaseInstrumentedTest#creatingAndClosingTheEncoderSessionLeavesNoArena venue=${MemoryBudgets.venue.key}")
        val afterClose = ArrayList<MemcgProbe.Sample>(SESSION_CYCLES)
        var provider = ""
        for (cycle in 1..SESSION_CYCLES) {
            val loaded = ModelLoader(context, env).loadModel(asset, "CtcEncoderRelease", true, threads)
            provider = loaded.executionProvider
            loaded.session.close()
            val closed = MemcgProbe.sample("E1.session.cycle$cycle")
            afterClose += closed
            Log.i(TAG, "CTC_RELEASE session cycle=$cycle ep=$provider threads=$threads " +
                "baseline=${MemcgProbe.mib(baseline.nativeLiveBytes)} closed=${MemcgProbe.mib(closed.nativeLiveBytes)}")
        }
        MemoryBudgets.assertWithin(
            "E1.sessionCreateClose", Metric.NATIVE_GROWTH,
            MemcgProbe.growthOf(afterClose.drop(1)) { it.nativeLiveBytes }.floorGrowthBytes,
            "execution provider $provider; native after each close: ${afterClose.map { MemcgProbe.mib(it.nativeLiveBytes) }}",
        )
    }

    private companion object {
        const val TAG = "CtcSessionRelease"

        /** Plan E1: "10 × (decode, releaseSwipeEngines(), decode)". */
        const val CYCLES = 10

        /** Session-only cycles: cheap (~100 ms each), so twice as many for a clearer slope. */
        const val SESSION_CYCLES = 20
    }
}
