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
    fun isValid(pattern: String): Boolean = printers(pattern).any()

    /** The current time in [pattern] and the system's language and time zone; null if it does not format. */
    fun format(pattern: String): String? = firstPrinted(printers(pattern))

    /**
     * What the first of [printers] that does not fail prints. A pattern `java.time` reads can still
     * fail on the value (`pH`, a width of one, at 10 o'clock; `DD` past day 99 on Android 8 to 11),
     * and the older formatter may then print it.
     */
    internal fun firstPrinted(printers: Sequence<() -> String>): String? = printers.firstNotNullOfOrNull {
        try {
            it()
        } catch (e: RuntimeException) {
            null
        }
    }

    /** What types the current time in [pattern]: one entry per formatter that reads it, `java.time` first. */
    @SuppressLint("NewApi") // the java.time branch runs only where java.time exists
    private fun printers(pattern: String): Sequence<() -> String> = sequence {
        if (pattern.isBlank()) return@sequence
        if (javaTimeAvailable) {
            reading { DateTimeFormatter.ofPattern(pattern, Locale.getDefault()) }?.let { formatter ->
                // With its zone: a LocalDateTime cannot print `z`, `Z` or `XXX`.
                yield { ZonedDateTime.now().format(formatter) }
            }
        }
        reading { SimpleDateFormat(pattern, Locale.getDefault()) }?.let { formatter ->
            yield { formatter.format(Date()) }
        }
    }

    /** The formatter [compile] makes, or null when its pattern is not one it reads. */
    private inline fun <T : Any> reading(compile: () -> T): T? = try {
        compile()
    } catch (e: IllegalArgumentException) {
        null
    }
}
