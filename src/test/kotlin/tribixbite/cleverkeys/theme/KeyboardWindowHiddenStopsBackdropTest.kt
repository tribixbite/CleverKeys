package tribixbite.cleverkeys.theme

import android.os.Handler
import android.os.Looper
import android.view.View
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.Keyboard2View
import tribixbite.cleverkeys.prefs.ConfigSnapshot
import tribixbite.cleverkeys.testsupport.FrameworkStubBodies

/**
 * The keyboard view's own window callback stops the animated backdrop when the keyboard window is
 * hidden (app switch, keyboard closed) — spec `docs/specs/scene-backdrops-and-power.md` §2: a
 * hidden keyboard schedules no frames. `Keyboard2View.onWindowVisibilityChanged` calls
 * `BackdropDrawable.stopMotion()` itself rather than trusting the drawable's `setVisible`, which
 * does not fire when the drawable never saw itself hidden. Coverage audit 2026-12-09 row 7: this was
 * the one call of the motion loop's wiring no test reached.
 *
 * Mock tier: a real [Keyboard2View] without its constructor (Objenesis), `android.view.View`'s stub
 * bodies replaced by [FrameworkStubBodies] so `super.onWindowVisibilityChanged` is a no-op and
 * `getBackground()` answers a MockK [BackdropDrawable] (`Handler`'s constructor and
 * `Looper.getMainLooper` made to work for the drawable's class initialiser).
 */
class KeyboardWindowHiddenStopsBackdropTest {

    private lateinit var backdrop: BackdropDrawable
    private lateinit var view: Keyboard2View

    @Before
    fun setUp() {
        FrameworkStubBodies.clear()
        FrameworkStubBodies.install(listOf(View::class.java))
        // BackdropDrawable's companion builds `Handler(Looper.getMainLooper())` when the class
        // initialises (here, when MockK first instantiates it): both are android.jar stubs.
        FrameworkStubBodies.install(listOf(Handler::class.java), delegateMethods = false)
        mockkStatic(Looper::class)
        every { Looper.getMainLooper() } returns mockk(relaxed = true)
        backdrop = mockk(relaxed = true)
        FrameworkStubBodies.answer("getBackground") { _, _ -> backdrop }
        view = ObjenesisStd().newInstance(Keyboard2View::class.java)
        // The shown path reads "Animated scenes" from the config snapshot (syncBackdropMotion).
        val snapshot = mockk<ConfigSnapshot>(relaxed = true)
        every { snapshot.look_backdrop_motion } returns true
        val config = mockk<Config>(relaxed = true)
        every { config.snapshot } returns snapshot
        Keyboard2View::class.java.getDeclaredField("_config").apply { isAccessible = true }.set(view, config)
    }

    @After
    fun tearDown() {
        unmockkAll()
        FrameworkStubBodies.clear()
    }

    /** `onWindowVisibilityChanged` is protected: called as the window manager would. */
    private fun windowVisibility(visibility: Int) {
        Keyboard2View::class.java.getDeclaredMethod("onWindowVisibilityChanged", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(view, visibility)
    }

    @Test
    fun aHiddenKeyboardWindowStopsTheBackdropMotion() {
        windowVisibility(View.GONE)
        verify(exactly = 1) { backdrop.stopMotion() }
        verify(exactly = 0) { backdrop.wake() }
    }

    @Test
    fun anInvisibleKeyboardWindowStopsTheBackdropMotion() {
        windowVisibility(View.INVISIBLE)
        verify(exactly = 1) { backdrop.stopMotion() }
    }

    /** Control: the same call with the window shown moves the backdrop and stops nothing. */
    @Test
    fun aShownKeyboardWindowWakesTheBackdropAndDoesNotStopIt() {
        windowVisibility(View.VISIBLE)
        verify(exactly = 0) { backdrop.stopMotion() }
        verify(exactly = 1) { backdrop.setMotionEnabled(true) }
        verify(exactly = 1) { backdrop.wake() }
    }

    companion object {
        @JvmStatic
        @AfterClass
        fun restoreFramework() = FrameworkStubBodies.uninstall()
    }
}
