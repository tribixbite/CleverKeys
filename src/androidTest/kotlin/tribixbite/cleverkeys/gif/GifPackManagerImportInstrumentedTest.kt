package tribixbite.cleverkeys.gif

import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.PackImportFailure
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * `GifPackManager.importPackFromUri` on the real `gifs_v5.db` and files dir (coverage audit
 * 2026-12-09 row 5): a pack ZIP built the way `tools/gif_pipeline/make_pack.py` builds one
 * (manifest.json, a SQLite pack.db, `thumbs/<part>/<id>.webp`) imported through a file URI.
 *
 * Pinned:
 *  - a valid pack installs its rows (searchable, counted) and thumbnails;
 *  - the same pack again is `AlreadyInstalled` and changes nothing;
 *  - rows without any thumbnail (`gif_count` omitted, so the manifest check cannot see them) are
 *    rolled back inside the import transaction;
 *  - a pack.db that is not a database is an error that leaves nothing behind;
 *  - a pack.db that is not a database, or a corrupt one, never deletes the GIF database (Android's
 *    default corruption handler did, 2026-12-09);
 *  - a REPLACEMENT that fails, at the database or at the thumbnail gate, leaves the installed
 *    pack exactly as it was, rows and thumbnails. Before 2026-12-09 the installed pack was
 *    removed first, so a failed replacement left neither pack;
 *  - a successful replacement deletes the thumbnails only the replaced pack held.
 *
 * The same paths over a fake database run on the JVM in `GifPackManagerImportTest`; this class
 * is what proves SQLite's transaction gives the all-or-nothing the fake assumes.
 */
@RunWith(AndroidJUnit4::class)
class GifPackManagerImportInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var manager: GifPackManager
    private lateinit var database: GifDatabase
    private val scratch = mutableListOf<File>()

    private fun id(i: Int) = BASE_ID + i

    @Before
    fun setUp() {
        manager = GifPackManager.getInstance(context)
        database = GifDatabase.getInstance(context)
        // A run interrupted before teardown leaves its pack behind; start clean.
        runBlocking { manager.removePack(PACK) }
    }

    @After
    fun tearDown() {
        runBlocking { manager.removePack(PACK) }
        scratch.forEach { it.deleteRecursively() }
    }

    private fun thumb(i: Int) = File(context.filesDir, Gif.getPartitionedPath(Gif.THUMBS_DIR, id(i)))

    /**
     * A pack ZIP holding GIF indexes [gifs] (keyword `importtok$i`, category Love), as a file URI.
     * [packDbBytes] replaces the SQLite pack.db (a corrupt one); [withThumbs] false ships none.
     */
    private fun packZip(
        gifs: List<Int>,
        tag: String,
        gifCount: Int? = gifs.size,
        withThumbs: Boolean = true,
        packDbBytes: ByteArray? = null,
    ): Uri {
        val dbFile = File(context.cacheDir, "import_test_${System.nanoTime()}.db").also { scratch += it }
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { pack ->
            pack.execSQL(
                """CREATE TABLE gifs (
                    gif_id INTEGER PRIMARY KEY, width INTEGER, height INTEGER,
                    duration_ms INTEGER, file_size INTEGER,
                    search_text TEXT, created_at INTEGER
                )"""
            )
            pack.execSQL("CREATE TABLE categories (category_id INTEGER PRIMARY KEY, name TEXT, icon TEXT, sort_order INTEGER)")
            pack.execSQL("CREATE TABLE gif_category_map (category_id INTEGER, gif_id INTEGER)")
            for (i in gifs) {
                pack.execSQL("INSERT INTO gifs VALUES (?, 320, 240, 1500, 2048, ?, 0)", arrayOf(id(i), "importgif importtok$i"))
                pack.execSQL("INSERT INTO gif_category_map VALUES (?, ?)", arrayOf(GifCategory.LOVE.id, id(i)))
            }
        }
        val manifest = buildString {
            append("""{"pack_id":"$PACK","name":"Import Test","version":1""")
            if (gifCount != null) append(""","gif_count":$gifCount""")
            append("}")
        }
        val zip = File(context.cacheDir, "import_test_${System.nanoTime()}.zip").also { scratch += it }
        ZipOutputStream(zip.outputStream()).use { zos ->
            fun put(name: String, bytes: ByteArray) {
                zos.putNextEntry(ZipEntry(name)); zos.write(bytes); zos.closeEntry()
            }
            put("manifest.json", manifest.toByteArray())
            put("pack.db", packDbBytes ?: dbFile.readBytes())
            if (withThumbs) for (i in gifs) {
                put("thumbs/${id(i) / 1000}/${id(i)}.webp", "$tag-$i".toByteArray())
            }
        }
        return Uri.fromFile(zip)
    }

    private suspend fun ourInstalledIds(): List<Int> =
        database.searchGifs("importgif", limit = 500).map { (it.id - BASE_ID).toInt() }.filter { it in 0..99 }.sorted()

    @Test
    fun aValidPackInstallsAndTheSamePackAgainIsAlreadyInstalled() = runBlocking {
        val result = manager.importPackFromUri(packZip(listOf(0, 1, 2), tag = "v1"))

        assertEquals(GifPackImportResult.Success(PACK, "Import Test", 3), result)
        assertTrue(database.isPackInstalled(PACK))
        assertEquals(listOf(0, 1, 2), ourInstalledIds())
        assertEquals("v1-1", thumb(1).readText())

        val again = manager.importPackFromUri(packZip(listOf(0, 1, 2, 3), tag = "v2"))
        assertEquals(GifPackImportResult.AlreadyInstalled(PACK, "Import Test"), again)
        assertEquals(listOf(0, 1, 2), ourInstalledIds())
        assertEquals("v1-1", thumb(1).readText())
        assertFalse(thumb(3).exists())
    }

    /** The real pack.db is read for `gid:` links; the fixture has none, and thumbnails only. */
    @Test
    fun aPackWithNothingToSendIsHeldBackAndRanksBelowSendableGifs() = runBlocking {
        val uri = packZip(listOf(0, 1, 2), tag = "v1")
        assertEquals(GifPackImportResult.PreviewOnly(PACK, "Import Test"), manager.importPackFromUri(uri, askPreviewOnly = true))
        assertFalse(database.isPackInstalled(PACK))
        assertFalse(thumb(0).exists())

        assertEquals(GifPackImportResult.Success(PACK, "Import Test", 3), manager.importPackFromUri(uri))
        // Whole words beat prefixes, then use, then id; a sendable GIF beats them all.
        val db = SQLiteDatabase.openDatabase(context.getDatabasePath(GifDatabase.DATABASE_NAME).path, null, SQLiteDatabase.OPEN_READWRITE)
        db.use {
            it.execSQL("UPDATE gifs SET search_text = 'rankcatx' WHERE gif_id IN (?, ?)", arrayOf(id(0), id(2)))
            it.execSQL("UPDATE gifs SET search_text = 'my rankcat' WHERE gif_id = ?", arrayOf(id(1)))
            it.execSQL("INSERT INTO gifs_fts(gifs_fts) VALUES('rebuild')")
        }
        suspend fun order() = database.searchGifs("rankcat").map { (it.id - BASE_ID).toInt() }
        assertEquals(listOf(1, 0, 2), order())
        database.recordGifUsage(id(2))
        assertEquals(listOf(1, 2, 0), order())
        SQLiteDatabase.openDatabase(context.getDatabasePath(GifDatabase.DATABASE_NAME).path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("UPDATE gif_pack_membership SET has_full_gif = 1 WHERE gif_id = ?", arrayOf(id(0)))
        }
        assertEquals(listOf(0, 1, 2), order())
        assertEquals(listOf(1), database.searchGifs("rankcat", limit = 1, offset = 1).map { (it.id - BASE_ID).toInt() })
    }

    @Test
    fun rowsWithoutThumbnailsAreRolledBack() = runBlocking {
        val result = manager.importPackFromUri(packZip(listOf(0, 1), tag = "x", gifCount = null, withThumbs = false))

        assertEquals(
            GifPackImportResult.Error(PackImportFailure.GifNoThumbnails(GifPackManager.ERROR_MISSING_THUMBNAILS)),
            result
        )
        assertFalse(database.isPackInstalled(PACK))
        assertEquals(emptyList<Int>(), ourInstalledIds())
    }

    @Test
    fun aPackDbThatIsNotADatabaseLeavesNothingBehind() = runBlocking {
        val result = manager.importPackFromUri(
            packZip(listOf(0, 1), tag = "x", packDbBytes = "this is not sqlite".toByteArray())
        )

        assertTrue("got $result", result is GifPackImportResult.Error)
        assertFalse(database.isPackInstalled(PACK))
        assertFalse("its thumbnails are removed again", thumb(0).exists())
    }

    @Test
    fun aReplacementWithAnUnreadablePackDbKeepsTheInstalledPack() = runBlocking {
        manager.importPackFromUri(packZip(listOf(0, 1, 2), tag = "old"))

        val result = manager.importPackFromUri(
            packZip(listOf(1, 2, 3), tag = "new", packDbBytes = "this is not sqlite".toByteArray()),
            replaceExisting = true,
        )

        assertTrue("got $result", result is GifPackImportResult.Error)
        assertTrue("the replaced pack must still be installed", database.isPackInstalled(PACK))
        assertEquals(listOf(0, 1, 2), ourInstalledIds())
        assertTrue("its thumbnails too", thumb(0).exists())
        assertFalse("the failed pack's own new thumbnail is removed", thumb(3).exists())
    }

    /**
     * A pack.db with a SQLite header and garbage behind it passes the manager's header check and
     * is attached; SQLite then reports it corrupt. Android's default error handler deleted the
     * whole GIF database on that (CI 2026-12-09); GifDatabase's PackAttachCorruptionPolicy keeps it.
     */
    @Test
    fun aReplacementWithACorruptSqlitePackDbKeepsTheInstalledPack() = runBlocking {
        manager.importPackFromUri(packZip(listOf(0, 1, 2), tag = "old"))
        val garbage = "SQLite format 3\u0000".toByteArray() + ByteArray(8192) { (it * 31 + 7).toByte() }

        val result = manager.importPackFromUri(packZip(listOf(1, 2, 3), tag = "new", packDbBytes = garbage), replaceExisting = true)

        assertTrue("got $result", result is GifPackImportResult.Error)
        assertTrue("the replaced pack must still be installed", database.isPackInstalled(PACK))
        assertEquals(listOf(0, 1, 2), ourInstalledIds())
        assertTrue(thumb(0).exists())
    }

    @Test
    fun aReplacementRefusedForMissingThumbnailsKeepsTheInstalledPack() = runBlocking {
        manager.importPackFromUri(packZip(listOf(0, 1, 2), tag = "old"))

        val result = manager.importPackFromUri(
            packZip(listOf(5, 6), tag = "new", gifCount = null, withThumbs = false),
            replaceExisting = true,
        )

        assertEquals(
            GifPackImportResult.Error(PackImportFailure.GifNoThumbnails(GifPackManager.ERROR_MISSING_THUMBNAILS)),
            result
        )
        assertTrue(database.isPackInstalled(PACK))
        assertEquals(listOf(0, 1, 2), ourInstalledIds())
        assertEquals("old-0", thumb(0).readText())
    }

    @Test
    fun aSuccessfulReplacementSwapsRowsAndDeletesOnlyTheReplacedThumbnails() = runBlocking {
        manager.importPackFromUri(packZip(listOf(0, 1, 2), tag = "old"))

        val result = manager.importPackFromUri(packZip(listOf(1, 2, 3), tag = "new"), replaceExisting = true)

        assertEquals(GifPackImportResult.Success(PACK, "Import Test", 3), result)
        assertEquals(listOf(1, 2, 3), ourInstalledIds())
        assertFalse("GIF 0 was only the replaced pack's", thumb(0).exists())
        assertEquals("new-1", thumb(1).readText())
        assertEquals("new-3", thumb(3).readText())
    }

    private companion object {
        /** Clear of real packs and of the other GIF instrumented tests (900M, 910M). */
        const val BASE_ID = 920_000_000L
        const val PACK = "instrumented-import-test"
    }
}
