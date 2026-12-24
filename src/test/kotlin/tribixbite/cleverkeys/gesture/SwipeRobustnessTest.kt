package tribixbite.cleverkeys

import android.os.Handler
import android.os.Message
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
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.popover.SubkeyPopoverMetrics
import tribixbite.cleverkeys.popover.SubkeyPopoverState
import tribixbite.cleverkeys.prefs.ConfigSnapshot
import java.lang.reflect.Field
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Guard for docs/audit/2026-12-10-swipe-robustness-and-settings-audit.md: gestures that used to
 * land in the wrong class (a word typed as a tap or a subkey, a tap typed as a word, a hold that
 * repeats under a moving finger) under NON-DEFAULT settings, other shipped layouts and other key
 * sizes, after the 2026-12-10 short-swipe fixes. Was the opt-in `SwipeRobustnessRepro` (red by
 * design); each case moved here, green, with the fix it guards. Deliberate flicks (straight,
 * short, bowed, hooked, overshooting, Backspace, north on the SwiftKey-style layout) are pinned
 * here too, so no fix trades a word for a flick.
 *
 * The harness is `ShortWordSubkeyRouteTest`'s, with the settings snapshot, the key size, the
 * layout and the long-press timer made configurable. Real: [Pointers] touch-down/move/up and
 * its long-press handling, the [ImprovedSwipeGestureRecognizer], the [GestureClassifier],
 * [ConfigSnapshot], [KeyModifier.modify], [KeyboardGeometry.keyAt]. Modelled: `Keyboard2View`
 * (the [ViewModel] handler) and the layouts, hand-built from `src/main/layouts`.
 */
class SwipeRobustnessTest {

    // ------------------------------------------------------------------ geometry and layout

    /** Key width in px; 108 = a 1080 px wide phone, ten keys across. */
    private var keyW = 108f
    /** Row height in px; 160 = 2340 px tall at the default 27 % keyboard height. */
    private var rowH = 2340f * 0.27f / 3.95f
    /** The screen's short side in px: `Config.refresh` scales `swipe_dist_px` by it, not by the key. */
    private var screenShort = 1080f
    /** Display density (px per dp): 2.625 for a 1080 px phone at 420 dpi, 3.5 at 1440 px / 560 dpi. */
    private var density = 2.625f

    private fun params() = KeyboardGeometry.Params(keyW, rowH, 0f, 0f)

    private fun kv(name: String): KeyValue =
        if (name.length == 1) KeyValue.makeCharKey(name[0]) else requireNotNull(KeyValue.getKeyByName(name)) { name }

    /** Sub-label indices (KeyboardData.Key): 1 nw, 2 ne, 3 sw, 4 se, 5 w, 6 e, 7 n, 8 s. */
    private fun key(c: String, width: Float = 1f, shift: Float = 0f, vararg subs: Pair<Int, String>): KeyboardData.Key {
        var k = KeyboardData.Key.EMPTY.withKeyValue(0, kv(c))
        for ((i, s) in subs) k = k.withKeyValue(i, kv(s))
        return KeyboardData.Key(k.keys, k.anticircle, 0, width, shift, null)
    }

    private fun bottomRow() = KeyboardData.Row(listOf(
        key("ctrl", width = 1.7f), key("fn", width = 1.1f), key("space", width = 4.4f),
        key("compose", width = 1.1f), key("enter", width = 1.7f),
    ), 0.95f, 0f)

    /** `latn_qwerty_us.xml` with the default extra keys, as `ShortWordSubkeyRouteTest` builds it. */
    private fun defaultRows(): List<KeyboardData.Row> = listOf(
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
            key("p", subs = arrayOf(2 to "0", 4 to "|", 3 to "f12_placeholder")),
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
            key("backspace", width = 1.5f, subs = arrayOf(2 to "delete", 1 to "delete_last_word")),
        ), 1f, 0f),
        bottomRow(),
    )

    /**
     * The letter rows of `src/main/layouts/latn_qwerty_us_swiftkey_style.xml`: a NORTH subkey on
     * every letter (digits on the top row, `@ # & * - + = ( )` on the second, `_ $ " ' : ; /` on
     * the third) and a north-east symbol on the top row.
     */
    private fun swiftKeyStyleRows(): List<KeyboardData.Row> = listOf(
        KeyboardData.Row("qwertyuiop".mapIndexed { i, c ->
            key(c.toString(), subs = arrayOf(7 to "1234567890"[i].toString(), 2 to "%^~|[]<>{}"[i].toString()))
        }, 1f, 0f),
        KeyboardData.Row("asdfghjkl".mapIndexed { i, c ->
            key(c.toString(), shift = if (i == 0) 0.5f else 0f, subs = arrayOf(7 to "@#&*-+=()"[i].toString()))
        }, 1f, 0f),
        KeyboardData.Row(
            listOf(key("shift", width = 1.5f)) +
                "zxcvbnm".mapIndexed { i, c -> key(c.toString(), subs = arrayOf(7 to "_$\"':;/"[i].toString())) } +
                listOf(key("backspace", width = 1.5f, subs = arrayOf(2 to "delete", 1 to "delete_last_word"))),
            1f, 0f,
        ),
        bottomRow(),
    )

    private var rows: List<KeyboardData.Row> = defaultRows()

    private fun keyAt(x: Float, y: Float): KeyboardData.Key? = KeyboardGeometry.keyAt(rows, params(), x, y)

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

    private fun Pair<Float, Float>.offset(dx: Float, dy: Float) = (first + dx) to (second + dy)

    // ------------------------------------------------------------------ harness

    private lateinit var pointers: Pointers
    private lateinit var view: ViewModel
    private lateinit var ptrs: ArrayList<Pointers.Pointer>
    private lateinit var recognizer: ImprovedSwipeGestureRecognizer
    private lateinit var config: Config
    private var clockMs = 1_000_000L
    private var previousGlobalConfig: Any? = null
    /** The long-press handler's pending messages: `what` to the [clockMs] at which it fires. */
    private val timers = LinkedHashMap<Int, Long>()

    /** The shipped defaults for every gesture setting, each overridable. */
    private fun snap(
        shortGestures: Boolean = Defaults.SHORT_GESTURES_ENABLED,
        swipeTyping: Boolean = Defaults.SWIPE_TYPING_ENABLED,
        maxPercent: Int = Defaults.SHORT_GESTURE_MAX_DISTANCE,
        minPercent: Int = Defaults.SHORT_GESTURE_MIN_DISTANCE,
        swipeDist: Float = Defaults.SWIPE_DIST_FALLBACK,
        tapMs: Int = Defaults.TAP_DURATION_THRESHOLD,
        keyRepeat: Boolean = Defaults.KEYREPEAT_ENABLED,
        repeatBackspaceOnly: Boolean = Defaults.KEYREPEAT_BACKSPACE_ONLY,
        popover: Boolean = Defaults.SUBKEY_POPOVER_ENABLED,
        minSwipePercent: Int = Defaults.SWIPE_MIN_DISTANCE_PERCENT,
    ): ConfigSnapshot = testConfigSnapshot(
        swipe_min_distance_percent = minSwipePercent,
        short_gestures_enabled = shortGestures,
        swipe_typing_enabled = swipeTyping,
        short_gesture_min_distance = PercentOfKey(minPercent),
        short_gesture_max_distance = PercentOfKey(maxPercent),
        // Config.refresh: swipe_dist / 25 x (the screen's short side / 10) [x dpi ratio, 1 here].
        swipe_dist_px = swipeDist / 25f * screenShort / 10f,
        tap_duration_threshold = tapMs.toLong(),
        keyrepeat_enabled = keyRepeat,
        keyrepeat_backspace_only = repeatBackspaceOnly,
        longPressTimeout = Defaults.LONGPRESS_TIMEOUT.toLong(),
        longPressInterval = Defaults.LONGPRESS_INTERVAL.toLong(),
        subkey_popover_enabled = popover,
        // Config.refresh: Config.HOLD_STILLNESS_DP at the display's density.
        hold_stillness_px = Config.HOLD_STILLNESS_DP * density,
    )

    private fun use(snapshot: ConfigSnapshot) = setField(config, "snapshot", snapshot)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        config = allocate(Config::class.java)
        config.swipe_smoothing_window = Defaults.SWIPE_SMOOTHING_WINDOW
        config.swipe_min_key_distance = Defaults.SWIPE_MIN_KEY_DISTANCE
        config.swipe_min_dwell_time = Defaults.SWIPE_MIN_DWELL_TIME.toLong()
        config.swipe_noise_threshold = Defaults.SWIPE_NOISE_THRESHOLD
        config.swipe_high_velocity_threshold = Defaults.SWIPE_HIGH_VELOCITY_THRESHOLD
        use(snap())
        val global = Config::class.java.getDeclaredField("_globalConfig").apply { isAccessible = true }
        previousGlobalConfig = global.get(null)
        global.set(null, config)

        // The long-press handler: a mock that keeps the pending messages, so play() can fire a
        // timer at the sample time it falls due (the real one is a main-looper Handler).
        val longPress = mockk<Handler>(relaxed = true)
        every { longPress.sendEmptyMessageDelayed(any(), any()) } answers {
            timers[firstArg()] = clockMs + secondArg<Long>()
            true
        }
        every { longPress.removeMessages(any<Int>()) } answers { timers.remove(firstArg<Int>()); Unit }

        recognizer = ImprovedSwipeGestureRecognizer(clock = { clockMs })
        view = ViewModel()
        ptrs = ArrayList()
        pointers = allocate(Pointers::class.java)
        setField(pointers, "_handler", view)
        setField(pointers, "_config", config)
        setField(pointers, "_longpress_handler", longPress)
        setField(pointers, "_ptrs", ptrs)
        setField(pointers, "_swipeRecognizer", recognizer)
        setField(pointers, "_gestureClassifier", GestureClassifier())
        val manager = mockk<ShortSwipeCustomizationManager>(relaxed = true)
        every { manager.getMapping(any(), any()) } returns null
        every { manager.getMappingsForKey(any()) } returns emptyMap()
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
        object WordDropped : Outcome { override fun toString() = "WordDropped" }
        object Nothing : Outcome { override fun toString() = "Nothing" }
    }

    private fun ageDownTime(pointerId: Int, elapsedMs: Long) {
        val ptr = ptrs.firstOrNull { it.pointerId == pointerId } ?: return
        Pointers.Pointer::class.java.getDeclaredField("downTime").apply { isAccessible = true }
            .setLong(ptr, System.currentTimeMillis() - elapsedMs)
    }

    /** Fires every long-press message that has fallen due at [clockMs], as the looper would. */
    private fun fireDueTimers() {
        while (true) {
            val due = timers.entries.firstOrNull { it.value <= clockMs } ?: return
            timers.remove(due.key)
            pointers.handleMessage(message(due.key))
        }
    }

    /**
     * Plays one single-finger gesture as `Keyboard2View.onTouch` does: DOWN on the key under the
     * first sample, one MOVE per later sample, UP at the last sample. Long-press timers fire
     * before the first sample at or after their due time.
     */
    private fun play(samples: List<Sample>, pointerId: Int = 0): Outcome {
        val first = samples.first()
        val startKey = keyAt(first.x, first.y) ?: return Outcome.Nothing
        view.clear()
        timers.clear()
        val base = clockMs + 10_000L
        clockMs = base
        pointers.onTouchDown(first.x, first.y, pointerId, startKey)
        for (s in samples.drop(1)) {
            clockMs = base + s.t
            fireDueTimers()
            pointers.onTouchMove(s.x, s.y, pointerId)
        }
        val last = samples.last()
        clockMs = base + last.t
        fireDueTimers()
        ageDownTime(pointerId, last.t)
        pointers.onTouchUp(pointerId, last.x, last.y)
        return outcome(startKey)
    }

    private fun outcome(startKey: KeyboardData.Key): Outcome {
        view.word?.let { return Outcome.Word(it) }
        if (view.wordDropped) return Outcome.WordDropped
        val up = view.ups.lastOrNull() ?: return Outcome.Nothing
        val start = startKey.keys[0]
        return if (up == start) Outcome.Tap(describe(up)) else Outcome.Subkey(describe(up))
    }

    /** A key's printed text, or its full description when it prints nothing (Backspace, delete word). */
    private fun describe(k: KeyValue?): String = k?.getString()?.takeIf { it.isNotEmpty() } ?: k.toString()

    /** A finger path through [waypoints] at constant speed, one sample every [stepMs]. */
    private fun path(waypoints: List<Pair<Float, Float>>, durationMs: Long, stepMs: Long = 8L): List<Sample> {
        val lengths = waypoints.zipWithNext { a, b -> hypot(b.first - a.first, b.second - a.second) }
        val total = lengths.sum()
        val out = ArrayList<Sample>()
        var t = 0L
        while (true) {
            var rest = total * t / durationMs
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

    /** A straight flick of [length] px from [from] at [angleDeg] (0 = East, 90 = South). */
    private fun flick(from: Pair<Float, Float>, angleDeg: Double, length: Float, durationMs: Long): List<Sample> {
        val a = Math.toRadians(angleDeg)
        return path(listOf(from, from.offset(length * cos(a).toFloat(), length * sin(a).toFloat())), durationMs)
    }

    /** [samples] followed by the finger resting on the last point until [untilMs], one sample every 8 ms. */
    private fun thenRest(samples: List<Sample>, untilMs: Long): List<Sample> {
        val last = samples.last()
        val rest = generateSequence(last.t + 8L) { it + 8L }.takeWhile { it <= untilMs }.map { Sample(last.x, last.y, it) }
        return samples + rest
    }

    /** A flick of [length] px at [angleDeg] whose middle bows sideways by [bow] x [length]. */
    private fun bowedFlick(from: Pair<Float, Float>, angleDeg: Double, length: Float, bow: Float, durationMs: Long): List<Sample> {
        val a = Math.toRadians(angleDeg)
        val ux = cos(a).toFloat(); val uy = sin(a).toFloat()
        val mid = from.offset(ux * length / 2f - uy * bow * length, uy * length / 2f + ux * bow * length)
        return path(listOf(from, mid, from.offset(ux * length, uy * length)), durationMs)
    }

    /** A flick of [length] px at [angleDeg] that hooks back [hook] x [length] before the lift. */
    private fun hookedFlick(from: Pair<Float, Float>, angleDeg: Double, length: Float, hook: Float, durationMs: Long): List<Sample> {
        val a = Math.toRadians(angleDeg)
        val ux = cos(a).toFloat(); val uy = sin(a).toFloat()
        val end = from.offset(ux * length, uy * length)
        return path(listOf(from, end, end.offset(-ux * hook * length, -uy * hook * length)), durationMs)
    }

    private fun assertWord(what: String, outcome: Outcome) =
        assertTrue("$what must be a word swipe, was $outcome", outcome is Outcome.Word)

    // ------------------------------------------------------------------ controls and deliberate flicks

    /** The harness agrees with `ShortWordSubkeyRouteTest` at the defaults. */
    @Test
    fun control_defaults_wordsAndFlicks() {
        assertWord("\"we\"", play(path(listOf(centre('w'), centre('e')), 150)))
        assertWord("\"see\"", play(path(listOf(centre('s'), centre('e')), 180)))
        assertWord("\"pool\"", play(path(listOf(centre('p'), centre('o'), centre('l')), 320)))
        assertWord("\"pop\"", play(path(listOf(centre('p'), centre('o'), centre('p')), 300)))
        assertEquals(Outcome.Subkey("%"), play(flick(centre('t'), 225.0, 110f, 90)))
        assertEquals(Outcome.Tap("t"), play(path(listOf(centre('t'), centre('t').offset(6f, 4f)), 70)))
    }

    /**
     * Deliberate corner flicks on the default layout keep their subkey whatever their shape:
     * short (60 px), straight (110 px), bowed 15 % of their length, hooked back 20 %, and an
     * overshooting one (170 px, into the next row) that registers a second letter.
     */
    @Test
    fun deliberateFlicks_defaultLayout_keepTheirSubkey() {
        val t = centre('t')
        val cases = linkedMapOf(
            "short NW on t" to play(flick(t, 225.0, 60f, 70)),
            "straight NE on t" to play(flick(t, 315.0, 110f, 90)),
            "bowed NW on t" to play(bowedFlick(t, 225.0, 110f, 0.15f, 100)),
            "hooked NW on t" to play(hookedFlick(t, 225.0, 120f, 0.20f, 110)),
            "overshooting NW on l" to play(flick(centre('l'), 225.0, 170f, 130)),
        )
        val expected = mapOf(
            "short NW on t" to Outcome.Subkey("%"), "straight NE on t" to Outcome.Subkey("5"),
            "bowed NW on t" to Outcome.Subkey("%"), "hooked NW on t" to Outcome.Subkey("%"),
            "overshooting NW on l" to Outcome.Subkey("("),
        )
        assertEquals(expected, cases)
    }

    /** Backspace (1.5 wide): north-west deletes the last word, north-east deletes forward. */
    @Test
    fun deliberateFlicks_backspace_keepTheirSubkey() {
        val bs = centreOf("backspace")
        assertEquals(Outcome.Subkey(describe(kv("delete_last_word"))), play(flick(bs, 225.0, 150f, 110)))
        assertEquals(Outcome.Subkey(describe(kv("delete"))), play(flick(bs, 315.0, 90f, 90)))
        assertEquals(Outcome.Subkey(describe(kv("delete_last_word"))), play(flick(bs, 225.0, 70f, 80)))
    }

    /** On the SwiftKey-style layout a deliberate straight-up flick types the north subkey. */
    @Test
    fun deliberateFlicks_swiftKeyStyle_northFlickTypesTheSubkey() {
        rows = swiftKeyStyleRows()
        assertEquals(Outcome.Subkey("#"), play(flick(centre('s'), -90.0, 70f, 80)))
        assertEquals(Outcome.Subkey("#"), play(flick(centre('s').offset(0f, 30f), -92.0, 120f, 110)))
        assertEquals(Outcome.Subkey("&"), play(bowedFlick(centre('d'), -90.0, 100f, 0.12f, 100)))
    }

    /** Control for the hold radius: a still 700 ms hold opens the popover on a 1440 px phone. */
    @Test
    fun control_stillHold_opensThePopover() {
        keyW = 144f; rowH = 3120f * 0.27f / 3.95f; screenShort = 1440f; density = 3.5f
        use(snap())
        val e = centre('e')
        play(thenRest(listOf(Sample(e.first, e.second, 0L)), 700))
        assertTrue("a still 700 ms hold opens the subkey popover", view.popoverShown)
    }

    // ------------------------------------------------------------------ F2: path containment, measured and not routed on

    /**
     * F2 follow-up. A "path containment" rule (a word candidate whose path is mostly outside its
     * key is a word) was measured and NOT wired: it cannot tell an overshooting flick from a
     * straight two-letter word. These are the flicks a 50 % threshold would have cost: long north
     * flicks started high on the key on the SwiftKey-style layout (21 % and 35 % of their path
     * inside `s`), and a 170 px corner flick on the default layout. They keep their subkey.
     */
    @Test
    fun f2_flicksMostlyOutsideTheirKey_keepTheirSubkey() {
        rows = swiftKeyStyleRows()
        val high = centre('s').offset(0f, -48f) // 30 % of the key above its centre
        assertEquals(Outcome.Subkey("#"), play(flick(high, -90.0, 150f, 120)))
        assertEquals(Outcome.Subkey("#"), play(flick(centre('s'), -88.0, 230f, 150)))
        rows = defaultRows()
        assertEquals(Outcome.Subkey("("), play(flick(centre('l'), 225.0, 170f, 130)))
    }

    /** The harness's key boxes are the layout's (the measure's input in a debug build). */
    @Test
    fun f2_keyBounds_areTheKeysBox() {
        val s = rows[1].keys[1]
        assertEquals(KeyboardGeometry.KeyBounds(162f, rowH, 270f, 2 * rowH), view.keyBounds(s))
    }

    // ------------------------------------------------------------------ F10: password fields

    /**
     * F10. In a password field with "Swipe on Password Fields" off, the published snapshot has
     * swipe typing off (Config.snapshotSwipeTyping), so a slide across two keys is not decoded
     * (the decoded word used to be dropped: nothing typed) but types its starting key.
     */
    @Test
    fun f10_passwordFieldWithoutTheOptIn_aTwoKeySlideTypesItsStartingKey() {
        assertTrue("password field, no opt-in: swipe typing off in the snapshot",
            !Config.snapshotSwipeTyping(swipeTypingEnabled = true, fieldIsPassword = true, swipeOnPasswordFields = false))
        assertTrue("password field with the opt-in, and any other field: on",
            Config.snapshotSwipeTyping(true, true, true) && Config.snapshotSwipeTyping(true, false, false))
        assertTrue("the preference off stays off", !Config.snapshotSwipeTyping(false, false, true))
        use(snap(swipeTyping = Config.snapshotSwipeTyping(true, fieldIsPassword = true, swipeOnPasswordFields = false)))
        assertEquals(Outcome.Tap("w"), play(path(listOf(centre('w'), centre('e')), 150)))
        assertEquals("the key went down at touch-down, not deferred", listOf<KeyValue?>(kv("w")), view.downs)
    }

    // ------------------------------------------------------------------ F1: short gestures off

    /**
     * F1. With "Enable Short Gestures" OFF (swipe typing on) a short word that stays inside the
     * old short/long boundary used to type its first letter: the word routes for it live in the
     * short-swipe branch. With short gestures off the boundary is now the short-swipe minimum.
     */
    @Test
    fun f1_shortGesturesOff_shortWordsAreStillWords() {
        use(snap(shortGestures = false))
        val results = linkedMapOf(
            "we" to play(path(listOf(centre('w'), centre('e')), 150)),
            "see" to play(path(listOf(centre('s'), centre('e')), 180)),
            "as" to play(path(listOf(centre('a'), centre('s')), 150)),
            "pool" to play(path(listOf(centre('p'), centre('o'), centre('l')), 320)),
        )
        val lost = results.filterValues { it !is Outcome.Word }
        assertTrue("short gestures off: word swipes not typed as words: $lost", lost.isEmpty())
    }

    /**
     * F1. Max Distance is hidden while short gestures are off, so it must not decide anything:
     * "it" (324 px) is a word at 200 % and at 50 %.
     */
    @Test
    fun f1_shortGesturesOff_hiddenMaxDistanceHasNoEffect() {
        for (max in listOf(50, 200)) {
            use(snap(shortGestures = false, maxPercent = max))
            assertWord("\"it\" with short gestures off and the hidden max distance at $max %", play(path(listOf(centre('i'), centre('t')), 200)))
        }
    }

    /** F1. With short gestures off a tap, and a small slide inside the key, still type the key. */
    @Test
    fun f1_shortGesturesOff_tapsStayTaps() {
        use(snap(shortGestures = false))
        assertEquals(Outcome.Tap("t"), play(path(listOf(centre('t'), centre('t').offset(6f, 4f)), 70)))
        assertEquals(Outcome.Tap("t"), play(path(listOf(centre('t'), centre('t').offset(30f, 0f)), 90)))
    }

    // ------------------------------------------------------------------ F4: return-trip words, no time floor

    /**
     * F4. A return-trip word ("pop": out to `o` and back) is rescued by its path (two letters,
     * at least a key width of path, ending near its start), not by its duration: it is a word at
     * 140 ms, and at 300 ms with the tap-duration slider at its top (500 ms).
     */
    @Test
    fun f4_returnTripWord_isAWordWhateverItsDuration() {
        assertWord("\"pop\" in 140 ms", play(path(listOf(centre('p'), centre('o'), centre('p')), 140)))
        use(snap(tapMs = 500))
        assertWord("\"pop\" in 300 ms with tap duration 500 ms", play(path(listOf(centre('p'), centre('o'), centre('p')), 300)))
    }

    /** F4. A quick press that wobbles a few px and comes back is still a tap. */
    @Test
    fun f4_wobblingTap_isATap() {
        val p = centre('p')
        assertEquals(Outcome.Tap("p"), play(path(listOf(p, p.offset(-12f, 3f), p.offset(2f, 1f)), 60)))
    }

    // ------------------------------------------------------------------ F5: the min-distance cap on wide keys only

    /**
     * F5. Min Distance (10 to 60 % of the key diagonal) moves a letter key's minimum over its
     * whole range: the `swipe_dist_px x 0.8` cap (79 px here) applied to every key and made
     * 42..60 % identical on a letter.
     */
    @Test
    fun f5_minDistanceSlider_changesTheThresholdOverItsWholeRange() {
        val diagonal = sqrt(keyW * keyW + rowH * rowH)
        val at41 = snap(minPercent = 41).shortGestureMinDistancePx(diagonal)
        val at60 = snap(minPercent = 60).shortGestureMinDistancePx(diagonal)
        assertTrue("min distance 60 % ($at60 px) must be above 41 % ($at41 px) on a letter key", at60 > at41 + 1f)
    }

    /**
     * F5. Swipe Distance Threshold at its minimum (5) put the cap at 17 px on every key: a tap
     * that slid 20 px toward the top right of `t` typed `5`.
     */
    @Test
    fun f5_swipeDist5_aTapThatSlides20pxIsATap() {
        use(snap(swipeDist = 5f))
        assertEquals(Outcome.Tap("t"), play(flick(centre('t'), -45.0, 20f, 60)))
    }

    /** F5. With that setting a 20 px slide on Backspace is still a tap: the one-unit floor holds. */
    @Test
    fun f5_swipeDist5_backspaceSlideOf20pxIsATap() {
        use(snap(swipeDist = 5f))
        assertEquals(Outcome.Tap(describe(kv("backspace"))), play(flick(centreOf("backspace"), 225.0, 20f, 60)))
    }

    // ------------------------------------------------------------------ F6: no upper bound for non-word gestures

    /**
     * F6. With Max Distance at 50 % a 150 px north-west flick on Backspace (delete last word) was
     * past the 114 px cap and typed a plain Backspace. Backspace never starts a word, so the
     * short/long boundary does not apply to it.
     */
    @Test
    fun f6_maxDistance50_backspaceDeleteWordFlick() {
        use(snap(maxPercent = 50))
        assertEquals(Outcome.Subkey(describe(kv("delete_last_word"))), play(flick(centreOf("backspace"), 225.0, 150f, 110)))
    }

    /** F6. A letter start with swipe typing on keeps the boundary: a long straight swipe is a word. */
    @Test
    fun f6_letterStart_keepsTheBoundary() {
        use(snap(maxPercent = 50))
        assertWord("\"we\" past the 50 % boundary", play(path(listOf(centre('w'), centre('e')), 150)))
    }

    /**
     * F6. Backspace keeps an upper bound (the default 141 % of its own diagonal): a word swipe
     * that started sloppily on Backspace and ran left over the letters farther than that must
     * not delete the last word, at any Max Distance.
     */
    @Test
    fun f6_sloppyWordStartOnBackspace_doesNotDeleteAWord() {
        for (max in listOf(50, 141, 200)) {
            use(snap(maxPercent = max))
            val o = play(path(listOf(centreOf("backspace"), centre('n'), centre('b')), 320))
            assertTrue("max $max %: a 400 px drag from Backspace over n, b deleted a word: $o",
                o != Outcome.Subkey(describe(kv("delete_last_word"))))
        }
    }

    // ------------------------------------------------------------------ F7: a hold is stillness for the whole timeout

    /**
     * F7a. Swipe typing OFF, key repeat for all keys: a slow corner flick (110 px over 700 ms)
     * is still under way when the long-press timer fires at 600 ms. The letter used to repeat
     * while the finger travelled.
     */
    @Test
    fun f7a_swipeTypingOff_slowFlickDoesNotRepeatTheLetter() {
        use(snap(swipeTyping = false, repeatBackspaceOnly = false, popover = false))
        val o = play(flick(centre('t'), 225.0, 110f, 700))
        assertEquals("the flick itself", Outcome.Subkey("%"), o)
        assertTrue("key repeat fired during a moving short swipe: ${view.holds}", view.holds.isEmpty())
    }

    /**
     * F7b. Defaults (popover on). A slow return-trip word back on its starting point when the
     * timer fires ("pop" in 560 ms, resting on `p` until 640 ms) opened the popover over a
     * finished word path, and the word was lost.
     */
    @Test
    fun f7b_slowReturnTripWord_restingOnItsStartAtTheLongPressTimeout_isAWord() {
        val o = play(thenRest(path(listOf(centre('p'), centre('o'), centre('p')), 560), 640))
        assertWord("\"pop\" in 560 ms, lifted at 640 ms (popover shown: ${view.popoverShown})", o)
    }

    /** F7c. Key repeat for all keys, popover off: the same gesture commits the word once. */
    @Test
    fun f7c_slowReturnTripWord_withKeyRepeatForAllKeys_commitsOnce() {
        use(snap(repeatBackspaceOnly = false, popover = false))
        val o = play(thenRest(path(listOf(centre('p'), centre('o'), centre('p')), 560), 640))
        assertWord("\"pop\"", o)
        assertTrue("the hold typed ${view.downs} / repeated ${view.holds} before the word", view.downs.isEmpty() && view.holds.isEmpty())
    }

    /** F7. A finger that settles a few px from where it landed and holds still opens the popover. */
    @Test
    fun f7_holdAfterASmallSettle_opensThePopover() {
        val e = centre('e')
        play(thenRest(path(listOf(e, e.offset(8f, 6f)), 60), 700))
        assertTrue("a 700 ms hold after a 10 px settle opens the subkey popover", view.popoverShown)
    }

    /** F7. Key repeat for all keys: a still hold still repeats the key. */
    @Test
    fun f7_stillHold_withKeyRepeatForAllKeys_repeats() {
        use(snap(repeatBackspaceOnly = false, popover = false))
        val t = centre('t')
        play(thenRest(listOf(Sample(t.first, t.second, 0L)), 760))
        assertTrue("a still hold repeats `t`: ${view.holds}", view.holds.isNotEmpty())
    }

    /**
     * Change audit 2026-12-18, finding 1 (the other side): a repeat already running still stops
     * when the finger deliberately slides away, a key width from where it landed.
     */
    @Test
    fun f7_aRunningRepeat_stopsOnADeliberateSlide() {
        use(snap(repeatBackspaceOnly = false, popover = false))
        val t = centre('t')
        val slid = thenRest(listOf(Sample(t.first, t.second, 0L)), 1500).map { s ->
            when {
                s.t <= 800 -> s
                s.t >= 900 -> Sample(s.x + keyW, s.y, s.t)
                else -> Sample(s.x + keyW * (s.t - 800) / 100f, s.y, s.t)
            }
        }
        play(slid)
        val repeatsBeforeSlide = view.holds.size
        play(thenRest(listOf(Sample(t.first, t.second, 0L)), 800))
        val stillTo800 = view.holds.size
        assertTrue(
            "a repeat stops once the finger slides a key width: $repeatsBeforeSlide repeats " +
                "against $stillTo800 for a still hold ending at 800 ms",
            repeatsBeforeSlide <= stillTo800 + 13,
        )
    }

    // ------------------------------------------------------------------ F9: the hold radius is in dp

    /**
     * F9. The stillness radius was 15 RAW px: on a 1440 px phone (3.5 px per dp) 4.3 dp, half
     * the platform touch slop. A held finger that settled 20 px (5.7 dp) away got no popover and
     * typed the plain letter. It is 8 dp now.
     */
    @Test
    fun f9_holdWithA20pxDriftOnA1440Phone_opensThePopover() {
        keyW = 144f; rowH = 3120f * 0.27f / 3.95f; screenShort = 1440f; density = 3.5f
        use(snap())
        val e = centre('e')
        play(thenRest(path(listOf(e, e.offset(16f, 12f)), 100), 700))
        assertTrue("a 700 ms hold that drifted 20 px (5.7 dp) must open the subkey popover", view.popoverShown)
    }

    /** F9. A drift past 8 dp (40 px = 11 dp on that phone) is a gesture, not a hold. */
    @Test
    fun f9_driftPastTheRadius_isNotAHold() {
        keyW = 144f; rowH = 3120f * 0.27f / 3.95f; screenShort = 1440f; density = 3.5f
        use(snap())
        val e = centre('e')
        play(thenRest(path(listOf(e, e.offset(32f, 24f)), 120), 700))
        assertTrue("a hold 40 px from its touch-down point opens no popover", !view.popoverShown)
    }

    // ------------------------------------------------------------------ F8: thresholds fixed for the gesture in flight

    /** Plays [samples] as [play] does, running [midSwipe] after the third sample. */
    private fun playWithMidSwipeChange(samples: List<Sample>, midSwipe: () -> Unit): Outcome {
        val startKey = keyAt(samples.first().x, samples.first().y)!!
        view.clear()
        val base = clockMs + 10_000L
        clockMs = base
        pointers.onTouchDown(samples.first().x, samples.first().y, 0, startKey)
        for ((i, s) in samples.drop(1).withIndex()) {
            clockMs = base + s.t
            pointers.onTouchMove(s.x, s.y, 0)
            if (i == 2) midSwipe()
        }
        clockMs = base + samples.last().t
        ageDownTime(0, samples.last().t)
        pointers.onTouchUp(0, samples.last().x, samples.last().y)
        return outcome(startKey)
    }

    /**
     * F8. The recognizer read `swipe_min_distance` (and its five sibling thresholds) from the
     * LIVE config on every sample: a write of 300 px (278 % of this 108 px key since F3) that
     * landed after the third sample of a "we" started under 72 px made it a tap of `w`.
     */
    @Test
    fun f8_recognizerThresholds_areFixedForTheGestureInFlight() {
        val o = playWithMidSwipeChange(path(listOf(centre('w'), centre('e')), 150)) { config.swipe_min_distance_percent = 278 }
        assertWord("\"we\" started under swipe_min_distance 72; a write of 300 landed mid-swipe", o)
    }

    /** F8. The same with a new snapshot published mid-swipe; the NEXT gesture uses it. */
    @Test
    fun f8_aSnapshotPublishedMidSwipe_appliesFromTheNextGesture() {
        val o = playWithMidSwipeChange(path(listOf(centre('w'), centre('e')), 150)) { use(snap(minSwipePercent = 278)) }
        assertWord("\"we\" started under 72 px; 300 px (278 %) published mid-swipe", o)
        assertEquals("the next \"we\" runs under 300 px", Outcome.Tap("w"), play(path(listOf(centre('w'), centre('e')), 150)))
    }

    // ------------------------------------------------------------------ F3: the word-candidacy path scales with the key

    /**
     * F3. `swipe_min_distance` was 72 raw px. On 72 px keys (a 720 px phone, or a keyboard at two
     * thirds width) a neighbour hop is exactly 72 px of path, which is not MORE than 72: never a
     * word candidate, so "as" typed `a`. It is 67 % of the key width now.
     */
    @Test
    fun f3_smallKeys_neighbourHopIsAWord() {
        keyW = 72f; rowH = 1280f * 0.27f / 3.95f; screenShort = 720f
        use(snap())
        assertWord("\"as\" on 72 px keys", play(path(listOf(centre('a'), centre('s')), 150)))
    }

    /** F3. A 62 px "we" tilted 5 degrees up on 72 px keys reached `w`'s north-east `2` without candidacy. */
    @Test
    fun f3_smallKeys_shortTiltedNeighbourHopIsAWord() {
        keyW = 72f; rowH = 1280f * 0.27f / 3.95f; screenShort = 720f
        use(snap())
        val start = centre('w').offset(10f, 0f)
        assertWord("\"we\" (62 px, tilted 5 degrees up) on 72 px keys", play(path(listOf(start, start.offset(62f, -5.4f)), 150)))
    }

    /**
     * F3, the other direction. On a 1440 px phone (144 px keys) 72 px was half a key: a sloppy
     * tap that slid 80 px across the w/e boundary was a two-key "word". (`w` has no subkey east,
     * south-east or north-east-by-east, so the slide, past the short-swipe minimum, types `w`.)
     */
    @Test
    fun f3_largeKeys_halfKeySlideIsATap() {
        keyW = 144f; rowH = 3120f * 0.27f / 3.95f; screenShort = 1440f; density = 3.5f
        use(snap())
        val start = centre('w').offset(40f, 0f)
        assertEquals(Outcome.Tap("w"), play(path(listOf(start, start.offset(80f, 0f)), 90)))
    }

    // ------------------------------------------------------------------ F13: MotionEvent history

    /**
     * Plays [samples] the way a stalled main thread delivers them: the touch-down, then ONE move
     * event whose history holds every sample but the last ([Pointers.onTouchMoveHistorical], each
     * with its own time on the path clock), then that event's current sample, then the lift. All
     * of it is handled at the same instant, as `Keyboard2View.onTouch` handles a batched event.
     */
    private fun playBatched(samples: List<Sample>): Outcome {
        val first = samples.first()
        val startKey = keyAt(first.x, first.y)!!
        view.clear(); timers.clear()
        val base = clockMs + 10_000L
        clockMs = base
        pointers.onTouchDown(first.x, first.y, 0, startKey)
        val last = samples.last()
        clockMs = base + last.t // the batch is handled when the last sample arrives
        for (s in samples.drop(1).dropLast(1)) {
            view.pathTimeMs = base + s.t
            pointers.onTouchMoveHistorical(s.x, s.y, 0)
        }
        view.pathTimeMs = null
        pointers.onTouchMove(last.x, last.y, 0)
        ageDownTime(0, last.t)
        pointers.onTouchUp(0, last.x, last.y)
        return outcome(startKey)
    }

    /**
     * F13. `MotionEvent` history was not read: after a main-thread stall the samples arrived as
     * the history of one event and were dropped, so "the" drawn through `h` reached the decoder
     * as a straight t-to-e stroke. With the history the batched gesture registers the same
     * keys as the same samples delivered one event each, `h` among them.
     */
    @Test
    fun f13_aBatchedMoveEvent_feedsEveryHistoricalSampleToThePath() {
        val samples = path(listOf(centre('t'), centre('h'), centre('e')), 320)
        val oneByOne = play(samples)
        val batched = playBatched(samples)
        assertTrue("one event per sample is a word through h: $oneByOne",
            oneByOne is Outcome.Word && 'h' in oneByOne.keys)
        assertEquals(oneByOne, batched)
    }

    /** F13. History counts toward a hold: a finger that travelled in a batch and came back is not still. */
    @Test
    fun f13_historicalSamples_countTowardTheHoldRadius() {
        val e = centre('e')
        view.clear(); timers.clear()
        val base = clockMs + 10_000L
        clockMs = base
        pointers.onTouchDown(e.first, e.second, 0, keyAt(e.first, e.second)!!)
        clockMs = base + 50
        view.pathTimeMs = base + 30
        pointers.onTouchMoveHistorical(e.first + 60f, e.second, 0)
        view.pathTimeMs = null
        pointers.onTouchMove(e.first, e.second, 0)
        clockMs = base + 700
        fireDueTimers()
        assertTrue("a hold whose batched history moved 60 px opens no popover", !view.popoverShown)
    }

    // ------------------------------------------------------------------ change audit 2026-12-18 (reproductions, red by design)

    /**
     * Change audit 2026-12-18, finding 1 (docs/audit/2026-12-18-develop-change-audit.md). RED: a
     * reproduction, not a regression pin. The F7 stillness test in `handleLongPress` runs on EVERY
     * fire of the long-press timer, and key repeat re-enters `handleLongPress` for each repeat. So
     * a repeat that is already running stops for good the first time the finger has ever been
     * more than 8 dp from its touch-down point, where before the fix a started repeat ran until
     * the release. Key repeat for all keys, popover off: `t` held still for 800 ms (repeating
     * since 600 ms), then the finger rolls 40 px (15 dp) and keeps holding until 1500 ms.
     */
    @Test
    fun audit1218_aRepeatAlreadyRunning_survivesAFingerThatDriftsPastTheHoldRadius() {
        use(snap(repeatBackspaceOnly = false, popover = false))
        val t = centre('t')
        val still = thenRest(listOf(Sample(t.first, t.second, 0L)), 1500)
        play(still)
        val stillRepeats = view.holds.size
        val drifted = still.map { s ->
            when {
                s.t <= 800 -> s
                s.t >= 900 -> Sample(s.x + 40f, s.y, s.t)
                else -> Sample(s.x + 40f * (s.t - 800) / 100f, s.y, s.t)
            }
        }
        play(drifted)
        val driftedRepeats = view.holds.size
        assertTrue("the still hold repeats for 900 ms: $stillRepeats", stillRepeats >= 20)
        assertTrue(
            "a repeat running since 600 ms stopped when the finger rolled 40 px at 800-900 ms: " +
                "$driftedRepeats repeats against $stillRepeats for the still hold",
            driftedRepeats >= stillRepeats - 2,
        )
    }

    /** [still] resting until 800 ms, then moved by ([dx], [dy]) over 100 ms and held there. */
    private fun holdThenDrift(from: Pair<Float, Float>, dx: Float, dy: Float, untilMs: Long): List<Sample> =
        thenRest(listOf(Sample(from.first, from.second, 0L)), untilMs).map { s ->
            val f = ((s.t - 800) / 100f).coerceIn(0f, 1f)
            Sample(s.x + dx * f, s.y + dy * f, s.t)
        }

    /**
     * Audit 2026-12-24 M-1: a held Backspace that had been deleting, with the thumb rolled toward
     * the corner by the time it lifted, was read as a short swipe and deleted a whole word more.
     */
    @Test
    fun releaseAfterKeyRepeatIgnoresShortSwipeAndTypesNothingNew() {
        use(snap())
        val bs = centreOf("backspace")
        val outcome = play(holdThenDrift(bs, -90f, -90f, 1_200))
        assertTrue("Backspace repeated: ${view.holds.size}", view.holds.size >= 5)
        assertTrue("every repeat is Backspace: ${view.holds}", view.holds.all { it == kv("backspace") })
        assertEquals("the release is Backspace's own key-up", Outcome.Tap(describe(kv("backspace"))), outcome)
        assertEquals("and nothing else was pressed: ${view.downs}", listOf<KeyValue?>(kv("backspace")), view.downs)
    }

    /** M-1, letters (repeat for all keys): the slide that ends a repeat is no word or short swipe. */
    @Test
    fun aRepeatingLetterSlidOverItsNeighboursTypesNoWord() {
        use(snap(repeatBackspaceOnly = false, popover = false))
        val t = centre('t')
        val outcome = play(holdThenDrift(t, 3f * keyW, 0f, 1_200))
        assertTrue("`t` repeated: ${view.holds.size}", view.holds.size >= 5)
        assertEquals("a repeat is not the start of a word", Outcome.Tap("t"), outcome)
        assertNull("no word was decoded", view.word)
    }

    /** M-1 guard: a still held Backspace is untouched, its key-up included. */
    @Test
    fun aStillHeldBackspaceRepeatsAndReleasesAsBefore() {
        use(snap())
        val bs = centreOf("backspace")
        assertEquals(Outcome.Tap(describe(kv("backspace"))), play(thenRest(listOf(Sample(bs.first, bs.second, 0L)), 1_200)))
        assertEquals("one key-down, one key-up", 1 to 1, view.downs.size to view.ups.size)
        assertTrue(view.holds.size >= 5)
    }

    /**
     * Change audit 2026-12-18, finding 6. Keyboard2View used to stamp a HISTORICAL sample on the
     * path clock as "handling time minus the sample's age" and the event's current sample with
     * the handling time itself: when one event was handled late (here 24 ms) and the next one
     * promptly, the next event's history landed BEFORE the previous current sample and `addPoint`
     * dropped it as a backward timestamp. Every sample, and the swipe's start, is now mapped by
     * its own event time (here offset 0), so the order of the samples is the order on the path.
     */
    @Test
    fun audit1218_historyOfTheEventAfterALateOne_isKeptOnThePath() {
        val t = centre('t')
        view.clear(); timers.clear()
        val base = clockMs + 10_000L
        // The down, sampled at base, handled 5 ms late.
        clockMs = base + 5
        view.pathTimeMs = base
        pointers.onTouchDown(t.first, t.second, 0, keyAt(t.first, t.second)!!)
        // Event 1: sampled at base+16, handled 24 ms late.
        clockMs = base + 40
        view.pathTimeMs = base + 16
        pointers.onTouchMove(t.first + 20f, t.second, 0)
        // Event 2: sampled at base+32, handled at base+41, with a history sample from base+24.
        clockMs = base + 41
        view.pathTimeMs = base + 24
        pointers.onTouchMoveHistorical(t.first + 40f, t.second, 0)
        view.pathTimeMs = base + 32
        pointers.onTouchMove(t.first + 60f, t.second, 0)
        view.pathTimeMs = null
        val trace = recognizer.ctcTrace()!!
        val xs = trace.points.map { it.x - t.first }
        assertEquals("down, event 1, event 2's history, event 2: $xs", 4, xs.size)
        assertEquals("every sample at its own time", listOf(base, base + 16, base + 24, base + 32), trace.timestamps)
    }

    // ------------------------------------------------------------------ the view, as Keyboard2View behaves

    private inner class ViewModel : Pointers.IPointerEventHandler {
        val downs = mutableListOf<KeyValue?>()
        val ups = mutableListOf<KeyValue?>()
        val holds = mutableListOf<KeyValue>()
        var word: String? = null
        var wordDropped = false
        var popoverShown = false

        fun clear() {
            ptrs.clear(); recognizer.reset()
            pointers.onTouchCancel()
            downs.clear(); ups.clear(); holds.clear(); word = null; wordDropped = false; popoverShown = false
        }

        override fun modifyKey(k: KeyValue?, mods: Pointers.Modifiers): KeyValue? = KeyModifier.modify(k, mods)
        override fun onPointerDown(k: KeyValue?, isSwipe: Boolean) { downs += k }
        override fun onPointerUp(k: KeyValue?, mods: Pointers.Modifiers) { ups += k }
        override fun onPointerFlagsChanged(hapticEvent: HapticEvent?) {}
        override fun onPointerHold(k: KeyValue, mods: Pointers.Modifiers) { holds += k }

        /**
         * The dispatched sample's time on the path clock, as Keyboard2View maps it (its own event
         * time + the wall-minus-uptime offset), else null: the recognizer reads its clock.
         */
        var pathTimeMs: Long? = null

        override fun touchPathTimeMs(): Long = pathTimeMs ?: -1L

        override fun onSwipeMove(x: Float, y: Float, recognizer: ImprovedSwipeGestureRecognizer) {
            recognizer.addPoint(x, y, keyAt(x, y), pathTimeMs = pathTimeMs)
        }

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

        override fun getKeyHypotenuse(key: KeyboardData.Key): Float {
            val row = rows.first { r -> r.keys.any { it === key } }
            val h = row.height * rowH
            val w = key.width * keyW
            return sqrt(w * w + h * h)
        }

        override fun getKeyWidth(key: KeyboardData.Key): Float = key.width * keyW
        override fun keyBounds(key: KeyboardData.Key): KeyboardGeometry.KeyBounds? = KeyboardGeometry.keyBounds(rows, params(), key)
        override fun onCustomShortSwipe(mapping: ShortSwipeMapping) {}

        /** Keyboard2View.subkeyPopoverMetrics: the key's cell and the view size. */
        override fun subkeyPopoverMetrics(key: KeyboardData.Key): SubkeyPopoverMetrics =
            SubkeyPopoverMetrics(key.width * keyW, rowH, 10f * keyW, 3.95f * rowH)

        override fun onSubkeyPopoverShow(state: SubkeyPopoverState) { popoverShown = true }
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

    /** A [Message] with only `what` set; android.jar's constructor is a stub, so allocate raw. */
    private fun message(what: Int): Message =
        allocate(Message::class.java).also { m -> Message::class.java.getField("what").setInt(m, what) }
}
