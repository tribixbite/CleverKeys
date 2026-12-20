package tribixbite.cleverkeys.ml.gesture

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Wire format of one [GestureTrace] (schema [VERSION]), broadcast by the IME to the Swipe Debug
 * screen and embedded verbatim in a session export ([GestureSessionExport]). org.json only, so the
 * schema is pinned by pure JVM tests (`GestureTraceJsonTest`).
 *
 * Coordinates are keyboard-view px rounded to 0.1; times are ms since touch-down. Distances in dp
 * are derived with [Context.densityDpi] (dp = px * 160 / dpi).
 */
object GestureTraceJson {

    const val VERSION = 1

    /**
     * Where and how the keyboard was drawn when the gesture happened: the facts
     * `Keyboard2View` knows and `Pointers` does not.
     *
     * @property keyboardHeightPercent the keyboard height setting in effect for this orientation
     * @property orientation `portrait` or `landscape`
     * @property layoutName the layout's `name` attribute, or null
     */
    data class Context(
        val densityDpi: Int,
        val keyboardHeightPercent: Int,
        val orientation: String,
        val layoutName: String?,
        val viewWidthPx: Int,
        val viewHeightPx: Int,
    ) {
        /** px per dp; a zero or negative dpi (not measured) falls back to mdpi, 1:1. */
        val pxPerDp: Float get() = if (densityDpi > 0) densityDpi / 160f else 1f
    }

    fun build(trace: GestureTrace, ctx: Context): JSONObject {
        val dx = trace.releaseX - trace.downX
        val dy = trace.releaseY - trace.downY
        val dist = hypot(dx, dy)
        var path = 0f
        for (i in 1 until trace.pointCount) path += hypot(trace.x(i) - trace.x(i - 1), trace.y(i) - trace.y(i - 1))
        // Screen y grows downward; 0 deg = north, clockwise, as the 16-bin direction wheel.
        val angle = ((Math.toDegrees(atan2(dx.toDouble(), (-dy).toDouble())) + 360.0) % 360.0)

        return JSONObject().apply {
            put("v", VERSION)
            put("key", JSONObject().apply {
                put("label", trace.keyLabel)
                put("subkeys", JSONObject().apply { trace.subkeys.forEach { (k, v) -> put(k, v) } })
                put("width_px", r1(trace.geometry.widthPx))
                put("height_px", r1(trace.geometry.heightPx))
                put("diagonal_px", r1(trace.geometry.diagonalPx))
                put("diagonal_dp", r1(trace.geometry.diagonalPx / ctx.pxPerDp))
                trace.geometry.bounds?.let { b ->
                    put("bounds", JSONObject().apply {
                        put("left", r1(b.left)); put("top", r1(b.top))
                        put("right", r1(b.right)); put("bottom", r1(b.bottom))
                    })
                }
            })
            put("down", JSONObject().apply {
                put("x", r1(trace.downX)); put("y", r1(trace.downY)); put("t_uptime_ms", trace.downTimeMs)
            })
            put("points", JSONArray().apply {
                for (i in 0 until trace.pointCount) {
                    put(JSONArray().put(r1(trace.x(i))).put(r1(trace.y(i))).put(trace.t(i).roundToInt()))
                }
            })
            // Only when the trace hit GestureTrace.MAX_POINTS: samples replaced by newer ones.
            if (trace.droppedPoints > 0) put("points_dropped", trace.droppedPoints)
            put("release", JSONObject().apply {
                put("x", r1(trace.releaseX)); put("y", r1(trace.releaseY))
                put("dx", r1(dx)); put("dy", r1(dy))
                put("dist_px", r1(dist))
                put("dist_dp", r1(dist / ctx.pxPerDp))
                put("dist_key_heights", r3(if (trace.geometry.heightPx > 0f) dist / trace.geometry.heightPx else 0f))
                put("angle_deg", r1(angle.toFloat()))
                put("path_px", r1(path))
                put("farthest_px", r1(trace.farthestFromDownPx))
                put("duration_ms", trace.releaseTimeMs - trace.downTimeMs)
            })
            put("thresholds", JSONObject().apply {
                val t = trace.thresholds
                put("short_min_pct", t.shortMinPercent)
                put("short_max_pct", t.shortMaxPercent)
                put("short_min_px", r1(t.shortMinPx))
                put("short_max_px", r1(t.shortMaxPx))
                put("short_min_dp", r1(t.shortMinPx / ctx.pxPerDp))
                put("short_max_dp", r1(t.shortMaxPx / ctx.pxPerDp))
                put("swipe_min_distance_pct", t.swipeMinDistancePercent)
                put("longpress_timeout_ms", t.longPressTimeoutMs)
                put("hold_stillness_px", r1(t.holdStillnessPx))
                put("tap_duration_threshold_ms", t.tapDurationThresholdMs)
                put("short_gestures_enabled", t.shortGesturesEnabled)
                put("short_swipes_only", t.shortSwipesOnly)
                put("swipe_typing_enabled", t.swipeTypingEnabled)
                put("subkey_popover_enabled", t.subkeyPopoverEnabled)
            })
            put("classification", JSONObject().apply {
                put("outcome", (trace.outcome ?: GestureOutcome.TAP).wire)
                putOpt("route", trace.route)
                putOpt("emitted", trace.emitted)
                if (trace.direction16 >= 0) put("direction16", trace.direction16)
                putOpt("sector", trace.sector)
                trace.wordCandidate?.let { put("word_candidate", it) }
                putOpt("classifier", trace.classifierVerdict)
                putOpt("classifier_effective", trace.classifierEffective)
                if (!trace.bend.isNaN()) put("bend", r3(trace.bend))
                if (!trace.overshoot.isNaN()) put("overshoot", r3(trace.overshoot))
                if (!trace.insideShare.isNaN()) put("inside_share", r3(trace.insideShare))
                put("left_start_key", trace.hasLeftStartingKey)
                put("long_press_fired", trace.longPressFired)
                put("popover_opened", trace.popoverOpened)
            })
            put("context", JSONObject().apply {
                put("density_dpi", ctx.densityDpi)
                put("keyboard_height_pct", ctx.keyboardHeightPercent)
                put("orientation", ctx.orientation)
                putOpt("layout", ctx.layoutName)
                put("view_width_px", ctx.viewWidthPx)
                put("view_height_px", ctx.viewHeightPx)
            })
        }
    }

    /** Rounded to 0.1 as a Double, so org.json prints `12.3`, never `12.300000190734863`. */
    private fun r1(v: Float): Double = if (v.isFinite()) (v * 10f).roundToInt() / 10.0 else 0.0
    private fun r3(v: Float): Double = if (v.isFinite()) (v * 1000f).roundToInt() / 1000.0 else 0.0
}
