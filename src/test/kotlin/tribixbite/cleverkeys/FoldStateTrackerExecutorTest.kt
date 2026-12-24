package tribixbite.cleverkeys

import android.content.Context
import androidx.core.content.ContextCompat
import androidx.window.java.layout.WindowInfoTrackerCallbackAdapter
import androidx.window.layout.WindowInfoTracker
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Test

/**
 * Audit 2026-12-24, M-7: a fold change re-reads the Config and lays the keyboard out again, which
 * is main-thread work. The listener was registered with a run-in-place executor, so it ran on
 * whatever thread the window library delivered on; it now asks for the main one.
 */
class FoldStateTrackerExecutorTest {

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun registersWindowLayoutListenerOnMainExecutor() {
        val context = mockk<Context>(relaxed = true)
        val main = Executor { it.run() }
        mockkStatic(ContextCompat::class)
        every { ContextCompat.getMainExecutor(context) } returns main
        mockkObject(WindowInfoTracker.Companion)
        every { WindowInfoTracker.getOrCreate(any()) } returns mockk(relaxed = true)
        mockkConstructor(WindowInfoTrackerCallbackAdapter::class)
        every { anyConstructed<WindowInfoTrackerCallbackAdapter>().addWindowLayoutInfoListener(any<Context>(), any(), any()) } just Runs

        FoldStateTracker(context)

        verify(exactly = 1) {
            anyConstructed<WindowInfoTrackerCallbackAdapter>().addWindowLayoutInfoListener(context, refEq(main), any())
        }
    }
}
