package tribixbite.cleverkeys.stt

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import android.content.DialogInterface
import android.os.Bundle
import android.view.ContextThemeWrapper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.testsupport.FrameworkStubBodies

/**
 * [MicPermissionActivity] is transparent and covers the screen: whenever it is up without its
 * prompt or its "Microphone access is blocked" dialog, it swallows every touch unseen. A rotation
 * with the dialog open did that (audit 2026-12-24): the dialog went with the old instance and the
 * new one neither showed it again nor finished.
 *
 * Mock tier: the activity's own code runs, the framework's methods are recorded
 * ([FrameworkStubBodies]). The real recreation is `MicPermissionActivityRotationInstrumentedTest`.
 */
class MicPermissionActivityRecreationTest {

    private val saved = HashMap<String, Boolean>()
    private val bundle = mockk<Bundle> {
        every { putBoolean(any(), any()) } answers { saved[firstArg()] = secondArg() }
        every { getBoolean(any(), any()) } answers { saved[firstArg()] ?: secondArg() }
    }
    private val dialogs = mutableListOf<AlertDialog>()
    private val dismissListeners = mutableListOf<DialogInterface.OnDismissListener?>()

    @Before
    fun setUp() {
        FrameworkStubBodies.clear()
        FrameworkStubBodies.install(
            listOf(
                Context::class.java, ContextWrapper::class.java, ContextThemeWrapper::class.java,
                Activity::class.java, AlertDialog.Builder::class.java,
            )
        )
        for (name in listOf("setTitle", "setMessage", "setPositiveButton", "setNegativeButton")) {
            FrameworkStubBodies.answer(name) { self, _ -> self.takeIf { it is AlertDialog.Builder } }
        }
        FrameworkStubBodies.answer("setOnDismissListener") { self, args ->
            dismissListeners += args[0] as DialogInterface.OnDismissListener?
            self
        }
        FrameworkStubBodies.answer("show") { _, _ ->
            mockk<AlertDialog>(relaxed = true) { every { isShowing } returns true }.also { dialogs += it }
        }
    }

    @After
    fun tearDown() = unmockkAll()

    /** A protected lifecycle method or a private one, wherever the class chain declares it. */
    private fun Activity.call(name: String, vararg args: Pair<Class<*>, Any?>) {
        val types = args.map { it.first }.toTypedArray()
        val method = generateSequence<Class<*>>(javaClass) { it.superclass }
            .mapNotNull { c -> runCatching { c.getDeclaredMethod(name, *types) }.getOrNull() }.first()
        method.isAccessible = true
        method.invoke(this, *args.map { it.second }.toTypedArray())
    }

    private fun finishes(activity: Activity) = FrameworkStubBodies.callsOf("finish").count { it.self === activity }

    @Test
    fun aRotationWithTheBlockedDialogOpenShowsItAgain() {
        val first = MicPermissionActivity()
        first.call("explainBlocked")
        assertThat(dialogs).hasSize(1)

        first.call("onSaveInstanceState", Bundle::class.java to bundle)
        first.call("onDestroy")
        verify(exactly = 1) { dialogs[0].dismiss() } // else its window leaks
        assertWithMessage("the old instance finished: the new one would be finished with it").that(finishes(first)).isEqualTo(0)

        val second = MicPermissionActivity()
        second.call("onCreate", Bundle::class.java to bundle)
        assertWithMessage("dialogs shown after the recreation").that(dialogs).hasSize(2)

        dismissListeners.last()!!.onDismiss(dialogs[1])
        assertWithMessage("closing the dialog ends the activity").that(finishes(second)).isEqualTo(1)
    }

    /** A rotation while Android's own prompt is up shows nothing extra; the answer still arrives. */
    @Test
    fun aRotationDuringTheSystemPromptShowsNoDialog() {
        val first = MicPermissionActivity()
        first.call("onSaveInstanceState", Bundle::class.java to bundle)
        first.call("onDestroy")
        val second = MicPermissionActivity()
        second.call("onCreate", Bundle::class.java to bundle)
        assertThat(dialogs).isEmpty()
        assertThat(finishes(second)).isEqualTo(0)
    }

    companion object {
        @JvmStatic
        @AfterClass
        fun uninstall() = FrameworkStubBodies.uninstall()
    }
}
