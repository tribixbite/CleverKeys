package tribixbite.cleverkeys

import android.graphics.Rect
import android.graphics.Region
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.minimize.KeyboardMinimizer
import tribixbite.cleverkeys.minimize.MinimizedKeyboardView
import tribixbite.cleverkeys.minimize.MinimizedStyle
import tribixbite.cleverkeys.testsupport.FrameworkStubBodies

/**
 * The service side of the Quick Settings tile and of the minimized keyboard (audit 2026-12-09
 * rows 18 and 27; `.claude/skills/keyboard-tile-and-minimize.md`). The decision table
 * (`KeyboardTileActionTest`), the tile session (`TileShowSessionTest`) and the minimizer
 * (`KeyboardMinimizerTest`) are tested alone; these drive them through the real service:
 *
 * Tile:
 *  - a tap with the keyboard on screen asks the system to hide it, as the user's own hide;
 *  - a tap after the shade already hid it does not hide anything, but the hide now counts as the
 *    user's, so the next tap shows the keyboard;
 *  - a tap with the keyboard hidden asks to show it at once and keeps asking every
 *    [TileShowSession.RETRY_INTERVAL_MS] until it shows (the loop then stops) or
 *    [TileShowSession.RETRY_WINDOW_MS] passes;
 *  - Back while the keyboard shows is the user's hide; any other hide is not.
 *
 * Minimized keyboard:
 *  - the floating button leaves the app the whole window (content and visible insets at the
 *    window's bottom) and takes touches only in the button's own rectangle;
 *  - the bar, a button not yet attached and the full keyboard keep the platform's insets;
 *  - leaving the field brings the full keyboard back, and so does the tile's show.
 *
 * Mock tier ([ImeServiceHarness]); the minimized view is a mock (a real one needs `View`).
 */
class ServiceTileAndMinimizeTest {

    private val harness = ImeServiceHarness()
    private val service get() = harness.service
    private var originalSdk = 0

    @Before
    fun setUp() {
        originalSdk = Build.VERSION.SDK_INT
        // requestShowSelf exists from API 28; below that the service uses the window token.
        ForcedSdkInt.set(Build.VERSION_CODES.P)
        SystemClock.uptime = 1_000_000L
        // Input is bound to a notes app's field.
        harness.editorInfo = ImeServiceHarness.editor(packageName = "com.example.notes")
        harness.inputConnection = mockk<InputConnection>(relaxed = true)
    }

    @After
    fun tearDown() {
        ForcedSdkInt.set(originalSdk)
        SystemClock.uptime = 0L
        unmockkAll()
    }

    private fun showWindow() {
        harness.isInputViewShown = true
        service.onWindowShown()
    }

    private fun hideWindow() {
        harness.isInputViewShown = false
        service.onWindowHidden()
    }

    private fun hideRequests() = FrameworkStubBodies.callsOf("requestHideSelf")
    private fun showRequests() = FrameworkStubBodies.callsOf("requestShowSelf")

    // ---------------------------------------------------------------- tile (row 27)

    @Test
    fun aTileTapOverTheShownKeyboardHidesItAsTheUsersHide() {
        showWindow()

        service.hideFromTile()

        assertWithMessage("requestHideSelf calls").that(hideRequests().map { it.args }).containsExactly(listOf(0))
        hideWindow() // the system hides the window
        assertWithMessage("the hide is the user's (the next tap shows)").that(service.tileSnapshot().dismissedByUser).isTrue()
    }

    @Test
    fun aTileTapAfterTheShadeHidTheKeyboardKeepsItHiddenAndMakesTheHideTheUsers() {
        showWindow()
        hideWindow() // the shade opening hid it
        assertWithMessage("the shade's hide is not the user's").that(service.tileSnapshot().dismissedByUser).isFalse()

        service.hideFromTile()

        assertWithMessage("nothing to hide: no request").that(hideRequests()).isEmpty()
        assertWithMessage("the hide now counts as the user's").that(service.tileSnapshot().dismissedByUser).isTrue()
    }

    @Test
    fun aTileTapWithTheKeyboardHiddenAsksAtOnceAndRetriesUntilItShows() {
        showWindow()
        hideWindow()

        service.showFromTile()
        assertWithMessage("first request at once").that(showRequests().map { it.args }).containsExactly(listOf(0))
        assertWithMessage("a retry tick posted").that(harness.posted).hasSize(1)

        SystemClock.uptime += TileShowSession.RETRY_INTERVAL_MS
        harness.runPosted() // the app hid its keyboard again; still hidden
        assertWithMessage("asked again on the retry tick").that(showRequests()).hasSize(2)
        assertWithMessage("and the next tick posted").that(harness.posted).hasSize(1)

        showWindow()
        assertWithMessage("shown: the retry loop is removed").that(harness.posted).isEmpty()
        assertWithMessage("no further request").that(showRequests()).hasSize(2)
    }

    @Test
    fun theTileRetryStopsAtItsDeadline() {
        showWindow()
        hideWindow()
        service.showFromTile()

        SystemClock.uptime += TileShowSession.RETRY_WINDOW_MS + 1
        harness.runPosted()

        assertWithMessage("no request after the deadline").that(showRequests()).hasSize(1)
        assertWithMessage("the loop stopped").that(harness.posted).isEmpty()
    }

    @Test
    fun backWhileTheKeyboardShowsIsTheUsersHideAndAnotherHideIsNot() {
        val back = mockk<KeyEvent>(relaxed = true)
        every { back.isSystem } returns true

        showWindow()
        service.onKeyDown(KeyEvent.KEYCODE_BACK, back)
        hideWindow()
        assertWithMessage("hidden by Back").that(service.tileSnapshot().dismissedByUser).isTrue()

        showWindow()
        hideWindow()
        assertWithMessage("hidden by something else (the shade, the app)").that(service.tileSnapshot().dismissedByUser).isFalse()
    }

    // ------------------------------------------------------- minimized keyboard (row 18)

    private val fullView: View = detachedViewMock()
    private val minimized = mockk<MinimizedKeyboardView>(relaxed = true)

    /** The keyboard shows [fullView]; minimizing builds [minimized] (attached, 2,000 px window). */
    private fun keyboardShown(attached: Boolean = true) {
        every { minimized.parent } returns null
        every { minimized.isAttachedToWindow } returns attached
        val root = mockk<View>(relaxed = true)
        every { root.height } returns 2_000
        every { minimized.rootView } returns root
        every { minimized.touchableArea(any()) } answers {
            firstArg<Rect>().apply { left = 900; top = 1_800; right = 1_040; bottom = 1_940 }
        }
        // The minimizer builds a real MinimizedKeyboardView (needs View); hand it the mock instead.
        val minimizer = harness.get<KeyboardMinimizer<View>>("_minimizer")
        KeyboardMinimizer::class.java.getDeclaredField("createMinimized").apply { isAccessible = true }
            .set(minimizer, { minimized as View })
        service.setInputView(fullView)
        showWindow()
    }

    // ------------------------------------------- restart without a reinstall (2026-12-19)

    /**
     * Minecraft landscape resize (Saga .83, 2026-12-19): Minecraft Bedrock's chat restarts input
     * on every injected character, and every restart reached `setInputView`. Removing and adding
     * the shown view again re-attached the keyboard, which the Saga laid out for ~5 frames
     * without its cutout inset (the key rows widened and snapped back per character). The view
     * already shown and still in the window is not reinstalled: no `removeView`, no second
     * platform `setInputView`, and so no detach and attach.
     */
    @Test
    fun aRestartWithTheShownViewStillInTheWindowDoesNotReinstallIt() {
        val view = detachedViewMock()
        service.setInputView(view)
        assertWithMessage("the first show installs the view")
            .that(FrameworkStubBodies.callsOf("setInputView")).hasSize(1)

        // The platform put it in its input frame: attached, with a parent.
        val frame = mockk<android.view.ViewGroup>(relaxed = true)
        every { view.parent } returns frame
        every { view.isAttachedToWindow } returns true
        repeat(3) { service.setInputView(view) }

        assertWithMessage("restarts with the same attached view do not reinstall it")
            .that(FrameworkStubBodies.callsOf("setInputView")).hasSize(1)
        verify(exactly = 0) { frame.removeView(any()) }
    }

    /** A view whose window the platform replaced, or another view, is still installed. */
    @Test
    fun aDetachedOrDifferentViewIsStillInstalled() {
        val view = detachedViewMock()
        service.setInputView(view)
        val oldFrame = mockk<android.view.ViewGroup>(relaxed = true)
        every { view.parent } returns oldFrame
        // initViews after a configuration change: the old frame left the window.
        every { view.isAttachedToWindow } returns false
        service.setInputView(view)
        assertWithMessage("a view out of the window is installed again")
            .that(FrameworkStubBodies.callsOf("setInputView")).hasSize(2)
        verify(exactly = 1) { oldFrame.removeView(view) }

        val other = detachedViewMock()
        service.setInputView(other)
        assertWithMessage("another view is installed")
            .that(lastShownView()).isSameInstanceAs(other)
    }

    /** Insets as the platform hands them over, with recognisable values and a recording region. */
    private fun insets(): Pair<InputMethodService.Insets, Region> {
        val region = mockk<Region>(relaxed = true)
        val insets = ObjenesisStd().newInstance(InputMethodService.Insets::class.java).apply {
            contentTopInsets = 7
            visibleTopInsets = 7
            touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_FRAME
        }
        InputMethodService.Insets::class.java.getField("touchableRegion").apply { isAccessible = true }.set(insets, region)
        return insets to region
    }

    private fun lastShownView(): Any? = FrameworkStubBodies.callsOf("setInputView").last().args.single()

    @Test
    fun theFloatingButtonGivesTheAppTheWholeWindowAndTakesTouchesOnlyOnItself() {
        keyboardShown()
        service.minimizeKeyboard(MinimizedStyle.FAB)
        assertWithMessage("the button is what the window shows").that(lastShownView()).isSameInstanceAs(minimized)

        val (insets, region) = insets()
        service.onComputeInsets(insets)

        assertWithMessage("content insets at the window's bottom").that(insets.contentTopInsets).isEqualTo(2_000)
        assertWithMessage("visible insets at the window's bottom").that(insets.visibleTopInsets).isEqualTo(2_000)
        assertWithMessage("touchable: a region").that(insets.touchableInsets).isEqualTo(InputMethodService.Insets.TOUCHABLE_INSETS_REGION)
        val rect = slot<Rect>()
        verify(exactly = 1) { region.set(capture(rect)) }
        assertWithMessage("the region is the button's rectangle")
            .that(listOf(rect.captured.left, rect.captured.top, rect.captured.right, rect.captured.bottom))
            .containsExactly(900, 1_800, 1_040, 1_940).inOrder()
    }

    @Test
    fun theBarAnUnattachedButtonAndTheFullKeyboardKeepThePlatformInsets() {
        keyboardShown(attached = false)
        for (case in listOf("full keyboard", "button not attached", "bar")) {
            when (case) {
                "button not attached" -> service.minimizeKeyboard(MinimizedStyle.FAB)
                "bar" -> {
                    every { minimized.isAttachedToWindow } returns true
                    service.minimizeKeyboard(MinimizedStyle.BAR)
                }
            }
            val (insets, region) = insets()
            service.onComputeInsets(insets)
            assertWithMessage("$case: content insets").that(insets.contentTopInsets).isEqualTo(7)
            assertWithMessage("$case: visible insets").that(insets.visibleTopInsets).isEqualTo(7)
            assertWithMessage("$case: touchable").that(insets.touchableInsets).isEqualTo(InputMethodService.Insets.TOUCHABLE_INSETS_FRAME)
            verify(exactly = 0) { region.set(any<Rect>()) }
        }
    }

    @Test
    fun leavingTheFieldBringsTheFullKeyboardBack() {
        keyboardShown()
        service.minimizeKeyboard(MinimizedStyle.BAR)
        assertWithMessage("minimized").that(lastShownView()).isSameInstanceAs(minimized)

        service.onFinishInputView(true)

        assertWithMessage("the full keyboard is back in the window").that(lastShownView()).isSameInstanceAs(fullView)
        assertWithMessage("no minimized style left").that(harness.get<KeyboardMinimizer<View>>("_minimizer").style).isNull()
    }

    @Test
    fun theTilesShowBringsTheFullKeyboardBackAndAnOrdinaryShowDoesNot() {
        keyboardShown()
        service.minimizeKeyboard(MinimizedStyle.FAB)
        hideWindow() // the shade hid it; the field was not left
        showWindow() // shown again by the app, not by the tile
        assertWithMessage("an ordinary show keeps it minimized").that(lastShownView()).isSameInstanceAs(minimized)

        hideWindow()
        service.showFromTile()
        showWindow()
        assertWithMessage("the tile's show is the full keyboard").that(lastShownView()).isSameInstanceAs(fullView)
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun installFramework() = ImeServiceHarness.installFramework()

        @JvmStatic
        @AfterClass
        fun uninstallFramework() = ImeServiceHarness.uninstallFramework()
    }
}
