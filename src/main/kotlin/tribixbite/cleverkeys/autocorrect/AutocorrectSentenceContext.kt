package tribixbite.cleverkeys.autocorrect

import tribixbite.cleverkeys.StaticContextLm
import tribixbite.cleverkeys.swipe.ContractionContextChooser
import tribixbite.cleverkeys.swipe.SwipeSentenceContext
import kotlin.math.ln

/**
 * The previous word's say in space-bar autocorrect: `only` rather than `on` for `ony` after "we",
 * `might` rather than `high` for `migh` after "it".
 *
 * It only chooses BETWEEN corrections the channel ranking already found plausible
 * (`WordPredictor.channelDecide`); whether the typed word is corrected at all is decided on the
 * winner's own cost, as without context. Shipped data only (`lm_swipe/en.cklm`, the model swipes
 * use): nothing the user typed before is learned from or stored. English alone: with a second
 * language active, a word of the other language would be judged by an English corpus.
 *
 * [WEIGHT] and [PRIOR] come from `docs/eval/2026-12-22-context-autocorrect.md`: on 24,571 typos
 * read once they fixed 377 and broke 71. A larger weight fixes few more and breaks
 * corrections that were right, which costs the user more; rerun that evaluation before a change.
 */
object AutocorrectSentenceContext {

    /** Share of the language model's log-odds taken off a candidate's cost. */
    const val WEIGHT = 0.1f

    /** Pseudo-count of [StaticContextLm.evidenceRatio]. */
    const val PRIOR = 1.0

    /** The one language with a model and an evaluation, as a base subtag. */
    const val LANGUAGE = "en"

    /** What [previous] adds to the cost of correcting to [word]: negative for a likely follower. */
    fun cost(lm: StaticContextLm, previous: String, word: String): Float =
        -WEIGHT * ln(lm.evidenceRatio(previous, word, SwipeSentenceContext.CORPUS_TOKENS.getValue(lm.language), PRIOR)).toFloat()

    /**
     * The word before [typed] in its own sentence, "" when [typed] starts one, or null when
     * [textBeforeCursor] does not end in [typed] (optionally with the space just committed), so
     * the editor cannot be trusted about what precedes it.
     */
    fun previousWord(textBeforeCursor: String?, typed: String): String? {
        val text = textBeforeCursor?.removeSuffix(" ") ?: return null
        if (typed.isEmpty() || !text.endsWith(typed)) return null
        return ContractionContextChooser.previousWord(text.dropLast(typed.length)).orEmpty()
    }
}
