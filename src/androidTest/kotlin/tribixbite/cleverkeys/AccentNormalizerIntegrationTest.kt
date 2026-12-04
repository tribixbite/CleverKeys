package tribixbite.cleverkeys

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Integration tests for AccentNormalizer in Android context.
 * Verifies accent handling works correctly with real Android locale/unicode support.
 */
@RunWith(AndroidJUnit4::class)
class AccentNormalizerIntegrationTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
    }

    // =========================================================================
    // French accent tests
    // =========================================================================

    @Test
    fun testFrenchAccents() {
        assertEquals("cafe", AccentNormalizer.normalize("café"))
        assertEquals("ecole", AccentNormalizer.normalize("école"))
        assertEquals("francais", AccentNormalizer.normalize("français"))
        assertEquals("garcon", AccentNormalizer.normalize("garçon"))
    }

    @Test
    fun testFrenchCircumflex() {
        assertEquals("foret", AccentNormalizer.normalize("forêt"))
        assertEquals("hotel", AccentNormalizer.normalize("hôtel"))
        assertEquals("ile", AccentNormalizer.normalize("île"))
    }

    @Test
    fun testFrenchTrema() {
        assertEquals("noel", AccentNormalizer.normalize("noël"))
        assertEquals("naive", AccentNormalizer.normalize("naïve"))
    }

    // =========================================================================
    // Spanish accent tests
    // =========================================================================

    @Test
    fun testSpanishAccents() {
        assertEquals("espanol", AccentNormalizer.normalize("español"))
        assertEquals("nino", AccentNormalizer.normalize("niño"))
        assertEquals("manana", AccentNormalizer.normalize("mañana"))
    }

    @Test
    fun testSpanishAcuteAccents() {
        assertEquals("rapido", AccentNormalizer.normalize("rápido"))
        assertEquals("telefono", AccentNormalizer.normalize("teléfono"))
        assertEquals("musica", AccentNormalizer.normalize("música"))
    }

    @Test
    fun testSpanishInvertedMarks() {
        // Lowercased and stripped of accents; the inverted marks are punctuation and are kept.
        assertEquals("¿como estas?", AccentNormalizer.normalize("¿Cómo estás?"))
        assertEquals("¡hola!", AccentNormalizer.normalize("¡Hola!"))
    }

    // =========================================================================
    // German accent tests
    // =========================================================================

    @Test
    fun testGermanUmlauts() {
        assertEquals("munchen", AccentNormalizer.normalize("münchen"))
        assertEquals("uber", AccentNormalizer.normalize("über"))
        assertEquals("gross", AccentNormalizer.normalize("groß"))
    }

    @Test
    fun testGermanEszett() {
        // ß has no NFD decomposition; the special-letter table maps it to "ss".
        assertEquals("strasse", AccentNormalizer.normalize("straße"))
    }

    // =========================================================================
    // Portuguese accent tests
    // =========================================================================

    @Test
    fun testPortugueseAccents() {
        assertEquals("portugues", AccentNormalizer.normalize("português"))
        assertEquals("aviao", AccentNormalizer.normalize("avião"))
        assertEquals("coracao", AccentNormalizer.normalize("coração"))
    }

    @Test
    fun testPortugueseTilde() {
        assertEquals("nao", AccentNormalizer.normalize("não"))
        assertEquals("sao", AccentNormalizer.normalize("são"))
    }

    // =========================================================================
    // Mixed text tests
    // =========================================================================

    @Test
    fun testMixedAccentedText() {
        assertEquals("cafe resume naive", AccentNormalizer.normalize("Café résumé naïve"))
    }

    @Test
    fun testNonAccentedText() {
        // ASCII input takes the fast path: lowercased only.
        assertEquals("hello world", AccentNormalizer.normalize("Hello World"))
    }

    @Test
    fun testAccentedUppercase() {
        // normalize() always lowercases (its contract), accented capitals included.
        assertEquals("cafe", AccentNormalizer.normalize("CAFÉ"))
    }

    // =========================================================================
    // Edge cases
    // =========================================================================

    @Test
    fun testEmptyString() {
        assertEquals("", AccentNormalizer.normalize(""))
    }

    @Test
    fun testOnlyAccents() {
        // String with just combining diacritical marks — NFD + mark-stripping
        // must reduce it to the empty string.
        val result = AccentNormalizer.normalize("́̀̂")
        assertEquals("Combining marks alone must normalize to empty", "", result)
    }

    @Test
    fun testLongAccentedText() {
        val input = "Éléphant café résumé naïve straße über München"
        val result = AccentNormalizer.normalize(input)

        // normalize() lowercases, expands ß→ss, then strips diacritics
        assertEquals(
            "Full sentence must normalize deterministically",
            "elephant cafe resume naive strasse uber munchen", result
        )
    }

    @Test
    fun testUnicodeNormalization() {
        // Test composed vs decomposed forms
        val composed = "é" // Single codepoint
        val decomposed = "é" // e + combining accent

        val normalizedComposed = AccentNormalizer.normalize(composed)
        val normalizedDecomposed = AccentNormalizer.normalize(decomposed)

        assertEquals("Both forms should normalize the same",
            normalizedComposed, normalizedDecomposed)
    }

    // =========================================================================
    // Performance test
    // =========================================================================

    /**
     * 1000 normalizations within 500 ms, measured as the BEST of five batches after a warm-up.
     *
     * One cold batch failed on a CI emulator (2026-12-04, the first test of its shard: cold JIT on
     * a just-booted emulator) with no code change. Noise slows some batches; a real regression
     * (a regex or table rebuilt per call) slows every batch, so the best batch still catches it.
     */
    @Test
    fun testNormalizationPerformance() {
        val input = "Café résumé naïve über München"
        repeat(200) { AccentNormalizer.normalize(input) }

        val batchesMs = List(5) {
            val start = System.nanoTime()
            repeat(1000) { AccentNormalizer.normalize(input) }
            (System.nanoTime() - start) / 1_000_000
        }

        assertTrue(
            "1000 normalizations should complete in under 500ms (best of 5 batches; batches ms: $batchesMs)",
            batchesMs.min() < 500,
        )
    }
}
