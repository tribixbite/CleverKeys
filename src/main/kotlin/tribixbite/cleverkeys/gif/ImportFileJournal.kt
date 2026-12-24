package tribixbite.cleverkeys.gif

import android.util.Log
import java.io.File
import java.io.IOException

/**
 * The files one GIF pack import has written, so that a refused import can take every one back:
 * a file that was not there is deleted, and one it replaced (the installed version's thumbnail)
 * is restored. The database half of an import is a transaction; this is the other half.
 *
 * Replaced files wait in [backupDir], which lies in the import's own temporary directory on the
 * same volume: they are renamed there, which needs no space, and go with it after a commit.
 */
internal class ImportFileJournal(private val backupDir: File) {

    /** [dest], and where its previous version is; null when there was none. */
    private class Written(val dest: File, val backup: File?)

    private val written = ArrayList<Written>()

    /** Copy [src] to [dest], replacing it. Throws when the copy fails; [rollback] still undoes it. */
    @Throws(IOException::class)
    fun copy(src: File, dest: File) {
        dest.parentFile?.mkdirs()
        if (dest.isFile) {
            backupDir.mkdirs()
            val backup = File(backupDir, written.size.toString())
            if (!dest.renameTo(backup)) dest.copyTo(backup)
            written += Written(dest, backup)
        } else if (!dest.exists()) {
            written += Written(dest, null)
        }
        src.copyTo(dest, overwrite = true)
    }

    /** Undo every [copy], the last one first. */
    fun rollback() {
        for (file in written.asReversed()) {
            file.dest.delete()
            val backup = file.backup
            if (backup == null) {
                file.dest.parentFile?.delete() // the partition directory, if that emptied it
            } else if (!backup.renameTo(file.dest)) {
                try {
                    backup.copyTo(file.dest, overwrite = true)
                } catch (e: IOException) {
                    Log.w("GifPackManager", "Could not restore ${file.dest.name}: ${e.message}")
                }
            }
        }
        written.clear()
    }
}
