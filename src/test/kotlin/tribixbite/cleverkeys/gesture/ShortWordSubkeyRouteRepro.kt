package tribixbite.cleverkeys

import android.os.Handler
import android.util.Log
import io.mockk.clearStaticMockk
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.prefs.ConfigSnapshot
import java.io.File
import java.lang.reflect.Field
import java.util.zip.GZIPInputStream
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reproduction harness for the audit `docs/audit/2026-12-10-short-swipe-subkey-audit.md`:
 * a word-shaped short swipe ("the", "pool", "were") that ends as a SUBKEY instead of a word.
 *
 * NOT a regression test: the name deliberately does not end in `Test`, so it is in neither
 * runner list, and several cases below are RED at the audited commit on purpose (each asserts
 * the behaviour a fix must deliver). Run it by name:
 *
 * `GRADLE_GUARD_XMX=1536m GRADLE_GUARD_METASPACE=384m scripts/gradle-guard.sh runMockTests
 * -PtestClass=ShortWordSubkeyRouteRepro`
 *
 * ## What is real and what is modelled
 *
 * Real: [Pointers.onTouchDown]/[Pointers.onTouchMove]/[Pointers.onTouchUp], the
 * [ImprovedSwipeGestureRecognizer] (injected clock, shipped [Defaults] thresholds), the
 * [GestureClassifier], [KeyModifier.modify] and the hit-tester [KeyboardGeometry.keyAt].
 *
 * Modelled: `Keyboard2View` (the [ViewModel] handler repeats its `onSwipeMove`/`onSwipeEnd`
 * and its `getKeyHypotenuse`/`getKeyWidth` arithmetic), and the layout, hand-built from
 * `src/main/layouts/latn_qwerty_us.xml` plus the default extra keys `LayoutModifier` places
 * (`f11_placeholder`/`f12_placeholder` south-west of `o`/`p`, which resolve to null without Fn;
 * `undo`/`cut`/`copy`/`paste` south-east of `z`/`x`/`c`/`v`). The bottom row carries its
 * centre keys only.
 *
 * Geometry: a 1080 x 2340 px phone at the default 27 % keyboard height: keys 108 px wide,
 * rows `2340 * 0.27 / 3.95` = 160 px tall, `swipe_dist_px` = 23/25 * 108.
 */
class ShortWordSubkeyRouteRepro {

    // ------------------------------------------------------------------ geometry and layout

    private val keyW = 108f
    private val rowH = 2340f * 0.27f / 3.95f
    private val params = KeyboardGeometry.Params(keyW, rowH, 0f, 0f)

    private fun kv(name: String): KeyValue =
        if (name.length == 1) KeyValue.makeCharKey(name[0]) else requireNotNull(KeyValue.getKeyByName(name)) { name }

    /** Sub-label indices: 1 nw, 2 ne, 3 sw, 4 se (KeyboardData.Key). */
    private fun key(c: String, width: Float = 1f, shift: Float = 0f, vararg subs: Pair<Int, String>): KeyboardData.Key {
        var k = KeyboardData.Key.EMPTY.withKeyValue(0, kv(c))
        for ((i, s) in subs) k = k.withKeyValue(i, kv(s))
        return KeyboardData.Key(k.keys, k.anticircle, 0, width, shift, null)
    }

    /**
     * The default layout; [pSouthWest] adds a visible south-west subkey to `p`, as
     * `latn_qwerty_mt.xml` (`sw=")"`) or any user layout or custom mapping there does.
     */
    private fun buildRows(pSouthWest: String? = null): List<KeyboardData.Row> = listOf(
        KeyboardData.Row(listOf(
            key("q", subs = arrayOf(2 to "1", 1 to "~", 3 to "`", 4 to "esc")),
            key("w", subs = arrayOf(2 to "2", 1 to "@")),
            key("e", subs = arrayOf(2 to "3", 1 to "#")),
            key("r", subs = arrayOf(2 to "4", 1 to "$")),
            key("t", subs = arrayOf(2 to "5", 1 to "%")),
            key("y", subs = arrayOf(2 to "6", 1 to "^")),
            key("u", subs = arrayOf(2 to "7", 1 to "&")),
            key("i", subs = arrayOf(1 to "*", 2 to "8")),
            key("o", subs = arrayOf(2 to "9", 4 to "_", 1 to "-", 3 to "f11_placeholder")),
            key("p", subs = arrayOf(2 to "0", 4 to "|", 3 to (pSouthWest ?: "f12_placeholder"))),
        ), 1f, 0f),
        KeyboardData.Row(listOf(
            key("a", shift = 0.5f), key("s"), key("d"), key("f"), key("g"), key("h"),
            key("j", subs = arrayOf(2 to "+", 4 to "=")),
            key("k", subs = arrayOf(2 to "}", 1 to "{", 3 to "[", 4 to "]")),
            key("l", subs = arrayOf(1 to "(", 2 to ")", 4 to "\\", 3 to "/")),
        ), 1f, 0f),
        KeyboardData.Row(listOf(
            key("shift", width = 1.5f),
            key("z", subs = arrayOf(4 to "undo")),
            key("x", subs = arrayOf(4 to "cut")),
            key("c", subs = arrayOf(3 to ".", 4 to "copy")),
            key("v", subs = arrayOf(3 to ",", 4 to "paste")),
            key("b", subs = arrayOf(4 to ">", 3 to "<")),
            key("n", subs = arrayOf(4 to ":", 3 to ";")),
            key("m", subs = arrayOf(4 to "!", 2 to "\"", 1 to "?", 3 to "'")),
            key("backspace", width = 1.5f),
        ), 1f, 0f),
        KeyboardData.Row(listOf(
            key("ctrl", width = 1.7f), key("fn", width = 1.1f), key("space", width = 4.4f),
            key("compose", width = 1.1f), key("enter", width = 1.7f),
        ), 0.95f, 0f),
    )

    private var rows: List<KeyboardData.Row> = buildRows()

    private fun keyAt(x: Float, y: Float): KeyboardData.Key? = KeyboardGeometry.keyAt(rows, params, x, y)

    /** Centre of a letter key, in px. */
    private fun centre(c: Char): Pair<Float, Float> {
        var y = 0f
        for (row in rows) {
            var x = 0f
            for (k in row.keys) {
                val left = x + k.shift * keyW
                if (k.keys[0]?.getString() == c.toString()) return (left + k.width * keyW / 2f) to (y + row.height * rowH / 2f)
                x = left + k.width * keyW
            }
            y += row.height * rowH
        }
        error("no key $c")
    }

    // ------------------------------------------------------------------ harness

    private lateinit var pointers: Pointers
    private lateinit var view: ViewModel
    private lateinit var ptrs: ArrayList<Pointers.Pointer>
    private lateinit var recognizer: ImprovedSwipeGestureRecognizer
    private var clockMs = 1_000_000L
    private var previousGlobalConfig: Any? = null

    private fun snap(
        maxPercent: Int = Defaults.SHORT_GESTURE_MAX_DISTANCE,
        minPercent: Int = Defaults.SHORT_GESTURE_MIN_DISTANCE,
    ): ConfigSnapshot = testConfigSnapshot(
        short_gestures_enabled = true,
        swipe_typing_enabled = true,
        short_gesture_min_distance = PercentOfKey(minPercent),
        short_gesture_max_distance = PercentOfKey(maxPercent),
        swipe_dist_px = Defaults.SWIPE_DIST_FALLBACK / 25f * keyW,
        tap_duration_threshold = Defaults.TAP_DURATION_THRESHOLD.toLong(),
    )

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        // A real (constructor-less) Config carrying the shipped recognizer thresholds: the
        // recognizer reads Config.globalConfig() on every sample, and a MockK companion mock
        // records every call (too slow and too heavy for a corpus replay).
        val config = allocate(Config::class.java)
        config.swipe_smoothing_window = Defaults.SWIPE_SMOOTHING_WINDOW
        config.swipe_min_distance = Defaults.SWIPE_MIN_DISTANCE
        config.swipe_min_key_distance = Defaults.SWIPE_MIN_KEY_DISTANCE
        config.swipe_min_dwell_time = Defaults.SWIPE_MIN_DWELL_TIME.toLong()
        config.swipe_noise_threshold = Defaults.SWIPE_NOISE_THRESHOLD
        config.swipe_high_velocity_threshold = Defaults.SWIPE_HIGH_VELOCITY_THRESHOLD
        setField(config, "snapshot", snap())
        val global = Config::class.java.getDeclaredField("_globalConfig").apply { isAccessible = true }
        previousGlobalConfig = global.get(null)
        global.set(null, config)

        recognizer = ImprovedSwipeGestureRecognizer(clock = { clockMs })
        view = ViewModel()
        ptrs = ArrayList()
        pointers = allocate(Pointers::class.java)
        setField(pointers, "_handler", view)
        setField(pointers, "_config", config)
        setField(pointers, "_longpress_handler", mockk<Handler>(relaxed = true))
        setField(pointers, "_ptrs", ptrs)
        setField(pointers, "_swipeRecognizer", recognizer)
        setField(pointers, "_gestureClassifier", GestureClassifier())
        val noMappings = mockk<ShortSwipeCustomizationManager>(relaxed = true)
        every { noMappings.getMapping(any(), any()) } returns null
        setField(pointers, "_customSwipeManager", noMappings)
    }

    @After
    fun tearDown() {
        Config::class.java.getDeclaredField("_globalConfig").apply { isAccessible = true }.set(null, previousGlobalConfig)
        unmockkStatic(Log::class)
    }

    /** One touch sample: position in px and time since touch-down in ms. */
    private data class Sample(val x: Float, val y: Float, val t: Long)

    /** What a gesture ended as. */
    private sealed interface Outcome {
        data class Word(val keys: String) : Outcome
        data class Subkey(val value: String) : Outcome
        data class Tap(val value: String) : Outcome
        /** The word route was taken but the view had nothing to decode: nothing is typed. */
        object WordDropped : Outcome { override fun toString() = "WordDropped" }
        object Nothing : Outcome { override fun toString() = "Nothing" }
    }

    /** Sets the pointer's down time so that [Pointers.onTouchUp] measures [elapsedMs]. */
    private fun ageDownTime(pointerId: Int, elapsedMs: Long) {
        val ptr = ptrs.firstOrNull { it.pointerId == pointerId } ?: return
        Pointers.Pointer::class.java.getDeclaredField("downTime").apply { isAccessible = true }
            .setLong(ptr, System.currentTimeMillis() - elapsedMs)
    }

    /**
     * Plays one single-finger gesture as `Keyboard2View.onTouch` does: DOWN on the key under the
     * first sample, one MOVE per later sample, UP at the last sample's position.
     */
    private fun play(samples: List<Sample>, pointerId: Int = 0): Outcome {
        val first = samples.first()
        val startKey = keyAt(first.x, first.y) ?: return Outcome.Nothing
        view.clear()
        val base = clockMs + 10_000L
        clockMs = base
        pointers.onTouchDown(first.x, first.y, pointerId, startKey)
        for (s in samples.drop(1)) {
            clockMs = base + s.t
            pointers.onTouchMove(s.x, s.y, pointerId)
        }
        val last = samples.last()
        clockMs = base + last.t
        ageDownTime(pointerId, last.t)
        pointers.onTouchUp(pointerId, last.x, last.y)
        return outcome(startKey)
    }

    private fun outcome(startKey: KeyboardData.Key): Outcome {
        view.word?.let { return Outcome.Word(it) }
        if (view.wordDropped) return Outcome.WordDropped
        val up = view.ups.lastOrNull() ?: return Outcome.Nothing
        val start = startKey.keys[0]
        return if (up == start) Outcome.Tap(up.toString()) else Outcome.Subkey(describe(up))
    }

    private fun describe(k: KeyValue): String =
        if (k.getKind() == KeyValue.Kind.Placeholder) "placeholder:${k.getPlaceholder()}" else k.getString()

    /**
     * A finger path through [waypoints] at constant speed, sampled every [stepMs] (8 ms is a
     * 120 Hz touch stream), taking [durationMs] in total.
     */
    private fun path(waypoints: List<Pair<Float, Float>>, durationMs: Long, stepMs: Long = 8L): List<Sample> {
        val lengths = waypoints.zipWithNext { a, b -> hypot(b.first - a.first, b.second - a.second) }
        val total = lengths.sum()
        val out = ArrayList<Sample>()
        var t = 0L
        while (true) {
            val travelled = total * t / durationMs
            var rest = travelled
            var seg = 0
            while (seg < lengths.size - 1 && rest > lengths[seg]) { rest -= lengths[seg]; seg++ }
            val f = if (lengths[seg] == 0f) 0f else (rest / lengths[seg]).coerceIn(0f, 1f)
            val a = waypoints[seg]
            val b = waypoints[seg + 1]
            out += Sample(a.first + (b.first - a.first) * f, a.second + (b.second - a.second) * f, t)
            if (t >= durationMs) break
            t = minOf(t + stepMs, durationMs)
        }
        return out
    }

    private fun Pair<Float, Float>.offset(dx: Float, dy: Float) = (first + dx) to (second + dy)

    private fun assertWord(what: String, outcome: Outcome) =
        assertTrue("$what must be a word swipe, was $outcome", outcome is Outcome.Word)

    // ------------------------------------------------------------------ controls (green)

    /** t -> h -> e centre to centre: end vector due West, no West subkey, so the word wins. */
    @Test
    fun the_centreToCentre_isAWord() {
        assertWord("\"the\" centre to centre", play(path(listOf(centre('t'), centre('h'), centre('e')), 320)))
    }

    /** p -> o -> l centre to centre: end vector 18.6 degrees off South, inside the South sector. */
    @Test
    fun pool_centreToCentre_isAWord() {
        assertWord("\"pool\" centre to centre", play(path(listOf(centre('p'), centre('o'), centre('l')), 320)))
    }

    /** A deliberate straight corner flick keeps its subkey (single key, 110 px, 90 ms). */
    @Test
    fun deliberateFlick_northWestOnT_typesPercent() {
        val t = centre('t')
        val a = Math.toRadians(225.0) // up-left on screen
        val end = t.offset((110 * cos(a)).toFloat(), (110 * sin(a)).toFloat())
        assertEquals(Outcome.Subkey("%"), play(path(listOf(t, end), 90)))
    }

    /** A corner flick long enough to cross into the neighbouring letter keeps its subkey too. */
    @Test
    fun deliberateFlick_northEastOnT_overshootingIntoY_typesFive() {
        val t = centre('t')
        val end = t.offset(95f, -70f) // into y's column, top of the row
        assertEquals(Outcome.Subkey("5"), play(path(listOf(t, end), 110)))
    }

    @Test
    fun deliberateFlick_southWestOnL_typesSlash() {
        val l = centre('l')
        assertEquals(Outcome.Subkey("/"), play(path(listOf(l, l.offset(-80f, 80f)), 100)))
    }

    // ------------------------------------------------------------------ route 1: the release sector

    /**
     * RED. "the" whose release is 27 degrees above due West of the touch-down (the finger came
     * down low on `t` and lifted high on `e`). Three keys are registered and the path is 2.8
     * times the displacement, but the release vector is in the North-West sector, so the
     * word-candidate branch finds `%` as an "exact" subkey.
     */
    @Test
    fun the_releasedHighOnE_isAWord() {
        val t = centre('t').offset(0f, 45f)
        val e = centre('e').offset(0f, -65f)
        assertWord("\"the\" released 27 degrees above West", play(path(listOf(t, centre('h'), e), 320)))
    }

    /**
     * RED. The same gesture as an `adb shell input motionevent` script delivers it: four
     * samples 150 ms apart, the last MOVE at the release point. Sample density does not change
     * the verdict; only the last MOVE position and the touch-down position decide the sector.
     */
    @Test
    fun the_releasedHighOnE_fourSparseSamples_isAWord() {
        val t = centre('t').offset(0f, 45f)
        val e = centre('e').offset(0f, -65f)
        val h = centre('h')
        val mid = ((h.first + e.first) / 2f) to ((h.second + e.second) / 2f)
        val samples = listOf(Sample(t.first, t.second, 0), Sample(h.first, h.second, 150),
            Sample(mid.first, mid.second, 300), Sample(e.first, e.second, 450))
        assertWord("\"the\" released 27 degrees above West, 4 samples", play(samples))
    }

    /**
     * Control (green): the release sector is measured to the last MOVE, not to the UP position.
     * The same "the" whose last MOVE is still level with `t` and whose UP alone is high on `e`
     * stays a word, which is how an injected gesture without a final MOVE hides route 1.
     */
    @Test
    fun the_upPositionHighOnE_butLastMoveLevel_isAWord() {
        val t = centre('t')
        val samples = path(listOf(t, centre('h'), centre('e')), 320)
        val startKey = requireNotNull(keyAt(t.first, t.second))
        view.clear()
        val base = clockMs + 10_000L
        clockMs = base
        pointers.onTouchDown(t.first, t.second, 0, startKey)
        for (s in samples.drop(1)) { clockMs = base + s.t; pointers.onTouchMove(s.x, s.y, 0) }
        ageDownTime(0, 330)
        val e = centre('e')
        pointers.onTouchUp(0, e.first, e.second - 110f)
        assertWord("\"the\" with only the UP position high", outcome(startKey))
    }

    /**
     * Control (green). "pool" released 20 px left of `l`'s centre: the release vector leaves the
     * South sector for South-West. On the default layout that slot holds only the invisible
     * `f12_placeholder` (ExtraKeysPreference.keyPreferredPos), which [KeyModifier.modify]
     * resolves to null without Fn, so the word wins.
     */
    @Test
    fun pool_releasedSlightlyLeftOnL_defaultLayout_isAWord() {
        val l = centre('l').offset(-20f, 0f)
        assertWord("\"pool\" released 20 px left of l's centre", play(path(listOf(centre('p'), centre('o'), l), 320)))
    }

    /**
     * RED. The same gesture on a layout whose `p` has a visible south-west subkey: the release
     * is 24.9 degrees off South, in the South-West sector, and the subkey is typed.
     */
    @Test
    fun pool_releasedSlightlyLeftOnL_withASouthWestSubkeyOnP_isAWord() {
        rows = buildRows(pSouthWest = ")")
        val l = centre('l').offset(-20f, 0f)
        assertWord("\"pool\" released 20 px left of l's centre", play(path(listOf(centre('p'), centre('o'), l), 320)))
    }

    /** RED. The start/release sweep for "pool" on that layout. */
    @Test
    fun pool_overEveryStartAndReleasePoint_withASouthWestSubkeyOnP_isAlwaysAWord() {
        rows = buildRows(pSouthWest = ")")
        val counts = sweep('p', 'o', 'l')
        report("pool sweep, p has a south-west subkey", counts)
        assertEquals("\"pool\" gestures ending as a subkey: $counts", 0, counts.filterKeys { it.startsWith("Subkey") }.values.sum())
    }

    /** RED. "were" tilted 25 degrees up: the release is in the North-East sector, digit `2`. */
    @Test
    fun were_releasedHighOnE_isAWord() {
        val w = centre('w').offset(0f, 30f)
        val e = centre('e').offset(0f, -25f)
        assertWord("\"were\" released 27 degrees above East", play(path(listOf(w, centre('e'), centre('r'), e), 300)))
    }

    /**
     * RED. Every start point in the middle 60 % of `t` and every release point in the middle
     * 60 % of `e` (a 7 x 7 x 7 x 7 grid), through `h`'s centre. Prints the share that ends as a
     * subkey; a fix must bring it to zero.
     */
    @Test
    fun the_overEveryStartAndReleasePoint_isAlwaysAWord() {
        val counts = sweep('t', 'h', 'e')
        report("the sweep", counts)
        assertEquals("\"the\" gestures ending as a subkey: $counts", 0, counts.filterKeys { it.startsWith("Subkey") }.values.sum())
    }

    /** Control (green): the same sweep for "pool" (p, o, l) on the default layout. */
    @Test
    fun pool_overEveryStartAndReleasePoint_defaultLayout_isAlwaysAWord() {
        val counts = sweep('p', 'o', 'l')
        report("pool sweep, default layout", counts)
        assertEquals("\"pool\" gestures ending as a subkey: $counts", 0, counts.filterKeys { it.startsWith("Subkey") }.values.sum())
    }

    private fun sweep(a: Char, b: Char, c: Char): Map<String, Int> {
        val counts = sortedMapOf<String, Int>()
        val steps = listOf(-0.3f, -0.2f, -0.1f, 0f, 0.1f, 0.2f, 0.3f)
        for (sx in steps) for (sy in steps) for (ex in steps) for (ey in steps) {
            val o = play(path(listOf(centre(a).offset(sx * keyW, sy * rowH), centre(b), centre(c).offset(ex * keyW, ey * rowH)), 320))
            val label = when (o) { is Outcome.Word -> "Word"; else -> o.toString() }
            counts[label] = (counts[label] ?: 0) + 1
            resetMockRecords()
        }
        return counts
    }

    // ------------------------------------------------------------------ route 2: no word candidacy

    /**
     * RED. Two-thumb rollover: the thumb that tapped Space is still down when the other thumb
     * starts "the". [Pointers.onTouchDown] starts the recognizer only for the FIRST active
     * pointer, so this swipe has no path, is never a word candidate, and the release falls to
     * the +/-1 direction fuzz: a release a hair above due West reaches North-West `%`.
     */
    @Test
    fun the_startedBeforeTheSpaceThumbLifts_isAWord() {
        val space = rows[3].keys[2]
        val samples = path(listOf(centre('t'), centre('h'), centre('e').offset(0f, -12f)), 320)
        view.clear()
        val base = clockMs + 10_000L
        clockMs = base
        pointers.onTouchDown(5f * keyW, 3.4f * rowH, 0, space)
        clockMs = base + 40
        val first = samples.first()
        pointers.onTouchDown(first.x, first.y, 1, requireNotNull(keyAt(first.x, first.y)))
        for (s in samples.drop(1)) {
            clockMs = base + 40 + s.t
            // The Space thumb lifts 50 ms into the swipe.
            if (s.t >= 50 && ptrs.any { it.pointerId == 0 }) pointers.onTouchUp(0, 5f * keyW, 3.4f * rowH)
            pointers.onTouchMove(s.x, s.y, 1)
        }
        view.word = null; view.wordDropped = false
        val spaceUps = view.ups.toList()
        view.ups.clear()
        ageDownTime(1, samples.last().t)
        pointers.onTouchUp(1, samples.last().x, samples.last().y)
        assertEquals("the Space tap itself is typed", listOf(space.keys[0]), spaceUps)
        assertWord("\"the\" started while Space was still down", outcome(requireNotNull(keyAt(first.x, first.y))))
    }

    /**
     * RED. The mirror image, release a hair BELOW due West: no fuzzed subkey, no candidacy, so
     * the three-letter swipe types the single letter `t`.
     */
    @Test
    fun the_startedBeforeTheSpaceThumbLifts_releasedBelowWest_isAWord() {
        val space = rows[3].keys[2]
        val samples = path(listOf(centre('t'), centre('h'), centre('e').offset(0f, 12f)), 320)
        view.clear()
        val base = clockMs + 10_000L
        clockMs = base
        pointers.onTouchDown(5f * keyW, 3.4f * rowH, 0, space)
        val first = samples.first()
        pointers.onTouchDown(first.x, first.y, 1, requireNotNull(keyAt(first.x, first.y)))
        for (s in samples.drop(1)) {
            clockMs = base + s.t
            if (s.t >= 50 && ptrs.any { it.pointerId == 0 }) pointers.onTouchUp(0, 5f * keyW, 3.4f * rowH)
            pointers.onTouchMove(s.x, s.y, 1)
        }
        view.word = null; view.wordDropped = false
        view.ups.clear()
        ageDownTime(1, samples.last().t)
        pointers.onTouchUp(1, samples.last().x, samples.last().y)
        assertWord("\"the\" started while Space was still down", outcome(requireNotNull(keyAt(first.x, first.y))))
    }

    /**
     * RED. A second finger taps another key while "the" is being traced (a brushing thumb):
     * its DOWN stops the path collection (`activePointers == 1`), its UP resets the shared
     * recognizer, and the swipe that continues has no path: `%` again.
     */
    @Test
    fun the_withASecondFingerTappingMidSwipe_isAWord() {
        val samples = path(listOf(centre('t'), centre('h'), centre('e').offset(0f, -12f)), 320)
        val first = samples.first()
        val startKey = requireNotNull(keyAt(first.x, first.y))
        val m = centre('m')
        val mKey = requireNotNull(keyAt(m.first, m.second))
        view.clear()
        val base = clockMs + 10_000L
        clockMs = base
        pointers.onTouchDown(first.x, first.y, 0, startKey)
        var tapped = 0
        for (s in samples.drop(1)) {
            clockMs = base + s.t
            if (s.t >= 120 && tapped == 0) { pointers.onTouchDown(m.first, m.second, 1, mKey); tapped = 1 }
            if (s.t >= 180 && tapped == 1) { pointers.onTouchUp(1, m.first, m.second); tapped = 2 }
            pointers.onTouchMove(s.x, s.y, 0)
        }
        view.word = null; view.wordDropped = false
        view.ups.clear()
        ageDownTime(0, samples.last().t)
        pointers.onTouchUp(0, samples.last().x, samples.last().y)
        assertWord("\"the\" with a second finger tapping m mid-swipe", outcome(startKey))
    }

    /**
     * RED. A touch stream whose samples arrive 6 ms apart (a 165 Hz panel, or 120 Hz frames
     * delivered late then on time) while the finger moves faster than 1000 px/s: the
     * registrar's dwell/velocity gate (`timeDelta < 7 ms && velocity > 1000 px/s`) rejects
     * every key, the swipe never becomes a word candidate, and the fuzz picks `%`.
     */
    @Test
    fun the_sampledEverySixMilliseconds_isAWord() {
        val samples = path(listOf(centre('t'), centre('h'), centre('e').offset(0f, -12f)), 240, stepMs = 6)
        assertWord("\"the\" at 6 ms sample spacing", play(samples))
    }

    // ------------------------------------------------------------------ real traces (report only)

    /**
     * Replays real swipes (FUTO `swipe-1`, normalised over the letter rows) through the gesture
     * router and reports how each ends. Skipped without the local trace pool
     * (`~/.cache/cleverkeys-test/futo_train100k.jsonl.gz`). `CK_SHORTSWIPE_LIMIT` caps the rows
     * read (default 15000); per-row outcomes go to `build/audit/kotlin_outcomes.tsv`.
     */
    @Test
    fun realTraces_report() {
        val file = File(System.getProperty("user.home"), ".cache/cleverkeys-test/futo_train100k.jsonl.gz")
        assumeTrue("no local trace pool at $file", file.exists())
        val limit = System.getenv("CK_SHORTSWIPE_LIMIT")?.toIntOrNull() ?: 15_000
        val boxW = 10f * keyW
        val boxH = 3f * rowH
        val counts = sortedMapOf<String, Int>()
        val the = sortedMapOf<String, Int>()
        val outDir = File("build/audit").apply { mkdirs() }
        var n = 0
        File(outDir, "kotlin_outcomes.tsv").bufferedWriter().use { out ->
            GZIPInputStream(file.inputStream()).bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (n >= limit) break
                    val row = JSONObject(line)
                    val word = row.getString("word")
                    val pts = row.getJSONArray("pts")
                    val samples = (0 until pts.length()).map { i ->
                        val p = pts.getJSONArray(i)
                        Sample(p.getDouble(0).toFloat() * boxW, p.getDouble(1).toFloat() * boxH, p.getLong(2))
                    }
                    val o = play(samples)
                    val label = when (o) { is Outcome.Word -> "Word"; is Outcome.Subkey -> "Subkey"; is Outcome.Tap -> "Tap"; else -> o.toString() }
                    counts[label] = (counts[label] ?: 0) + 1
                    if (word.equals("the", ignoreCase = true)) the[o.toString().takeIf { o !is Outcome.Word } ?: "Word"] = (the[o.toString().takeIf { o !is Outcome.Word } ?: "Word"] ?: 0) + 1
                    out.write("$n\t$word\t$label\t${(o as? Outcome.Subkey)?.value ?: ""}\n")
                    n++
                    if (n % 50 == 0) resetMockRecords()
                }
            }
        }
        report("real traces (first $n rows)", counts)
        report("real traces, word = the", the)
    }

    private fun report(title: String, counts: Map<String, Int>) {
        val line = "$title: $counts"
        println(line)
        File("build/audit").apply { mkdirs() }.resolve("kotlin_report.txt").appendText(line + "\n")
    }

    /** MockK records every Log call; drop the records so long loops do not exhaust the heap. */
    private fun resetMockRecords() = clearStaticMockk(Log::class, answers = false, recordedCalls = true, childMocks = false)

    // ------------------------------------------------------------------ the view, as Keyboard2View behaves

    private inner class ViewModel : Pointers.IPointerEventHandler {
        val downs = mutableListOf<KeyValue?>()
        val ups = mutableListOf<KeyValue?>()
        var word: String? = null
        var wordDropped = false

        fun clear() { downs.clear(); ups.clear(); word = null; wordDropped = false; ptrs.clear(); recognizer.reset() }

        override fun modifyKey(k: KeyValue?, mods: Pointers.Modifiers): KeyValue? = KeyModifier.modify(k, mods)
        override fun onPointerDown(k: KeyValue?, isSwipe: Boolean) { downs += k }
        override fun onPointerUp(k: KeyValue?, mods: Pointers.Modifiers) { ups += k }
        override fun onPointerFlagsChanged(hapticEvent: HapticEvent?) {}
        override fun onPointerHold(k: KeyValue, mods: Pointers.Modifiers) {}

        /** Keyboard2View.onSwipeMove: the key under the finger joins the recognizer's sample. */
        override fun onSwipeMove(x: Float, y: Float, recognizer: ImprovedSwipeGestureRecognizer) {
            recognizer.addPoint(x, y, keyAt(x, y))
        }

        /** Keyboard2View.onSwipeEnd: a word only when the recognizer is swipe typing with keys. */
        override fun onSwipeEnd(recognizer: ImprovedSwipeGestureRecognizer) {
            val keys = if (recognizer.isSwipeTyping()) recognizer.endSwipe().keys else { recognizer.endSwipe(); null }
            if (keys != null && keys.isNotEmpty()) word = keys.joinToString("") { it.keys[0]!!.getString() }
            else wordDropped = true
            recognizer.reset()
        }

        override fun isShiftLocked(): Boolean = false
        override fun isPointWithinKey(x: Float, y: Float, key: KeyboardData.Key): Boolean = keyAt(x, y) === key
        override fun isPointWithinKeyWithTolerance(x: Float, y: Float, key: KeyboardData.Key, tolerance: Float): Boolean =
            keyAt(x, y) === key

        /** Keyboard2View.getKeyHypotenuse: the key's own cell diagonal in px. */
        override fun getKeyHypotenuse(key: KeyboardData.Key): Float {
            val row = rows.first { r -> r.keys.any { it === key } }
            val h = row.height * rowH
            val w = key.width * keyW
            return sqrt(w * w + h * h)
        }

        override fun getKeyWidth(key: KeyboardData.Key): Float = key.width * keyW
        override fun onCustomShortSwipe(mapping: ShortSwipeMapping) {}
    }

    // ------------------------------------------------------------------ Unsafe helpers (PointersSwipeStartKeyTest idiom)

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
