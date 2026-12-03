package tribixbite.cleverkeys

import android.content.Context
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.prefs.LayoutsPreference

/**
 * Tests for issue #104: Turning off compose key breaks touchpad/arrow keys.
 *
 * When compose is disabled by the locale filter (LayoutModifier nulls key0),
 * the key cell retains arrow subkeys at indices 5-8. TrackPoint (hold) works
 * because handleLongPress checks hasNavigationSubkeys(), but short swipe
 * was broken because gesture classification requires non-null ptr.value.
 *
 * Key layout positions:
 *   1 7 2
 *   5 0 6   (0 = center/main, 5-8 = cardinal directions)
 *   3 8 4
 *
 * bottom_row.xml compose key cell:
 *   key0="loc compose" key7="up" key6="right" key5="left" key8="down"
 */
@RunWith(AndroidJUnit4::class)
class ComposeKeyNavTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
    }

    // ── Key structure tests ─────────────────────────────────────────────

    @Test
    fun testArrowKeysCreatedByName() {
        // Verify arrow KeyValues can be created via getKeyByName
        val left = KeyValue.getKeyByName("left")
        val right = KeyValue.getKeyByName("right")
        val up = KeyValue.getKeyByName("up")
        val down = KeyValue.getKeyByName("down")

        assertNotNull("Left arrow key should be created", left)
        assertNotNull("Right arrow key should be created", right)
        assertNotNull("Up arrow key should be created", up)
        assertNotNull("Down arrow key should be created", down)

        // Arrow keys are Keyevent kind, each carrying its DPAD key code
        assertEquals("Left should be Keyevent", KeyValue.Kind.Keyevent, left!!.getKind())
        assertEquals("Right should be Keyevent", KeyValue.Kind.Keyevent, right!!.getKind())
        assertEquals("Up should be Keyevent", KeyValue.Kind.Keyevent, up!!.getKind())
        assertEquals("Down should be Keyevent", KeyValue.Kind.Keyevent, down!!.getKind())
        assertEquals(
            "Left must emit KEYCODE_DPAD_LEFT",
            android.view.KeyEvent.KEYCODE_DPAD_LEFT, left.getKeyevent()
        )
        assertEquals(
            "Right must emit KEYCODE_DPAD_RIGHT",
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT, right.getKeyevent()
        )
        assertEquals(
            "Up must emit KEYCODE_DPAD_UP",
            android.view.KeyEvent.KEYCODE_DPAD_UP, up.getKeyevent()
        )
        assertEquals(
            "Down must emit KEYCODE_DPAD_DOWN",
            android.view.KeyEvent.KEYCODE_DPAD_DOWN, down.getKeyevent()
        )
    }

    @Test
    fun testKeyWithNullKey0HasNinePositions() {
        // A Key with null center still has all 9 slots
        val emptyKey = KeyboardData.Key.EMPTY
        assertEquals("Key should have 9 positions", 9, emptyKey.keys.size)
        assertNull("Empty key should have null key0", emptyKey.keys[0])
    }

    @Test
    fun testKeyWithNullKey0PreservesNavSubkeys() {
        // Simulates the compose key when compose is disabled:
        // key0 is null, but arrow subkeys at 5-8 remain
        val left = KeyValue.getKeyByName("left")!!
        val right = KeyValue.getKeyByName("right")!!
        val up = KeyValue.getKeyByName("up")!!
        val down = KeyValue.getKeyByName("down")!!

        var key = KeyboardData.Key.EMPTY
        // key0 stays null (compose disabled)
        key = key.withKeyValue(5, left)   // West
        key = key.withKeyValue(6, right)  // East
        key = key.withKeyValue(7, up)     // North
        key = key.withKeyValue(8, down)   // South

        // key0 is null (compose disabled by locale filter)
        assertNull("key0 should be null (compose disabled)", key.keys[0])

        // Arrow subkeys at indices 5-8 should still be present
        assertNotNull("West (left) subkey at index 5 should exist", key.keys[5])
        assertNotNull("East (right) subkey at index 6 should exist", key.keys[6])
        assertNotNull("North (up) subkey at index 7 should exist", key.keys[7])
        assertNotNull("South (down) subkey at index 8 should exist", key.keys[8])

        // Verify they are the correct arrow keys
        assertEquals("Index 5 should be left arrow", left, key.keys[5])
        assertEquals("Index 6 should be right arrow", right, key.keys[6])
        assertEquals("Index 7 should be up arrow", up, key.keys[7])
        assertEquals("Index 8 should be down arrow", down, key.keys[8])
    }

    // ── Navigation subkey detection ─────────────────────────────────────

    /** The bottom-row cell carrying the four arrows, or fails. */
    private fun arrowCell(kw: KeyboardData): KeyboardData.Key = arrowCell(kw.rows.flatMap { it.keys })

    private fun arrowCell(cells: List<KeyboardData.Key>): KeyboardData.Key {
        val left = KeyValue.getKeyByName("left")
        val right = KeyValue.getKeyByName("right")
        val up = KeyValue.getKeyByName("up")
        val down = KeyValue.getKeyByName("down")
        val cell = cells.singleOrNull {
            it.keys[5] == left && it.keys[6] == right && it.keys[7] == up && it.keys[8] == down
        }
        assertNotNull("exactly one cell must carry left/right/up/down at 5/6/7/8", cell)
        return cell!!
    }

    /**
     * The real `res/xml/bottom_row.xml` compose cell (key0="loc compose", arrows at 5-8), and
     * the real locale filter ([LayoutModifier.modify_layout]): with compose not among the
     * extra keys the `loc` key0 goes, the arrows stay — the #104 state; with it, compose stays.
     */
    @Test
    fun testComposeKeyBottomRowStructure() {
        val compose = KeyValue.getKeyByName("compose")
        val raw = arrowCell(KeyboardData.load_row(context.resources, R.xml.bottom_row).keys)
        assertEquals("bottom_row.xml: the arrow cell's key0 is compose", compose, raw.keys[0])

        val cfg = Config.globalConfig()
        val savedParam = cfg.extra_keys_param
        val savedCustom = cfg.extra_keys_custom
        val savedSubtype = cfg.extra_keys_subtype
        try {
            cfg.extra_keys_custom = emptyMap()
            cfg.extra_keys_subtype = null

            // Compose unchecked in Extra Keys (or not offered by the locale): filtered out.
            cfg.extra_keys_param = savedParam - compose
            cfg.version++ // modify_layout memoizes per config version
            val off = arrowCell(LayoutModifier.modify_layout(qwerty()))
            assertNotEquals("the filter must drop the loc compose key", compose, off.keys[0])

            // Compose checked: the same cell keeps it.
            cfg.extra_keys_param = savedParam + (compose to KeyboardData.PreferredPos.ANYWHERE)
            cfg.version++
            val on = arrowCell(LayoutModifier.modify_layout(qwerty()))
            assertEquals("a checked compose key must stay on its cell", compose, on.keys[0])
        } finally {
            cfg.extra_keys_param = savedParam
            cfg.extra_keys_custom = savedCustom
            cfg.extra_keys_subtype = savedSubtype
            cfg.version++
        }
    }

    private fun qwerty(): KeyboardData {
        val kw = LayoutsPreference.layoutOfString(context.resources, "latn_qwerty_us")
        assertNotNull("latn_qwerty_us must load", kw)
        assertTrue("QWERTY takes the shared bottom row", kw!!.bottom_row)
        return kw
    }

    /**
     * #104's behaviour: a short swipe on the compose cell with key0 removed must still type its
     * arrow. Drives the real [Pointers] (down / move west / up) on that cell.
     */
    @Test
    fun testShortSwipeOnNullKey0CellTypesItsArrow() {
        val left = KeyValue.getKeyByName("left")!!
        var cell = KeyboardData.Key.EMPTY
        cell = cell.withKeyValue(5, left)
        cell = cell.withKeyValue(6, KeyValue.getKeyByName("right")!!)
        cell = cell.withKeyValue(7, KeyValue.getKeyByName("up")!!)
        cell = cell.withKeyValue(8, KeyValue.getKeyByName("down")!!)
        assertNull(cell.keys[0])

        val upValues = mutableListOf<KeyValue?>()
        val handler = object : Pointers.IPointerEventHandler {
            override fun modifyKey(k: KeyValue?, mods: Pointers.Modifiers): KeyValue? = k
            override fun onPointerDown(k: KeyValue?, isSwipe: Boolean) {}
            override fun onPointerUp(k: KeyValue?, mods: Pointers.Modifiers) { upValues.add(k) }
            override fun onPointerFlagsChanged(hapticEvent: HapticEvent?) {}
            override fun onPointerHold(k: KeyValue, mods: Pointers.Modifiers) {}
            override fun onSwipeMove(x: Float, y: Float, recognizer: ImprovedSwipeGestureRecognizer) {}
            override fun onSwipeEnd(recognizer: ImprovedSwipeGestureRecognizer) {}
            override fun isShiftLocked(): Boolean = false
            override fun isPointWithinKey(x: Float, y: Float, key: KeyboardData.Key): Boolean =
                x in 0f..120f && y in 0f..160f
            override fun isPointWithinKeyWithTolerance(x: Float, y: Float, key: KeyboardData.Key, tolerance: Float): Boolean =
                isPointWithinKey(x, y, key)
            override fun getKeyHypotenuse(key: KeyboardData.Key): Float = 200f
            override fun getKeyWidth(key: KeyboardData.Key): Float = 120f
            override fun onCustomShortSwipe(mapping: ShortSwipeMapping) {}
        }

        val config = Config.globalConfig()
        val saved = listOf(config.short_gestures_enabled, config.keyrepeat_enabled)
        val savedMin = config.short_gesture_min_distance
        val savedMax = config.short_gesture_max_distance
        val inst = InstrumentationRegistry.getInstrumentation()
        var pointers: Pointers? = null
        try {
            // Nav-subkey deferral (the #104 branch) needs key repeat on; 28% of a 200 px key
            // diagonal = 56 px minimum, 141% = 282 px maximum short-swipe displacement.
            config.edit {
                short_gestures_enabled = true
                keyrepeat_enabled = true
                short_gesture_min_distance = PercentOfKey(28)
                short_gesture_max_distance = PercentOfKey(141)
            }
            inst.runOnMainSync { pointers = Pointers(handler, config, context) }
            val p = pointers!!
            inst.runOnMainSync { p.onTouchDown(60f, 80f, 0, cell) }
            for (x in listOf(45f, 30f, 15f, 0f)) {
                Thread.sleep(12)
                inst.runOnMainSync { p.onTouchMove(x, 80f, 0) }
            }
            Thread.sleep(12)
            inst.runOnMainSync { p.onTouchUp(0) }

            assertEquals("a west short swipe on the null-key0 cell must type left", listOf<KeyValue?>(left), upValues)
        } finally {
            inst.runOnMainSync { pointers?.close() }
            config.edit {
                short_gestures_enabled = saved[0]
                keyrepeat_enabled = saved[1]
                short_gesture_min_distance = savedMin
                short_gesture_max_distance = savedMax
            }
        }
    }

    @Test
    fun testDirectionToIndexMapping() {
        // The production table Pointers.getKeyAtDirection() reads: 16 sectors clockwise from
        // north onto the 9 key positions (c=0 nw=1 ne=2 sw=3 se=4 w=5 e=6 n=7 s=8).
        val table = Pointers.DIRECTION_TO_INDEX
        assertEquals("16 directions", 16, table.size)
        assertEquals("Direction 0 (N) should map to index 7 (up)", 7, table[0])
        assertEquals("Direction 4 (E) should map to index 6 (right)", 6, table[4])
        assertEquals("Direction 8 (S) should map to index 8 (down)", 8, table[8])
        assertEquals("Direction 12 (W) should map to index 5 (left)", 5, table[12])
        // v1.2.2: the sector just before east is east again, not the NE subkey.
        assertEquals("Direction 3 must map to E", 6, table[3])
    }

    @Test
    fun testKeyValueGetKeyeventCode() {
        // Sanity check that getKeyevent() works for nav keys
        // (used by Pointers and KeyEventHandler to dispatch arrow events)
        // getKeyByName returns non-null (string-key fallback), so assert
        // unconditionally — the old `if (x != null)` guards could never skip
        // but read as if they might.
        val home = KeyValue.getKeyByName("home")
        val end = KeyValue.getKeyByName("end")

        assertEquals(KeyValue.Kind.Keyevent, home.getKind())
        assertEquals(KeyEvent.KEYCODE_MOVE_HOME, home.getKeyevent())
        assertEquals(KeyValue.Kind.Keyevent, end.getKind())
        assertEquals(KeyEvent.KEYCODE_MOVE_END, end.getKeyevent())
    }
}
