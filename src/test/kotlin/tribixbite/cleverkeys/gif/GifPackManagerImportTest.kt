package tribixbite.cleverkeys.gif

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.PackImportFailure
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * `GifPackManager.importPackFromUri` end to end (coverage audit 2026-12-09 row 5): the real ZIP
 * extraction, manifest and pack.db checks, thumbnail copies into a real files dir, the
 * duplicate check, the no-thumbnail gate and the replacement, with [GifDatabase] replaced by a
 * stateful fake (SQLite does not run on the JVM tier). The fake keeps the database's contract:
 * [GifDatabase.swapInPack] either commits all of its change or none of it (an exception or a
 * refused gate leaves the installed packs exactly as they were). That the real SQLite
 * transaction honours the same contract is pinned on a device by
 * `GifPackManagerImportInstrumentedTest`.
 *
 * The bug this was written for: with `replaceExisting`, the manager removed the installed pack
 * (rows AND thumbnail files) before importing the new one, so a replacement that then failed
 * left the user with neither pack.
 *
 * In the fake, a pack.db is the SQLite header followed by `ids:1,2,3` (the GIF ids it carries).
 * Anything else is a file that is not a database, and the fake does what Android does when one
 * is attached (CI, API 34, 2026-12-09): `DefaultDatabaseErrorHandler` deletes the whole GIF
 * database, so every installed pack is gone, and the import throws. The manager must never let
 * such a file reach the database.
 */
class GifPackManagerImportTest {

    private val objenesis = org.objenesis.ObjenesisStd()

    private lateinit var root: File
    private lateinit var cacheDir: File
    private lateinit var filesDir: File
    private lateinit var resolver: ContentResolver
    private lateinit var uri: Uri
    private lateinit var database: GifDatabase
    private lateinit var manager: GifPackManager

    /** The fake database: installed pack id → the GIF ids it holds. */
    private val installed = linkedMapOf<String, Set<Long>>()
    private var swapCalls = 0
    /** Whether the fake finds `gid:` links in a pack.db. */
    private var linked = false

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0

        root = File("build/test-work/gif-pack-import").apply { deleteRecursively(); mkdirs() }
        cacheDir = File(root, "cache").apply { mkdirs() }
        filesDir = File(root, "files").apply { mkdirs() }

        resolver = mockk()
        uri = mockk(relaxed = true)
        val context = mockk<Context>()
        every { context.cacheDir } returns cacheDir
        every { context.filesDir } returns filesDir
        every { context.contentResolver } returns resolver

        database = fakeDatabase()
        val assets = objenesis.newInstance(GifAssetManager::class.java)
        setField(GifAssetManager::class.java, assets, "context", context)

        manager = objenesis.newInstance(GifPackManager::class.java)
        setField(GifPackManager::class.java, manager, "context", context)
        setField(GifPackManager::class.java, manager, "database\$delegate", lazyOf(database))
        setField(GifPackManager::class.java, manager, "assetManager\$delegate", lazyOf(assets))
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
        unmockkAll()
    }

    private fun setField(cls: Class<*>, target: Any, name: String, value: Any) {
        cls.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }

    /** A stateful [GifDatabase] stand-in with the all-or-nothing contract described above. */
    private fun fakeDatabase(): GifDatabase {
        val db = mockk<GifDatabase>()
        every { db.packHasLinks(any()) } answers { linked }
        every { db.gifIdsHeldByOtherPacks(any()) } answers {
            installed.filterKeys { it != firstArg<String>() }.values.flatten().toSet()
        }
        every { db.isPackInstalled(any()) } answers { firstArg<String>() in installed }
        coEvery { db.removePack(any()) } answers {
            val packId = firstArg<String>()
            val ids = installed.remove(packId).orEmpty()
            val held = installed.values.flatten().toSet()
            RemovePackResult(ids.filterNot { it in held }, emptyList())
        }
        coEvery { db.swapInPack(any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            swapCalls++
            val packDb = arg<File>(0)
            val packId = arg<String>(1)
            val replace = arg<Boolean>(6)
            @Suppress("UNCHECKED_CAST")
            val accept = arg<(Int) -> Boolean>(7)
            val text = packDb.readText()
            if (!text.startsWith(SQLITE_HEADER + "ids:")) {
                installed.clear() // the default corruption handler deleted gifs_v5.db
                throw IllegalStateException("file is not a database: $packDb")
            }
            val ids = text.removePrefix(SQLITE_HEADER + "ids:").split(',').map { it.trim().toLong() }.toSet()
            val others = installed.filterKeys { it != packId }.values.flatten().toSet()
            // OR IGNORE: rows another pack already owns are not counted (audit E-9).
            val imported = ids.count { it !in others }
            if (!accept(imported)) return@answers SwapInResult(imported, false, emptyList(), emptyList())
            val replaced = if (replace) installed[packId].orEmpty() else emptySet()
            installed[packId] = ids
            SwapInResult(imported, true, replaced.filterNot { it in ids || it in others }, emptyList())
        }
        return db
    }

    // ---- pack builders ----

    private fun manifest(packId: String, gifCount: Int? = 3) =
        buildString {
            append("""{"pack_id":"$packId","name":"Pack $packId","version":1""")
            if (gifCount != null) append(""","gif_count":$gifCount""")
            append("}")
        }

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun thumbEntry(id: Long, content: String) =
        "thumbs/${id / 1000}/%06d.webp".format(id) to content.toByteArray()

    /** A well-formed pack carrying [ids], each thumbnail's bytes `"$tag-$id"`. */
    private fun pack(
        packId: String,
        ids: List<Long>,
        tag: String = packId,
        packDb: String = SQLITE_HEADER + "ids:" + ids.joinToString(","),
        withThumbs: Boolean = true,
        gifCount: Int? = ids.size,
        fulls: List<Long> = emptyList(),
    ): ByteArray {
        val entries = linkedMapOf(
            "manifest.json" to manifest(packId, gifCount).toByteArray(),
            "pack.db" to packDb.toByteArray(),
        )
        if (withThumbs) ids.forEach { entries += thumbEntry(it, "$tag-$it") }
        fulls.forEach { entries += "full/${it / 1000}/%06d.webp".format(it) to "$tag-full-$it".toByteArray() }
        return zip(entries)
    }

    private fun import(bytes: ByteArray, replace: Boolean = false): GifPackImportResult {
        every { resolver.openInputStream(uri) } answers { ByteArrayInputStream(bytes) }
        return runBlocking { manager.importPackFromUri(uri, replaceExisting = replace) }
    }

    private fun thumb(id: Long) = File(filesDir, Gif.getPartitionedPath(Gif.THUMBS_DIR, id))

    private fun full(id: Long) = File(filesDir, Gif.getPartitionedPath(Gif.FULL_DIR, id))

    private fun storedThumbIds(): Set<Long> =
        File(filesDir, Gif.THUMBS_DIR).walkTopDown().filter { it.isFile }.map { it.nameWithoutExtension.toLong() }.toSet()

    private fun leftoverImportDirs() = cacheDir.listFiles().orEmpty().filter { it.name.startsWith("gif_pack_import_") }

    // ---- tests ----

    /** The prompt named one pack: a file holding another changes nothing, the named one included. */
    @Test
    fun aPackOtherThanTheConfirmedOneIsRefused() {
        import(pack("alpha", listOf(1, 2)))
        import(pack("beta", listOf(3)))
        val other = pack("beta", listOf(3, 4), tag = "evil")
        val result = runBlocking { manager.importPack(replaceExisting = true, expectedPackId = "alpha") { ByteArrayInputStream(other) } }

        assertThat(result).isEqualTo(GifPackImportResult.Error(PackImportFailure.NotTheConfirmedPack("beta", "alpha")))
        assertThat(installed).containsExactly("alpha", setOf(1L, 2L), "beta", setOf(3L))
        assertThat(thumb(3).readText()).isEqualTo("beta-3")

        val confirmed = pack("alpha", listOf(1, 2), tag = "new")
        val replaced = runBlocking { manager.importPack(replaceExisting = true, expectedPackId = "alpha") { ByteArrayInputStream(confirmed) } }
        assertThat(replaced).isEqualTo(GifPackImportResult.Success("alpha", "Pack alpha", 2))
    }

    /** The grid keeps decoded thumbnails by path, and packs reuse paths: it must hear of every change. */
    @Test
    fun everyPackOperationOutdatesTheCachedThumbnails() {
        fun outdates(what: String, operation: () -> Unit) {
            val before = GifThumbnailLoader.filesVersion
            operation()
            assertWithMessage(what).that(GifThumbnailLoader.filesVersion).isGreaterThan(before)
        }
        outdates("an import") { import(pack("alpha", listOf(1, 2))) }
        outdates("a replacement") { import(pack("alpha", listOf(1, 2), tag = "new"), replace = true) }
        outdates("a failed replacement, rolled back") {
            import(pack("alpha", listOf(1, 2), packDb = SQLITE_HEADER + "broken"), replace = true)
        }
        outdates("a removal") { runBlocking { manager.removePack("alpha") } }
    }

    @Test
    fun aValidPackInstallsItsRowsAndThumbnailsAndCleansUp() {
        val result = import(pack("alpha", listOf(1, 2, 3)))

        assertThat(result).isEqualTo(GifPackImportResult.Success("alpha", "Pack alpha", 3))
        assertThat(installed).containsExactly("alpha", setOf(1L, 2L, 3L))
        assertThat(storedThumbIds()).containsExactly(1L, 2L, 3L)
        assertThat(thumb(2).readText()).isEqualTo("alpha-2")
        assertWithMessage("the extraction dir").that(leftoverImportDirs()).isEmpty()
    }

    /** A thumbnail pack without links can send nothing (#149): said before anything is written. */
    @Test
    fun aPackWithNothingToSendIsHeldBackUntilTheUserAgrees() {
        fun ask(bytes: ByteArray, replace: Boolean = false, ask: Boolean = true) = runBlocking {
            manager.importPack(replace, expectedPackId = null, askPreviewOnly = ask) { ByteArrayInputStream(bytes) }
        }
        val thumbsOnly = pack("alpha", listOf(1, 2))

        assertThat(ask(thumbsOnly)).isEqualTo(GifPackImportResult.PreviewOnly("alpha", "Pack alpha"))
        assertThat(swapCalls).isEqualTo(0)
        assertThat(storedThumbIds()).isEmpty()
        assertThat(leftoverImportDirs()).isEmpty()

        assertWithMessage("the user agreed")
            .that(ask(thumbsOnly, ask = false)).isEqualTo(GifPackImportResult.Success("alpha", "Pack alpha", 2))
        assertWithMessage("already installed comes first")
            .that(ask(thumbsOnly)).isEqualTo(GifPackImportResult.AlreadyInstalled("alpha", "Pack alpha"))
        assertWithMessage("a replacement was agreed to already")
            .that(ask(thumbsOnly, replace = true)).isEqualTo(GifPackImportResult.Success("alpha", "Pack alpha", 2))
        assertWithMessage("animations can be sent")
            .that(ask(pack("beta", listOf(5), fulls = listOf(5)))).isInstanceOf(GifPackImportResult.Success::class.java)
        linked = true
        assertWithMessage("links can be sent")
            .that(ask(pack("gamma", listOf(6)))).isInstanceOf(GifPackImportResult.Success::class.java)
    }

    @Test
    fun anInstalledPackIsReportedAndLeftAloneWithoutReplace() {
        import(pack("alpha", listOf(1, 2), tag = "old"))
        swapCalls = 0

        val result = import(pack("alpha", listOf(1, 2, 3), tag = "new"))

        assertThat(result).isEqualTo(GifPackImportResult.AlreadyInstalled("alpha", "Pack alpha"))
        assertThat(swapCalls).isEqualTo(0)
        assertThat(installed).containsExactly("alpha", setOf(1L, 2L))
        assertThat(storedThumbIds()).containsExactly(1L, 2L)
        assertThat(thumb(1).readText()).isEqualTo("old-1")
    }

    @Test
    fun rowsWithoutAnyThumbnailAreRolledBack() {
        // gif_count omitted: Step 3b cannot see the GIFs, so the transaction's gate must.
        val result = import(pack("ghost", listOf(1, 2, 3), withThumbs = false, gifCount = null))

        assertThat(result).isEqualTo(
            GifPackImportResult.Error(PackImportFailure.GifNoThumbnails(GifPackManager.ERROR_MISSING_THUMBNAILS))
        )
        assertThat(swapCalls).isEqualTo(1)
        assertThat(installed).isEmpty()
        assertThat(leftoverImportDirs()).isEmpty()
    }

    @Test
    fun aPartialThumbnailCopyIsRefusedBeforeTheDatabaseAndLeavesNoFiles() {
        // id 2's destination is a non-empty directory: copyTo cannot replace it (the ENOSPC
        // branch, as in GifAssetManagerPartialImportTest).
        val blocked = thumb(2).apply { mkdirs() }
        File(blocked, "occupant").writeText("x")

        val result = import(pack("alpha", listOf(1, 2, 3)))

        assertThat(result).isEqualTo(
            GifPackImportResult.Error(PackImportFailure.GifPartialThumbnails(GifPackManager.ERROR_PARTIAL_THUMBNAILS))
        )
        assertThat(swapCalls).isEqualTo(0)
        assertThat(installed).isEmpty()
        assertWithMessage("thumbnails the refused import had copied").that(thumb(1).exists()).isFalse()
        assertThat(thumb(3).exists()).isFalse()
    }

    @Test
    fun aPackDbThatIsNotSqliteIsRefusedBeforeTheDatabaseAndLeavesNoFiles() {
        import(pack("beta", listOf(7), tag = "beta"))
        swapCalls = 0

        val result = import(pack("alpha", listOf(1, 2), packDb = "corrupt"))

        assertThat(result).isEqualTo(GifPackImportResult.Error(PackImportFailure.InvalidMember("pack.db")))
        assertWithMessage("the file never reaches the database").that(swapCalls).isEqualTo(0)
        assertWithMessage("another installed pack is untouched").that(installed).containsExactly("beta", setOf(7L))
        assertThat(storedThumbIds()).containsExactly(7L)
        assertThat(leftoverImportDirs()).isEmpty()
    }

    @Test
    fun aFailedReplacementKeepsTheInstalledPackAndItsThumbnails() {
        import(pack("alpha", listOf(1, 2, 3), tag = "old"))

        val result = import(pack("alpha", listOf(2, 3, 4), tag = "new", packDb = "corrupt"), replace = true)

        assertThat(result).isInstanceOf(GifPackImportResult.Error::class.java)
        assertWithMessage("the pack being replaced must survive a failed replacement")
            .that(installed).containsExactly("alpha", setOf(1L, 2L, 3L))
        assertWithMessage("its thumbnails too").that(storedThumbIds()).containsExactly(1L, 2L, 3L)
        assertThat(thumb(1).readText()).isEqualTo("old-1")
    }

    @Test
    fun aReplacementRefusedByTheThumbnailGateKeepsTheInstalledPack() {
        import(pack("alpha", listOf(1, 2, 3), tag = "old"))

        val result = import(pack("alpha", listOf(7, 8), withThumbs = false, gifCount = null), replace = true)

        assertThat(result).isEqualTo(
            GifPackImportResult.Error(PackImportFailure.GifNoThumbnails(GifPackManager.ERROR_MISSING_THUMBNAILS))
        )
        assertThat(installed).containsExactly("alpha", setOf(1L, 2L, 3L))
        assertThat(storedThumbIds()).containsExactly(1L, 2L, 3L)
    }

    @Test
    fun aSuccessfulReplacementDeletesOnlyTheThumbnailsNoPackHolds() {
        import(pack("alpha", listOf(1, 2, 3), tag = "old"))
        import(pack("beta", listOf(3, 9), tag = "beta"))

        val result = import(pack("alpha", listOf(2, 4), tag = "new"), replace = true)

        assertThat(result).isEqualTo(GifPackImportResult.Success("alpha", "Pack alpha", 2))
        assertThat(installed).containsExactly("alpha", setOf(2L, 4L), "beta", setOf(3L, 9L))
        // 1 was alpha's alone: gone. 3 is still beta's. 2 came back with the new pack.
        assertThat(storedThumbIds()).containsExactly(2L, 3L, 4L, 9L)
        assertThat(thumb(2).readText()).isEqualTo("new-2")
    }

    @Test
    fun aManifestOrPackDbProblemIsNamed() {
        assertThat(import(zip(mapOf("pack.db" to "ids:1".toByteArray()))))
            .isEqualTo(GifPackImportResult.Error(PackImportFailure.MissingMember("manifest.json")))
        assertThat(import(zip(mapOf("manifest.json" to "{nope".toByteArray(), "pack.db" to "ids:1".toByteArray()))))
            .isEqualTo(GifPackImportResult.Error(PackImportFailure.InvalidMember("manifest.json")))
        assertThat(import(zip(mapOf("manifest.json" to manifest("a").toByteArray()))))
            .isEqualTo(GifPackImportResult.Error(PackImportFailure.MissingMember("pack.db")))
        assertThat(import(zip(mapOf("manifest.json" to manifest("a").toByteArray(), "pack.db" to ByteArray(0)))))
            .isEqualTo(GifPackImportResult.Error(PackImportFailure.InvalidMember("pack.db")))
        assertThat(swapCalls).isEqualTo(0)
        assertThat(leftoverImportDirs()).isEmpty()
    }

    @Test
    fun anUnopenableUriIsAFileNotFoundError() {
        every { resolver.openInputStream(uri) } returns null
        val result = runBlocking { manager.importPackFromUri(uri) }
        assertThat(result).isInstanceOf(GifPackImportResult.Error::class.java)
        assertThat((result as GifPackImportResult.Error).failure).isInstanceOf(PackImportFailure.Io::class.java)
        coVerify(exactly = 0) { database.swapInPack(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    private companion object {
        /** The 16 bytes every SQLite 3 file starts with (GifPackManager.isSqliteFile). */
        const val SQLITE_HEADER = "SQLite format 3\u0000"
    }

    // ---- a refused import leaves every file as it was (audit 2026-12-24, M-26) ----

    /** The thumbnails were copied over the installed pack's before the database was asked. */
    @Test
    fun aReplacementTheDatabaseRefusesRestoresTheFilesItOverwrote() {
        import(pack("alpha", listOf(1, 2), tag = "old", fulls = listOf(1)))
        assertThat(full(1).readText()).isEqualTo("old-full-1")

        // Past the SQLite header check, unreadable to the database: the swap throws.
        val broken = pack("alpha", listOf(1, 2, 3), tag = "new", packDb = SQLITE_HEADER + "ids:x", fulls = listOf(1, 3))
        assertThat(import(broken, replace = true)).isInstanceOf(GifPackImportResult.Error::class.java)

        assertThat(installed).containsExactly("alpha", setOf(1L, 2L))
        assertThat(storedThumbIds()).containsExactly(1L, 2L)
        assertWithMessage("a thumbnail the import had overwritten").that(thumb(1).readText()).isEqualTo("old-1")
        assertThat(thumb(2).readText()).isEqualTo("old-2")
        assertThat(full(1).readText()).isEqualTo("old-full-1")
        assertThat(full(3).exists()).isFalse()
        assertThat(leftoverImportDirs()).isEmpty()
    }

    @Test
    fun aReplacementWhoseCopyFailsRestoresTheFilesItOverwrote() {
        import(pack("alpha", listOf(1, 2), tag = "old"))
        File(thumb(5).apply { mkdirs() }, "occupant").writeText("x") // no file can be written there

        assertThat(import(pack("alpha", listOf(1, 2, 5), tag = "new"), replace = true))
            .isInstanceOf(GifPackImportResult.Error::class.java)
        assertThat(thumb(1).readText()).isEqualTo("old-1")
        assertThat(thumb(2).readText()).isEqualTo("old-2")
    }

    /** The animations were copied after the pack was installed, and a failed copy only logged. */
    @Test
    fun aPackWhoseAnimationsCannotAllBeCopiedIsNotInstalled() {
        File(full(2).apply { mkdirs() }, "occupant").writeText("x")

        assertThat(import(pack("alpha", listOf(1, 2), fulls = listOf(1, 2)))).isInstanceOf(GifPackImportResult.Error::class.java)
        assertThat(installed).isEmpty()
        assertThat(swapCalls).isEqualTo(0)
        assertThat(storedThumbIds()).isEmpty()
        assertThat(full(1).exists()).isFalse()
    }

    @Test
    fun aPacksAnimationsAreStored() {
        assertThat(import(pack("alpha", listOf(1, 2), fulls = listOf(1, 2)))).isInstanceOf(GifPackImportResult.Success::class.java)
        assertThat(full(2).readText()).isEqualTo("alpha-full-2")
    }

    // ---- hostile archives and leftovers ----

    /** Two entries for one file: the second replaced the first after it had been checked. */
    @Test
    fun anArchiveWithTwoEntriesForOneFileIsRefused() {
        val twice = zip(
            linkedMapOf(
                "manifest.json" to manifest("alpha").toByteArray(),
                "pack.db" to (SQLITE_HEADER + "ids:1").toByteArray(),
                thumbEntry(1, "x"),
                "./manifest.json" to manifest("other").toByteArray(),
            )
        )
        val result = import(twice)
        assertThat(result).isInstanceOf(GifPackImportResult.Error::class.java)
        val failure = (result as GifPackImportResult.Error).failure
        assertThat((failure as PackImportFailure.Io).reason).isEqualTo(tribixbite.cleverkeys.IoFailureReason.INVALID_FORMAT)
        assertThat(installed).isEmpty()
        assertThat(leftoverImportDirs()).isEmpty()
    }

    /** A real manifest is a few hundred bytes; one this large is never read into memory. */
    @Test
    fun anOversizedManifestIsRefused() {
        val padded = manifest("alpha").dropLast(1) + ",\"description\":\"" + "x".repeat(70_000) + "\"}"
        val result = import(
            zip(linkedMapOf("manifest.json" to padded.toByteArray(), "pack.db" to (SQLITE_HEADER + "ids:1").toByteArray(), thumbEntry(1, "x")))
        )
        assertThat(result).isEqualTo(GifPackImportResult.Error(PackImportFailure.InvalidMember("manifest.json")))
        assertThat(installed).isEmpty()
    }

    /** The keyboard killed mid-import leaves its extracted pack in the cache; the next import removes it. */
    @Test
    fun theLeftoversOfAnInterruptedImportAreRemovedByTheNext() {
        val old = File(cacheDir, "gif_pack_import_1").apply { mkdirs() }
        File(old, "pack.db").writeText("x")
        old.setLastModified(System.currentTimeMillis() - 2 * 60 * 60 * 1000L)
        val fresh = File(cacheDir, "gif_pack_import_2").apply { mkdirs() }

        import(pack("alpha", listOf(1)))
        assertWithMessage("two hours old").that(old.exists()).isFalse()
        assertWithMessage("another import's, still running").that(fresh.exists()).isTrue()
    }

    /**
     * Pre-tag audit 2026-12-27, 3.4: rows stay with the pack that brought them, but the files of
     * the same numbers were overwritten, so one pack could change what another one shows and sends.
     */
    @Test
    fun aNewPackLeavesTheFilesOfAnotherPackAlone() {
        import(pack("alpha", listOf(1, 2), fulls = listOf(1)))

        val result = import(pack("beta", listOf(1, 2, 3), fulls = listOf(1, 2, 3)))

        assertThat(result).isInstanceOf(GifPackImportResult.Success::class.java)
        assertThat(thumb(1).readText()).isEqualTo("alpha-1")
        assertThat(full(1).readText()).isEqualTo("alpha-full-1")
        assertWithMessage("its own GIF").that(thumb(3).readText()).isEqualTo("beta-3")
        assertWithMessage("a file nobody had is still added").that(full(2).readText()).isEqualTo("beta-full-2")
    }

    /** A replacement renews the files only that pack holds. */
    @Test
    fun aReplacementOverwritesOnlyItsOwnFiles() {
        import(pack("alpha", listOf(1, 2)))
        import(pack("beta", listOf(2, 3)))

        import(pack("beta", listOf(2, 3), tag = "new"), replace = true)

        assertThat(thumb(2).readText()).isEqualTo("alpha-2")
        assertThat(thumb(3).readText()).isEqualTo("new-3")
    }
}
