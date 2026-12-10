package tribixbite.cleverkeys.clipboard

import android.content.res.AssetManager
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.ClipboardSanitizeSettings
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.TypedFakePreferences
import tribixbite.cleverkeys.clipboard.ClipboardEditorRowFixture.Companion.setField
import tribixbite.cleverkeys.clipboard.sanitize.SanitizationConfig
import java.io.File

/**
 * #156 security invariant (test-coverage audit 2026-12-09, row 1): a private copy never writes
 * the Android system clipboard.
 *
 * The only `setPrimaryClip` on the capture path is the sanitizer's write-back
 * (`clipboard_sanitize_system_clipboard`, ON by default), and it fires only when the sanitizer
 * changed the text. So the one case that can leak is a private copy of a link the sanitizer
 * cleans while that switch is on; plain text never reaches the write. These tests copy exactly
 * that link through the REAL [tribixbite.cleverkeys.ClipboardHistoryService] (store core,
 * sanitizer over the bundled ClearURLs rules, stored switches) over the fake Android clipboard
 * of [ClipboardServiceFixture], which counts every write.
 *
 * The control case copies the same link through the normal capture and sees the cleaned link
 * written back: it proves the setup can observe a write, so the private case's zero is not
 * vacuous. Passing `rewriteOsClipboard = true` from `addPrivateClip` fails the first test.
 *
 * Mock tier.
 */
class PrivateCopyOsClipboardTest {

    private lateinit var fixture: ClipboardServiceFixture
    private lateinit var settings: TypedFakePreferences

    /** What another app had on the clipboard before the copy. */
    private val baseline = "the user's own clipboard"

    private val tracked = "https://example.com/x?utm_source=a&utm_medium=b&keep=yes"
    private val cleaned = "https://example.com/x?keep=yes"

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        ClipboardServiceFixture.mockStatics()
        // Link cleaning on; the system-clipboard write-back left at its default (on).
        settings = TypedFakePreferences(mapOf(
            "clipboard_history_enabled" to true,
            "clipboard_sanitize_links_enabled" to true,
        ))
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns settings
        fixture = ClipboardServiceFixture()

        // The real sanitizer over the APK's bundled ClearURLs rules.
        val assets = mockk<AssetManager>()
        every { assets.open("url_rules/clearurls.json") } answers {
            File("src/main/assets/url_rules/clearurls.json").inputStream()
        }
        every { fixture.context.assets } returns assets
        fixture.service.setField("_sanitizationConfig\$delegate", lazyOf(SanitizationConfig(fixture.context) { settings }))
        fixture.systemClip = baseline
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun aPrivateCopyOfALinkTheSanitizerCleansNeverWritesTheSystemClipboard() {
        assertWithMessage("precondition: the write-back switch is on, as by default")
            .that(ClipboardSanitizeSettings.fromSettings(settings).rewriteSystemClipboard).isTrue()

        fixture.service.addPrivateClip(tracked, "com.bank.app")

        // Stored, cleaned and marked private...
        verify(exactly = 1) { fixture.database.addClipboardEntry(cleaned, any(), true, "com.bank.app") }
        assertThat(fixture.history).containsExactly(cleaned)
        // ...and Android's clipboard was not written at all.
        verify(exactly = 0) { fixture.clipboard.setPrimaryClip(any()) }
        assertThat(fixture.clipWrites).isEqualTo(0)
        assertThat(fixture.systemClip).isEqualTo(baseline)
    }

    @Test
    fun theSameLinkCopiedNormallyIsWrittenBackCleaned() {
        fixture.service.addClip(tracked)

        // The write-back: the cleaned link replaces the tracked one on Android's clipboard.
        assertThat(fixture.clipWrites).isEqualTo(1)
        assertThat(fixture.systemClip).isEqualTo(cleaned)
        // Stored cleaned (twice: the capture, then the fake listener's capture of our own write,
        // which dedups onto the same row; history holds it once).
        verify(atLeast = 1) { fixture.database.addClipboardEntry(cleaned, any(), false, null) }
        assertThat(fixture.history).containsExactly(cleaned)
    }

    @Test
    fun aPrivateCopyWithTheWriteBackOffStoresTheSameCleanedRow() {
        settings.values["clipboard_sanitize_system_clipboard"] = false

        fixture.service.addPrivateClip(tracked, "com.bank.app")

        verify(exactly = 1) { fixture.database.addClipboardEntry(cleaned, any(), true, "com.bank.app") }
        assertThat(fixture.clipWrites).isEqualTo(0)
        assertThat(fixture.systemClip).isEqualTo(baseline)
    }
}
