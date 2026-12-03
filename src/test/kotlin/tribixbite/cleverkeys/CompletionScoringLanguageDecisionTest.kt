package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.CompletionScoringFixture.field
import tribixbite.cleverkeys.autocorrect.SecondaryBypassEval
import tribixbite.cleverkeys.contextaware.ContextModel
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pre-tag audit P1 (e29eded37): what the fix BOUGHT. `CompletionScoringEquivalenceTest` pins
 * that the once-per-prediction path gives the same bar as the per-candidate path; it stays green
 * if the fix is reverted, because both paths give the same result. The regression the audit
 * found was cost: with a secondary loaded, every candidate of the prefix bucket had its n-gram
 * language decided (`WordPredictor.ngramLanguageOf`: allocations and an NFD lookup per word), up
 * to twice, on the prediction worker.
 *
 * This counts those decisions (the `ContextModel.ngramLanguage` callback the predictor installs)
 * over one prediction on the shipped en+fr dictionaries with a full learned store
 * ([CompletionScoringFixture]): they are bounded by the context's learned followers, not by the
 * size of the prefix bucket, and are zero when the context has no learned follower at all.
 * A count is used rather than a time so the pin does not depend on the machine's load.
 *
 * Mock tier (`Log`/`Trace`, [SecondaryBypassEval.setUpClass]).
 */
class CompletionScoringLanguageDecisionTest {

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

        /**
         * The most language decisions one prediction may make: a decision is made only for a
         * learned follower of the context, at most twice per scoring (trigram, then bigram), and
         * a follower on the bar is scored once more for its provenance breakdown. The fixture
         * records [CompletionScoringFixture.FOLLOWERS] bigram followers and 10 trigram followers
         * per context and language.
         */
        private const val LANGUAGES = 2
        private const val MAX_DECISIONS = (CompletionScoringFixture.FOLLOWERS + 10) * LANGUAGES * 2 * 2
    }

    @Test
    fun `language decisions are bounded by the context's learned followers, not the prefix bucket`() {
        val p = CompletionScoringFixture.predictor("en", "fr", scheduler)
        val decisions = countLanguageDecisions(p)

        for ((prefix, context) in listOf("t" to listOf("the"), "a" to listOf("of", "the"), "s" to listOf("the"))) {
            val bucket = p.prefixBucket(prefix).size
            assertWithMessage("'$prefix' is a large bucket (the comparison means something)")
                .that(bucket).isAtLeast(4 * MAX_DECISIONS)

            decisions.set(0)
            p.predictWordsWithContext(prefix, context)
            val made = decisions.get()

            assertWithMessage(
                "'$prefix' after $context: n-gram language decisions for one prediction " +
                    "(bucket of $bucket candidates)"
            ).that(made).isAtMost(MAX_DECISIONS)
        }
    }

    @Test
    fun `a context with learned followers still boosts them`() {
        // Not vacuous: the bound above is not met by never consulting the learned store.
        val p = CompletionScoringFixture.predictor("en", "fr", scheduler)
        val decisions = countLanguageDecisions(p)
        p.predictWordsWithContext("t", listOf("the"))
        assertWithMessage("followers of 'the' starting with t had their language decided")
            .that(decisions.get()).isGreaterThan(0)
        val boosted = p.prefixBucket("t").count { word ->
            (p.explainScore(word, "t", listOf("the"))?.dynamicContextBoost ?: 1f) > 1f
        }
        assertWithMessage("candidates boosted after 'the'").that(boosted).isGreaterThan(0)
    }

    @Test
    fun `a context word with no learned follower costs no language decision`() {
        val p = CompletionScoringFixture.predictor("en", "fr", scheduler)
        val decisions = countLanguageDecisions(p)
        // A dictionary word far below the fixture's context words: known, but nothing learned
        // after it. (An unknown word would not reach the model on either path.)
        val quiet = CompletionScoringFixture.topWords("en")[CompletionScoringFixture.CONTEXT_WORDS + 2000]

        for (prefix in listOf("t", "a", "s")) {
            decisions.set(0)
            p.predictWordsWithContext(prefix, listOf(quiet))
            assertWithMessage("'$prefix' after '$quiet': n-gram language decisions")
                .that(decisions.get()).isEqualTo(0)
        }
    }

    // ── fixtures ────────────────────────────────────────────────────────────────────────

    /** Count every call of the model's n-gram language callback (the predictor's decision). */
    private fun countLanguageDecisions(p: WordPredictor): AtomicInteger {
        val model = p.field("contextModel") as ContextModel
        val decide = checkNotNull(model.ngramLanguage) { "the fixture installs the language callback" }
        val count = AtomicInteger()
        model.ngramLanguage = { words ->
            count.incrementAndGet()
            decide(words)
        }
        return count
    }

    @Suppress("UNCHECKED_CAST")
    private fun WordPredictor.prefixBucket(prefix: String): Set<String> {
        val f = WordPredictor::class.java.getDeclaredField("prefixIndex")
        f.isAccessible = true
        val index = (f.get(this) as java.util.concurrent.atomic.AtomicReference<Map<String, Set<String>>>).get()
        return index[prefix] ?: emptySet()
    }
}
