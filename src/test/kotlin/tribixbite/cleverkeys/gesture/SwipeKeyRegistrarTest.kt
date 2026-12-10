package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * ARC-112: dense-sampled two-key swipes were silently dropped because the minimum-distance
 * gate in key registration compared `swipe_min_key_distance` against the PER-SAMPLE step
 * length instead of the travel since the last REGISTERED key. On a high-report-rate
 * digitizer a slow smooth swipe emits ~7–13 px steps, so after the start key no sample
 * could ever clear a 15–40 px gate: the whole gesture registered ONE key, was still
 * classified SWIPE, and died downstream with no commit, no log, no error (device evidence:
 * docs/eval/2026-09-02-wave-k-device-verification.md, Wave K2 anomaly 1 — `input swipe
 * 487 1750 911 1750 350`, a 417 px t→o path, logged `Keys touched: 1`).
 *
 * Drives the REAL registration path ([SwipeKeyRegistrar], the extracted core that
 * [ImprovedSwipeGestureRecognizer.registerKeyWithFiltering] delegates to) with:
 *  - a dense-sampled synthetic two-key trace (417 px, 10 px steps) → must register BOTH keys
 *    (red before the fix: 1 key);
 *  - boundary-chatter jitter (±5 px oscillation across a key seam right after a
 *    registration) → must NOT register the neighbour (pins the property MIN_KEY_DISTANCE
 *    exists to provide, under both the old and new distance basis);
 *  - same-key jitter inside one key → no double registration;
 *  - a coarse-sampled control of the same path → unchanged behavior.
 *
 * Sample times passed to [SwipeKeyRegistrar.offer] are absolute (ms since an arbitrary
 * origin), not gaps: the dwell gate measures the time on a key (fix C, 2026-12-10).
 *
 * Pure JVM by design: the recognizer itself is uninstantiable off-device
 * (android.graphics.PointF / android.util.Log are "Stub!" throws) and wall-clock-coupled.
 */
class SwipeKeyRegistrarTest {

    /**
     * Device-observed threshold from the Wave-K2 finding (the shipped field initializer is
     * 40 px; the pref default is 15 px — the dense trace's 10 px steps starve BOTH).
     */
    private val minKeyDistance = 40f

    private fun newRegistrar() = SwipeKeyRegistrar<String>(
        minKeyDistance = { minKeyDistance },
        minDwellTimeMs = { 7L },              // Defaults.SWIPE_MIN_DWELL_TIME
        highVelocityThreshold = { 1000f },    // Defaults.SWIPE_HIGH_VELOCITY_THRESHOLD
    )

    /** Two-key row abstraction: "t" left of the seam at x=250, "o" right of it. */
    private fun keyAt(x: Float): String = if (x < 250f) "t" else "o"

    @Test
    fun denseSampledTwoKeySwipeRegistersBothKeys() {
        val reg = newRegistrar()
        // 417 px horizontal path sampled every 10 px, ~11 ms apart (velocity ~909 px/s,
        // below the high-velocity threshold, so the dwell gate never fires — isolating
        // the distance gate, exactly as on the device where 350 ms and 700 ms durations
        // both reproduced).
        reg.registerStartKey("t", 20f, 50f)
        var x = 30f
        var t = 0L
        while (x <= 437f) {
            t += 11L
            reg.offer(keyAt(x), x, 50f, t, 909f)
            x += 10f
        }
        assertThat(reg.touchedKeys).containsExactly("t", "o").inOrder()
    }

    @Test
    fun boundaryChatterDoesNotRegisterNeighbourKey() {
        val reg = newRegistrar()
        // Start key registers just left of the t|o seam; the finger then oscillates ±5 px
        // across the seam without genuinely travelling. The neighbour must NOT register —
        // this is the double-registration jitter MIN_KEY_DISTANCE exists to suppress, and
        // it must hold under the fixed (travel-since-last-registration) basis too: every
        // sample stays within 9 px of the registration point.
        reg.registerStartKey("t", 245f, 50f)
        var t = 0L
        repeat(20) {
            t += 50L; reg.offer(keyAt(254f), 254f, 50f, t, 200f)
            t += 50L; reg.offer(keyAt(244f), 244f, 50f, t, 200f)
        }
        assertThat(reg.touchedKeys).containsExactly("t")
    }

    @Test
    fun sameKeyJitterDoesNotDoubleRegister() {
        val reg = newRegistrar()
        reg.registerStartKey("t", 100f, 50f)
        // ±5 px oscillation entirely inside one key: never re-registers.
        var t = 0L
        repeat(20) {
            t += 50L; reg.offer(keyAt(105f), 105f, 50f, t, 200f)
            t += 50L; reg.offer(keyAt(95f), 95f, 50f, t, 200f)
        }
        assertThat(reg.touchedKeys).containsExactly("t")
    }

    @Test
    fun coarseSampledControlIsUnchanged() {
        val reg = newRegistrar()
        // Same 417 px path at ~52 px steps (the 8-step sendevent injector that always
        // worked on-device). Registers both keys under the old AND new basis.
        reg.registerStartKey("t", 20f, 50f)
        var x = 72f
        var t = 0L
        while (x <= 437f) {
            t += 55L
            reg.offer(keyAt(x), x, 50f, t, 945f)
            x += 52f
        }
        assertThat(reg.touchedKeys).containsExactly("t", "o").inOrder()
    }

    @Test
    fun fastPassThroughStillFiltered() {
        val reg = newRegistrar()
        // Dwell/velocity gate preserved: at > highVelocityThreshold, a key the finger has been
        // on for less than minDwellTimeMs is passing through and must not register even though
        // it has travelled far from the last registration.
        reg.registerStartKey("t", 20f, 50f)
        assertThat(reg.offer("t", 200f, 50f, 0L, 2000f)).isFalse()
        assertThat(reg.offer("o", 300f, 50f, 5L, 2000f)).isFalse() // on o for at most 5 ms
        assertThat(reg.touchedKeys).containsExactly("t")
        // The same key at dwellable speed registers.
        assertThat(reg.offer("o", 310f, 50f, 25L, 500f)).isTrue()
        assertThat(reg.touchedKeys).containsExactly("t", "o").inOrder()
    }

    /**
     * Fix C (docs/audit/2026-12-10-short-swipe-subkey-audit.md, route 2c): the dwell gate
     * measures the time on the KEY, not the gap between two samples. Three keys crossed at
     * 2,000 px/s with a sample every 6 ms (a 165 Hz panel): each key is under the finger for
     * about 50 ms, so all three register. Under the gap rule (6 ms < 7 ms at 2,000 px/s) only
     * the start key did.
     */
    @Test
    fun threeKeysCrossedAtSixMillisecondSpacing_registerThreeKeys() {
        val reg = newRegistrar()
        // Keys 100 px wide: t [0,100), h [100,200), e [200,300).
        fun key3(x: Float) = when { x < 100f -> "t"; x < 200f -> "h"; else -> "e" }
        reg.registerStartKey("t", 50f, 50f)
        var t = 0L
        var x = 50f
        while (x < 290f) {
            t += 6L
            x += 12f // 12 px per 6 ms = 2,000 px/s
            reg.offer(key3(x), x, 50f, t, 2000f)
        }
        assertThat(reg.touchedKeys).containsExactly("t", "h", "e").inOrder()
    }

    /**
     * The time on a key runs from the last sample NOT on it, so at 120 Hz (8 ms) the first
     * fast sample on a new key registers it, exactly as under the gap rule.
     */
    @Test
    fun firstFastSampleOnANewKeyAt120Hz_registers() {
        val reg = newRegistrar()
        reg.registerStartKey("t", 50f, 50f)
        assertThat(reg.offer("t", 90f, 50f, 8L, 2000f)).isFalse()
        assertThat(reg.offer("o", 130f, 50f, 16L, 2000f)).isTrue()
    }

    /**
     * A 4 px oscillation on a key seam, 10 ms per side (past the dwell, so gate 2 lets every
     * sample through), still registers one key: the time-on-key rule does not undo the
     * minimum-travel gate.
     */
    @Test
    fun seamOscillation_registersOneKey() {
        val reg = newRegistrar()
        reg.registerStartKey("t", 248f, 50f)
        var t = 0L
        repeat(30) {
            t += 10L; reg.offer(keyAt(252f), 252f, 50f, t, 1500f)
            t += 10L; reg.offer(keyAt(248f), 248f, 50f, t, 1500f)
        }
        assertThat(reg.touchedKeys).containsExactly("t")
    }

    /** A sample with no registrable key under it (null) restarts the count for the next key. */
    @Test
    fun aGapWithNoKey_restartsTheTimeOnTheNextKey() {
        val reg = newRegistrar()
        reg.registerStartKey("t", 50f, 50f)
        reg.offer("t", 60f, 50f, 0L, 2000f)
        reg.offer("o", 300f, 50f, 50L, 2000f)  // on o since after t=0: up to 50 ms, registers
        assertThat(reg.touchedKeys).containsExactly("t", "o").inOrder()
        reg.offer(null, 400f, 50f, 100L, 2000f) // off any letter
        assertThat(reg.offer("p", 460f, 50f, 103L, 2000f)).isFalse() // on p for at most 3 ms
        assertThat(reg.offer("p", 470f, 50f, 112L, 2000f)).isTrue()  // 12 ms
    }

    @Test
    fun recentDuplicateWindowStillFiltered() {
        val reg = newRegistrar()
        // Gate 3 preserved: returning to a key registered within the duplicate window is
        // filtered even after genuine travel.
        reg.registerStartKey("t", 20f, 50f)
        reg.offer("o", 300f, 50f, 20L, 500f)
        assertThat(reg.offer("t", 20f, 50f, 40L, 500f)).isFalse()
        assertThat(reg.touchedKeys).containsExactly("t", "o").inOrder()
    }
}
