package tribixbite.cleverkeys.ui.settings.io

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import android.net.Uri
import android.util.Log
import android.widget.Toast
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.Runs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import tribixbite.cleverkeys.BackupRestoreManager
import tribixbite.cleverkeys.BackupRestoreViewModel
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.ui.settings.loadCurrentSettings
import tribixbite.cleverkeys.ui.settings.saveSetting
import java.io.File

/**
 * A Settings activity for the mock tier, for the `ui/settings/io` handlers (2026-12-04 coverage
 * lane). The handlers are `SettingsActivity` extensions that run their work in an
 * [ImportTracker] and show the result through [BackupRestoreViewModel]; on the JVM the activity
 * cannot be constructed (android.jar stubs), so it is a relaxed mock with the members the
 * handlers read wired to real or recording collaborators:
 *
 * - [vm] is a REAL [BackupRestoreViewModel]: the result dialog, preview plan and passphrase
 *   prompt the user sees are read from it, not from mock verifications;
 * - strings resolve to `#<id>` / `#<id>[arg|arg]` ([str]), so a test asserts WHICH localized
 *   string was chosen and with which arguments, without Android resources;
 * - [manager] is a MockK [BackupRestoreManager] the test scripts per case;
 * - `loadCurrentSettings`, `saveSetting` and the protected-storage copy are stubbed (they need a
 *   live lifecycle or API 24 storage) and recorded, so a test can check WHETHER they happen.
 *
 * The real tracker ([SettingsImports]) runs the work on Dispatchers.IO; [finish] waits for it and
 * runs the follow-up on this activity, as the screen's collector does.
 */
internal class SettingsActivityHarness(val filesDir: File) {
    val vm = BackupRestoreViewModel()
    val manager: BackupRestoreManager = mockk(relaxed = true)
    val prefsEditor: SharedPreferences.Editor = mockk(relaxed = true)
    val prefs: SharedPreferences = mockk(relaxed = true)
    val resolver: ContentResolver = mockk(relaxed = true)
    val resources: Resources = mockk(relaxed = true)
    val appContext: Context = mockk(relaxed = true)
    val activity: SettingsActivity = mockk(relaxed = true)

    init {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        mockkStatic(Toast::class)
        val toast = mockk<Toast>(relaxed = true)
        every { Toast.makeText(any(), any<CharSequence>(), any()) } returns toast
        every { Toast.makeText(any(), any<Int>(), any()) } returns toast

        mockkStatic("tribixbite.cleverkeys.ui.settings.SettingsPersistenceKt")
        every { any<SettingsActivity>().loadCurrentSettings() } just Runs
        every { any<SettingsActivity>().saveSetting(any(), any()) } just Runs
        // @JvmStatic in an object compiles to a static method only: mockkStatic, not mockkObject.
        mockkStatic(DirectBootAwarePreferences::class)
        every { DirectBootAwarePreferences.copy_preferences_to_protected_storage(any(), any()) } just Runs

        every { prefs.edit() } returns prefsEditor
        every { prefsEditor.putString(any(), any()) } returns prefsEditor
        // No provider row: result dialogs name the file by the URI's last segment.
        every { resolver.query(any(), any(), any(), any(), any()) } returns null
        every { resources.getQuantityString(any(), any(), *anyVararg()) } answers {
            str(firstArg(), *formatArgs(args.drop(2)))
        }
        every { resources.getString(any()) } answers { str(firstArg()) }
        every { resources.getString(any(), *anyVararg()) } answers { str(firstArg(), *formatArgs(args.drop(1))) }

        every { appContext.contentResolver } returns resolver
        every { appContext.filesDir } returns filesDir
        every { appContext.getString(any()) } answers { str(firstArg()) }
        every { appContext.getString(any(), *anyVararg()) } answers { str(firstArg(), *formatArgs(args.drop(1))) }

        every { activity.applicationContext } returns appContext
        every { activity.filesDir } returns filesDir
        every { activity.backupRestoreViewModel } returns vm
        every { activity.backupRestoreManager } returns manager
        every { activity.prefs } returns prefs
        every { activity.resources } returns resources
        every { activity.getString(any()) } answers { str(firstArg()) }
        every { activity.getString(any(), *anyVararg()) } answers { str(firstArg(), *formatArgs(args.drop(1))) }
    }

    /** A `content://` document whose display name falls back to [name]. */
    fun document(name: String): Uri = mockk(relaxed = true) {
        every { scheme } returns "content"
        every { lastPathSegment } returns name
        every { this@mockk.toString() } returns "content://test/document/$name"
    }

    /** Wait for [tracker]'s running operation and run its follow-up on [activity]. */
    fun finish(tracker: ImportTracker<Unit, SettingsFollowUp> = SettingsImports.files) {
        runBlocking { withTimeout(10_000) { tracker.state.first { !it.inProgress } } }
        val followUp = checkNotNull(tracker.consumeEvent()) { "the operation left no follow-up" }
        followUp(activity)
    }

    companion object {
        /** The fake rendering of a localized string: its id, and its format arguments if any. */
        fun str(id: Int, vararg args: Any?): String =
            if (args.isEmpty()) "#$id" else "#$id[" + args.joinToString("|") + "]"

        /** MockK hands a vararg either as one array argument or spread; accept both. */
        private fun formatArgs(rest: List<Any?>): Array<Any?> =
            if (rest.size == 1 && rest[0] is Array<*>) (rest[0] as Array<*>).toList().toTypedArray()
            else rest.toTypedArray()

        /** Drop any follow-up an earlier test left in the process-wide trackers. */
        fun drainTrackers() {
            listOf(SettingsImports.files, SettingsImports.clipboardRules).forEach { t ->
                runBlocking { withTimeout(10_000) { t.state.first { !it.inProgress } } }
                while (t.consumeEvent() != null) Unit
            }
        }
    }
}
