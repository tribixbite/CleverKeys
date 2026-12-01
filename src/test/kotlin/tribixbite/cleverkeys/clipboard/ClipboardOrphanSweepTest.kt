package tribixbite.cleverkeys.clipboard

import android.util.Log
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.ClipboardDatabase
import tribixbite.cleverkeys.ClipboardHistoryService
import tribixbite.cleverkeys.ClipboardMediaManager

/**
 * Pre-tag Fable audit (2026-11-28, MEDIUM): the startup sweep handed whatever
 * `getAllReferencedMediaPaths` returned to `cleanupOrphans`, which deletes every media file
 * outside the set; a database read error returned an empty set and so deleted every clipboard
 * image. The sweep now runs only on a complete read. Service tier as in
 * [ClipboardMediaDeletionCleanupTest] (Objenesis service over mocks).
 */
class ClipboardOrphanSweepTest {

    private lateinit var database: ClipboardDatabase
    private lateinit var mediaManager: ClipboardMediaManager
    private lateinit var service: ClipboardHistoryService

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.d(any(), any<String>()) } returns 0
        database = mockk(relaxed = true)
        mediaManager = mockk(relaxed = true)
        service = ObjenesisStd().newInstance(ClipboardHistoryService::class.java)
        service.setField("_database", database)
        service.setField("_mediaManager\$delegate", lazyOf(mediaManager))
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun aFailedReadDeletesNothing() {
        every { database.getAllReferencedMediaPaths() } returns null
        service.sweepOrphanMedia()
        verify(exactly = 0) { mediaManager.cleanupOrphans(any()) }
    }

    @Test
    fun aCompleteReadSweepsWithThatSet() {
        val referenced = setOf("clipboard_media/001/a.png")
        every { database.getAllReferencedMediaPaths() } returns referenced
        service.sweepOrphanMedia()
        verify(exactly = 1) { mediaManager.cleanupOrphans(referenced) }
    }

    private fun Any.setField(name: String, value: Any?) {
        var cls: Class<*>? = javaClass
        while (cls != null) {
            val field = cls.declaredFields.firstOrNull { it.name == name }
            if (field != null) {
                field.isAccessible = true
                field.set(this, value)
                return
            }
            cls = cls.superclass
        }
        error("no field $name")
    }
}
