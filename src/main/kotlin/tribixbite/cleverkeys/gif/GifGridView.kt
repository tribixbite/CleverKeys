package tribixbite.cleverkeys.gif

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.*
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.gif.giphy.GiphyClient
import tribixbite.cleverkeys.gif.giphy.GiphyConfig
import tribixbite.cleverkeys.gif.giphy.GiphyGif
import java.io.File
import java.util.WeakHashMap

/**
 * Manages a RecyclerView-based GIF grid with thumbnail loading and pagination.
 *
 * Replaces the legacy GridView+BaseAdapter approach with RecyclerView+ViewHolder
 * for better view recycling in the memory-constrained IME context.
 *
 * Pagination: 100 items per page (same as clipboard). When total items exceed
 * ITEMS_PER_PAGE, the onPaginationChanged callback fires with page info for
 * the UI to show prev/next controls.
 *
 * [GifThumbnailLoader] reads the thumbnails from the app's own files, off the main thread, into a
 * bounded memory cache, and drops a load whose view was recycled.
 */
class GifGridManager(
    private val context: Context,
    private val recyclerView: RecyclerView,
    private val columns: Int = 3
) {
    private var gifList: List<Gif> = emptyList()
    private var onlineGifList: List<GiphyGif> = emptyList()
    private var showingOnline: Boolean = false
    private var currentCategory: GifCategory = GifCategory.RECENTLY_USED
    private var currentSearchQuery: String = ""
    private var currentPage: Int = 0
    private var totalItems: Int = 0

    private val assetManager = GifAssetManager.getInstance(context)
    private val database = GifDatabase.getInstance(context)
    private val adapter = GifRecyclerAdapter()

    // Audit E-1: an uncaught exception in a root coroutine of this scope reaches the default
    // handler and KILLS THE IME PROCESS (the recordGifUsage upsert crash rode exactly this
    // path on API 24-28). Grid work is best-effort UI plumbing — log and survive.
    private val crashGuard = CoroutineExceptionHandler { _, t ->
        android.util.Log.e("GifGridManager", "GIF grid coroutine failed", t)
    }
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob() + crashGuard)
    private var searchJob: Job? = null

    /** Decodes and caches the thumbnails, at most 32 MB of them. */
    private val thumbnails = GifThumbnailLoader()

    /** Bounded memory cache (12 MB) for online GIPHY thumbnail bitmaps. */
    private val onlineThumbCache = object : LruCache<String, Bitmap>(ONLINE_THUMB_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val onlineThumbJobs = WeakHashMap<ImageView, Job>()

    /** Callback for GIF selection (tap). */
    var onGifSelected: ((Gif) -> Unit)? = null

    /** Callback for online GIPHY GIF selection (tap). */
    var onOnlineGifSelected: ((GiphyGif) -> Unit)? = null

    /** Callback for long-press preview. */
    var onGifLongPress: ((Gif, View) -> Unit)? = null

    /**
     * Pagination state callback.
     * @param needsPagination true if total items exceed ITEMS_PER_PAGE
     * @param currentPage 1-indexed page number
     * @param totalPages total number of pages
     */
    var onPaginationChanged: ((needsPagination: Boolean, currentPage: Int, totalPages: Int) -> Unit)? = null

    /**
     * Audit E-5: fired on the MAIN thread every time an async search/load actually lands,
     * with the query it belongs to and the result count. The "No results" indicator must
     * key off this — reading [getResultCount] synchronously after [search] returns the
     * PREVIOUS list's size (search debounces 150 ms and queries on IO), so the indicator
     * was always one query stale and effectively never showed.
     */
    var onResultsChanged: ((query: String, count: Int) -> Unit)? = null

    /**
     * Fired on the main thread when a tab or the default view starts loading: whatever the pane
     * says about the previous view ("No GIFs found") no longer holds. [onResultsChanged] follows.
     */
    var onLoadStarted: (() -> Unit)? = null

    init {
        recyclerView.layoutManager = GridLayoutManager(context, columns)
        recyclerView.adapter = adapter
        recyclerView.setHasFixedSize(true)
        recyclerView.itemAnimator = null // No animations for perf

        // Load GIPHY trending when enabled + key saved; otherwise offline default view.
        load {
            if (!tryLoadOnline(query = "")) {
                loadDefaultView()
            }
            onResultsChanged?.invoke("", getResultCount())
        }
    }

    /**
     * The grid's one load: whatever it was still loading is cancelled, so a slow page can never
     * land over the category or search asked for after it, nor the other way round.
     */
    private fun load(block: suspend CoroutineScope.() -> Unit) {
        searchJob?.cancel()
        searchJob = scope.launch(block = block)
    }

    /**
     * Recently-used view, falling back to "All" when there is no usage history yet.
     *
     * Audit E-4: the fallback must also MOVE [currentCategory] to ALL — the old init left
     * it at RECENTLY_USED while displaying the All list, so the next-page reload fetched
     * recently-used (empty on a fresh install) and blanked the grid.
     */
    private suspend fun loadDefaultView() {
        showingOnline = false
        currentCategory = GifCategory.RECENTLY_USED
        loadCategory(GifCategory.RECENTLY_USED)
        if (gifList.isEmpty()) {
            // No usage history yet — show all available GIFs
            currentCategory = GifCategory.ALL
            loadCategory(GifCategory.ALL)
        }
    }

    /**
     * Try loading GIPHY trending (when [query] is blank) or search results on IO.
     * Returns true when online results landed, false when GIPHY is off/unconfigured or failed
     * so the caller falls back cleanly to offline packs.
     */
    @SuppressLint("NotifyDataSetChanged")
    private suspend fun tryLoadOnline(query: String): Boolean {
        val prefs = try {
            DirectBootAwarePreferences.get_shared_preferences(context)
        } catch (_: Exception) {
            return false
        }
        if (!GiphyConfig.isReady(context, prefs)) return false
        val apiKey = withContext(Dispatchers.IO) { GiphyConfig.getApiKey(context) } ?: return false
        val results = try {
            withContext(Dispatchers.IO) {
                if (query.isBlank()) {
                    GiphyClient.trending(apiKey, ONLINE_ITEMS_PER_PAGE, 0)
                } else {
                    GiphyClient.search(apiKey, query, ONLINE_ITEMS_PER_PAGE, 0)
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("GifGridManager", "GIPHY load failed, falling back offline: ${e.message}")
            return false
        }
        if (results.isEmpty() && query.isBlank()) return false
        showingOnline = true
        onlineGifList = results
        totalItems = results.size
        withContext(Dispatchers.Main) {
            adapter.notifyDataSetChanged()
            recyclerView.scrollToPosition(0)
            notifyPagination()
        }
        return true
    }

    /**
     * Load GIFs for a specific category.
     */
    fun setCategory(category: GifCategory) {
        currentCategory = category
        currentSearchQuery = ""
        currentPage = 0
        totalItems = 0 // the new view has no pages until its count is known
        onLoadStarted?.invoke()
        load {
            if ((category == GifCategory.ALL || category == GifCategory.RECENTLY_USED) &&
                tryLoadOnline(query = "")
            ) {
                onResultsChanged?.invoke("", getResultCount())
                return@load
            }
            showingOnline = false
            loadCategory(category)
            // Not a search, so an earlier search's "No GIFs found" goes.
            onResultsChanged?.invoke("", gifList.size)
        }
    }

    /**
     * Search GIFs by query.
     */
    // notifyDataSetChanged is correct here: the entire gifList is swapped for a new page/
    // search result set (every item changes), so there is no meaningful granular delta.
    @SuppressLint("NotifyDataSetChanged")
    fun search(query: String) {
        currentSearchQuery = query
        currentPage = 0
        totalItems = 0 // the new view has no pages until its count is known
        // Not for a query: its message would blink with every key typed.
        if (query.isBlank()) onLoadStarted?.invoke()
        // The caller invokes this on every keystroke with no debounce. [load] cancels the
        // in-flight search so fast typing doesn't queue N full FTS passes behind
        // one SQLite connection (issue #152), and the delay coalesces keystrokes briefly.
        load {
            if (query.isBlank()) {
                currentPage = 0
                if (!tryLoadOnline(query = "")) {
                    loadDefaultView()
                }
            } else {
                val onlineReady = try {
                    val prefs = DirectBootAwarePreferences.get_shared_preferences(context)
                    GiphyConfig.isReady(context, prefs)
                } catch (_: Exception) {
                    false
                }
                delay(if (onlineReady) ONLINE_SEARCH_DEBOUNCE_MS else SEARCH_DEBOUNCE_MS)
                if (onlineReady && tryLoadOnline(query)) {
                    onResultsChanged?.invoke(query, getResultCount())
                    return@load
                }
                showingOnline = false
                val page = database.searchGifs(query, ITEMS_PER_PAGE, 0)
                // A partial first page IS the complete result set — skip the
                // second FTS traversal that countSearchResults would run.
                totalItems = if (page.size < ITEMS_PER_PAGE) page.size
                    else database.countSearchResults(query)
                gifList = page
                adapter.notifyDataSetChanged()
                recyclerView.scrollToPosition(0)
                notifyPagination()
            }
            // Audit E-5: report the landed result count for THIS query (main thread here).
            onResultsChanged?.invoke(query, getResultCount())
        }
    }

    /** Current result count on this page. */
    fun getResultCount(): Int = if (showingOnline) onlineGifList.size else gifList.size

    /** Navigate to next page. */
    fun nextPage() {
        if (!hasNextPage()) return
        currentPage++
        load { reloadCurrentView() }
    }

    /** Navigate to previous page. */
    fun previousPage() {
        if (currentPage <= 0) return
        currentPage--
        load { reloadCurrentView() }
    }

    fun hasNextPage(): Boolean = !showingOnline && (currentPage + 1) * ITEMS_PER_PAGE < totalItems
    fun hasPreviousPage(): Boolean = !showingOnline && currentPage > 0

    // notifyDataSetChanged is correct here: the entire gifList is swapped for a new category
    // page (every item changes), so there is no meaningful granular delta.
    @SuppressLint("NotifyDataSetChanged")
    private suspend fun loadCategory(category: GifCategory) {
        showingOnline = false
        totalItems = database.getCategoryCount(category)
        gifList = database.getGifsByCategory(category, ITEMS_PER_PAGE, currentPage * ITEMS_PER_PAGE)
        withContext(Dispatchers.Main) {
            adapter.notifyDataSetChanged()
            recyclerView.scrollToPosition(0)
            notifyPagination()
        }
    }

    /** Reload current view (category or search) at current page offset. */
    // notifyDataSetChanged is correct here: the entire gifList is swapped for a new page
    // (every item changes), so there is no meaningful granular delta.
    @SuppressLint("NotifyDataSetChanged")
    private suspend fun reloadCurrentView() {
        if (showingOnline) return
        if (currentSearchQuery.isNotBlank()) {
            gifList = database.searchGifs(currentSearchQuery, ITEMS_PER_PAGE, currentPage * ITEMS_PER_PAGE)
        } else {
            gifList = database.getGifsByCategory(currentCategory, ITEMS_PER_PAGE, currentPage * ITEMS_PER_PAGE)
        }
        withContext(Dispatchers.Main) {
            adapter.notifyDataSetChanged()
            recyclerView.scrollToPosition(0)
            notifyPagination()
        }
    }

    private fun notifyPagination() {
        val totalPages = getTotalPages()
        onPaginationChanged?.invoke(
            !showingOnline && totalItems > ITEMS_PER_PAGE,
            currentPage + 1,  // 1-indexed for display
            totalPages
        )
    }

    private fun getTotalPages(): Int {
        return if (totalItems <= 0) 1
        else (totalItems + ITEMS_PER_PAGE - 1) / ITEMS_PER_PAGE
    }

    /** A tap on [gif]'s cell: record the use, then hand it to [onGifSelected]. */
    internal fun select(gif: Gif) {
        // Not on this grid's scope: the callback closes the pane, which cancels it.
        database.recordGifUsageAsync(gif.id)
        onGifSelected?.invoke(gif)
    }

    private fun loadOnlineThumbnail(url: String, view: ImageView) {
        onlineThumbJobs.remove(view)?.cancel()
        thumbnails.clear(view)
        val cached = onlineThumbCache.get(url)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }
        view.setImageDrawable(null)
        onlineThumbJobs[view] = scope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                try {
                    val bytes = GiphyClient.downloadBytes(url) ?: return@withContext null
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } catch (_: Throwable) {
                    null
                }
            } ?: return@launch
            onlineThumbCache.put(url, bitmap)
            view.setImageBitmap(bitmap)
        }
    }

    /**
     * Free the grid when its pane closes (`KeyboardReceiver.releaseGifGrid`): cancel the loads
     * and searches, empty the thumbnail caches at once rather than when the collector finds
     * them, and detach the adapter so the recycled ImageViews let go
     * of their bitmaps. Safe to call more than once.
     */
    fun destroy() {
        scope.cancel()
        onlineThumbJobs.clear()
        onlineThumbCache.evictAll()
        thumbnails.clearAndShutdown()
        recyclerView.adapter = null
    }

    // ─────────────────────────────────────────────────────────────────────────
    //  RecyclerView Adapter + ViewHolder
    // ─────────────────────────────────────────────────────────────────────────

    private inner class GifViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val imageView: ImageView = itemView as ImageView

        init {
            itemView.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                if (showingOnline) {
                    val gif = onlineGifList.getOrNull(pos) ?: return@setOnClickListener
                    onOnlineGifSelected?.invoke(gif)
                } else {
                    val gif = gifList.getOrNull(pos) ?: return@setOnClickListener
                    select(gif)
                }
            }
            itemView.setOnLongClickListener { v ->
                if (showingOnline) return@setOnLongClickListener false
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                val gif = gifList.getOrNull(pos) ?: return@setOnLongClickListener false
                onGifLongPress?.invoke(gif, v)
                true
            }
        }

        fun bindOffline(gif: Gif) {
            onlineThumbJobs.remove(imageView)?.cancel()
            imageView.contentDescription = gif.getDisplayName()
            thumbnails.load(File(context.filesDir, gif.getThumbnailPath()), imageView)
        }

        fun bindOnline(gif: GiphyGif) {
            imageView.contentDescription = gif.title
            loadOnlineThumbnail(gif.previewUrl, imageView)
        }
    }

    private inner class GifRecyclerAdapter : RecyclerView.Adapter<GifViewHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GifViewHolder {
            val imageView = ImageView(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dpToPx(80)
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                adjustViewBounds = true
                isFocusable = true // API 26+ derives it from the click listener; minSdk is lower
                val pad = dpToPx(2)
                setPadding(pad, pad, pad, pad)
            }
            return GifViewHolder(imageView)
        }

        override fun onBindViewHolder(holder: GifViewHolder, position: Int) {
            if (showingOnline) {
                onlineGifList.getOrNull(position)?.let { holder.bindOnline(it) }
            } else {
                gifList.getOrNull(position)?.let { holder.bindOffline(it) }
            }
        }

        override fun getItemCount(): Int = if (showingOnline) onlineGifList.size else gifList.size

        override fun onViewRecycled(holder: GifViewHolder) {
            onlineThumbJobs.remove(holder.imageView)?.cancel()
            thumbnails.clear(holder.imageView)
        }
    }

    companion object {
        /** Items per page — matches clipboard pagination (100 items). */
        const val ITEMS_PER_PAGE = 100

        /** Items fetched per GIPHY trending/search request. */
        private const val ONLINE_ITEMS_PER_PAGE = 30

        /** Bounded in-memory cache for online GIPHY thumbnail bitmaps (12 MB). */
        private const val ONLINE_THUMB_CACHE_BYTES = 12 * 1024 * 1024

        /** Keystroke coalescing window for search-as-you-type (issue #152). */
        private const val SEARCH_DEBOUNCE_MS = 150L

        /** Slightly longer debounce for online GIPHY searches to save quota. */
        private const val ONLINE_SEARCH_DEBOUNCE_MS = 350L

        private fun dpToPx(dp: Int): Int {
            return (dp * android.content.res.Resources.getSystem().displayMetrics.density).toInt()
        }
    }
}
