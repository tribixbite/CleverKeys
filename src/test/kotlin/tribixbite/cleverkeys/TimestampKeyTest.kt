package tribixbite.cleverkeys

import android.os.Build
import android.os.Handler
import android.util.Log
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.customization.TimestampFormatter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The timestamp keys (`timestamp_date`, `timestamp_iso`, …) type the current date or time in
 * the key's pattern; a pattern the formatter rejects (a hand-written custom key) types the
 * pattern itself instead of nothing (audit 2026-12-09 row 35, `KeyEventHandler.handleTimestampKey`).
 *
 * Driven through `key_up` with a scripted editor, on both of the handler's branches: java.time
 * (API 26+) and the SimpleDateFormat fallback.
 */
class TimestampKeyTest {

    private val text = StringBuilder()
    private lateinit var handler: KeyEventHandler

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        mockkObject(Config.Companion)
        every { Config.globalConfig() } returns mockk(relaxed = true)

        val conn = mockk<InputConnection>(relaxed = true)
        every { conn.getTextBeforeCursor(any(), any()) } answers { text.takeLast(firstArg<Int>()).toString() }
        every { conn.commitText(any(), any()) } answers { text.append(firstArg<CharSequence>()); true }

        val recv = mockk<KeyEventHandler.IReceiver>(relaxed = true)
        every { recv.getHandler() } returns mockk<Handler>(relaxed = true)
        every { recv.getCurrentInputConnection() } returns conn
        every { recv.takeOwedTrailingSpace() } returns null
        every { recv.getCurrentEditorInfo() } returns mockk<android.view.inputmethod.EditorInfo>(relaxed = true).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        handler = KeyEventHandler(recv)
    }

    @After
    fun tearDown() {
        TimestampFormatter.javaTimeAvailable = true
        unmockkAll()
    }

    /** java.time came with Android 8 (API 26). */
    private fun onApi(level: Int) {
        TimestampFormatter.javaTimeAvailable = level >= Build.VERSION_CODES.O
    }

    private fun press(pattern: String) {
        handler.key_up(KeyValue.makeTimestampKey("T", pattern), Pointers.Modifiers.EMPTY, false)
    }

    /** Presses a key of [pattern] and checks the text is the time formatted around the press. */
    private fun assertTypesTheTime(pattern: String, branch: String) {
        val formatter = DateTimeFormatter.ofPattern(pattern)
        val before = LocalDateTime.now().format(formatter)
        press(pattern)
        val after = LocalDateTime.now().format(formatter)
        assertWithMessage("$branch: the key for \"$pattern\" types the current time")
            .that(text.toString()).isIn(setOf(before, after))
        text.setLength(0)
    }

    @Test
    fun aTimestampKeyTypesTheCurrentTimeWithJavaTime() {
        onApi(Build.VERSION_CODES.O)
        assertTypesTheTime("yyyy-MM-dd", "API 26+")
        assertTypesTheTime("yyyy-MM-dd'T'HH:mm", "API 26+")
    }

    @Test
    fun aTimestampKeyTypesTheCurrentTimeWithTheOldFormatter() {
        onApi(Build.VERSION_CODES.N_MR1)
        assertTypesTheTime("yyyy-MM-dd", "API < 26")
        assertTypesTheTime("yyyy-MM-dd'T'HH:mm", "API < 26")
    }

    @Test
    fun aPatternTheFormatterRejectsTypesThePatternItself() {
        // An unterminated quote is invalid for both DateTimeFormatter and SimpleDateFormat.
        val bad = "yyyy 'oops"
        for (sdk in intArrayOf(Build.VERSION_CODES.O, Build.VERSION_CODES.N_MR1)) {
            onApi(sdk)
            press(bad)
            assertWithMessage("API $sdk: the rejected pattern is typed as written").that(text.toString()).isEqualTo(bad)
            text.setLength(0)
        }
    }

    /**
     * Audit 2026-12-24 M-45: java.time was given a time without a zone, so a pattern with a zone
     * letter failed and the key typed the pattern itself, while a custom short swipe with the
     * same pattern typed the time.
     */
    @Test
    fun timezonePatternsFormatIdenticallyOnApi26PlusAndMatchShortSwipeExecutor() {
        val zone = java.util.TimeZone.getDefault()
        try {
            for (id in listOf("Europe/Berlin", "America/New_York", "UTC")) {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(id))
                for (pattern in listOf("yyyy-MM-dd HH:mm z", "HH:mm Z", "yyyy-MM-dd'T'HH:mmXXX")) {
                    onApi(Build.VERSION_CODES.O)
                    val swipe = tribixbite.cleverkeys.customization.CustomShortSwipeExecutor
                    val before = swipe.formatTimestamp(pattern)
                    press(pattern)
                    val after = swipe.formatTimestamp(pattern)
                    assertWithMessage("$id \"$pattern\"").that(text.toString()).isIn(setOf(before, after))
                    text.setLength(0)
                }
            }
        } finally {
            java.util.TimeZone.setDefault(zone)
        }
    }

    /** A pattern only the swipes' formatter knows, as a custom swipe saved into a layout can have. */
    @Test
    fun aPatternOnlyTheOldFormatterAcceptsIsFormattedWithIt() {
        onApi(Build.VERSION_CODES.O)
        val pattern = "yyyyMMdd zzzzzz" // six z: DateTimeFormatter refuses more than four
        press(pattern)
        assertWithMessage("typed as a time, not as the pattern").that(text.toString())
            .isEqualTo(tribixbite.cleverkeys.customization.CustomShortSwipeExecutor.formatTimestamp(pattern))
    }

    /**
     * Audit M-45: letters both formatters know but read differently (`u`, `S`, `ZZZZ`, `[ ]`)
     * gave one text as a short swipe and in the pattern dialog, another once saved into a layout.
     */
    @Test
    fun aPatternGivesTheSameTextFromAKeyAndFromAShortSwipe() {
        val swipe = tribixbite.cleverkeys.customization.CustomShortSwipeExecutor
        for (sdk in intArrayOf(Build.VERSION_CODES.O, Build.VERSION_CODES.N_MR1)) {
            onApi(sdk)
            for (pattern in listOf("yyyy-MM-dd (u)", "HH:mm:ss.S", "yyyy-MM-dd ZZZZ", "[HH:mm]", "EEEEE d MMMMM", "aa h")) {
                // Until the clock stands still around the press: tenths of a second are in the list.
                val same = (1..200).any {
                    val before = swipe.formatTimestamp(pattern)
                    press(pattern)
                    val typed = text.toString().also { text.setLength(0) }
                    before != null && before == typed && before == swipe.formatTimestamp(pattern)
                }
                assertWithMessage("API $sdk: \"$pattern\" typed by a key and by a swipe agree").that(same).isTrue()
            }
        }
    }

    /** The pattern dialog and a saved swipe accept exactly what the keys can format. */
    @Test
    fun aPatternIsAcceptedExactlyWhenItFormats() {
        for (sdk in intArrayOf(Build.VERSION_CODES.O, Build.VERSION_CODES.N_MR1)) {
            onApi(sdk)
            for (pattern in listOf("QQQ yyyy", "HH:mmXXXX", "n", "yyyy", "aa", "yyyyMMdd zzzzzz", "yyyy 'oops", "jj", "{HH}")) {
                press(pattern)
                val formatted = text.toString() != pattern
                text.setLength(0)
                assertWithMessage("API $sdk: \"$pattern\" accepted")
                    .that(tribixbite.cleverkeys.customization.ShortSwipeMapping.isValidTimestampPattern(pattern))
                    .isEqualTo(formatted)
            }
        }
    }

    /**
     * Pre-tag audit 2026-12-27, 2.1: java.time can accept a pattern and still fail on the value
     * (`DD` past day 99 on Android 8 to 11); the older formatter then gets its turn.
     */
    @Test
    fun aFormatterThatCannotPrintTheTimeLeavesItToTheNext() {
        val fails = { throw java.time.DateTimeException("Field DayOfYear exceeds the maximum print width of 2") }
        assertWithMessage("the next formatter").that(TimestampFormatter.firstPrinted(sequenceOf(fails, { "363" }))).isEqualTo("363")
        assertWithMessage("none prints").that(TimestampFormatter.firstPrinted(sequenceOf(fails))).isNull()
    }

    /** One formatter: every place that types, previews or checks a timestamp pattern uses it. */
    @Test
    fun timestampPatternsAreFormattedInOnePlace() {
        for (path in listOf(
            "KeyEventHandler", "customization/CustomShortSwipeExecutor", "customization/CommandPaletteDialog",
            "customization/ShortSwipeMapping", "popover/SubkeyAssignActivity",
        )) {
            val source = java.io.File("src/main/kotlin/tribixbite/cleverkeys/$path.kt").readText()
            for (own in listOf("SimpleDateFormat(", "DateTimeFormatter.")) {
                assertWithMessage("$path formats with $own itself").that(source.contains(own)).isFalse()
            }
        }
    }

    /** Layout files written for java.time keep their meaning (`uuuu` is the year there). */
    @Test
    fun javaTimePatternsKeepTheirMeaning() {
        onApi(Build.VERSION_CODES.O)
        assertTypesTheTime("uuuu-MM-dd", "API 26+")
        assertTypesTheTime("yyyy-MM-dd[ HH:mm]", "API 26+")
    }
}
