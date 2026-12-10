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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.customization.SwipeDirection
import tribixbite.cleverkeys.prefs.ConfigSnapshot
import java.io.File
import java.lang.reflect.Field
import java.util.zip.GZIPInputStream
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Guard for docs/audit/2026-12-10-short-swipe-subkey-audit.md: a word-shaped short swipe
 * ("the", "pool", "were") must commit the WORD, never the subkey of the sector its release fell
 * in, while deliberate corner flicks keep typing their subkey.
 *
 * Fixes guarded (one section each below):
 * - **A** (route 1): a word candidate's path SHAPE ([ShortSwipeShape]) decides before the
 *   release sector may give it a subkey.
 * - **D**: the release sector is measured to the ACTION_UP position, not the last MOVE.
 * - **C** (route 2c): key registration counts the time the finger has been on a key, so touch
 *   samples less than 7 ms apart still register keys.
 * - **B** (routes 2a, 2b): the recognizer belongs to one OWNER pointer; another finger can
 *   neither starve nor reset it, nor commit its word.
 *
 * Replaces the audit's opt-in `ShortWordSubkeyRouteRepro` (its 10 red-by-design cases are the
 * route-1 / route-2 cases here).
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
class ShortWordSubkeyRouteTest {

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
            // latn_qwerty_us: ne="delete" nw="delete_last_word"; a 1.5-wide key.
            key("backspace", width = 1.5f, subs = arrayOf(2 to "delete", 1 to "delete_last_word")),
        ), 1f, 0f),
        KeyboardData.Row(listOf(
            key("ctrl", width = 1.7f), key("fn", width = 1.1f), key("space", width = 4.4f),
            key("compose", width = 1.1f), key("enter", width = 1.7f),
        ), 0.95f, 0f),
    )

    private var rows: List<KeyboardData.Row> = buildRows()

    private fun keyAt(x: Float, y: Float): KeyboardData.Key? = KeyboardGeometry.keyAt(rows, params, x, y)

    /** Centre of a key whose centre value prints as [label], in px. */
    private fun centreOf(label: String): Pair<Float, Float> {
        var y = 0f
        for (row in rows) {
            var x = 0f
            for (k in row.keys) {
                val left = x + k.shift * keyW
                if (k.keys[0]?.getString() == label || k.keys[0] == kv(label)) {
                    return (left + k.width * keyW / 2f) to (y + row.height * rowH / 2f)
                }
                x = left + k.width * keyW
            }
            y += row.height * rowH
        }
        error("no key $label")
    }

    private fun centre(c: Char): Pair<Float, Float> = centreOf(c.toString())

    // ------------------------------------------------------------------ harness

    private lateinit var pointers: Pointers
    private lateinit var view: ViewModel
    private lateinit var ptrs: ArrayList<Pointers.Pointer>
    private lateinit var recognizer: ImprovedSwipeGestureRecognizer
    private lateinit var config: Config
    private var clockMs = 1_000_000L
    private var previousGlobalConfig: Any? = null
    private val customMappings = HashMap<Pair<String, SwipeDirection>, ShortSwipeMapping>()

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
        config = allocate(Config::class.java)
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
        // Custom short-swipe mappings come from [customMappings] (empty unless a test adds one).
        val manager = mockk<ShortSwipeCustomizationManager>(relaxed = true)
        every { manager.getMapping(any(), any()) } answers {
            customMappings[(firstArg<String>().lowercase()) to secondArg<SwipeDirection>()]
        }
        every { manager.getMappingsForKey(any()) } answers {
            customMappings.filterKeys { it.first == firstArg<String>().lowercase() }.mapKeys { it.key.second }
        }
        setField(pointers, "_customSwipeManager", manager)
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
        data class Custom(val mapping: ShortSwipeMapping) : Outcome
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
     * first sample, one MOVE per later sample, UP at [up] (default: the last sample's position).
     */
    private fun play(samples: List<Sample>, pointerId: Int = 0, up: Pair<Float, Float>? = null): Outcome {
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
        pointers.onTouchUp(pointerId, up?.first ?: last.x, up?.second ?: last.y)
        return outcome(startKey)
    }

    private fun outcome(startKey: KeyboardData.Key): Outcome {
        view.word?.let { return Outcome.Word(it) }
        view.custom?.let { return Outcome.Custom(it) }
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

    /**
     * A straight flick of [length] px from [from] at [angleDeg] (screen angle, 0 = East, 90 =
     * South), bowed sideways by [bow] x length at its middle, over [durationMs] at 120 Hz: the
     * audit model's synthetic flick (`synthetic_flick`).
     */
    private fun flick(from: Pair<Float, Float>, angleDeg: Double, length: Float, durationMs: Long, bow: Float = 0f): List<Sample> {
        val a = Math.toRadians(angleDeg)
        val n = maxOf(2, (durationMs / 8L).toInt())
        return (0..n).map { j ->
            val f = j.toFloat() / n
            val s = length * f
            val sag = bow * length * sin(Math.PI * f).toFloat()
            Sample(
                from.first + s * cos(a).toFloat() - sag * sin(a).toFloat(),
                from.second + s * sin(a).toFloat() + sag * cos(a).toFloat(),
                (f * durationMs).toLong(),
            )
        }
    }

    /** Appends a hook of [fraction] x [length] back toward the start, [turnDeg] off the stroke, in three 8 ms samples. */
    private fun hookBack(samples: List<Sample>, angleDeg: Double, length: Float, fraction: Float, turnDeg: Double): List<Sample> {
        val end = samples.last()
        val a = Math.toRadians(angleDeg + turnDeg)
        return samples + (1..3).map { j ->
            val back = fraction * length * j / 3f
            Sample(end.x - back * cos(a).toFloat(), end.y - back * sin(a).toFloat(), end.t + 8L * j)
        }
    }

    private fun Pair<Float, Float>.offset(dx: Float, dy: Float) = (first + dx) to (second + dy)

    private fun assertWord(what: String, outcome: Outcome) =
        assertTrue("$what must be a word swipe, was $outcome", outcome is Outcome.Word)

    // ------------------------------------------------------------------ controls: words that never depended on the sector

    /** t -> h -> e centre to centre: end vector due West, no West subkey. */
    @Test
    fun the_centreToCentre_isAWord() {
        assertWord("\"the\" centre to centre", play(path(listOf(centre('t'), centre('h'), centre('e')), 320)))
    }

    /** p -> o -> l centre to centre: end vector 18.6 degrees off South, inside the South sector. */
    @Test
    fun pool_centreToCentre_isAWord() {
        assertWord("\"pool\" centre to centre", play(path(listOf(centre('p'), centre('o'), centre('l')), 320)))
    }

    /**
     * "pool" released 20 px left of `l`'s centre on the default layout: the release is in the
     * South-West sector, which holds only the inert `f12_placeholder` without Fn.
     */
    @Test
    fun pool_releasedSlightlyLeftOnL_defaultLayout_isAWord() {
        val l = centre('l').offset(-20f, 0f)
        assertWord("\"pool\" released 20 px left of l's centre", play(path(listOf(centre('p'), centre('o'), l), 320)))
    }

    /** The start/release sweep for "pool" on the default layout. */
    @Test
    fun pool_overEveryStartAndReleasePoint_defaultLayout_isAlwaysAWord() {
        val counts = sweep('p', 'o', 'l')
        assertEquals("\"pool\" gestures ending as a subkey: $counts", 0, counts.filterKeys { it.startsWith("Subkey") }.values.sum())
    }

    // ------------------------------------------------------------------ deliberate flicks keep their subkey

    /** A straight single-key corner flick (110 px, 90 ms): never a word candidate. */
    @Test
    fun deliberateFlick_northWestOnT_typesPercent() {
        assertEquals(Outcome.Subkey("%"), play(flick(centre('t'), 225.0, 110f, 90)))
    }

    /** A short flick just past the minimum (60 px, 60 ms). */
    @Test
    fun shortFlick_northWestOnT_typesPercent() {
        assertEquals(Outcome.Subkey("%"), play(flick(centre('t'), 225.0, 60f, 60)))
    }

    /**
     * A corner flick long enough to cross into the neighbouring letter: two keys registered, so
     * a word CANDIDATE, but straight (bend 0, no overshoot), so its exact-sector subkey wins.
     */
    @Test
    fun deliberateFlick_northEastOnT_overshootingIntoY_typesFive() {
        val t = centre('t')
        assertEquals(Outcome.Subkey("5"), play(path(listOf(t, t.offset(95f, -70f)), 110)))
    }

    /** The same two-key flick bowed sideways by 15 % of its length still types `5`. */
    @Test
    fun bowedFlick_northEastOnT_intoY_typesFive() {
        val t = centre('t').offset(0f, 20f)
        assertEquals(Outcome.Subkey("5"), play(flick(t, -35.0, 125f, 110, bow = 0.15f)))
    }

    /**
     * The same two-key flick hooking back 20 % of its length, 15 degrees off the stroke,
     * before the lift (bend about 0.07, overshoot 0.25): still the subkey.
     */
    @Test
    fun slightlyHookedFlick_northEastOnT_intoY_typesFive() {
        val t = centre('t').offset(0f, 20f)
        val samples = hookBack(flick(t, -35.0, 125f, 110), -35.0, 125f, 0.20f, 15.0)
        assertEquals(Outcome.Subkey("5"), play(samples))
    }

    @Test
    fun deliberateFlick_southWestOnL_typesSlash() {
        val l = centre('l')
        assertEquals(Outcome.Subkey("/"), play(path(listOf(l, l.offset(-80f, 80f)), 100)))
    }

    /** Backspace (a 1.5-wide, non-letter key): its north-west short swipe deletes the last word. */
    @Test
    fun backspaceFlick_northWest_deletesTheLastWord() {
        val bs = centreOf("backspace")
        val o = play(flick(bs, 225.0, 90f, 90))
        assertEquals(Outcome.Subkey(describe(kv("delete_last_word"))), o)
    }

    /** Backspace north-east: forward delete. */
    @Test
    fun backspaceFlick_northEast_deletesForward() {
        val bs = centreOf("backspace")
        assertEquals(Outcome.Subkey(describe(kv("delete"))), play(flick(bs, -45.0, 90f, 90)))
    }

    /**
     * A deliberate straight flick toward a CUSTOM mapping still runs it: a single-key flick, and
     * a straight two-key flick (a word candidate) whose release is in the mapped sector. A text
     * mapping goes through the key pipeline as its string key (`CommandRouting.keyPipelineValue`).
     */
    @Test
    fun customMapping_straightFlicks_typeTheMapping() {
        customMappings["t" to SwipeDirection.NW] = ShortSwipeMapping.textInput("t", SwipeDirection.NW, "@", "@")
        customMappings["t" to SwipeDirection.NE] = ShortSwipeMapping.textInput("t", SwipeDirection.NE, "&", "&")
        assertEquals("single-key NW flick", Outcome.Subkey("@"), play(flick(centre('t'), 225.0, 110f, 90)))
        val t = centre('t')
        assertEquals("two-key NE flick into y", Outcome.Subkey("&"), play(path(listOf(t, t.offset(95f, -70f)), 110)))
    }

    // ------------------------------------------------------------------ custom mappings and word-shaped swipes

    /**
     * A word-shaped "the" released in `t`'s north-west sector, where the user mapped `@`: the
     * word. Until 2026-12-10 the custom check ran before every word rule and typed `@`
     * (maintainer: "pool" typed a custom subkey in `p`'s south-west corner).
     */
    @Test
    fun customMapping_onTheReleaseSector_doesNotTakeAWordShapedSwipe() {
        customMappings["t" to SwipeDirection.NW] = ShortSwipeMapping.textInput("t", SwipeDirection.NW, "@", "@")
        val t = centre('t').offset(0f, 45f)
        val e = centre('e').offset(0f, -65f)
        assertWord("\"the\" released in t's custom north-west sector", play(path(listOf(t, centre('h'), e), 320)))
    }

    /**
     * The maintainer's case, on the Pixel 8 Pro's geometry: `p` (948,1610) -> `o` (849,1610),
     * a pause on `o` -> `l` (898,1763), with a custom mapping in `p`'s south-west corner. The
     * centre-to-centre release is 18.1 degrees off South (South sector, the 22.5 degree edge
     * not crossed), so it was a word already; a "pool" that lifts 20 px (device) further left
     * is 24.6 degrees off South, in the South-West sector, and typed the mapping.
     */
    @Test
    fun pool_withACustomSouthWestSubkeyOnP_isAWord() {
        customMappings["p" to SwipeDirection.SW] = ShortSwipeMapping.textInput("p", SwipeDirection.SW, ")", ")")
        val centred = poolOnPixel(898f)
        assertTrue("control: release in the South sector", offSouthDeg(centred) < 22.5)
        assertWord("\"pool\" centre to centre", play(centred))
        val hooked = poolOnPixel(878f)
        assertTrue("the hooked release must be in the South-West sector", offSouthDeg(hooked) in 22.5..67.5)
        assertWord("\"pool\" released in p's custom south-west sector", play(hooked))
    }

    /**
     * The same "pool" whose last MOVE is on `l`'s centre (South sector) while the finger lifts
     * 28 px (device) further left, in the South-West sector: fix D puts the release there, fix A
     * still makes it the word.
     */
    @Test
    fun pool_withACustomSouthWestSubkeyOnP_liftedIntoSouthWest_isAWord() {
        customMappings["p" to SwipeDirection.SW] = ShortSwipeMapping.textInput("p", SwipeDirection.SW, ")", ")")
        val samples = poolOnPixel(898f)
        val up = pixel(870f, 1770f, 0L)
        assertTrue("the UP must be in the South-West sector", offSouthDeg(samples.dropLast(1) + up) in 22.5..67.5)
        assertWord("\"pool\" lifted into p's custom south-west sector", play(samples, up = up.x to up.y))
    }

    /** p -> o -> (pause) -> l on the Pixel 8 Pro, released at device x = [releaseX] on `l`'s row. */
    private fun poolOnPixel(releaseX: Float): List<Sample> =
        listOf(pixel(948f, 1610f, 0), pixel(849f, 1610f, 120), pixel(849f, 1612f, 220), pixel(releaseX, 1763f, 340))

    /** Degrees between South and the touch-down-to-release vector of [samples]. */
    private fun offSouthDeg(samples: List<Sample>): Double {
        val dx = (samples.last().x - samples.first().x).toDouble()
        val dy = (samples.last().y - samples.first().y).toDouble()
        return Math.toDegrees(kotlin.math.atan2(kotlin.math.abs(dx), dy))
    }

    // ------------------------------------------------------------------ fix A (route 1): the path's shape decides

    /** "the" whose release is 27 degrees above due West of the touch-down: the North-West sector. */
    @Test
    fun the_releasedHighOnE_isAWord() {
        val t = centre('t').offset(0f, 45f)
        val e = centre('e').offset(0f, -65f)
        assertWord("\"the\" released 27 degrees above West", play(path(listOf(t, centre('h'), e), 320)))
    }

    /** The same in four samples 150 ms apart, the last MOVE at the release point (an adb script). */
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

    /** Every start point in the middle 60 % of `t` and release point in the middle 60 % of `e`, via `h`. */
    @Test
    fun the_overEveryStartAndReleasePoint_isAlwaysAWord() {
        val counts = sweep('t', 'h', 'e')
        assertEquals("\"the\" gestures ending as a subkey: $counts", 0, counts.filterKeys { it.startsWith("Subkey") }.values.sum())
    }

    /**
     * The gesture that typed `%` on the Pixel 8 Pro running develop `630e5d243` (1008 x 2244 px,
     * default QWERTY, 2026-12-10): `DOWN 454,1650 -> MOVE 603,1763 -> MOVE 256,1545 ->
     * UP 256,1545`, relative to `t`'s centre at (454, 1610) on its 99 x 154 px keys, scaled to
     * this grid. Release vector 27.9 degrees above West: North-West, `%`.
     */
    @Test
    fun the_pixel8ProGestureThatTypedPercent_isAWord() {
        assertWord("the Pixel 8 Pro \"the\" released 27.9 degrees above West", play(pixelGesture(1545f)))
    }

    /** The device control: the same path ending at y = 1600 typed "the" there and here. */
    @Test
    fun the_pixel8ProGestureEndingLower_isAWord() {
        assertWord("the Pixel 8 Pro \"the\" released near West", play(pixelGesture(1600f)))
    }

    /**
     * The Pixel 8 Pro script as samples on this grid: each device point is taken relative to
     * `t`'s centre there (454, 1610) and scaled from its 99 x 154 px keys to this grid's keys.
     */
    private fun pixelGesture(releaseY: Float): List<Sample> =
        listOf(pixel(454f, 1650f, 0), pixel(603f, 1763f, 150), pixel(256f, releaseY, 300))

    /**
     * A Pixel 8 Pro screen point (1008 x 2244 px, 99 x 154 px keys, `t`'s centre at
     * (454, 1610)) on this grid, at [ms] after the touch-down.
     */
    private fun pixel(x: Float, y: Float, ms: Long): Sample {
        val t = centre('t')
        return Sample(t.first + (x - 454f) * keyW / 99f, t.second + (y - 1610f) * rowH / 154f, ms)
    }

    /** "were" tilted 25 degrees up: the release is in the North-East sector, digit `2`. */
    @Test
    fun were_releasedHighOnE_isAWord() {
        val w = centre('w').offset(0f, 30f)
        val e = centre('e').offset(0f, -25f)
        assertWord("\"were\" released 27 degrees above East", play(path(listOf(w, centre('e'), centre('r'), e), 300)))
    }

    /** "pool" released 24.9 degrees off South on a layout whose `p` has a visible south-west subkey. */
    @Test
    fun pool_releasedSlightlyLeftOnL_withASouthWestSubkeyOnP_isAWord() {
        rows = buildRows(pSouthWest = ")")
        val l = centre('l').offset(-20f, 0f)
        assertWord("\"pool\" released 20 px left of l's centre", play(path(listOf(centre('p'), centre('o'), l), 320)))
    }

    /** The start/release sweep for "pool" on that layout. */
    @Test
    fun pool_overEveryStartAndReleasePoint_withASouthWestSubkeyOnP_isAlwaysAWord() {
        rows = buildRows(pSouthWest = ")")
        val counts = sweep('p', 'o', 'l')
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

    // ------------------------------------------------------------------ fix D: the release is the UP position

    /**
     * A quick south-east flick on `l` whose last MOVE is still short of the 54 px minimum
     * (35 px) while the finger lifts 71 px out: the UP position decides, so `\` is typed. Measured
     * to the last MOVE it was a tap on `l`.
     */
    @Test
    fun flick_liftedPastTheMinimumAfterTheLastMove_typesTheSubkey() {
        val l = centre('l')
        val samples = path(listOf(l, l.offset(25f, 25f)), 40)
        assertEquals(Outcome.Subkey("\\"), play(samples, up = l.offset(50f, 50f)))
    }

    /**
     * "the" whose last MOVE is level with `t` and whose UP alone is high on `e`: the release
     * sector is now North-West, and the path's shape still makes it a word.
     */
    @Test
    fun the_upPositionHighOnE_isAWord() {
        val samples = path(listOf(centre('t'), centre('h'), centre('e')), 320)
        val e = centre('e')
        assertWord("\"the\" with only the UP position high", play(samples, up = e.offset(0f, -110f)))
    }

    // ------------------------------------------------------------------ fix C (route 2c): dense touch samples

    /**
     * Samples 6 ms apart (a 165 Hz panel, or 120 Hz frames handled late then on time) while the
     * finger moves faster than 1000 px/s. Key registration used to compare the 6 ms GAP with the
     * 7 ms dwell and refused every key, so the swipe never became a word candidate and the +/-1
     * direction fuzz typed `%`.
     */
    @Test
    fun the_sampledEverySixMilliseconds_isAWord() {
        val samples = path(listOf(centre('t'), centre('h'), centre('e').offset(0f, -12f)), 240, stepMs = 6)
        assertWord("\"the\" at 6 ms sample spacing", play(samples))
    }

    /** The same at 4 ms spacing (250 Hz). */
    @Test
    fun the_sampledEveryFourMilliseconds_isAWord() {
        val samples = path(listOf(centre('t'), centre('h'), centre('e').offset(0f, -12f)), 240, stepMs = 4)
        assertWord("\"the\" at 4 ms sample spacing", play(samples))
    }

    // ------------------------------------------------------------------ fix B (routes 2a, 2b): other fingers

    private fun spaceKey(): KeyboardData.Key = rows[3].keys[2]
    private val spaceAt = 5f * keyW to 3.4f * rowH

    /**
     * Two-thumb rollover: the thumb that tapped Space is still down when the other thumb starts
     * "the" and lifts 50 ms into it. The swipe must own its path (a word), and Space is typed.
     */
    @Test
    fun the_startedBeforeTheSpaceThumbLifts_isAWord() {
        val samples = path(listOf(centre('t'), centre('h'), centre('e').offset(0f, -12f)), 320)
        val (spaceUps, o) = rollover(samples)
        assertEquals("the Space tap itself is typed", listOf(spaceKey().keys[0]), spaceUps)
        assertWord("\"the\" started while Space was still down", o)
    }

    /** The mirror image, release a hair BELOW due West (as built: the single letter `t`). */
    @Test
    fun the_startedBeforeTheSpaceThumbLifts_releasedBelowWest_isAWord() {
        val samples = path(listOf(centre('t'), centre('h'), centre('e').offset(0f, 12f)), 320)
        assertWord("\"the\" started while Space was still down", rollover(samples).second)
    }

    /** Space down, then [samples] as pointer 1 starting 40 ms later; Space lifts 50 ms into the swipe. */
    private fun rollover(samples: List<Sample>): Pair<List<KeyValue?>, Outcome> {
        view.clear()
        val base = clockMs + 10_000L
        clockMs = base
        pointers.onTouchDown(spaceAt.first, spaceAt.second, 0, spaceKey())
        clockMs = base + 40
        val first = samples.first()
        val startKey = requireNotNull(keyAt(first.x, first.y))
        pointers.onTouchDown(first.x, first.y, 1, startKey)
        for (s in samples.drop(1)) {
            clockMs = base + 40 + s.t
            if (s.t >= 50 && ptrs.any { it.pointerId == 0 }) pointers.onTouchUp(0, spaceAt.first, spaceAt.second)
            pointers.onTouchMove(s.x, s.y, 1)
        }
        assertNull("no word may be committed before the swipe ends", view.word)
        val spaceUps = view.ups.toList()
        view.ups.clear()
        ageDownTime(1, samples.last().t)
        pointers.onTouchUp(1, samples.last().x, samples.last().y)
        return spaceUps to outcome(startKey)
    }

    /**
     * A second finger taps `m` while "the" is being traced (a brushing thumb). Its DOWN must not
     * stop the swipe's path, its UP must not reset it, and `m` itself is typed.
     */
    @Test
    fun the_withASecondFingerTappingMidSwipe_isAWord_andTheTapIsTyped() {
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
            if (s.t >= 180 && tapped == 1) { ageDownTime(1, 60); pointers.onTouchUp(1, m.first, m.second); tapped = 2 }
            pointers.onTouchMove(s.x, s.y, 0)
        }
        assertTrue("the second finger's tap types m, was ${view.ups}", view.ups.any { it?.getString() == "m" })
        view.ups.clear()
        ageDownTime(0, samples.last().t)
        pointers.onTouchUp(0, samples.last().x, samples.last().y)
        assertWord("\"the\" with a second finger tapping m mid-swipe", outcome(startKey))
    }

    /**
     * A second finger that rests on `m` for 200 ms and lifts while "the" is half drawn must not
     * commit the first finger's word (its touch-up read the shared recognizer and the return-trip
     * rescue took the first finger's candidacy). `m` is typed; the word comes at the first
     * finger's own release.
     */
    @Test
    fun aSecondFingersRelease_doesNotCommitTheFirstFingersSwipe() {
        val samples = path(listOf(centre('t'), centre('h'), centre('e').offset(0f, 12f)), 400)
        val first = samples.first()
        val startKey = requireNotNull(keyAt(first.x, first.y))
        val m = centre('m')
        val mKey = requireNotNull(keyAt(m.first, m.second))
        view.clear()
        val base = clockMs + 10_000L
        clockMs = base
        pointers.onTouchDown(first.x, first.y, 0, startKey)
        var stage = 0
        for (s in samples.drop(1)) {
            clockMs = base + s.t
            // Lands once the swipe is a word candidate (t and h registered), rests 200 ms.
            if (s.t >= 150 && stage == 0) { pointers.onTouchDown(m.first, m.second, 1, mKey); stage = 1 }
            if (s.t >= 350 && stage == 1) {
                ageDownTime(1, 200)
                pointers.onTouchUp(1, m.first, m.second)
                assertNull("the second finger's release committed the first finger's word", view.word)
                stage = 2
            }
            pointers.onTouchMove(s.x, s.y, 0)
        }
        assertTrue("the resting finger types m, was ${view.ups}", view.ups.any { it?.getString() == "m" })
        ageDownTime(0, samples.last().t)
        pointers.onTouchUp(0, samples.last().x, samples.last().y)
        assertWord("\"the\" after a second finger rested and lifted", outcome(startKey))
    }

    /** Shift held by one finger + a tap on `a` by another stays a chord: the capital is typed. */
    @Test
    fun shiftHeld_plusALetterTap_typesTheCapital() {
        val shiftKey = rows[2].keys[0]
        val shiftAt = centreOf("shift")
        val a = centre('a')
        val aKey = requireNotNull(keyAt(a.first, a.second))
        view.clear()
        clockMs += 10_000L
        pointers.onTouchDown(shiftAt.first, shiftAt.second, 0, shiftKey)
        clockMs += 30
        pointers.onTouchDown(a.first, a.second, 1, aKey)
        clockMs += 60
        ageDownTime(1, 60)
        pointers.onTouchUp(1, a.first, a.second)
        assertTrue("Shift + a types A, was ${view.ups}", view.ups.any { it?.getString() == "A" })
        assertNull("a chord tap is no word", view.word)
        clockMs += 20
        pointers.onTouchUp(0, shiftAt.first, shiftAt.second)
    }

    // ------------------------------------------------------------------ real traces (local trace pool only)

    /**
     * Replays real swipes (FUTO `swipe-1`, normalised over the letter rows) through the gesture
     * router: words that end as a subkey must stay rare. Skipped without the local trace pool
     * (`~/.cache/cleverkeys-test/futo_train100k.jsonl.gz`, absent on CI). `CK_SHORTSWIPE_LIMIT`
     * caps the rows read (default 15000); per-row outcomes go to
     * `build/shortswipe/kotlin_outcomes.tsv`.
     *
     * As built (5faf26e4d) the first 15,000 rows gave 31 subkeys, 9 of them `%` from "the".
     */
    @Test
    fun realTraces_wordsRarelyEndAsASubkey() {
        val file = File(System.getProperty("user.home"), ".cache/cleverkeys-test/futo_train100k.jsonl.gz")
        assumeTrue("no local trace pool at $file", file.exists())
        val limit = System.getenv("CK_SHORTSWIPE_LIMIT")?.toIntOrNull() ?: 15_000
        val boxW = 10f * keyW
        val boxH = 3f * rowH
        val counts = sortedMapOf<String, Int>()
        val the = sortedMapOf<String, Int>()
        val outDir = File("build/shortswipe").apply { mkdirs() }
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
                    if (word.equals("the", ignoreCase = true)) {
                        val k = if (o is Outcome.Word) "Word" else o.toString()
                        the[k] = (the[k] ?: 0) + 1
                    }
                    out.write("$n\t$word\t$label\t${(o as? Outcome.Subkey)?.value ?: ""}\n")
                    n++
                    if (n % 50 == 0) resetMockRecords()
                }
            }
        }
        val report = "real traces (first $n rows): $counts; word = the: $the"
        println(report)
        File(outDir, "kotlin_report.txt").writeText(report + "\n")
        // Model with all fixes, scaled to these rows: about 2 in 15,000 (16 in 98,896).
        val subkeys = counts["Subkey"] ?: 0
        assertTrue("words ending as a subkey: $subkeys of $n ($report)", subkeys * 15_000L <= 6L * n)
        assertTrue("\"the\" ending as a subkey ($report)", the.filterKeys { it.startsWith("Subkey") }.values.sum() <= 2)
    }

    /** MockK records every Log call; drop the records so long loops do not exhaust the heap. */
    private fun resetMockRecords() = clearStaticMockk(Log::class, answers = false, recordedCalls = true, childMocks = false)

    // ------------------------------------------------------------------ the view, as Keyboard2View behaves

    private inner class ViewModel : Pointers.IPointerEventHandler {
        val downs = mutableListOf<KeyValue?>()
        val ups = mutableListOf<KeyValue?>()
        var word: String? = null
        var custom: ShortSwipeMapping? = null
        var wordDropped = false

        fun clear() {
            downs.clear(); ups.clear(); word = null; custom = null; wordDropped = false
            ptrs.clear(); recognizer.reset()
            // A fresh gesture: no pointer owns the recognizer any more.
            pointers.onTouchCancel()
            downs.clear(); ups.clear()
        }

        /**
         * [KeyModifier.modify], except that Shift on a letter is applied here: the real Shift
         * path consults compose data that needs an Android context.
         */
        override fun modifyKey(k: KeyValue?, mods: Pointers.Modifiers): KeyValue? =
            if (k != null && mods.has(KeyValue.Modifier.SHIFT) && k.getKind() == KeyValue.Kind.Char && k.getChar().isLetter()) {
                KeyValue.makeCharKey(k.getChar().uppercaseChar())
            } else {
                KeyModifier.modify(k, mods)
            }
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
        override fun onCustomShortSwipe(mapping: ShortSwipeMapping) { custom = mapping }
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
