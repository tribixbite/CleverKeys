package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Test
import org.objenesis.ObjenesisStd

/**
 * Preference-driven UI updates reach the views ON SCREEN, not the ones that existed when the
 * handler was created. A theme change — now also a switch onto a layout bound to another theme
 * — replaces the keyboard view and suggestion bar; the handler used to keep the originals, so a
 * later opacity change went to a detached bar (2026-10-17).
 */
class PreferenceUIUpdateHandlerViewsTest {

    @Test
    fun opacityAndLayoutGoToTheCurrentViewsAfterTheyAreReplaced() {
        val config = ObjenesisStd().newInstance(Config::class.java)
        config.suggestion_bar_opacity = 42
        val layout = ObjenesisStd().newInstance(KeyboardData::class.java)
        val bridge = mockk<LayoutBridge> { every { getCurrentLayout() } returns layout }
        val firstBar = mockk<SuggestionBar>(relaxed = true)
        val firstView = mockk<Keyboard2View>(relaxed = true)
        var bar = firstBar
        var view = firstView
        val handler = PreferenceUIUpdateHandler.create(config, bridge, { view }, { bar })

        // The theme changes: both views are rebuilt.
        bar = mockk(relaxed = true)
        view = mockk(relaxed = true)
        handler.handlePreferenceChange("suggestion_bar_opacity")

        verify { bar.setOpacity(42) }
        // Shown again keeping what is latched or locked (HeldModifierCarryTest, 2026-11-23).
        verify { view.setKeyboardKeepingHeldModifiers(layout) }
        verify(exactly = 0) { firstBar.setOpacity(any()) }
        verify(exactly = 0) { firstView.setKeyboardKeepingHeldModifiers(any()) }
        verify(exactly = 0) { firstView.setKeyboard(any()) }
    }

    /**
     * Audit M-20: a switch between layouts of one language reached no swipe warm-up, so a template
     * build for the layout just left kept the decode thread and the new one was built by the
     * first swipe on it.
     */
    @Test
    fun aLayoutSwitchWarmsTheSwipeEngineForTheNewLayout() {
        var switches = 0
        val handler = PreferenceUIUpdateHandler.create(null, null, { null }, { null }) { switches++ }

        handler.handlePreferenceChange("vibrate_custom")
        assertWithMessage("another preference").that(switches).isEqualTo(0)
        handler.handlePreferenceChange("current_layout_portrait")
        handler.handlePreferenceChange("current_layout_landscape")
        assertWithMessage("a layout switch in either orientation").that(switches).isEqualTo(2)
    }
}
