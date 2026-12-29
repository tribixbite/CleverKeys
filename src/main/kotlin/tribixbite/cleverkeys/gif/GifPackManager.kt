package tribixbite.cleverkeys.gif

import tribixbite.cleverkeys.IoFailureReason
import tribixbite.cleverkeys.PackImportFailure
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream

/**
 * Manages GIF pack import, removal, and lifecycle.
 *
 * No internet permission required — packs are distributed as ZIP files via
 * GitHub Releases. Users download in their browser, then import via file picker
 * or Android share intent.
 *
 * Pack ZIP format:
 *   manifest.json     — {pack_id, name, version, gif_count, description}
 *   pack.db           — Mini SQLite with this pack's gifs/categories/FTS rows
 *   thumbs/{part}/    — Thumbnails partitioned by id÷1000, named `{id:06d}.webp`.
 *                       REQUIRED whenever the pack carries GIFs: the grid renders
 *                       thumbnails, so a pack without them installs to blank tiles
 *                       (#149). Enforced at import — see [ERROR_MISSING_THUMBNAILS].
 *
 * Follows the same pattern as LanguagePackManager for consistency.
 */
class GifPackManager private constructor(private val context: Context) {

    private val database: GifDatabase by lazy { GifDatabase.getInstance(context) }
    private val assetManager: GifAssetManager by lazy { GifAssetManager.getInstance(context) }

    /**
     * Import a GIF pack from a ZIP file URI (from file picker or share intent).
     *
     * @param uri Content URI to the ZIP file
     * @param replaceExisting If true, the installed pack with the same ID is replaced; it stays
     *   installed, untouched, when the replacement fails
     * @param expectedPackId the pack the user agreed to, when they were asked about one: a file
     *   holding another is refused
     * @param askPreviewOnly return [GifPackImportResult.PreviewOnly], with nothing imported, for a
     *   new pack whose GIFs cannot be sent (still thumbnails and no links, #149)
     * @return Import result with details
     */
    suspend fun importPackFromUri(
        uri: Uri,
        replaceExisting: Boolean = false,
        expectedPackId: String? = null,
        askPreviewOnly: Boolean = false,
    ): GifPackImportResult {
        Log.d(TAG, "Importing GIF pack from: $uri")
        return importPack(replaceExisting, expectedPackId, askPreviewOnly) { context.contentResolver.openInputStream(uri) }
    }

    /** [importPackFromUri] for the ZIP [open] returns (called once, off the main thread). */
    suspend fun importPack(
        replaceExisting: Boolean,
        expectedPackId: String?,
        askPreviewOnly: Boolean = false,
        open: () -> InputStream?,
    ): GifPackImportResult = withContext(Dispatchers.IO) {
        removeInterruptedImports()
        val tempDir = File(context.cacheDir, "$TEMP_DIR_PREFIX${System.currentTimeMillis()}")
        tempDir.mkdirs()
        val files = ImportFileJournal(File(tempDir, "replaced"))
        var installed = false

        try {
            // Step 1: Extract ZIP to temp directory
            val inputStream = open()
                ?: return@withContext GifPackImportResult.Error(
                    PackImportFailure.Io(IoFailureReason.FILE_NOT_FOUND, "Cannot open file")
                )

            extractZip(inputStream, tempDir)

            // Step 2: Validate manifest.json
            val manifestFile = File(tempDir, MANIFEST_FILE)
            if (!manifestFile.exists()) {
                return@withContext GifPackImportResult.Error(PackImportFailure.MissingMember(MANIFEST_FILE))
            }

            val manifest = manifestFile.takeIf { it.length() <= MAX_MANIFEST_BYTES }?.let { parseManifest(it.readText()) }
                ?: return@withContext GifPackImportResult.Error(PackImportFailure.InvalidMember(MANIFEST_FILE))

            if (expectedPackId != null && manifest.packId != expectedPackId) {
                return@withContext GifPackImportResult.Error(
                    PackImportFailure.NotTheConfirmedPack(manifest.packId, expectedPackId)
                )
            }

            // Step 3: Validate pack.db
            val packDbFile = File(tempDir, PACK_DB_FILE)
            if (!packDbFile.exists() || packDbFile.length() == 0L) {
                return@withContext GifPackImportResult.Error(
                    if (packDbFile.exists()) PackImportFailure.InvalidMember(PACK_DB_FILE)
                    else PackImportFailure.MissingMember(PACK_DB_FILE)
                )
            }
            // A pack.db that is not SQLite at all is refused here, before any file is copied or
            // the database attaches it (2026-12-09: attaching one made Android delete the whole
            // GIF database; GifDatabase's PackAttachCorruptionPolicy is the second guard).
            if (!isSqliteFile(packDbFile)) {
                return@withContext GifPackImportResult.Error(PackImportFailure.InvalidMember(PACK_DB_FILE))
            }

            // Step 3b: Validate thumbs/ (ARC-038 / #149).
            // The grid renders THUMBNAILS; a pack whose DB rows have no thumbnail file behind
            // them installs "successfully" and then shows a wall of blank tiles, with no way for
            // the user to tell that the pack — not the app — is the problem. Checked HERE, before
            // the duplicate check and before Step 5's replace-removal, so a rejected import never
            // writes a DB row and never destroys an already-installed pack.
            val thumbsDir = File(tempDir, THUMBS_DIR)
            if (manifest.gifCount > 0 && !hasImportableThumbnails(thumbsDir)) {
                Log.w(TAG, "Pack '${manifest.packId}' declares ${manifest.gifCount} GIFs but carries no thumbnails")
                return@withContext GifPackImportResult.Error(
                    PackImportFailure.GifNoThumbnails(ERROR_MISSING_THUMBNAILS)
                )
            }

            // Step 4: Check for duplicate
            if (database.isPackInstalled(manifest.packId) && !replaceExisting) {
                return@withContext GifPackImportResult.AlreadyInstalled(
                    manifest.packId, manifest.name
                )
            }

            // Step 5: Detect if pack includes full animated GIFs
            val fullDir = File(tempDir, FULL_DIR)
            val hasFullGifs = fullDir.exists() && fullDir.walkTopDown().any {
                it.isFile && it.extension == "webp"
            }

            if (askPreviewOnly && !hasFullGifs && !replaceExisting && !database.packHasLinks(packDbFile)) {
                return@withContext GifPackImportResult.PreviewOnly(manifest.packId, manifest.name)
            }

            // Step 6: Copy the files to app storage BEFORE any database change (2026-12-09).
            // A replacement used to remove the installed pack first and import after, so any
            // later failure (unreadable pack.db, the Step 8 rollback) left neither pack. Every
            // file goes through the journal, so whatever ends this import before the commit
            // puts the installed packs' files back as they were (the finally block below).
            // Files of GIFs another pack holds are only added where missing: the numbers are the
            // pack author's, and overwriting changed what the other pack shows and sends (audit
            // 2026-12-27, 3.4).
            val heldByOthers = database.gifIdsHeldByOtherPacks(manifest.packId)
            val extractedSize = calculateExtractedSize(tempDir)
            val thumbResult = if (thumbsDir.exists()) {
                assetManager.importThumbnails(thumbsDir, files, heldByOthers)
            } else {
                ThumbnailImportResult(0, 0)
            }
            val thumbCount = thumbResult.imported

            // Audit E-11: a PARTIAL copy (disk full mid-pack) would install a pack whose tiles
            // are k% blank: any failed copy refuses the import before the database is touched.
            if (thumbResult.failed > 0) {
                Log.w(TAG, "Pack '${manifest.packId}': ${thumbResult.failed} thumbnail copies failed — not imported")
                return@withContext GifPackImportResult.Error(PackImportFailure.GifPartialThumbnails(ERROR_PARTIAL_THUMBNAILS))
            }
            val fullCount = if (hasFullGifs) assetManager.importFullGifs(fullDir, files, heldByOthers) else 0

            // Step 7: Import database entries, replacing the installed pack in the SAME
            // transaction ([GifDatabase.swapInPack]), so a failure rolls both back.
            //
            // Step 8 (ARC-038 safety net), the transaction's gate: Step 3b can only act on what
            // the manifest DECLARES, and `gif_count` is optional (`optInt(…, 0)`) — a hand-built
            // or truncated manifest that omits it reads as an empty pack and slips through. Here
            // the real number of rows is known, so rows without a single thumbnail are refused
            // and the transaction rolls back rather than leave rows the grid cannot render.
            val swap = database.swapInPack(
                packDbFile = packDbFile,
                packId = manifest.packId,
                packName = manifest.name,
                gifCount = manifest.gifCount,
                sizeBytes = extractedSize,
                hasFullGifs = hasFullGifs,
                replaceExisting = replaceExisting,
            ) { imported -> !(imported > 0 && thumbCount == 0) }
            installed = swap.committed
            if (!swap.committed) {
                Log.w(TAG, "Pack '${manifest.packId}' has ${swap.imported} rows and no thumbnails — rolled back")
                return@withContext GifPackImportResult.Error(PackImportFailure.GifNoThumbnails(ERROR_MISSING_THUMBNAILS))
            }
            val imported = swap.imported

            // Step 8b: the replaced pack's files that no installed pack holds any more.
            if (swap.orphanedThumbIds.isNotEmpty()) assetManager.removeThumbnails(swap.orphanedThumbIds)
            if (swap.orphanedFullIds.isNotEmpty()) assetManager.removeFullGifs(swap.orphanedFullIds)

            Log.i(TAG, "Pack '${manifest.packId}' imported: $imported DB, $thumbCount thumbs, $fullCount full GIFs")

            GifPackImportResult.Success(
                packId = manifest.packId,
                name = manifest.name,
                gifCount = imported,
                packGifs = maxOf(imported, manifest.gifCount),
            )
        } catch (e: Exception) {
            Log.e(TAG, "Pack import failed", e)
            GifPackImportResult.Error(PackImportFailure.fromException(e))
        } finally {
            if (!installed) files.rollback()
            GifThumbnailLoader.filesChanged() // after the last write, the rollback's included
            tempDir.deleteRecursively()
        }
    }

    /**
     * Delete what imports that never finished (the process was killed) left in the cache: an
     * extracted pack each, up to [MAX_PACK_BYTES]. A recent one may be another import's.
     */
    private fun removeInterruptedImports() {
        val before = System.currentTimeMillis() - INTERRUPTED_IMPORT_AGE_MS
        context.cacheDir.listFiles { f -> f.name.startsWith(TEMP_DIR_PREFIX) && f.lastModified() < before }
            ?.forEach { it.deleteRecursively() }
    }

    /**
     * Open the browser to the GitHub Releases page for downloading packs.
     * No INTERNET permission needed — delegates to the system browser.
     */
    fun openDownloadsPage(context: Context) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_RELEASES_URL))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot open browser: ${e.message}")
        }
    }

    /**
     * Remove a specific pack — deletes DB entries and orphaned files.
     * Multi-pack safe: only deletes files for gifs not claimed by other packs.
     */
    suspend fun removePack(packId: String) = withContext(Dispatchers.IO) {
        val result = database.removePack(packId)
        assetManager.removeThumbnails(result.orphanedThumbIds)
        if (result.orphanedFullIds.isNotEmpty()) {
            assetManager.removeFullGifs(result.orphanedFullIds)
        }
        GifThumbnailLoader.filesChanged()
        Log.i(TAG, "Removed pack '$packId': ${result.orphanedThumbIds.size} thumbs, " +
            "${result.orphanedFullIds.size} full GIFs cleaned")
    }

    /**
     * Remove ALL GIF data — database, thumbnails, everything.
     * Resets gif_enabled to false in Config.
     */
    suspend fun removeAll() = withContext(Dispatchers.IO) {
        // Delete all GIF files first
        assetManager.clearAll()
        GifThumbnailLoader.filesChanged()

        // Delete the database
        database.removeAllData()

        // Release singletons
        GifDatabase.release()
        GifAssetManager.release()

        // Disable GIF panel in config
        try {
            tribixbite.cleverkeys.Config.globalConfig().set_gif_enabled(false)
        } catch (e: Exception) {
            Log.w(TAG, "Could not reset gif_enabled: ${e.message}")
        }

        Log.i(TAG, "All GIF data removed")
    }

    /**
     * Get list of installed packs.
     */
    fun getInstalledPacks(): List<InstalledPackInfo> {
        return try {
            database.getInstalledPacks()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot read installed packs: ${e.message}")
            emptyList()
        }
    }

    /**
     * Get total storage used by GIF data (database + files).
     */
    fun getTotalStorageUsed(): Long {
        val dbSize = context.getDatabasePath(GifDatabase.DATABASE_NAME).let {
            if (it.exists()) it.length() else 0L
        }
        val fileSize = assetManager.getTotalStorageUsed()
        return dbSize + fileSize
    }

    // ==================== INTERNAL ====================

    /**
     * Parse manifest.json into GifPackManifest.
     */
    private fun parseManifest(json: String): GifPackManifest? {
        return try {
            val obj = JSONObject(json)
            GifPackManifest(
                packId = obj.getString("pack_id"),
                name = obj.getString("name"),
                version = obj.optInt("version", 1),
                gifCount = obj.optInt("gif_count", 0),
                description = obj.optString("description", "")
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse manifest", e)
            null
        }
    }

    /**
     * Calculate total size of extracted files in a directory.
     */
    private fun calculateExtractedSize(dir: File): Long {
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    companion object {
        /**
         * Extraction caps for a user-supplied archive. They must clear every pack the project
         * publishes: the largest, `thumbs-all-130k.zip`, holds 130,012 entries and expands to
         * 171 MB. The entry cap was 20,000 until 2026-12-28, so 2.0.0 refused ten published
         * packs (GH #152).
         */
        internal const val MAX_PACK_BYTES = 512L * 1024 * 1024
        internal const val MAX_PACK_ENTRIES = 200_000

        /** Largest manifest.json read into memory; a published pack's is a few hundred bytes. */
        internal const val MAX_MANIFEST_BYTES = 64L * 1024

        private const val TEMP_DIR_PREFIX = "gif_pack_import_"
        private const val INTERRUPTED_IMPORT_AGE_MS = 60 * 60 * 1000L

        /**
         * Extract a pack ZIP into [destDir]. A user-supplied archive (review 2026-11-14): every
         * entry must land STRICTLY inside [destDir] — the old prefix check had no trailing
         * separator, so `../<destDir name>X/…` passed — and the archive may expand to at most
         * [maxTotalBytes] in at most [maxEntries] entries; past either cap the import fails as
         * TOO_LARGE instead of filling the cache. What is not written (a folder entry's content, an
         * entry outside [destDir]) counts too: it is inflated all the same. Two entries for one file are refused as well:
         * the later would replace the earlier.
         */
        internal fun extractZip(
            inputStream: java.io.InputStream,
            destDir: File,
            maxTotalBytes: Long = MAX_PACK_BYTES,
            maxEntries: Int = MAX_PACK_ENTRIES,
        ) {
            val base = destDir.canonicalPath + File.separator
            var total = 0L
            var entries = 0
            val files = HashSet<String>()
            val buffer = ByteArray(64 * 1024)
            /** Inflate the current entry into [out], or to nowhere, counting every byte. */
            fun inflate(zis: ZipInputStream, out: OutputStream?) {
                while (true) {
                    val n = zis.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > maxTotalBytes) throw tooLarge("expands past $maxTotalBytes bytes")
                    out?.write(buffer, 0, n)
                }
            }
            ZipInputStream(inputStream).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (++entries > maxEntries) throw tooLarge("more than $maxEntries entries")
                    val destFile = File(destDir, entry.name)
                    if (!destFile.canonicalPath.startsWith(base)) {
                        Log.w(TAG, "Skipping path traversal attempt: ${entry.name}")
                        inflate(zis, null)
                    } else if (entry.isDirectory) {
                        destFile.mkdirs()
                        inflate(zis, null)
                    } else {
                        if (!files.add(destFile.canonicalPath)) {
                            throw tribixbite.cleverkeys.ClassifiedIoException(
                                tribixbite.cleverkeys.IoFailureReason.INVALID_FORMAT, "GIF pack archive has two entries for one file"
                            )
                        }
                        destFile.parentFile?.mkdirs()
                        FileOutputStream(destFile).use { inflate(zis, it) }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }

        /** The 16-byte header every SQLite 3 database file starts with. */
        private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        /** Whether [file] starts with the SQLite 3 header (a cheap check, not an integrity check). */
        internal fun isSqliteFile(file: File): Boolean = try {
            val head = ByteArray(SQLITE_HEADER.size)
            val n = file.inputStream().use { input ->
                var read = 0
                while (read < head.size) {
                    val r = input.read(head, read, head.size - read)
                    if (r < 0) break
                    read += r
                }
                read
            }
            n == head.size && head.contentEquals(SQLITE_HEADER)
        } catch (e: java.io.IOException) {
            false
        }

        private fun tooLarge(what: String) = tribixbite.cleverkeys.ClassifiedIoException(
            tribixbite.cleverkeys.IoFailureReason.TOO_LARGE, "GIF pack archive $what"
        )

        private const val TAG = "GifPackManager"
        private const val MANIFEST_FILE = "manifest.json"
        private const val PACK_DB_FILE = "pack.db"
        private const val THUMBS_DIR = "thumbs"
        private const val FULL_DIR = "full"

        /**
         * ARC-038 / #149: rejection message for a pack that declares GIFs but ships no
         * importable thumbnails. Named so the wording is pinned by test rather than
         * duplicated at the two rejection sites.
         */
        /**
         * ARC-038: does [thumbsDir] hold at least one thumbnail
         * [GifAssetManager.importThumbnails] would actually copy?
         *
         * The predicate mirrors that importer EXACTLY — a `.webp` file whose base name parses
         * as a numeric id (`thumbs/{partition}/{id:06d}.webp`, per
         * `tools/gif_pipeline/make_pack.py`). An approximation would be worse than nothing
         * here: "the directory exists" and "the directory is non-empty" both pass for a pack
         * whose thumbnails are named in some other scheme, which imports zero and lands the
         * user right back at the blank tiles this is meant to prevent.
         *
         * `walkTopDown().any {}` short-circuits on the first hit, so this does not enumerate a
         * multi-thousand-file pack. In the companion (and `internal`) so the rule is testable
         * against real directory layouts without constructing a manager.
         */
        @androidx.annotation.VisibleForTesting
        internal fun hasImportableThumbnails(thumbsDir: File): Boolean =
            thumbsDir.isDirectory && thumbsDir.walkTopDown().any {
                it.isFile && it.extension == "webp" && it.nameWithoutExtension.toLongOrNull() != null
            }

        const val ERROR_MISSING_THUMBNAILS =
            "Legacy pack format — this pack has no thumbnails, so its GIFs cannot be shown. " +
                "Download a current pack."

        /**
         * Audit E-11: rejection message when thumbnail copies FAILED partway (disk full).
         * The import is rolled back so the grid never shows a partially-blank pack.
         */
        const val ERROR_PARTIAL_THUMBNAILS =
            "Import failed partway through copying thumbnails (storage full?). " +
                "The pack was not installed — free up space and try again."

        /**
         * Page the "download packs" links open. Up to 2.0.0 the app opened the `CleverKeys-GIF`
         * release of the main repo, so that page has to stay as a pointer to this one.
         */
        const val GITHUB_RELEASES_URL =
            "https://github.com/tribixbite/CleverKeys-Aux/releases/tag/gif-packs"

        // Process-lifetime singleton holding only the applicationContext (see getInstance),
        // so it never leaks an Activity/Service. release() clears it when GIF is disabled.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: GifPackManager? = null

        fun getInstance(context: Context): GifPackManager {
            return instance ?: synchronized(this) {
                instance ?: GifPackManager(context.applicationContext).also { instance = it }
            }
        }

        fun release() {
            synchronized(this) {
                instance = null
            }
        }

        /** Format bytes as human-readable string. */
        fun formatBytes(bytes: Long): String = when {
            bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1_000_000_000.0)
            bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
            bytes >= 1_000 -> "%.0f KB".format(bytes / 1_000.0)
            else -> "$bytes B"
        }
    }
}

/** GIF pack manifest data (from manifest.json inside ZIP). */
data class GifPackManifest(
    val packId: String,
    val name: String,
    val version: Int = 1,
    val gifCount: Int = 0,
    val description: String = ""
)

/** Result of a pack import operation. */
sealed class GifPackImportResult {
    /**
     * [gifCount] GIFs were new; [packGifs] is what the pack holds, more when installed packs
     * already had some of them.
     */
    data class Success(
        val packId: String,
        val name: String,
        val gifCount: Int,
        val packGifs: Int = gifCount,
    ) : GifPackImportResult()
    data class AlreadyInstalled(val packId: String, val name: String) : GifPackImportResult()
    /** Nothing was imported: no GIF of this pack can be sent, so the user is asked first. */
    data class PreviewOnly(val packId: String, val name: String) : GifPackImportResult()
    /** A refused import; [failure] renders the localized reason, [message] is the English log text. */
    data class Error(val failure: PackImportFailure) : GifPackImportResult() {
        val message: String get() = failure.logMessage
    }
}
