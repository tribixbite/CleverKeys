package tribixbite.cleverkeys

import android.util.Log
import android.util.Xml
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.kxml2.io.KXmlParser

/**
 * Maintainer 2026-11-29: Shift's North subkey is Caps Lock and Ctrl's is Ctrl lock; 123+ (the
 * number pane), which was on Ctrl's North edge since 2026-11-22, moved to Ctrl's South-East corner.
 *
 * Every bundled layout's Shift and Ctrl key, and the shared bottom row's Ctrl, are checked through
 * the real production parser ([KeyboardData.load_string_exn], which maps `key7=` and `n=` to slot
 * 7). Caps lock was `loc capslock` on most Shift keys' NE (or SW, E) corner, shown only with the
 * Caps Lock extra-key checkbox (off by default); it moved to the North edge, ungated, and appears
 * once per Shift key. User-customised layouts keep their own XML and Short Swipe mappings still win
 * their slot ([PointersSubkeyPopoverTest.aCustomMapping_winsItsSlot_andExecutes]): only the shipped
 * defaults changed.
 *
 * Mock tier: `android.util.Xml` is a stub off-device, so kxml2 is substituted.
 */
class ModifierLockSubkeyLayoutTest {

    private companion object {
        val LAYOUT_FILES: List<File> =
            File("src/main/layouts").listFiles { f -> f.name.endsWith(".xml") }!!.sortedBy { it.name } +
                File("res/xml/greekmath.xml")
        val SHARED_BOTTOM_ROW = File("res/xml/bottom_row.xml")

        /** key1=nw, key2=ne, key3=sw, key4=se, key5=w, key6=e, key7=n, key8=s. */
        const val NORTH = 7
        const val SOUTH_EAST = 4
        val SLOTS = 0..8
    }

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        mockkStatic(Xml::class)
        every { Xml.newPullParser() } answers { KXmlParser() }
    }

    @After
    fun teardown() = unmockkAll()

    private fun key(name: String): KeyValue = KeyValue.getKeyByName(name)

    private fun rowsOf(file: File): List<KeyboardData.Row> =
        if (file == SHARED_BOTTOM_ROW) {
            val rowXml = file.readText().replace(Regex("""<\?xml[^>]*\?>"""), "")
            KeyboardData.load_string_exn("<keyboard bottom_row=\"false\">$rowXml</keyboard>").rows
        } else {
            KeyboardData.load_string_exn(file.readText()).rows
        }

    /** Every key of [files] whose own (centre) value is [centre], labelled by its file. */
    private fun keysWithCentre(centre: String, files: List<File>): List<Pair<String, KeyboardData.Key>> =
        files.flatMap { f ->
            rowsOf(f).flatMap { it.keys }.filter { it.getKeyValue(0) == key(centre) }.map { f.name to it }
        }

    @Test
    fun everyShiftKeyLocksCapsOnItsNorthEdge() {
        val shifts = keysWithCentre("shift", LAYOUT_FILES)
        assertWithMessage("Shift keys found").that(shifts.size).isAtLeast(70)
        for ((source, shift) in shifts) {
            assertWithMessage("$source: Shift's North edge").that(shift.getKeyValue(NORTH)).isEqualTo(key("capslock"))
            assertWithMessage("$source: Caps Lock on Shift is not gated by the extra-keys checkbox")
                .that(shift.keyHasFlag(NORTH, KeyboardData.Key.F_LOC)).isFalse()
            assertWithMessage("$source: Caps Lock appears once on Shift")
                .that(SLOTS.count { shift.getKeyValue(it) == key("capslock") }).isEqualTo(1)
        }
    }

    @Test
    fun everyCtrlKeyLocksCtrlOnItsNorthEdgeWith123PlusAtSouthEast() {
        val ctrls = keysWithCentre("ctrl", LAYOUT_FILES + SHARED_BOTTOM_ROW)
        // The shared row plus Persian PC, Kurdish-Persian and Neo 2.
        assertWithMessage("Ctrl keys found").that(ctrls.size).isAtLeast(4)
        for ((source, ctrl) in ctrls) {
            assertWithMessage("$source: Ctrl's North edge").that(ctrl.getKeyValue(NORTH)).isEqualTo(key("ctrl_lock"))
            assertWithMessage("$source: Ctrl's South-East corner").that(ctrl.getKeyValue(SOUTH_EAST))
                .isEqualTo(key("switch_numeric"))
            for (slot in listOf(NORTH, SOUTH_EAST)) {
                assertWithMessage("$source: slot $slot is not gated by an extra-keys checkbox")
                    .that(ctrl.keyHasFlag(slot, KeyboardData.Key.F_LOC)).isFalse()
            }
        }
    }

    /** Ctrl lock is its own key value (not a string key spelling its name) and is described. */
    @Test
    fun ctrlLockIsAnEventKeyWithAShortLabel() {
        val lock = key("ctrl_lock")
        assertThat(lock.getKind()).isEqualTo(KeyValue.Kind.Event)
        assertThat(lock.getEvent()).isEqualTo(KeyValue.Event.CTRL_LOCK)
        assertThat(lock.getString()).isNotEqualTo("ctrl_lock")
        assertThat(lock.getString().length).isAtMost(5)
    }
}
