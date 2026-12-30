package tribixbite.cleverkeys.swipe

import android.util.Log
import android.util.Xml
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.kxml2.io.KXmlParser
import tribixbite.cleverkeys.KeyboardData
import java.io.File

/**
 * The swipe-engine fallback card on layouts bound to a language (Layout Manager, GH #186/#61),
 * measured on the SHIPPED boards through the real layout parser. The predicate itself is pinned
 * by [SwipeEngineFallbackTest] (pure); this class needs `KeyboardData`.
 *
 * Mock tier: `android.util.Xml` is a stub off-device, so kxml2 is substituted.
 */
class SwipeEngineFallbackBoundLayoutTest {

    private val ctc = SwipeEngineRouter.Mode.CTC

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        mockkStatic(Xml::class)
        every { Xml.newPullParser() } answers { KXmlParser() }
    }

    @After
    fun teardown() = unmockkAll()

    private fun shippedBoard(id: String) =
        KeyboardData.load_string_exn(File("src/main/layouts/$id.xml").readText())

    /**
     * Saga r32: with the ru pack imported and ЙЦУКЕН bound to Russian (English primary), the card
     * said "On ЙЦУКЕН (Русский), CTC needs primary keys for a, b, c …" while CTC served that
     * layout (`CTC encoder loaded: models/ru_synth_v3_ch80_fp16w.onnx`). The swipe path decodes a
     * bound layout in its bound language (`InputCoordinator.performCtcSwipeTyping` reads the
     * dictionary's current language, which the binding sets); the card measured every layout
     * against the primary's a–z alphabet.
     */
    @Test
    fun aLayoutBoundToRussianIsMeasuredAgainstRussianNotThePrimary() {
        val d = SwipeEngineFallback.diagnoseBoards(
            ctc,
            primaryLanguage = "en",
            boards = listOf(shippedBoard("cyrl_jcuken_ru") to "ru", shippedBoard("latn_qwerty_us") to null),
            unnamedName = "Unnamed",
        )
        assertWithMessage("CTC serves both boards in the language each is typed in: ${d.layoutFindings}")
            .that(d.hasAny).isFalse()
    }

    @Test
    fun theSameRussianBoardUnboundUnderEnglishStillExplainsTheAlphabet() {
        val d = SwipeEngineFallback.diagnoseBoards(
            ctc, "en", listOf(shippedBoard("cyrl_jcuken_ru") to null), "Unnamed",
        )
        val finding = d.layoutFindings.single()
        assertWithMessage("unbound, the board is typed in English and lacks every a–z letter")
            .that(finding.reason).isEqualTo(SwipeEngineFallback.LayoutReason.ALPHABET_INCOMPLETE)
        assertThat(finding.layout.displayName).isEqualTo("ЙЦУКЕН (Русский)")
    }

    /** #31: with Russian as the secondary the unbound ЙЦУКЕН board is swiped in Russian. */
    @Test
    fun theSameRussianBoardWithARussianSecondaryNeedsNoExplanation() {
        val d = SwipeEngineFallback.diagnoseBoards(
            ctc, "en", listOf(shippedBoard("cyrl_jcuken_ru") to null, shippedBoard("latn_qwerty_us") to null),
            "Unnamed", secondaryLanguage = "ru",
        )
        assertWithMessage("${d.layoutFindings}").that(d.hasAny).isFalse()
    }

    @Test
    fun aLayoutBoundToALanguageCtcDoesNotServeNamesThatLanguage() {
        val d = SwipeEngineFallback.diagnoseBoards(
            ctc, "en", listOf(shippedBoard("latn_qwerty_us") to null, shippedBoard("latn_qwerty_us") to "tr"),
            "Unnamed",
        )
        assertWithMessage("the primary (en) is served on the unbound board").that(d.languageFallback).isFalse()
        assertThat(d.boundLanguageFallbacks).containsExactly("tr")
        assertThat(d.layoutFindings).isEmpty()
        assertThat(d.hasAny).isTrue()
    }

    @Test
    fun anUnservedPrimaryIsNotReportedWhenEveryLayoutIsBoundToAServedLanguage() {
        val d = SwipeEngineFallback.diagnoseBoards(
            ctc, "tr", listOf(shippedBoard("latn_qwerty_us") to "en"), "Unnamed",
        )
        assertWithMessage("no layout is typed in the primary, so its fallback never happens")
            .that(d.hasAny).isFalse()
    }
}
