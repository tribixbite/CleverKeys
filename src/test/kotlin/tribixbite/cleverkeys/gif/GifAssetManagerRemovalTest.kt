package tribixbite.cleverkeys.gif

import android.content.Context
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Removing a pack's files leaves no orphans and touches nothing else (coverage audit 2026-12-09
 * row 34): [GifAssetManager.removeThumbnails] deletes a GIF's thumbnail AND its full animation,
 * [GifAssetManager.removeFullGifs] only the animation (another pack still shows the thumbnail),
 * an emptied partition directory goes too, a shared one stays, and [GifAssetManager.clearAll]
 * leaves nothing of the GIF store.
 *
 * Real files under a temp files dir (the `GifAssetManagerPartialImportTest` idiom).
 */
class GifAssetManagerRemovalTest {

    private val objenesis = org.objenesis.ObjenesisStd()
    private lateinit var filesDir: File
    private lateinit var manager: GifAssetManager

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        filesDir = File("build/test-work/gif-asset-removal").apply { deleteRecursively(); mkdirs() }
        val context = mockk<Context>()
        every { context.filesDir } returns filesDir
        manager = objenesis.newInstance(GifAssetManager::class.java)
        GifAssetManager::class.java.getDeclaredField("context").apply { isAccessible = true }.set(manager, context)
        // Objenesis skips field initialisers: seed the lazy base dir as its initialiser would.
        GifAssetManager::class.java.getDeclaredField("gifsBaseDir\$delegate").apply { isAccessible = true }
            .set(manager, lazyOf(File(filesDir, "gifs")))
    }

    @After
    fun tearDown() {
        filesDir.deleteRecursively()
        unmockkAll()
    }

    private fun thumb(id: Long) = File(filesDir, Gif.getPartitionedPath(Gif.THUMBS_DIR, id))
    private fun full(id: Long) = File(filesDir, Gif.getPartitionedPath(Gif.FULL_DIR, id))

    private fun store(vararg files: File) = files.forEach { it.parentFile!!.mkdirs(); it.writeBytes(byteArrayOf(1)) }

    /** Every file left under the GIF store, relative to the files dir. */
    private fun remaining(): Set<String> =
        File(filesDir, "gifs").walkTopDown().filter { it.isFile }.map { it.relativeTo(filesDir).path }.toSet()

    @Test
    fun removingThumbnailsDeletesThemWithTheirAnimationsAndNothingElse() = runBlocking<Unit> {
        // 1 and 2 share partition 000 with 3, which another pack still holds; 1500 is alone in 001.
        store(thumb(1), full(1), thumb(2), thumb(3), full(3), thumb(1500), full(1500))

        manager.removeThumbnails(listOf(1L, 2L, 1500L))

        assertThat(remaining()).containsExactly(
            Gif.getPartitionedPath(Gif.THUMBS_DIR, 3),
            Gif.getPartitionedPath(Gif.FULL_DIR, 3),
        )
        assertWithMessage("an emptied partition directory is removed")
            .that(thumb(1500).parentFile!!.exists()).isFalse()
        assertThat(full(1500).parentFile!!.exists()).isFalse()
        assertWithMessage("a partition still holding another pack's GIF stays")
            .that(thumb(3).parentFile!!.isDirectory).isTrue()
    }

    @Test
    fun removingFullGifsKeepsTheThumbnails() = runBlocking<Unit> {
        store(thumb(7), full(7), thumb(8), full(8))

        manager.removeFullGifs(listOf(7L))

        assertThat(remaining()).containsExactly(
            Gif.getPartitionedPath(Gif.THUMBS_DIR, 7),
            Gif.getPartitionedPath(Gif.THUMBS_DIR, 8),
            Gif.getPartitionedPath(Gif.FULL_DIR, 8),
        )
    }

    @Test
    fun idsWithoutFilesAreHarmless() = runBlocking<Unit> {
        store(thumb(9))

        manager.removeThumbnails(listOf(10L, 11L))
        manager.removeFullGifs(listOf(9L))

        assertThat(remaining()).containsExactly(Gif.getPartitionedPath(Gif.THUMBS_DIR, 9))
    }

    @Test
    fun clearAllLeavesNothingOfTheGifStore() = runBlocking<Unit> {
        store(thumb(1), full(1), thumb(2000), File(filesDir, "gif_packs/old/pack.zip"))
        val unrelated = File(filesDir, "clipboard_media/keep.png").also { store(it) }

        manager.clearAll()

        assertThat(File(filesDir, "gifs").exists()).isFalse()
        assertThat(File(filesDir, "gif_packs").exists()).isFalse()
        assertWithMessage("other features' files stay").that(unrelated.exists()).isTrue()
    }
}
