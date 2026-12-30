package tribixbite.cleverkeys

import android.text.InputType
import com.google.common.truth.Truth.assertThat
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test

/**
 * Folding or unfolding the phone with the keyboard open: the framework shows the keyboard again
 * before the new configuration is read, so the keys must be set once more when the refreshed
 * [Config] says the split changed ([CleverKeysService.onConfigChanged]).
 */
class ServiceSplitChangeTest {

    private val harness = ImeServiceHarness()
    private val service get() = harness.service
    private val textLayout = mockk<KeyboardData>(relaxed = true)
    private lateinit var config: Config
    private lateinit var layouts: LayoutManager

    @Before
    fun setUp() {
        config = harness.get("_config")
        layouts = spyk(LayoutManager(service, config, textLayout))
        every { layouts.current_layout_unmodified() } answers { layouts.getCurrentSpecialLayout() ?: textLayout }
        mockkStatic(LayoutModifier::class)
        every { LayoutModifier.modify_layout(any()) } answers { firstArg() }
        harness.set("_layoutManager", layouts)
        harness.set("_layoutBridge", LayoutBridge(layouts) { harness.keyboardView })
        config.split_active = false
        config.split_repeat_middle_keys = true
        harness.set("_shownSplit", false to true)
    }

    @After
    fun tearDown() = unmockkAll()

    private fun shown(): KeyboardData {
        val layout = slot<KeyboardData>()
        verify(exactly = 1) { harness.keyboardView.setKeyboardKeepingHeldModifiers(capture(layout)) }
        return layout.captured
    }

    @Test
    fun theLettersAreSetAgainWhenTheSplitChangesAndOnlyThen() {
        service.onConfigChanged(config)
        verify(exactly = 0) { harness.keyboardView.setKeyboardKeepingHeldModifiers(any()) }

        config.split_active = true // unfolded
        service.onConfigChanged(config)
        assertThat(shown()).isSameInstanceAs(textLayout)

        clearMocks(harness.keyboardView, answers = false)
        service.onConfigChanged(config) // any later refresh
        verify(exactly = 0) { harness.keyboardView.setKeyboardKeepingHeldModifiers(any()) }

        config.split_active = false // folded again
        service.onConfigChanged(config)
        assertThat(shown()).isSameInstanceAs(textLayout)
    }

    @Test
    fun aPhonePadIsLoadedAgain() {
        val before = mockk<KeyboardData>(relaxed = true)
        val after = mockk<KeyboardData>(relaxed = true)
        config.selected_number_layout = NumberLayout.PIN
        every { layouts.loadPinentry(R.raw.pin) } returns after
        layouts.setSpecialLayout(before)
        harness.editorInfo = ImeServiceHarness.editor(InputType.TYPE_CLASS_PHONE)

        config.split_active = true
        service.onConfigChanged(config)

        assertThat(layouts.getCurrentSpecialLayout()).isSameInstanceAs(after)
        assertThat(shown()).isSameInstanceAs(after)
    }

    companion object {
        @BeforeClass @JvmStatic fun install() = ImeServiceHarness.installFramework()
        @AfterClass @JvmStatic fun uninstall() = ImeServiceHarness.uninstallFramework()
    }
}
