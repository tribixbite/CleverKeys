package tribixbite.cleverkeys.customization

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.verify
import org.junit.Before
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import tribixbite.cleverkeys.R
import io.mockk.mockkObject
import io.mockk.unmockkObject
import tribixbite.cleverkeys.ClipboardDatabase
import tribixbite.cleverkeys.DirectBootManager

/**
 * MockK-based JVM tests for [CustomShortSwipeExecutor] TIMESTAMP execution (issue #141).
 *
 * Verifies:
 * - executing a [ActionType.TIMESTAMP] mapping commits a string that matches the
 *   pattern's expected format for the current time
 * - null InputConnection returns false
 * - SimpleDateFormat exceptions during execution return false (defense-in-depth —
 *   note that pattern validation in init prevents this from happening normally,
 *   but the executor must remain robust if a stored mapping is corrupted)
 *
 * Uses MockK with android.jar stubs (runMockTests).
 */
class CustomShortSwipeExecutorTest {

    private lateinit var executor: CustomShortSwipeExecutor
    private lateinit var mockContext: Context
    private lateinit var mockIc: InputConnection
    private lateinit var mockEditorInfo: EditorInfo

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        mockContext = mockk(relaxed = true)
        mockIc = mockk(relaxed = true)
        mockEditorInfo = mockk(relaxed = true)
        executor = CustomShortSwipeExecutor(mockContext)
    }

    @Test
    fun `executes TIMESTAMP and commits formatted current date`() {
        val pattern = "yyyy-MM-dd"
        val mapping = ShortSwipeMapping.timestamp(
            keyCode = "t",
            direction = SwipeDirection.N,
            displayText = "TS",
            pattern = pattern
        )

        val committed = slot<CharSequence>()
        every { mockIc.commitText(capture(committed), 1) } returns true

        val result = executor.execute(mapping, mockIc, mockEditorInfo)

        assertThat(result).isTrue()
        verify(exactly = 1) { mockIc.commitText(any(), 1) }

        // Result must match the SimpleDateFormat pattern shape: YYYY-MM-DD
        val text = committed.captured.toString()
        assertThat(text).matches("""\d{4}-\d{2}-\d{2}""")

        // Sanity-check it represents (approximately) "now" — produced by SimpleDateFormat
        // with the same pattern and Locale.getDefault, the date string should be identical
        // (the test won't span a day boundary in any realistic CI scenario).
        val expectedToday = SimpleDateFormat(pattern, Locale.getDefault()).format(Date())
        assertThat(text).isEqualTo(expectedToday)
    }

    @Test
    fun `executes TIMESTAMP with date-and-time pattern`() {
        val pattern = "yyyy-MM-dd HH:mm"
        val mapping = ShortSwipeMapping.timestamp(
            keyCode = "t",
            direction = SwipeDirection.E,
            displayText = "DT",
            pattern = pattern
        )

        val committed = slot<CharSequence>()
        every { mockIc.commitText(capture(committed), 1) } returns true

        val result = executor.execute(mapping, mockIc, mockEditorInfo)

        assertThat(result).isTrue()
        val text = committed.captured.toString()
        // YYYY-MM-DD HH:MM shape
        assertThat(text).matches("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}""")
    }

    @Test
    fun `executes TIMESTAMP with time-only HH-mm pattern`() {
        val pattern = "HH:mm"
        val mapping = ShortSwipeMapping.timestamp(
            keyCode = "t",
            direction = SwipeDirection.S,
            displayText = "TM",
            pattern = pattern
        )

        val committed = slot<CharSequence>()
        every { mockIc.commitText(capture(committed), 1) } returns true

        val result = executor.execute(mapping, mockIc, mockEditorInfo)

        assertThat(result).isTrue()
        assertThat(committed.captured.toString()).matches("""\d{2}:\d{2}""")
    }

    @Test
    fun `executes TIMESTAMP with ISO 8601 pattern containing literal T`() {
        val pattern = "yyyy-MM-dd'T'HH:mm:ss"
        val mapping = ShortSwipeMapping.timestamp(
            keyCode = "t",
            direction = SwipeDirection.W,
            displayText = "ISO",
            pattern = pattern
        )

        val committed = slot<CharSequence>()
        every { mockIc.commitText(capture(committed), 1) } returns true

        val result = executor.execute(mapping, mockIc, mockEditorInfo)

        assertThat(result).isTrue()
        // YYYY-MM-DDTHH:MM:SS — the literal T must appear, not be substituted.
        assertThat(committed.captured.toString()).matches("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}""")
    }

    @Test
    fun `returns false when InputConnection is null`() {
        val mapping = ShortSwipeMapping.timestamp(
            keyCode = "t",
            direction = SwipeDirection.N,
            displayText = "TS",
            pattern = "yyyy-MM-dd"
        )

        val result = executor.execute(mapping, inputConnection = null, editorInfo = mockEditorInfo)

        assertThat(result).isFalse()
        verify(exactly = 0) { mockIc.commitText(any(), any()) }
    }

    @Test
    fun `returns false when commitText returns false`() {
        val mapping = ShortSwipeMapping.timestamp(
            keyCode = "t",
            direction = SwipeDirection.N,
            displayText = "TS",
            pattern = "yyyy-MM-dd"
        )

        every { mockIc.commitText(any(), 1) } returns false

        val result = executor.execute(mapping, mockIc, mockEditorInfo)

        // Mapping itself is well-formed, but IC refuses commit — should propagate false.
        assertThat(result).isFalse()
    }

    @Test
    fun `executes TIMESTAMP with EEE MMM d weekday pattern`() {
        val pattern = "EEE MMM d"
        val mapping = ShortSwipeMapping.timestamp(
            keyCode = "t",
            direction = SwipeDirection.NE,
            displayText = "WD",
            pattern = pattern
        )

        val committed = slot<CharSequence>()
        every { mockIc.commitText(capture(committed), 1) } returns true

        val result = executor.execute(mapping, mockIc, mockEditorInfo)

        assertThat(result).isTrue()
        val text = committed.captured.toString()
        // Three-letter weekday + space + three-letter month + space + day number
        assertThat(text).matches("""[A-Za-z]{3} [A-Za-z]{3} \d{1,2}""")
    }

    // ------------------------------------------------------------------ INTENT

    /** The intent the executor fills in, and what the user is told. */
    private val intent = mockk<Intent>(relaxed = true)
    private val told = mutableListOf<String>()

    /**
     * An executor on a phone where no other package is visible (Android 11+ without `<queries>`):
     * `getPackageInfo` throws and `resolveActivity` answers null for every app, installed or not.
     */
    private fun intentExecutor(): CustomShortSwipeExecutor {
        every { mockContext.packageName } returns "tribixbite.cleverkeys"
        every { mockContext.getString(any()) } answers { "res:${firstArg<Int>()}" }
        every { mockContext.getString(any(), *anyVararg()) } answers { "res:${firstArg<Int>()}" }
        val pm = mockk<PackageManager>(relaxed = true)
        every { pm.getPackageInfo(any<String>(), any<Int>()) } throws mockk<PackageManager.NameNotFoundException>(relaxed = true)
        every { mockContext.packageManager } returns pm
        every { intent.resolveActivity(any()) } returns null
        return CustomShortSwipeExecutor(mockContext).apply {
            newIntent = { intent }
            notifyUser = { told += it }
        }
    }

    private fun verifyNothingStarted() {
        verify(exactly = 0) { mockContext.startActivity(any()) }
        verify(exactly = 0) { mockContext.startService(any()) }
        verify(exactly = 0) { mockContext.sendBroadcast(any()) }
    }

    @Test
    fun `an activity of a package this app cannot see is started`() {
        val json = """{"name":"Maps","targetType":"ACTIVITY","action":"android.intent.action.MAIN","packageName":"org.example.maps"}"""

        assertThat(intentExecutor().executeIntent(json)).isTrue()

        verify(exactly = 1) { mockContext.startActivity(intent) }
        assertThat(told).isEmpty()
    }

    @Test
    fun `an implicit activity intent is started without asking the package manager first`() {
        val json = """{"name":"Camera","action":"android.media.action.IMAGE_CAPTURE"}"""

        assertThat(intentExecutor().executeIntent(json)).isTrue()

        verify(exactly = 1) { mockContext.startActivity(intent) }
        assertThat(told).isEmpty()
    }

    @Test
    fun `an activity nobody handles is reported by name and returns false`() {
        val exec = intentExecutor()
        every { mockContext.startActivity(any()) } throws mockk<ActivityNotFoundException>(relaxed = true)

        assertThat(exec.executeIntent("""{"name":"Camera","action":"no.such.ACTION"}""")).isFalse()

        assertThat(told).containsExactly("res:${R.string.short_swipe_intent_no_app}")
    }

    @Test
    fun `a service that is not there is reported, not counted as started`() {
        val exec = intentExecutor()
        every { mockContext.startService(any()) } returns null
        val json = """{"name":"S","targetType":"SERVICE","action":"a.b.C","packageName":"org.example","className":"org.example.S"}"""

        assertThat(exec.executeIntent(json)).isFalse()

        verify(exactly = 1) { mockContext.startService(intent) }
        assertThat(told).containsExactly("res:${R.string.short_swipe_intent_app_not_found}")
    }

    @Test
    fun `Termux's typed extras are sent with the types its service reads`() {
        val exec = intentExecutor()
        for (preset in IntentDefinition.TERMUX_PRESETS) {
            exec.executeIntent(com.google.gson.Gson().toJson(preset.definition))
        }

        verify(exactly = 2) { intent.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("Hello from CleverKeys")) }
        verify(exactly = 1) { intent.putExtra("com.termux.RUN_COMMAND_BACKGROUND", true) }
        verify(exactly = 1) { intent.putExtra("com.termux.RUN_COMMAND_BACKGROUND", false) }
        // These two the service reads as strings.
        verify(exactly = 2) { intent.putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/echo") }
        verify(exactly = 2) { intent.putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0") }
    }

    /**
     * Audit H-29: a saved Termux swipe cannot run without Termux's permission, whichever way Android
     * refuses it. The message says so instead of "app not found".
     */
    @Test
    fun `a refused Termux command names the missing permission`() {
        val exec = intentExecutor()
        every { mockContext.checkSelfPermission("com.termux.permission.RUN_COMMAND") } returns PackageManager.PERMISSION_DENIED
        val json = """{"name":"Backup script","targetType":"SERVICE","action":"com.termux.RUN_COMMAND","packageName":"com.termux","className":"com.termux.app.RunCommandService"}"""

        every { mockContext.startService(any()) } returns null
        assertThat(exec.executeIntent(json)).isFalse()
        every { mockContext.startService(any()) } throws SecurityException("requires com.termux.permission.RUN_COMMAND")
        assertThat(exec.executeIntent(json)).isFalse()
        assertThat(told).isEqualTo(List(2) { "res:${R.string.short_swipe_intent_termux_refused}" })

        // Another app's refusal keeps the general message.
        told.clear()
        assertThat(exec.executeIntent(json.replace("com.termux", "org.example"))).isFalse()
        assertThat(told).containsExactly("res:${R.string.short_swipe_intent_permission_denied}")
    }

    @Test
    fun `an ordinary extra stays a string`() {
        intentExecutor().executeIntent("""{"name":"x","action":"android.intent.action.SEND","extras":{"flag":"true"}}""")

        verify(exactly = 1) { intent.putExtra("flag", "true") }
    }

    @Test
    fun `an intent cannot target CleverKeys itself or its internal actions`() {
        val exec = intentExecutor()
        val refused = listOf(
            """{"name":"x","packageName":"tribixbite.cleverkeys","action":"any"}""",
            """{"name":"x","packageName":" TRIBIXBITE.cleverkeys ","action":"any"}""",
            """{"name":"x","packageName":"tribixbite.cleverkeys.debug","action":"any"}""",
            """{"name":"x","action":"a","packageName":"org.example","className":"tribixbite.cleverkeys.SettingsActivity"}""",
            """{"name":"x","targetType":"BROADCAST","action":"tribixbite.cleverkeys.DEBUG_LOG"}""",
            """{"name":"x","targetType":"BROADCAST","action":" tribixbite.cleverkeys.SET_DEBUG_MODE"}""",
        )
        for (json in refused) assertWithMessage(json).that(exec.executeIntent(json)).isFalse()

        verifyNothingStarted()
        assertThat(told).hasSize(refused.size)
    }

    @Test
    fun `a package that only shares the prefix text is another app`() {
        val json = """{"name":"x","packageName":"tribixbite.cleverkeyspro","action":"tribixbite.cleverkeyspro.GO"}"""

        assertThat(intentExecutor().executeIntent(json)).isTrue()

        verify(exactly = 1) { mockContext.startActivity(intent) }
    }

    /**
     * Audit M-52: the clipboard pane refuses to open on the lock screen, but a custom short swipe
     * bound to "paste pinned" read and typed the entry there.
     */
    @Test
    fun pastePinnedRefusesAndNeverReadsDatabaseWhenDeviceIsLocked() {
        val database = mockk<ClipboardDatabase>(relaxed = true)
        every { database.getPinnedEntries() } returns emptyList()
        val lock = mockk<DirectBootManager>()
        mockkObject(ClipboardDatabase.Companion, DirectBootManager.Companion)
        try {
            every { ClipboardDatabase.getInstance(any()) } returns database
            every { DirectBootManager.getInstance(any()) } returns lock
            val mapping = ShortSwipeMapping(
                keyCode = "a", direction = SwipeDirection.NE, displayText = "P1",
                actionType = ActionType.COMMAND, actionValue = "paste_pinned_1",
            )
            // The keyguard is up after the first unlock; then before the first unlock since boot.
            for ((keyguard, unlocked) in listOf(true to true, false to false)) {
                every { lock.isDeviceLocked } returns keyguard
                every { lock.isUserUnlocked } returns unlocked
                assertThat(executor.execute(mapping, mockIc, mockEditorInfo)).isFalse()
            }
            verify(exactly = 0) { ClipboardDatabase.getInstance(any()) }
            verify(exactly = 0) { mockIc.commitText(any(), any()) }
        } finally {
            unmockkObject(ClipboardDatabase.Companion, DirectBootManager.Companion)
        }
    }
}
