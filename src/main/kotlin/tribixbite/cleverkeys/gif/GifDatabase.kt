package tribixbite.cleverkeys.gif

import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.DefaultDatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * SQLite database handler for offline GIF storage with FTS4 full-text search.
 *
 * Uses FTS4 (not FTS5) for universal Android compatibility — FTS5 is not
 * available in android.database.sqlite on all devices/OEM builds.
 *
 * V4 Schema (incremental pack import):
 * - categories: Emotion category definitions (shared across packs)
 * - gifs: GIF metadata with search_text column (for content-synced FTS4)
 * - gif_category_map: WITHOUT ROWID, clustered by (category_id, gif_id)
 * - gifs_fts: Content-synced FTS4 (content="gifs") — supports per-row delete
 * - gif_usage: Usage tracking for "recently used" (created on-device)
 * - installed_packs: Tracks which packs are imported (pack_id TEXT, not integer)
 *
 * Pack import: ATTACH mini pack.db, INSERT INTO main tables in single transaction.
 * Pack removal: DELETE from gifs/category_map, then rebuild FTS4 index.
 * Asset filenames derived at runtime: String.format("%06d.webp", gif_id)
 */
class GifDatabase private constructor(private val appContext: Context) {

    private val dbHelper: GifDatabaseHelper = GifDatabaseHelper(appContext)

    /**
     * Search GIFs using FTS4 full-text search with compound word fallback.
     * Content-synced FTS4 — joins via docid matching gif_id.
     *
     * If the initial FTS query returns no results and the query is a single word
     * longer than 4 chars, tries splitting it into two subwords and re-searching.
     * This handles compound words like "eyeroll" matching "eye roll" in the index.
     */
    suspend fun searchGifs(query: String, limit: Int = 100, offset: Int = 0): List<Gif> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()

        val db = dbHelper.readableDatabase
        val sanitizedQuery = sanitizeFtsQuery(query)
        var results = executeFtsSearch(db, sanitizedQuery, limit, offset, typedWords(query))

        // Compound word fallback: if single word > 4 chars with no FTS results,
        // try splitting into two subwords. Handles "eyeroll" → "eye* roll*".
        //
        // Audit E-3: the fallback must run at EVERY offset with the SAME split-selection
        // rule countSearchResults uses (first split whose COUNT > 0), or pagination lies:
        // the count advertises N pages while pages past the first re-run only the raw
        // query (empty) and render blank. Count-based selection is offset-independent, so
        // page k fetches the same effective query the pagination math was computed from.
        if (results.isEmpty()) {
            val word = query.trim().lowercase().replace(Regex("[^a-z0-9]"), "")
            if (word.length > 4 && !query.trim().contains(" ")) {
                for (i in 3..(word.length - 3)) {
                    val splitQuery = "${word.substring(0, i)}* ${word.substring(i)}*"
                    if (countFtsResults(db, splitQuery) > 0) {
                        results = executeFtsSearch(db, splitQuery, limit, offset)
                        break
                    }
                }
            }
        }

        // Do NOT hydrate Gif.categories here. It cost one gif_category_map
        // lookup per result row — with no usable gif_id index that was a full
        // map-table scan × 100 per keystroke, the O(results × pack size) term
        // behind issue #152 (130k pack "unusably slow"). No production code
        // reads categories on list results; getGifById() hydrates the one row
        // that actually needs it.
        results
    }

    /**
     * Count total search results for pagination.
     */
    suspend fun countSearchResults(query: String): Int = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext 0
        val db = dbHelper.readableDatabase
        val sanitizedQuery = sanitizeFtsQuery(query)
        var count = countFtsResults(db, sanitizedQuery)

        // Compound word fallback for count too
        if (count == 0) {
            val word = query.trim().lowercase().replace(Regex("[^a-z0-9]"), "")
            if (word.length > 4 && !query.trim().contains(" ")) {
                for (i in 3..(word.length - 3)) {
                    val splitQuery = "${word.substring(0, i)}* ${word.substring(i)}*"
                    count = countFtsResults(db, splitQuery)
                    if (count > 0) break
                }
            }
        }
        count
    }

    /**
     * Execute a single FTS4 MATCH query and return raw Gif results.
     *
     * Order: GIFs that can be sent (an animation or a `gid:` link; a thumbnail pack has neither)
     * before preview-only ones, then those holding more of [words] whole ("cat" before
     * "category"), then the most used, then by id so pages never overlap. [words] are all the typed
     * ones, the common words the MATCH leaves out included: "oh no" puts "oh no" before "oh yeah".
     */
    private fun executeFtsSearch(
        db: SQLiteDatabase,
        ftsQuery: String,
        limit: Int,
        offset: Int = 0,
        words: List<String> = ftsQuery.split(" ").map { it.removeSuffix("*") }.filter { it.isNotEmpty() }
    ): List<Gif> {
        val results = mutableListOf<Gif>()
        if (ftsQuery.isEmpty() || words.isEmpty()) return results
        // Bound, not spliced: typedWords leaves a-z0-9 only, so no LIKE wildcard either.
        val wholeWords = words.joinToString(" + ") { "((' ' || g.search_text || ' ') LIKE ?)" }
        try {
            val cursor = db.rawQuery(
                """
                SELECT g.gif_id, g.width, g.height, g.duration_ms, g.file_size,
                       g.pack_id, g.search_text
                FROM gifs_fts fts
                JOIN gifs g ON g.gif_id = fts.docid
                LEFT JOIN gif_usage u ON u.gif_id = g.gif_id
                WHERE fts.search_text MATCH ?
                ORDER BY (g.search_text LIKE '%${Gif.GIPHY_ID_MARKER}%' OR EXISTS (
                             SELECT 1 FROM gif_pack_membership m
                             WHERE m.gif_id = g.gif_id AND m.has_full_gif = 1)) DESC,
                         ($wholeWords) DESC,
                         COALESCE(u.use_count, 0) DESC,
                         g.gif_id
                LIMIT ? OFFSET ?
                """.trimIndent(),
                arrayOf(ftsQuery, *words.map { "% $it %" }.toTypedArray(), limit.toString(), offset.toString())
            )
            cursor.use {
                while (it.moveToNext()) {
                    results.add(cursorToGif(it))
                }
            }
        } catch (e: Exception) {
            // The query is the user's typed GIF search: its length only (pre-tag audit 2026-11-28).
            Log.w(TAG, "FTS search failed (query len=${ftsQuery.length}): ${e.message}")
        }
        return results
    }

    /**
     * Count FTS results without loading full rows.
     */
    private fun countFtsResults(db: SQLiteDatabase, ftsQuery: String): Int {
        return try {
            val cursor = db.rawQuery(
                "SELECT COUNT(*) FROM gifs_fts WHERE search_text MATCH ?",
                arrayOf(ftsQuery)
            )
            cursor.use { if (it.moveToFirst()) it.getInt(0) else 0 }
        } catch (e: Exception) {
            Log.w(TAG, "FTS count failed (query len=${ftsQuery.length}): ${e.message}")
            0
        }
    }

    /**
     * Get all available GIFs in a specific category.
     */
    suspend fun getGifsByCategory(category: GifCategory, limit: Int = 200, offset: Int = 0): List<Gif> =
        withContext(Dispatchers.IO) {
            if (category == GifCategory.RECENTLY_USED) {
                // Audit E-4: thread the offset through — dropping it made Recent's page 2
                // repeat page 1 whenever usage rows exceeded a page.
                return@withContext getRecentlyUsedGifs(limit, offset)
            }
            if (category == GifCategory.ALL) {
                return@withContext getAllGifs(limit, offset)
            }

            val results = mutableListOf<Gif>()
            val db = dbHelper.readableDatabase

            val cursor = db.rawQuery(
                """
                SELECT g.gif_id, g.width, g.height, g.duration_ms, g.file_size,
                       g.pack_id, g.search_text
                FROM gifs g
                JOIN gif_category_map gcm ON g.gif_id = gcm.gif_id
                WHERE gcm.category_id = ?
                ORDER BY g.gif_id
                LIMIT ? OFFSET ?
                """.trimIndent(),
                arrayOf(category.id.toString(), limit.toString(), offset.toString())
            )

            cursor.use {
                while (it.moveToNext()) {
                    results.add(cursorToGif(it).copy(categories = listOf(category)))
                }
            }

            results
        }

    /**
     * Get recently used GIFs sorted by last use time.
     */
    suspend fun getRecentlyUsedGifs(limit: Int = 50, offset: Int = 0): List<Gif> = withContext(Dispatchers.IO) {
        val results = mutableListOf<Gif>()
        val db = dbHelper.readableDatabase

        val cursor = db.rawQuery(
            """
            SELECT g.gif_id, g.width, g.height, g.duration_ms, g.file_size,
                   g.pack_id, g.search_text
            FROM gifs g
            JOIN gif_usage u ON g.gif_id = u.gif_id
            WHERE u.use_count > 0
            ORDER BY u.last_used DESC, g.gif_id
            LIMIT ? OFFSET ?
            """.trimIndent(),
            arrayOf(limit.toString(), offset.toString())
        )

        cursor.use {
            while (it.moveToNext()) {
                // No category hydration — see searchGifs (issue #152)
                results.add(cursorToGif(it))
            }
        }

        results
    }

    /**
     * Record that a GIF was used (for recently used tracking).
     *
     * Audit E-1: written as a portable two-statement upsert. `INSERT ... ON CONFLICT DO
     * UPDATE` needs SQLite >= 3.24, which Android only ships from API 29 — on API 24-28
     * (SQLite 3.9.2-3.22) the old single-statement form was a parse-time SQLiteException
     * on EVERY GIF tap, escaping an unhandled `scope.launch` and killing the IME process.
     * Never reintroduce upsert syntax here (pinned by [GifSqlCompatDriftTest]).
     *
     * Defensive try/catch: this bookkeeping runs fire-and-forget from the tap handler; a
     * storage-layer failure must degrade to "recently used not recorded", never crash.
     */
    suspend fun recordGifUsage(gifId: Long) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        try {
            val db = dbHelper.writableDatabase
            db.beginTransaction()
            try {
                // UPDATE first; if the row doesn't exist yet, the OR IGNORE insert seeds it.
                db.execSQL(
                    "UPDATE gif_usage SET use_count = use_count + 1, last_used = ? WHERE gif_id = ?",
                    arrayOf(now, gifId)
                )
                db.execSQL(
                    "INSERT OR IGNORE INTO gif_usage (gif_id, use_count, last_used) VALUES (?, 1, ?)",
                    arrayOf(gifId, now)
                )
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (e: Exception) {
            Log.w(TAG, "recordGifUsage failed for $gifId: ${e.message}")
        }
    }

    /**
     * [recordGifUsage] that outlives the caller: the tap that uses a GIF also closes the pane, and
     * with it the grid's own coroutines, before the write had started.
     */
    fun recordGifUsageAsync(gifId: Long): Job = usageScope.launch { recordGifUsage(gifId) }

    /**
     * Get a single GIF by ID.
     */
    suspend fun getGifById(gifId: Long): Gif? = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        val cursor = db.rawQuery(
            """
            SELECT g.gif_id, g.width, g.height, g.duration_ms, g.file_size,
                   g.pack_id, g.search_text
            FROM gifs g WHERE g.gif_id = ?
            """.trimIndent(),
            arrayOf(gifId.toString())
        )

        cursor.use {
            if (it.moveToFirst()) {
                cursorToGif(it).copy(categories = getCategoriesForGif(gifId))
            } else {
                null
            }
        }
    }

    /**
     * Get all GIFs regardless of category (for initial overview display).
     */
    suspend fun getAllGifs(limit: Int = 200, offset: Int = 0): List<Gif> = withContext(Dispatchers.IO) {
        val results = mutableListOf<Gif>()
        val db = dbHelper.readableDatabase

        val cursor = db.rawQuery(
            """
            SELECT g.gif_id, g.width, g.height, g.duration_ms, g.file_size,
                   g.pack_id, g.search_text
            FROM gifs g
            ORDER BY g.gif_id
            LIMIT ? OFFSET ?
            """.trimIndent(),
            arrayOf(limit.toString(), offset.toString())
        )

        cursor.use {
            while (it.moveToNext()) {
                results.add(cursorToGif(it))
            }
        }

        results
    }

    /**
     * Get total count of GIFs in the database.
     */
    fun getTotalGifCount(): Int {
        val db = dbHelper.readableDatabase
        val cursor = db.rawQuery("SELECT COUNT(*) FROM gifs", null)
        return cursor.use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    /**
     * Get count of GIFs in a category. Suspend + IO: previously this ran a
     * blocking query on the caller's (main) thread at every panel open and
     * category tap.
     */
    suspend fun getCategoryCount(category: GifCategory): Int = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        when (category) {
            GifCategory.RECENTLY_USED -> {
                val cursor = db.rawQuery("SELECT COUNT(*) FROM gif_usage WHERE use_count > 0", null)
                cursor.use { if (it.moveToFirst()) it.getInt(0) else 0 }
            }
            // ALL.id = -1 matches no gif_category_map rows — without this branch
            // the "All" view reported 0 items and pagination never advanced past
            // page one (found during #152 triage).
            GifCategory.ALL -> getTotalGifCount()
            else -> {
                // COUNT over the map's (category_id, gif_id) PK alone — the old
                // JOIN gifs added a per-row PK probe for nothing (FK integrity is
                // guaranteed by import).
                val cursor = db.rawQuery(
                    "SELECT COUNT(*) FROM gif_category_map WHERE category_id = ?",
                    arrayOf(category.id.toString())
                )
                cursor.use { if (it.moveToFirst()) it.getInt(0) else 0 }
            }
        }
    }

    // ==================== PACK IMPORT ====================

    /**
     * Import a GIF pack from a mini SQLite database file.
     * Uses ATTACH DATABASE to merge pack entries into the main DB in a single transaction.
     *
     * The pack.db must have tables: gifs (with search_text), gif_category_map, categories.
     *
     * @param packDbFile Absolute path to the extracted pack.db file
     * @param packId Unique string identifier for this pack
     * @param packName Display name
     * @param gifCount Number of GIFs in pack
     * @param sizeBytes Total size of pack data on disk
     * @param hasFullGifs Whether this pack includes full animated GIF files (not just thumbs)
     * @return Number of GIFs actually imported
     */
    suspend fun importPack(
        packDbFile: File,
        packId: String,
        packName: String,
        gifCount: Int,
        sizeBytes: Long,
        hasFullGifs: Boolean = false
    ): Int = swapInPack(
        packDbFile, packId, packName, gifCount, sizeBytes, hasFullGifs, replaceExisting = false
    ) { true }.imported

    /**
     * Import a pack in ONE transaction, optionally replacing the installed pack of the same
     * [packId], and commit only when [accept] agrees with the number of GIFs it added.
     *
     * A replacement used to be two steps: [removePack] committed, THEN [importPack] ran, so a
     * replacement whose pack.db could not be read, or whose rows the caller then rolled back
     * (thumbnail copies failed), left the user with neither pack (coverage audit 2026-12-09
     * row 5). Here the old pack's rows are deleted inside the same transaction as the new
     * pack's insert: any exception, or [accept] returning false, rolls both back and the old
     * pack is exactly as it was. Files are the caller's job: it copies the new pack's
     * thumbnails BEFORE calling this, and deletes [SwapInResult.orphanedThumbIds] /
     * [SwapInResult.orphanedFullIds] only after a commit.
     *
     * @param replaceExisting delete [packId]'s installed rows first (no-op when not installed)
     * @param accept called inside the transaction with the number of GIF rows inserted; false
     *   rolls the whole import (and the replacement) back
     */
    suspend fun swapInPack(
        packDbFile: File,
        packId: String,
        packName: String,
        gifCount: Int,
        sizeBytes: Long,
        hasFullGifs: Boolean,
        replaceExisting: Boolean,
        accept: (imported: Int) -> Boolean,
    ): SwapInResult = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        var imported = 0
        var committed = false
        var orphanedThumbIds = emptyList<Long>()
        var orphanedFullIds = emptyList<Long>()

        // Whatever SQLite calls corrupt from here to DETACH is the pack's file, not ours: the
        // error handler must not delete gifs_v5.db for it ([PackAttachCorruptionPolicy]).
        PackAttachCorruptionPolicy.packAttached = true
        try {
            db.execSQL("ATTACH DATABASE ? AS pack_db", arrayOf(packDbFile.absolutePath))

            db.beginTransaction()
            try {
                // A replacement: the installed pack's rows go in this transaction, so they come
                // back if anything below fails.
                val replaced = if (replaceExisting) deletePackRows(db, packId, replacing = true) else null

                // Register pack in packs lookup table to get an integer ID for gifs FK
                db.execSQL("""
                    INSERT OR IGNORE INTO packs (name, gif_count) VALUES (?, ?)
                """, arrayOf(packId, gifCount))
                val intPackIdCursor = db.rawQuery(
                    "SELECT pack_id FROM packs WHERE name = ?", arrayOf(packId)
                )
                val intPackId = intPackIdCursor.use {
                    if (it.moveToFirst()) it.getInt(0) else 0
                }

                // Merge categories (ignore duplicates)
                db.execSQL("""
                    INSERT OR IGNORE INTO categories (category_id, name, icon, sort_order)
                    SELECT category_id, name, icon, sort_order FROM pack_db.categories
                """)

                // Import GIFs — INSERT OR IGNORE so the first pack to provide a gif_id
                // owns the row. Later packs with overlapping IDs won't overwrite.
                db.execSQL("""
                    INSERT OR IGNORE INTO gifs (gif_id, width, height, duration_ms, file_size, pack_id, search_text, created_at)
                    SELECT gif_id, width, height, duration_ms, file_size, ?, search_text, created_at
                    FROM pack_db.gifs
                """, arrayOf(intPackId))

                // Audit E-9: the honest import count is what the OR IGNORE actually
                // inserted — overlapping rows owned by an earlier pack are skipped and
                // must not be reported as imported. changes() must be read IMMEDIATELY
                // after the gifs insert, before any other row-changing statement.
                val changesCursor = db.rawQuery("SELECT changes()", null)
                imported = changesCursor.use { if (it.moveToFirst()) it.getInt(0) else 0 }

                // Audit E-8: cross-pack gid backfill. OR IGNORE means the first pack to
                // provide a gif_id owns the row — so a rebuilt pack imported under a NEW
                // pack_id could never deliver the #149 `gid:` marker over a legacy row,
                // and those rows stayed URL-less forever. When the incoming row carries a
                // gid: marker and the owned row doesn't, adopt the incoming search_text
                // (keywords are the same corpus; the marker is strictly additive).
                db.execSQL("""
                    UPDATE gifs SET search_text = (
                        SELECT p.search_text FROM pack_db.gifs p WHERE p.gif_id = gifs.gif_id
                    )
                    WHERE search_text NOT LIKE '%gid:%'
                      AND gif_id IN (
                          SELECT p2.gif_id FROM pack_db.gifs p2
                          WHERE p2.search_text LIKE '%gid:%'
                      )
                """)

                // Import category mappings (ignore duplicates)
                db.execSQL("""
                    INSERT OR IGNORE INTO gif_category_map (category_id, gif_id)
                    SELECT category_id, gif_id FROM pack_db.gif_category_map
                """)

                // Record pack membership for each gif — enables clean multi-pack removal
                val hasFullInt = if (hasFullGifs) 1 else 0
                db.execSQL("""
                    INSERT OR IGNORE INTO gif_pack_membership (gif_id, pack_id, has_full_gif)
                    SELECT gif_id, ?, ? FROM pack_db.gifs
                """, arrayOf(packId, hasFullInt))

                // Rebuild FTS4 index to include new rows
                db.execSQL("INSERT INTO gifs_fts(gifs_fts) VALUES('rebuild')")

                // Track installed pack
                val now = System.currentTimeMillis()
                db.execSQL("""
                    INSERT OR REPLACE INTO installed_packs (pack_id, name, gif_count, installed_at, size_bytes)
                    VALUES (?, ?, ?, ?, ?)
                """, arrayOf(packId, packName, gifCount, now, sizeBytes))

                // E-9: `imported` was captured via SELECT changes() right after the gifs
                // insert above — counting pack_db.gifs here overcounted OR IGNOREd rows.

                if (accept(imported)) {
                    if (replaced != null) {
                        // The replaced pack's files that no pack holds now: its orphans minus
                        // the GIFs the new pack brought back (their thumbnails were just copied
                        // over them; deleting them would blank the new pack's tiles).
                        val incoming = HashSet<Long>()
                        db.rawQuery("SELECT gif_id FROM pack_db.gifs", null).use {
                            while (it.moveToNext()) incoming.add(it.getLong(0))
                        }
                        orphanedThumbIds = replaced.orphanedThumbIds.filterNot { it in incoming }
                        orphanedFullIds = if (hasFullGifs) {
                            replaced.orphanedFullIds.filterNot { it in incoming }
                        } else {
                            replaced.orphanedFullIds
                        }
                    }
                    db.setTransactionSuccessful()
                    committed = true
                    Log.i(TAG, "Imported pack '$packId': $imported GIFs (hasFullGifs=$hasFullGifs, replaced=${replaced != null})")
                } else {
                    Log.w(TAG, "Import of pack '$packId' refused by the caller after $imported GIFs; rolled back")
                }
            } finally {
                db.endTransaction()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import pack '$packId'", e)
            throw e
        } finally {
            try {
                db.execSQL("DETACH DATABASE pack_db")
            } catch (e: Exception) {
                Log.w(TAG, "DETACH failed (may not be attached): ${e.message}")
            } finally {
                PackAttachCorruptionPolicy.packAttached = false
            }
        }

        SwapInResult(imported, committed, orphanedThumbIds, orphanedFullIds)
    }

    /**
     * Whether any GIF of the not yet imported [packDbFile] carries a `gid:` link marker. A file
     * SQLite cannot read counts as linked: the import itself then reports what is wrong with it.
     */
    fun packHasLinks(packDbFile: File): Boolean = try {
        // Its own error handler: Android's default one deletes the file it finds corrupt.
        SQLiteDatabase.openDatabase(packDbFile.path, null, SQLiteDatabase.OPEN_READONLY) { }.use { db ->
            db.rawQuery("SELECT 1 FROM gifs WHERE search_text LIKE '%${Gif.GIPHY_ID_MARKER}%' LIMIT 1", null)
                .use { it.moveToFirst() }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Pack database not readable for the link check: ${e.message}")
        true
    }

    // ==================== PACK REMOVAL ====================

    /**
     * Remove a GIF pack — deletes memberships and any orphaned gifs.
     * Returns [RemovePackResult] with IDs for thumbnail/full file cleanup.
     *
     * Multi-pack safe: only deletes gifs that have NO remaining memberships
     * from other packs. Full GIF files are only flagged for deletion if no
     * other pack claims them with has_full_gif=1.
     */
    suspend fun removePack(packId: String): RemovePackResult = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase

        db.beginTransaction()
        val result = try {
            val removed = deletePackRows(db, packId)
            db.setTransactionSuccessful()
            removed
        } finally {
            db.endTransaction()
        }

        try { db.execSQL("VACUUM") } catch (_: Exception) {}

        result
    }

    /**
     * Delete [packId]'s rows inside the caller's open transaction: its memberships, the GIFs no
     * other pack holds (with their category and usage rows), and its installed/packs entries.
     * Shared by [removePack] and a replacing [swapInPack].
     *
     * @param replacing the new version is attached as `pack_db`: the usage of the GIFs it brings
     *   back is kept, so an update does not empty "recently used"
     */
    private fun deletePackRows(db: SQLiteDatabase, packId: String, replacing: Boolean = false): RemovePackResult {
        val orphanedIds = mutableListOf<Long>()
        val orphanedFullIds = mutableListOf<Long>()

        // Find gif_ids that ONLY belong to this pack (orphaned after removal)
        val orphanCursor = db.rawQuery("""
            SELECT m.gif_id FROM gif_pack_membership m
            WHERE m.pack_id = ?
              AND m.gif_id NOT IN (
                  SELECT gif_id FROM gif_pack_membership WHERE pack_id != ?
              )
        """, arrayOf(packId, packId))
        orphanCursor.use {
            while (it.moveToNext()) orphanedIds.add(it.getLong(0))
        }

        // Find gif_ids where this pack provided full GIFs and no other pack does
        val fullOrphanCursor = db.rawQuery("""
            SELECT m.gif_id FROM gif_pack_membership m
            WHERE m.pack_id = ? AND m.has_full_gif = 1
              AND m.gif_id NOT IN (
                  SELECT gif_id FROM gif_pack_membership
                  WHERE pack_id != ? AND has_full_gif = 1
              )
        """, arrayOf(packId, packId))
        fullOrphanCursor.use {
            while (it.moveToNext()) orphanedFullIds.add(it.getLong(0))
        }

        // Delete memberships for this pack
        db.execSQL("DELETE FROM gif_pack_membership WHERE pack_id = ?", arrayOf(packId))

        // Delete orphaned gifs (no remaining memberships) and their category mappings
        if (orphanedIds.isNotEmpty()) {
            val unlessBroughtBack = if (replacing) " AND gif_id NOT IN (SELECT gif_id FROM pack_db.gifs)" else ""
            for (chunk in orphanedIds.chunked(500)) {
                val ph = chunk.joinToString(",") { "?" }
                val args = chunk.map { it.toString() }.toTypedArray()
                db.execSQL("DELETE FROM gif_category_map WHERE gif_id IN ($ph)", args)
                db.execSQL("DELETE FROM gif_usage WHERE gif_id IN ($ph)$unlessBroughtBack", args)
                db.execSQL("DELETE FROM gifs WHERE gif_id IN ($ph)", args)
            }
        }

        // Rebuild FTS4 index
        db.execSQL("INSERT INTO gifs_fts(gifs_fts) VALUES('rebuild')")

        // Remove from installed_packs and packs lookup table
        db.execSQL("DELETE FROM installed_packs WHERE pack_id = ?", arrayOf(packId))
        db.execSQL("DELETE FROM packs WHERE name = ?", arrayOf(packId))

        Log.i(TAG, "Removed pack '$packId': ${orphanedIds.size} orphaned gifs deleted, " +
            "${orphanedFullIds.size} full GIF files to clean")

        return RemovePackResult(
            orphanedThumbIds = orphanedIds,
            orphanedFullIds = orphanedFullIds
        )
    }

    /**
     * Remove all GIF data — deletes the database file entirely.
     * Caller must also call GifAssetManager.clearAll() and release singletons.
     */
    fun removeAllData() {
        close()
        val dbFile = appContext.getDatabasePath(DATABASE_NAME)
        if (dbFile.exists()) {
            dbFile.delete()
            Log.i(TAG, "Deleted GIF database")
        }
        // Also delete journal/wal files
        File(dbFile.path + "-journal").delete()
        File(dbFile.path + "-wal").delete()
        File(dbFile.path + "-shm").delete()
    }

    // ==================== PACK QUERIES ====================

    /**
     * Get list of installed packs.
     */
    fun getInstalledPacks(): List<InstalledPackInfo> {
        val db = dbHelper.readableDatabase
        val results = mutableListOf<InstalledPackInfo>()
        val cursor = db.rawQuery(
            "SELECT pack_id, name, gif_count, installed_at, size_bytes FROM installed_packs ORDER BY installed_at DESC",
            null
        )
        cursor.use {
            while (it.moveToNext()) {
                results.add(
                    InstalledPackInfo(
                        packId = it.getString(0),
                        name = it.getString(1),
                        gifCount = it.getInt(2),
                        installedAt = it.getLong(3),
                        sizeBytes = it.getLong(4)
                    )
                )
            }
        }
        return results
    }

    /**
     * Check if a pack is already installed.
     */
    fun isPackInstalled(packId: String): Boolean {
        val db = dbHelper.readableDatabase
        val cursor = db.rawQuery(
            "SELECT 1 FROM installed_packs WHERE pack_id = ?",
            arrayOf(packId)
        )
        return cursor.use { it.moveToFirst() }
    }

    /**
     * The GIFs an installed pack other than [packId] holds. By membership, not by the row's owner:
     * a row outlives the pack that brought it while another pack still holds the GIF.
     */
    fun gifIdsHeldByOtherPacks(packId: String): Set<Long> =
        dbHelper.readableDatabase.rawQuery(
            "SELECT DISTINCT gif_id FROM gif_pack_membership WHERE pack_id != ?", arrayOf(packId)
        ).use { cursor ->
            HashSet<Long>(cursor.count * 2).apply { while (cursor.moveToNext()) add(cursor.getLong(0)) }
        }

    // ==================== INTERNAL HELPERS ====================

    /**
     * Look up the integer pack_id for a string pack identifier.
     * The packs table maps string names → integer IDs used as FK in gifs table.
     */
    private fun getIntPackId(packId: String): Int? {
        val db = dbHelper.readableDatabase
        val cursor = db.rawQuery(
            "SELECT pack_id FROM packs WHERE name = ?",
            arrayOf(packId)
        )
        return cursor.use { if (it.moveToFirst()) it.getInt(0) else null }
    }

    private fun getCategoriesForGif(gifId: Long): List<GifCategory> {
        val db = dbHelper.readableDatabase
        val categories = mutableListOf<GifCategory>()
        val cursor = db.rawQuery(
            "SELECT category_id FROM gif_category_map WHERE gif_id = ?",
            arrayOf(gifId.toString())
        )
        cursor.use {
            while (it.moveToNext()) {
                GifCategory.fromId(it.getInt(0))?.let { cat -> categories.add(cat) }
            }
        }
        return categories
    }

    /**
     * Convert cursor row to Gif object.
     * V3 schema: includes search_text column.
     */
    private fun cursorToGif(cursor: Cursor): Gif {
        return Gif(
            id = cursor.getLong(cursor.getColumnIndexOrThrow("gif_id")),
            width = cursor.getInt(cursor.getColumnIndexOrThrow("width")),
            height = cursor.getInt(cursor.getColumnIndexOrThrow("height")),
            durationMs = cursor.getInt(cursor.getColumnIndexOrThrow("duration_ms")),
            fileSize = cursor.getInt(cursor.getColumnIndexOrThrow("file_size")),
            packId = cursor.getInt(cursor.getColumnIndexOrThrow("pack_id")),
            searchText = cursor.getString(cursor.getColumnIndexOrThrow("search_text")) ?: ""
        )
    }

    fun close() {
        dbHelper.close()
    }

    companion object {
        /** Lives as long as the process: usage writes nothing waits for ([recordGifUsageAsync]). */
        private val usageScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private const val TAG = "GifDatabase"
        const val DATABASE_NAME = "gifs_v5.db"
        const val DATABASE_VERSION = 5

        /**
         * Audit E-7: normalize to the SAME alphabet the compound fallback uses (lowercase
         * a-z0-9 + spaces) BEFORE starring tokens. The old char-blacklist (`"'*-`) let FTS4
         * syntax through — a colon compiles to a column filter (`re:* hello*` → "no such
         * column: re"), the MATCH throws, the catch swallows it, and the search silently
         * reported zero results. Also drops a bare `gid` token: the #149 marker indexes the
         * constant `gid` on every new-pack row, so prefix-starring it matched the whole pack.
         *
         * MATCH asks for every token, and the packs' search words leave [COMMON_WORDS] out, so
         * "this is fine" found nothing. They are dropped here while another word remains; a query of
         * common words only keeps them all.
         *
         * Stateless, in the companion (and internal) so it is pin-testable in runPureTests
         * ([GifFtsSanitizerTest]) without an Android SQLite instance.
         */
        @androidx.annotation.VisibleForTesting
        internal fun sanitizeFtsQuery(query: String): String {
            val words = typedWords(query)
            return words.filter { it !in COMMON_WORDS }.ifEmpty { words }.joinToString(" ") { "$it*" }
        }

        /**
         * The typed words in the index's alphabet, without `gid` and without what follows an
         * apostrophe ("don't" is indexed as "don").
         */
        @androidx.annotation.VisibleForTesting
        internal fun typedWords(query: String): List<String> = query
            .lowercase()
            .replace(Regex("(?<=[a-z])['\u2019](t|s|re|m|ve|ll|d)(?![a-z0-9])"), " ")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .split(" ")
            .filter { it.isNotEmpty() && it != "gid" }

        /**
         * Words the pack tools leave out of `search_text`: `STOP_WORDS` in
         * `tools/gif_pipeline/build_database.py`, kept equal by [GifFtsSanitizerTest].
         */
        @androidx.annotation.VisibleForTesting
        internal val COMMON_WORDS: Set<String> = (
            "a an the is are was were be been being have has had do does did will would could " +
            "should may might must shall can need dare to of in for on with at by from as into " +
            "through during before after above below between under again further then once here " +
            "there when where why how all each few more most other some such no nor not only own " +
            "same so than too very just and but if or because until while this that these those " +
            "it its he she they them his her their i me my we us our you your gif image"
            ).split(" ").toSet()

        @Volatile
        private var instance: GifDatabase? = null

        fun getInstance(context: Context): GifDatabase {
            return instance ?: synchronized(this) {
                instance ?: GifDatabase(context.applicationContext).also { instance = it }
            }
        }

        fun release() {
            synchronized(this) {
                instance?.close()
                instance = null
            }
        }
    }
}

/** Installed pack metadata (from installed_packs table). */
data class InstalledPackInfo(
    val packId: String,
    val name: String,
    val gifCount: Int,
    val installedAt: Long,
    val sizeBytes: Long
)

/** Result of removing a pack — separated IDs for thumbnail vs full file cleanup. */
/**
 * What [GifDatabase.swapInPack] did: [imported] GIF rows inserted, [committed] false when the
 * caller's gate refused them (nothing changed), and, for a committed replacement, the replaced
 * pack's files no pack holds any more.
 */
data class SwapInResult(
    val imported: Int,
    val committed: Boolean,
    val orphanedThumbIds: List<Long>,
    val orphanedFullIds: List<Long>,
)

data class RemovePackResult(
    /** Gif IDs whose thumbnails should be deleted (no other pack references them). */
    val orphanedThumbIds: List<Long>,
    /** Gif IDs whose full animated files should be deleted (no other pack provides them). */
    val orphanedFullIds: List<Long>
)

/**
 * SQLiteOpenHelper for GIF database.
 * Creates V4 schema with content-synced FTS4 and installed_packs tracking.
 */
/**
 * What the GIF database does when SQLite reports corruption.
 *
 * Android's default handler ([DefaultDatabaseErrorHandler]) DELETES the database file, and every
 * attached one, on any `SQLiteDatabaseCorruptException`, which is also what reading a file that
 * is not a database raises (SQLITE_NOTADB). A pack import attaches the pack's own `pack.db`: a
 * damaged or fake one therefore deleted `gifs_v5.db`, every installed pack with it (CI, API 34,
 * 2026-12-09: `GifPackManagerImportInstrumentedTest.aReplacementWithAnUnreadablePackDbKeepsTheInstalledPack`;
 * the transaction rollback could not help, the file was gone). While a pack is attached the
 * corruption is the pack's: the exception reaches the importer, the transaction rolls back and
 * nothing is deleted. Otherwise the default applies (a really corrupt GIF database is rebuilt).
 */
internal object PackAttachCorruptionPolicy : DatabaseErrorHandler {
    /** A pack.db is attached as `pack_db` (set and cleared by [GifDatabase.swapInPack]). */
    @Volatile
    var packAttached = false

    private val default = DefaultDatabaseErrorHandler()

    override fun onCorruption(dbObj: SQLiteDatabase) {
        if (packAttached) {
            Log.w("GifDatabase", "Corruption reported while a pack.db is attached: the pack's, database kept")
        } else {
            default.onCorruption(dbObj)
        }
    }
}

class GifDatabaseHelper(context: Context) : SQLiteOpenHelper(
    context,
    GifDatabase.DATABASE_NAME,
    null,
    GifDatabase.DATABASE_VERSION,
    PackAttachCorruptionPolicy,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(CREATE_CATEGORIES_TABLE)
        db.execSQL(CREATE_GIFS_TABLE)
        db.execSQL(CREATE_GIF_CATEGORY_MAP_TABLE)
        db.execSQL(CREATE_GIFS_FTS_TABLE)
        db.execSQL(CREATE_GIF_USAGE_TABLE)
        db.execSQL(CREATE_USAGE_INDEX)
        db.execSQL(CREATE_INSTALLED_PACKS_TABLE)
        db.execSQL(CREATE_PACKS_TABLE)
        db.execSQL(CREATE_GIF_PACK_MEMBERSHIP_TABLE)

        // Insert default categories
        for (category in GifCategory.entries) {
            if (category != GifCategory.RECENTLY_USED) {
                db.execSQL(
                    "INSERT INTO categories (category_id, name, icon, sort_order) VALUES (?, ?, ?, ?)",
                    arrayOf(category.id, category.displayName, category.icon, category.ordinal)
                )
            }
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        // gif_category_map's PK is (category_id, gif_id) — unusable for gif_id
        // probes (getGifById's category resolution). Created in onOpen instead
        // of a version bump because onUpgrade drops every table, which would
        // force users to re-import multi-GB packs (issue #152).
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_gcm_gif ON gif_category_map(gif_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Since GIF data comes entirely from imported packs, a clean recreation is safe.
        db.execSQL("DROP TABLE IF EXISTS gif_pack_membership")
        db.execSQL("DROP TABLE IF EXISTS gifs_fts")
        db.execSQL("DROP TABLE IF EXISTS gif_category_map")
        db.execSQL("DROP TABLE IF EXISTS gif_usage")
        db.execSQL("DROP TABLE IF EXISTS gifs")
        db.execSQL("DROP TABLE IF EXISTS categories")
        db.execSQL("DROP TABLE IF EXISTS packs")
        db.execSQL("DROP TABLE IF EXISTS installed_packs")
        onCreate(db)
    }

    companion object {
        private const val CREATE_CATEGORIES_TABLE = """
            CREATE TABLE IF NOT EXISTS categories (
                category_id INTEGER PRIMARY KEY,
                name TEXT NOT NULL UNIQUE,
                icon TEXT NOT NULL,
                sort_order INTEGER NOT NULL
            )
        """

        // Packs lookup: maps string pack names → integer IDs used as FK in gifs
        private const val CREATE_PACKS_TABLE = """
            CREATE TABLE IF NOT EXISTS packs (
                pack_id INTEGER PRIMARY KEY,
                name TEXT NOT NULL UNIQUE,
                version INTEGER DEFAULT 1,
                gif_count INTEGER DEFAULT 0
            )
        """

        // V4: search_text column for content-synced FTS4
        private const val CREATE_GIFS_TABLE = """
            CREATE TABLE IF NOT EXISTS gifs (
                gif_id INTEGER PRIMARY KEY,
                width INTEGER NOT NULL,
                height INTEGER NOT NULL,
                duration_ms INTEGER DEFAULT 0,
                file_size INTEGER DEFAULT 0,
                pack_id INTEGER DEFAULT 0 REFERENCES packs(pack_id),
                search_text TEXT DEFAULT '',
                created_at INTEGER DEFAULT 0
            )
        """

        // WITHOUT ROWID: clustered by (category_id, gif_id) for fast category lookups
        private const val CREATE_GIF_CATEGORY_MAP_TABLE = """
            CREATE TABLE IF NOT EXISTS gif_category_map (
                category_id INTEGER NOT NULL,
                gif_id INTEGER NOT NULL,
                PRIMARY KEY (category_id, gif_id),
                FOREIGN KEY (gif_id) REFERENCES gifs(gif_id) ON DELETE CASCADE,
                FOREIGN KEY (category_id) REFERENCES categories(category_id) ON DELETE CASCADE
            )
        """

        // V4: Content-synced FTS4 — universally available on all Android versions.
        // FTS5 is NOT reliably available in android.database.sqlite across OEM builds.
        private const val CREATE_GIFS_FTS_TABLE = """
            CREATE VIRTUAL TABLE IF NOT EXISTS gifs_fts USING fts4(
                search_text,
                content="gifs"
            )
        """

        private const val CREATE_GIF_USAGE_TABLE = """
            CREATE TABLE IF NOT EXISTS gif_usage (
                gif_id INTEGER PRIMARY KEY,
                use_count INTEGER DEFAULT 0,
                last_used INTEGER DEFAULT 0,
                FOREIGN KEY (gif_id) REFERENCES gifs(gif_id) ON DELETE CASCADE
            )
        """

        private const val CREATE_USAGE_INDEX =
            "CREATE INDEX IF NOT EXISTS idx_gif_usage ON gif_usage(last_used DESC)"

        // Tracks installed packs (string pack_id, not integer)
        private const val CREATE_INSTALLED_PACKS_TABLE = """
            CREATE TABLE IF NOT EXISTS installed_packs (
                pack_id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                gif_count INTEGER DEFAULT 0,
                installed_at INTEGER DEFAULT 0,
                size_bytes INTEGER DEFAULT 0
            )
        """

        // V5: Multi-pack ownership — tracks which gif_ids belong to which packs.
        // A gif can be in multiple packs. On removal, only delete gifs with zero
        // remaining memberships so overlapping packs don't lose shared entries.
        // has_full_gif: 1 if this pack provided the full animated file (not just thumb)
        private const val CREATE_GIF_PACK_MEMBERSHIP_TABLE = """
            CREATE TABLE IF NOT EXISTS gif_pack_membership (
                gif_id INTEGER NOT NULL,
                pack_id TEXT NOT NULL,
                has_full_gif INTEGER DEFAULT 0,
                PRIMARY KEY (gif_id, pack_id)
            )
        """
    }
}
