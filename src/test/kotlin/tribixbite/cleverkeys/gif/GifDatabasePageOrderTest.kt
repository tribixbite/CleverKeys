package tribixbite.cleverkeys.gif

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd

/**
 * Every GIF list is read a page at a time (LIMIT/OFFSET), and SQLite promises no row order without
 * ORDER BY: a page could repeat or skip GIFs of the page before it. Each paged query must sort, and
 * end on the unique `gif_id` so equal keys (two GIFs used in one millisecond) keep one order too.
 *
 * Mock tier: the SQL [GifDatabase] hands to SQLite; its rows are checked by
 * `GifGridPagingInstrumentedTest`.
 */
class GifDatabasePageOrderTest {

    private val queries = mutableListOf<String>()
    private val arguments = mutableListOf<List<String>>()
    private lateinit var database: GifDatabase

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>()) } returns 0
        val db = mockk<SQLiteDatabase>()
        every { db.rawQuery(any(), any()) } answers {
            queries += firstArg<String>()
            arguments += secondArg<Array<String>?>().orEmpty().toList()
            mockk<Cursor>(relaxed = true) // no rows
        }
        database = ObjenesisStd().newInstance(GifDatabase::class.java)
        GifDatabase::class.java.getDeclaredField("dbHelper").apply { isAccessible = true }
            .set(database, mockk<GifDatabaseHelper> { every { readableDatabase } returns db })
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun everyPagedListIsInOneFixedOrder() {
        runBlocking {
            database.searchGifs("cat", 100, 100)
            for (category in listOf(GifCategory.ALL, GifCategory.RECENTLY_USED, GifCategory.AMUSEMENT)) {
                database.getGifsByCategory(category, 100, 100)
            }
        }
        val paged = queries.filter { "OFFSET" in it }
        assertWithMessage("paged queries").that(paged).hasSize(4)
        for (sql in paged) {
            val order = sql.substringAfter("ORDER BY", "").substringBefore("LIMIT").trim()
            assertWithMessage("the order of: $sql").that(order).endsWith("g.gif_id")
        }
    }

    /** MATCH leaves common words out ([GifFtsSanitizerTest]); the order still prefers GIFs that hold them. */
    @Test
    fun commonWordsCountForTheOrderOfASearchOnly() {
        runBlocking { database.searchGifs("oh no", 100, 0) }
        assertWithMessage("search arguments").that(arguments)
            .containsExactly(listOf("oh*", "% oh %", "% no %", "100", "0"))
    }
}
