package tribixbite.cleverkeys

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.InputType
import android.util.AttributeSet
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import tribixbite.cleverkeys.theme.BarSlot
import tribixbite.cleverkeys.theme.LookBar
import tribixbite.cleverkeys.theme.LookBarArrangement
import tribixbite.cleverkeys.theme.SlotInk
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * View component that displays word suggestions above the keyboard
 */
class SuggestionBar : LinearLayout {
    // View pool for recycled suggestion TextViews. R3 (audit finding #5): instead
    // of removeAllViews() + new TextView per suggestion per keystroke, we keep this
    // pool sized to the current suggestion count, rebind text/typeface/color/click,
    // and add/remove only the delta. Children are laid out as
    // [sug0, div, sug1, div, sug2, …] so a parallel divider pool tracks the "div"
    // slots (N-1 of them for N suggestions).
    private val suggestionViews: MutableList<TextView> = mutableListOf()
    private val dividerViews: MutableList<View> = mutableListOf()

    /** Empty slots of a look's arranged bar ([LookBarArrangement]); pooled like the dividers. */
    private val spacerViews: MutableList<View> = mutableListOf()

    /**
     * The typed word the current entries were computed for (tap typing), or null. Only a keyboard
     * look's arranged bar reads it — to place (and on iOS quote) the typed word left of the centre.
     */
    private var currentTypedWord: String? = null

    /** Whether the children are a look's equal slots ([rebindSuggestionViews]); see [onMeasure]. */
    private var slotMode = false
    private var listener: OnSuggestionSelectedListener? = null
    private var inspectListener: OnSuggestionInspectedListener? = null
    private val currentSuggestions: MutableList<String> = mutableListOf()
    private val currentScores: MutableList<Int> = mutableListOf()

    // Task B (pipeline transparency): per-suggestion provenance parallel to
    // currentSuggestions. Empty when the caller provided no metas.
    private val currentMetas: MutableList<SuggestionMeta> = mutableListOf()

    /** Range where emoji chips were spliced into [currentSuggestions] (keeps scores/metas aligned). */
    private var emojiInsertStart = -1
    private var emojiInsertCount = 0

    /**
     * Index of the entry drawn in the high-confidence colour, or null for none (2026-10-11).
     * Defaults to 0 (the historical "first entry" highlight) for every caller; the tap-typing
     * path passes [tribixbite.cleverkeys.autocorrect.BarHighlightPlanner]'s index so the
     * highlighted entry is exactly what space commits, and null when space keeps a typed word
     * the bar does not list.
     */
    private var currentHighlightIndex: Int? = 0
    private var showOriginMarkers = false
    private var provenancePopup: android.widget.PopupWindow? = null

    // M6 (review 2026-08-06): monotonic content generation, bumped on every
    // APPLIED bar-content change (setSuggestionsWithScores past the identical-
    // content skip, and showTemporaryMessage). Async producers snapshot it at
    // submit time and abort their post when the bar has moved on — prevents a
    // stale queued next-word post from overwriting newer bar state. Main-thread
    // only (all bar writes are), @Volatile so executor threads can snapshot.
    @Volatile
    private var contentGeneration = 0
    private var selectedIndex = -1
    private val theme: Theme?

    /**
     * The effective keyboard look's bar arrangement (three slots, best centred), or null for every
     * non-look theme. Fixed for the bar's life: a theme change inflates a new bar.
     */
    private val lookBar: LookBar?
        get() = theme?.lookBar
    private var showDebugScores = false
    private var opacity = 90 // default opacity
    private var alwaysVisible = true // Keep bar visible even when empty (default enabled)

    // Password mode properties
    private var isPasswordMode = false
    private var isPasswordVisible = false
    private var allowSwipeInPasswordMode = false  // #39: Allow swipe predictions in password fields
    private var currentPasswordText = StringBuilder()
    private var passwordContainer: RelativeLayout? = null
    private var passwordTextView: TextView? = null
    private var eyeToggleView: ImageView? = null
    private var inputConnectionProvider: InputConnectionProvider? = null

    // Temporary message properties (for language toggle feedback, etc.)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var savedSuggestions: List<String> = emptyList()
    private var savedScores: List<Int> = emptyList()
    private var savedMetas: List<SuggestionMeta> = emptyList()
    private var savedHighlightIndex: Int? = 0
    private var savedTypedWord: String? = null
    private var isShowingTemporaryMessage = false

    /**
     * Told when the bar starts or stops showing something the user must see or act on even while a
     * content pane covers the bar or, with predictions off, the strip has no height
     * ([isShowingOverlayContent]); the keyboard then makes room for it
     * ([KeyboardReceiver.setBarOverlayActive]).
     */
    var onOverlayActiveChanged: ((Boolean) -> Unit)? = null
    private var overlayReported = false

    /** [showPasswordModeNotice]'s text is up. */
    private var isShowingPasswordNotice = false

    /** True while a message, the voice indicator or a password-field notice is on the bar. */
    fun isShowingOverlayContent(): Boolean = isInVoiceMode || isShowingTemporaryMessage || isShowingPasswordNotice

    private fun notifyOverlay() {
        val active = isShowingOverlayContent()
        if (active == overlayReported) return
        overlayReported = active
        onOverlayActiveChanged?.invoke(active)
    }

    /**
     * True while the bar's children are something other than the pooled suggestion views: a
     * [showMessage] text, the voice indicator, the emoji-search status. Those views live outside
     * the pools, so only [rebindSuggestionViews] removes them; the identical-content skip in
     * [setSuggestionsWithScores] must not apply while this is set. Note10+ r18 (2026-11-26): an
     * "Added to dictionary" message shown over an empty bar ended by setting the empty list the
     * bar already "held", the skip returned before the rebind, and the message stayed on screen
     * for minutes. Cleared once a rebind (or a full child reset) leaves only suggestion content.
     */
    private var barShowsNonSuggestionContent = false

    /**
     * The tappable confirmation currently on screen ([showUndoableMessage]), or null. Any other
     * way the message leaves — timeout, [dismissUndoableMessage], a newer message — finishes it,
     * so its undo can only run from the two taps.
     */
    private var activeUndoable: UndoableBarMessage? = null

    private val restoreRunnable = Runnable { endMessageAndRestore() }

    /** Ends the temporary message (an undoable one without undoing) and shows what was saved. */
    private fun endMessageAndRestore() {
        activeUndoable?.finish()
        activeUndoable = null
        isShowingTemporaryMessage = false
        notifyOverlay()
        setSuggestionsWithScores(savedSuggestions, savedScores, savedMetas, savedHighlightIndex, savedTypedWord)
    }

    // #41: Emoji search mode properties
    private var isInEmojiSearchMode = false
    private var emojiSuggestionsEnabled = EmojiSuggestionProvider.DEFAULT_ENABLED

    /** Enable or disable emoji chips inside the suggestion bar immediately. */
    fun setEmojiSuggestionsEnabled(enabled: Boolean) {
        if (emojiSuggestionsEnabled == enabled) return
        emojiSuggestionsEnabled = enabled
        if (!isInVoiceMode && !isShowingTemporaryMessage && !isPasswordMode) {
            val base = currentSuggestions.filter { Suggestion.parse(it) !is Suggestion.Emoji }
            if (base.isNotEmpty() || currentSuggestions.isNotEmpty()) {
                setSuggestionsWithScores(base, null, null, currentHighlightIndex, currentTypedWord)
            }
        }
    }

    /**
     * Check if currently showing a temporary message.
     * v1.2.6: Used to prevent cursor sync from overwriting feedback messages.
     */
    fun isShowingMessage(): Boolean = isShowingTemporaryMessage

    /**
     * Interface for providing InputConnection to read actual field content.
     */
    fun interface InputConnectionProvider {
        fun getInputConnection(): InputConnection?
    }

    fun interface OnSuggestionSelectedListener {
        fun onSuggestionSelected(word: String)
    }

    /**
     * Task B: long-press provenance inspection. Fired when the user long-presses
     * a suggestion; the handler composes and displays the provenance sheet.
     */
    fun interface OnSuggestionInspectedListener {
        fun onSuggestionInspected(index: Int, word: String, meta: SuggestionMeta?)
    }

    constructor(context: Context) : this(context, null as AttributeSet?)

    constructor(context: Context, theme: Theme) : super(context) {
        this.theme = theme
        initialize(context)
    }

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs) {
        // Initialize theme to get colors
        theme = Theme(context, attrs)
        initialize(context)
    }

    private fun initialize(context: Context) {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL

        updateBackgroundOpacity()
        emojiSuggestionsEnabled = try {
            DirectBootAwarePreferences.get_shared_preferences(context)
                .getBoolean(EmojiSuggestionProvider.PREF_EMOJI_SUGGESTIONS, EmojiSuggestionProvider.DEFAULT_ENABLED)
        } catch (_: Exception) {
            EmojiSuggestionProvider.DEFAULT_ENABLED
        }

        val padding = dpToPx(context, 8)
        setPadding(padding, padding, padding, padding)
        // A two-line temporary message reaches into the vertical padding (showMessage): draw it.
        clipToPadding = false

        // Ensure minimum width to prevent UI collapse when empty
        // Without this, the bar appears as just a few pixels when there are no suggestions
        minimumWidth = dpToPx(context, 200)

        // Don't create fixed TextViews - they'll be created dynamically in setSuggestionsWithScores()
    }

    private fun createSuggestionView(context: Context, index: Int): TextView {
        return TextView(context).apply {
            // Use wrap_content for horizontal scrolling
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                setMargins(0, 0, dpToPx(context, 4), 0) // Small right margin
            }
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, SUGGESTION_TEXT_SP.toFloat())

            // Audit H-4: use the theme's dedicated suggestion-text colour (falls back
            // to white if the theme is not initialized / carries no colour).
            setTextColor(theme?.suggestionTextColor?.takeIf { it != 0 } ?: Color.WHITE)

            // Audit H-4: themed press feedback — the Theme-Creator's Ripple colour.
            // 0 = unset (XML themes): keep the default (no chip ripple), as before.
            theme?.rippleColor?.takeIf { it != 0 }?.let { ripple ->
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(ripple), null, null
                )
            }

            setPadding(dpToPx(context, 12), 0, dpToPx(context, 12), 0)
            maxLines = 2
            isClickable = true
            isFocusable = true
            minWidth = dpToPx(context, 80) // Minimum width for better touch targets

            // Set click listener
            setOnClickListener {
                if (index < currentSuggestions.size) {
                    // Record selection statistics for swipe predictions
                    SwipePerformanceStats.getInstance(context).recordSelection(index)

                    listener?.onSuggestionSelected(currentSuggestions[index])
                }
            }

            // Task B: long-press opens the provenance sheet for this suggestion.
            setOnLongClickListener {
                val inspector = inspectListener
                if (inspector != null && index < currentSuggestions.size) {
                    inspector.onSuggestionInspected(index, currentSuggestions[index], metaAt(index))
                    true
                } else {
                    false
                }
            }
        }
    }

    private fun createDivider(context: Context): View {
        return View(context).apply {
            layoutParams = LayoutParams(
                dpToPx(context, 1),
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                setMargins(0, dpToPx(context, 4), 0, dpToPx(context, 4))
            }

            // The theme's separator: the sub-label colour at alpha 100 for every theme except a
            // keyboard look, which sets its own (alpha 0 = no separators, e.g. Gboard-style).
            val dividerColor = theme?.suggestionSeparatorColor
                ?: Color.argb(100, Color.red(Color.GRAY), Color.green(Color.GRAY), Color.blue(Color.GRAY))
            setBackgroundColor(dividerColor)
        }
    }

    /**
     * Default layout params for a (non-centered) suggestion TextView:
     * WRAP_CONTENT width so the bar scrolls horizontally, MATCH_PARENT height,
     * with a small right margin. Recreated per bind so a view that was previously
     * used as the centered "Add to dictionary?" prompt (which switches to
     * MATCH_PARENT width) is reset back to the scrollable layout.
     */
    private fun defaultSuggestionLayoutParams(): LayoutParams =
        LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            setMargins(0, 0, dpToPx(context, 4), 0)
        }

    /**
     * R3: Reconcile the child views to the current [currentSuggestions] by
     * recycling pooled TextViews/dividers rather than reallocating them.
     *
     * Layout order is `[sug0, div0, sug1, div1, …, sug(n-1)]` — n suggestion
     * views and (n-1) dividers. Pool slot `i` is dedicated to suggestion `i` and
     * its click listener (bound once in [createSuggestionView]) references
     * `currentSuggestions[i]`, so reuse never changes click semantics.
     *
     * Only the child-count delta touches the ViewGroup: already-attached pooled
     * views stay put (the keystroke→keystroke hot path), views are re-attached
     * only if a prior imperative mode (temporary message / password / autofill)
     * detached them via removeAllViews(), and surplus children are detached.
     */
    private fun rebindSuggestionViews() {
        val count = currentSuggestions.size
        val parsed = currentSuggestions.map { Suggestion.parse(it) }

        // A keyboard look shows a fixed row of equal slots, best candidate in the centre
        // (LookBarArrangement). Drawing only: pool view i still renders and taps entry i, so the
        // commit path, the highlight (= space commit) and every accessor keep ranking order;
        // children are added in VISUAL order, which is also TalkBack's reading order.
        val slots = LookBarArrangement.arrange(parsed, currentHighlightIndex, currentTypedWord, lookBar)
        if (slots != null) {
            rebindSlots(parsed, slots)
            return
        }
        slotMode = false

        // Grow pools on demand (index-stable click closure captured at creation).
        while (suggestionViews.size < count) {
            suggestionViews.add(createSuggestionView(context, suggestionViews.size))
        }
        val dividerCount = if (count > 0) count - 1 else 0
        while (dividerViews.size < dividerCount) {
            dividerViews.add(createDivider(context))
        }

        // Build the desired ordered child sequence from the pools.
        val desired = ArrayList<View>(count + dividerCount)
        val commit = commitHighlightIndex()
        for (i in 0 until count) {
            val suggestion = parsed[i]
            val isCenteredPrompt = suggestion is Suggestion.AddToDictionary && count == 1
            bindSuggestionView(suggestionViews[i], i, suggestion, isCenteredPrompt, commit = i == commit)
            if (i > 0) desired.add(dividerViews[i - 1])
            desired.add(suggestionViews[i])
        }

        reconcileChildren(desired)
    }

    /**
     * A keyboard look's bar: [slots] left to right, each an entry's pooled view (tap = that entry)
     * or an empty spacer, separators only between two filled slots.
     */
    private fun rebindSlots(parsed: List<Suggestion>, slots: List<BarSlot>) {
        slotMode = true
        val commit = commitHighlightIndex()
        while (suggestionViews.size < parsed.size) {
            suggestionViews.add(createSuggestionView(context, suggestionViews.size))
        }
        val desired = ArrayList<View>(slots.size * 2)
        var dividers = 0
        var spacers = 0
        for ((pos, slot) in slots.withIndex()) {
            if (pos > 0 && LookBarArrangement.separatorBetween(slots[pos - 1], slot)) {
                while (dividerViews.size <= dividers) dividerViews.add(createDivider(context))
                desired.add(dividerViews[dividers++])
            }
            val entry = slot.entry
            if (entry == null) {
                while (spacerViews.size <= spacers) spacerViews.add(createSpacer(context))
                desired.add(spacerViews[spacers++])
            } else {
                bindSuggestionView(
                    suggestionViews[entry], entry, parsed[entry], isCenteredPrompt = false, slot = slot,
                    commit = entry == commit,
                )
                desired.add(suggestionViews[entry])
            }
        }
        reconcileChildren(desired)
    }

    /** An empty slot of a look's bar: takes its share of the width, not focusable or announced. */
    /**
     * The entry drawn as what space commits, or null. Next-word predictions: space commits none
     * of them, so none is emphasised — on a look's bar and on the plain bar alike (todo 25).
     */
    private fun commitHighlightIndex(): Int? {
        val nextWordOnly = currentMetas.isNotEmpty() && currentMetas.all { it.origin == SuggestionOrigin.NEXT_WORD }
        return LookBarArrangement.commitIndex(currentHighlightIndex, nextWordOnly)
    }

    private fun createSpacer(context: Context): View = View(context).apply {
        layoutParams = slotLayoutParams()
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Equal-width slot of a look's bar (the bar is stretched to the viewport, see [onMeasure]). */
    private fun slotLayoutParams(): LayoutParams =
        LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)

    /**
     * A look's slots share the bar's width. The parent HorizontalScrollView measures its child
     * with an UNSPECIFIED width, where weights have nothing to share; measure at the viewport's
     * width instead (fillViewport then keeps it). The same holds for the voice indicator (its
     * label takes the width the ✕ leaves; measured unbounded, a long partial pushed the ✕ off
     * the screen — Saga 2026-10-29) and for a temporary message (it must fit, not scroll: the
     * voice explanations end in "tap again", which was cut off). Suggestion bars are measured
     * exactly as before.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fitsViewport = slotMode || isInVoiceMode || isShowingTemporaryMessage || isShowingClipboardSuggestion
        if (fitsViewport && MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            val parentView = parent as? View
            val viewport = parentView?.let { it.width - it.paddingLeft - it.paddingRight } ?: 0
            val spec = if (viewport > 0) MeasureSpec.makeMeasureSpec(viewport, MeasureSpec.EXACTLY)
            else MeasureSpec.makeMeasureSpec(resources.displayMetrics.widthPixels, MeasureSpec.AT_MOST)
            super.onMeasure(spec, heightMeasureSpec)
            return
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * The UI language's quotation marks for [LookBar.quoteTyped] (“ ” in English, „ “ in German,
     * «\u00A0 \u00A0» in French, 「 」 in Japanese…), from the translated `bar_quote_open` /
     * `bar_quote_close` resources, so every API level gets them (2026-10-30; ICU's LocaleData
     * needed API 28 and left 24–27 with English marks).
     */
    private fun quoteMarks(): Pair<String, String> =
        context.getString(R.string.bar_quote_open) to context.getString(R.string.bar_quote_close)

    /**
     * Rebind text, layout, typeface and color for a recycled suggestion view.
     * All per-frame display transforms flow through the typed [Suggestion] here —
     * no `startsWith`/`removePrefix` parsing remains in the render path.
     */
    private fun bindSuggestionView(
        view: TextView,
        index: Int,
        suggestion: Suggestion,
        isCenteredPrompt: Boolean,
        /** The look-bar slot showing this entry, or null on the plain scrolling bar. */
        slot: BarSlot? = null,
        /** Whether this entry is what space commits (drawn emphasised; [commitHighlightIndex]). */
        commit: Boolean = false,
    ) {
        // Display text derived from the typed suggestion. A look's slot shows the plain word, the
        // "+word" tap-to-add chip included (the real products show an unknown typed word as an
        // ordinary candidate; the tap still adds it), in “quotes” on a look that quotes the typed
        // word (iOS). The plain bar keeps the "+word" chip.
        val slotWord = if (slot != null && (suggestion is Suggestion.ExactAdd || suggestion is Suggestion.Word)) {
            val (open, close) = if (slot.quoted) quoteMarks() else "" to ""
            LookBarArrangement.slotText(suggestion, slot.quoted, open, close)
        } else null
        val baseText: CharSequence = if (slotWord != null) slotWord else when (suggestion) {
            is Suggestion.AddToDictionary ->
                context.getString(R.string.suggestion_add_to_dictionary, suggestion.word)
            is Suggestion.ExactAdd -> suggestion.label
            is Suggestion.PreferSwipeWord ->
                context.getString(R.string.suggestion_prefer_when_swiping, suggestion.word)
            is Suggestion.DeclineSwipePreference ->
                context.getString(R.string.suggestion_prefer_when_swiping_decline)
            is Suggestion.Emoji -> suggestion.emoji
            is Suggestion.Word -> {
                val mapped = mappedIndex(index)
                if (showDebugScores && mapped != null && mapped < currentScores.size && currentScores.isNotEmpty()) {
                    "${suggestion.text}\n${currentScores[mapped]}"
                } else {
                    suggestion.text
                }
            }
        }

        // Task B Tier 2 (opt-in `suggestion_provenance_markers`): small colored
        // dot per suggestion showing which pipeline stage produced it.
        val meta = metaAt(index)
        val markerOrigin = meta?.origin?.takeIf { showOriginMarkers && suggestion is Suggestion.Word }
        // The marker is colour-only and its glyph reads as "black circle", so a marked entry
        // is announced as its text plus the origin's localized label, glyph excluded. Every
        // other entry gets null (views are pooled, so a stale description must be cleared)
        // and is read from its visible text as before.
        view.contentDescription = SuggestionOriginA11y.contentDescription(
            spokenText = baseText,
            originLabel = markerOrigin?.let { context.getString(it.labelRes()) }
        )
        view.text = if (markerOrigin != null) {
            android.text.SpannableStringBuilder(baseText).apply {
                val start = length
                append(" ●")
                setSpan(
                    android.text.style.ForegroundColorSpan(originMarkerColor(markerOrigin)),
                    start + 1, length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                setSpan(
                    android.text.style.RelativeSizeSpan(0.6f),
                    start + 1, length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        } else {
            baseText
        }

        // A look's slot: one line, ellipsized, any width; the scrolling chip: up to two lines
        // (debug scores) with a minimum touch width. Pooled views move between the two.
        // A look's slot shrinks a long word to fit and then elides its MIDDLE, keeping the ending
        // that tells candidates apart, as the real products do (Pixel 2026-10-27: Gboard
        // "unchar…stically", SwiftKey shrinks the side slots); END-ellipsis drew three identical
        // "uncharacteri…" slots for "uncharacteristical".
        if (suggestion is Suggestion.Emoji && slot == null) {
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeWithDefaults(
                view, androidx.core.widget.TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE
            )
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            val pad = dpToPx(context, 8)
            view.setPadding(pad, 0, pad, 0)
            view.maxLines = 1
            view.ellipsize = null
            view.minWidth = dpToPx(context, 48)
        } else if (slot != null) {
            view.maxLines = 1
            view.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            view.minWidth = 0
            val pad = dpToPx(context, LookBarArrangement.SLOT_PADDING_DP)
            view.setPadding(pad, 0, pad, 0)
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                view, LookBarArrangement.SLOT_MIN_TEXT_SP, SUGGESTION_TEXT_SP, 1, TypedValue.COMPLEX_UNIT_SP
            )
        } else {
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeWithDefaults(
                view, androidx.core.widget.TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE
            )
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, SUGGESTION_TEXT_SP.toFloat())
            val pad = dpToPx(context, 12)
            view.setPadding(pad, 0, pad, 0)
            view.maxLines = 2
            view.ellipsize = null
            view.minWidth = dpToPx(context, 80)
        }
        when {
            // Centered "Add to dictionary?" prompt when it is the only suggestion.
            isCenteredPrompt -> {
                view.layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                view.gravity = Gravity.CENTER
                view.typeface = Typeface.DEFAULT_BOLD
                // Audit H-4: highlight prompt with the high-confidence colour.
                view.setTextColor(theme?.suggestionHighConfidenceColor?.takeIf { it != 0 } ?: Color.CYAN)
            }
            // Swipe-correction offer (audit 2026-09-26): styled like the add-to-dictionary prompt,
            // the accept chip highlighted and its "Don't ask" partner in the sublabel colour.
            suggestion is Suggestion.PreferSwipeWord -> {
                view.layoutParams = if (slot != null) slotLayoutParams() else defaultSuggestionLayoutParams()
                view.gravity = Gravity.CENTER
                view.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
                view.setTextColor(theme?.suggestionHighConfidenceColor?.takeIf { it != 0 } ?: Color.CYAN)
            }
            suggestion is Suggestion.DeclineSwipePreference -> {
                view.layoutParams = if (slot != null) slotLayoutParams() else defaultSuggestionLayoutParams()
                view.gravity = Gravity.CENTER
                view.setTypeface(Typeface.DEFAULT, Typeface.NORMAL)
                view.setTextColor(theme?.suggestionSecondaryTextColor?.takeIf { it != 0 } ?: Color.LTGRAY)
            }
            suggestion is Suggestion.Emoji -> {
                view.layoutParams = if (slot != null) slotLayoutParams() else defaultSuggestionLayoutParams()
                view.gravity = Gravity.CENTER
                view.setTypeface(Typeface.DEFAULT, Typeface.NORMAL)
                view.setTextColor(theme?.suggestionTextColor?.takeIf { it != 0 } ?: Color.WHITE)
            }
            // A look's slot: the product's inking (LookBarArrangement.paint) — the typed word,
            // the tap-to-add chip included, reads as an ordinary candidate.
            slot != null -> {
                view.layoutParams = slotLayoutParams()
                view.gravity = Gravity.CENTER
                val paint = LookBarArrangement.paint(lookBar ?: LookBar(), slot.centre, commit)
                view.setTypeface(
                    if (paint.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT,
                    if (paint.bold) Typeface.BOLD else Typeface.NORMAL,
                )
                val text = theme?.suggestionTextColor?.takeIf { it != 0 } ?: Color.WHITE
                view.setTextColor(
                    when (paint.ink) {
                        SlotInk.HIGHLIGHT -> theme?.suggestionHighConfidenceColor?.takeIf { it != 0 } ?: Color.CYAN
                        SlotInk.TEXT -> text
                        SlotInk.SIDE -> LookBarArrangement.sideColor(
                            text, theme?.suggestionBackgroundColor?.takeIf { it != 0 } ?: Color.BLACK
                        )
                    }
                )
            }
            // #42: Exact typed word (italic, sublabel color for "tap to add").
            suggestion is Suggestion.ExactAdd -> {
                view.layoutParams = defaultSuggestionLayoutParams()
                view.gravity = Gravity.CENTER
                view.setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD_ITALIC)
                view.setTextColor(theme?.suggestionSecondaryTextColor?.takeIf { it != 0 } ?: Color.LTGRAY)
            }
            // Highlight the commit item with the high-confidence colour (audit H-4:
            // the Theme-Creator's "High Confidence"; XML themes default it to the old
            // activated colour). The first entry unless the caller chose another or none
            // (tap typing: the word space commits — 2026-10-11); never a next-word prediction.
            commit -> {
                view.layoutParams = defaultSuggestionLayoutParams()
                view.gravity = Gravity.CENTER
                view.setTypeface(Typeface.DEFAULT_BOLD, Typeface.NORMAL)
                view.setTextColor(theme?.suggestionHighConfidenceColor?.takeIf { it != 0 } ?: Color.CYAN)
            }
            else -> {
                view.layoutParams = defaultSuggestionLayoutParams()
                view.gravity = Gravity.CENTER
                view.setTypeface(Typeface.DEFAULT, Typeface.NORMAL)
                // Audit H-4: the Theme-Creator's "Suggestion Text" colour.
                view.setTextColor(theme?.suggestionTextColor?.takeIf { it != 0 } ?: Color.WHITE)
            }
        }
        view.visibility = VISIBLE
    }

    /**
     * Reconcile the actual children of this LinearLayout to [desired] in order,
     * touching only the delta: detach any leftover child, and (re)attach/reorder
     * only where the current child differs from the desired one. Pooled views not
     * in [desired] (surplus suggestions/dividers) are detached but retained in the
     * pool for future reuse.
     */
    private fun reconcileChildren(desired: List<View>) {
        // Fast path: already correct (common for the dedup-skipped hot loop and
        // for repeated same-size updates where pooled views stayed attached).
        var i = 0
        while (i < desired.size) {
            val want = desired[i]
            val have = if (i < childCount) getChildAt(i) else null
            if (have !== want) {
                // Detach `want` from any stale position/parent, then insert at i.
                (want.parent as? ViewGroup)?.let { p -> if (p !== this) p.removeView(want) }
                if (indexOfChild(want) != -1) removeView(want)
                addView(want, i)
            }
            i++
        }
        // Remove surplus trailing children (larger previous suggestion set, or
        // leftover views from a prior imperative mode). Detach only — pooled
        // views remain in suggestionViews/dividerViews for reuse.
        while (childCount > desired.size) {
            removeViewAt(childCount - 1)
        }
    }

    /**
     * Set whether to show debug scores
     */
    fun setShowDebugScores(show: Boolean) {
        showDebugScores = show
    }

    /** Task B Tier 2: toggle per-suggestion origin markers (opt-in pref). */
    fun setShowOriginMarkers(show: Boolean) {
        showOriginMarkers = show
    }

    /** Map a visible bar slot index to the underlying word list index, or null for spliced emoji chips. */
    private fun mappedIndex(index: Int): Int? {
        if (emojiInsertCount <= 0 || emojiInsertStart < 0) return index
        return when {
            index < emojiInsertStart -> index
            index < emojiInsertStart + emojiInsertCount -> null
            else -> index - emojiInsertCount
        }
    }

    /** Provenance meta for suggestion slot [index], or null when none was supplied. */
    fun metaAt(index: Int): SuggestionMeta? {
        val mapped = mappedIndex(index) ?: return null
        return currentMetas.getOrNull(mapped)
    }

    /**
     * Provenance meta for a displayed suggestion word (first match). Used by the
     * commit path to route taps by origin (e.g. a NEXT_WORD candidate appended
     * after swipe alternates must APPEND, not replace the auto-inserted word).
     */
    fun getMetaForSuggestion(word: String): SuggestionMeta? {
        val index = currentSuggestions.indexOf(word)
        return if (index >= 0) metaAt(index) else null
    }

    /**
     * Fixed marker palette per origin (readable on light and dark key themes). The palette
     * lives in the pure [OriginMarkerPalette] so its one-hue-per-origin coverage is unit-tested.
     * The colour is never the only signal: [bindSuggestionView] gives a marked entry a content
     * description naming the origin ([SuggestionOriginA11y]).
     */
    private fun originMarkerColor(origin: SuggestionOrigin): Int = OriginMarkerPalette.argb(origin)

    /** Task B: register the long-press provenance inspection listener. */
    fun setOnSuggestionInspectedListener(listener: OnSuggestionInspectedListener?) {
        inspectListener = listener
    }

    /**
     * Task B Tier 1: display the provenance sheet as a popup anchored above the
     * bar (an IME cannot casually launch dialogs; a PopupWindow inside the IME
     * window is the same mechanism key previews use). Tapping the sheet or
     * outside it dismisses it.
     */
    fun showProvenancePopup(text: String) {
        dismissProvenancePopup()

        val content = TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            // Audit H-4: the provenance sheet is an ELEVATED surface — it renders the
            // Theme-Creator's "Keyboard Surface" colour and suggestion text colour
            // (XML themes default both to the old key/label colours).
            setTextColor(theme?.suggestionTextColor?.takeIf { it != 0 } ?: Color.WHITE)
            val pad = dpToPx(context, 14)
            setPadding(pad, pad, pad, pad)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dpToPx(context, 10).toFloat()
                val bg = theme?.colorKeyboardSurface?.takeIf { it != 0 } ?: Color.DKGRAY
                setColor(
                    Color.argb(242, Color.red(bg), Color.green(bg), Color.blue(bg))
                )
                setStroke(dpToPx(context, 1), theme?.subLabelColor?.takeIf { it != 0 } ?: Color.GRAY)
            }
        }
        val scroller = android.widget.ScrollView(context).apply { addView(content) }

        val popupWidth = (width * 0.92f).toInt().coerceAtLeast(dpToPx(context, 220))
        val popup = android.widget.PopupWindow(scroller, popupWidth, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            isOutsideTouchable = true
            isFocusable = false // never steal focus from the edited field
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        }
        content.setOnClickListener { popup.dismiss() }
        popup.setOnDismissListener { if (provenancePopup === popup) provenancePopup = null }

        // Measure so the sheet opens fully ABOVE the bar.
        scroller.measure(
            View.MeasureSpec.makeMeasureSpec(popupWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        provenancePopup = popup
        try {
            popup.showAsDropDown(this, (width - popupWidth) / 2, -height - scroller.measuredHeight)
        } catch (e: Exception) {
            // Window token gone mid-teardown — drop silently
            provenancePopup = null
        }
    }

    /** Dismiss any open provenance sheet (bar content changed / view detached). */
    fun dismissProvenancePopup() {
        provenancePopup?.dismiss()
        provenancePopup = null
    }

    /**
     * Current bar-content generation (M6). Snapshot before submitting async
     * work that will post bar content; compare on the main thread before
     * applying — a mismatch means the bar changed in between and the queued
     * post is stale.
     */
    fun contentGeneration(): Int = contentGeneration

    override fun onDetachedFromWindow() {
        dismissProvenancePopup()
        super.onDetachedFromWindow()
    }

    // ARC-084 (2026-08-29): setAlwaysVisible was here. Its ONLY caller was
    // KeyboardDimensionsHelper.checkCGRPredictions, deleted with the rest of the dead CGR
    // chain, and it only ever passed `true` — which [alwaysVisible] already defaults to.
    // Removing the setter is therefore behaviour-identical; the field stays because both
    // visibility branches below read it.

    /**
     * Set the opacity of the suggestion bar
     * @param opacity Opacity value from 0 to 100
     */
    fun setOpacity(opacity: Int) {
        this.opacity = max(0, min(100, opacity))
        updateBackgroundOpacity()
    }

    /**
     * Update the background color with the current opacity
     */
    private fun updateBackgroundOpacity() {
        // Calculate alpha value from opacity percentage (0-100 -> 0-255)
        val alpha = (opacity * 255) / 100

        // Use theme colors with user-defined opacity (audit H-4: the Theme-Creator's
        // "Suggestion Background"; XML themes default it to the old key colour).
        if (theme?.suggestionBackgroundColor != 0) {
            val bgColor = theme?.suggestionBackgroundColor ?: Color.DKGRAY
            setBackgroundColor(
                Color.argb(
                    alpha,
                    Color.red(bgColor),
                    Color.green(bgColor),
                    Color.blue(bgColor)
                )
            )
        } else {
            // Fallback colors if theme is not properly initialized
            setBackgroundColor(Color.argb(alpha, 50, 50, 50)) // Dark grey background
        }
    }

    /**
     * Update the displayed suggestions
     */
    fun setSuggestions(suggestions: List<String>?) {
        setSuggestionsWithScores(suggestions, null)
    }

    /**
     * Update the displayed suggestions with scores (and optional provenance
     * metas parallel to the suggestion list — Task B transparency).
     *
     * @param highlightIndex the entry drawn as the highlighted "commit" item, or null for none.
     *   Defaults to 0 (first entry). An index outside the list highlights nothing.
     * @param typedWord the typed word these entries were computed for (tap typing), or null.
     *   Drawing only: a keyboard look's bar puts it left of the centre ([LookBarArrangement]).
     */
    @JvmOverloads
    fun setSuggestionsWithScores(
        suggestions: List<String>?,
        scores: List<Int>?,
        metas: List<SuggestionMeta>? = null,
        highlightIndex: Int? = 0,
        typedWord: String? = null,
    ) {
        // Skip suggestion updates in password mode, unless swipe on password is enabled (#39)
        if (isPasswordMode && !allowSwipeInPasswordMode) {
            return
        }

        // Voice input owns the bar while it listens (showVoiceStatus); predictions wait.
        if (isInVoiceMode) return

        // v1.2.6: Don't overwrite temporary messages (e.g., "Added to dictionary")
        if (isShowingTemporaryMessage) {
            Log.d(TAG, "setSuggestionsWithScores: skipped - temporary message is showing")
            return
        }

        // Keep the SwiftKey-style clipboard paste pill visible until real predictions arrive
        // (cursor sync on keyboard open often posts an empty list right after onStartInputView).
        if (isShowingClipboardSuggestion) {
            if (suggestions.isNullOrEmpty()) return
            isShowingClipboardSuggestion = false
        }

        val inserted = if (
            suggestions != null &&
            emojiSuggestionsEnabled &&
            suggestions.isNotEmpty() &&
            suggestions.none { Suggestion.parse(it) is Suggestion.Emoji }
        ) {
            val emojis = EmojiSuggestionProvider.suggestForSlate(typedWord, suggestions)
            EmojiSuggestionProvider.insertAtColumn(suggestions, emojis, highlightIndex)
        } else if (suggestions != null) {
            EmojiSuggestionProvider.InsertedSlate(suggestions, insertIndex = -1, insertedCount = 0, highlightIndex = highlightIndex)
        } else {
            null
        }
        val effectiveSuggestions: List<String>? = inserted?.suggestions
        val effectiveHighlightIndex: Int? = inserted?.highlightIndex ?: highlightIndex

        // Skip re-render if content is identical — prevents visual flicker when
        // SuggestionHandler and InputCoordinator both post the same predictions.
        // Metas participate so a provenance change (e.g. swipe alternates gaining
        // appended next-word candidates) still re-renders.
        if (!barShowsNonSuggestionContent &&
            effectiveSuggestions != null && effectiveSuggestions == currentSuggestions.toList() &&
            (metas ?: emptyList()) == currentMetas.toList() &&
            effectiveHighlightIndex == currentHighlightIndex &&
            typedWord == currentTypedWord
        ) {
            return
        }

        // Any content change invalidates an open provenance sheet.
        dismissProvenancePopup()

        // M6 (review 2026-08-06): every applied content change bumps the bar
        // generation so queued async posts (next-word prediction) can detect
        // that the bar moved on and abort instead of clobbering newer state.
        contentGeneration++

        currentSuggestions.clear()
        currentScores.clear()
        currentMetas.clear()
        emojiInsertStart = inserted?.insertIndex ?: -1
        emojiInsertCount = inserted?.insertedCount ?: 0
        currentHighlightIndex = effectiveHighlightIndex
        currentTypedWord = typedWord

        if (effectiveSuggestions != null) {
            currentSuggestions.addAll(effectiveSuggestions)
            if (scores != null && scores.size == suggestions?.size) {
                currentScores.addAll(scores)
            }
            if (metas != null && metas.size == suggestions?.size) {
                currentMetas.addAll(metas)
            }
        }

        // R3 (audit finding #5): Recycle TextViews instead of removeAllViews() +
        // allocating a fresh TextView (and divider) per suggestion per keystroke.
        // The view pools ([suggestionViews]/[dividerViews]) are grown on demand and
        // rebound in place; only the child-count delta is added/removed. Click
        // listeners are bound once at pool-creation with an index-stable closure
        // (pool slot i always renders suggestion i), preserving click semantics.
        // The rebind takes autofill chips off the bar: say so, or the keyboard keeps the strip
        // open for them and the bar keeps their padding.
        removeInlineAutofillChips()
        try {
            rebindSuggestionViews()
            // The rebind reconciled the children to the pooled views: a message view is gone.
            barShowsNonSuggestionContent = false
        } catch (e: Exception) {
            Log.e("SuggestionBar", "Error updating suggestion views: ${e.message}")
        }

        // New content starts at the bar's start: a scroll the user made to read the last list
        // must not carry over, or the next list opens mid-way with its top word off-screen
        // (Pixel checklist run 2026-11-09).
        scrollParentToStart()

        // Show or hide the entire bar based on suggestions (unless always visible mode)
        // NOTE: Visibility is now controlled by the parent HorizontalScrollView
        visibility = if (alwaysVisible) {
            VISIBLE // Always keep visible to prevent UI rerendering
        } else {
            if (currentSuggestions.isEmpty()) GONE else VISIBLE
        }
    }

    /**
     * Scrolls the [HorizontalScrollView] hosting this bar back to its start edge: x 0 left to
     * right, the far end right to left (measured after the next layout, when the new
     * children's width is known).
     */
    private fun scrollParentToStart() {
        val scroller = parent as? HorizontalScrollView ?: return
        if (scroller.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            scroller.post { scroller.scrollTo((width - scroller.width).coerceAtLeast(0), 0) }
        } else if (scroller.scrollX != 0) {
            scroller.scrollTo(0, 0)
        }
    }

    /**
     * Clear all suggestions (the bar stays visible while [alwaysVisible] is set).
     */
    fun clearSuggestions() {
        // L1 (review 2026-08-06): the provenance sheet must never outlive its
        // content — dismiss BEFORE the guards below (password mode and the
        // temporary-message skip both early-return, and the identical-content
        // skip inside setSuggestionsWithScores bypasses its dismiss when the
        // bar is already empty).
        dismissProvenancePopup()

        // Don't clear password mode views
        if (isPasswordMode) {
            return
        }

        // v1.2.6: Don't clear if showing temporary message (e.g., "Added to dictionary")
        if (isShowingTemporaryMessage) {
            Log.d(TAG, "clearSuggestions: skipped - temporary message is showing")
            return
        }

        // Clear any inline autofill view
        clearInlineAutofillView()

        // ALWAYS show empty suggestions instead of hiding - prevents UI disappearing
        setSuggestions(emptyList())
        Log.d(TAG, "clearSuggestions called - showing empty list instead of hiding")
    }

    /**
     * Show a temporary message in the suggestion bar, then restore previous suggestions.
     * Used for feedback that can't use Toast (Android 13+ IME toast restrictions).
     *
     * @param message The message to display
     * @param durationMs How long to show the message (default 1500ms)
     * @param clearAfter If true, clear the bar after message instead of restoring (default false)
     * @since v1.2.0
     */
    fun showTemporaryMessage(message: String, durationMs: Long = 1500L, clearAfter: Boolean = false) {
        showMessage(message, durationMs, clearAfter, undoable = null)
    }

    /**
     * Show a confirmation the user can take back (2026-09-26 — "Added “git” to dictionary"):
     * the message is tappable; the first tap re-labels it [confirmMessage] and restarts the
     * timeout, the second tap removes the message and runs [onUndo]. It disappears on its own
     * after [UndoableBarMessage.MESSAGE_DURATION_MS] (bar cleared, like `clearAfter = true`),
     * and [dismissUndoableMessage] — called by the handler on any typing — drops it without
     * undoing anything. See [UndoableBarMessage] for why two taps.
     */
    fun showUndoableMessage(message: String, confirmMessage: String, onUndo: () -> Unit) {
        showMessage(
            message, UndoableBarMessage.MESSAGE_DURATION_MS, clearAfter = true,
            undoable = UndoableBarMessage(message, confirmMessage, onUndo)
        )
    }

    /**
     * Drop a live [showUndoableMessage] confirmation without undoing (the user typed, swiped or
     * picked a suggestion — the bar belongs to that now). No-op for any other bar state,
     * including a plain [showTemporaryMessage].
     *
     * @return true when a confirmation was dismissed
     */
    fun dismissUndoableMessage(): Boolean {
        if (activeUndoable == null) return false
        mainHandler.removeCallbacks(restoreRunnable)
        restoreRunnable.run()
        return true
    }

    /**
     * The user typed or deleted: drop ANY temporary message (an undoable confirmation without
     * undoing it, or a plain [showTemporaryMessage]) and empty the bar, so the prediction update
     * that follows is not refused by [setSuggestionsWithScores]. What the bar saved is dropped, not
     * put back as the timeout does: it was computed before this edit, and stayed tappable until
     * (or, with no new prediction, after) the update (audit 2026-12-24, M-10). Change audit
     * 2026-12-18, finding 5: "No word found for that swipe" asks the user to tap the word
     * instead, and while it showed the taps got no predictions for 2 s, then the bar emptied
     * mid-word when it expired.
     *
     * @return true when a message was dismissed
     */
    fun dismissMessageOnInput(): Boolean {
        if (!isShowingTemporaryMessage) return false
        dismissTemporaryMessage()
        clearSavedSuggestions()
        setSuggestionsWithScores(emptyList(), emptyList())
        return true
    }

    /**
     * Drop ANY temporary message — a plain [showTemporaryMessage] or an undoable confirmation,
     * without undoing it — because new content replaces it now (a swipe's slate). Unlike the
     * timeout, nothing saved is restored: the caller sets the bar next. Without this a swipe
     * during a 3-s "already in dictionary" message was refused by [setSuggestionsWithScores]
     * and its alternates never showed (review 2026-11-14 M10).
     *
     * @return true when a message was showing
     */
    fun dismissTemporaryMessage(): Boolean {
        if (!isShowingTemporaryMessage) return false
        mainHandler.removeCallbacks(restoreRunnable)
        activeUndoable?.finish()
        activeUndoable = null
        isShowingTemporaryMessage = false
        notifyOverlay()
        return true
    }

    /** A tap on the undoable message's view: arm, or undo. */
    private fun onUndoableMessageTapped(view: TextView) {
        val undoable = activeUndoable ?: return
        when (val result = undoable.onTap()) {
            is UndoableBarMessage.TapResult.Confirm -> {
                view.text = result.text
                mainHandler.removeCallbacks(restoreRunnable)
                mainHandler.postDelayed(restoreRunnable, result.durationMs)
            }
            UndoableBarMessage.TapResult.Undo -> {
                // Tear the message down FIRST: the undo typically shows its own feedback message,
                // which must not be mistaken for (or swallowed by) this one.
                mainHandler.removeCallbacks(restoreRunnable)
                activeUndoable = null
                isShowingTemporaryMessage = false
                notifyOverlay()
                setSuggestionsWithScores(emptyList(), emptyList())
                undoable.undo()
            }
            UndoableBarMessage.TapResult.Ignored -> Unit
        }
    }

    private fun showMessage(
        message: String,
        durationMs: Long,
        clearAfter: Boolean,
        undoable: UndoableBarMessage?,
    ) {
        if (isPasswordMode) return  // Don't interrupt password mode
        // A message replaces the voice indicator (the controller shows one only once it stopped).
        if (isInVoiceMode) {
            isInVoiceMode = false
            clearVoiceRowState()
            onVoiceModeChanged?.invoke(false)
        }
        chipsWaitingForVoice = null

        // A newer message replaces a live undoable confirmation — its undo is no longer offered.
        activeUndoable?.finish()
        activeUndoable = undoable

        // L1: temporary messages replace the bar content the sheet described.
        dismissProvenancePopup()

        // M6: this is an applied content change — stale async posts must abort.
        contentGeneration++

        // Cancel any pending restore
        mainHandler.removeCallbacks(restoreRunnable)

        // Save current suggestions if not already showing a temp message (and not clearing after)
        if (!isShowingTemporaryMessage && !clearAfter) {
            savedSuggestions = currentSuggestions.toList()
            savedScores = currentScores.toList()
            savedMetas = currentMetas.toList()
            savedHighlightIndex = currentHighlightIndex
            savedTypedWord = currentTypedWord
        } else if (clearAfter) {
            // Clear saved suggestions so nothing gets restored
            clearSavedSuggestions()
        }
        isShowingTemporaryMessage = true
        isShowingClipboardSuggestion = false
        notifyOverlay()
        // It replaces autofill chips for good: say so, or the strip opened for them stays open.
        clearInlineAutofillView()
        // The message replaces an emoji-search status; clearEmojiSearchStatus must not wipe it.
        isInEmojiSearchMode = false
        barShowsNonSuggestionContent = true

        // Clear and show single message
        removeAllViews()
        suggestionViews.clear()
        dividerViews.clear()
        spacerViews.clear()
        slotMode = false
        currentSuggestions.clear()
        currentScores.clear()
        currentMetas.clear()

        val messageView = TextView(context).apply {
            // The bar's 8 dp vertical padding leaves 24 dp: room for ONE line. A message takes the
            // bar's full height (negative margins; clipToPadding is off) so two lines fit.
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                topMargin = -this@SuggestionBar.paddingTop
                bottomMargin = -this@SuggestionBar.paddingBottom
            }
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, MESSAGE_TEXT_SP.toFloat())
            // The bar's accent role, checked against the bar background (SuggestionBarPalette);
            // the raw activated label colour was unreadable on several XML themes' bars.
            setTextColor(theme?.suggestionHighConfidenceColor?.takeIf { it != 0 } ?: Color.CYAN)
            typeface = Typeface.DEFAULT_BOLD
            // The bar is measured at the viewport's width for a message (onMeasure): wrap to two
            // lines and shrink before cutting anything off.
            setPadding(dpToPx(context, 8), 0, dpToPx(context, 8), 0)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                this, MESSAGE_MIN_TEXT_SP, MESSAGE_TEXT_SP, 1, TypedValue.COMPLEX_UNIT_SP
            )
            text = message
        }
        if (undoable != null) {
            messageView.isClickable = true
            messageView.setOnClickListener { onUndoableMessageTapped(messageView) }
        }
        addView(messageView)

        // Verbose builds only: a bar message can quote the user's word (`Added "<word>"`), and
        // release logcat must carry no typed content (final pre-tag audit 2026-11-28).
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "showTemporaryMessage: '$message' for ${durationMs}ms, clearAfter=$clearAfter, undoable=${undoable != null}")

        // Schedule restore
        mainHandler.postDelayed(restoreRunnable, durationMs)
    }

    /**
     * Forget everything a message saved ([showMessage]), so the bar is empty when it ends.
     *
     * @since v1.2.2
     */
    fun clearSavedSuggestions() {
        savedSuggestions = emptyList()
        savedScores = emptyList()
        savedMetas = emptyList()
        savedHighlightIndex = 0
        savedTypedWord = null
    }

    // ==================== Voice input (docs/specs/voice-input.md) ====================

    /** True while [showVoiceStatus] owns the bar; suggestion updates are ignored meanwhile. */
    private var isInVoiceMode = false
    private var onVoiceModeChanged: ((Boolean) -> Unit)? = null

    // Reusable voice status row views (kept alive across partial updates so ✓ and ✕ taps are never lost mid-press).
    private var voiceRowTranslateIcon: ImageView? = null
    private var voiceRowLangButton: TextView? = null
    private var voiceRowVisualizer: tribixbite.cleverkeys.stt.AudioLevelVisualizerView? = null
    private var voiceRowTimer: TextView? = null
    private var voiceRowText: TextView? = null
    private var voiceRowStop: TextView? = null
    private var voiceRowCancel: TextView? = null
    private var voiceStopCallback: (() -> Unit)? = null
    private var voiceCancelCallback: (() -> Unit)? = null
    private var voiceSwitchTargetCallback: ((String) -> Unit)? = null
    private var voiceLangPopup: android.widget.PopupWindow? = null
    private var voiceTranslateTargetCode: String? = null
    private var voiceTimerStartMs = 0L
    private var voiceTimerRunning = false
    private val voiceTimerTick = object : Runnable {
        override fun run() {
            if (!isInVoiceMode || !voiceTimerRunning) return
            val elapsedSec = ((android.os.SystemClock.uptimeMillis() - voiceTimerStartMs) / 1000L).coerceAtLeast(0L)
            voiceRowTimer?.text = formatVoiceElapsed(elapsedSec)
            mainHandler.postDelayed(this, 250L)
        }
    }

    private fun formatVoiceElapsed(totalSeconds: Long): String {
        val mins = totalSeconds / 60L
        val secs = totalSeconds % 60L
        return String.format(java.util.Locale.US, "%d:%02d", mins, secs)
    }

    private fun startVoiceTimerIfNeeded() {
        if (voiceTimerRunning) return
        voiceTimerRunning = true
        voiceTimerStartMs = android.os.SystemClock.uptimeMillis()
        voiceRowTimer?.text = "0:00"
        mainHandler.removeCallbacks(voiceTimerTick)
        mainHandler.postDelayed(voiceTimerTick, 250L)
    }

    private fun stopVoiceTimer() {
        voiceTimerRunning = false
        mainHandler.removeCallbacks(voiceTimerTick)
    }

    private fun dismissVoiceLangPopup() {
        try {
            voiceLangPopup?.dismiss()
        } catch (_: Exception) {
        }
        voiceLangPopup = null
    }

    private fun clearVoiceRowState() {
        stopVoiceTimer()
        dismissVoiceLangPopup()
        voiceRowTranslateIcon = null
        voiceRowLangButton = null
        voiceRowVisualizer = null
        voiceRowTimer = null
        voiceRowText = null
        voiceRowStop = null
        voiceRowCancel = null
        voiceStopCallback = null
        voiceCancelCallback = null
        voiceSwitchTargetCallback = null
        voiceTranslateTargetCode = null
    }

    private fun showVoiceTranslateLanguagePopup(anchor: View) {
        dismissVoiceLangPopup()
        val accent = theme?.suggestionHighConfidenceColor?.takeIf { it != 0 } ?: Color.CYAN
        val bg = theme?.suggestionBackgroundColor?.takeIf { it != 0 } ?: 0xFF222222.toInt()
        val textPrimary = theme?.suggestionTextColor?.takeIf { it != 0 } ?: Color.WHITE

        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padV = dpToPx(context, 4)
            setPadding(0, padV, 0, padV)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(bg)
                cornerRadius = dpToPx(context, 10).toFloat()
                setStroke(dpToPx(context, 1), Color.argb(60, 255, 255, 255))
            }
        }
        val current = voiceTranslateTargetCode
        val popup = android.widget.PopupWindow(
            android.widget.ScrollView(context).apply {
                addView(list)
                isVerticalScrollBarEnabled = true
            },
            dpToPx(context, 190),
            dpToPx(context, 240),
            true,
        ).apply {
            isOutsideTouchable = true
            elevation = dpToPx(context, 8).toFloat()
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        }

        for ((code, label) in tribixbite.cleverkeys.stt.gemini.GeminiVoiceConfig.TRANSLATE_TARGET_OPTIONS) {
            val isSelected = code.equals(current, ignoreCase = true)
            val row = TextView(context).apply {
                text = if (isSelected) "✓  $label" else label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(if (isSelected) accent else textPrimary)
                setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                setPadding(dpToPx(context, 14), dpToPx(context, 10), dpToPx(context, 14), dpToPx(context, 10))
                setOnClickListener {
                    dismissVoiceLangPopup()
                    voiceSwitchTargetCallback?.invoke(code)
                }
            }
            list.addView(row)
        }
        voiceLangPopup = popup
        popup.showAsDropDown(anchor, 0, dpToPx(context, 4))
    }

    /** Notified when the voice status bar starts (true) or clears (false). */
    fun setOnVoiceModeChangedListener(listener: ((Boolean) -> Unit)?) {
        onVoiceModeChanged = listener
    }

    /**
     * The voice-input indicator: `[ (translate) (LANG ▾) ▂▅▇▅▂  0:04  <live words>  ✓  ✕ ]`.
     *
     * Views are built once per voice session and updated in place so incoming partial transcripts
     * never destroy the ✓ (stop & save), ✕ (cancel), or language picker buttons mid-tap.
     */
    fun showVoiceStatus(
        status: String,
        pending: String,
        stopDescription: String,
        cancelDescription: String,
        onStop: () -> Unit,
        onCancel: () -> Unit,
        translateTargetCode: String? = null,
        onSwitchTranslateTarget: ((String) -> Unit)? = null,
    ) {
        mainHandler.removeCallbacks(restoreRunnable)
        isShowingTemporaryMessage = false
        activeUndoable?.finish()
        activeUndoable = null
        dismissProvenancePopup()
        contentGeneration++
        voiceStopCallback = onStop
        voiceCancelCallback = onCancel
        voiceTranslateTargetCode = translateTargetCode
        voiceSwitchTargetCallback = onSwitchTranslateTarget

        val enteredVoiceMode = !isInVoiceMode
        isInVoiceMode = true
        isShowingClipboardSuggestion = false
        if (enteredVoiceMode) onVoiceModeChanged?.invoke(true)
        notifyOverlay()
        clearInlineAutofillView() // as in showMessage
        barShowsNonSuggestionContent = true
        visibility = VISIBLE

        val accent = theme?.suggestionHighConfidenceColor?.takeIf { it != 0 } ?: Color.CYAN
        val secondary = theme?.suggestionSecondaryTextColor?.takeIf { it != 0 } ?: Color.LTGRAY

        if (voiceRowVisualizer == null || voiceRowStop == null || childCount == 0) {
            removeAllViews()
            suggestionViews.clear()
            dividerViews.clear()
            spacerViews.clear()
            slotMode = false
            currentSuggestions.clear()
            currentScores.clear()
            currentMetas.clear()

            val translateIcon = ImageView(context).apply {
                layoutParams = LayoutParams(dpToPx(context, 24), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    marginStart = dpToPx(context, 8)
                }
                setImageResource(R.drawable.ic_voice_translate)
                setColorFilter(accent)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                visibility = GONE
            }
            val langBtn = TextView(context).apply {
                layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dpToPx(context, 28)).apply {
                    marginStart = dpToPx(context, 4)
                    gravity = Gravity.CENTER_VERTICAL
                }
                gravity = Gravity.CENTER
                setPadding(dpToPx(context, 8), 0, dpToPx(context, 6), 0)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(null, Typeface.BOLD)
                setTextColor(accent)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.argb(40, Color.red(accent), Color.green(accent), Color.blue(accent)))
                    cornerRadius = dpToPx(context, 14).toFloat()
                    setStroke(dpToPx(context, 1), Color.argb(120, Color.red(accent), Color.green(accent), Color.blue(accent)))
                }
                isClickable = true
                isFocusable = true
                visibility = GONE
                setOnClickListener { showVoiceTranslateLanguagePopup(it) }
            }
            val viz = tribixbite.cleverkeys.stt.AudioLevelVisualizerView(context).apply {
                layoutParams = LayoutParams(dpToPx(context, 52), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    marginStart = dpToPx(context, 6)
                }
                setBarColor(accent)
                contentDescription = stopDescription
                isClickable = true
                setOnClickListener { voiceStopCallback?.invoke() }
            }
            val timer = TextView(context).apply {
                layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(dpToPx(context, 4), 0, dpToPx(context, 4), 0)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.MONOSPACE
                setTextColor(accent)
                minWidth = dpToPx(context, 36)
                text = "0:00"
                contentDescription = stopDescription
                isClickable = true
                setOnClickListener { voiceStopCallback?.invoke() }
            }
            val textLabel = TextView(context).apply {
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(dpToPx(context, 4), 0, dpToPx(context, 4), 0)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.START // keep the newest words visible
                setTextColor(secondary)
                contentDescription = stopDescription
                isClickable = true
                setOnClickListener { voiceStopCallback?.invoke() }
            }
            val stop = TextView(context).apply {
                layoutParams = LayoutParams(dpToPx(context, 44), ViewGroup.LayoutParams.MATCH_PARENT)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                setTypeface(null, Typeface.BOLD)
                setTextColor(accent)
                text = "\u2713"
                contentDescription = stopDescription
                isClickable = true
                isFocusable = true
                setOnClickListener { voiceStopCallback?.invoke() }
            }
            val cancel = TextView(context).apply {
                layoutParams = LayoutParams(dpToPx(context, 44), ViewGroup.LayoutParams.MATCH_PARENT)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTextColor(secondary)
                text = "\u2715"
                contentDescription = cancelDescription
                isClickable = true
                isFocusable = true
                setOnClickListener { voiceCancelCallback?.invoke() }
            }
            addView(translateIcon)
            addView(langBtn)
            addView(viz)
            addView(timer)
            addView(textLabel)
            addView(stop)
            addView(cancel)

            voiceRowTranslateIcon = translateIcon
            voiceRowLangButton = langBtn
            voiceRowVisualizer = viz
            voiceRowTimer = timer
            voiceRowText = textLabel
            voiceRowStop = stop
            voiceRowCancel = cancel
        }

        val isTranslate = !translateTargetCode.isNullOrBlank()
        voiceRowTranslateIcon?.visibility = if (isTranslate) VISIBLE else GONE
        voiceRowLangButton?.apply {
            visibility = if (isTranslate && onSwitchTranslateTarget != null) VISIBLE else GONE
            if (isTranslate) {
                text = "${translateTargetCode!!.uppercase(java.util.Locale.US)} ▾"
            }
        }

        val isLoading = status.isNotEmpty()
        if (isLoading) {
            voiceRowVisualizer?.setIdle()
            stopVoiceTimer()
            voiceRowTimer?.text = "0:00"
            voiceRowText?.apply {
                setTextColor(accent)
                text = status
            }
            voiceRowStop?.apply {
                isEnabled = false
                alpha = 0.35f
            }
        } else {
            startVoiceTimerIfNeeded()
            voiceRowStop?.apply {
                isEnabled = true
                alpha = 1f
            }
            voiceRowText?.apply {
                setTextColor(secondary)
                text = pending
            }
        }
    }

    /** Push a normalized mic amplitude `[0f, 1f]` to the active voice visualizer. */
    fun updateVoiceAudioLevel(level: Float) {
        if (!isInVoiceMode) return
        voiceRowVisualizer?.setLevel(level)
    }

    /** Immediate visual feedback when Stop & Save (✓) is tapped while flushing final text. */
    fun showVoiceSaving(savingLabel: String) {
        if (!isInVoiceMode) return
        stopVoiceTimer()
        dismissVoiceLangPopup()
        voiceRowVisualizer?.setIdle()
        voiceRowStop?.apply {
            isEnabled = false
            alpha = 0.35f
        }
        voiceRowText?.apply {
            setTextColor(theme?.suggestionHighConfidenceColor?.takeIf { it != 0 } ?: Color.CYAN)
            text = savingLabel
        }
    }

    /** Leave voice mode and return the bar to normal (empty until the next prediction). */
    fun clearVoiceStatus() {
        if (!isInVoiceMode) return
        isInVoiceMode = false
        clearVoiceRowState()
        onVoiceModeChanged?.invoke(false)
        chipsWaitingForVoice?.let { chips ->
            chipsWaitingForVoice = null
            setInlineAutofillView(chips)
            return
        }
        notifyOverlay()
        removeAllViews()
        barShowsNonSuggestionContent = false
        suggestionViews.clear()
        dividerViews.clear()
        spacerViews.clear()
        slotMode = false
        currentSuggestions.clear()
        currentScores.clear()
        currentMetas.clear()
        visibility = if (alwaysVisible) VISIBLE else GONE
    }

    /** True while the voice indicator owns the bar. */
    fun isInVoiceMode(): Boolean = isInVoiceMode

    // ==================== Emoji Search Mode (#41) ====================

    /**
     * #41: Show emoji search status in the suggestion bar.
     * This is a dedicated mode that takes over the suggestion bar display.
     *
     * @param message The message to display (e.g., "Type to search emoji..." or "Search: \"banana\"")
     */
    fun showEmojiSearchStatus(message: String) {
        if (isPasswordMode) return

        // Cancel any pending temporary message restore
        mainHandler.removeCallbacks(restoreRunnable)
        isShowingTemporaryMessage = false
        activeUndoable?.finish()
        activeUndoable = null

        notifyOverlay()
        clearInlineAutofillView() // as in showMessage

        // Enter emoji search display mode
        isInEmojiSearchMode = true
        isShowingClipboardSuggestion = false
        barShowsNonSuggestionContent = true

        // Clear and show single status message
        removeAllViews()
        suggestionViews.clear()
        dividerViews.clear()
        spacerViews.clear()
        slotMode = false
        currentSuggestions.clear()
        currentScores.clear()
        currentMetas.clear()

        val statusView = TextView(context).apply {
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(theme?.suggestionSecondaryTextColor?.takeIf { it != 0 } ?: Color.LTGRAY)
            typeface = Typeface.DEFAULT_BOLD
            text = message
        }
        addView(statusView)

        // Verbose builds only: the status quotes the emoji search the user typed.
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "showEmojiSearchStatus: '$message'")
    }

    /**
     * #41: Exit emoji search mode and clear the display.
     * Restores normal suggestion bar behavior.
     */
    fun clearEmojiSearchStatus() {
        if (!isInEmojiSearchMode) return

        isInEmojiSearchMode = false

        // Clear the display
        removeAllViews()
        barShowsNonSuggestionContent = false
        suggestionViews.clear()
        dividerViews.clear()
        spacerViews.clear()
        slotMode = false
        currentSuggestions.clear()
        currentScores.clear()
        currentMetas.clear()

        // Show empty suggestions (maintains bar visibility if alwaysVisible)
        visibility = if (alwaysVisible) VISIBLE else GONE

        Log.d(TAG, "clearEmojiSearchStatus: exited emoji search mode")
    }

    /**
     * #41: Check if currently in emoji search mode.
     */
    fun isInEmojiSearchMode(): Boolean = isInEmojiSearchMode

    // ==================== SwiftKey-style Clipboard Paste Pill ====================
    private var isShowingClipboardSuggestion = false

    /** True while the clipboard paste pill is displayed on the suggestion bar. */
    fun isShowingClipboardSuggestion(): Boolean = isShowingClipboardSuggestion

    /**
     * Display a compact, SwiftKey-style rounded paste pill in the suggestion bar for recently
     * copied text. Clears automatically when real predictions start, voice/emoji/autofill mode
     * opens, or the user pastes or dismisses it.
     */
    fun showClipboardSuggestion(
        preview: String,
        onPaste: () -> Unit,
        onDismiss: () -> Unit,
    ) {
        if (isPasswordMode || isInVoiceMode || isShowingTemporaryMessage || isInEmojiSearchMode || isInInlineAutofillMode()) {
            return
        }
        dismissProvenancePopup()
        contentGeneration++
        isShowingClipboardSuggestion = true
        barShowsNonSuggestionContent = true

        removeAllViews()
        currentSuggestions.clear()
        currentScores.clear()
        currentMetas.clear()
        emojiInsertStart = -1
        emojiInsertCount = 0

        val textColor = theme?.suggestionTextColor?.takeIf { it != 0 } ?: Color.WHITE
        val secondaryColor = theme?.suggestionSecondaryTextColor?.takeIf { it != 0 } ?: Color.LTGRAY
        val accentColor = theme?.suggestionHighConfidenceColor?.takeIf { it != 0 } ?: Color.CYAN
        val pillBgColor = Color.argb(30, Color.red(textColor), Color.green(textColor), Color.blue(textColor))
        val pillStrokeColor = Color.argb(70, Color.red(textColor), Color.green(textColor), Color.blue(textColor))

        val pillShape = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(context, 18).toFloat()
            setColor(pillBgColor)
            setStroke(max(1, dpToPx(context, 1)), pillStrokeColor)
        }
        val rippleColor = theme?.rippleColor?.takeIf { it != 0 }
            ?: Color.argb(60, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        val pillBackground = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(rippleColor),
            pillShape,
            pillShape,
        )

        val pill = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBackground
            setPadding(dpToPx(context, 12), 0, dpToPx(context, 4), 0)
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.clipboard_chip_paste_desc) + ": " + preview
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ).apply {
                setMargins(dpToPx(context, 6), dpToPx(context, 2), dpToPx(context, 6), dpToPx(context, 2))
            }
            setOnClickListener {
                performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                onPaste()
            }
        }

        val iconView = ImageView(context).apply {
            setImageResource(R.drawable.ic_clipboard_paste)
            setColorFilter(accentColor)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = null
            layoutParams = LayoutParams(dpToPx(context, 16), dpToPx(context, 16)).apply {
                marginEnd = dpToPx(context, 7)
            }
        }
        pill.addView(iconView)

        val labelView = TextView(context).apply {
            text = preview
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = dpToPx(context, 220)
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        pill.addView(labelView)

        val dismissView = ImageView(context).apply {
            setImageResource(R.drawable.ic_clipboard_cancel)
            setColorFilter(secondaryColor)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dpToPx(context, 7), dpToPx(context, 7), dpToPx(context, 7), dpToPx(context, 7))
            contentDescription = context.getString(R.string.clipboard_chip_dismiss_desc)
            isClickable = true
            isFocusable = true
            layoutParams = LayoutParams(dpToPx(context, 30), dpToPx(context, 30)).apply {
                marginStart = dpToPx(context, 2)
            }
            setOnClickListener {
                performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                onDismiss()
            }
        }
        pill.addView(dismissView)

        val holder = FrameLayout(context).apply {
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            addView(
                pill,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER,
                ),
            )
        }
        addView(holder)
        scrollParentToStart()
        visibility = VISIBLE
    }

    /** Dismiss the clipboard paste pill and restore the empty suggestion bar cleanly. */
    fun clearClipboardSuggestion() {
        if (!isShowingClipboardSuggestion) return
        isShowingClipboardSuggestion = false
        removeAllViews()
        barShowsNonSuggestionContent = false
        suggestionViews.clear()
        dividerViews.clear()
        spacerViews.clear()
        slotMode = false
        currentSuggestions.clear()
        currentScores.clear()
        currentMetas.clear()
        emojiInsertStart = -1
        emojiInsertCount = 0
        visibility = if (alwaysVisible) VISIBLE else GONE
    }

    // ==================== Inline Autofill Support ====================
    // Track the inline autofill view to properly manage its lifecycle

    private var inlineAutofillView: View? = null
    private var isInlineAutofillMode = false

    /**
     * Chips that arrived while the voice indicator owned the bar; [clearVoiceStatus] shows them.
     * Dictating into a login field changes it, and the password manager answers with new chips:
     * they must not cover the only control that stops the microphone.
     */
    private var chipsWaitingForVoice: View? = null

    /**
     * Told when autofill chips appear on the bar (true) or leave it (false). With predictions and
     * swipe typing off the strip has no height of its own, so the keyboard gives it one while
     * chips show ([KeyboardReceiver.setInlineChipsShowing]).
     */
    var onInlineAutofillVisibilityChanged: ((Boolean) -> Unit)? = null

    /** Whether autofill chips are on the bar. */
    fun isInInlineAutofillMode(): Boolean = isInlineAutofillMode

    /**
     * Set an inline autofill view to display password manager suggestions.
     * This replaces the normal suggestions with the autofill content, and ends a message or a
     * password-field notice for good: left pending, its timeout would take the chips off the bar.
     * The voice indicator is not replaced ([chipsWaitingForVoice]).
     *
     * @param view The inline autofill view from InlineAutofillUtils
     */
    fun setInlineAutofillView(view: View?) {
        if (view == null) {
            chipsWaitingForVoice = null
            clearInlineAutofillView()
            return
        }
        if (isInVoiceMode) {
            chipsWaitingForVoice = view
            return
        }

        mainHandler.removeCallbacks(restoreRunnable)
        activeUndoable?.finish()
        activeUndoable = null
        isShowingTemporaryMessage = false
        clearSavedSuggestions()
        endPasswordNotice()
        isInEmojiSearchMode = false // as in showMessage

        // #48: Allow autofill in password mode — password managers NEED to show
        // inline suggestions on password fields. Previous code blocked this silently,
        // causing Safe, Bitwarden, etc. to fail on login forms.
        // isPasswordMode only hides typed characters; autofill chips are separate.

        // Clear existing suggestions and views. Autofill chips are deliberately NOT flagged as
        // [barShowsNonSuggestionContent]: an empty prediction post must not wipe them.
        removeAllViews()
        barShowsNonSuggestionContent = false
        suggestionViews.clear()
        dividerViews.clear()
        spacerViews.clear()
        slotMode = false
        currentSuggestions.clear()
        currentScores.clear()
        currentMetas.clear()

        // #109: Remove padding so autofill chips get the full bar height.
        // Normal text suggestions use 8dp padding for spacing, but autofill chips
        // are rendered by the password manager at the spec height (40dp) and need
        // the full container height to avoid being clipped/cut off.
        setPadding(0, 0, 0, 0)

        // Add the inline autofill view
        inlineAutofillView = view
        isInlineAutofillMode = true
        isShowingClipboardSuggestion = false
        // Chips first, so a strip open for the message does not close and open again under them.
        onInlineAutofillVisibilityChanged?.invoke(true)
        notifyOverlay()

        addView(view, LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // #109: Ensure bar is visible — password mode or empty suggestions could have
        // set visibility to GONE before autofill arrived
        visibility = VISIBLE

        Log.d(TAG, "setInlineAutofillView: Displaying inline autofill suggestions (padding removed for full height)")
    }

    /**
     * Clear the inline autofill view and return to what the bar shows without it: suggestions, or
     * in a password field the password text and its eye toggle, which the chips replaced.
     */
    private fun clearInlineAutofillView() {
        if (!isInlineAutofillMode) return
        removeInlineAutofillChips()
        if (isPasswordMode) restorePasswordModeViews()
        Log.d(TAG, "clearInlineAutofillView: Cleared inline autofill view (password=$isPasswordMode)")
    }

    /** Takes the chips off the bar for whatever comes next, with the padding that needs. */
    private fun removeInlineAutofillChips() {
        if (!isInlineAutofillMode) return
        removeView(inlineAutofillView)
        endInlineAutofillMode()
        if (!isPasswordMode) {
            // #109: Restore normal padding after autofill is cleared
            val padding = dpToPx(context, 8)
            setPadding(padding, padding, padding, padding)
        }
    }

    /** The chips left the bar, whoever removed their view. */
    private fun endInlineAutofillMode() {
        if (!isInlineAutofillMode) return
        inlineAutofillView = null
        isInlineAutofillMode = false
        onInlineAutofillVisibilityChanged?.invoke(false)
    }

    /** Puts the password UI back on the bar after autofill chips replaced it; padding stays 0 (#109). */
    private fun restorePasswordModeViews() {
        val container = passwordContainer ?: return setupPasswordModeViews()
        removeAllViews()
        barShowsNonSuggestionContent = false
        suggestionViews.clear()
        dividerViews.clear()
        spacerViews.clear()
        slotMode = false
        currentSuggestions.clear()
        currentScores.clear()
        currentMetas.clear()
        setPadding(0, 0, 0, 0)
        addView(container)
        updatePasswordDisplay()
    }

    /**
     * Set the listener for suggestion selection
     */
    fun setOnSuggestionSelectedListener(listener: OnSuggestionSelectedListener?) {
        this.listener = listener
    }

    /**
     * Get the currently displayed suggestions
     */
    fun getCurrentSuggestions(): List<String> {
        return currentSuggestions.toList()
    }

    /**
     * Check if there are any suggestions currently displayed
     */
    fun hasSuggestions(): Boolean {
        return currentSuggestions.isNotEmpty()
    }

    /**
     * Get the top (highest scoring) suggestion for auto-insertion
     */
    fun getTopSuggestion(): String? {
        return currentSuggestions.firstOrNull()
    }

    /**
     * Get the middle suggestion (index 2 for 5 suggestions, or first if fewer)
     * Used for auto-insertion on consecutive swipes
     */
    fun getMiddleSuggestion(): String? {
        if (currentSuggestions.isEmpty()) {
            return null
        }

        // Return middle suggestion (index 2 for 5 suggestions)
        // Or first suggestion if we have fewer than 3
        val middleIndex = min(2, currentSuggestions.size / 2)
        return currentSuggestions[middleIndex]
    }

    /**
     * Convert dp to pixels
     */
    private fun dpToPx(context: Context, dp: Int): Int {
        val density = context.resources.displayMetrics.density
        return round(dp * density).toInt()
    }

    // ==================== Password Mode Methods ====================

    companion object {
        /** Temporary message text size, and the smallest it shrinks to before ellipsizing. */
        private const val MESSAGE_TEXT_SP = 16
        private const val MESSAGE_MIN_TEXT_SP = 11

        /** The password text's letter spacing (dots or revealed characters) and size. */
        private const val PASSWORD_LETTER_SPACING = 0.15f
        private const val PASSWORD_TEXT_SP = 18f

        /** A password-mode notice: one line beside the eye toggle on a phone held upright. */
        private const val PASSWORD_NOTICE_TEXT_SP = 13f

        private const val TAG = "SuggestionBar"

        /** Suggestion text size (sp); a look's slot auto-sizes down from it. */
        private const val SUGGESTION_TEXT_SP = 16

        /**
         * Check if the given EditorInfo indicates a password or PIN field.
         * Detects all standard Android password input types.
         */
        @JvmStatic
        fun isPasswordField(info: EditorInfo?): Boolean {
            if (info == null) return false

            val inputType = info.inputType
            val typeClass = inputType and InputType.TYPE_MASK_CLASS
            val variation = inputType and InputType.TYPE_MASK_VARIATION

            // Check for text password variations
            if (typeClass == InputType.TYPE_CLASS_TEXT) {
                when (variation) {
                    InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD -> return true
                }
            }

            // Check for numeric PIN/password
            if (typeClass == InputType.TYPE_CLASS_NUMBER) {
                if (variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) {
                    return true
                }
            }

            // Also check for TYPE_TEXT_FLAG_NO_SUGGESTIONS as indicator of sensitive field
            // but don't treat as password (no eye toggle needed)

            return false
        }
    }

    /**
     * Set the InputConnection provider for reading actual field content.
     * This allows accurate password display even when cursor is moved.
     */
    fun setInputConnectionProvider(provider: InputConnectionProvider?) {
        inputConnectionProvider = provider
    }

    /**
     * Enable or disable password mode.
     * In password mode, predictions are hidden and an eye toggle is shown.
     */
    fun setPasswordMode(enabled: Boolean) {
        if (isPasswordMode == enabled) {
            // The service calls this for every field it starts. A password field straight after
            // another (a login page reloaded after a failed attempt) is a new field: nothing of
            // the previous one may show in it, and it starts masked (maintainer report 2026-11-19).
            // Its chips too: the platform sends the new field's own after the input view starts.
            if (enabled) {
                clearInlineAutofillView()
                clearPasswordText()
            }
            return
        }

        isPasswordMode = enabled
        isPasswordVisible = false
        currentPasswordText.clear()

        if (enabled) {
            setupPasswordModeViews()
        } else {
            clearPasswordModeViews()
        }

        Log.d(TAG, "Password mode ${if (enabled) "enabled" else "disabled"}")
    }

    /**
     * Check if currently in password mode.
     */
    fun isInPasswordMode(): Boolean = isPasswordMode

    /**
     * A short notice in password mode, where [showTemporaryMessage] is ignored (the bar keeps
     * its password UI). Shown in the password text's place for [durationMs], then the dots come
     * back. Voice input's refusal is said exactly there; a toast is no substitute — Android
     * drops them when the app's notifications are off (Saga 2026-10-29). It takes the place of
     * autofill chips for good, as a message does: they had the password UI off the bar.
     */
    fun showPasswordModeNotice(message: String, durationMs: Long) {
        if (passwordTextView == null) return
        mainHandler.removeCallbacks(passwordNoticeRestore)
        isShowingPasswordNotice = true
        notifyOverlay()
        clearInlineAutofillView() // after it, so the strip does not close and open again
        val view = passwordTextView ?: return
        view.typeface = Typeface.DEFAULT
        view.letterSpacing = 0f
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, PASSWORD_NOTICE_TEXT_SP)
        view.text = message
        mainHandler.postDelayed(passwordNoticeRestore, durationMs)
    }

    private val passwordNoticeRestore = Runnable {
        endPasswordNotice()
        notifyOverlay()
    }

    /** Puts the masked text back in the notice's place; the caller reports the overlay ([notifyOverlay]). */
    private fun endPasswordNotice() {
        if (!isShowingPasswordNotice) return
        mainHandler.removeCallbacks(passwordNoticeRestore)
        isShowingPasswordNotice = false
        passwordTextView?.apply {
            typeface = Typeface.MONOSPACE
            letterSpacing = PASSWORD_LETTER_SPACING
            setTextSize(TypedValue.COMPLEX_UNIT_SP, PASSWORD_TEXT_SP)
        }
        updatePasswordDisplay()
    }

    /**
     * #39: Enable/disable swipe predictions in password mode.
     * When true, swipe typing results will be shown even in password fields.
     */
    fun setAllowSwipeInPasswordMode(allow: Boolean) {
        allowSwipeInPasswordMode = allow
        Log.d(TAG, "Swipe in password mode: ${if (allow) "enabled" else "disabled"}")
    }

    /**
     * Update the password text being typed.
     * Now syncs with InputConnection for accuracy.
     */
    fun updatePasswordText(text: String) {
        if (!isPasswordMode) return
        syncPasswordWithField()
    }

    /**
     * Append a character to the password text.
     * Now syncs with InputConnection for accuracy.
     */
    fun appendPasswordChar(char: Char) {
        if (!isPasswordMode) return
        syncPasswordWithField()
    }

    /**
     * Delete the last character from password text.
     * Now syncs with InputConnection for accuracy.
     */
    fun deletePasswordChar() {
        if (!isPasswordMode) return
        syncPasswordWithField()
    }

    /**
     * Forget the password text and mask the bar again: a new password field starts, or the
     * field is left (the service's onFinishInputView). The next sync re-reads the field.
     */
    fun clearPasswordText() {
        currentPasswordText.clear()
        isPasswordVisible = false
        applyEyeState()
        updatePasswordDisplay()
    }

    /** The eye's icon and colour for [isPasswordVisible]: open and accented, or crossed out. */
    private fun applyEyeState() {
        eyeToggleView?.apply {
            setImageDrawable(getVisibilityDrawable(isPasswordVisible))
            val color = if (isPasswordVisible) {
                theme?.suggestionHighConfidenceColor?.takeIf { it != 0 } ?: Color.CYAN
            } else {
                theme?.suggestionSecondaryTextColor?.takeIf { it != 0 } ?: Color.GRAY
            }
            setColorFilter(color)
        }
    }

    /**
     * Setup the password mode views using RelativeLayout for true fixed positioning.
     * Key insight: Use START_OF constraint to make scroll view end where icon begins.
     * This prevents the scroll view content from pushing the icon off screen.
     */
    // ClickableViewAccessibility: the scrollView touch listener below only
    // coordinates scroll interception (requestDisallowInterceptTouchEvent) and
    // returns false so the ScrollView handles scrolling itself. It never consumes
    // a tap as a click, so performClick() has no meaning here.
    @SuppressLint("ClickableViewAccessibility")
    private fun setupPasswordModeViews() {
        // Clear any existing suggestion views (and any message: the password UI replaces it)
        removeAllViews()
        endInlineAutofillMode()
        barShowsNonSuggestionContent = false
        suggestionViews.clear()
        dividerViews.clear()
        spacerViews.clear()
        slotMode = false

        // #109: Remove padding so password eye icon (36dp) and autofill chips
        // get the full 40dp bar height. Password views manage their own spacing.
        setPadding(0, 0, 0, 0)

        val iconSize = dpToPx(context, 36)
        val iconMargin = dpToPx(context, 8)

        // Create RelativeLayout container - this is key for proper constraint-based positioning
        passwordContainer = RelativeLayout(context).apply {
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT
            )
        }

        // Create eye toggle FIRST and assign ID (needed for START_OF constraint)
        // Anchored to ALIGN_PARENT_END so it NEVER moves
        eyeToggleView = ImageView(context).apply {
            id = View.generateViewId()  // ID required for RelativeLayout rules

            val params = RelativeLayout.LayoutParams(iconSize, iconSize).apply {
                addRule(RelativeLayout.ALIGN_PARENT_END)  // Fixed to right edge
                addRule(RelativeLayout.CENTER_VERTICAL)   // Centered vertically
                marginEnd = iconMargin
                marginStart = iconMargin
            }
            layoutParams = params

            scaleType = ImageView.ScaleType.FIT_CENTER
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.suggestion_bar_toggle_password_visibility)

            // Set initial icon (visibility off = hidden)
            setImageDrawable(getVisibilityDrawable(false))
            // Same role and colour as after a toggle (togglePasswordVisibility)
            setColorFilter(theme?.suggestionSecondaryTextColor?.takeIf { it != 0 } ?: Color.GRAY)

            setOnClickListener {
                togglePasswordVisibility()
            }

            // Add ripple effect — themed when the Theme-Creator's Ripple colour is set
            // (audit H-4), otherwise the platform's borderless default as before.
            val themedRipple = theme?.rippleColor?.takeIf { it != 0 }
            if (themedRipple != null) {
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(themedRipple), null, null
                )
            } else {
                val outValue = TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
                setBackgroundResource(outValue.resourceId)
            }
        }

        // Create HorizontalScrollView constrained to START_OF the icon
        // This creates a fixed boundary - content scrolls within, icon stays put
        val scrollView = HorizontalScrollView(context).apply {
            id = View.generateViewId()

            val params = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
            ).apply {
                addRule(RelativeLayout.ALIGN_PARENT_START)  // Start at left edge
                addRule(RelativeLayout.START_OF, eyeToggleView!!.id)  // End where icon begins
                addRule(RelativeLayout.CENTER_VERTICAL)
            }
            layoutParams = params

            isHorizontalScrollBarEnabled = false // Hide scrollbar (cleaner UI)
            isClickable = true // Ensure touch events are caught
            isFocusable = true

            // fillViewport = true: stretches child to fill width when content is short (enables centering)
            // When content is long, child exceeds width and becomes scrollable
            isFillViewport = true
            setBackgroundColor(Color.TRANSPARENT)
        }

        // Wrapper for centering
        val contentWrapper = LinearLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        // Revert to TextView but with touch interception fix on parent ScrollView
        passwordTextView = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            
            setPadding(dpToPx(context, 16), 0, dpToPx(context, 16), 0)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, PASSWORD_TEXT_SP)
            setTextColor(theme?.suggestionTextColor?.takeIf { it != 0 } ?: Color.WHITE)
            typeface = Typeface.MONOSPACE
            text = ""
            letterSpacing = PASSWORD_LETTER_SPACING
            
            // Single line settings
            maxLines = 1
            setHorizontallyScrolling(true)
            movementMethod = null
        }

        contentWrapper.addView(passwordTextView)
        scrollView.addView(contentWrapper)

        // CRITICAL FIX: Prevent parent keyboards/gesture detectors from stealing scroll events
        scrollView.setOnTouchListener { v, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN,
                android.view.MotionEvent.ACTION_MOVE -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            false // Let ScrollView handle the actual scrolling
        }
        passwordContainer?.addView(eyeToggleView)   // Add icon first
        passwordContainer?.addView(scrollView)       // Add scroll view second

        addView(passwordContainer)
        updatePasswordDisplay()
    }

    /**
     * Get the appropriate visibility drawable based on state.
     */
    private fun getVisibilityDrawable(visible: Boolean): Drawable? {
        val resId = if (visible) R.drawable.ic_visibility else R.drawable.ic_visibility_off
        return ContextCompat.getDrawable(context, resId)
    }

    /**
     * Toggle password visibility and update the display.
     * Always reads actual text from InputConnection for accuracy.
     */
    private fun togglePasswordVisibility() {
        isPasswordVisible = !isPasswordVisible

        // Always sync with actual field content when toggling
        refreshPasswordFromField()

        updatePasswordDisplay()
        applyEyeState()

        Log.d(TAG, "Password visibility toggled: ${if (isPasswordVisible) "visible" else "hidden"}, ${currentPasswordText.length} chars")
    }

    /**
     * Read the actual password text from the input field via InputConnection.
     * This ensures accuracy for select-all+delete, cursor movement, etc.
     */
    private fun refreshPasswordFromField() {
        val ic = inputConnectionProvider?.getInputConnection() ?: return

        try {
            // Get text before and after cursor, combine for full content
            val beforeCursor = ic.getTextBeforeCursor(1000, 0)?.toString() ?: ""
            val afterCursor = ic.getTextAfterCursor(1000, 0)?.toString() ?: ""
            val fullText = beforeCursor + afterCursor

            currentPasswordText.clear()
            currentPasswordText.append(fullText)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read password from field", e)
        }
    }

    /**
     * Sync password display with actual field content.
     * Called after any input operation to handle select-all+delete, etc.
     */
    fun syncPasswordWithField() {
        if (!isPasswordMode) return
        refreshPasswordFromField()
        updatePasswordDisplay()
    }

    /**
     * Update the password display based on visibility state.
     * Shows dots (●) when hidden, actual text when visible.
     */
    private fun updatePasswordDisplay() {
        passwordTextView?.apply {
            if (currentPasswordText.isEmpty()) {
                text = ""
                visibility = View.VISIBLE  // Keep visible for layout stability
            } else if (isPasswordVisible) {
                // Show actual password text
                text = currentPasswordText.toString()
                visibility = View.VISIBLE
            } else {
                // Show dots for hidden password
                text = "●".repeat(currentPasswordText.length)
                visibility = View.VISIBLE
            }
        }
    }

    /**
     * Clear password mode views and restore normal suggestion bar behavior.
     */
    private fun clearPasswordModeViews() {
        passwordContainer = null
        passwordTextView = null
        eyeToggleView = null
        currentPasswordText.clear()
        isPasswordVisible = false

        // Clear all views - suggestions will be recreated as needed
        removeAllViews()
        endInlineAutofillMode()
        barShowsNonSuggestionContent = false
        suggestionViews.clear()
        dividerViews.clear()
        spacerViews.clear()
        slotMode = false

        // #109: Restore normal padding after leaving password/autofill mode
        val padding = dpToPx(context, 8)
        setPadding(padding, padding, padding, padding)
    }
}
