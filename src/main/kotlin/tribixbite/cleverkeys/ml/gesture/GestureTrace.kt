package tribixbite.cleverkeys.ml.gesture

/**
 * One finger's gesture, from touch-down to release, as the keyboard saw and classified it.
 * Filled by `Pointers` ONLY while the Swipe Debug screen's recording window is open (debug
 * mode on and the bound editor is CleverKeys' own field: `CleverKeysService.isGestureTraceRecording`);
 * outside it `Pointers` never allocates one, so the hot path pays a single null check per
 * event. See `docs/specs/swipe-playground.md` § Recorded sessions.
 *
 * Raw points are kept whatever the classification, including the samples Android batched into
 * one MOVE (historical samples) and the release point, so a flick longer than the short/long
 * boundary still carries its full path (F2 plan §D.4: the boundary is the thing being measured).
 *
 * Pure Kotlin (no Android types) so the payload schema is pinned by JVM tests
 * (`GestureTraceJsonTest`).
 *
 * @property keyLabel the touched key's centre value as text (`g`, `shift`, ...)
 * @property subkeys the touched key's nine slots by compass name (`c`, `n`, `ne`, ...), only the
 *   occupied ones, as text
 * @property downX touch-down x in keyboard-view px
 * @property downY touch-down y in keyboard-view px
 * @property downTimeMs touch-down event time (`MotionEvent.getEventTime`, uptime ms)
 */
class GestureTrace(
    val keyLabel: String,
    val subkeys: Map<String, String>,
    val downX: Float,
    val downY: Float,
    val downTimeMs: Long,
    val geometry: KeyGeometry,
    val thresholds: Thresholds,
) {
    /** Size of the touched key, all in px. [bounds] is null when the view could not resolve it. */
    data class KeyGeometry(
        val widthPx: Float,
        val heightPx: Float,
        val diagonalPx: Float,
        val bounds: Bounds?,
    )

    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float)

    /**
     * The thresholds this gesture was decided under: the pointer's captured `ConfigSnapshot`
     * (ARC-072), converted to px against the touched key exactly as `Pointers` does.
     */
    data class Thresholds(
        val shortMinPercent: Int,
        val shortMaxPercent: Int,
        val shortMinPx: Float,
        val shortMaxPx: Float,
        val swipeMinDistancePercent: Int,
        val longPressTimeoutMs: Long,
        val holdStillnessPx: Float,
        val tapDurationThresholdMs: Long,
        val shortGesturesEnabled: Boolean,
        val shortSwipesOnly: Boolean,
        val swipeTypingEnabled: Boolean,
        val subkeyPopoverEnabled: Boolean,
    )

    /** x, y, t (ms since [downTimeMs]) per sample, flat. Starts with the touch-down sample. */
    private var samples = FloatArray(INITIAL_CAPACITY * 3)
    private var sampleCount = 0

    init {
        addPoint(downX, downY, downTimeMs)
    }

    /** Number of recorded samples (touch-down and release included). */
    val pointCount: Int get() = sampleCount

    /**
     * Samples that did not fit under [MAX_POINTS]: each one replaced the last stored sample, so
     * the trace keeps its first [MAX_POINTS] - 1 samples plus the newest (the release, once it
     * comes). Exported as `points_dropped` when non-zero; the path length then undercounts.
     */
    var droppedPoints: Int = 0
        private set

    /**
     * Append a sample. An exact repeat of the previous sample (same x, y, t) is dropped. Past
     * [MAX_POINTS] the newest sample overwrites the last one ([droppedPoints]), so a press held
     * and moved for a very long time stays within the broadcast's size and keeps its release.
     */
    fun addPoint(x: Float, y: Float, eventTimeMs: Long) {
        val t = (eventTimeMs - downTimeMs).toFloat()
        if (sampleCount > 0) {
            val o = (sampleCount - 1) * 3
            if (samples[o] == x && samples[o + 1] == y && samples[o + 2] == t) return
        }
        if (sampleCount >= MAX_POINTS) {
            val o = (sampleCount - 1) * 3
            samples[o] = x
            samples[o + 1] = y
            samples[o + 2] = t
            droppedPoints++
            return
        }
        if ((sampleCount + 1) * 3 > samples.size) samples = samples.copyOf(minOf(samples.size * 2, MAX_POINTS * 3))
        val o = sampleCount * 3
        samples[o] = x
        samples[o + 1] = y
        samples[o + 2] = t
        sampleCount++
    }

    fun x(i: Int): Float = samples[i * 3]
    fun y(i: Int): Float = samples[i * 3 + 1]
    fun t(i: Int): Float = samples[i * 3 + 2]

    // ── Release and classification, filled by Pointers as the gesture resolves ──

    /** Release point (UP position, or the last MOVE when the UP carried none). */
    var releaseX: Float = downX
    var releaseY: Float = downY
    var releaseTimeMs: Long = downTimeMs

    /** What the keyboard did with the gesture; null until resolved ([GestureOutcome.TAP] by default). */
    var outcome: GestureOutcome? = null

    /** Which rule produced a word or subkey (`classifier`, `shape`, `empty_sector`, ...). */
    var route: String? = null

    /** The text-like value typed (tap letter, subkey), or a key name for non-text values. */
    var emitted: String? = null

    /** The 16-bin release direction (0 = N, clockwise) when the short-swipe branch ran. */
    var direction16: Int = -1

    /** The compass sector the release fell in (`n`, `ne`, ...) when the short-swipe branch ran. */
    var sector: String? = null

    /** The recognizer saw a word candidate (two letters + minimum path) at release. */
    var wordCandidate: Boolean? = null

    /** `ShortSwipeShape` for word candidates; NaN when it was not computed. */
    var bend: Float = Float.NaN
    var overshoot: Float = Float.NaN

    /** Share of the path inside the start key (`ShortSwipeContainment`); NaN when not computed. */
    var insideShare: Float = Float.NaN

    /** The touch-up classifier's verdict (`TAP`/`SWIPE`) and its effective form; null if not run. */
    var classifierVerdict: String? = null
    var classifierEffective: String? = null

    /** Gate 8 latched during the gesture (displacement passed the short/long boundary). */
    var hasLeftStartingKey: Boolean = false

    /** Farthest the finger got from touch-down, px. */
    var farthestFromDownPx: Float = 0f

    /** The long-press timer fired for this pointer, and whether it opened the subkey popover. */
    var longPressFired: Boolean = false
    var popoverOpened: Boolean = false

    /** Mark the outcome unless an earlier, more specific step already did. */
    fun resolve(outcome: GestureOutcome, route: String? = null) {
        if (this.outcome != null) return
        this.outcome = outcome
        if (route != null) this.route = route
    }

    companion object {
        /** A flick is ~10-30 samples at 120 Hz; a word swipe grows the array as needed. */
        private const val INITIAL_CAPACITY = 32

        /**
         * Most samples one trace keeps (change audit 2026-12-18, nit: the array grew without
         * bound while the finger moved). The trace travels as one JSON string in a broadcast
         * Intent ([GestureTraceChannel]); a point is about 22 characters (`[1234.5,1234.5,12345],`),
         * 44 bytes once parcelled as UTF-16, so 4000 points are about 180 KB: well under the
         * 1 MB binder transaction buffer (which the whole process shares, so a broadcast near it
         * already fails), with room for the rest of the payload. At a 240 Hz touch rate, 4000
         * samples are 16 s of continuous movement; a word swipe is a few hundred.
         */
        const val MAX_POINTS = 4000
    }
}

/** What the keyboard made of one gesture. [wire] is the exported spelling. */
enum class GestureOutcome(val wire: String) {
    TAP("tap"),
    SHORT_SWIPE("short_swipe"),
    CUSTOM_SHORT_SWIPE("custom_short_swipe"),
    POPOVER("popover"),
    WORD_SWIPE("word_swipe"),
    TRACKPOINT("trackpoint"),
    SELECTION_DELETE("selection_delete"),
    SLIDER("slider"),
    /** "Short swipes only": a swipe toward an empty direction types nothing. */
    IGNORED("ignored"),
    /** The system cancelled the touch stream (ACTION_CANCEL) before release. */
    CANCELLED("cancelled");

    companion object {
        fun fromWire(wire: String?): GestureOutcome? = entries.firstOrNull { it.wire == wire }
    }
}
