package tribixbite.cleverkeys.gif.giphy

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.nio.file.Files
import org.junit.Test

class GiphyClientTest {

    @Test
    fun buildTrendingAndSearchUrls_encodeParameters() {
        val trending = GiphyClient.buildTrendingUrl("key+1", limit = 20, offset = 5)
        assertThat(trending).isEqualTo(
            "https://api.giphy.com/v1/gifs/trending?api_key=key%2B1&limit=20&offset=5&rating=g"
        )
        val search = GiphyClient.buildSearchUrl("abc", "terima kasih", limit = 100, offset = -3)
        assertThat(search).isEqualTo(
            "https://api.giphy.com/v1/gifs/search?api_key=abc&q=terima+kasih&limit=50&offset=0&rating=g"
        )
    }

    @Test
    fun parseResponse_extractsPreviewAndPreferredMediaUrl() {
        val json = """
            {
              "data": [
                {
                  "id": "AbC123",
                  "title": "Happy Cat GIF",
                  "url": "https://giphy.com/gifs/happy-cat-AbC123",
                  "images": {
                    "fixed_width_small": {
                      "webp": "https://media.giphy.com/media/AbC123/100w.webp",
                      "url": "https://media.giphy.com/media/AbC123/100w.gif"
                    },
                    "fixed_width": {
                      "url": "https://media.giphy.com/media/AbC123/200w.gif",
                      "webp": "https://media.giphy.com/media/AbC123/200w.webp"
                    }
                  }
                },
                {
                  "id": "WebpOnly",
                  "title": "",
                  "images": {
                    "original": {
                      "webp": "https://media.giphy.com/media/WebpOnly/giphy.webp"
                    }
                  }
                },
                {
                  "id": "",
                  "title": "Invalid",
                  "images": {}
                }
              ]
            }
        """.trimIndent()

        val results = GiphyClient.parseResponse(json)
        assertThat(results).hasSize(2)

        assertThat(results[0].id).isEqualTo("AbC123")
        assertThat(results[0].title).isEqualTo("Happy Cat GIF")
        assertThat(results[0].previewUrl).isEqualTo("https://media.giphy.com/media/AbC123/100w.webp")
        assertThat(results[0].mediaUrl).isEqualTo("https://media.giphy.com/media/AbC123/200w.gif")
        assertThat(results[0].mimeType).isEqualTo(GiphyClient.MIME_GIF)
        assertThat(results[0].pageUrl).isEqualTo("https://giphy.com/gifs/happy-cat-AbC123")

        assertThat(results[1].id).isEqualTo("WebpOnly")
        assertThat(results[1].title).isEqualTo("GIF")
        assertThat(results[1].previewUrl).isEqualTo("https://media.giphy.com/media/WebpOnly/giphy.webp")
        assertThat(results[1].mediaUrl).isEqualTo("https://media.giphy.com/media/WebpOnly/giphy.webp")
        assertThat(results[1].mimeType).isEqualTo(GiphyClient.MIME_WEBP)
    }

    @Test
    fun parseResponse_handlesMalformedJsonGracefully() {
        assertThat(GiphyClient.parseResponse("{not json")).isEmpty()
        assertThat(GiphyClient.parseResponse("{}")).isEmpty()
    }

    @Test
    fun evictCacheIfNeeded_removesOldestFilesFirst() {
        val dir = Files.createTempDirectory("giphy_cache_test").toFile()
        try {
            val oldFile = File(dir, "old.gif").apply {
                writeBytes(ByteArray(60))
                setLastModified(1_000L)
            }
            val midFile = File(dir, "mid.gif").apply {
                writeBytes(ByteArray(60))
                setLastModified(2_000L)
            }
            val newFile = File(dir, "new.gif").apply {
                writeBytes(ByteArray(60))
                setLastModified(3_000L)
            }

            GiphyClient.evictCacheIfNeeded(dir, maxBytes = 120L)

            assertThat(oldFile.exists()).isFalse()
            assertThat(midFile.exists()).isTrue()
            assertThat(newFile.exists()).isTrue()
        } finally {
            dir.deleteRecursively()
        }
    }
}
