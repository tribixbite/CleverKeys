package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.autocorrect.SecondaryBypassEval
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Pre-tag audit P1 (2026-12-02): completion scoring resolves its context-dependent inputs once per
 * prediction ([WordPredictor] `completionScoring`, `ContextModel.contextBoostFor`) instead of per
 * candidate. This pins that the result is IDENTICAL to the per-candidate path it replaced
 * (`WordPredictor.perCandidateContextScoring`, kept as the reference): the same bar (words, scores
 * and provenance breakdowns) and the same score breakdown for EVERY candidate of the prefix bucket,
 * over the shipped en and en+fr dictionaries with a full learned store
 * ([CompletionScoringFixture]), with no context, one and two words of context, a context word of
 * the secondary, and an out-of-dictionary context word.
 *
 * Mock tier (`Log`/`Trace`, [SecondaryBypassEval.setUpClass]).
 */
class CompletionScoringEquivalenceTest {

    companion object {
        private val scheduler = ScheduledThreadPoolExecutor(1)

        @JvmStatic
        @BeforeClass
        fun setUpClass() = SecondaryBypassEval.setUpClass()

        @JvmStatic
        @AfterClass
        fun tearDownClass() {
            SecondaryBypassEval.tearDownClass()
            scheduler.shutdownNow()
            scheduler.awaitTermination(2, TimeUnit.SECONDS)
        }

        private val PREFIXES = listOf("t", "th", "a", "w", "p", "j", "q", "m", "c", "s", "l", "e")
        private val CONTEXTS = listOf(
            emptyList(),
            listOf("the"),
            listOf("i", "want"),
            listOf("of", "the"),
            listOf("je"),
            listOf("c'est"),
            listOf("de", "la"),
            listOf("zzqx"),
            listOf("the", "zzqx"),
        )
    }

    @Test
    fun englishOnly() = assertSamePaths(CompletionScoringFixture.predictor("en", null, scheduler), "en")

    @Test
    fun englishWithFrench() = assertSamePaths(CompletionScoringFixture.predictor("en", "fr", scheduler), "en+fr")

    private fun assertSamePaths(p: WordPredictor, label: String) {
        var boosted = 0
        for (context in CONTEXTS) for (prefix in PREFIXES) {
            val where = "$label '$prefix' after $context"
            p.perCandidateContextScoring = true
            val legacy = p.predictWordsWithContext(prefix, context)
            p.perCandidateContextScoring = false
            val current = p.predictWordsWithContext(prefix, context)
            assertWithMessage("$where: words").that(current.words).isEqualTo(legacy.words)
            assertWithMessage("$where: scores").that(current.scores).isEqualTo(legacy.scores)
            assertWithMessage("$where: breakdowns")
                .that(current.metas?.map { it.breakdown }).isEqualTo(legacy.metas?.map { it.breakdown })

            // Every candidate of the bucket, not only the bar's top N.
            for (word in p.prefixBucket(prefix)) {
                p.perCandidateContextScoring = true
                val old = p.explainScore(word, prefix, context)
                p.perCandidateContextScoring = false
                val new = p.explainScore(word, prefix, context)
                assertWithMessage("$where: $word").that(new).isEqualTo(old)
                if ((new?.dynamicContextBoost ?: 1f) > 1f) boosted++
            }
        }
        assertWithMessage("$label: the fixture's learned store boosts candidates (not a vacuous comparison)")
            .that(boosted).isAtLeast(20)
    }

    @Suppress("UNCHECKED_CAST")
    private fun WordPredictor.prefixBucket(prefix: String): Set<String> {
        val f = WordPredictor::class.java.getDeclaredField("prefixIndex")
        f.isAccessible = true
        val index = (f.get(this) as java.util.concurrent.atomic.AtomicReference<Map<String, Set<String>>>).get()
        return index[prefix] ?: emptySet()
    }
}
