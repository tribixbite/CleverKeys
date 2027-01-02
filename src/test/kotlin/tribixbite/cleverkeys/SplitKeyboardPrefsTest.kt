package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test
import tribixbite.cleverkeys.backup.PrefValue
import tribixbite.cleverkeys.backup.SETTINGS_DEFAULTS
import tribixbite.cleverkeys.backup.SettingsValidation

/** When the keyboard is split ([SplitKeyboardPrefs]). */
class SplitKeyboardPrefsTest {

    private fun active(mode: SplitKeyboardMode, foldable: Boolean, smallestWidthDp: Int, numpad: Boolean = false) =
        SplitKeyboardPrefs.active(mode, foldable, smallestWidthDp, numberPadBeside = numpad)

    @Test
    fun onlyAScreenWideOnItsShortSideSplits() {
        for (mode in listOf(SplitKeyboardMode.FOLDABLES, SplitKeyboardMode.FOLDABLES_AND_TABLETS)) {
            assertThat(active(mode, true, 411)).isFalse() // folded, upright or sideways
            assertThat(active(mode, true, 599)).isFalse()
            assertThat(active(mode, true, 600)).isTrue()
            assertThat(active(mode, true, 752)).isTrue() // unfolded
            assertThat(active(mode, true, 0)).isFalse() // unknown
        }
        // A regular phone never splits, whatever is chosen.
        assertThat(active(SplitKeyboardMode.FOLDABLES_AND_TABLETS, false, 411)).isFalse()
    }

    @Test
    fun theChoiceNamesTheDevices() {
        assertThat(active(SplitKeyboardMode.FOLDABLES, foldable = false, smallestWidthDp = 800)).isFalse()
        assertThat(active(SplitKeyboardMode.FOLDABLES_AND_TABLETS, foldable = false, smallestWidthDp = 800)).isTrue()
        for (foldable in listOf(true, false)) assertThat(active(SplitKeyboardMode.NEVER, foldable, 800)).isFalse()
    }

    @Test
    fun besideANumberPadItStaysWhole() {
        assertThat(active(SplitKeyboardMode.FOLDABLES_AND_TABLETS, true, 752, numpad = true)).isFalse()
    }

    /** The default is one value for every device, so a backup means the same wherever it is restored. */
    @Test
    fun theDefaultIsTheSameOnEveryDevice() {
        assertThat(SplitKeyboardMode.of(Defaults.SPLIT_KEYBOARD)).isEqualTo(SplitKeyboardMode.FOLDABLES)
        assertThat(SETTINGS_DEFAULTS[SplitKeyboardPrefs.MODE]).isEqualTo(PrefValue.Str(Defaults.SPLIT_KEYBOARD))
    }

    @Test
    fun aBackupMayOnlyCarryAValueSettingsOffers() {
        for (mode in SplitKeyboardMode.entries) {
            assertThat(SplitKeyboardMode.of(mode.value)).isEqualTo(mode)
            assertWithMessage(mode.value).that(SettingsValidation.validate(SplitKeyboardPrefs.MODE, PrefValue.Str(mode.value))).isNull()
        }
        for (bad in listOf("", "always", "true", "FOLDABLES")) {
            assertThat(SplitKeyboardMode.of(bad)).isNull()
            assertWithMessage("'$bad'").that(SettingsValidation.validate(SplitKeyboardPrefs.MODE, PrefValue.Str(bad))).isNotNull()
        }
    }

    /** The dropdown stores by position, so its labels must stay in the order of [SplitKeyboardMode]. */
    @Test
    fun theDropdownListsTheModesInOrder() {
        val src = File("src/main/kotlin/tribixbite/cleverkeys/ui/settings/sections/AppearanceSection.kt").readText()
        val shown = Regex("""R\.string\.appearance_split_(never|foldables_tablets|foldables)\)""").findAll(src).map { it.groupValues[1] }.toList()
        assertThat(shown).isEqualTo(SplitKeyboardMode.entries.map { it.value })
    }
}
