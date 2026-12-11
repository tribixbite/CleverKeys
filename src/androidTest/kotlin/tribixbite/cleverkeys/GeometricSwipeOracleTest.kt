package tribixbite.cleverkeys

import android.content.Context
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.swipe.GeometricEngineAdapter
import tribixbite.cleverkeys.swipe.SwipeEngineRouter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * WP9 R-1 step 9 — geometric-engine oracle (instrumented leg).
 *
 * Pins the NEW behavior steps 7-8 introduce: a non-QWERTY layout (Dvorak here — non-QWERTY
 * by routing, English dictionary bundled so no langpack import is needed) yields swipe
 * suggestions through the REAL adapter + engine + bundled `en_enhanced.bin`, and those
 * results ride the SAME SuggestionHandler seam as CTC results — so the parity pins
 * (password guard, shift transform, commit engine) are asserted against real geo output.
 *
 * Routing itself is pinned by SwipeEngineRouterTest (pure JVM); this class re-pins it once
 * against real KeyboardData instances.
 *
 * Perf gate: p95 of adapter-convert + engine-decode round-trips (warm) must stay well under
 * the swipe-to-suggestion latency budget. The engine core measured ~2-3 ms warm at 98k words
 * on JVM; the gate here is deliberately loose (150 ms) to absorb emulator scheduling noise
 * while still catching an accidental synchronous rebuild per decode.
 */
@RunWith(AndroidJUnit4::class)
class GeometricSwipeOracleTest {

    private lateinit var context: Context

    private class TestInputConnection(target: EditText) : BaseInputConnection(target, true) {
        fun bufferText(): String = editable?.toString() ?: ""
    }

    private class Harness(
        val config: Config,
        val contextTracker: PredictionContextTracker,
        val suggestionBar: SuggestionBar,
        val suggestionHandler: SuggestionHandler,
        val inputCoordinator: InputCoordinator,
        val inputConnection: TestInputConnection,
        val resources: android.content.res.Resources,
    )

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
    }

    private fun onMain(block: () -> Unit) {
        val latch = CountDownLatch(1)
        var thrown: Throwable? = null
        Handler(Looper.getMainLooper()).post {
            try { block() } catch (t: Throwable) { thrown = t } finally { latch.countDown() }
        }
        assertTrue("main-thread block did not run within 10 s", latch.await(10, TimeUnit.SECONDS))
        thrown?.let { throw it }
    }

    private fun textEditor() = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT
        packageName = "com.example.app"
    }

    private fun passwordEditor() = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        packageName = "com.example.app"
    }

    // ── layout + trace fixtures ─────────────────────────────────────────────────────

    private val frameW = 1080f
    private val frameH = 640f

    private fun loadLayout(layoutName: String): KeyboardData {
        // Layout definitions ship as RAW resources (build.gradle copies src/main/layouts/*.xml
        // into build/generated/layouts/res/raw); KeyboardData.load handles raw streams.
        val id = context.resources.getIdentifier(layoutName, "raw", context.packageName)
        assertTrue("layout resource $layoutName must exist", id != 0)
        val kd = KeyboardData.load(context.resources, id)
        assertNotNull("layout $layoutName must parse", kd)
        // A layout that parsed to zero extent would make every trace below collapse onto
        // one point and still "decode" — paramsFor divides the frame by these.
        assertTrue(
            "layout $layoutName parsed to a degenerate ${kd!!.keysWidth}×${kd.keysHeight} extent",
            kd.keysWidth > 0f && kd.keysHeight > 0f
        )
        return kd
    }

    /**
     * Invariants every geometric slate must satisfy, whatever the trace: one score per word,
     * scores inside the engine-relative 0..1000 band the adapter documents, and no blank
     * entry (a blank suggestion is a bar slot the user cannot act on).
     */
    private fun assertSlateIsWellFormed(result: PredictionResult) {
        assertEquals(
            "one score per word (the bar zips them)",
            result.words.size, result.scores.size
        )
        for ((i, word) in result.words.withIndex()) {
            assertFalse("slate entry #$i is blank: ${result.words}", word.isBlank())
            val score = result.scores[i]
            assertTrue(
                "score #$i for '$word' is $score, outside the engine-relative 0..1000 band",
                score in 0..1000
            )
        }
    }

    private fun paramsFor(kd: KeyboardData) = KeyboardGeometry.Params(
        keyWidth = frameW / kd.keysWidth,
        rowHeight = frameH / kd.keysHeight,
        marginTop = 0f,
        marginLeft = 0f,
    )

    /** Center of the letter key whose primary value is [c], in frame pixels. */
    private fun letterCenter(kd: KeyboardData, params: KeyboardGeometry.Params, c: Char): PointF {
        val rect = KeyboardGeometry.computeKeyRects(kd, params).firstOrNull { r ->
            r.kv.getKind() == KeyValue.Kind.Char && r.kv.getChar().lowercaseChar() == c
        } ?: throw AssertionError("no key for '$c' on layout")
        return PointF(
            (rect.bounds.left + rect.bounds.right) / 2f,
            (rect.bounds.top + rect.bounds.bottom) / 2f,
        )
    }

    /** Straight-line trace through the letter-key centers of [word], ~12 pts per segment. */
    private fun traceFor(kd: KeyboardData, params: KeyboardGeometry.Params, word: String):
        Pair<List<PointF>, List<Long>> {
        val centers = word.map { letterCenter(kd, params, it) }
        val points = ArrayList<PointF>()
        val times = ArrayList<Long>()
        var t = 0L
        for (i in 0 until centers.size - 1) {
            val a = centers[i]; val b = centers[i + 1]
            val steps = 12
            for (s in 0 until steps) {
                val f = s / steps.toFloat()
                points.add(PointF(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f))
                times.add(t); t += 15
            }
        }
        points.add(centers.last()); times.add(t)
        return points to times
    }

    private fun decodeBlocking(
        adapter: GeometricEngineAdapter,
        kd: KeyboardData,
        params: KeyboardGeometry.Params,
        word: String,
    ): PredictionResult {
        val (path, times) = traceFor(kd, params, word)
        var result: PredictionResult? = null
        val latch = CountDownLatch(1)
        onMain {
            adapter.decodeAsync(kd, params, frameW, frameH, path, times, "en") {
                result = it
                latch.countDown()
            }
        }
        assertTrue("decode must complete", latch.await(30, TimeUnit.SECONDS))
        return result!!
    }

    /**
     * HARD gate on a non-empty decode (WP9 audit m-5, 2026-08-11).
     *
     * The parity pins below used to `assumeTrue` here, which turned a decode-to-empty
     * regression — dead layout, missing dictionary, broken projection — into three SILENT
     * skips: the exact failure the geo path most needs to catch. The engine has been stable
     * on this fixture (Dvorak + bundled `en_enhanced.bin`) since it landed, and
     * `oracle_geo_dvorakSwipe_yieldsTargetWord` already hard-asserts the same decode, so a
     * skip here could only ever have masked a real regression.
     */
    private fun assertGeoDecodeNonEmpty(result: PredictionResult) {
        assertTrue(
            "geo decode must yield predictions — an empty result means the engine, layout " +
                "projection or bundled dictionary regressed (audit m-5: this used to skip).",
            result.words.isNotEmpty()
        )
    }

    // ── SH-seam harness (condensed from PipelineCharacterizationTest — no WordPredictor:
    //    the geo path must behave with a predictor-less coordinator too) ───────────────

    private fun harness(): Harness {
        val config = Config.globalConfig()
        config.swipe_typing_enabled = true
        config.swipe_engine_mode = "geometric"
        config.swipe_final_autocorrect_enabled = false
        config.swipe_on_password_fields = false
        config.auto_space_after_suggestion = true
        config.auto_space_before_suggestion = true
        config.swipe_show_debug_scores = false
        config.haptic_enabled = false

        val contextTracker = PredictionContextTracker()
        val stubReceiver = object : KeyEventHandler.IReceiver {
            override fun handle_event_key(ev: KeyValue.Event) {}
            override fun set_shift_state(state: Boolean, lock: Boolean) {}
            override fun set_compose_pending(pending: Boolean) {}
            override fun selection_state_changed(selectionIsOngoing: Boolean) {}
            override fun getCurrentInputConnection(): InputConnection? = null
            override fun getHandler(): Handler = Handler(Looper.getMainLooper())
            override fun handle_text_typed(text: String) {}
        }
        val keyEventHandler = KeyEventHandler(stubReceiver)
        val contractionManager = ContractionManager(context).apply { loadMappings() }
        val predCoord = PredictionCoordinator(context, config)

        val built = arrayOfNulls<Any>(3)
        onMain {
            val bar = SuggestionBar(context)
            val kbView = Keyboard2View(context)
            val edit = EditText(context)
            built[0] = bar; built[1] = kbView; built[2] = TestInputConnection(edit)
        }
        val bar = built[0] as SuggestionBar
        val kbView = built[1] as Keyboard2View
        val ic = built[2] as TestInputConnection

        val suggestionHandler = SuggestionHandler(
            context, config, contextTracker, predCoord, contractionManager, keyEventHandler
        ).apply { setSuggestionBar(bar) }
        val inputCoordinator = InputCoordinator(
            context, config, contextTracker, predCoord, bar, { kbView }
        )
        inputCoordinator.setSwipeResultDelegate(suggestionHandler)
        inputCoordinator.setCursorSyncDelegate(suggestionHandler)

        return Harness(config, contextTracker, bar, suggestionHandler, inputCoordinator, ic, context.resources)
    }

    private fun drainMainThread() {
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post { latch.countDown() }
        assertTrue("main thread did not drain within 2 s", latch.await(2, TimeUnit.SECONDS))
    }

    // ═════════════════════════════════ tests ═════════════════════════════════

    /** Router re-pin against REAL KeyboardData across both surviving modes. */
    @Test
    fun oracle_geo_router_realLayouts() {
        val dvorak = loadLayout("latn_dvorak")
        val qwerty = loadLayout("latn_qwerty_us")
        val ctc = SwipeEngineRouter.Mode.CTC
        val geometric = SwipeEngineRouter.Mode.GEOMETRIC
        // Both are Latin-script, so ctc mode routes both to CTC (the encoder takes key
        // geometry as an input); geometric mode routes both to the geometric engine.
        assertEquals(SwipeEngineRouter.Engine.CTC, SwipeEngineRouter.route(dvorak, ctc))
        assertEquals(SwipeEngineRouter.Engine.CTC, SwipeEngineRouter.route(qwerty, ctc))
        assertEquals(SwipeEngineRouter.Engine.GEOMETRIC, SwipeEngineRouter.route(dvorak, geometric))
        assertEquals(SwipeEngineRouter.Engine.GEOMETRIC, SwipeEngineRouter.route(qwerty, geometric))
    }

    /** NEW-behavior pin: a Dvorak swipe decodes usable suggestions from the real engine. */
    @Test
    fun oracle_geo_dvorakSwipe_yieldsTargetWord() {
        val kd = loadLayout("latn_dvorak")
        val params = paramsFor(kd)
        val adapter = GeometricEngineAdapter(context)
        try {
            val result = decodeBlocking(adapter, kd, params, "world")
            assertTrue(
                "'world' must be in the top-3 geo predictions. Got: ${result.words.take(5)}",
                result.words.take(3).any { it.equals("world", ignoreCase = true) }
            )
            // Engine-relative scores are softmax×1000 and sorted descending.
            assertSlateIsWellFormed(result)
            // A slate that offered the same word twice would burn a bar slot for nothing;
            // case-insensitive because the display overlay may re-case an entry.
            val lowered = result.words.map { it.lowercase() }
            assertEquals(
                "the geo slate must not repeat a word: ${result.words}",
                lowered.distinct(), lowered
            )
        } finally {
            adapter.shutdown()
        }
    }

    /** Parity pin: real geo results ride the unified SH seam — top word commits with
     *  trailing space, SWIPE tracking, bar re-displayed (same as CTC). */
    @Test
    fun oracle_geo_resultsThroughSeam_commitAndBar() {
        val kd = loadLayout("latn_dvorak")
        val params = paramsFor(kd)
        val adapter = GeometricEngineAdapter(context)
        try {
            val result = decodeBlocking(adapter, kd, params, "world")
            assertGeoDecodeNonEmpty(result)
            val h = harness()
            onMain {
                h.contextTracker.setWasLastInputSwipe(true)
                h.inputCoordinator.handlePredictionResults(
                    result.words, result.scores, h.inputConnection, textEditor(), h.resources
                )
            }
            drainMainThread()

            // Asserted BEFORE `top` is derived, so the bar can no longer be silently empty:
            // the old `?: result.words.first()` fallback let a bar that never re-displayed
            // still satisfy the commit assertion below.
            val barWords = h.suggestionBar.getCurrentSuggestions()
            assertTrue(
                "the bar must be re-displayed with the geo slate (CTC parity)",
                barWords.isNotEmpty()
            )
            val top = barWords.first()
            assertFalse("the bar's top entry must not be blank", top.isBlank())

            val buffer = h.inputConnection.bufferText()
            assertEquals("$top ", buffer)
            // auto_space_after_suggestion = true, auto_space_before_suggestion = true and an
            // EMPTY buffer: exactly one trailing space, and no leading one at buffer start.
            assertFalse("auto-space must not prepend a space at buffer start", buffer.startsWith(" "))
            assertEquals(
                "exactly one trailing space after a swipe commit (auto_space_after_suggestion)",
                1, buffer.length - buffer.trimEnd().length
            )
            // DELIBERATE MISLABEL PIN (audit m-1): geometric commits are tracked as
            // SWIPE because the commit-source enum is engine-agnostic. This
            // asserts TODAY's behavior, not the desired one — the provenance refactor
            // (SuggestionOrigin.GEOMETRIC already exists for BAR provenance) is tracked in
            // docs/history/audits/remediation/3-core-ime.md m-1. Update this pin WITH that refactor,
            // never on its own.
            assertEquals(PredictionSource.SWIPE, h.contextTracker.getLastCommitSource())
            assertTrue(
                "the bar must still hold the slate after the commit (it is re-displayed, " +
                    "not cleared — CTC parity)",
                h.suggestionBar.getCurrentSuggestions().isNotEmpty()
            )
        } finally {
            adapter.shutdown()
        }
    }

    /**
     * Parity pin (D2 on the geo path): a password field suppresses the geo swipe's words and
     * types only the top word's first letter (robustness audit 2026-12-10, F10: it used to type
     * nothing).
     */
    @Test
    fun oracle_geo_passwordField_typesOnlyTheFirstLetter() {
        val kd = loadLayout("latn_dvorak")
        val params = paramsFor(kd)
        val adapter = GeometricEngineAdapter(context)
        try {
            val result = decodeBlocking(adapter, kd, params, "world")
            assertGeoDecodeNonEmpty(result)
            val h = harness()
            h.config.swipe_on_password_fields = false
            onMain {
                h.contextTracker.setWasLastInputSwipe(true)
                h.inputCoordinator.handlePredictionResults(
                    result.words, result.scores, h.inputConnection, passwordEditor(), h.resources
                )
            }
            drainMainThread()

            assertEquals(result.words.first().take(1), h.inputConnection.bufferText())
            assertFalse(h.suggestionBar.getCurrentSuggestions().any { w ->
                result.words.any { it.equals(w, ignoreCase = true) }
            })
        } finally {
            adapter.shutdown()
        }
    }

    /** Parity pin (shift transform on the geo path): shift-at-swipe-start capitalizes. */
    @Test
    fun oracle_geo_shiftAtStart_capitalizesCommit() {
        val kd = loadLayout("latn_dvorak")
        val params = paramsFor(kd)
        val adapter = GeometricEngineAdapter(context)
        try {
            val result = decodeBlocking(adapter, kd, params, "world")
            assertGeoDecodeNonEmpty(result)
            val h = harness()
            onMain {
                h.contextTracker.setWasLastInputSwipe(true)
                h.inputCoordinator.handlePredictionResults(
                    result.words, result.scores, h.inputConnection, textEditor(), h.resources,
                    shiftActive = true, shiftLocked = false
                )
            }
            drainMainThread()

            val buffer = h.inputConnection.bufferText()
            assertTrue(
                "shift+geo-swipe must commit a capitalized word. Got: '$buffer'",
                buffer.isNotEmpty() && buffer.first().isUpperCase()
            )
            // Same auto-space contract as the unshifted commit — the shift transform must
            // change the CASING only, never the spacing.
            assertEquals(
                "shift must not change the auto-space contract: exactly one trailing space",
                1, buffer.length - buffer.trimEnd().length
            )
            val committed = buffer.trimEnd()
            // shiftActive (not shiftLocked) is title case, not upper case: a shiftLocked
            // regression that upper-cased the whole word would pass the first-char check.
            assertTrue("committed word must be longer than one character: '$committed'", committed.length > 1)
            assertNotEquals(
                "shiftActive must TITLE-case the commit, not upper-case it (that is " +
                    "shiftLocked's job, and it was passed false here). Got: '$committed'",
                committed.uppercase(), committed
            )
        } finally {
            adapter.shutdown()
        }
    }

    /**
     * Parity pin (contraction display mapping — the addendum's step-9 pin, added after a
     * field report): swiping the alias key-path "theyd" must surface the display form
     * "they'd" in the results, exactly as ContractionOverlay maps at emission
     * (OptimizedVocabulary `displayWord = nonPairedContractions[word]`). The canonical
     * "they'd" is untypeable in projection (apostrophe is not a key), so the dictionary's
     * alias entry decodes and the adapter maps it.
     */
    @Test
    fun oracle_geo_contractionAlias_displaysApostropheForm() {
        val kd = loadLayout("latn_dvorak")
        val params = paramsFor(kd)
        val adapter = GeometricEngineAdapter(context)
        try {
            val result = decodeBlocking(adapter, kd, params, "theyd")
            assertTrue(
                "geo results must contain the mapped form \"they'd\". Got: ${result.words.take(8)}",
                result.words.any { it.equals("they'd", ignoreCase = true) }
            )
            assertFalse(
                "the raw alias \"theyd\" must NOT appear post-mapping. Got: ${result.words.take(8)}",
                result.words.any { it.equals("theyd", ignoreCase = true) }
            )
            // The REPLACE mapping rewrites in place, so the mapped form must keep the
            // alias's score slot rather than arriving score-less.
            assertSlateIsWellFormed(result)
        } finally {
            adapter.shutdown()
        }
    }

    /**
     * Parity pin (paired contractions, 2026-07-23 overlay): swiping the paired base "its"
     * must surface BOTH "its" (kept — it is a real word) and the injected variant "it's",
     * mirroring ContractionOverlay's contraction-variant emission. Also asserts the base is
     * NOT replaced (the binary contraction store's paired-into-non-paired pollution must
     * not leak through — paired-first rule).
     */
    @Test
    fun oracle_geo_pairedBase_keepsWordAndInjectsVariant() {
        val kd = loadLayout("latn_dvorak")
        val params = paramsFor(kd)
        val adapter = GeometricEngineAdapter(context)
        try {
            val result = decodeBlocking(adapter, kd, params, "its")
            assertTrue(
                "geo results must keep the real word \"its\". Got: ${result.words.take(8)}",
                result.words.any { it.equals("its", ignoreCase = true) }
            )
            assertTrue(
                "geo results must inject the paired variant \"it's\". Got: ${result.words.take(8)}",
                result.words.any { it.equals("it's", ignoreCase = true) }
            )
            assertSlateIsWellFormed(result)
            // The paired path APPENDS a variant beside the base; appending it twice (the
            // 2026-08-29 doubled-`I'll` class of bug, where one variant list held the same
            // form twice) would burn a bar slot and read as a rendering fault to the user.
            val lowered = result.words.map { it.lowercase() }
            assertEquals(
                "paired injection must not duplicate an entry: ${result.words}",
                lowered.distinct(), lowered
            )
        } finally {
            adapter.shutdown()
        }
    }

    /**
     * WP9 audit M-2 (2026-08-11): a prewarm fired while a decode is in flight must NOT cancel
     * it. Production trigger: `CleverKeysService.onStartInputView` → `prewarmGeometricEngine`
     * on a same-field restart (rotation, app re-focus, IME restart) landing during the
     * 150-400 ms cold decode — the swipe would vanish with no error path.
     *
     * The adapter is COLD here on purpose so the decode is slow enough for the prewarm to
     * land mid-flight; with the pre-fix shared task slot the decode's callback never fired
     * and this test times out on the latch.
     */
    @Test
    fun oracle_geo_prewarmDuringDecode_doesNotCancelDecode() {
        val kd = loadLayout("latn_dvorak")
        val params = paramsFor(kd)
        val adapter = GeometricEngineAdapter(context)
        try {
            val (path, times) = traceFor(kd, params, "world")
            val latch = CountDownLatch(1)
            var result: PredictionResult? = null
            onMain {
                adapter.decodeAsync(kd, params, frameW, frameH, path, times, "en") {
                    result = it
                    latch.countDown()
                }
                // Same call the service's onStartInputView prewarm makes, while the cold
                // decode above is still building its Tier-A index.
                adapter.warmUpAsync(kd, params, frameW, frameH, "en")
            }

            assertTrue(
                "the in-flight decode must still deliver after a concurrent prewarm (M-2)",
                latch.await(30, TimeUnit.SECONDS)
            )
            assertGeoDecodeNonEmpty(result!!)
        } finally {
            adapter.shutdown()
        }
    }

    /**
     * Companion pin, restated by the robustness audit (2026-12-10, F11): a newer decode no longer
     * supersedes an older one. "Last swipe wins" dropped the first of two quick words; every
     * decode now delivers, in submission order (one worker thread), and InputCoordinator commits
     * the results in swipe order (SwipeCommitOrder), so two lists never race for the bar.
     */
    @Test
    fun oracle_geo_everyDecodeDelivers_inOrder() {
        val kd = loadLayout("latn_dvorak")
        val params = paramsFor(kd)
        val adapter = GeometricEngineAdapter(context)
        try {
            // Warm first so both decodes below are fast and deterministic.
            decodeBlocking(adapter, kd, params, "world")

            val (firstPath, firstTimes) = traceFor(kd, params, "world")
            val (secondPath, secondTimes) = traceFor(kd, params, "there")
            val order = java.util.Collections.synchronizedList(ArrayList<String>())
            val latch = CountDownLatch(2)
            var firstResult: PredictionResult? = null
            var secondResult: PredictionResult? = null
            onMain {
                adapter.decodeAsync(kd, params, frameW, frameH, firstPath, firstTimes, "en") {
                    firstResult = it; order += "first"; latch.countDown()
                }
                adapter.decodeAsync(kd, params, frameW, frameH, secondPath, secondTimes, "en") {
                    secondResult = it; order += "second"; latch.countDown()
                }
            }

            assertTrue("both decodes must deliver", latch.await(30, TimeUnit.SECONDS))
            assertEquals(listOf("first", "second"), order.toList())
            assertGeoDecodeNonEmpty(firstResult!!)
            assertGeoDecodeNonEmpty(secondResult!!)
        } finally {
            adapter.shutdown()
        }
    }

    /** Perf gate: p95 warm adapter+engine round-trip must stay far under budget. */
    @Test
    fun oracle_geo_perf_p95WarmDecodeUnderBudget() {
        InterpretedRuntime.assumeCompiled("p95 warm geo decode")
        val kd = loadLayout("latn_dvorak")
        val params = paramsFor(kd)
        val adapter = GeometricEngineAdapter(context)
        try {
            // Cold pass absorbs the one-time Tier-A index + dictionary build.
            decodeBlocking(adapter, kd, params, "world")

            val words = listOf("world", "there", "found", "storm", "pride")
            val samples = ArrayList<Long>(20)
            repeat(20) { i ->
                val word = words[i % words.size]
                val startNs = System.nanoTime()
                val sample = decodeBlocking(adapter, kd, params, word)
                samples.add((System.nanoTime() - startNs) / 1_000_000)
                // A decode that returns NOTHING returns fast, so an engine that silently
                // stopped producing candidates would sail through the p95 gate below.
                assertGeoDecodeNonEmpty(sample)
            }
            samples.sort()
            val p95 = samples[18] // 19th of 20
            assertTrue(
                "p95 warm geo decode must be < 150 ms (got ${p95}ms, samples=$samples)",
                p95 < 150
            )
        } finally {
            adapter.shutdown()
        }
    }
}
