package tribixbite.cleverkeys.clipboard

import android.content.ClipboardManager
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.ClipboardDatabase
import tribixbite.cleverkeys.ClipboardEntry
import tribixbite.cleverkeys.ClipboardHistoryService
import tribixbite.cleverkeys.ClipboardTab
import tribixbite.cleverkeys.EditEntryResult
import tribixbite.cleverkeys.clipboard.ClipboardEditorRowFixture.Companion.setField
import tribixbite.cleverkeys.clipboard.sanitize.SanitizationConfig
import tribixbite.cleverkeys.clipboard.sanitize.UrlSanitizer

/**
 * The entry editor's save had the delete bug fixed in ec7bd6a7a (ClipboardRowDeleteIsolationTest):
 * [ClipboardDatabase]'s content update ran `UPDATE ... WHERE content = ?` across text and media
 * rows. A media row's content is its display name (a file name) and older builds made TEXT rows
 * holding that name, so saving an edit of such a text row also rewrote the image row's content
 * (its label; its hash no longer matched), and editing one of two identical text rows rewrote both.
 *
 * Pinned: a save writes exactly the edited row, by its id; with no id it writes one TEXT row
 * holding the opened text, never a media row; a row whose text changed meanwhile is refused.
 * Runs the REAL service and database code over a faked SQLite (an in-memory table per clipboard
 * table that interprets the small statement grammar the edit paths use and fails on anything
 * else). The one ContentValues the plain edit builds goes through
 * [ClipboardDatabase.contentEditValues], recorded here (android.jar's ContentValues is a stub in
 * the mock tier). Mock tier.
 */
class ClipboardRowEditIsolationTest {

    /** One row of any of the three clipboard tables (the columns the edit paths read or write). */
    private data class Row(
        val id: Long,
        val content: String,
        val mediaPath: String? = null,
        val contentHash: String = content.hashCode().toString(),
    ) {
        val mimeType: String get() = if (mediaPath == null) ClipboardEntry.MIME_TEXT_PLAIN else "image/png"
    }

    private val tables = mapOf(
        "clipboard_entries" to mutableListOf<Row>(),
        "pinned_entries" to mutableListOf<Row>(),
        "todo_entries" to mutableListOf<Row>(),
    )
    private var nextId = 1L

    /** What each ContentValues built by [ClipboardDatabase.contentEditValues] holds: content and hash. */
    private val recordedValues = HashMap<ContentValues, Pair<String, String>>()

    private lateinit var database: ClipboardDatabase
    private lateinit var service: ClipboardHistoryService

    /** A media file name as in the Saga report; the text row holds the same name. */
    private val name = "17960000000000000000000000015206.png"
    private val path = "clipboard_media/007/$name"

    private val tabs = listOf(
        ClipboardTab.HISTORY to "clipboard_entries",
        ClipboardTab.PINNED to "pinned_entries",
        ClipboardTab.TODOS to "todo_entries",
    )

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        // A swallowed exception must fail the test, not read as "nothing was written".
        every { Log.e(any(), any<String>()) } answers { error("Log.e: ${secondArg<String>()}") }
        every { Log.e(any(), any<String>(), any()) } answers { error("Log.e: ${secondArg<String>()}") }
        // ClipData and the stored settings (size limit, History duration) the service reads.
        ClipboardServiceFixture.mockStatics()

        val sqlite = fakeSqlite()
        database = spyk(ObjenesisStd().newInstance(ClipboardDatabase::class.java))
        every { database.writableDatabase } returns sqlite
        every { database.readableDatabase } returns sqlite
        every { database.contentEditValues(any(), any()) } answers {
            mockk<ContentValues>().also { recordedValues[it] = firstArg<String>() to secondArg<String>() }
        }
        // The follow-the-system-clipboard step after a History edit: not under test here.
        every { database.historyEntryIsPrivate(any()) } returns false

        val clipboard = mockk<ClipboardManager>(relaxed = true)
        every { clipboard.primaryClip } returns null
        val identity = object : UrlSanitizer {
            override fun process(text: String): String = text
        }
        val sanitization = mockk<SanitizationConfig>(relaxed = true)
        every { sanitization.sanitizer() } returns identity

        service = ObjenesisStd().newInstance(ClipboardHistoryService::class.java)
        service.setField("_context", mockk<Context>(relaxed = true))
        service.setField("_database", database)
        service.setField("_cm", clipboard)
        service.setField("_sanitizationConfig\$delegate", lazyOf(sanitization))
        service.setField("serviceScope", CoroutineScope(Dispatchers.Unconfined))
    }

    @After
    fun teardown() = unmockkAll()

    private fun add(table: String, content: String, mediaPath: String? = null): Row =
        Row(nextId++, content, mediaPath).also { tables.getValue(table) += it }

    private fun rows(table: String) = tables.getValue(table)

    private fun row(table: String, id: Long) = rows(table).single { it.id == id }

    // ─── A text row named like an image row ───

    @Test
    fun `editing the text row by its content keeps the same-named image row`() {
        for ((tab, table) in tabs) {
            val image = add(table, name, path)
            val text = add(table, name)

            val result = service.editEntryContent(name, "renamed note", tab)

            assertThat(result).isEqualTo(EditEntryResult.Success)
            assertWithMessage("$tab image row after editing the text row").that(row(table, image.id)).isEqualTo(image)
            assertWithMessage("$tab edited text row").that(row(table, text.id)).isEqualTo(Row(text.id, "renamed note"))
        }
    }

    @Test
    fun `a content-keyed edit never writes a media row`() {
        for ((tab, table) in tabs) {
            val image = add(table, name, path)

            val result = service.editEntryContent(name, "renamed", tab)

            assertWithMessage("$tab result").that(result).isEqualTo(EditEntryResult.EntryChanged)
            assertWithMessage("$tab image row").that(rows(table)).containsExactly(image)
        }
    }

    // ─── Two identical text rows ───

    @Test
    fun `a content-keyed edit of one of two identical text rows writes one row`() {
        for ((tab, table) in tabs) {
            val first = add(table, "same text")
            val second = add(table, "same text")

            assertThat(service.editEntryContent("same text", "edited text", tab)).isEqualTo(EditEntryResult.Success)

            assertWithMessage("$tab rows after the edit").that(rows(table).map { it.content })
                .containsExactly("same text", "edited text")
            assertWithMessage("$tab ids").that(rows(table).map { it.id }).containsExactly(first.id, second.id)
        }
    }

    // ─── By row id (the entry editor's save) ───

    @Test
    fun `editing the text row by its id keeps the same-named image row`() {
        for ((tab, table) in tabs) {
            val image = add(table, name, path)
            val text = add(table, name)

            assertThat(service.editEntryContent(name, "renamed note", tab, text.id)).isEqualTo(EditEntryResult.Success)

            assertWithMessage("$tab image row").that(row(table, image.id)).isEqualTo(image)
            assertWithMessage("$tab edited row").that(row(table, text.id)).isEqualTo(Row(text.id, "renamed note"))
        }
    }

    @Test
    fun `editing one of two identical text rows by its id keeps the other`() {
        for ((tab, table) in tabs) {
            val first = add(table, "same text")
            val second = add(table, "same text")

            assertThat(service.editEntryContent("same text", "edited text", tab, second.id)).isEqualTo(EditEntryResult.Success)

            assertWithMessage("$tab the other identical row").that(row(table, first.id)).isEqualTo(first)
            assertWithMessage("$tab edited row").that(row(table, second.id)).isEqualTo(Row(second.id, "edited text"))
        }
    }

    @Test
    fun `an id whose row changed meanwhile or names a media row writes nothing`() {
        for ((tab, table) in tabs) {
            val image = add(table, name, path)
            val changed = add(table, "changed elsewhere")
            val untouched = add(table, "opened text")

            assertWithMessage("$tab changed row").that(service.editEntryContent("opened text", "mine", tab, changed.id))
                .isEqualTo(EditEntryResult.EntryChanged)
            assertWithMessage("$tab media row").that(service.editEntryContent(name, "renamed", tab, image.id))
                .isEqualTo(EditEntryResult.EntryChanged)
            assertWithMessage("$tab rows").that(rows(table)).containsExactly(image, changed, untouched)
        }
    }

    // ─── Clean (bulk edit of a selection) ───

    @Test
    fun `Clean writes the selected row of two identical rows only`() {
        val first = add("pinned_entries", "a  b")
        val second = add("pinned_entries", "a  b")
        val entry = ClipboardEntry("a  b", 0L, rowId = second.id)

        val outcome = service.applyClean(
            ClipboardTab.PINNED, ClipboardBulkPlans.CleanPlan(listOf(entry to "a b"), unchanged = 0, skippedMedia = 0),
        ).getOrThrow()

        assertThat(outcome.cleaned).isEqualTo(1)
        assertWithMessage("the other identical row").that(row("pinned_entries", first.id)).isEqualTo(first)
        assertThat(row("pinned_entries", second.id)).isEqualTo(Row(second.id, "a b"))
    }

    // ─── The fake SQLite layer ───

    /**
     * Interprets `SELECT <cols> FROM <table> WHERE <conds> [ORDER BY <terms>] [LIMIT n]` and
     * `update(table, values, <conds>, args)` (values from [ClipboardDatabase.contentEditValues]),
     * where a cond is `col = ?`, `col != ?`, `col IS NULL` or `col IS NOT NULL` joined by AND, and
     * an ORDER BY term is a column or `col IS [NOT] NULL`. Transactions are accepted. Anything
     * else fails the test, so an unexpected statement cannot hide.
     */
    private fun fakeSqlite(): SQLiteDatabase {
        val sqlite = mockk<SQLiteDatabase>()
        var inTransaction = false
        every { sqlite.beginTransaction() } answers { inTransaction = true }
        every { sqlite.setTransactionSuccessful() } returns Unit
        every { sqlite.endTransaction() } answers { inTransaction = false }
        every { sqlite.inTransaction() } answers { inTransaction }
        every { sqlite.rawQuery(any(), any()) } answers {
            val sql = firstArg<String>().replace(Regex("\\s+"), " ").trim()
            select(sql, secondArg<Array<String>?>() ?: emptyArray())
        }
        every { sqlite.update(any(), any(), any(), any()) } answers {
            val table = rows(firstArg())
            val (content, hash) = recordedValues[secondArg()] ?: error("update with values not built by contentEditValues")
            val match = predicate(thirdArg(), arg<Array<String>?>(3) ?: emptyArray())
            var updated = 0
            table.replaceAll { row ->
                if (match(row)) row.copy(content = content, contentHash = hash).also { updated++ } else row
            }
            updated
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
        "content_hash" -> row.contentHash
        "media_path" -> row.mediaPath
        "mime_type" -> row.mimeType
        "is_private" -> 0
        "source_package" -> null
        else -> error("unexpected column: $name")
    }

    private fun predicate(where: String, args: Array<String>): (Row) -> Boolean {
        var next = 0
        val conds = where.split(" AND ").map { it.trim() }.map { cond ->
            when {
                cond.endsWith(" != ?") -> {
                    val col = cond.removeSuffix(" != ?")
                    val arg = args[next++]
                    { row: Row -> column(row, col)?.toString() != arg }
                }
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
