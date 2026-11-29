package tribixbite.cleverkeys.backup

import androidx.annotation.StringRes
import tribixbite.cleverkeys.R

/**
 * A part of an export that could be left out because it could not be read (pre-tag Fable audit
 * 2026-11-28, LOW): the export results list them so the result dialog and the headless toast say
 * what is missing instead of reporting a complete backup.
 *
 * @property labelRes the section's name in the "not in this backup" line
 */
enum class BackupSection(@StringRes val labelRes: Int) {
    /** The clipboard history JSON (an unreadable database, or too large to build in memory). */
    CLIPBOARD(R.string.backup_section_label_clipboard),

    /** The clipboard media files (their references could not be listed). */
    CLIPBOARD_MEDIA(R.string.backup_section_label_clipboard_media),

    /** Learned n-grams or vocabulary (one of the learned stores could not be exported). */
    LEARNED_DATA(R.string.backup_section_label_learned_data),
}
