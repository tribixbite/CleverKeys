package tribixbite.cleverkeys

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tribixbite.cleverkeys.contextaware.BigramStore
import tribixbite.cleverkeys.contextaware.ContextModel
import tribixbite.cleverkeys.contextaware.TrigramStore
import tribixbite.cleverkeys.persist.InMemoryLearnedStorage
import tribixbite.cleverkeys.personalization.UserVocabulary
import java.io.File
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Typo hygiene for the learned stores (learning-system audit 2026-09-26; user report:
 * "I've noticed typos in the learned bigrams"), and since D5 (2026-11-29) the combined-dictionary
 * write gate: no out-of-dictionary word is learned however often it is typed, and nothing stored
 * is ever purged for not being in a dictionary.
 *
 * Before: every committed word fed the context LM, and the next-word allow-list accepted any
 * word present in the personalization vocabulary — which tallies every committed word — so a
 * single typo could both be learned and surface.
 *
 * Drives the production funnel ([LearningGate.learnCommittedWord] with the exact sink lambdas
 * `WordPredictor.addWordToContext` wires) over the REAL stores on in-memory storage, with a
 * [LearnableWordPolicy] whose lexicon is a fixed word set.
 */
class LearnedTypoHygieneTest {

    private val scheduler = ScheduledThreadPoolExecutor(1)
    private val bigramStore = BigramStore(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)
    private val trigramStore = TrigramStore(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)
    private val contextModel = ContextModel(bigramStore, trigramStore, "en")
    private val vocabulary = UserVocabulary(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)

    private val lexicon = setOf(
        "the", "cat", "sat", "on", "mat", "i", "use", "git", "every", "day", "dont",
        "well", "known", "co", "op", "rock", "n", "roll", "a"
    )
    private val policy = LearnableWordPolicy(isKnownWord = { it in lexicon })

    @After
    fun tearDown() {
        scheduler.shutdownNow()
        scheduler.awaitTermination(2, TimeUnit.SECONDS)
    }

    /** The production learn loop, one sentence per list (window cleared between them). */
    private fun type(vararg sentence: String) {
        val window = mutableListOf<String>()
        for (word in sentence) {
            val normalized = word.lowercase().trim()
            window.add(normalized)
            LearningGate.learnCommittedWord(
                recentWords = window,
                committedWord = normalized,
                onDeviceLearningEnabled = true,
                contextAwareEnabled = true,
                personalizedLearningEnabled = true,
                recordSequence = { seq -> contextModel.recordCommit(seq, policy::isLearnable) },
                recordWordUsage = { w -> vocabulary.recordWordUsage(w) }
            )
        }
    }

    private fun allBigramWords() = bigramStore.getAllEntries("en").flatMap { listOf(it.word1, it.word2) }.toSet()

    // ------------------------------------------------------------- the predicate

    @Test
    fun `known words are learnable and an unknown word is not`() {
        assertTrue(policy.isLearnable("Cat"))
        assertFalse(policy.isLearnable("teh"))
        assertFalse(policy.isLearnable(""))
    }

    @Test
    fun `apostrophe forms resolve against their base`() {
        assertTrue("contraction alias key", policy.isLearnable("don't"))
        assertTrue("typographic apostrophe", policy.isLearnable("don’t"))
        assertTrue("possessive of a known word", policy.isLearnable("git's"))
        assertFalse("possessive of a typo", policy.isLearnable("gti's"))
    }

    /**
     * Review of 59bd4159 (MEDIUM): W7 learns a hyphenated token whole ("well-known"), and the
     * shipped lexicon has no hyphenated entries — so without this every compound was judged a
     * typo until typed three times, while its parts were no longer learned either.
     */
    @Test
    fun `a hyphenated compound is known when every part is known`() {
        assertTrue(policy.isLearnable("well-known"))
        assertTrue("case-insensitive", policy.isLearnable("Well-Known"))
        assertTrue("three parts", policy.isLearnable("a-well-known"))
        assertTrue("apostrophe handling applies per part", policy.isLearnable("rock-'n'-roll"))
        assertTrue("possessive of a known compound", policy.isLearnable("well-known's"))
        assertTrue("empty parts are ignored", policy.isLearnable("well--known"))
        assertFalse("one misspelled part", policy.isLearnable("well-knwon"))
        assertFalse("no known part at all", policy.isLearnable("-"))
        assertFalse(policy.isLearnable("--"))
    }

    @Test
    fun `a hyphenated compound of known parts enters the store on its first commit`() {
        type("a", "well-known", "cat")
        assertEquals(1, bigramStore.getAllBigrams("en", "a").single { it.word2 == "well-known" }.frequency)
        assertEquals(1, bigramStore.getAllBigrams("en", "well-known").single { it.word2 == "cat" }.frequency)
    }

    /** D5: a repeat tally no longer makes a word learnable (it used to on the third commit). */
    @Test
    fun `an unknown word is never learnable however often it is typed`() {
        repeat(10) { vocabulary.recordWordUsage("kubectl") }
        assertFalse(policy.isLearnable("kubectl"))
    }

    @Test
    fun `nothing is learnable while no lexicon is loaded`() {
        val unloaded = LearnableWordPolicy(isKnownWord = { false })
        assertFalse("fail closed", unloaded.isLearnable("the"))
    }

    // ------------------------------------------------------------ the write gate

    @Test
    fun `a one-off typo never enters the bigram or trigram store`() {
        type("the", "teh", "cat", "sat")

        assertFalse("typo learned: ${bigramStore.getAllEntries("en")}", "teh" in allBigramWords())
        // The clean pair after the typo still learns.
        assertEquals(1, bigramStore.getAllBigrams("en", "cat").single { it.word2 == "sat" }.frequency)
        // Trigram (teh, cat, sat) has a typo in position 1 — blocked; nothing else formed.
        assertEquals(0, trigramStore.getTotalTrigramCount("en"))
    }

    @Test
    fun `a new word the user keeps typing is not learned until it is in the dictionary`() {
        repeat(4) { type("i", "use", "kubectl") }
        assertTrue("no pair with an unknown word", bigramStore.getAllBigrams("en", "use").none { it.word2 == "kubectl" })

        // The user adds it: learning starts from the next commit, with no backfill.
        val added = LearnableWordPolicy(isKnownWord = { it in lexicon || it == "kubectl" })
        val window = listOf("i", "use", "kubectl")
        contextModel.recordCommit(window, added::isLearnable)
        assertEquals(1, bigramStore.getAllBigrams("en", "use").single { it.word2 == "kubectl" }.frequency)
    }

    @Test
    fun `rollback does not decrement an n-gram the write gate skipped`() {
        // "the cat" learned twice legitimately.
        repeat(2) { type("the", "cat") }
        // A typo commit is skipped by the gate; rolling it back must not touch "the cat".
        val window = listOf("the", "cta")
        contextModel.recordCommit(window, policy::isLearnable)
        contextModel.rollbackCommit(window, policy::isLearnable)
        assertEquals(2, bigramStore.getAllBigrams("en", "the").single { it.word2 == "cat" }.frequency)
    }

    // ------------------------------------------------------ production wiring (drift)

    @Test
    fun `WordPredictor wires the one policy into every consumer and purges nothing`() {
        val src = File("src/main/kotlin/tribixbite/cleverkeys/WordPredictor.kt").readText()
        assertTrue(src.contains("contextOwner?.recordCommitWithReceipt(sequence, learnableWordPolicy::isLearnable)"))
        assertTrue("the vocabulary write gate",
            src.contains("if (vocabularyOwner != null && learnableWordPolicy.isLearnable(committed)) {\n                    vocabularyOwner.recordWordTyped(committed)"))
        assertTrue(src.contains("override fun isInCombinedDictionary(word: String): Boolean = learnableWordPolicy.isKnown(word)"))
        // Maintainer 2026-11-29: stored learning is never deleted for a word not in a dictionary.
        assertFalse(Regex("""purge""", RegexOption.IGNORE_CASE).containsMatchIn(src))
        val model = File("src/main/kotlin/tribixbite/cleverkeys/contextaware/ContextModel.kt").readText()
        assertFalse(Regex("""fun purge""").containsMatchIn(model))
    }
}
