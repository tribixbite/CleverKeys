package tribixbite.cleverkeys.ui.settings.io

import android.content.Context
import android.net.Uri
import tribixbite.cleverkeys.ClassifiedIoException
import tribixbite.cleverkeys.IoFailureReason
import tribixbite.cleverkeys.LanguageDisplayNames
import tribixbite.cleverkeys.PendingExternalPackImport
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.gif.GifPackManager
import tribixbite.cleverkeys.langpack.PackFiles
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.Locale

/**
 * Private copies of the pack ZIPs other apps hand to Settings.
 *
 * The user is asked about a pack and answers seconds later. The sender's `content:` URI can serve
 * other bytes each time it is opened, so asking about one read and importing another let a harmless
 * looking pack replace any installed one (audit 2026-12-25, H-1). The URI is therefore read once,
 * into a file here; the prompt describes that file and the importer reads that file.
 *
 * A copy lives until its [StagedPackFile] is closed: the prompt was dismissed or replaced by one for
 * another pack, Settings was left, or the import ended. Whatever is on disk and belongs to no open
 * one was left by a process that died, and [sweep] deletes it.
 *
 * Safe to use from any thread.
 *
 * @param maxBytes the largest ZIP copied. The largest importer accepts no more than this unpacked.
 */
internal class ExternalPackStaging(
    private val dir: File,
    private val maxBytes: Long = GifPackManager.MAX_PACK_BYTES,
    private val usableSpace: (File) -> Long = { it.usableSpace },
) {
    /** The copies in use. Also the lock: a sweep never sees a file that is not yet in here. */
    private val inUse = HashSet<File>()

    /** What a file from another app turned out to be. */
    sealed interface Receipt {
        /** A pack to ask the user about; its copy waits in [pending]. */
        data class Offered(val pending: PendingExternalPackImport) : Receipt

        /** No importer reads it; its copy is deleted. */
        data class Refused(val step: SharedPackStep.NotAPack) : Receipt
    }

    /**
     * Copy what [open] returns (called once) and say what it is. [installedName] names the installed
     * pack the found one would replace, or null.
     */
    fun receive(open: () -> InputStream?, installedName: (PackInspection) -> String?): Receipt {
        val staged = stage(open)
        var offered = false
        try {
            val found = staged.open().use { PackArchiveKind.inspect(it) }
            SharedPackStep.refusalOf(found.kind)?.let { return Receipt.Refused(it) }
            val id = checkNotNull(found.id) { "a ${found.kind} pack without an id" }
            val pending = PendingExternalPackImport(staged, found.kind, id, found.name, installedName(found))
            offered = true
            return Receipt.Offered(pending)
        } finally {
            if (!offered) staged.close()
        }
    }

    /** Copy what [open] returns into a new file here. Nothing is left behind when that fails. */
    fun stage(open: () -> InputStream?): StagedPackFile {
        sweep()
        val staged = synchronized(inUse) {
            dir.mkdirs()
            StagedPackFile(File(dir, "${System.nanoTime()}.zip").also { inUse += it }, this)
        }
        var complete = false
        try {
            val input = open() ?: throw FileNotFoundException("no stream for the shared pack")
            input.use { copy(it, staged.file) }
            complete = true
            return staged
        } finally {
            if (!complete) staged.close()
        }
    }

    /** Copy within [maxBytes], and without filling the phone: any app can send a file unasked. */
    private fun copy(input: InputStream, file: File) {
        val room = usableSpace(dir) - FREE_SPACE_MARGIN
        val limit = minOf(maxBytes, room)
        val fits = limit > 0 && file.outputStream().use { PackFiles.copyBounded(input, it, limit) }
        if (fits) return
        throw if (room < maxBytes) {
            ClassifiedIoException(IoFailureReason.OUT_OF_SPACE, "shared pack does not fit in $room bytes")
        } else {
            ClassifiedIoException(IoFailureReason.TOO_LARGE, "shared pack is over $maxBytes bytes")
        }
    }

    fun delete(file: File) {
        synchronized(inUse) {
            inUse -= file
            file.delete()
        }
    }

    /** Delete the copies nothing uses: a process that died left them. */
    fun sweep() {
        synchronized(inUse) {
            dir.listFiles()?.forEach { if (it !in inUse) it.delete() }
        }
    }

    companion object {
        /** Free space a copy leaves on the phone. */
        const val FREE_SPACE_MARGIN = 64L * 1024 * 1024

        private const val DIR_NAME = "external_packs"

        @Volatile
        private var instance: ExternalPackStaging? = null

        /** The process's one staging area: only it knows which copies are in use. */
        fun shared(context: Context): ExternalPackStaging = instance ?: synchronized(this) {
            instance ?: ExternalPackStaging(File(context.applicationContext.cacheDir, DIR_NAME)).also { instance = it }
        }
    }
}

/** One copy made by [ExternalPackStaging]; closing it deletes [file]. Safe to close twice. */
internal class StagedPackFile(val file: File, private val staging: ExternalPackStaging) : AutoCloseable {
    fun open(): InputStream = file.inputStream().buffered()

    override fun close() = staging.delete(file)
}

/**
 * The follow-up that asks about [pending]. When Settings is left before it runs, the tracker closes
 * it instead ([ImportTracker]), and the copy goes.
 */
internal class ExternalPackOffer(private val pending: PendingExternalPackImport) : (SettingsActivity) -> Unit, AutoCloseable {
    override fun invoke(activity: SettingsActivity) {
        activity.gifImportStatus = null
        activity.settingsViewModel.offerExternalPackImport(pending)
    }

    override fun close() = pending.staged.close()
}

/** What a language or voice pack import reads. Closed when the import is over, or never started. */
internal sealed interface PackSource : AutoCloseable {
    /** The id the manifest must carry, or null when the user was not told one. */
    val expectedId: String?

    fun open(context: Context): InputStream?

    /** A document the user picked in Settings. The pick is the consent, whatever pack it holds. */
    class Picked(private val uri: Uri) : PackSource {
        override val expectedId: String? get() = null
        override fun open(context: Context): InputStream? = context.contentResolver.openInputStream(uri)
        override fun close() = Unit
        override fun toString() = uri.toString()
    }

    /** The copy of another app's pack, which the user agreed to import as [pending] describes it. */
    class Confirmed(private val pending: PendingExternalPackImport) : PackSource {
        override val expectedId: String get() = pending.id
        override fun open(context: Context): InputStream = pending.staged.open()
        override fun close() = pending.staged.close()
        override fun toString() = "shared pack ${pending.id}"
    }
}

/**
 * What an import of a language pack for [code] takes the place of: the installed pack
 * ([installedName]) or the language's built-in dictionary, which an installed pack is loaded ahead
 * of; null when there is neither. With the code, because a pack's name is whatever its author wrote.
 */
internal fun replacedLanguage(code: String, installedName: String?, bundled: Boolean, uiLocale: Locale): String? {
    val replaced = installedName ?: if (bundled) LanguageDisplayNames.displayName(code, uiLocale) else return null
    return "$replaced ($code)"
}
