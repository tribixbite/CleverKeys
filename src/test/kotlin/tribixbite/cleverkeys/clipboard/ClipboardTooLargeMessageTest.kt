package tribixbite.cleverkeys.clipboard

import android.content.Context
import android.util.Log
import android.view.inputmethod.InputConnection
import android.widget.Toast
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.ClipboardHistoryService
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.TypedFakePreferences
import tribixbite.cleverkeys.clipboard.ClipboardEditorRowFixture.Companion.setField

/**
 * Pixel r31 (2026-11-29): a copy over the per-item size limit was refused correctly, but the
 * user was never told. The refusal was a Toast, and Android suppresses Toasts from a package
 * whose notifications are off ("Suppressing toast from package tribixbite.cleverkeys by user
 * request"), which is common for a keyboard. While the keyboard is on screen the message now
 * goes to the suggestion bar ([ClipboardHistoryService.ClipboardPasteCallback.showClipboardMessage]);
 * the Toast is the fallback for a hidden keyboard, a missing bar, or a bar that failed.
 *
 * Mock tier: the real service over [ClipboardServiceFixture] (its scope is Unconfined, so the
 * main-thread launch runs inline), with Toast mocked statically.
 */
class ClipboardTooLargeMessageTest {

    private lateinit var fixture: ClipboardServiceFixture
    private lateinit var toast: Toast
    private val message = "Too large: 65 KB (limit 64 KB)"

    /** 65 KB of ASCII: over a 64 KB limit (the lowest the settings allow, SettingsRanges). */
    private val overLimit = "x".repeat(65 * 1024)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        ClipboardServiceFixture.mockStatics()
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns TypedFakePreferences(
            mapOf("clipboard_history_enabled" to true, "clipboard_max_item_size_kb" to 64)
        )
        fixture = ClipboardServiceFixture()
        every { fixture.context.getString(R.string.private_copy_too_large, any(), any()) } returns message
        toast = mockk(relaxed = true)
        mockkStatic(Toast::class)
        every { Toast.makeText(any<Context>(), any<CharSequence>(), any()) } returns toast
    }

    @After
    fun tearDown() = unmockkAll()

    private fun callback(answer: () -> Boolean): ClipboardHistoryService.ClipboardPasteCallback {
        val cb = mockk<ClipboardHistoryService.ClipboardPasteCallback>(relaxed = true)
        every { cb.showClipboardMessage(any()) } answers { answer() }
        fixture.service.setField("_pasteCallback", cb)
        return cb
    }

    @Test
    fun keyboardShown_messageGoesToTheBar_andNoToast() {
        val cb = callback { true }
        fixture.service.addClip(overLimit)
        verify(exactly = 1) { cb.showClipboardMessage(message) }
        verify(exactly = 0) { Toast.makeText(any<Context>(), any<CharSequence>(), any()) }
        assertThat(fixture.history).isEmpty()
    }

    @Test
    fun keyboardHidden_fallsBackToTheToast() {
        val cb = callback { false }
        fixture.service.addClip(overLimit)
        verify(exactly = 1) { cb.showClipboardMessage(message) }
        verify(exactly = 1) { Toast.makeText(any<Context>(), message, Toast.LENGTH_LONG) }
        verify(exactly = 1) { toast.show() }
        assertThat(fixture.history).isEmpty()
    }

    /** The bar is gone (the keyboard view was torn down): no crash, the Toast is still shown. */
    @Test
    fun barThrows_fallsBackToTheToast_withoutCrashing() {
        callback { throw IllegalStateException("bar detached") }
        fixture.service.addClip(overLimit)
        verify(exactly = 1) { toast.show() }
        assertThat(fixture.history).isEmpty()
    }

    /** No keyboard service attached yet (a cold start through PROCESS_TEXT): the Toast. */
    @Test
    fun noCallback_showsTheToast() {
        fixture.service.addClip(overLimit)
        verify(exactly = 1) { toast.show() }
    }

    /** Under the limit nothing is said at all. */
    @Test
    fun clipUnderTheLimit_isStored_andNothingIsShown() {
        val cb = callback { true }
        fixture.service.addClip("short")
        verify(exactly = 0) { cb.showClipboardMessage(any()) }
        verify(exactly = 0) { Toast.makeText(any<Context>(), any<CharSequence>(), any()) }
        assertThat(fixture.history).containsExactly("short")
    }

    // ─── Private copy (#156): "Copied privately" only when it was stored ───

    /** Runs the keyboard's Private copy on [selection] through the real service; returns its messages. */
    private fun privateCopyMessages(selection: String): List<String> {
        for (outcome in PrivateCopyDispatch.Outcome.entries) {
            every { fixture.context.getString(outcome.messageRes) } returns outcome.name
        }
        mockkObject(ClipboardHistoryService.Companion)
        every { ClipboardHistoryService.get_service(any()) } returns fixture.service
        val ic = mockk<InputConnection>()
        every { ic.getSelectedText(0) } returns selection
        val messages = mutableListOf<String>()
        PrivateCopyDispatch.execute(fixture.context, ic, null) { messages += it }
        return messages
    }

    @Test
    fun oversizedPrivateCopy_saysOnlyTooLarge() {
        val cb = callback { true }
        assertThat(privateCopyMessages(overLimit)).isEmpty()
        verify(exactly = 1) { cb.showClipboardMessage(message) }
        assertThat(fixture.history).isEmpty()
        assertThat(ClipboardHistoryService.privateCopy(fixture.context, overLimit, null)).isFalse()
    }

    @Test
    fun privateCopyTheDatabaseRefuses_isNotReportedAsStored() {
        every { fixture.database.addClipboardEntry(any(), any(), any(), any()) } returns false
        assertThat(privateCopyMessages("secret")).containsExactly("UNAVAILABLE")
        assertThat(ClipboardHistoryService.privateCopy(fixture.context, "secret", null)).isFalse()
    }

    @Test
    fun privateCopyOfWhitespaceOnly_isNotReportedAsStored() {
        assertThat(privateCopyMessages(" \n ")).containsExactly("NO_SELECTION")
        assertThat(fixture.history).isEmpty()
    }

    @Test
    fun privateCopyThatIsStored_saysSo() {
        assertThat(privateCopyMessages("secret")).containsExactly("STORED")
        assertThat(fixture.history).containsExactly("secret")
    }
}
