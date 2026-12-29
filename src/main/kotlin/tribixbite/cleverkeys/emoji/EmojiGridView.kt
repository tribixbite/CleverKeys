package tribixbite.cleverkeys

import android.content.Context
import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.TextView
import androidx.emoji2.text.EmojiCompat

class EmojiGridView(context: Context, attrs: AttributeSet?) :
    GridView(context, attrs), AdapterView.OnItemClickListener, AdapterView.OnItemLongClickListener {

    private var emojiArray: List<Emoji> = emptyList()
    private val lastUsed: MutableMap<Emoji, Int> = mutableMapOf()
    // The actual cell's themed paint, including system font fallback.
    private val glyphPaint by lazy { EmojiGlyphCache.cellPaint(context) }

    // What the grid shows now, so it can be re-filtered once EmojiCompat finishes loading.
    // Above `init`, which sets them: a property initialiser below it would run after it.
    private var shownGroup = GROUP_LAST_USE
    private var shownQuery: String? = null

    /** The debounced [saveLastUsed], while one is due ([scheduleSaveLastUsed]). */
    private var pendingSave: Runnable? = null

    /**
     * The runtime theme's cell text colour, or null for the XML theme's `emoji_color`.
     * Runtime themes inflate on a fixed base style (dark), so without this a light runtime
     * theme drew the text faces white on a light pane (device pass 2026-11-18).
     */
    private var cellTextColor: Int? = null

    /** One adapter for the grid's life, so that typing a search reuses the cells already built. */
    private val cells = EmojiViewAdapter(context) { cellTextColor }

    // #41 v8: Reference to search manager for bypassing search routing on emoji selection
    private var searchManager: EmojiSearchManager? = null
    // #41 v10: Reference to service for suggestion bar messages (Toast suppressed on Android 13+ IME)
    private var service: CleverKeysService? = null

    // v1.2.6: Tooltip manager for displaying emoji names on long-press
    // Uses PopupWindow for reliable display within IME context
    // Built by the first long press: every scroll dismisses it, and most panes never show one.
    private var tooltipManager: EmojiTooltipManager? = null
    private val tooltipDismissHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Set the search manager reference.
     * #41 v8: Needed to temporarily disable search routing when emoji is selected.
     */
    fun setSearchManager(manager: EmojiSearchManager) {
        this.searchManager = manager
    }

    /** Whether a use may be remembered: not in a password or incognito field ([LearningGate.fieldMayRecordUse]). */
    var mayRecordUse: () -> Boolean = { true }

    /**
     * Set the service reference.
     * #41 v10: Needed for showing emoji name in suggestion bar on long-press.
     */
    fun setService(service: CleverKeysService) {
        this.service = service
    }

    init {
        Emoji.init(context.resources)
        onItemClickListener = this
        onItemLongClickListener = this  // Long-press shows emoji name in tooltip
        loadLastUsed()
        showDefaultGroup()
        setupScrollListener()  // v1.2.6: Dismiss tooltip on scroll
        // The keyword index loads when the pane opens, before its search bar can take a query, not at
        // keyboard start (2026-11-26 memory analysis, candidate 5). Off the main thread; once per process.
        EmojiKeywordIndex.prewarm(context)
    }

    /**
     * #181: EmojiCompat (androidx.emoji2, initialised by androidx.startup when a font provider
     * exists) loads its font asynchronously. When it finishes, the current grid is filtered again
     * so emoji it can draw appear.
     */
    private val emojiCompatLoaded = object : EmojiCompat.InitCallback() {
        override fun onInitialized() = refilter()
        override fun onFailed(throwable: Throwable?) = refilter()
    }

    private fun refilter() {
        post {
            if (shownQuery != null) searchAgain() else setEmojiGroup(shownGroup)
        }
    }

    /** True when the last search ran before the keyword index was ready, so it missed most names. */
    private var searchedWithoutIndex = false

    /** The keyword index finished loading ([EmojiKeywordIndex.addLoadListener]; its loading thread). */
    private val keywordIndexLoaded: () -> Unit = { repeatEarlySearch() }

    private fun repeatEarlySearch() {
        post { if (shownQuery != null && searchedWithoutIndex) searchAgain() }
    }

    /** Through the search manager, which also shows or hides "No emoji found". */
    private fun searchAgain() {
        if (searchManager?.repeatSearch() != true) shownQuery?.let { searchEmojis(it) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (EmojiCompatGlyphs.isLoading()) EmojiCompat.get().registerInitCallback(emojiCompatLoaded)
        EmojiKeywordIndex.addLoadListener(keywordIndexLoaded)
        // A load that ended between the pane's first search and this call told nobody.
        if (!EmojiKeywordIndex.isLoading()) repeatEarlySearch()
    }

    override fun onDetachedFromWindow() {
        // EmojiCompat and the keyword index are process singletons: never let them hold this view.
        EmojiKeywordIndex.removeLoadListener(keywordIndexLoaded)
        if (EmojiCompat.isConfigured()) EmojiCompat.get().unregisterInitCallback(emojiCompatLoaded)
        // The pane closed or moved: its tooltip would stay over the keyboard, and the next pane
        // reads the recents from the preferences.
        dismissTooltip()
        pendingSave?.let {
            removeCallbacks(it)
            it.run()
        }
        super.onDetachedFromWindow()
    }

    /**
     * Draw every cell, the ones shown now and every one created later (a category switch, a
     * search, a recycled cell), in [color]. Called by the pane's runtime-theme repaint.
     */
    fun setCellTextColor(color: Int) {
        cellTextColor = color
        for (i in 0 until childCount) (getChildAt(i) as? TextView)?.setTextColor(color)
        cells.notifyDataSetChanged()
    }

    /**
     * The view a pane opens on and a cleared search returns to: the recent emoji, or the first
     * category while there are none (an empty grid under an empty search field looked broken).
     */
    fun showDefaultGroup() {
        val group = if (getLastEmojis().any(::isRenderable)) GROUP_LAST_USE else 0
        if (adapter == null || shownQuery != null || shownGroup != group) setEmojiGroup(group)
    }

    fun setEmojiGroup(group: Int) {
        shownGroup = group
        shownQuery = null
        emojiArray = if (group == GROUP_LAST_USE) {
            getLastEmojis()
        } else if (group == GROUP_SEARCH) {
            emptyList() // Will be populated by search
        } else {
            Emoji.getEmojisByGroup(group)
        }
        emojiArray = emojiArray.filter(::isRenderable)
        showEmojiArray()
    }

    /**
     * #41: Search emojis by name and display results.
     * @param query The search query
     * @return Number of results found
     */
    fun searchEmojis(query: String): Int {
        shownQuery = query
        searchedWithoutIndex = !EmojiKeywordIndex.isReady()
        emojiArray = if (query.isBlank()) {
            getLastEmojis() // Show last used when empty
        } else {
            Emoji.searchByName(query)
        }
        emojiArray = emojiArray.filter(::isRenderable)
        showEmojiArray()
        return emojiArray.size
    }

    /**
     * Put [emojiArray] on screen from its top. A data change keeps the scroll position, and only
     * setting the adapter anew resets it; at the top the cells on screen are simply re-bound.
     */
    private fun showEmojiArray() {
        cells.emojis = emojiArray
        val top = getChildAt(0)
        if (adapter != null && firstVisiblePosition == 0 && (top == null || top.top >= listPaddingTop)) {
            cells.notifyDataSetChanged()
        } else {
            adapter = cells
        }
    }

    /**
     * #181: hide an emoji only when nothing can draw it. The emoji cells render through
     * EmojiCompat when it is loaded ([EmojiCompatGlyphs.process]; its downloadable font can be
     * newer than the system font), so a sequence it supports counts as drawable even when the
     * system font lacks it. Without EmojiCompat (e.g. no font provider), the system font decides.
     */
    private fun isRenderable(emoji: Emoji): Boolean = EmojiGlyphCache.isRenderable(emoji, glyphPaint)

    override fun onItemClick(parent: AdapterView<*>?, v: View, pos: Int, id: Long) {
        // The list can have changed (a search result, EmojiCompat's re-filter) under the finger.
        val emoji = emojiArray.getOrNull(pos) ?: return
        val config = Config.globalConfig()
        val record = mayRecordUse()
        if (record) lastUsed[emoji] = (lastUsed[emoji] ?: 0) + 1

        // #41 v8: Temporarily disable search routing so emoji goes to app, not search bar
        searchManager?.onEmojiSelected()

        config.handler?.key_up(emoji.kv(), Pointers.Modifiers.EMPTY)

        // #41 v8: Re-enable search routing for continued searching
        searchManager?.onEmojiInserted()

        if (record) scheduleSaveLastUsed()
    }

    /**
     * Debounced save - batches rapid emoji selections into single write
     */
    private fun scheduleSaveLastUsed() {
        if (pendingSave != null) return
        val save = Runnable {
            pendingSave = null
            saveLastUsed()
        }
        pendingSave = save
        postDelayed(save, 500)  // 500ms debounce
    }

    /**
     * v1.2.6: Long-press handler to show emoji name in tooltip popup.
     * Uses PopupWindow for reliable display within IME context (Toast has issues).
     */
    override fun onItemLongClick(parent: AdapterView<*>?, view: View?, pos: Int, id: Long): Boolean {
        if (pos < 0 || pos >= emojiArray.size || view == null) return false

        val emoji = emojiArray[pos]
        val emojiStr = emoji.kv().getString()
        val name = Emoji.getEmojiName(emojiStr) ?: "unknown"

        // Show tooltip anchored to the pressed emoji cell
        val tooltip = tooltipManager ?: EmojiTooltipManager(context).also { tooltipManager = it }
        tooltip.show(view, emojiStr, name)

        // Auto-dismiss after 2 seconds
        tooltipDismissHandler.removeCallbacksAndMessages(null)
        tooltipDismissHandler.postDelayed(::dismissTooltip, 2000)

        return true  // Consume the event
    }

    private fun dismissTooltip() {
        tooltipDismissHandler.removeCallbacksAndMessages(null)
        tooltipManager?.dismiss()
    }

    /**
     * Set up scroll listener to dismiss tooltip when scrolling.
     */
    private fun setupScrollListener() {
        setOnScrollListener(object : OnScrollListener {
            override fun onScrollStateChanged(view: android.widget.AbsListView?, scrollState: Int) {
                if (scrollState != OnScrollListener.SCROLL_STATE_IDLE) {
                    dismissTooltip()
                }
            }

            override fun onScroll(
                view: android.widget.AbsListView?,
                firstVisibleItem: Int,
                visibleItemCount: Int,
                totalItemCount: Int
            ) {
                // Not needed
            }
        })
    }

    private fun getLastEmojis(): List<Emoji> {
        val list = lastUsed.keys.toMutableList()
        list.sortByDescending { lastUsed[it] ?: 0 }
        return list
    }

    private fun saveLastUsed() {
        val edit = try {
            emojiSharedPreferences().edit()
        } catch (_: Exception) {
            return
        }

        val set = lastUsed.map { (emoji, count) ->
            "$count-${emoji.kv().getString()}"
        }.toSet()

        edit.putStringSet(LAST_USE_PREF, set)
        edit.apply()
    }

    private fun loadLastUsed() {
        lastUsed.clear()
        val prefs = try {
            emojiSharedPreferences()
        } catch (_: Exception) {
            return
        }

        val lastUseSet = prefs.getStringSet(LAST_USE_PREF, null) ?: return

        for (emojiData in lastUseSet) {
            val data = emojiData.split("-", limit = 2)
            if (data.size != 2) continue

            val emoji = Emoji.getEmojiByString(data[1]) ?: continue
            lastUsed[emoji] = data[0].toIntOrNull() ?: continue
        }
    }

    private fun emojiSharedPreferences(): SharedPreferences {
        return context.getSharedPreferences("emoji_last_use", Context.MODE_PRIVATE)
    }

    /**
     * One grid cell. A plain [TextView], not `AppCompatTextView`: the IME's theme is never a
     * Theme.AppCompat, so every AppCompat cell logged a `ThemeUtils` error from its constructor
     * (~149 per session). The only AppCompat feature the cells used, EmojiCompat rendering, is
     * applied explicitly in [setEmoji].
     */
    @SuppressLint("AppCompatCustomView") // see above: AppCompat cannot work in the IME's theme
    class EmojiView(context: Context) : TextView(context) {
        private var defaultTextSize: Float = 0f
        private val density = context.resources.displayMetrics.density

        init {
            // Store the default text size from theme for regular emojis
            defaultTextSize = textSize
            // Ensure single line for emoticons
            maxLines = 1
            isSingleLine = true
            // Lay the text out in the cell's own width. isSingleLine makes the layout "infinitely"
            // wide and centres it by scrolling the view sideways; a reused cell could keep the last
            // text's scroll and draw the next emoji outside itself: empty cells in a cut row after
            // a search (Galaxy S8+, Android 9, 2026-12-26). Resetting the scroll to 0 is no cure:
            // centred text is not at 0 then, and most cells were empty.
            setHorizontallyScrolling(false)
            // Add vertical padding to prevent overlap between rows
            val verticalPadding = (4 * density).toInt()
            val horizontalPadding = (2 * density).toInt()
            setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
            // Ensure minimum height for consistent row spacing
            minHeight = (36 * density).toInt()
            // #118: ellipsize is set per-cell in setEmoji() — only emoticons
            // truncate; real emojis must clip so wider-than-cell glyphs on
            // high-DPI / custom-font devices don't collapse to "…".
        }

        fun setEmoji(emoji: Emoji) {
            val emojiStr = emoji.kv().getString()
            text = EmojiCompatGlyphs.process(emojiStr)

            // Detect text emoticons (multi-character, ASCII-based like kaomoji)
            // Regular emojis: short strings mostly made of surrogate pairs or high codepoints
            // Emoticons: longer strings with ASCII characters like :) or ¯\_(ツ)_/¯
            val isTextEmoticon = isEmoticon(emojiStr)

            if (isTextEmoticon) {
                // Scale text size based on emoticon length to fit in cell
                // Column width is ~45sp, emoticons can be 2-20+ chars
                val len = emojiStr.length
                val scaledSize = when {
                    len <= 3 -> 14f   // Short: :) :D
                    len <= 6 -> 11f   // Medium: ;-) :-P
                    len <= 10 -> 8f   // Long: (╯°□°)
                    else -> 6f        // Very long: ¯\_(ツ)_/¯
                }
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, scaledSize)
                ellipsize = android.text.TextUtils.TruncateAt.END
            } else {
                // Regular emoji - use default size from theme
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, defaultTextSize)
                // #118: clip wider-than-cell emoji glyphs instead of collapsing
                // them to "…" on high-DPI / custom-font devices.
                ellipsize = null
            }
            // TalkBack names emoji itself, in the user's language; a face it would spell out.
            contentDescription = if (isTextEmoticon) Emoji.getEmojiName(emojiStr) else null
        }

        /**
         * Detect if a string is a text emoticon vs a Unicode emoji.
         * Text emoticons contain ASCII punctuation/letters, while emojis are mostly
         * high Unicode codepoints (surrogate pairs) or emoji symbols (U+1F000+).
         */
        private fun isEmoticon(str: String): Boolean {
            // Single emoji can be 1-2 chars (with variation selector); so can faces: `:)`
            if (str.length <= 2) return EmojiGlyphSupport.isShortTextFace(str)

            // Count ASCII printable chars (common in emoticons)
            var asciiCount = 0
            var emojiCount = 0
            for (char in str) {
                when {
                    char.code in 0x20..0x7E -> asciiCount++  // ASCII printable
                    Character.isHighSurrogate(char) || Character.isLowSurrogate(char) -> emojiCount++
                    char.code >= 0x2600 -> emojiCount++  // Unicode symbols/emoji
                }
            }

            // If more ASCII than emoji codepoints, it's likely an emoticon
            return asciiCount > emojiCount
        }
    }

    class EmojiViewAdapter(
        context: Context,
        /** The grid's runtime-theme cell colour, read per cell; null keeps the XML colour. */
        private val textColor: () -> Int? = { null },
    ) : BaseAdapter() {

        private val buttonContext = ContextThemeWrapper(context, R.style.emojiGridButton)

        /** What the cells show. The setter's caller tells the grid. */
        var emojis: List<Emoji> = emptyList()

        override fun getCount(): Int = emojis.size

        override fun getItem(pos: Int): Any? = emojis.getOrNull(pos)

        override fun getItemId(pos: Int): Long = pos.toLong()

        override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
            val view = (convertView as? EmojiView) ?: EmojiView(buttonContext)
            emojis.getOrNull(pos)?.let { view.setEmoji(it) }
            textColor()?.let(view::setTextColor)
            return view
        }
    }

    companion object {
        const val GROUP_LAST_USE = -1
        const val GROUP_SEARCH = -2  // #41: Search mode
        private const val LAST_USE_PREF = "emoji_last_use"
    }
}

/** EmojiCompat's view of a sequence, when it is configured and loaded (#181). */
internal object EmojiCompatGlyphs {
    fun isLoading(): Boolean = loadState() == EmojiCompat.LOAD_STATE_LOADING

    /** EmojiCompat's load state, or null where it is not configured. */
    fun loadState(): Int? = if (EmojiCompat.isConfigured()) EmojiCompat.get().loadState else null

    fun supports(text: String): Boolean {
        if (!EmojiCompat.isConfigured()) return false
        val compat = EmojiCompat.get()
        if (compat.loadState != EmojiCompat.LOAD_STATE_SUCCEEDED) return false
        // Int.MAX_VALUE: any emoji version EmojiCompat's metadata knows is acceptable.
        return compat.getEmojiMatch(text, Int.MAX_VALUE) == EmojiCompat.EMOJI_SUPPORTED
    }

    /**
     * [text] with EmojiCompat's spans where its font draws what the system font cannot, as an
     * AppCompat text view would show it; [text] unchanged while EmojiCompat is absent or still
     * loading (the grid re-filters, and so re-processes, once it finishes).
     */
    fun process(text: String): CharSequence {
        if (!EmojiCompat.isConfigured()) return text
        val compat = EmojiCompat.get()
        if (compat.loadState != EmojiCompat.LOAD_STATE_SUCCEEDED) return text
        return try {
            compat.process(text) ?: text
        } catch (e: IllegalStateException) {
            text
        }
    }
}

/**
 * Which emoji this phone can draw, answered once per process (audit 2026-12-24, L-17): every pane
 * asked the font again about each emoji it opened on, thousands for a few searches. An answer
 * holds for one typeface and one state of EmojiCompat's font; when either changes, all are asked
 * again. Main thread only.
 */
internal object EmojiGlyphCache {
    private val answers = HashMap<Emoji, Boolean>()
    private var typeface: Typeface? = null
    private var compatState: Int? = null

    /**
     * The final resource group contains text faces, including two-character ASCII faces and
     * kaomoji that a punctuation-count heuristic misclassifies.
     */
    private var textFaces: Set<Emoji> = emptySet()

    /** The paint an emoji cell of [context]'s theme draws with. */
    fun cellPaint(context: Context): Paint =
        EmojiGridView.EmojiView(ContextThemeWrapper(context, R.style.emojiGridButton)).paint

    /** Whether [paint] or EmojiCompat draws [emoji] as a glyph rather than a box. */
    fun isRenderable(emoji: Emoji, paint: Paint): Boolean {
        val state = EmojiCompatGlyphs.loadState()
        if (state != compatState || paint.typeface != typeface) {
            answers.clear()
            compatState = state
            typeface = paint.typeface
        }
        if (textFaces.isEmpty() && Emoji.getNumGroups() > 0) {
            textFaces = Emoji.getEmojisByGroup(Emoji.getNumGroups() - 1).toHashSet()
        }
        return answers.getOrPut(emoji) {
            EmojiGlyphSupport.hasDisplayGlyph(emoji.kv().getString(), emoji in textFaces) {
                paint.hasGlyph(it) || EmojiCompatGlyphs.supports(it)
            }
        }
    }
}

/** Android-free glyph policy shared by category, recent and search presentation. */
internal object EmojiGlyphSupport {
    /**
     * A text face of one or two characters (`:)`, `:D`, `<3`): all of it printable ASCII, which
     * no emoji of that length is.
     */
    fun isShortTextFace(text: String): Boolean = text.length in 1..2 && text.all { it.code in 0x21..0x7E }

    /** Check emoji ligatures as a unit, but text faces as separate visible glyphs. */
    fun hasDisplayGlyph(
        text: String,
        isTextEmoticon: Boolean,
        hasGlyph: (String) -> Boolean
    ): Boolean {
        if (text.isEmpty()) return false
        if (!isTextEmoticon) return hasGlyph(text)
        var offset = 0
        while (offset < text.length) {
            val codePoint = text.codePointAt(offset)
            val end = offset + Character.charCount(codePoint)
            // These affect shaping or spacing and need no standalone glyph.
            val type = Character.getType(codePoint)
            if (!Character.isWhitespace(codePoint) &&
                type != Character.FORMAT.toInt() &&
                type != Character.CONTROL.toInt() &&
                codePoint !in 0xFE00..0xFE0F && codePoint !in 0xE0100..0xE01EF &&
                !hasGlyph(text.substring(offset, end))) return false
            offset = end
        }
        return true
    }
}
