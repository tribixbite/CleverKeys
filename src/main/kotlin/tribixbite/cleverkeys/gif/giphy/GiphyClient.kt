package tribixbite.cleverkeys.gif.giphy

import com.google.gson.JsonParser
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import javax.net.ssl.HttpsURLConnection

/** One GIF result returned by the GIPHY REST API. */
data class GiphyGif(
    val id: String,
    val title: String,
    val previewUrl: String,
    val mediaUrl: String,
    val mimeType: String,
    val pageUrl: String?,
)

/**
 * Lightweight, zero-dependency GIPHY client using [HttpsURLConnection] + Gson (already bundled).
 *
 * Files are cached under `{cacheDir}/gifs/giphy/`, which is already exposed by
 * `res/xml/gif_file_paths.xml` (`<cache-path name="gifs_cache" path="gifs/" />`) for
 * `FileProvider` + `InputConnectionCompat.commitContent`.
 */
object GiphyClient {
    const val DEFAULT_LIMIT = 30
    const val MAX_CACHE_BYTES = 25L * 1024L * 1024L
    const val MIME_GIF = "image/gif"
    const val MIME_WEBP = "image/webp"

    private const val API_BASE = "https://api.giphy.com/v1/gifs"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val CACHE_SUBDIR = "gifs/giphy"

    /** Build the GIPHY trending endpoint URL. */
    fun buildTrendingUrl(apiKey: String, limit: Int = DEFAULT_LIMIT, offset: Int = 0): String {
        val k = encode(apiKey)
        return "$API_BASE/trending?api_key=$k&limit=${limit.coerceIn(1, 50)}&offset=${offset.coerceAtLeast(0)}&rating=g"
    }

    /** Build the GIPHY search endpoint URL. */
    fun buildSearchUrl(apiKey: String, query: String, limit: Int = DEFAULT_LIMIT, offset: Int = 0): String {
        val k = encode(apiKey)
        val q = encode(query.trim())
        return "$API_BASE/search?api_key=$k&q=$q&limit=${limit.coerceIn(1, 50)}&offset=${offset.coerceAtLeast(0)}&rating=g"
    }

    /** Fetch trending GIFs (blocking — call off main thread). */
    fun trending(apiKey: String, limit: Int = DEFAULT_LIMIT, offset: Int = 0): List<GiphyGif> =
        parseResponse(fetchJson(buildTrendingUrl(apiKey, limit, offset)))

    /** Search GIFs by [query] (blocking — call off main thread). */
    fun search(apiKey: String, query: String, limit: Int = DEFAULT_LIMIT, offset: Int = 0): List<GiphyGif> =
        parseResponse(fetchJson(buildSearchUrl(apiKey, query, limit, offset)))

    /**
     * Parse a GIPHY `/v1/gifs/trending` or `/v1/gifs/search` JSON response.
     * Pure JVM so it is covered by `GiphyClientTest`.
     */
    fun parseResponse(json: String): List<GiphyGif> {
        val root = try {
            JsonParser.parseString(json).asJsonObject
        } catch (_: Exception) {
            return emptyList()
        }
        val data = root.getAsJsonArray("data") ?: return emptyList()
        val out = ArrayList<GiphyGif>(data.size())
        for (el in data) {
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val id = obj.get("id")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            if (id.isEmpty()) continue
            val title = obj.get("title")?.takeIf { !it.isJsonNull }?.asString?.trim()
                ?.takeIf { it.isNotEmpty() } ?: "GIF"
            val pageUrl = obj.get("url")?.takeIf { !it.isJsonNull }?.asString?.trim()
                ?.takeIf { it.startsWith("https://") }
            val images = obj.getAsJsonObject("images") ?: continue

            val fixedWidthSmall = images.getAsJsonObject("fixed_width_small")
            val fixedWidthDownsampled = images.getAsJsonObject("fixed_width_downsampled")
            val fixedWidth = images.getAsJsonObject("fixed_width")
            val original = images.getAsJsonObject("original")

            val previewUrl = pickUrl(fixedWidthSmall, "webp", "url")
                ?: pickUrl(fixedWidthDownsampled, "webp", "url")
                ?: pickUrl(fixedWidth, "webp", "url")
                ?: pickUrl(original, "webp", "url")
                ?: continue

            // Prefer compact animated GIF (universally supported by WhatsApp/Telegram/etc.)
            // and fall back to animated WebP if no GIF URL is provided.
            val gifUrl = pickUrl(fixedWidth, "url")
                ?: pickUrl(fixedWidthDownsampled, "url")
                ?: pickUrl(original, "url")
            val webpUrl = pickUrl(fixedWidth, "webp")
                ?: pickUrl(original, "webp")

            val (mediaUrl, mimeType) = when {
                gifUrl != null -> gifUrl to MIME_GIF
                webpUrl != null -> webpUrl to MIME_WEBP
                else -> previewUrl to if (previewUrl.endsWith(".webp", ignoreCase = true)) MIME_WEBP else MIME_GIF
            }

            out.add(
                GiphyGif(
                    id = id,
                    title = title,
                    previewUrl = previewUrl,
                    mediaUrl = mediaUrl,
                    mimeType = mimeType,
                    pageUrl = pageUrl,
                )
            )
        }
        return out
    }

    /** Cache directory shared through FileProvider (`gifs_cache`). */
    fun cacheDir(appCacheDir: File): File = File(appCacheDir, CACHE_SUBDIR).apply { mkdirs() }

    /**
     * Download a full animated GIF/WebP into [appCacheDir]/gifs/giphy/ (reusing cached bytes when
     * present) and enforce [MAX_CACHE_BYTES] LRU eviction. Blocking — call off main thread.
     */
    fun downloadToCache(appCacheDir: File, gif: GiphyGif): File? {
        val dir = cacheDir(appCacheDir)
        val ext = if (gif.mimeType == MIME_WEBP) "webp" else "gif"
        val safeId = sanitizeId(gif.id)
        val target = File(dir, "$safeId.$ext")
        if (target.isFile && target.length() > 0L) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }
        val tmp = File(dir, "$safeId.$ext.tmp")
        return try {
            val bytes = downloadBytes(gif.mediaUrl) ?: return null
            if (bytes.isEmpty()) return null
            tmp.writeBytes(bytes)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            evictCacheIfNeeded(dir, MAX_CACHE_BYTES)
            target
        } catch (_: Exception) {
            tmp.delete()
            null
        }
    }

    /** Fetch raw bytes for a preview thumbnail URL (blocking — call off main thread). */
    fun downloadBytes(urlString: String): ByteArray? {
        if (!urlString.startsWith("https://")) return null
        val conn = openHttps(urlString) ?: return null
        return try {
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.requestMethod = "GET"
            val code = conn.responseCode
            if (code !in 200..299) return null
            conn.inputStream.use { readCapped(it, MAX_CACHE_BYTES.toInt()) }
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /** Evict oldest cached files until total size is at or below [maxBytes]. */
    fun evictCacheIfNeeded(dir: File, maxBytes: Long) {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        val oldestFirst = files.sortedBy { it.lastModified() }
        for (file in oldestFirst) {
            if (total <= maxBytes) break
            val len = file.length()
            if (file.delete()) total -= len
        }
    }

    private fun fetchJson(urlString: String): String {
        val conn = openHttps(urlString) ?: error("Unable to open HTTPS connection")
        return try {
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("GIPHY HTTP $code")
            }
            conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openHttps(urlString: String): HttpURLConnection? {
        val url = URL(urlString)
        return (url.openConnection() as? HttpsURLConnection)?.apply {
            instanceFollowRedirects = true
        }
    }

    private fun pickUrl(obj: com.google.gson.JsonObject?, vararg keys: String): String? {
        if (obj == null) return null
        for (key in keys) {
            val v = obj.get(key)?.takeIf { !it.isJsonNull }?.asString?.trim()
            if (!v.isNullOrEmpty() && v.startsWith("https://")) return v
        }
        return null
    }

    private fun sanitizeId(id: String): String =
        id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80).ifEmpty { "gif" }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun readCapped(input: InputStream, maxBytes: Int): ByteArray? {
        val buffer = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
