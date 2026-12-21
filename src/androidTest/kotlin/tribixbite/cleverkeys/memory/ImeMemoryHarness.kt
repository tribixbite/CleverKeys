package tribixbite.cleverkeys.memory

import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import tribixbite.cleverkeys.CleverKeysService
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.ImeFieldTestActivity
import tribixbite.cleverkeys.ImeTestSupport
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.Keyboard2View
import tribixbite.cleverkeys.UserRotation
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import java.lang.ref.WeakReference

/**
 * Drives the REAL keyboard for the memory tests: makes the debug CleverKeys the IME with a fresh
 * binding ([ImeTestSupport.selectCleverKeys]), opens [ImeFieldTestActivity]'s field, waits for the
 * keyboard and its dictionary, and types into it through the keyboard view's own touch handling
 * (taps and word-shaped swipes at the live layout's key centres), hides and shows it, rotates the
 * screen ([UserRotation]), switches to another IME and back (a service recreation), and sets
 * preferences. [close] gives back the IME, the rotation and every preference it changed.
 *
 * Why touches go to the view directly (`dispatchTouchEvent` on the main thread, view coordinates)
 * and not through `UiAutomation.injectInputEvent`: the injected path needs the IME window to be on
 * top of the touched point and the screen awake, two of the CI keyboard-binding pitfalls
 * (memory note ci-emulator-keyboard-binding); the view path exercises the same pointer, swipe and
 * decode code that memory is spent in.
 *
 * CI binding pitfalls handled here, all through [ImeTestSupport]: the orchestrator's
 * `clearPackageData` resets the default IME (selection must hold: `selectCleverKeys`); the debug
 * IME left as the default never rebinds (it switches away first); a show request lost before the
 * IME process exists (one logged re-request in `awaitKeyboard`); the dictionary loading 6.7 s after
 * the keyboard shows on a fresh install (`awaitPredictorReady`).
 *
 * Heap-probe rule (`.claude/skills/device-testing/SKILL.md`): no app object (service, view, keyboard
 * data) is kept in a field or returned to the test frame; every read happens inside [onMain] and
 * hands back primitives or a [WeakReference].
 */
internal class ImeMemoryHarness(private val tag: String) {

    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext!!
    private val prefs get() = DirectBootAwarePreferences.get_shared_preferences(context)

    private var originalIme = ""
    private var scenario: ActivityScenario<ImeFieldTestActivity>? = null
    /** Original values of the preferences [setPrefs] changed; null = the key was absent. */
    private val savedPrefs = LinkedHashMap<String, Any?>()
    // UserRotation polls its orientation reader INSIDE [within], i.e. on the main thread, so it
    // gets the direct reader; [orientation] would hop to the main thread from the main thread.
    private val rotation = UserRotation(ImeTestSupport::shell, ::orientationNow, ::within, tag)

    /** Runs [block] on the main thread and returns its value. Never call from the main thread. */
    fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    /** Polls [condition] on the main thread every 50 ms; false at the deadline. */
    fun within(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return true
            Thread.sleep(50L)
        }
        return false
    }

    private fun service(): CleverKeysService? = CleverKeysService.getInstance()

    private fun keyboardIn(view: View): Keyboard2View? {
        if (view is Keyboard2View) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) keyboardIn(view.getChildAt(i))?.let { return it }
        return null
    }

    /** The live keyboard view; main thread only, never kept. */
    private fun keyboardView(): Keyboard2View? = service()?.window?.window?.decorView?.let(::keyboardIn)

    /** Shown, with a laid-out keyboard view. Main thread. */
    private fun shownNow(): Boolean = service()?.isInputViewShown == true && (keyboardView()?.height ?: 0) > 0

    fun shown(): Boolean = onMain(::shownNow)

    /** The keyboard service's orientation, read where called (inside [onMain] / [within]). */
    private fun orientationNow(): Int =
        service()?.resources?.configuration?.orientation ?: Configuration.ORIENTATION_UNDEFINED

    /** The keyboard service's orientation, from the test thread. */
    fun orientation(): Int = onMain(::orientationNow)

    /** The field's text (the test activity's own EditText). */
    fun fieldText(): String {
        var text = ""
        scenario?.onActivity { text = it.field.text.toString() }
        return text
    }

    /** Diagnostics for timeouts; reads state only. */
    fun state(): String = onMain {
        val svc = service()
        "service=${svc != null} shown=${svc?.isInputViewShown} view=${keyboardView()?.let { "${it.width}x${it.height}" }} " +
            "languages=${svc?.getConfig()?.activeLanguages()} orientation=${svc?.resources?.configuration?.orientation}"
    } + " text='${fieldText().takeLast(40)}'"

    /** A [WeakReference] to the live keyboard view, to count views still reachable later. */
    fun keyboardViewRef(): WeakReference<Keyboard2View>? = onMain { keyboardView()?.let { WeakReference(it) } }

    /** A [WeakReference] to the live keyboard service. */
    fun serviceRef(): WeakReference<CleverKeysService>? = onMain { service()?.let { WeakReference(it) } }

    /**
     * [refs] with one entry per distinct referent, cleared ones dropped; dereferenced on the main
     * thread so no strong reference stays in the test frame.
     */
    fun <T : Any> distinctLive(refs: List<WeakReference<T>>): List<WeakReference<T>> = onMain {
        refs.filter { it.get() != null }.distinctBy { System.identityHashCode(it.get()) }
    }

    /** How many of [refs] still point at a live object (call after [MemcgProbe.sample]'s GC). */
    fun <T> alive(refs: List<WeakReference<T>>): Int = onMain { refs.count { it.get() != null } }

    // ── preferences ─────────────────────────────────────────────────────────────────────────

    /**
     * Writes [values] (String, Boolean or Int) to the keyboard's preferences with `commit()`,
     * recording each key's original value the first time it is changed so [close] restores it.
     */
    fun setPrefs(vararg values: Pair<String, Any>) {
        val current = prefs.all
        val edit = prefs.edit()
        for ((key, value) in values) {
            if (key !in savedPrefs) savedPrefs[key] = current[key]
            when (value) {
                is String -> edit.putString(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                else -> error("unsupported preference type for $key: ${value::class.java}")
            }
        }
        check(edit.commit()) { "preferences not written: ${values.toList()}" }
    }

    private fun restorePrefs() {
        if (savedPrefs.isEmpty()) return
        val edit = prefs.edit()
        for ((key, value) in savedPrefs) {
            when (value) {
                null -> edit.remove(key)
                is String -> edit.putString(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Float -> edit.putFloat(key, value)
                else -> Log.e(tag, "cannot restore $key (${value::class.java})")
            }
        }
        edit.commit()
        savedPrefs.clear()
    }

    // ── keyboard lifecycle ──────────────────────────────────────────────────────────────────

    /** Selects CleverKeys, opens the field and waits until the keyboard shows with its dictionary. */
    fun open() {
        originalIme = ImeTestSupport.selectCleverKeys()
        scenario = ActivityScenario.launch(ImeFieldTestActivity::class.java)
        ImeTestSupport.awaitKeyboard("the keyboard in the field", 15_000L, ::within, ::state) { shownNow() }
        if (!ImeTestSupport.awaitPredictorReady()) throw AssertionError("the dictionary never loaded (${state()})")
    }

    /** Puts back the rotation, the IME and the preferences; closes the field. Safe after a failure. */
    fun close() {
        runCatching { rotation.restore() }.onFailure { Log.e(tag, "rotation not restored", it) }
        runCatching { scenario?.close() }
        scenario = null
        ImeTestSupport.restoreIme(originalIme)
        restorePrefs()
    }

    /** Hides the keyboard as the app would (hideSoftInputFromWindow) and waits until it is hidden. */
    fun hide() {
        val sc = requireNotNull(scenario) { "open() first" }
        sc.onActivity { activity ->
            activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(activity.field.windowToken, 0)
        }
        if (!within(15_000L) { service()?.isInputViewShown != true }) {
            throw AssertionError("the keyboard did not hide (${state()})${ImeTestSupport.diagnostics()}")
        }
    }

    /** Asks the field for the keyboard again and waits until it shows. */
    fun show() {
        val sc = requireNotNull(scenario) { "open() first" }
        sc.onActivity { activity ->
            activity.field.requestFocus()
            activity.getSystemService(InputMethodManager::class.java).showSoftInput(activity.field, InputMethodManager.SHOW_IMPLICIT)
        }
        ImeTestSupport.awaitKeyboard("the keyboard shown again", 15_000L, ::within, ::state, rerequest = false) { shownNow() }
    }

    /** Skips (logged) unless the screen is in portrait: the rotation cycle starts there. */
    fun requirePortrait() = rotation.requirePortrait()

    /** Landscape, then portrait again, each waited for with the keyboard shown. */
    fun rotateAndBack() {
        rotation.toLandscape { state() }
        ImeTestSupport.awaitKeyboard("the keyboard in landscape", 15_000L, ::within, ::state, rerequest = false) {
            shownNow() && service()?.resources?.configuration?.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        rotation.restore()
        ImeTestSupport.awaitKeyboard("the keyboard in portrait again", 15_000L, ::within, ::state, rerequest = false) {
            shownNow() && service()?.resources?.configuration?.orientation == Configuration.ORIENTATION_PORTRAIT
        }
    }

    /**
     * Another enabled IME to switch to for a service recreation: the original default when there
     * was one, else any enabled IME other than CleverKeys (CI images). Null when there is none.
     */
    fun otherIme(): String? = originalIme.ifBlank {
        ImeTestSupport.shell("ime list -s").lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && it != ImeTestSupport.component }
    }?.takeIf { it.isNotBlank() }

    /**
     * Switches to [other] until the keyboard service is gone, then back to CleverKeys until a NEW
     * service shows in the field: the service-recreation cycle of the plan's B9. `ime set` is
     * repeated (at most 3 times) when the setting does not stick: on One UI system_server's settings
     * observer wrote the previous IME back ~20 ms after a fast switch (CtcImportedPackInstrumentedTest
     * #keyboardLifecycleAndLongSwipeRetainedHeap, 2026-11-23).
     */
    fun recreateService(other: String) {
        val before = serviceRef()
        check(setImeAndSettle(other) { service() == null }) { "the switch to $other did not stick (${state()})" }
        check(setImeAndSettle(ImeTestSupport.component) { service() != null }) { "CleverKeys did not come back (${state()})" }
        show()
        if (!within(5_000L) { service() != null && service() !== before?.get() }) {
            throw AssertionError("no new keyboard service after the switch back (${state()})")
        }
        if (!ImeTestSupport.awaitPredictorReady()) throw AssertionError("the new service's dictionary never loaded (${state()})")
    }

    private fun selectedImeIs(ime: String): Boolean {
        val selected = ImeTestSupport.defaultIme()
        return selected == ime || android.content.ComponentName.unflattenFromString(selected)
            ?.equals(android.content.ComponentName.unflattenFromString(ime)) == true
    }

    private fun setImeAndSettle(ime: String, arrived: () -> Boolean): Boolean {
        repeat(3) { attempt ->
            ImeTestSupport.shell("ime set $ime")
            val deadline = SystemClock.uptimeMillis() + 10_000L
            while (SystemClock.uptimeMillis() < deadline && selectedImeIs(ime)) {
                if (onMain(arrived)) {
                    Thread.sleep(500L)
                    if (selectedImeIs(ime) && onMain(arrived)) return true
                }
                Thread.sleep(100L)
            }
            Log.i(tag, "ime set $ime did not stick (attempt ${attempt + 1}): default_input_method=${ImeTestSupport.defaultIme()}")
        }
        return false
    }

    // ── typing ──────────────────────────────────────────────────────────────────────────────

    /** View-coordinate centres of the keys whose centre value is each character of [text]. */
    private fun keyCentres(text: String): List<Pair<Float, Float>> = onMain {
        val kb = requireNotNull(keyboardView()) { "no keyboard view (${service()?.isInputViewShown})" }
        val rects = KeyboardGeometry.computeKeyRects(requireNotNull(kb.getKeyboard()), requireNotNull(kb.geometryParams()))
        text.map { wanted ->
            val rect = rects.firstOrNull { it.kv.getKind() == KeyValue.Kind.Char && it.kv.getChar().lowercaseChar() == wanted }
                ?: throw AssertionError("the current layout has no key for '$wanted'")
            (rect.bounds.left + rect.bounds.right) / 2f to (rect.bounds.top + rect.bounds.bottom) / 2f
        }
    }

    /** One touch event on the keyboard view, on the main thread. */
    private fun touch(downTime: Long, action: Int, x: Float, y: Float) = onMain {
        val kb = requireNotNull(keyboardView()) { "the keyboard view went away mid-gesture" }
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        try { kb.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    /** Taps each character of [text] (letters and space) on the live layout, ~10 keys a second. */
    fun tap(text: String) {
        for ((x, y) in keyCentres(text)) {
            val down = SystemClock.uptimeMillis()
            touch(down, MotionEvent.ACTION_DOWN, x, y)
            Thread.sleep(TAP_HOLD_MS)
            touch(down, MotionEvent.ACTION_UP, x, y)
            Thread.sleep(TAP_GAP_MS)
        }
    }

    /**
     * Swipes [word] through its letters' key centres (12 moves of 16 ms per segment, the shape the
     * CTC tests decode), then waits up to [COMMIT_WAIT_MS] for the field to change. Returns whether
     * it did: a decode that delivered a word. Doubled letters are one key, as a person swipes them.
     */
    fun swipe(word: String): Boolean {
        val centres = keyCentres(word).fold(ArrayList<Pair<Float, Float>>()) { acc, p -> if (acc.lastOrNull() != p) acc += p; acc }
        val before = fieldText()
        val down = SystemClock.uptimeMillis()
        touch(down, MotionEvent.ACTION_DOWN, centres.first().first, centres.first().second)
        for (i in 0 until centres.lastIndex) {
            val (x0, y0) = centres[i]
            val (x1, y1) = centres[i + 1]
            for (step in 1..SWIPE_STEPS) {
                val f = step.toFloat() / SWIPE_STEPS
                Thread.sleep(16L)
                touch(down, MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * f, y0 + (y1 - y0) * f)
            }
        }
        val (xe, ye) = centres.last()
        touch(down, MotionEvent.ACTION_UP, xe, ye)
        val deadline = SystemClock.uptimeMillis() + COMMIT_WAIT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (fieldText() != before) return true
            Thread.sleep(50L)
        }
        return false
    }

    /**
     * The plan's A2 typing workload: [swipes] word swipes cycling through [words], then [taps]
     * taps of a pangram. Returns the number of swipes that committed text; logs it (a swipe that
     * commits nothing still ran the gesture and decode code, but says the decode delivered nothing).
     */
    fun typeWorkload(words: List<String>, swipes: Int, taps: Int): Int {
        var committed = 0
        repeat(swipes) { i ->
            if (swipe(words[i % words.size])) committed++
            tap(" ")
        }
        val sentence = PANGRAM.repeat(taps / PANGRAM.length + 1).take(taps)
        tap(sentence)
        Log.i(tag, "MEM_WORKLOAD swipes=$swipes committed=$committed taps=$taps fieldLength=${fieldText().length}")
        return committed
    }

    /**
     * At least [MIN_COMMITTED_SHARE] of a workload's [swipes] [committed] text (change audit
     * 2026-12-18: the workloads only logged it). A synthetic swipe can miss, so not all of them;
     * a decoder that delivers nothing for most means the workload did not exercise the decode
     * path the memory budgets describe, and a budget passed with lower figures proves nothing.
     */
    fun requireDecodesDelivered(id: String, swipes: Int, committed: Int) {
        check(committed >= swipes * MIN_COMMITTED_SHARE) {
            "$id: only $committed of $swipes swipes committed text: the decode path delivered " +
                "nothing for most of the workload (${state()})"
        }
    }

    private companion object {
        /** Share of a workload's swipes that must commit text ([requireDecodesDelivered]). */
        const val MIN_COMMITTED_SHARE = 0.5
        const val SWIPE_STEPS = 12
        const val TAP_HOLD_MS = 30L
        const val TAP_GAP_MS = 60L
        const val COMMIT_WAIT_MS = 3_000L
        const val PANGRAM = "the quick brown fox jumps over the lazy dog "
    }
}
