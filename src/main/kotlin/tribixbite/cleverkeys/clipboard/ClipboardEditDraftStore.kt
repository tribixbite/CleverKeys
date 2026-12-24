package tribixbite.cleverkeys.clipboard

import tribixbite.cleverkeys.ClipboardTab
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Disk copy of a suspended clipboard edit, so a draft also survives Android killing the keyboard
 * process while the keyboard is hidden (pure JVM; maintainer request 2026-11-29).
 *
 * Privacy decisions (documented in `.claude/skills/clipboard-panel-architecture/SKILL.md` Edit Mode):
 *  - A draft of a PRIVATE (#156 `is_private`) row is never written: [write] deletes any file
 *    instead. Its text stays in memory only, like the edit session itself, so it dies with the
 *    process. A private row's text already sits in the clipboard database, but a second plain
 *    copy outside it would outlive the row's own expiry and deletion rules.
 *  - The file lives in `noBackupFilesDir` (the caller picks it): excluded from Android's auto
 *    backup and device transfer, and never read by the app's own Backup & Restore, which exports
 *    database rows and preferences, not files. Drafts are therefore never in a backup.
 *  - Only the row identity, the text and the selection are stored, never the undo history.
 *  - It is deleted on Save, Cancel and whenever the draft is found to be gone (row deleted,
 *    expired, cleared, or its tab disabled). The clipboard service deletes it itself when it
 *    clears History or expires the draft's History row (audit 2026-12-02); anything else that
 *    removes the row while the draft sleeps is detected at the next pane opening, which deletes
 *    the file. The service also keeps the row from count/size pruning (`setEditDraftRow`).
 *
 * Format (version 1): magic, version, tab name, row id, opened text, full edited text, selection
 * start and end as offsets in the full text. Strings are a byte length + UTF-8 (DataOutput's
 * modified UTF is capped at 64 KiB; a paged entry is far larger). A file that does not parse is
 * deleted and reads as no draft.
 */
class ClipboardEditDraftStore(private val file: File) {

    /** What a draft keeps on disk: enough to reopen the editor on the same row, text and caret. */
    data class Persisted(
        val tab: ClipboardTab,
        val rowId: Long,
        val originalContent: String,
        val fullText: String,
        val selectionStart: Int,
        val selectionEnd: Int,
    ) {
        /**
         * The draft this persisted copy resumes as. A paged entry (the opened text does not fit
         * one page) gets a fresh [ClipboardEditPages.Session] re-split over the full text, on the
         * page holding the caret; otherwise the field holds the whole text, as the live editor
         * would. Never private: private drafts are not written.
         */
        fun toDraft(): ClipboardEditDraft {
            val start = selectionStart.coerceIn(0, fullText.length)
            val end = selectionEnd.coerceIn(0, fullText.length)
            if (!ClipboardEditPages.needsPaging(originalContent)) {
                return ClipboardEditDraft(tab, rowId, originalContent, false, fullText, start, end)
            }
            val session = ClipboardEditPages.Session(originalContent)
            val caret = session.restore(fullText, end)
            val page = session.pageText()
            // A selection that crosses a page boundary keeps only its caret end.
            val anchor = (start - session.pageStart).takeIf { it in 0..page.length } ?: caret
            return ClipboardEditDraft(tab, rowId, originalContent, false, page, anchor, caret, session)
        }
    }

    /** Write [draft], or delete the file when the draft is private (never persisted). */
    fun write(draft: Persisted?, isPrivate: Boolean) {
        if (draft == null || isPrivate) {
            clear()
            return
        }
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            DataOutputStream(tmp.outputStream().buffered()).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                out.writeString(draft.tab.name)
                out.writeLong(draft.rowId)
                out.writeString(draft.originalContent)
                out.writeString(draft.fullText)
                out.writeInt(draft.selectionStart)
                out.writeInt(draft.selectionEnd)
            }
            // rename() replaces the old draft atomically: a crash mid-write leaves the old one.
            if (!tmp.renameTo(file)) {
                tmp.delete()
                clear()
            }
        } catch (e: IOException) {
            // Storage unavailable (credential storage locked) or full: the draft stays in memory.
            clear()
        } catch (e: SecurityException) {
            clear()
        }
    }

    /** The persisted draft, or null when there is none or it does not parse (then it is deleted). */
    fun read(): Persisted? {
        if (!file.isFile) return null
        return try {
            val size = file.length()
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION) throw IOException("not a draft")
                val tab = ClipboardTab.valueOf(input.readString(size))
                val rowId = input.readLong()
                val original = input.readString(size)
                val full = input.readString(size)
                val start = input.readInt()
                val end = input.readInt()
                Persisted(tab, rowId, original, full, start, end)
            }
        } catch (e: IOException) {
            clear(); null
        } catch (e: IllegalArgumentException) {  // an unknown tab name
            clear(); null
        } catch (e: SecurityException) {
            null
        }
    }

    /**
     * Only the draft's tab and row id (null when there is none or it does not parse), without
     * reading its text: what the clipboard service needs to keep the row from being pruned and
     * to notice it is gone. A file that does not parse is left for [read] to delete.
     */
    fun readRow(): Pair<ClipboardTab, Long>? {
        if (!file.isFile) return null
        return try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION) return null
                val tab = ClipboardTab.valueOf(input.readString(file.length()))
                tab to input.readLong()
            }
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: SecurityException) {
            null
        }
    }

    /** Delete the persisted draft (no-op when there is none). */
    fun clear() {
        try {
            file.delete()
            File(file.parentFile, file.name + ".tmp").delete()
        } catch (e: SecurityException) {
            // Nothing else can be done; a later write replaces it.
        }
    }

    private fun DataOutputStream.writeString(s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    /** A length-prefixed UTF-8 string; a length beyond the file's size is corruption, not an allocation. */
    private fun DataInputStream.readString(fileSize: Long): String {
        val n = readInt()
        if (n < 0 || n > fileSize) throw IOException("bad string length $n")
        val bytes = ByteArray(n)
        readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    companion object {
        /** "CKED": CleverKeys edit draft. */
        private const val MAGIC = 0x434B4544
        private const val VERSION = 1

        /** File name inside `noBackupFilesDir`. */
        const val FILE_NAME = "clipboard_edit_draft.bin"

        /**
         * The one thread that writes and deletes the draft file, for the whole process: every
         * keyboard service instance has its own keeper, and the clipboard service deletes the
         * file too, so their operations must be in one queue (v2.0 audit M-37).
         */
        val ioExecutor: Executor by lazy {
            Executors.newSingleThreadExecutor { r -> Thread(r, "clipboard-edit-draft").apply { isDaemon = true } }
        }
    }
}

/**
 * Service-scoped keeper of the one suspended clipboard edit (owned by
 * [tribixbite.cleverkeys.ClipboardManager], which lives as long as the keyboard service), with
 * its optional disk copy ([store]). Main-thread confined; disk writes run in order on
 * [ioExecutor] from a snapshot taken on the calling thread, so the live session objects the
 * draft carries are never read off the main thread.
 *
 * The disk copy is read at most once per process, lazily, by the first [current] that finds no
 * draft in memory: any [keep] or [discard] before that means this process already knows better
 * than the file (and has replaced or deleted it).
 */
class ClipboardEditDraftKeeper(
    private val store: ClipboardEditDraftStore?,
    private val ioExecutor: Executor = ClipboardEditDraftStore.ioExecutor,
) {
    private var draft: ClipboardEditDraft? = null
    private var diskChecked = store == null

    /** Whether memory holds a private draft, the kind with no disk copy. */
    val holdsPrivateDraft: Boolean get() = draft?.isPrivate == true

    /** The suspended draft, reading the disk copy once per process if memory holds none. */
    fun current(): ClipboardEditDraft? {
        draft?.let { return it }
        if (!diskChecked) {
            diskChecked = true
            draft = store?.read()?.toDraft()
        }
        return draft
    }

    /** Hold [suspended] (replacing any older draft) and write its disk copy unless it is private. */
    fun keep(suspended: ClipboardEditDraft) {
        draft = suspended
        diskChecked = true
        val s = store ?: return
        // Snapshot now, on the main thread: the paged session is a live object.
        val (start, end) = suspended.fullSelection()
        val persisted = if (suspended.isPrivate) null else ClipboardEditDraftStore.Persisted(
            suspended.tab, suspended.rowId, suspended.originalContent, suspended.fullText(), start, end,
        )
        val private = suspended.isPrivate
        ioExecutor.execute { s.write(persisted, private) }
    }

    /** The draft ended (Save, Cancel, its row gone, its tab disabled): forget it everywhere. */
    fun discard() {
        draft = null
        diskChecked = true
        val s = store ?: return
        ioExecutor.execute { s.clear() }
    }
}
