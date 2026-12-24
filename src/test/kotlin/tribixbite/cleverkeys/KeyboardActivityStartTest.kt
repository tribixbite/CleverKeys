package tribixbite.cleverkeys

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Before the first unlock Android reports every activity of the app as not found: the settings
 * and voice keys of the lock-screen keyboard do nothing then, and the keyboard survives it.
 */
class KeyboardActivityStartTest {

    private val context = mockk<Context>(relaxed = true)
    private val intent = mockk<Intent>()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>(), any()) } returns 0
    }

    @After
    fun tearDown() = unmockkStatic(Log::class)

    @Test
    fun aScreenThatIsNotAvailableIsReportedNotThrown() {
        every { context.startActivity(any()) } throws mockk<ActivityNotFoundException>(relaxed = true)
        assertThat(context.startActivityFromKeyboard(intent)).isFalse()
    }

    @Test
    fun anAvailableScreenIsStarted() {
        assertThat(context.startActivityFromKeyboard(intent)).isTrue()
        verify(exactly = 1) { context.startActivity(intent) }
    }
}
