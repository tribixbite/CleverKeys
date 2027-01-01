package tribixbite.cleverkeys.stt

import tribixbite.cleverkeys.IoFailureReason
import tribixbite.cleverkeys.langpack.LanguagePackSwap
import tribixbite.cleverkeys.langpack.PackFileOps
import tribixbite.cleverkeys.langpack.PackFiles
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream

/**
 * Imports, lists and removes voice packs under `files/voicepacks/<id>/`
 * (docs/specs/voice-input.md "Voice pack format").
 *
 * The same safety model as the language-pack importer, sharing its pieces rather than copying
 * them: [PackFiles] for streamed bounded extraction and hashing, [LanguagePackSwap] for the
 * crash-safe install/replace/remove and its recovery (with only `manifest.json` as the
 * completeness marker — it is copied into staging last). Specific to voice packs:
 *  - the manifest DECLARES every model file with size and sha256; each must be present and
 *    match exactly (a corrupt or truncated download is refused, never installed);
 *  - the engine is resolved through [SpeechEngineRegistry] AT IMPORT, so a pack for an engine
 *    this build does not have is refused with "needs a newer CleverKeys" instead of installing
 *    files nothing can run;
 *  - caps sized for speech models (128 MiB a file, 300 MiB extracted) and a free-space check
 *    before staging.
 *
 * Pure JVM (no Context, no android.util.Log): the settings screen and the voice controller wrap
 * it with real directories; `VoicePackManagerTest` drives it with temp dirs and a
 * fault-injecting [PackFileOps]. Log lines are returned through [log].
 */
class VoicePackManager(
    private val root: File,
    private val scratchDir: File,
    private val appVersionCode: Int,
    private val registry: SpeechEngineRegistry = SpeechEngineRegistry.DEFAULT,
    private val fileOps: PackFileOps = PackFileOps.Real,
    private val log: (String) -> Unit = {},
    /** Free bytes available under [root]; injectable so tests can simulate a full disk. */
    private val usableSpace: (File) -> Long = { it.usableSpace },
    /** [MAX_EXTRACTED_BYTES]; injectable so a test needs no archive of that size. */
    private val maxExtractedBytes: Long = MAX_EXTRACTED_BYTES,
    /**
     * The user's choice between installed packs ([choose], [activePack]). The app passes the
     * settings file; without one the choice lasts as long as this manager.
     */
    private val choiceStore: VoicePackChoiceStore = VoicePackChoiceStore.InMemory(),
) {

    /** An installed, readable pack. */
    data class InstalledPack(val manifest: VoicePackManifest, val dir: File) {
        /** Bytes the pack occupies on disk (declared files only). */
        val bytes: Long get() = manifest.totalBytes
    }

    sealed interface ImportResult {
        data class Success(val manifest: VoicePackManifest) : ImportResult
        data class Error(val failure: VoicePackImportFailure) : ImportResult
    }

    companion object {
        /** The directory under the app's files dir. */
        const val DIR_NAME = "voicepacks"

        const val MAX_ENTRIES = 48
        const val MAX_EXTRACTED_BYTES = 300L * 1024 * 1024
        const val MAX_TEXT_MEMBER_BYTES = 64L * 1024
        const val MAX_NOTICE_CHARS = 64 * 1024

        /** Extra free space kept beyond the pack itself before staging (bytes). */
        const val FREE_SPACE_MARGIN = 16L * 1024 * 1024
    }

    private val swap = LanguagePackSwap(root, fileOps, completeMembers = listOf(VoicePackManifest.MANIFEST_FILE))
    private val lock = Any()

    @Volatile
    private var recovered = false

    /**
     * The last [scan], served until this manager imports or removes a pack (review 2026-11-14:
     * every voice-key press scanned the directory and parsed each manifest on the main thread).
     * Only this manager writes [root], so its own mutations are the only invalidation needed.
     */
    @Volatile
    private var cachedScan: List<InstalledPack>? = null

    /** Bumped by every import/removal; a scan that overlapped one is not cached. */
    private val scanGeneration = AtomicLong()

    /**
     * [root], after repairing anything an interrupted install or removal left (once).
     *
     * Recovery counts as done only when [root] could be listed: the IME is directBootAware and
     * can run before the first unlock, when the credential-encrypted files dir is unreadable and
     * recovery would see nothing (review 2026-11-14: it was latched anyway, so a pack an
     * interrupted replace had left as its backup stayed hidden for the whole process).
     */
    private fun packsRoot(): File {
        if (!recovered) {
            synchronized(lock) {
                if (!recovered) {
                    root.mkdirs()
                    if (root.listFiles() == null) {
                        log("Voice pack directory not readable yet (locked storage?); recovery deferred")
                        return root
                    }
                    try {
                        swap.recover().forEach { log("Voice pack recovery: $it") }
                    } catch (e: Exception) {
                        log("Voice pack recovery failed: $e")
                    }
                    recovered = true
                }
            }
        }
        return root
    }

    private val changeListeners = CopyOnWriteArrayList<() -> Unit>()

    /**
     * Call [listener] after every import or removal, on the thread that made it. Whoever holds
     * something loaded from a pack (the voice controller, its model) checks it then.
     */
    fun addChangeListener(listener: () -> Unit) {
        changeListeners += listener
    }

    fun removeChangeListener(listener: () -> Unit) {
        changeListeners -= listener
    }

    /** Drop the cached listing; called after every mutation of [root] by this manager. */
    private fun invalidateScan() {
        // Same monitor as the scan's check-and-store, so a store can never land after this.
        synchronized(scanGeneration) {
            scanGeneration.incrementAndGet()
            cachedScan = null
        }
        changeListeners.forEach { it() }
    }

    /**
     * Import a voice pack ZIP from [input] (closed here). [expectedId] is the pack the user agreed
     * to, when they were asked about one: another is refused.
     */
    fun import(input: InputStream, expectedId: String? = null): ImportResult {
        val temp = File(scratchDir, "voicepack_import_${System.nanoTime()}")
        return try {
            temp.mkdirs()
            input.use { importInto(it, temp, expectedId) }
        } catch (e: Exception) {
            log("Voice pack import failed: $e")
            ImportResult.Error(VoicePackImportFailure.fromException(e))
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun importInto(input: InputStream, temp: File, expectedId: String?): ImportResult {
        val extracted = HashSet<String>()
        var entries = 0
        var total = 0L
        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (++entries > MAX_ENTRIES) return error(VoicePackImportFailure.TooManyEntries(MAX_ENTRIES))
                if (!PackFiles.isSafeEntryName(entry.name)) {
                    return error(VoicePackImportFailure.InvalidMember(entry.name.take(128)))
                }
                if (entry.isDirectory) {
                    // A folder has no content; skipping one that does would inflate it uncounted.
                    if (zis.read() != -1) return error(VoicePackImportFailure.InvalidMember(entry.name.take(128)))
                } else {
                    val fileName = entry.name.substringAfterLast('/')
                    if (fileName.isEmpty() || fileName.startsWith(".") || !extracted.add(fileName)) {
                        return error(VoicePackImportFailure.InvalidMember(fileName.take(128)))
                    }
                    val memberCap = if (fileName in VoicePackManifest.RESERVED_MEMBERS) {
                        MAX_TEXT_MEMBER_BYTES
                    } else {
                        VoicePackManifest.MAX_FILE_BYTES
                    }
                    val cap = minOf(memberCap, maxExtractedBytes - total)
                    val out = File(temp, fileName)
                    val fit = FileOutputStream(out).use { PackFiles.copyBounded(zis, it, cap) }
                    if (!fit) {
                        // The archive's cap by its own size, not by what the files before this one left.
                        return error(
                            if (cap < memberCap) VoicePackImportFailure.MemberTooLarge("ZIP", maxExtractedBytes)
                            else VoicePackImportFailure.MemberTooLarge(fileName, memberCap)
                        )
                    }
                    total += out.length()
                }
                entry = zis.nextEntry
            }
        }

        if (VoicePackManifest.MANIFEST_FILE !in extracted) return error(VoicePackImportFailure.NotAVoicePack)
        val manifestText = PackFiles.readTextCapped(File(temp, VoicePackManifest.MANIFEST_FILE), MAX_NOTICE_CHARS)
            ?: return error(VoicePackImportFailure.InvalidManifest("unreadable"))
        val manifest = when (val parsed = VoicePackManifest.parse(manifestText, appVersionCode)) {
            is VoicePackManifest.Result.Invalid -> return error(parsed.failure)
            is VoicePackManifest.Result.Valid -> parsed.manifest
        }
        if (expectedId != null && manifest.id != expectedId) {
            return error(VoicePackImportFailure.InvalidManifest("id \"${manifest.id}\" is not the confirmed \"$expectedId\""))
        }
        // Refuse a pack this build cannot run BEFORE hashing 50 MB of it.
        val resolution = registry.resolve(manifest)
        if (resolution is SpeechEngineRegistry.Resolution.Unsupported) return error(resolution.failure)

        for (file in manifest.files) {
            val f = File(temp, file.path)
            if (!f.isFile) return error(VoicePackImportFailure.MissingFile(file.path))
            if (f.length() != file.size || !PackFiles.sha256OfFile(f).equals(file.sha256, ignoreCase = true)) {
                return error(VoicePackImportFailure.ChecksumMismatch(file.path))
            }
        }
        val declared = manifest.files.map { it.path }.toSet()
        (extracted - declared - VoicePackManifest.RESERVED_MEMBERS).forEach {
            log("Ignoring undeclared voice pack member $it")
        }

        return try {
            synchronized(lock) { stageAndSwap(manifest, temp) }
        } finally {
            // Even a refused or failed swap may have moved directories (and run recovery).
            invalidateScan()
        }
    }

    /** Copy declared files + notices into staging (manifest last) and swap it in. Holds [lock]. */
    private fun stageAndSwap(manifest: VoicePackManifest, temp: File): ImportResult {
        val rootDir = packsRoot()
        val target = File(rootDir, manifest.id)
        if (target.canonicalFile.parentFile != rootDir.canonicalFile) {
            return error(VoicePackImportFailure.InvalidId(manifest.id))
        }
        val needed = manifest.totalBytes + FREE_SPACE_MARGIN
        if (usableSpace(rootDir) < needed) {
            return error(VoicePackImportFailure.Io(IoFailureReason.OUT_OF_SPACE, "need $needed bytes"))
        }
        val staging = swap.stagingDir(manifest.id, System.currentTimeMillis())
        staging.mkdirs()
        try {
            for (file in manifest.files) {
                File(temp, file.path).copyTo(File(staging, file.path), overwrite = true)
            }
            for (notice in listOf(VoicePackManifest.NOTICE_FILE, VoicePackManifest.LICENSE_FILE)) {
                val src = File(temp, notice)
                if (src.isFile) src.copyTo(File(staging, notice), overwrite = true)
            }
            // Manifest LAST: only now is the staged directory "complete" for the swap/recovery.
            File(temp, VoicePackManifest.MANIFEST_FILE).copyTo(File(staging, VoicePackManifest.MANIFEST_FILE), overwrite = true)

            val outcome = try {
                swap.install(staging, manifest.id)
            } catch (e: Exception) {
                swap.recover().forEach { log("Voice pack recovery: $it") }
                throw e
            }
            when (outcome) {
                is LanguagePackSwap.Outcome.Installed -> if (outcome.backupLeft) {
                    log("Previous ${manifest.id} voice pack not fully deleted; recovery retries it")
                }
                LanguagePackSwap.Outcome.Refused -> return error(VoicePackImportFailure.InstallFailed)
                LanguagePackSwap.Outcome.RollbackPending -> {
                    swap.recover().forEach { log("Voice pack recovery: $it") }
                    return error(VoicePackImportFailure.InstallFailed)
                }
            }
        } finally {
            if (fileOps.exists(staging)) fileOps.deleteRecursively(staging)
        }
        log("Installed voice pack ${manifest.id} (${manifest.engineId} v${manifest.engineVersion}, ${manifest.totalBytes} bytes)")
        return ImportResult.Success(manifest)
    }

    /**
     * Installed packs whose manifest still parses for this app, sorted by name. A pack this
     * build can no longer run (engine removed) is listed by [unsupportedPacks] instead.
     */
    fun installedPacks(): List<InstalledPack> = scan().filter { registry.resolve(it.manifest) is SpeechEngineRegistry.Resolution.Supported }

    /** Installed packs whose engine this build does not register (kept so they can be removed). */
    fun unsupportedPacks(): List<InstalledPack> = scan().filter { registry.resolve(it.manifest) is SpeechEngineRegistry.Resolution.Unsupported }

    private fun scan(): List<InstalledPack> {
        cachedScan?.let { return it }
        val generation = scanGeneration.get()
        // Unlistable (locked storage before the first unlock): nothing installed for now, and
        // nothing cached, so the packs appear once the directory can be read.
        val listed = packsRoot().listFiles() ?: return emptyList()
        val dirs = listed.filter { it.isDirectory && !it.name.startsWith(".") }
        val packs = dirs.mapNotNull { dir ->
            val text = PackFiles.readTextCapped(File(dir, VoicePackManifest.MANIFEST_FILE), MAX_NOTICE_CHARS) ?: return@mapNotNull null
            when (val parsed = VoicePackManifest.parse(text, Int.MAX_VALUE)) {
                is VoicePackManifest.Result.Valid -> InstalledPack(parsed.manifest, dir)
                is VoicePackManifest.Result.Invalid -> null
            }
        }.sortedBy { it.manifest.name }
        // Cache only when no import/removal ran meanwhile, or a pre-change listing could stick.
        synchronized(scanGeneration) {
            if (scanGeneration.get() == generation) cachedScan = packs
        }
        return packs
    }

    /**
     * The pack to use for [language] (`en`, `de`, …): among the installed packs that list it, the
     * one the user chose for it ([choose]), else the first; when none lists it, the pack chosen
     * last, else the first installed pack (a model for another language still beats none — the
     * user chose to install it). A chosen pack that is gone, or that this build cannot run, is
     * passed over ([VoicePackChoice.select]). Null when nothing usable is installed.
     */
    fun activePack(language: String?): InstalledPack? = choice().select(installedPacks(), language)

    /** The stored choice between installed packs, as it is (it may name packs no longer installed). */
    fun choice(): VoicePackChoice = choiceStore.load()

    /**
     * Use pack [id] for every language it lists, and for languages no installed pack lists
     * ([VoicePackChoice.choosing]). Listeners are told, so a model loaded from the pack used
     * before is freed. False, and nothing stored, when [id] is not an installed pack this build
     * can run.
     */
    fun choose(id: String): Boolean {
        val pack = installedPacks().firstOrNull { it.manifest.id == id } ?: return false
        synchronized(lock) { choiceStore.save(choiceStore.load().choosing(pack.manifest)) }
        log("Voice pack ${pack.manifest.id} chosen for ${pack.manifest.languages}")
        changeListeners.forEach { it() }
        return true
    }

    /** What the pack list shows for each installed pack ([VoicePackChoice.usage]), by pack id. */
    fun packUsage(): Map<String, VoicePackChoice.Usage> = choice().usage(installedPacks())

    /**
     * Remove pack [id]. True when it no longer exists under its own name. A choice of that pack
     * is forgotten with it, so importing it again later does not switch packs by itself.
     */
    fun remove(id: String): Boolean {
        if (!LanguagePackSwap.VALID_PACK_CODE.matches(id)) return false
        return try {
            synchronized(lock) {
                val removed = swap.remove(id, System.currentTimeMillis())
                if (removed) forgetChoiceOf(id)
                removed
            }
        } finally {
            invalidateScan()
        }
    }

    /** Drop every stored choice of pack [id]; writes only when there was one. Holds [lock]. */
    private fun forgetChoiceOf(id: String) {
        val stored = choiceStore.load()
        val pruned = stored.without(id)
        if (pruned != stored) choiceStore.save(pruned)
    }

    /** The pack's NOTICE.txt (capped), or null. */
    fun readNotice(id: String): String? = readMember(id, VoicePackManifest.NOTICE_FILE)

    /** The pack's LICENSE (capped), or null. */
    fun readLicense(id: String): String? = readMember(id, VoicePackManifest.LICENSE_FILE)

    private fun readMember(id: String, name: String): String? {
        if (!LanguagePackSwap.VALID_PACK_CODE.matches(id)) return null
        val f = File(packsRoot(), "$id/$name")
        return if (f.isFile) PackFiles.readTextCapped(f, MAX_NOTICE_CHARS) else null
    }

    private fun error(failure: VoicePackImportFailure): ImportResult {
        log(failure.logMessage)
        return ImportResult.Error(failure)
    }
}
