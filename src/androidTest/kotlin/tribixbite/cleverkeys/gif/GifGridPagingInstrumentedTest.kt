package tribixbite.cleverkeys.gif

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.ClipboardEditTestActivity
import java.io.File

/**
 * The GIF grid's paging and category switch on a real [RecyclerView] in a window (coverage audit
 * 2026-12-09 row 34): [GifGridManager.nextPage] / [GifGridManager.previousPage] show the next and
 * previous [GifGridManager.ITEMS_PER_PAGE] GIFs of the category, with the page reported to the
 * page controls, and [GifGridManager.setCategory] shows the new category from its first page even
 * when the grid was on page 2 of the old one.
 *
 * Fixture: one synthetic pack imported through the real [GifDatabase.importPack] (as
 * [GifDatabaseScaleInstrumentedTest] does): 103 GIFs in Funny (two pages: 100 + 3) and 2 in Love,
 * rows only (a missing thumbnail binds an empty cell). The expected pages are the database's own
 * pages for the same category and offset, so another pack installed on a phone does not break
 * the test; the fixture makes them non-trivial (page 2 of Funny exists, Love fits on one page).
 *
 * The grid works on its own coroutine scope (database reads on IO); every step waits until that
 * scope has no running child, so a step's view is read after it has landed.
 */
@RunWith(AndroidJUnit4::class)
class GifGridPagingInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val targetContext = instrumentation.targetContext
    private lateinit var database: GifDatabase
    private lateinit var packDbFile: File

    /** Every `onPaginationChanged` call: (needsPagination, 1-based page, total pages). */
    private val pagination = mutableListOf<Triple<Boolean, Int, Int>>()

    @Before
    fun setUp() {
        database = GifDatabase.getInstance(targetContext)
        packDbFile = File(targetContext.cacheDir, "grid_paging_test_pack.db")
        packDbFile.delete()
        buildPack()
        runBlocking {
            database.removePack(PACK_ID)
            val imported = database.importPack(
                packDbFile = packDbFile,
                packId = PACK_ID,
                packName = "Grid Paging Test Pack",
                gifCount = FUNNY + LOVE,
                sizeBytes = packDbFile.length(),
                hasFullGifs = false,
            )
            assertEquals("the synthetic pack is imported", FUNNY + LOVE, imported)
        }
    }

    @After
    fun tearDown() {
        runBlocking { database.removePack(PACK_ID) }
        packDbFile.delete()
    }

    /** A pack.db with the schema importPack reads: FUNNY GIFs in Funny, then LOVE in Love. */
    private fun buildPack() {
        SQLiteDatabase.openOrCreateDatabase(packDbFile, null).use { pack ->
            pack.execSQL(
                """CREATE TABLE gifs (
                    gif_id INTEGER PRIMARY KEY, width INTEGER, height INTEGER,
                    duration_ms INTEGER, file_size INTEGER,
                    search_text TEXT, created_at INTEGER
                )"""
            )
            pack.execSQL("CREATE TABLE categories (category_id INTEGER PRIMARY KEY, name TEXT, icon TEXT, sort_order INTEGER)")
            pack.execSQL("CREATE TABLE gif_category_map (category_id INTEGER, gif_id INTEGER)")
            pack.beginTransaction()
            try {
                for (i in 0 until FUNNY + LOVE) {
                    val id = BASE_ID + i
                    val category = if (i < FUNNY) GifCategory.AMUSEMENT else GifCategory.LOVE
                    pack.execSQL("INSERT INTO gifs VALUES (?, 200, 200, 1000, 4096, ?, 0)", arrayOf(id, "gridpaging token$i"))
                    pack.execSQL("INSERT INTO gif_category_map VALUES (?, ?)", arrayOf(category.id, id))
                }
                pack.setTransactionSuccessful()
            } finally {
                pack.endTransaction()
            }
        }
    }

    private fun field(grid: GifGridManager, name: String): Any? =
        GifGridManager::class.java.getDeclaredField(name).apply { isAccessible = true }.get(grid)

    /** The GIF ids the grid's adapter is showing, read on the main thread. */
    @Suppress("UNCHECKED_CAST")
    private fun shownIds(grid: GifGridManager): List<Long> {
        var ids: List<Long> = emptyList()
        instrumentation.runOnMainSync { ids = (field(grid, "gifList") as List<Gif>).map { it.id } }
        return ids
    }

    /** Waits until no coroutine of the grid's scope is running (its last load has landed). */
    private fun awaitIdle(grid: GifGridManager, what: String) {
        val job = (field(grid, "scope") as CoroutineScope).coroutineContext[Job]!!
        val deadline = SystemClock.uptimeMillis() + 10_000L
        while (SystemClock.uptimeMillis() < deadline) {
            var idle = false
            instrumentation.runOnMainSync { idle = job.children.none { it.isActive } }
            if (idle) {
                instrumentation.waitForIdleSync()
                return
            }
            Thread.sleep(50L)
        }
        throw AssertionError("the GIF grid never finished loading: $what")
    }

    private fun page(category: GifCategory, page: Int): List<Long> = runBlocking {
        database.getGifsByCategory(category, GifGridManager.ITEMS_PER_PAGE, page * GifGridManager.ITEMS_PER_PAGE).map { it.id }
    }

    private fun pages(category: GifCategory): Int = runBlocking {
        val count = database.getCategoryCount(category)
        if (count <= 0) 1 else (count + GifGridManager.ITEMS_PER_PAGE - 1) / GifGridManager.ITEMS_PER_PAGE
    }

    /** The adapter's item count, read on the main thread. */
    private fun adapterCount(recycler: RecyclerView): Int {
        var n = -1
        instrumentation.runOnMainSync { n = recycler.adapter?.itemCount ?: -1 }
        return n
    }

    @Test
    fun theGridPagesThroughACategoryAndASwitchShowsTheNewCategoryFromItsFirstPage() {
        val funny1 = page(GifCategory.AMUSEMENT, 0)
        val funny2 = page(GifCategory.AMUSEMENT, 1)
        val love1 = page(GifCategory.LOVE, 0)
        val funnyPages = pages(GifCategory.AMUSEMENT)
        // The fixture gives the steps something to tell apart.
        assertEquals("Funny's first page is full", GifGridManager.ITEMS_PER_PAGE, funny1.size)
        assertTrue("Funny has a second page", funny2.isNotEmpty())
        assertTrue("Funny's pages are disjoint", funny1.intersect(funny2.toSet()).isEmpty())
        assertTrue("Love has GIFs", love1.isNotEmpty())
        assertTrue("Love and Funny's second page differ", love1 != funny2)

        ActivityScenario.launch(ClipboardEditTestActivity::class.java).use { scenario ->
            lateinit var recycler: RecyclerView
            lateinit var grid: GifGridManager
            scenario.onActivity { activity ->
                recycler = RecyclerView(activity)
                activity.setContentView(recycler)
                grid = GifGridManager(activity, recycler, columns = 3)
                grid.onPaginationChanged = { needs, current, total -> pagination += Triple(needs, current, total) }
            }
            try {
                awaitIdle(grid, "the default view")

                instrumentation.runOnMainSync { grid.setCategory(GifCategory.AMUSEMENT) }
                awaitIdle(grid, "Funny")
                assertEquals("Funny page 1 in the grid", funny1, shownIds(grid))
                assertEquals("adapter items on Funny page 1", funny1.size, adapterCount(recycler))
                assertEquals("page controls on Funny page 1", Triple(true, 1, funnyPages), pagination.last())
                var bound = 0
                instrumentation.runOnMainSync { bound = recycler.childCount }
                assertTrue("the RecyclerView laid out cells ($bound)", bound > 0)

                instrumentation.runOnMainSync { grid.nextPage() }
                awaitIdle(grid, "Funny page 2")
                assertEquals("Funny page 2 in the grid", funny2, shownIds(grid))
                assertEquals("adapter items on Funny page 2", funny2.size, adapterCount(recycler))
                assertEquals("page controls on Funny page 2", Triple(true, 2, funnyPages), pagination.last())

                instrumentation.runOnMainSync { grid.previousPage() }
                awaitIdle(grid, "back to Funny page 1")
                assertEquals("Funny page 1 again", funny1, shownIds(grid))
                assertEquals("page controls back on page 1", Triple(true, 1, funnyPages), pagination.last())

                // From page 2 of Funny, switch to Love: Love's FIRST page, not its (empty) second.
                instrumentation.runOnMainSync { grid.nextPage() }
                awaitIdle(grid, "Funny page 2 before the switch")
                instrumentation.runOnMainSync { grid.setCategory(GifCategory.LOVE) }
                awaitIdle(grid, "Love")
                assertEquals("Love page 1 after the switch from Funny page 2", love1, shownIds(grid))
                assertEquals("adapter items on Love", love1.size, adapterCount(recycler))
                assertEquals("page controls on Love", Triple(pages(GifCategory.LOVE) > 1, 1, pages(GifCategory.LOVE)), pagination.last())

                // An empty search, then a tab as the pane does it (the search box is cleared first):
                // the last result reported is the category's, so "No GIFs found" goes; each cell
                // says which GIF it is (audit 2026-12-24).
                val results = mutableListOf<Pair<String, Int>>()
                instrumentation.runOnMainSync {
                    grid.onResultsChanged = { query, count -> results += query to count }
                    grid.search("zzqqxxnosuchgif")
                }
                awaitIdle(grid, "an empty search")
                assertEquals("the empty search", "zzqqxxnosuchgif" to 0, results.last())
                instrumentation.runOnMainSync {
                    grid.search("")
                    grid.setCategory(GifCategory.LOVE)
                }
                awaitIdle(grid, "Love after the search")
                assertEquals("the category's result", "" to love1.size, results.last())
                var unnamed = -1
                instrumentation.runOnMainSync {
                    unnamed = (0 until recycler.childCount).count { i -> recycler.getChildAt(i).let { it.contentDescription.isNullOrBlank() || !it.isFocusable } }
                }
                assertEquals("cells without a name or focus", 0, unnamed)
            } finally {
                instrumentation.runOnMainSync { grid.destroy() }
            }
        }
    }

    /**
     * The grid's thumbnails without an image library (audit 2026-12-24, M-63): a real WebP on disk
     * is decoded at 200 px on its shorter side, a damaged one leaves its cell empty, and a second
     * bind of the same GIF is served from memory.
     */
    @Test
    fun theGridShowsRealWebpThumbnailsAndSkipsADamagedOne() {
        val (good, damaged) = runBlocking { database.getGifsByCategory(GifCategory.LOVE, 100, 0) }
            .filter { it.id in BASE_ID until BASE_ID + FUNNY + LOVE }
            .let { love -> assertEquals("the fixture's Love GIFs", LOVE, love.size); love[0] to love[1] }
        val goodFile = File(targetContext.filesDir, good.getThumbnailPath())
        val damagedFile = File(targetContext.filesDir, damaged.getThumbnailPath())
        try {
            goodFile.parentFile!!.mkdirs()
            damagedFile.parentFile!!.mkdirs()
            val source = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            @Suppress("DEPRECATION") // WEBP_LOSSY needs API 30; minSdk is 24
            goodFile.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.WEBP, 90, it)) }
            damagedFile.writeBytes(goodFile.readBytes().copyOf(20))

            ActivityScenario.launch(ClipboardEditTestActivity::class.java).use { scenario ->
                lateinit var loader: GifThumbnailLoader
                lateinit var goodView: ImageView
                lateinit var damagedView: ImageView
                scenario.onActivity { activity ->
                    loader = GifThumbnailLoader()
                    goodView = ImageView(activity)
                    damagedView = ImageView(activity)
                    loader.load(goodFile, goodView)
                    loader.load(damagedFile, damagedView)
                }
                val job = (GifThumbnailLoader::class.java.getDeclaredField("scope").apply { isAccessible = true }
                    .get(loader) as CoroutineScope).coroutineContext[Job]!!
                val deadline = SystemClock.uptimeMillis() + 10_000L
                while (job.children.any { it.isActive }) {
                    assertTrue("the thumbnails never finished loading", SystemClock.uptimeMillis() < deadline)
                    Thread.sleep(20L)
                }
                scenario.onActivity { activity ->
                    val shown = (goodView.drawable as BitmapDrawable).bitmap
                    assertEquals("800x600 at 200 px on the shorter side", 267 to 200, shown.width to shown.height)
                    val pixel = shown.copy(Bitmap.Config.ARGB_8888, false).getPixel(100, 100)
                    assertTrue("the image is the red one: ${Integer.toHexString(pixel)}", Color.red(pixel) > 200 && Color.blue(pixel) < 60)
                    // A software canvas (a screenshot, an unaccelerated window) throws on a hardware bitmap.
                    val software = Bitmap.createBitmap(267, 200, Bitmap.Config.ARGB_8888)
                    goodView.drawable.apply { setBounds(0, 0, 267, 200) }.draw(android.graphics.Canvas(software))
                    assertTrue("drawn on a software canvas", Color.red(software.getPixel(100, 100)) > 200)
                    assertEquals("a damaged file leaves the cell empty", null, damagedView.drawable)
                    val again = ImageView(activity)
                    loader.load(goodFile, again)
                    assertTrue("a second bind is served from memory at once", (again.drawable as BitmapDrawable).bitmap === shown)
                    loader.clearAndShutdown()
                }

                // And through the grid itself.
                lateinit var recycler: RecyclerView
                lateinit var grid: GifGridManager
                scenario.onActivity { activity ->
                    recycler = RecyclerView(activity)
                    activity.setContentView(recycler)
                    grid = GifGridManager(activity, recycler, columns = 3)
                }
                try {
                    awaitIdle(grid, "the default view")
                    instrumentation.runOnMainSync { grid.setCategory(GifCategory.LOVE) }
                    awaitIdle(grid, "Love")
                    val position = shownIds(grid).indexOf(good.id)
                    val until = SystemClock.uptimeMillis() + 10_000L
                    var drawable: Drawable? = null
                    while (drawable == null && SystemClock.uptimeMillis() < until) {
                        instrumentation.runOnMainSync {
                            recycler.scrollToPosition(position)
                            drawable = recycler.findViewHolderForAdapterPosition(position)?.itemView?.let(::firstImage)?.drawable
                        }
                        Thread.sleep(50L)
                    }
                    assertTrue("the grid's cell shows the thumbnail", drawable is BitmapDrawable)
                } finally {
                    instrumentation.runOnMainSync { grid.destroy() }
                }
            }
        } finally {
            goodFile.delete()
            damagedFile.delete()
        }
    }

    private fun firstImage(view: View): ImageView? = when (view) {
        is ImageView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { firstImage(view.getChildAt(it)) }
        else -> null
    }

    private companion object {
        const val PACK_ID = "grid-paging-test-pack"

        /** High ids, clear of any real pack on a phone and of the scale test's 900_000_000 range. */
        const val BASE_ID = 910_000_000L

        /** Funny GIFs: one full page and 3 on the second. */
        const val FUNNY = GifGridManager.ITEMS_PER_PAGE + 3

        /** Love GIFs: one short page. */
        const val LOVE = 2
    }
}
