package tribixbite.cleverkeys.gif

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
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

    /** Decoded thumbnails by file path, weighed in bytes. All of them were read at [cachedVersion]. */
    private val cache = object : LruCache<String, Bitmap>(maxCacheBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    /** The [filesVersion] the cache belongs to. */
    private var cachedVersion = filesVersion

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
        // A replaced pack reuses its file names. Asking the file for its date would do too, but this
        // runs on the main thread for every cell bound while scrolling.
        val version = filesVersion
        if (version != cachedVersion) {
            cache.evictAll()
            cachedVersion = version
        }
        val key = file.path
        val cached = cache.get(key)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }
        view.setImageDrawable(null)
        pending[view] = scope.launch {
            val bitmap = withContext(io) { decodeOrNull(file) } ?: return@launch
            // Read before a pack operation ended: it may be the file as it was, or half written.
            if (version == filesVersion) cache.put(key, bitmap)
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
         * A 200 px square ARGB_8888 thumbnail is about 160 KB, so 32 MB holds two 100-item pages
         * without letting the keyboard's process grow with the collection.
         */
        const val MAX_CACHE_BYTES = 32 * 1024 * 1024

        /** Thumbnails are decoded so that the shorter side has this many pixels. */
        const val THUMB_SIZE_PX = 200

        /**
         * The most pixels on the longer side. Cells crop to their centre, so more is never seen; a
         * banner of 200 x 16000 would take 13 MB of the cache alone.
         */
        const val MAX_LONG_SIDE_PX = 3 * THUMB_SIZE_PX

        private val filesVersionCounter = AtomicInteger()

        /** Goes up whenever the thumbnail files on disk may have changed. */
        internal val filesVersion: Int get() = filesVersionCounter.get()

        /** A pack was imported, replaced or removed (its files are written): cached thumbnails may be old. */
        fun filesChanged() {
            filesVersionCounter.incrementAndGet()
        }

        /**
         * The power-of-two subsampling that keeps the shorter side of a [width] x [height] image
         * at or above [THUMB_SIZE_PX], or more where the longer one is still over [MAX_LONG_SIDE_PX].
         */
        internal fun sampleSizeFor(width: Int, height: Int): Int {
            var sample = 1
            while (minOf(width, height) / (sample * 2) >= THUMB_SIZE_PX ||
                maxOf(width, height) / (sample * 2) >= MAX_LONG_SIDE_PX
            ) sample *= 2
            return sample
        }

        /**
         * The size a [width] x [height] image is shown at: the shorter side at [THUMB_SIZE_PX] and
         * the longer one within [MAX_LONG_SIDE_PX], never enlarged.
         */
        internal fun targetSizeFor(width: Int, height: Int): Pair<Int, Int> {
            val scale = min(
                max(THUMB_SIZE_PX.toFloat() / width, THUMB_SIZE_PX.toFloat() / height),
                MAX_LONG_SIDE_PX.toFloat() / maxOf(width, height),
            )
            if (scale >= 1f) return width to height
            return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
        }

        /**
         * [file] decoded at thumbnail size, or null when it is missing or no image.
         *
         * An ordinary bitmap, not a [Bitmap.Config.HARDWARE] one: those throw when their view is
         * drawn on a software canvas, and hold about two file descriptors each. Published packs
         * have 80 px thumbnails, of which the cache holds over a thousand, and some Android 9
         * devices allow a process only 1024 (Glide's HardwareConfigState, b/139097735). The cache
         * is shared by views and filled before they are attached, so no view can be asked first.
         */
        internal fun decodeThumbnail(file: File): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight)
            }
            val decoded = BitmapFactory.decodeFile(file.path, options) ?: return null
            val (width, height) = targetSizeFor(decoded.width, decoded.height)
            if (width == decoded.width && height == decoded.height) return decoded
            return Bitmap.createScaledBitmap(decoded, width, height, true).also { if (it !== decoded) decoded.recycle() }
        }
    }
}
