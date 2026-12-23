package tribixbite.cleverkeys.swipe

import tribixbite.cleverkeys.StaticContextLm
import tribixbite.cleverkeys.swipe.ctc.CtcAzProjection
import kotlin.math.ln

/**
 * Sentence context for swipes: re-ranks a decoded slate by how well each word follows the word
 * before the cursor, using the shipped `assets/lm_swipe/<lang>.cklm`.
 *
 * ```
 * adjusted_i = ln(max(score_i, 1)) + WEIGHT * ln(P(w_i | prev) / P(w_i))
 * ```
 *
 * `score_i` is the slate's softmax permille, so differences of `ln(score)` are differences of the
 * decoder's own final scores. The ratio is [ratio]: above 1 for a word the previous one makes
 * likelier, below 1 for one that should have followed it in the corpus and did not, and 1 for a
 * word too rare for the corpus to say anything about.
 *
 * Unlike [SwipeContextRescorer] this reads SHIPPED data only: identical on every install, nothing
 * learned is read or written. It can only reorder words the decoder already offered.
 *
 * [WEIGHT] was picked on one half of 5,943 held-out human swipes placed in real sentences and
 * read once on the other half: 92.05 % -> 93.07 % correct, 45 fixed / 15 broken. At 0.4 it breaks
 * as many as it fixes, so do not raise it without rerunning that evaluation
 * (`docs/eval/2026-12-22-swipe-context-and-tolerance.md`). German took the same constants untuned:
 * 84.21 % -> 85.61 % of 3,432 human swipes in their real sentences, 72 fixed / 24 broken
 * (`docs/eval/2026-12-23-german-swipe-context.md`).
 */
object SwipeSentenceContext {

    /** Share of the language model's log-odds added to the decoder's log-score. */
    const val WEIGHT = 0.2

    /**
     * Pseudo-count of [StaticContextLm.evidenceRatio]: how many expected occurrences it takes
     * before "never seen after this word" counts against a candidate.
     */
    const val PRIOR = 0.1

    /**
     * The languages with a model and a passed evaluation, as base subtags, each with the weighted
     * training tokens of its `lm_swipe/<lang>.cklm` (Σ trainTokens · weights in its sidecar).
     */
    val CORPUS_TOKENS: Map<String, Double> = mapOf("en" to 10_335_604.0, "de" to 6_453_602.5)

    /** How much [previous] speaks for ([word] above 1) or against it, by the shipped swipe model. */
    fun ratio(lm: StaticContextLm, previous: String, word: String): Float =
        lm.evidenceRatio(previous, word, CORPUS_TOKENS.getValue(lm.language), PRIOR).toFloat()

    /**
     * The new order of the slate as indices into [words], or null when nothing moves.
     *
     * Spellings of one letter surface (`were` / `we're`, `musste` / `müsste`) share the first one's
     * ratio, so their order never changes here: the apostrophe choice belongs to
     * [ContractionContextChooser], which was evaluated for it, and the accent choice was not
     * evaluated.
     *
     * @param scores softmax permille, parallel to [words].
     * @param ratioOf P(word | prev) / P(word); must be positive.
     */
    fun order(words: List<String>, scores: List<Int>, ratioOf: (String) -> Float): List<Int>? {
        if (words.size < 2 || scores.size != words.size) return null
        val surfaces = words.map { CtcAzProjection.project(it) ?: it }
        val ratios = FloatArray(words.size)
        val adjusted = DoubleArray(words.size)
        for (i in words.indices) {
            val first = surfaces.indexOf(surfaces[i])
            ratios[i] = if (first < i) ratios[first] else ratioOf(words[i])
            adjusted[i] = ln(maxOf(scores[i], 1).toDouble()) + WEIGHT * ln(ratios[i].toDouble())
        }
        // sortedByDescending is stable: equal scores keep the decoder's order.
        val order = words.indices.sortedByDescending { adjusted[it] }
        return order.takeIf { o -> o.indices.any { o[it] != it } }
    }
}
