package tribixbite.cleverkeys

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.langpack.ImportResult
import tribixbite.cleverkeys.langpack.LanguagePackManager
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * What the KEYBOARD process resolves for a stored secondary language whose dictionary is not on
 * the phone (a restored backup naming a pack never installed here), through the real service.
 * Until 2026-12-05 both service halves below were pinned only by source scans
 * (`LearningWiringDriftTest`); the resolution itself is behavioural in `ConfigUnavailableSecondaryTest`.
 *
 *  - `e500fe58a`: `CleverKeysService.onCreate` installs [Config.languageAvailability] before its
 *    first Config. Only Settings installed it before, so in a process that never opened Settings a
 *    secondary with no dictionary was active (no words, wrong language decisions).
 *  - `4c719e707`: the keyboard registers the [CleverKeysService.ACTION_LANGUAGE_PACKS_CHANGED]
 *    receiver. An import changes no preference, so without it a stored secondary whose pack had
 *    just been imported stayed resolved to none until the next Config refresh. (Settings' sending
 *    of the broadcast after an import or removal stays a source scan; this sends it as Settings does.)
 *
 * Fixture: secondary "zz" (no bundled dictionary), the pack built here as in
 * `CtcImportedPackInstrumentedTest`. Leaves no trace: the language preferences, the IME and
 * `show_ime_with_hard_keyboard` are restored, the pack is deleted.
 */
@RunWith(AndroidJUnit4::class)
class KeyboardLanguageAvailabilityInstrumentedTest {

    @get:Rule
    val showImeWithHardKeyboard = ShowImeWithHardKeyboardRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val prefs get() = DirectBootAwarePreferences.get_shared_preferences(context)

    private var originalIme = ""
    private val savedPrefs = mutableMapOf<String, Any?>()

    @Before
    fun setUp() {
        removePack()
        for (key in LANGUAGE_KEYS) savedPrefs[key] = prefs.all[key]
        prefs.edit()
            .putString(LanguagePrefs.PRIMARY, "en")
            .putString(LanguagePrefs.SECONDARY, CODE)
            .putBoolean(LanguagePrefs.MULTILANG, true)
            .commit()
    }

    @After
    fun tearDown() {
        ImeTestSupport.restoreIme(originalIme)
        removePack()
        val edit = prefs.edit()
        for ((key, value) in savedPrefs) {
            when (value) {
                null -> edit.remove(key)
                is String -> edit.putString(key, value)
                is Boolean -> edit.putBoolean(key, value)
                else -> error("unexpected type for $key: $value")
            }
        }
        edit.commit()
    }

    private fun removePack() {
        LanguagePackManager.getInstance(context).deletePack(CODE)
        LanguageAvailability.invalidate()
        File(context.cacheDir, "langpack-$CODE.zip").delete()
    }

    private fun service(): CleverKeysService? = CleverKeysService.getInstance()

    /** Polls [condition] on the main thread every 50 ms; false at the deadline. */
    private fun within(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            var ok = false
            instrumentation.runOnMainSync { ok = condition() }
            if (ok) return true
            Thread.sleep(50L)
        }
        return false
    }

    /** The keyboard's resolved languages (the service's Config), read on the main thread. */
    private fun keyboardLanguages(): ActiveLanguages? {
        var active: ActiveLanguages? = null
        instrumentation.runOnMainSync { active = service()?.getConfig()?.activeLanguages() }
        return active
    }

    private fun state(): String =
        "shown=${service()?.isInputViewShown} languages=${keyboardLanguages()} " +
            "availabilityInstalled=${Config.languageAvailability != null} packInstalled=" +
            LanguagePackManager.getInstance(context).isInstalled(CODE)

    /** Selects CleverKeys and waits until a keyboard service other than [notThis] shows in the field. */
    private fun showKeyboard(notThis: CleverKeysService? = null) {
        originalIme = ImeTestSupport.selectCleverKeys()
        ImeTestSupport.awaitKeyboard("the keyboard in the field", 15_000L, ::within, ::state) {
            val svc = service()
            svc != null && svc !== notThis && svc.isInputViewShown
        }
    }

    /**
     * e500fe58a: the keyboard alone (no Settings screen in this process) resolves a stored secondary
     * with no dictionary to none, because its onCreate installed the availability check.
     */
    @Test
    fun aKeyboardProcessResolvesAStoredSecondaryWithNoDictionaryToNone() {
        val before = service()
        if (before != null && Config.languageAvailability != null) {
            // A service of an earlier test in this process (a run without the orchestrator) may have
            // installed it: nothing would tell this service's onCreate from that one's.
            Log.e(TAG, "SKIPPED: a keyboard service already ran in this process; needs a fresh one (orchestrator)")
            assumeTrue("needs a process with no keyboard service yet", false)
        }
        // As in a process that never opened Settings (the only other installer).
        Config.languageAvailability = null
        ActivityScenario.launch(ImeFieldTestActivity::class.java).use {
            showKeyboard(notThis = before)
            assertTrue("the keyboard installed the availability check: ${state()}", Config.languageAvailability != null)
            val active = keyboardLanguages()
            assertEquals("primary: ${state()}", "en", active?.primary)
            assertNull(
                "a stored secondary with no dictionary on the phone is no secondary for the keyboard: ${state()}",
                active?.secondary,
            )
        }
    }

    /**
     * 4c719e707: the keyboard re-resolves its languages when Settings reports a pack import or
     * removal; the stored secondary becomes active with its pack and goes with it.
     */
    @Test
    fun aPackImportedOrRemovedForTheStoredSecondaryChangesTheKeyboardsLanguagesAtOnce() {
        // The availability check as the keyboard or Settings installs it (e500fe58a has its own case).
        Config.ensureLanguageAvailability(context)
        ActivityScenario.launch(ImeFieldTestActivity::class.java).use {
            showKeyboard()
            assertTrue(
                "before the import the stored secondary is no secondary: ${state()}",
                within(5_000L) { service()?.getConfig()?.activeLanguages()?.secondary == null },
            )

            val result = importFixturePack()
            assertTrue("fixture pack import: $result", result is ImportResult.Success)
            CleverKeysService.notifyLanguagePacksChanged(context)
            assertTrue(
                "after an import is reported the keyboard's secondary is the pack's language: ${state()}",
                within(10_000L) { service()?.getConfig()?.activeLanguages()?.secondary == CODE },
            )

            assertTrue("fixture pack removed", LanguagePackManager.getInstance(context).deletePack(CODE))
            CleverKeysService.notifyLanguagePacksChanged(context)
            assertTrue(
                "after a removal is reported the keyboard has no secondary again: ${state()}",
                within(10_000L) { service()?.getConfig()?.activeLanguages()?.secondary == null },
            )
        }
    }

    /** A valid pack for [CODE] (manifest + CKDT v2 dictionary) imported through the shipping importer. */
    private fun importFixturePack(): ImportResult {
        val words = List(1_200) { azWord(it) }
        val zip = File(context.cacheDir, "langpack-$CODE.zip")
        ZipOutputStream(FileOutputStream(zip)).use { out ->
            out.putNextEntry(ZipEntry("manifest.json"))
            out.write("""{"code":"$CODE","name":"Fixture","version":1,"wordCount":${words.size}}""".toByteArray(Charsets.UTF_8))
            out.closeEntry()
            out.putNextEntry(ZipEntry("dictionary.bin"))
            out.write(ckdtBytes(words))
            out.closeEntry()
        }
        return LanguagePackManager.getInstance(context).importLanguagePack(Uri.fromFile(zip))
    }

    /** The CKDT v2 dictionary layout `CtcImportedPackInstrumentedTest` writes. */
    private fun ckdtBytes(words: List<String>): ByteArray {
        val encoded = words.map { it.toByteArray(Charsets.UTF_8) }
        val buf = ByteBuffer.allocate(48 + encoded.sumOf { 2 + it.size + 1 }).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0x54444B43)              // "CKDT"
        buf.putInt(2)                       // version
        val lang = ByteArray(4)
        CODE.toByteArray(Charsets.UTF_8).copyInto(lang, 0, 0, minOf(4, CODE.length))
        buf.put(lang)
        buf.putInt(words.size)
        buf.putInt(48)                      // canonicalOffset
        buf.putInt(0)                       // normalizedOffset
        buf.putInt(0)                       // accentMapOffset
        while (buf.position() < 48) buf.put(0)
        for ((i, w) in encoded.withIndex()) {
            buf.putShort(w.size.toShort())
            buf.put(w)
            buf.put((i * 254 / encoded.size).toByte())
        }
        return buf.array()
    }

    /** A distinct a–z word per index. */
    private fun azWord(i: Int): String {
        val sb = StringBuilder("z")
        var n = i
        repeat(4) {
            sb.append('a' + (n % 26))
            n /= 26
        }
        return sb.toString()
    }

    private companion object {
        const val TAG = "KeyboardLanguageAvail"
        /** No bundled dictionary; a pack only while a test imports one. */
        const val CODE = "zz"
        val LANGUAGE_KEYS = listOf(LanguagePrefs.PRIMARY, LanguagePrefs.SECONDARY, LanguagePrefs.MULTILANG)
    }
}
