package tribixbite.cleverkeys

import android.content.Context
import android.content.res.Resources
import android.graphics.PointF
import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.swipe.CtcAdapterHarness
import tribixbite.cleverkeys.swipe.CtcAdapterHarness.Companion.setField
import tribixbite.cleverkeys.swipe.CtcEngineAdapter
import tribixbite.cleverkeys.swipe.GeometricEngineAdapter
import tribixbite.cleverkeys.swipe.ctc.CtcPackModel
import java.io.File
import java.nio.file.Files

/**
 * The CTC dispatcher's fall-through to the geometric engine (test-coverage audit 2026-12-09,
 * row 6): `InputCoordinator.performCtcSwipeTyping` hands a swipe to geometric, instead of
 * dispatching a decode that could only clear the bar, when the language's encoder is latched
 * dead, when CTC does not serve the language, and when the language's lexicon source is absent.
 * A dead SCRIPT encoder leaves English on CTC.
 *
 * Mock tier. REAL: [InputCoordinator.handleSwipeTyping] and its gates (Objenesis-allocated, as in
 * [InputCoordinatorEngineInputTest]), the [SwipeEngineRouter], and the CTC adapter's own latch,
 * language and lexicon answers ([CtcAdapterHarness]: the latch is reached by failing real loads).
 * The adapter is a spy only so that `supportsLayout` (keyboard geometry) and `decodeAsync` (the
 * decode itself) are recorded instead of run; the geometric adapter is a recording mock.
 */
class InputCoordinatorCtcFallthroughTest {

    private lateinit var filesDir: File
    private lateinit var harness: CtcAdapterHarness
    private lateinit var config: Config
    private lateinit var coordinator: InputCoordinator
    private lateinit var ctc: CtcEngineAdapter
    private lateinit var geometric: GeometricEngineAdapter
    private lateinit var language: String
    private lateinit var board: KeyboardData
    private val resources = mockk<Resources>(relaxed = true)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        config = mockk(relaxed = true)
        config.swipe_typing_enabled = true
        config.swipe_engine_mode = "ctc"
        config.active_secondary_language = null
        mockkObject(Config.Companion)
        every { Config.globalConfig() } returns config
        every { Config.globalConfigOrNull() } returns config

        val view = mockk<Keyboard2View>(relaxed = true)
        board = board("latin", "latn_qwerty_us")
        every { view.getKeyboard() } answers { board }
        every { view.geometryParams() } returns mockk(relaxed = true)
        every { view.width } returns 1000
        every { view.height } returns 300
        mockkObject(KeyboardGeometry)
        every { KeyboardGeometry.computeKeyRects(any<KeyboardData>(), any()) } returns emptyList()

        filesDir = Files.createTempDirectory("ck-ctc-fallthrough").toFile()
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns filesDir
        harness = CtcAdapterHarness(context)
        ctc = spyk(harness.adapter())
        every { ctc.supportsLayout(any(), any(), any(), any(), any()) } returns true
        every { ctc.decodeAsync(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns Unit
        geometric = mockk(relaxed = true)

        language = "en"
        val dictionaries = mockk<DictionaryManager>(relaxed = true)
        every { dictionaries.getCurrentLanguage() } answers { language }
        val predictions = mockk<PredictionCoordinator>(relaxed = true)
        every { predictions.getDictionaryManager() } returns dictionaries

        coordinator = ObjenesisStd().newInstance(InputCoordinator::class.java)
        coordinator.setField("config", config)
        coordinator.setField("contextTracker", PredictionContextTracker())
        coordinator.setField("predictionCoordinator", predictions)
        coordinator.setField("keyboardViewProvider", { view })
        coordinator.setField("ctcAdapter", ctc)
        coordinator.setField("geometricAdapter", geometric)
    }

    @After
    fun tearDown() {
        filesDir.deleteRecursively()
        unmockkAll()
    }

    private fun board(script: String, name: String): KeyboardData = mockk<KeyboardData>(relaxed = true).also {
        every { it.script } returns script
        every { it.name } returns name
    }

    private val path = listOf(PointF(50f, 100f), PointF(140f, 100f), PointF(240f, 100f))
    private val times = listOf(0L, 80L, 160L)

    private fun swipeIn(lang: String) {
        language = lang
        coordinator.handleSwipeTyping(
            swipedKeys = emptyList(), swipePath = path, timestamps = times,
            ic = null, editorInfo = null, resources = resources,
        )
    }

    private fun ctcDecodes() =
        verify { ctc.decodeAsync(any(), any(), any(), any(), any(), any(), language, any(), any(), any()) }

    private fun noCtcDecode() =
        verify(exactly = 0) { ctc.decodeAsync(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }

    private fun geometricDecodes(times: Int) =
        verify(exactly = times) { geometric.decodeAsync(any(), any(), any(), any(), any(), any(), any(), any()) }

    /** Installs a `ru` pack: a lexicon, and an encoder file (that never verifies here). */
    private fun installRussianPack() {
        File(filesDir, "langpacks/ru").mkdirs()
        File(filesDir, "langpacks/ru/dictionary.bin").writeBytes(ByteArray(64))
        CtcPackModel.packModelFile(filesDir, "ru")!!.writeBytes(ByteArray(64) { 7 })
    }

    @Test
    fun aLatchedEncoderSendsTheSwipeToGeometric() {
        installRussianPack()
        repeat(3) { CtcAdapterHarness.loadModel(ctc, "ru") }
        assertWithMessage("precondition: the ru encoder is latched").that(ctc.isModelPermanentlyUnavailable("ru")).isTrue()
        assertWithMessage("precondition: every other gate would let ru through")
            .that(CtcEngineAdapter.supportsLanguage("ru") && ctc.hasLexiconSource("ru")).isTrue()

        swipeIn("ru")

        noCtcDecode()
        geometricDecodes(1)
    }

    @Test
    fun aDeadScriptEncoderLeavesEnglishOnCtc() {
        installRussianPack()
        repeat(3) { CtcAdapterHarness.loadModel(ctc, "ru") }

        swipeIn("en")

        ctcDecodes()
        geometricDecodes(0)
    }

    /** Not latched yet (one failure): the swipe still goes to CTC, which retries the load. */
    @Test
    fun anEncoderThatFailedOnceIsStillTried() {
        installRussianPack()
        CtcAdapterHarness.loadModel(ctc, "ru")

        swipeIn("ru")

        ctcDecodes()
        geometricDecodes(0)
    }

    @Test
    fun aLanguageCtcDoesNotServeGoesToGeometric() {
        assertWithMessage("precondition: no CTC lexicon for Turkish").that(CtcEngineAdapter.supportsLanguage("tr")).isFalse()

        swipeIn("tr")

        noCtcDecode()
        geometricDecodes(1)
    }

    /** A served language whose pack was never imported (a restored preference): no lexicon source. */
    @Test
    fun aServedLanguageWithoutItsPackGoesToGeometric() {
        assertWithMessage("precondition: ru is served when its pack is there").that(CtcEngineAdapter.supportsLanguage("ru")).isTrue()
        assertWithMessage("precondition: no pack").that(ctc.hasLexiconSource("ru")).isFalse()

        swipeIn("ru")

        noCtcDecode()
        geometricDecodes(1)
    }

    // ── The secondary language on a board the primary is not written in (#31, 2026-12-30) ──

    /** [decodedIn] is the language handed to CTC, [merged] the secondary merged into the slate. */
    private fun ctcDecodedOnceIn(decodedIn: String, merged: String?) =
        verify(exactly = 1) { ctc.decodeAsync(any(), any(), any(), any(), any(), any(), decodedIn, merged, any(), any()) }

    /** English primary, Russian secondary, ЙЦУКЕН: every swipe said "No word found". */
    @Test
    fun aCyrillicBoardUnderEnglishDecodesInTheRussianSecondary() {
        installRussianPack()
        board = board("cyrillic", "cyrl_jcuken_ru")
        config.active_secondary_language = "ru"

        swipeIn("en")

        ctcDecodedOnceIn("ru", merged = null)
        geometricDecodes(0)
    }

    /** The Latin board of the same user keeps English. */
    @Test
    fun theLatinBoardOfTheSamePairStaysOnThePrimary() {
        installRussianPack()
        config.active_secondary_language = "ru"

        swipeIn("en")

        ctcDecodedOnceIn("en", merged = "ru")
    }

    /** The other way round: Russian primary, English secondary, QWERTY. */
    @Test
    fun aLatinBoardUnderRussianDecodesInTheEnglishSecondary() {
        installRussianPack()
        config.active_secondary_language = "en"

        swipeIn("ru")

        ctcDecodedOnceIn("en", merged = null)
    }

    /** A secondary CTC does not serve reaches geometric in the secondary, not in the primary. */
    @Test
    fun aSecondaryOnlyGeometricServesIsDecodedThere() {
        board = board("devanagari", "deva_inscript")
        config.active_secondary_language = "hi"

        swipeIn("en")

        noCtcDecode()
        verify(exactly = 1) { geometric.decodeAsync(any(), any(), any(), any(), any(), any(), "hi", any()) }
    }

    @Test
    fun withoutASecondaryTheCyrillicBoardStillDecodesInThePrimary() {
        board = board("cyrillic", "cyrl_jcuken_ru")
        every { ctc.supportsLayout(any(), any(), any(), any(), any()) } returns false

        swipeIn("en")

        noCtcDecode()
        verify(exactly = 1) { geometric.decodeAsync(any(), any(), any(), any(), any(), any(), "en", any()) }
    }
}
