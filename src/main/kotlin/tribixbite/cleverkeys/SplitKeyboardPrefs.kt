package tribixbite.cleverkeys

import android.content.SharedPreferences

/** The devices a split keyboard is shown on, in the order Settings lists them. */
enum class SplitKeyboardMode(val value: String) {
    NEVER("never"),
    FOLDABLES("foldables"),
    FOLDABLES_AND_TABLETS("foldables_tablets");

    /** Whether this choice covers a device: one that is [foldable], or any other. */
    fun covers(foldable: Boolean): Boolean = when (this) {
        NEVER -> false
        FOLDABLES -> foldable
        FOLDABLES_AND_TABLETS -> true
    }

    companion object {
        /** The mode stored as [value], or null for anything else. */
        fun of(value: String?): SplitKeyboardMode? = entries.firstOrNull { it.value == value }
    }
}

/**
 * The split-keyboard preferences and the rule for when the keyboard is split
 * (spec `docs/specs/split-keyboard.md`). `Config.refresh` and Settings both read them here.
 */
object SplitKeyboardPrefs {
    /**
     * A [SplitKeyboardMode] value. It names the devices instead of being on or off, so that its
     * default is the same everywhere and a restored backup means the same on another device.
     */
    const val MODE = "split_keyboard"

    /** Character keys on the cut appear on both halves. */
    const val REPEAT_MIDDLE_KEYS = "split_repeat_middle_keys"

    fun mode(prefs: SharedPreferences): SplitKeyboardMode =
        SplitKeyboardMode.of(Config.safeGetString(prefs, MODE, Defaults.SPLIT_KEYBOARD))
            ?: SplitKeyboardMode.FOLDABLES

    fun repeatMiddleKeys(prefs: SharedPreferences): Boolean =
        Config.safeGetBoolean(prefs, REPEAT_MIDDLE_KEYS, Defaults.SPLIT_REPEAT_MIDDLE_KEYS)

    /**
     * Whether a screen is wide enough for two halves. [smallestWidthDp] is the screen's SHORT side:
     * a regular phone held sideways is wide too, but it has no room for a second half in height or
     * reach, and a folded foldable is such a phone. An unfolded phone and a tablet pass.
     */
    fun isWideEnough(smallestWidthDp: Int): Boolean = smallestWidthDp >= Config.WIDE_DEVICE_THRESHOLD

    /** Whether the keyboard is split now: wanted here, wide enough, and no number pad beside the letters. */
    fun active(mode: SplitKeyboardMode, foldable: Boolean, smallestWidthDp: Int, numberPadBeside: Boolean): Boolean =
        mode.covers(foldable) && !numberPadBeside && isWideEnough(smallestWidthDp)
}
