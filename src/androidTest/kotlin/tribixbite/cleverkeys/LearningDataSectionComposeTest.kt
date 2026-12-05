package tribixbite.cleverkeys

import android.content.Context
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.contextaware.BigramStore
import tribixbite.cleverkeys.contextaware.TrigramStore
import tribixbite.cleverkeys.personalization.UserVocabulary

/**
 * Settings → Input → Advanced prediction → "Learning & Data" (`LearningDataManagerBlock`): the
 * user sees what the keyboard learned on this device and deletes it, one entry or all of it.
 *
 * Seeded per test (real stores, cleared before and after): English pairs `good → morning` (3×) and
 * `good → night`, the triple `very good → morning`, and the words `hello` (3×) and `world`.
 *
 * Pinned:
 *  - The summary lines count pairs and triples per language and words with the most used one.
 *  - Empty stores: the summary says so and Browse/Forget are disabled.
 *  - Forget words / Forget phrases ask first with the real count; Cancel keeps the data, Delete
 *    clears the store (phrases: pairs AND triples) and the summary follows.
 *  - The word browser searches ("1 of 2") and its ✕ deletes that word from the store.
 *  - Deleting a phrase also deletes the triples that continue with it (ARC-004 cascade), or the
 *    deleted continuation keeps being suggested.
 */
@RunWith(AndroidJUnit4::class)
class LearningDataSectionComposeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<SettingsActivity>()

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun plural(id: Int, n: Int, vararg args: Any) = context.resources.getQuantityString(id, n, *args)

    private val bigrams get() = BigramStore.getInstance(context)
    private val trigrams get() = TrigramStore.getInstance(context)
    private val vocab get() = UserVocabulary.getInstance(context)

    private fun clearStores() {
        bigrams.clearAll()
        trigrams.clearAll()
        vocab.clearAll()
    }

    private fun seed() {
        repeat(3) { bigrams.recordBigram("en", "good", "morning") }
        bigrams.recordBigram("en", "good", "night")
        trigrams.recordTrigram("en", "very", "good", "morning")
        repeat(3) { vocab.recordWordUsage("hello") }
        vocab.recordWordUsage("world")
    }

    @Before
    fun setUp() {
        // The block is not composed until the Advanced prediction panel opens, so stores
        // written here are what its first load reads.
        clearStores()
    }

    @After
    fun tearDown() {
        clearStores()
    }

    /** Open Input → Advanced prediction, where the block lives, and wait for its first load. */
    private fun openBlock() {
        composeRule.runOnUiThread {
            composeRule.activity.wordPredictionEnabled = true
            composeRule.activity.inputSectionExpanded = true
            composeRule.activity.wordPredictionAdvancedExpanded = true
        }
        composeRule.onNodeWithText(text(R.string.learning_data_title)).performScrollTo()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithText(text(R.string.learning_data_loading), substring = true)
                .fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForText(value: String, timeoutMs: Long = 10_000) {
        composeRule.waitUntil(timeoutMs) {
            composeRule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun button(labelRes: Int) = composeRule.onNodeWithText(text(labelRes)).performScrollTo()

    /** A button of the open dialog: "Delete" or "Cancel" may also label something behind it. */
    private fun dialogButton(labelRes: Int) =
        composeRule.onNode(hasText(text(labelRes)) and hasAnyAncestor(isDialog()))

    private fun dialogSearchField() = composeRule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))

    private fun seededWordSummary(): String = text(
        R.string.learning_data_word_usage,
        plural(R.plurals.learning_data_word_count, 2, 2) + "  ·  " +
            text(R.string.learning_data_most_used, "hello", 3),
    )

    @Test
    fun summaryCountsPairsTriplesAndWords() {
        seed()
        openBlock()

        composeRule.onNodeWithText(
            text(
                R.string.learning_data_phrase_patterns,
                plural(R.plurals.learning_data_pairs_for_language, 2, "en", 2) +
                    plural(R.plurals.learning_data_triples_suffix, 1, 1),
            )
        ).assertExists()
        composeRule.onNodeWithText(seededWordSummary()).assertExists()
        for (label in listOf(
            R.string.learning_data_browse_phrases, R.string.learning_data_browse_words,
            R.string.learning_data_forget_phrases, R.string.learning_data_forget_words,
        )) button(label).assertIsEnabled()
    }

    @Test
    fun emptyStoresSaySoAndOfferNothingToBrowseOrForget() {
        openBlock()

        composeRule.onNodeWithText(
            text(R.string.learning_data_phrase_patterns, text(R.string.learning_data_no_pairs))
        ).assertExists()
        composeRule.onNodeWithText(
            text(R.string.learning_data_word_usage, text(R.string.learning_data_no_words))
        ).assertExists()
        for (label in listOf(
            R.string.learning_data_browse_phrases, R.string.learning_data_browse_words,
            R.string.learning_data_forget_phrases, R.string.learning_data_forget_words,
        )) button(label).assertIsNotEnabled()
    }

    @Test
    fun forgetWordsAsksWithTheCountAndCancelKeepsThem() {
        seed()
        openBlock()

        button(R.string.learning_data_forget_words).performClick()
        composeRule.onNodeWithText(plural(R.plurals.learning_data_forget_words_body, 2, 2)).assertExists()
        dialogButton(R.string.common_cancel).performClick()

        composeRule.onNodeWithText(text(R.string.learning_data_forget_words_title)).assertDoesNotExist()
        assertEquals("Cancel deletes nothing", 2, vocab.size())
        composeRule.onNodeWithText(seededWordSummary()).assertExists()
    }

    @Test
    fun forgetWordsDeleteClearsTheVocabularyAndTheSummaryFollows() {
        seed()
        openBlock()

        button(R.string.learning_data_forget_words).performClick()
        dialogButton(R.string.common_delete).performClick()

        waitForText(text(R.string.learning_data_word_usage, text(R.string.learning_data_no_words)))
        assertEquals(0, vocab.size())
        button(R.string.learning_data_forget_words).assertIsNotEnabled()
        // Phrases are a separate store and stay.
        assertEquals(2, bigrams.getTotalBigramCount("en"))
    }

    @Test
    fun forgetPhrasesCountsPairsAndTriplesAndDeletesBoth() {
        seed()
        openBlock()

        button(R.string.learning_data_forget_phrases).performClick()
        // 2 pairs + 1 triple.
        composeRule.onNodeWithText(plural(R.plurals.learning_data_forget_phrases_body, 3, 3)).assertExists()
        dialogButton(R.string.common_delete).performClick()

        waitForText(text(R.string.learning_data_phrase_patterns, text(R.string.learning_data_no_pairs)))
        assertEquals(0, bigrams.getTotalBigramCount("en"))
        assertEquals(0, trigrams.getTotalTrigramCount("en"))
        assertEquals("words are a separate store and stay", 2, vocab.size())
    }

    @Test
    fun wordBrowserSearchesAndDeletesOneWord() {
        seed()
        openBlock()

        button(R.string.learning_data_browse_words).performClick()
        waitForText(plural(R.plurals.learning_data_word_count, 2, 2))
        composeRule.onNodeWithText(text(R.string.learning_data_word_row, "world", 1)).assertExists()

        dialogSearchField().performTextInput("hel")
        waitForText(text(R.string.learning_data_filtered_count, 1, 2))
        composeRule.onNodeWithText(text(R.string.learning_data_word_row, "world", 1)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.learning_data_word_row, "hello", 3)).assertExists()

        composeRule.onNodeWithText("✕").performClick()
        composeRule.onNodeWithText(text(R.string.learning_data_word_row, "hello", 3)).assertDoesNotExist()
        composeRule.waitUntil(5_000) { !vocab.hasWord("hello") }
        assertTrue("only the deleted word goes", vocab.hasWord("world"))

        dialogButton(R.string.common_done).performClick()
        waitForText(
            text(
                R.string.learning_data_word_usage,
                plural(R.plurals.learning_data_word_count, 1, 1) + "  ·  " +
                    text(R.string.learning_data_most_used, "world", 1),
            )
        )
    }

    @Test
    fun deletingAPhraseAlsoDeletesTheTriplesThatContinueWithIt() {
        seed()
        openBlock()

        button(R.string.learning_data_browse_phrases).performClick()
        waitForText(plural(R.plurals.learning_data_phrase_count, 2, 2))

        dialogSearchField().performTextInput("morning")
        val row = text(R.string.learning_data_phrase_row, "good", "morning", 3, "en")
        waitForText(row)
        composeRule.onNodeWithText(text(R.string.learning_data_phrase_row, "good", "night", 1, "en"))
            .assertDoesNotExist()

        composeRule.onNodeWithText("✕").performClick()
        composeRule.onNodeWithText(row).assertDoesNotExist()
        composeRule.waitUntil(5_000) { trigrams.getTotalTrigramCount("en") == 0 }
        assertFalse(
            "the deleted pair is gone from the store",
            bigrams.getAllEntries("en").any { it.word1 == "good" && it.word2 == "morning" },
        )
        assertTrue(
            "the other pair stays",
            bigrams.getAllEntries("en").any { it.word1 == "good" && it.word2 == "night" },
        )
    }
}
