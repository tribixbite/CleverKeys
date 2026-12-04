package tribixbite.cleverkeys

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Instrumented tests for DirectBootAwarePreferences and DirectBootManager.
 *
 * Covers paths that cannot be tested on pure JVM:
 * - PreferenceManager.getDefaultSharedPreferences() (AAR dependency)
 * - checkNeedMigration() with real PreferenceManager
 * - DirectBootManager.registerUnlockCallback() on an unlocked device (the immediate branch;
 *   the receiver branch needs a locked user and is not reached here)
 * - Device-protected storage access on real Android
 *
 * minSdk is 24, so the pre-N fallback in get_shared_preferences cannot run and is not tested.
 */
@RunWith(AndroidJUnit4::class)
class DirectBootInstrumentedTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
    }

    // =========================================================================
    // DirectBootAwarePreferences — PreferenceManager dependent paths
    // =========================================================================

    @Test
    fun getSharedPreferencesIsConsistentAcrossCalls() {
        val prefs1 = DirectBootAwarePreferences.get_shared_preferences(context)
        val prefs2 = DirectBootAwarePreferences.get_shared_preferences(context)
        // Both should reference the same underlying prefs (values should be consistent)
        prefs1.edit().putString("test_consistency", "value1").apply()
        assertEquals("value1", prefs2.getString("test_consistency", null))
        // Cleanup
        prefs1.edit().remove("test_consistency").apply()
    }

    @Test
    fun getSharedPreferencesUsesDeviceProtectedStorageOnApi24Plus() {
        val prefs = DirectBootAwarePreferences.get_shared_preferences(context)
        // Write a test value
        prefs.edit().putString("direct_boot_test", "DE_storage").apply()

        // Verify it's in device-protected storage
        val deName = "${context.packageName}_preferences"
        val deContext = context.createDeviceProtectedStorageContext()
        val dePrefs = deContext.getSharedPreferences(deName, Context.MODE_PRIVATE)
        assertEquals("DE_storage", dePrefs.getString("direct_boot_test", null))

        // Cleanup
        prefs.edit().remove("direct_boot_test").apply()
    }

    @Test
    fun copyPreferencesToProtectedStorageCopiesAllTypes() {
        // Create source prefs with various types
        val src = context.getSharedPreferences("copy_test_src", Context.MODE_PRIVATE)
        src.edit()
            .putBoolean("bool_key", true)
            .putFloat("float_key", 3.14f)
            .putInt("int_key", 42)
            .putLong("long_key", 123456789L)
            .putString("string_key", "hello")
            .putStringSet("set_key", setOf("a", "b", "c"))
            .apply()

        // Copy to protected storage
        DirectBootAwarePreferences.copy_preferences_to_protected_storage(context, src)

        // Verify in protected storage
        val deName = "${context.packageName}_preferences"
        val deContext = context.createDeviceProtectedStorageContext()
        val dst = deContext.getSharedPreferences(deName, Context.MODE_PRIVATE)

        assertTrue(dst.getBoolean("bool_key", false))
        assertEquals(3.14f, dst.getFloat("float_key", 0f), 0.01f)
        assertEquals(42, dst.getInt("int_key", 0))
        assertEquals(123456789L, dst.getLong("long_key", 0L))
        assertEquals("hello", dst.getString("string_key", null))
        assertEquals(setOf("a", "b", "c"), dst.getStringSet("set_key", null))

        // Cleanup
        src.edit().clear().apply()
        dst.edit()
            .remove("bool_key").remove("float_key").remove("int_key")
            .remove("long_key").remove("string_key").remove("set_key")
            .apply()
    }

    /**
     * Resolves through its own [ContextWrapper] (2026-11-23, Galaxy Note10+ / Android 12, the
     * class run in one `am instrument` process): `get_shared_preferences` keeps one resolution
     * keyed by the Context's IDENTITY and runs the migration once per entry, and
     * getSharedPreferencesUsesDeviceProtectedStorageOnApi24Plus had already filled it with the
     * same targetContext, so the flag set below was never migrated ("need_migration should be
     * false"). A new wrapper reaches the same storage and is resolved afresh. Under the
     * orchestrator (a fresh process per test) the cache was always empty.
     *
     * The cleanup commits: an apply() still queued when the process is force-stopped right
     * after the run never reaches disk.
     */
    @Test
    fun checkNeedMigrationRunsOnFirstUse() {
        val lookupContext = ContextWrapper(context)

        // Clear the migration flag to simulate first boot
        val deName = "${context.packageName}_preferences"
        val deContext = context.createDeviceProtectedStorageContext()
        val dePrefs = deContext.getSharedPreferences(deName, Context.MODE_PRIVATE)
        dePrefs.edit().putBoolean("need_migration", true).apply()

        // Write a value to default prefs (source for migration)
        val defaultPrefs = PreferenceManager.getDefaultSharedPreferences(context)
        defaultPrefs.edit().putString("migration_test_key", "migrated_value").apply()

        // Calling get_shared_preferences should trigger migration
        val prefs = DirectBootAwarePreferences.get_shared_preferences(lookupContext)

        // Verify migration flag was cleared
        assertFalse("need_migration should be false after migration",
            prefs.getBoolean("need_migration", true))
        // ...and the credential-storage value was copied into device-protected storage.
        assertEquals("migrated_value", prefs.getString("migration_test_key", null))
        assertEquals("migrated_value", dePrefs.getString("migration_test_key", null))

        // Cleanup (synchronous, see the KDoc)
        defaultPrefs.edit().remove("migration_test_key").remove("need_migration").commit()
        dePrefs.edit().remove("migration_test_key").remove("need_migration").commit()
    }

    // =========================================================================
    // DirectBootManager — BroadcastReceiver dependent paths
    // =========================================================================

    @Test
    fun directBootManagerSingletonWorks() {
        val instance1 = DirectBootManager.getInstance(context)
        val instance2 = DirectBootManager.getInstance(context)
        assertSame("getInstance should return same instance", instance1, instance2)
    }

    @Test
    fun directBootManagerIsUserUnlockedOnRunningDevice() {
        // On a running, unlocked emulator, isUserUnlocked should be true
        val manager = DirectBootManager.getInstance(context)
        assertTrue("User should be unlocked on running emulator", manager.isUserUnlocked)
    }

    @Test
    fun registerUnlockCallbackInvokesImmediatelyWhenUnlocked() {
        val manager = DirectBootManager.getInstance(context)
        // Device is unlocked on emulator — callback should fire immediately
        var callbackFired = false
        manager.registerUnlockCallback { callbackFired = true }
        assertTrue("Callback should fire immediately on unlocked device", callbackFired)
    }

    @Test
    fun registerMultipleUnlockCallbacksAllInvokedWhenUnlocked() {
        val manager = DirectBootManager.getInstance(context)
        var count = 0
        manager.registerUnlockCallback { count++ }
        manager.registerUnlockCallback { count++ }
        manager.registerUnlockCallback { count++ }
        assertEquals("All 3 callbacks should fire", 3, count)
    }

    @Test
    fun cleanupIsSafe() {
        val manager = DirectBootManager.getInstance(context)
        // Should not throw even with no receiver registered
        manager.cleanup()
        // Should still work after cleanup
        assertTrue(manager.isUserUnlocked)
    }

    @Test
    fun getDeviceProtectedPreferencesReturnsValidPrefs() {
        val manager = DirectBootManager.getInstance(context)
        val prefs = manager.getDeviceProtectedPreferences("test_de_prefs")

        // Written synchronously, the file must land in DEVICE-PROTECTED storage, not the
        // credential-encrypted data dir a plain getSharedPreferences would use.
        assertTrue(prefs.edit().putString("de_test", "value").commit())
        val deFile = File(context.createDeviceProtectedStorageContext().dataDir, "shared_prefs/test_de_prefs.xml")
        val ceFile = File(context.dataDir, "shared_prefs/test_de_prefs.xml")
        assertTrue("expected $deFile", deFile.exists())
        assertFalse("must not be in credential storage: $ceFile", ceFile.exists())
        assertEquals("value", prefs.getString("de_test", null))

        // Cleanup
        prefs.edit().remove("de_test").commit()
    }
}
