package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** When the keyboard is split ([SplitKeyboardPrefs]). */
class SplitKeyboardPrefsTest {

    @Test
    fun onlyAScreenWideOnItsShortSideSplits() {
        fun active(smallestWidthDp: Int) = SplitKeyboardPrefs.active(true, smallestWidthDp, numberPadBeside = false)
        assertThat(active(411)).isFalse() // a phone, and a folded foldable, upright or sideways
        assertThat(active(599)).isFalse()
        assertThat(active(600)).isTrue()
        assertThat(active(752)).isTrue() // an unfolded foldable
        assertThat(active(0)).isFalse() // unknown
    }

    @Test
    fun offOrBesideANumberPadItStaysWhole() {
        assertThat(SplitKeyboardPrefs.active(false, 752, numberPadBeside = false)).isFalse()
        assertThat(SplitKeyboardPrefs.active(true, 752, numberPadBeside = true)).isFalse()
    }
}
