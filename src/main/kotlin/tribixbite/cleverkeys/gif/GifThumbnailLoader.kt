package tribixbite.cleverkeys.gif

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Loads the GIF grid's thumbnails: static WebP files the app already has on disk
 * (`Gif.getThumbnailPath`), decoded at [THUMB_SIZE_PX] and kept in a bounded memory cache.
 *
 * It replaces the Coil image library (audit 2026-12-24, M-63), which brought a whole HTTP client
 * into an app without network permission to do this one thing. Everything here is local: a file
 * path in, a bitmap out.
 *
 * Every public method is called on the main thread.
 *
 * @param maxCacheBytes the memory cache's ceiling
 * @param io where files are read and decoded
 * @param decode file to bitmap, or null when it is not a readable image (a seam for tests)
 */
internal class GifThumbnailLoader(
    maxCacheBytes: Int = MAX_CACHE_BYTES,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val decode: (File) -> Bitmap? = ::decodeThumbnail,
) {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    /** Decoded thumbnails by [keyOf], weighed in bytes. */
    private val cache = object : LruCache<String, Bitmap>(maxCacheBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    /** The load each view waits for. Weak: a view the grid dropped must not be kept by it. */
    private val pending = WeakHashMap<ImageView, Job>()

    /**
     * Show [file]'s thumbnail in [view]. A view is reused for other GIFs as the grid scrolls, so
     * its previous load is cancelled and its previous image replaced at once: by the cached
     * thumbnail, else by nothing until this one is decoded. A missing or damaged file leaves it
     * empty.
     */
    fun load(file: File, view: ImageView) {
        pending.remove(view)?.cancel()
        val key = keyOf(file)
        val cached = cache.get(key)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }
        view.setImageDrawable(null)
        pending[view] = scope.launch {
            val bitmap = withContext(io) { decodeOrNull(file) } ?: return@launch
            cache.put(key, bitmap)
            view.setImageBitmap(bitmap)
        }
    }

    /** [view] left the grid: stop its load and let go of its bitmap. */
    fun clear(view: ImageView) {
        pending.remove(view)?.cancel()
        view.setImageDrawable(null)
    }

    /** Cancel every load and free the cache; the loader is not used again. Safe to repeat. */
    fun clearAndShutdown() {
        scope.cancel()
        pending.clear()
        cache.evictAll()
    }

    private fun decodeOrNull(file: File): Bitmap? = try {
        decode(file)
    } catch (e: Exception) {
        Log.w(TAG, "Unreadable GIF thumbnail ${file.name}", e)
        null
    } catch (e: OutOfMemoryError) {
        // The keyboard keeps running with an empty cell; the next bind tries again.
        Log.w(TAG, "No memory for GIF thumbnail ${file.name}", e)
        null
    }

    companion object {
        private const val TAG = "GifThumbnailLoader"

        /**
         * A 200 px ARGB_8888 thumbnail is about 160 KB, so 32 MB holds two 100-item pages
         * without letting the keyboard's process grow with the collection.
         */
        const val MAX_CACHE_BYTES = 32 * 1024 * 1024

        /** Thumbnails are decoded so that the shorter side has this many pixels. */
        const val THUMB_SIZE_PX = 200

        /** One cache entry per file and version of it: a pack replaced by a newer one reuses its file names. */
        internal fun keyOf(file: File): String = "${file.path}:${file.lastModified()}"

        /**
         * The power-of-two subsampling that keeps the shorter side of a [width] x [height] image
         * at or above [THUMB_SIZE_PX].
         */
        internal fun sampleSizeFor(width: Int, height: Int): Int {
            var sample = 1
            while (minOf(width, height) / (sample * 2) >= THUMB_SIZE_PX) sample *= 2
            return sample
        }

        /** The size a [width] x [height] image is shown at: the shorter side at [THUMB_SIZE_PX], never enlarged. */
        internal fun targetSizeFor(width: Int, height: Int): Pair<Int, Int> {
            val scale = max(THUMB_SIZE_PX.toFloat() / width, THUMB_SIZE_PX.toFloat() / height)
            if (scale >= 1f) return width to height
            return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
        }

        /** [file] decoded at thumbnail size, or null when it is missing or no image. */
        internal fun decodeThumbnail(file: File): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight)
            }
            val decoded = BitmapFactory.decodeFile(file.path, options) ?: return null
            val (width, height) = targetSizeFor(decoded.width, decoded.height)
            val scaled = if (width == decoded.width && height == decoded.height) decoded
                else Bitmap.createScaledBitmap(decoded, width, height, true).also { if (it !== decoded) decoded.recycle() }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return scaled
            // In graphics memory only; null when the device cannot (then the plain one is used).
            val hardware = scaled.copy(Bitmap.Config.HARDWARE, false) ?: return scaled
            scaled.recycle()
            return hardware
        }
    }
}
