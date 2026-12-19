package tribixbite.cleverkeys.clipboard

import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.provider.Settings
import android.util.Log
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.ClipboardHistoryService
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.IMEStatusHelper
import tribixbite.cleverkeys.TypedFakePreferences
import tribixbite.cleverkeys.MockSharedPreferences
import java.lang.reflect.Field

/**
 * Keyboard-shown clipboard catch-up (Saga report, 2026-10-07: one of four copies made with
 * Chrome's selection-toolbar "Copy" never reached history; the keyboard's own Ctrl+C always did).
 *
 * The platform delivers `onPrimaryClipChanged` to the default IME even while its keyboard is
 * hidden, so a hidden keyboard alone does not lose a copy; a copy made while NO listener is
 * registered (IME process reaped or restarting, another keyboard selected, or registration that
 * bailed at onCreate and was never retried) did — the only other read was at registration. The
 * contract pinned here, for [ClipboardHistoryService.onKeyboardShown]:
 *
 *  1. a clip the service has not observed is recorded when the keyboard is shown;
 *  2. a clip the listener already observed is NOT recorded again (so an entry the user deleted
 *     while it is still on the system clipboard is never resurrected);
 *  3. copying the same text again (a new set event) IS a new observation;
 *  4. clipboard history off: nothing is read or recorded;
 *  5. a skipped clip (IS_SENSITIVE) stays skipped — it is marked observed before filtering;
 *  6. an unregistered listener is (re)registered on show, which performs the read itself.
 *
 * Harness: the real service is allocated without its constructor (its anonymous
 * BroadcastReceiver field cannot be built under android.jar stubs — see PrivateCopyServiceTest),
 * the ClipboardManager is a mock, and the shared store entry [ClipboardHistoryService.addClip]
 * is stubbed on a spy so the test observes exactly what the capture path decided to store.
 */
class ClipboardCatchUpTest {

    private lateinit var cm: ClipboardManager
    private lateinit var context: Context
    private lateinit var config: Config
    /** The settings store the capture switches are read from. */
    private lateinit var settings: TypedFakePreferences
    private lateinit var service: ClipboardHistoryService
    /** The persisted last-seen store, shared by every service instance a test builds. */
    private lateinit var prefs: MockSharedPreferences

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        setSdkInt(34)
        // GH #211 signals 2 and 3 of IMEStatusHelper.isDefaultIME off unless a test turns them on.
        IMEStatusHelper.platformSdk = { 33 }
        IMEStatusHelper.serviceAlive = { false }

        cm = mockk(relaxed = true)
        context = mockk(relaxed = true)
        every { context.packageName } returns "tribixbite.cleverkeys"
        prefs = MockSharedPreferences()
        every { context.getSharedPreferences(ClipboardHistoryService.LAST_SEEN_PREFS, any()) } returns prefs
        config = mockk(relaxed = true)
        setGlobalConfig(config)
        // The capture switches are read from the STORED settings (ClipboardCaptureSettings,
        // Fable audit 2026-11-26), never from Config.
        settings = TypedFakePreferences(mapOf(
            "clipboard_history_enabled" to true,
            "clipboard_exclude_password_managers" to false,
            "clipboard_respect_sensitive_flag" to true,
        ))
        mockkStatic(DirectBootAwarePreferences::class)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns settings

        service = newService(registered = true)
    }

    /** A fresh service instance (a process restart: nothing in memory, same prefs file). */
    private fun newService(registered: Boolean): ClipboardHistoryService {
        val raw = allocate(ClipboardHistoryService::class.java)
        setField(raw, "_cm", cm)
        setField(raw, "_context", context)
        setBooleanField(raw, "_isListenerRegistered", registered)
        val spy = spyk(raw)
        every { spy.addClip(any()) } just Runs
        return spy
    }

    /** Put [clip] on the mocked system clipboard (content AND description, like the platform). */
    private fun setClip(clip: ClipData?) {
        every { cm.primaryClip } returns clip
        every { cm.primaryClipDescription } returns clip?.description
    }

    private fun asDefaultIme() {
        mockkStatic(Settings.Secure::class)
        every { Settings.Secure.getString(any(), Settings.Secure.DEFAULT_INPUT_METHOD) } returns
            "tribixbite.cleverkeys/.CleverKeysService"
    }

    @After
    fun tearDown() {
        setGlobalConfig(null)
        setSdkInt(0)
        tribixbite.cleverkeys.ClipboardHistoryService.resetPlatformSdk()
        IMEStatusHelper.resetSeams()
        unmockkAll()
    }

    private fun clip(text: String, setAt: Long, sensitive: Boolean = false): ClipData {
        val item = mockk<ClipData.Item>(relaxed = true) {
            every { this@mockk.text } returns text
            every { uri } returns null
        }
        val extras = mockk<PersistableBundle>(relaxed = true) {
            every { getBoolean("android.content.extra.IS_SENSITIVE", false) } returns sensitive
        }
        val description = mockk<ClipDescription>(relaxed = true) {
            every { timestamp } returns setAt
            every { this@mockk.extras } returns extras
        }
        return mockk(relaxed = true) {
            every { itemCount } returns 1
            every { getItemAt(0) } returns item
            every { this@mockk.description } returns description
        }
    }

    private fun listenerFires() = service.SystemListener().onPrimaryClipChanged()

    @Test
    fun copyTheListenerMissed_isRecordedWhenTheKeyboardShows() {
        every { cm.primaryClip } returns clip("from chrome toolbar", 1_000)
        service.onKeyboardShown()
        verify(exactly = 1) { service.addClip("from chrome toolbar") }
    }

    @Test
    fun clipAlreadyObservedByTheListener_isNotRecordedAgain() {
        every { cm.primaryClip } returns clip("seen", 1_000)
        listenerFires()
        service.onKeyboardShown()
        service.onKeyboardShown()
        verify(exactly = 1) { service.addClip("seen") }
    }

    @Test
    fun sameTextCopiedAgain_isANewObservation() {
        every { cm.primaryClip } returns clip("again", 1_000)
        listenerFires()
        every { cm.primaryClip } returns clip("again", 2_000)
        service.onKeyboardShown()
        verify(exactly = 2) { service.addClip("again") }
    }

    @Test
    fun historyDisabled_readsAndRecordsNothing() {
        settings.values["clipboard_history_enabled"] = false
        every { cm.primaryClip } returns clip("off", 1_000)
        service.onKeyboardShown()
        verify(exactly = 0) { cm.primaryClip }
        verify(exactly = 0) { service.addClip(any()) }
    }

    /**
     * Audit 2026-12-02 (regression from aae329923): with History off the listener used to mark
     * every set event observed (and fetch its whole content over Binder) before `addClip`
     * dropped it, so turning History back on ([ClipboardHistoryService.set_history_enabled] →
     * `addCurrentClip`, the listener's own capture) was refused by the set-time pre-check and the
     * current clip was never recorded. Off means not read and not marked.
     */
    @Test
    fun historyOff_listenerNeitherReadsNorMarks_soReEnableRecordsTheCurrentClip() {
        settings.values["clipboard_history_enabled"] = false
        setClip(clip("copied while off", 1_000))
        listenerFires()
        verify(exactly = 0) { cm.primaryClip }
        verify(exactly = 0) { cm.primaryClipDescription }
        settings.values["clipboard_history_enabled"] = true
        listenerFires()  // set_history_enabled(true) runs this same capture (addCurrentClip)
        verify(exactly = 1) { service.addClip("copied while off") }
    }

    @Test
    fun sensitiveClip_isSkippedAndStaysSkipped() {
        every { cm.primaryClip } returns clip("hunter2", 1_000, sensitive = true)
        listenerFires()
        service.onKeyboardShown()
        verify(exactly = 0) { service.addClip(any()) }
    }

    /**
     * A copy made in a password manager is skipped WITHOUT reading its content; it must still be
     * marked observed (from the description's set time) so that showing the keyboard later in an
     * ordinary app does not record the secret through the catch-up.
     */
    @Test
    fun passwordManagerCopy_isNotRecordedByALaterCatchUp() {
        settings.values["clipboard_exclude_password_managers"] = true
        val usage = mockk<UsageStatsManager>()
        every { context.getSystemService(Context.USAGE_STATS_SERVICE) } returns usage
        fun foreground(pkg: String) {
            val row = mockk<UsageStats>()
            every { row.packageName } returns pkg
            every { row.lastTimeUsed } returns System.currentTimeMillis()
            every { usage.queryUsageStats(any(), any(), any()) } returns listOf(row)
        }
        val secret = clip("correct-horse", 5_000)
        every { cm.primaryClip } returns secret
        every { cm.primaryClipDescription } returns secret.description

        foreground("com.x8bit.bitwarden")
        listenerFires()
        verify(exactly = 0) { cm.primaryClip }

        foreground("com.android.chrome")
        service.onKeyboardShown()
        verify(exactly = 0) { service.addClip(any()) }
    }

    @Test
    fun emptyClipboard_recordsNothing() {
        every { cm.primaryClip } returns null
        service.onKeyboardShown()
        verify(exactly = 0) { service.addClip(any()) }
    }

    @Test
    fun unregisteredListener_isRegisteredOnShowAndReadsTheCurrentClip() {
        setBooleanField(service, "_isListenerRegistered", false)
        mockkStatic(Settings.Secure::class)
        every { Settings.Secure.getString(any(), Settings.Secure.DEFAULT_INPUT_METHOD) } returns
            "tribixbite.cleverkeys/.CleverKeysService"
        every { cm.primaryClip } returns clip("copied while unregistered", 1_000)
        service.onKeyboardShown()
        verify(exactly = 1) { cm.addPrimaryClipChangedListener(any()) }
        verify(exactly = 1) { service.addClip("copied while unregistered") }
    }

    // ------------------------------------------------------------------ GH #211 (HyperOS 3)

    /** The masked read GH #211 reported: the app sees the platform keyboard, not ours. */
    private fun maskedSettingReadsLatinIme() {
        mockkStatic(Settings.Secure::class)
        every { Settings.Secure.getString(any(), Settings.Secure.DEFAULT_INPUT_METHOD) } returns
            "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"
    }

    /** API 34+: the input-method manager reports [id] as the selected keyboard. */
    private fun inputMethodManagerSelects(id: String) {
        IMEStatusHelper.platformSdk = { 34 }
        val info = mockk<InputMethodInfo> { every { this@mockk.id } returns id }
        val imm = mockk<InputMethodManager> { every { currentInputMethodInfo } returns info }
        every { context.getSystemService(Context.INPUT_METHOD_SERVICE) } returns imm
    }

    /**
     * GH #211: on HyperOS 3 the setting read returned LatinIME while CleverKeys was selected, so
     * the listener never registered and History stayed empty. The keyboard service showing its
     * keyboard is itself the selection: the listener registers and the current clip is recorded.
     */
    @Test
    fun maskedSetting_runningKeyboardService_registersAndRecords() {
        setBooleanField(service, "_isListenerRegistered", false)
        maskedSettingReadsLatinIme()
        IMEStatusHelper.serviceAlive = { true }
        every { cm.primaryClip } returns clip("copied on hyperos", 1_000)
        service.onKeyboardShown()
        verify(exactly = 1) { cm.addPrimaryClipChangedListener(any()) }
        verify(exactly = 1) { service.addClip("copied on hyperos") }
    }

    /** GH #211: on API 34+ the input-method manager's own answer overrides the masked setting. */
    @Test
    fun maskedSetting_inputMethodManagerNamesUs_registersAndRecords() {
        setBooleanField(service, "_isListenerRegistered", false)
        maskedSettingReadsLatinIme()
        inputMethodManagerSelects("tribixbite.cleverkeys/.CleverKeysService")
        every { cm.primaryClip } returns clip("copied on hyperos", 1_000)
        service.onKeyboardShown()
        verify(exactly = 1) { cm.addPrimaryClipChangedListener(any()) }
        verify(exactly = 1) { service.addClip("copied on hyperos") }
    }

    /**
     * The gate still holds with another keyboard selected (all three signals say no): a
     * registration attempt (e.g. History switched on in Settings while Gboard is the keyboard)
     * neither registers the listener nor reads or records the clip.
     */
    @Test
    fun anotherKeyboardSelected_registersNothingAndRecordsNothing() {
        setBooleanField(service, "_isListenerRegistered", false)
        maskedSettingReadsLatinIme()
        inputMethodManagerSelects("com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME")
        every { cm.primaryClip } returns clip("copied with gboard", 1_000)
        service.registerClipboardListener()
        service.onKeyboardShown()
        verify(exactly = 0) { cm.addPrimaryClipChangedListener(any()) }
        verify(exactly = 0) { cm.primaryClip }
        verify(exactly = 0) { service.addClip(any()) }
    }

    /** The release build must not take the debug build's selection from the manager either. */
    @Test
    fun inputMethodManagerNamesTheDebugBuild_releaseDoesNotRegister() {
        setBooleanField(service, "_isListenerRegistered", false)
        maskedSettingReadsLatinIme()
        inputMethodManagerSelects("tribixbite.cleverkeys.debug/tribixbite.cleverkeys.CleverKeysService")
        service.onKeyboardShown()
        verify(exactly = 0) { cm.addPrimaryClipChangedListener(any()) }
    }

    // ------------------------------------------------------------------ 2026-10-08 audit

    /**
     * Perf (audit item 2): an unchanged clipboard costs the catch-up one DESCRIPTION read; the
     * clip's content is not fetched over Binder again on every keyboard show (API 26+).
     */
    @Test
    fun unchangedClip_catchUpNeverRefetchesTheContent() {
        setClip(clip("big clip", 1_000))
        listenerFires()
        repeat(3) { service.onKeyboardShown() }
        verify(exactly = 1) { cm.primaryClip }
        verify(exactly = 1) { service.addClip("big clip") }
    }

    @Test
    fun changedSetTime_catchUpFetchesAndRecords() {
        setClip(clip("one", 1_000))
        listenerFires()
        setClip(clip("two", 2_000))
        service.onKeyboardShown()
        verify(exactly = 2) { cm.primaryClip }
        verify(exactly = 1) { service.addClip("two") }
    }

    /**
     * API 24-25 have no set timestamp: a registered listener already sees every set event
     * (pre-29 delivery is unrestricted), so the catch-up reads nothing at all.
     */
    @Test
    fun api25_registeredListener_catchUpReadsNothing() {
        setSdkInt(25)
        setClip(clip("legacy", 0))
        service.onKeyboardShown()
        verify(exactly = 0) { cm.primaryClip }
        verify(exactly = 0) { service.addClip(any()) }
    }

    /**
     * API 24-25 password-manager branch (no timestamp): the secret is neither read nor marked
     * observed, and a later keyboard show in an ordinary app must not record it either.
     */
    @Test
    fun api25_passwordManagerCopy_isNotReadAndNotRecordedByALaterCatchUp() {
        setSdkInt(25)
        settings.values["clipboard_exclude_password_managers"] = true
        val usage = mockk<UsageStatsManager>()
        every { context.getSystemService(Context.USAGE_STATS_SERVICE) } returns usage
        fun foreground(pkg: String) {
            val row = mockk<UsageStats>()
            every { row.packageName } returns pkg
            every { row.lastTimeUsed } returns System.currentTimeMillis()
            every { usage.queryUsageStats(any(), any(), any()) } returns listOf(row)
        }
        setClip(clip("correct-horse", 0))
        foreground("com.x8bit.bitwarden")
        listenerFires()
        foreground("com.android.chrome")
        service.onKeyboardShown()
        verify(exactly = 0) { cm.primaryClip }
        verify(exactly = 0) { service.addClip(any()) }
        assertEquals(null, prefs.getString("last_seen_clip", null))
    }

    /**
     * Resurrection (audit item 3): a clip observed (and then deleted from history) must not be
     * re-recorded by the listener-registration read of a restarted service / IME switch-back,
     * while a clip copied during the gap still is.
     */
    @Test
    fun restart_registrationDoesNotReRecordAnObservedClip() {
        asDefaultIme()
        setClip(clip("deleted later", 1_000))
        listenerFires()
        verify(exactly = 1) { service.addClip("deleted later") }

        val restarted = newService(registered = false)
        restarted.onKeyboardShown()
        verify(exactly = 1) { cm.addPrimaryClipChangedListener(any()) }
        verify(exactly = 0) { restarted.addClip(any()) }

        setClip(clip("copied while away", 2_000))
        val again = newService(registered = false)
        again.registerClipboardListener()
        verify(exactly = 1) { again.addClip("copied while away") }
    }

    @Test
    fun restartOnApi25_contentHashKeepsADeletedClipDeleted() {
        setSdkInt(25)
        setClip(clip("legacy deleted", 0))
        listenerFires()
        val restarted = newService(registered = false)
        restarted.registerClipboardListener()
        verify(exactly = 0) { restarted.addClip(any()) }
        setClip(clip("legacy new", 0))
        val again = newService(registered = false)
        again.registerClipboardListener()
        verify(exactly = 1) { again.addClip("legacy new") }
    }

    @Test
    fun persistedIdentityIsNeverTheClipContent() {
        setClip(clip("s3cret text", 1_000))
        listenerFires()
        assertEquals("t:1000", prefs.getString("last_seen_clip", null))
        setSdkInt(25)
        setClip(clip("s3cret text", 0))
        listenerFires()
        val stored = prefs.getString("last_seen_clip", null)!!
        assertTrue(stored.startsWith("h:"))
        assertFalse(stored.contains("s3cret"))
    }

    @Test
    fun encodeDecodeRoundTripAndRejectMalformed() {
        val withTime = ClipboardCatchUp.fingerprint(1_234, listOf("x"))
        val hashed = ClipboardCatchUp.fingerprint(0, listOf("x", null))
        assertEquals(withTime, ClipboardCatchUp.decode(ClipboardCatchUp.encode(withTime)))
        assertEquals(hashed, ClipboardCatchUp.decode(ClipboardCatchUp.encode(hashed)))
        assertEquals(null, ClipboardCatchUp.encode(null))
        for (bad in listOf(null, "", "t:", "t:abc", "t:-5", "t:0", "h:", "h:9999999999", "x:1", "t1000")) {
            assertEquals(bad, null, ClipboardCatchUp.decode(bad))
        }
    }

    // ------------------------------------------------------------------ pure helper

    @Test
    fun pureDecision() {
        val a = ClipboardCatchUp.fingerprint(1_000, listOf("x"))
        assertTrue(ClipboardCatchUp.shouldRecord(true, a, null))
        assertFalse(ClipboardCatchUp.shouldRecord(true, a, ClipboardCatchUp.fingerprint(1_000, listOf("x"))))
        assertTrue(ClipboardCatchUp.shouldRecord(true, a, ClipboardCatchUp.fingerprint(999, listOf("x"))))
        assertFalse(ClipboardCatchUp.shouldRecord(false, a, null))
        assertFalse(ClipboardCatchUp.shouldRecord(true, null, a))
        // API 24-25: no set timestamp, the content still distinguishes clips.
        assertNotEquals(ClipboardCatchUp.fingerprint(0, listOf("x")), ClipboardCatchUp.fingerprint(0, listOf("y")))
        // With a set time the identity needs no content (password-manager path reads none).
        assertEquals(ClipboardCatchUp.fingerprint(1_000, emptyList()), ClipboardCatchUp.fingerprint(1_000, listOf("x")))
    }

    // ------------------------------------------------------------------ harness

    private fun setGlobalConfig(value: Config?) {
        val companion = Config::class.java.getDeclaredField("Companion").get(null)
        val field = try {
            companion.javaClass.getDeclaredField("_globalConfig")
        } catch (_: NoSuchFieldException) {
            Config::class.java.getDeclaredField("_globalConfig")
        }
        field.isAccessible = true
        if (java.lang.reflect.Modifier.isStatic(field.modifiers)) field.set(null, value) else field.set(companion, value)
    }

    private fun unsafe(): Any {
        val field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
        field.isAccessible = true
        return field.get(null)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocate(type: Class<T>): T {
        val u = unsafe()
        return u.javaClass.getMethod("allocateInstance", Class::class.java).invoke(u, type) as T
    }

    private fun declared(target: Any, name: String): Field {
        var c: Class<*>? = target.javaClass
        while (c != null) {
            try { return c.getDeclaredField(name) } catch (_: NoSuchFieldException) { c = c.superclass }
        }
        throw NoSuchFieldException(name)
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val u = unsafe()
        val offset = u.javaClass.getMethod("objectFieldOffset", Field::class.java)
            .invoke(u, declared(target, name)) as Long
        u.javaClass.getMethod("putObject", Any::class.java, Long::class.javaPrimitiveType, Any::class.java)
            .invoke(u, target, offset, value)
    }

    private fun setBooleanField(target: Any, name: String, value: Boolean) {
        val u = unsafe()
        val offset = u.javaClass.getMethod("objectFieldOffset", Field::class.java)
            .invoke(u, declared(target, name)) as Long
        u.javaClass.getMethod("putBoolean", Any::class.java, Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            .invoke(u, target, offset, value)
    }

    /** Build.VERSION.SDK_INT via Unsafe (same idiom as ClipboardLockedStartupTest). */
    /** The service's platform seam, plus SDK_INT itself (checked) for the code without one. */
    // ------------------------------------------- Pixel r31 (2026-11-29): one copy, one capture

    /**
     * Pixel r31: "Text URI clip too large" was logged twice for one copy made as the keyboard
     * came up. The keyboard-shown catch-up recorded the new clip, then the listener's callback
     * for the SAME set event ran the capture again: only the catch-up checked [lastSeenClip].
     */
    @Test
    fun catchUpThenListener_forOneSetEvent_capturesOnce() {
        setClip(clip("copied as the keyboard showed", 1_000))
        service.onKeyboardShown()
        listenerFires()
        verify(exactly = 1) { service.addClip("copied as the keyboard showed") }
    }

    /** A callback delivered again for a set event already captured (same set time) is a no-op. */
    @Test
    fun listenerCalledTwice_forOneSetEvent_capturesOnce() {
        setClip(clip("ctrl c", 1_000))
        listenerFires()
        listenerFires()
        verify(exactly = 1) { service.addClip("ctrl c") }
    }

    /**
     * Pixel r31: Ctrl+C in Chrome logged "Added" then "Duplicate moved to top" 36 ms apart. The
     * same text set again within [ClipboardCatchUp.REPEAT_WINDOW_MS] is the same copy, whether
     * the app set it twice or the platform re-stamped it.
     */
    @Test
    fun sameTextSetAgainWithinTheRepeatWindow_capturesOnce() {
        setClip(clip("ctrl c", 1_000))
        listenerFires()
        setClip(clip("ctrl c", 1_036))
        listenerFires()
        verify(exactly = 1) { service.addClip("ctrl c") }
    }

    /** Different text inside the window is a different copy; the same text after it is a re-copy. */
    @Test
    fun differentTextInsideTheWindow_andSameTextAfterIt_areEachCaptured() {
        setClip(clip("one", 1_000))
        listenerFires()
        setClip(clip("two", 1_036))
        listenerFires()
        setClip(clip("two", 1_036 + ClipboardCatchUp.REPEAT_WINDOW_MS))
        listenerFires()
        verify(exactly = 1) { service.addClip("one") }
        verify(exactly = 2) { service.addClip("two") }
    }

    /** API 24-25 have no set time: every listener callback is a set event, even of the same text. */
    @Test
    fun api25_listenerCapturesEveryCallback() {
        setSdkInt(25)
        setClip(clip("legacy", 0))
        listenerFires()
        listenerFires()
        verify(exactly = 2) { service.addClip("legacy") }
    }

    private fun setSdkInt(sdkInt: Int) {
        tribixbite.cleverkeys.ForcedSdkInt.set(sdkInt)
        tribixbite.cleverkeys.ClipboardHistoryService.platformSdk = { sdkInt }
    }
}
