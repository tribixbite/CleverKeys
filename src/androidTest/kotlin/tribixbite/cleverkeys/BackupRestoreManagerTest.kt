package tribixbite.cleverkeys

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Instrumented tests for BackupRestoreManager.
 * Covers config export/import round-trip, metadata, preference validation,
 * dictionary export/import, and clipboard export/import.
 */
@RunWith(AndroidJUnit4::class)
class BackupRestoreManagerTest {

    private lateinit var context: Context
    private lateinit var manager: BackupRestoreManager
    private lateinit var testPrefs: SharedPreferences
    private var savedPassphrase: CharArray? = null

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        manager = BackupRestoreManager(context)
        // A backup passphrase persisted by the encryption suites survives across the
        // orchestrator's per-test processes (shared app data), which would make exportConfig
        // emit CKENC bytes instead of the plain JSON these tests assert. Guarantee plaintext,
        // and give a phone's own password back afterwards (audit 2026-12-03 §3: it was destroyed).
        val store = tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore(context)
        savedPassphrase = store.getPassphrase()
        store.clear()
        testPrefs = context.getSharedPreferences("backup_test_prefs", Context.MODE_PRIVATE)
        @Suppress("ApplySharedPref")
        testPrefs.edit().clear().commit()
    }

    @After
    fun restorePassphrase() {
        val store = tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore(context)
        store.clear()
        savedPassphrase?.let {
            store.setPassphrase(it)
            it.fill(' ')
        }
    }

    /** The exported file's `preferences` object. */
    private fun exportedPreferences(file: File) =
        JsonParser.parseString(file.readText()).asJsonObject.getAsJsonObject("preferences")

    // =========================================================================
    // Config export
    // =========================================================================

    @Test
    fun exportConfigCreatesValidJson() {
        // Populate test prefs
        // Keys the app reads (audit 2026-12-03 §2: `haptic_enabled` and the deprecated
        // `keyboard_height_percent` are read by nothing).
        testPrefs.edit()
            .putBoolean("vibration_enabled", true)
            .putInt("vibrate_duration", 25)
            .putInt("keyboard_height", 35)
            .putString("pref_primary_language", "en")
            .commit()

        val tempFile = File(context.cacheDir, "test_export.json")
        val uri = Uri.fromFile(tempFile)

        try {
            val count = manager.exportConfig(uri, testPrefs)
            assertTrue("File should exist", tempFile.exists())

            val json = tempFile.readText()
            val root = JsonParser.parseString(json).asJsonObject
            assertTrue("Should have metadata", root.has("metadata"))
            assertTrue("Should have preferences", root.has("preferences"))
            // The seeded values are in the file, and the count is what was written (defaults are
            // always written, so "count > 0" held for any export).
            val preferences = root.getAsJsonObject("preferences")
            assertEquals(25, preferences.get("vibrate_duration").asInt)
            assertEquals(35, preferences.get("keyboard_height").asInt)
            assertEquals("en", preferences.get("pref_primary_language").asString)
            assertEquals("the count is the number of exported preferences", preferences.size(), count)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun exportConfigIncludesMetadata() {
        testPrefs.edit().putString("test_key", "test_value").commit()

        val tempFile = File(context.cacheDir, "test_metadata.json")
        val uri = Uri.fromFile(tempFile)

        try {
            manager.exportConfig(uri, testPrefs)
            val json = tempFile.readText()
            val metadata = JsonParser.parseString(json).asJsonObject
                .getAsJsonObject("metadata")

            assertTrue("Should have app_version", metadata.has("app_version"))
            assertTrue("Should have export_date", metadata.has("export_date"))
            assertTrue("Should have screen_width", metadata.has("screen_width"))
            assertTrue("Should have screen_height", metadata.has("screen_height"))
            assertTrue("Should have android_version", metadata.has("android_version"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun exportConfigPreservesPreferenceTypes() {
        testPrefs.edit()
            .putBoolean("bool_pref", true)
            .putInt("int_pref", 42)
            .putFloat("float_pref", 3.14f)
            .putString("string_pref", "hello")
            .commit()

        val tempFile = File(context.cacheDir, "test_types.json")
        val uri = Uri.fromFile(tempFile)

        try {
            manager.exportConfig(uri, testPrefs)
            val json = tempFile.readText()
            val prefs = JsonParser.parseString(json).asJsonObject
                .getAsJsonObject("preferences")

            assertTrue("bool_pref should be true", prefs.get("bool_pref").asBoolean)
            assertEquals(42, prefs.get("int_pref").asInt)
            assertEquals(3.14f, prefs.get("float_pref").asFloat, 0.01f)
            assertEquals("hello", prefs.get("string_pref").asString)
        } finally {
            tempFile.delete()
        }
    }

    // =========================================================================
    // Config import
    // =========================================================================

    @Test
    fun importConfigRestoresPreferences() {
        // Export first
        testPrefs.edit()
            .putBoolean("vibration_enabled", true)
            .putInt("vibrate_duration", 30)
            .putString("pref_primary_language", "fr")
            .commit()

        val tempFile = File(context.cacheDir, "test_roundtrip.json")
        val uri = Uri.fromFile(tempFile)

        try {
            manager.exportConfig(uri, testPrefs)

            // Clear prefs
            @Suppress("ApplySharedPref")
            testPrefs.edit().clear().commit()
            assertNull(testPrefs.getString("pref_primary_language", null))

            // Import
            val result = manager.importConfig(uri, testPrefs)
            assertTrue("Should import some keys", result.importedCount > 0)

            // Verify restored
            assertEquals("fr", testPrefs.getString("pref_primary_language", null))
            assertEquals(30, testPrefs.getInt("vibrate_duration", -1))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun importConfigReturnsImportResult() {
        testPrefs.edit()
            .putString("key1", "value1")
            .putString("key2", "value2")
            .commit()

        val tempFile = File(context.cacheDir, "test_result.json")
        val uri = Uri.fromFile(tempFile)

        try {
            manager.exportConfig(uri, testPrefs)
            testPrefs.edit().clear().commit()

            val result = manager.importConfig(uri, testPrefs)
            assertTrue("importedCount should be > 0", result.importedCount > 0)
            assertTrue("importedKeys should not be empty", result.importedKeys.isNotEmpty())
            assertTrue("sourceVersion should be set", result.sourceVersion.isNotEmpty())
        } finally {
            tempFile.delete()
        }
    }

    // =========================================================================
    // Dictionary export/import
    // =========================================================================

    @Test
    fun exportDictionariesDoesNotCrash() {
        val tempFile = File(context.cacheDir, "test_dict.json")
        val uri = Uri.fromFile(tempFile)

        try {
            manager.exportDictionaries(uri)
            assertTrue("Dict export file should exist", tempFile.exists())
            val root = JsonParser.parseString(tempFile.readText()).asJsonObject
            assertTrue("the file carries the per-language custom words", root.has("custom_words_by_language"))
            assertEquals("dictionaries", root.getAsJsonObject("metadata").get("type").asString)
        } finally {
            tempFile.delete()
        }
    }

    /**
     * Custom words go out and come back. The store is a JSON object word → frequency; the old
     * fixture wrote a JSON ARRAY with `apply()` and removed it with `apply()`, and when the
     * orchestrator's process kill lost the removal the array was left on the device, where the
     * store refuses to overwrite what it cannot read: the next dictionary tests failed with
     * "The stored custom words (custom_words_en) are unreadable" (audit 2026-12-03 §3). The
     * device's own list is put back with `commit()`.
     */
    @Test
    fun dictionaryRoundTrip() {
        val mainPrefs = DirectBootAwarePreferences.get_shared_preferences(context)
        val key = LanguagePreferenceKeys.customWordsKey("en")
        val original = mainPrefs.getString(key, null)
        @Suppress("ApplySharedPref")
        assertTrue(mainPrefs.edit().putString(key, """{"testword1":5,"testword2":7}""").commit())

        val tempFile = File(context.cacheDir, "test_dict_rt.json")
        val uri = Uri.fromFile(tempFile)

        try {
            val summary = manager.exportDictionaries(uri)
            assertTrue("File should have content", tempFile.length() > 0)
            assertTrue("both words exported (${summary.customWordsCount})", summary.customWordsCount >= 2)

            // Gone from the device, then imported back from the file.
            @Suppress("ApplySharedPref")
            assertTrue(mainPrefs.edit().remove(key).commit())
            val result = manager.importDictionaries(uri)
            assertEquals("both words imported", 2, result.userWordsImported)
            val stored = JsonParser.parseString(mainPrefs.getString(key, null) ?: "{}").asJsonObject
            assertEquals(5, stored.get("testword1")?.asInt)
            assertEquals(7, stored.get("testword2")?.asInt)
        } finally {
            tempFile.delete()
            val edit = mainPrefs.edit()
            if (original == null) edit.remove(key) else edit.putString(key, original)
            @Suppress("ApplySharedPref")
            edit.commit()
        }
    }

    // =========================================================================
    // Clipboard export/import
    // =========================================================================

    @Test
    fun exportClipboardDoesNotCrash() {
        val tempFile = File(context.cacheDir, "test_clip.json")
        val uri = Uri.fromFile(tempFile)

        try {
            val result = manager.exportClipboardHistory(uri)
            // The count is the file's rows, whatever the device's history holds (seeding a row
            // here would touch a phone's real clipboard history).
            val json = org.json.JSONObject(tempFile.readText())
            for (section in listOf("active", "pinned", "todo")) {
                assertEquals("$section count matches its rows",
                    json.getJSONArray("${section}_entries").length(), json.getInt("total_$section"))
            }
            assertEquals("exportedCount is every row in the file",
                json.getInt("total_active") + json.getInt("total_pinned") + json.getInt("total_todo"), result.exportedCount)
        } finally {
            tempFile.delete()
        }
    }

    // =========================================================================
    // Edge cases
    // =========================================================================

    @Test
    fun exportEmptyPreferences() {
        // Ensure prefs are empty
        @Suppress("ApplySharedPref")
        testPrefs.edit().clear().commit()

        val tempFile = File(context.cacheDir, "test_empty.json")
        val uri = Uri.fromFile(tempFile)

        try {
            val count = manager.exportConfig(uri, testPrefs)
            // Defaults are still written even when prefs is empty, and counted.
            val preferences = exportedPreferences(tempFile)
            assertTrue("defaults are exported for empty prefs", preferences.size() > 0)
            assertEquals("the count is what was written", preferences.size(), count)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun importScreenSizeMismatchDetection() {
        testPrefs.edit().putString("test", "value").commit()

        val tempFile = File(context.cacheDir, "test_screen.json")
        val uri = Uri.fromFile(tempFile)

        try {
            manager.exportConfig(uri, testPrefs)
            testPrefs.edit().clear().commit()
            val result = manager.importConfig(uri, testPrefs)
            // Importing on same device: no mismatch
            assertFalse("Same device should not have screen mismatch",
                result.hasScreenSizeMismatch())
        } finally {
            tempFile.delete()
        }
    }
}
