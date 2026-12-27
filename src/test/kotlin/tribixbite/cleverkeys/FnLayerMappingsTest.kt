package tribixbite.cleverkeys

import android.content.Context
import android.content.res.AssetManager
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.io.FileInputStream
import org.junit.Before
import org.junit.Test

/**
 * Verifies every custom Fn-layer mapping requested for Malaysia & daily use is actually compiled
 * into `ComposeKeyData.fn` (from `srcs/compose/fn.json`) or routed by `KeyModifier.applyFn`.
 */
class FnLayerMappingsTest {

    @Before
    fun loadComposeData() {
        val bin = File("src/main/assets/compose_data.bin")
        assertWithMessage("run generateComposeData first: ${bin.absolutePath}").that(bin.exists()).isTrue()
        val assets = mockk<AssetManager>()
        every { assets.open("compose_data.bin") } answers { FileInputStream(bin) }
        val context = mockk<Context>()
        every { context.assets } returns assets
        ComposeKeyData.initialize(context)
    }

    private fun fnOf(ch: Char): KeyValue =
        KeyModifier.modify(KeyValue.makeCharKey(ch), KeyValue.Modifier.FN)

    @Test
    fun numbersOneToZero_mapToFractionsAndMathSymbols() {
        val expected = mapOf(
            '1' to "½",
            '2' to "²",
            '3' to "³",
            '4' to "¼",
            '5' to "¾",
            '6' to "±",
            '7' to "≈",
            '8' to "≠",
            '9' to "≤",
            '0' to "≥",
        )
        for ((key, out) in expected) {
            assertWithMessage("Fn + '$key'").that(fnOf(key).getString()).isEqualTo(out)
        }
    }

    @Test
    fun dailyAndMalaysiaSymbols_areActiveInFnLayer() {
        val expected = mapOf(
            'r' to "RM ",
            'd' to "°",
            'b' to "•",
            'w' to "→",
            'm' to "×",
            'n' to "÷",
            'g' to "✓",
            'f' to "✗",
            's' to "★",
            'h' to "♥",
            'p' to "π",
            'k' to "©",
            't' to "™",
            '.' to "…",
            'e' to "€",
            'l' to "£",
        )
        for ((key, out) in expected) {
            assertWithMessage("Fn + '$key'").that(fnOf(key).getString()).isEqualTo(out)
        }
    }

    @Test
    fun editShortcuts_returnRealEditingActions() {
        assertThat(fnOf('a').getEditing()).isEqualTo(KeyValue.Editing.SELECT_ALL)
        assertThat(fnOf('c').getEditing()).isEqualTo(KeyValue.Editing.COPY)
        assertThat(fnOf('v').getEditing()).isEqualTo(KeyValue.Editing.PASTE)
        assertThat(fnOf('x').getEditing()).isEqualTo(KeyValue.Editing.CUT)
        assertThat(fnOf('z').getEditing()).isEqualTo(KeyValue.Editing.UNDO)
        assertThat(fnOf('y').getEditing()).isEqualTo(KeyValue.Editing.REDO)
    }
}
