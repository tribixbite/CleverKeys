package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BackspaceRepeatRampTest {

    @Test
    fun backspaceWordRepeatDelayMs_pausesAfterFirstWordThenRampsFaster() {
        assertThat(Pointers.backspaceWordRepeatDelayMs(0)).isEqualTo(450L)
        assertThat(Pointers.backspaceWordRepeatDelayMs(1)).isEqualTo(300L)
        assertThat(Pointers.backspaceWordRepeatDelayMs(2)).isEqualTo(220L)
        assertThat(Pointers.backspaceWordRepeatDelayMs(3)).isEqualTo(160L)
        assertThat(Pointers.backspaceWordRepeatDelayMs(4)).isEqualTo(120L)
        assertThat(Pointers.backspaceWordRepeatDelayMs(10)).isEqualTo(120L)
    }
}
