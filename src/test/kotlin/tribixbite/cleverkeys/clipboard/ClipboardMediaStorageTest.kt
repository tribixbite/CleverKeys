package tribixbite.cleverkeys.clipboard

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.ClipboardMediaManager

/**
 * The on-disk side of clipboard media (2026-12-04 coverage lane): what [ClipboardMediaManager]
 * stores when an image, video or file is copied, what it refuses, and what it leaves behind.
 *
 * A copied `content://` URI is readable only until the clipboard changes, so [saveMedia] copies
 * the bytes into `files/clipboard_media/<partition>/<sha256>.<ext>` at once. These tests read the
 * stored file back and recompute the hash independently: a row whose file is missing, truncated
 * or misnamed pastes nothing. The refusal paths (too large, empty, unreadable, a read that fails
 * half way) must leave no file at all, since nothing in the database will ever reference it.
 *
 * Real files in a temporary `filesDir`; only the Android boundary (Context, ContentResolver,
 * Uri, Log) is mocked. Thumbnails are out of scope here (`ClipboardMediaThumbnailTest`): every
 * MIME type used below is one [ClipboardMediaManager.generateThumbnail] does not decode.
 */
class ClipboardMediaStorageTest {

    private lateinit var appDir: File
    private lateinit var filesDir: File
    private lateinit var resolver: ContentResolver
    private lateinit var manager: ClipboardMediaManager

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        appDir = Files.createTempDirectory("ck-media-store").toFile()
        filesDir = File(appDir, "files").apply { mkdirs() }
        resolver = mockk(relaxed = true)
        every { resolver.query(any(), any(), any(), any(), any()) } returns null
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns filesDir
        every { context.contentResolver } returns resolver
        manager = ClipboardMediaManager(context)
    }

    @After
    fun teardown() {
        unmockkAll()
        appDir.deleteRecursively()
    }

    private val mediaDir get() = File(filesDir, ClipboardMediaManager.MEDIA_DIR)

    /** Every regular file under clipboard_media/, at any depth (temp files included). */
    private fun filesOnDisk(): List<File> =
        if (mediaDir.exists()) mediaDir.walkTopDown().filter { it.isFile }.toList() else emptyList()

    private fun uri(lastSegment: String? = "clip"): Uri = mockk(relaxed = true) {
        every { lastPathSegment } returns lastSegment
    }

    /** A URI whose stream yields [bytes]. */
    private fun source(bytes: ByteArray, lastSegment: String? = "clip"): Uri =
        uri(lastSegment).also { u -> every { resolver.openInputStream(u) } answers { ByteArrayInputStream(bytes) } }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    // ─── saveMedia: what is stored ───────────────────────────────────────

    @Test
    fun aSavedFileHoldsTheExactBytesUnderItsSha256Name() {
        val bytes = ByteArray(20_000) { (it * 31 % 251).toByte() }  // spans several 8 KB reads

        val result = manager.saveMedia(source(bytes), "application/zip")!!

        val hash = sha256(bytes)
        assertThat(result.contentHash).isEqualTo(hash)
        assertThat(result.fileSizeBytes).isEqualTo(bytes.size.toLong())
        assertThat(result.mimeType).isEqualTo("application/zip")
        assertThat(result.mediaPath).matches("clipboard_media/\\d{3}/$hash\\.zip")
        assertThat(manager.getMediaFile(result.mediaPath).readBytes()).isEqualTo(bytes)
        assertThat(filesOnDisk()).hasSize(1)  // the temp copy was moved, not left beside it
    }

    @Test
    fun theProvidersDisplayNameIsKeptAndThePathSegmentIsTheFallback() {
        val named = source("a".toByteArray(), lastSegment = "msf:932")
        val cursor = mockk<Cursor>(relaxed = true) {
            every { moveToFirst() } returns true
            every { getString(0) } returns "holiday.pdf"
        }
        every { resolver.query(named, any(), any(), any(), any()) } returns cursor
        assertThat(manager.saveMedia(named, "application/zip")!!.displayName).isEqualTo("holiday.pdf")

        // No provider row: the URI's last segment, then a generic name.
        assertThat(manager.saveMedia(source("b".toByteArray(), "IMG_1.zip"), "application/zip")!!.displayName)
            .isEqualTo("IMG_1.zip")
        assertThat(manager.saveMedia(source("c".toByteArray(), null), "application/zip")!!.displayName)
            .isEqualTo("media")
    }

    @Test
    fun copyingTheSameContentTwiceStoresOneFile() {
        val bytes = "same payload".toByteArray()

        val first = manager.saveMedia(source(bytes), "text/plain")!!
        val second = manager.saveMedia(source(bytes), "text/plain")!!

        assertThat(second.mediaPath).isEqualTo(first.mediaPath)
        assertThat(filesOnDisk()).hasSize(1)
        assertThat(manager.getMediaFile(first.mediaPath).readBytes()).isEqualTo(bytes)
    }

    @Test
    fun theExtensionComesFromTheMimeTypeWithoutParametersOrSuffixes() {
        val cases = mapOf(
            "image/jpeg" to "jpg",
            "video/quicktime" to "mov",
            "text/plain; charset=utf-8" to "plain",  // not the exact "text/plain": subtype, ';' dropped
            "application/ld+json" to "ld",
            "application/vnd.oasis.opendocument.text" to "vnd.oasi",
            "nonsense" to "bin",
        )
        cases.entries.forEachIndexed { i, (mime, ext) ->
            val result = manager.saveMedia(source(byteArrayOf(i.toByte(), 7)), mime)!!
            assertThat(result.mediaPath).endsWith(".$ext")
            assertThat(manager.getMediaFile(result.mediaPath).isFile).isTrue()
        }
    }

    // ─── saveMedia: what is refused, and leaves nothing ──────────────────

    @Test
    fun aFileOverTheLimitIsRefusedAndLeavesNoFile() {
        val result = manager.saveMedia(source(ByteArray(1025)), "application/zip", maxSizeBytes = 1024)

        assertThat(result).isNull()
        assertThat(filesOnDisk()).isEmpty()
    }

    @Test
    fun aFileExactlyAtTheLimitIsStored() {
        val bytes = ByteArray(1024) { 1 }

        val result = manager.saveMedia(source(bytes), "application/zip", maxSizeBytes = 1024)

        assertThat(result).isNotNull()
        assertThat(result!!.fileSizeBytes).isEqualTo(1024)
    }

    @Test
    fun anEmptyOrUnopenableSourceIsRefusedAndLeavesNoFile() {
        assertThat(manager.saveMedia(source(ByteArray(0)), "application/zip")).isNull()

        val unopenable = uri()
        every { resolver.openInputStream(unopenable) } returns null
        assertThat(manager.saveMedia(unopenable, "application/zip")).isNull()

        val denied = uri()
        every { resolver.openInputStream(denied) } throws SecurityException("Permission Denial")
        assertThat(manager.saveMedia(denied, "application/zip")).isNull()

        assertThat(filesOnDisk()).isEmpty()
    }

    /**
     * A provider that dies part way (the copying app is killed, a cloud file's download fails)
     * throws from read(). The partial temp copy sits at the clipboard_media root, where the orphan
     * sweep never looks (it only walks partition directories), so a leak there is permanent and
     * counted in the Settings storage figure.
     */
    @Test
    fun aReadThatFailsHalfWayLeavesNoPartialFile() {
        val failing = uri()
        every { resolver.openInputStream(failing) } answers {
            object : InputStream() {
                private var served = 0
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (served > 0) throw IOException("provider died")
                    served = len
                    b.fill(9, off, off + len)
                    return len
                }
            }
        }

        assertThat(manager.saveMedia(failing, "application/zip")).isNull()
        assertThat(filesOnDisk()).isEmpty()
    }

    // ─── Storage figures, clear-all and the orphan sweep ─────────────────

    @Test
    fun storageFiguresCountEveryStoredFile() {
        manager.saveMedia(source(ByteArray(300) { 1 }), "application/zip")
        manager.saveMedia(source(ByteArray(700) { 2 }), "application/zip")

        assertThat(manager.getStorageStats()).isEqualTo(2 to 1000L)
        assertThat(manager.getMediaFileCount()).isEqualTo(2)
        assertThat(manager.getTotalMediaSizeBytes()).isEqualTo(1000L)
    }

    @Test
    fun clearAllRemovesEveryFileAndTheNextCopyStillSaves() {
        manager.saveMedia(source(ByteArray(10) { 1 }), "application/zip")
        manager.saveMedia(source(ByteArray(10) { 2 }), "application/zip")

        manager.clearAll()

        assertThat(filesOnDisk()).isEmpty()
        assertThat(manager.getStorageStats()).isEqualTo(0 to 0L)
        val after = manager.saveMedia(source(ByteArray(10) { 3 }), "application/zip")
        assertThat(after).isNotNull()
        assertThat(manager.getMediaFile(after!!.mediaPath).isFile).isTrue()
    }

    @Test
    fun theOrphanSweepKeepsReferencedFilesAndRemovesTheRestWithEmptyPartitions() {
        val kept = manager.saveMedia(source(ByteArray(10) { 1 }), "application/zip")!!
        // An orphan in its own partition directory, which must go with it.
        val orphanDir = File(mediaDir, "1000").apply { mkdirs() }  // never a real partition (hash % 1000)
        val orphan = File(orphanDir, "deadbeef.zip").apply { writeText("x") }
        // An orphan beside the referenced file, in the same partition.
        val sibling = File(manager.getMediaFile(kept.mediaPath).parentFile, "cafe.zip").apply { writeText("y") }

        manager.cleanupOrphans(setOf(kept.mediaPath))

        assertThat(manager.getMediaFile(kept.mediaPath).readBytes()).isEqualTo(ByteArray(10) { 1 })
        assertThat(orphan.exists()).isFalse()
        assertThat(sibling.exists()).isFalse()
        assertThat(orphanDir.exists()).isFalse()
        assertThat(filesOnDisk()).hasSize(1)
    }

    // ─── The system-clipboard form of a row (long-press copy, paste fallback) ─

    /**
     * Neither case may reach the FileProvider. Stubbed so that a regression fails here: the real
     * one, given this relaxed Context, loops forever reading a mocked provider XML (OOM).
     */
    private fun fileProviderMustNotBeReached() {
        mockkStatic(FileProvider::class)
        every { FileProvider.getUriForFile(any(), any(), any()) } throws
            IllegalStateException("a file was shared through the FileProvider")
    }

    @Test
    fun aRowWhoseFileIsGoneHasNoSystemClip() {
        fileProviderMustNotBeReached()
        // Cleared storage, or a restore whose media did not come back: nothing to offer, no crash.
        assertThat(manager.systemClipFor("clipboard_media/001/gone.png", "image/png")).isNull()
    }

    @Test
    fun aCraftedRowPathIsNeverSharedFromOutsideTheMediaDirectory() {
        fileProviderMustNotBeReached()
        File(filesDir.parentFile, "databases").mkdirs()
        File(filesDir.parentFile, "databases/clipboard_history.db").writeText("db")

        val escape = runCatching {
            manager.systemClipFor("clipboard_media/../../databases/clipboard_history.db", "image/png")
        }

        assertThat(escape.exceptionOrNull()).isInstanceOf(SecurityException::class.java)
    }

    // ─── Animation detection (the row's "animated" badge and paste type) ─

    private fun write(name: String, bytes: ByteArray): String =
        File(appDir, name).apply { writeBytes(bytes) }.path

    private fun webp(chunk: String, flags: Int): ByteArray {
        val b = ByteArray(40)
        "RIFF".toByteArray().copyInto(b, 0)
        "WEBP".toByteArray().copyInto(b, 8)
        chunk.toByteArray().copyInto(b, 12)
        b[20] = flags.toByte()
        return b
    }

    @Test
    fun aGifIsAnimatedOnlyWithALoopExtension() {
        val header = "GIF89a".toByteArray() + ByteArray(40)
        val animated = write("a.gif", header + "!ÿNETSCAPE2.0".toByteArray(Charsets.ISO_8859_1))
        val animExts = write("b.gif", header + "ANIMEXTS1.0".toByteArray())
        val still = write("c.gif", header + ByteArray(40))
        val notGif = write("d.gif", "PNG.....NETSCAPE2.0".toByteArray())

        assertThat(manager.isAnimated(animated, "image/gif")).isTrue()
        assertThat(manager.isAnimated(animExts, "image/gif")).isTrue()
        assertThat(manager.isAnimated(still, "image/gif")).isFalse()
        assertThat(manager.isAnimated(notGif, "image/gif")).isFalse()
        // The MIME type decides which header is read: a GIF labelled PNG is not inspected.
        assertThat(manager.isAnimated(animated, "image/png")).isFalse()
    }

    @Test
    fun aWebpIsAnimatedOnlyWithTheVp8xAnimationFlag() {
        assertThat(manager.isAnimated(write("a.webp", webp("VP8X", 0x02)), "image/webp")).isTrue()
        assertThat(manager.isAnimated(write("b.webp", webp("VP8X", 0x10)), "image/webp")).isFalse()
        // A simple lossy WebP has no extended header at all.
        assertThat(manager.isAnimated(write("c.webp", webp("VP8 ", 0x02)), "image/webp")).isFalse()
        // Truncated or missing files are "not animated", never an exception.
        assertThat(manager.isAnimated(write("d.webp", webp("VP8X", 0x02).copyOf(20)), "image/webp")).isFalse()
        assertThat(manager.isAnimated(File(appDir, "missing.webp").path, "image/webp")).isFalse()
        assertThat(manager.isAnimated(File(appDir, "missing.gif").path, "image/gif")).isFalse()
    }

    // ─── Labels shown on media rows ──────────────────────────────────────

    @Test
    fun mimeLabelsAreShortAndReadable() {
        val cases = mapOf(
            "image/jpeg" to "JPEG",
            "image/webp" to "WebP",
            "image/svg+xml" to "SVG",
            "image/heic" to "HEIC",
            "video/quicktime" to "MOV",
            "video/x-matroska" to "MKV",
            "video/webm" to "WebM",
            "application/pdf" to "PDF",
            "application/vnd.android.package-archive" to "VND.ANDR",
        )
        cases.forEach { (mime, label) ->
            assertThat(ClipboardMediaManager.mimeTypeLabel(mime)).isEqualTo(label)
        }
    }

    // ─── v2.0 audit M-38 ─────────────────────────────────────────────────

    @Test
    fun saveMediaUnderPersianLocaleProducesAsciiPartitionDigits() {
        val before = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale("fa", "IR"))
        try {
            val result = manager.saveMedia(source("payload".toByteArray()), "application/zip")!!
            assertThat(result.mediaPath).matches("clipboard_media/[0-9]{3}/[0-9a-f]{64}\\.zip")
            assertThat(manager.getMediaFile(result.mediaPath).isFile).isTrue()
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun saveMediaSanitizesHostileMimeSubtype() {
        val cases = listOf("image/../../evil;x=1", "image/...", "image/a b/c", "image/", "image/X-Foo_Bar", "application/\u0000\u202E")
        for ((i, mime) in cases.withIndex()) {
            val result = manager.saveMedia(source(byteArrayOf(i.toByte(), 9)), mime)
            assertWithMessage("$mime is stored").that(result).isNotNull()
            assertWithMessage("path for $mime").that(result!!.mediaPath)
                .matches("clipboard_media/[0-9]{3}/[0-9a-f]{64}\\.[a-z0-9]+")
            assertThat(manager.getMediaFile(result.mediaPath).isFile).isTrue()
        }
        assertThat(filesOnDisk()).hasSize(cases.size)
    }

    @Test
    fun saveMediaReturnsNullWhenMoveFails() {
        val bytes = "cannot be moved".toByteArray()
        // A plain file where the partition directory belongs: neither a rename nor a copy works.
        val partition = (sha256(bytes).hashCode().toLong().and(0xFFFFFFFFL) % 1000).toInt()
        val blocker = File(mediaDir.apply { mkdirs() }, String.format(java.util.Locale.ROOT, "%03d", partition))
            .apply { writeText("in the way") }

        assertWithMessage("a row for a file that is not there").that(manager.saveMedia(source(bytes), "application/zip")).isNull()
        assertWithMessage("no temp copy left").that(filesOnDisk()).containsExactly(blocker)
    }

    /** A process killed while copying leaves its temp file at the root, which no row references. */
    @Test
    fun cleanupOrphansRemovesLeakedRootTempFiles() {
        mediaDir.mkdirs()
        val leaked = File(mediaDir, "clip_12345.png").apply {
            writeText("partial")
            setLastModified(System.currentTimeMillis() - 24 * 3_600_000L)
        }
        // The sweep runs while captures do: a copy still being written stays.
        val running = File(mediaDir, "clip_67890.png").apply { writeText("being written") }

        manager.cleanupOrphans(emptySet())

        assertWithMessage("the old partial copy").that(leaked.exists()).isFalse()
        assertWithMessage("the copy in progress").that(running.exists()).isTrue()
    }
}
