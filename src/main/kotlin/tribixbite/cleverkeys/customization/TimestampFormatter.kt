package tribixbite.cleverkeys.customization

import android.annotation.SuppressLint
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import java.text.SimpleDateFormat
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/**
 * The one reader of timestamp patterns: timestamp keys, custom short swipes, their editor's preview
 * and the check before a pattern is saved all go through here, so what a user sees and saves is
 * what gets typed (audit 2026-12-24 M-45).
 *
 * Patterns are [DateTimeFormatter]'s, as in layout files. [SimpleDateFormat] is the fallback for a
 * pattern only it knows, and the only formatter below Android 8, which has no `java.time`. The two
 * read a few letters differently: docs/specs/timestamp-keys.md, "The two formatters".
 */
object TimestampFormatter {

    /**
     * Whether `java.time` exists. Asked of the class loader rather than `SDK_INT`, so that the pure
     * JVM tests, which have no `android.os.Build`, can use the callers; a test sets it to run the
     * other branch.
     */
    @get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.O)
    internal var javaTimeAvailable: Boolean = try {
        Class.forName("java.time.format.DateTimeFormatter")
        true
    } catch (e: ClassNotFoundException) {
        false
    }

    /** Whether [pattern] is not blank and one of the formatters can read it. */
    fun isValid(pattern: String): Boolean = compile(pattern) != null

    /** The current time in [pattern] and the system's language and time zone; null if it does not format. */
    fun format(pattern: String): String? = try {
        compile(pattern)?.invoke()
    } catch (e: RuntimeException) {
        // A readable pattern can still fail on the value: `pH`, a width of one, at 10 o'clock.
        null
    }

    /** What types the current time in [pattern], or null when neither formatter reads it. */
    @SuppressLint("NewApi") // the java.time branch runs only where java.time exists
    private fun compile(pattern: String): (() -> String)? {
        if (pattern.isBlank()) return null
        if (javaTimeAvailable) {
            try {
                val formatter = DateTimeFormatter.ofPattern(pattern, Locale.getDefault())
                // With its zone: a LocalDateTime cannot print `z`, `Z` or `XXX`.
                return { ZonedDateTime.now().format(formatter) }
            } catch (e: IllegalArgumentException) {
                // Not a java.time pattern; it may be an older one.
            }
        }
        return try {
            val formatter = SimpleDateFormat(pattern, Locale.getDefault())
            ({ formatter.format(Date()) })
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
