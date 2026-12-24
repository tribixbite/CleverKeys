package tribixbite.cleverkeys

import android.content.Context
import android.annotation.SuppressLint
import android.content.SharedPreferences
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
    // Use the actual cell's themed paint, including system font fallback. A grid is
    // recreated on theme changes, so cached answers cannot outlive its typeface.
    private val glyphPaint by lazy {
        EmojiView(ContextThemeWrapper(context, R.style.emojiGridButton)).paint
    }
    private val glyphSupport = mutableMapOf<Emoji, Boolean>()
    private val textEmoticons by lazy {
        // The final resource group contains text faces, including two-character
        // ASCII faces and kaomoji that a punctuation-count heuristic misclassifies.
        Emoji.getEmojisByGroup(Emoji.getNumGroups() - 1).toHashSet()
    }
    private var saveScheduled = false  // Debounce flag for saveLastUsed

    /**
     * The runtime theme's cell text colour, or null for the XML theme's `emoji_color`.
     * Runtime themes inflate on a fixed base style (dark), so without this a light runtime
     * theme drew the text faces white on a light pane (device pass 2026-11-18).
     */
    private var cellTextColor: Int? = null

    // #41 v8: Reference to search manager for bypassing search routing on emoji selection
    private var searchManager: EmojiSearchManager? = null
    // #41 v10: Reference to service for suggestion bar messages (Toast suppressed on Android 13+ IME)
    private var service: CleverKeysService? = null

    // v1.2.6: Tooltip manager for displaying emoji names on long-press
    // Uses PopupWindow for reliable display within IME context
    private val tooltipManager: EmojiTooltipManager by lazy { EmojiTooltipManager(context) }
    private val tooltipDismissHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Set the search manager reference.
     * #41 v8: Needed to temporarily disable search routing when emoji is selected.
     */
    fun setSearchManager(manager: EmojiSearchManager) {
        this.searchManager = manager
    }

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
        setEmojiGroup(if (lastUsed.isEmpty()) 0 else GROUP_LAST_USE)
        setupScrollListener()  // v1.2.6: Dismiss tooltip on scroll
        // The keyword index loads when the pane opens, before its search bar can take a query, not at
        // keyboard start (2026-11-26 memory analysis, candidate 5). Off the main thread; once per process.
        EmojiKeywordIndex.prewarm(context)
    }

    // What the grid shows now, so it can be re-filtered once EmojiCompat finishes loading.
    private var shownGroup = GROUP_LAST_USE
    private var shownQuery: String? = null

    /**
     * #181: EmojiCompat (androidx.emoji2, initialised by androidx.startup when a font provider
     * exists) loads its font asynchronously. Until it settles, renderability answers are not
     * cached; when it finishes, the current grid is filtered again so emoji it can draw appear.
     */
    private val emojiCompatLoaded = object : EmojiCompat.InitCallback() {
        override fun onInitialized() = refilter()
        override fun onFailed(throwable: Throwable?) = refilter()
    }

    private fun refilter() {
        post {
            glyphSupport.clear()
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
        super.onDetachedFromWindow()
    }

    /**
     * Draw every cell, the ones shown now and every one created later (a category switch, a
     * search, a recycled cell), in [color]. Called by the pane's runtime-theme repaint.
     */
    fun setCellTextColor(color: Int) {
        cellTextColor = color
        for (i in 0 until childCount) (getChildAt(i) as? TextView)?.setTextColor(color)
        (adapter as? EmojiViewAdapter)?.notifyDataSetChanged()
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
        adapter = EmojiViewAdapter(context, emojiArray) { cellTextColor }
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
        adapter = EmojiViewAdapter(context, emojiArray) { cellTextColor }
        return emojiArray.size
    }

    /**
     * #181: hide an emoji only when nothing can draw it. The emoji cells render through
     * EmojiCompat when it is loaded ([EmojiCompatGlyphs.process]; its downloadable font can be
     * newer than the system font), so a sequence it supports counts as drawable even when the
     * system font lacks it. Without EmojiCompat (e.g. no font provider), the system font decides.
     */
    private fun isRenderable(emoji: Emoji): Boolean {
        glyphSupport[emoji]?.let { return it }
        val renderable = EmojiGlyphSupport.hasDisplayGlyph(
            emoji.kv().getString(), emoji in textEmoticons
        ) { glyphPaint.hasGlyph(it) || EmojiCompatGlyphs.supports(it) }
        if (!EmojiCompatGlyphs.isLoading()) glyphSupport[emoji] = renderable
        return renderable
    }

    override fun onItemClick(parent: AdapterView<*>?, v: View, pos: Int, id: Long) {
        val config = Config.globalConfig()
        val emoji = emojiArray[pos]
        val used = lastUsed[emoji]
        lastUsed[emoji] = (used ?: 0) + 1

        // #41 v8: Temporarily disable search routing so emoji goes to app, not search bar
        searchManager?.onEmojiSelected()

        config.handler?.key_up(emoji.kv(), Pointers.Modifiers.EMPTY)

        // #41 v8: Re-enable search routing for continued searching
        searchManager?.onEmojiInserted()

        scheduleSaveLastUsed()
    }

    /**
     * Debounced save - batches rapid emoji selections into single write
     */
    private fun scheduleSaveLastUsed() {
        if (saveScheduled) return
        saveScheduled = true
        postDelayed({
            saveScheduled = false
            saveLastUsed()
        }, 500)  // 500ms debounce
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
        tooltipManager.show(view, emojiStr, name)

        // Auto-dismiss after 2 seconds
        tooltipDismissHandler.removeCallbacksAndMessages(null)
        tooltipDismissHandler.postDelayed({
            tooltipManager.dismiss()
        }, 2000)

        return true  // Consume the event
    }

    /**
     * Set up scroll listener to dismiss tooltip when scrolling.
     */
    private fun setupScrollListener() {
        setOnScrollListener(object : OnScrollListener {
            override fun onScrollStateChanged(view: android.widget.AbsListView?, scrollState: Int) {
                if (scrollState != OnScrollListener.SCROLL_STATE_IDLE) {
                    tooltipDismissHandler.removeCallbacksAndMessages(null)
                    tooltipManager.dismiss()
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
        }

        /**
         * Detect if a string is a text emoticon vs a Unicode emoji.
         * Text emoticons contain ASCII punctuation/letters, while emojis are mostly
         * high Unicode codepoints (surrogate pairs) or emoji symbols (U+1F000+).
         */
        private fun isEmoticon(str: String): Boolean {
            if (str.length <= 2) return false  // Single emoji can be 1-2 chars (with variation selector)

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
        private val emojiArray: List<Emoji>?,
        /** The grid's runtime-theme cell colour, read per cell; null keeps the XML colour. */
        private val textColor: () -> Int? = { null },
    ) : BaseAdapter() {

        private val buttonContext = ContextThemeWrapper(context, R.style.emojiGridButton)

        override fun getCount(): Int {
            return emojiArray?.size ?: 0
        }

        override fun getItem(pos: Int): Any? {
            return emojiArray?.get(pos)
        }

        override fun getItemId(pos: Int): Long = pos.toLong()

        override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
            val view = (convertView as? EmojiView) ?: EmojiView(buttonContext)
            emojiArray?.get(pos)?.let { view.setEmoji(it) }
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
    fun isLoading(): Boolean =
        EmojiCompat.isConfigured() && EmojiCompat.get().loadState == EmojiCompat.LOAD_STATE_LOADING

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

/** Android-free glyph policy shared by category, recent and search presentation. */
internal object EmojiGlyphSupport {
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
