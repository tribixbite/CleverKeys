package tribixbite.cleverkeys.clipboard

/**
 * Pure policy helpers for the SwiftKey-style clipboard paste pill shown on the suggestion bar
 * when the keyboard opens with recently copied text.
 */
object ClipboardSuggestionPolicy {

    /** Internal SharedPreferences key for toggling the suggestion bar clipboard paste chip. */
    const val PREF_CLIPBOARD_CHIP = "suggestion_bar_clipboard_chip"

    /** Enabled by default for immediate SwiftKey-style quick paste access. */
    const val DEFAULT_ENABLED = true

    /** Only surface clips copied within the last 30 minutes (when a timestamp is available). */
    const val MAX_CLIP_AGE_MS = 30L * 60L * 1000L

    /** Maximum preview characters shown inside the pill before truncating with `…`. */
    const val MAX_PREVIEW_CHARS = 38

    /** Collapse whitespace/newlines into single spaces and truncate cleanly for a single-line pill. */
    fun formatPreview(raw: String?, maxChars: Int = MAX_PREVIEW_CHARS): String? {
        if (raw.isNullOrBlank()) return null
        val collapsed = raw.trim().replace(WHITESPACE_RUN, " ")
        if (collapsed.isEmpty()) return null
        return if (collapsed.length <= maxChars) {
            collapsed
        } else {
            collapsed.take(maxChars - 1).trimEnd() + "…"
        }
    }

    /** Lightweight dedupe key that avoids retaining raw clipboard text in service state. */
    fun clipKey(text: String, timestampMs: Long): String =
        "${text.hashCode()}:${text.length}:$timestampMs"

    /**
     * Decide whether the clipboard paste pill should appear when the keyboard opens.
     *
     * Refuses password fields, sensitive clips (`EXTRA_IS_SENSITIVE`), blank text, clips older
     * than [MAX_CLIP_AGE_MS] (when [timestampMs] > 0), and clips already pasted or dismissed.
     */
    fun shouldShow(
        rawText: String?,
        isSensitive: Boolean,
        isPasswordField: Boolean,
        chipEnabled: Boolean,
        timestampMs: Long,
        nowMs: Long,
        dismissedKey: String?,
    ): Boolean {
        if (!chipEnabled || isPasswordField || isSensitive) return false
        if (rawText.isNullOrBlank()) return false
        if (timestampMs > 0L && nowMs > timestampMs && (nowMs - timestampMs) > MAX_CLIP_AGE_MS) {
            return false
        }
        val key = clipKey(rawText, timestampMs)
        return key != dismissedKey
    }

    private val WHITESPACE_RUN = Regex("\\s+")
}
