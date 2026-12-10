package tribixbite.cleverkeys

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #156 instrumented test for the in-IME "Private copy" editing action (entry point A).
 *
 * The KeyEventHandler / Keyboard2View dispatch reads the current selection via
 * InputConnection.getSelectedText and delegates to [ClipboardHistoryService.privateCopy]. This test
 * exercises that store primitive against the REAL service (works in androidTest — no android.jar
 * stubs) and asserts the two invariants: (1) the selection is stored PRIVATELY; (2) the OS primary
 * clip is NEVER written by the private copy.
 *
 * The OS-clipboard invariant is verified RELIABLY (not vacuously): [clipboardHelper] adopts the shell
 * permission identity so the test can set a known baseline BEFORE the private copy and READ the
 * primary clip back afterward, asserting it still equals the baseline. This is a genuine security
 * assertion — it would FAIL if the private copy leaked the selection to the OS clipboard. (The prior
 * OnPrimaryClipChangedListener approach passed vacuously on API 29+, where a non-focused test's
 * listener never fires.)
 *
 * FLAGGED: androidTest — run via ew-cli (Pixel7 API 34, debug APK, --use-orchestrator).
 */
@RunWith(AndroidJUnit4::class)
class PrivateCopyEditingKeyTest {

    private lateinit var context: Context
    private lateinit var db: ClipboardDatabase
    private val clipboardHelper = PrivateCopyClipboardTestHelper()

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
        db = ClipboardDatabase.getInstance(context)
        db.writableDatabase.delete("clipboard_entries", null, null)
        // Shell identity → clipboard reads/writes work despite the non-focused test process.
        clipboardHelper.adopt()
    }

    @After
    fun tearDown() {
        db.writableDatabase.delete("clipboard_entries", null, null)
        clipboardHelper.drop()
    }

    @Test
    fun privateCopy_storesSelectionPrivately_andDoesNotTouchOsClipboard() {
        // Seed a known baseline on the OS clipboard. If the private copy leaks, this value changes.
        val baseline = "os-clipboard-baseline-${System.nanoTime()}"
        clipboardHelper.setPrimaryClip("baseline", baseline)
        assertEquals("baseline must be set before the private copy", baseline, clipboardHelper.readPrimaryClipText())

        // Simulates the dispatch after getSelectedText(0) returns "selected phrase".
        val stored = ClipboardHistoryService.privateCopy(context, "selected phrase", "com.target.editor")
        assertTrue(stored)

        val entry = db.getActiveClipboardEntries().firstOrNull { it.content == "selected phrase" }
        assertNotNull("selection stored", entry)
        assertTrue("stored privately", entry!!.isPrivate)
        assertEquals("com.target.editor", entry.sourcePackage)

        // SECURITY INVARIANT (non-vacuous): the OS primary clip still equals the baseline — the
        // private copy did NOT write "selected phrase" (or anything else) to the OS clipboard.
        clipboardHelper.waitForIdle()
        assertEquals(
            "private copy must not write the OS clipboard — it must still hold the baseline",
            baseline,
            clipboardHelper.readPrimaryClipText()
        )
    }

    @Test
    fun privateCopy_emptySelection_notStored() {
        // Mirrors the "No text selected" branch: null/empty selection stores nothing, returns false.
        assertFalse(ClipboardHistoryService.privateCopy(context, "", "com.x"))
        assertFalse(ClipboardHistoryService.privateCopy(context, null, "com.x"))
        assertEquals(0, db.getActiveClipboardEntries().size)
    }

    @Test
    fun privateCopy_worksWithHistoryMonitoringDisabled_andNotifiesListener() {
        val config = Config.globalConfig()
        val originalHistoryEnabled = config.clipboard_history_enabled
        val service = ClipboardHistoryService.get_service(context)!!
        var callbacks = 0
        service.setOnClipboardHistoryChange { callbacks++ }
        config.clipboard_history_enabled = false
        try {
            assertTrue(ClipboardHistoryService.privateCopy(context, "private-only note", "com.private.app"))
            val entry = db.getActiveClipboardEntries().firstOrNull { it.content == "private-only note" }
            assertNotNull("private copy must bypass the OS-monitoring gate", entry)
            assertTrue(entry!!.isPrivate)
            // Listener calls are delivered on the main thread (2026-10-25); this test runs off it.
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertEquals("successful private insert must refresh clipboard UI", 1, callbacks)
        } finally {
            service.setOnClipboardHistoryChange(null)
            config.clipboard_history_enabled = originalHistoryEnabled
        }
    }

    @Test
    fun privateCopy_runsTheSameUrlSanitizerAsNormalHistory() {
        // Since 9365dcc96 (2026-11-26) the sanitizer reads the STORED switches from the
        // device-protected app store (SanitizationConfig's default `storedSettings`) on every
        // call, never Config. Config.globalPrefs() is NOT that store in a test process
        // (TestConfigHelper builds Config on "cleverkeys_test_prefs"), so writing there left
        // the sanitizer reading the real store's switches (off: the URL stayed tracked, Note10+
        // 2026-11-28). Write the store the service reads; no broadcast or Config reload is needed.
        val prefs = DirectBootAwarePreferences.get_shared_preferences(context)
        val keys = listOf(
            "clipboard_sanitize_links_enabled",
            "clipboard_embed_enrich_enabled",
            "clipboard_custom_rules_enabled",
            // The write-back of a cleaned link to the OS clipboard: on, so the one branch that
            // can write the OS clipboard is armed and the baseline check below is not vacuous.
            "clipboard_sanitize_system_clipboard",
        )
        // Exact prior state (absent stays absent), restored with commit(): the orchestrator kills
        // the process as soon as the test ends, so an apply() restore can be lost and leak.
        val original: Map<String, Boolean?> =
            keys.associateWith { key -> if (prefs.contains(key)) prefs.getBoolean(key, false) else null }
        try {
            assertTrue(
                "sanitize switches stored",
                prefs.edit()
                    .putBoolean("clipboard_sanitize_links_enabled", true)
                    .putBoolean("clipboard_embed_enrich_enabled", false)
                    .putBoolean("clipboard_custom_rules_enabled", false)
                    .putBoolean("clipboard_sanitize_system_clipboard", true)
                    .commit()
            )
            val baseline = "os-clipboard-baseline-${System.nanoTime()}"
            clipboardHelper.setPrimaryClip("baseline", baseline)
            assertEquals("baseline set", baseline, clipboardHelper.readPrimaryClipText())

            val tracked = "https://example.com/x?utm_source=a&utm_medium=b&keep=yes"
            assertTrue(ClipboardHistoryService.privateCopy(context, tracked, "com.private.app"))
            val entry = db.getActiveClipboardEntries().singleOrNull { it.sourcePackage == "com.private.app" }
            assertNotNull("sanitized private entry stored", entry)
            assertEquals("https://example.com/x?keep=yes", entry!!.content)
            assertTrue(entry.isPrivate)
            // The sanitizer changed the link and the write-back is on, yet a private copy never
            // puts the cleaned (or the tracked) link on the OS clipboard.
            clipboardHelper.waitForIdle()
            assertEquals(
                "private copy must not write the OS clipboard, even with the cleaned-link write-back on",
                baseline,
                clipboardHelper.readPrimaryClipText(),
            )
        } finally {
            val restore = prefs.edit()
            for ((key, value) in original) {
                if (value == null) restore.remove(key) else restore.putBoolean(key, value)
            }
            assertTrue("sanitize switches restored", restore.commit())
        }
    }

    /**
     * Finding 8 regression: storeClip() reads clipboard limits from Config. On a genuine cold start
     * (exported-activity entry point where the IME never ran) the global Config is uninitialized, and
     * the private-copy chain (privateCopy → get_service → addPrivateClip → storeClip) NEVER inits it.
     * Before the fix, storeClip's unguarded Config.globalConfig() reads threw NPE mid-store.
     *
     * This forces Config.globalConfig() into its uninitialized state (nulls the private static via
     * reflection, restoring it after), then drives a private copy and asserts it stores WITHOUT
     * crashing — proving storeClip's null-safe fallbacks to the documented defaults are wired up.
     *
     * FLAGGED: androidTest — run via ew-cli. Mutates a process-global static under try/finally so the
     * original Config is always restored for other tests in the run.
     */
    @Test
    fun privateCopy_worksWhenGlobalConfigUninitialized_coldStartNoCrash() {
        val field = Config::class.java.getDeclaredField("_globalConfig").apply { isAccessible = true }
        val saved = field.get(null)
        try {
            // Simulate the cold-start "Config never initialized" state storeClip must tolerate.
            field.set(null, null)
            assertNull("precondition: global config is null", Config.globalConfigOrNull())

            val stored = ClipboardHistoryService.privateCopy(context, "cold start note", "com.cold.start")
            assertTrue("private copy must store even with Config uninitialized", stored)

            val entry = db.getActiveClipboardEntries().firstOrNull { it.content == "cold start note" }
            assertNotNull("selection stored despite null Config", entry)
            assertTrue("stored privately", entry!!.isPrivate)
        } finally {
            // Restore the original Config so subsequent tests in the run see an initialized instance.
            field.set(null, saved)
        }
    }
}
