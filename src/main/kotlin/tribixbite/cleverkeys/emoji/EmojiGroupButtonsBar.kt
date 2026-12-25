package tribixbite.cleverkeys

import android.content.Context
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.annotation.SuppressLint
import android.widget.Button
import android.widget.LinearLayout
import androidx.annotation.StringRes
import androidx.emoji2.text.EmojiCompat

/**
 * Horizontal bar displaying emoji group category buttons.
 *
 * #41 v4: Category selection now clears search query via EmojiSearchManager.
 */
class EmojiGroupButtonsBar(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private var emojiGrid: EmojiGridView? = null
    private var searchManager: EmojiSearchManager? = null

    // The runtime theme's colours, for tabs made later; 0 keeps the XML theme's.
    private var tabBackground = 0
    private var tabTextColor = 0

    /** Which emoji can be drawn changes when EmojiCompat's font arrives, and the tabs with it. */
    private val emojiCompatLoaded = object : EmojiCompat.InitCallback() {
        override fun onInitialized() { post(::buildTabs) }
        override fun onFailed(throwable: Throwable?) { post(::buildTabs) }
    }

    init {
        orientation = HORIZONTAL
        Emoji.init(context.resources)
        buildTabs()
    }

    private fun buildTabs() {
        removeAllViews()
        // Clock button for recently used emojis
        addTab(EmojiGridView.GROUP_LAST_USE, "\uD83D\uDD59")

        // One tab per category, showing its first emoji this phone can draw. A category with
        // none (the newest emoji on an older system) has no tab: it would open an empty grid.
        val paint = EmojiGlyphCache.cellPaint(context)
        for (i in 0 until Emoji.getNumGroups()) {
            val first = Emoji.getEmojisByGroup(i).firstOrNull { EmojiGlyphCache.isRenderable(it, paint) } ?: continue
            addTab(i, first.kv().getString())
        }
    }

    private fun addTab(groupId: Int, symbol: String) {
        val tab = EmojiGroupButton(context, groupId, symbol)
        paintTab(tab)
        // Fills the bar where it is taller than a tab (beside the search field in landscape).
        addView(tab, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
    }

    private fun paintTab(tab: Button) {
        if (tabBackground != 0) tab.setBackgroundColor(tabBackground)
        if (tabTextColor != 0) tab.setTextColor(tabTextColor)
    }

    /** Draw the tabs in a runtime theme's key and label colours; 0 leaves the XML theme's. */
    fun applyRuntimeTheme(background: Int, textColor: Int) {
        tabBackground = background
        tabTextColor = textColor
        for (i in 0 until childCount) (getChildAt(i) as? Button)?.let(::paintTab)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (EmojiCompatGlyphs.isLoading()) EmojiCompat.get().registerInitCallback(emojiCompatLoaded)
    }

    override fun onDetachedFromWindow() {
        // EmojiCompat is a process singleton: never let it hold this view.
        if (EmojiCompat.isConfigured()) EmojiCompat.get().unregisterInitCallback(emojiCompatLoaded)
        super.onDetachedFromWindow()
    }

    /**
     * Set the search manager for clearing search on category selection.
     */
    fun setSearchManager(manager: EmojiSearchManager) {
        this.searchManager = manager
    }

    private fun getEmojiGrid(): EmojiGridView {
        return emojiGrid ?: run {
            val grid = rootView.findViewById<EmojiGridView>(R.id.emoji_grid)
            emojiGrid = grid
            grid
        }
    }

    /**
     * A category tab. A plain [Button], not `AppCompatButton`: the IME's theme is never a
     * Theme.AppCompat, so each AppCompat tab logged a `ThemeUtils` error. Its emoji goes
     * through EmojiCompat explicitly, as the grid's cells do.
     */
    @SuppressLint("AppCompatCustomView") // AppCompat cannot work in the IME's theme
    inner class EmojiGroupButton(
        context: Context,
        private val groupId: Int,
        symbol: String
    ) : Button(ContextThemeWrapper(context, R.style.emojiTypeButton), null, 0) {

        init {
            text = EmojiCompatGlyphs.process(symbol)
            tabLabel(groupId)?.let { contentDescription = context.getString(it) }
            isFocusable = true
            // A click, not a touch listener: TalkBack and Switch Access can only click.
            setOnClickListener {
                // Clear search when category is selected
                searchManager?.onCategorySelected()
                getEmojiGrid().setEmojiGroup(groupId)
            }
        }
    }

    companion object {
        /** The tabs' names, in the order of the groups in `res/raw/emojis.txt`. */
        private val GROUP_LABELS = intArrayOf(
            R.string.emoji_tab_smileys, R.string.emoji_tab_people, R.string.emoji_tab_animals,
            R.string.emoji_tab_food, R.string.emoji_tab_travel, R.string.emoji_tab_activities,
            R.string.emoji_tab_objects, R.string.emoji_tab_symbols, R.string.emoji_tab_flags,
            R.string.emoji_tab_new, R.string.emoji_tab_emoticons,
        )

        /** What TalkBack calls the tab of [groupId]; null for a group added without a name. */
        @StringRes
        private fun tabLabel(groupId: Int): Int? =
            if (groupId == EmojiGridView.GROUP_LAST_USE) R.string.emoji_tab_recent else GROUP_LABELS.getOrNull(groupId)
    }
}
