package tribixbite.cleverkeys.ml.gesture

import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * IME -> Swipe Debug screen transport for recorded gestures: one app-internal broadcast per
 * resolved press carrying its [GestureTraceJson] payload, the same channel shape as the
 * playground's swipe results (`PlaygroundTraceRecorder.ACTION_SWIPE_RESULT`).
 *
 * Nothing is persisted here. The caller (`Keyboard2View.onGestureTraced`) sends only while
 * `CleverKeysService.isGestureTraceRecording` holds: debug mode on (the screen is visible, I-1)
 * AND the bound editor is CleverKeys' own field, so a stale debug flag can never carry presses
 * typed in another app. The receiver is registered through `PrivateReceivers` (I-8).
 */
object GestureTraceChannel {

    const val ACTION_GESTURE_TRACE = "tribixbite.cleverkeys.SWIPE_PLAYGROUND_GESTURE"
    const val EXTRA_PAYLOAD = "payload"

    private const val TAG = "GestureTraceChannel"

    fun send(context: Context, payload: String) {
        try {
            context.sendBroadcast(Intent(ACTION_GESTURE_TRACE).apply {
                setPackage(context.packageName) // app-internal only
                putExtra(EXTRA_PAYLOAD, payload)
            })
        } catch (e: Exception) {
            Log.w(TAG, "gesture trace broadcast failed: ${e.message}")
        }
    }
}
