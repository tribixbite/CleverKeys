package tribixbite.cleverkeys.ui.settings.io

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.annotation.WorkerThread
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.PackImportFailure
import tribixbite.cleverkeys.ResourcesResultText
import tribixbite.cleverkeys.ResultText
import tribixbite.cleverkeys.PendingExternalPackImport
import tribixbite.cleverkeys.PendingGifPreviewImport
import tribixbite.cleverkeys.PendingGifReplace
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.backup.HeadlessTargetGuard
import tribixbite.cleverkeys.backup.externalTargetVerdict
import tribixbite.cleverkeys.gif.GifPackImportResult
import tribixbite.cleverkeys.gif.InstalledPackInfo
import tribixbite.cleverkeys.ui.settings.scrollToSetting

/**
 * ARC-075 — the state of the GIF-pack import as the settings section must consume it: a
 * VARIANT plus a message, never a message alone.
 *
 * The section previously decided "is this a failure?" with `status.startsWith("Error")` against a
 * string produced here. Nothing connected the two ends: rewording a message here, localizing
 * these strings, or simply surfacing a platform `Exception.message` (which the ROM localizes
 * TODAY) silently paints a failed import in the success colour. Carrying the outcome in the type
 * makes that unrepresentable, and lets the message stay pure copy — free to be reworded or
 * translated without touching a render decision.
 *
 * Pure Kotlin on purpose: it is unit-tested in `runPureTests`
 * (`ui.settings.io.GifImportStatusTest`) even though every other declaration in this file needs
 * Android. The success copy is a string resource resolved through [ResultText] (2026-09-29 i18n
 * sweep), so the test drives it with the English `res/values` text and production per locale.
 */
sealed interface GifImportStatus {

    /** The text shown to the user, rendered verbatim — no prefix protocol, no re-parsing. */
    val message: String

    /**
     * An import that is running, finished, or was a no-op. Rendered in the primary colour.
     * [packId] is the pack the message names ("Imported: X"), null for progress text.
     */
    data class Ok(override val message: String, val packId: String? = null) : GifImportStatus

    /** An import that failed. Rendered in the error colour, in any language. */
    data class Failed(override val message: String) : GifImportStatus

    /** Several files imported in one go: [parts] has one status per file. */
    data class Batch(val parts: List<GifImportStatus>) : GifImportStatus {
        override val message: String get() = parts.joinToString("\n") { it.message }
    }

    /** The statuses to render, one per line. */
    val lines: List<GifImportStatus> get() = (this as? Batch)?.parts ?: listOf(this)

    companion object {

        /** One status for [parts]: null for none, the status itself for one, else a [Batch]. */
        fun of(parts: List<GifImportStatus>): GifImportStatus? =
            if (parts.size > 1) Batch(parts) else parts.firstOrNull()

        /**
         * Classifies [result] by its own sealed variant — the only place the mapping lives.
         *
         * The failure message is the manager's typed reason rendered through [text]: the error
         * COLOUR already says "this failed", so re-stating it in the copy would just reintroduce
         * a marker in a string that is meant to be translatable.
         */
        internal fun forImportResult(result: GifPackImportResult, text: ResultText): GifImportStatus = when (result) {
            is GifPackImportResult.Success ->
                Ok(
                    // What the pack holds, as the installed list says: a pack whose GIFs another
                    // one had already brought used to read "0 GIFs".
                    text.plural(R.plurals.gif_import_status_imported, result.packGifs, result.name, result.packGifs),
                    packId = result.packId,
                )
            is GifPackImportResult.AlreadyInstalled ->
                Ok(text.string(R.string.gif_import_status_already_installed, result.name), packId = result.packId)
            is GifPackImportResult.PreviewOnly ->
                Ok("${result.name}: ${text.string(R.string.gif_preview_only_note)}", packId = result.packId)
            is GifPackImportResult.Error -> Failed(result.failure.render(text))
        }

        /**
         * The status to show once a removal left [installedPackIds] installed: a line that names
         * a pack no longer installed ("Imported: Discord Community 01" after that pack was
         * removed, device pass 2026-11-18) goes away; any other status stays as it was.
         */
        fun afterRemoval(status: GifImportStatus?, installedPackIds: Set<String>): GifImportStatus? {
            if (status is Batch) return of(status.parts.mapNotNull { afterRemoval(it, installedPackIds) })
            val named = (status as? Ok)?.packId ?: return status
            return if (named in installedPackIds) status else null
        }
    }
}

// Pack share intent handling (for ACTION_SEND / ACTION_VIEW with ZIP)

/**
 * A ZIP shared to or opened with Settings. Settings is exported, so any app can send one, without
 * the user having chosen anything: a file in the app's own storage is refused, and a pack is
 * imported only after the user confirms it ([inspectExternalPack]). The section pickers import
 * directly, the pick being the confirmation.
 */
internal fun SettingsActivity.handleGifPackShareIntent(intent: Intent?) {
    if (intent == null) return
    val uri: Uri? = when (intent.action) {
        Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM)
        Intent.ACTION_VIEW -> intent.data
        else -> null
    }
    if (uri == null) return
    val verdict = externalTargetVerdict(uri)
    if (verdict != HeadlessTargetGuard.Verdict.ALLOWED) {
        android.util.Log.w(SettingsActivity.TAG, "Shared pack refused ($verdict)")
        Toast.makeText(this, R.string.backup_headless_private_target_refused, Toast.LENGTH_LONG).show()
        return
    }
    inspectExternalPack(uri)
}

/**
 * Copy the ZIP at [uri], read which pack the copy holds (nothing is extracted) and ask about it
 * ([PendingExternalPackImport], rendered by `ExternalPackImportDialog`). [uri] is never opened
 * again: the import reads the copy ([ExternalPackStaging]). A ZIP that is no pack is reported at
 * once, as the import itself would.
 */
private fun SettingsActivity.inspectExternalPack(uri: Uri) {
    val appContext = applicationContext
    val started = SettingsImports.gifPack.start(null) {
        val followUp = catchingFailures({
            val receipt = ExternalPackStaging.shared(appContext).receive(
                open = { appContext.contentResolver.openInputStream(uri) },
                installedName = { installedPackName(appContext, it) },
            )
            when (receipt) {
                is ExternalPackStaging.Receipt.Offered -> ExternalPackOffer(receipt.pending)
                is ExternalPackStaging.Receipt.Refused -> followUp { showGifPackImportResult(receipt.step.result) }
            }
        }) { e -> gifPackImportFailure(e) }
        ImportTracker.Outcome(null, followUp)
    }
    if (!started) {
        android.util.Log.w(SettingsActivity.TAG, "GIF pack operation already running; shared pack not read")
        showGifPackBusy()
    }
}

/** What an import of [found] would replace: an installed pack or a built-in language; null when it is new. */
private fun installedPackName(context: Context, found: PackInspection): String? {
    val id = found.id ?: return null
    return when (found.kind) {
        PackArchiveKind.GIF -> tribixbite.cleverkeys.gif.GifPackManager.getInstance(context)
            .getInstalledPacks().firstOrNull { it.packId == id }?.name
        PackArchiveKind.LANGUAGE -> replacedLanguage(
            code = id,
            installedName = tribixbite.cleverkeys.langpack.LanguagePackManager.getInstance(context)
                .getInstalledPacks().firstOrNull { it.code == id }?.name,
            bundled = tribixbite.cleverkeys.LanguageAvailability.isBundled(context, id),
            uiLocale = context.resources.configuration.locales[0],
        )
        PackArchiveKind.VOICE -> tribixbite.cleverkeys.stt.VoicePacks.manager(context)
            .run { installedPacks() + unsupportedPacks() }.firstOrNull { it.manifest.id == id }?.manifest?.name
        else -> null
    }
}

/**
 * The user confirmed [pending]: hand its copy to the importer the prompt named, without asking the
 * file again what it is. That importer validates it, and refuses a pack with another id than the
 * prompt's.
 */
internal fun SettingsActivity.confirmExternalPackImport(pending: PendingExternalPackImport) {
    when (pending.kind) {
        PackArchiveKind.GIF -> importConfirmedGifPack(pending)
        PackArchiveKind.LANGUAGE -> importLanguagePackFile(PackSource.Confirmed(pending))
        PackArchiveKind.VOICE -> importVoicePackFile(PackSource.Confirmed(pending))
        else -> pending.staged.close() // never pending: a file that is no pack is refused before the prompt
    }
}

/** Import the copy the user agreed to as the GIF pack [pending] names, then delete it. */
private fun SettingsActivity.importConfirmedGifPack(pending: PendingExternalPackImport) {
    val appContext = applicationContext
    val started = SettingsImports.gifPack.start(null) {
        var askAgain = false
        val followUp = try {
            catchingFailures({
                val result = tribixbite.cleverkeys.gif.GifPackManager.getInstance(appContext).importPack(
                    replaceExisting = pending.replacesName != null,
                    expectedPackId = pending.id,
                    askPreviewOnly = !pending.previewOnly,
                ) { pending.staged.open() }
                when (result) {
                    // Installed since the prompt, which called it new: say what it replaces now.
                    is GifPackImportResult.AlreadyInstalled -> {
                        askAgain = true
                        ExternalPackOffer(pending.copy(replacesName = result.name))
                    }
                    // Only known once it is unpacked: ask again, saying nothing in it can be sent.
                    is GifPackImportResult.PreviewOnly -> {
                        askAgain = true
                        ExternalPackOffer(pending.copy(previewOnly = true))
                    }
                    else -> followUp { showGifPackImportResult(result) }
                }
            }) { e -> gifPackImportFailure(e) }
        } finally {
            if (!askAgain) pending.staged.close()
        }
        ImportTracker.Outcome(null, followUp)
    }
    if (started) {
        gifImportStatus = GifImportStatus.Ok(getString(R.string.gif_importing))
    } else {
        pending.staged.close()
        android.util.Log.w(SettingsActivity.TAG, "GIF pack operation already running; ${pending.id} not imported")
        showGifPackBusy()
    }
}

/** Import [source] as a language pack, with the section that shows the progress open. */
private fun SettingsActivity.importLanguagePackFile(source: PackSource) {
    multiLangSectionExpanded = true
    performLanguagePackImport(source)
}

/** Import [source] as a voice pack. The voice import reports in its section only: open it. */
private fun SettingsActivity.importVoicePackFile(source: PackSource) {
    voiceSectionExpanded = true
    lifecycleScope.launch {
        delay(300)
        scrollToSetting(SettingsActivity.SCROLL_TO_VOICE_INPUT)
    }
    performVoicePackImport(this, source)
}

// GIF pack management methods

/**
 * Import a GIF pack ZIP. The import runs in [SettingsImports.gifPack], not this activity's scope:
 * a rotation used to cancel it between its writes, leaving rows without thumbnails or, on a
 * replace, the old pack removed and the new one missing, and then reported "Unknown error"
 * (pre-tag review 2026-11-25 S2). The result is shown by whichever Settings activity is in front
 * when it ends ([showGifPackImportResult]).
 *
 * The archive is classified first ([PackArchiveKind], reading only up to its manifest): a
 * language or voice pack is handed to its own import ([SharedPackStep]), and a ZIP no importer
 * reads is refused without being extracted (Pixel 8 Pro pass 2026-12-09).
 *
 * For a document the user picked; a pack from another app goes through [confirmExternalPackImport].
 * [expectedPackId] is the pack the user just agreed to replace: the document is read again for it,
 * and only that pack is imported. [askPreviewOnly] is false once the user agreed to a pack whose
 * GIFs cannot be sent.
 */
internal fun SettingsActivity.performGifPackImport(
    uri: Uri,
    replaceExisting: Boolean = false,
    expectedPackId: String? = null,
    askPreviewOnly: Boolean = true,
) {
    val appContext = applicationContext
    val started = SettingsImports.gifPack.start(null) {
        val followUp = catchingFailures({
            // A file that cannot be opened goes to the GIF importer, whose "cannot open" failure
            // already says so.
            val kind = if (expectedPackId != null) PackArchiveKind.GIF
                else appContext.contentResolver.openInputStream(uri)
                    ?.use { PackArchiveKind.classify(it) }
                    ?: PackArchiveKind.GIF
            val step = SharedPackStep.forKind(kind) {
                tribixbite.cleverkeys.gif.GifPackManager.getInstance(appContext)
                    .importPackFromUri(uri, replaceExisting, expectedPackId, askPreviewOnly)
            }
            when (step) {
                is SharedPackStep.Gif -> followUp { showGifPackImportResult(step.result, picked = uri) }
                is SharedPackStep.NotAPack -> followUp { showGifPackImportResult(step.result) }
                SharedPackStep.Language -> followUp {
                    gifImportStatus = null
                    importLanguagePackFile(PackSource.Picked(uri))
                }
                SharedPackStep.Voice -> followUp {
                    gifImportStatus = null
                    importVoicePackFile(PackSource.Picked(uri))
                }
            }
        }) { e -> gifPackImportFailure(e) }
        ImportTracker.Outcome(null, followUp)
    }
    if (started) {
        gifImportStatus = GifImportStatus.Ok(getString(R.string.gif_importing))
    } else {
        // A second pack (a share intent, most likely) while a pack import or removal runs: the
        // section shows the running one, whose result follows; this file was not imported.
        android.util.Log.w(SettingsActivity.TAG, "GIF pack operation already running; $uri not imported")
        showGifPackBusy()
    }
}

/**
 * Import the picked documents [uris], one after the other as one operation, so a rotation cuts
 * none of them. One file goes through [performGifPackImport], which can offer to replace an
 * installed pack; among several, an installed pack is only reported. Packs whose GIFs cannot be
 * sent are held back and asked about together at the end, unless [previewsAgreed]. [earlier] is
 * what a first round already reported, kept above this one's lines.
 */
internal fun SettingsActivity.performGifPackImports(
    uris: List<Uri>,
    previewsAgreed: Boolean = false,
    earlier: List<GifImportStatus> = emptyList(),
) {
    if (uris.isEmpty()) return
    if (uris.size == 1 && earlier.isEmpty()) {
        performGifPackImport(uris.single(), askPreviewOnly = !previewsAgreed)
        return
    }
    val appContext = applicationContext
    val started = SettingsImports.gifPack.start(null) {
        val followUp = catchingFailures({
            val results = uris.map { uri ->
                val result = importOneOfSeveral(appContext, uri, askPreviewOnly = !previewsAgreed)
                // Asking the provider for a name blocks: here, not in the follow-up.
                val file = if (result is GifPackImportResult.Error) appContext.documentDisplayName(uri) else ""
                PickedPackResult(uri, file, result)
            }
            followUp { showGifPackImportResults(results, earlier) }
        }) { e -> gifPackImportFailure(e) }
        ImportTracker.Outcome(null, followUp)
    }
    if (started) {
        gifImportStatus = GifImportStatus.Ok(getString(R.string.gif_importing))
    } else {
        android.util.Log.w(SettingsActivity.TAG, "GIF pack operation already running; ${uris.size} files not imported")
        showGifPackBusy()
    }
}

/** What became of the picked document [uri]; [file] is its name, looked up for a failure only. */
private class PickedPackResult(val uri: Uri, val file: String, val result: GifPackImportResult)

/**
 * Import [uri] as a GIF pack. A failure is its result, so the files after it are still imported; a
 * language or voice pack among several files is refused, its own import reports in another section.
 */
private suspend fun importOneOfSeveral(context: Context, uri: Uri, askPreviewOnly: Boolean): GifPackImportResult = try {
    val kind = context.contentResolver.openInputStream(uri)?.use { PackArchiveKind.classify(it) } ?: PackArchiveKind.GIF
    val step = SharedPackStep.forKind(kind) {
        tribixbite.cleverkeys.gif.GifPackManager.getInstance(context)
            .importPackFromUri(uri, askPreviewOnly = askPreviewOnly)
    }
    when (step) {
        is SharedPackStep.Gif -> step.result
        is SharedPackStep.NotAPack -> step.result
        SharedPackStep.Language, SharedPackStep.Voice ->
            GifPackImportResult.Error(PackImportFailure.InvalidMember(PackArchiveKind.MANIFEST_FILE))
    }
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    android.util.Log.e(SettingsActivity.TAG, "GIF pack import failed: $uri", e)
    GifPackImportResult.Error(PackImportFailure.fromException(e))
}

/** Show the [results] of several files under [earlier], and ask about the preview-only ones. */
private fun SettingsActivity.showGifPackImportResults(
    results: List<PickedPackResult>,
    earlier: List<GifImportStatus>,
) {
    val text = ResourcesResultText(resources)
    val (previews, finished) = results.partition { it.result is GifPackImportResult.PreviewOnly }
    val done = earlier + finished.map {
        val status = GifImportStatus.forImportResult(it.result, text)
        // Every other message names its pack; a failure among several must name its file.
        if (status is GifImportStatus.Failed) GifImportStatus.Failed("${it.file}: ${status.message}") else status
    }
    gifImportStatus = GifImportStatus.of(done)
    refreshInstalledGifPacks()
    if (previews.isNotEmpty()) {
        pendingGifPreviewImport = PendingGifPreviewImport(
            uris = previews.map { it.uri },
            names = previews.map { (it.result as GifPackImportResult.PreviewOnly).name },
            earlier = done,
        )
    }
}

/** The follow-up of a pack import (or the look into a shared pack) that threw [e]. */
private fun gifPackImportFailure(e: Exception): SettingsFollowUp {
    android.util.Log.e(SettingsActivity.TAG, "GIF pack import failed", e)
    return followUp {
        gifImportStatus = GifImportStatus.Failed(ioFailureText(e))
        Toast.makeText(
            this, getString(R.string.common_import_failed_detail, ioFailureText(e)), Toast.LENGTH_SHORT
        ).show()
    }
}

/** Another GIF pack import or removal is still running; this one was not started. */
private fun SettingsActivity.showGifPackBusy() {
    Toast.makeText(this, R.string.gif_pack_busy, Toast.LENGTH_LONG).show()
}

/**
 * The finished import's [result] on this (the current) Settings activity. [picked] is the document
 * it came from, when the user picked one: a pack already installed can then be replaced from it.
 */
private fun SettingsActivity.showGifPackImportResult(result: GifPackImportResult, picked: Uri? = null) {
    val _self = this
    if (result is GifPackImportResult.PreviewOnly && picked != null) {
        gifImportStatus = null
        pendingGifPreviewImport = PendingGifPreviewImport(listOf(picked), listOf(result.name))
        return
    }
    // ARC-075: ONE classification of the result, by variant, shared with the section.
    gifImportStatus = GifImportStatus.forImportResult(result, ResourcesResultText(resources))
    when (result) {
        is GifPackImportResult.Success -> {
            refreshInstalledGifPacks()
            Toast.makeText(
                _self,
                getString(R.string.gif_toast_pack_imported, result.name),
                Toast.LENGTH_SHORT
            ).show()
        }
        is GifPackImportResult.AlreadyInstalled -> {
            // Audit E-8: offer replace — previously AlreadyInstalled dead-ended in a
            // toast and the sole call site hardcoded replaceExisting=false, so the
            // replace path (the only way a rebuilt pack's rows — e.g. the #149 gid:
            // markers — can supersede the installed ones) was unreachable.
            // The prompt is DATA in the SettingsViewModel, rendered by the Settings content:
            // a platform dialog built here belonged to this activity and vanished on a rotation.
            if (picked != null) pendingGifReplace = PendingGifReplace(picked, result.packId, result.name)
        }
        // Asked about above; a shared pack is asked about by its own prompt.
        is GifPackImportResult.PreviewOnly -> Unit
        is GifPackImportResult.Error -> {
            android.util.Log.w(SettingsActivity.TAG, "GIF pack import refused: ${result.message}")
            Toast.makeText(
                _self,
                getString(R.string.common_import_failed_detail, gifImportStatus?.message.orEmpty()),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}

/**
 * Remove the installed pack [packId]. Like the import, it runs in [SettingsImports.gifPack], one
 * GIF pack operation at a time, and not in this activity's scope (Fable audit D3, 2026-11-26): a
 * rotation cut the removal there, and it could run beside an import of the same pack.
 */
internal fun SettingsActivity.performGifRemovePack(packId: String) {
    val appContext = applicationContext
    val started = SettingsImports.gifPack.start(null) {
        val followUp = catchingFailures({
            tribixbite.cleverkeys.gif.GifPackManager.getInstance(appContext).removePack(packId)
            val left = readGifPacks(appContext)
            followUp {
                showGifPacks(left)
                gifImportStatus = GifImportStatus.afterRemoval(
                    gifImportStatus, installedGifPacks.mapTo(HashSet()) { it.packId }
                )
                Toast.makeText(this, R.string.gif_toast_pack_removed, Toast.LENGTH_SHORT).show()
            }
        }) { e -> gifRemovalFailure(e) }
        ImportTracker.Outcome(null, followUp)
    }
    if (!started) {
        android.util.Log.w(SettingsActivity.TAG, "GIF pack operation already running; $packId not removed")
        showGifPackBusy()
    }
}

/**
 * Remove every pack and turn the GIF panel off, in [SettingsImports.gifPack] like
 * [performGifRemovePack]. The `gif_enabled` write is part of the work, so the panel is off even
 * when the follow-up is dropped (Settings left meanwhile).
 */
internal fun SettingsActivity.performGifRemoveAll() {
    val appContext = applicationContext
    // The starting activity's preferences: the work turns the panel off there itself.
    val gifPrefs = prefs
    val started = SettingsImports.gifPack.start(null) {
        val followUp = catchingFailures({
            tribixbite.cleverkeys.gif.GifPackManager.getInstance(appContext).removeAll()
            gifPrefs.edit().putBoolean("gif_enabled", false).apply()
            val left = readGifPacks(appContext)
            followUp {
                gifEnabled = false
                showGifPacks(left)
                gifImportStatus = null
                Toast.makeText(this, R.string.gif_toast_all_removed, Toast.LENGTH_SHORT).show()
            }
        }) { e -> gifRemovalFailure(e) }
        ImportTracker.Outcome(null, followUp)
    }
    if (!started) {
        android.util.Log.w(SettingsActivity.TAG, "GIF pack operation already running; packs not removed")
        showGifPackBusy()
    }
}

/** The follow-up of a GIF pack removal that threw [e]. */
private fun gifRemovalFailure(e: Exception): SettingsFollowUp {
    android.util.Log.e(SettingsActivity.TAG, "GIF pack removal failed", e)
    return followUp {
        Toast.makeText(
            this, getString(R.string.common_remove_failed_detail, ioFailureText(e)), Toast.LENGTH_SHORT
        ).show()
    }
}

/** The installed GIF packs and the storage they take, as the section shows them. */
internal class GifPackSnapshot(val packs: List<InstalledPackInfo>, val storageBytes: Long)

/** Read [GifPackSnapshot]: a database query and a walk over every stored GIF file. Off the main thread. */
@WorkerThread
private fun readGifPacks(context: Context): GifPackSnapshot = try {
    val manager = tribixbite.cleverkeys.gif.GifPackManager.getInstance(context)
    GifPackSnapshot(manager.getInstalledPacks(), manager.getTotalStorageUsed())
} catch (e: Exception) {
    android.util.Log.w(SettingsActivity.TAG, "Installed GIF packs not read", e)
    GifPackSnapshot(emptyList(), 0L)
}

/** Show [snapshot], read after the operation it follows: a refresh still running is older. */
private fun SettingsActivity.showGifPacks(snapshot: GifPackSnapshot) {
    gifPacksRefresh?.cancel()
    gifPacksRefresh = null
    installedGifPacks = snapshot.packs
    gifStorageUsed = snapshot.storageBytes
}

/** Read the installed packs in the background and show them; the last call wins. */
internal fun SettingsActivity.refreshInstalledGifPacks() {
    val appContext = applicationContext
    gifPacksRefresh?.cancel()
    gifPacksRefresh = lifecycleScope.launch {
        val snapshot = withContext(Dispatchers.IO) { readGifPacks(appContext) }
        installedGifPacks = snapshot.packs
        gifStorageUsed = snapshot.storageBytes
    }
}
