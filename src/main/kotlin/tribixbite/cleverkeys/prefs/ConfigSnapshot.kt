package tribixbite.cleverkeys.prefs

import tribixbite.cleverkeys.PercentOfKey

/**
 * Immutable read-model of the [tribixbite.cleverkeys.Config] fields the touch and draw
 * hot paths consume (ARC-072).
 *
 * ## Why this exists: the torn read
 *
 * `Config` holds 157 `@JvmField var`s and `Config.refresh()` rewrites them **in place**,
 * one assignment at a time, on whatever thread asked for the refresh — a settings change,
 * a fold-state change, a rotation, a theme broadcast. A gesture or a frame that is already
 * running does not stop for that: it keeps reading fields as they are rewritten, so it can
 * see `swipe_dist_px` from the old configuration and `short_gesture_max_distance` from the
 * new one and make a decision no configuration ever expressed. Nothing crashes; the gesture
 * is simply classified against a state that never existed.
 *
 * A snapshot removes the window rather than narrowing it. `Config` builds one at the end of
 * every refresh and publishes it through a single `@Volatile` reference; a consumer captures
 * that reference ONCE at the start of a unit of work (a gesture at pointer-down, a frame at
 * draw start) and reads every value it needs from the captured object. A refresh that lands
 * mid-gesture swaps the reference for the *next* gesture and cannot perturb the one in
 * flight. Cost: one small allocation per configuration change — never per touch event, never
 * per frame.
 *
 * ## What is in here
 *
 * Exactly the union of config fields read by the four hot-path files: `Gesture.kt`,
 * `GestureClassifier.kt`, `Pointers.kt` and `Keyboard2View.kt`. Not the other ~120 fields —
 * settings screens, the clipboard, the predictors and the langpack importer all read live
 * `Config` and are none of this model's business.
 *
 * Two deliberate exclusions from that mechanical union:
 *  - `Config.handler` (`IKeyEventHandler`): a callback into the IME, not configuration
 *    state. Freezing a dispatch target into a value object would be a bug waiting to
 *    happen, and it is read only on `Keyboard2View`'s side-effect paths, which keep their
 *    live `Config` reference by design.
 *  - `Config.isRuntimeTheme()`: a predicate over [themeName], not a stored field — it is
 *    reproduced here as a derived property so both sides compute it from one implementation.
 *
 * ## Field naming
 *
 * Names mirror `Config`'s verbatim, snake_case and camelCase inconsistencies included, so a
 * consumer migration is a mechanical `_config.x` → `snap.x` with zero rename risk. The
 * camelCase normalisation is a separate, later pass (R7) and is explicitly NOT done here.
 *
 * There are no default values on purpose: every field must be supplied, so adding a field to
 * the model breaks `Config.buildSnapshot()` (and the test fixture) at compile time instead of
 * silently publishing a placeholder into the hot path. This includes the continuous-swipe
 * session fields, which Keyboard2View captures at touch-down as the phrase's identity.
 */
data class ConfigSnapshot(
    // ---- Rotation gestures — Gesture.kt ----
    /** Angular travel (in 1/16 turns) required before a rotation gesture starts. */
    val circle_sensitivity: Int,

    // ---- Tap/swipe classification — GestureClassifier.kt, Pointers.kt ----
    /** Max press duration still counted as a tap, in ms. */
    val tap_duration_threshold: Long,

    // ---- Touch handling — Pointers.kt ----
    val double_tap_lock_shift: Boolean,
    val keyrepeat_enabled: Boolean,
    val keyrepeat_backspace_only: Boolean,
    val longPressTimeout: Long,
    val longPressInterval: Long,
    val selection_delete_vertical_speed: Float,
    val selection_delete_vertical_threshold: Int,
    /** GH #190: backspace swipe+hold selection follows the finger (true) or runs by speed. */
    val selection_delete_follow_finger: Boolean,
    /** GH #190: follow-finger travel per selected character, in px. */
    val selection_delete_step_px: Float,
    /**
     * A hold's stillness radius, px (8 dp at the display's density): a long press opens the
     * popover, locks a modifier or repeats only when the finger stayed within it of the
     * touch-down point for the whole timeout.
     */
    val hold_stillness_px: Float,
    val short_gestures_enabled: Boolean,
    val short_gesture_min_distance: PercentOfKey,
    val short_gesture_max_distance: PercentOfKey,
    /**
     * GH #147/#87: every gesture of at least [shortGestureMinDistancePx] resolves to its
     * direction's subkey regardless of [short_gesture_max_distance]. Already folded into
     * [swipe_typing_enabled] (false while this is true) and into [short_gestures_enabled]
     * (never true without it) by `Config.refresh`.
     */
    val short_swipes_only: Boolean,
    /** Hold-then-select subkey popover (docs/specs/subkey-popover.md). */
    val subkey_popover_enabled: Boolean,
    /** Popover neutral zone, % of the key's width / height. */
    val subkey_popover_neutral_width: Int,
    val subkey_popover_neutral_height: Int,
    /** Displacement (px) at which a press becomes a directional gesture. */
    val swipe_dist_px: Float,
    /** Slider step size in px. */
    val slide_step_px: Float,
    val swipe_typing_enabled: Boolean,
    // ---- Swipe recognizer thresholds — ImprovedSwipeGestureRecognizer via RecognizerThresholds ----
    // Robustness audit 2026-12-10, F8: the recognizer read these from the LIVE config on every
    // sample, so a settings write mid-swipe changed the swipe in flight. They are fixed per
    // gesture now, from the owner pointer's snapshot (Pointers.onTouchDown).
    /** Path a gesture must trace before it can be a word candidate, % of a one-unit key's width. */
    val swipe_min_distance_percent: Int,
    /** Travel (px) from the last registration point before another key registers. */
    val swipe_min_key_distance: Float,
    /** Time on a key (ms) a fast-moving finger needs for it to register. */
    val swipe_min_dwell_time: Long,
    /** Moves shorter than this (px) are not path samples. */
    val swipe_noise_threshold: Float,
    /** Speed (px/s) above which the dwell gate applies. */
    val swipe_high_velocity_threshold: Float,
    /** Points in the smoothed path's moving average (1 = raw). */
    val swipe_smoothing_window: Int,
    /** Exponential-smoothing factor for the slider's speed estimate (0..1). */
    val slider_speed_smoothing: Float,
    /** Ceiling on the slider's speed multiplier. */
    val slider_speed_max: Float,

    // ---- Measure/draw — Keyboard2View.kt ----
    val marginTop: Float,
    val margin_bottom: Float,
    val margin_left: Float,
    val margin_right: Float,
    val keyPadding: Float,
    val labelTextSize: Float,
    val sublabelTextSize: Float,
    val secondary_label_size_scale: Float,
    /** Appearance → "Show gesture hints on familiar looks" (keyboard looks hide corner labels). */
    val look_show_hints: Boolean = false,
    /** Looks draw their product's key-press preview (`look_key_preview`). */
    val look_key_preview: Boolean = true,
    /** Looks print the language on the space bar (`look_space_language`, Samsung-style). */
    val look_space_language: Boolean = true,
    /** A look's painted backdrop moves (`look_backdrop_motion`, AuroraMotion); on by default. */
    val look_backdrop_motion: Boolean = true,
    /** How it moves and is painted (`look_motion_*`, `look_scene_crisp`, `look_scene_true_black`). */
    val look_motion_tuning: tribixbite.cleverkeys.theme.SceneMotionTuning = tribixbite.cleverkeys.theme.SceneMotionTuning.DEFAULT,
    val characterSize: Float,
    val keyboardOpacity: Int,
    val themeName: String,

    // ---- Swipe trail — Keyboard2View.kt (per-frame while a swipe is in flight) ----
    val swipe_trail_enabled: Boolean,
    /** One of `none|solid|glow|rainbow|fade|sparkle`. */
    val swipe_trail_effect: String,
    val swipe_trail_color: Int,
    /** Trail stroke width in dp. */
    val swipe_trail_width: Float,
    /** Glow radius in dp. */
    val swipe_trail_glow_radius: Float,

    /**
     * Config generation counter, bumped by every `Config.refresh()`. Keyboard2View mixes it
     * into its rendered-layout cache keys; it doubles as the identity of this snapshot.
     */
    val version: Int,

    // ---- Continuous swipe session identity — Keyboard2View.onSwipeStart ----
    val continuous_swipe_enabled: Boolean,
    val primary_language: String,
    /** One of the `swipe_engine_mode` preference values (routing for each phrase segment). */
    val swipe_engine_mode: String,
    /**
     * `Config.active_secondary_language`: the secondary the decoders actually use (null on a
     * bound layout or with Multi-Language off) — never the raw preference (audit M7).
     */
    val active_secondary_language: String?
) {
    /**
     * Runtime themes (decorative/custom) resolve their colours through `KeyboardColorScheme`
     * at draw time instead of XML attributes. Derived from [themeName] rather than stored so
     * `Config.isRuntimeTheme()` and every snapshot consumer share one definition.
     */
    val isRuntimeTheme: Boolean get() = isRuntimeThemeName(themeName)

    /**
     * Minimum displacement (px) for a short swipe on a key whose diagonal is [keyDiagonalPx]:
     * the user's [short_gesture_min_distance] (a PERCENT of the key diagonal) converted through
     * that diagonal.
     *
     * On a key WIDER than one unit (Backspace, Shift, Space, Enter; [oneUnitDiagonalPx] is the
     * diagonal the same key would have at one unit wide) the percentage of its long diagonal
     * would demand an uncomfortably long flick, so there it is capped at [swipe_dist_px] `* 0.8`,
     * but never below what a one-unit key asks for. The cap used to apply to EVERY key
     * (robustness audit 2026-12-10, F5): on a 108 x 160 px letter key every Min Distance above
     * 41 % gave the same 79 px, and with Swipe Distance Threshold at 5 every key's minimum was
     * 17 px, so a tap that slid 20 px typed a subkey.
     *
     * The single source of truth for every "did the finger move enough for a short swipe"
     * pre-check (the deferred nav/Backspace touch-up checks, the short-gesture decision, the
     * selection-delete entry); a pure function, so pure JVM tests reach it.
     */
    fun shortGestureMinDistancePx(keyDiagonalPx: Float, oneUnitDiagonalPx: Float = keyDiagonalPx): Float {
        val percentMin = short_gesture_min_distance.toPx(keyDiagonalPx)
        if (!(keyDiagonalPx > oneUnitDiagonalPx)) return percentMin
        val oneUnitMin = short_gesture_min_distance.toPx(oneUnitDiagonalPx)
        val cap = if (swipe_dist_px > 0) maxOf(swipe_dist_px * 0.8f, oneUnitMin) else Float.MAX_VALUE
        return minOf(percentMin, cap)
    }

    /**
     * Maximum displacement (px) still counted as a short swipe on a key whose diagonal is
     * [keyDiagonalPx]. The same threshold defines "the pointer has left its starting key",
     * so the touch-move boundary test and the touch-up short/long decision cannot drift.
     */
    fun shortGestureMaxDistancePx(keyDiagonalPx: Float): Float =
        short_gesture_max_distance.toPx(keyDiagonalPx)

    companion object {
        /** The single definition of "this theme is resolved at runtime". */
        @JvmStatic
        fun isRuntimeThemeName(name: String): Boolean =
            name.startsWith("decorative_") || name.startsWith("custom_") ||
                name.startsWith(tribixbite.cleverkeys.theme.KeyboardLooks.ID_PREFIX) ||
                name.startsWith(tribixbite.cleverkeys.theme.EmbeddedThemes.ID_PREFIX)
    }
}
