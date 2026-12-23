package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import tribixbite.cleverkeys.StaticContextLmFixtures.dequantised

/**
 * The CKLM v1 loader contract, pinned against hand-built models (see [StaticContextLmFixtures]).
 *
 * The shipped asset is covered separately by [StaticLmAssetDriftTest]; these tests hold the
 * FORMAT and the arithmetic still while the asset is rebuilt.
 */
class StaticContextLmTest {

    private val unigrams = mapOf(
        "the" to 0.05, "to" to 0.03, "a" to 0.025, "i" to 0.02, "want" to 0.001,
        "go" to 0.002, "be" to 0.004, "end" to 0.0003, "café" to 0.00001, "don't" to 0.002,
        "know" to 0.001,
    )
    private val table = mapOf(
        "want" to mapOf("to" to 0.6, "a" to 0.1, "the" to 0.05),
        "to" to mapOf("be" to 0.08, "go" to 0.04, "the" to 0.07),
        "the" to mapOf("end" to 0.004, "café" to 0.001),
        "i" to mapOf("don't" to 0.05, "want" to 0.03),
        "don't" to mapOf("know" to 0.3),
    )
    private val lm = StaticContextLm.parse(StaticContextLmFixtures.encode(unigrams, table))

    @Test
    fun `a header claiming more words than the file can hold fails as a parse error`() {
        // Review 2026-11-14 (low): IntArray(vocabSize + 1) was allocated before vocabSize was
        // bounded, so a corrupt header threw OutOfMemoryError / NegativeArraySizeException on
        // the loader thread, which BigramModel.loadStaticLm (catching IllegalArgumentException)
        // did not handle.
        val bytes = StaticContextLmFixtures.encode(unigrams, table)
        val huge = Int.MAX_VALUE - 1   // IntArray(huge + 1) cannot be allocated
        for (i in 0 until 4) bytes[12 + i] = (huge ushr (8 * i)).toByte()
        val thrown = runCatching { StaticContextLm.parse(bytes) }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `header counts are read back`() {
        assertThat(lm.language).isEqualTo("en")
        assertThat(lm.vocabSize).isEqualTo(unigrams.size)
        assertThat(lm.prevCount).isEqualTo(table.size)
        assertThat(lm.pairCount).isEqualTo(table.values.sumOf { it.size })
    }

    @Test
    fun `listed pairs return the quantised conditional probability`() {
        assertThat(lm.probability("want", "to")).isWithin(1e-6f).of(dequantised(0.6))
        assertThat(lm.probability("to", "the")).isWithin(1e-6f).of(dequantised(0.07))
        // Case-insensitive on the query, like every context lookup.
        assertThat(lm.probability("Want", "TO")).isWithin(1e-6f).of(dequantised(0.6))
    }

    @Test
    fun `unigram is the quantised marginal and zero for unknown words`() {
        assertThat(lm.unigram("the")).isWithin(1e-6f).of(dequantised(0.05))
        assertThat(lm.unigram("zebra")).isEqualTo(0f)
        assertThat(lm.contains("zebra")).isFalse()
        assertThat(lm.contains("the")).isTrue()
    }

    @Test
    fun `non-ascii and apostrophe words resolve`() {
        assertThat(lm.probability("the", "café")).isWithin(1e-7f).of(dequantised(0.001))
        assertThat(lm.probability("i", "don't")).isWithin(1e-6f).of(dequantised(0.05))
        assertThat(lm.probability("don't", "know")).isWithin(1e-6f).of(dequantised(0.3))
    }

    @Test
    fun `top continuations are best first, ties by word, capped at k`() {
        val top = lm.top("to", 2)
        assertThat(top.map { it.word }).containsExactly("be", "the").inOrder()
        assertThat(top[0].probability).isWithin(1e-6f).of(dequantised(0.08))
        assertThat(lm.top("to", 10).map { it.word }).containsExactly("be", "the", "go").inOrder()
        assertThat(lm.top("zebra", 3)).isEmpty()
        assertThat(lm.top("to", 0)).isEmpty()
    }

    @Test
    fun `context ratio is P(w given prev) over P(w) for a listed pair`() {
        val expected = dequantised(0.6) / dequantised(0.03)
        assertThat(lm.contextRatio("want", "to")).isWithin(1e-3f).of(expected)
    }

    @Test
    fun `context ratio for an unlisted word is the previous word's backoff mass`() {
        // alpha(want) = (1 - sum listed P(v|want)) / (1 - sum listed P(v))
        val listedCond = dequantised(0.6) + dequantised(0.1) + dequantised(0.05)
        val listedMarg = dequantised(0.03) + dequantised(0.025) + dequantised(0.05)
        val alpha = (1f - listedCond) / (1f - listedMarg)
        assertThat(lm.contextRatio("want", "go")).isWithin(1e-4f).of(alpha)
        // A word the model has never seen gets the same backoff — it is unlisted too.
        assertThat(lm.contextRatio("want", "zebra")).isWithin(1e-4f).of(alpha)
        // And probability() is alpha x P(w) for a known unlisted word.
        assertThat(lm.probability("want", "go")).isWithin(1e-6f).of(alpha * dequantised(0.002))
    }

    @Test
    fun `evidence ratio penalises a missing pair only when the corpus had a chance to show it`() {
        val alpha = lm.contextRatio("want", "go").toDouble()
        // "go" was expected often after "want" in a large corpus: absence is evidence.
        assertThat(lm.evidenceRatio("want", "go", 1e9, 0.1)).isWithin(1e-3).of(alpha)
        // In a tiny one it was not expected at all: neutral.
        assertThat(lm.evidenceRatio("want", "go", 1.0, 0.1)).isWithin(1e-2).of(1.0)
        // A word the model does not name is neutral at any size.
        assertThat(lm.evidenceRatio("want", "zebra", 1e9, 0.1)).isEqualTo(1.0)
        assertThat(lm.evidenceRatio("zebra", "to", 1e9, 0.1)).isEqualTo(1.0)
    }

    @Test
    fun `evidence ratio of a well attested pair is the plain ratio`() {
        assertThat(lm.evidenceRatio("want", "to", 1e9, 0.1)).isWithin(1e-2).of(lm.contextRatio("want", "to").toDouble())
        val rare = lm.evidenceRatio("want", "to", 10.0, 0.1)
        assertThat(rare).isGreaterThan(1.0)
        assertThat(rare).isLessThan(lm.contextRatio("want", "to").toDouble())
    }

    @Test
    fun `listed probability has no backoff`() {
        assertThat(lm.listedProbability("want", "to")).isWithin(1e-6f).of(dequantised(0.6))
        assertThat(lm.listedProbability("want", "go")).isEqualTo(0f)
        assertThat(lm.listedProbability("zebra", "to")).isEqualTo(0f)
    }

    @Test
    fun `unknown previous word is neutral`() {
        assertThat(lm.contextRatio("zebra", "to")).isEqualTo(1f)
        assertThat(lm.contextRatio("", "to")).isEqualTo(1f)
        assertThat(lm.probability("zebra", "to")).isEqualTo(0f)
        assertThat(lm.hasContext("zebra")).isFalse()
        assertThat(lm.hasContext("want")).isTrue()
    }

    @Test
    fun `malformed input is rejected, never half-loaded`() {
        val good = StaticContextLmFixtures.encode(unigrams, table)
        assertThrows(IllegalArgumentException::class.java) {
            StaticContextLm.parse(StaticContextLmFixtures.encode(unigrams, table, magic = "CKLX"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            StaticContextLm.parse(StaticContextLmFixtures.encode(unigrams, table, version = 2))
        }
        assertThrows(IllegalArgumentException::class.java) { StaticContextLm.parse(good.copyOf(20)) }
        assertThrows(IllegalArgumentException::class.java) { StaticContextLm.parse(good.copyOf(good.size - 1)) }
    }

    @Test
    fun `retained size accounts for every array it keeps`() {
        assertThat(lm.retainedBytes()).isGreaterThan(0L)
        assertThat(lm.retainedBytes()).isLessThan(64L * 1024)
    }

    // ── REPLACE-bucket contraction aliases (2026-09-29 lookup fix) ───────────────────────────
    //
    // The model names DISPLAY forms (`don't`, `c'est`) while the tap predictor's candidates are
    // the apostrophe-free dictionary keys (`dont`, `cest`). Before the fix those keys missed the
    // display form's statistics both as the candidate and as the previous word.

    /** English-shaped model: `dont` is ALSO a vocab word (the corpus' own typo tokens). */
    private val enAliased = StaticContextLm.parse(
        StaticContextLmFixtures.encode(
            unigrams = mapOf(
                "i" to 0.02, "don't" to 0.002, "dont" to 0.00005, "know" to 0.001, "think" to 0.001,
                "very" to 0.001, "well" to 0.0008, "we'll" to 0.0002, "see" to 0.001,
            ),
            table = mapOf(
                "i" to mapOf("don't" to 0.05, "think" to 0.02),
                "don't" to mapOf("know" to 0.3, "think" to 0.05),
                "very" to mapOf("well" to 0.02),
                "we'll" to mapOf("see" to 0.2),
            ),
        )
    )

    /** The English REPLACE bucket as ContractionManager holds it: `well` is PAIRED, so absent. */
    private val enReplace = mapOf("dont" to "don't", "im" to "i'm", "cant" to "can't")

    @Test
    fun `a REPLACE key gets its display form's boost as the candidate`() {
        val fixed = enAliased.withReplaceAliases(enReplace)
        val display = fixed.contextRatio("i", "don't")
        assertThat(display).isGreaterThan(1f)
        assertThat(fixed.contextRatio("i", "dont")).isEqualTo(display)
        // The unaliased model gives the key only the backoff ratio (the bug).
        assertThat(enAliased.contextRatio("i", "dont")).isLessThan(1f)
        assertThat(fixed.probability("i", "dont")).isEqualTo(fixed.probability("i", "don't"))
        assertThat(fixed.unigram("dont")).isEqualTo(fixed.unigram("don't"))
    }

    @Test
    fun `a REPLACE key as the previous word reads the display form's continuations`() {
        val fixed = enAliased.withReplaceAliases(enReplace)
        assertThat(fixed.hasContext("dont")).isTrue()
        assertThat(fixed.contextRatio("dont", "know")).isEqualTo(fixed.contextRatio("don't", "know"))
        // Next-word yields DISPLAY forms — what the bar shows — never the alias key.
        assertThat(fixed.top("dont", 5)).isEqualTo(fixed.top("don't", 5))
        assertThat(fixed.top("i", 5).map { it.word }).contains("don't")
        assertThat(fixed.top("i", 5).map { it.word }).doesNotContain("dont")
        // Unfixed: the typo token has no continuations, so the context was dropped entirely.
        assertThat(enAliased.hasContext("dont")).isFalse()
    }

    @Test
    fun `a PAIRED base keeps its own statistics`() {
        // `well` is a word (PAIRED bucket: we'll is only offered alongside it), never an alias.
        val fixed = enAliased.withReplaceAliases(enReplace)
        assertThat(fixed.contextRatio("very", "well")).isEqualTo(enAliased.contextRatio("very", "well"))
        assertThat(fixed.contextRatio("very", "well")).isGreaterThan(1f)
        assertThat(fixed.hasContext("well")).isFalse() // we'll's continuations are not well's
    }

    @Test
    fun `an alias whose display form the model does not name is dropped`() {
        val fixed = enAliased.withReplaceAliases(enReplace)
        assertThat(fixed.aliasCount).isEqualTo(1) // only dont → don't; i'm and can't are not in the vocab
        assertThat(fixed.contains("im")).isFalse()
        assertThat(fixed.retainedBytes()).isGreaterThan(enAliased.retainedBytes())
        assertThat(enAliased.withReplaceAliases(emptyMap()).aliasCount).isEqualTo(0)
    }

    @Test
    fun `french elisions resolve through their REPLACE key, PAIRED bases stay words`() {
        val fr = StaticContextLm.parse(
            StaticContextLmFixtures.encode(
                unigrams = mapOf(
                    "et" to 0.03, "c'est" to 0.01, "la" to 0.04, "lune" to 0.0001, "l'une" to 0.0003,
                    "vrai" to 0.0005, "des" to 0.02, "pleine" to 0.0002,
                ),
                table = mapOf(
                    "et" to mapOf("c'est" to 0.05, "la" to 0.06),
                    "c'est" to mapOf("vrai" to 0.02, "la" to 0.1),
                    "pleine" to mapOf("lune" to 0.1),
                    "l'une" to mapOf("des" to 0.5),
                ),
                language = "fr",
            )
        )
        // contractions_fr.json holds cest → c'est (REPLACE); lune lives in contraction_pairs_fr.json.
        val fixed = fr.withReplaceAliases(mapOf("cest" to "c'est", "jai" to "j'ai"))
        assertThat(fixed.contextRatio("et", "cest")).isEqualTo(fixed.contextRatio("et", "c'est"))
        assertThat(fixed.contextRatio("et", "cest")).isGreaterThan(1f)
        assertThat(fixed.contextRatio("cest", "vrai")).isEqualTo(fixed.contextRatio("c'est", "vrai"))
        assertThat(fixed.top("cest", 3).map { it.word }).containsExactly("la", "vrai").inOrder()
        // lune keeps its own reading: after "pleine" it is boosted, and it does not inherit l'une's context.
        assertThat(fixed.contextRatio("pleine", "lune")).isEqualTo(fr.contextRatio("pleine", "lune"))
        assertThat(fixed.hasContext("lune")).isFalse()
        assertThat(fr.contextRatio("et", "cest")).isLessThan(1f) // the bug
    }

    // ── RatioShape (2026-09-29 ratio-shape measurement) ─────────────────────────────────────

    @Test
    fun `every ratio shape leaves boosts and the neutral ratio unchanged`() {
        for (shape in StaticContextLm.RatioShape.entries) {
            for (r in floatArrayOf(1f, 1.5f, 4f, 27.5f)) {
                assertThat(shape.apply(r)).isEqualTo(r)
            }
        }
    }

    @Test
    fun `FLOOR_ONE removes every penalty`() {
        val s = StaticContextLm.RatioShape.FLOOR_ONE
        assertThat(s.apply(0.51f)).isEqualTo(1f)
        assertThat(s.apply(0.05f)).isEqualTo(1f)
        assertThat(s.apply(lm.contextRatio("want", "go"))).isEqualTo(1f) // an unlisted word's backoff
    }

    @Test
    fun `FLOOR_HALF caps the penalty at one half`() {
        val s = StaticContextLm.RatioShape.FLOOR_HALF
        assertThat(s.apply(0.8f)).isEqualTo(0.8f)
        assertThat(s.apply(0.5f)).isEqualTo(0.5f)
        assertThat(s.apply(0.2f)).isEqualTo(0.5f)
    }

    @Test
    fun `SQRT_BELOW_ONE tempers the penalty to its square root`() {
        val s = StaticContextLm.RatioShape.SQRT_BELOW_ONE
        assertThat(s.apply(0.25f)).isWithin(1e-6f).of(0.5f)
        assertThat(s.apply(0.81f)).isWithin(1e-6f).of(0.9f)
    }

    @Test
    fun `shipped ratio shape is the 2026-10-25 per-language rule`() {
        // Pre-registered, decided once on fresh populations (docs/eval/2026-10-25-static-lm-floor-one-prereg.md):
        // English kept RAW (prefix-1 -0.09 pt), the other five shipped languages passed for FLOOR_ONE.
        assertThat(StaticContextLm.shippedRatioShape("en")).isEqualTo(StaticContextLm.RatioShape.RAW)
        for (lang in listOf("de", "fr", "it", "pt", "sv")) {
            assertThat(StaticContextLm.shippedRatioShape(lang)).isEqualTo(StaticContextLm.RatioShape.FLOOR_ONE)
        }
        // Any language not decided by that run (es ships no LM; imported packs) stays RAW.
        for (lang in listOf("es", "nl", "pl", "")) {
            assertThat(StaticContextLm.shippedRatioShape(lang)).isEqualTo(StaticContextLm.RatioShape.RAW)
        }
    }

    @Test
    fun `RAW is the identity`() {
        for (r in floatArrayOf(0.05f, 0.5f, 0.99f, 1f, 3f)) {
            assertThat(StaticContextLm.RatioShape.RAW.apply(r)).isEqualTo(r)
        }
    }
}
