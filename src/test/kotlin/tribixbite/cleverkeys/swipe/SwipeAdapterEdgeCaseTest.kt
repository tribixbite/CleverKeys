package tribixbite.cleverkeys.swipe

import android.content.Context
import android.content.SharedPreferences
import android.graphics.PointF
import android.os.Handler
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.KeyboardData
import tribixbite.cleverkeys.PredictionResult
import tribixbite.cleverkeys.PredictionTaskRunner
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Review 2026-11-14 (swipe, low items) — the adapter-level edges the pure seams cannot reach:
 *
 *  - an [Error] thrown inside a geometric decode must still answer the swipe (an empty slate),
 *    or a continuous phrase waiting for that word's acknowledgement stalls for good;
 *  - a trace with fewer timestamps than points is a degenerate swipe on BOTH adapters, not a
 *    decode with its tail stamped at t = 0;
 *  - `GeometricEngineAdapter.dictionaryFor` must rethrow a cancellation, as its CTC twin does,
 *    instead of treating it as "no dictionary" and dropping the language's memo slot.
 *
 * Both adapters build a `Handler` in a field initialiser, and under `runMockTests` the Handler
 * CONSTRUCTOR is an android.jar stub that throws (see `ImeTeardownExecutorShutdownTest`), and
 * the CTC adapter also opens an ORT environment whose natives do not load here. So the
 * instances are allocated with Objenesis and only the fields these paths touch are seeded; the
 * production method bodies run unchanged. A field the path reaches that was not seeded fails
 * loudly as an NPE naming it.
 */
class SwipeAdapterEdgeCaseTest {

    @get:Rule
    val temp: TemporaryFolder = TemporaryFolder()

    private val objenesis = ObjenesisStd()
    private val keyboard = mockk<KeyboardData>(relaxed = true)
    private val params = KeyboardGeometry.Params(keyWidth = 100f, rowHeight = 100f, marginTop = 0f, marginLeft = 0f)
    private val path = listOf(PointF(10f, 10f), PointF(50f, 10f), PointF(90f, 10f))

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        mockkObject(KeyboardGeometry)
    }

    /** Every runner a test seeded, shut down afterwards so no worker thread outlives its test. */
    private val runners = ArrayList<PredictionTaskRunner>()

    private fun runner(): PredictionTaskRunner = PredictionTaskRunner().also { runners.add(it) }

    @After
    fun tearDown() {
        runners.forEach { it.shutdown() }
        unmockkAll()
        Thread.interrupted() // never leak a test's interrupt into the runner thread
    }

    // ── Geometric: an Error still answers the swipe ─────────────────────────────────────

    @Test
    fun `an Error thrown in a geometric decode still delivers an empty slate`() {
        every { KeyboardGeometry.computeKeyRects(any<KeyboardData>(), any()) } throws StackOverflowError("layout recursion")
        val adapter = geometricAdapter(runPostsInline = true)
        val delivered = AtomicReference<PredictionResult?>()
        val done = CountDownLatch(1)

        adapter.decodeAsync(keyboard, params, 1000f, 300f, path, listOf(0L, 10L, 20L), "en") {
            delivered.set(it); done.countDown()
        }

        assertWithMessage(
            "the swipe must be answered — a silent Error leaves a continuous phrase waiting forever"
        ).that(done.await(3, TimeUnit.SECONDS)).isTrue()
        assertThat(delivered.get()!!.words).isEmpty()
    }

    // ── Both adapters: a timestamp/point length mismatch is a degenerate swipe ──────────

    @Test
    fun `a geometric trace with missing timestamps is answered at once as no swipe`() {
        every { KeyboardGeometry.computeKeyRects(any<KeyboardData>(), any()) } returns emptyList()
        val adapter = geometricAdapter(runPostsInline = false)
        var delivered: PredictionResult? = null

        adapter.decodeAsync(keyboard, params, 1000f, 300f, path, listOf(0L), "en") { delivered = it }

        assertWithMessage("3 points / 1 timestamp must take the synchronous degenerate branch")
            .that(delivered).isNotNull()
        assertThat(delivered!!.words).isEmpty()
    }

    @Test
    fun `a CTC trace with missing timestamps is answered at once as no swipe`() {
        val adapter = objenesis.newInstance(CtcEngineAdapter::class.java).apply {
            // A runner whose work never matters: the degenerate branch must not reach it.
            setField("tasks", runner())
            setField("mainHandler", mockk<Handler>(relaxed = true))
        }
        var delivered: PredictionResult? = null

        adapter.decodeAsync(keyboard, params, 1000f, 300f, path, listOf(0L, 10L), "en") { delivered = it }

        assertWithMessage("3 points / 2 timestamps must take the synchronous degenerate branch")
            .that(delivered).isNotNull()
        assertThat(delivered!!.words).isEmpty()
    }

    // ── Both adapters: a frame that is not a finite, positive size (audit M-19) ─────────

    /** NaN and +Inf are not `<= 0`, so both passed the adapters' size checks. */
    private val unusableFrames = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -1f)
        .flatMap { listOf(it to 300f, 1000f to it) }

    /** The runner's background task, null while nothing was submitted. */
    private fun backgroundTaskOf(adapter: Any): Any? {
        val runner = adapter.javaClass.getDeclaredField("tasks").apply { isAccessible = true }.get(adapter)
        return PredictionTaskRunner::class.java.getDeclaredField("backgroundTask").apply { isAccessible = true }.get(runner)
    }

    @Test
    fun `the geometric adapter refuses a frame that is not a finite size`() {
        every { KeyboardGeometry.computeKeyRects(any<KeyboardData>(), any()) } returns emptyList()
        for ((w, h) in unusableFrames) {
            val adapter = geometricAdapter(runPostsInline = false)
            var delivered: PredictionResult? = null
            adapter.decodeAsync(keyboard, params, w, h, path, listOf(0L, 10L, 20L), "en") { delivered = it }
            assertWithMessage("decode with a $w x $h frame is answered at once").that(delivered).isNotNull()
            assertThat(delivered!!.words).isEmpty()

            adapter.warmUpAsync(keyboard, params, w, h, "en")
            assertWithMessage("warm-up with a $w x $h frame").that(backgroundTaskOf(adapter)).isNull()
        }
    }

    @Test
    fun `the CTC adapter refuses a frame that is not a finite size`() {
        for ((w, h) in unusableFrames) {
            val adapter = objenesis.newInstance(CtcEngineAdapter::class.java).apply {
                setField("tasks", runner())
                setField("mainHandler", mockk<Handler>(relaxed = true))
            }
            var delivered: PredictionResult? = null
            adapter.decodeAsync(keyboard, params, w, h, path, listOf(0L, 10L, 20L), "en") { delivered = it }
            assertWithMessage("decode with a $w x $h frame is answered at once").that(delivered).isNotNull()
            assertThat(delivered!!.words).isEmpty()

            adapter.warmUpAsync(keyboard, params, w, h, "en")
            assertWithMessage("warm-up with a $w x $h frame").that(backgroundTaskOf(adapter)).isNull()
            assertWithMessage("a $w x $h frame").that(adapter.supportsLayout(keyboard, params, w, h, "en")).isFalse()
        }
    }

    // ── Geometric: dictionaryFor rethrows a cancellation ────────────────────────────────

    @Test
    fun `geometric dictionaryFor rethrows an interruption instead of reporting no dictionary`() {
        val filesDir = temp.newFolder("files")
        val pack = File(filesDir, "langpacks/fr/dictionary.bin")
        pack.parentFile!!.mkdirs()
        File("src/main/assets/dictionaries/fr_enhanced.bin").copyTo(pack)
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns filesDir
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.getString(any(), any()) } answers { secondArg() }
        every { prefs.getStringSet(any(), any()) } returns HashSet()
        // @JvmStatic: mockkObject would record against the real static (see PrivacyManagerTest).
        mockkStatic(DirectBootAwarePreferences::get_shared_preferences)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns prefs
        val adapter = geometricAdapter(runPostsInline = false, context = context)
        val dictionaryFor = GeometricEngineAdapter::class.java
            .getDeclaredMethod("dictionaryFor", String::class.java).apply { isAccessible = true }

        // Cancellation arrives as the worker's interrupt flag; the CKDT reader checks it.
        Thread.currentThread().interrupt()
        val thrown = try {
            dictionaryFor.invoke(adapter, "fr")
            null
        } catch (e: InvocationTargetException) {
            e.cause
        } finally {
            Thread.interrupted()
        }

        assertWithMessage(
            "a cancelled load is not a missing dictionary: it must propagate as the cancellation"
        ).that(thrown).isInstanceOf(InterruptedException::class.java)
    }

    // ── Audit M-20 / L-13 ────────────────────────────────────────────────────────────────

    /**
     * M-20: every show of the keyboard restarted the template build of the same layout and
     * language, so a show/hide quicker than the build never got a warm engine. A changed lexicon
     * ([supersedeSameKey]) and another layout or language still replace it.
     */
    @Test
    fun geometricWarmUpDeduplicatesSameKeyWhenNotSuperseding() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        every { KeyboardGeometry.computeKeyRects(any<KeyboardData>(), any()) } answers {
            started.countDown()
            // CPU-bound work does not observe the interrupt; neither does this.
            while (true) try { release.await(5, TimeUnit.SECONDS); break } catch (e: InterruptedException) { /* keep building */ }
            emptyList()
        }
        val adapter = geometricAdapter(runPostsInline = true)
        val runner = GeometricEngineAdapter::class.java.getDeclaredField("tasks").apply { isAccessible = true }
            .get(adapter) as PredictionTaskRunner
        val slot = PredictionTaskRunner::class.java.getDeclaredField("backgroundTask").apply { isAccessible = true }
        /** The task in the background slot after the call. */
        fun warm(language: String = "en", height: Float = 300f, supersede: Boolean = false): java.util.concurrent.Future<*> {
            adapter.warmUpAsync(keyboard, params, 1000f, height, language, supersedeSameKey = supersede)
            return slot.get(runner) as java.util.concurrent.Future<*>
        }

        try {
            val first = warm()
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()
            assertWithMessage("the next show of the same keyboard keeps the build in flight").that(warm()).isSameInstanceAs(first)
            assertThat(first.isCancelled).isFalse()

            val german = warm(language = "de")
            assertWithMessage("another language is another build").that(german).isNotSameInstanceAs(first)
            val taller = warm(language = "de", height = 400f)
            assertWithMessage("another size is another build").that(taller).isNotSameInstanceAs(german)
            assertWithMessage("a changed lexicon builds again")
                .that(warm(language = "de", height = 400f, supersede = true)).isNotSameInstanceAs(taller)
        } finally {
            release.countDown()
        }
    }

    /**
     * M-20 follow-up: a build now stops when it is cancelled, so a swipe must no longer cancel the
     * warm-up that is building the very templates it needs: the work done so far would be thrown
     * away and the swipe would wait for a whole new build. One for another layout is only in the way.
     */
    @Test
    fun aSwipeKeepsTheWarmUpItNeedsAndCancelsAnyOther() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        every { KeyboardGeometry.computeKeyRects(any<KeyboardData>(), any()) } answers {
            started.countDown()
            while (true) try { release.await(5, TimeUnit.SECONDS); break } catch (e: InterruptedException) { /* keep building */ }
            emptyList()
        }
        fun board(letters: String) = mockk<KeyboardData>(relaxed = true) {
            val keys = letters.map { KeyboardData.Key(listOf(KeyValue.makeCharKey(it)), null, 0, 1f, 0f, null) }
            every { rows } returns listOf(KeyboardData.Row(keys, 1f, 0f))
        }
        val adapter = geometricAdapter(runPostsInline = true)
        fun warm(board: KeyboardData, supersede: Boolean = false): java.util.concurrent.Future<*> {
            adapter.warmUpAsync(board, params, 1000f, 300f, "en", supersedeSameKey = supersede)
            return backgroundTaskOf(adapter) as java.util.concurrent.Future<*>
        }
        fun swipe(board: KeyboardData) =
            adapter.decodeAsync(board, params, 1000f, 300f, path, listOf(0L, 10L, 20L), "en") { }

        try {
            val first = warm(board("abc"))
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()
            swipe(board("abc"))
            assertWithMessage("the warm-up of the swiped layout").that(first.isCancelled).isFalse()
            // Every configuration change makes a new KeyboardData of the same keys.
            assertWithMessage("a show of an equal layout").that(warm(board("abc"))).isSameInstanceAs(first)

            val rewarm = warm(board("abc"), supersede = true)
            assertWithMessage("a changed lexicon cancels the old build").that(first.isCancelled).isTrue()
            swipe(board("abc"))
            assertWithMessage("the re-warm of the swiped layout").that(rewarm.isCancelled).isFalse()

            val other = warm(board("abd"))
            assertWithMessage("a layout switch cancels the old build").that(rewarm.isCancelled).isTrue()
            swipe(board("abc"))
            assertWithMessage("a warm-up of another layout").that(other.isCancelled).isTrue()
        } finally {
            release.countDown()
        }
    }

    /** L-13: the scan of the cache folder for files of builds before 2026-09-09 ran per model load. */
    @Test
    fun staleCachePurgeRunsOncePerProcess() {
        tribixbite.cleverkeys.onnx.ModelLoader::class.java.declaredFields.firstOrNull { it.name == "staleCachePurged" }?.let {
            it.isAccessible = true
            (it.get(null) as java.util.concurrent.atomic.AtomicBoolean).set(false)
        }
        val cacheDir = temp.newFolder("cache")
        val context = mockk<Context>(relaxed = true)
        every { context.cacheDir } returns cacheDir
        val environment = objenesis.newInstance(ai.onnxruntime.OrtEnvironment::class.java)
        val stale = File(cacheDir, "onnx_optimized_encoder.ort").apply { writeText("stale") }

        tribixbite.cleverkeys.onnx.ModelLoader(context, environment)
        assertWithMessage("the first loader of the process purges").that(stale.exists()).isFalse()

        stale.writeText("stale")
        tribixbite.cleverkeys.onnx.ModelLoader(context, environment)
        assertWithMessage("later loaders do not scan the folder again").that(stale.exists()).isTrue()
    }

    // ── Harness ─────────────────────────────────────────────────────────────────────────

    private fun geometricAdapter(
        runPostsInline: Boolean,
        context: Context = mockk(relaxed = true),
    ): GeometricEngineAdapter {
        val handler = mockk<Handler>(relaxed = true)
        if (runPostsInline) {
            every { handler.post(any()) } answers { firstArg<Runnable>().run(); true }
        }
        val adapter = objenesis.newInstance(GeometricEngineAdapter::class.java)
        adapter.setField("context", context)
        adapter.setField("userDictionarySource", { _: String -> UserDictionarySnapshot.EMPTY })
        adapter.setField("tasks", runner())
        adapter.setField("mainHandler", handler)
        adapter.setField("dictionaryMemos", LexiconMemo<Any>(capacity = 2))
        return adapter
    }

    /** Write a private field declared on the receiver's own class (see ImeTeardownExecutorShutdownTest). */
    private fun Any.setField(name: String, value: Any?) {
        val field = javaClass.declaredFields.firstOrNull { it.name == name }
        assertWithMessage(
            "field '$name' not found on ${javaClass.simpleName}; declared: ${javaClass.declaredFields.map { it.name }}"
        ).that(field).isNotNull()
        field!!.isAccessible = true
        field.set(this, value)
    }
}
