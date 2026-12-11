package tribixbite.cleverkeys.swipe

import android.content.Context
import android.graphics.PointF
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkClass
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.KeyboardData
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.swipe.ctc.CtcPackModel
import java.io.File
import java.nio.file.Files

/**
 * The CTC adapter when a decode cannot be served (test-coverage audit 2026-12-09, rows 6 and 13).
 *
 * Row 6, the encoder load latch ([CtcEngineAdapter.isModelPermanentlyUnavailable]): a failing
 * load is retried up to three times and then latched for its model ASSET only, so a dead script
 * encoder never disables English; importing the pack again (new bytes on disk) lifts the latch.
 * Until now pinned by source text only (`CoreImeHygieneDriftTest`).
 *
 * Row 13, [CtcEngineAdapter.decodeAsync]: a decode whose lexicon or ONNX session is missing, or
 * whose encoder throws (an Exception or an Error), reports `onDecodeFailure` and never an empty
 * slate; a decode superseded by a newer swipe delivers nothing at all, even when its failure was
 * already on its way to the main thread.
 *
 * Mock tier. The adapter is Objenesis-allocated (its constructor builds a main-looper Handler and
 * the ORT environment) with only the fields these paths touch seeded; the real `modelOrNull`,
 * `decodeAsync`, generation guard and [CtcDecodeDelivery] run. The worker is a queue run by the
 * test ([worker]), the main thread another ([main]). For row 13 the adapter is a spy whose
 * private input builders (`layoutFor`, `lexiconFor`, `modelOrNull`) are stubbed: the decode body
 * after them is real. Script encoders are pack-delivered and pinned by sha256, so a missing or
 * wrong `langpacks/ru/model.onnx` is a load failure that never reaches ORT.
 */
class CtcEngineAdapterFailureTest {

    private lateinit var filesDir: File
    private lateinit var context: Context
    private lateinit var harness: CtcAdapterHarness
    private val worker get() = harness.worker
    private val main get() = harness.main

    /** Encoder load attempts that failed, as the adapter logs each one. */
    private var loadFailuresLogged = 0

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } answers {
            if (secondArg<String>().startsWith("CTC encoder load failed")) loadFailuresLogged++
            0
        }

        mockkObject(Config.Companion)
        val config = mockk<Config>(relaxed = true)
        every { Config.globalConfig() } returns config
        every { Config.globalConfigOrNull() } returns config

        filesDir = Files.createTempDirectory("ck-ctc-latch").toFile()
        context = mockk(relaxed = true)
        every { context.filesDir } returns filesDir
        harness = CtcAdapterHarness(context)
    }

    @After
    fun teardown() {
        filesDir.deleteRecursively()
        unmockkAll()
    }

    private fun adapter(): CtcEngineAdapter = harness.adapter()

    private fun loadModel(adapter: CtcEngineAdapter, language: String): Any? = CtcAdapterHarness.loadModel(adapter, language)

    private fun drainMain() = harness.drainMain()

    // ------------------------------------------------------------------ row 6: the latch

    @Test
    fun aFailingEncoderLoadIsRetriedThreeTimesThenLatched() {
        val adapter = adapter()

        for (attempt in 1..3) {
            assertWithMessage("not latched before attempt $attempt")
                .that(adapter.isModelPermanentlyUnavailable("ru")).isFalse()
            assertThat(loadModel(adapter, "ru")).isNull()
        }

        assertWithMessage("latched after the third failure").that(adapter.isModelPermanentlyUnavailable("ru")).isTrue()
        assertThat(loadModel(adapter, "ru")).isNull()
        assertWithMessage("a latched asset is not loaded again (no retry storm)").that(loadFailuresLogged).isEqualTo(3)
    }

    @Test
    fun aDeadScriptEncoderDoesNotDisableEnglish() {
        val adapter = adapter()
        repeat(3) { loadModel(adapter, "ru") }
        assertThat(adapter.isModelPermanentlyUnavailable("ru")).isTrue()

        assertWithMessage("English decodes against another asset")
            .that(CtcEngineAdapter.modelAssetFor("en")).isNotEqualTo(CtcEngineAdapter.modelAssetFor("ru"))
        assertThat(adapter.isModelPermanentlyUnavailable("en")).isFalse()
    }

    /** Importing the pack again replaces the bytes the failures were counted against. */
    @Test
    fun aReimportedPackLiftsTheLatchAndGetsAFreshBudget() {
        val adapter = adapter()
        repeat(3) { loadModel(adapter, "ru") }
        assertThat(adapter.isModelPermanentlyUnavailable("ru")).isTrue()

        val packModel = requireNotNull(CtcPackModel.packModelFile(filesDir, "ru"))
        packModel.parentFile!!.mkdirs()
        packModel.writeBytes(ByteArray(64) { 7 }) // a pack whose model does not verify

        assertWithMessage("other bytes on disk: the old verdict no longer holds")
            .that(adapter.isModelPermanentlyUnavailable("ru")).isFalse()
        repeat(2) { assertThat(loadModel(adapter, "ru")).isNull() }
        assertWithMessage("two failures into the new budget").that(adapter.isModelPermanentlyUnavailable("ru")).isFalse()
        assertThat(loadModel(adapter, "ru")).isNull()
        assertWithMessage("three failures of the new bytes latch again").that(adapter.isModelPermanentlyUnavailable("ru")).isTrue()
        assertThat(loadFailuresLogged).isEqualTo(6)
    }

    // ------------------------------------------------------------------ row 13: decodeAsync

    private val keyboard = mockk<KeyboardData>(relaxed = true)
    private val params = mockk<KeyboardGeometry.Params>(relaxed = true)
    private val path = List(5) { PointF(100f + it * 50f, 120f) }
    private val times = List(5) { it * 40L }

    private fun privateClass(name: String) = Class.forName("tribixbite.cleverkeys.swipe.CtcEngineAdapter\$$name").kotlin

    /**
     * A spy whose decode inputs are stubbed: a layout, then [lexicon] (null = none), then
     * [model] (null = no session).
     */
    private fun decodingAdapter(lexicon: Boolean, model: OnnxCtcEmissionModel?): CtcEngineAdapter {
        val spy = spyk(adapter(), recordPrivateCalls = true)
        every {
            spy["layoutFor"](any<KeyboardData>(), any<KeyboardGeometry.Params>(), any<Float>(), any<Float>(), any<String>())
        } returns mockkClass(privateClass("MappedLayout"), relaxed = true)
        every { spy["lexiconFor"](any<String>()) } returns
            (if (lexicon) mockkClass(privateClass("TrieMemo"), relaxed = true) else null)
        every { spy["modelOrNull"](any<String>()) } returns model
        return spy
    }

    private class Outcome {
        var results = 0
        var failures = 0
    }

    private fun CtcEngineAdapter.decode(outcome: Outcome, points: List<PointF> = path, stamps: List<Long> = times) =
        decodeAsync(
            keyboard, params, 1080f, 600f, points, stamps, "en",
            onDecodeFailure = { outcome.failures++ },
        ) { outcome.results++ }

    @Test
    fun aMissingLexiconIsADecodeFailureNotAnEmptySlate() {
        val adapter = decodingAdapter(lexicon = false, model = mockk(relaxed = true))
        val outcome = Outcome()

        adapter.decode(outcome)
        worker.runAll(); drainMain()

        assertThat(outcome.failures).isEqualTo(1)
        assertThat(outcome.results).isEqualTo(0)
    }

    @Test
    fun aMissingSessionIsADecodeFailureNotAnEmptySlate() {
        val adapter = decodingAdapter(lexicon = true, model = null)
        val outcome = Outcome()

        adapter.decode(outcome)
        worker.runAll(); drainMain()

        assertThat(outcome.failures).isEqualTo(1)
        assertThat(outcome.results).isEqualTo(0)
    }

    @Test
    fun anEncoderThatThrowsIsADecodeFailure() {
        val model = mockk<OnnxCtcEmissionModel>()
        every { model.emit(any(), any()) } throws IllegalStateException("test: ORT session.run failed")
        val adapter = decodingAdapter(lexicon = true, model = model)
        val outcome = Outcome()

        adapter.decode(outcome)
        worker.runAll(); drainMain()

        assertThat(outcome.failures).isEqualTo(1)
        assertThat(outcome.results).isEqualTo(0)
    }

    /** An Error too (review 2026-11-14): before, it vanished into the executor's Future and no callback fired. */
    @Test
    fun anEncoderThatRunsOutOfMemoryIsADecodeFailure() {
        val model = mockk<OnnxCtcEmissionModel>()
        every { model.emit(any(), any()) } throws OutOfMemoryError("test: emission matrix")
        val adapter = decodingAdapter(lexicon = true, model = model)
        val outcome = Outcome()

        adapter.decode(outcome)
        worker.runAll(); drainMain()

        assertThat(outcome.failures).isEqualTo(1)
        assertThat(outcome.results).isEqualTo(0)
    }

    /**
     * A decode finished and its failure is queued for the main thread when the user swipes again.
     * Since the 2026-12-10 robustness audit (F11) the adapter no longer withholds a superseded
     * swipe's answer: every swipe is answered exactly once, and InputCoordinator's
     * SwipeCommitOrder commits them in swipe order (before, the older word was silently dropped).
     */
    @Test
    fun aSupersededDecodesQueuedFailureIsStillDelivered() {
        val adapter = decodingAdapter(lexicon = true, model = null)
        val older = Outcome()
        val newer = Outcome()

        adapter.decode(older)
        worker.runAll()
        assertWithMessage("precondition: the older failure is queued for the main thread").that(main).hasSize(1)
        adapter.decode(newer, points = emptyList(), stamps = emptyList()) // a degenerate newer swipe
        drainMain()

        assertWithMessage("the older decode is answered once (its failure)").that(older.failures + older.results).isEqualTo(1)
        assertWithMessage("the older decode's answer is the failure").that(older.failures).isEqualTo(1)
        assertWithMessage("the newer swipe got its (empty) result").that(newer.results).isEqualTo(1)
    }

    /** Two real decodes (F11): both reach their callbacks, each exactly once; ordering is the coordinator's job. */
    @Test
    fun bothOfTwoQueuedDecodesDeliverOnce() {
        val adapter = decodingAdapter(lexicon = true, model = null)
        val older = Outcome()
        val newer = Outcome()

        adapter.decode(older)
        adapter.decode(newer)
        worker.runAll(); drainMain()

        assertWithMessage("the older decode is answered once").that(older.failures + older.results).isEqualTo(1)
        assertWithMessage("the newer decode is answered once").that(newer.failures + newer.results).isEqualTo(1)
        assertThat(newer.failures).isEqualTo(1)
    }
}
