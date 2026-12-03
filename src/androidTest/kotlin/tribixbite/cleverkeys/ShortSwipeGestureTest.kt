package tribixbite.cleverkeys

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.customization.*
import tribixbite.cleverkeys.prefs.ConfigSnapshot

/**
 * Instrumented tests for short swipe gesture customization.
 * Tests ShortSwipeCustomizationManager, ShortSwipeMapping, and CustomShortSwipeExecutor.
 */
@RunWith(AndroidJUnit4::class)
class ShortSwipeGestureTest {

    private lateinit var context: Context
    private lateinit var manager: ShortSwipeCustomizationManager

    /** The user's own `a` mappings the tests overwrite, put back in [cleanup]. */
    private val savedA = mutableMapOf<SwipeDirection, ShortSwipeMapping?>()

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
        manager = ShortSwipeCustomizationManager.getInstance(context)
        runBlocking { manager.loadMappings() }
        for (direction in listOf(SwipeDirection.N, SwipeDirection.NE)) savedA[direction] = manager.getMapping("a", direction)
    }

    @After
    fun cleanup() {
        // Clean up test mappings and restore `a`'s (test audit 2026-12-03: `a:NE → "@"` stayed in
        // the app's real customisations for every later test).
        runBlocking {
            manager.removeMapping("testkey", SwipeDirection.N)
            manager.removeMapping("testkey", SwipeDirection.NE)
            for ((direction, original) in savedA) {
                if (original != null) manager.setMapping(original) else manager.removeMapping("a", direction)
            }
        }
    }

    // =========================================================================
    // ShortSwipeMapping creation tests
    // =========================================================================

    @Test
    fun testTextInputMappingCreation() {
        val mapping = ShortSwipeMapping.textInput(
            keyCode = "a",
            direction = SwipeDirection.N,
            displayText = "!",
            text = "!"
        )

        assertEquals("a", mapping.keyCode)
        assertEquals(SwipeDirection.N, mapping.direction)
        assertEquals("!", mapping.displayText)
        assertEquals(ActionType.TEXT, mapping.actionType)
        assertEquals("!", mapping.actionValue)
    }

    @Test
    fun testCommandMappingCreation() {
        val mapping = ShortSwipeMapping.command(
            keyCode = "space",
            direction = SwipeDirection.W,
            displayText = "←",
            command = AvailableCommand.DELETE_WORD
        )

        assertEquals("space", mapping.keyCode)
        assertEquals(SwipeDirection.W, mapping.direction)
        assertEquals(ActionType.COMMAND, mapping.actionType)
        assertEquals(AvailableCommand.DELETE_WORD, mapping.getCommand())
    }

    @Test
    fun testKeyEventMappingCreation() {
        val mapping = ShortSwipeMapping.keyEvent(
            keyCode = "enter",
            direction = SwipeDirection.E,
            displayText = "Tab",
            keyEventCode = 61  // KEYCODE_TAB
        )

        assertEquals(ActionType.KEY_EVENT, mapping.actionType)
        assertEquals(61, mapping.getKeyEventCode())
    }

    @Test
    fun testMappingKeyCodeNormalized() {
        val mapping = ShortSwipeMapping.textInput(
            keyCode = "A",  // Uppercase
            direction = SwipeDirection.N,
            displayText = "!",
            text = "!"
        )

        assertEquals("Keycode should be lowercase", "a", mapping.keyCode)
    }

    @Test
    fun testMappingDisplayTextTruncated() {
        val mapping = ShortSwipeMapping.textInput(
            keyCode = "a",
            direction = SwipeDirection.N,
            displayText = "TOOLONG",  // More than 4 chars
            text = "test"
        )

        assertEquals("Display text should be max 4 chars", 4, mapping.displayText.length)
    }

    @Test
    fun testStorageKeyFormat() {
        val mapping = ShortSwipeMapping.textInput(
            keyCode = "a",
            direction = SwipeDirection.NE,
            displayText = "!",
            text = "!"
        )

        assertEquals("Storage key format", "a:NE", mapping.toStorageKey())
    }

    // =========================================================================
    // SwipeDirection tests
    // =========================================================================

    @Test
    fun testAllDirectionsExist() {
        // Exactly the eight compass directions, in declaration order (stored mappings use names).
        assertEquals(
            listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW"),
            SwipeDirection.entries.map { it.name }
        )
    }

    @Test
    fun testDirectionAngles() {
        // 0 = East, counter-clockwise, 45 degrees apart (test audit 2026-12-03: only checked 0..360).
        val expected = mapOf(
            SwipeDirection.E to 0f, SwipeDirection.NE to 45f, SwipeDirection.N to 90f, SwipeDirection.NW to 135f,
            SwipeDirection.W to 180f, SwipeDirection.SW to 225f, SwipeDirection.S to 270f, SwipeDirection.SE to 315f,
        )
        assertEquals(expected, SwipeDirection.entries.associateWith { it.angleDegrees })
    }

    // =========================================================================
    // ActionType tests
    // =========================================================================

    @Test
    fun testActionTypeText() {
        assertEquals(ActionType.TEXT, ActionType.fromString("TEXT"))
    }

    @Test
    fun testActionTypeCommand() {
        assertEquals(ActionType.COMMAND, ActionType.fromString("COMMAND"))
    }

    @Test
    fun testActionTypeKeyEvent() {
        assertEquals(ActionType.KEY_EVENT, ActionType.fromString("KEY_EVENT"))
    }

    // =========================================================================
    // Manager CRUD tests
    // =========================================================================

    @Test
    fun testSetAndGetMapping() = runBlocking {
        val mapping = ShortSwipeMapping.textInput(
            keyCode = "testkey",
            direction = SwipeDirection.N,
            displayText = "!",
            text = "!"
        )

        manager.setMapping(mapping)
        val retrieved = manager.getMapping("testkey", SwipeDirection.N)

        assertNotNull("Should retrieve mapping", retrieved)
        assertEquals("Retrieved actionValue must round-trip", "!", retrieved!!.actionValue)
        assertEquals("Retrieved keyCode must round-trip", "testkey", retrieved.keyCode)
        assertEquals("Retrieved direction must round-trip", SwipeDirection.N, retrieved.direction)
        assertEquals("Retrieved actionType must round-trip", ActionType.TEXT, retrieved.actionType)
        assertEquals("Retrieved displayText must round-trip", "!", retrieved.displayText)
    }

    @Test
    fun testGetMappingNotFound() {
        val result = manager.getMapping("nonexistent", SwipeDirection.N)
        assertNull("Should return null for nonexistent mapping", result)
    }

    @Test
    fun testRemoveMapping() = runBlocking {
        val mapping = ShortSwipeMapping.textInput(
            keyCode = "testkey",
            direction = SwipeDirection.NE,
            displayText = "@",
            text = "@"
        )

        manager.setMapping(mapping)
        val removed = manager.removeMapping("testkey", SwipeDirection.NE)

        assertTrue("Should return true when removed", removed)
        assertNull("Should not find removed mapping", manager.getMapping("testkey", SwipeDirection.NE))
    }

    @Test
    fun testRemoveNonexistentMapping() = runBlocking {
        val removed = manager.removeMapping("nonexistent", SwipeDirection.N)
        assertFalse("Should return false for nonexistent", removed)
    }

    @Test
    fun testGetMappingsForKey() = runBlocking {
        // Add multiple mappings for same key
        manager.setMapping(ShortSwipeMapping.textInput("a", SwipeDirection.N, "!", "!"))
        manager.setMapping(ShortSwipeMapping.textInput("a", SwipeDirection.NE, "@", "@"))

        val mappings = manager.getMappingsForKey("a")

        assertTrue("Should have N direction", mappings.containsKey(SwipeDirection.N))
        assertTrue("Should have NE direction", mappings.containsKey(SwipeDirection.NE))
        assertEquals("N mapping value must round-trip", "!", mappings[SwipeDirection.N]?.actionValue)
        assertEquals("NE mapping value must round-trip", "@", mappings[SwipeDirection.NE]?.actionValue)
    }

    @Test
    fun testGetAllMappings() = runBlocking {
        // A freshly set mapping must be visible in the all-mappings view under
        // its storage key.
        manager.setMapping(ShortSwipeMapping.textInput("testkey", SwipeDirection.N, "!", "!"))
        val allMappings = manager.getAllMappings()
        assertTrue(
            "getAllMappings must contain the mapping just set (storage key testkey:N)",
            allMappings.any { it.keyCode == "testkey" && it.direction == SwipeDirection.N }
        )
    }

    // =========================================================================
    // AvailableCommand tests
    // =========================================================================

    @Test
    fun testDeleteWordCommand() {
        val cmd = AvailableCommand.DELETE_WORD
        assertEquals("DELETE_WORD display name", "Delete Word", cmd.displayName)
        assertTrue("DELETE_WORD must have a description", cmd.description.isNotBlank())
        assertEquals(
            "DELETE_WORD must round-trip through fromString",
            cmd, AvailableCommand.fromString("DELETE_WORD")
        )
    }

    @Test
    fun testSelectAllCommand() {
        assertEquals("SELECT_ALL display name", "Select All", AvailableCommand.SELECT_ALL.displayName)
    }

    @Test
    fun testCopyCommand() {
        assertEquals("COPY display name", "Copy", AvailableCommand.COPY.displayName)
    }

    @Test
    fun testPasteCommand() {
        assertEquals("PASTE display name", "Paste", AvailableCommand.PASTE.displayName)
    }

    @Test
    fun testUndoCommand() {
        assertEquals("UNDO display name", "Undo", AvailableCommand.UNDO.displayName)
    }

    @Test
    fun testRedoCommand() {
        assertEquals("REDO display name", "Redo", AvailableCommand.REDO.displayName)
    }

    @Test
    fun testEveryCommandRoundTripsThroughFromString() {
        // The persistence layer stores commands by enum name; every constant
        // must survive the round trip, and display metadata must be complete.
        for (cmd in AvailableCommand.entries) {
            assertEquals(
                "${cmd.name} must round-trip through fromString",
                cmd, AvailableCommand.fromString(cmd.name)
            )
            assertTrue("${cmd.name} must have a display name", cmd.displayName.isNotBlank())
            assertTrue("${cmd.name} must have a description", cmd.description.isNotBlank())
        }
    }

    @Test
    fun testCommandFromStringValid() {
        val cmd = AvailableCommand.fromString("DELETE_WORD")
        assertEquals(AvailableCommand.DELETE_WORD, cmd)
    }

    @Test
    fun testCommandFromStringInvalid() {
        val cmd = AvailableCommand.fromString("NONEXISTENT")
        assertNull("Should return null for invalid command", cmd)
    }

    // =========================================================================
    // Config integration tests
    // =========================================================================

    /**
     * Runs [change] through [Config.edit] on the main thread and returns the snapshot after it,
     * then undoes it with [undo]. The snapshot is what Pointers reads per gesture; comparing it with
     * the live field with nothing changed held whether or not edits republish it (test audit
     * 2026-12-03).
     */
    private fun <T> snapshotAfterEdit(change: Config.() -> Unit, undo: Config.() -> Unit, read: (ConfigSnapshot) -> T): T {
        val config = Config.globalConfig()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync { config.edit(change) }
        try {
            return read(config.snapshot)
        } finally {
            instrumentation.runOnMainSync { config.edit(undo) }
        }
    }

    @Test
    fun testShortGesturesEnabledSetting() {
        val before = Config.globalConfig().short_gestures_enabled
        assertEquals(before, Config.globalConfig().snapshot.short_gestures_enabled)
        val after = snapshotAfterEdit({ short_gestures_enabled = !before }, { short_gestures_enabled = before }) {
            it.short_gestures_enabled
        }
        assertEquals("the snapshot follows an edit of short_gestures_enabled", !before, after)
    }

    @Test
    fun testShortGestureMinDistanceSetting() {
        val before = Config.globalConfig().short_gesture_min_distance
        assertTrue("Min distance should be non-negative", before.v >= 0)
        val changed = PercentOfKey(before.v + 7)
        val after = snapshotAfterEdit({ short_gesture_min_distance = changed }, { short_gesture_min_distance = before }) {
            it.short_gesture_min_distance
        }
        assertEquals("the snapshot follows an edit of short_gesture_min_distance", changed, after)
    }

    @Test
    fun testShortGestureMaxDistanceSetting() {
        val before = Config.globalConfig().short_gesture_max_distance
        assertTrue("Max distance should be positive", before.v > 0)
        val changed = PercentOfKey(before.v + 7)
        val after = snapshotAfterEdit({ short_gesture_max_distance = changed }, { short_gesture_max_distance = before }) {
            it.short_gesture_max_distance
        }
        assertEquals("the snapshot follows an edit of short_gesture_max_distance", changed, after)
    }
}
