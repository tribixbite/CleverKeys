package tribixbite.cleverkeys.gif

import android.graphics.Bitmap
import android.util.Log
import android.widget.ImageView
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * [GifThumbnailLoader]: what a recycled grid cell shows, what the cache keeps, and what a damaged
 * file does. Mock tier: the views and bitmaps are mocks and the decoder is injected; the real
 * WebP decode runs on a device (`GifGridPagingInstrumentedTest`). "Main" and "IO" are queues the
 * test runs in the order it wants.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GifThumbnailLoaderTest {

    private class QueueDispatcher : CoroutineDispatcher() {
        val queue = LinkedBlockingQueue<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.put(block) }
        fun runAll() { while (true) (queue.poll() ?: break).run() }
    }

    private val main = QueueDispatcher()
    private val io = QueueDispatcher()
    private val decoded = mutableListOf<String>()
    private val bitmaps = HashMap<String, Bitmap>()

    /** What each view shows now. */
    private val shown = HashMap<ImageView, Bitmap?>()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>(), any()) } returns 0
        Dispatchers.setMain(main)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkAll()
    }

    private fun view(): ImageView = mockk<ImageView>(relaxed = true).also { v ->
        every { v.setImageBitmap(any()) } answers { shown[v] = firstArg() }
        every { v.setImageDrawable(null) } answers { shown[v] = null }
    }

    private fun bitmapOf(name: String, bytes: Int = 100): Bitmap =
        bitmaps.getOrPut(name) { mockk<Bitmap> { every { allocationByteCount } returns bytes } }

    private fun loader(maxBytes: Int = 1_000, decode: (File) -> Bitmap? = { bitmapOf(it.name) }) =
        GifThumbnailLoader(maxBytes, io) { file -> decoded += file.name; decode(file) }

    private fun settle() {
        while (main.queue.isNotEmpty() || io.queue.isNotEmpty()) { main.runAll(); io.runAll() }
    }

    private fun gif(name: String) = File("no-such-dir/$name")

    @Test
    fun aRecycledCellNeverShowsThePreviousGif() {
        val loader = loader()
        val cell = view()
        loader.load(gif("a.webp"), cell)
        settle()
        assertThat(shown[cell]).isSameInstanceAs(bitmapOf("a.webp"))

        loader.load(gif("b.webp"), cell)
        assertWithMessage("while b loads").that(shown[cell]).isNull()
        loader.load(gif("c.webp"), cell) // scrolled on before b was decoded
        settle()

        assertThat(shown[cell]).isSameInstanceAs(bitmapOf("c.webp"))
        val skipped = bitmapOf("b.webp")
        verify(exactly = 0) { cell.setImageBitmap(skipped) }
    }

    @Test
    fun aClearedCellStaysEmpty() {
        val loader = loader()
        val cell = view()
        loader.load(gif("a.webp"), cell)
        main.runAll()
        loader.clear(cell)
        settle()
        assertThat(shown[cell]).isNull()
    }

    @Test
    fun aThumbnailIsDecodedOnceWhileItIsCachedAndTheCacheIsBoundedInBytes() {
        val loader = loader(maxBytes = 250)
        for (name in listOf("a.webp", "a.webp", "b.webp", "a.webp")) { loader.load(gif(name), view()); settle() }
        assertThat(decoded).containsExactly("a.webp", "b.webp").inOrder()

        loader.load(gif("c.webp"), view()); settle() // 300 bytes: b, the least recently used, goes
        loader.load(gif("a.webp"), view()); settle()
        assertThat(decoded).containsExactly("a.webp", "b.webp", "c.webp").inOrder()
        loader.load(gif("b.webp"), view()); settle()
        assertThat(decoded.last()).isEqualTo("b.webp")
    }

    @Test
    fun aDamagedOrHugeFileLeavesTheCellEmptyAndTheNextOneLoads() {
        val loader = loader { file ->
            when (file.name) {
                "damaged.webp" -> null
                "unreadable.webp" -> throw SecurityException("denied")
                "huge.webp" -> throw OutOfMemoryError("bitmap")
                else -> bitmapOf(file.name)
            }
        }
        for (bad in listOf("damaged.webp", "unreadable.webp", "huge.webp")) {
            val cell = view()
            loader.load(gif(bad), cell)
            settle()
            assertWithMessage(bad).that(shown[cell]).isNull()
        }
        val cell = view()
        loader.load(gif("good.webp"), cell)
        settle()
        assertThat(shown[cell]).isSameInstanceAs(bitmapOf("good.webp"))
    }

    @Test
    fun shuttingDownStopsTheLoads() {
        val loader = loader()
        val cell = view()
        loader.load(gif("a.webp"), cell)
        loader.clearAndShutdown()
        loader.clearAndShutdown()
        settle()
        assertThat(shown[cell]).isNull()
        assertThat(decoded).isEmpty()
    }

    @Test
    fun thumbnailsFillTheTargetAndAreNeverEnlarged() {
        assertThat(GifThumbnailLoader.sampleSizeFor(200, 150)).isEqualTo(1)
        assertThat(GifThumbnailLoader.sampleSizeFor(1600, 800)).isEqualTo(4)
        assertThat(GifThumbnailLoader.sampleSizeFor(799, 799)).isEqualTo(2)
        assertThat(GifThumbnailLoader.targetSizeFor(400, 300)).isEqualTo(267 to 200)
        assertThat(GifThumbnailLoader.targetSizeFor(300, 900)).isEqualTo(200 to 600)
        assertThat(GifThumbnailLoader.targetSizeFor(120, 90)).isEqualTo(120 to 90)
    }

    /** A banner far longer than it is wide would take tens of MB and push every other thumbnail out. */
    @Test
    fun theLongerSideIsBoundedToo() {
        for ((w, h) in listOf(200 to 16_384, 16_384 to 200, 100 to 16_383, 1 to 16_383, 300 to 1_100)) {
            val sample = GifThumbnailLoader.sampleSizeFor(w, h)
            assertWithMessage("$w x $h decoded").that(maxOf(w, h) / sample).isLessThan(1_300)
            val (tw, th) = GifThumbnailLoader.targetSizeFor(maxOf(1, w / sample), maxOf(1, h / sample))
            assertWithMessage("$w x $h shown").that(maxOf(tw, th)).isAtMost(600)
            assertWithMessage("$w x $h shown").that(minOf(tw, th)).isAtLeast(1)
        }
    }

    /** Scrolling binds cells on the main thread: a thumbnail in memory costs no file access. */
    @Test
    fun bindingReadsNoFileOnTheMainThread() {
        val stats = java.util.concurrent.atomic.AtomicInteger()
        val file = object : File("no-such-dir/a.webp") {
            override fun lastModified(): Long { stats.incrementAndGet(); return super.lastModified() }
            override fun length(): Long { stats.incrementAndGet(); return super.length() }
            override fun exists(): Boolean { stats.incrementAndGet(); return super.exists() }
        }
        val loader = loader()
        loader.load(file, view())
        settle()
        loader.load(file, view())
        assertThat(stats.get()).isEqualTo(0)
    }

    /**
     * A hardware bitmap throws when its view is drawn on a software canvas, and takes file
     * descriptors each (the cache holds hundreds). The cache is shared by views and filled before
     * they are attached, so no view can be asked first.
     */
    @Test
    fun thumbnailsAreNeverHardwareBitmaps() {
        assertThat(File("src/main/kotlin/tribixbite/cleverkeys/gif/GifThumbnailLoader.kt").readText())
            .doesNotContain("copy(Bitmap.Config.HARDWARE")
    }

    /** A pack replaced by a newer one writes the same file names. */
    @Test
    fun aRewrittenFileIsNotServedFromTheCache() {
        var onDisk = "old"
        val loader = loader { bitmapOf(onDisk) }
        val cell = view()
        loader.load(gif("1.webp"), cell); settle()
        assertThat(shown[cell]).isSameInstanceAs(bitmapOf("old"))

        onDisk = "new"
        GifThumbnailLoader.filesChanged()
        loader.load(gif("1.webp"), cell); settle()
        assertThat(shown[cell]).isSameInstanceAs(bitmapOf("new"))
        loader.load(gif("1.webp"), cell); settle()
        assertThat(decoded).hasSize(2)
    }

    /** Decoded while the pack was being replaced: shown, but the next bind reads the new file. */
    @Test
    fun aThumbnailReadDuringAPackChangeIsNotKept() {
        val loader = loader()
        loader.load(gif("1.webp"), view())
        main.runAll(); io.runAll() // read, not yet delivered
        GifThumbnailLoader.filesChanged()
        settle()
        loader.load(gif("1.webp"), view()); settle()
        assertThat(decoded).containsExactly("1.webp", "1.webp")
    }
}
