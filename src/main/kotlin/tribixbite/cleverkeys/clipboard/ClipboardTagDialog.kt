package tribixbite.cleverkeys

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Inline tag management panel for clipboard entries.
 *
 * Builds a programmatic layout into a provided [LinearLayout] container within
 * [clipboard_pane.xml]. This replaces the entry list while active, keeping the
 * keyboard visible below. Key events are routed via the standard IME key routing
 * chain (see `.claude/skills/ime-key-routing/SKILL.md` skill).
 *
 * Layout, top to bottom:
 * - Input row: EditText for a new tag + Add button + Close button
 * - The inline error line (hidden until an Add fails)
 * - Truncated entry preview
 * - Current tags as removable chips
 * - Existing tags from other entries as suggestion chips (tap to add)
 *
 * The input row comes first for the short landscape pane (Note10+ r41-r43, Saga r42: at
 * 252-324 px only the first row showed and the tag field the user was typing into was clipped
 * below it; `build/dec01-r43-note10/r4g-mont.png`). The entry's preview is in the search box as
 * well, and the chips scroll in the panel's ScrollView below the field.
 *
 * @see ClipboardManager.showTagPanel for activation
 * @see ClipboardManager.hideTagPanel for deactivation
 */
object ClipboardTagPanel {

    /** The input row's height floor: one full touch row, also in the short landscape pane. */
    private const val INPUT_ROW_MIN_DP = 48

    /**
     * Populate the inline tag panel with chips and input for an entry.
     *
     * @param container The LinearLayout to populate (clipboard_tag_panel_content)
     * @param context Application/IME context
     * @param service ClipboardHistoryService for tag operations
     * @param tab Current tab (determines which table to update)
     * @param entry The entry being tagged
     * @param onTagsChanged Callback invoked after any tag change (triggers data reload)
     * @param onClose Callback to close the tag panel
     * @param runtimeColors The active runtime theme's colours; null for an XML theme, whose
     *   colours [context]'s `?attr` values carry
     * @return The EditText for key routing registration, or null if tab doesn't support tags
     */
    fun populate(
        container: LinearLayout,
        context: Context,
        service: ClipboardHistoryService?,
        tab: ClipboardTab,
        entry: ClipboardEntry,
        onTagsChanged: () -> Unit,
        onClose: () -> Unit,
        runtimeColors: ClipboardPaneThemePolicy.RuntimeColors? = null,
    ): EditText? {
        if (service == null) return null
        // Only pinned and todos tabs support tags
        if (tab != ClipboardTab.PINNED && tab != ClipboardTab.TODOS) return null

        container.removeAllViews()

        val dp = { value: Int ->
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value.toFloat(),
                context.resources.displayMetrics
            ).toInt()
        }

        // Resolve theme colors for consistent styling
        val (labelColor, subLabelColor, keyBg, dividerColor) = ClipboardPaneThemePolicy.tagPanelColors(
            runtimeColors,
            xmlLabel = resolveThemeColor(context, R.attr.colorLabel),
            xmlSubLabel = resolveThemeColor(context, R.attr.colorSubLabel),
            xmlKey = resolveThemeColor(context, R.attr.colorKey),
        )

        // ── New tag input row ──
        val inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // A full touch row, the landscape pane's minimum (CLAUDE.md: 48dp entry rows).
            minimumHeight = dp(INPUT_ROW_MIN_DP)
        }

        val newTagInput = EditText(context).apply {
            hint = context.getString(R.string.clipboard_new_tag_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(labelColor)
            setHintTextColor(subLabelColor)
            setSingleLine(true)
            // inputType=none prevents Android soft keyboard — we ARE the keyboard
            inputType = InputType.TYPE_NULL
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        inputRow.addView(newTagInput)

        // Add button
        val addButton = TextView(context).apply {
            text = context.getString(R.string.clipboard_tag_add)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(labelColor)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(keyBg)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        }
        inputRow.addView(addButton)

        // Close button (X), in the input row so it is on screen whenever the field is
        val closeButton = ImageButton(context).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(labelColor)
            setBackgroundResource(android.R.drawable.list_selector_background)
            layoutParams = LinearLayout.LayoutParams(dp(INPUT_ROW_MIN_DP), dp(INPUT_ROW_MIN_DP))
                .apply { marginStart = dp(4) }
            contentDescription = context.getString(R.string.clipboard_close_tag_panel)
            setOnClickListener { onClose() }
        }
        inputRow.addView(closeButton)
        container.addView(inputRow)

        // D-7: inline error line for the Add button — Toasts are invisible in IME context
        // (they render behind the keyboard window, see .claude/skills/ime-visual-feedback/SKILL.md), so the two
        // validation failures surface here instead. Hidden until the first failure.
        val errorLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFFEF5350.toInt())
            setPadding(0, dp(4), 0, 0)
            visibility = View.GONE
        }
        container.addView(errorLabel)
        // A refusal is about the text the user tried to add: any edit of the field (the keyboard
        // writes it directly) or a chip change makes it stale, so it goes then, not only on the
        // next successful add (maintainer r44: "Tag already exists" stayed while typing another).
        newTagInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                errorLabel.visibility = View.GONE
            }
        })

        // ── Entry preview (below the input row; the search box carries it too) ──
        val headerText = TextView(context).apply {
            val preview = entry.content.take(40).replace('\n', ' ')
            val suffix = if (entry.content.length > 40) "…" else ""
            text = context.getString(R.string.clipboard_tags_header, "$preview$suffix")
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(labelColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4); bottomMargin = dp(8) }
        }

        container.addView(headerText)

        // ── Current tags section ──
        val currentTags = entry.tags.toMutableList()

        val currentLabel = TextView(context).apply {
            text = context.getString(R.string.clipboard_current_tags)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(subLabelColor)
            setPadding(0, 0, 0, dp(4))
        }
        container.addView(currentLabel)

        // Flow layout for current tag chips (removable)
        val currentChipsContainer = FlowLayout(context, dp(4), dp(4))
        container.addView(currentChipsContainer)

        // Divider
        val divider1 = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
            ).apply { topMargin = dp(8); bottomMargin = dp(8) }
            setBackgroundColor(dividerColor)
        }
        container.addView(divider1)

        // ── Suggestion section (existing tags not on this entry) ──
        val suggestionLabel = TextView(context).apply {
            text = context.getString(R.string.clipboard_add_from_existing)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(subLabelColor)
            setPadding(0, 0, 0, dp(4))
        }
        container.addView(suggestionLabel)

        val suggestionChipsContainer = FlowLayout(context, dp(4), dp(4))
        container.addView(suggestionChipsContainer)

        // ── Helper to refresh chip displays ──
        fun refreshChips() {
            errorLabel.visibility = View.GONE
            val allTags = when (tab) {
                ClipboardTab.PINNED -> service.getAllPinnedTags()
                ClipboardTab.TODOS -> service.getAllTodoTags()
                else -> emptySet()
            }
            val unusedTags = allTags - currentTags.toSet()

            // Current tag chips (with remove "x" action)
            currentChipsContainer.removeAllViews()
            if (currentTags.isEmpty()) {
                currentLabel.text = context.getString(R.string.clipboard_no_tags)
            } else {
                currentLabel.text = context.getString(R.string.clipboard_current_tags)
                for (tag in currentTags) {
                    currentChipsContainer.addView(
                        createChip(context, dp, tag, labelColor, subLabelColor, keyBg,
                            isRemovable = true) {
                            currentTags.remove(tag)
                            saveTags(service, tab, entry, currentTags)
                            onTagsChanged()
                            refreshChips()
                        }
                    )
                }
            }

            // Suggestion chips (tap to add)
            suggestionChipsContainer.removeAllViews()
            if (unusedTags.isEmpty()) {
                suggestionLabel.visibility = View.GONE
                suggestionChipsContainer.visibility = View.GONE
            } else {
                suggestionLabel.visibility = View.VISIBLE
                suggestionChipsContainer.visibility = View.VISIBLE
                for (tag in unusedTags.sorted()) {
                    suggestionChipsContainer.addView(
                        createChip(context, dp, tag, labelColor, subLabelColor, keyBg,
                            isRemovable = false) {
                            currentTags.add(tag)
                            saveTags(service, tab, entry, currentTags)
                            onTagsChanged()
                            refreshChips()
                        }
                    )
                }
            }
        }

        refreshChips()

        // Add button click handler
        addButton.setOnClickListener {
            val newTag = newTagInput.text.toString().trim().lowercase()
            if (newTag.isEmpty()) {
                errorLabel.text = context.getString(R.string.clipboard_tag_error_empty)
                errorLabel.visibility = View.VISIBLE
                return@setOnClickListener
            }
            if (currentTags.contains(newTag)) {
                errorLabel.text = context.getString(R.string.clipboard_tag_error_duplicate)
                errorLabel.visibility = View.VISIBLE
                return@setOnClickListener
            }
            errorLabel.visibility = View.GONE
            currentTags.add(newTag)
            newTagInput.text.clear()
            saveTags(service, tab, entry, currentTags)
            onTagsChanged()
            refreshChips()
        }

        return newTagInput
    }

    /** The colour [context]'s theme gives [attr], or null when it defines none. */
    private fun resolveThemeColor(context: Context, attr: Int): Int? {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(attr, tv, true)) tv.data else null
    }

    /** Persist tag changes to the correct table via service */
    private fun saveTags(
        service: ClipboardHistoryService,
        tab: ClipboardTab,
        entry: ClipboardEntry,
        tags: List<String>
    ) {
        when (tab) {
            ClipboardTab.PINNED -> service.setPinnedTags(entry.content, tags, entry.rowId)
            ClipboardTab.TODOS -> service.setTodoTags(entry.content, tags, entry.rowId)
            else -> {} // History doesn't have tags
        }
    }

    /** Create a styled tag chip TextView */
    private fun createChip(
        context: Context,
        dp: (Int) -> Int,
        text: String,
        labelColor: Int,
        subLabelColor: Int,
        keyBg: Int,
        isRemovable: Boolean,
        onClick: () -> Unit
    ): TextView {
        return TextView(context).apply {
            val displayText = if (isRemovable) "$text  \u00D7" else "+ $text"
            this.text = displayText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(if (isRemovable) labelColor else subLabelColor)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            // Rounded background
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                if (isRemovable) {
                    setColor(keyBg)
                } else {
                    // Slightly darker for suggestion chips
                    setColor(adjustAlpha(keyBg, 0.7f))
                }
            }
            setOnClickListener { onClick() }

            // Margins via layout params
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    /** Darken a color by multiplying RGB channels */
    private fun adjustAlpha(color: Int, factor: Float): Int {
        val a = Color.alpha(color)
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }

    /**
     * Simple flow layout that wraps children horizontally.
     * Used for tag chips that may overflow a single line.
     */
    // Instantiated programmatically only (see currentChipsContainer/suggestionChipsContainer),
    // never inflated from XML — its required hSpacing/vSpacing args intentionally preclude the
    // (Context, AttributeSet) constructors the tools/layout editor look for. Adding those would
    // create a mis-configured, zero-spacing view inflatable from XML, which we don't want.
    @SuppressLint("ViewConstructor")
    class FlowLayout(
        context: Context,
        private val hSpacing: Int,
        private val vSpacing: Int
    ) : ViewGroup(context) {

        init {
            layoutParams = LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
            )
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxWidth = MeasureSpec.getSize(widthMeasureSpec)
            var currentLineWidth = 0
            var currentLineHeight = 0
            var totalHeight = 0
            var totalWidth = 0

            for (i in 0 until childCount) {
                val child = getChildAt(i)
                measureChild(child, widthMeasureSpec, heightMeasureSpec)
                val childWidth = child.measuredWidth + hSpacing
                val childHeight = child.measuredHeight

                if (currentLineWidth + childWidth > maxWidth) {
                    // Wrap to next line
                    totalHeight += currentLineHeight + vSpacing
                    totalWidth = maxOf(totalWidth, currentLineWidth)
                    currentLineWidth = childWidth
                    currentLineHeight = childHeight
                } else {
                    currentLineWidth += childWidth
                    currentLineHeight = maxOf(currentLineHeight, childHeight)
                }
            }
            // Account for last line
            totalHeight += currentLineHeight
            totalWidth = maxOf(totalWidth, currentLineWidth)

            setMeasuredDimension(
                resolveSize(totalWidth, widthMeasureSpec),
                resolveSize(totalHeight, heightMeasureSpec)
            )
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val maxWidth = r - l
            var x = 0
            var y = 0
            var lineHeight = 0

            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val childWidth = child.measuredWidth
                val childHeight = child.measuredHeight

                if (x + childWidth > maxWidth) {
                    // Wrap to next line
                    x = 0
                    y += lineHeight + vSpacing
                    lineHeight = 0
                }

                child.layout(x, y, x + childWidth, y + childHeight)
                x += childWidth + hSpacing
                lineHeight = maxOf(lineHeight, childHeight)
            }
        }
    }
}
