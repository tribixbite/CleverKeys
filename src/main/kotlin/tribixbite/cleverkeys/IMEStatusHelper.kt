package tribixbite.cleverkeys

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import kotlin.math.abs

/**
 * Utility class for checking IME status and prompting users to set as default.
 *
 * This class centralizes logic for:
 * - Checking if the keyboard is the default IME
 * - Showing non-intrusive prompts to enable as default
 * - Tracking prompt display to avoid annoyance
 *
 * Prompt cadence (I-7, maintainer decision 2026-09-08): **at most once per device
 * boot, with a permanent opt-out.** The pre-2026-09 code kept a "session" flag in
 * a persistent pref with no reset path, so the prompt actually fired once per
 * INSTALL while three in-repo artifacts documented once-per-session. Now:
 *
 *  - Once per boot survives process death within the boot: what is persisted is
 *    the BOOT INSTANT (`currentTimeMillis - elapsedRealtime`) the last prompt
 *    fired in ([PREF_KEY_LAST_PROMPT_BOOT_MS]). Two instants within
 *    [BOOT_INSTANT_TOLERANCE_MS] are the same boot (the recomputation drifts by
 *    a few ms plus any NTP wall-clock nudge); a reboot yields a new instant.
 *  - The "don't ask again" affordance is the Settings reminder switch writing
 *    [PREF_KEY_PROMPT_ENABLED] (the toast itself cannot host a button); default
 *    is honest — prompting enabled.
 *  - The legacy `ime_prompt_shown_this_session` flag is retired and ignored, so
 *    upgraded installs prompt once on their next boot (intended).
 *
 * NOT included (remains in CleverKeysService):
 * - IME lifecycle management
 * - Context and Handler access
 *
 * This utility is extracted from CleverKeysService.java for better code organization
 * and testability (v1.32.377).
 *
 * @since v1.32.377
 */
object IMEStatusHelper {

    private const val TAG = "IMEStatusHelper"

    /**
     * Does [defaultIme] (`Settings.Secure.DEFAULT_INPUT_METHOD`) name our service? Android stores
     * the SHORT component form (`ComponentName.flattenToShortString`): a class inside the
     * package is written `pkg/.Cls`, as the Pixel 8 Pro holds `tribixbite.cleverkeys/.CleverKeysService`.
     * Both forms are accepted; anything else (another package, another class, a substring) is
     * not us. Parsed by hand: `ComponentName` is a stub in the host tests (review 2026-11-14 M2).
     */
    internal fun namesOurIme(defaultIme: String?, packageName: String, serviceClassName: String): Boolean {
        val slash = defaultIme?.indexOf('/') ?: return false
        if (slash <= 0) return false
        val pkg = defaultIme.substring(0, slash)
        val cls = defaultIme.substring(slash + 1)
        val fullClass = if (cls.startsWith(".")) pkg + cls else cls
        return pkg == packageName && fullClass == serviceClassName
    }

    /** I-7: the "don't ask again" pref, written by the Settings reminder switch. */
    private const val PREF_KEY_PROMPT_ENABLED = "ime_default_prompt_enabled"
    /** I-7: boot instant of the boot the prompt last fired in. 0 = never prompted. */
    private const val PREF_KEY_LAST_PROMPT_BOOT_MS = "ime_prompt_last_boot_ms"
    /**
     * The `Settings.Global.BOOT_COUNT` of the boot the prompt last fired in; -1 = never, or the
     * count was unavailable. Preferred over [PREF_KEY_LAST_PROMPT_BOOT_MS] (review 2026-11-14):
     * that instant is derived from the wall clock, so a clock step after boot (NTP correcting a
     * wrong clock, which happens AFTER the keyboard first starts) read as a new boot and prompted
     * again.
     */
    private const val PREF_KEY_LAST_PROMPT_BOOT_COUNT = "ime_prompt_last_boot_count"
    /** Same-boot window: recomputed boot instants differ by ms-level drift, not more. */
    private const val BOOT_INSTANT_TOLERANCE_MS = 5_000L
    private const val TOAST_DELAY_MS = 2000L

    /**
     * Check if the keyboard is the default IME and show a prompt if not.
     *
     * This method:
     * 1. Returns silently if the user turned the reminder off ("don't ask again")
     * 2. Returns silently if this BOOT already prompted (persisted boot instant)
     * 3. Queries system settings for the default IME
     * 4. Compares our IME with the default
     * 5. Shows a delayed toast if we're not the default
     * 6. Records this boot's instant so the boot never prompts twice
     *
     * @param context Application context
     * @param handler Handler for posting delayed toast
     * @param prefs SharedPreferences for tracking prompt display
     * @param packageName The package name of the keyboard app
     * @param serviceClassName The full class name of the IME service
     */
    @JvmStatic
    fun checkAndPromptDefaultIME(
        context: Context,
        handler: Handler,
        prefs: SharedPreferences,
        packageName: String,
        serviceClassName: String
    ) {
        try {
            // I-7: permanent opt-out — the Settings reminder switch wrote false.
            if (!prefs.getBoolean(PREF_KEY_PROMPT_ENABLED, Defaults.IME_DEFAULT_PROMPT_ENABLED)) {
                Log.i(TAG, "reminder: off in Settings")
                return
            }

            // I-7: once per boot. Both guards run BEFORE the settings read — they
            // are the cheap path taken on every service creation.
            val bootCount = currentBootCount(context)
            val bootInstant = System.currentTimeMillis() - SystemClock.elapsedRealtime()
            val sameBoot = if (bootCount >= 0) {
                prefs.getInt(PREF_KEY_LAST_PROMPT_BOOT_COUNT, -1) == bootCount
            } else {
                abs(bootInstant - prefs.getLong(PREF_KEY_LAST_PROMPT_BOOT_MS, 0L)) <= BOOT_INSTANT_TOLERANCE_MS
            }
            if (sameBoot) {
                Log.i(TAG, "reminder: already shown this boot")
                return // Already prompted this boot (possibly in an earlier process)
            }

            // Check if we're the selected keyboard (GH #211: never on the setting alone)
            val selected = isDefaultIME(context, packageName, serviceClassName)
            Log.i(TAG, "reminder: our keyboard selected = $selected")
            if (!selected) {
                // I-7 (comprehensive audit 2026-09-06): the message names THIS app via
                // its app_name resource — the old hardcoded constant said "Unexpected
                // Keyboard" in an app named CleverKeys. It also points at the permanent
                // opt-out, since a toast cannot host a "don't ask again" button.
                val message = context.getString(
                    R.string.ime_default_prompt_toast,
                    context.getString(R.string.app_name)
                )
                // We're not the default - show helpful toast after delay
                handler.postDelayed({
                    Toast.makeText(
                        context,
                        message,
                        Toast.LENGTH_LONG
                    ).show()
                }, TOAST_DELAY_MS)

                // I-7: burn this boot's slot. Persisted so an IME process restart
                // within the same boot cannot re-prompt.
                val edit = prefs.edit().putLong(PREF_KEY_LAST_PROMPT_BOOT_MS, bootInstant)
                if (bootCount >= 0) edit.putInt(PREF_KEY_LAST_PROMPT_BOOT_COUNT, bootCount)
                edit.apply()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking default IME", e)
        }
    }

    /** `Settings.Global.BOOT_COUNT` (API 24+, no permission), or -1 when it cannot be read. */
    private fun currentBootCount(context: Context): Int =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }
            .getOrDefault(-1)

    /**
     * The reminder for the app's own screens (launcher, Settings), called from their
     * `onResume`. The IME service cannot be the only caller: Android creates an input-method
     * service only while it is the SELECTED keyboard, so the service-side check runs exactly
     * when there is nothing to remind about (Pixel checklist run 2026-11-09: no toast with
     * Gboard default, before or after a reboot). Same guards as [checkAndPromptDefaultIME]:
     * once per boot, permanent opt-out.
     */
    @JvmStatic
    fun checkAndPromptFromApp(context: Context) {
        val app = context.applicationContext
        checkAndPromptDefaultIME(
            app,
            Handler(android.os.Looper.getMainLooper()),
            DirectBootAwarePreferences.get_shared_preferences(app),
            app.packageName,
            CleverKeysService::class.java.name,
        )
    }

    /**
     * Is our keyboard the one Android has selected? Every "are we the keyboard" question in the
     * app asks this: the clipboard listener gate, the "set as default" reminder, the Quick
     * Settings tile and the launcher's setup card.
     *
     * GH #211 (POCO, HyperOS 3, SDK 37): `Settings.Secure.DEFAULT_INPUT_METHOD` read by the app
     * returned the platform keyboard (LatinIME) while `settings get` from the shell and
     * `dumpsys input_method` both showed CleverKeys selected. The ROM masks the setting for app
     * reads, so a check built on that read alone never registered the clipboard listener and
     * History stayed empty. Any one of three signals now proves the selection:
     *
     *  1. the setting names us (stock Android; the only signal before API 34 without a live
     *     service);
     *  2. API 34+: `InputMethodManager.getCurrentInputMethodInfo()`, the input-method manager's
     *     own record of the selected keyboard, names us;
     *  3. our input-method service is alive in this process. Android binds an input method only
     *     while it is the selected one and destroys it when another keyboard is chosen
     *     (`CleverKeysService.onDestroy` clears the instance), so a live instance is the
     *     selection itself.
     *
     * None of the three can claim another build's selection: 1 and 2 are exact component
     * matches ([namesOurIme]) and 3 is per process, so the release and debug builds stay apart.
     *
     * @param context any context of this app
     * @param packageName the package name of the keyboard app
     * @param serviceClassName the full class name of the IME service
     * @return true if this keyboard is the selected IME, false otherwise or on error
     */
    @JvmStatic
    fun isDefaultIME(
        context: Context,
        packageName: String,
        serviceClassName: String
    ): Boolean {
        val setting = try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        } catch (e: Exception) {
            Log.e(TAG, "Error reading the default IME setting", e)
            null
        }
        if (namesOurIme(setting, packageName, serviceClassName)) return true
        if (currentImeId(context)?.let { namesOurIme(it, packageName, serviceClassName) } == true) {
            Log.i(TAG, "selected IME: the setting reads ${setting ?: "unset"}, the input-method manager names us")
            return true
        }
        if (serviceAlive()) {
            Log.i(TAG, "selected IME: the setting reads ${setting ?: "unset"}, our keyboard service is running")
            return true
        }
        return false
    }

    /** [isDefaultIME] for this app's own keyboard service. */
    @JvmStatic
    fun isOurImeSelected(context: Context): Boolean =
        isDefaultIME(context, context.packageName, CleverKeysService::class.java.name)

    /**
     * The id (`pkg/.Cls`, `ComponentName.flattenToShortString`) of the keyboard the
     * input-method manager has selected, API 34+; null below 34, when there is none, or on error.
     */
    @android.annotation.SuppressLint("NewApi") // guarded by platformSdk(), which lint cannot see (a test seam)
    private fun currentImeId(context: Context): String? {
        if (platformSdk() < 34) return null
        return try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.currentInputMethodInfo?.id
        } catch (e: Exception) {
            Log.e(TAG, "Error asking the input-method manager for the selected IME", e)
            null
        }
    }

    /**
     * The platform level [isDefaultIME] branches on. A seam because host tests cannot set
     * `Build.VERSION.SDK_INT`; production never replaces it.
     */
    @Volatile
    internal var platformSdk: () -> Int = { android.os.Build.VERSION.SDK_INT }

    /**
     * Is our input-method service alive in this process (signal 3 of [isDefaultIME])? A seam so
     * host tests need not construct the service; production never replaces it.
     */
    @Volatile
    internal var serviceAlive: () -> Boolean = { CleverKeysService.getInstance() != null }

    /** Puts both seams back (host-test teardown). */
    internal fun resetSeams() {
        platformSdk = { android.os.Build.VERSION.SDK_INT }
        serviceAlive = { CleverKeysService.getInstance() != null }
    }

    // resetSessionPrompt was deleted with the I-7 rework (2026-09-08): it had zero
    // callers, and the boot-instant record needs no reset path — a new boot is one.
}
