package tribixbite.cleverkeys

import android.content.Context
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.customization.ActionType
import tribixbite.cleverkeys.customization.CommandRegistry
import tribixbite.cleverkeys.customization.CustomShortSwipeExecutor
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.customization.SwipeDirection

/**
 * Instrumented tests for the paste_pinned_N clipboard commands and the
 * MAX_ACTION_LENGTH limit increase (100 -> 4096).
 *
 * Verifies:
 * - CommandRegistry contains paste_pinned_1..5 in CLIPBOARD category
 * - paste_pinned commands are searchable by keyword "pin"
 * - ShortSwipeMapping.MAX_ACTION_LENGTH == 4096
 * - Text actions longer than 100 chars (but under 4096) are accepted
 * - executePastePinned returns false (no crash) when pinned entries are missing, and true for
 *   the same command once the entry exists (so the false is the command's, not "unknown command")
 * - paste_pinned_N inserts the Nth pinned entry in `position` order, for N = 1..5
 *
 * DESTRUCTIVE on a phone in use: setUp and tearDown delete every row of the app's real clipboard,
 * pinned and to-do tables. Fine on an emulator.
 */
@RunWith(AndroidJUnit4::class)
@SmallTest
class PastePinnedCommandTest {

    private lateinit var context: Context
    private lateinit var db: ClipboardDatabase
    private lateinit var executor: CustomShortSwipeExecutor

    private val futureExpiry = System.currentTimeMillis() + 3600_000L

    /** English command text (names/descriptions are string resources since 2026-09-30). */
    private val englishText: ResultText by lazy {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val config = android.content.res.Configuration(ctx.resources.configuration)
        config.setLocale(java.util.Locale.ENGLISH)
        ResourcesResultText(ctx.createConfigurationContext(config).resources)
    }

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        db = ClipboardDatabase.getInstance(context)
        executor = CustomShortSwipeExecutor(context)
        // Clear ALL tables for test isolation (history, pinned and to-dos are independent tables)
        db.writableDatabase.delete("clipboard_entries", null, null)
        db.writableDatabase.delete("pinned_entries", null, null)
        db.writableDatabase.delete("todo_entries", null, null)
    }

    @After
    fun cleanup() {
        db.writableDatabase.delete("clipboard_entries", null, null)
        db.writableDatabase.delete("pinned_entries", null, null)
        db.writableDatabase.delete("todo_entries", null, null)
    }

    private fun pastePinnedMapping(index: Int) = ShortSwipeMapping(
        keyCode = "a",
        direction = SwipeDirection.NE,
        displayText = "P$index",
        actionType = ActionType.COMMAND,
        actionValue = "paste_pinned_$index"
    )

    /** Runs `paste_pinned_[index]` into a fresh EditText; returns (result, the field's text). */
    private fun pasteInto(index: Int): Pair<Boolean, String> {
        var result = false
        var text = ""
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val editText = EditText(context)
            val editorInfo = EditorInfo()
            // The EditText's own InputConnection, so commitText writes to its buffer.
            val ic = editText.onCreateInputConnection(editorInfo)!!
            result = executor.execute(pastePinnedMapping(index), ic, editorInfo)
            text = editText.text.toString()
        }
        return result to text
    }

    // =========================================================================
    // CommandRegistry: paste_pinned commands exist and are categorized
    // =========================================================================

    @Test
    fun registryContainsPastePinned1Through5() {
        for (i in 1..5) {
            val cmd = CommandRegistry.getByName("paste_pinned_$i")
            assertNotNull("paste_pinned_$i should exist in CommandRegistry", cmd)
            assertEquals(
                "paste_pinned_$i should be in CLIPBOARD category",
                CommandRegistry.Category.CLIPBOARD,
                cmd!!.category
            )
        }
    }

    @Test
    fun pastePinnedCommandsHaveCorrectDisplayNames() {
        val expected = mapOf(
            "paste_pinned_1" to "Paste Pin #1",
            "paste_pinned_2" to "Paste Pin #2",
            "paste_pinned_3" to "Paste Pin #3",
            "paste_pinned_4" to "Paste Pin #4",
            "paste_pinned_5" to "Paste Pin #5"
        )
        expected.forEach { (name, displayName) ->
            val cmd = CommandRegistry.getByName(name)
            assertNotNull("$name should exist", cmd)
            assertEquals("$name display name", displayName, englishText.string(cmd!!.nameRes))
        }
    }

    @Test
    fun searchByPinReturnsAllPinnedCommands() {
        val results = CommandRegistry.search("pin", englishText)
        val pinnedNames = results.map { it.name }.filter { it.startsWith("paste_pinned_") }
        assertEquals(
            "Searching 'pin' should return all 5 paste_pinned commands",
            5,
            pinnedNames.size
        )
        for (i in 1..5) {
            assertTrue(
                "paste_pinned_$i should appear in search results",
                pinnedNames.contains("paste_pinned_$i")
            )
        }
    }

    @Test
    fun searchByPinnedKeywordAlsoWorks() {
        val results = CommandRegistry.search("pinned", englishText)
        val pinnedNames = results.map { it.name }.filter { it.startsWith("paste_pinned_") }
        assertEquals(
            "Searching 'pinned' should return all 5 paste_pinned commands",
            5,
            pinnedNames.size
        )
    }

    // =========================================================================
    // ShortSwipeMapping: MAX_ACTION_LENGTH raised to 4096
    // =========================================================================

    @Test
    fun maxActionLengthIs4096() {
        assertEquals(
            "MAX_ACTION_LENGTH should be 4096",
            4096,
            ShortSwipeMapping.MAX_ACTION_LENGTH
        )
    }

    @Test
    fun textActionOver100CharsIsAccepted() {
        // Previously limited to 100 chars; now 4096 is the cap
        val longText = "a".repeat(200)
        val mapping = ShortSwipeMapping.textInput(
            keyCode = "a",
            direction = SwipeDirection.NE,
            displayText = "long",
            text = longText
        )
        assertEquals(
            "Action value should contain full 200-char text",
            200,
            mapping.actionValue.length
        )
    }

    @Test
    fun textActionAt4096CharsIsAccepted() {
        val maxText = "x".repeat(4096)
        val mapping = ShortSwipeMapping.textInput(
            keyCode = "b",
            direction = SwipeDirection.NW,
            displayText = "max",
            text = maxText
        )
        assertEquals(4096, mapping.actionValue.length)
    }

    @Test
    fun textActionOver4096IsTruncated() {
        // The textInput factory method calls text.take(MAX_ACTION_LENGTH)
        val overText = "z".repeat(5000)
        val mapping = ShortSwipeMapping.textInput(
            keyCode = "c",
            direction = SwipeDirection.SE,
            displayText = "over",
            text = overText
        )
        assertEquals(
            "Text beyond 4096 should be truncated by factory method",
            4096,
            mapping.actionValue.length
        )
    }

    // =========================================================================
    // executePastePinned: graceful failure with no pinned entries
    // =========================================================================

    @Test
    fun pastePinnedReturnsFalseWhenNoPinnedEntries() {
        assertTrue("Precondition: no pinned entries", db.getPinnedEntries().isEmpty())
        assertEquals("no pin: nothing inserted", false to "", pasteInto(1))

        // Control: the same command succeeds once the entry exists, so the false above is the
        // command's answer, not what an unregistered command name also returns.
        db.addClipboardEntry("Now pinned", futureExpiry)
        db.pinEntry("Now pinned")
        assertEquals(true to "Now pinned", pasteInto(1))
    }

    @Test
    fun pastePinnedReturnsFalseWhenIndexExceedsPinCount() {
        // Pin 2 entries but request #3
        db.addClipboardEntry("Pin A", futureExpiry)
        db.pinEntry("Pin A")
        db.addClipboardEntry("Pin B", futureExpiry)
        db.pinEntry("Pin B")
        assertEquals("Precondition: 2 pinned entries", 2, db.getPinnedEntries().size)

        val mapping = ShortSwipeMapping(
            keyCode = "a",
            direction = SwipeDirection.NE,
            displayText = "P3",
            actionType = ActionType.COMMAND,
            actionValue = "paste_pinned_3"
        )

        var result = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val editText = EditText(context)
            val ic = BaseInputConnection(editText, true)
            result = executor.execute(mapping, ic, null)
        }
        assertFalse("Should return false when index exceeds pinned count", result)
    }

    // =========================================================================
    // executePastePinned: successful insertion when entries exist
    // =========================================================================

    @Test
    fun pastePinnedInsertFirstPinnedEntry() {
        // Pin an entry and verify paste_pinned_1 inserts its content
        db.addClipboardEntry("Hello from pin", futureExpiry)
        db.pinEntry("Hello from pin")

        val mapping = ShortSwipeMapping(
            keyCode = "a",
            direction = SwipeDirection.NE,
            displayText = "P1",
            actionType = ActionType.COMMAND,
            actionValue = "paste_pinned_1"
        )

        var result = false
        var insertedText = ""
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val editText = EditText(context)
            val editorInfo = EditorInfo()
            // Use EditText's own InputConnection so commitText writes to its buffer
            val ic = editText.onCreateInputConnection(editorInfo)!!
            result = executor.execute(mapping, ic, editorInfo)
            insertedText = editText.text.toString()
        }
        assertTrue("Should return true on successful paste", result)
        assertEquals("Inserted text should match pinned content", "Hello from pin", insertedText)
    }

    /**
     * paste_pinned_1..5 each insert their entry, in the pinned list's `position` order (schema
     * v5's REAL column, which drag-and-drop rewrites), not in pin time order: the first pin is
     * moved to the end before pasting, so time order would put it first.
     */
    @Test
    fun pastePinnedInsertsTheNthEntryForEveryIndex() {
        val contents = (1..5).map { "Pin number $it" }
        for (content in contents) {
            db.addClipboardEntry(content, futureExpiry)
            assertTrue(db.pinEntry(content))
            Thread.sleep(5) // distinct pin times, so time order and position order differ below
        }
        val pinned = db.getPinnedEntries()
        assertEquals(contents, pinned.map { it.content })
        assertTrue(db.moveEntry(ClipboardTab.PINNED, pinned[0].rowId, pinned[4].rowId, null))

        val expected = contents.drop(1) + contents[0]
        assertEquals(expected, db.getPinnedEntries().map { it.content })
        for (i in 1..5) {
            assertEquals("paste_pinned_$i", true to expected[i - 1], pasteInto(i))
        }
    }

    @Test
    fun pastePinnedNullInputConnectionReturnsFalse() {
        db.addClipboardEntry("Has pin", futureExpiry)
        db.pinEntry("Has pin")
        // Control: with a connection the entry pastes.
        assertEquals(true to "Has pin", pasteInto(1))
        // null InputConnection is handled gracefully
        assertFalse("Should return false with null InputConnection", executor.execute(pastePinnedMapping(1), null, null))
    }
}
