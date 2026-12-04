package tribixbite.cleverkeys

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented tests for LanguageDetector.
 * Tests language detection from text patterns and character frequencies. The profiles are
 * literals built in LanguageDetector's init, so nothing has to load: a null from
 * [LanguageDetector.detectLanguage] means the best score is below its 0.6 threshold.
 */
@RunWith(AndroidJUnit4::class)
class LanguageDetectorTest {

    private lateinit var context: Context
    private lateinit var detector: LanguageDetector

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        detector = LanguageDetector()
    }

    // =========================================================================
    // Supported languages tests
    // =========================================================================

    @Test
    fun testGetSupportedLanguages() {
        val languages = detector.getSupportedLanguages()

        assertNotNull("Languages list should not be null", languages)
        assertTrue("Should support English", languages.contains("en"))
    }

    @Test
    fun testEnglishIsSupported() {
        assertTrue("English should be supported", detector.isLanguageSupported("en"))
    }

    @Test
    fun testSpanishIsSupported() {
        assertTrue("Spanish should be supported", detector.isLanguageSupported("es"))
    }

    @Test
    fun testFrenchIsSupported() {
        assertTrue("French should be supported", detector.isLanguageSupported("fr"))
    }

    @Test
    fun testGermanIsSupported() {
        assertTrue("German should be supported", detector.isLanguageSupported("de"))
    }

    @Test
    fun testPortugueseIsSupported() {
        assertTrue("Portuguese should be supported", detector.isLanguageSupported("pt"))
    }

    // =========================================================================
    // detectLanguage: the absolute 0.6 threshold
    //
    // score = 0.6 * charScore + 0.4 * (matched common words / 20). A language is returned only
    // when its score reaches 0.6, which needs roughly 12 of that language's 20 common words in
    // the sample (a char score alone tops out near 0.75 on real text). Ordinary sentences score
    // 0.3-0.55 and return null; the scores in the comments are this class's own arithmetic
    // recomputed for each input. Production Auto-Detect does not use this path: it calls the
    // candidates-scoped detectLanguageFromWordsWithConfidence (see below).
    // =========================================================================

    /** Dense English (12 common words): en 0.663, next pt 0.389. */
    private val denseEnglish = "I think that it is time for you to go to the store and get some milk " +
        "for the kids as they have not had any with their breakfast on this day"

    @Test
    fun testDetectEnglishText_denseCommonWordsClearTheThreshold() {
        assertEquals("en", detector.detectLanguage(denseEnglish))
    }

    @Test
    fun testDetectSpanishText_denseCommonWordsClearTheThreshold() {
        // es 0.686, next pt 0.504
        val text = "el niño que vive en la casa de la esquina no tiene un perro para jugar con su " +
            "hermana y se queda solo por la tarde"
        assertEquals("es", detector.detectLanguage(text))
    }

    @Test
    fun testDetectFrenchText_denseCommonWordsClearTheThreshold() {
        // fr 0.679, next sv 0.470
        val text = "le chat de la voisine est dans le jardin et il ne veut pas rentrer pour manger " +
            "avec nous ce soir sur la terrasse"
        assertEquals("fr", detector.detectLanguage(text))
    }

    @Test
    fun testDetectGermanText_denseCommonWordsClearTheThreshold() {
        // de 0.681, next fr 0.397
        val text = "der Hund und die Katze sind in dem Garten und spielen mit dem Ball auf der " +
            "Wiese, das ist nicht ein Spiel für sich"
        assertEquals("de", detector.detectLanguage(text))
    }

    @Test
    fun testDetectSwedishText_denseCommonWordsClearTheThreshold() {
        // sv 0.805, next en 0.398
        val text = "jag har en katt som inte vill gå ut i regnet och det är för kallt att vara på " +
            "gården med den till kvällen om vi kan"
        assertEquals("sv", detector.detectLanguage(text))
    }

    @Test
    fun testOrdinarySentencesStayBelowTheThreshold() {
        // Best scores 0.515 (en), 0.465 (pt for Spanish), 0.439 (pt for French), 0.324 (de),
        // 0.341 (sv for Portuguese), 0.450 (sv): all below 0.6, so no language is returned.
        val sentences = listOf(
            "The quick brown fox jumps over the lazy dog. This is a sample English sentence with common words.",
            "Hola, como estas? Yo estoy muy bien, gracias por preguntar. Es un día hermoso.",
            "Bonjour, comment allez-vous? Je suis très content de vous voir aujourd'hui.",
            "Guten Tag, wie geht es Ihnen? Ich freue mich, Sie kennenzulernen.",
            "Olá, como você está? Eu estou muito bem, obrigado por perguntar.",
            "Jag gillar att läsa böcker och skriva brev till mina vänner varje dag i veckan.",
        )
        for (text in sentences) {
            assertNull("below the 0.6 threshold: $text", detector.detectLanguage(text))
        }
    }

    // =========================================================================
    // Edge cases
    // =========================================================================

    @Test
    fun testShortTextReturnsNull() {
        assertNull(detector.detectLanguage("Hi"))
        // Nine characters is still under MIN_TEXT_LENGTH, even for dense English words.
        assertNull(detector.detectLanguage("the to of"))
    }

    @Test
    fun testEmptyTextReturnsNull() {
        assertNull(detector.detectLanguage(""))
    }

    @Test
    fun testNullTextHandled() {
        assertNull(detector.detectLanguage(null))
    }

    @Test
    fun testMixedLanguageTextReturnsNull() {
        // Best en 0.247: no language reaches the threshold.
        assertNull(detector.detectLanguage("Hello world, hola mundo, bonjour le monde"))
    }

    // =========================================================================
    // Word-based detection tests
    // =========================================================================

    @Test
    fun testDetectLanguageFromWords_denseEnglishWordsClearTheThreshold() {
        assertEquals("en", detector.detectLanguageFromWords(denseEnglish.split(" ")))
    }

    @Test
    fun testDetectLanguageFromWords_shortWindowsStayBelowTheThreshold() {
        // en words: best de 0.324; es words: es 0.366; sv words: sv 0.503.
        assertNull(detector.detectLanguageFromWords(listOf("the", "and", "is", "are", "have", "been")))
        assertNull(detector.detectLanguageFromWords(listOf("hola", "como", "estas", "muy", "bien")))
        assertNull(
            detector.detectLanguageFromWords(
                listOf("och", "att", "det", "som", "har", "för", "inte", "med", "den", "av")
            )
        )
    }

    @Test
    fun testDetectLanguageFromEmptyWords() {
        assertNull(detector.detectLanguageFromWords(emptyList()))
    }

    @Test
    fun testDetectLanguageFromNullWords() {
        assertNull("Null word list should return null", detector.detectLanguageFromWords(null))
    }

    // =========================================================================
    // detectLanguageWithConfidence: no threshold, best among the candidates
    // =========================================================================

    private val englishSample =
        "The quick brown fox jumps over the lazy dog. This is a sample English sentence with common words."

    @Test
    fun testDetectLanguageWithConfidenceReturnsResultBelowThreshold() {
        // en 0.515: below detectLanguage's bar, still returned here for the caller to judge.
        val result = detector.detectLanguageWithConfidence(englishSample)
        assertNotNull(result)
        result!!
        assertEquals("en", result.language)
        assertTrue("confidence ${result.confidence}", result.confidence in 0.4f..0.6f)
        assertNull("six languages scored: no other", result.otherConfidence)
    }

    @Test
    fun testDetectLanguageWithConfidence_candidatesDecideTheWinner() {
        // Unscoped, the Spanish sentence scores higher as Portuguese (pt 0.465 > es 0.426); with
        // the pair Auto-Detect passes, Spanish wins (es 0.426 > en 0.342).
        val spanish = "Hola, como estas? Yo estoy muy bien, gracias por preguntar. Es un día hermoso."
        assertEquals("pt", detector.detectLanguageWithConfidence(spanish)!!.language)
        val scoped = detector.detectLanguageWithConfidence(spanish, setOf("en", "es"))
        assertNotNull(scoped)
        assertEquals("es", scoped!!.language)
        // The pair's other score is the English score on its own.
        val englishAlone = detector.detectLanguageWithConfidence(spanish, setOf("en"))!!
        assertEquals("en", englishAlone.language)
        assertEquals(englishAlone.confidence, scoped.otherConfidence!!, 1e-6f)
        assertTrue(scoped.confidence > scoped.otherConfidence!!)
    }

    @Test
    fun testDetectLanguageWithConfidence_scopedPairsPickTheirLanguage() {
        val cases = listOf(
            // text to (pair, expected): scores recomputed for each pair
            Triple("Guten Tag, wie geht es Ihnen? Ich freue mich, Sie kennenzulernen.", setOf("en", "de"), "de"),
            Triple("Olá, como você está? Eu estou muito bem, obrigado por perguntar.", setOf("es", "pt"), "pt"),
            Triple(
                "Jag gillar att läsa böcker och skriva brev till mina vänner varje dag i veckan.",
                setOf("en", "sv"),
                "sv"
            ),
        )
        for ((text, pair, expected) in cases) {
            val result = detector.detectLanguageWithConfidence(text, pair)
            assertNotNull("$pair: $text", result)
            assertEquals("$pair: $text", expected, result!!.language)
            assertNotNull("two scored: other is set", result.otherConfidence)
        }
    }

    @Test
    fun testDetectLanguageWithConfidence_candidateWithoutProfileIsNotScored() {
        assertNull(detector.detectLanguageWithConfidence(englishSample, setOf("it", "nl")))
        val result = detector.detectLanguageWithConfidence(englishSample, setOf("en", "it"))
        assertEquals("en", result!!.language)
        assertNull("only one candidate has a profile", result.otherConfidence)
    }

    @Test
    fun testDetectLanguageWithConfidenceNullInput() {
        assertNull("Null text should return null", detector.detectLanguageWithConfidence(null))
    }

    @Test
    fun testDetectLanguageWithConfidenceShortInput() {
        assertNull("Short text should return null", detector.detectLanguageWithConfidence("Hi"))
    }

    @Test
    fun testDetectLanguageFromWordsWithConfidence() {
        // en 0.372, next es/pt 0.306
        val words = listOf("the", "and", "is", "are", "have", "been", "this", "that")
        val result = detector.detectLanguageFromWordsWithConfidence(words)
        assertNotNull(result)
        assertEquals("en", result!!.language)
        // Same text, same score as the text entry point.
        assertEquals(
            detector.detectLanguageWithConfidence(words.joinToString(" "))!!.confidence,
            result.confidence,
            1e-6f
        )
    }

    @Test
    fun testDetectLanguageFromWordsWithConfidenceNull() {
        assertNull("Null word list should return null", detector.detectLanguageFromWordsWithConfidence(null))
    }

    @Test
    fun testDetectLanguageFromWordsWithConfidenceEmpty() {
        assertNull("Empty word list should return null", detector.detectLanguageFromWordsWithConfidence(emptyList()))
    }

    // =========================================================================
    // Unsupported language tests
    // =========================================================================

    @Test
    fun testUnsupportedLanguageReturnsFalse() {
        assertFalse("Japanese should not be supported", detector.isLanguageSupported("ja"))
    }

    @Test
    fun testUnsupportedLanguageCodeReturnsFalse() {
        assertFalse("Random code should not be supported", detector.isLanguageSupported("xx"))
    }

    // =========================================================================
    // Supported languages count
    // =========================================================================

    @Test
    fun testSupportedLanguagesCountAtLeastSix() {
        // #50: Now includes Swedish (sv)
        val languages = detector.getSupportedLanguages()
        assertTrue("Should support at least 6 languages (en, es, fr, pt, de, sv)", languages.size >= 6)
    }

    // =========================================================================
    // #50 — Swedish language support
    // =========================================================================

    @Test
    fun testSwedishIsSupported() {
        assertTrue("Swedish should be supported", detector.isLanguageSupported("sv"))
    }

    @Test
    fun testDetectSwedishWithConfidence() {
        // sv 0.465, next en 0.440
        val text = "Det var en gång en kung som bodde i ett slott och hade många tjänare som hjälpte honom varje dag."
        val result = detector.detectLanguageWithConfidence(text)
        assertNotNull(result)
        assertEquals("Should detect Swedish", "sv", result!!.language)
        assertTrue("Confidence should be positive", result.confidence > 0f)
    }
}
