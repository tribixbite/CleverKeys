package tribixbite.cleverkeys.ml.gesture

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.KeyboardData

/**
 * Reading the running layout for subkey prompts ([LayoutDescriptions]): the north slot is index
 * 7 and north-east index 2 of `KeyboardData.Key.keys` (`1 7 2 / 5 0 6 / 3 8 4`), only letter
 * keys count, only TEXT subkeys become prompts, and a slot the user remapped is left out.
 */
class LayoutDescriptionsTest {

    private fun key(centre: KeyValue, vararg slots: Pair<Int, KeyValue>): KeyboardData.Key =
        slots.fold(KeyboardData.Key.EMPTY.withKeyValue(0, centre)) { k, (i, v) -> k.withKeyValue(i, v) }

    private val g = key(
        KeyValue.makeCharKey('g'),
        7 to KeyValue.makeStringKey("5"),
        2 to KeyValue.makeCharKey('%'),
        8 to KeyValue.makeCharKey('_'),
    )
    private val h = key(KeyValue.makeCharKey('h')) // no subkey at all
    private val digit = key(KeyValue.makeCharKey('7'), 7 to KeyValue.makeCharKey('&'))

    @Test
    fun northIsSlot7AndNorthEastSlot2OnLetterKeysOnly() {
        val d = LayoutDescriptions.describeRows("test", listOf(listOf(digit), listOf(g, h)))

        assertThat(d.name).isEqualTo("test")
        // The digit-only row is dropped: a digit key is not a letter key.
        assertThat(d.rows).hasSize(1)
        val (kg, kh) = d.rows[0]
        assertThat(kg).isEqualTo(LayoutDescription.LayoutKey("g", north = "5", northEast = "%", hasSubkeys = true))
        assertThat(kh).isEqualTo(LayoutDescription.LayoutKey("h", north = null, northEast = null, hasSubkeys = false))
        assertThat(d.letters).containsExactly("g", "h")
    }

    @Test
    fun aRemappedSlotGetsNoPrompt() {
        val d = LayoutDescriptions.describeRows(null, listOf(listOf(g))) { letter, dir -> letter == "g" && dir == "n" }
        assertThat(d.rows[0][0].north).isNull()
        assertThat(d.rows[0][0].northEast).isEqualTo("%")
    }

    @Test
    fun onlyTextSlotsCount() {
        assertThat(LayoutDescriptions.textOf(KeyValue.makeCharKey('5'))).isEqualTo("5")
        assertThat(LayoutDescriptions.textOf(KeyValue.makeStringKey("ab"))).isEqualTo("ab")
        assertThat(LayoutDescriptions.textOf(null)).isNull()
        assertThat(
            LayoutDescriptions.textOf(KeyValue.keyeventKey(0xE003, android.view.KeyEvent.KEYCODE_DEL, 0))
        ).isNull()
    }
}
