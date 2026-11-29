package tribixbite.cleverkeys.clipboard

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.ClipboardDatabase

/**
 * Pre-tag Fable audit (2026-11-28, MEDIUM): `getReferencedMediaPaths` caught every exception and
 * returned whatever it had read so far, and the startup sweep deleted every media file outside
 * that set, so one read error at startup deleted every clipboard image. The read now reports a
 * failure (null) for ANY error, a partial read included, and the callers skip the sweep then.
 *
 * Mock tier: an Objenesis-built spy over the real method, its `readableDatabase` stubbed.
 */
class ClipboardReferencedMediaReadTest {

    private lateinit var db: ClipboardDatabase
    private lateinit var sqlite: SQLiteDatabase

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        sqlite = mockk()
        db = spyk(ObjenesisStd().newInstance(ClipboardDatabase::class.java))
        every { db.readableDatabase } returns sqlite
    }

    @After
    fun tearDown() = unmockkAll()

    private fun cursorOf(vararg paths: String): Cursor {
        var i = -1
        return mockk(relaxed = true) {
            every { moveToNext() } answers { ++i < paths.size }
            every { getString(0) } answers { paths[i] }
        }
    }

    @Test
    fun aCompleteReadReturnsEveryTablesPaths() {
        every { sqlite.rawQuery(any(), any()) } returnsMany listOf(
            cursorOf("clipboard_media/001/a.png"), cursorOf("clipboard_media/002/b.png"), cursorOf(),
        )
        assertThat(db.getReferencedMediaPaths(includePrivate = true))
            .containsExactly("clipboard_media/001/a.png", "clipboard_media/002/b.png")
    }

    @Test
    fun anUnopenableDatabaseIsAFailureNotAnEmptySet() {
        every { db.readableDatabase } throws IllegalStateException("database is locked")
        assertThat(db.getReferencedMediaPaths(includePrivate = true)).isNull()
        assertThat(db.getAllReferencedMediaPaths()).isNull()
    }

    @Test
    fun aReadThatFailsPartWayIsAFailureNotAPartialSet() {
        // History reads fine; the pinned table throws: the one path read must not be returned.
        every { sqlite.rawQuery(any(), any()) } returns cursorOf("clipboard_media/001/a.png") andThenThrows
            IllegalStateException("disk I/O error")
        assertThat(db.getReferencedMediaPaths(includePrivate = true)).isNull()
    }
}
