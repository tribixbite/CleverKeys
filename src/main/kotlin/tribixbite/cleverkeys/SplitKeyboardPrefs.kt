package tribixbite.cleverkeys

import android.content.SharedPreferences

/**
 * The split-keyboard preferences and the rule for when the keyboard is split
 * (spec `docs/specs/split-keyboard.md`). `Config.refresh` and the Settings switches both read
 * them here.
 */
object SplitKeyboardPrefs {
    /** Split on wide screens. Never set = on for a foldable phone, off for everything else. */
    const val ENABLED = "split_keyboard"

    /** Letters on the cut appear on both halves. */
    const val REPEAT_MIDDLE_KEYS = "split_repeat_middle_keys"

    /** The user's choice, or [foldable] (phones with a fold start split) while there is none. */
    fun enabled(prefs: SharedPreferences, foldable: Boolean): Boolean =
        Config.safeGetBoolean(prefs, ENABLED, foldable)

    fun repeatMiddleKeys(prefs: SharedPreferences): Boolean =
        Config.safeGetBoolean(prefs, REPEAT_MIDDLE_KEYS, Defaults.SPLIT_REPEAT_MIDDLE_KEYS)

    /**
     * Whether a screen is wide enough for two halves. [smallestWidthDp] is the screen's SHORT side:
     * a regular phone held sideways is wide too, but it has no room for a second half in height or
     * reach, and a folded foldable is such a phone. An unfolded phone and a tablet pass.
     */
    fun isWideEnough(smallestWidthDp: Int): Boolean = smallestWidthDp >= Config.WIDE_DEVICE_THRESHOLD

    /** Whether the keyboard is split now: wanted, wide enough, and no number pad beside the letters. */
    fun active(enabled: Boolean, smallestWidthDp: Int, numberPadBeside: Boolean): Boolean =
        enabled && !numberPadBeside && isWideEnough(smallestWidthDp)
}
