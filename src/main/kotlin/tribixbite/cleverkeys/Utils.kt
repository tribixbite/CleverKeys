package tribixbite.cleverkeys

import android.app.AlertDialog
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale

object Utils {
    /** Turn the first letter of a string uppercase. */
    @JvmStatic
    fun capitalize_string(s: String): String {
        if (s.length < 1) return s
        // Make sure not to cut a code point in half
        val i = s.offsetByCodePoints(0, 1)
        return s.substring(0, i).uppercase(Locale.getDefault()) + s.substring(i)
    }

    /**
     * Like [dialog.show()] but properly configure layout params when called from an IME.
     * [token] is the input view's [getWindowToken()] (an IME window, never another dialog's:
     * a sub-window cannot parent a sub-window). The window flags come from
     * [ImeDialogWindowPolicy]: the dialog must never take window focus from the app being typed
     * into (device report 2026-10-07).
     * [anchor] is any view of the keyboard window: where the system crops the dialog to that window
     * ([ImeDialogWindowPolicy.staysInsideKeyboard]) it says how tall the dialog may be.
     */
    @JvmStatic
    @JvmOverloads
    fun show_dialog_on_ime(dialog: AlertDialog, token: IBinder, anchor: View? = null) {
        val win = dialog.window
        val lp = win!!.attributes
        lp.token = token
        lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
        win.attributes = lp
        win.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        win.addFlags(ImeDialogWindowPolicy.ADDED_FLAGS)
        val keyboard = anchor?.rootView
        val insideKeyboard = keyboard != null && ImeDialogWindowPolicy.staysInsideKeyboard(Build.VERSION.SDK_INT)
        if (insideKeyboard) win.setGravity(Gravity.BOTTOM)
        dialog.show()
        if (insideKeyboard) keepInsideKeyboard(win, keyboard!!)
        shownImeDialogs[dialog] = Unit
    }

    /** Limit the shown dialog window [win] to the height [keyboard], the keyboard's root view, leaves it. */
    private fun keepInsideKeyboard(win: Window, keyboard: View) {
        val decor = win.decorView
        decor.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            // Read at each layout: a turn or a pane opening behind the dialog changes the height.
            @Suppress("DEPRECATION") // only below API 30
            val inset = keyboard.rootWindowInsets?.systemWindowInsetBottom ?: 0
            val limit = ImeDialogWindowPolicy.maxHeight(keyboard.height, inset)
            if (limit > 0 && bottom - top > limit) decor.post { win.setLayout(win.attributes.width, limit) }
        }
    }

    /**
     * Every dialog [show_dialog_on_ime] showed, weakly held (main thread only). Its window is a
     * child of the IME window, so a dialog left open when the keyboard hides came back with the
     * keyboard in whatever app the user typed in next — the private-exposure confirm with the
     * private clipboard text it carries (review 2026-11-14). The service dismisses them all when
     * the input view finishes ([dismiss_ime_dialogs]).
     */
    private val shownImeDialogs = java.util.WeakHashMap<AlertDialog, Unit>()

    /** Dismiss every IME dialog still showing. Called on the main thread when the input view ends. */
    @JvmStatic
    fun dismiss_ime_dialogs() {
        val dialogs = shownImeDialogs.keys.toList()
        shownImeDialogs.clear()
        for (dialog in dialogs) {
            if (dialog.isShowing) runCatching { dialog.dismiss() }
        }
    }

    /**
     * The whole of [inp] decoded as UTF-8. Closes [inp] (through its reader) on success and on
     * failure — audit L14: the reader was never closed, and `LayoutsPreference` passed it a raw
     * resource stream without `use {}`, leaking one stream per custom-layout dialog. Callers that
     * also wrap the stream in `use {}` are harmless (closing twice is a no-op).
     */
    @JvmStatic
    @Throws(Exception::class)
    fun read_all_utf8(inp: InputStream): String =
        InputStreamReader(inp, Charsets.UTF_8).use { it.readText() }
}
