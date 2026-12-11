package tribixbite.cleverkeys

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.customization.SwipeDirection

/**
 * Instrumented routing tests for [Pointers] — the short-swipe (subkey) vs
 * long-swipe (word) decision. Drives onTouchDown/Move/Up through a fake
 * [Pointers.IPointerEventHandler] with a controlled 3-key test layout and asserts
 * which output path fired (subkey output via onPointerUp vs word via onSwipeEnd).
 *
 * Test layout (single row, key 120w x 160h, diagonal = 200px):
 *   'a' x[0,120)  — has an EAST subkey "1" (keys[6])
 *   'b' x[120,240) — no subkeys
 *   'c' x[240,360) — no subkeys
 * With short_gesture_max_distance = 141%, the short/long boundary is
 * 200 * 1.41 = 282px of displacement-from-touch-down.
 *
 * Covers:
 *  - T1 overshoot toward an ASSIGNED subkey, displacement < boundary -> subkey (Commit 1 gate)
 *  - T2 compact word toward an EMPTY direction, displacement < boundary -> word (Commit 2 fallback)
 *  - T3 clearly-long swipe, displacement > boundary -> word (harness/control + Commit 1 no-regression)
 *  - T4 sub-boundary flick toward empty direction that is NOT a word candidate -> no word (Commit 2 guard)
 */
@RunWith(AndroidJUnit4::class)
class PointersGestureRoutingTest {

    private lateinit var context: Context
    private lateinit var config: Config
    private lateinit var handler: FakeHandler
    private lateinit var pointers: Pointers

    // --- test layout -------------------------------------------------------
    // keyB mirrors a real top-row key (e.g. 'w' with ne=2, nw=@): corners populated,
    // straight directions empty. This is what exposes the ±1-fuzz vs word-candidate
    // conflict that a corner-free layout cannot reproduce.
    private val keyA = letterKey('a', eastSubkey = "1")
    private val keyB = letterKey('b', neSubkey = "2", nwSubkey = "(")
    private val keyC = letterKey('c')

    private fun letterKey(
        c: Char,
        eastSubkey: String? = null,
        neSubkey: String? = null,
        nwSubkey: String? = null
    ): KeyboardData.Key {
        var k = KeyboardData.Key.EMPTY.withKeyValue(0, KeyValue.makeCharKey(c))
        if (eastSubkey != null) k = k.withKeyValue(6, KeyValue.makeStringKey(eastSubkey)) // index 6 = E
        if (neSubkey != null) k = k.withKeyValue(2, KeyValue.makeStringKey(neSubkey))     // index 2 = NE
        if (nwSubkey != null) k = k.withKeyValue(1, KeyValue.makeStringKey(nwSubkey))     // index 1 = NW
        return k
    }

    /** Geometric key lookup mirroring the real view's getKeyAtPosition. */
    private fun keyAt(x: Float, y: Float): KeyboardData.Key? = when {
        y < 0f || y >= 160f -> null
        x >= 0f && x < 120f -> keyA
        x >= 120f && x < 240f -> keyB
        x >= 240f && x < 360f -> keyC
        else -> null
    }

    /** Records which output path each gesture took; feeds keys to the recognizer on move. */
    private inner class FakeHandler : Pointers.IPointerEventHandler {
        val downValues = mutableListOf<KeyValue?>()
        val upValues = mutableListOf<KeyValue?>()
        var swipeEndCount = 0
        var customCount = 0

        override fun modifyKey(k: KeyValue?, mods: Pointers.Modifiers): KeyValue? = k
        override fun onPointerDown(k: KeyValue?, isSwipe: Boolean) { downValues.add(k) }
        override fun onPointerUp(k: KeyValue?, mods: Pointers.Modifiers) { upValues.add(k) }
        override fun onPointerFlagsChanged(hapticEvent: HapticEvent?) {}
        override fun onPointerHold(k: KeyValue, mods: Pointers.Modifiers) {}
        override fun onSwipeMove(x: Float, y: Float, recognizer: ImprovedSwipeGestureRecognizer) {
            recognizer.addPoint(x, y, keyAt(x, y))
        }
        override fun onSwipeEnd(recognizer: ImprovedSwipeGestureRecognizer) { swipeEndCount++ }
        override fun isShiftLocked(): Boolean = false
        override fun isPointWithinKey(x: Float, y: Float, key: KeyboardData.Key): Boolean = keyAt(x, y) == key
        override fun isPointWithinKeyWithTolerance(x: Float, y: Float, key: KeyboardData.Key, tolerance: Float): Boolean =
            keyAt(x, y) == key
        override fun getKeyHypotenuse(key: KeyboardData.Key): Float = 200f
        override fun getKeyWidth(key: KeyboardData.Key): Float = 120f
        override fun onCustomShortSwipe(mapping: ShortSwipeMapping) { customCount++ }
    }

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
        config = Config.globalConfig()
        // Deterministic thresholds regardless of device metrics.
        //
        // ARC-072: these must go through edit{}, not raw field writes. Pointers captures
        // Config.snapshot at pointer-down and every threshold below is mirrored into that
        // read-model, so a raw write would leave the snapshot holding the DEVICE defaults
        // and this test would measure the wrong configuration. edit{} re-publishes.
        config.edit {
            short_gestures_enabled = true
            swipe_typing_enabled = true
            short_gesture_min_distance = PercentOfKey(28)
            short_gesture_max_distance = PercentOfKey(141)
            // 60 % of these 120 px keys = 72 px, the path the cases below were written against
            // (a share of the key width since the robustness audit's F3).
            swipe_min_distance_percent = 60
            swipe_min_key_distance = 15f
            swipe_noise_threshold = 1.26f
            swipe_min_dwell_time = 7L
            swipe_high_velocity_threshold = 1000f
            swipe_smoothing_window = 1
            tap_duration_threshold = 150L
            keyrepeat_enabled = false
            swipe_dist_px = 100f // -> short-gesture minDistance = min(56, 80) = 56px (percentage wins)
        }

        handler = FakeHandler()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            pointers = Pointers(handler, config, context)
        }
    }

    /** Drive a full gesture on the main thread, sleeping between samples so the
     *  recognizer's wall-clock timing (System.currentTimeMillis) advances. */
    private fun drive(downKey: KeyboardData.Key, downX: Float, downY: Float, moves: List<Pair<Float, Float>>) {
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.runOnMainSync { pointers.onTouchDown(downX, downY, 0, downKey) }
        for ((mx, my) in moves) {
            Thread.sleep(12)
            inst.runOnMainSync { pointers.onTouchMove(mx, my, 0) }
        }
        Thread.sleep(12)
        inst.runOnMainSync { pointers.onTouchUp(0) }
    }

    /** Straight horizontal samples (inclusive of end), ~20px apart. */
    private fun hMoves(fromX: Float, toX: Float, y: Float): List<Pair<Float, Float>> {
        val out = mutableListOf<Pair<Float, Float>>()
        var x = fromX
        val step = if (toX >= fromX) 20f else -20f
        while ((step > 0 && x < toX) || (step < 0 && x > toX)) {
            x += step
            out.add(Pair(x, y))
        }
        if (out.isEmpty() || out.last().first != toX) out.add(Pair(toX, y))
        return out
    }

    /**
     * The custom b->E "@" mapping fired. A single-character TEXT mapping is typed through the
     * key pipeline (CommandRouting, 835de98b) exactly like a layout subkey — one up event for
     * "@" — and never reaches the raw-commit executor ([FakeHandler.onCustomShortSwipe]).
     */
    private fun customAtTyped(): Boolean =
        handler.customCount == 0 && handler.upValues.count { it?.getString() == "@" } == 1

    @After
    fun closePointers() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { pointers.close() }
    }

    /** #145: startup must load a persisted mapping even when word swiping is off. */
    @Test
    fun persistedCustomMappingLoadsOnColdStartWithWordSwipingDisabled() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val manager = ShortSwipeCustomizationManager.getInstance(context)
        inst.runOnMainSync { pointers.close() }
        runBlocking { manager.loadMappings() }
        val original = manager.getMapping("b", SwipeDirection.E)
        val singleton = ShortSwipeCustomizationManager::class.java.getDeclaredField("instance").apply {
            isAccessible = true
        }
        try {
            runBlocking { manager.setMapping(ShortSwipeMapping.textInput("b", SwipeDirection.E, "@", "@")) }
            // Keep the persisted file, but replace only the in-memory singleton to emulate
            // process startup. No explicit loadMappings() is allowed on this fresh instance.
            singleton.set(null, null)
            val fresh = ShortSwipeCustomizationManager.getInstance(context)
            assertNull(fresh.getMapping("b", SwipeDirection.E))
            config.edit { swipe_typing_enabled = false }
            inst.runOnMainSync { pointers = Pointers(handler, config, context) }
            val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
            while (fresh.getMapping("b", SwipeDirection.E) == null) {
                assertTrue("Pointers startup did not load the saved mapping", android.os.SystemClock.elapsedRealtime() < deadline)
                android.os.SystemClock.sleep(25)
            }
            drive(keyB, 180f, 80f, hMoves(180f, 310f, 80f))
            assertTrue("saved flick must dispatch with word swiping disabled", customAtTyped())
            assertEquals("word decoder must remain inactive", 0, handler.swipeEndCount)
        } finally {
            inst.runOnMainSync { pointers.close() }
            singleton.set(null, manager)
            runBlocking {
                if (original == null) manager.removeMapping("b", SwipeDirection.E) else manager.setMapping(original)
            }
        }
    }

    // =========================================================================

    /** T1: overshoot toward an assigned subkey (displacement 130 < 282) -> emit subkey "1", no word. */
    @Test
    fun overshoot_towardAssignedSubkey_emitsSubkey_notWord() {
        drive(keyA, 60f, 80f, hMoves(60f, 190f, 80f)) // 'a' east into 'b', ~130px
        assertEquals("must not commit a word swipe", 0, handler.swipeEndCount)
        assertTrue(
            "must emit the East subkey \"1\"",
            handler.upValues.any { it?.getString() == "1" }
        )
    }

    /** T2: compact word toward an empty direction (displacement 130 < 282) -> word fallback. */
    @Test
    fun compactWord_towardEmptyDirection_committsWord() {
        drive(keyB, 180f, 80f, hMoves(180f, 310f, 80f)) // 'b' east into 'c', ~130px, no 'b' subkey
        assertEquals("compact word toward an empty direction must commit a word", 1, handler.swipeEndCount)
        assertTrue("must not have emitted a subkey", handler.upValues.none { it?.getString() == "1" })
    }

    /** T3 (control): clearly-long swipe (displacement 290 > 282) -> word. Validates the harness wires word output. */
    @Test
    fun longSwipe_pastBoundary_committsWord() {
        drive(keyA, 60f, 80f, hMoves(60f, 350f, 80f)) // 'a' -> 'b' -> 'c', ~290px
        assertEquals("a clearly-long swipe must commit a word", 1, handler.swipeEndCount)
    }

    /** T4 (guard): sub-boundary flick toward an empty direction that is NOT a word candidate -> no word. */
    @Test
    fun shortFlick_emptyDirection_notWordCandidate_noWord() {
        // Vertical flick that stays within 'b' (one key) -> isSwipeTyping() never true.
        drive(keyB, 180f, 80f, listOf(180f to 65f, 180f to 50f, 180f to 35f, 180f to 20f, 180f to 10f))
        assertEquals("a non-word flick must never commit a word", 0, handler.swipeEndCount)
    }

    /** T5: a word swipe interrupted by a >MAX_POINT_INTERVAL_MS pause (a slow/deliberate
     *  swiper holding still mid-gesture) must still commit. Pre-fix, the resume point and all
     *  points after it were permanently dropped because _lastPointTime was never re-anchored,
     *  so the second key never registered and no word was produced. */
    @Test
    fun slowSwipe_withMidGesturePause_stillCommitsWord() {
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.runOnMainSync { pointers.onTouchDown(180f, 80f, 0, keyB) }
        Thread.sleep(12); inst.runOnMainSync { pointers.onTouchMove(200f, 80f, 0) } // still 'b'
        Thread.sleep(12); inst.runOnMainSync { pointers.onTouchMove(220f, 80f, 0) } // still 'b'
        Thread.sleep(600); inst.runOnMainSync { pointers.onTouchMove(245f, 80f, 0) } // >500ms pause, resume into 'c'
        Thread.sleep(12); inst.runOnMainSync { pointers.onTouchMove(270f, 80f, 0) }
        Thread.sleep(12); inst.runOnMainSync { pointers.onTouchMove(300f, 80f, 0) }
        Thread.sleep(12); inst.runOnMainSync { pointers.onTouchUp(0) }
        assertEquals("a word swipe interrupted by a >500ms pause must still commit", 1, handler.swipeEndCount)
    }

    /** T6 ("the" shape): a multi-segment word gesture whose max displacement stays under the
     *  boundary and whose END vector points W must commit a word, NOT the NW corner subkey
     *  reached via the +/-1 direction fuzz. Real-world case: swiping "the" on QWERTY ends
     *  with a pure-W vector from 't' (nw="%"), and the fuzz emitted "%" instead of the word. */
    @Test
    fun multiSegmentWord_endVectorW_emitsWord_notFuzzedNwSubkey() {
        // b -> right into c -> back left into a. Max displacement 130px < 282 boundary.
        // End vector (60-180, 0) = pure W (dir 12); keyB has no W subkey but nw="(".
        val moves = hMoves(180f, 310f, 80f) + hMoves(310f, 60f, 80f)
        drive(keyB, 180f, 80f, moves)
        assertEquals("multi-segment word must commit a word, not a fuzzed corner subkey", 1, handler.swipeEndCount)
        assertTrue("must not emit the NW subkey \"(\"", handler.upValues.none { it?.getString() == "(" })
    }

    /** T7 (tilted "we"): a 2-key word gesture with a slight (<22.5°) upward tilt computes
     *  direction 3 (upper-E); the exact E slot is empty but the +/-1 fuzz reaches ne="2".
     *  Word candidates must win over fuzz-only matches -> word, not "2". */
    @Test
    fun tiltedTwoKeyWord_emitsWord_notFuzzedNeSubkey() {
        // ~15° upward tilt: dx=130, dy=-35 -> atan2 zone dir 3. Ends inside keyC.
        val moves = listOf(200f to 74f, 220f to 69f, 240f to 63f, 260f to 58f, 285f to 51f, 310f to 45f)
        drive(keyB, 180f, 80f, moves)
        assertEquals("tilted 2-key word must commit a word, not the fuzzed NE subkey", 1, handler.swipeEndCount)
        assertTrue("must not emit the NE subkey \"2\"", handler.upValues.none { it?.getString() == "2" })
    }

    /** T9 (F5): with swipe typing DISABLED (short gestures still on), a long gesture must
     *  degrade to a tap of the starting key — never route into the word-swipe machinery.
     *  Pre-fix, a beyond-boundary gesture registering <2 keys classified as SWIPE and hit
     *  onSwipeEnd (a no-op without word candidacy) then returned early — the letter was lost. */
    @Test
    fun longGesture_swipeTypingDisabled_fallsBackToTap() {
        config.edit { swipe_typing_enabled = false }
        // Diagonal off the keyboard (y >= 160 -> no key): only keyA registers, but
        // displacement 432px crosses the 282px boundary -> classify() returns SWIPE.
        val moves = (1..12).map { i -> Pair(60f + i * 24f, 80f + i * 27f) }
        drive(keyA, 60f, 80f, moves)
        assertEquals("swipe machinery must not run with swipe typing disabled", 0, handler.swipeEndCount)
        assertTrue(
            "the starting key must be committed as a tap",
            handler.upValues.any { it?.getChar() == 'a' }
        )
    }

    /** T10 (F2, "pop"/"lol" shape): a deliberate word gesture that returns near its start
     *  ends with displacement below the short-swipe minimum and previously fell through to
     *  a first-letter tap. It must commit a word: candidacy (2 keys + path), duration above
     *  tap threshold, and end displacement far below the traced path prove the return trip. */
    @Test
    fun returnTripWord_endsNearStart_committsWord() {
        // b -> into c -> back to b. 15px steps (>= swipe_min_key_distance so keyC registers),
        // 25ms sampling (deliberate pace). Path ~145px, end displacement ~5px. Since the
        // robustness audit's F4 the rescue needs one key width (120 px here) of traced path, not
        // a duration: the gesture goes 15 px into keyC, as a real "pop" does (~2 key widths).
        // Stopping exactly on keyC's edge (path 115 px) is under that floor and stays a tap.
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.runOnMainSync { pointers.onTouchDown(180f, 80f, 0, keyB) }
        val samples = listOf(195f, 210f, 225f, 240f, 255f, 240f, 225f, 210f, 195f, 185f) // >= 240 = keyC
        for (x in samples) {
            Thread.sleep(25)
            inst.runOnMainSync { pointers.onTouchMove(x, 80f, 0) }
        }
        Thread.sleep(25)
        inst.runOnMainSync { pointers.onTouchUp(0) }
        assertEquals("return-trip word gesture must commit a word", 1, handler.swipeEndCount)
    }

    /** T10b (guard): a FAST graze through the neighbor and back (under the tap-duration
     *  threshold) must stay a tap of the starting key — not become a word. */
    @Test
    fun fastGrazeThroughNeighbor_staysTap() {
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.runOnMainSync { pointers.onTouchDown(180f, 80f, 0, keyB) }
        Thread.sleep(8); inst.runOnMainSync { pointers.onTouchMove(250f, 80f, 0) } // graze keyC
        Thread.sleep(8); inst.runOnMainSync { pointers.onTouchMove(185f, 80f, 0) } // back
        Thread.sleep(8); inst.runOnMainSync { pointers.onTouchUp(0) }
        assertEquals("a fast graze must not commit a word", 0, handler.swipeEndCount)
        assertTrue("the starting key must tap", handler.upValues.any { it?.getChar() == 'b' })
    }

    /** T11 (F6): a word gesture whose 2nd key registers on the FINAL sample must still be a
     *  word candidate. addPoint checks promotion BEFORE registering the sample's key, so a
     *  gesture ending exactly as it enters key 2 never promoted mid-move and previously fell
     *  to a tap even though the recognizer held 2 keys + sufficient path at touch-up. */
    @Test
    fun wordGesture_secondKeyOnFinalSample_committsWord() {
        // Zigzag inside keyB inflates path > swipe_min_distance (72 px) while staying one key;
        // the final 17.7px step crosses into keyC and registers it, then UP fires immediately.
        val moves = listOf(190f to 70f, 205f to 85f, 220f to 70f, 228f to 85f, 245f to 80f)
        drive(keyB, 180f, 80f, moves)
        assertEquals("2nd-key-on-final-sample word gesture must commit a word", 1, handler.swipeEndCount)
    }

    /** T12 (guard): a USER-DEFINED custom short-swipe mapping beats a STRAIGHT word candidate,
     *  but not a word-SHAPED one (audit docs/audit/2026-12-10-short-swipe-subkey-audit.md,
     *  section 11; maintainer 2026-12-10: "pool" typed a custom subkey in `p`'s south-west).
     *  - The flat-E stroke of T2 crosses into keyC (2 keys + path: a word candidate) but is a
     *    straight line toward the mapped direction: the mapping runs, no word.
     *  - A stroke that bows up through keyC and comes back down, released in the same East
     *    sector (bend about 0.58 of its chord), is a word: no mapping. */
    @Test
    fun customMapping_beatsAStraightWordCandidate_notAWordShapedOne() {
        val manager = ShortSwipeCustomizationManager.getInstance(context)
        runBlocking { manager.setMapping(ShortSwipeMapping.textInput("b", SwipeDirection.E, "@", "@")) }
        try {
            // Same flat-E gesture as T2 (which commits a word WITHOUT a mapping).
            drive(keyB, 180f, 80f, hMoves(180f, 310f, 80f))
            assertTrue("custom mapping must execute for a straight stroke", customAtTyped())
            assertEquals("custom mapping must pre-empt a straight word candidate", 0, handler.swipeEndCount)

            handler.upValues.clear()
            // Release (310, 100): 8.7 degrees below East from the touch-down, the mapped sector.
            drive(keyB, 180f, 80f, polyline(180f to 80f, 230f to 10f, 250f to 140f, 310f to 100f))
            assertEquals("a word-shaped stroke commits a word", 1, handler.swipeEndCount)
            assertTrue("a word-shaped stroke must not run the mapping",
                handler.upValues.none { it?.getString() == "@" } && handler.customCount == 0)
        } finally {
            runBlocking { manager.removeMapping("b", SwipeDirection.E) }
        }
    }

    /** Samples about 20 px apart along [points] (the first point excluded: it is the DOWN). */
    private fun polyline(vararg points: Pair<Float, Float>): List<Pair<Float, Float>> {
        val out = mutableListOf<Pair<Float, Float>>()
        for ((a, b) in points.toList().zipWithNext()) {
            val n = maxOf(1, (kotlin.math.hypot(b.first - a.first, b.second - a.second) / 20f).toInt())
            for (i in 1..n) out.add((a.first + (b.first - a.first) * i / n) to (a.second + (b.second - a.second) * i / n))
        }
        return out
    }

    /** T8 (guard): a deliberate ~45° corner flick computes the corner's EXACT direction
     *  (dir 2 -> ne). The exact-direction subkey must still win even when the flick crossed
     *  into the adjacent key and the gesture is technically a word candidate. */
    @Test
    fun cornerFlick_exactDirection_emitsSubkey_evenWhenWordCandidate() {
        // 45° NE flick from keyB ending inside keyC: dx=70, dy=-70 -> dir 2 exact -> ne="2".
        val moves = listOf(200f to 60f, 215f to 45f, 230f to 30f, 250f to 10f)
        drive(keyB, 180f, 80f, moves)
        assertEquals("exact-direction corner flick must not become a word", 0, handler.swipeEndCount)
        assertTrue(
            "must emit the NE subkey \"2\"",
            handler.upValues.any { it?.getString() == "2" }
        )
    }

    /**
     * T13 (ARC-072): a `Config` change that lands MID-GESTURE must not alter the gesture in
     * flight. [Pointers] captures `Config.snapshot` at pointer-down and every later decision
     * for that pointer reads the captured copy, so a settings edit applies from the NEXT
     * pointer-down.
     *
     * Driven with T1's overshoot (displacement 130px, EAST toward keyA's assigned subkey
     * "1"), because the two configurations disagree about it outright: under the captured
     * config it is a short swipe (min 56px, max 282px) and emits "1"; under the configuration
     * published mid-gesture the minimum rises to 240px, which would reject the short gesture
     * and let the word/tap path take it instead. Same samples, two possible verdicts — so if
     * any read had stayed live, this assertion would see the wrong one.
     *
     * The second half of the test then proves the change is not merely ignored: the SAME
     * gesture repeated after the edit does follow the new configuration.
     */
    @Test
    fun configChangeMidGesture_doesNotAffectTheGestureInFlight() {
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.runOnMainSync { pointers.onTouchDown(60f, 80f, 0, keyA) }

        // Halfway through the gesture, raise the short-swipe minimum out of its reach.
        // 120% of the 200px diagonal = 240px, well above this gesture's 130px. ALSO raise
        // swipe_dist_px: ConfigSnapshot.shortGestureMinDistancePx caps the minimum at
        // 0.8 × swipe_dist_px (so short swipes can't outgrow the word-swipe threshold),
        // and the device default put that cap BELOW 130px — which made the first Wave-J
        // run of this test fail on production behaving correctly. 400f puts the cap at
        // 320px so the 240px percent minimum is what binds.
        inst.runOnMainSync {
            config.edit {
                short_gesture_min_distance = PercentOfKey(120)
                swipe_dist_px = 400f
            }
        }
        assertEquals(
            "sanity: the edit must actually be published to the read-model",
            120, config.snapshot.short_gesture_min_distance.v
        )

        for ((mx, my) in hMoves(60f, 190f, 80f)) {
            Thread.sleep(12)
            inst.runOnMainSync { pointers.onTouchMove(mx, my, 0) }
        }
        Thread.sleep(12)
        inst.runOnMainSync { pointers.onTouchUp(0) }

        assertTrue(
            "the gesture must be decided by the configuration captured at ITS pointer-down " +
                "(min 56px), so the East subkey \"1\" still fires",
            handler.upValues.any { it?.getString() == "1" }
        )

        // Now the same gesture, started AFTER the change: it captures the new configuration
        // at its own pointer-down and the 130px displacement no longer reaches the minimum.
        handler.upValues.clear()
        handler.swipeEndCount = 0
        drive(keyA, 60f, 80f, hMoves(60f, 190f, 80f))
        assertTrue(
            "a gesture started after the change must honour it — 130px is below the new " +
                "240px minimum, so the subkey must NOT fire",
            handler.upValues.none { it?.getString() == "1" }
        )
    }
}
