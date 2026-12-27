package tribixbite.cleverkeys.clipboard

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ClipboardSuggestionPolicyTest {

    @Test
    fun formatPreview_collapsesWhitespaceAndTruncatesLongText() {
        assertThat(ClipboardSuggestionPolicy.formatPreview("  hello\n\tworld  ")).isEqualTo("hello world")
        val long = "Ini adalah satu ayat yang sangat panjang sekali untuk diuji dalam bar cadangan"
        val preview = ClipboardSuggestionPolicy.formatPreview(long, maxChars = 20)
        assertThat(preview).isNotNull()
        assertThat(preview!!.endsWith("…")).isTrue()
        assertThat(preview.length).isAtMost(20)
    }

    @Test
    fun formatPreview_returnsNullForBlankOrNull() {
        assertThat(ClipboardSuggestionPolicy.formatPreview(null)).isNull()
        assertThat(ClipboardSuggestionPolicy.formatPreview("   \n\t ")).isNull()
    }

    @Test
    fun shouldShow_enforcesPrivacyRecencyAndDismissalRules() {
        val now = 1_000_000_000L
        val recent = now - 5 * 60_000L
        val stale = now - 45 * 60_000L
        val text = "https://example.com"
        val key = ClipboardSuggestionPolicy.clipKey(text, recent)

        assertThat(ClipboardSuggestionPolicy.shouldShow(text, false, false, true, recent, now, null)).isTrue()
        assertThat(ClipboardSuggestionPolicy.shouldShow(text, false, false, true, 0L, now, null)).isTrue()
        assertThat(ClipboardSuggestionPolicy.shouldShow(text, true, false, true, recent, now, null)).isFalse()
        assertThat(ClipboardSuggestionPolicy.shouldShow(text, false, true, true, recent, now, null)).isFalse()
        assertThat(ClipboardSuggestionPolicy.shouldShow(text, false, false, false, recent, now, null)).isFalse()
        assertThat(ClipboardSuggestionPolicy.shouldShow(text, false, false, true, stale, now, null)).isFalse()
        assertThat(ClipboardSuggestionPolicy.shouldShow(text, false, false, true, recent, now, key)).isFalse()
        assertThat(ClipboardSuggestionPolicy.shouldShow("   ", false, false, true, recent, now, null)).isFalse()
    }
}
