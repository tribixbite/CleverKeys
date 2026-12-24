package tribixbite.cleverkeys.stt

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [MicPermissionActivity] recreated with its "blocked" dialog open (audit 2026-12-24): the new
 * instance shows the dialog again and dismissing it ends the activity, so the transparent activity
 * never covers the screen with nothing on it.
 *
 * Runs only without the microphone permission (a fresh install): with it the activity finishes at
 * once. The system's own prompt is up behind the test and is left with Back, which is not a denial.
 */
@RunWith(AndroidJUnit4::class)
class MicPermissionActivityRotationInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun dialogOf(activity: MicPermissionActivity): AlertDialog? {
        var dialog: AlertDialog? = null
        onMain {
            dialog = MicPermissionActivity::class.java.getDeclaredField("blockedDialog")
                .apply { isAccessible = true }.get(activity) as AlertDialog?
        }
        return dialog
    }

    @Test
    fun theBlockedDialogSurvivesARecreationAndItsDismissalEndsTheActivity() {
        assumeFalse("the microphone permission is granted", VoicePacks.hasMicPermission(context))
        val monitor = instrumentation.addMonitor(MicPermissionActivity::class.java.name, null, false)
        try {
            context.startActivity(
                Intent(context, MicPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            val first = instrumentation.waitForMonitorWithTimeout(monitor, 10_000L) as MicPermissionActivity?
            assertNotNull("the activity started", first)
            onMain {
                MicPermissionActivity::class.java.getDeclaredMethod("explainBlocked").apply { isAccessible = true }.invoke(first)
            }
            assertTrue("the dialog shows", dialogOf(first!!)?.isShowing == true)

            instrumentation.addMonitor(monitor) // the wait above removed it
            onMain { first.recreate() }
            val second = instrumentation.waitForMonitorWithTimeout(monitor, 10_000L) as MicPermissionActivity?
            assertNotNull("the activity was recreated", second)
            instrumentation.waitForIdleSync()
            assertNull("the old instance let go of its dialog", dialogOf(first))
            val dialog = dialogOf(second!!)
            assertTrue("the dialog shows again", dialog?.isShowing == true)
            assertFalse("the new instance stays for it", second.isFinishing)

            onMain { dialog!!.dismiss() }
            instrumentation.waitForIdleSync()
            assertTrue("closing the dialog ends the activity", second.isFinishing)
        } finally {
            instrumentation.removeMonitor(monitor)
            UiDevice.getInstance(instrumentation).pressBack()
        }
    }

    @Test
    fun aSecondStartReusesTheOpenActivity() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, MicPermissionActivity::class.java), 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, info.launchMode)
    }
}
