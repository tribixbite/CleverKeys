package tribixbite.cleverkeys.gif

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What a GIF database schema change does to imported packs (test-coverage audit 2026-12-09,
 * row 22). CHARACTERISATION tests: they pin today's behaviour so a change to it is deliberate.
 *
 * - [GifDatabaseHelper.onUpgrade] drops all eight tables and recreates them empty: every
 *   imported pack's rows (installed_packs, packs, gifs, memberships, usage) are lost on any
 *   future `DATABASE_VERSION` bump, and nothing deletes the pack's files under
 *   `filesDir/gifs/` (thumbnails, cached full GIFs), which stay on disk unreferenced until the
 *   user runs "remove all GIF data". The user has to re-import every pack. A version bump
 *   needs a real migration instead, or this test (and the user's packs) changes with it.
 * - Neither GIF helper overrides `onDowngrade`: a NEWER file is refused on open
 *   (SQLiteException) and left as it was. The file name carries the version (`gifs_v5.db`), so
 *   an older APK opens its own file rather than this one unless a bump keeps the name.
 *
 * The production helper's file name is fixed, so [Delegating] opens a scratch file and hands
 * create / upgrade / open to a [GifDatabaseHelper] instance (constructing it opens nothing).
 *
 * androidTest: runs on the GitHub emulator job / the LAN phones.
 */
@RunWith(AndroidJUnit4::class)
class GifDatabaseSchemaChangeInstrumentedTest {

    private lateinit var context: Context
    private lateinit var production: GifDatabaseHelper
    private val files = mutableListOf<String>()

    private class Delegating(
        ctx: Context, name: String, version: Int, private val production: GifDatabaseHelper,
    ) : SQLiteOpenHelper(ctx, name, null, version) {
        override fun onCreate(db: SQLiteDatabase) = production.onCreate(db)
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
            production.onUpgrade(db, oldVersion, newVersion)
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
            production.onDowngrade(db, oldVersion, newVersion)
        override fun onOpen(db: SQLiteDatabase) = production.onOpen(db)
    }

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        production = GifDatabaseHelper(context)
    }

    @After
    fun tearDown() {
        files.forEach { context.deleteDatabase(it) }
    }

    private fun newFile(): String =
        "gif_schema_${System.nanoTime()}.db".also { context.deleteDatabase(it); files += it }

    private fun SQLiteDatabase.count(table: String): Long =
        rawQuery("SELECT COUNT(*) FROM $table", null).use { it.moveToFirst(); it.getLong(0) }

    /** One installed pack with one GIF, as an import leaves it. */
    private fun SQLiteDatabase.importOnePack() {
        insertOrThrow("packs", null, ContentValues().apply { put("pack_id", 7); put("name", "cats"); put("gif_count", 1) })
        insertOrThrow("installed_packs", null, ContentValues().apply {
            put("pack_id", "cats"); put("name", "Cats"); put("gif_count", 1); put("installed_at", 1L); put("size_bytes", 2048L)
        })
        insertOrThrow("gifs", null, ContentValues().apply {
            put("gif_id", 42L); put("width", 100); put("height", 80); put("pack_id", 7); put("search_text", "cat")
        })
        insertOrThrow("gif_pack_membership", null, ContentValues().apply {
            put("gif_id", 42L); put("pack_id", "cats"); put("has_full_gif", 1)
        })
        insertOrThrow("gif_usage", null, ContentValues().apply { put("gif_id", 42L); put("use_count", 3) })
    }

    private val packTables = listOf("packs", "installed_packs", "gifs", "gif_pack_membership", "gif_usage")

    @Test
    fun aVersionBumpDropsEveryImportedPack() {
        val name = newFile()
        val current = GifDatabase.DATABASE_VERSION
        Delegating(context, name, current, production).writableDatabase.use { d ->
            d.importOnePack()
            for (table in packTables) assertEquals("$table filled before the bump", 1L, d.count(table))
        }

        Delegating(context, name, current + 1, production).writableDatabase.use { d ->
            assertEquals(current + 1, d.version)
            // The schema is back (the keyboard keeps working) but every pack row is gone.
            for (table in packTables) assertEquals("$table after the bump", 0L, d.count(table))
            assertTrue("default categories are recreated", d.count("categories") > 0)
        }
    }

    @Test
    fun aNewerGifDatabaseIsRefusedAndLeftIntact() {
        val name = newFile()
        val current = GifDatabase.DATABASE_VERSION
        Delegating(context, name, current + 1, production).writableDatabase.use { it.importOnePack() }

        try {
            Delegating(context, name, current, production).writableDatabase.close()
            fail("opening a newer GIF database should be refused")
        } catch (expected: SQLiteException) {
            assertTrue(expected.message.orEmpty(), expected.message.orEmpty().contains("downgrade", ignoreCase = true))
        }

        Delegating(context, name, current + 1, production).writableDatabase.use { d ->
            assertEquals("the pack survives the refused open", 1L, d.count("installed_packs"))
        }
    }
}
