package tribixbite.cleverkeys.ml

import android.content.Context
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.util.Log
import org.json.JSONObject
import tribixbite.cleverkeys.LearningGate
import tribixbite.cleverkeys.SuggestionBar
import tribixbite.cleverkeys.ml.gesture.GestureTraceFence

/**
 * Swipe Playground recording + live-panel bridge (2026-09-03).
 *
 * Fires ONLY while the IME's debug mode is on — i.e. while `SwipeDebugActivity` (the
 * playground) is VISIBLE: the activity enables debug mode in `onStart` and disables it
 * in `onStop` (I-1, comprehensive audit 2026-09-06 — the old onCreate/onDestroy binding
 * left recording on while the activity was backgrounded). That makes playground
 * recording an EXPLICIT user session, the same category as the removed
 * SwipeCalibrationActivity: the user opened a screen whose stated purpose is recording
 * swipes, so it deliberately does not consult `LearningGate.canCollectSwipeMl` (which
 * governs AUTOMATIC background collection — see the "out of scope" list in
 * [tribixbite.cleverkeys.LearningGate]'s KDoc). The playground UI discloses that
 * recorded traces contain typed content.
 *
 * Second fence (I-1): the session boundary above is a lifecycle promise, and lifecycle
 * promises can go stale (a raced broadcast, a spoofed one — I-8). So the recorder ALSO
 * verifies the BOUND EDITOR belongs to this app, and is neither a password nor a private
 * field, before persisting or broadcasting anything — see [mayRecord]. A stale debug flag
 * can therefore never capture typing done in another app.
 *
 * Duplicate-avoidance: when the swipe was ALREADY persisted by the gated global path
 * (`MLDataCollector`, source `"user_selection"`), no second row is written — the global
 * row carries the same enrichment (candidates/geometry/latency are attached to the
 * capture before either store runs), and a per-swipe double row would inflate any
 * later corpus. `storedAs` in the payload tells the panel which store took it.
 */
object PlaygroundTraceRecorder {

    private const val TAG = "PlaygroundTraceRecorder"

    /** Collection source for rows persisted by the playground itself. */
    const val SOURCE_PLAYGROUND = "playground"

    /** Package-scoped broadcast carrying one decoded swipe's [PlaygroundPayload]. */
    const val ACTION_SWIPE_RESULT = "tribixbite.cleverkeys.SWIPE_PLAYGROUND_RESULT"
    const val EXTRA_PAYLOAD = "payload"

    /**
     * I-1: fail closed on foreign editors. The production caller passes the CleverKeysService
     * itself, so the bound editor is known; recording requires POSITIVE confirmation that it
     * belongs to this app (the playground's own test field) and, since the audit of 2026-12-24
     * (M-16), that it is neither a password field nor one that asks for no personalized learning.
     * A stale/spoofed debug flag must never persist — or even broadcast — words the user typed
     * elsewhere.
     */
    private fun mayRecord(context: Context): Boolean {
        val editor = (context as? InputMethodService)?.currentInputEditorInfo
        return GestureTraceFence.isRecording(
            debugMode = true, // the callers' own condition
            editorPackage = editor?.packageName,
            ownPackage = context.packageName,
            isPasswordField = SuggestionBar.isPasswordField(editor),
            noPersonalizedLearning = editor != null && !LearningGate.fieldAllowsPersonalizedLearning(editor.imeOptions),
        )
    }

    /**
     * Tell the playground that a swipe was decoded to no word at all: a payload with an empty
     * committed word. Nothing is stored. Without it a recorded session's press waited for its
     * timeout and then took the next press's word for its own (audit L-12).
     */
    fun announceEmptyDecode(context: Context) {
        if (!mayRecord(context)) return
        broadcast(context, PlaygroundPayload.build(null, "", 0, PlaygroundPayload.STORED_NONE))
    }

    /**
     * Persist the enriched trace (unless the global collection already did) and
     * broadcast the live-panel payload to the playground activity.
     *
     * @param swipeData the capture-time trace, already enriched with candidates,
     *   key geometry and latency by the caller; null when no capture existed
     * @param committedWord the word actually committed (post-autocorrect)
     * @param engineWordCount leading entries of the ranking that came from the decoder
     * @param storedGlobally true when `MLDataCollector` already persisted this swipe
     *   (source `"user_selection"`) under its own privacy gates
     */
    fun recordAndBroadcast(
        context: Context,
        swipeData: SwipeMLData?,
        committedWord: String,
        engineWordCount: Int,
        storedGlobally: Boolean
    ) {
        if (!mayRecord(context)) {
            Log.w(TAG, "Playground recording skipped: bound editor is not this app's, or is private")
            return
        }

        var storedAs = if (storedGlobally) PlaygroundPayload.STORED_GLOBAL else PlaygroundPayload.STORED_NONE
        if (!storedGlobally && swipeData != null) {
            try {
                // The capture-time object has an empty target word; the committed word is
                // only known now. copyWith carries points/keys/provenance/enrichment over.
                val row = swipeData.copyWith(committedWord, SOURCE_PLAYGROUND)
                if (row.isValid()) {
                    val store = SwipeMLDataStore.getInstance(context)
                    store.storeSwipeData(row)
                    storedAs = PlaygroundPayload.STORED_PLAYGROUND
                    // The same daily retention sweep and row cap as the global collection.
                    tribixbite.cleverkeys.MLDataCollector.maybePerformRetentionCleanup(
                        tribixbite.cleverkeys.PrivacyManager.getInstance(context), store
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to persist playground trace", e)
            }
        }

        broadcast(context, PlaygroundPayload.build(swipeData, committedWord, engineWordCount, storedAs))
    }

    private fun broadcast(context: Context, payload: JSONObject) {
        try {
            val intent = Intent(ACTION_SWIPE_RESULT).apply {
                setPackage(context.packageName) // app-internal broadcast only
                putExtra(EXTRA_PAYLOAD, payload.toString())
            }
            context.sendBroadcast(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to broadcast playground payload", e)
        }
    }
}
