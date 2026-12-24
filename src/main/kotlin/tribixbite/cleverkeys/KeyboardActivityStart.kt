package tribixbite.cleverkeys

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Start one of the app's or the system's screens from the keyboard service, which runs before the
 * first unlock while no activity of the app does: Android then reports it as not found, and an
 * uncaught exception here takes the lock-screen keyboard down.
 *
 * @return false when the screen could not be opened (logged; the key does nothing).
 */
internal fun Context.startActivityFromKeyboard(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (e: ActivityNotFoundException) {
    Log.w("KeyboardActivityStart", "Screen not available (device not unlocked yet?)", e)
    false
}
