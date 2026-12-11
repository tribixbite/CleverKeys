package tribixbite.cleverkeys

import kotlin.math.roundToInt

/**
 * `swipe_min_distance_percent`: the path a gesture must trace before it can be a word candidate,
 * as a percentage of a one-unit key's WIDTH (robustness audit 2026-12-10, F3).
 *
 * It was `swipe_min_distance`, raw px (72), the only word threshold that did not scale with the
 * key: 0.67 key widths on a 1080 px phone, 1.0 on a 720 px phone or a 67 % wide keyboard, 0.5 on a
 * 1440 px phone. On 72 px keys a neighbour hop ("as", 72 px) was never a candidate and typed its
 * first letter; on 144 px keys an 80 px tap slide across a key boundary was a "word". The tap
 * rate on real traces grew with the slider: 0.52 % at 150 px, 1.80 % at 300 px.
 *
 * A stored px value is converted once, through the [REFERENCE_KEY_WIDTH_PX] key the default was
 * tuned on, by `Config.migrate` (step v7) and by the settings import
 * (`SettingsImportPlanBuilder`, for backups that predate the change): the default 72 px becomes
 * the new default 67 %, a raised 100 px becomes 93 %. Pure, tested on the JVM (`SwipeMinDistanceTest`).
 */
object SwipeMinDistance {
    /** The preference (Int, percent). */
    const val PREF_KEY = "swipe_min_distance_percent"

    /** The pre-2026-12-10 preference (Float, raw px); migrated, never read at runtime. */
    const val LEGACY_PREF_KEY = "swipe_min_distance"

    /**
     * The key width the old px default was chosen on: a 1080 px wide phone, ten keys across. Used
     * only to convert legacy px values, and as the key width when nothing better is known.
     */
    const val REFERENCE_KEY_WIDTH_PX = 108f

    /**
     * The percentage a legacy px value becomes: px / [REFERENCE_KEY_WIDTH_PX], rounded, in
     * [SettingsRanges.SWIPE_MIN_DISTANCE_PERCENT]. A value that is not a number (unreadable, NaN)
     * gives the default.
     */
    @JvmStatic
    fun percentFromLegacyPx(px: Float): Int =
        if (!px.isFinite()) Defaults.SWIPE_MIN_DISTANCE_PERCENT
        else (px / REFERENCE_KEY_WIDTH_PX * 100f).roundToInt().coerceIn(SettingsRanges.SWIPE_MIN_DISTANCE_PERCENT)

    /** [percent] of a one-unit key [unitKeyWidthPx] wide, in px. */
    @JvmStatic
    fun toPx(percent: Int, unitKeyWidthPx: Float): Float = percent / 100f * unitKeyWidthPx
}
