package tribixbite.cleverkeys.clipboard

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.ClipboardDatabase
import tribixbite.cleverkeys.ClipboardEntry
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.TodoEntry
import tribixbite.cleverkeys.TypedFakePreferences
import tribixbite.cleverkeys.clipboard.ClipboardEditorRowFixture.Companion.setField

/**
 * How the real [ClipboardDatabase] writes (v2.0 audit, M-39 and L-19), over a recording SQLite:
 *
 *  - every method that reads and then writes what it read runs in one transaction, so a capture
 *    on another thread cannot land between the two (a second row for the same clip, or a row
 *    deleted whose media file was never reported for cleanup);
 *  - a to-do's status and an entry's tags are written to the row the user touched, by its id: the
 *    text can be shared with a media row (its display name), and both rows changed;
 *  - a backup whose optional fields are JSON null, or whose v3 rows have no legacy `timestamp`,
 *    imports; null never becomes the text "null".
 *
 * Mock tier.
 */
class ClipboardDatabaseWritesTest {

    /** One statement as SQLite got it: [sql] is the query, or the table and WHERE of a write. */
    private class Statement(val kind: String, val sql: String, val args: List<String>, val inTransaction: Boolean)

    private val statements = mutableListOf<Statement>()
    private val inserted = mutableListOf<Pair<String, Map<String, Any?>>>()
    private var depth = 0
    private var commits = 0
    private var markedSuccessful = false

    /** What a query answers; the default is no row. */
    private var answer: (String) -> List<Array<out Any?>> = { emptyList() }

    /** Throws from the next delete when set. */
    private var deleteFailure: RuntimeException? = null

    private lateinit var database: ClipboardDatabase

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        mockkStatic(DirectBootAwarePreferences::class)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns TypedFakePreferences()

        val sqlite = recordingSqlite()
        database = spyk(ObjenesisStd().newInstance(ClipboardDatabase::class.java))
        database.setField("appContext", mockk<Context>(relaxed = true))
        every { database.writableDatabase } returns sqlite
        every { database.readableDatabase } returns sqlite
    }

    @After
    fun teardown() = unmockkAll()

    private fun recordingSqlite(): SQLiteDatabase {
        val sqlite = mockk<SQLiteDatabase>()
        fun record(kind: String, sql: String, args: Array<String>?) {
            statements += Statement(kind, sql.replace(Regex("\\s+"), " ").trim(), args?.toList().orEmpty(), depth > 0)
        }
        every { sqlite.beginTransaction() } answers { depth++; markedSuccessful = false }
        every { sqlite.setTransactionSuccessful() } answers { check(depth > 0); markedSuccessful = true }
        every { sqlite.endTransaction() } answers {
            check(depth > 0)
            depth--
            if (markedSuccessful) commits++
        }
        every { sqlite.inTransaction() } answers { depth > 0 }
        every { sqlite.rawQuery(any(), any()) } answers {
            record("query", firstArg(), secondArg())
            cursorOf(answer(statements.last().sql))
        }
        every { sqlite.insert(any(), any(), any()) } answers {
            record("insert", firstArg(), null)
            val values = thirdArg<ContentValues>()
            inserted += firstArg<String>() to values.keySet().associateWith { values.get(it) }
            inserted.size.toLong()
        }
        every { sqlite.update(any(), any(), any(), any()) } answers {
            record("update", "${firstArg<String>()} ${thirdArg<String>()}", arg(3)); 1
        }
        every { sqlite.delete(any(), any(), any()) } answers {
            record("delete", "${firstArg<String>()} ${secondArg<String?>()}", thirdArg())
            deleteFailure?.let { throw it }
            2
        }
        every { sqlite.execSQL(any()) } answers { record("delete", firstArg(), null) }
        return sqlite
    }

    private fun cursorOf(rows: List<Array<out Any?>>): Cursor {
        val cursor = mockk<Cursor>(relaxed = true)
        var position = -1
        every { cursor.moveToFirst() } answers { position = 0; rows.isNotEmpty() }
        every { cursor.moveToNext() } answers { ++position < rows.size }
        every { cursor.getLong(any()) } answers { (rows[position][firstArg<Int>()] as Number).toLong() }
        every { cursor.getInt(any()) } answers { (rows[position][firstArg<Int>()] as Number).toInt() }
        every { cursor.getString(any()) } answers { rows[position][firstArg<Int>()]?.toString() }
        every { cursor.isNull(any()) } answers { rows[position][firstArg<Int>()] == null }
        return cursor
    }

    /** Runs [write] alone and checks that all its statements sat in one committed transaction. */
    private fun assertOneTransaction(name: String, writes: String, write: () -> Unit) {
        statements.clear()
        commits = 0
        write()
        assertWithMessage("$name writes").that(statements.map { it.kind }).contains(writes)
        assertWithMessage("$name: statements outside its transaction")
            .that(statements.filterNot { it.inTransaction }.map { "${it.kind} ${it.sql}" }).isEmpty()
        assertWithMessage("$name commits once").that(commits).isEqualTo(1)
        assertWithMessage("$name leaves no transaction open").that(depth).isEqualTo(0)
    }

    private fun addImage() = database.addMediaClipboardEntry(
        "image.png", Long.MAX_VALUE, "image/png", null, "clipboard_media/001/a.png", "hash",
    )

    // ─── M-39: read and write in one transaction ───

    @Test
    fun aNewClipIsLookedUpAndInsertedInOneTransaction() {
        assertOneTransaction("addClipboardEntry", "insert") {
            assertThat(database.addClipboardEntry("new", Long.MAX_VALUE)).isTrue()
        }
        assertOneTransaction("addMediaClipboardEntry", "insert") { assertThat(addImage()).isTrue() }
    }

    @Test
    fun aRepeatedClipIsLookedUpAndMovedInOneTransaction() {
        answer = { listOf(arrayOf(7L, 0, null)) }
        assertOneTransaction("addClipboardEntry (repeat)", "update") {
            assertThat(database.addClipboardEntry("again", Long.MAX_VALUE)).isTrue()
        }
        assertOneTransaction("addMediaClipboardEntry (repeat)", "update") { assertThat(addImage()).isTrue() }
    }

    @Test
    fun clearingAndExpiringReportTheMediaOfExactlyTheRowsTheyDelete() {
        answer = { listOf(arrayOf("clipboard_media/001/a.png")) }
        assertOneTransaction("clearAllEntries", "delete") {
            assertThat(database.clearAllEntries().getOrThrow()).isEqualTo(2 to listOf("clipboard_media/001/a.png"))
        }
        assertOneTransaction("cleanupExpiredEntries", "delete") {
            assertThat(database.cleanupExpiredEntries()).isEqualTo(2 to listOf("clipboard_media/001/a.png"))
        }
    }

    @Test
    fun bothHistoryLimitsPruneInOneTransaction() {
        answer = { sql -> if ("COUNT(*)" in sql) listOf(arrayOf(3)) else listOf(arrayOf(1L, null), arrayOf(2L, "clipboard_media/001/a.png")) }
        assertOneTransaction("applySizeLimit", "delete") {
            assertThat(database.applySizeLimit(1)).isEqualTo(2 to listOf("clipboard_media/001/a.png"))
        }
        answer = { listOf(arrayOf(2L, 10L, null), arrayOf(1L, 3L * 1024 * 1024, "clipboard_media/001/a.png")) }
        assertOneTransaction("applySizeLimitBytes", "delete") {
            assertThat(database.applySizeLimitBytes(1)).isEqualTo(1 to listOf("clipboard_media/001/a.png"))
        }
    }

    @Test
    fun aFailedClearIsRolledBackAndReported() {
        deleteFailure = IllegalStateException("disk full")
        assertThat(database.clearAllEntries().isFailure).isTrue()
        assertWithMessage("nothing is committed").that(commits).isEqualTo(0)
        assertWithMessage("no transaction stays open").that(depth).isEqualTo(0)
        assertWithMessage("the delete ran inside one").that(statements.last { it.kind == "delete" }.inTransaction).isTrue()
    }

    // ─── M-39: status and tags go to one row ───

    @Test
    fun statusAndTagsAreWrittenToTheRowWithTheGivenId() {
        assertThat(database.setTodoEntryStatus("photo.png", TodoEntry.STATUS_COMPLETED, rowId = 11)).isTrue()
        assertThat(database.setTodoEntryTags("photo.png", listOf("work"), rowId = 12)).isTrue()
        assertThat(database.setPinnedEntryTags("photo.png", listOf("work"), rowId = 13)).isTrue()

        assertThat(statements.filter { it.kind == "update" }.map { it.sql to it.args }).containsExactly(
            "todo_entries id = ?" to listOf("11"),
            "todo_entries id = ?" to listOf("12"),
            "pinned_entries id = ?" to listOf("13"),
        ).inOrder()
    }

    @Test
    fun withoutAnIdStatusAndTagsStillFindTheRowByItsText() {
        answer = { listOf(arrayOf(1)) }
        database.setTodoEntryStatus("note", TodoEntry.STATUS_PLANNED)
        database.setPinnedEntryTags("note", listOf("x"))
        assertThat(statements.filter { it.kind == "update" }.map { it.sql to it.args }).containsExactly(
            "todo_entries content = ?" to listOf("note"),
            "pinned_entries content = ?" to listOf("note"),
        ).inOrder()
    }

    // ─── L-19: a restore with null or absent optional fields ───

    private fun entry(vararg fields: Pair<String, Any?>): JSONObject = JSONObject().apply {
        put("content", "x")
        for ((key, value) in fields) put(key, value ?: JSONObject.NULL)
    }

    private fun backup(version: Int, section: String, entry: JSONObject): JSONObject = JSONObject()
        .put("export_version", version).put(section, JSONArray().put(entry))

    @Test
    fun aV3RowWithoutTheLegacyTimestampImportsWithItsOwnTimes() {
        database.importFromJSON(backup(5, "pinned_entries",
            entry("created_timestamp" to 1000L, "pinned_timestamp" to 2000L, "position" to 1.0)))
        database.importFromJSON(backup(5, "todo_entries",
            entry("created_timestamp" to 1000L, "added_timestamp" to 3000L, "position" to 1.0, "status" to "planned")))

        val (pinned, todo) = inserted.map { it.second }
        assertThat(pinned["created_timestamp"]).isEqualTo(1000L)
        assertThat(pinned["pinned_timestamp"]).isEqualTo(2000L)
        assertThat(todo["created_timestamp"]).isEqualTo(1000L)
        assertThat(todo["added_timestamp"]).isEqualTo(3000L)
        assertThat(todo["status"]).isEqualTo("planned")
    }

    @Test
    fun jsonNullInAnOptionalFieldMeansAbsent() {
        val nulls = arrayOf("mime_type" to null, "content_hash" to null, "media_path" to null, "source_package" to null)
        database.importFromJSON(backup(5, "active_entries", entry("timestamp" to 1L, *nulls)))
        database.importFromJSON(backup(5, "pinned_entries", entry("timestamp" to 1L, "position" to 1.0, "tags" to null, *nulls)))
        database.importFromJSON(backup(5, "todo_entries", entry("timestamp" to 1L, "position" to 1.0, "status" to null, *nulls)))

        assertThat(inserted.map { it.first }).containsExactly("clipboard_entries", "pinned_entries", "todo_entries").inOrder()
        for ((table, row) in inserted) {
            assertWithMessage("$table media_path").that(row["media_path"]).isNull()
            assertWithMessage("$table source_package").that(row["source_package"]).isNull()
            assertWithMessage("$table mime_type").that(row["mime_type"]).isEqualTo(ClipboardEntry.MIME_TEXT_PLAIN)
            assertWithMessage("$table content_hash").that(row["content_hash"]).isEqualTo("x".hashCode().toString())
        }
        assertThat(inserted[1].second["tags"]).isEqualTo("[]")
        assertThat(inserted[2].second["status"]).isEqualTo(TodoEntry.STATUS_ACTIVE)
    }

    @Test
    fun anOlderFormatsSingleTimestampStillFillsBothTimes() {
        database.importFromJSON(backup(2, "pinned_entries", entry("timestamp" to 1500L)))
        val pinned = inserted.first { it.first == "pinned_entries" }.second
        assertThat(pinned["created_timestamp"]).isEqualTo(1500L)
        assertThat(pinned["pinned_timestamp"]).isEqualTo(1500L)
    }
}
