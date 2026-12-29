package tribixbite.cleverkeys.gif

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * GIF pack lifecycle on the real `gifs_v5.db` ([GifDatabase]): two packs that share GIFs are
 * imported, browsed by category, and removed one at a time.
 *
 * Pack A holds GIFs 0–4 (0 and 1 Angry, 2–4 Love) with full animated files; pack B holds 3–6
 * (all Love), thumbnails only, so GIFs 3 and 4 belong to both. IDs start at [BASE_ID], clear of
 * real packs and of [GifDatabaseScaleInstrumentedTest]'s range; counts are taken as deltas so a
 * phone with its own packs installed passes too.
 *
 * Pinned:
 *  - An import registers the pack (installed list, name, size, GIF count) and reports only the
 *    rows it added: GIFs another pack already owns are not counted again.
 *  - Category browsing: per-category counts and pages, a GIF in two packs counted once, the
 *    All and Recent views routed to their own queries.
 *  - Removing a pack deletes only the GIFs no other pack holds, returns exactly those for
 *    thumbnail clean-up, and flags full files nobody else provides; their usage rows go too.
 *  - Removing the last pack that holds the shared GIFs deletes them.
 *  - A blank search returns nothing and counts zero.
 */
@RunWith(AndroidJUnit4::class)
class GifDatabasePackLifecycleInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: GifDatabase
    private val packFiles = mutableListOf<File>()

    private fun id(i: Int) = BASE_ID + i

    @Before
    fun setUp() {
        database = GifDatabase.getInstance(context)
        // A run interrupted before teardown leaves its packs behind; start clean.
        runBlocking {
            database.removePack(PACK_A)
            database.removePack(PACK_B)
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            database.removePack(PACK_A)
            database.removePack(PACK_B)
        }
        packFiles.forEach { it.delete() }
    }

    /** A pack.db in the schema [GifDatabase.importPack] reads, with [gifs] as index → category. */
    private fun buildPack(name: String, gifs: Map<Int, GifCategory>): File {
        val file = File(context.cacheDir, "$name.db").also { it.delete(); packFiles += it }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { pack ->
            pack.execSQL(
                """CREATE TABLE gifs (
                    gif_id INTEGER PRIMARY KEY, width INTEGER, height INTEGER,
                    duration_ms INTEGER, file_size INTEGER,
                    search_text TEXT, created_at INTEGER
                )"""
            )
            pack.execSQL("CREATE TABLE categories (category_id INTEGER PRIMARY KEY, name TEXT, icon TEXT, sort_order INTEGER)")
            pack.execSQL("CREATE TABLE gif_category_map (category_id INTEGER, gif_id INTEGER)")
            for ((i, category) in gifs) {
                pack.execSQL(
                    "INSERT INTO gifs VALUES (?, 320, 240, 1500, 2048, ?, 0)",
                    arrayOf(id(i), "lifecyclegif lcytoken$i"),
                )
                pack.execSQL("INSERT INTO gif_category_map VALUES (?, ?)", arrayOf(category.id, id(i)))
            }
        }
        return file
    }

    private val packAGifs = mapOf(
        0 to GifCategory.ANGER, 1 to GifCategory.ANGER,
        2 to GifCategory.LOVE, 3 to GifCategory.LOVE, 4 to GifCategory.LOVE,
    )
    private val packBGifs = mapOf(
        3 to GifCategory.LOVE, 4 to GifCategory.LOVE, 5 to GifCategory.LOVE, 6 to GifCategory.LOVE,
    )

    private suspend fun importA(): Int {
        val file = buildPack("lifecycle_pack_a", packAGifs)
        return database.importPack(file, PACK_A, "Lifecycle A", packAGifs.size, file.length(), hasFullGifs = true)
    }

    private suspend fun importB(): Int {
        val file = buildPack("lifecycle_pack_b", packBGifs)
        return database.importPack(file, PACK_B, "Lifecycle B", packBGifs.size, file.length(), hasFullGifs = false)
    }

    /** Our GIF indexes among [gifs], sorted. */
    private fun ours(gifs: List<Gif>): List<Int> =
        gifs.map { it.id }.filter { it in id(0)..id(99) }.map { (it - BASE_ID).toInt() }.sorted()

    @Test
    fun anImportRegistersThePackAndCountsOnlyTheRowsItAdded() = runBlocking {
        val totalBefore = database.getTotalGifCount()
        assertFalse(database.isPackInstalled(PACK_A))

        assertEquals("pack A adds all five", 5, importA())
        // GIFs 3 and 4 are pack A's rows already: pack B adds only 5 and 6.
        assertEquals("pack B adds only the GIFs nobody owned", 2, importB())

        assertEquals(totalBefore + 7, database.getTotalGifCount())
        assertTrue(database.isPackInstalled(PACK_A))
        assertTrue(database.isPackInstalled(PACK_B))
        val installed = database.getInstalledPacks().associateBy { it.packId }
        val a = installed.getValue(PACK_A)
        assertEquals("Lifecycle A", a.name)
        assertEquals(5, a.gifCount)
        assertEquals(packFiles[0].length(), a.sizeBytes)
        assertEquals("Lifecycle B", installed.getValue(PACK_B).name)
        assertEquals(4, installed.getValue(PACK_B).gifCount)
    }

    @Test
    fun categoriesCountAndPageTheImportedGifs() = runBlocking {
        val angerBefore = database.getCategoryCount(GifCategory.ANGER)
        val loveBefore = database.getCategoryCount(GifCategory.LOVE)
        val allBefore = database.getCategoryCount(GifCategory.ALL)
        importA()
        importB()

        assertEquals(angerBefore + 2, database.getCategoryCount(GifCategory.ANGER))
        // 2, 3, 4 from A and 5, 6 from B: the shared 3 and 4 are mapped once.
        assertEquals(loveBefore + 5, database.getCategoryCount(GifCategory.LOVE))
        assertEquals(allBefore + 7, database.getCategoryCount(GifCategory.ALL))

        val anger = database.getGifsByCategory(GifCategory.ANGER, limit = 10_000)
        assertEquals(listOf(0, 1), ours(anger))
        assertTrue(
            "a category page tags its rows with that category",
            anger.filter { it.id >= BASE_ID }.all { it.categories == listOf(GifCategory.ANGER) },
        )
        val love = database.getGifsByCategory(GifCategory.LOVE, limit = 10_000)
        assertEquals(listOf(2, 3, 4, 5, 6), ours(love))
        // The All view is every GIF, routed to getAllGifs.
        assertEquals(
            listOf(0, 1, 2, 3, 4, 5, 6),
            ours(database.getGifsByCategory(GifCategory.ALL, limit = allBefore + 7)),
        )

        // The single-GIF lookup resolves categories and keeps the row's dimensions.
        val gif = database.getGifById(id(2))
        assertNotNull(gif)
        assertEquals(listOf(GifCategory.LOVE), gif!!.categories)
        assertEquals(320, gif.width)
        assertEquals(240, gif.height)
        assertEquals(1500, gif.durationMs)
    }

    @Test
    fun theRecentViewListsUsedGifsMostRecentFirst() = runBlocking {
        importA()
        val recentBefore = database.getCategoryCount(GifCategory.RECENTLY_USED)

        database.recordGifUsage(id(1))
        Thread.sleep(20) // distinct last_used stamps
        database.recordGifUsage(id(3))

        assertEquals(recentBefore + 2, database.getCategoryCount(GifCategory.RECENTLY_USED))
        val recent = database.getGifsByCategory(GifCategory.RECENTLY_USED, limit = 2)
        assertEquals("the last used comes first", listOf(id(3), id(1)), recent.map { it.id })
    }

    /** Whose files a new pack must leave alone (pre-tag audit 2026-12-27, 3.4). */
    @Test
    fun theGifsHeldByOtherPacksFollowMembershipNotTheRowsOwner() = runBlocking {
        importA()
        importB()
        fun held(packId: String) = database.gifIdsHeldByOtherPacks(packId)
            .filter { it in id(0)..id(99) }.map { (it - BASE_ID).toInt() }.sorted()

        assertEquals(listOf(0, 1, 2, 3, 4), held(PACK_B))
        assertEquals(listOf(3, 4, 5, 6), held(PACK_A))
        database.removePack(PACK_A)
        // Rows 3 and 4 came with A, which is gone; B still holds them.
        assertEquals(listOf(3, 4, 5, 6), held("a new pack"))
    }

    @Test
    fun removingAPackKeepsTheGifsAnotherPackStillHolds() = runBlocking {
        importA()
        importB()
        database.recordGifUsage(id(0))
        val recentBefore = database.getCategoryCount(GifCategory.RECENTLY_USED)

        val result = database.removePack(PACK_A)

        assertEquals("only A's own GIFs lose their thumbnails", listOf(0, 1, 2),
            result.orphanedThumbIds.map { (it - BASE_ID).toInt() }.sorted())
        // B ships no full files, so every full file A provided goes, shared GIFs included.
        assertEquals(listOf(0, 1, 2, 3, 4), result.orphanedFullIds.map { (it - BASE_ID).toInt() }.sorted())

        assertFalse(database.isPackInstalled(PACK_A))
        assertTrue(database.isPackInstalled(PACK_B))
        assertNull(database.getGifById(id(0)))
        assertNull(database.getGifById(id(2)))
        assertNotNull("a GIF pack B still holds stays", database.getGifById(id(3)))
        assertEquals(listOf(3, 4, 5, 6), ours(database.getGifsByCategory(GifCategory.LOVE, limit = 10_000)))
        assertTrue(ours(database.getGifsByCategory(GifCategory.ANGER, limit = 10_000)).isEmpty())
        assertEquals("a removed GIF leaves Recent", recentBefore - 1, database.getCategoryCount(GifCategory.RECENTLY_USED))
        // The search index was rebuilt: a removed GIF's token finds nothing, a kept one is found.
        assertTrue(database.searchGifs("lcytoken0").isEmpty())
        assertEquals(listOf(id(4)), database.searchGifs("lcytoken4").map { it.id })
    }

    @Test
    fun removingTheLastPackThatHoldsASharedGifDeletesIt() = runBlocking {
        importA()
        importB()
        database.removePack(PACK_A)

        val result = database.removePack(PACK_B)

        assertEquals(listOf(3, 4, 5, 6), result.orphanedThumbIds.map { (it - BASE_ID).toInt() }.sorted())
        assertTrue("B provided no full files", result.orphanedFullIds.isEmpty())
        assertNull(database.getGifById(id(3)))
        assertEquals(0, database.countSearchResults("lifecyclegif"))
        assertTrue(database.getInstalledPacks().none { it.packId == PACK_A || it.packId == PACK_B })
    }

    @Test
    fun aBlankSearchFindsNothing() = runBlocking {
        importA()
        assertEquals(5, database.countSearchResults("lifecyclegif"))
        assertTrue(database.searchGifs("   ").isEmpty())
        assertEquals(0, database.countSearchResults(""))
    }

    companion object {
        private const val BASE_ID = 910_000_000L
        private const val PACK_A = "lifecycle-test-pack-a"
        private const val PACK_B = "lifecycle-test-pack-b"
    }

    /** Replacing a pack with its new version dropped the "recently used" of every GIF in it. */
    @Test
    fun aReplacementKeepsTheUsageOfTheGifsItBringsBack() = runBlocking {
        importA()
        database.recordGifUsage(id(0))
        Thread.sleep(20) // distinct last_used stamps
        database.recordGifUsage(id(3))
        val recentBefore = database.getCategoryCount(GifCategory.RECENTLY_USED)

        // The new version drops GIF 0 and adds GIF 7.
        val gifs = packAGifs - 0 + (7 to GifCategory.LOVE)
        val file = buildPack("lifecycle_pack_a2", gifs)
        val swap = database.swapInPack(file, PACK_A, "Lifecycle A", gifs.size, file.length(), hasFullGifs = true, replaceExisting = true) { true }

        assertTrue(swap.committed)
        assertEquals("only the dropped GIF leaves Recent", recentBefore - 1, database.getCategoryCount(GifCategory.RECENTLY_USED))
        assertEquals(listOf(3), ours(database.getGifsByCategory(GifCategory.RECENTLY_USED, limit = 10_000)))
    }
}
