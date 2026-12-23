package tribixbite.cleverkeys.swipe

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import tribixbite.cleverkeys.StaticContextLm
import java.io.File
import java.security.MessageDigest

/** The re-ranking rule ([SwipeSentenceContext]) and the shipped model it reads (`lm_swipe/`). */
class SwipeSentenceContextTest {

    private fun ordered(words: List<String>, scores: List<Int>, ratios: Map<String, Float>): List<String> =
        SwipeSentenceContext.order(words, scores) { ratios.getValue(it) }?.map { words[it] } ?: words

    @Test
    fun aCloseRunnerUpTheContextFavoursTakesTheTop() {
        assertThat(ordered(listOf("live", "life"), listOf(520, 460), mapOf("live" to 0.5f, "life" to 6f)))
            .containsExactly("life", "live").inOrder()
    }

    @Test
    fun aConfidentSwipeIsNotOverturned() {
        // 0.2 * ln(1000 / 0.5) is about 1.5 nats; 950 against 40 is about 3.2.
        assertThat(SwipeSentenceContext.order(listOf("live", "life"), listOf(950, 40)) { if (it == "life") 1000f else 0.5f })
            .isNull()
    }

    @Test
    fun equalRatiosMoveNothing() {
        assertThat(SwipeSentenceContext.order(listOf("a", "b", "c"), listOf(400, 400, 200)) { 0.3f }).isNull()
    }

    @Test
    fun twoSpellingsOfOneSurfaceKeepTheirOrder() {
        // Alone, 40 against 0.01 would swap them: the apostrophe choice is not this rule's to make.
        assertThat(SwipeSentenceContext.order(listOf("were", "we're"), listOf(500, 490)) { if (it == "were") 0.01f else 40f })
            .isNull()
    }

    @Test
    fun aSlateWithoutMatchingScoresIsLeftAlone() {
        assertThat(SwipeSentenceContext.order(listOf("a", "b"), listOf(5)) { 1f }).isNull()
        assertThat(SwipeSentenceContext.order(listOf("a"), listOf(5)) { 1f }).isNull()
    }

    @Test
    fun theShippedModelIsTheOneTheBuilderWrote() {
        val bytes = File("src/main/assets/${StaticContextLm.swipeAssetNameFor("en")}").readBytes()
        val side = org.json.JSONObject(File("src/main/assets/lm_swipe/en.json").readText())
        val lm = StaticContextLm.parse(bytes)
        assertWithMessage("rebuild with scripts/build_static_lm.py --profile swipe")
            .that(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
            .isEqualTo(side.getString("sha256"))
        val corpus = side.getJSONObject("corpus")
        val weights = corpus.getJSONObject("weights")
        assertWithMessage("SwipeSentenceContext.CORPUS_TOKENS must match the shipped model")
            .that(weights.keys().asSequence().sumOf { weights.getDouble(it) * corpus.getJSONObject("trainTokens").getDouble(it) })
            .isWithin(1.0).of(SwipeSentenceContext.CORPUS_TOKENS)
        assertThat(lm.language).isEqualTo("en")
        assertThat(lm.pairCount).isEqualTo(side.getInt("pairs"))
        // The point of this model: frequent words keep far more than the tap model's 20.
        assertThat(lm.top("the", Int.MAX_VALUE).size).isGreaterThan(1_000)
        assertThat(bytes.size).isAtMost(1024 * 1024)
        assertThat(lm.retainedBytes()).isAtMost(2_000_000L)
    }

    @Test
    fun theShippedModelSettlesEverydayPairs() {
        val lm = StaticContextLm.parse(File("src/main/assets/lm_swipe/en.cklm").readBytes())
        for ((prev, right, wrong) in listOf(
            Triple("my", "life", "live"), Triple("i", "am", "an"),
            Triple("square", "meter", "matter"),
        )) {
            assertWithMessage("$prev $right over $wrong")
                .that(SwipeSentenceContext.order(listOf(wrong, right), listOf(505, 495)) { SwipeSentenceContext.ratio(lm, prev, it) })
                .containsExactly(1, 0).inOrder()
        }
    }

    @Test
    fun aWordTheModelNeverHeardOfIsNotPushedDown() {
        // The rule before 2026-12-22 gave `socket` after "the" its boost and `docker`, which the
        // corpus did not name, the row's penalty: a correct swipe of a new word lost its slot.
        val lm = StaticContextLm.parse(File("src/main/assets/lm_swipe/en.cklm").readBytes())
        val unnamed = "zyzzyva"
        assertThat(lm.contains(unnamed)).isFalse()
        for (prev in listOf("the", "my", "a")) {
            assertWithMessage(prev).that(SwipeSentenceContext.ratio(lm, prev, unnamed)).isEqualTo(1f)
            assertWithMessage(prev).that(lm.contextRatio(prev, unnamed)).isLessThan(1f)
        }
        // A common word that should have followed "the" and did not is still held back.
        assertThat(SwipeSentenceContext.ratio(lm, "the", "am")).isLessThan(0.6f)
    }
}
