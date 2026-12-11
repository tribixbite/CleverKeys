package tribixbite.cleverkeys

import tribixbite.cleverkeys.prefs.ConfigSnapshot

/**
 * The swipe recognizer's thresholds for ONE gesture, fixed when the gesture starts
 * ([ImprovedSwipeGestureRecognizer.startSwipe]).
 *
 * They used to be read from the live global config on every sample (robustness audit
 * 2026-12-10, F8), so a settings write that landed mid-swipe changed the swipe already under
 * way: "we" started under `swipe_min_distance` 72 typed `w` when 300 was written after its third
 * sample. [Pointers] builds them from the owner pointer's [ConfigSnapshot] (ARC-072: every
 * threshold of a gesture comes from the snapshot captured at its touch-down) and hands them to
 * the recognizer just before [ImprovedSwipeGestureRecognizer.startSwipe].
 *
 * @property minSwipeDistancePx path a gesture must trace before it can be a word candidate.
 * @property minKeyDistancePx travel from the last registration point before a new key registers.
 * @property minDwellTimeMs time on a key a fast-moving finger needs for the key to register.
 * @property noiseThresholdPx a move shorter than this is not a path sample.
 * @property highVelocityThreshold px/s above which the dwell gate applies.
 * @property smoothingWindow points in the moving average of the smoothed path (1 = raw).
 */
data class RecognizerThresholds(
    val minSwipeDistancePx: Float,
    val minKeyDistancePx: Float,
    val minDwellTimeMs: Long,
    val noiseThresholdPx: Float,
    val highVelocityThreshold: Float,
    val smoothingWindow: Int,
) {
    companion object {
        /**
         * The shipped defaults: what a recognizer uses for a gesture nobody gave thresholds to
         * (tests and offline replay exporters that drive it without [Pointers]); the swipe distance
         * on the reference key ([SwipeMinDistance.REFERENCE_KEY_WIDTH_PX]).
         */
        @JvmField
        val DEFAULTS = RecognizerThresholds(
            minSwipeDistancePx = SwipeMinDistance.toPx(Defaults.SWIPE_MIN_DISTANCE_PERCENT, SwipeMinDistance.REFERENCE_KEY_WIDTH_PX),
            minKeyDistancePx = Defaults.SWIPE_MIN_KEY_DISTANCE,
            minDwellTimeMs = Defaults.SWIPE_MIN_DWELL_TIME.toLong(),
            noiseThresholdPx = Defaults.SWIPE_NOISE_THRESHOLD,
            highVelocityThreshold = Defaults.SWIPE_HIGH_VELOCITY_THRESHOLD,
            smoothingWindow = Defaults.SWIPE_SMOOTHING_WINDOW,
        )

        /**
         * The thresholds of a gesture that starts under [snap] on a keyboard whose one-unit key is
         * [unitKeyWidthPx] wide (the reference of the percentage `swipe_min_distance_percent`, F3).
         */
        @JvmStatic
        fun from(snap: ConfigSnapshot, unitKeyWidthPx: Float): RecognizerThresholds = RecognizerThresholds(
            minSwipeDistancePx = SwipeMinDistance.toPx(snap.swipe_min_distance_percent, unitKeyWidthPx),
            minKeyDistancePx = snap.swipe_min_key_distance,
            minDwellTimeMs = snap.swipe_min_dwell_time,
            noiseThresholdPx = snap.swipe_noise_threshold,
            highVelocityThreshold = snap.swipe_high_velocity_threshold,
            smoothingWindow = snap.swipe_smoothing_window.coerceIn(SettingsRanges.SWIPE_SMOOTHING_WINDOW),
        )
    }
}
