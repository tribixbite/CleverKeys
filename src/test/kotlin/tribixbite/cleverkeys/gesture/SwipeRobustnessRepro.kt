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
 * Reproductions for docs/audit/2026-12-10-swipe-robustness-and-settings-audit.md: gestures that
 * land in the wrong class (a word typed as a tap or a subkey, a tap typed as a word, a hold
 * that repeats under a moving finger) under NON-DEFAULT settings, other shipped layouts and
 * other key sizes, after the 2026-12-10 short-swipe fixes.
 *
 * **Opt-in, red by design.** Each test asserts the behaviour a user would expect; the ones the
 * audit lists as defects FAIL on the audited tree and their failure message is the evidence
 * (the audit's section 3 lists which are red). The name avoids `*Test` and the class is in
 * `TestRunnerListDriftTest.optInTools`, so no runner list and no CI job runs it:
 *
 * ```
 * GRADLE_GUARD_XMX=1536m GRADLE_GUARD_METASPACE=384m scripts/gradle-guard.sh runMockTests \
 *   -PtestClass=SwipeRobustnessRepro
 * ```
 *
 * Whoever fixes a finding moves its case, turned green, into `ShortWordSubkeyRouteTest` (or the
 * guard the audit names for it).
 *
 * The harness is `ShortWordSubkeyRouteTest`'s, with the settings snapshot, the key size, the
 * layout and the long-press timer made configurable. Real: [Pointers] touch-down/move/up and
 * its long-press handling, the [ImprovedSwipeGestureRecognizer], the [GestureClassifier],
 * [ConfigSnapshot], [KeyModifier.modify], [KeyboardGeometry.keyAt]. Modelled: `Keyboard2View`
 * (the [ViewModel] handler) and the layouts, hand-built from `src/main/layouts`.
 */
class SwipeRobustnessRepro {

    // ------------------------------------------------------------------ geometry and layout

    /** Key width in px; 108 = a 1080 px wide phone, ten keys across. */
    private var keyW = 108f
    /** Row height in px; 160 = 2340 px tall at the default 27 % keyboard height. */
    private var rowH = 2340f * 0.27f / 3.95f
    /** The screen's short side in px: `Config.refresh` scales `swipe_dist_px` by it, not by the key. */
    private var screenShort = 1080f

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
    ): ConfigSnapshot = testConfigSnapshot(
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
        config.swipe_min_distance = Defaults.SWIPE_MIN_DISTANCE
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

    private fun assertWord(what: String, outcome: Outcome) =
        assertTrue("$what must be a word swipe, was $outcome", outcome is Outcome.Word)

    // ------------------------------------------------------------------ controls (green)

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

    // ------------------------------------------------------------------ F1: short gestures off

    /**
     * F1. With "Enable Short Gestures" OFF (swipe typing on), a short word that stays inside the
     * short/long boundary has no route left: the short-swipe branch that holds the word
     * fallback is skipped, and only a path that doubles back on itself (displacement under half
     * the path) is rescued. "we", "see" and "pool" type their first letter.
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
     * F1, at the top of the Max Distance slider (200 %): the slider is HIDDEN while short
     * gestures are off (GestureTuningSection), yet it still sets how far a swipe must go before
     * it can be a word. "it" (three keys apart, 324 px) is inside the 386 px boundary.
     */
    @Test
    fun f1_shortGesturesOff_hiddenMaxDistanceStillGatesWords() {
        use(snap(shortGestures = false, maxPercent = 200))
        assertWord("\"it\" with short gestures off and the hidden max distance at 200 %", play(path(listOf(centre('i'), centre('t')), 200)))
    }

    // ------------------------------------------------------------------ F2: cardinal subkeys on a shipped layout

    /**
     * F2. On the SwiftKey-style layout every letter has a NORTH subkey. Two letters one row
     * apart are 18.6 degrees off vertical, inside the North sector, and a two-letter stroke is
     * straight, so the shape test does not see a word: "see" types `#`, "de" types `&`.
     */
    @Test
    fun f2_swiftKeyStyleLayout_seeIsAWord() {
        rows = swiftKeyStyleRows()
        val results = linkedMapOf(
            "see" to play(path(listOf(centre('s'), centre('e')), 180)),
            "de" to play(path(listOf(centre('d'), centre('e')), 180)),
            "aw" to play(path(listOf(centre('a'), centre('w')), 180)),
            "lo" to play(path(listOf(centre('l'), centre('o')), 180)),
        )
        val lost = results.filterValues { it !is Outcome.Word }
        assertTrue("SwiftKey-style layout: word swipes not typed as words: $lost", lost.isEmpty())
    }

    /** F2 control: a deliberate straight-up flick on the same layout still types the subkey. */
    @Test
    fun f2_control_swiftKeyStyleLayout_northFlickTypesTheSubkey() {
        rows = swiftKeyStyleRows()
        assertEquals(Outcome.Subkey("#"), play(flick(centre('s'), -90.0, 70f, 80)))
    }

    // ------------------------------------------------------------------ F3: swipe_min_distance is raw px

    /**
     * F3. `swipe_min_distance` is 72 raw px whatever the key size. On keys 72 px wide (a 720 px
     * phone, or one-handed mode at two thirds width) a hop between two neighbouring letters is
     * exactly 72 px of path, which is not MORE than 72: never a word candidate. "as" types `a`.
     */
    @Test
    fun f3_smallKeys_neighbourHopIsAWord() {
        keyW = 72f; rowH = 1280f * 0.27f / 3.95f; screenShort = 720f
        use(snap())
        assertWord("\"as\" on 72 px keys", play(path(listOf(centre('a'), centre('s')), 150)))
    }

    /**
     * F3. A hop that starts 10 px right of `w`'s centre and ends on `e`'s centre, tilted 5
     * degrees upward (62 px of path): without candidacy the +/-1-bin direction fuzz applies,
     * and "we" reaches `w`'s north-east `2`.
     */
    @Test
    fun f3_smallKeys_shortTiltedNeighbourHopIsAWord() {
        keyW = 72f; rowH = 1280f * 0.27f / 3.95f; screenShort = 720f
        use(snap())
        val start = centre('w').offset(10f, 0f)
        assertWord("\"we\" (62 px, tilted 5 degrees up) on 72 px keys", play(path(listOf(start, start.offset(62f, -5.4f)), 150)))
    }

    /**
     * F3, the other direction. On a 1440 px phone (keys 144 px) 72 px is half a key: a sloppy tap
     * that slides 80 px across the q/w boundary is a "word" with two keys, and the empty East
     * sector sends it to the decoder. On a 1080 px phone the same proportion of a key (60 px)
     * is a tap.
     */
    @Test
    fun f3_largeKeys_halfKeySlideIsATap() {
        keyW = 144f; rowH = 3120f * 0.27f / 3.95f; screenShort = 1440f
        use(snap())
        val start = centre('q').offset(40f, 0f)
        assertEquals(Outcome.Tap("q"), play(path(listOf(start, start.offset(80f, 0f)), 90)))
    }

    // ------------------------------------------------------------------ F4: tap duration and return-trip words

    /**
     * F4. A return-trip word ("pop": out to `o` and back) is rescued only when the gesture
     * lasted longer than `tap_duration_threshold`. At the slider's top (500 ms) a 300 ms "pop"
     * types `p`; at the default (150 ms) the same gesture is a word (control above).
     */
    @Test
    fun f4_tapDuration500_returnTripWordIsAWord() {
        use(snap(tapMs = 500))
        assertWord("\"pop\" in 300 ms with tap duration 500 ms", play(path(listOf(centre('p'), centre('o'), centre('p')), 300)))
    }

    /** F4. At the default threshold a quick "pop" (140 ms) types `p`: the rescue's duration floor. */
    @Test
    fun f4_defaultTapDuration_quickReturnTripWordIsAWord() {
        assertWord("\"pop\" in 140 ms", play(path(listOf(centre('p'), centre('o'), centre('p')), 140)))
    }

    // ------------------------------------------------------------------ F5: the min-distance slider is capped

    /**
     * F5. "Min Distance" (10 to 60 % of the key diagonal) is capped by `swipe_dist_px x 0.8`
     * (79 px at the default swipe distance on a 1080 px phone). On a letter key (diagonal
     * 193 px) every slider position above 41 % gives the same 79 px.
     */
    @Test
    fun f5_minDistanceSlider_changesTheThresholdOverItsWholeRange() {
        val diagonal = sqrt(keyW * keyW + rowH * rowH)
        val at41 = snap(minPercent = 41).shortGestureMinDistancePx(diagonal)
        val at60 = snap(minPercent = 60).shortGestureMinDistancePx(diagonal)
        assertTrue("min distance 60 % ($at60 px) must be above 41 % ($at41 px) on a letter key", at60 > at41 + 1f)
    }

    /**
     * F5. The same cap runs the other way: "Swipe Distance Threshold" at its minimum (5) puts
     * the cap at 17 px, so the short-swipe minimum on EVERY key is 17 px whatever Min Distance
     * says (28 % = 54 px). A tap that slides 20 px toward the top right of `t` types `5`.
     */
    @Test
    fun f5_swipeDist5_aTapThatSlides20pxIsATap() {
        use(snap(swipeDist = 5f))
        assertEquals(Outcome.Tap("t"), play(flick(centre('t'), -45.0, 20f, 60)))
    }

    // ------------------------------------------------------------------ F6: max distance on non-letter keys

    /**
     * F6. Max Distance is described as the short/long boundary for WORDS. It also caps short
     * swipes on keys that can never start a word: with the slider at 50 % a 150 px north-west
     * flick on Backspace (delete last word) is past the 114 px cap and types a plain Backspace.
     */
    @Test
    fun f6_maxDistance50_backspaceDeleteWordFlick() {
        use(snap(maxPercent = 50))
        val o = play(flick(centreOf("backspace"), 225.0, 150f, 110))
        assertEquals(Outcome.Subkey(describe(kv("delete_last_word"))), o)
    }

    /** F6 control: at the default 141 % the same flick deletes the last word. */
    @Test
    fun f6_control_defaultMaxDistance_backspaceDeleteWordFlick() {
        val o = play(flick(centreOf("backspace"), 225.0, 150f, 110))
        assertEquals(Outcome.Subkey(describe(kv("delete_last_word"))), o)
    }

    // ------------------------------------------------------------------ F7: the long-press timer under a moving finger

    /**
     * F7a. Swipe typing OFF, short gestures on, key repeat for all keys (repeat-backspace-only
     * off): a slow corner flick (110 px over 700 ms) is still under way when the long-press
     * timer fires at 600 ms. The letter key was not deferred, so nothing checks that the finger
     * has moved: the starting letter repeats while the finger travels to the corner.
     */
    @Test
    fun f7a_swipeTypingOff_slowFlickDoesNotRepeatTheLetter() {
        use(snap(swipeTyping = false, repeatBackspaceOnly = false, popover = false))
        val o = play(flick(centre('t'), 225.0, 110f, 700))
        assertEquals("the flick itself", Outcome.Subkey("%"), o)
        assertTrue("key repeat fired during a moving short swipe: ${view.holds}", view.holds.isEmpty())
    }

    /**
     * F7b. Defaults (subkey popover on). A slow return-trip word whose finger is back on its
     * starting point when the long-press timer fires: "pop" drawn in 560 ms, the finger resting
     * on `p` until 640 ms. The hold test measures the distance from the touch-down point only,
     * so the popover opens over a completed word path and the word is lost.
     */
    @Test
    fun f7b_slowReturnTripWord_restingOnItsStartAtTheLongPressTimeout_isAWord() {
        val samples = thenRest(path(listOf(centre('p'), centre('o'), centre('p')), 560), 640)
        val o = play(samples)
        assertWord("\"pop\" in 560 ms, lifted at 640 ms (popover shown: ${view.popoverShown})", o)
    }

    /**
     * F7c. Key repeat for all keys, popover off: the same gesture types `p` from the hold and
     * then the word, two commits from one gesture.
     */
    @Test
    fun f7c_slowReturnTripWord_withKeyRepeatForAllKeys_commitsOnce() {
        use(snap(repeatBackspaceOnly = false, popover = false))
        val samples = thenRest(path(listOf(centre('p'), centre('o'), centre('p')), 560), 640)
        val o = play(samples)
        assertWord("\"pop\"", o)
        assertTrue("the hold typed ${view.downs} / repeated ${view.holds} before the word", view.downs.isEmpty() && view.holds.isEmpty())
    }

    // ------------------------------------------------------------------ F9: the hold stillness radius is 15 raw px

    /**
     * F9. A hold opens the subkey popover (or repeats the key) only if the finger is within
     * `HOLD_STILLNESS_PX` = 15 RAW px of the touch-down point when the timer fires, and the
     * timer is not started again. On a 1440 px phone (3.5 px per dp) 15 px is 4.3 dp, about half
     * the platform touch slop (8 dp): a held finger that settled 20 px away gets no popover, no
     * repeat, and the release types the plain letter.
     */
    @Test
    fun f9_holdWithA20pxDriftOnA1440Phone_opensThePopover() {
        keyW = 144f; rowH = 3120f * 0.27f / 3.95f; screenShort = 1440f
        use(snap())
        val e = centre('e')
        play(thenRest(path(listOf(e, e.offset(16f, 12f)), 100), 700))
        assertTrue("a 700 ms hold that drifted 20 px (5.7 dp) must open the subkey popover", view.popoverShown)
    }

    /** F9 control: the same hold without drift opens the popover in this harness. */
    @Test
    fun f9_control_stillHold_opensThePopover() {
        keyW = 144f; rowH = 3120f * 0.27f / 3.95f; screenShort = 1440f
        use(snap())
        val e = centre('e')
        play(thenRest(listOf(Sample(e.first, e.second, 0L)), 700))
        assertTrue("a still 700 ms hold opens the subkey popover", view.popoverShown)
    }

    // ------------------------------------------------------------------ F8: recognizer thresholds are read live

    /**
     * F8. The recognizer reads `swipe_min_distance` (and its four sibling thresholds) from the
     * LIVE config on every sample, not from the snapshot the pointer captured at touch-down
     * (ARC-072's rule for every other gesture threshold). A settings write that lands
     * mid-swipe changes the candidacy of the swipe in flight.
     */
    @Test
    fun f8_recognizerThresholds_areFixedForTheGestureInFlight() {
        val samples = path(listOf(centre('w'), centre('e')), 150)
        val startKey = keyAt(samples.first().x, samples.first().y)!!
        view.clear()
        val base = clockMs + 10_000L
        clockMs = base
        pointers.onTouchDown(samples.first().x, samples.first().y, 0, startKey)
        for ((i, s) in samples.drop(1).withIndex()) {
            clockMs = base + s.t
            pointers.onTouchMove(s.x, s.y, 0)
            // A settings write lands after the third sample (17 px into the swipe, before the
            // path has reached the 72 px this gesture started under).
            if (i == 2) config.swipe_min_distance = 300f
        }
        clockMs = base + samples.last().t
        ageDownTime(0, samples.last().t)
        pointers.onTouchUp(0, samples.last().x, samples.last().y)
        assertWord("\"we\" started under swipe_min_distance 72; a write of 300 landed mid-swipe", outcome(startKey))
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

        override fun onSwipeMove(x: Float, y: Float, recognizer: ImprovedSwipeGestureRecognizer) {
            recognizer.addPoint(x, y, keyAt(x, y))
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
