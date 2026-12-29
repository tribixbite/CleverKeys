package tribixbite.cleverkeys.gif

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.*
import java.io.File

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

    /** Callback for GIF selection (tap). */
    var onGifSelected: ((Gif) -> Unit)? = null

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

        // Load recently used on init, fall back to "All" if empty
        load {
            loadDefaultView()
            onResultsChanged?.invoke("", gifList.size)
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
        currentCategory = GifCategory.RECENTLY_USED
        loadCategory(GifCategory.RECENTLY_USED)
        if (gifList.isEmpty()) {
            // No usage history yet — show all available GIFs
            currentCategory = GifCategory.ALL
            loadCategory(GifCategory.ALL)
        }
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
                // Audit E-4: a cleared search restores the DEFAULT view (recent, falling
                // back to All + category tracking) — the old bare recently-used load
                // emptied the grid on any install without usage history. loadDefaultView
                // notifies adapter/pagination itself.
                currentPage = 0
                loadDefaultView()
            } else {
                delay(SEARCH_DEBOUNCE_MS) // cancelled by the next keystroke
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
            onResultsChanged?.invoke(query, gifList.size)
        }
    }

    /** Current result count on this page. */
    fun getResultCount(): Int = gifList.size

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

    fun hasNextPage(): Boolean = (currentPage + 1) * ITEMS_PER_PAGE < totalItems
    fun hasPreviousPage(): Boolean = currentPage > 0

    // notifyDataSetChanged is correct here: the entire gifList is swapped for a new category
    // page (every item changes), so there is no meaningful granular delta.
    @SuppressLint("NotifyDataSetChanged")
    private suspend fun loadCategory(category: GifCategory) {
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
            totalItems > ITEMS_PER_PAGE,
            currentPage + 1,  // 1-indexed for display
            totalPages
        )
    }

    private fun getTotalPages(): Int {
        return if (totalItems <= 0) 1
        else (totalItems + ITEMS_PER_PAGE - 1) / ITEMS_PER_PAGE
    }

    /** Whether a use may be remembered: not in a password or incognito field ([LearningGate.fieldMayRecordUse]). */
    var mayRecordUse: () -> Boolean = { true }

    /** A tap on [gif]'s cell: record the use ([mayRecordUse]), then hand it to [onGifSelected]. */
    internal fun select(gif: Gif) {
        // Not on this grid's scope: the callback closes the pane, which cancels it.
        if (mayRecordUse()) database.recordGifUsageAsync(gif.id)
        onGifSelected?.invoke(gif)
    }

    /**
     * Free the grid when its pane closes (`KeyboardReceiver.releaseGifGrid`): cancel the loads
     * and searches, empty the 32 MB thumbnail cache at once rather than when the collector finds
     * it, and detach the adapter so the recycled ImageViews let go
     * of their bitmaps. Safe to call more than once.
     */
    fun destroy() {
        scope.cancel()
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
                val gif = gifList.getOrNull(pos) ?: return@setOnClickListener
                select(gif)
            }
            itemView.setOnLongClickListener { v ->
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                val gif = gifList.getOrNull(pos) ?: return@setOnLongClickListener false
                onGifLongPress?.invoke(gif, v)
                true
            }
        }

        fun bind(gif: Gif) {
            imageView.contentDescription = gif.getDisplayName()
            thumbnails.load(File(context.filesDir, gif.getThumbnailPath()), imageView)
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
            gifList.getOrNull(position)?.let { holder.bind(it) }
        }

        override fun getItemCount(): Int = gifList.size

        override fun onViewRecycled(holder: GifViewHolder) {
            thumbnails.clear(holder.imageView)
        }
    }

    companion object {
        /** Items per page — matches clipboard pagination (100 items). */
        const val ITEMS_PER_PAGE = 100

        /** Keystroke coalescing window for search-as-you-type (issue #152). */
        private const val SEARCH_DEBOUNCE_MS = 150L

        private fun dpToPx(dp: Int): Int {
            return (dp * android.content.res.Resources.getSystem().displayMetrics.density).toInt()
        }
    }
}
