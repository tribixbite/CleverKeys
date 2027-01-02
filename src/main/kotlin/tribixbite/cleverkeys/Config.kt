package tribixbite.cleverkeys

import tribixbite.cleverkeys.swipe.SwipeEngineRouter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import tribixbite.cleverkeys.autocorrect.AutocorrectTuning
import tribixbite.cleverkeys.prefs.ConfigSnapshot
import tribixbite.cleverkeys.prefs.CustomExtraKeysPreference
import tribixbite.cleverkeys.prefs.ExtraKeysPreference
import tribixbite.cleverkeys.prefs.LayoutsPreference
import kotlin.math.roundToInt

/**
 * Single source of truth for all app default values. Every reader and writer — Config,
 * the Settings state and its loaders (SettingsActivity / SettingsPersistence), the backup
 * defaults table — references these constants rather than restating a literal; pinned by
 * DefaultsSingleDefinitionDriftTest.
 */
object Defaults {
    // Appearance
    // 2026-11-06: the CleverKeys look (follows light/dark, modern key shapes; KeyboardLooks
    // .cleverkeysLook) replaced "cleverkeysdark". A user who chose a theme keeps it; only an unset
    // `theme` pref takes the new default. The old XML themes stay selectable as before.
    const val THEME = tribixbite.cleverkeys.theme.KeyboardLooks.CLEVERKEYS
    // 2026-05-15: lowered from 30% to 27% — feels less cramped on most phones
    // and gives the input field more breathing room above.
    const val KEYBOARD_HEIGHT_PORTRAIT = 27
    const val KEYBOARD_HEIGHT_LANDSCAPE = 40
    const val LABEL_BRIGHTNESS = 100
    const val KEYBOARD_OPACITY = 100  // #51: Must be fully opaque by default
    const val KEY_OPACITY = 100
    // 2026-05-15: lowered from 100 to 80 — a subtle transparency on the
    // activated/pressed state is more visually obvious as press feedback
    // than a pure color shift.
    const val KEY_ACTIVATED_OPACITY = 80
    /**
     * Key outline opacity, separate from [KEY_OPACITY] (the fill's) since 2026-11-10; an upgrade
     * starts at its key opacity ([KeyBorderOpacityMigration]) so nothing it draws changes.
     */
    const val KEY_BORDER_OPACITY = 100
    const val CHARACTER_SIZE = 1.18f
    // #133: Secondary-key (flick) label size as fraction of key height.
    // Exposed so a preference can scale it independently of the primary label.
    const val SUBLABEL_TEXT_SIZE_FACTOR = 0.22f
    // #133: User-facing multiplier on the secondary-label size. 1.0 = unchanged
    // (keeps the historic SUBLABEL_TEXT_SIZE_FACTOR ratio). Lets users shrink
    // crowded flick labels or enlarge them independently of the primary label.
    const val SECONDARY_LABEL_SIZE_SCALE = 1.0f
    /** Primary label size as a fraction of key height (not a preference; L12 names it). */
    const val LABEL_TEXT_SIZE_FACTOR = 0.33f
    const val KEY_VERTICAL_MARGIN = 1.5f
    const val KEY_HORIZONTAL_MARGIN = 2.0f
    const val BORDER_CONFIG = false
    /** Appearance → "Show gesture hints on familiar looks": off = a look decides its legends. */
    const val LOOK_SHOW_HINTS = false
    /** Looks draw their product's key-press preview (LookPreviewPolicy); on by default. */
    const val LOOK_KEY_PREVIEW = true
    /** Looks that print the language on the space bar (Samsung-style) do so; on by default. */
    const val LOOK_SPACE_LANGUAGE = true
    /**
     * The scene looks' backdrops move (AuroraMotion: CleverKeys Aurora, Meadow, Stream, River
     * rocks, Forest, Snow, Beach). On by default (maintainer 2026-11-10: the app ships with a
     * plain static theme, so only someone who picks a scene sees motion); battery cost measured
     * in memory/todo.md (Scenes, eighth round).
     */
    const val LOOK_BACKDROP_MOTION = true
    /** How the moving backdrops move (SceneMotionTuning): speed, intensity, twinkle, percent. */
    const val LOOK_MOTION_SPEED = tribixbite.cleverkeys.theme.SceneMotionTuning.DEFAULT_SPEED_PERCENT
    const val LOOK_MOTION_INTENSITY = tribixbite.cleverkeys.theme.SceneMotionTuning.DEFAULT_INTENSITY_PERCENT
    const val LOOK_MOTION_TWINKLE = tribixbite.cleverkeys.theme.SceneMotionTuning.DEFAULT_TWINKLE_PERCENT
    /** The pause after the last key press or swipe (ms) and the idle timeout (s) of the motion. */
    const val LOOK_MOTION_RESUME_MS = tribixbite.cleverkeys.theme.SceneMotionTuning.DEFAULT_RESUME_MS
    const val LOOK_MOTION_IDLE_S = tribixbite.cleverkeys.theme.SceneMotionTuning.DEFAULT_IDLE_SECONDS
    /** Frames per second of the moving scenes (0 = each scene's own) and the display-hardware blend. */
    const val LOOK_MOTION_FPS = tribixbite.cleverkeys.theme.SceneMotionTuning.DEFAULT_FPS
    const val LOOK_SCENE_OVERLAY = tribixbite.cleverkeys.theme.SceneMotionTuning.DEFAULT_OVERLAY
    /** Paint the soft backdrops (aurora, stream, snow) at full resolution; off: half, a quarter of the memory. */
    const val LOOK_SCENE_CRISP = false
    const val LOOK_SCENE_TRUE_BLACK = tribixbite.cleverkeys.theme.SceneMotionTuning.DEFAULT_TRUE_BLACK
    const val CUSTOM_BORDER_RADIUS = 0
    const val CUSTOM_BORDER_LINE_WIDTH = 0

    // Layout
    const val SHOW_NUMPAD = "never"
    const val NUMPAD_LAYOUT = "default"
    const val NUMBER_ROW = "no_number_row"
    const val NUMBER_ENTRY_LAYOUT = "pin"
    // Scale numeric keyboards (PIN/numpad) to fill full keyboard height
    const val SCALE_NUMPAD_HEIGHT = true
    // Split keyboard (SplitKeyboardMode): on wide foldables, not on tablets.
    const val SPLIT_KEYBOARD = "foldables"
    const val SPLIT_REPEAT_MIDDLE_KEYS = true

    // Margin settings (percentages of screen dimension)
    // Bottom margin as % of screen height
    const val MARGIN_BOTTOM_PORTRAIT = 0      // No bottom margin
    const val MARGIN_BOTTOM_LANDSCAPE = 0     // No bottom margin
    // Left/Right margins as % of screen width
    const val MARGIN_LEFT_PORTRAIT = 1        // ~1% of screen width
    const val MARGIN_LEFT_LANDSCAPE = 5       // ~5% of screen width
    const val MARGIN_RIGHT_PORTRAIT = 1       // ~1% of screen width
    const val MARGIN_RIGHT_LANDSCAPE = 5      // ~5% of screen width

    // Legacy compatibility: old dp-based settings used these names
    // HORIZONTAL_MARGIN_PORTRAIT = 3dp, HORIZONTAL_MARGIN_LANDSCAPE = 28dp
    @Deprecated("Use MARGIN_LEFT_* and MARGIN_RIGHT_* instead")
    const val HORIZONTAL_MARGIN_PORTRAIT = 3
    @Deprecated("Use MARGIN_LEFT_* and MARGIN_RIGHT_* instead")
    const val HORIZONTAL_MARGIN_LANDSCAPE = 28

    // Input behavior
    const val VIBRATE_CUSTOM = false
    const val VIBRATE_DURATION = 20
    // Master haptic toggle - when false, disables ALL vibration/haptic feedback
    const val HAPTIC_ENABLED = true
    // Per-event haptic feedback (all enabled by default, but only if HAPTIC_ENABLED is true)
    const val HAPTIC_KEY_PRESS = true
    const val HAPTIC_PREDICTION_TAP = true
    const val HAPTIC_TRACKPOINT_ACTIVATE = true
    const val HAPTIC_LONG_PRESS = true
    // 2026-05-15: enabled by default — the swipe-completion haptic confirms
    // word recognition, which teaches new users the gesture worked. The
    // "distracting" concern is best handled per-user via the toggle.
    const val HAPTIC_SWIPE_COMPLETE = true
    const val LONGPRESS_TIMEOUT = 600
    const val LONGPRESS_INTERVAL = 25
    const val KEYREPEAT_ENABLED = true
    // 2026-05-15: changed default to true — letter auto-repeat is rarely
    // useful and frequently surprising; modern keyboards (Gboard, SwiftKey)
    // don't repeat letters on long-press. #81: backspace + nav keys still repeat.
    const val KEYREPEAT_BACKSPACE_ONLY = true
    const val DOUBLE_TAP_LOCK_SHIFT = true
    const val AUTOCAPITALISATION = true
    const val SWITCH_INPUT_IMMEDIATE = false
    // #139: OFF keeps the editor-driven Enter/action swap (Send/Search on the Enter key).
    // ON makes Enter insert a newline in multi-line fields; see EditorInfoHelper.shouldSwapEnterActionKey.
    const val ENTER_ALWAYS_NEWLINE = false
    const val SMART_PUNCTUATION = true
    // An opening mark (`(` `"` `'` `$` `@` …) typed straight after a swiped or chosen word gets a
    // space before it (SmartAutoSpace Feature C, maintainer 2026-11-07).
    const val SPACE_BEFORE_OPENING_PUNCTUATION = true

    // Gesture settings
    const val SWIPE_DIST = "23"
    const val SWIPE_DIST_FALLBACK = 23f
    const val SLIDER_SENSITIVITY = "30"
    /** Numeric fallback when the stored `slider_sensitivity` string does not parse (L12). */
    const val SLIDER_SENSITIVITY_FALLBACK = 30f
    const val TAP_DURATION_THRESHOLD = 150
    const val DOUBLE_SPACE_TO_PERIOD = true
    const val DOUBLE_SPACE_THRESHOLD = 500
    /**
     * Path a gesture must trace before it can be a word, % of a one-unit key's WIDTH
     * (`swipe_min_distance_percent`). Was `swipe_min_distance`, 72 raw px (robustness audit
     * 2026-12-10, F3): 0.67 key widths at 1080 px, 1.0 at 720 px, 0.5 at 1440 px. 67 % is those
     * 72 px on the reference 108 px key ([SwipeMinDistance]).
     */
    const val SWIPE_MIN_DISTANCE_PERCENT = 67
    // 2026-05-15: lowered from 38px to 15px — 38 is too conservative for
    // narrow keys on compact keyboards; many short strokes weren't catching.
    const val SWIPE_MIN_KEY_DISTANCE = 15f
    const val SWIPE_MIN_DWELL_TIME = 7
    const val SWIPE_NOISE_THRESHOLD = 1.26f
    const val SWIPE_HIGH_VELOCITY_THRESHOLD = 1000f
    const val SLIDER_SPEED_SMOOTHING = 0.6f  // Slightly more responsive smoothing
    const val SLIDER_SPEED_MAX = 6.0f  // Higher max for faster long-distance cursor movement

    // Short gestures
    const val SHORT_GESTURES_ENABLED = true
    const val SHORT_GESTURE_MIN_DISTANCE = 28
    /**
     * Short/long boundary, % of key diagonal. 140 since 2026-12-13 (was 141): the F2 plan
     * (`docs/plans/2026-12-12-f2-north-subkey-plan.md` §D.5) measured word swipes typing a subkey
     * multiply about elevenfold from here to 200 %, so this is now the slider's top as well.
     */
    const val SHORT_GESTURE_MAX_DISTANCE = 140
    /**
     * GH #147/#87 "short swipes only": every gesture past the short-gesture MINIMUM resolves
     * to its direction's subkey, whatever its length; word swipes are off while it is on.
     * OFF by default, so the short/long boundary behaves exactly as before.
     */
    const val SHORT_SWIPES_ONLY = false

    // Hold-then-select subkey popover (docs/specs/subkey-popover.md). ON, upgrades included;
    // an upgrade whose letter keys repeat is seeded OFF once by SubkeyPopoverMigration (config v5).
    const val SUBKEY_POPOVER_ENABLED = true
    /** Neutral-zone size as % of the key's width / height; releasing inside it does nothing. */
    const val SUBKEY_POPOVER_NEUTRAL_WIDTH = 60
    const val SUBKEY_POPOVER_NEUTRAL_HEIGHT = 60
    const val SUBKEY_POPOVER_NEUTRAL_MIN = 20
    const val SUBKEY_POPOVER_NEUTRAL_MAX = 150

    // Selection-delete mode (backspace swipe+hold)
    const val SELECTION_DELETE_VERTICAL_THRESHOLD = 40  // % of key height - must exceed to trigger vertical
    const val SELECTION_DELETE_VERTICAL_SPEED = 0.4f    // Speed multiplier for vertical (slower than horizontal)
    /**
     * GH #190: how finger movement drives the selection. [SELECTION_DELETE_MODE_SPEED] (the
     * historical behaviour) is a rate-controlled joystick; [SELECTION_DELETE_MODE_FOLLOW]
     * makes the selection length proportional to the finger's travel from the activation
     * point, so moving back shrinks it (HeliBoard/FlorisBoard style).
     */
    const val SELECTION_DELETE_MODE_SPEED = "speed"
    const val SELECTION_DELETE_MODE_FOLLOW = "follow"
    const val SELECTION_DELETE_MODE = SELECTION_DELETE_MODE_SPEED
    /** GH #190: finger travel (dp) per selected character in follow-finger mode. */
    const val SELECTION_DELETE_STEP_DP = 12

    // Swipe trail
    const val SWIPE_TRAIL_ENABLED = true
    const val SWIPE_TRAIL_EFFECT = "sparkle"
    const val SWIPE_TRAIL_COLOR = 0xFFC0C0C0.toInt() // Silver
    const val SWIPE_TRAIL_WIDTH = 8.0f
    const val SWIPE_TRAIL_GLOW_RADIUS = 6.0f

    // Swipe decoding - core parameters

    // Swipe decoding - beam tuning
    // NOTE: These MUST match the working defaults in BeamSearchEngine.kt
    // 2026-05-15: increased from 1.0 to 1.4 — favors longer candidate words
    // slightly. Empirically catches more complete swiped words than the
    // pure-linear normalization on average input.
    /**
     * Signed percent of ONE KEY ROW to shift raw touch Y before decoding. 0 = disabled.
     *
     * Zero deliberately. The pre-2026-08-18 neural engine defaulted this to 12.5% ("users touch
     * ~74 px above key centre"), but no measurement of that figure exists anywhere in this
     * repo's history, and CTC's 89.31 top-1 was measured on UNCORRECTED traces — so a nonzero
     * default would move input off the distribution the shipped model learned. Raise it only
     * behind a device-trace A/B.
     */
    const val FINGER_OCCLUSION_OFFSET = 0

    const val SWIPE_SMOOTHING_WINDOW = 3        // Points for moving average smoothing (1 = disabled, 3 = optimal)

    // Language-specific prefix boost (for non-English primary languages)


    // Word prediction
    const val CONTINUOUS_SWIPE_ENABLED = false
    const val SWIPE_TYPING_ENABLED = true
    const val SWIPE_ON_PASSWORD_FIELDS = false  // #39: Reenable swipe typing on password fields
    const val WORD_PREDICTION_ENABLED = true
    const val SUGGESTION_BAR_OPACITY = 80
    const val SHOW_EXACT_TYPED_WORD = true  // #42: Show exact typed string as tap-to-add-to-dictionary option
    const val CONTEXT_AWARE_PREDICTIONS_ENABLED = true
    const val PERSONALIZED_LEARNING_ENABLED = true
    // Default ON since 2026-09-26 (maintainer decision): the shipped static tier works with
    // on-device learning off, so next-word no longer depends on an opt-in the user may never
    // make. Installs with an explicit stored `false` keep it; unset installs get ON.
    const val NEXT_WORD_PREDICTION_ENABLED = true
    const val CONTEXT_SOURCE = "both" // both | learned_only | static_only (audit §3.2-2)
    const val PERSONALIZATION_WEIGHT = 1.0f // 0=off … 2=double (audit §3.2-1)
    const val PERSONALIZATION_MAX_WORDS = 5000 // learned-vocabulary size cap (least-value rolling eviction)
    const val LEARNING_AGGRESSION = "BALANCED"
    const val PREDICTION_CONTEXT_BOOST = 0.5f
    const val PREDICTION_FREQUENCY_SCALE = 100.0f

    // Autocorrect
    const val AUTOCORRECT_ENABLED = true
    // 2026-05-15: lowered from 3 to 2 — 2-char typos (e.g. "th" → "the")
    // are common and worth correcting.
    const val AUTOCORRECT_MIN_WORD_LENGTH = 2
    // 2026-05-15: lowered from 0.67 to 0.65 — slightly more permissive
    // character-match threshold; catches a few more typos without
    // noticeably increasing false-positive corrections.
    const val AUTOCORRECT_CHAR_MATCH_THRESHOLD = 0.65f
    const val AUTOCORRECT_MIN_FREQUENCY = 100
    const val AUTOCORRECT_MAX_LENGTH_DIFF = 2
    // 2026-05-15: lowered from 1 to 0 — no required prefix match. The
    // beam-candidate ranker still prefers same-prefix corrections, but
    // we no longer hard-require even the first character to match.
    const val AUTOCORRECT_PREFIX_LENGTH = 0
    const val AUTOCORRECT_MAX_BEAM_CANDIDATES = 3
    const val SWIPE_FINAL_AUTOCORRECT_ENABLED = true

    // Autocorrect tuning (2026-10-18; `autocorrect/AutocorrectTuning.kt`, eval
    // docs/eval/2026-10-18-channel-autocorrect-ranking.md). Each band default is the constant
    // that shipped before it was a setting; their calibration notes live on the WordPredictor
    // constants they name.
    /**
     * `band` (score band, then frequency) or `channel` (edit cost + λ · rank). `channel` since
     * 2026-10-19: round-2 TEST passed T1–T5 and failed only T6 (Hebrew HE-adj, 42 distinct breaks
     * against an inherited absolute ceiling, net +270); the maintainer overrode T6
     * (eval doc §6).
     */
    const val AUTOCORRECT_RANKING = "channel"
    const val AUTOCORRECT_BAND_GAP = WordPredictor.SCORE_TIEBREAK_GAP
    const val AUTOCORRECT_TRANSPOSITION_PENALTY = WordPredictor.TRANSPOSITION_PENALTY
    const val AUTOCORRECT_MIN_EXACT_RATIO = WordPredictor.MIN_SAME_LENGTH_EXACT_RATIO
    const val AUTOCORRECT_MAX_SUBSTITUTIONS = WordPredictor.MAX_SAME_LENGTH_SUBSTITUTIONS
    const val AUTOCORRECT_LENGTH_EDIT_BUDGET = WordPredictor.LENGTH_DIFF_ED_BUDGET
    const val AUTOCORRECT_DROPPED_DOUBLE_ENABLED = true
    const val AUTOCORRECT_DROPPED_DOUBLE_MARGIN = WordPredictor.DROPPED_DOUBLE_MARGIN_STEPS
    const val AUTOCORRECT_ELONGATION_COLLAPSE_ENABLED = true
    const val AUTOCORRECT_INFLECTION_GUARD_ENABLED = true
    const val AUTOCORRECT_INFLECTION_GUARD_MIN_STEM = 4
    // Channel weights: the round-2 DEV choice (eval doc §4; soundness check 0 mismatches). It is
    // also the §3.4 opt-in fallback, so these hold whichever ranking is the default.
    const val AUTOCORRECT_CHANNEL_DISTANCE_COST = 2.0f
    const val AUTOCORRECT_CHANNEL_INDEL_COST = 1.5f
    const val AUTOCORRECT_CHANNEL_DOUBLE_COST = 1.0f
    const val AUTOCORRECT_CHANNEL_TRANSPOSITION_COST = 1.2f
    const val AUTOCORRECT_CHANNEL_FREQUENCY_WEIGHT = 0.005f
    /**
     * δ: extra cost of deleting onto a word of ≤ 2 letters, applied within
     * [AUTOCORRECT_CHANNEL_SHORT_DELETION_SCOPE]. 0.5 since round 4 (eval doc §11–§12: fresh HE-adj3
     * +86 distinct, 0 breaks; English outputs identical on 35,825 inputs).
     */
    const val AUTOCORRECT_CHANNEL_SHORT_DELETION_COST = 0.5f
    /** Where δ applies: `hebrew` (Hebrew-script words only) or `all` (round 4, eval doc §11). */
    const val AUTOCORRECT_CHANNEL_SHORT_DELETION_SCOPE = "hebrew"
    /**
     * κ: largest edit cost a correction may have; 10 (the slider's top) = off. 3.0 since round 5
     * (eval doc §13–§15: on TEST, 43.8 % of valid unlisted words protected, GTC −0.98 %, S-adj 0).
     */
    const val AUTOCORRECT_CHANNEL_MAX_CORRECTION_COST = 3.0f
    /** β: cost discount of a contraction alias key (round 2, eval doc §3.1). */
    const val AUTOCORRECT_CHANNEL_ALIAS_BONUS = 0.25f
    /** γ (round 2 choice 1.0); 10, the slider's top, means "always keep", the band ranking's guard. */
    const val AUTOCORRECT_CHANNEL_INFLECTION_COST = 1.0f
    /**
     * ρ: cost of believing a typed word is unfinished (`tomorr` → kept, not `timor`); 10 (the
     * slider's top) = off. 1.5 since round 6 (eval doc §16–§18: on TEST 43 % of hijacked unfinished
     * words kept; GTC −7 of 4,883 right targets, S-adj −3 of 5,075 words).
     */
    const val AUTOCORRECT_CHANNEL_COMPLETION_COST = 1.5f
    /**
     * Shortest typed word ρ applies to (round 6 choice 3, eval doc §17). Not a setting: L = 3, 4
     * and 5 were within 10 % of each other on DEV.
     */
    // TODO(2026-10-27): expose as a Ranking & Tuning slider if a user ever needs it (2 strings × 22 files).
    const val AUTOCORRECT_CHANNEL_COMPLETION_MIN_LENGTH = 3
    /**
     * "Unfinished words" (round 7, eval doc §19): `keep` = rule ρ (the default, maintainer
     * decision 2026-10-29), `off` = no ρ step. `complete` (rule C7) failed round 7's DEV gates and
     * is not offered (§19.5).
     */
    const val AUTOCORRECT_UNFINISHED_WORD_MODE = "keep"
    // Rule C7's constants (eval doc §19.1), used only by the unoffered `complete` seam. Round 7's
    // DEV admitted no configuration, so none was chosen; they sit at the grid's most conservative
    // corner (μ 64, G 3, L₂ 5, flags off).
    /** L₂: shortest typed word "Complete the word" finishes. */
    const val AUTOCORRECT_COMPLETE_MIN_LENGTH = 5
    /** G: most letters a completion may add. */
    const val AUTOCORRECT_COMPLETE_MAX_GAP = 3
    /** μ: rank steps the best completion must lead the second by. */
    const val AUTOCORRECT_COMPLETE_MARGIN = 64f
    /** Flag B: also finish a word kept for want of a correction (no candidate, κ, floor). */
    const val AUTOCORRECT_COMPLETE_WHEN_UNCORRECTED = false
    /** Flag W: also replace a winner that is itself a rarer completion. */
    const val AUTOCORRECT_COMPLETE_OVER_COMPLETION = false

    // Issue #72: Auto-capitalize "I" and its contractions
    // When enabled, automatically capitalizes "i", "i'm", "i'll", "i'd", "i've"
    const val AUTOCAPITALIZE_I_WORDS = true
    const val SWIPE_FUZZY_MATCH_MODE = "edit_distance"
    const val SWIPE_PREDICTION_SOURCE = 80
    const val SWIPE_COMMON_WORDS_BOOST = 1.0f
    const val SWIPE_TOP5000_BOOST = 1.0f
    const val SWIPE_RARE_WORDS_PENALTY = 1.0f

    // Clipboard
    // Issue #71: Made defaults more robust to prevent TransactionTooLargeException
    // Android Binder has ~1MB limit; conservative defaults prevent crashes
    const val CLIPBOARD_HISTORY_ENABLED = true
    // History limit: 0 = unlimited (no pruning), >0 = max entry count.
    // applySizeLimit() skips when limit <= 0. SettingsActivity slider: 0..500 where 0 = "Unlimited".
    // Backup/restore preserves the raw int (0 for unlimited). DO NOT add "limit > 0" guards that
    // would break unlimited — always use "limit > 0" as the conditional, never "limit >= 0".
    // 2026-05-15: changed default from "50" to "0" (unlimited). Power users
    // hit 50 entries quickly; size pressure is governed by per-item size +
    // total size limits instead. The slider still allows 1..500 if a user
    // wants a count cap.
    const val CLIPBOARD_HISTORY_LIMIT = "0"
    const val CLIPBOARD_HISTORY_LIMIT_FALLBACK = 0
    const val CLIPBOARD_PANE_HEIGHT_PERCENT = 30
    // 2026-05-15: raised from 256 to 512. Android Binder IPC caps at ~1MB
    // so 512 still leaves headroom for the framing+envelope overhead;
    // modern devices comfortably handle larger pastes (long articles,
    // formatted text). The slider lets the user push to 1024 if needed.
    const val CLIPBOARD_MAX_ITEM_SIZE_KB = "512"
    const val CLIPBOARD_MAX_ITEM_SIZE_KB_FALLBACK = 512
    const val CLIPBOARD_LIMIT_TYPE = "count"  // "count" or "size"
    const val CLIPBOARD_SIZE_LIMIT_MB = "5"
    const val CLIPBOARD_SIZE_LIMIT_MB_FALLBACK = 5
    const val CLIPBOARD_EXCLUDE_PASSWORD_MANAGERS = true  // Skip clipboard from password managers
    // Duration: -1 = never expire (Long.MAX_VALUE expiry), >=0 = minutes until auto-deletion.
    // When -1, cleanupExpiredEntries() is skipped entirely; rescueExpiredEntries() runs instead.
    // SettingsActivity auto-links: setting "Never expire" also sets count to unlimited (0).
    const val CLIPBOARD_HISTORY_DURATION = "-1"
    const val CLIPBOARD_HISTORY_DURATION_FALLBACK = -1
    const val CLIPBOARD_RESPECT_SENSITIVE_FLAG = true  // #86: Respect Android 13+ IS_SENSITIVE flag
    // F-8 (surfaced 2026-09-08): media capture toggle + size cap, historic v4 defaults
    const val CLIPBOARD_MEDIA_ENABLED = true
    const val CLIPBOARD_MAX_MEDIA_SIZE_MB = 10
    // v4 clipboard tab/display toggles (audit M3, 2026-10-20: these were literal `false`/`true`
    // in Config, SettingsPersistence, SettingsDefaults and SettingsResetPolicy).
    const val CLIPBOARD_TEXT_ONLY = false      // Hide media entries from all tabs
    const val CLIPBOARD_PINNED_ENABLED = true  // Show the pinned tab
    const val CLIPBOARD_TODO_ENABLED = true    // Show the todo tab
    // GH #175(2): a horizontal swipe on a clipboard row deletes it from that tab (5 s Undo).
    const val CLIPBOARD_SWIPE_DELETE_ENABLED = true
    // #156 PROCESS_TEXT "Private copy" entry: the selection-toolbar item is opt-in, its
    // confirmation toast opt-out (were literals in six readers, audit 2026-10-20 leftover).
    const val CLIPBOARD_PRIVATE_COPY_TOOLBAR_ENABLED = false
    const val CLIPBOARD_PRIVATE_COPY_TOAST_ENABLED = true
    // URL sanitization (Chunk 3). All three transforms default OFF; the system-clipboard
    // write-back defaults ON because it only acts when a transform is on AND changed a URL.
    const val CLIPBOARD_SANITIZE_LINKS_ENABLED = false
    const val CLIPBOARD_EMBED_ENRICH_ENABLED = false
    const val CLIPBOARD_CUSTOM_RULES_ENABLED = false
    const val CLIPBOARD_SANITIZE_SYSTEM_CLIPBOARD = true

    // I-7 (2026-09-08): the default-IME reminder is on by default (honest default —
    // prompting enabled); the Settings "reminder" switch is the don't-ask-again affordance.
    const val IME_DEFAULT_PROMPT_ENABLED = true

    // GIF Panel — opt-in, off by default, zero data shipped in APK
    const val GIF_ENABLED = false           // Master toggle — enables GIF key + pane
    // On-device voice input (docs/specs/voice-input.md). OFF until the user opts in: turning it on
    // is the only moment the microphone permission is requested (maintainer decision 2026-10-29).
    const val VOICE_INPUT_ENABLED = false
    const val GIF_THUMBNAIL_COLUMNS = 3     // Grid columns in GIF picker

    // Common password manager package names (for clipboard exclusion)
    val PASSWORD_MANAGER_PACKAGES = setOf(
        // Bitwarden
        "com.x8bit.bitwarden",
        // 1Password
        "com.onepassword.android",
        "com.agilebits.onepassword",
        // LastPass
        "com.lastpass.lpandroid",
        // Dashlane
        "com.dashlane",
        // KeePass variants
        "keepass2android.keepass2android",
        "keepass2android.keepass2android_nonet",
        "com.kunzisoft.keepass.free",
        "com.kunzisoft.keepass.pro",
        "com.kunzisoft.keepass.libre",  // #86: KeePassDX Libre (F-Droid)
        "de.slackspace.openkeepass",
        // Enpass
        "io.enpass.app",
        // NordPass
        "com.nordpass.android.app.password.manager",
        // RoboForm
        "com.siber.roboform",
        // Keeper
        "com.callpod.android_apps.keeper",
        // Proton Pass
        "proton.android.pass",
        // SafeInCloud
        "com.safeincloud",
        // mSecure
        "com.msecure",
        // Zoho Vault
        "com.zoho.vault",
        // Sticky Password
        "com.stickypassword.android",
        // #86: Browser-based password managers (when copying credentials)
        // Google/Chrome password manager
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        // Microsoft Edge password manager
        "com.microsoft.emmx",
        // Samsung Pass
        "com.samsung.android.samsungpass",
        // Firefox password manager
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "org.mozilla.fenix"  // Firefox Nightly
    )

    // Multi-language
    const val ENABLE_MULTILANG = false
    const val PRIMARY_LANGUAGE = "en"
    /** `pref_secondary_language`; [LanguageDisplayNames.NONE] = no secondary language (M10). */
    const val SECONDARY_LANGUAGE = LanguageDisplayNames.NONE
    /** v1.2.0 quick-toggle alternates (`pref_primary_language_alt` / `pref_secondary_language_alt`). */
    const val PRIMARY_LANGUAGE_ALT = "es"
    const val SECONDARY_LANGUAGE_ALT = LanguageDisplayNames.NONE
    const val AUTO_DETECT_LANGUAGE = true
    const val LANGUAGE_DETECTION_SENSITIVITY = 0.6f
    const val SECONDARY_PREDICTION_WEIGHT = 0.9f  // v1.1.94: Multiplier for secondary dictionary predictions
    /**
     * D2: Swiss German spelling (`ss` for `ß`, [SwissSpelling]). The STATIC default; a device
     * whose system languages include de-CH / de-LI gets it seeded on the first time German is
     * served ([LanguagePrefs.seedGermanSwissSpelling]).
     */
    const val GERMAN_SWISS_SPELLING = false

    // ONNX Runtime settings
    const val ONNX_XNNPACK_THREADS = 2  // Default to 2 (optimal for most ARM devices)

    // Debug
    const val DEBUG_ENABLED = false
    // The "Swipe Debug Log" switch. It keeps its historical key; since 2026-12-27 it no longer puts
    // scores in the suggestion bar (SUGGESTION_BAR_SCORES does).
    const val SWIPE_SHOW_DEBUG_SCORES = false
    // Opt-in ranking score under each suggestion
    const val SUGGESTION_BAR_SCORES = false
    // Opt-in per-suggestion origin markers (pipeline transparency, audit §2.3 Tier 2)
    const val SUGGESTION_PROVENANCE_MARKERS = false
    const val SWIPE_DEBUG_DETAILED_LOGGING = false
    const val CUSTOM_TERMINAL_PACKAGES = ""
    // WP9 R-1 step 6: UNIFIED_SWIPE_PIPELINE (the step-4 QA escape hatch) was removed — the
    // SuggestionHandler pipeline is the only one; the pref key is in DEPRECATED_KEYS.
    // WP9 R-1 step 7 (v1.2): swipe prediction engine mode — "ctc" (default: CTC trie-beam
    // on Latin layouts for the validated languages, geometric everywhere else) or
    // "geometric" (SHARK2 on all layouts). The "neural"/"hybrid" modes were removed with
    // the neural engine on 2026-08-18; `SwipeEngineRouter.Mode.fromPref` maps those (and
    // any other legacy/imported string) onto the default. Settings → Swipe Typing →
    // Prediction Engine.
    const val SWIPE_ENGINE_MODE = "ctc"
    // Full Geometric Settings — the three user-tunable geo knobs (defaults MUST equal
    // GeometricEngineConfig's; the rest of the engine's 28 knobs stay code-only because
    // they are calibrated against the spec's measured accuracy floors).
    const val GEO_MAX_RESULTS = 10           // ranked candidates emitted (bar length)
    const val GEO_FREQUENCY_WEIGHT = 0.12f   // λ_f: common-words vs shape-fidelity bias
    const val GEO_ENDPOINT_INSET_KW = 0.30f  // sloppy start/end tolerance (key-widths)
    // CTC engine (G5) — commit-phase trie-beam width. 100 is the width every
    // CleverKeys-ML campaign-2 validation number was decoded at; wider buys little
    // (the beam is Viterbi-max over a 26-ary trie) and costs linear CPU per swipe.
    const val CTC_BEAM_WIDTH = 100

    /**
     * Rescore the swipe slate with the learned bigram/trigram context signal.
     *
     * **Default OFF, and it must stay OFF until the offline replay harness produces evidence**
     * (docs/specs/ctc-context-rescoring-and-tunables.md §7.3: net top-1 gain with promotion
     * errors well under errors fixed). Flipping this default is an evidence-gated release
     * decision, not a code change.
     *
     * Turning it on is inert for a user who has learned nothing: every context boost is then
     * 1.0, and `SwipeContextRescorer` reproduces the engine's own ranking exactly.
     */
    const val SWIPE_CONTEXT_RESCORING = false
    const val AUTO_SPACE_AFTER_SUGGESTION = true  // Add trailing space after selecting suggestion
    const val AUTO_SPACE_BEFORE_SUGGESTION = true  // Add leading space before tapped suggestion
    const val BACKSPACE_UNDO_SWIPE = true  // Backspace after swipe deletes entire swiped word
    const val BACKSPACE_UNDO_AUTOCORRECT = true  // #110: Backspace after autocorrect reverts to original word
    // 2026-11-22 (maintainer): in text with `&key=value` pairs (a link's query or not), Delete
    // word removes one pair per press (UrlQueryDelete).
    const val DELETE_WORD_URL_PAIRS = true

    // Privacy
    const val PRIVACY_COLLECT_SWIPE = false
    const val PRIVACY_COLLECT_PERFORMANCE = false
    const val PRIVACY_COLLECT_ERRORS = false
    // MASTER on-device learning gate (Task A, 2026-08-06): opt-OUT switch that
    // short-circuits ALL typing-behavior learning (bigram/trigram context LM,
    // personalization vocabulary, selection adaptation, swipe-ML collection)
    // at the write layer. Default OFF since v2.0: fresh installs learn nothing
    // until the user opts in. UPGRADING installs are seeded an explicit `true`
    // by the v4 migration (LearningMigration) — their pre-2.0 behavior was
    // learning-on via the old defaults, and an upgrade must not silently change
    // what the keyboard does. Learning remains on-device only and clearable.
    const val ON_DEVICE_LEARNING_ENABLED = false

    // Use of ALREADY-learned data (learning-toggle audit G3, maintainer decision 2026-11-29).
    // "Learn From My Typing" and the per-model learn switches decide what is WRITTEN; these four
    // decide what is READ, independently of them, so a user who learned, then turned learning
    // off, keeps the benefit. Next-word = the learned next-word tier; completions = prefix
    // completions, autocorrect and swipe rescoring. In a private (incognito) field the
    // *_INCOGNITO switch must be on as well (default OFF: nothing personal on a possibly shared
    // screen). Password fields never read learned data. See [LearningGate.canReadLearned].
    const val NEXT_WORD_USE_LEARNED = true
    const val COMPLETIONS_USE_LEARNED = true
    const val NEXT_WORD_USE_LEARNED_INCOGNITO = false
    const val COMPLETIONS_USE_LEARNED_INCOGNITO = false

    // Accessibility
    const val STICKY_KEYS_ENABLED = false
    const val STICKY_KEYS_TIMEOUT = 5000
    const val VOICE_GUIDANCE_ENABLED = false
}

/**
 * Validated ranges of the three user-tunable geometric-engine knobs — the SINGLE source of
 * truth shared by the settings sliders ([GeometricSettingsActivity]) and the defensive clamps
 * in `swipe.GeometricEngineAdapter`.
 *
 * WP9 audit m-2 (2026-08-11): the adapter previously clamped far wider (1..32 / 0..1 / 0..2)
 * than the sliders allow, so a hand-edited or imported settings backup could push the engine
 * into un-validated territory (values the UI can neither display nor undo — e.g. a frequency
 * weight of 1.0 that drowns shape fidelity). Both sides now read these constants, so widening
 * a slider automatically widens the clamp and the two can never drift apart again.
 *
 * The bounds themselves are the spec's calibrated envelope: candidate count stays inside the
 * bar's usable depth, λ_f stays below the point where frequency out-votes shape, and the
 * endpoint inset stays under one key width.
 */
object GeoKnobRanges {
    /** Ranked candidates emitted per swipe (`geo_max_results`). */
    val MAX_RESULTS: IntRange = 3..15

    /** λ_f — common-words vs shape-fidelity bias (`geo_frequency_weight`). */
    val FREQUENCY_WEIGHT: ClosedFloatingPointRange<Float> = 0.0f..0.4f

    /** Sloppy start/end tolerance in key widths (`geo_endpoint_inset_kw`). */
    val ENDPOINT_INSET_KW: ClosedFloatingPointRange<Float> = 0.0f..0.8f

    /** Clamps a raw `geo_max_results` (pref/import/Config) into [MAX_RESULTS]. */
    fun clampMaxResults(value: Int): Int = value.coerceIn(MAX_RESULTS.first, MAX_RESULTS.last)

    /** Clamps a raw `geo_frequency_weight` into [FREQUENCY_WEIGHT]. */
    fun clampFrequencyWeight(value: Float): Float =
        value.coerceInFinite(FREQUENCY_WEIGHT, Defaults.GEO_FREQUENCY_WEIGHT)

    /** Clamps a raw `geo_endpoint_inset_kw` into [ENDPOINT_INSET_KW]. */
    fun clampEndpointInsetKw(value: Float): Float =
        value.coerceInFinite(ENDPOINT_INSET_KW, Defaults.GEO_ENDPOINT_INSET_KW)
}

/**
 * Shared per-key setting ranges (audit F-3/F-4/F-10/G-5, 2026-09-06 —
 * the [GeoKnobRanges] pattern applied to the keys whose ranges drifted).
 *
 * Each key's accepted range used to be restated in up to three places — the
 * settings slider, the import validator ([tribixbite.cleverkeys.backup.SettingsValidation])
 * and the Config read-site clamp — and they drifted independently: the
 * validator rejected values the UI legitimately produced (longpress_interval
 * 25..200 vs 5..100; character_size 0.5..2.0 vs 0.75..1.5;
 * custom_border_line_width 0..10 vs 0..5), the two clipboard_max_item_size_kb
 * floors disagreed (UI/state 64 vs Config 1), the slider allowed a 0%
 * space-slider sensitivity that divides by zero in Pointers.Sliding, and
 * clipboard_history_limit's 0..500 bound never ran for its canonical string
 * form. This object is the single source of truth; `SettingsRangeDriftTest`
 * pins every consumer site.
 */
/**
 * The clipboard History limits as STORED in the app's settings (what Settings and a settings
 * import write): limit type, entry count, total size, per-item size. The one reader for both
 * `Config.refresh` and [ClipboardHistoryService], which reads the store directly because the
 * in-memory Config is refreshed only by the keyboard's preference listener: after a full restore
 * in a process without the keyboard (a new phone, the headless backup activity, Settings alone)
 * it still held the old limits, and the next capture was pruned by them (pre-tag review
 * 2026-11-25, follow-up to S8). The safe readers accept a value stored with any type (Settings
 * writes the three numbers as Int, the import table as String).
 */
data class ClipboardHistoryLimits(
    /** [LIMIT_TYPE_COUNT] or [LIMIT_TYPE_SIZE] (`clipboard_limit_type`). */
    val limitType: String,
    /** History entry cap, 0 = unlimited (`clipboard_history_limit`). */
    val maxEntries: Int,
    /** Total History size cap in MB, 0 = unlimited (`clipboard_size_limit_mb`). */
    val totalSizeMb: Int,
    /** Largest single clipping in KB (`clipboard_max_item_size_kb`). */
    val maxItemSizeKb: Int,
) {
    /** Whether History is pruned by total size rather than by entry count. */
    val bySize: Boolean get() = limitType == LIMIT_TYPE_SIZE

    companion object {
        const val LIMIT_TYPE_COUNT = "count"
        const val LIMIT_TYPE_SIZE = "size"

        /** The three numeric limits; their stored type is Int (b20be6218). */
        val NUMERIC_KEYS: List<String> = listOf("clipboard_history_limit", "clipboard_size_limit_mb", "clipboard_max_item_size_kb")

        /**
         * One-time repair (Fable review 2026-11-26, after b20be6218): an import from before that
         * commit stored the three limits as String. The readers accept that, but each read of a
         * String through the Int reader logs a type warning. Rewrite a numeric String as the Int
         * it says (trimmed), and REMOVE a non-numeric one, so its reader takes the default as it
         * already did, now explicitly. Synchronous `commit()`, so the next read sees Int. A no-op
         * (no write, no listener call) when every key is already Int or unset.
         *
         * @return the keys rewritten or removed
         */
        @JvmStatic
        fun rewriteStoredTextAsInt(prefs: SharedPreferences): List<String> {
            val all = prefs.all
            val text = NUMERIC_KEYS.mapNotNull { key -> (all[key] as? String)?.let { key to it } }
            if (text.isEmpty()) return emptyList()
            val editor = prefs.edit()
            for ((key, value) in text) {
                val number = value.trim().toIntOrNull()
                if (number != null) editor.putInt(key, number) else editor.remove(key)
            }
            editor.commit()
            return text.map { it.first }
        }

        @JvmStatic
        fun fromSettings(prefs: SharedPreferences): ClipboardHistoryLimits = ClipboardHistoryLimits(
            limitType = Config.safeGetString(prefs, "clipboard_limit_type", Defaults.CLIPBOARD_LIMIT_TYPE),
            // G-5: read-site clamp — pre-fix imports could have written out-of-range
            // (or negative) values that the string-form validator used to accept.
            // The three numbers are STORED as Int (the sliders, Reset All and an import write Int;
            // Note10+ r17, 2026-11-26: reading them as String logged a type warning on every
            // read). safeGetInt still takes the numeric String an older import left.
            maxEntries = Config.safeGetInt(prefs, "clipboard_history_limit", Defaults.CLIPBOARD_HISTORY_LIMIT_FALLBACK)
                .coerceIn(SettingsRanges.CLIPBOARD_HISTORY_LIMIT.first, SettingsRanges.CLIPBOARD_HISTORY_LIMIT.last),
            totalSizeMb = Config.safeGetIntIn(prefs, "clipboard_size_limit_mb",
                Defaults.CLIPBOARD_SIZE_LIMIT_MB_FALLBACK, SettingsRanges.CLIPBOARD_SIZE_LIMIT_MB),
            // F-10: same 64..1024 clamp as the Settings UI/state side (SettingsRanges) —
            // the old floor of 1 let an imported sub-64 value display as "64KB" while
            // the service enforced the raw value.
            maxItemSizeKb = Config.safeGetInt(prefs, "clipboard_max_item_size_kb", Defaults.CLIPBOARD_MAX_ITEM_SIZE_KB_FALLBACK)
                .coerceIn(SettingsRanges.CLIPBOARD_MAX_ITEM_SIZE_KB.first, SettingsRanges.CLIPBOARD_MAX_ITEM_SIZE_KB.last),
        )
    }
}

/**
 * The clipboard CAPTURE switches as STORED in the app's settings: whether History records at all,
 * the two exclusions and the media toggles. A sibling of [ClipboardHistoryLimits] for the same
 * reason (Fable audit 2026-11-26, 0498aa112 left these on Config): the in-memory Config is
 * refreshed only by the keyboard's preference listener, so History turned OFF by a restore in a
 * process without the keyboard kept capturing, and an exclusion the restore turned on did not
 * apply. The one reader for both `Config.refresh` and [ClipboardHistoryService].
 */
data class ClipboardCaptureSettings(
    /** History records clips at all (`clipboard_history_enabled`). */
    val historyEnabled: Boolean,
    /** Skip clips set while a password manager is in front (`clipboard_exclude_password_managers`). */
    val excludePasswordManagers: Boolean,
    /** #86: skip clips flagged `IS_SENSITIVE` on Android 13+ (`clipboard_respect_sensitive_flag`). */
    val respectSensitiveFlag: Boolean,
    /** v4: text-only History, no media capture (`clipboard_text_only`). */
    val textOnly: Boolean,
    /** v4: media capture on (`clipboard_media_enabled`). */
    val mediaEnabled: Boolean,
    /** Largest media clip in MB, clamped through [SettingsRanges.CLIPBOARD_MAX_MEDIA_SIZE_MB] (F-8). */
    val maxMediaSizeMb: Int,
) {
    /** Whether a media (non-text) clip may be captured at all. */
    val capturesMedia: Boolean get() = !textOnly && mediaEnabled

    /** [maxMediaSizeMb] in bytes, as `ClipboardMediaManager.saveMedia` takes it. */
    val maxMediaBytes: Long get() = maxMediaSizeMb * 1024L * 1024L

    companion object {
        @JvmStatic
        fun fromSettings(prefs: SharedPreferences): ClipboardCaptureSettings = ClipboardCaptureSettings(
            historyEnabled = Config.safeGetBoolean(prefs, "clipboard_history_enabled", Defaults.CLIPBOARD_HISTORY_ENABLED),
            excludePasswordManagers = Config.safeGetBoolean(
                prefs, "clipboard_exclude_password_managers", Defaults.CLIPBOARD_EXCLUDE_PASSWORD_MANAGERS),
            respectSensitiveFlag = Config.safeGetBoolean(
                prefs, "clipboard_respect_sensitive_flag", Defaults.CLIPBOARD_RESPECT_SENSITIVE_FLAG),
            textOnly = Config.safeGetBoolean(prefs, "clipboard_text_only", Defaults.CLIPBOARD_TEXT_ONLY),
            mediaEnabled = Config.safeGetBoolean(prefs, "clipboard_media_enabled", Defaults.CLIPBOARD_MEDIA_ENABLED),
            maxMediaSizeMb = Config.safeGetInt(prefs, "clipboard_max_media_size_mb", Defaults.CLIPBOARD_MAX_MEDIA_SIZE_MB)
                .coerceIn(SettingsRanges.CLIPBOARD_MAX_MEDIA_SIZE_MB.first, SettingsRanges.CLIPBOARD_MAX_MEDIA_SIZE_MB.last),
        )
    }
}

/**
 * The clipboard link-sanitizing switches as STORED (Fable review 2026-11-26), read the way
 * [ClipboardCaptureSettings] reads the capture switches and for the same reason: only the
 * keyboard service's preference listener refreshes `Config.globalConfig()`, so after a restore in
 * a process without the keyboard Config held the old switches, and where Config was never built
 * the clipboard service's read threw and the clip was lost. One parser: [Config] fills its fields
 * from it, `SanitizationConfig` and `ClipboardHistoryService` read it from the stored settings.
 */
data class ClipboardSanitizeSettings(
    /** ClearURLs tracking-parameter rules (`clipboard_sanitize_links_enabled`). */
    val sanitizeLinks: Boolean,
    /** Embed-friendly link rewrites (`clipboard_embed_enrich_enabled`). */
    val embedEnrich: Boolean,
    /** The user's imported rules (`clipboard_custom_rules_enabled`). */
    val customRules: Boolean,
    /** The imported rules' SAF URI (`clipboard_custom_rules_uri`); null when none (stored empty). */
    val customRulesUri: String?,
    /** Put a cleaned link back on the Android clipboard (`clipboard_sanitize_system_clipboard`). */
    val rewriteSystemClipboard: Boolean,
) {
    /** The inputs the sanitizer's ruleset is built from (everything but [rewriteSystemClipboard]). */
    val rulesetInputs: ClipboardSanitizeSettings get() = copy(rewriteSystemClipboard = false)

    companion object {
        @JvmStatic
        fun fromSettings(prefs: SharedPreferences): ClipboardSanitizeSettings = ClipboardSanitizeSettings(
            sanitizeLinks = Config.safeGetBoolean(prefs, "clipboard_sanitize_links_enabled", Defaults.CLIPBOARD_SANITIZE_LINKS_ENABLED),
            embedEnrich = Config.safeGetBoolean(prefs, "clipboard_embed_enrich_enabled", Defaults.CLIPBOARD_EMBED_ENRICH_ENABLED),
            customRules = Config.safeGetBoolean(prefs, "clipboard_custom_rules_enabled", Defaults.CLIPBOARD_CUSTOM_RULES_ENABLED),
            customRulesUri = Config.safeGetString(prefs, "clipboard_custom_rules_uri", "").takeIf { it.isNotEmpty() },
            rewriteSystemClipboard = Config.safeGetBoolean(
                prefs, "clipboard_sanitize_system_clipboard", Defaults.CLIPBOARD_SANITIZE_SYSTEM_CLIPBOARD),
        )
    }
}

/**
 * [this] clamped into [range]; a NaN or infinite read gives [fallback] (robustness audit
 * 2026-12-10, S6: these floats were read unclamped, and NaN passes no range check by coercion).
 */
internal fun Float.coerceInFinite(range: ClosedFloatingPointRange<Float>, fallback: Float): Float =
    if (isFinite()) coerceIn(range) else fallback

object SettingsRanges {
    /**
     * Keyboard height percent, every orientation and screen (`keyboard_height*`). The sliders
     * have offered exactly this since 2025-09; the reader and backup validation use it too, so an
     * imported out-of-range value cannot produce a height the UI cannot show (audit M1, 2026-10-20).
     */
    val KEYBOARD_HEIGHT: IntRange = 20..60

    /** Key-repeat interval in ms (`longpress_interval`). Matches the slider. */
    val LONGPRESS_INTERVAL: IntRange = 25..200

    /** Primary label scale (`character_size`, stored 0.5–2.0; UI shows percent ×100). */
    val CHARACTER_SIZE: ClosedFloatingPointRange<Float> = 0.5f..2.0f

    /**
     * Custom border line width in dp (`custom_border_line_width`). No Config
     * clamp: the read site converts dp→px via `get_dip_pref`, so the raw dp
     * bound applies at slider + validator only.
     */
    val CUSTOM_BORDER_LINE_WIDTH: ClosedFloatingPointRange<Float> = 0f..10f

    /**
     * Space-slider sensitivity percent (`slider_sensitivity`). The floor is 1,
     * NOT 0: 0 becomes `slide_step_px = 0f` and Pointers.Sliding divides a
     * touch delta by it — ±Infinity, which after Int saturation and the
     * sliderKey short-truncation emits repeat −1 (rightward slide moves the
     * cursor LEFT) or 0 (leftward slide does nothing). F-3.
     */
    val SLIDER_SENSITIVITY_PERCENT: IntRange = 1..100

    /**
     * GH #190: follow-finger selection step in dp (`selection_delete_step_dp`). Shared by
     * the slider, the backup validator and the Config clamp; the floor keeps the step
     * well above touch jitter.
     */
    val SELECTION_DELETE_STEP_DP: IntRange = 4..40

    /** Clipboard history entry cap (`clipboard_history_limit`; 0 = unlimited). */
    val CLIPBOARD_HISTORY_LIMIT: IntRange = 0..500

    /**
     * Total History size cap in MB (`clipboard_size_limit_mb`); 0 = unlimited. Slider, import
     * validation and read clamp (M-55: read unclamped, and the slider showed an imported 0 as 1).
     */
    val CLIPBOARD_SIZE_LIMIT_MB: IntRange = 0..100

    /**
     * Clipboard max item size in KB (`clipboard_max_item_size_kb`). Floor 64
     * matches the slider; Config used to floor at 1, so an imported sub-64
     * value displayed as "64KB" while the service enforced the raw value. F-10.
     */
    val CLIPBOARD_MAX_ITEM_SIZE_KB: IntRange = 64..1024

    /**
     * Clipboard media size cap in MB (`clipboard_max_media_size_mb`). F-8:
     * surfaced 2026-09-08 — the value is the historic Config read-site clamp
     * (coerceIn 1..50), now shared by the slider, the import validator and
     * the read site so they cannot drift apart.
     */
    val CLIPBOARD_MAX_MEDIA_SIZE_MB: IntRange = 1..50

    /**
     * Clipboard pane height, percent of the keyboard area (`clipboard_pane_height_percent`).
     * Slider, Config read clamp, settings state and backup validation (audit M8; the key
     * was missing from validation, so any imported int was accepted and then clamped).
     */
    val CLIPBOARD_PANE_HEIGHT_PERCENT: IntRange = 10..50

    /** GIF picker grid columns (`gif_thumbnail_columns`). Missing from validation before M8. */
    val GIF_THUMBNAIL_COLUMNS: IntRange = 2..5

    /**
     * CTC commit-phase beam width (`ctc_beam_width`): settings slider, CTC settings loader,
     * Config clamp, the engine's own defensive clamp and backup validation (audit M8).
     */
    val CTC_BEAM_WIDTH: IntRange = 10..300

    /** ONNX Runtime XNNPACK threads (`onnx_xnnpack_threads`). Missing from validation before M8. */
    val ONNX_XNNPACK_THREADS: IntRange = 1..8

    /** Signed finger-occlusion shift, percent of one key row (`finger_occlusion_offset`). */
    val FINGER_OCCLUSION_OFFSET: IntRange = -25..25

    /**
     * Raw-path moving-average window (`swipe_smoothing_window`; 1 = off). Config now clamps at
     * read too; before M8 only the recognizer did, so Settings could show a value it never used.
     */
    val SWIPE_SMOOTHING_WINDOW: IntRange = 1..7

    /** Bottom margin, percent of screen height (`margin_bottom_*`). */
    val MARGIN_BOTTOM_PERCENT: IntRange = 0..30

    /**
     * Left or right margin, percent of screen width (`margin_left_*` / `margin_right_*`). Each
     * side is capped here; together they never exceed [MARGIN_SIDES_TOTAL_PERCENT].
     */
    val MARGIN_SIDE_PERCENT: IntRange = 0..45

    /** v1.1.74 "90% total horizontal cap": the two side margins together. */
    const val MARGIN_SIDES_TOTAL_PERCENT: Int = 90

    /** Opacity / brightness percent (`label_brightness`, `*_opacity`). */
    val OPACITY_PERCENT: IntRange = 0..100

    /** Secondary (flick) label size multiplier (`secondary_label_size_scale`), #133. */
    val SECONDARY_LABEL_SIZE_SCALE: ClosedFloatingPointRange<Float> = 0.5f..2.0f

    /** Moving backdrops (`look_motion_speed`, `look_motion_intensity`, `look_motion_twinkle`), percent. */
    val LOOK_MOTION_SPEED: IntRange = tribixbite.cleverkeys.theme.SceneMotionTuning.SPEED_PERCENT
    val LOOK_MOTION_INTENSITY: IntRange = tribixbite.cleverkeys.theme.SceneMotionTuning.INTENSITY_PERCENT
    val LOOK_MOTION_TWINKLE: IntRange = tribixbite.cleverkeys.theme.SceneMotionTuning.TWINKLE_PERCENT
    /** The motion's typing pause (`look_motion_resume_ms`, ms) and idle timeout (`look_motion_idle_s`, s). */
    val LOOK_MOTION_RESUME_MS: IntRange = tribixbite.cleverkeys.theme.SceneMotionTuning.RESUME_MS
    val LOOK_MOTION_IDLE_S: IntRange = tribixbite.cleverkeys.theme.SceneMotionTuning.IDLE_SECONDS
    /** Frames per second of the moving scenes (`look_motion_fps`); 0 = each scene's own rate. */
    val LOOK_MOTION_FPS: IntRange = tribixbite.cleverkeys.theme.SceneMotionTuning.FPS


    /** Shortest word autocorrect touches (`autocorrect_min_word_length`). */
    val AUTOCORRECT_MIN_WORD_LENGTH: IntRange = 2..5

    /** Long-press delay in ms (`longpress_timeout`): the slider since 2025-11. See [ImportEnvelope]. */
    val LONGPRESS_TIMEOUT: IntRange = 200..1000

    /** Short-swipe minimum, percent of key diagonal (`short_gesture_min_distance`). See [ImportEnvelope]. */
    val SHORT_GESTURE_MIN_DISTANCE: IntRange = 10..60

    /**
     * Short/long swipe boundary, percent of key diagonal (`short_gesture_max_distance`). The top
     * is the default (maintainer, 2026-12-13, F2): above it real word swipes turn into subkeys.
     * Until then the range was 50..200; a stored value above 140 is lowered by the v8 migration
     * and an imported one is converted, not skipped (`SettingsImportPlanBuilder`'s
     * LEGACY_WIDER_INT_RANGES).
     */
    val SHORT_GESTURE_MAX_DISTANCE: IntRange = 50..Defaults.SHORT_GESTURE_MAX_DISTANCE

    /** The range [SHORT_GESTURE_MAX_DISTANCE] had until 2026-12-13; backups may hold any of it. */
    val SHORT_GESTURE_MAX_DISTANCE_BEFORE_F2: IntRange = 50..200

    /** Custom key corner radius, percent of key width (`custom_border_radius`). See [ImportEnvelope]. */
    val CUSTOM_BORDER_RADIUS: IntRange = 0..20

    /** Custom vibration duration in ms (`vibrate_duration`). See [ImportEnvelope]. */
    val VIBRATE_DURATION: IntRange = 5..100

    // Pre-tag A9 (lane C finding 1, 2026-12-04): the integer settings below had no import range
    // and were read unclamped, so a hand-edited backup's `tap_duration_threshold: -1` reached the
    // gesture code. Each range is its slider's; the slider, the import validation and the
    // Config read-site clamp all read the constant (pinned by SettingsRangeDriftTest).

    /** Longest press that still counts as a tap, ms (`tap_duration_threshold`). */
    val TAP_DURATION_THRESHOLD: IntRange = 50..500

    /** Longest gap between two spaces for double-space-to-period, ms (`double_space_threshold`). See [ImportEnvelope]. */
    val DOUBLE_SPACE_THRESHOLD: IntRange = 200..800

    /** Shortest dwell that registers a key during a swipe, ms (`swipe_min_dwell_time`). */
    val SWIPE_MIN_DWELL_TIME: IntRange = 0..50

    /**
     * Word-candidacy path, % of a one-unit key's width (`swipe_min_distance_percent`, F3). The
     * old px slider's 20..100 is 19..93 % of the reference 108 px key.
     */
    val SWIPE_MIN_DISTANCE_PERCENT: IntRange = 15..100

    // Float settings that were imported at any value and read unclamped (robustness audit
    // 2026-12-10, S6): each is its slider's range, also the import check and the Config read
    // clamp, so a hand-edited backup can neither store nor apply a value the UI cannot.
    /** Travel (px) from the last registered key before another registers (`swipe_min_key_distance`). */
    val SWIPE_MIN_KEY_DISTANCE: ClosedFloatingPointRange<Float> = 15f..80f
    /** Moves shorter than this (px) are not path samples (`swipe_noise_threshold`). */
    val SWIPE_NOISE_THRESHOLD: ClosedFloatingPointRange<Float> = 0.5f..10f
    /** Speed (px/s) above which the dwell gate applies (`swipe_high_velocity_threshold`). */
    val SWIPE_HIGH_VELOCITY_THRESHOLD: ClosedFloatingPointRange<Float> = 200f..2000f
    /** How fast the slider's speed follows the finger (`slider_speed_smoothing`). */
    val SLIDER_SPEED_SMOOTHING: ClosedFloatingPointRange<Float> = 0.1f..0.95f
    /** Ceiling on the slider's speed multiplier (`slider_speed_max`). */
    val SLIDER_SPEED_MAX: ClosedFloatingPointRange<Float> = 1f..10f
    /**
     * Vertical repeat speed of Backspace's selection joystick (`selection_delete_vertical_speed`);
     * a divisor, so 0 made the repeat delay infinite.
     */
    val SELECTION_DELETE_VERTICAL_SPEED: ClosedFloatingPointRange<Float> = 0.1f..1f

    // Audit 2026-12-24, M-55: the last float settings without one shared range. The first three
    // were imported at any value (NaN included); all were read unclamped.
    /** Strength of learned words in prediction, 0 = off (`personalization_weight`). */
    val PERSONALIZATION_WEIGHT: ClosedFloatingPointRange<Float> = 0f..2f
    /** Confidence needed to switch language (`pref_language_detection_sensitivity`). */
    val LANGUAGE_DETECTION_SENSITIVITY: ClosedFloatingPointRange<Float> = 0.4f..0.9f
    /** Weight of the secondary dictionary's words (`pref_secondary_prediction_weight`). */
    val SECONDARY_PREDICTION_WEIGHT: ClosedFloatingPointRange<Float> = 0.5f..1.5f
    /** Context boost (`prediction_context_boost`). */
    val PREDICTION_CONTEXT_BOOST: ClosedFloatingPointRange<Float> = 0.5f..5.0f
    /** Word-frequency scale (`prediction_frequency_scale`). */
    val PREDICTION_FREQUENCY_SCALE: ClosedFloatingPointRange<Float> = 100f..5000f

    /** Swipe trail stroke width, dp (`swipe_trail_width`). */
    val SWIPE_TRAIL_WIDTH: ClosedFloatingPointRange<Float> = 2f..20f
    /** Swipe trail glow radius, dp (`swipe_trail_glow_radius`). */
    val SWIPE_TRAIL_GLOW_RADIUS: ClosedFloatingPointRange<Float> = 4f..30f

    /**
     * Short-swipe Min Distance never above Max Distance (S5): both are % of the same diagonal,
     * and with min above max no short swipe could ever match on any key. The effective minimum.
     */
    fun consistentShortGestureMin(minPercent: Int, maxPercent: Int): Int = minOf(minPercent, maxPercent)

    /**
     * Sub-key popover neutral zone, percent of the key (`subkey_popover_neutral_width` and
     * `subkey_popover_neutral_height`); Config clamped to these Defaults bounds already.
     */
    val SUBKEY_POPOVER_NEUTRAL_PERCENT: IntRange =
        Defaults.SUBKEY_POPOVER_NEUTRAL_MIN..Defaults.SUBKEY_POPOVER_NEUTRAL_MAX

    /** Vertical travel that switches selection-delete to line mode, percent of key height (`selection_delete_vertical_threshold`). */
    val SELECTION_DELETE_VERTICAL_THRESHOLD: IntRange = 20..80

    /**
     * Learned-vocabulary size cap, words (`personalization_max_words`). The slider snaps to
     * steps of 500; any value inside the range works. `UserVocabulary.MIN_VOCABULARY_CAP` (100)
     * is a lower floor for injected cap providers and stays below this range.
     */
    val PERSONALIZATION_MAX_WORDS: IntRange = 1000..20000

    /** Typo forgiveness: largest length difference a correction may have, chars (`autocorrect_max_length_diff`). */
    val AUTOCORRECT_MAX_LENGTH_DIFF: IntRange = 0..5

    /** Starting letters a correction must keep (`autocorrect_prefix_length`). */
    val AUTOCORRECT_PREFIX_LENGTH: IntRange = 0..4

    /**
     * Ranges the backup import ACCEPTS that are wider than today's slider (audit M9,
     * 2026-10-20). Each one is the range of the XML settings screen CleverKeys shipped until
     * ae0ffb00 (2025-12-04), so backups and stored values from those builds can hold them, and
     * every value inside works at runtime. Narrowing would turn those restores into "skipped:
     * out of range" rows, so they stay wide; nothing clamps them on read either, so the stored
     * value IS the effective value (the slider only snaps it if the user drags it). The one read
     * clamp here, `double_space_threshold`'s (A9), clamps to the envelope, not the slider, so the
     * same holds for every value inside it.
     */
    object ImportEnvelope {
        /**
         * `autocorrect_char_match_threshold`: the slider and the import hold 0.5..0.9, but 1.x
         * offered up to 1.0 and an upgraded install may still store it. Read clamp only.
         */
        val AUTOCORRECT_CHAR_MATCH_THRESHOLD: ClosedFloatingPointRange<Float> = 0.5f..1.0f

        /** XML `longpress_timeout` slider, 50–2000 ms; any of it is a usable long-press delay. */
        val LONGPRESS_TIMEOUT: IntRange = 50..2000

        /** XML `short_gesture_min_distance` slider, 10–95 % of the key diagonal. */
        val SHORT_GESTURE_MIN_DISTANCE: IntRange = 10..95

        /**
         * `swipe_dist` (a decimal string): the slider offers 5–30. Any positive value up to 50 works
         * at runtime; 0 fired the eager slider / Event check on the first move (S6), so the import
         * refuses it and the read clamps into this.
         */
        val SWIPE_DIST: ClosedFloatingPointRange<Float> = 1f..50f

        /**
         * XML `custom_border_radius` slider, 0–100 %. Theme.kt multiplies the fraction by the
         * key width, so 21–100 % are real, rounder corners — not a stale unit.
         */
        val CUSTOM_BORDER_RADIUS: IntRange = 0..100

        /** XML `vibrate_duration` slider, 0–100 ms; 0 makes VibratorCompat skip the custom pulse. */
        val VIBRATE_DURATION: IntRange = 0..100

        /**
         * XML `double_space_threshold` slider, 0–1000 ms, which the Compose slider also offered
         * through v1.2.x (200–800 since). 0 makes the period never fire (no two spaces are 0 ms
         * apart); anything above 800 is a longer, still working window.
         */
        val DOUBLE_SPACE_THRESHOLD: IntRange = 0..1000
    }
}

/** A slider's `valueRange` for an int setting range. */
fun IntRange.toSliderRange(): ClosedFloatingPointRange<Float> = first.toFloat()..last.toFloat()

/**
 * Compose `Slider.steps` for a slider over [range] that moves by [increment]: the number of
 * positions strictly BETWEEN the two ends, i.e. intervals − 1. Passing the interval count
 * itself (`steps = 100` on 0..100) gives 101 intervals of 0.99, so an integer setting skipped
 * values and the stops never matched the readout; about 40 settings sliders did this
 * (audit 2026-10-20 leftover). `SettingsSlider` takes an increment and calls this, so a
 * caller cannot pass the raw count. Never negative (a one-position range has no steps).
 */
fun sliderSteps(range: ClosedFloatingPointRange<Float>, increment: Float): Int {
    require(increment > 0f) { "slider increment must be positive: $increment" }
    return (((range.endInclusive - range.start) / increment).roundToInt() - 1).coerceAtLeast(0)
}

/**
 * A scale stored as a fraction (0.53) as the whole percent its slider shows (53).
 */
fun floatScaleToPercent(value: Float, fallback: Float): Int =
    ((if (value.isFinite()) value else fallback) * 100f).roundToInt()

/**
 * Whether [value] is one of the stops of a slider over [range] in [increment] steps (within float
 * rounding: 0.5 + 3 × 0.05 is not exactly 0.65). A default that is not one cannot be chosen again
 * once the slider moves: `swipe_noise_threshold` 1.26 lies between the 1.0 and 1.5 stops
 * (maintainer 2026-11-24, "i cant reach 1.26 (default noise?) with the slider").
 */
fun isSliderStop(value: Float, range: ClosedFloatingPointRange<Float>, increment: Float): Boolean {
    require(increment > 0f) { "slider increment must be positive: $increment" }
    val tolerance = increment * 1e-3f
    if (value < range.start - tolerance || value > range.endInclusive + tolerance) return false
    val position = (value - range.start) / increment
    return kotlin.math.abs(position - position.roundToInt()) * increment < tolerance
}

/**
 * Where a slider over [range] in [increment] steps lands for the raw thumb value [raw]: the
 * nearest stop, with [extraStop] (a default between two stops, see [isSliderStop]) as one more.
 * `SettingsSlider` runs a slider with such a default continuously (`steps = 0`) through this,
 * so every other stop stays where [sliderSteps] puts it.
 */
fun snapToSliderStop(
    raw: Float,
    range: ClosedFloatingPointRange<Float>,
    increment: Float,
    extraStop: Float?,
): Float {
    require(increment > 0f) { "slider increment must be positive: $increment" }
    val clamped = raw.coerceIn(range.start, range.endInclusive)
    val regular = (range.start + ((clamped - range.start) / increment).roundToInt() * increment)
        .coerceIn(range.start, range.endInclusive)
    return if (extraStop != null && kotlin.math.abs(clamped - extraStop) < kotlin.math.abs(clamped - regular)) extraStop
    else regular
}

/**
 * Pure decision logic for the v4 learning-consent migration (2026-09-24). Same
 * extraction pattern as [HapticsMigration]: [Config.migrate] supplies the facts,
 * this object owns the (unit-tested) rules.
 *
 * Background: pre-2.0 the individual learning features defaulted ON behind labeled
 * switches ("Context-Aware Predictions", "Personalized Learning"), and 2.0 adds the
 * `on_device_learning_enabled` master gate whose compile-time default is now OFF.
 * Two consequences this migration owns:
 *
 *  - **Seeding**: an UPGRADING install with no explicit stored choice gets
 *    `on_device_learning_enabled = true` written, so its behavior does not silently
 *    change on update. Fresh installs get nothing — the new opt-in default applies.
 *  - **Selection-history reset**: selection history is the one store whose pre-2.0
 *    writes ignored the learning gate (recorded even with learning off, v1.0–v1.5;
 *    fixed in 2.0), so consented and bug-recorded entries are indistinguishable in
 *    it. Upgrades get [SELECTION_HISTORY_RESET_PENDING_KEY] stamped;
 *    [UserAdaptationManager.consumePendingReset] wipes the store once and clears
 *    the flag. Fresh installs have an empty store — no flag.
 *
 * Fresh-vs-upgrade discriminator: `prefs.contains("version")` at migrate entry —
 * every install that ever ran wrote the config version marker.
 */
object LearningMigration {
    /** Stamped by migrate for upgrades; consumed (and removed) by UserAdaptationManager. */
    const val SELECTION_HISTORY_RESET_PENDING_KEY = "selection_history_reset_pending"

    /** The migration step that introduced both halves. */
    private const val INTRODUCED_IN_VERSION = 4

    /**
     * Seed the master gate ON for this install?
     *
     * Only for an upgrade from before v4 with no stored master choice, and only when the user
     * still had at least one of the two 1.x learning switches on ("Context-Aware Predictions",
     * "Personalized Learning"; each counts at its stored value, else its 1.x default of on).
     * A user who had turned BOTH off chose no learning (learning-toggle audit G1, 2026-11-29):
     * seeding them on started the two master-only stores (selection history, swipe corrections)
     * and showed "Learn From My Typing" on. They get nothing written, so the 2.0 default (off)
     * applies.
     *
     * @param anyLegacyLearningSwitchOn see [legacyLearningSwitchOn]
     */
    fun seedsMasterGateOn(
        isFreshInstall: Boolean,
        savedVersion: Int,
        hasExplicitChoice: Boolean,
        anyLegacyLearningSwitchOn: Boolean,
    ): Boolean = !isFreshInstall && savedVersion < INTRODUCED_IN_VERSION && !hasExplicitChoice &&
        anyLegacyLearningSwitchOn

    /** The 2.0 master switch, "Learn From My Typing". */
    const val MASTER_PREF_KEY = "on_device_learning_enabled"

    /** The 1.x learning switches [seedsMasterGateOn] reads. */
    val LEGACY_LEARNING_SWITCHES: List<Pair<String, Boolean>> = listOf(
        "context_aware_predictions_enabled" to Defaults.CONTEXT_AWARE_PREDICTIONS_ENABLED,
        "personalized_learning_enabled" to Defaults.PERSONALIZED_LEARNING_ENABLED,
    )

    /**
     * Was at least one 1.x learning switch on in [prefs]? An absent key counts at its default
     * (both were on in 1.x); a stored value is read through [Config.safeGetBoolean].
     */
    fun legacyLearningSwitchOn(prefs: android.content.SharedPreferences): Boolean =
        LEGACY_LEARNING_SWITCHES.any { (key, default) ->
            if (prefs.contains(key)) Config.safeGetBoolean(prefs, key, default) else default
        }

    fun requestsSelectionHistoryReset(
        isFreshInstall: Boolean,
        savedVersion: Int,
    ): Boolean = !isFreshInstall && savedVersion < INTRODUCED_IN_VERSION
}

/**
 * v6 (2026-11-10): the key outline got its own opacity (`key_border_opacity`, maintainer: "key
 * opacity 0 but key border opacity 100%"); before it, `key_opacity` drew fill and outline alike.
 */
object KeyBorderOpacityMigration {
    const val PREF_KEY = "key_border_opacity"
    private const val INTRODUCED_IN_VERSION = 6

    /**
     * The `key_border_opacity` to seed on an upgrade, or null to leave it alone: until v6 the
     * outline was drawn at the key opacity ([keyOpacityPercent], `key_opacity`, null = never set =
     * the default), so an upgrading install starts there and looks exactly as before. A fresh
     * install, or one that already holds the setting (a restored backup), keeps what it has.
     */
    fun seed(isFreshInstall: Boolean, savedVersion: Int, hasExplicitChoice: Boolean, keyOpacityPercent: Int?): Int? =
        if (isFreshInstall || savedVersion >= INTRODUCED_IN_VERSION || hasExplicitChoice || keyOpacityPercent == null) null
        else keyOpacityPercent
}

/**
 * Extra-key ticks that 1.x stored but ignored, because it drew their keys without `loc`; 2.0's
 * layouts obey them (#77, #169), so on an upgrade the keys vanished (pre-tag audit 2026-12-27).
 *
 *  - The Greek/Math key of the ?123 pane was always there: an upgrade ticks it, whatever 1.x
 *    stored. (The tick also shows it on Ctrl's top-left corner, as it always has.)
 *  - The two space-bar layout gestures were always there, and 1.x's "Reset to defaults" stored
 *    false for them: a stored false is dropped, so the default (on) applies.
 *
 * Version 4 is the first 2.0 build, where these ticks work: from there on they are the user's
 * choice and stay. 1.5.0 sits at version 3, so no version bump is needed.
 */
object IgnoredExtraKeyTicksMigration {
    const val GREEK_MATH_PREF_KEY = "extra_key_switch_greekmath"
    val LAYOUT_SWITCH_PREF_KEYS = listOf("extra_key_switch_forward", "extra_key_switch_backward")
    private const val FIRST_VERSION_THAT_READS_THEM = 4

    fun applies(isFreshInstall: Boolean, savedVersion: Int): Boolean =
        !isFreshInstall && savedVersion < FIRST_VERSION_THAT_READS_THEM
}

/**
 * v5 (2026-09-30): the hold-then-select subkey popover defaults ON
 * (`Defaults.SUBKEY_POPOVER_ENABLED`) but must not take away what holding a letter does for
 * someone who already uses the keyboard: a key repeat. An upgrade is seeded OFF once, only when
 * its letter keys repeat ([repeatsLetters]: key repeat on and "Backspace only repeat" off), and
 * unless the user already chose (the key exists, e.g. restored from a backup). Revised
 * 2026-11-23 (maintainer: "upgrading users should get the popup keys by default unless we had a
 * good reason for not"): it seeded every upgrade OFF, but 1.5 shipped "Backspace only repeat" on,
 * so on the defaults a held letter did nothing there and the popover takes nothing away. A device
 * already past v5 keeps what it has: its OFF may be the old seed or the user's own choice, and
 * nothing recorded which. Same fresh-vs-upgrade discriminator as [LearningMigration].
 */
object SubkeyPopoverMigration {
    const val PREF_KEY = "subkey_popover_enabled"
    private const val INTRODUCED_IN_VERSION = 5

    fun seedsOff(
        isFreshInstall: Boolean,
        savedVersion: Int,
        hasExplicitChoice: Boolean,
        repeatsLetters: Boolean,
    ): Boolean = !isFreshInstall && savedVersion < INTRODUCED_IN_VERSION && !hasExplicitChoice && repeatsLetters

    /** Whether holding a letter key repeats it under these settings (what the popover would replace). */
    fun repeatsLetters(keyRepeatEnabled: Boolean, backspaceOnlyRepeat: Boolean): Boolean =
        keyRepeatEnabled && !backspaceOnlyRepeat
}

/**
 * One-time cleanup for the stale `vibrate_custom=true` written by the #154 bug.
 *
 * Before the fix (fa00cb0ae / 538122f1d-era), the settings layer force-set
 * `vibrate_custom = true` whenever the master vibration toggle was saved,
 * pushing users onto the slow `VibrationEffect.createOneShot` path instead of
 * the low-latency `performHapticFeedback` default. The forcing code is gone,
 * but existing installs still carry the bug-written flag.
 *
 * Decision logic is a pure function (JVM-testable, no Android deps); the
 * pref wiring lives in [Config.Companion.migrateForcedVibrateCustom].
 */
object HapticsMigration {
    /** Persisted on user devices once the migration has run — never rename. */
    const val MIGRATION_MARKER_KEY = "vibrate_custom_migration_v1"

    /**
     * Decide whether the stale `vibrate_custom` flag should be cleared.
     *
     * Clears ONLY when the flag was bug-forced: it is set and every custom-path
     * parameter (currently just `vibrate_duration`) is still at its compile-time
     * default — i.e. the user never actually customized anything. If the user
     * changed a parameter, they plausibly chose the custom path; leave it alone.
     *
     * Asked only when the migration has never run: the call site returns early
     * when [MIGRATION_MARKER_KEY] is set and persists the marker unconditionally,
     * so this runs exactly once. (An `alreadyMigrated` parameter used to restate
     * that guard; its only caller always passed false — audit L11.)
     */
    fun shouldClearForcedVibrateCustom(
        vibrateCustom: Boolean,
        paramsAtDefaults: Boolean
    ): Boolean = vibrateCustom && paramsAtDefaults
}

class Config private constructor(
    private val _prefs: SharedPreferences,
    res: Resources,
    @JvmField val handler: IKeyEventHandler?,
    foldableUnfolded: Boolean?
) {
    // From resources
    @JvmField val marginTop: Float = res.getDimension(R.dimen.margin_top)
    @JvmField val keyPadding: Float = res.getDimension(R.dimen.key_padding)
    @JvmField val labelTextSize: Float = Defaults.LABEL_TEXT_SIZE_FACTOR
    @JvmField val sublabelTextSize: Float = Defaults.SUBLABEL_TEXT_SIZE_FACTOR
    // #133: user multiplier applied to the secondary (flick) label size only.
    @JvmField var secondary_label_size_scale = Defaults.SECONDARY_LABEL_SIZE_SCALE

    // From preferences.
    // A field that refresh() reads straight from ONE preference is initialised to that
    // preference's Defaults constant, so the pre-refresh value (the seed snapshot below) is the
    // shipped default rather than a second, drifting copy (audit M4, 2026-10-20; pinned by
    // DefaultsSingleDefinitionDriftTest). Derived fields — pixels, scaled opacities, resolved
    // themes — start at 0/false/empty until refresh() computes them.
    // Nullable list preserves indices - null entries represent SystemLayout (use localeTextLayout)
    @JvmField var layouts: List<KeyboardData?> = emptyList()
    @JvmField var show_numpad = false
    @JvmField var inverse_numpad = false
    @JvmField var scale_numpad_height = Defaults.SCALE_NUMPAD_HEIGHT
    @JvmField var add_number_row = false
    @JvmField var number_row_symbols = false
    @JvmField var swipe_dist_px = 0f
    @JvmField var slide_step_px = 0f
    @JvmField var vibrate_custom = Defaults.VIBRATE_CUSTOM
    @JvmField var vibrate_duration = Defaults.VIBRATE_DURATION.toLong()
    // Master haptic toggle - disables ALL vibration when false
    @JvmField var haptic_enabled = Defaults.HAPTIC_ENABLED
    // Per-event haptic feedback toggles (only checked if haptic_enabled is true)
    @JvmField var haptic_key_press = Defaults.HAPTIC_KEY_PRESS
    @JvmField var haptic_prediction_tap = Defaults.HAPTIC_PREDICTION_TAP
    @JvmField var haptic_trackpoint_activate = Defaults.HAPTIC_TRACKPOINT_ACTIVATE
    @JvmField var haptic_long_press = Defaults.HAPTIC_LONG_PRESS
    @JvmField var haptic_swipe_complete = Defaults.HAPTIC_SWIPE_COMPLETE
    @JvmField var longPressTimeout = Defaults.LONGPRESS_TIMEOUT.toLong()
    @JvmField var longPressInterval = Defaults.LONGPRESS_INTERVAL.toLong()
    @JvmField var keyrepeat_enabled = Defaults.KEYREPEAT_ENABLED
    @JvmField var keyrepeat_backspace_only = Defaults.KEYREPEAT_BACKSPACE_ONLY  // #81: Only repeat backspace/nav keys
    @JvmField var margin_bottom = 0f  // In pixels (calculated from % of screen height)
    @JvmField var margin_left = 0f    // In pixels (calculated from % of screen width)
    @JvmField var margin_right = 0f   // In pixels (calculated from % of screen width)
    @JvmField var keyboardHeightPercent = 0
    @JvmField var screenHeightPixels = 0
    @JvmField var screenWidthPixels = 0
    @Deprecated("Use margin_left and margin_right instead")
    @JvmField var horizontal_margin = 0f
    @JvmField var key_vertical_margin = 0f
    @JvmField var key_horizontal_margin = 0f
    @JvmField var labelBrightness = 0
    @JvmField var keyboardOpacity = 0
    @JvmField var customBorderRadius = 0f
    @JvmField var customBorderLineWidth = 0f
    @JvmField var keyOpacity = 0
    @JvmField var keyActivatedOpacity = 0
    /** Key outline alpha, 0..255 (`key_border_opacity`); the fill's is [keyOpacity]. */
    @JvmField var keyBorderOpacity = 0
    /**
     * `lock_double_tap`: a second tap locks a latched modifier. Named for Shift, its first user;
     * since 2026-11-23 it covers every key with [KeyValue.FLAG_DOUBLE_TAP_LOCK] (Shift, Ctrl, Alt,
     * Fn, Meta).
     */
    @JvmField var double_tap_lock_shift = Defaults.DOUBLE_TAP_LOCK_SHIFT
    @JvmField var characterSize = 0f
    /** Android style id of the EFFECTIVE theme ([themeName]); what the keyboard view inflates with. */
    @JvmField var theme = 0
    /**
     * The EFFECTIVE theme id — what the keyboard renders. Equals the user's global `theme`
     * preference unless the current layout carries a theme binding to a theme that exists on this
     * device ([LayoutThemeBinding.resolve]). Theme Manager reads/writes the PREFERENCE, never this.
     */
    @JvmField var themeName: String = ""
    /** The user's global `theme` preference — the theme of every layout that has no binding. */
    private var user_theme_name = Defaults.THEME
    /**
     * Each layout's EFFECTIVE theme binding (null = follows the global theme), index-aligned with
     * [layouts]. Resolved by [LayoutThemeBinding.effective] when the layouts are loaded.
     */
    @JvmField var layout_themes: List<String?> = emptyList()
    /** Non-null while the current layout's theme binding is rendered (then == [themeName]). */
    @JvmField var layout_bound_theme: String? = null
    /**
     * Non-null when the current layout is bound to a theme that is not on this device; the global
     * theme is rendered instead. Shown by Layout Manager; never written back to the binding.
     */
    @JvmField var layout_missing_theme: String? = null
    /**
     * Each layout's EMBEDDED theme (its XML `<theme>`, partial over the global theme), index-
     * aligned with [layouts]; null where none applies. Rendered when the layout has no theme
     * binding of its own ([LayoutThemeBinding.resolve]).
     */
    @JvmField var layout_embedded_themes: List<tribixbite.cleverkeys.theme.ThemeSpec?> = emptyList()
    /** Non-null while the current layout's embedded theme is rendered (then == [themeName]). */
    @JvmField var layout_embedded_theme: String? = null
    /**
     * Each layout's EFFECTIVE key-geometry overrides (gaps, border), index-aligned with
     * [layouts]: the entry's choices over its XML defaults ([LayoutKeyGeometry.effective]).
     * Empty map = the layout follows the look / global settings. The global preferences are
     * never written by an override.
     */
    @JvmField var layout_key_geometry: List<Map<KeyGeometryField, Float>> = emptyList()

    /**
     * The current layout's key-geometry overrides (index past the end resolves to layout 0, as
     * [LayoutThemeBinding.resolve] does). Read by `Theme.Computed` each time a keyboard is laid
     * out, so a space-bar layout switch applies them on the next `setKeyboard` with no restart.
     */
    fun currentKeyGeometry(): Map<KeyGeometryField, Float> {
        // An Objenesis-built test Config never ran the initialiser: treat its null as "none".
        @Suppress("USELESS_CAST")
        val all = (layout_key_geometry as List<Map<KeyGeometryField, Float>>?) ?: return emptyMap()
        val index = get_current_layout().let { if (it >= all.size) 0 else it }
        return all.getOrNull(index) ?: emptyMap()
    }
    @JvmField var autocapitalisation = Defaults.AUTOCAPITALISATION
    @JvmField var switch_input_immediate = Defaults.SWITCH_INPUT_IMMEDIATE
    /** #139: Enter inserts a newline in multi-line fields even when the app asks for an action. */
    @JvmField var enter_always_newline = Defaults.ENTER_ALWAYS_NEWLINE
    @JvmField var selected_number_layout: NumberLayout? = null
    @JvmField var borderConfig = Defaults.BORDER_CONFIG
    /** Draw every corner label even while a keyboard look hides them (LookLegendPolicy). */
    @JvmField var look_show_hints = Defaults.LOOK_SHOW_HINTS
    @JvmField var look_key_preview = Defaults.LOOK_KEY_PREVIEW
    @JvmField var look_space_language = Defaults.LOOK_SPACE_LANGUAGE
    @JvmField var look_backdrop_motion = Defaults.LOOK_BACKDROP_MOTION
    /** The user's tuning of the moving backdrops (`look_motion_*`, `look_scene_crisp`, `look_scene_true_black`). */
    @JvmField var look_motion_tuning = tribixbite.cleverkeys.theme.SceneMotionTuning.fromPercent(Defaults.LOOK_MOTION_SPEED, Defaults.LOOK_MOTION_INTENSITY, Defaults.LOOK_MOTION_TWINKLE, Defaults.LOOK_SCENE_CRISP)
    @JvmField var clipboard_history_enabled = Defaults.CLIPBOARD_HISTORY_ENABLED
    @JvmField var clipboard_history_limit = Defaults.CLIPBOARD_HISTORY_LIMIT_FALLBACK
    @JvmField var clipboard_pane_height_percent = Defaults.CLIPBOARD_PANE_HEIGHT_PERCENT
    @JvmField var clipboard_max_item_size_kb = Defaults.CLIPBOARD_MAX_ITEM_SIZE_KB_FALLBACK
    @JvmField var clipboard_limit_type: String? = Defaults.CLIPBOARD_LIMIT_TYPE
    @JvmField var clipboard_size_limit_mb = Defaults.CLIPBOARD_SIZE_LIMIT_MB_FALLBACK
    @JvmField var clipboard_exclude_password_managers = Defaults.CLIPBOARD_EXCLUDE_PASSWORD_MANAGERS  // Skip clipboard from password managers
    @JvmField var clipboard_respect_sensitive_flag = Defaults.CLIPBOARD_RESPECT_SENSITIVE_FLAG  // #86: Respect Android 13+ IS_SENSITIVE flag
    @JvmField var clipboard_history_duration = Defaults.CLIPBOARD_HISTORY_DURATION_FALLBACK  // Minutes; -1 = never expire
    @JvmField var clipboard_text_only = Defaults.CLIPBOARD_TEXT_ONLY  // v4: Hide media entries from all tabs (text-only display)
    @JvmField var clipboard_pinned_enabled = Defaults.CLIPBOARD_PINNED_ENABLED  // v4: Show/hide pinned tab
    @JvmField var clipboard_todo_enabled = Defaults.CLIPBOARD_TODO_ENABLED  // v4: Show/hide todo tab
    @JvmField var clipboard_swipe_delete_enabled = Defaults.CLIPBOARD_SWIPE_DELETE_ENABLED  // GH #175(2): swipe a row to delete it
    @JvmField var clipboard_media_enabled = Defaults.CLIPBOARD_MEDIA_ENABLED  // v4: Enable media clipboard (images, videos, PDFs)
    @JvmField var clipboard_max_media_size_mb = Defaults.CLIPBOARD_MAX_MEDIA_SIZE_MB  // v4: Max media file size in MB

    // URL sanitization toggles (Chunk 3 — applies to clipboard text inserts only)
    @JvmField var clipboard_sanitize_links_enabled = Defaults.CLIPBOARD_SANITIZE_LINKS_ENABLED
    @JvmField var clipboard_embed_enrich_enabled = Defaults.CLIPBOARD_EMBED_ENRICH_ENABLED
    @JvmField var clipboard_custom_rules_enabled = Defaults.CLIPBOARD_CUSTOM_RULES_ENABLED
    @JvmField var clipboard_custom_rules_uri: String? = null   // SAF persisted URI as String, null = no file picked
    // When sanitization actually cleans a copied URL, also overwrite the Android system
    // clipboard with the cleaned form so pastes from ANY app deliver the sanitized URL
    // (not just CleverKeys' own clipboard panel). Default ON — only acts when a sanitize
    // toggle is enabled AND a URL was actually changed, so it's a no-op otherwise.
    @JvmField var clipboard_sanitize_system_clipboard = Defaults.CLIPBOARD_SANITIZE_SYSTEM_CLIPBOARD

    // GIF Panel
    @JvmField var gif_enabled = Defaults.GIF_ENABLED
    /** Voice input master switch; key [tribixbite.cleverkeys.stt.VoicePacks.PREF_ENABLED]. */
    @JvmField var voice_input_enabled = Defaults.VOICE_INPUT_ENABLED
    @JvmField var gif_thumbnail_columns = Defaults.GIF_THUMBNAIL_COLUMNS

    @JvmField var continuous_swipe_enabled = Defaults.CONTINUOUS_SWIPE_ENABLED
    @JvmField var swipe_typing_enabled = Defaults.SWIPE_TYPING_ENABLED
    @JvmField var swipe_on_password_fields = Defaults.SWIPE_ON_PASSWORD_FIELDS  // #39: Reenable swipe typing on password fields

    /**
     * Runtime state, not a preference: the focused field is a password field
     * ([setFocusedFieldPassword], from `CleverKeysService.onStartInputView`). With
     * [swipe_on_password_fields] off, the published snapshot then has swipe typing off
     * ([snapshotSwipeTyping]), so the touch layer treats every gesture there as a tap or a short
     * swipe and types its key (robustness audit 2026-12-10, F10). Before, the gesture was decoded
     * as a word and dropped by the result pipeline: nothing typed in a masked field. The live
     * [swipe_typing_enabled] (the preference) is left alone: the bar setup and other readers of
     * it are not about this field.
     */
    var focused_field_is_password = false
        private set
    @JvmField var swipe_show_debug_scores = Defaults.SWIPE_SHOW_DEBUG_SCORES
    @JvmField var suggestion_bar_scores = Defaults.SUGGESTION_BAR_SCORES // Opt-in score under each suggestion
    @JvmField var suggestion_provenance_markers = Defaults.SUGGESTION_PROVENANCE_MARKERS // Opt-in origin markers in the suggestion bar (audit §2.3 Tier 2)
    @JvmField var show_exact_typed_word = Defaults.SHOW_EXACT_TYPED_WORD  // #42: Tap-to-add exact typed word to dictionary
    @JvmField var word_prediction_enabled = Defaults.WORD_PREDICTION_ENABLED
    @JvmField var suggestion_bar_opacity = Defaults.SUGGESTION_BAR_OPACITY

    // Word prediction scoring weights
    @JvmField var prediction_context_boost = Defaults.PREDICTION_CONTEXT_BOOST
    @JvmField var prediction_frequency_scale = Defaults.PREDICTION_FREQUENCY_SCALE
    @JvmField var context_aware_predictions_enabled = Defaults.CONTEXT_AWARE_PREDICTIONS_ENABLED // Phase 7.1: Dynamic N-gram learning
    @JvmField var personalized_learning_enabled = Defaults.PERSONALIZED_LEARNING_ENABLED // Phase 7.2: Personalized word frequency learning
    @JvmField var on_device_learning_enabled = Defaults.ON_DEVICE_LEARNING_ENABLED // MASTER privacy gate over ALL typing-behavior learning (Task A 2026-08-06; opt-in on fresh installs since v2.0, upgrades seeded ON by the v4 migration)
    // G3 read switches (2026-11-29): which learned data is USED, independent of the learn switches.
    @JvmField var next_word_use_learned = Defaults.NEXT_WORD_USE_LEARNED
    @JvmField var completions_use_learned = Defaults.COMPLETIONS_USE_LEARNED
    @JvmField var next_word_use_learned_incognito = Defaults.NEXT_WORD_USE_LEARNED_INCOGNITO
    @JvmField var completions_use_learned_incognito = Defaults.COMPLETIONS_USE_LEARNED_INCOGNITO
    @JvmField var next_word_prediction_enabled = Defaults.NEXT_WORD_PREDICTION_ENABLED // Gboard-style next-word: shipped LM, plus learned context when learning is on
    @JvmField var context_source = Defaults.CONTEXT_SOURCE // which context LM feeds scoring: both | learned_only | static_only
    @JvmField var personalization_weight = Defaults.PERSONALIZATION_WEIGHT // continuous personalization strength (0=off … 2=double)
    @JvmField var personalization_max_words = Defaults.PERSONALIZATION_MAX_WORDS // learned-vocabulary size cap
    @JvmField var learning_aggression = Defaults.LEARNING_AGGRESSION // Phase 7.2: Learning aggression level

    // Multi-language support (Phase 8.3 & 8.4)
    @JvmField var enable_multilang = Defaults.ENABLE_MULTILANG // Phase 8.3: Enable multi-language support
    /**
     * D2: `pref_german_swiss_spelling` — German lexicons are loaded with `ss` for `ß`
     * ([SwissSpelling]). The keyboard reloads them when this flips ([ActiveLanguageSync]); the
     * loaders themselves read the STORED value ([LanguagePrefs.germanSwissSpelling]).
     */
    @JvmField var german_swiss_spelling = Defaults.GERMAN_SWISS_SPELLING
    /**
     * The ACTIVE primary language — what prediction, autocorrect, learning, the n-gram/static LM,
     * contractions and swipe routing serve. Equals `pref_primary_language` unless the current
     * layout carries a language binding (GH #186/#61), in which case it is the bound language.
     * Settings and the language toggles read/write the PREFERENCE, never this field.
     */
    @JvmField var primary_language = Defaults.PRIMARY_LANGUAGE
    /**
     * GH #186/#61: each layout's EFFECTIVE language binding (null = unbound), index-aligned with
     * [layouts]. Resolved by [LayoutLanguageBinding.effective] when the layouts are loaded.
     */
    @JvmField var layout_languages: List<String?> = emptyList()
    /** `pref_primary_language` — the user's choice for unbound layouts. */
    private var user_primary_language = Defaults.PRIMARY_LANGUAGE
    /** `pref_secondary_language` ("none" = no secondary). */
    private var user_secondary_language = Defaults.SECONDARY_LANGUAGE
    /**
     * The ACTIVE secondary language, or null for single-language typing: the preference
     * secondary while Multi-Language is on and the current layout is unbound; always null on a
     * bound layout (#61 — no word mixing). Every consumer that loads or merges a secondary
     * reads THIS, not the preferences.
     */
    @JvmField var active_secondary_language: String? = null
    /** Non-null while the current layout is bound to a language (then == [primary_language]). */
    @JvmField var layout_bound_language: String? = null
    @JvmField var auto_detect_language = Defaults.AUTO_DETECT_LANGUAGE // Phase 8.3: Auto-detect language from context
    @JvmField var language_detection_sensitivity = Defaults.LANGUAGE_DETECTION_SENSITIVITY // Phase 8.3: Detection sensitivity (0.0-1.0)
    @JvmField var secondary_prediction_weight = Defaults.SECONDARY_PREDICTION_WEIGHT // v1.1.94: Weight for secondary predictions

    // Auto-correction settings
    @JvmField var autocorrect_enabled = Defaults.AUTOCORRECT_ENABLED
    @JvmField var autocorrect_min_word_length = Defaults.AUTOCORRECT_MIN_WORD_LENGTH
    @JvmField var autocorrect_char_match_threshold = Defaults.AUTOCORRECT_CHAR_MATCH_THRESHOLD
    @JvmField var autocorrect_confidence_min_frequency = Defaults.AUTOCORRECT_MIN_FREQUENCY
    /** Issue #72: Auto-capitalize "I" and contractions (i'm → I'm, i'll → I'll) */
    @JvmField var autocapitalize_i_words = Defaults.AUTOCAPITALIZE_I_WORDS

    // Fuzzy matching configuration
    @JvmField var autocorrect_max_length_diff = Defaults.AUTOCORRECT_MAX_LENGTH_DIFF
    @JvmField var autocorrect_prefix_length = Defaults.AUTOCORRECT_PREFIX_LENGTH

    // Swipe scoring weights

    /**
     * Every autocorrect weight and switch beyond the basic settings above, built in [refresh]
     * from prefs. Null (an Objenesis test Config) means `AutocorrectTuning.DEFAULT`; read it
     * through `AutocorrectTuning.of(config)`.
     */
    @JvmField var autocorrect_tuning: AutocorrectTuning? = null

    // Swipe autocorrect configuration
    @JvmField var swipe_final_autocorrect_enabled = Defaults.SWIPE_FINAL_AUTOCORRECT_ENABLED

    // Short gesture configuration
    @JvmField var short_gestures_enabled = Defaults.SHORT_GESTURES_ENABLED
    // Unit-typed (PercentOfKey): consumers must convert via .toPx(keyDiagonal) — raw
    // px-vs-percent comparisons no longer compile. (Value classes can't be @JvmField;
    // the codebase is pure Kotlin, so nothing needed the Java field exposure.)
    var short_gesture_min_distance = PercentOfKey(Defaults.SHORT_GESTURE_MIN_DISTANCE)
    var short_gesture_max_distance = PercentOfKey(Defaults.SHORT_GESTURE_MAX_DISTANCE) // The short/long boundary (50-140 since 2026-12-13, F2): at/below = short swipe, beyond = word swipe. ("200=disabled" was a UI label that was never implemented; retired.)
    /**
     * EFFECTIVE "short swipes only" mode (GH #147/#87): the `short_swipes_only` preference AND
     * [short_gestures_enabled] (the mode is a variant of short swipes, so it means nothing with
     * them off). While true, [refresh] also forces [swipe_typing_enabled] false — a gesture
     * cannot be both "always a short swipe" and "a word swipe past the boundary". The stored
     * `swipe_typing_enabled` preference is untouched, so turning the mode off restores it.
     */
    @JvmField var short_swipes_only = Defaults.SHORT_SWIPES_ONLY

    // Hold-then-select subkey popover
    @JvmField var subkey_popover_enabled = Defaults.SUBKEY_POPOVER_ENABLED
    @JvmField var subkey_popover_neutral_width = Defaults.SUBKEY_POPOVER_NEUTRAL_WIDTH
    @JvmField var subkey_popover_neutral_height = Defaults.SUBKEY_POPOVER_NEUTRAL_HEIGHT

    // Selection-delete mode configuration (backspace swipe+hold)
    @JvmField var selection_delete_vertical_threshold = Defaults.SELECTION_DELETE_VERTICAL_THRESHOLD  // % of key height to trigger vertical selection
    @JvmField var selection_delete_vertical_speed = Defaults.SELECTION_DELETE_VERTICAL_SPEED    // Speed multiplier for vertical (0.1-1.0)
    /** GH #190: true = follow-finger (position-proportional) selection, false = speed by distance. */
    @JvmField var selection_delete_follow_finger = Defaults.SELECTION_DELETE_MODE == Defaults.SELECTION_DELETE_MODE_FOLLOW
    /** GH #190: follow-finger step, px per character (from `selection_delete_step_dp`). */
    @JvmField var selection_delete_step_px = 0f
    /**
     * Stillness radius of a hold, px: [HOLD_STILLNESS_DP] at this display's density. Was a raw
     * 15 px (robustness audit 2026-12-10, F9): 5.7 dp at 420 dpi, 4.3 dp at 560 dpi, half the
     * platform touch slop, so a held finger that settled 20 px away on a 1440 px phone got no
     * popover and no repeat.
     */
    @JvmField var hold_stillness_px = 0f

    // Gesture timing configuration (exposed hardcoded constants)
    @JvmField var tap_duration_threshold = Defaults.TAP_DURATION_THRESHOLD.toLong() // Max duration for a tap gesture (ms)
    @JvmField var double_space_to_period = Defaults.DOUBLE_SPACE_TO_PERIOD // Enable double-space-to-period feature
    @JvmField var double_space_threshold = Defaults.DOUBLE_SPACE_THRESHOLD.toLong() // Max time between spaces for period replacement (ms)
    @JvmField var smart_punctuation = Defaults.SMART_PUNCTUATION // Attach punctuation to end of last word (no space before)
    @JvmField var space_before_opening_punctuation = Defaults.SPACE_BEFORE_OPENING_PUNCTUATION // Space before ( " ' $ @ after a committed word
    @JvmField var swipe_min_dwell_time = Defaults.SWIPE_MIN_DWELL_TIME.toLong() // Min time to register a key during swipe (ms)
    @JvmField var swipe_noise_threshold = Defaults.SWIPE_NOISE_THRESHOLD // Min distance to register movement (pixels)
    @JvmField var swipe_high_velocity_threshold = Defaults.SWIPE_HIGH_VELOCITY_THRESHOLD // Velocity threshold for fast swipes (px/sec)
    /** Word-candidacy path, % of a one-unit key's width (`swipe_min_distance_percent`, F3). */
    @JvmField var swipe_min_distance_percent = Defaults.SWIPE_MIN_DISTANCE_PERCENT
    @JvmField var swipe_min_key_distance = Defaults.SWIPE_MIN_KEY_DISTANCE // Minimum distance between keys during swipe (pixels)

    // Slider speed configuration
    @JvmField var slider_speed_smoothing = Defaults.SLIDER_SPEED_SMOOTHING // Smoothing factor for slider speed (0.0-1.0)
    @JvmField var slider_speed_max = Defaults.SLIDER_SPEED_MAX // Maximum slider speed multiplier

    // Swipe trail appearance
    @JvmField var swipe_trail_enabled = Defaults.SWIPE_TRAIL_ENABLED // Show swipe trail during gesture
    @JvmField var swipe_trail_effect = Defaults.SWIPE_TRAIL_EFFECT // Trail effect: none, solid, glow, rainbow, fade, sparkle (default)
    @JvmField var swipe_trail_color = Defaults.SWIPE_TRAIL_COLOR // Trail color
    @JvmField var swipe_trail_width = Defaults.SWIPE_TRAIL_WIDTH // Trail stroke width in dp
    @JvmField var swipe_trail_glow_radius = Defaults.SWIPE_TRAIL_GLOW_RADIUS // Glow effect radius in dp (smaller = crisper)

    // Swipe prediction configuration
    @JvmField var swipe_debug_detailed_logging = Defaults.SWIPE_DEBUG_DETAILED_LOGGING
    // WP9 R-1 step 7 (v1.2): swipe engine mode — "ctc" | "geometric".
    // G5 adds "ctc".
    @JvmField var swipe_engine_mode = Defaults.SWIPE_ENGINE_MODE
    // Full Geometric Settings knobs (read by GeometricEngineAdapter per decode).
    @JvmField var geo_max_results = Defaults.GEO_MAX_RESULTS
    @JvmField var geo_frequency_weight = Defaults.GEO_FREQUENCY_WEIGHT
    @JvmField var geo_endpoint_inset_kw = Defaults.GEO_ENDPOINT_INSET_KW
    // CTC engine knob (read by CtcEngineAdapter per decode).
    @JvmField var ctc_beam_width = Defaults.CTC_BEAM_WIDTH
    @JvmField var swipe_context_rescoring = Defaults.SWIPE_CONTEXT_RESCORING
    @Volatile @JvmField var custom_terminal_packages: Set<String> = emptySet()
    @JvmField var auto_space_after_suggestion = Defaults.AUTO_SPACE_AFTER_SUGGESTION  // Add trailing space after selecting suggestion
    @JvmField var auto_space_before_suggestion = Defaults.AUTO_SPACE_BEFORE_SUGGESTION  // Add leading space before tapped suggestion
    @JvmField var backspace_undo_swipe = Defaults.BACKSPACE_UNDO_SWIPE  // Backspace after swipe deletes entire swiped word
    @JvmField var backspace_undo_autocorrect = Defaults.BACKSPACE_UNDO_AUTOCORRECT  // #110: Backspace after autocorrect reverts to original word
    /** Delete word removes one `key=value` pair in text that has them (`delete_word_url_pairs`). */
    @JvmField var delete_word_url_pairs = Defaults.DELETE_WORD_URL_PAIRS

    // Beam search tuning
    @JvmField var swipe_smoothing_window = Defaults.SWIPE_SMOOTHING_WINDOW

    /** Signed percent of one key row to shift raw touch Y by. 0 = off. See refresh(). */
    @JvmField var finger_occlusion_offset = Defaults.FINGER_OCCLUSION_OFFSET

    // Swipe trajectory resampling
    // NOTE: Custom encoder/decoder paths removed - feature not implemented

    // Language-specific prefix boost (for non-English primary languages)

    // ONNX Runtime settings (requires app restart to take effect)
    @JvmField var onnx_xnnpack_threads = Defaults.ONNX_XNNPACK_THREADS

    // Dynamically set
    @JvmField var shouldOfferVoiceTyping = false
    @JvmField var actionLabel: String? = null
    @JvmField var actionId = 0
    @JvmField var swapEnterActionKey = false
    @JvmField var extra_keys_subtype: ExtraKeys? = null
    @JvmField var extra_keys_param: Map<KeyValue, KeyboardData.PreferredPos> = emptyMap()
    @JvmField var extra_keys_custom: Map<KeyValue, KeyboardData.PreferredPos> = emptyMap()

    @JvmField var orientation_landscape = false
    @JvmField var foldable_unfolded = false
    /** The keyboard shows in two halves now ([SplitKeyboardPrefs.active], [KeyboardSplitter]). */
    @JvmField var split_active = false
    @JvmField var split_repeat_middle_keys = Defaults.SPLIT_REPEAT_MIDDLE_KEYS
    @JvmField var wide_screen = false
    @JvmField var version = 0

    private var current_layout_narrow = 0
    private var current_layout_wide = 0

    /**
     * Immutable capture of the fields the touch and draw hot paths read (ARC-072).
     *
     * [refresh] rewrites the vars above one assignment at a time, on whatever thread asked
     * for the config change; a gesture or frame already in flight keeps reading them as they
     * change and can mix old and new values. Hot-path consumers therefore capture this
     * reference ONCE per unit of work (a gesture at pointer-down, a frame at draw start) and
     * read every value from the captured object, so a refresh applies cleanly from the next
     * unit onward. See `prefs/ConfigSnapshot.kt`.
     *
     * Seeded here from the declared field defaults purely so the property is non-null for the
     * whole of `init`; the [refresh] call below immediately replaces it with the real
     * preferences-backed capture. Rebuilt only on config change — never per touch or frame.
     */
    @Volatile
    var snapshot: ConfigSnapshot = buildSnapshot()
        private set

    init {
        repairCorruptedFloatPreferences(_prefs)
        refresh(res, foldableUnfolded)
    }

    fun refresh(res: Resources, foldableUnfolded: Boolean?) {
        version++
        // Memoized key modifications read Config; drop them with the old values.
        KeyModifier.invalidateModifyMemo()
        val dm = res.displayMetrics
        orientation_landscape = res.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        this.foldable_unfolded = foldableUnfolded ?: false

        var characterSizeScale = 1f
        val show_numpad_s = safeGetString(_prefs, "show_numpad", Defaults.SHOW_NUMPAD)
        show_numpad = "always" == show_numpad_s

        if (orientation_landscape) {
            if ("landscape" == show_numpad_s) show_numpad = true
            keyboardHeightPercent = KeyboardHeightPrefs.percent(_prefs, landscape = true, unfolded = this.foldable_unfolded)
            characterSizeScale = 1.25f
        } else {
            keyboardHeightPercent = KeyboardHeightPrefs.percent(_prefs, landscape = false, unfolded = this.foldable_unfolded)
        }

        split_active = SplitKeyboardPrefs.active(
            mode = SplitKeyboardPrefs.mode(_prefs),
            foldable = foldableDevice,
            smallestWidthDp = res.configuration.smallestScreenWidthDp,
            numberPadBeside = show_numpad,
        )
        split_repeat_middle_keys = SplitKeyboardPrefs.repeatMiddleKeys(_prefs)

        // Keep nulls - they represent SystemLayout entries (resolved to localeTextLayout at runtime).
        // GH #186/#61: each entry's effective language binding is loaded in the same pass.
        // Per-layout theme bindings are loaded in the same pass.
        // Per-layout key-geometry overrides (gaps, border) too.
        val loaded = LayoutsPreference.loadLayoutsWithBindings(res, _prefs)
        layouts = loaded.layouts
        layout_languages = loaded.languages
        layout_themes = loaded.themes
        layout_key_geometry = loaded.keyGeometry
        layout_embedded_themes = loaded.embeddedThemes
        inverse_numpad = safeGetString(_prefs, "numpad_layout", Defaults.NUMPAD_LAYOUT) == "low_first"
        scale_numpad_height = safeGetBoolean(_prefs, "scale_numpad_height", Defaults.SCALE_NUMPAD_HEIGHT)

        val number_row = safeGetString(_prefs, "number_row", Defaults.NUMBER_ROW)
        add_number_row = number_row != "no_number_row"
        number_row_symbols = number_row == "symbols"

        val dpi_ratio = maxOf(dm.xdpi, dm.ydpi) / minOf(dm.xdpi, dm.ydpi)
        val swipe_scaling = minOf(dm.widthPixels, dm.heightPixels) / 10f * dpi_ratio
        val swipe_dist_value = (safeGetString(_prefs, "swipe_dist", Defaults.SWIPE_DIST).toFloatOrNull()
            ?.takeIf { it.isFinite() } ?: Defaults.SWIPE_DIST_FALLBACK).coerceIn(SettingsRanges.ImportEnvelope.SWIPE_DIST)
        swipe_dist_px = swipe_dist_value / 25f * swipe_scaling

        // F-3: floor at 1% (SettingsRanges) — 0 makes slide_step_px 0 and
        // Pointers.Sliding divides by it (right-swipe emits repeat −1).
        val slider_sensitivity = (safeGetString(_prefs, "slider_sensitivity", Defaults.SLIDER_SENSITIVITY).toFloatOrNull()?.takeIf { it.isFinite() } ?: Defaults.SLIDER_SENSITIVITY_FALLBACK)
            .coerceIn(
                SettingsRanges.SLIDER_SENSITIVITY_PERCENT.first.toFloat(),
                SettingsRanges.SLIDER_SENSITIVITY_PERCENT.last.toFloat()
            ) / 100f
        slide_step_px = slider_sensitivity * swipe_scaling

        vibrate_custom = safeGetBoolean(_prefs, "vibrate_custom", Defaults.VIBRATE_CUSTOM)
        vibrate_duration = safeGetInt(_prefs, "vibrate_duration", Defaults.VIBRATE_DURATION).toLong()
        // Master haptic toggle - "vibration_enabled" key from Settings UI
        haptic_enabled = safeGetBoolean(_prefs, "vibration_enabled", Defaults.HAPTIC_ENABLED)
        // Per-event haptic feedback toggles (only matter if haptic_enabled is true)
        haptic_key_press = safeGetBoolean(_prefs, "haptic_key_press", Defaults.HAPTIC_KEY_PRESS)
        haptic_prediction_tap = safeGetBoolean(_prefs, "haptic_prediction_tap", Defaults.HAPTIC_PREDICTION_TAP)
        haptic_trackpoint_activate = safeGetBoolean(_prefs, "haptic_trackpoint_activate", Defaults.HAPTIC_TRACKPOINT_ACTIVATE)
        haptic_long_press = safeGetBoolean(_prefs, "haptic_long_press", Defaults.HAPTIC_LONG_PRESS)
        haptic_swipe_complete = safeGetBoolean(_prefs, "haptic_swipe_complete", Defaults.HAPTIC_SWIPE_COMPLETE)
        longPressTimeout = safeGetIntIn(_prefs, "longpress_timeout", Defaults.LONGPRESS_TIMEOUT,
            SettingsRanges.ImportEnvelope.LONGPRESS_TIMEOUT).toLong()
        longPressInterval = safeGetInt(_prefs, "longpress_interval", Defaults.LONGPRESS_INTERVAL)
            .coerceIn(SettingsRanges.LONGPRESS_INTERVAL.first, SettingsRanges.LONGPRESS_INTERVAL.last).toLong()
        keyrepeat_enabled = safeGetBoolean(_prefs, "keyrepeat_enabled", Defaults.KEYREPEAT_ENABLED)
        keyrepeat_backspace_only = safeGetBoolean(_prefs, "keyrepeat_backspace_only", Defaults.KEYREPEAT_BACKSPACE_ONLY)

        // Screen dimensions for percentage calculations: the stable display size (ScreenSize),
        // not dm, whose height changes meaning after the IME's first configuration change on
        // Android 15+ (night-mode switch → shorter keyboard, 2026-10-27).
        applyScreenSize(dm.widthPixels, dm.heightPixels)

        // Margin settings (percentage of screen dimensions)
        margin_bottom = get_percent_pref_oriented_height(
            MarginPrefKeys.BOTTOM,
            Defaults.MARGIN_BOTTOM_PORTRAIT,
            Defaults.MARGIN_BOTTOM_LANDSCAPE
        )
        margin_left = get_percent_pref_oriented_width(
            MarginPrefKeys.LEFT,
            Defaults.MARGIN_LEFT_PORTRAIT,
            Defaults.MARGIN_LEFT_LANDSCAPE
        )
        margin_right = get_percent_pref_oriented_width(
            MarginPrefKeys.RIGHT,
            Defaults.MARGIN_RIGHT_PORTRAIT,
            Defaults.MARGIN_RIGHT_LANDSCAPE
        )
        // Legacy fallback for horizontal_margin (used by Theme.kt)
        @Suppress("DEPRECATION")
        horizontal_margin = (margin_left + margin_right) / 2

        key_vertical_margin = get_dip_pref(dm, "key_vertical_margin", Defaults.KEY_VERTICAL_MARGIN) / 100
        key_horizontal_margin = get_dip_pref(dm, "key_horizontal_margin", Defaults.KEY_HORIZONTAL_MARGIN) / 100

        labelBrightness = safeGetIntIn(_prefs, "label_brightness", Defaults.LABEL_BRIGHTNESS,
            SettingsRanges.OPACITY_PERCENT) * 255 / 100
        keyboardOpacity = safeGetIntIn(_prefs, "keyboard_opacity", Defaults.KEYBOARD_OPACITY,
            SettingsRanges.OPACITY_PERCENT) * 255 / 100
        keyOpacity = safeGetIntIn(_prefs, "key_opacity", Defaults.KEY_OPACITY,
            SettingsRanges.OPACITY_PERCENT) * 255 / 100
        keyActivatedOpacity = safeGetIntIn(_prefs, "key_activated_opacity", Defaults.KEY_ACTIVATED_OPACITY,
            SettingsRanges.OPACITY_PERCENT) * 255 / 100
        keyBorderOpacity = safeGetIntIn(_prefs, KeyBorderOpacityMigration.PREF_KEY, Defaults.KEY_BORDER_OPACITY,
            SettingsRanges.OPACITY_PERCENT) * 255 / 100

        borderConfig = safeGetBoolean(_prefs, "border_config", Defaults.BORDER_CONFIG)
        look_show_hints = safeGetBoolean(_prefs, "look_show_hints", Defaults.LOOK_SHOW_HINTS)
        look_key_preview = safeGetBoolean(_prefs, "look_key_preview", Defaults.LOOK_KEY_PREVIEW)
        look_space_language = safeGetBoolean(_prefs, "look_space_language", Defaults.LOOK_SPACE_LANGUAGE)
        look_backdrop_motion = safeGetBoolean(_prefs, "look_backdrop_motion", Defaults.LOOK_BACKDROP_MOTION)
        // fromPercent clamps each to SettingsRanges.LOOK_MOTION_* (the same ranges).
        look_motion_tuning = tribixbite.cleverkeys.theme.SceneMotionTuning.fromPercent(
            speed = safeGetInt(_prefs, "look_motion_speed", Defaults.LOOK_MOTION_SPEED),
            intensity = safeGetInt(_prefs, "look_motion_intensity", Defaults.LOOK_MOTION_INTENSITY),
            twinkle = safeGetInt(_prefs, "look_motion_twinkle", Defaults.LOOK_MOTION_TWINKLE),
            crisp = safeGetBoolean(_prefs, "look_scene_crisp", Defaults.LOOK_SCENE_CRISP),
            resumeMs = safeGetInt(_prefs, "look_motion_resume_ms", Defaults.LOOK_MOTION_RESUME_MS),
            idleSeconds = safeGetInt(_prefs, "look_motion_idle_s", Defaults.LOOK_MOTION_IDLE_S),
            fps = safeGetInt(_prefs, "look_motion_fps", Defaults.LOOK_MOTION_FPS),
            overlay = safeGetBoolean(_prefs, "look_scene_overlay", Defaults.LOOK_SCENE_OVERLAY),
            trueBlack = safeGetBoolean(_prefs, "look_scene_true_black", Defaults.LOOK_SCENE_TRUE_BLACK),
        )
        customBorderRadius = safeGetInt(_prefs, "custom_border_radius", Defaults.CUSTOM_BORDER_RADIUS) / 100f
        customBorderLineWidth = get_dip_pref(dm, "custom_border_line_width", Defaults.CUSTOM_BORDER_LINE_WIDTH.toFloat())
        double_tap_lock_shift = safeGetBoolean(_prefs, "lock_double_tap", Defaults.DOUBLE_TAP_LOCK_SHIFT)
        characterSize = safeGetFloat(_prefs, "character_size", Defaults.CHARACTER_SIZE)
            .coerceInFinite(SettingsRanges.CHARACTER_SIZE, Defaults.CHARACTER_SIZE) * characterSizeScale
        secondary_label_size_scale = safeGetFloat(_prefs, "secondary_label_size_scale", Defaults.SECONDARY_LABEL_SIZE_SCALE)
            .coerceInFinite(SettingsRanges.SECONDARY_LABEL_SIZE_SCALE, Defaults.SECONDARY_LABEL_SIZE_SCALE)
        // The global theme preference. The EFFECTIVE theme (themeName/theme) is resolved at the
        // end of refresh, once the layouts, the selection and wide_screen are known.
        user_theme_name = safeGetString(_prefs, "theme", Defaults.THEME)
        autocapitalisation = safeGetBoolean(_prefs, "autocapitalisation", Defaults.AUTOCAPITALISATION)
        switch_input_immediate = safeGetBoolean(_prefs, "switch_input_immediate", Defaults.SWITCH_INPUT_IMMEDIATE)
        enter_always_newline = safeGetBoolean(_prefs, "enter_always_newline", Defaults.ENTER_ALWAYS_NEWLINE)
        extra_keys_param = ExtraKeysPreference.get_extra_keys(_prefs) ?: emptyMap()
        extra_keys_custom = CustomExtraKeysPreference.get(_prefs) ?: emptyMap()
        selected_number_layout = NumberLayout.of_string(safeGetString(_prefs, "number_entry_layout", Defaults.NUMBER_ENTRY_LAYOUT))
        current_layout_narrow = safeGetInt(_prefs, "current_layout_portrait", 0)
        current_layout_wide = safeGetInt(_prefs, "current_layout_landscape", 0)
        // The capture switches share one stored-settings reader with the clipboard service
        // ([ClipboardCaptureSettings], Fable audit 2026-11-26).
        val clipboardCapture = ClipboardCaptureSettings.fromSettings(_prefs)
        clipboard_history_enabled = clipboardCapture.historyEnabled

        // The History limits share one stored-settings reader with the clipboard service, which
        // reads them from the store directly ([ClipboardHistoryLimits], S8 follow-up 2026-11-25).
        val clipboardLimits = ClipboardHistoryLimits.fromSettings(_prefs)
        clipboard_history_limit = clipboardLimits.maxEntries

        clipboard_pane_height_percent = safeGetInt(_prefs, "clipboard_pane_height_percent", Defaults.CLIPBOARD_PANE_HEIGHT_PERCENT)
            .coerceIn(SettingsRanges.CLIPBOARD_PANE_HEIGHT_PERCENT)

        clipboard_max_item_size_kb = clipboardLimits.maxItemSizeKb
        clipboard_limit_type = clipboardLimits.limitType
        clipboard_size_limit_mb = clipboardLimits.totalSizeMb

        clipboard_exclude_password_managers = clipboardCapture.excludePasswordManagers

        clipboard_history_duration = safeGetString(_prefs, "clipboard_history_duration", Defaults.CLIPBOARD_HISTORY_DURATION).toIntOrNull() ?: Defaults.CLIPBOARD_HISTORY_DURATION_FALLBACK

        clipboard_respect_sensitive_flag = clipboardCapture.respectSensitiveFlag

        // v4: Clipboard feature toggles
        clipboard_text_only = clipboardCapture.textOnly
        clipboard_pinned_enabled = safeGetBoolean(_prefs, "clipboard_pinned_enabled", Defaults.CLIPBOARD_PINNED_ENABLED)
        clipboard_todo_enabled = safeGetBoolean(_prefs, "clipboard_todo_enabled", Defaults.CLIPBOARD_TODO_ENABLED)
        clipboard_swipe_delete_enabled = safeGetBoolean(_prefs, "clipboard_swipe_delete_enabled", Defaults.CLIPBOARD_SWIPE_DELETE_ENABLED)
        clipboard_media_enabled = clipboardCapture.mediaEnabled
        // F-8: clamped through the shared range inside the reader (slider + validator + read site agree)
        clipboard_max_media_size_mb = clipboardCapture.maxMediaSizeMb

        // URL sanitization toggles (Chunk 3): ONE read implementation, shared with the
        // mid-session reload the clipboard service triggers (audit M3).
        reloadSanitizationSettings()

        // GIF Panel
        gif_enabled = safeGetBoolean(_prefs, "gif_enabled", Defaults.GIF_ENABLED)
        voice_input_enabled = safeGetBoolean(_prefs, "voice_input_enabled", Defaults.VOICE_INPUT_ENABLED)
        gif_thumbnail_columns = safeGetInt(_prefs, "gif_thumbnail_columns", Defaults.GIF_THUMBNAIL_COLUMNS)
            .coerceIn(SettingsRanges.GIF_THUMBNAIL_COLUMNS)

        continuous_swipe_enabled = safeGetBoolean(_prefs, "continuous_swipe_enabled", Defaults.CONTINUOUS_SWIPE_ENABLED)
        swipe_typing_enabled = safeGetBoolean(_prefs, "swipe_typing_enabled", Defaults.SWIPE_TYPING_ENABLED)
        swipe_on_password_fields = safeGetBoolean(_prefs, "swipe_on_password_fields", Defaults.SWIPE_ON_PASSWORD_FIELDS)
        swipe_show_debug_scores = safeGetBoolean(_prefs, "swipe_show_debug_scores", Defaults.SWIPE_SHOW_DEBUG_SCORES)
        suggestion_bar_scores = safeGetBoolean(_prefs, "suggestion_bar_scores", Defaults.SUGGESTION_BAR_SCORES)
        suggestion_provenance_markers = safeGetBoolean(_prefs, "suggestion_provenance_markers", Defaults.SUGGESTION_PROVENANCE_MARKERS)
        show_exact_typed_word = safeGetBoolean(_prefs, "show_exact_typed_word", Defaults.SHOW_EXACT_TYPED_WORD)
        word_prediction_enabled = safeGetBoolean(_prefs, "word_prediction_enabled", Defaults.WORD_PREDICTION_ENABLED)
        suggestion_bar_opacity = safeGetIntIn(_prefs, "suggestion_bar_opacity", Defaults.SUGGESTION_BAR_OPACITY,
            SettingsRanges.OPACITY_PERCENT)

        prediction_context_boost = safeGetFloat(_prefs, "prediction_context_boost", Defaults.PREDICTION_CONTEXT_BOOST)
            .coerceInFinite(SettingsRanges.PREDICTION_CONTEXT_BOOST, Defaults.PREDICTION_CONTEXT_BOOST)
        prediction_frequency_scale = safeGetFloat(_prefs, "prediction_frequency_scale", Defaults.PREDICTION_FREQUENCY_SCALE)
            .coerceInFinite(SettingsRanges.PREDICTION_FREQUENCY_SCALE, Defaults.PREDICTION_FREQUENCY_SCALE)
        context_aware_predictions_enabled = safeGetBoolean(_prefs, "context_aware_predictions_enabled", Defaults.CONTEXT_AWARE_PREDICTIONS_ENABLED)
        personalized_learning_enabled = safeGetBoolean(_prefs, "personalized_learning_enabled", Defaults.PERSONALIZED_LEARNING_ENABLED)
        on_device_learning_enabled = safeGetBoolean(_prefs, "on_device_learning_enabled", Defaults.ON_DEVICE_LEARNING_ENABLED)
        next_word_prediction_enabled = safeGetBoolean(_prefs, "next_word_prediction_enabled", Defaults.NEXT_WORD_PREDICTION_ENABLED)
        next_word_use_learned = safeGetBoolean(_prefs, "next_word_use_learned", Defaults.NEXT_WORD_USE_LEARNED)
        completions_use_learned = safeGetBoolean(_prefs, "completions_use_learned", Defaults.COMPLETIONS_USE_LEARNED)
        next_word_use_learned_incognito = safeGetBoolean(_prefs, "next_word_use_learned_incognito", Defaults.NEXT_WORD_USE_LEARNED_INCOGNITO)
        completions_use_learned_incognito = safeGetBoolean(_prefs, "completions_use_learned_incognito", Defaults.COMPLETIONS_USE_LEARNED_INCOGNITO)
        context_source = safeGetString(_prefs, "context_source", Defaults.CONTEXT_SOURCE)
        personalization_weight = safeGetFloat(_prefs, "personalization_weight", Defaults.PERSONALIZATION_WEIGHT)
            .coerceInFinite(SettingsRanges.PERSONALIZATION_WEIGHT, Defaults.PERSONALIZATION_WEIGHT)
        personalization_max_words = safeGetIntIn(_prefs, "personalization_max_words", Defaults.PERSONALIZATION_MAX_WORDS,
            SettingsRanges.PERSONALIZATION_MAX_WORDS)
        learning_aggression = safeGetString(_prefs, "learning_aggression", Defaults.LEARNING_AGGRESSION)

        // Multi-language settings (Phase 8.3 & 8.4)
        enable_multilang = safeGetBoolean(_prefs, LanguagePrefs.MULTILANG, Defaults.ENABLE_MULTILANG)
        german_swiss_spelling = LanguagePrefs.germanSwissSpelling(_prefs)
        // The user's language choices; the ACTIVE languages are resolved against the current
        // layout's binding at the end of refresh (recomputeActiveLanguages).
        user_primary_language = safeGetString(_prefs, LanguagePrefs.PRIMARY, Defaults.PRIMARY_LANGUAGE)
        user_secondary_language = safeGetString(_prefs, LanguagePrefs.SECONDARY, Defaults.SECONDARY_LANGUAGE)
        auto_detect_language = safeGetBoolean(_prefs, "pref_auto_detect_language", Defaults.AUTO_DETECT_LANGUAGE)
        // SlideBarPreference stores as Float (0.4-0.9), not Int
        language_detection_sensitivity = safeGetFloat(_prefs, "pref_language_detection_sensitivity", Defaults.LANGUAGE_DETECTION_SENSITIVITY)
            .coerceInFinite(SettingsRanges.LANGUAGE_DETECTION_SENSITIVITY, Defaults.LANGUAGE_DETECTION_SENSITIVITY)
        // v1.1.94: Secondary prediction weight (0.5-1.5)
        secondary_prediction_weight = safeGetFloat(_prefs, "pref_secondary_prediction_weight", Defaults.SECONDARY_PREDICTION_WEIGHT)
            .coerceInFinite(SettingsRanges.SECONDARY_PREDICTION_WEIGHT, Defaults.SECONDARY_PREDICTION_WEIGHT)

        autocorrect_enabled = safeGetBoolean(_prefs, "autocorrect_enabled", Defaults.AUTOCORRECT_ENABLED)
        autocorrect_min_word_length = safeGetInt(_prefs, "autocorrect_min_word_length", Defaults.AUTOCORRECT_MIN_WORD_LENGTH)
        autocorrect_char_match_threshold = safeGetFloat(_prefs, "autocorrect_char_match_threshold", Defaults.AUTOCORRECT_CHAR_MATCH_THRESHOLD)
            .coerceInFinite(SettingsRanges.ImportEnvelope.AUTOCORRECT_CHAR_MATCH_THRESHOLD, Defaults.AUTOCORRECT_CHAR_MATCH_THRESHOLD)
        autocorrect_confidence_min_frequency = safeGetInt(_prefs, "autocorrect_confidence_min_frequency", Defaults.AUTOCORRECT_MIN_FREQUENCY)
        // Issue #72: Auto-capitalize "I" words
        autocapitalize_i_words = safeGetBoolean(_prefs, "autocapitalize_i_words", Defaults.AUTOCAPITALIZE_I_WORDS)

        autocorrect_max_length_diff = safeGetIntIn(_prefs, "autocorrect_max_length_diff", Defaults.AUTOCORRECT_MAX_LENGTH_DIFF,
            SettingsRanges.AUTOCORRECT_MAX_LENGTH_DIFF)
        autocorrect_prefix_length = safeGetIntIn(_prefs, "autocorrect_prefix_length", Defaults.AUTOCORRECT_PREFIX_LENGTH,
            SettingsRanges.AUTOCORRECT_PREFIX_LENGTH)
        autocorrect_tuning = AutocorrectTuning.fromPrefs(_prefs)

        swipe_final_autocorrect_enabled = safeGetBoolean(_prefs, "swipe_final_autocorrect_enabled", Defaults.SWIPE_FINAL_AUTOCORRECT_ENABLED)

        // finger_occlusion_offset: percent of ONE KEY ROW to shift raw touch Y before the
        // decoders normalise it. Restored 2026-08-19 after the neural removal deprecated it as
        // engine-specific — it is not: the fingertip obscures the target, so touches land above
        // the intended key, and that is a property of the finger and the screen. Both engines
        // consume the same coordinates.
        //
        // Default 0, NOT the neural engine's 12.5%. That figure was never measured anywhere in
        // this repo's history, and CTC's 89.31 top-1 was achieved on UNCORRECTED human traces —
        // so a nonzero default would shift input away from the distribution the model was
        // trained on. Signed, because the correction runs both ways: users who overshoot need
        // the opposite sign to users who undershoot.
        finger_occlusion_offset = safeGetInt(_prefs, "finger_occlusion_offset", Defaults.FINGER_OCCLUSION_OFFSET)
            .coerceIn(SettingsRanges.FINGER_OCCLUSION_OFFSET)

        short_gestures_enabled = safeGetBoolean(_prefs, "short_gestures_enabled", Defaults.SHORT_GESTURES_ENABLED)
        val shortGesture = readShortGestureThresholds(_prefs)
        short_gesture_min_distance = shortGesture.min
        short_gesture_max_distance = shortGesture.max
        // GH #147/#87: read after BOTH inputs above. The mode overrides word swipes rather
        // than coexisting with them (see the field KDoc), so the live swipe_typing_enabled —
        // which every swipe consumer reads — is the preference minus this mode.
        short_swipes_only = short_gestures_enabled &&
            safeGetBoolean(_prefs, "short_swipes_only", Defaults.SHORT_SWIPES_ONLY)
        if (short_swipes_only) swipe_typing_enabled = false

        subkey_popover_enabled = safeGetBoolean(_prefs, "subkey_popover_enabled", Defaults.SUBKEY_POPOVER_ENABLED)
        subkey_popover_neutral_width = safeGetIntIn(_prefs, "subkey_popover_neutral_width", Defaults.SUBKEY_POPOVER_NEUTRAL_WIDTH,
            SettingsRanges.SUBKEY_POPOVER_NEUTRAL_PERCENT)
        subkey_popover_neutral_height = safeGetIntIn(_prefs, "subkey_popover_neutral_height", Defaults.SUBKEY_POPOVER_NEUTRAL_HEIGHT,
            SettingsRanges.SUBKEY_POPOVER_NEUTRAL_PERCENT)

        // Selection-delete mode configuration
        selection_delete_vertical_threshold = safeGetIntIn(_prefs, "selection_delete_vertical_threshold",
            Defaults.SELECTION_DELETE_VERTICAL_THRESHOLD, SettingsRanges.SELECTION_DELETE_VERTICAL_THRESHOLD)
        selection_delete_vertical_speed = safeGetFloat(_prefs, "selection_delete_vertical_speed", Defaults.SELECTION_DELETE_VERTICAL_SPEED)
            .coerceInFinite(SettingsRanges.SELECTION_DELETE_VERTICAL_SPEED, Defaults.SELECTION_DELETE_VERTICAL_SPEED)
        // GH #190: any value other than "follow" (including a corrupt one) keeps the
        // historical speed-by-distance joystick.
        selection_delete_follow_finger = safeGetString(_prefs, "selection_delete_mode", Defaults.SELECTION_DELETE_MODE)
            .lowercase(java.util.Locale.ROOT) == Defaults.SELECTION_DELETE_MODE_FOLLOW
        selection_delete_step_px = safeGetInt(_prefs, "selection_delete_step_dp", Defaults.SELECTION_DELETE_STEP_DP)
            .coerceIn(SettingsRanges.SELECTION_DELETE_STEP_DP) * dm.density
        hold_stillness_px = HOLD_STILLNESS_DP * dm.density

        // Gesture timing configuration
        tap_duration_threshold = safeGetIntIn(_prefs, "tap_duration_threshold", Defaults.TAP_DURATION_THRESHOLD,
            SettingsRanges.TAP_DURATION_THRESHOLD).toLong()
        double_space_to_period = safeGetBoolean(_prefs, "double_space_to_period", Defaults.DOUBLE_SPACE_TO_PERIOD)
        // The import envelope, not the slider: a 0..1000 value from an older build stays in effect.
        double_space_threshold = safeGetIntIn(_prefs, "double_space_threshold", Defaults.DOUBLE_SPACE_THRESHOLD,
            SettingsRanges.ImportEnvelope.DOUBLE_SPACE_THRESHOLD).toLong()
        smart_punctuation = safeGetBoolean(_prefs, "smart_punctuation", Defaults.SMART_PUNCTUATION)
        space_before_opening_punctuation = safeGetBoolean(_prefs,
            "space_before_opening_punctuation", Defaults.SPACE_BEFORE_OPENING_PUNCTUATION,
        )
        swipe_min_dwell_time = safeGetIntIn(_prefs, "swipe_min_dwell_time", Defaults.SWIPE_MIN_DWELL_TIME,
            SettingsRanges.SWIPE_MIN_DWELL_TIME).toLong()
        swipe_noise_threshold = safeGetFloat(_prefs, "swipe_noise_threshold", Defaults.SWIPE_NOISE_THRESHOLD)
            .coerceInFinite(SettingsRanges.SWIPE_NOISE_THRESHOLD, Defaults.SWIPE_NOISE_THRESHOLD)
        swipe_high_velocity_threshold = safeGetFloat(_prefs, "swipe_high_velocity_threshold", Defaults.SWIPE_HIGH_VELOCITY_THRESHOLD)
            .coerceInFinite(SettingsRanges.SWIPE_HIGH_VELOCITY_THRESHOLD, Defaults.SWIPE_HIGH_VELOCITY_THRESHOLD)
        swipe_min_distance_percent = safeGetIntIn(_prefs, "swipe_min_distance_percent", Defaults.SWIPE_MIN_DISTANCE_PERCENT,
            SettingsRanges.SWIPE_MIN_DISTANCE_PERCENT)
        swipe_min_key_distance = safeGetFloat(_prefs, "swipe_min_key_distance", Defaults.SWIPE_MIN_KEY_DISTANCE)
            .coerceInFinite(SettingsRanges.SWIPE_MIN_KEY_DISTANCE, Defaults.SWIPE_MIN_KEY_DISTANCE)

        // Slider speed configuration
        slider_speed_smoothing = safeGetFloat(_prefs, "slider_speed_smoothing", Defaults.SLIDER_SPEED_SMOOTHING)
            .coerceInFinite(SettingsRanges.SLIDER_SPEED_SMOOTHING, Defaults.SLIDER_SPEED_SMOOTHING)
        slider_speed_max = safeGetFloat(_prefs, "slider_speed_max", Defaults.SLIDER_SPEED_MAX)
            .coerceInFinite(SettingsRanges.SLIDER_SPEED_MAX, Defaults.SLIDER_SPEED_MAX)

        // Swipe trail appearance
        swipe_trail_enabled = safeGetBoolean(_prefs, "swipe_trail_enabled", Defaults.SWIPE_TRAIL_ENABLED)
        swipe_trail_effect = safeGetString(_prefs, "swipe_trail_effect", Defaults.SWIPE_TRAIL_EFFECT)
        swipe_trail_color = safeGetInt(_prefs, "swipe_trail_color", Defaults.SWIPE_TRAIL_COLOR)
        swipe_trail_width = safeGetFloat(_prefs, "swipe_trail_width", Defaults.SWIPE_TRAIL_WIDTH)
            .coerceInFinite(SettingsRanges.SWIPE_TRAIL_WIDTH, Defaults.SWIPE_TRAIL_WIDTH)
        swipe_trail_glow_radius = safeGetFloat(_prefs, "swipe_trail_glow_radius", Defaults.SWIPE_TRAIL_GLOW_RADIUS)
            .coerceInFinite(SettingsRanges.SWIPE_TRAIL_GLOW_RADIUS, Defaults.SWIPE_TRAIL_GLOW_RADIUS)

        custom_terminal_packages = (TerminalUtils.parseCustomPackages(
            safeGetString(_prefs, "custom_terminal_packages", Defaults.CUSTOM_TERMINAL_PACKAGES)
        ) as? TerminalUtils.PackageListResult.Valid)?.packages ?: emptySet()
        auto_space_after_suggestion = safeGetBoolean(_prefs, "auto_space_after_suggestion", Defaults.AUTO_SPACE_AFTER_SUGGESTION)
        auto_space_before_suggestion = safeGetBoolean(_prefs, "auto_space_before_suggestion", Defaults.AUTO_SPACE_BEFORE_SUGGESTION)
        backspace_undo_swipe = safeGetBoolean(_prefs, "backspace_undo_swipe", Defaults.BACKSPACE_UNDO_SWIPE)
        backspace_undo_autocorrect = safeGetBoolean(_prefs, "backspace_undo_autocorrect", Defaults.BACKSPACE_UNDO_AUTOCORRECT)
        delete_word_url_pairs = safeGetBoolean(_prefs, "delete_word_url_pairs", Defaults.DELETE_WORD_URL_PAIRS)
        swipe_debug_detailed_logging = safeGetBoolean(_prefs, "swipe_debug_detailed_logging", Defaults.SWIPE_DEBUG_DETAILED_LOGGING)
        // L1: canonicalize case at read — an imported/hand-edited "CTC" must drive the
        // router, provenance tagging, and the settings UI exactly like "ctc".
        swipe_engine_mode = safeGetString(_prefs, SwipeEngineRouter.Mode.PREF_KEY, Defaults.SWIPE_ENGINE_MODE)
            .lowercase(java.util.Locale.ROOT)
        geo_max_results = safeGetIntIn(_prefs, "geo_max_results", Defaults.GEO_MAX_RESULTS, GeoKnobRanges.MAX_RESULTS)
        geo_frequency_weight = safeGetFloat(_prefs, "geo_frequency_weight", Defaults.GEO_FREQUENCY_WEIGHT)
            .coerceInFinite(GeoKnobRanges.FREQUENCY_WEIGHT, Defaults.GEO_FREQUENCY_WEIGHT)
        geo_endpoint_inset_kw = safeGetFloat(_prefs, "geo_endpoint_inset_kw", Defaults.GEO_ENDPOINT_INSET_KW)
            .coerceInFinite(GeoKnobRanges.ENDPOINT_INSET_KW, Defaults.GEO_ENDPOINT_INSET_KW)
        ctc_beam_width = safeGetInt(_prefs, "ctc_beam_width", Defaults.CTC_BEAM_WIDTH)
            .coerceIn(SettingsRanges.CTC_BEAM_WIDTH)
        swipe_context_rescoring = safeGetBoolean(_prefs,
            "swipe_context_rescoring", Defaults.SWIPE_CONTEXT_RESCORING
        )

        // Clamped here (audit M8) as well as in the recognizer, so the value Settings shows is
        // the value the touch path uses.
        swipe_smoothing_window = safeGetInt(_prefs, "swipe_smoothing_window", Defaults.SWIPE_SMOOTHING_WINDOW)
            .coerceIn(SettingsRanges.SWIPE_SMOOTHING_WINDOW)


        // Language-specific prefix boost settings (per-language keys)
        // Try per-language key first, fall back to global default

        // ONNX Runtime settings (requires app restart to take effect)
        onnx_xnnpack_threads = safeGetInt(_prefs, "onnx_xnnpack_threads", Defaults.ONNX_XNNPACK_THREADS)
            .coerceIn(SettingsRanges.ONNX_XNNPACK_THREADS)

        val screen_width_dp = dm.widthPixels / dm.density
        wide_screen = screen_width_dp >= WIDE_DEVICE_THRESHOLD

        // GH #186/#61: needs layouts, the selection indices AND wide_screen (which of the two
        // selections is current), so it runs after all three are read.
        recomputeActiveLanguages()
        // Per-layout theme binding: same inputs. ConfigurationManager compares the theme before
        // and after this refresh, so a layout switch onto/off a bound layout re-inflates the
        // keyboard exactly when the rendered theme changes — and never otherwise.
        recomputeActiveTheme { getThemeId(res, it) }

        // MUST stay the last statement: every field the hot paths read has now been written,
        // so the published snapshot can never lag the vars it mirrors. refresh() has a single
        // exit by design — an early return here would publish a stale read-model.
        publishSnapshot()
    }

    /**
     * Apply a direct field mutation and re-publish the read-model in one step.
     *
     * Most settings changes reach `Config` through the preference listener, which calls
     * [refresh] and rebuilds the snapshot at its tail. A few callers instead assign a field
     * straight onto the live config (a settings toggle wanting the change to take effect
     * before the listener fires; an instrumented test pinning a threshold). Such a write
     * leaves [snapshot] holding the OLD value until the next refresh, so the touch and draw
     * hot paths keep running on configuration the user already changed. Routing the write
     * through here closes that window — `config?.edit { keyrepeat_backspace_only = value }`.
     *
     * [version] is bumped as well, because a mutation that reached the read-model must be
     * distinguishable from the one before it — `Keyboard2View` keys its rendered-layout and
     * theme caches on [version], so a silent edit would otherwise be served a stale layout.
     *
     * `ConfigSnapshotRatchetTest` forbids the raw `config.<field> = …` shape for any field
     * the snapshot mirrors; the bare receiver-scoped assignment inside this block is the
     * sanctioned form.
     */
    fun edit(block: Config.() -> Unit) {
        block(this)
        version++
        publishSnapshot()
    }

    /**
     * The single write site for [snapshot]. Publication has one implementation and several
     * callers ([refresh], [edit]) rather than several assignment sites that could drift.
     */
    private fun publishSnapshot() {
        snapshot = buildSnapshot()
    }

    /**
     * Capture the hot-path fields into an immutable [ConfigSnapshot]. Called at construction
     * and at the end of every [refresh] — i.e. once per configuration change, never per
     * keystroke. `ConfigSnapshot` has no default values, so adding a field to the read-model
     * fails to compile here rather than silently publishing a placeholder.
     */
    /**
     * The focused field changed (password or not). Republishes the snapshot only when the answer
     * changed, so the next gesture starts under the right swipe-typing state; a gesture in
     * flight keeps the snapshot it captured.
     */
    fun setFocusedFieldPassword(isPassword: Boolean) {
        if (focused_field_is_password == isPassword) return
        edit { focused_field_is_password = isPassword }
    }

    private fun buildSnapshot(): ConfigSnapshot = ConfigSnapshot(
        tap_duration_threshold = tap_duration_threshold,
        double_tap_lock_shift = double_tap_lock_shift,
        keyrepeat_enabled = keyrepeat_enabled,
        keyrepeat_backspace_only = keyrepeat_backspace_only,
        longPressTimeout = longPressTimeout,
        longPressInterval = longPressInterval,
        selection_delete_vertical_speed = selection_delete_vertical_speed,
        selection_delete_vertical_threshold = selection_delete_vertical_threshold,
        selection_delete_follow_finger = selection_delete_follow_finger,
        selection_delete_step_px = selection_delete_step_px,
        hold_stillness_px = hold_stillness_px,
        short_gestures_enabled = short_gestures_enabled,
        short_gesture_min_distance = short_gesture_min_distance,
        short_gesture_max_distance = short_gesture_max_distance,
        short_swipes_only = short_swipes_only,
        subkey_popover_enabled = subkey_popover_enabled,
        subkey_popover_neutral_width = subkey_popover_neutral_width,
        subkey_popover_neutral_height = subkey_popover_neutral_height,
        swipe_dist_px = swipe_dist_px,
        slide_step_px = slide_step_px,
        swipe_min_distance_percent = swipe_min_distance_percent,
        swipe_min_key_distance = swipe_min_key_distance,
        swipe_min_dwell_time = swipe_min_dwell_time,
        swipe_noise_threshold = swipe_noise_threshold,
        swipe_high_velocity_threshold = swipe_high_velocity_threshold,
        swipe_smoothing_window = swipe_smoothing_window,
        continuous_swipe_enabled = continuous_swipe_enabled,
        primary_language = primary_language,
        swipe_engine_mode = swipe_engine_mode,
        active_secondary_language = active_secondary_language,
        swipe_typing_enabled = snapshotSwipeTyping(swipe_typing_enabled, focused_field_is_password, swipe_on_password_fields),
        slider_speed_smoothing = slider_speed_smoothing,
        slider_speed_max = slider_speed_max,
        marginTop = marginTop,
        margin_bottom = margin_bottom,
        margin_left = margin_left,
        margin_right = margin_right,
        keyPadding = keyPadding,
        labelTextSize = labelTextSize,
        sublabelTextSize = sublabelTextSize,
        secondary_label_size_scale = secondary_label_size_scale,
        look_show_hints = look_show_hints,
        look_key_preview = look_key_preview,
        look_space_language = look_space_language,
        look_backdrop_motion = look_backdrop_motion,
        look_motion_tuning = look_motion_tuning,
        characterSize = characterSize,
        keyboardOpacity = keyboardOpacity,
        themeName = themeName,
        swipe_trail_enabled = swipe_trail_enabled,
        swipe_trail_effect = swipe_trail_effect,
        swipe_trail_color = swipe_trail_color,
        swipe_trail_width = swipe_trail_width,
        swipe_trail_glow_radius = swipe_trail_glow_radius,
        version = version
    )

    fun get_current_layout(): Int {
        return if (wide_screen) current_layout_wide else current_layout_narrow
    }

    /** The active languages for the current layout (GH #186/#61); see [ActiveLanguageSync]. */
    fun activeLanguages(): ActiveLanguages =
        ActiveLanguages(primary_language, active_secondary_language, layout_bound_language)

    /** The installed [languageAvailability] check, or one that counts every language. */
    private fun languageIsAvailable(): (String) -> Boolean = languageAvailability ?: { true }

    /**
     * Re-resolve the active languages from the current layout's binding and the user's
     * language preferences. @return true when any of them changed.
     */
    private fun recomputeActiveLanguages(): Boolean {
        val before = activeLanguages()
        val active = LayoutLanguageBinding.resolve(
            bindings = layout_languages,
            currentIndex = get_current_layout(),
            userPrimary = user_primary_language,
            multilangEnabled = enable_multilang,
            userSecondary = user_secondary_language,
            isAvailable = languageIsAvailable(),
        )
        primary_language = active.primary
        active_secondary_language = active.secondary
        layout_bound_language = active.boundLayoutLanguage
        return active != before
    }

    /**
     * Re-resolve the effective theme from the current layout's theme binding and the user's
     * global theme ([LayoutThemeBinding.resolve]); [styleIdOf] maps a theme id to its Android
     * style ([getThemeId] in production). Called by [refresh] only — NOT by [set_current_layout]:
     * ConfigurationManager detects a theme change by comparing across the refresh that the
     * selection write triggers, so resolving earlier would hide the change from it.
     *
     * @return true when the effective theme or its binding state changed.
     */
    internal fun recomputeActiveTheme(styleIdOf: (String) -> Int): Boolean {
        val before = listOf(themeName, layout_bound_theme, layout_missing_theme, layout_embedded_theme)
        // An Objenesis-built test Config never ran the initialiser: treat its null as "none".
        @Suppress("USELESS_CAST")
        val embeddedSpecs = (layout_embedded_themes as List<tribixbite.cleverkeys.theme.ThemeSpec?>?) ?: emptyList()
        val active = LayoutThemeBinding.resolve(
            bindings = layout_themes,
            currentIndex = get_current_layout(),
            globalTheme = user_theme_name,
            isAvailable = themeAvailability ?: { true },
            // The embedded id names its base (the global theme), so a global-theme change under
            // a layout with its own <theme> also changes themeName and re-inflates the view.
            embedded = embeddedSpecs.map { spec ->
                spec?.let { tribixbite.cleverkeys.theme.EmbeddedThemes.idFor(it, user_theme_name) }
            },
        )
        themeName = active.themeName
        layout_bound_theme = active.boundTheme
        layout_missing_theme = active.missingTheme
        layout_embedded_theme = active.embeddedTheme
        theme = styleIdOf(active.themeName)
        return listOf(themeName, layout_bound_theme, layout_missing_theme, layout_embedded_theme) != before
    }

    fun set_current_layout(l: Int) {
        val keyGeometryBefore = currentKeyGeometry()
        if (wide_screen) {
            current_layout_wide = l
        } else {
            current_layout_narrow = l
        }
        // Per-layout key geometry (LayoutKeyGeometry): Theme.Computed reads the current layout's
        // overrides, and Keyboard2View keys its computed-frame cache on the snapshot version, so
        // a switch between layouts with different gaps/borders must publish a new version (the
        // edit below) or a cached frame of the same layout name would be served.
        val keyGeometryChanged = currentKeyGeometry() != keyGeometryBefore
        // GH #186/#61: a layout switch is a language switch when either layout is bound. Resolve
        // now and re-publish the snapshot (gesture hot paths read primary_language from it), so
        // nothing reads the old language between this call and the preference-listener refresh
        // that follows the write below and drives ActiveLanguageSync.
        if (recomputeActiveLanguages() || keyGeometryChanged) edit { }
        _prefs.edit().apply {
            putInt("current_layout_portrait", current_layout_narrow)
            putInt("current_layout_landscape", current_layout_wide)
            apply()
        }
    }

    fun set_clipboard_history_enabled(e: Boolean) {
        clipboard_history_enabled = e
        _prefs.edit().putBoolean("clipboard_history_enabled", e).apply()
    }

    fun set_clipboard_history_limit(limit: Int) {
        clipboard_history_limit = limit
        _prefs.edit().putInt("clipboard_history_limit", limit).apply()
    }

    /** Re-read clipboard_history_duration from SharedPreferences.
     *  Called mid-session when the user changes the Entry Duration slider in settings,
     *  so the service picks up the new value without requiring a keyboard restart. */
    fun reloadClipboardDuration() {
        clipboard_history_duration = safeGetString(_prefs, "clipboard_history_duration",
            Defaults.CLIPBOARD_HISTORY_DURATION).toIntOrNull() ?: Defaults.CLIPBOARD_HISTORY_DURATION_FALLBACK
    }

    /** Re-read the URL-sanitization toggles (Chunk 3) from SharedPreferences.
     *  Called mid-session from ClipboardHistoryService's rules-changed receiver when the
     *  user flips a "URL handling" toggle in settings. The settings UI persists the toggle
     *  but does NOT push it into the live Config, so without this the cached sanitizer would
     *  rebuild from the stale startup value and appear to do nothing until a keyboard restart.
     *  [refresh] calls this too, so the Chunk-3 keys and defaults have one read site. */
    fun reloadSanitizationSettings() {
        // Safe getters, like the rest of refresh(): a mistyped value here crashed every keyboard
        // start (follow-up review 2026-11-15 of H4). An empty stored URI means "none", as before.
        // The clipboard service reads the same parser from the stored settings, never these.
        val sanitize = ClipboardSanitizeSettings.fromSettings(_prefs)
        clipboard_sanitize_links_enabled = sanitize.sanitizeLinks
        clipboard_embed_enrich_enabled = sanitize.embedEnrich
        clipboard_custom_rules_enabled = sanitize.customRules
        clipboard_custom_rules_uri = sanitize.customRulesUri
        clipboard_sanitize_system_clipboard = sanitize.rewriteSystemClipboard
    }

    fun set_gif_enabled(enabled: Boolean) {
        gif_enabled = enabled
        _prefs.edit().putBoolean("gif_enabled", enabled).apply()
    }

    /** A dp preference ([dipPrefValue]; [def] when absent or unreadable) converted to pixels. */
    private fun get_dip_pref(dm: DisplayMetrics, pref_name: String, def: Float): Float {
        val stored = dipPrefValue(_prefs, pref_name)
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, if (stored < 0f) def else stored, dm)
    }

    /**
     * Get a percentage preference and convert to pixels based on screen width.
     * Used for horizontal margins (left/right).
     */
    private fun get_percent_pref_oriented_width(
        pref_base_name: String,
        def_port: Int,
        def_land: Int
    ): Float = screenWidthPixels * orientedPercent(pref_base_name, def_port, def_land)
        .coerceIn(SettingsRanges.MARGIN_SIDE_PERCENT) / 100f

    /**
     * The orientation/fold-scoped percent stored under `<base>_portrait` / `<base>_landscape`
     * (outer screen) or `<base>_portrait_unfolded` / `<base>_landscape_unfolded` (a foldable's
     * inner screen). An inner-screen key that was never set follows the outer-screen value —
     * the same rule as [KeyboardHeightPrefs.followOuter]. Before 2026-10-20 nothing wrote the
     * `_unfolded` margin keys, so every margin reverted to its default on an inner screen (audit H1).
     */
    private fun orientedPercent(base: String, defPort: Int, defLand: Int): Int =
        KeyboardHeightPrefs.followOuter(
            outerKey = MarginPrefKeys.key(base, orientation_landscape),
            unfolded = foldable_unfolded,
            default = if (orientation_landscape) defLand else defPort,
            contains = _prefs::contains,
        ) { key, def -> safeGetInt(_prefs, key, def) }

    /**
     * Stores the display size keyboard sizing uses: [screenSize]'s answer, else the given
     * `Resources.displayMetrics` size (no hook installed, or no WindowManager answer).
     */
    internal fun applyScreenSize(displayMetricsWidth: Int, displayMetricsHeight: Int) {
        val screen = screenSize?.invoke()
        screenHeightPixels = screen?.height ?: displayMetricsHeight
        screenWidthPixels = screen?.width ?: displayMetricsWidth
    }

    /**
     * Get a percentage preference and convert to pixels based on screen height.
     * Used for vertical margins (bottom).
     */
    private fun get_percent_pref_oriented_height(
        pref_base_name: String,
        def_port: Int,
        def_land: Int
    ): Float = screenHeightPixels * orientedPercent(pref_base_name, def_port, def_land)
        .coerceIn(SettingsRanges.MARGIN_BOTTOM_PERCENT) / 100f

    private fun getThemeId(res: Resources, theme_name: String): Int =
        builtInThemeStyleId(theme_name, isSystemLight(res))

    /**
     * Check if current theme is a runtime theme (decorative or custom).
     * Runtime themes use KeyboardColorScheme instead of XML attributes.
     */
    fun isRuntimeTheme(): Boolean = ConfigSnapshot.isRuntimeThemeName(themeName)

    interface IKeyEventHandler {
        fun key_down(key: KeyValue?, isSwipe: Boolean)
        fun key_up(key: KeyValue?, mods: Pointers.Modifiers, isKeyRepeat: Boolean = false)
        fun canUseEditorActions(): Boolean = false
        fun execute_suffix(suffix: String): Boolean = false
        fun execute_template(template: String): Boolean = false
        /** Text into the active inline field; false (nothing done) when none is active. */
        fun insert_inline_text(text: String): Boolean = false
        fun mods_changed(mods: Pointers.Modifiers)
    }

    companion object {
        const val WIDE_DEVICE_THRESHOLD = 600
        // 3 → 4 (2026-09-24): the learning-consent step — upgrades re-enter migrate()
        // so LearningMigration can seed the master gate and stamp the one-time
        // selection-history reset. v1.5.0 devices sit exactly at version == 3.
        // 4 → 5 (2026-09-30): SubkeyPopoverMigration seeds the popover OFF for upgrades.
        // 6 → 7 (2026-12-10): swipe_min_distance stored as a share of the key width (robustness audit F3).
        // 7 → 8 (2026-12-13): short_gesture_max_distance above the new 140 % top is lowered to it (F2).
        // internal: migration tests pin the stamped version to this constant, not a literal.
        internal const val CONFIG_VERSION = 8

        /**
         * A hold's stillness radius in dp ([hold_stillness_px]): the platform touch slop
         * (ViewConfiguration's 8 dp), the distance Android itself allows a press to drift.
         */
        const val HOLD_STILLNESS_DP = 8f

        /**
         * Swipe typing as the touch layer sees it ([ConfigSnapshot.swipe_typing_enabled]): the
         * effective preference [swipeTypingEnabled], except in a password field without the opt-in
         * [swipeOnPasswordFields] (robustness audit 2026-12-10, F10). Pure; `SwipeRobustnessTest` (F10) and
         * `InputCoordinatorSwipeOrderTest`.
         */
        @JvmStatic
        fun snapshotSwipeTyping(swipeTypingEnabled: Boolean, fieldIsPassword: Boolean, swipeOnPasswordFields: Boolean): Boolean =
            swipeTypingEnabled && (!fieldIsPassword || swipeOnPasswordFields)
        private const val MARGIN_PREFS_VERSION = 1  // For dp→percentage migration

        // `isSwipeTypingSupportedForLayout` (the #9 "QWERTY-Latin only" allowlist) was
        // removed on 2026-08-18 with the neural engine. It existed solely because the
        // transformer was trained on QWERTY-US key positions; CTC takes key geometry as a
        // model input and geometric decodes any layout, so every layout now swipes and the
        // predicate has no meaning. Routing lives in `swipe.SwipeEngineRouter`.

        @Volatile
        private var _globalConfig: Config? = null

        /**
         * Whether a theme id exists on this device (`ThemeProvider.isAvailable`), consulted when a
         * layout's theme binding is resolved. Installed by `CleverKeysService.onCreate` before
         * [initGlobalConfig]; Config has no Context, and custom themes live in another prefs file.
         * Null (not installed) treats every well-formed id as available — ThemeProvider still
         * renders a total fallback for a dangling one. Processes that start without the IME
         * (Settings, the theme preview, process-text) install it via [ensureThemeAvailability].
         */
        @Volatile
        var themeAvailability: ((String) -> Boolean)? = null

        /**
         * Whether a language has a dictionary on this device, consulted when the active
         * secondary is resolved ([LayoutLanguageBinding.resolve]): a stored secondary without one
         * (a restored backup naming a pack never installed here) is no secondary, at read time,
         * so the stored choice comes back by itself once the pack is installed (2026-11-26).
         * Null (not installed) counts every language, the behaviour before. Installed like
         * [themeAvailability], via [ensureLanguageAvailability]: CleverKeysService.onCreate and
         * SettingsActivity both install it. A pack import or removal re-resolves at once: Settings
         * sends `ACTION_LANGUAGE_PACKS_CHANGED` and the service refreshes its Config.
         */
        @Volatile
        var languageAvailability: ((String) -> Boolean)? = null

        /**
         * Install [languageAvailability] from [context] unless something already has: a language
         * counts when its dictionary exists ([LanguageAvailability.isAvailable]: bundled, or an
         * installed pack's dictionary file), or while the answer is unknown: before the first
         * unlock the pack storage is unreadable and every pack would look missing (nothing
         * re-resolves at the unlock), and a failed asset scan reports every language available.
         */
        fun ensureLanguageAvailability(context: android.content.Context) {
            if (languageAvailability != null) return
            val app = context.applicationContext
            languageAvailability = { code ->
                if (!tribixbite.cleverkeys.langpack.LanguagePackManager.getInstance(app).isPackStorageReadable()) {
                    true
                } else {
                    // The dictionary-exists check (audit B5, 2026-11-26): the pickers' list is by
                    // parseable manifest, so a pack with a dictionary and a broken manifest
                    // resolved to no secondary and a manifest-only ghost counted as available.
                    LanguageAvailability.isAvailable(app, code)
                }
            }
        }

        /**
         * Install [themeAvailability] from [context]'s ThemeProvider unless something already has
         * (review 2026-11-14, low). Without it a Settings-first process resolved a layout bound to
         * a deleted `custom_<uuid>` as bound: Settings showed it as bound, and the previews
         * inflated the generic fallback instead of the global theme. Call before [initGlobalConfig].
         */
        fun ensureThemeAvailability(context: android.content.Context) {
            if (themeAvailability == null) {
                themeAvailability = tribixbite.cleverkeys.theme.ThemeProvider.getInstance(context)::isAvailable
            }
        }

        /**
         * Whether this phone folds, which the split keyboard's default asks for
         * ([SplitKeyboardMode.covers]). Set by [ensureFoldableDevice], before [initGlobalConfig].
         */
        @Volatile
        var foldableDevice: Boolean = false

        fun ensureFoldableDevice(context: android.content.Context) {
            foldableDevice = FoldStateTracker.isFoldableDevice(context)
        }

        /**
         * The display size keyboard sizing is measured against ([ScreenSize.of] over the IME
         * service), installed by the service before [initGlobalConfig]. Null (a Settings-only
         * process, tests) or a null answer falls back to `Resources.displayMetrics`.
         */
        @Volatile
        var screenSize: (() -> ScreenSize?)? = null

        @JvmStatic
        fun initGlobalConfig(
            prefs: SharedPreferences,
            res: Resources,
            handler: IKeyEventHandler?,
            foldableUnfolded: Boolean?
        ) {
            migrate(prefs)
            migrateMarginPrefs(prefs, res.displayMetrics)
            migrateForcedVibrateCustom(prefs)
            val config = Config(prefs, res, handler, foldableUnfolded)
            _globalConfig = config
            LayoutModifier.init(config, res)
        }

        @JvmStatic
        fun globalConfig(): Config = _globalConfig
            // NullPointerException (not IllegalStateException) is deliberate: the original
            // `_globalConfig!!` threw KotlinNullPointerException, and a documented test idiom
            // + TestConfigHelper catch NullPointerException to detect the "not initialized yet"
            // state. Keep the diagnostic message but preserve the exception TYPE for them.
            ?: throw NullPointerException("Config not initialized — initGlobalConfig() must run before globalConfig()")

        /**
         * Null-safe accessor for the global [Config] instance. Returns `null` when
         * [initGlobalConfig] has not yet run, so callers that may execute before
         * IME initialization (e.g. early static init, tests) can branch instead of
         * crashing. Prefer [globalConfig] where init is guaranteed to have happened.
         */
        @JvmStatic
        fun globalConfigOrNull(): Config? = _globalConfig

        @JvmStatic
        fun globalPrefs(): SharedPreferences = globalConfig()._prefs

        /** The short-swipe zone, both ends in % of the touched key's diagonal. */
        data class ShortGestureThresholds(val min: PercentOfKey, val max: PercentOfKey)

        /**
         * The saved short-swipe distances, clamped into what the import accepts, then min <= max
         * (robustness audit 2026-12-10, S5/S6). The one reader of both keys: [refresh], and the
         * calibration screen, which can open before the keyboard service made a [Config].
         */
        fun readShortGestureThresholds(prefs: SharedPreferences): ShortGestureThresholds {
            val max = safeGetIntIn(prefs, "short_gesture_max_distance",
                Defaults.SHORT_GESTURE_MAX_DISTANCE, SettingsRanges.SHORT_GESTURE_MAX_DISTANCE)
            val min = safeGetIntIn(prefs, "short_gesture_min_distance",
                Defaults.SHORT_GESTURE_MIN_DISTANCE, SettingsRanges.ImportEnvelope.SHORT_GESTURE_MIN_DISTANCE)
            return ShortGestureThresholds(
                PercentOfKey(SettingsRanges.consistentShortGestureMin(min, max)), PercentOfKey(max))
        }

        /**
         * THE recovery chain behind [safeGetInt], [safeGetFloat], [safeGetBoolean], [safeGetString]
         * and [dipPrefValue] (audit L3: four ~35-line nested try/catch towers that differed only in
         * their parsers). Called once the typed getter has thrown [ClassCastException], i.e. the
         * value is stored as another type (a JSON import stores numbers as Float, older builds wrote
         * some numbers as String). Each of [fallbacks] reads the value as one other type; a
         * [ClassCastException] moves on to the next. Any other failure, or every type rejected, is
         * logged and answers [defaultValue].
         *
         * @param typeName the expected type, for the log line ("int", "float", …).
         */
        private fun <T> recoverMistyped(key: String, defaultValue: T, typeName: String, vararg fallbacks: () -> T): T {
            for (read in fallbacks) {
                try {
                    return read()
                } catch (e: ClassCastException) {
                    // Stored as yet another type: try the next reader.
                } catch (e: Exception) {
                    Log.w("Config", "Error reading $typeName preference $key, using default: $defaultValue")
                    return defaultValue
                }
            }
            Log.w("Config", "Corrupted $typeName preference $key, using default: $defaultValue")
            return defaultValue
        }

        @JvmStatic
        /**
         * [safeGetInt], then clamped into [range]: the read for an integer setting whose stored
         * value may predate its range (an older build, a hand-edited backup), so an out-of-range
         * value reaches the code as the nearest end of the range instead of as written (A9).
         */
        fun safeGetIntIn(prefs: SharedPreferences, key: String, defaultValue: Int, range: IntRange): Int =
            safeGetInt(prefs, key, defaultValue).coerceIn(range)

        fun safeGetInt(prefs: SharedPreferences, key: String, defaultValue: Int): Int = try {
            prefs.getInt(key, defaultValue)
        } catch (e: ClassCastException) {
            recoverMistyped(key, defaultValue, "int",
                // JSON imports usually store numbers as Float.
                { prefs.getFloat(key, Float.MIN_VALUE).let { if (it == Float.MIN_VALUE) defaultValue else it.toInt() } },
                // Trimmed: a hand-edited or older import's numeric text may carry spaces.
                { prefs.getString(key, null)?.trim()?.toIntOrNull() ?: defaultValue },
            )
        }

        /**
         * A dimension preference in dp as stored (Int from the sliders, Float from an import, or a
         * numeric String), or -1 when it is absent, negative-by-convention, or unreadable — the
         * caller then uses its default. An unreadable value is logged (audit L8: it used to be
         * swallowed by three silent catches in `get_dip_pref`).
         */
        internal fun dipPrefValue(prefs: SharedPreferences, key: String): Float = try {
            prefs.getInt(key, -1).toFloat()
        } catch (e: ClassCastException) {
            recoverMistyped(key, -1f, "dimension",
                { prefs.getFloat(key, -1f) },
                {
                    val raw = prefs.getString(key, null)
                    raw?.toFloatOrNull() ?: run {
                        if (raw != null) Log.w("Config", "Unparseable dimension preference $key=\"$raw\", using default")
                        -1f
                    }
                },
            )
        }

        @JvmStatic
        fun repairCorruptedFloatPreferences(prefs: SharedPreferences) {
            // NOTE: These defaults MUST match Defaults.* constants for consistency
            val floatPrefs = arrayOf(
                arrayOf("character_size", "${Defaults.CHARACTER_SIZE}"),
                arrayOf("secondary_label_size_scale", "${Defaults.SECONDARY_LABEL_SIZE_SCALE}"),
                arrayOf("key_vertical_margin", "${Defaults.KEY_VERTICAL_MARGIN}"),
                arrayOf("key_horizontal_margin", "${Defaults.KEY_HORIZONTAL_MARGIN}"),
                arrayOf("custom_border_line_width", "${Defaults.CUSTOM_BORDER_LINE_WIDTH}"),
                arrayOf("prediction_context_boost", "${Defaults.PREDICTION_CONTEXT_BOOST}"),
                arrayOf("prediction_frequency_scale", "${Defaults.PREDICTION_FREQUENCY_SCALE}"),
                arrayOf("personalization_weight", "${Defaults.PERSONALIZATION_WEIGHT}"),
                arrayOf("autocorrect_char_match_threshold", "${Defaults.AUTOCORRECT_CHAR_MATCH_THRESHOLD}")
                // ARC-052: swipe_rare_words_penalty / swipe_common_words_boost /
                // swipe_top5000_boost are NOT repaired here. All three are in
                // SettingsValidation.DEPRECATED_KEYS, and "repair" writes the key back with
                // editor.putFloat on any type mismatch — so the repair pass resurrected dead
                // keys into SharedPreferences (and thus into the next backup) on devices that
                // had already been migrated off them. Never repair a DEPRECATED_KEYS member;
                // SettingsDefaultsDriftTest asserts this.
            )

            val editor = prefs.edit()
            var needsCommit = false

            for (pref in floatPrefs) {
                val key = pref[0]
                val defaultValue = pref[1].toFloat()

                try {
                    prefs.getFloat(key, defaultValue)
                } catch (e: ClassCastException) {
                    try {
                        val intValue = prefs.getInt(key, defaultValue.toInt())
                        val floatValue = intValue.toFloat()
                        editor.putFloat(key, floatValue)
                        needsCommit = true
                        Log.w("Config", "Repaired corrupted preference $key: int $intValue → float $floatValue")
                    } catch (e2: ClassCastException) {
                        try {
                            val stringValue = prefs.getString(key, defaultValue.toString()) ?: defaultValue.toString()
                            val floatValue = stringValue.toFloat()
                            editor.putFloat(key, floatValue)
                            needsCommit = true
                            Log.w("Config", "Repaired corrupted preference $key: string \"$stringValue\" → float $floatValue")
                        } catch (e3: Exception) {
                            editor.putFloat(key, defaultValue)
                            needsCommit = true
                            Log.w("Config", "Reset corrupted preference $key to default: $defaultValue")
                        }
                    }
                }
            }

            if (needsCommit) {
                editor.apply()
                Log.i("Config", "Applied preference repairs")
            }
        }

        @JvmStatic
        fun safeGetFloat(prefs: SharedPreferences, key: String, defaultValue: Float): Float = try {
            prefs.getFloat(key, defaultValue)
        } catch (e: ClassCastException) {
            recoverMistyped(key, defaultValue, "float",
                {
                    val intValue = prefs.getInt(key, Int.MIN_VALUE)
                    if (intValue == Int.MIN_VALUE) defaultValue else {
                        Log.w("Config", "Float preference $key was stored as int: $intValue")
                        intValue.toFloat()
                    }
                },
                {
                    val stringValue = prefs.getString(key, null)
                    val parsed = stringValue?.toFloatOrNull()
                    if (parsed != null) Log.w("Config", "Float preference $key was stored as string: $stringValue")
                    parsed ?: defaultValue
                },
            )
        }

        /**
         * Safely get a Boolean preference, handling ClassCastException when value is stored as String or Int.
         * This is critical for config import where types may be mismatched.
         */
        @JvmStatic
        fun safeGetBoolean(prefs: SharedPreferences, key: String, defaultValue: Boolean): Boolean = try {
            prefs.getBoolean(key, defaultValue)
        } catch (e: ClassCastException) {
            recoverMistyped(key, defaultValue, "boolean",
                {
                    when (prefs.getString(key, null)?.lowercase()) {
                        "true", "1", "yes" -> true
                        "false", "0", "no" -> false
                        else -> defaultValue
                    }
                },
                {
                    when (prefs.getInt(key, -1)) {
                        1 -> true
                        0 -> false
                        else -> defaultValue
                    }
                },
            )
        }

        /**
         * Safely get a String preference, handling ClassCastException when value is stored as Int, Float, or Boolean.
         * This is critical for config import where numeric strings may be stored as integers.
         */
        @JvmStatic
        fun safeGetString(prefs: SharedPreferences, key: String, defaultValue: String): String = try {
            prefs.getString(key, defaultValue) ?: defaultValue
        } catch (e: ClassCastException) {
            // Value might be stored as Int, Float, or Boolean (e.g., from config import)
            recoverMistyped(key, defaultValue, "string",
                {
                    val intValue = prefs.getInt(key, Int.MIN_VALUE)
                    if (intValue == Int.MIN_VALUE) defaultValue else {
                        Log.w("Config", "String preference $key was stored as int: $intValue")
                        intValue.toString()
                    }
                },
                {
                    val floatValue = prefs.getFloat(key, Float.MIN_VALUE)
                    if (floatValue == Float.MIN_VALUE) defaultValue else {
                        Log.w("Config", "String preference $key was stored as float: $floatValue")
                        floatValue.toString()
                    }
                },
                {
                    val boolValue = prefs.getBoolean(key, false)
                    Log.w("Config", "String preference $key was stored as boolean: $boolValue")
                    boolValue.toString()
                },
            )
        }

        /** True when the system is in light mode (`uiMode` night bit NO), the cue every "follow the system" theme reads. */
        @JvmStatic
        fun isSystemLight(res: Resources): Boolean =
            (res.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_NO

        /**
         * THE theme-name → `R.style` map, for the keyboard view's context theme
         * ([getThemeId]) and for [tribixbite.cleverkeys.theme.ThemeProvider]'s built-in
         * themes (magnifier, Short Swipes preview) alike. There used to be two maps, and they
         * disagreed: "Monet (Auto)" followed [systemLight] for the keyboard but was always
         * MonetDark in the previews, and an unset or unknown name fell back differently
         * (code-quality audit 2026-10-20, H2).
         *
         * Runtime themes (`decorative_*`, `custom_*`) take the base style; their colours come
         * from a KeyboardColorScheme. Monet needs Android 12 (API 31, [sdk]); older systems
         * get the plain light/dark style.
         */
        @JvmStatic
        @JvmOverloads
        fun builtInThemeStyleId(themeName: String, systemLight: Boolean, sdk: Int = Build.VERSION.SDK_INT): Int {
            val monet = sdk >= Build.VERSION_CODES.S
            return when {
                themeName.startsWith("decorative_") || themeName.startsWith("custom_") -> R.style.CleverKeysDark
                // Keyboard looks follow the system: the base style flips with it, so a light/dark
                // switch changes the style id and re-inflates the view with the other palette.
                themeName.startsWith(tribixbite.cleverkeys.theme.KeyboardLooks.ID_PREFIX) ->
                    if (systemLight) R.style.CleverKeysLight else R.style.CleverKeysDark
                // A layout's embedded theme may carry light/dark variants and inherits from the
                // global theme in the current mode: it follows the system the same way.
                themeName.startsWith(tribixbite.cleverkeys.theme.EmbeddedThemes.ID_PREFIX) ->
                    if (systemLight) R.style.CleverKeysLight else R.style.CleverKeysDark
                else -> when (themeName) {
                    "light" -> R.style.Light
                    "black" -> R.style.Black
                    "altblack" -> R.style.AltBlack
                    "dark" -> R.style.Dark
                    "white" -> R.style.White
                    "epaper" -> R.style.ePaper
                    "desert" -> R.style.Desert
                    "jungle" -> R.style.Jungle
                    "monetlight" -> if (monet) R.style.MonetLight else R.style.Light
                    "monetdark" -> if (monet) R.style.MonetDark else R.style.Dark
                    "monet" -> when {
                        monet && systemLight -> R.style.MonetLight
                        monet -> R.style.MonetDark
                        systemLight -> R.style.Light
                        else -> R.style.Dark
                    }
                    "rosepine" -> R.style.RosePine
                    "everforestlight" -> R.style.EverforestLight
                    "cobalt" -> R.style.Cobalt
                    "pine" -> R.style.Pine
                    "epaperblack" -> R.style.ePaperBlack
                    "jewel" -> R.style.Jewel
                    "cleverkeysdark" -> R.style.CleverKeysDark
                    "cleverkeyslight" -> R.style.CleverKeysLight
                    // ARC-111: an unset theme follows the system like every other fallback;
                    // users who explicitly chose a theme are unaffected.
                    "" -> if (systemLight) R.style.CleverKeysLight else R.style.CleverKeysDark
                    else -> if (systemLight) R.style.Light else R.style.Dark
                }
            }
        }

        private const val FINGER_OCCLUSION_PREF_KEY = "finger_occlusion_offset"

        /** 1.x's default for [FINGER_OCCLUSION_PREF_KEY], the retired neural engine's; never a calibration. */
        internal const val LEGACY_FINGER_OCCLUSION_DEFAULT = 12.5f

        @JvmStatic
        fun migrate(prefs: SharedPreferences) {
            // Read BEFORE the version stamp below: every install that ever ran wrote
            // "version", so its absence is the fresh-install signal the v4 step needs.
            val isFreshInstall = !prefs.contains("version")
            val saved_version = safeGetInt(prefs, "version", 0)
            Logs.debug_config_migration(saved_version, CONFIG_VERSION)
            if (saved_version == CONFIG_VERSION) return

            val e = prefs.edit()
            e.putInt("version", CONFIG_VERSION)

            // v4 (2026-09-24): learning-consent step — rules in [LearningMigration].
            if (LearningMigration.seedsMasterGateOn(
                    isFreshInstall, saved_version,
                    hasExplicitChoice = prefs.contains("on_device_learning_enabled"),
                    anyLegacyLearningSwitchOn = LearningMigration.legacyLearningSwitchOn(prefs),
                )
            ) {
                e.putBoolean("on_device_learning_enabled", true)
            }
            if (LearningMigration.requestsSelectionHistoryReset(isFreshInstall, saved_version)) {
                e.putBoolean(LearningMigration.SELECTION_HISTORY_RESET_PENDING_KEY, true)
            }
            // Ticks 1.x stored and ignored — rules in [IgnoredExtraKeyTicksMigration].
            if (IgnoredExtraKeyTicksMigration.applies(isFreshInstall, saved_version)) {
                e.putBoolean(IgnoredExtraKeyTicksMigration.GREEK_MATH_PREF_KEY, true)
                for (key in IgnoredExtraKeyTicksMigration.LAYOUT_SWITCH_PREF_KEYS) {
                    if (prefs.contains(key) && !safeGetBoolean(prefs, key, true)) e.remove(key)
                }
            }
            // v5 (2026-09-30, revised 2026-11-23): subkey popover — rules in [SubkeyPopoverMigration].
            if (SubkeyPopoverMigration.seedsOff(
                    isFreshInstall, saved_version,
                    hasExplicitChoice = prefs.contains(SubkeyPopoverMigration.PREF_KEY),
                    repeatsLetters = SubkeyPopoverMigration.repeatsLetters(
                        keyRepeatEnabled = safeGetBoolean(prefs, "keyrepeat_enabled", Defaults.KEYREPEAT_ENABLED),
                        backspaceOnlyRepeat = safeGetBoolean(prefs, "keyrepeat_backspace_only", Defaults.KEYREPEAT_BACKSPACE_ONLY),
                    ),
                )
            ) {
                e.putBoolean(SubkeyPopoverMigration.PREF_KEY, false)
            }

            // 1.x stored the finger offset as a Float of 0..50 for another engine. Read as a
            // restored 1.x backup reads it (audit 2026-12-27, 3.10): its never-measured default
            // 12.5 and values today's range does not have become the default, others are rounded.
            (prefs.all[FINGER_OCCLUSION_PREF_KEY] as? Float)?.takeIf { !isFreshInstall && saved_version < 4 }?.let { stored ->
                val rounded = stored.takeIf { it.isFinite() && it != LEGACY_FINGER_OCCLUSION_DEFAULT }?.roundToInt()
                if (rounded != null && rounded in SettingsRanges.FINGER_OCCLUSION_OFFSET) e.putInt(FINGER_OCCLUSION_PREF_KEY, rounded)
                else e.remove(FINGER_OCCLUSION_PREF_KEY)
            }

            // The three legacy steps, each run once for every version below the one that
            // introduced it (audit L4: they were pasted into each `when` branch to emulate the
            // Java switch fallthrough of the original).
            // v6 (2026-11-10): the outline's own opacity — rules in [KeyBorderOpacityMigration].
            KeyBorderOpacityMigration.seed(
                isFreshInstall, saved_version,
                hasExplicitChoice = prefs.contains(KeyBorderOpacityMigration.PREF_KEY),
                keyOpacityPercent = if (prefs.contains("key_opacity")) safeGetInt(prefs, "key_opacity", Defaults.KEY_OPACITY) else null,
            )?.let { e.putInt(KeyBorderOpacityMigration.PREF_KEY, it) }

            // v7 (2026-12-10): `swipe_min_distance` (raw px) becomes `swipe_min_distance_percent`
            // (% of key width) — rules in [SwipeMinDistance]. Only a value the user stored moves;
            // without one the new default applies.
            if (saved_version < 7 && prefs.contains(SwipeMinDistance.LEGACY_PREF_KEY) &&
                !prefs.contains(SwipeMinDistance.PREF_KEY)
            ) {
                e.putInt(SwipeMinDistance.PREF_KEY,
                    SwipeMinDistance.percentFromLegacyPx(safeGetFloat(prefs, SwipeMinDistance.LEGACY_PREF_KEY, Float.NaN)))
            }
            if (saved_version < 7) e.remove(SwipeMinDistance.LEGACY_PREF_KEY)

            // v8 (2026-12-13): Max Distance's range became 50..140 (F2). A stored value above
            // it is WRITTEN down to 140, not only clamped on read, so the slider shows the value
            // in effect. Values inside the range, and installs that never stored one, are untouched.
            if (saved_version < 8 && prefs.contains("short_gesture_max_distance")) {
                val stored = safeGetInt(prefs, "short_gesture_max_distance", Defaults.SHORT_GESTURE_MAX_DISTANCE)
                if (stored > SettingsRanges.SHORT_GESTURE_MAX_DISTANCE.last) {
                    e.putInt("short_gesture_max_distance", SettingsRanges.SHORT_GESTURE_MAX_DISTANCE.last)
                }
            }

            if (saved_version < 1) {
                // v1: the layout list replaces the layout / second_layout / custom_layout trio.
                val l = mutableListOf<LayoutsPreference.Layout>()
                l.add(migrate_layout(safeGetString(prefs, "layout", "system")))
                val snd_layout = safeGetString(prefs, "second_layout", "none")
                if (snd_layout != "none")
                    l.add(migrate_layout(snd_layout))
                val custom_layout = safeGetString(prefs, "custom_layout", "")
                if (custom_layout.isNotEmpty())
                    l.add(LayoutsPreference.CustomLayout.parse(custom_layout))
                LayoutsPreference.saveToPreferences(e, l)
            }
            if (saved_version < 2) {
                // v2: the number_row boolean becomes a choice.
                // A String is the choice already: only an unreadable `version` gets it here, and
                // resetting the user's choice then is not a migration.
                if (prefs.all["number_row"] !is String) {
                    val add_number_row = safeGetBoolean(prefs, "number_row", false)
                    e.putString("number_row", if (add_number_row) "no_symbols" else "no_number_row")
                }
            }
            if (saved_version < 3 && !prefs.contains("number_entry_layout")) {
                // v3: number_entry_layout replaces pin_entry_enabled.
                e.putString("number_entry_layout", if (safeGetBoolean(prefs, "pin_entry_enabled", true)) "pin" else "number")
            }
            e.apply()
        }

        /**
         * One-time #154 cleanup: clear a bug-forced `vibrate_custom=true` so
         * affected installs return to the low-latency performHapticFeedback
         * path. Skips users who actually customized `vibrate_duration` (they
         * plausibly chose custom mode). Runs exactly once — the marker is
         * persisted unconditionally, even when nothing is changed.
         * Decision logic: [HapticsMigration.shouldClearForcedVibrateCustom].
         */
        @JvmStatic
        fun migrateForcedVibrateCustom(prefs: SharedPreferences) {
            if (safeGetBoolean(prefs, HapticsMigration.MIGRATION_MARKER_KEY, false)) return

            val vibrateCustom = safeGetBoolean(prefs, "vibrate_custom", Defaults.VIBRATE_CUSTOM)
            // The custom vibration path (VibratorCompat) reads exactly one
            // user-tunable parameter: vibrate_duration. No amplitude pref exists.
            val paramsAtDefaults =
                safeGetInt(prefs, "vibrate_duration", Defaults.VIBRATE_DURATION) == Defaults.VIBRATE_DURATION

            val e = prefs.edit()
            if (HapticsMigration.shouldClearForcedVibrateCustom(
                    vibrateCustom = vibrateCustom,
                    paramsAtDefaults = paramsAtDefaults
                )
            ) {
                e.putBoolean("vibrate_custom", false)
                Log.i("Config", "Cleared bug-forced vibrate_custom (#154 one-time migration)")
            }
            // Always mark migrated so this never runs again.
            e.putBoolean("vibrate_custom_migration_v1", true)
            e.apply()
        }

        private fun migrate_layout(name: String?): LayoutsPreference.Layout {
            return if (name == null || name == "system")
                LayoutsPreference.SystemLayout()
            else
                LayoutsPreference.NamedLayout(name)
        }

        /**
         * Migrate margin preferences from old dp-based values to percentage-based.
         * This runs on every startup but only performs migration once (tracked by margin_prefs_version).
         *
         * Old system: values in dp (e.g., 14dp for bottom margin), with one symmetric
         * `horizontal_margin_portrait` / `horizontal_margin_landscape` (and `_unfolded`) per
         * orientation instead of separate left and right margins
         * ([MarginPrefKeys.LEGACY_HORIZONTAL] lists the four and their left/right pairs).
         * New system: values as % of screen dimension (e.g., 2% for bottom margin)
         *
         * Without this, Android Auto-Backup restores old dp values which get
         * interpreted as percentages (14dp becomes 14%, way too large).
         */
        @JvmStatic
        private fun migrateMarginPrefs(prefs: SharedPreferences, dm: DisplayMetrics) {
            val savedVersion = safeGetInt(prefs, "margin_prefs_version", 0)
            if (savedVersion >= MARGIN_PREFS_VERSION) return

            Log.i("Config", "Migrating margin preferences from dp to percentage (version $savedVersion → $MARGIN_PREFS_VERSION)")

            val editor = prefs.edit()
            val density = dm.density
            val screenWidth = dm.widthPixels
            val screenHeight = dm.heightPixels

            // One table for every conversion (audit L5: three near-identical loops, one of which
            // clamped the bottom margin to 0..80 while the read site clamps 0..30). Each row is
            // (stored dp key, keys that receive the percent, screen dimension, the slider range).
            // Row order matters and is unchanged: an existing margin_left/right key is converted
            // after the horizontal split, so its own value wins over the split one.
            // An unreadable stored value converts its key's default (0 for the legacy keys).
            data class Conversion(
                val oldKey: String, val newKeys: List<String>, val dimensionPx: Int, val range: IntRange, val fallbackDp: Int,
            )
            fun inPlace(key: String, dimensionPx: Int, range: IntRange) =
                Conversion(key, listOf(key), dimensionPx, range, MarginPrefKeys.defaultPercentOf(key))
            val conversions =
                MarginPrefKeys.LEGACY_HORIZONTAL.map { (old, sides) ->
                    Conversion(old, sides, screenWidth, SettingsRanges.MARGIN_SIDE_PERCENT, 0)
                } +
                    // Bottom margins: ALL existing values are dp (margin_prefs_version says
                    // whether the migration already ran, so no threshold check).
                    MarginPrefKeys.BOTTOM_KEYS.map { inPlace(it, screenHeight, SettingsRanges.MARGIN_BOTTOM_PERCENT) } +
                    MarginPrefKeys.SIDE_KEYS.map { inPlace(it, screenWidth, SettingsRanges.MARGIN_SIDE_PERCENT) }

            for ((oldKey, newKeys, dimensionPx, range, fallbackDp) in conversions) {
                if (!prefs.contains(oldKey)) continue
                try {
                    val dpValue = safeGetInt(prefs, oldKey, fallbackDp)
                    val percentValue = ((dpValue * density / dimensionPx) * 100).toInt().coerceIn(range)
                    for (newKey in newKeys) editor.putInt(newKey, percentValue)
                    if (oldKey !in newKeys) editor.remove(oldKey)
                    Log.i("Config", "Migrated $oldKey: ${dpValue}dp → $percentValue%")
                } catch (e: Exception) {
                    Log.w("Config", "Failed to migrate $oldKey", e)
                }
            }

            // Mark migration complete
            editor.putInt("margin_prefs_version", MARGIN_PREFS_VERSION)
            editor.apply()
            Log.i("Config", "Margin preference migration complete")
        }
    }
}
