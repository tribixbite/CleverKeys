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
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The timestamp keys (`timestamp_date`, `timestamp_iso`, …) type the current date or time in
 * the key's pattern; a pattern the formatter rejects (a hand-written custom key) types the
 * pattern itself instead of nothing (audit 2026-12-09 row 35, `KeyEventHandler.handleTimestampKey`).
 *
 * Driven through `key_up` with a scripted editor, on both of the handler's branches: java.time
 * (API 26+) and the SimpleDateFormat fallback (the stub's SDK_INT is 0).
 */
class TimestampKeyTest {

    private val text = StringBuilder()
    private lateinit var handler: KeyEventHandler
    private var originalSdk = 0

    @Before
    fun setUp() {
        originalSdk = Build.VERSION.SDK_INT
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
        ForcedSdkInt.set(originalSdk)
        unmockkAll()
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
        ForcedSdkInt.set(Build.VERSION_CODES.O)
        assertTypesTheTime("yyyy-MM-dd", "API 26+")
        assertTypesTheTime("yyyy-MM-dd'T'HH:mm", "API 26+")
    }

    @Test
    fun aTimestampKeyTypesTheCurrentTimeWithTheOldFormatter() {
        ForcedSdkInt.set(Build.VERSION_CODES.N_MR1)
        assertTypesTheTime("yyyy-MM-dd", "API < 26")
        assertTypesTheTime("yyyy-MM-dd'T'HH:mm", "API < 26")
    }

    @Test
    fun aPatternTheFormatterRejectsTypesThePatternItself() {
        // An unterminated quote is invalid for both DateTimeFormatter and SimpleDateFormat.
        val bad = "yyyy 'oops"
        for (sdk in intArrayOf(Build.VERSION_CODES.O, Build.VERSION_CODES.N_MR1)) {
            ForcedSdkInt.set(sdk)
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
                    ForcedSdkInt.set(Build.VERSION_CODES.O)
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

    /** A pattern only the swipes' formatter knows (`YYYY-'W'ww-u` is fine in both; `X` runs differ). */
    @Test
    fun aPatternOnlyTheOldFormatterAcceptsIsFormattedWithIt() {
        ForcedSdkInt.set(Build.VERSION_CODES.O)
        val pattern = "yyyyMMdd zzzzzz" // six z: DateTimeFormatter refuses more than four
        press(pattern)
        assertWithMessage("typed as a time, not as the pattern").that(text.toString())
            .isEqualTo(tribixbite.cleverkeys.customization.CustomShortSwipeExecutor.formatTimestamp(pattern))
    }

    /** Layout files written for java.time keep their meaning (`uuuu` is the year there). */
    @Test
    fun javaTimePatternsKeepTheirMeaning() {
        ForcedSdkInt.set(Build.VERSION_CODES.O)
        assertTypesTheTime("uuuu-MM-dd", "API 26+")
        assertTypesTheTime("yyyy-MM-dd[ HH:mm]", "API 26+")
    }
}
