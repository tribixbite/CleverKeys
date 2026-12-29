package tribixbite.cleverkeys.gif

import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.recyclerview.widget.RecyclerView
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkClass
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

/**
 * [GifGridManager] against the GIF pane's own call sequences (audit 2026-12-24):
 *  - a tap closes the pane, and with it the grid, before control returns to the grid; the tapped
 *    GIF must still be recorded as recently used;
 *  - a category tab clears the search box and then switches category; "No GIFs found" of the
 *    search before it must go, or it covers the category's GIFs.
 *
 * Mock tier: the manager's constructor needs a real RecyclerView, so it is
 * allocated with Objenesis and its fields set. "Main" is a queue the test runs, as a Looper would:
 * nothing launched on it runs inside the call that launched it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GifGridManagerCallbacksTest {

    /** The main thread: runs what was posted only when the test says so. */
    private class QueueDispatcher : CoroutineDispatcher() {
        val queue = LinkedBlockingQueue<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.put(block) }
    }

    private val main = QueueDispatcher()
    private val scope = CoroutineScope(main + SupervisorJob())
    private val gif = Gif(id = 42, width = 200, height = 200, searchText = "cat dance x1")

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        Dispatchers.setMain(main)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkAll()
    }

    private fun Any.setField(name: String, value: Any?) {
        javaClass.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    }

    private fun grid(database: GifDatabase): GifGridManager =
        ObjenesisStd().newInstance(GifGridManager::class.java).apply {
            mayRecordUse = { true }
            setField("database", database)
            setField("scope", scope)
            setField("recyclerView", mockk<RecyclerView>(relaxed = true))
            setField("thumbnails", mockk<GifThumbnailLoader>(relaxed = true))
            setField("adapter", mockkClass(Class.forName(GifGridManager::class.java.name + "\$GifRecyclerAdapter").kotlin, relaxed = true))
            setField("gifList", emptyList<Gif>())
            setField("currentCategory", GifCategory.ALL)
            setField("currentSearchQuery", "")
        }

    /** Run the main queue until no coroutine of the grid is left. */
    private fun runMainUntilIdle() {
        val deadline = System.currentTimeMillis() + 5_000
        while (scope.coroutineContext[Job]!!.children.any()) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("the grid never went idle")
            main.queue.poll(20, TimeUnit.MILLISECONDS)?.run()
        }
    }

    @Test
    fun aTapIsRecordedAsUsedAlthoughItClosesTheGrid() {
        val db = mockk<SQLiteDatabase>(relaxed = true)
        val database = ObjenesisStd().newInstance(GifDatabase::class.java)
        database.setField("dbHelper", mockk<GifDatabaseHelper> { every { writableDatabase } returns db })
        val grid = grid(database)
        // KeyboardReceiver: insert the GIF, then SWITCH_BACK_GIF, which destroys the grid.
        val chosen = mutableListOf<Long>()
        grid.onGifSelected = { chosen += it.id; grid.destroy() }

        grid.select(gif)
        while (true) (main.queue.poll() ?: break).run()

        assertThat(chosen).containsExactly(42L)
        verify(timeout = 3_000, exactly = 1) {
            db.execSQL(match { it.startsWith("INSERT OR IGNORE INTO gif_usage") }, match { it[0] == 42L })
        }
        verify(timeout = 3_000, exactly = 1) { db.setTransactionSuccessful() }
    }

    /** Pre-tag audit 2026-12-27, 3.5: "recently used" took GIFs sent from an incognito field too. */
    @Test
    fun aTapInAPrivateFieldIsNotRecorded() {
        val database = mockk<GifDatabase>(relaxed = true)
        val grid = grid(database)
        grid.mayRecordUse = { false }
        val chosen = mutableListOf<Long>()
        grid.onGifSelected = { chosen += it.id }

        grid.select(gif)

        assertThat(chosen).containsExactly(42L)
        verify(exactly = 0) { database.recordGifUsageAsync(any()) }
    }

    @Test
    fun aCategoryTabAfterAnEmptySearchHidesNoGifsFound() {
        val database = mockk<GifDatabase>()
        coEvery { database.searchGifs(any(), any(), any()) } returns emptyList()
        coEvery { database.getCategoryCount(any()) } returns 1
        coEvery { database.getGifsByCategory(any(), any(), any()) } returns listOf(gif)
        val grid = grid(database)
        // The pane's rule for the overlay (KeyboardReceiver).
        var overlay = false
        grid.onResultsChanged = { query, count -> overlay = query.isNotEmpty() && count == 0 }

        grid.search("zzzz")
        runMainUntilIdle()
        assertWithMessage("the overlay after a search with no results").that(overlay).isTrue()

        grid.search("") // the tab clears the search box first
        grid.setCategory(GifCategory.AMUSEMENT)
        runMainUntilIdle()
        assertWithMessage("GIFs loaded").that(grid.getResultCount()).isEqualTo(1)
        assertWithMessage("the overlay over the category's GIFs").that(overlay).isFalse()
    }

    /** Typing right after a tab: the tab's load must not land over the search and hide its message. */
    @Test
    fun aSearchRightAfterATabWins() {
        val database = mockk<GifDatabase>()
        coEvery { database.searchGifs(any(), any(), any()) } returns emptyList()
        coEvery { database.getCategoryCount(any()) } coAnswers { kotlinx.coroutines.delay(400); 1 }
        coEvery { database.getGifsByCategory(any(), any(), any()) } returns listOf(gif)
        val grid = grid(database)
        var overlay = false
        grid.onResultsChanged = { query, count -> overlay = query.isNotEmpty() && count == 0 }

        grid.setCategory(GifCategory.AMUSEMENT)
        main.queue.poll(1, TimeUnit.SECONDS)?.run() // the tab's load is under way
        grid.search("zzzz")
        runMainUntilIdle()
        assertThat(grid.getResultCount()).isEqualTo(0)
        assertThat(overlay).isTrue()
    }

    /** A page still loading when a tab is tapped: it must not land over the category's GIFs. */
    @Test
    fun aCategoryTabWinsOverAPageStillLoading() {
        val database = mockk<GifDatabase>()
        coEvery { database.getCategoryCount(any()) } returns 1
        coEvery { database.getGifsByCategory(GifCategory.ALL, any(), any()) } coAnswers {
            kotlinx.coroutines.delay(400)
            List(100) { gif.copy(id = 1_000L + it) }
        }
        coEvery { database.getGifsByCategory(GifCategory.AMUSEMENT, any(), any()) } returns listOf(gif)
        val grid = grid(database)
        grid.setField("totalItems", 250)

        grid.nextPage()
        main.queue.poll(1, TimeUnit.SECONDS)?.run() // the page's load is under way
        grid.setCategory(GifCategory.AMUSEMENT)
        runMainUntilIdle()
        assertWithMessage("GIFs shown").that(grid.getResultCount()).isEqualTo(1)
    }

    /** An empty tab is reported as empty, but never while it is still loading. */
    @Test
    fun aTabSaysItIsLoadingBeforeItsResultLands() {
        val database = mockk<GifDatabase>()
        coEvery { database.getCategoryCount(any()) } returns 0
        coEvery { database.getGifsByCategory(any(), any(), any()) } returns emptyList()
        val grid = grid(database)
        val events = mutableListOf<String>()
        grid.onLoadStarted = { events += "loading" }
        grid.onResultsChanged = { query, count -> events += "'$query' $count" }

        grid.setCategory(GifCategory.AMUSEMENT)
        assertWithMessage("at once").that(events).containsExactly("loading")
        runMainUntilIdle()
        assertThat(events).containsExactly("loading", "'' 0").inOrder()

        events.clear()
        grid.search("") // a cleared search loads the default view
        assertWithMessage("a cleared search, at once").that(events).containsExactly("loading")
        runMainUntilIdle()
        assertThat(events).containsExactly("loading", "'' 0").inOrder()
    }
}
