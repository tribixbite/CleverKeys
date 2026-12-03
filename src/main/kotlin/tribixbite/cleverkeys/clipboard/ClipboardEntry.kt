package tribixbite.cleverkeys

import android.content.Context
import android.content.res.Resources
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Data class representing a clipboard entry with content and timestamp.
 * v4 adds media support: mimeType, thumbnailBlob, mediaPath for non-text content.
 */
class ClipboardEntry(
    @JvmField val content: String,
    @JvmField val timestamp: Long, // Unix timestamp in milliseconds
    @JvmField val mimeType: String = MIME_TEXT_PLAIN,
    @JvmField val thumbnailBlob: ByteArray? = null,
    @JvmField val mediaPath: String? = null,
    // Optional fields carried from pinned_entries/todo_entries tables for view rendering.
    // Defaults preserve backward compat — history entries get emptyList() + null.
    @JvmField val tags: List<String> = emptyList(),
    @JvmField val todoStatus: String? = null,
    // #156: private-copy marker. isPrivate → 🔒 badge + confirm-before-OS-clipboard.
    // sourcePackage → provenance line ("via <app>" / "direct launch"). Defaults preserve compat.
    @JvmField val isPrivate: Boolean = false,
    @JvmField val sourcePackage: String? = null,
    @JvmField val rowId: Long = 0,
    @JvmField val sizeBytes: Long = ClipboardSizePolicy.utf8Bytes(content) + (thumbnailBlob?.size ?: 0)
) {
    /** Immutable IO-enriched copy; payload size excludes SQLite overhead and shared-file accounting. */
    fun withSizeBytes(bytes: Long) = ClipboardEntry(content, timestamp, mimeType, thumbnailBlob,
        mediaPath, tags, todoStatus, isPrivate, sourcePackage, rowId, bytes)

    /** Whether this entry contains non-text media (image, video, PDF, etc.) */
    val isMedia: Boolean get() = mimeType != MIME_TEXT_PLAIN

    /** Whether this entry is an image (JPEG, PNG, WebP, GIF, etc.) */
    val isImage: Boolean get() = mimeType.startsWith("image/")

    /** Whether this entry is a video */
    val isVideo: Boolean get() = mimeType.startsWith("video/")

    /** Whether this entry is a PDF document */
    val isPdf: Boolean get() = mimeType == "application/pdf"

    /** Whether this entry has a renderable thumbnail */
    val hasThumbnail: Boolean get() = thumbnailBlob != null
    /** Age of this entry as a locale-free value; resolve with [RelativeTime.format]. */
    fun relativeTime(): RelativeTime = RelativeTime.of(timestamp)

    /** Localized relative age (e.g. "2h ago", "Yesterday"), shown after the entry text. */
    fun getRelativeTime(resources: Resources): String = relativeTime().format(resources)

    /**
     * Format timestamp as date string (e.g., "Nov 12")
     */
    fun formatDate(): String {
        return dateFormat().format(Date(timestamp))
    }

    /** Shared row metadata for text, media and todo rendering. */
    fun metadataText(context: Context): String = "\u00A0\u00B7\u00A0" +
        getRelativeTime(context.resources).replace(' ', '\u00A0') + "\u00A0\u00B7\u00A0" +
        android.text.format.Formatter.formatShortFileSize(context, sizeBytes).replace(' ', '\u00A0')

    /**
     * Row text: [shown] (the bounded preview of [content] a row binds, see
     * `ClipboardPreviewPolicy`; never the full text of a huge entry) followed by the dimmed
     * metadata suffix, and, when given, a dimmed [note] on its own line.
     * Uses SpannableStringBuilder to avoid intermediate String allocation.
     * Color is cached to avoid repeated resource lookups.
     */
    fun getFormattedText(context: Context, shown: String = content, note: String? = null): Spannable {
        // Use non-breaking spaces (\u00A0) so the time suffix never wraps mid-unit
        val timeStr = metadataText(context)
        val spannable = SpannableStringBuilder(shown).append(timeStr)
        spannable.setSpan(
            ForegroundColorSpan(getSecondaryColor(context)),
            shown.length,
            shown.length + timeStr.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        appendNote(spannable, note, getSecondaryColor(context))
        return spannable
    }

    /**
     * To-do row text: status [prefix], [shown] (struck through when completed), the metadata
     * suffix and an optional [note], the suffix and note in [metaColor] (resolved by the caller
     * from the active theme, only when this is built).
     */
    fun getFormattedTodoText(
        context: Context,
        prefix: String,
        shown: String,
        note: String?,
        metaColor: () -> Int,
    ): Spannable {
        val timeStr = metadataText(context)
        val spannable = SpannableStringBuilder(prefix).append(shown).append(timeStr)
        val contentEnd = prefix.length + shown.length
        if (todoStatus == TodoEntry.STATUS_COMPLETED) {
            spannable.setSpan(
                android.text.style.StrikethroughSpan(),
                prefix.length,
                contentEnd,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        val color = metaColor()
        spannable.setSpan(
            ForegroundColorSpan(color),
            contentEnd,
            spannable.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        appendNote(spannable, note, color)
        return spannable
    }

    companion object {
        const val MIME_TEXT_PLAIN = "text/plain"

        /** Appends [note] on a new line in [color]; no-op for null. */
        private fun appendNote(spannable: SpannableStringBuilder, note: String?, color: Int) {
            if (note == null) return
            val start = spannable.length
            spannable.append('\n').append(note)
            spannable.setSpan(ForegroundColorSpan(color), start, spannable.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        // Built per call so the user's current default locale is honored even
        // after a runtime locale change (SimpleDateFormat is not thread-safe, so
        // a fresh instance also avoids sharing mutable state across threads).
        internal fun dateFormat() = SimpleDateFormat("MMM d", Locale.getDefault())

        // Cache the secondary text color to avoid per-call resource lookups
        private var cachedSecondaryColor: Int? = null

        private fun getSecondaryColor(context: Context): Int {
            return cachedSecondaryColor ?: ContextCompat.getColor(
                context, android.R.color.secondary_text_dark
            ).also { cachedSecondaryColor = it }
        }
    }
}

/**
 * Relative age of a clipboard / pinned / todo entry, shared by [ClipboardEntry], [PinnedEntry]
 * and [TodoEntry] (which previously each carried a copy of the same English-only formatter).
 *
 * The bucketing is pure and locale-free so it can be asserted without resources; [format]
 * resolves the user-facing text from string/plural resources in the app locale. Buckets:
 * under 60 s → [JustNow]; under 60 min → [MinutesAgo]; under 24 h → [HoursAgo];
 * exactly one whole day → [Yesterday]; under 7 days → [DaysAgo]; otherwise [OnDate].
 */
sealed class RelativeTime {
    object JustNow : RelativeTime()
    data class MinutesAgo(val minutes: Int) : RelativeTime()
    data class HoursAgo(val hours: Int) : RelativeTime()
    object Yesterday : RelativeTime()
    data class DaysAgo(val days: Int) : RelativeTime()

    /** Seven days or older: shown as a short date ("MMM d" in the default locale). */
    data class OnDate(val timestamp: Long) : RelativeTime()

    /** Localized display text for this age. */
    fun format(resources: Resources): String = when (this) {
        JustNow -> resources.getString(R.string.clipboard_time_just_now)
        is MinutesAgo -> resources.getQuantityString(R.plurals.clipboard_time_minutes_ago, minutes, minutes)
        is HoursAgo -> resources.getQuantityString(R.plurals.clipboard_time_hours_ago, hours, hours)
        Yesterday -> resources.getString(R.string.clipboard_time_yesterday)
        is DaysAgo -> resources.getQuantityString(R.plurals.clipboard_time_days_ago, days, days)
        is OnDate -> ClipboardEntry.dateFormat().format(Date(timestamp))
    }

    companion object {
        /** Bucket the age of [timestamp] (epoch millis) relative to [now]. */
        fun of(timestamp: Long, now: Long = System.currentTimeMillis()): RelativeTime {
            val seconds = (now - timestamp) / 1000
            val minutes = seconds / 60
            val hours = minutes / 60
            val days = hours / 24
            return when {
                seconds < 60 -> JustNow
                minutes < 60 -> MinutesAgo(minutes.toInt())
                hours < 24 -> HoursAgo(hours.toInt())
                days == 1L -> Yesterday
                days < 7 -> DaysAgo(days.toInt())
                else -> OnDate(timestamp)
            }
        }
    }
}

/** Allocation-free UTF-8 payload sizing, including Java's one-byte replacement for lone surrogates. */
object ClipboardSizePolicy {
    /**
     * Largest text a stored clipping may hold, in UTF-8 bytes: the top of the per-clipping
     * capture cap (`clipboard_max_item_size_kb`, [SettingsRanges.CLIPBOARD_MAX_ITEM_SIZE_KB]).
     * Capture, edit and merge already stop at the user's cap; an import is held to this ceiling
     * (Fable audit H3, 2026-11-28), so it never brings back a row the app could not have stored.
     */
    val MAX_STORED_ITEM_BYTES: Long = SettingsRanges.CLIPBOARD_MAX_ITEM_SIZE_KB.last * 1024L

    /**
     * Largest tags JSON an imported Pinned/To-do row may hold. Tags are short labels (a real
     * list is well under 1 KB); the cap exists so content plus tags plus a thumbnail always fits
     * [MAX_READ_ROW_BYTES], which a second 1 MiB column would not.
     */
    const val MAX_STORED_TAGS_BYTES: Long = 256L * 1024L

    /**
     * Read budget for one row's large columns (content + tags + thumbnail) in a SQLite cursor.
     * Android's CursorWindow holds 2 MiB and a row that does not fit throws on read; the readers
     * leave out (and log) a row over this budget instead of letting it end the read. Every row the
     * app can store fits: [MAX_STORED_ITEM_BYTES] + [MAX_STORED_TAGS_BYTES] + a 10 KB thumbnail.
     */
    val MAX_READ_ROW_BYTES: Long = MAX_STORED_ITEM_BYTES + MAX_STORED_TAGS_BYTES + 64L * 1024L

    /**
     * Whether an imported entry is too large to store: [content] or [tags] (the raw tags JSON,
     * null for History rows) over its cap, counted in UTF-8 bytes. The import skips and counts it.
     */
    fun importTooLarge(content: String, tags: String?): Boolean =
        utf8Bytes(content) > MAX_STORED_ITEM_BYTES || (tags != null && utf8Bytes(tags) > MAX_STORED_TAGS_BYTES)

    fun utf8Bytes(text: String): Long {
        var bytes = 0L
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            bytes += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                c.isHighSurrogate() && i < text.length && text[i].isLowSurrogate() -> { i++; 4 }
                c.isSurrogate() -> 1
                else -> 3
            }
        }
        return bytes
    }

    /** Inclusive bounds; null maximum means unlimited. */
    fun matches(bytes: Long, minimum: Long, maximum: Long?): Boolean =
        bytes >= minimum && (maximum == null || bytes <= maximum)

    /**
     * The History rows a total-size limit removes. [newestFirst] holds (row id, bytes) from the
     * newest clipping to the oldest: the newest stay while their running total fits in
     * [maxBytes], and every row from the first one that does not fit is removed, so an older
     * small row never outlives a newer one. `ClipboardDatabase.applySizeLimitBytes` used to walk
     * the rows oldest-first and remove the NEWEST once the budget was spent: with the history
     * full, each new copy was deleted as soon as it was stored (Pixel 2026-11-24: 159 of its
     * newest clippings went after a restore of older backups).
     *
     * The newest row is never removed, even when it alone is larger than [maxBytes]: it is the
     * clipping just copied, and removing it emptied the whole History, itself included (pre-tag
     * review 2026-11-25, S1). That matches the count limit, which always keeps at least the
     * newest row. Everything older goes in that case, since nothing else fits beside it. Refusing
     * an oversized text clip at copy time is the job of the per-clipping cap
     * (`clipboard_max_item_size_kb`, when set); this budget only decides which older rows stay.
     *
     * [keepRowId] (0 = none) is kept the same way, whatever its age: the row being edited.
     */
    fun idsOverSizeBudget(newestFirst: List<Pair<Long, Long>>, maxBytes: Long, keepRowId: Long = 0): List<Long> {
        // Always kept: the newest clipping and [keepRowId] (the row the inline editor has open or
        // a suspended draft holds; audit 2026-12-02). Their bytes count first; every other row
        // stays, newest first, while the total fits, and from the first that does not, all go.
        val newestId = newestFirst.firstOrNull()?.first ?: return emptyList()
        fun alwaysKept(id: Long) = id == newestId || (keepRowId > 0 && id == keepRowId)
        var total = newestFirst.sumOf { (id, bytes) -> if (alwaysKept(id)) bytes else 0L }
        var over = false
        val removed = mutableListOf<Long>()
        for ((id, bytes) in newestFirst) {
            if (alwaysKept(id)) continue
            if (!over) {
                total += bytes
                over = total > maxBytes
            }
            if (over) removed += id
        }
        return removed
    }
}

/** Frozen confirmation scope: current tab, ALL matching pages, never a live query. */
data class ClipboardDeleteSnapshot(val tab: ClipboardTab, val entries: List<ClipboardEntry>) {
    val totalBytes: Long get() = entries.sumOf { it.sizeBytes }
}
