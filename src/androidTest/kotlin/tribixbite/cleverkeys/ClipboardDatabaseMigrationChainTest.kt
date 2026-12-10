package tribixbite.cleverkeys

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
 * Clipboard database upgrades from every schema a release has shipped (test-coverage audit
 * 2026-12-09, row 3), plus what opening a NEWER database does (row 22).
 *
 * [ClipboardDatabaseV5MigrationTest] covers v4 → v5. Here a real database file is built in each
 * older schema (v1: `is_pinned` flag; v2: + `is_todo`; v3: independent pinned/todo tables, no
 * media columns), filled with History, pinned and to-do rows, and then OPENED at the current
 * version through [CurrentHelper], whose create / upgrade / downgrade are the production
 * helper's own. That runs the production chain inside the framework's upgrade transaction, as
 * a user's first start after an update does. Every case then checks:
 *  - every History row is kept (id, text, times, hash), and flagged rows are COPIED into the
 *    pinned / to-do tables with positions 1, 2, ... in copy order (ties broken by id);
 *  - the final schema is exactly a fresh install's: the same columns per table and the same
 *    indexes (a migration that forgets a column or an index fails here), version 5;
 *  - v5 defaults on migrated rows (text/plain, no media, not private, no provenance).
 *
 * The v1 / v2 DDL is the shipped DDL (git: c1ac62425^ and c1ac62425); v3 is the table set
 * `migrateV2toV3` creates.
 *
 * androidTest: runs on the GitHub emulator job / the LAN phones (debug APK, orchestrator).
 */
@RunWith(AndroidJUnit4::class)
class ClipboardDatabaseMigrationChainTest {

    private lateinit var context: Context
    private lateinit var production: ClipboardDatabase
    private val files = mutableListOf<String>()
    private val future = System.currentTimeMillis() + 3_600_000L

    /** Builds a database file at [version] with [create]; never upgrades. */
    private class OldSchemaHelper(
        ctx: Context, name: String, version: Int, private val create: (SQLiteDatabase) -> Unit,
    ) : SQLiteOpenHelper(ctx, name, null, version) {
        override fun onCreate(db: SQLiteDatabase) = create(db)
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }

    /**
     * The production [ClipboardDatabase] lifecycle on another file: the singleton's file name is
     * fixed, so this helper opens [name] at [version] and hands create, upgrade and downgrade to
     * the production helper's overrides (it overrides none but create and upgrade today).
     */
    private class CurrentHelper(
        ctx: Context, name: String, private val production: ClipboardDatabase, version: Int = CURRENT,
    ) : SQLiteOpenHelper(ctx, name, null, version) {
        override fun onCreate(db: SQLiteDatabase) = production.onCreate(db)
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
            production.onUpgrade(db, oldVersion, newVersion)
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
            production.onDowngrade(db, oldVersion, newVersion)
    }

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        production = ClipboardDatabase.getInstance(context)
    }

    @After
    fun tearDown() {
        files.forEach { context.deleteDatabase(it) }
    }

    private fun newFile(tag: String): String =
        "migration_chain_${tag}_${System.nanoTime()}.db".also { context.deleteDatabase(it); files += it }

    // ── shipped schemas ────────────────────────────────────────────────────────────────────

    private fun historyIndexes(d: SQLiteDatabase) {
        d.execSQL("CREATE INDEX idx_content_hash ON clipboard_entries (content_hash)")
        d.execSQL("CREATE INDEX idx_timestamp ON clipboard_entries (timestamp DESC)")
        d.execSQL("CREATE INDEX idx_expiry ON clipboard_entries (expiry_timestamp)")
    }

    private val v1: (SQLiteDatabase) -> Unit = { d ->
        d.execSQL(
            "CREATE TABLE clipboard_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, content TEXT NOT NULL, " +
                "timestamp INTEGER NOT NULL, expiry_timestamp INTEGER NOT NULL, is_pinned INTEGER DEFAULT 0, " +
                "content_hash TEXT NOT NULL)"
        )
        historyIndexes(d)
    }

    private val v2: (SQLiteDatabase) -> Unit = { d ->
        d.execSQL(
            "CREATE TABLE clipboard_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, content TEXT NOT NULL, " +
                "timestamp INTEGER NOT NULL, expiry_timestamp INTEGER NOT NULL, is_pinned INTEGER DEFAULT 0, " +
                "is_todo INTEGER DEFAULT 0, content_hash TEXT NOT NULL)"
        )
        historyIndexes(d)
    }

    private val v3: (SQLiteDatabase) -> Unit = { d ->
        d.execSQL(
            "CREATE TABLE clipboard_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, content TEXT NOT NULL, " +
                "timestamp INTEGER NOT NULL, expiry_timestamp INTEGER NOT NULL, content_hash TEXT NOT NULL)"
        )
        d.execSQL(
            "CREATE TABLE pinned_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, content TEXT NOT NULL, " +
                "content_hash TEXT NOT NULL, created_timestamp INTEGER NOT NULL, pinned_timestamp INTEGER NOT NULL, " +
                "position REAL NOT NULL, tags TEXT DEFAULT '[]')"
        )
        d.execSQL(
            "CREATE TABLE todo_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, content TEXT NOT NULL, " +
                "content_hash TEXT NOT NULL, created_timestamp INTEGER NOT NULL, added_timestamp INTEGER NOT NULL, " +
                "position REAL NOT NULL, status TEXT DEFAULT 'active', tags TEXT DEFAULT '[]')"
        )
        historyIndexes(d)
        d.execSQL("CREATE INDEX idx_pinned_hash ON pinned_entries (content_hash)")
        d.execSQL("CREATE INDEX idx_pinned_position ON pinned_entries (position)")
        d.execSQL("CREATE INDEX idx_todo_hash ON todo_entries (content_hash)")
        d.execSQL("CREATE INDEX idx_todo_position ON todo_entries (position)")
        d.execSQL("CREATE INDEX idx_todo_status ON todo_entries (status)")
    }

    /** One History row of a v1 / v2 file; [flags] are its is_pinned / is_todo columns. */
    private fun SQLiteDatabase.history(id: Long, content: String, timestamp: Long, vararg flags: Pair<String, Int>) {
        insertOrThrow("clipboard_entries", null, ContentValues().apply {
            put("id", id); put("content", content); put("timestamp", timestamp)
            put("expiry_timestamp", future); put("content_hash", "h-$content")
            for ((column, value) in flags) put(column, value)
        })
    }

    private fun build(name: String, version: Int, schema: (SQLiteDatabase) -> Unit, fill: SQLiteDatabase.() -> Unit) {
        OldSchemaHelper(context, name, version, schema).writableDatabase.use { it.fill() }
    }

    // ── reading the result ─────────────────────────────────────────────────────────────────

    private fun SQLiteDatabase.rows(sql: String): List<List<Any?>> = rawQuery(sql, null).use { c ->
        val out = ArrayList<List<Any?>>()
        while (c.moveToNext()) {
            out += (0 until c.columnCount).map { i ->
                when (c.getType(i)) {
                    android.database.Cursor.FIELD_TYPE_NULL -> null
                    android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                    android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                    else -> c.getString(i)
                }
            }
        }
        out
    }

    private fun SQLiteDatabase.columns(table: String): List<String> =
        rows("PRAGMA table_info($table)").map { it[1] as String }

    private fun SQLiteDatabase.indexes(): Set<String> =
        rows("SELECT name FROM sqlite_master WHERE type = 'index' AND name NOT LIKE 'sqlite_%'")
            .map { it[0] as String }.toSet()

    /** The schema a fresh install creates: the reference every upgrade must end at. */
    private val freshSchema: Pair<Map<String, List<String>>, Set<String>> by lazy {
        val name = newFile("fresh")
        CurrentHelper(context, name, production).writableDatabase.use { d ->
            TABLES.associateWith { d.columns(it) } to d.indexes()
        }
    }

    /** Opens [name] at the current version and checks the result is a fresh install's schema. */
    private fun upgrade(name: String): SQLiteDatabase {
        val d = CurrentHelper(context, name, production).writableDatabase
        assertEquals("user_version after the upgrade", CURRENT, d.version)
        val (columns, indexes) = freshSchema
        for (table in TABLES) {
            assertEquals("columns of $table match a fresh install", columns.getValue(table), d.columns(table))
        }
        assertEquals("indexes match a fresh install", indexes, d.indexes())
        return d
    }

    /** v5 defaults on every row of every table: text, no media, not private, no provenance. */
    private fun SQLiteDatabase.assertV5Defaults() {
        for (table in TABLES) {
            for (row in rows("SELECT mime_type, thumbnail_blob, media_path, is_private, source_package FROM $table")) {
                assertEquals("$table defaults", listOf<Any?>("text/plain", null, null, 0L, null), row)
            }
        }
    }

    // ── v1 → v5 (the whole chain) ──────────────────────────────────────────────────────────

    @Test
    fun v1ToV5_keepsHistoryAndCopiesPinnedRowsInOrder() {
        val name = newFile("v1")
        build(name, 1, v1) {
            history(1, "plain", 100)
            history(2, "pinned later", 300, "is_pinned" to 1)
            history(3, "pinned first", 200, "is_pinned" to 1)
            history(4, "pinned tie", 300, "is_pinned" to 1)  // same time as id 2: id breaks the tie
        }

        upgrade(name).use { d ->
            assertEquals(
                "History keeps every row, flagged ones included (COPY semantics)",
                listOf(
                    listOf<Any?>(1L, "plain", 100L, future, "h-plain"),
                    listOf<Any?>(2L, "pinned later", 300L, future, "h-pinned later"),
                    listOf<Any?>(3L, "pinned first", 200L, future, "h-pinned first"),
                    listOf<Any?>(4L, "pinned tie", 300L, future, "h-pinned tie"),
                ),
                d.rows("SELECT id, content, timestamp, expiry_timestamp, content_hash FROM clipboard_entries ORDER BY id"),
            )
            assertEquals(
                "pinned copies: positions by time, then id",
                listOf(
                    listOf<Any?>("pinned first", "h-pinned first", 200L, 200L, 1.0, "[]"),
                    listOf<Any?>("pinned later", "h-pinned later", 300L, 300L, 2.0, "[]"),
                    listOf<Any?>("pinned tie", "h-pinned tie", 300L, 300L, 3.0, "[]"),
                ),
                d.rows("SELECT content, content_hash, created_timestamp, pinned_timestamp, position, tags " +
                    "FROM pinned_entries ORDER BY position"),
            )
            assertTrue("a v1 file has no to-dos", d.rows("SELECT id FROM todo_entries").isEmpty())
            d.assertV5Defaults()
        }
    }

    // ── v2 → v5 (v2 → v3 split, then media and private columns) ───────────────────────────

    @Test
    fun v2ToV5_copiesPinnedAndTodoRowsIntoTheirTables() {
        val name = newFile("v2")
        build(name, 2, v2) {
            history(1, "plain", 100)
            history(2, "todo b", 400, "is_todo" to 1)
            history(3, "both", 200, "is_pinned" to 1, "is_todo" to 1)
            history(4, "todo a", 300, "is_todo" to 1)
            history(5, "pin only", 500, "is_pinned" to 1)
        }

        upgrade(name).use { d ->
            assertEquals(
                "History keeps all five rows",
                listOf("plain", "todo b", "both", "todo a", "pin only"),
                d.rows("SELECT content FROM clipboard_entries ORDER BY id").map { it[0] },
            )
            assertEquals(
                listOf(listOf<Any?>("both", 200L, 1.0), listOf<Any?>("pin only", 500L, 2.0)),
                d.rows("SELECT content, pinned_timestamp, position FROM pinned_entries ORDER BY position"),
            )
            assertEquals(
                "to-dos: positions by time, status active, no tags",
                listOf(
                    listOf<Any?>("both", "h-both", 200L, 200L, 1.0, TodoEntry.STATUS_ACTIVE, "[]"),
                    listOf<Any?>("todo a", "h-todo a", 300L, 300L, 2.0, TodoEntry.STATUS_ACTIVE, "[]"),
                    listOf<Any?>("todo b", "h-todo b", 400L, 400L, 3.0, TodoEntry.STATUS_ACTIVE, "[]"),
                ),
                d.rows("SELECT content, content_hash, created_timestamp, added_timestamp, position, status, tags " +
                    "FROM todo_entries ORDER BY position"),
            )
            d.assertV5Defaults()
        }
    }

    // ── v3 → v5 (media columns, then private columns) ──────────────────────────────────────

    @Test
    fun v3ToV5_keepsPinnedAndTodoRowsWithTheirTagsStatusAndPositions() {
        val name = newFile("v3")
        build(name, 3, v3) {
            history(1, "plain", 100)
            insertOrThrow("pinned_entries", null, ContentValues().apply {
                put("content", "pinned"); put("content_hash", "h-pinned"); put("created_timestamp", 10L)
                put("pinned_timestamp", 20L); put("position", 2.5); put("tags", "[\"work\",\"keys\"]")
            })
            insertOrThrow("todo_entries", null, ContentValues().apply {
                put("content", "todo"); put("content_hash", "h-todo"); put("created_timestamp", 30L)
                put("added_timestamp", 40L); put("position", 0.75); put("status", TodoEntry.STATUS_COMPLETED)
                put("tags", "[\"home\"]")
            })
        }

        upgrade(name).use { d ->
            assertEquals(listOf(listOf<Any?>(1L, "plain")), d.rows("SELECT id, content FROM clipboard_entries"))
            assertEquals(
                listOf(listOf<Any?>("pinned", "h-pinned", 10L, 20L, 2.5, "[\"work\",\"keys\"]")),
                d.rows("SELECT content, content_hash, created_timestamp, pinned_timestamp, position, tags FROM pinned_entries"),
            )
            assertEquals(
                listOf(listOf<Any?>("todo", "h-todo", 30L, 40L, 0.75, TodoEntry.STATUS_COMPLETED, "[\"home\"]")),
                d.rows("SELECT content, content_hash, created_timestamp, added_timestamp, position, status, tags " +
                    "FROM todo_entries"),
            )
            d.assertV5Defaults()
        }
    }

    @Test
    fun aFailingStepRollsTheWholeUpgradeBack() {
        // A v2 file that already holds a pinned_entries table: migrateV2toV3's CREATE fails. The
        // framework's transaction must leave the file exactly as it was (v2, flags intact), so the
        // next start can retry, instead of a half-migrated v2 file with some tables rebuilt.
        val name = newFile("v2-broken")
        build(name, 2, v2) {
            history(1, "kept", 100, "is_pinned" to 1)
            execSQL("CREATE TABLE pinned_entries (id INTEGER PRIMARY KEY)")
        }

        try {
            CurrentHelper(context, name, production).writableDatabase.close()
            fail("the upgrade should fail on the existing table")
        } catch (expected: SQLiteException) {
            // the migration re-throws so the framework rolls back
        }

        OldSchemaHelper(context, name, 2, v2).writableDatabase.use { d ->
            assertEquals("still version 2", 2, d.version)
            assertEquals(listOf(listOf<Any?>("kept", 1L)), d.rows("SELECT content, is_pinned FROM clipboard_entries"))
        }
    }

    // ── a newer database (row 22) ──────────────────────────────────────────────────────────

    /**
     * Neither clipboard helper overrides `onDowngrade`, so a database written by a NEWER build
     * (an older APK installed over it: only possible with `adb install -d` on a debuggable build,
     * Android refuses a lower versionCode otherwise) is refused on open with SQLiteException and
     * left untouched. The keyboard does not crash: [ClipboardDatabase]'s readers and writers
     * catch the exception, so History is empty and nothing is stored until the newer build is
     * back. This pins "refused, data kept": a future onDowngrade must keep the user's rows.
     */
    @Test
    fun aNewerDatabaseIsRefusedAndLeftIntact() {
        val name = newFile("v6")
        val v6: (SQLiteDatabase) -> Unit = { d -> production.onCreate(d) }
        build(name, CURRENT + 1, v6) { history(1, "from a newer build", 100) }

        try {
            CurrentHelper(context, name, production).writableDatabase.close()
            fail("opening a newer database should be refused")
        } catch (expected: SQLiteException) {
            assertTrue(expected.message.orEmpty(), expected.message.orEmpty().contains("downgrade", ignoreCase = true))
        }

        OldSchemaHelper(context, name, CURRENT + 1, v6).writableDatabase.use { d ->
            assertEquals(CURRENT + 1, d.version)
            assertEquals(listOf(listOf<Any?>("from a newer build")), d.rows("SELECT content FROM clipboard_entries"))
        }
    }

    private companion object {
        /** ClipboardDatabase.DATABASE_VERSION (private there). */
        const val CURRENT = 5
        val TABLES = listOf("clipboard_entries", "pinned_entries", "todo_entries")
    }
}
