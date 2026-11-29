package tribixbite.cleverkeys.gesture

/**
 * Immutable letter segments, separate from the full gesture recognizer/trail.
 *
 * [keyWidthPx] is the layout's key width in the same px frame as the samples; it scales the
 * spacebar-transit trim ([SpacebarTransit]). 0 (the default, used by the mechanics tests whose
 * coordinates are not a keyboard) keeps every letter sample, the pre-2026-11-29 behaviour.
 */
class ContinuousSwipe<K>(
    private val emit: (Segment<K>) -> Unit,
    private val keyWidthPx: Float = 0f,
    private val overflow: () -> Unit,
) {
    data class Sample(val x: Float, val y: Float, val timestamp: Long)
    /**
     * One word of a phrase. [samples] are the raw (unsmoothed) letter samples both engines
     * have always received. [lift] is the finger-lift sample, present only on the FINAL
     * segment of a gesture whose finger lifted on letters; it is CTC-only, see [ctcSamples].
     */
    data class Segment<K>(
        val keys: List<K>,
        val samples: List<Sample>,
        val endedBySpace: Boolean,
        val lift: Sample? = null,
    ) {
        /** The CTC encoder's input: [samples] plus the [lift] sample when there is one. */
        val ctcSamples: List<Sample> get() = if (lift == null) samples else samples + lift
    }
    companion object {
        const val DWELL_MS = 280L
        const val MAX_POINTS = 2048
        const val MAX_SEGMENTS = 32

        /**
         * Longest time a finger-lift sample may add after the last accepted sample (typing
         * audit, 2026-10-08). Equal to the recognizer's MAX_POINT_INTERVAL_MS (500 ms), the
         * gap beyond which a mid-gesture pause is already not treated as path time. A final
         * hold longer than this is still a stop on the last key, but an unclamped 2 s hold
         * filled most of the encoder's 64 time-resampled columns with one stationary point.
         */
        const val MAX_LIFT_GAP_MS = 500L

        /**
         * [lift] with its time clamped to at most [MAX_LIFT_GAP_MS] after [lastTimestamp]; the
         * position is kept. Shared by the single-word trace ([tribixbite.cleverkeys.RawSwipeTrace])
         * and continuous segments so both engines' CTC inputs agree.
         */
        fun clampLift(lastTimestamp: Long, lift: Sample): Sample =
            if (lift.timestamp - lastTimestamp <= MAX_LIFT_GAP_MS) lift
            else lift.copy(timestamp = lastTimestamp + MAX_LIFT_GAP_MS)
    }
    private val samples = mutableListOf<Sample>()
    /** The letter key under each of [samples] (null off the letters), for rebuilding a trimmed segment's keys. */
    private val sampleKeys = mutableListOf<K?>()
    private val keys = mutableListOf<K>()
    /** The segment being collected began after a spacebar boundary, so it opens with the finger's transit from it. */
    private var startsAfterSpace = false
    /** The previous sample's position, whatever it was on (spacebar, a non-letter key, a letter). */
    private var previousX = Float.NaN
    private var previousY = Float.NaN
    /** Distance from the sample before this segment's first one to it: small when the transit from the spacebar was sampled. */
    private var leadGap = Float.POSITIVE_INFINITY
    /** Distance from this segment's last sample to the next spacebar sample: small when the transit to it was sampled. */
    private var tailGap = Float.POSITIVE_INFINITY
    private var enteredSpaceAt: Long? = null
    private var boundaryInThisVisit = false
    private var emitted = 0
    private var stopped = false
    /** Whether the most recent sample was on the spacebar (a lift there adds no CTC sample). */
    private var lastSampleInSpace = false
    val hasBoundary: Boolean get() = emitted > 0

    /** Physical SPACE membership is supplied by the view; key slop is never used. */
    fun sample(x: Float, y: Float, timestamp: Long, monotonicTime: Long, key: K?, inSpace: Boolean, boundaryEligible: Boolean = inSpace) {
        if (stopped) return
        val previousInSpace = lastSampleInSpace
        val fromX = previousX; val fromY = previousY
        if (x.isFinite() && y.isFinite()) { previousX = x; previousY = y }
        lastSampleInSpace = inSpace
        if (inSpace) {
            // The finger reached the spacebar from this segment's last sample.
            if (!previousInSpace && samples.isNotEmpty() && x.isFinite() && y.isFinite()) {
                tailGap = kotlin.math.hypot(x - samples.last().x, y - samples.last().y)
            }
            if (boundaryEligible) {
                if (enteredSpaceAt == null) enteredSpaceAt = monotonicTime
                dwell(monotonicTime)
            } else enteredSpaceAt = null
            return
        }
        enteredSpaceAt = null; boundaryInThisVisit = false
        // A new segment starts at its first letter, excluding the spacebar excursion.
        if (samples.isEmpty() && key == null) return
        if (!x.isFinite() || !y.isFinite()) return
        if (samples.size >= MAX_POINTS) { stopped = true; overflow(); return }
        if (samples.lastOrNull()?.timestamp?.let { timestamp <= it } == true) return
        if (samples.isEmpty()) leadGap = if (fromX.isFinite()) kotlin.math.hypot(x - fromX, y - fromY) else Float.POSITIVE_INFINITY
        tailGap = Float.POSITIVE_INFINITY
        samples.add(Sample(x, y, timestamp))
        sampleKeys.add(key)
        if (key != null && keys.lastOrNull() != key) keys.add(key)
    }

    /** Called by a timer as well as MOVE events, so stationary holds work. */
    fun dwell(monotonicTime: Long) {
        val entered = enteredSpaceAt ?: return
        if (!stopped && !boundaryInThisVisit && keys.isNotEmpty() && monotonicTime - entered >= DWELL_MS) {
            boundaryInThisVisit = true
            flush()
        }
    }
    /**
     * Ends the gesture at finger lift, flushing the final segment of a phrase.
     * [lift] (ACTION_UP position and time) becomes that segment's [Segment.lift] when the
     * finger lifted on letters (not on the spacebar, whose position would read as a false
     * final key), the coordinates are finite and it is strictly later than the last sample.
     * Its time is clamped to [MAX_LIFT_GAP_MS] after the last sample ([clampLift]).
     */
    fun finish(lift: Sample? = null) {
        if (!stopped && hasBoundary) {
            val last = samples.lastOrNull()
            val accepted = lift?.takeIf {
                !lastSampleInSpace && last != null && it.x.isFinite() && it.y.isFinite() &&
                    it.timestamp > last.timestamp
            }?.let { clampLift(last!!.timestamp, it) }
            // A lift on the spacebar (no dwell) still ends with the finger's transit to it.
            flush(false, accepted, endsAtSpace = lastSampleInSpace)
        }
        stopped = true
    }
    fun cancel() { stopped = true; samples.clear(); sampleKeys.clear(); keys.clear() }
    private fun flush(endedBySpace: Boolean = true, lift: Sample? = null, endsAtSpace: Boolean = endedBySpace) {
        if (keys.isEmpty() || samples.isEmpty()) return
        if (emitted >= MAX_SEGMENTS) { stopped = true; overflow(); return }
        val segment = trimmedSegment(endedBySpace, lift, endsAtSpace)
        samples.clear(); sampleKeys.clear(); keys.clear(); emitted++
        // Every later segment starts with the finger leaving this boundary's spacebar.
        startsAfterSpace = true
        emit(segment)
    }

    /**
     * The collected samples as a segment, minus the finger's transits to and from the spacebar
     * (Saga 2026-11-29: `go to the park` → `Gon bron vtec bark`, the transits' bottom-row keys
     * decoded as letters). The keys are rebuilt from the kept samples, so a one-key word such
     * as `a` between two boundaries keeps exactly its key. When the trim keeps no letter key
     * (a corner found off the letters) the untrimmed segment is emitted, as before the trim.
     */
    private fun trimmedSegment(endedBySpace: Boolean, lift: Sample?, endsAtSpace: Boolean): Segment<K> {
        val untrimmed = Segment(keys.toList(), samples.toList(), endedBySpace, lift)
        if (keyWidthPx <= 0f || !keyWidthPx.isFinite()) return untrimmed
        // Trim only a transit that was actually sampled: a path that jumps between the word and
        // the spacebar (no samples in between) has no transit, and its straight last stroke
        // would otherwise read as one.
        val sampledGap = SpacebarTransit.SAMPLED_GAP_KW * keyWidthPx
        val range = SpacebarTransit.wordRange(
            samples, keyWidthPx,
            trimStart = startsAfterSpace && leadGap <= sampledGap,
            trimEnd = endsAtSpace && tailGap <= sampledGap,
        )
        if (range.first == 0 && range.last == samples.lastIndex) return untrimmed
        val keptKeys = ArrayList<K>()
        for (i in range) {
            val key = sampleKeys[i] ?: continue
            if (keptKeys.lastOrNull() != key) keptKeys.add(key)
        }
        if (keptKeys.isEmpty()) return untrimmed
        return Segment(keptKeys, samples.subList(range.first, range.last + 1).toList(), endedBySpace, lift)
    }
}

/**
 * Where a continuous-swipe word starts and ends inside its collected samples (Saga
 * 2026-11-29). A real finger travels from a word's last letter DOWN to the spacebar, rests,
 * and travels back UP to the next word's first letter; on QWERTY both trips cross the rows in
 * between, so a 2-letter word gained letters such as the bottom row's `b/n/m/v/c`
 * (`it` → `itv`, `to` → `bron`). Neither engine can tell those samples from the word: the CTC
 * encoder emits letters for the keys a path passes over, and the geometric engine anchors a
 * word's first and last key at the trace's endpoints.
 *
 * ## The rule
 *
 * A transit is the straight stroke between the spacebar and the word's nearest CORNER, the
 * first (or last) place where the path turns. The corners are the vertices of a
 * Ramer–Douglas–Peucker simplification with tolerance [CORNER_TOLERANCE_KW] key widths:
 *
 *  - after a boundary the word starts at the first corner, the first key the path turned on;
 *  - before a boundary (a dwell, or a lift on the spacebar) the word ends at the last corner,
 *    the last key it turned on before heading to the spacebar.
 *
 * A one-key word between two boundaries (`a`) has a single corner; it keeps the samples within
 * [NEIGHBOURHOOD_KW] of it, a short dwell on its key instead of a single point. A transit is
 * only trimmed when it was sampled ([SAMPLED_GAP_KW]): a path that jumps straight between the
 * word and the spacebar has none, and its word's own straight last stroke must stay.
 *
 * ## Limits (geometry alone cannot resolve them)
 *
 * A word whose first stroke continues the transit in a straight line — the finger leaves the
 * spacebar straight up through `b` to `y` for `bye` — has no corner at `b`, so `b` is read as
 * transit; the same holds at the end when the last stroke points straight at the dwell point.
 * Such a trace is identical to the transit-plus-shorter-word trace, so either choice is wrong
 * for one of them; turning on the letter is what fingers do in the common case.
 * TODO: a speed dip at the letter (fingers slow on the keys they mean) could split that
 *   ambiguity on real traces; the synthetic `input motionevent` traces have constant speed.
 */
object SpacebarTransit {
    /** RDP tolerance: a deviation larger than this from the straight stroke is a corner. */
    const val CORNER_TOLERANCE_KW = 0.3f

    /** Samples this close to the corner sample still belong to the corner's key. */
    const val NEIGHBOURHOOD_KW = 0.5f

    /**
     * A transit counts as sampled when the step between the spacebar and the word's nearest
     * sample is at most this long; a finger at 60–120 Hz moves far less than a key per event.
     */
    const val SAMPLED_GAP_KW = 1.0f

    /**
     * The inclusive index range of [samples] that is the word. [trimStart]: the samples begin
     * with the transit from the spacebar. [trimEnd]: they end with the transit to it.
     * Returns the whole range when neither applies or there are fewer than three samples.
     */
    fun wordRange(
        samples: List<ContinuousSwipe.Sample>,
        keyWidthPx: Float,
        trimStart: Boolean,
        trimEnd: Boolean,
    ): IntRange {
        val last = samples.lastIndex
        if ((!trimStart && !trimEnd) || samples.size < 3 || keyWidthPx <= 0f) return 0..last
        val corners = corners(samples, CORNER_TOLERANCE_KW * keyWidthPx)
        val radius = NEIGHBOURHOOD_KW * keyWidthPx
        // corners holds the endpoints too, so with no interior corner the "first corner" after a
        // boundary is the final sample and the "last corner" before one is the first sample.
        // The word starts and ends AT its corner samples, as a lifted single-word swipe ends on
        // its last key: samples already heading away (even inside the key) read as a stroke
        // toward the neighbouring key (`go` → `gi` when the end kept half a key of the descent).
        val start = if (trimStart) corners[1] else 0
        val end = if (trimEnd) corners[corners.size - 2] else last
        if (start < end) return start..end
        // The trims met at one corner (or crossed, when one straight stroke runs from spacebar to
        // spacebar): a one-key word. Keep the samples around that corner so it is a short dwell
        // on its key rather than a single point.
        val c = if (trimStart) corners[1] else corners[corners.size - 2]
        val from = (0..c).first { dist(samples[it], samples[c]) <= radius }
        val to = (last downTo c).first { dist(samples[it], samples[c]) <= radius }
        return from..to
    }

    /**
     * Sorted indices of the Ramer–Douglas–Peucker vertices of [samples] at [tolerancePx],
     * always including the first and last index. Iterative, so a 2,048-sample segment cannot
     * overflow the stack.
     */
    internal fun corners(samples: List<ContinuousSwipe.Sample>, tolerancePx: Float): IntArray {
        val keep = BooleanArray(samples.size)
        keep[0] = true; keep[samples.lastIndex] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to samples.lastIndex)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            if (b - a < 2) continue
            var best = -1
            var bestDist = tolerancePx
            for (i in a + 1 until b) {
                val d = distToSegment(samples[i], samples[a], samples[b])
                if (d > bestDist) { bestDist = d; best = i }
            }
            if (best < 0) continue
            keep[best] = true
            stack.addLast(a to best); stack.addLast(best to b)
        }
        return keep.indices.filter { keep[it] }.toIntArray()
    }

    private fun dist(p: ContinuousSwipe.Sample, q: ContinuousSwipe.Sample): Float =
        kotlin.math.hypot(p.x - q.x, p.y - q.y)

    /** Distance from [p] to the segment [a]–[b] (to [a] when the two coincide). */
    private fun distToSegment(p: ContinuousSwipe.Sample, a: ContinuousSwipe.Sample, b: ContinuousSwipe.Sample): Float {
        val dx = b.x - a.x; val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        if (len2 <= 0f) return dist(p, a)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0f, 1f)
        return kotlin.math.hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }
}

/** One in-flight decode; callbacks from a cancelled or replaced phrase cannot commit. */
class ContinuousSwipeQueue<S>(
    private val valid: () -> Boolean,
    private val dispatch: (S, () -> Boolean, (Boolean) -> Unit) -> Unit,
    private val aborted: () -> Unit,
) {
    private val pending = ArrayDeque<S>()
    private var active = false
    private var generation = 0L
    private var cancelled = false
    fun enqueue(segment: S) {
        if (cancelled) return
        if (pending.size >= ContinuousSwipe.MAX_SEGMENTS) { cancel(); aborted(); return }
        pending.addLast(segment); pump()
    }
    fun cancel() { generation++; cancelled = true; pending.clear(); active = false }

    /** A segment is waiting or its decode/commit has not acknowledged yet. */
    val hasOutstandingWork: Boolean get() = !cancelled && (active || pending.isNotEmpty())
    private fun pump() {
        if (active || cancelled || pending.isEmpty()) return
        if (!valid()) { cancel(); aborted(); return }
        val segment = pending.removeFirst(); val ticket = generation
        active = true
        var completed = false
        try {
            dispatch(segment, { !cancelled && ticket == generation && valid() }) { success ->
                if (completed || cancelled || ticket != generation) return@dispatch
                completed = true; active = false
                if (!success) { cancel(); aborted() } else pump()
            }
        } catch (_: RuntimeException) {
            cancel(); aborted()
        }
    }
}

/**
 * Decides whether an editor selection callback belongs to a continuous phrase's own
 * commits. Positions only: the view separately re-reads the whole editor state before
 * every dispatch ([ContinuousSwipeQueue]'s `valid`) and verifies every write, so a callback
 * judged "own" here can never authorize a commit into a changed editor.
 *
 * Android reports a commit's carets asynchronously, usually after the synchronous commit
 * code (and [complete]) returned — and a multi-write commit (typed word's separator, then
 * "word ") reports an intermediate caret first. So the positions of the last accepted
 * commit stay owned until the next commit completes, not just while it is being written.
 */
class ContinuousSelectionGate {
    enum class Decision { IGNORE, CANCEL }
    companion object {
        const val MAX_RECORDED = 8
        /** Late own callbacks tolerated per accepted commit before treating them as foreign. */
        const val MAX_LATE = 8
    }
    private var committing = false
    private val recorded = ArrayList<Pair<Int, Int>>()
    private var owned: Set<Int> = emptySet()
    private var late = 0

    fun reset() { committing = false; recorded.clear(); owned = emptySet(); late = 0 }
    fun prepareCommit() { committing = true; recorded.clear() }

    /** Returns whether the commit, including callbacks recorded during it, is accepted. */
    fun complete(accepted: Boolean, oldStart: Int?, nowStart: Int?): Boolean {
        val current = setOfNotNull(oldStart, oldStart?.plus(1), nowStart, nowStart?.minus(1))
        // A callback recorded while this commit was written may still be the previous one's.
        val ok = accepted && nowStart != null &&
            recorded.all { (start, end) -> start == end && (start in current || start in owned) }
        committing = false; recorded.clear()
        owned = if (ok) current else emptySet()
        late = 0
        return ok
    }

    /** [expected] is the collapsed caret of the last verified phrase state. */
    fun onSelection(start: Int, end: Int, expected: Int): Decision {
        if (committing) {
            if (recorded.size >= MAX_RECORDED) return Decision.CANCEL
            recorded.add(start to end)
            return Decision.IGNORE
        }
        if (start != end || (start != expected && start !in owned)) return Decision.CANCEL
        return if (++late > MAX_LATE) Decision.CANCEL else Decision.IGNORE
    }
}
