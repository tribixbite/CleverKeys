package tribixbite.cleverkeys

import android.content.Intent
import android.util.Log
import android.widget.Toast
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.clipboard.PrivateCopyIntentParser
import tribixbite.cleverkeys.clipboard.PrivateCopyRateLimiter

/**
 * The selection-toolbar "Private copy" (`PrivateCopyProcessTextActivity`) enforces the STORED
 * `clipboard_max_item_size_kb`, never the in-memory `Config` field (82bfb8a40, 2026-11-26).
 *
 * The activity is a cold-start entry point: only the keyboard's preference listener refreshes
 * `Config`, so after a restore (or a slider change in Settings) in a process where the keyboard
 * is not running, the in-memory cap is the old one. The two tests set the stored cap and the
 * in-memory cap to DIFFERENT values and assert which one decides what the user gets: the
 * selection stored, or the "too large" message with the limit it names.
 *
 * Before this test the fix was pinned on a device (`PrivateCopyProcessTextActivityTest`) and by
 * a regex over the activity's source in `ClipboardStoredLimitsTest`; that scan is replaced by
 * this class.
 *
 * Mock tier: the activity is an Objenesis instance (no framework constructor) driven through its
 * private `handle()`, the whole body of `onCreate` apart from `super.onCreate` and `finish()`,
 * which are `Stub!` on the JVM.
 */
class PrivateCopyToolbarCapTest {

    private val objenesis = ObjenesisStd()

    /** The device-protected preferences the activity reads; the toolbar entry is switched on. */
    private val prefs = TypedFakePreferences(
        mapOf(
            PrivateCopyProcessTextActivity.PREF_TOOLBAR_ENABLED to true,
            PrivateCopyProcessTextActivity.PREF_TOAST_ENABLED to false,
        )
    )

    /** The process-wide Config as it stands in memory (possibly stale). */
    private val memoryConfig: Config = objenesis.newInstance(Config::class.java)

    /** Every text handed to the clipboard service's private store. */
    private val storedClips = mutableListOf<String>()

    /** (size KB, limit KB) of every "too large" message shown. */
    private val tooLargeMessages = mutableListOf<Pair<Int, Int>>()

    private lateinit var activity: PrivateCopyProcessTextActivity

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        // The global Config exists already (the keyboard, or an earlier launch, created it).
        mockkObject(Config.Companion)
        every { Config.globalConfigOrNull() } returns memoryConfig
        every { Config.globalConfig() } returns memoryConfig

        mockkStatic(DirectBootAwarePreferences::get_shared_preferences)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns prefs

        mockkObject(ClipboardHistoryService.Companion)
        every { ClipboardHistoryService.privateCopy(any(), any(), any()) } answers {
            storedClips += secondArg<String>()
            true
        }

        mockkStatic(Toast::class)
        every { Toast.makeText(any(), any<CharSequence>(), any()) } returns mockk(relaxed = true)
        every { Toast.makeText(any(), any<Int>(), any()) } returns mockk(relaxed = true)

        activity = spyk(objenesis.newInstance(PrivateCopyProcessTextActivity::class.java))
        every { activity.applicationContext } returns mockk(relaxed = true)
        every { activity.getSystemService(any<String>()) } returns null
        // One caller per test: the activity's rate limiter is process-wide and per package.
        every { activity.callingPackage } returns "host.app.${System.nanoTime()}"
        every { activity.getString(R.string.private_copy_too_large, *anyVararg()) } answers {
            // (resId, formatArgs…): the varargs arrive as one array or spread, by MockK version.
            val formatArgs = args.drop(1).flatMap { (it as? Array<*>)?.toList() ?: listOf(it) }
            tooLargeMessages += (formatArgs[0] as Int) to (formatArgs[1] as Int)
            "too large"
        }
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun `a selection under the stored cap is stored although the in-memory Config holds a smaller cap`() {
        prefs.edit().putInt("clipboard_max_item_size_kb", 1024).commit()
        memoryConfig.clipboard_max_item_size_kb = 64 // stale: what it was before the restore

        val selection = "a".repeat(200 * 1024)
        launchWith(selection)

        assertWithMessage("a 200 KB selection under the stored 1024 KB cap is stored privately")
            .that(storedClips).containsExactly(selection)
        assertWithMessage("no too-large message").that(tooLargeMessages).isEmpty()
    }

    @Test
    fun `a selection over the stored cap is refused with the stored limit although the in-memory Config holds a larger cap`() {
        prefs.edit().putInt("clipboard_max_item_size_kb", 64).commit()
        memoryConfig.clipboard_max_item_size_kb = 1024 // stale: what it was before the restore

        launchWith("a".repeat(200 * 1024))

        assertWithMessage("a 200 KB selection over the stored 64 KB cap is not stored")
            .that(storedClips).isEmpty()
        assertWithMessage("the message names the selection's size and the STORED limit (KB)")
            .that(tooLargeMessages).containsExactly(200 to 64)
    }

    @Test
    fun `a selection the service could not store is reported, not passed over in silence`() {
        every { ClipboardHistoryService.privateCopy(any(), any(), any()) } returns false

        launchWith("secret")

        verify(exactly = 1) { Toast.makeText(any(), R.string.private_copy_unavailable, any()) }
        verify(exactly = 0) { Toast.makeText(any(), R.string.private_copy_toast, any()) }
    }

    @Test
    fun `with no stored cap the default applies, not the in-memory Config's`() {
        memoryConfig.clipboard_max_item_size_kb = 64

        val selection = "a".repeat((Defaults.CLIPBOARD_MAX_ITEM_SIZE_KB_FALLBACK - 1) * 1024)
        launchWith(selection)

        assertWithMessage("a selection just under the default cap is stored")
            .that(storedClips).containsExactly(selection)
    }

    /** v2.0 audit L-18: the size message came before the rate limit, so a flood showed every one. */
    @Test
    fun floodingOverCapLaunchesIsRateLimitedBeforeShowingToasts() {
        prefs.edit().putInt("clipboard_max_item_size_kb", 64).commit()
        val selection = "a".repeat(100 * 1024)

        repeat(PrivateCopyRateLimiter.PER_KEY_LIMIT + 10) { launchWith(selection) }

        assertWithMessage("too-large messages from one app within the window")
            .that(tooLargeMessages).hasSize(PrivateCopyRateLimiter.PER_KEY_LIMIT)
        assertThat(storedClips).isEmpty()
    }

    /** Launch the activity as the selection toolbar does, with [text] selected. */
    private fun launchWith(text: CharSequence) {
        val intent = mockk<Intent>()
        every { intent.action } returns PrivateCopyIntentParser.ACTION_PROCESS_TEXT
        every { intent.getCharSequenceExtra(any()) } returns text
        every { activity.intent } returns intent
        val handle = PrivateCopyProcessTextActivity::class.java.getDeclaredMethod("handle")
        handle.isAccessible = true
        try {
            handle.invoke(activity)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.targetException
        }
    }
}
