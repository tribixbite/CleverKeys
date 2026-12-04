package tribixbite.cleverkeys.clipboard

import android.content.ClipboardManager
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
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.ClipboardDatabase
import tribixbite.cleverkeys.ClipboardHistoryService
import tribixbite.cleverkeys.ClipboardMediaManager
import tribixbite.cleverkeys.ClipboardTab
import tribixbite.cleverkeys.isPendingRowUnchanged
import tribixbite.cleverkeys.clipboard.ClipboardEditorRowFixture.Companion.setField
import tribixbite.cleverkeys.removeFromTab

/**
 * Saga 2026-12-04 (release build of 021e34159): deleting a TEXT History row from the entry editor
 * also deleted an IMAGE row whose display name equals the text, and the image's file. Logcat:
 * "Removed 2 clipboard entries matching (len=36)". Older builds created such text rows when an
 * image was long-pressed (fixed in 09712a433), so users still have the pair.
 *
 * Cause: the per-row delete was keyed by content (`DELETE ... WHERE content = ?`) with no regard
 * for the row's kind, and the media path it returned for cleanup came from whichever matching row
 * SQLite read first. A media row's content is its display name, so a text row holding that name
 * matched both.
 *
 * Pinned: a user's delete of one row removes that row only, and a media file is deleted only with
 * its own row and only when no row still references it. Runs the REAL service and database code
 * over a faked SQLite (an in-memory table per clipboard table that interprets the small statement
 * grammar the delete paths use and fails on anything else). Mock tier.
 */
class ClipboardRowDeleteIsolationTest {

    /** One row of any of the three clipboard tables (only the columns the delete paths read). */
    private data class Row(val id: Long, val content: String, val mediaPath: String? = null, val timestamp: Long = 0L)

    private val tables = mapOf(
        "clipboard_entries" to mutableListOf<Row>(),
        "pinned_entries" to mutableListOf<Row>(),
        "todo_entries" to mutableListOf<Row>(),
    )
    private var nextId = 1L

    private lateinit var database: ClipboardDatabase
    private lateinit var service: ClipboardHistoryService
    private lateinit var media: ClipboardMediaManager

    /** The media file name from the report (36 characters, the logged length). */
    private val name = "17960000000000000000000000015206.png".also { check(it.length == 36) }
    private val path = "clipboard_media/007/$name"

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        // A swallowed exception must fail the test, not read as "nothing was deleted".
        every { Log.e(any(), any<String>()) } answers { error("Log.e: ${secondArg<String>()}") }
        every { Log.e(any(), any<String>(), any()) } answers { error("Log.e: ${secondArg<String>()}") }

        val sqlite = fakeSqlite()
        database = spyk(ObjenesisStd().newInstance(ClipboardDatabase::class.java))
        every { database.writableDatabase } returns sqlite
        every { database.readableDatabase } returns sqlite

        media = mockk(relaxed = true)
        service = ObjenesisStd().newInstance(ClipboardHistoryService::class.java)
        service.setField("_context", mockk<Context>(relaxed = true))
        service.setField("_database", database)
        service.setField("_cm", mockk<ClipboardManager>(relaxed = true))
        service.setField("_mediaManager\$delegate", lazyOf(media))
    }

    @After
    fun teardown() = unmockkAll()

    private fun add(table: String, content: String, mediaPath: String? = null): Row =
        Row(nextId++, content, mediaPath, timestamp = 1_000L * nextId).also { tables.getValue(table) += it }

    private fun rows(table: String) = tables.getValue(table)

    // ─── The reported case, History ───

    @Test
    fun `deleting the text row by its content keeps the image row and its file`() {
        val image = add("clipboard_entries", name, path)
        val text = add("clipboard_entries", name)

        service.removeHistoryEntry(name)

        assertWithMessage("History after deleting the text row").that(rows("clipboard_entries")).containsExactly(image)
        assertThat(rows("clipboard_entries")).doesNotContain(text)
        verify(exactly = 0) { media.deleteMedia(any()) }
    }

    @Test
    fun `deleting the text row by its id keeps the image row and its file`() {
        val image = add("clipboard_entries", name, path)
        val text = add("clipboard_entries", name)

        service.removeFromTab(ClipboardTab.HISTORY, name, text.id)

        assertThat(rows("clipboard_entries")).containsExactly(image)
        verify(exactly = 0) { media.deleteMedia(any()) }
    }

    @Test
    fun `deleting the image row by its id keeps the text row and deletes the file`() {
        val image = add("clipboard_entries", name, path)
        val text = add("clipboard_entries", name)

        service.removeFromTab(ClipboardTab.HISTORY, name, image.id)

        assertThat(rows("clipboard_entries")).containsExactly(text)
        verify(exactly = 1) { media.deleteMedia(path) }
    }

    @Test
    fun `deleting the image row keeps its file while a pinned copy references it`() {
        val image = add("clipboard_entries", name, path)
        val pinned = add("pinned_entries", name, path)

        service.removeFromTab(ClipboardTab.HISTORY, name, image.id)

        assertThat(rows("clipboard_entries")).isEmpty()
        assertThat(rows("pinned_entries")).containsExactly(pinned)
        verify(exactly = 0) { media.deleteMedia(any()) }
    }

    @Test
    fun `an id that no longer exists deletes nothing`() {
        val image = add("clipboard_entries", name, path)
        val text = add("clipboard_entries", name)

        service.removeFromTab(ClipboardTab.HISTORY, name, 999L)

        assertThat(rows("clipboard_entries")).containsExactly(image, text)
        verify(exactly = 0) { media.deleteMedia(any()) }
    }

    @Test
    fun `a content-keyed delete never crosses kinds when only the image row exists`() {
        val text = add("clipboard_entries", "other text")
        add("clipboard_entries", name, path)

        service.removeHistoryEntry(name)

        assertThat(rows("clipboard_entries")).containsExactly(text)
        verify(exactly = 1) { media.deleteMedia(path) }
    }

    // ─── The same pair on the COPY tabs ───

    @Test
    fun `Pinned and To-dos delete only the row they name`() {
        for ((tab, table) in listOf(ClipboardTab.PINNED to "pinned_entries", ClipboardTab.TODOS to "todo_entries")) {
            val image = add(table, name, path)
            val text = add(table, name)

            service.removeFromTab(tab, name, text.id)
            assertWithMessage("$tab after deleting the text row").that(rows(table)).containsExactly(image)

            // Content-keyed (rowId 0): still only the text kind, so the image survives.
            val text2 = add(table, name)
            service.removeFromTab(tab, name)
            assertWithMessage("$tab after a content-keyed delete").that(rows(table)).containsExactly(image)
            assertThat(rows(table)).doesNotContain(text2)
            verify(exactly = 0) { media.deleteMedia(any()) }
            rows(table).clear()
        }
    }

    // ─── Swipe-to-delete's pending row (hide, version check) ───

    @Test
    fun `a pending swipe hides and version-checks only the swiped row`() {
        val image = add("clipboard_entries", name, path)
        val text = add("clipboard_entries", name)
        val pending = ClipboardPendingDeletion(
            scheduler = { _, _ -> ClipboardPendingDeletion.Cancellable {} },
            commitAction = { p -> service.removeFromTab(p.tab, p.content, p.rowId) },
            stillUnchanged = { p -> service.isPendingRowUnchanged(p) },
        )

        pending.begin(ClipboardTab.HISTORY, text.content, version = text.timestamp, rowId = text.id)

        assertThat(pending.hides(ClipboardTab.HISTORY, name, text.id)).isTrue()
        assertWithMessage("the same-named image row stays visible").that(pending.hides(ClipboardTab.HISTORY, name, image.id)).isFalse()
        // The image row's timestamp differs from the text row's; by content it could be read instead.
        assertThat(service.isPendingRowUnchanged(pending.pending!!)).isTrue()
        assertThat(pending.commitNow(ClipboardPendingDeletion.CommitReason.TIMEOUT)).isTrue()
        assertThat(rows("clipboard_entries")).containsExactly(image)
        verify(exactly = 0) { media.deleteMedia(any()) }
    }

    // ─── The fake SQLite layer ───

    /**
     * Interprets `SELECT <cols> FROM <table> WHERE <conds> [ORDER BY <terms>] [LIMIT 1]` and
     * `delete(table, <conds>, args)`, where a cond is `col = ?`, `col IS NULL` or
     * `col IS NOT NULL` joined by AND, and an ORDER BY term is a column or `col IS [NOT] NULL`.
     * Anything else fails the test, so an unexpected statement cannot hide.
     */
    private fun fakeSqlite(): SQLiteDatabase {
        val sqlite = mockk<SQLiteDatabase>()
        every { sqlite.rawQuery(any(), any()) } answers {
            val sql = firstArg<String>().replace(Regex("\\s+"), " ").trim()
            select(sql, secondArg<Array<String>?>() ?: emptyArray())
        }
        every { sqlite.delete(any(), any(), any()) } answers {
            val table = rows(firstArg())
            val match = predicate(secondArg(), thirdArg<Array<String>?>() ?: emptyArray())
            val gone = table.filter(match)
            table.removeAll(gone)
            gone.size
        }
        return sqlite
    }

    private val selectPattern =
        Regex("""^SELECT (.+?) FROM (\w+) WHERE (.+?)(?: ORDER BY (.+?))?(?: LIMIT (\d+))?$""")

    private fun select(sql: String, args: Array<String>): Cursor {
        val m = selectPattern.matchEntire(sql) ?: error("unexpected query: $sql")
        val (colsText, table, where, orderBy, limit) = m.destructured
        var result = rows(table).filter(predicate(where, args))
        if (orderBy.isNotEmpty()) {
            val terms = orderBy.split(',').map { it.trim() }
            result = result.sortedWith { a, b ->
                terms.asSequence().map { compareValues(orderKey(a, it), orderKey(b, it)) }.firstOrNull { it != 0 } ?: 0
            }
        }
        if (limit.isNotEmpty()) result = result.take(limit.toInt())
        val cols = colsText.split(',').map { it.trim() }
        return cursorOf(result.map { row -> cols.map { column(row, it) }.toTypedArray() })
    }

    @Suppress("UNCHECKED_CAST")
    private fun orderKey(row: Row, term: String): Comparable<Any> = when {
        term.endsWith(" IS NOT NULL") -> if (column(row, term.removeSuffix(" IS NOT NULL")) != null) 1 else 0
        term.endsWith(" IS NULL") -> if (column(row, term.removeSuffix(" IS NULL")) == null) 1 else 0
        else -> column(row, term) as Comparable<Any>? ?: error("NULL order key: $term")
    } as Comparable<Any>

    private fun column(row: Row, name: String): Any? = when (name) {
        "1" -> 1
        "id" -> row.id
        "content" -> row.content
        "media_path" -> row.mediaPath
        "timestamp", "pinned_timestamp", "added_timestamp" -> row.timestamp
        else -> error("unexpected column: $name")
    }

    private fun predicate(where: String, args: Array<String>): (Row) -> Boolean {
        var next = 0
        val conds = where.split(" AND ").map { it.trim() }.map { cond ->
            when {
                cond.endsWith(" = ?") -> {
                    val col = cond.removeSuffix(" = ?")
                    val arg = args[next++]
                    { row: Row -> column(row, col)?.toString() == arg }
                }
                cond.endsWith(" IS NOT NULL") -> { row: Row -> column(row, cond.removeSuffix(" IS NOT NULL")) != null }
                cond.endsWith(" IS NULL") -> { row: Row -> column(row, cond.removeSuffix(" IS NULL")) == null }
                else -> error("unexpected condition: $cond")
            }
        }
        check(next == args.size) { "argument count mismatch in: $where" }
        return { row -> conds.all { it(row) } }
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
}
