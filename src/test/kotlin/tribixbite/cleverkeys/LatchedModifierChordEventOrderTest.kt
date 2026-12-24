package tribixbite.cleverkeys

import android.os.Handler
import android.util.Log
import android.view.KeyEvent
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import java.lang.reflect.Field
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.Pointers.Companion.FLAG_P_LATCHED
import tribixbite.cleverkeys.customization.ActionType
import tribixbite.cleverkeys.customization.CommandRouting
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.customization.SwipeDirection

/**
 * A latched (tapped) Ctrl, then a key: the app receives the events a hardware keyboard sends for
 * Ctrl+A — Ctrl down, A down, A up, Ctrl up — and nothing else.
 *
 * r50 F7c (Saga .130, Chrome key-event log, 2026-12-03): a Ctrl tap alone sent one `Control`
 * keydown, but Ctrl then `a` gave Control down, Control UP, Control DOWN, a down, a up, Control up.
 * Cause: [Pointers.clearLatched], run when the typed key is released and before the key acts,
 * told the view the modifiers changed ([Pointers.IPointerEventHandler.onPointerFlagsChanged]);
 * the view passed the now-empty modifiers to [KeyEventHandler.mods_changed], which sent Ctrl's UP;
 * the key's own [KeyEventHandler.key_up] then pressed Ctrl again for the key (the key carries the
 * modifiers it was pressed with) and released it after. Net state was right, but an app that
 * tracks modifier keydowns (a web page's shortcut handler, a remote desktop) saw Ctrl released
 * and pressed again between the two keys.
 *
 * Mock tier: the REAL [Pointers.onTouchUp] (allocated without its constructor, as in
 * [PointersShortSwipesOnlyTest]) drives the REAL [KeyEventHandler] (as in
 * [ModifierKeyEventMetaStateTest], its private `postKeyEvent` recorded) through an adapter that
 * calls it in exactly [Keyboard2View]'s order: `onPointerDown` = update flags then `key_down`,
 * `onPointerUp` = `key_up` then update flags, `onPointerFlagsChanged` = update flags, where
 * "update flags" is `mods_changed(pointers.getModifiers())`.
 */
class LatchedModifierChordEventOrderTest {

    private data class Sent(val action: Int, val code: Int, val meta: Int) {
        /** `down Ctrl` / `up A`; android.jar's KeyEvent.keyCodeToString is a stub here. */
        override fun toString(): String =
            (if (action == KeyEvent.ACTION_DOWN) "down " else "up ") + (NAMES[code] ?: "code $code")
    }

    private val sent = mutableListOf<Sent>()
    private lateinit var keys: KeyEventHandler
    private lateinit var pointers: Pointers
    private lateinit var ptrs: ArrayList<Pointers.Pointer>

    private val ctrl = KeyValue.getKeyByName("ctrl")
    private val ctrlKey = KeyboardData.Key.EMPTY.withKeyValue(0, ctrl)
    private val snap = testConfigSnapshot(swipe_typing_enabled = false, short_gestures_enabled = false)

    private fun mods(vararg held: KeyValue): Pointers.Modifiers =
        Pointers.Modifiers.ofArray(arrayOf<KeyValue?>(*held), held.size)

    /** [Keyboard2View]'s order of the calls into the key handler, around [Keyboard2View.updateFlags]. */
    private inner class ViewOrder : Pointers.IPointerEventHandler {
        private fun updateFlags() = keys.mods_changed(pointers.getModifiers())
        override fun modifyKey(k: KeyValue?, mods: Pointers.Modifiers): KeyValue? = KeyModifier.modify(k, mods)
        override fun onPointerDown(k: KeyValue?, isSwipe: Boolean) { updateFlags(); keys.key_down(k, isSwipe) }
        override fun onPointerUp(k: KeyValue?, mods: Pointers.Modifiers) { keys.key_up(k, mods); updateFlags() }
        override fun onPointerHold(k: KeyValue, mods: Pointers.Modifiers) { keys.key_up(k, mods, isKeyRepeat = true); updateFlags() }
        override fun onPointerFlagsChanged(hapticEvent: HapticEvent?) = updateFlags()
        override fun onSwipeMove(x: Float, y: Float, recognizer: ImprovedSwipeGestureRecognizer) {}
        override fun onSwipeEnd(recognizer: ImprovedSwipeGestureRecognizer) {}
        override fun isShiftLocked(): Boolean = false
        override fun isPointWithinKey(x: Float, y: Float, key: KeyboardData.Key): Boolean = true
        override fun isPointWithinKeyWithTolerance(x: Float, y: Float, key: KeyboardData.Key, tolerance: Float) = true
        override fun getKeyHypotenuse(key: KeyboardData.Key): Float = 200f
        override fun getKeyWidth(key: KeyboardData.Key): Float = 120f
        override fun onCustomShortSwipe(mapping: ShortSwipeMapping): Unit = onCustomShortSwipe(mapping, Pointers.Modifiers.EMPTY)
        override fun onCustomShortSwipe(mapping: ShortSwipeMapping, mods: Pointers.Modifiers): Unit =
            keys.key_up(CommandRouting.keyEventValue(mapping), mods)
    }

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        val recv = mockk<KeyEventHandler.IReceiver>(relaxed = true)
        keys = spyk(ObjenesisStd().newInstance(KeyEventHandler::class.java).apply {
            setField(this, "mods", Pointers.Modifiers.EMPTY)
            setField(this, "autocap", mockk<Autocapitalisation>(relaxed = true))
            setField(this, "recv", recv)
        })
        every { keys["postKeyEvent"](any<Int>(), any<Int>(), any<Int>()) } answers {
            sent += Sent(arg(0), arg(1), arg(2))
            true
        }
        // Backspace's undo paths read the global Config; neither applies to a fresh field.
        every { keys["handleBackspaceUndoSwipe"]() } returns false
        every { keys["handleBackspaceUndoAutocorrect"]() } returns false

        val recognizer = mockk<EnhancedSwipeGestureRecognizer>(relaxed = true)
        every { recognizer.getSwipePath() } returns emptyList()
        every { recognizer.isSwipeTyping() } returns false
        ptrs = ArrayList()
        pointers = ObjenesisStd().newInstance(Pointers::class.java)
        setField(pointers, "_handler", ViewOrder())
        setField(pointers, "_config", mockk<Config>(relaxed = true))
        setField(pointers, "_longpress_handler", mockk<Handler>(relaxed = true))
        setField(pointers, "_ptrs", ptrs)
        setField(pointers, "_swipeRecognizer", recognizer)
        setField(pointers, "_gestureClassifier", GestureClassifier())
        setField(pointers, "_customSwipeManager", mockk<ShortSwipeCustomizationManager>(relaxed = true))
    }

    @After
    fun tearDown() = unmockkAll()

    /** The state [Pointers.onTouchUp] leaves after a tap on Ctrl, and the Ctrl DOWN that tap sent. */
    private fun tapCtrl() {
        ptrs.add(Pointers.Pointer(-1, ctrlKey, ctrl, 0f, 0f, mods(), pointers.pointer_flags_of_kv(ctrl, snap) or FLAG_P_LATCHED, snap))
        keys.mods_changed(pointers.getModifiers())
        assertWithMessage("a tap on Ctrl alone").that(sent.map { it.toString() })
            .containsExactly("down Ctrl")
    }

    /**
     * A key [kv] pressed while Ctrl is latched, as [Pointers.onTouchDown] leaves it (its value
     * modified by Ctrl, Ctrl in its modifiers, its DOWN already sent), then released in place.
     */
    private fun pressAndRelease(kv: KeyValue, extraFlags: Int = 0) {
        val held = mods(ctrl)
        val key = KeyboardData.Key.EMPTY.withKeyValue(0, kv)
        val value = requireNotNull(KeyModifier.modify(kv, held)) { "Ctrl+$kv" }
        ptrs.add(Pointers.Pointer(0, key, value, 100f, 100f, held, pointers.pointer_flags_of_kv(value, snap) or extraFlags, snap))
        (pointers.getField("_handler") as Pointers.IPointerEventHandler).onPointerDown(value, false)
        pointers.onTouchUp(0)
    }

    @Test
    fun ctrlThenALetterSendsCtrlDownLetterDownUpCtrlUpOnly() {
        tapCtrl()
        pressAndRelease(KeyValue.makeCharKey('a'))

        assertWithMessage("Ctrl must stay down across the letter, as on a hardware keyboard")
            .that(sent.map { it.toString() })
            .containsExactly("down Ctrl", "down A", "up A", "up Ctrl")
            .inOrder()
        val a = sent.filter { it.code == KeyEvent.KEYCODE_A }
        assertWithMessage("the letter is still Ctrl+A").that(a.all { (it.meta and KeyEvent.META_CTRL_ON) != 0 }).isTrue()
        assertWithMessage("the one-shot Ctrl is spent").that(pointers.getModifiers().size()).isEqualTo(0)
    }

    @Test
    fun ctrlThenBackspaceSendsOneCtrlPair() {
        tapCtrl()
        pressAndRelease(KeyValue.getKeyByName("backspace"))

        assertWithMessage("Ctrl+Backspace").that(sent.map { it.toString() })
            .containsExactly("down Ctrl", "down Del", "up Del", "up Ctrl")
            .inOrder()
    }

    // ------------------------------ a user's own short swipe (audit 2026-12-24, L-5)

    private val shift = KeyValue.getKeyByName("shift")
    private val shiftKey = KeyboardData.Key.EMPTY.withKeyValue(0, shift)

    /** The user's swipe on a letter key, mapped to Home, as [Pointers] resolves it at the release. */
    private fun customHomeSwipe() {
        val letter = KeyValue.makeCharKey('q')
        val ptr = Pointers.Pointer(0, KeyboardData.Key.EMPTY.withKeyValue(0, letter), letter, 100f, 100f,
            pointers.getModifiers(), pointers.pointer_flags_of_kv(letter, snap), snap)
        ptrs.add(ptr)
        Pointers::class.java.getDeclaredMethod("executeCustomShortSwipe", Pointers.Pointer::class.java, ShortSwipeMapping::class.java)
            .apply { isAccessible = true }
            .invoke(pointers, ptr, ShortSwipeMapping("q", SwipeDirection.W, "home", ActionType.COMMAND, "home"))
    }

    private fun homeHasShift() = sent.filter { it.code == KeyEvent.KEYCODE_MOVE_HOME }
        .also { assertWithMessage("Home down and up").that(it).hasSize(2) }
        .all { (it.meta and KeyEvent.META_SHIFT_ON) != 0 }

    /**
     * Home on a custom swipe selects to the line start with Shift, as the layout's Home does. The
     * mapping was pressed with no modifiers, so a caps lock was released and pressed again around
     * it and Home went out bare.
     */
    @Test
    fun customShortSwipeKeyEventPreservesLockedShiftWithoutFlicker() {
        pointers.set_fake_pointer_state(shiftKey, shift, latched = true, lock = true)
        customHomeSwipe()

        assertWithMessage("a locked Shift stays down").that(sent.map { it.toString() })
            .containsExactly("down Shift", "down Home", "up Home").inOrder()
        assertWithMessage("Home carries it").that(homeHasShift()).isTrue()
        assertWithMessage("still locked").that(pointers.getModifiers().has(KeyValue.Modifier.SHIFT)).isTrue()
    }

    @Test
    fun customShortSwipeKeyEventSpendsALatchedShiftAfterTheKey() {
        ptrs.add(Pointers.Pointer(-1, shiftKey, shift, 0f, 0f, mods(), pointers.pointer_flags_of_kv(shift, snap) or FLAG_P_LATCHED, snap))
        keys.mods_changed(pointers.getModifiers())
        customHomeSwipe()

        assertWithMessage("one Shift pair around Home").that(sent.map { it.toString() })
            .containsExactly("down Shift", "down Home", "up Home", "up Shift").inOrder()
        assertWithMessage("Home carries it").that(homeHasShift()).isTrue()
        assertWithMessage("the one-shot Shift is spent").that(pointers.getModifiers().size()).isEqualTo(0)
    }

    /** At a sentence start the Shift is the keyboard's, not the user's: it must not turn Home into a selection. */
    @Test
    fun customShortSwipeKeyEventIgnoresAutoCapitalisationsShift() {
        pointers.set_fake_pointer_state(shiftKey, shift, latched = true, lock = false)
        customHomeSwipe()

        assertWithMessage("Home goes out without the automatic Shift")
            .that(sent.filter { it.code == KeyEvent.KEYCODE_MOVE_HOME }.map { it.meta }).containsExactly(0, 0)
        assertWithMessage("and spends it").that(pointers.getModifiers().size()).isEqualTo(0)
    }

    private fun setField(target: Any, name: String, value: Any?) = field(target, name).set(target, value)

    private fun Any.getField(name: String): Any? = field(this, name).get(this)

    private fun field(target: Any, name: String): Field {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            cls.declaredFields.firstOrNull { it.name == name }?.let { return it.apply { isAccessible = true } }
            cls = cls.superclass
        }
        error("field $name")
    }

    private companion object {
        val NAMES = mapOf(
            KeyEvent.KEYCODE_CTRL_LEFT to "Ctrl",
            KeyEvent.KEYCODE_SHIFT_LEFT to "Shift",
            KeyEvent.KEYCODE_MOVE_HOME to "Home",
            KeyEvent.KEYCODE_A to "A",
            KeyEvent.KEYCODE_DEL to "Del",
        )
    }
}
