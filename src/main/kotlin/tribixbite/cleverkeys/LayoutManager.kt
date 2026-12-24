package tribixbite.cleverkeys

import android.content.Context
import android.text.InputType
import android.util.LruCache
import android.view.inputmethod.EditorInfo

/**
 * Manages keyboard layout selection, switching, and loading.
 *
 * This class centralizes logic for:
 * - Current layout tracking (text layouts and special layouts)
 * - Layout switching (text, numeric, emoji, clipboard, etc.)
 * - Layout navigation (forward/backward cycling through text layouts)
 * - Layout loading with modifiers (numpad, pinentry)
 * - Special layout determination based on input type
 *
 * Responsibilities:
 * - Track current text layout and special layout state
 * - Provide current layout (with or without modifiers)
 * - Load layouts from resources with appropriate modifications
 * - Determine special layouts based on EditorInfo input type
 * - Navigate between text layouts
 *
 * NOT included (remains in CleverKeysService):
 * - View updates (setting keyboard on Keyboard2View)
 * - InputMethodService lifecycle methods
 * - Configuration management (reads from Config but doesn't modify)
 *
 * This class is extracted from CleverKeysService.java for better separation of concerns
 * and testability (v1.32.363).
 */
class LayoutManager(
    private val context: Context,
    private var config: Config,
    private var localeTextLayout: KeyboardData
) {
    // Layout state
    private var currentSpecialLayout: KeyboardData? = null

    /**
     * Name of the locale layout last delivered WITH `followSelection` — what the "nothing changed"
     * guard in [setLocaleTextLayout] compares against. Not [localeTextLayout]: an unfollowed
     * fallback in between (QWERTY (US) for a failed subtype resolution) would make the next real
     * switch to that same layout look like a repeat and be ignored (follow-up review 2026-11-15).
     */
    private var lastFollowedName: String? = localeTextLayout.name
    private val keyboardDataCache = LruCache<Int, KeyboardData>(10)

    /**
     * Updates configuration.
     *
     * @param newConfig Updated configuration
     */
    fun setConfig(newConfig: Config) {
        config = newConfig
    }

    /**
     * Sets the locale text layout (default layout for typing) and makes the RESOLVED layout
     * follow it.
     *
     * gh #160: this is the one call a subtype (language) switch drives
     * ([KeyboardComponentGraph.refreshSubtypeAndLayout]). Before this fix it only assigned
     * the field — but [current_layout_unmodified] resolves `config.layouts[index]` first and
     * only reaches [localeTextLayout] through a SystemLayout (null) entry, so a user whose
     * layouts pref pins NAMED layouts saw nothing happen on an OS-level language switch.
     * Now the selection is re-pointed so the switch is visible:
     *  1. no-op when the locale layout did not actually change (also shields the
     *     latn_qwerty_us fallback the graph substitutes when subtype resolution fails —
     *     a repeat delivery must never yank a user-selected layout);
     *  2. no-op when the resolved layout already shows it (System entry, or matching name);
     *  3. prefer the pref entry NAMING the new layout (keeps the user's tailored copy of
     *     the set), else the SystemLayout entry (which resolves to [localeTextLayout]);
     *  4. documented limitation: no matching entry AND no System entry → the explicit pref
     *     selection wins, unchanged.
     * Pinned by SubtypeLayoutFollowTest.
     *
     * @param layout Locale-specific text layout resolved from the current subtype
     * @param followSelection false when [layout] is only the graph's fallback for a FAILED
     *   subtype resolution (null current subtype, empty enabled list): it becomes the locale
     *   layout, but the user's stored selection is never re-pointed to it — doing so persisted a
     *   switch to QWERTY (US) for a user on another layout (review 2026-11-14 M13).
     */
    fun setLocaleTextLayout(layout: KeyboardData, followSelection: Boolean = true) {
        localeTextLayout = layout
        if (!followSelection) return
        val lastFollowed = lastFollowedName
        lastFollowedName = layout.name
        if (layout.name != null && layout.name == lastFollowed) return // nothing changed
        val layouts = config.layouts
        // An index past the list resolves to entry 0, as in current_layout_unmodified (layouts
        // were deleted); the follow must judge the layout actually shown, not give up.
        val index = config.get_current_layout().let { if (it >= layouts.size) 0 else it }
        // System entry selected — already resolves to localeTextLayout.
        val current = layouts.getOrNull(index) ?: return
        if (current.name != null && current.name == layout.name) return // already showing it
        val target = layouts.indexOfFirst { it != null && it.name != null && it.name == layout.name }
            .takeIf { it >= 0 }
            ?: layouts.indexOfFirst { it == null }.takeIf { it >= 0 }
            ?: return
        config.set_current_layout(target)
    }

    /**
     * Gets the current special layout (or null if showing text layout).
     *
     * @return Current special layout, or null
     */
    fun getCurrentSpecialLayout(): KeyboardData? = currentSpecialLayout

    /**
     * Layout currently visible before it has been modified.
     *
     * @return Unmodified current layout
     */
    fun current_layout_unmodified(): KeyboardData {
        currentSpecialLayout?.let { return it }

        var layout_i = config.get_current_layout()
        if (layout_i >= config.layouts.size) {
            layout_i = 0
        }

        val layout = if (layout_i < config.layouts.size) {
            config.layouts[layout_i]
        } else {
            null
        }

        return layout ?: localeTextLayout
    }

    /**
     * Layout currently visible (with modifiers applied).
     *
     * @return Current layout with modifications
     */
    fun current_layout(): KeyboardData {
        currentSpecialLayout?.let { return it }
        return LayoutModifier.modify_layout(current_layout_unmodified())
    }

    /**
     * Sets the current text layout index and clears special layout.
     *
     * @param layoutIndex Index of text layout in config.layouts
     * @return The new current layout (for updating view)
     */
    fun setTextLayout(layoutIndex: Int): KeyboardData {
        config.set_current_layout(layoutIndex)
        currentSpecialLayout = null
        return current_layout()
    }

    /**
     * Cycles to next/previous text layout.
     *
     * @param delta +1 for forward, -1 for backward
     * @return The new current layout (for updating view)
     */
    fun incrTextLayout(delta: Int): KeyboardData {
        val s = config.layouts.size
        if (s == 0) return clearSpecialLayout() // nothing to cycle through: show the current layout
        return setTextLayout(Math.floorMod(config.get_current_layout() + delta, s))
    }

    /**
     * Sets a special layout (numeric, emoji, etc.).
     *
     * @param layout Special layout to display
     * @return The special layout (for updating view)
     */
    fun setSpecialLayout(layout: KeyboardData): KeyboardData {
        currentSpecialLayout = layout
        return layout
    }

    /**
     * Clears special layout and returns to text layout.
     *
     * @return The current text layout (for updating view)
     */
    fun clearSpecialLayout(): KeyboardData {
        currentSpecialLayout = null
        return current_layout()
    }

    /**
     * Load a layout from resources.
     *
     * @param layoutId Resource ID of layout XML
     * @return Loaded layout
     */
    fun loadLayout(layoutId: Int): KeyboardData? {
        return keyboardDataCache.get(layoutId) ?: run {
            val keyboardData = KeyboardData.load(context.resources, layoutId)
            // LruCache.put() throws NPE if value is null, so only cache successful loads
            if (keyboardData != null) {
                keyboardDataCache.put(layoutId, keyboardData)
            }
            keyboardData
        }
    }

    /**
     * Load a layout that contains a numpad, modified with current layout keys.
     *
     * @param layoutId Resource ID of layout XML
     * @return Loaded and modified numpad layout
     */
    fun loadNumpad(layoutId: Int): KeyboardData? {
        val layout = loadLayout(layoutId)
        return if (layout != null) {
            LayoutModifier.modify_numpad(layout, current_layout_unmodified())
        } else {
            null
        }
    }

    /**
     * The pane `switch_symbols` opens from [shown], the layout on screen: its own `symbols` pane
     * (a symbol page names the next page) as a raw layout resource, modified like the number
     * pane but without digit inversion; CleverKeys' number pane when it declares none or the name
     * does not resolve. Like the number pane it is not a "special layout": ABC returns to text.
     */
    fun loadSymbols(shown: KeyboardData?): KeyboardData? {
        val text = current_layout_unmodified()
        val name = (shown ?: text).symbols_pane
        val id = if (name == null) 0 else context.resources.getIdentifier(name, "raw", context.packageName)
        val pane = if (id == 0) null else loadLayout(id)
        return if (pane == null) loadNumpad(R.raw.numeric) else LayoutModifier.modify_symbols(pane, text)
    }

    /**
     * Load a pinentry layout, modified with current layout keys.
     *
     * @param layoutId Resource ID of layout XML
     * @return Loaded and modified pinentry layout
     */
    fun loadPinentry(layoutId: Int): KeyboardData? {
        val layout = loadLayout(layoutId)
        return if (layout != null) {
            LayoutModifier.modify_pinentry(layout, current_layout_unmodified())
        } else {
            null
        }
    }

    /**
     * Determine special layout based on input type (number, phone, datetime).
     * Returns null if no special layout is needed.
     *
     * @param info EditorInfo from input field
     * @return Special layout, or null for normal text input
     */
    fun refresh_special_layout(info: EditorInfo): KeyboardData? {
        when (info.inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_PHONE,
            InputType.TYPE_CLASS_DATETIME -> {
                return when (config.selected_number_layout) {
                    NumberLayout.PIN -> {
                        // Static resource names → direct R references (no reflection needed).
                        loadPinentry(R.raw.pin)
                    }
                    NumberLayout.NUMBER -> {
                        loadNumpad(R.raw.numeric)
                    }
                    else -> null
                }
            }
        }
        return null
    }

    /**
     * Gets current text layout index.
     *
     * @return Current layout index
     */
    fun getCurrentLayoutIndex(): Int = config.get_current_layout()

    /**
     * Gets total number of text layouts.
     *
     * @return Number of layouts
     */
    fun getLayoutCount(): Int = config.layouts.size

    companion object {
        private const val TAG = "LayoutManager"
    }
}
