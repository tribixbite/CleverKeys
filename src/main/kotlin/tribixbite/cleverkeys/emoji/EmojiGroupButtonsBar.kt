package tribixbite.cleverkeys

import android.content.Context
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.annotation.SuppressLint
import android.widget.Button
import android.widget.LinearLayout
import androidx.annotation.StringRes

/**
 * Horizontal bar displaying emoji group category buttons.
 *
 * #41 v4: Category selection now clears search query via EmojiSearchManager.
 */
class EmojiGroupButtonsBar(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private var emojiGrid: EmojiGridView? = null
    private var searchManager: EmojiSearchManager? = null

    init {
        orientation = HORIZONTAL
        Emoji.init(context.resources)

        // Add clock button for recently used emojis
        addView(
            EmojiGroupButton(context, EmojiGridView.GROUP_LAST_USE, "\uD83D\uDD59"),
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )

        // Add group buttons for each emoji category
        for (i in 0 until Emoji.getNumGroups()) {
            val first = Emoji.getEmojisByGroup(i)[0]
            addView(
                EmojiGroupButton(context, i, first.kv().getString()),
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            )
        }
    }

    /**
     * Set the search manager for clearing search on category selection.
     */
    fun setSearchManager(manager: EmojiSearchManager) {
        this.searchManager = manager
    }

    private fun getEmojiGrid(): EmojiGridView {
        return emojiGrid ?: run {
            val grid = (parent as ViewGroup).findViewById<EmojiGridView>(R.id.emoji_grid)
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
