package tribixbite.cleverkeys.clipboard

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.ClipboardHistoryService
import tribixbite.cleverkeys.ClipboardMediaManager
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.TypedFakePreferences
import tribixbite.cleverkeys.clipboard.ClipboardEditorRowFixture.Companion.setField

/**
 * FR-15 media privacy gate (test-coverage audit 2026-12-09, row 20): an image or other non-text
 * clip is not saved while `clipboard_text_only` is on or `clipboard_media_enabled` is off
 * (`ClipboardCaptureSettings.capturesMedia`, checked in the service's content-URI capture).
 *
 * Drives the REAL service's `processClipUri` (where a non-text clip's URI is handled) with an
 * image URI over [ClipboardServiceFixture]. A refused clip must not even be copied into
 * `clipboard_media/` ([ClipboardMediaManager.saveMedia]), let alone get a row. The control case,
 * both switches permissive, saves the file and stores the row, so the refusals are not vacuous.
 *
 * Mock tier.
 */
class ClipboardMediaCaptureGateTest {

    private lateinit var fixture: ClipboardServiceFixture
    private lateinit var settings: TypedFakePreferences
    private lateinit var media: ClipboardMediaManager
    private val uri = mockk<Uri>(relaxed = true)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        ClipboardServiceFixture.mockStatics()
        settings = TypedFakePreferences(mapOf("clipboard_history_enabled" to true))
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns settings
        fixture = ClipboardServiceFixture()

        val resolver = mockk<ContentResolver>(relaxed = true)
        every { resolver.getType(uri) } returns "image/png"
        every { fixture.context.contentResolver } returns resolver

        media = mockk(relaxed = true)
        every { media.saveMedia(uri, "image/png", any()) } returns ClipboardMediaManager.MediaSaveResult(
            mediaPath = "clipboard_media/001/abc.png",
            thumbnailBlob = null,
            mimeType = "image/png",
            displayName = "photo.png",
            contentHash = "abc",
            fileSizeBytes = 10,
        )
        fixture.service.setField("_mediaManager\$delegate", lazyOf(media))
        every { fixture.database.addMediaClipboardEntry(any(), any(), any(), any(), any(), any()) } returns true
    }

    @After
    fun tearDown() = unmockkAll()

    /** The service's handling of a clip item that carries [uri] (what the capture launches on IO). */
    private fun captureImage() {
        ClipboardHistoryService::class.java.getDeclaredMethod("processClipUri", Uri::class.java)
            .apply { isAccessible = true }
            .invoke(fixture.service, uri)
    }

    private fun assertNothingSaved() {
        verify(exactly = 0) { media.saveMedia(any(), any(), any()) }
        verify(exactly = 0) { fixture.database.addMediaClipboardEntry(any(), any(), any(), any(), any(), any()) }
        verify(exactly = 0) { fixture.database.addClipboardEntry(any(), any(), any(), any()) }
    }

    @Test
    fun textOnlyHistoryDoesNotSaveAnImage() {
        settings.values["clipboard_text_only"] = true
        settings.values["clipboard_media_enabled"] = true

        captureImage()

        assertNothingSaved()
    }

    @Test
    fun mediaCaptureOffDoesNotSaveAnImage() {
        settings.values["clipboard_text_only"] = false
        settings.values["clipboard_media_enabled"] = false

        captureImage()

        assertNothingSaved()
    }

    @Test
    fun withMediaCaptureOnTheImageIsSavedAndStored() {
        settings.values["clipboard_text_only"] = false
        settings.values["clipboard_media_enabled"] = true

        captureImage()

        verify(exactly = 1) { media.saveMedia(uri, "image/png", any()) }
        verify(exactly = 1) {
            fixture.database.addMediaClipboardEntry("photo.png", any(), "image/png", null, "clipboard_media/001/abc.png", "abc")
        }
    }
}
