package tribixbite.cleverkeys

import android.content.res.Resources
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

/**
 * The age shown after every clipboard, pinned and to-do row ("just now", "5m ago", "Yesterday",
 * "Nov 12"). Coverage baseline 2026-12-02: [RelativeTime.of] and [RelativeTime.format] were
 * executed by no JVM test, though all three row types render through them.
 *
 * [RelativeTime.of] is called with an explicit `now`, so every bucket edge is exact. `format`
 * runs against a Resources mock that answers with the NAME of the resource it was asked for and
 * the quantity, so each assertion reads as "this age shows that string with that count".
 */
class ClipboardRelativeTimeTest {

    private val now = 1_700_000_000_000L
    private val second = 1_000L
    private val minute = 60 * second
    private val hour = 60 * minute
    private val day = 24 * hour

    private lateinit var savedLocale: Locale
    private lateinit var savedZone: TimeZone
    private lateinit var resources: Resources

    /** `R.string` / `R.plurals` field names by id, so a failure names the string, not a number. */
    private val resourceNames: Map<Int, String> =
        (R.string::class.java.fields.asSequence() + R.plurals::class.java.fields.asSequence())
            .filter { it.name.startsWith("clipboard_time_") }
            .associate { it.getInt(null) to it.name }

    @Before
    fun setup() {
        savedLocale = Locale.getDefault()
        savedZone = TimeZone.getDefault()
        // The date bucket formats in the default locale and zone; pin both so "Jan 1" is exact.
        Locale.setDefault(Locale.US)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

        resources = mockk()
        every { resources.getString(any()) } answers { resourceNames.getValue(firstArg()) }
        every { resources.getQuantityString(any(), any(), *anyVararg()) } answers {
            val formatArgs = args.drop(2).flatMap { (it as? Array<*>)?.toList() ?: listOf(it) }
            "${resourceNames.getValue(firstArg())} quantity=${secondArg<Int>()} args=$formatArgs"
        }
    }

    @After
    fun teardown() {
        Locale.setDefault(savedLocale)
        TimeZone.setDefault(savedZone)
        unmockkAll()
    }

    private fun age(millis: Long) = RelativeTime.of(now - millis, now)

    @Test
    fun `under a minute is just now, and so is a timestamp from the future`() {
        assertEquals(RelativeTime.JustNow, age(0))
        assertEquals(RelativeTime.JustNow, age(59 * second + 999))
        // A restored backup or a clock set back can leave a row newer than the clock.
        assertEquals(RelativeTime.JustNow, age(-3 * hour))
    }

    @Test
    fun `minutes run from one to fifty-nine`() {
        assertEquals(RelativeTime.MinutesAgo(1), age(minute))
        assertEquals(RelativeTime.MinutesAgo(1), age(2 * minute - 1))
        assertEquals(RelativeTime.MinutesAgo(59), age(hour - 1))
    }

    @Test
    fun `hours run from one to twenty-three`() {
        assertEquals("exactly sixty minutes is an hour, not 60m", RelativeTime.HoursAgo(1), age(hour))
        assertEquals(RelativeTime.HoursAgo(23), age(day - 1))
    }

    @Test
    fun `one whole day is Yesterday, two to six are days, a week is a date`() {
        assertEquals(RelativeTime.Yesterday, age(day))
        assertEquals(RelativeTime.Yesterday, age(2 * day - 1))
        assertEquals(RelativeTime.DaysAgo(2), age(2 * day))
        assertEquals(RelativeTime.DaysAgo(6), age(7 * day - 1))
        assertEquals(RelativeTime.OnDate(now - 7 * day), age(7 * day))
        assertEquals(RelativeTime.OnDate(0L), RelativeTime.of(0L, now))
    }

    @Test
    fun `each age shows its own string, with the count as both plural quantity and argument`() {
        assertEquals("clipboard_time_just_now", RelativeTime.JustNow.format(resources))
        assertEquals("clipboard_time_yesterday", RelativeTime.Yesterday.format(resources))
        assertEquals(
            "clipboard_time_minutes_ago quantity=5 args=[5]",
            RelativeTime.MinutesAgo(5).format(resources),
        )
        assertEquals(
            "clipboard_time_hours_ago quantity=1 args=[1]",
            RelativeTime.HoursAgo(1).format(resources),
        )
        assertEquals(
            "clipboard_time_days_ago quantity=6 args=[6]",
            RelativeTime.DaysAgo(6).format(resources),
        )
    }

    @Test
    fun `a week-old entry shows its month and day`() {
        // 1970-01-01T00:00Z and 2023-11-14T22:13:20Z, in the pinned US locale and UTC zone.
        assertEquals("Jan 1", RelativeTime.OnDate(0L).format(resources))
        assertEquals("Nov 14", RelativeTime.OnDate(now).format(resources))
        assertEquals("Nov 14", ClipboardEntry("text", now).formatDate())
    }

    @Test
    fun `a clipboard entry reports the age of its own timestamp against the clock`() {
        // One minute past three hours: stays in the 3 h bucket however slowly the test runs.
        val entry = ClipboardEntry("copied text", System.currentTimeMillis() - 3 * hour - minute)

        assertEquals(RelativeTime.HoursAgo(3), entry.relativeTime())
        assertEquals("clipboard_time_hours_ago quantity=3 args=[3]", entry.getRelativeTime(resources))
    }
}
