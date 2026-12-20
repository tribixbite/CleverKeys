package tribixbite.cleverkeys

import android.content.Context
import android.os.Handler
import android.util.Log
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.ml.gesture.GestureOutcome
import tribixbite.cleverkeys.ml.gesture.GestureTrace
import tribixbite.cleverkeys.prefs.ConfigSnapshot
import java.io.File
import java.lang.reflect.Field

/**
 * The recorded-session hook in [Pointers] (Swipe Debug screen, docs/specs/swipe-playground.md
 * § Recorded sessions): a press carrying a [GestureTrace] is released exactly as one without,
 * and the trace comes back through [Pointers.IPointerEventHandler.onGestureTraced] with the
 * release point and what the release decided. A press without a trace reports nothing.
 *
 * Harness as [PointersShortSwipesOnlyTest]: the REAL [Pointers.onTouchUp] on a hand-built
 * [Pointers.Pointer]; key diagonal 200 px, min 25 % = 50 px, max 100 % = 200 px.
 */
class PointersGestureTraceTest {

    private lateinit var pointers: Pointers
    private lateinit var handler: RecordingHandler
    private lateinit var ptrs: ArrayList<Pointers.Pointer>
    private lateinit var recognizer: EnhancedSwipeGestureRecognizer
    private lateinit var tmpDir: File

    /** `a` with a north (index 7) subkey "5". */
    private val keyA = KeyboardData.Key.EMPTY
        .withKeyValue(0, KeyValue.makeCharKey('a'))
        .withKeyValue(7, KeyValue.makeStringKey("5"))

    private fun noMods(): Pointers.Modifiers = Pointers.Modifiers.ofArray(arrayOfNulls<KeyValue>(0), 0)

    private val snap: ConfigSnapshot = testConfigSnapshot(
        short_gestures_enabled = true,
        swipe_typing_enabled = true,
        short_gesture_min_distance = PercentOfKey(25),
        short_gesture_max_distance = PercentOfKey(100),
        swipe_dist_px = 100f,
        tap_duration_threshold = -1L,
    )

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        val tmpRoot = sequenceOf(System.getProperty("java.io.tmpdir"), System.getenv("TMPDIR"), "build/tmp")
            .filterNotNull().map(::File).first { it.isDirectory && it.canWrite() || it.mkdirs() }
        tmpDir = File(tmpRoot, "gesture-trace-${System.nanoTime()}").apply { mkdirs() }
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns tmpDir
        val manager = ShortSwipeCustomizationManager::class.java
            .getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(context)

        handler = RecordingHandler()
        recognizer = mockk(relaxed = true)
        every { recognizer.getSwipePath() } returns emptyList()
        every { recognizer.isSwipeTyping() } returns true
        every { recognizer.promoteWordCandidacy() } returns false

        ptrs = ArrayList()
        pointers = allocate(Pointers::class.java)
        setField(pointers, "_handler", handler)
        val config = mockk<Config>(relaxed = true)
        every { config.snapshot } returns snap
        setField(pointers, "_config", config)
        setField(pointers, "_longpress_handler", mockk<Handler>(relaxed = true))
        setField(pointers, "_ptrs", ptrs)
        setField(pointers, "_swipeRecognizer", recognizer)
        setField(pointers, "_gestureClassifier", GestureClassifier())
        setField(pointers, "_customSwipeManager", manager)
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
        tmpDir.deleteRecursively()
    }

    private fun newTrace(): GestureTrace = GestureTrace(
        keyLabel = "a", subkeys = mapOf("c" to "a", "n" to "5"),
        downX = 100f, downY = 100f, downTimeMs = 10_000L,
        geometry = GestureTrace.KeyGeometry(120f, 160f, 200f, null),
        thresholds = GestureTrace.Thresholds(25, 100, 50f, 200f, 67, 600L, 21f, -1L, true, false, true, true),
    )

    /** Release a press on `a` displaced by (dx, dy), optionally traced. Returns its trace. */
    private fun release(dx: Float, dy: Float, hasLeft: Boolean, trace: GestureTrace?): GestureTrace? {
        val ptr = Pointers.Pointer(0, keyA, keyA.keys[0], 100f, 100f, noMods(), 0, snap)
        ptr.lastX = 100f + dx
        ptr.lastY = 100f + dy
        ptr.hasLeftStartingKey = hasLeft
        ptr.farthestFromDown = kotlin.math.hypot(dx, dy)
        ptr.trace = trace
        ptrs.add(ptr)
        setField(pointers, "_swipeOwner", ptr)
        pointers.onTouchUp(0, 100f + dx, 100f + dy)
        assertNull("the trace is detached at release", ptr.trace)
        return trace
    }

    private fun typed(): List<String?> = handler.ups.map { it?.getString() }

    @Test
    fun aNorthFlickIsTypedAsWithoutATraceAndReportsItsSubkey() {
        release(0f, -80f, hasLeft = false, trace = null)
        val untraced = typed()
        assertTrue("no trace, no report", handler.traces.isEmpty())
        handler.ups.clear()

        val trace = release(0f, -80f, hasLeft = false, trace = newTrace())!!

        assertEquals("a trace must not change what is typed", untraced, typed())
        assertEquals(listOf("5"), typed())
        assertEquals(listOf(trace), handler.traces)
        assertEquals(GestureOutcome.SHORT_SWIPE, trace.outcome)
        assertEquals("subkey", trace.route)
        assertEquals("5", trace.emitted)
        // Straight up sits on the edge between bins 15 and 0 (both north); the float angle puts
        // it in 15. The bin is recorded as the release computed it; the export's angle_deg is exact.
        assertTrue("north bin, got ${trace.direction16}", trace.direction16 == 15 || trace.direction16 == 0)
        assertEquals("n", trace.sector)
        assertEquals(false, trace.wordCandidate)
        assertEquals("TAP", trace.classifierVerdict)
        // The release sample is the last point, on the handler's event clock.
        assertEquals(2, trace.pointCount)
        assertEquals(20f, trace.y(1))
        assertEquals(10_250f, trace.t(1))
        assertEquals(20_250L, trace.releaseTimeMs)
        assertEquals(80f, trace.farthestFromDownPx)
    }

    @Test
    fun aShortPressIsATapOfItsKey() {
        val trace = release(3f, 2f, hasLeft = false, trace = newTrace())!!
        assertEquals(listOf("a"), typed())
        assertEquals(GestureOutcome.TAP, trace.outcome)
        assertEquals("a", trace.emitted)
        assertEquals(-1, trace.direction16) // below the minimum: the short-swipe branch never ran
    }

    @Test
    fun aLongWordCandidateIsAWordSwipeByTheClassifier() {
        every { recognizer.promoteWordCandidacy() } returns true
        val trace = release(250f, 0f, hasLeft = true, trace = newTrace())!!
        assertEquals(1, handler.swipeEndCount)
        assertEquals(GestureOutcome.WORD_SWIPE, trace.outcome)
        assertEquals("classifier", trace.route)
        assertTrue(trace.hasLeftStartingKey)
    }

    @Test
    fun aCancelledPressIsReportedAsCancelled() {
        val ptr = Pointers.Pointer(0, keyA, keyA.keys[0], 100f, 100f, noMods(), 0, snap)
        ptr.lastX = 110f
        ptr.lastY = 90f
        val trace = newTrace()
        ptr.trace = trace
        ptrs.add(ptr)
        pointers.onTouchCancel()

        assertEquals(listOf(trace), handler.traces)
        assertEquals(GestureOutcome.CANCELLED, trace.outcome)
        assertEquals(110f, trace.releaseX)
        assertTrue("nothing typed", handler.ups.isEmpty())
    }

    // ------------------------------------------------------------------ the recording window

    /**
     * Change audit 2026-12-18 ("Test gaps", gesture-trace privacy fence): a press only gets a
     * trace when the handler says the recording window is open at touch-down
     * (`Keyboard2View.gestureTraceActive`, i.e. `CleverKeysService.isGestureTraceRecording`).
     * Driven through the REAL [Pointers.onTouchDown] and [Pointers.onTouchUp]: with the window
     * closed the same tap types the same letter and nothing is reported. Fails if the
     * `gestureTraceActive()` test at touch-down is removed.
     */
    @Test
    fun aPressBegunOutsideTheRecordingWindowIsNeverTraced() {
        handler.traceActive = false
        pointers.onTouchDown(100f, 100f, 0, keyA)
        pointers.onTouchUp(0, 101f, 100f)
        assertEquals(listOf("a"), typed())
        assertTrue("window closed: no trace reaches the handler, got ${handler.traces}", handler.traces.isEmpty())
        assertTrue("the hook was asked at touch-down", handler.traceQueries > 0)

        handler.ups.clear()
        handler.traceActive = true
        pointers.onTouchDown(100f, 100f, 0, keyA)
        pointers.onTouchUp(0, 101f, 100f)
        assertEquals("the window does not change what is typed", listOf("a"), typed())
        assertEquals(1, handler.traces.size)
        assertEquals(GestureOutcome.TAP, handler.traces.single().outcome)
        assertEquals("a", handler.traces.single().keyLabel)
    }

    // ------------------------------------------------------------------ harness

    private class RecordingHandler : Pointers.IPointerEventHandler {
        val ups = mutableListOf<KeyValue?>()
        val traces = mutableListOf<GestureTrace>()
        var swipeEndCount = 0

        override fun modifyKey(k: KeyValue?, mods: Pointers.Modifiers): KeyValue? = k
        override fun onPointerDown(k: KeyValue?, isSwipe: Boolean) {}
        override fun onPointerUp(k: KeyValue?, mods: Pointers.Modifiers) { ups += k }
        override fun onPointerFlagsChanged(hapticEvent: HapticEvent?) {}
        override fun onPointerHold(k: KeyValue, mods: Pointers.Modifiers) {}
        override fun onSwipeMove(x: Float, y: Float, recognizer: ImprovedSwipeGestureRecognizer) {}
        override fun onSwipeEnd(recognizer: ImprovedSwipeGestureRecognizer) { swipeEndCount++ }
        override fun isShiftLocked(): Boolean = false
        override fun isPointWithinKey(x: Float, y: Float, key: KeyboardData.Key): Boolean = true
        override fun isPointWithinKeyWithTolerance(x: Float, y: Float, key: KeyboardData.Key, tolerance: Float): Boolean = true
        override fun getKeyHypotenuse(key: KeyboardData.Key): Float = 200f
        override fun getKeyWidth(key: KeyboardData.Key): Float = 120f
        override fun onCustomShortSwipe(mapping: ShortSwipeMapping) {}
        override fun onGestureTraced(trace: GestureTrace) { traces += trace }

        /** What [gestureTraceActive] answers (the recording window), and how often it was asked. */
        var traceActive = false
        var traceQueries = 0
        override fun gestureTraceActive(): Boolean { traceQueries++; return traceActive }
        override fun touchEventTimeMs(): Long = 20_250L
    }

    private fun unsafe(): Any {
        val field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
        field.isAccessible = true
        return field.get(null)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocate(type: Class<T>): T {
        val u = unsafe()
        return u.javaClass.getMethod("allocateInstance", Class::class.java).invoke(u, type) as T
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val u = unsafe()
        val field: Field = target.javaClass.getDeclaredField(name)
        val offset = u.javaClass.getMethod("objectFieldOffset", Field::class.java).invoke(u, field) as Long
        u.javaClass.getMethod("putObject", Any::class.java, Long::class.javaPrimitiveType, Any::class.java)
            .invoke(u, target, offset, value)
    }
}
