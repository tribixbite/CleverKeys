package tribixbite.cleverkeys

import android.os.Trace
import android.util.Log
import io.mockk.every
import io.mockk.just
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Review 2026-11-14 (low): a dictionary whose header is valid but whose body is cut short or
 * damaged threw unchecked exceptions (BufferUnderflowException) past the loaders'
 * `catch (IOException)`, into the async loader, which then re-ran the whole load on the main
 * thread. It is now an ordinary failed load.
 */
class BinaryDictionaryCorruptBodyTest {

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        mockkStatic(Trace::class)
        every { Trace.beginSection(any()) } just runs
        every { Trace.endSection() } just runs
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun aHeaderValidPackCutShortIsAFailedLoadNotAThrow() {
        val shipped = File("src/main/assets/dictionaries/en_enhanced.bin").readBytes()
        // Keep the header and the first part of the word list: every offset still points inside the
        // file, but the words run out mid-entry.
        val truncated = Files.createTempFile("ck-corrupt", ".bin").toFile()
        try {
            truncated.writeBytes(shipped.copyOf(4096))
            val loaded = BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(
                truncated, HashMap(), HashMap(),
            )
            assertFalse("a corrupt body must be reported as a failed load", loaded)
        } finally {
            truncated.delete()
        }
    }

    /** A V1 file with one word (`ab`) and one prefix, its counts replaced by the given ones. */
    private fun v1(wordCount: Int = 1, prefixCount: Int = 1, matchCount: Int = 1, matchIndex: Int = 0): java.nio.ByteBuffer {
        val b = java.nio.ByteBuffer.allocate(64).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.putInt(BinaryDictionaryParser.MAGIC_V1).putInt(BinaryDictionaryParser.VERSION_V1)
        b.putInt(wordCount).putInt(32).putInt(36).putInt(40).putInt(0).putInt(0)
        b.putShort(2).put('a'.code.toByte()).put('b'.code.toByte()) // word, at 32
        b.putInt(100) // frequency, at 36
        b.putInt(prefixCount).put(1).put('a'.code.toByte()).putInt(matchCount).putInt(matchIndex) // at 40
        b.flip()
        return b
    }

    /** L-10: a V1 file's counts sized arrays before anything had checked them against the file. */
    @Test
    fun v1CountsLargerThanTheFileAreAnErrorNotAnAllocation() {
        val words = HashMap<String, Int>()
        val index = HashMap<String, MutableSet<String>>()
        BinaryDictionaryParser.parseWithPrefixIndex(v1(), words, index)
        assertEquals(mapOf("ab" to 100), words)
        assertEquals(setOf("ab"), index["a"])

        for (corrupt in listOf(
            v1(wordCount = Int.MAX_VALUE), v1(wordCount = -1), v1(prefixCount = Int.MAX_VALUE), v1(prefixCount = -1),
            v1(matchCount = Int.MAX_VALUE), v1(matchCount = -1), v1(matchIndex = 7), v1(matchIndex = -1),
        )) {
            val thrown = runCatching { BinaryDictionaryParser.parseWithPrefixIndex(corrupt, HashMap(), HashMap()) }.exceptionOrNull()
            assertTrue("expected an IOException, got $thrown", thrown is java.io.IOException)
        }
    }

    /** The same counts on the bilingual index's V1 path, which reads an asset. */
    @Test
    fun aV1AssetWithAnImpossibleWordCountIsAFailedIndexLoad() {
        val assets = io.mockk.mockk<android.content.res.AssetManager>()
        val context = io.mockk.mockk<android.content.Context>(relaxed = true)
        every { context.assets } returns assets
        fun load(buffer: java.nio.ByteBuffer): Boolean {
            // The loader refuses anything under its minimum size, so pad the file.
            every { assets.open(any()) } returns java.io.ByteArrayInputStream(buffer.array().copyOf(buffer.limit()).copyOf(4096))
            return BinaryDictionaryLoader.loadIntoNormalizedIndex(context, "x.bin", NormalizedPrefixIndex("en"))
        }
        assertTrue("control: the well-formed file loads", load(v1()))
        assertFalse(load(v1(wordCount = Int.MAX_VALUE)))
    }
}
