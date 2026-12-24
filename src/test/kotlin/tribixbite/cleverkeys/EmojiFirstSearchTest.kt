package tribixbite.cleverkeys

import android.text.Editable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The emoji pane opens with the word before the cursor in its search bar, while the keyword index
 * that answers it is still loading. On two phones (2026-12-24, rc.4 candidate) the first search of
 * a process said "No emoji found" for "Hello" and stayed so until the pane was opened again.
 *
 * Mock tier: the search manager against pane views that remember their visibility. The grid's
 * side (it repeats the search when the load ends) is `EmojiSearchTest`, instrumented.
 */
class EmojiFirstSearchTest {

    private var query = ""
    private var noResultsVisibility = View.GONE
    private var gridVisibility = View.VISIBLE
    private val grid = mockk<EmojiGridView>(relaxed = true)
    private lateinit var manager: EmojiSearchManager

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        mockkObject(EmojiKeywordIndex)
        val text = mockk<Editable>(relaxed = true)
        every { text.toString() } answers { query }
        val input = mockk<EditText>(relaxed = true)
        every { input.text } returns text
        val noResults = mockk<TextView>(relaxed = true)
        every { noResults.visibility = any() } answers { noResultsVisibility = firstArg() }
        every { grid.visibility = any() } answers { gridVisibility = firstArg() }
        val pane = mockk<ViewGroup>(relaxed = true)
        every { pane.findViewById<View>(any()) } returns null
        every { pane.findViewById<EditText>(R.id.emoji_search_input) } returns input
        every { pane.findViewById<TextView>(R.id.emoji_no_results) } returns noResults
        every { pane.findViewById<EmojiGridView>(R.id.emoji_grid) } returns grid
        manager = EmojiSearchManager().apply { initialize(pane) }
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun nothingFoundWhileTheIndexLoadsIsNotAnAnswer() {
        query = "Hello"
        every { EmojiKeywordIndex.isLoading() } returns true
        every { grid.searchEmojis("Hello") } returns 0

        manager.repeatSearch()

        assertWithMessage("no message yet").that(noResultsVisibility).isEqualTo(View.GONE)
        assertWithMessage("grid shown").that(gridVisibility).isEqualTo(View.VISIBLE)
    }

    @Test
    fun theRepeatedSearchReplacesTheMessage() {
        query = "Hello"
        every { EmojiKeywordIndex.isLoading() } returns false
        every { grid.searchEmojis("Hello") } returnsMany listOf(0, 2)

        manager.repeatSearch()
        assertWithMessage("a loaded index that finds nothing says so")
            .that(noResultsVisibility).isEqualTo(View.VISIBLE)
        manager.repeatSearch()

        assertWithMessage("message gone").that(noResultsVisibility).isEqualTo(View.GONE)
        assertWithMessage("grid back").that(gridVisibility).isEqualTo(View.VISIBLE)
    }

    @Test
    fun anEmptyBarKeepsTheCategory() {
        assertWithMessage("nothing to repeat").that(manager.repeatSearch()).isFalse()
        verify(exactly = 0) { grid.searchEmojis(any()) }
    }
}
