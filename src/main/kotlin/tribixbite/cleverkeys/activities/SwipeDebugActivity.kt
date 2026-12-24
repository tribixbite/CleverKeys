package tribixbite.cleverkeys

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import tribixbite.cleverkeys.ml.PlaygroundPayload
import tribixbite.cleverkeys.ml.PlaygroundTraceRecorder
import tribixbite.cleverkeys.ml.SwipeMLDataStore
import tribixbite.cleverkeys.ml.gesture.Expectation
import tribixbite.cleverkeys.ml.gesture.GestureOutcome
import tribixbite.cleverkeys.ml.gesture.GestureSession
import tribixbite.cleverkeys.ml.gesture.GestureSessionExport
import tribixbite.cleverkeys.ml.gesture.GestureTraceChannel
import tribixbite.cleverkeys.ml.gesture.LayoutDescriptions
import tribixbite.cleverkeys.ml.gesture.PromptSource
import tribixbite.cleverkeys.ml.gesture.RecordedGesture
import tribixbite.cleverkeys.ml.gesture.SessionActivity
import tribixbite.cleverkeys.ml.gesture.SessionPrompt
import java.io.File
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Swipe Playground — the swipe-testing surface for developers and data donation.
 *
 * While this screen is open the IME runs in debug mode and, for every swipe typed into
 * the test field, the playground:
 *  - shows the committed word, decoder engine, layout, decode latency and the full
 *    candidate ranking with scores (live panel + scrolling log);
 *  - records the trace — raw points (x, y, t), the active layout's per-key geometry,
 *    the candidate ranking and the committed word — into [SwipeMLDataStore]
 *    (source `"playground"`; see [PlaygroundTraceRecorder] for the explicit-session
 *    privacy rationale and duplicate-avoidance vs the gated global collection);
 *  - offers Export (JSON file + ACTION_SEND share sheet, absolute path shown for
 *    `adb pull`) and Clear (playground-only or all trace rows);
 *  - runs RECORDED SESSIONS picked from the Activity dropdown ([SessionActivity]): one prompt
 *    at a time, every press of the session traced by the IME (raw points, key geometry,
 *    thresholds, classification: [tribixbite.cleverkeys.ml.gesture.GestureTraceJson]) with what
 *    the field received, then a per-block summary and a JSON export or copy
 *    ([GestureSessionExport]). The first is the F2 short/long collision protocol (plan §D.4).
 *    Spec: docs/specs/swipe-playground.md § Recorded sessions.
 *
 * Recording is playground-local AND visibility-scoped: debug mode is enabled in
 * [onStart] and disabled in [onStop] (I-1, comprehensive audit 2026-09-06 — the old
 * onCreate/onDestroy binding kept recording alive while the activity was merely
 * backgrounded, persisting swipes typed in OTHER apps). The UI discloses that recorded
 * traces contain the words the user swipes.
 */
class SwipeDebugActivity : Activity() {

    private lateinit var logOutput: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var inputText: EditText
    private lateinit var inputScroll: HorizontalScrollView
    private lateinit var backButton: ImageButton
    private lateinit var copyButton: ImageButton
    private lateinit var clearButton: ImageButton
    private lateinit var saveButton: ImageButton
    private lateinit var resultWord: TextView
    private lateinit var resultMeta: TextView
    private lateinit var candidatesList: TextView
    private lateinit var traceCount: TextView
    private lateinit var exportTracesButton: Button
    private lateinit var clearTracesButton: Button
    private lateinit var activitySpinner: Spinner
    private lateinit var sessionPanel: View
    private lateinit var sessionProgress: TextView
    private lateinit var sessionPrompt: TextView
    private lateinit var sessionStatus: TextView
    private lateinit var sessionUndo: Button
    private lateinit var sessionSkip: Button
    private lateinit var donePanel: View
    private lateinit var doneTitle: TextView
    private lateinit var doneSummary: TextView

    /** Activities in dropdown order (position = ordinal). */
    private val activities = SessionActivity.entries

    /** Set while the dropdown is moved from code, so the move does not start or stop anything. */
    private var spinnerFromCode = false

    /**
     * The press that arrived for the current prompt and is waiting for the field to show what it
     * typed (a word swipe's decode lands asynchronously, after the press). Not kept across a
     * recreation: a press pending during a rotation is dropped.
     */
    private var pending: PendingGesture? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private val finalizeRunnable = Runnable { finalizePending() }

    /** The last word the decoder committed and when (uptime ms), for a result that beats its press. */
    private var lastDecodedWord: Pair<String, Long>? = null

    /** Decodes owed to word presses already recorded by the timeout: never the next prompt's. */
    private val lateDecodes = tribixbite.cleverkeys.ml.gesture.LateDecodeFilter()

    /** SHA-256 of the installed APK, computed once off the main thread for exports. */
    @Volatile private var apkSha256: String? = null

    private class PendingGesture(val gesture: RecordedGesture) {
        var decodedWord: String? = null
        val extras = mutableListOf<JSONObject>()
    }

    private val logBuffer = StringBuilder()

    // DB work (counts, export, clear) off the main thread; single-threaded so the
    // count shown after an export/clear reflects that operation's outcome.
    private val dbExecutor = Executors.newSingleThreadExecutor()

    companion object {
        const val ACTION_DEBUG_LOG = "tribixbite.cleverkeys.DEBUG_LOG"
        const val EXTRA_LOG_MESSAGE = "log_message"
        private const val REQUEST_CREATE_FILE = 1001

        /** A tap, flick or hold types synchronously; this leaves time for the field to update. */
        private const val SETTLE_MS = 300L

        /** After a word's decode result arrives, time for its commit to reach the field. */
        private const val WORD_SETTLE_MS = 150L

        /** A word swipe whose decode result never arrives is recorded with the field as it is. */
        private const val WORD_TIMEOUT_MS = 2500L

        /** A decode result this recent counts for a word press that arrives after it. */
        private const val DECODE_MATCH_WINDOW_MS = 1500L

        /** The log keeps its newest lines within this many characters. */
        private const val MAX_LOG_CHARS = 512_000

        /**
         * The session in progress or finished, kept across activity recreation (rotation) for
         * the life of the process; null in free play. [heldSessionSaved] is true once it was
         * exported or copied, so closing it does not ask first. Leaving the screen frees it when
         * nothing would be lost ([releaseScreen]).
         */
        private var heldSession: GestureSession? = null
        private var heldSessionSaved = false
    }

    /** One recorded press from the IME ([GestureTraceChannel]): kept only inside a session. */
    private val gestureTraceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (GestureTraceChannel.ACTION_GESTURE_TRACE != intent.action) return
            val raw = intent.getStringExtra(GestureTraceChannel.EXTRA_PAYLOAD) ?: return
            try {
                onGestureTrace(JSONObject(raw))
            } catch (e: Exception) {
                appendLog("(malformed gesture trace: ${e.message})\n")
            }
        }
    }

    private val logReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (ACTION_DEBUG_LOG == intent.action) {
                val message = intent.getStringExtra(EXTRA_LOG_MESSAGE)
                if (message != null) {
                    appendLog(message)
                }
            }
        }
    }

    /** One decoded swipe: update the live panel, append the log block, refresh counts. */
    private val swipeResultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (PlaygroundTraceRecorder.ACTION_SWIPE_RESULT != intent.action) return
            val raw = intent.getStringExtra(PlaygroundTraceRecorder.EXTRA_PAYLOAD) ?: return
            try {
                val payload = JSONObject(raw)
                val word = payload.optString("committed_word", "")
                onDecodedWord(word)
                // No word was found (announceEmptyDecode): the panel keeps the last result, and the
                // IME's own log line already says so.
                if (word.isEmpty()) return
                showSwipeResult(payload)
                appendLog(PlaygroundPayload.formatLogBlock(payload))
                refreshTraceCount()
            } catch (e: Exception) {
                appendLog("(malformed playground payload: ${e.message})\n")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.swipe_debug_activity)

        // Find views
        logOutput = findViewById(R.id.log_output)
        logScroll = findViewById(R.id.log_scroll)
        inputText = findViewById(R.id.input_text)
        inputScroll = findViewById(R.id.input_scroll)
        backButton = findViewById(R.id.back_button)
        copyButton = findViewById(R.id.copy_button)
        clearButton = findViewById(R.id.clear_button)
        saveButton = findViewById(R.id.save_button)
        resultWord = findViewById(R.id.result_word)
        resultMeta = findViewById(R.id.result_meta)
        candidatesList = findViewById(R.id.candidates_list)
        traceCount = findViewById(R.id.trace_count)
        exportTracesButton = findViewById(R.id.export_traces_button)
        clearTracesButton = findViewById(R.id.clear_traces_button)
        activitySpinner = findViewById(R.id.activity_spinner)
        sessionPanel = findViewById(R.id.session_panel)
        sessionProgress = findViewById(R.id.session_progress)
        sessionPrompt = findViewById(R.id.session_prompt)
        sessionStatus = findViewById(R.id.session_status)
        sessionUndo = findViewById(R.id.session_undo)
        sessionSkip = findViewById(R.id.session_skip)
        donePanel = findViewById(R.id.session_done_panel)
        doneTitle = findViewById(R.id.session_done_title)
        doneSummary = findViewById(R.id.session_summary)
        setUpSessionControls()

        // Back button closes activity
        backButton.setOnClickListener {
            finish()
        }

        copyButton.setOnClickListener {
            copyLogsToClipboard()
        }

        clearButton.setOnClickListener {
            clearLogs()
        }

        saveButton.setOnClickListener {
            saveLogsToFile()
        }

        exportTracesButton.setOnClickListener {
            exportRecordedTraces()
        }

        clearTracesButton.setOnClickListener {
            confirmClearRecordedTraces()
        }

        // Setup input field with auto-scroll behavior
        inputText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                // Scroll to show cursor position (usually end of text)
                // Use scrollTo with cursor position instead of fullScroll for better control
                inputScroll.post {
                    // Scroll to show end of text when content overflows
                    // When text fits, scrollX=0 (show from start)
                    // When text overflows, scroll to show end
                    val textWidth = inputText.paint.measureText(s?.toString() ?: "")
                    val paddingTotal = inputText.paddingStart + inputText.paddingEnd
                    val scrollX = (textWidth + paddingTotal - inputScroll.width).coerceAtLeast(0f).toInt()
                    inputScroll.scrollTo(scrollX, 0)
                }
            }
        })

        // Request focus for input text and show keyboard
        inputText.requestFocus()
        inputText.isFocusableInTouchMode = true

        // Auto-show keyboard after a slight delay to ensure view is ready
        inputText.postDelayed({
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(inputText, InputMethodManager.SHOW_IMPLICIT)
        }, 200)

        // Prevent log output from stealing focus when scrolling
        logScroll.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        logOutput.isFocusable = false

        registerPlaygroundReceivers()

        appendLog(getString(R.string.swipe_debug_session_intro) + "\n\n")
        refreshTraceCount()
        renderSession()
    }

    override fun onStart() {
        super.onStart()
        // Enable debug mode — this is ALSO the playground-recording switch: the IME only
        // records/broadcasts playground traces while debug mode is on (see
        // PlaygroundTraceRecorder). Bound to onStart/onStop rather than
        // onCreate/onDestroy (I-1): Home-backgrounding STOPS the activity without
        // destroying it, and recording must stop the moment this screen leaves the
        // foreground — a stale flag would otherwise persist swipes typed in other apps.
        setDebugMode(true)
    }

    override fun onStop() {
        super.onStop()
        // Disable debug mode (also stops playground trace recording) as soon as the
        // screen is no longer visible — see onStart.
        setDebugMode(false)
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseScreen()
    }

    /** [onDestroy]'s own part: receivers, pending callbacks and the database worker. */
    private fun releaseScreen() {
        uiHandler.removeCallbacksAndMessages(null)
        // A rotation, or the system reclaiming a screen in the background, keeps the session. Once
        // the user has left, its traces (megabytes, in the keyboard's process) are freed (audit
        // M-18), unless they hold recorded gestures nobody has saved: the dropdown asks before it
        // drops those, and a stray Back must not do it silently.
        val session = heldSession
        if (isFinishing && !isChangingConfigurations && (heldSessionSaved || session == null || session.cursor == 0)) {
            heldSession = null
            heldSessionSaved = false
        }

        // Unregister broadcast receivers
        try {
            unregisterReceiver(logReceiver)
        } catch (e: Exception) {
            // Already unregistered
        }
        try {
            unregisterReceiver(swipeResultReceiver)
        } catch (e: Exception) {
            // Already unregistered
        }
        try {
            unregisterReceiver(gestureTraceReceiver)
        } catch (e: Exception) {
            // Already unregistered
        }
        dbExecutor.shutdown()
    }

    /**
     * Register broadcast receivers: raw pipeline log lines + per-swipe result payloads.
     * A dynamic receiver without protection is reachable by ANY app (I-8), so both are
     * app-private through [PrivateReceivers]: the not-exported flag on API 33+, the app's
     * signature permission below (the flag is ignored on 26–32; review 2026-11-14 M3). The
     * IME (this app) holds the permission, third parties cannot inject log/panel content.
     */
    private fun registerPlaygroundReceivers() {
        PrivateReceivers.register(this, logReceiver, IntentFilter(ACTION_DEBUG_LOG))
        PrivateReceivers.register(this, swipeResultReceiver, IntentFilter(PlaygroundTraceRecorder.ACTION_SWIPE_RESULT))
        PrivateReceivers.register(this, gestureTraceReceiver, IntentFilter(GestureTraceChannel.ACTION_GESTURE_TRACE))
    }

    // SetTextI18n: this is the Swipe Debug Log viewer — raw diagnostic log text,
    // not localized product UI.
    @SuppressLint("SetTextI18n")
    private fun appendLog(message: String) {
        onLiveScreen {
            val restart = logBuffer.isEmpty() // the view still shows its placeholder or banner
            logBuffer.append(message)
            if (logBuffer.length > MAX_LOG_CHARS) {
                // Drop the oldest quarter, so that a long session trims now and then, not per line.
                logBuffer.delete(0, logBuffer.length - MAX_LOG_CHARS * 3 / 4)
                logOutput.text = logBuffer.toString()
            } else if (restart) {
                logOutput.text = message
            } else {
                logOutput.append(message)
            }

            // Auto-scroll to bottom
            logScroll.post {
                logScroll.fullScroll(View.FOCUS_DOWN)
            }
        }
    }

    /** Runs [action] on the main thread, unless the user has left the screen by then. */
    private inline fun onLiveScreen(crossinline action: () -> Unit) {
        runOnUiThread { if (!isDestroyed && !isFinishing) action() }
    }

    private fun clearLogs() {
        logBuffer.setLength(0)
        logOutput.text = getString(R.string.swipe_debug_log_cleared_banner) + "\n"
        Toast.makeText(this, R.string.swipe_debug_toast_logs_cleared, Toast.LENGTH_SHORT).show()
    }

    private fun copyLogsToClipboard() {
        val text = logBuffer.toString()
        // As the session copy: more than one binder transaction carries would be a crash.
        if (text.length > GestureSessionExport.CLIPBOARD_MAX_CHARS) {
            Toast.makeText(this, getString(R.string.debug_session_copy_too_large, text.length * 2 / 1024), Toast.LENGTH_LONG).show()
            return
        }
        val clip = ClipData.newPlainText("Swipe Debug Logs", text)
        // The log quotes typed text: mark it sensitive so clipboard histories (CleverKeys' own
        // included) skip it and Android 13+ hides the preview (review 2026-11-14 M4).
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(clip)
            Toast.makeText(this, R.string.common_copied_to_clipboard, Toast.LENGTH_SHORT).show()
        } catch (e: RuntimeException) {
            // The transaction buffer is shared, so a smaller clip can still be refused.
            Toast.makeText(this, getString(R.string.debug_session_copy_too_large, text.length * 2 / 1024), Toast.LENGTH_LONG).show()
        }
    }

    private fun saveLogsToFile() {
        if (logBuffer.isEmpty()) {
            Toast.makeText(this, R.string.swipe_debug_toast_no_logs, Toast.LENGTH_SHORT).show()
            return
        }

        // Generate default filename with timestamp
        val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        val timestamp = dateFormat.format(Date())
        val filename = "swipe_debug_$timestamp.txt"

        // Open file picker using Storage Access Framework
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, filename)
        }

        try {
            startActivityForResult(intent, REQUEST_CREATE_FILE)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.gif_toast_no_file_picker, Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == REQUEST_CREATE_FILE && resultCode == RESULT_OK) {
            data?.data?.let { uri ->
                writeLogsToUri(uri)
            }
        }
    }

    private fun writeLogsToUri(uri: Uri) {
        try {
            SafOutput.open("the debug log file") { mode -> contentResolver.openOutputStream(uri, mode) }.use { outputStream ->
                OutputStreamWriter(outputStream).use { writer ->
                    writer.write(logBuffer.toString())
                }
            }
            Toast.makeText(this, R.string.swipe_debug_toast_logs_saved, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.swipe_debug_toast_save_failed, errorDetail(e)), Toast.LENGTH_SHORT).show()
        }
    }

    private fun setDebugMode(enabled: Boolean) {
        // Broadcast debug mode state to keyboard service
        val intent = Intent("tribixbite.cleverkeys.SET_DEBUG_MODE").apply {
            setPackage(packageName) // Explicit package for broadcast
            putExtra("debug_enabled", enabled)
        }
        sendBroadcast(intent)
    }

    // ── Swipe Playground: live panel + trace recording controls ──────────────────────

    /** Render one decoded swipe's payload into the panel above the log. */
    // SetTextI18n: internal diagnostic tool, deliberately not localized (see class KDoc).
    @SuppressLint("SetTextI18n")
    private fun showSwipeResult(payload: JSONObject) {
        onLiveScreen {
            resultWord.text = "→ ${payload.optString("committed_word", "?")}"
            resultMeta.text = PlaygroundPayload.formatMeta(payload)
            val candidates = PlaygroundPayload.formatCandidates(payload)
            candidatesList.text = candidates
            candidatesList.visibility = View.VISIBLE
        }
    }

    /** Refresh the "N playground / M total" recorded-trace counter (off-main query). */
    private fun refreshTraceCount() {
        dbExecutor.execute {
            try {
                val store = SwipeMLDataStore.getInstance(applicationContext)
                val playground = store.countBySource(PlaygroundTraceRecorder.SOURCE_PLAYGROUND)
                val total = store.getStatistics().totalCount
                onLiveScreen {
                    traceCount.text = resources.getQuantityString(
                        R.plurals.swipe_debug_trace_count, total, playground, total
                    )
                }
            } catch (e: Exception) {
                onLiveScreen { traceCount.setText(R.string.swipe_debug_trace_count_unavailable) }
            }
        }
    }

    /**
     * Write the full JSON export (ALL recorded traces — playground and global collection,
     * each row tagged with its `collection_source`) to app-external storage, print the
     * absolute path for `adb pull`, and offer the file through the ACTION_SEND share sheet.
     */
    private fun exportRecordedTraces() {
        dbExecutor.execute {
            try {
                val file = SwipeMLDataStore.getInstance(applicationContext).exportToJSON()
                onLiveScreen {
                    appendLog("── EXPORT ──\n${file.absolutePath}\n(adb pull that path, or share below)\n\n")
                    Toast.makeText(this, getString(R.string.swipe_debug_toast_exported, file.name), Toast.LENGTH_SHORT).show()
                    shareExportedFile(file)
                }
            } catch (e: Exception) {
                onLiveScreen {
                    Toast.makeText(this, getString(R.string.common_export_failed_detail, errorDetail(e)), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Hand the export off via the system share sheet (FileProvider content URI). */
    private fun shareExportedFile(file: java.io.File) {
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                this, "$packageName.fileprovider", file
            )
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, file.name))
        } catch (e: Exception) {
            // The file is still on disk at the logged path — sharing is best-effort.
            Toast.makeText(this, getString(R.string.swipe_debug_toast_share_failed, errorDetail(e)), Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Clear recorded traces after confirmation. Two scopes: playground-only (rows this
     * screen recorded) or ALL swipe-ML rows (incl. the gated global collection's).
     */
    private fun confirmClearRecordedTraces() {
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.swipe_debug_clear_traces_title)
            .setMessage(
                getString(
                    R.string.swipe_debug_clear_traces_message,
                    getString(R.string.swipe_debug_clear_traces_playground),
                    getString(R.string.swipe_debug_clear_traces_all)
                )
            )
            .setPositiveButton(R.string.swipe_debug_clear_traces_playground) { _, _ -> clearRecordedTraces(allData = false) }
            .setNegativeButton(R.string.swipe_debug_clear_traces_all) { _, _ -> clearRecordedTraces(allData = true) }
            .setNeutralButton(R.string.common_cancel, null)
            .show()
    }

    private fun clearRecordedTraces(allData: Boolean) {
        dbExecutor.execute {
            try {
                val store = SwipeMLDataStore.getInstance(applicationContext)
                val removed = if (allData) {
                    val count = store.getStatistics().totalCount
                    store.clearAllData()
                    count
                } else {
                    store.deleteBySource(PlaygroundTraceRecorder.SOURCE_PLAYGROUND)
                }
                onLiveScreen {
                    appendLog("── CLEARED $removed trace(s) (${if (allData) "all" else "playground"}) ──\n\n")
                    Toast.makeText(
                        this,
                        resources.getQuantityString(R.plurals.swipe_debug_toast_cleared_traces, removed, removed),
                        Toast.LENGTH_SHORT
                    ).show()
                }
                refreshTraceCount()
            } catch (e: Exception) {
                onLiveScreen {
                    Toast.makeText(this, getString(R.string.swipe_debug_toast_clear_failed, errorDetail(e)), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ── Recorded sessions (docs/specs/swipe-playground.md § Recorded sessions) ───────────────

    private fun setUpSessionControls() {
        val labels = activities.map { getString(activityLabel(it)) }
        // Light text on the screen's dark bars, in the closed spinner and its dropdown alike.
        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, labels) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                super.getView(position, convertView, parent).also { (it as? TextView)?.setTextColor(0xFFFFFFFF.toInt()) }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                super.getDropDownView(position, convertView, parent).also { (it as? TextView)?.setTextColor(0xFFFFFFFF.toInt()) }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        activitySpinner.adapter = adapter
        setSpinnerFromCode(heldSession?.activity ?: SessionActivity.FREE_PLAY)
        activitySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (spinnerFromCode) return
                onActivityChosen(activities[position])
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        sessionUndo.setOnClickListener { undoLast() }
        sessionSkip.setOnClickListener { skipPrompt() }
        findViewById<Button>(R.id.session_abandon).setOnClickListener { confirmAbandon() }
        findViewById<Button>(R.id.session_export).setOnClickListener { exportSession() }
        findViewById<Button>(R.id.session_copy).setOnClickListener { copySession() }
        findViewById<Button>(R.id.session_close).setOnClickListener { closeSession(askFirst = true) }
    }

    private fun activityLabel(a: SessionActivity): Int = when (a) {
        SessionActivity.FREE_PLAY -> R.string.debug_activity_free_play
        SessionActivity.SHORT_LONG_COLLISIONS -> R.string.debug_activity_short_long
    }

    /** Move the dropdown without its listener starting or stopping a session. */
    private fun setSpinnerFromCode(a: SessionActivity) {
        spinnerFromCode = true
        activitySpinner.setSelection(a.ordinal, false)
        // The selection callback is posted; clear the guard after it has run.
        activitySpinner.post { spinnerFromCode = false }
    }

    /** The user picked [chosen] in the dropdown. */
    private fun onActivityChosen(chosen: SessionActivity) {
        val session = heldSession
        when {
            session != null && session.activity == chosen -> return
            // Leaving a running session: the same question as Abandon.
            session != null && !session.isFinished -> {
                setSpinnerFromCode(session.activity)
                confirmAbandon()
            }
            // A finished, unsaved session: ask before replacing it.
            session != null && !heldSessionSaved -> {
                setSpinnerFromCode(session.activity)
                confirmDiscard { switchTo(chosen) }
            }
            else -> switchTo(chosen)
        }
    }

    private fun switchTo(chosen: SessionActivity) {
        dropPending()
        heldSession = null
        heldSessionSaved = false
        if (chosen.recordsSession) startSession(chosen)
        setSpinnerFromCode(chosen)
        renderSession()
    }

    /**
     * Build the prompts from the layout the keyboard shows now (its letters and subkeys, minus
     * slots the user remapped), or the plan's lists when the keyboard is not running.
     */
    private fun startSession(activity: SessionActivity) {
        val customs = tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager.getInstance(applicationContext)
        val layout = CleverKeysService.currentLayoutOrNull()?.let { kd ->
            LayoutDescriptions.describe(kd) { letter, dir ->
                val direction = if (dir == "n") tribixbite.cleverkeys.customization.SwipeDirection.N
                    else tribixbite.cleverkeys.customization.SwipeDirection.NE
                customs.getMapping(letter, direction) != null
            }
        }
        val seed = System.currentTimeMillis() xor System.nanoTime()
        val built = activity.buildPrompts(layout, seed)
        heldSession = GestureSession(activity, built.prompts, seed, built.source, layout?.name, System.currentTimeMillis())
        heldSessionSaved = false
        lateDecodes.reset()
        lastDecodedWord = null
        inputText.setText("")
        appendLog("── SESSION ${activity.id}: ${built.prompts.size} prompts, seed=$seed, prompts from ${built.source.wire}" +
            (layout?.name?.let { " ($it)" } ?: "") + " ──\n")
        if (built.source == PromptSource.FALLBACK) {
            Toast.makeText(this, R.string.debug_session_layout_fallback, Toast.LENGTH_LONG).show()
        }
        if (apkSha256 == null) dbExecutor.execute { apkSha256 = computeApkSha256() }
    }

    /** Show the panel the session's state calls for: none, the prompt, or the summary. */
    private fun renderSession() {
        val session = heldSession
        sessionPanel.visibility = if (session != null && !session.isFinished) View.VISIBLE else View.GONE
        donePanel.visibility = if (session != null && session.isFinished) View.VISIBLE else View.GONE
        if (session == null) return
        if (session.isFinished) {
            doneTitle.setText(
                if (session.status == tribixbite.cleverkeys.ml.gesture.SessionStatus.COMPLETED) R.string.debug_session_done_title
                else R.string.debug_session_abandoned_title
            )
            doneSummary.text = GestureSessionExport.summaryText(session.summary())
            return
        }
        val prompt = session.current ?: return
        sessionProgress.text = getString(R.string.debug_session_progress, prompt.block.id, session.cursor + 1, session.prompts.size)
        sessionPrompt.text = promptText(prompt)
        sessionUndo.isEnabled = session.cursor > 0 || pending != null
        sessionSkip.isEnabled = pending == null
    }

    private fun promptText(p: SessionPrompt): String = when (p.expected) {
        Expectation.SUBKEY -> when {
            p.keyLabel == null && p.direction == "ne" -> getString(R.string.debug_prompt_flick_ne_nokey, p.target)
            p.keyLabel == null -> getString(R.string.debug_prompt_flick_n_nokey, p.target)
            p.direction == "ne" -> getString(R.string.debug_prompt_flick_ne, p.keyLabel, p.target)
            else -> getString(R.string.debug_prompt_flick_n, p.keyLabel, p.target)
        }
        Expectation.WORD -> getString(R.string.debug_prompt_word, p.target)
        Expectation.TAP -> getString(R.string.debug_prompt_tap, p.target, p.context ?: p.target)
        Expectation.POPOVER -> getString(R.string.debug_prompt_hold, p.keyLabel ?: p.target)
    }

    /**
     * A press arrived from the IME. Outside a running session it is ignored (free play keeps
     * nothing). The first press of a prompt waits for the field to settle ([finalizePending]); a
     * further press before that is kept with it as an extra, never as the next prompt's answer.
     */
    private fun onGestureTrace(payload: JSONObject) {
        val session = heldSession ?: return
        if (session.isFinished) return
        pending?.let { it.extras += payload; return }
        val gesture = RecordedGesture.parse(payload)
        val p = PendingGesture(gesture)
        pending = p
        uiHandler.removeCallbacks(finalizeRunnable)
        if (gesture.outcome == GestureOutcome.WORD_SWIPE) {
            val recent = lastDecodedWord?.takeIf { android.os.SystemClock.uptimeMillis() - it.second <= DECODE_MATCH_WINDOW_MS }
            if (recent != null) {
                p.decodedWord = recent.first
                lastDecodedWord = null
                uiHandler.postDelayed(finalizeRunnable, WORD_SETTLE_MS)
            } else {
                uiHandler.postDelayed(finalizeRunnable, WORD_TIMEOUT_MS)
            }
        } else {
            uiHandler.postDelayed(finalizeRunnable, SETTLE_MS)
        }
        sessionStatus.setText(R.string.debug_session_waiting)
        renderSession()
    }

    /**
     * The decoder committed [word] (playground payload): the result of a pending word press.
     * Empty when it found no word, which answers the press all the same (audit L-12).
     */
    private fun onDecodedWord(word: String) {
        // The result of a word press already recorded by WORD_TIMEOUT_MS: drop it, and strip
        // its text from the next record's field (LateDecodeFilter).
        if (heldSession?.isFinished == false && lateDecodes.isLate(word, android.os.SystemClock.uptimeMillis())) {
            appendLog("── late decode \"$word\" (a timed-out press's): not counted for the next prompt ──\n")
            return
        }
        val p = pending
        if (p != null && p.gesture.outcome == GestureOutcome.WORD_SWIPE && p.decodedWord == null) {
            p.decodedWord = word
            uiHandler.removeCallbacks(finalizeRunnable)
            uiHandler.postDelayed(finalizeRunnable, WORD_SETTLE_MS)
        } else {
            lastDecodedWord = word to android.os.SystemClock.uptimeMillis()
        }
    }

    /** Record the pending press with what the field now holds, clear the field, show the next prompt. */
    // SetTextI18n: internal diagnostic tool, deliberately not localized (see class KDoc).
    @SuppressLint("SetTextI18n")
    private fun finalizePending() {
        val p = pending ?: return
        pending = null
        val session = heldSession ?: return
        // A word press recorded without its decode still owes one; when it lands it is not this
        // or the next prompt's (LateDecodeFilter).
        if (p.gesture.outcome == GestureOutcome.WORD_SWIPE && p.decodedWord == null) {
            lateDecodes.pressTimedOut(android.os.SystemClock.uptimeMillis())
        }
        val committed = lateDecodes.stripLateCommit(inputText.text?.toString() ?: "")
        val result = session.record(p.gesture, committed, p.decodedWord?.takeIf { it.isNotEmpty() }, p.extras.toList(), System.currentTimeMillis())
        inputText.setText("")
        if (result != null) {
            sessionStatus.text = getString(
                R.string.debug_session_last,
                result.gesture.outcome?.wire ?: "?",
                result.committed,
                getString(if (result.matched) R.string.debug_session_matched else R.string.debug_session_missed)
            )
            appendLog("── ${session.cursor}/${session.prompts.size} ${session.prompts[session.cursor - 1].block.id} " +
                "${result.gesture.outcome?.wire} \"${result.committed}\" ${if (result.matched) "ok" else "MISS"} " +
                "${"%.1f".format(java.util.Locale.ROOT, result.gesture.distDp)} dp ──\n")
        }
        renderSession()
    }

    /** Forget a pending press (undo, abandon, switching activity) and its scheduled settle. */
    private fun dropPending() {
        uiHandler.removeCallbacks(finalizeRunnable)
        val dropped = pending
        pending = null
        // A dropped word press still gets its decode: owe it, so that it is not taken for the
        // next press's (as finalizePending does for one that timed out).
        if (dropped != null && dropped.gesture.outcome == GestureOutcome.WORD_SWIPE && dropped.decodedWord == null) {
            lateDecodes.pressTimedOut(android.os.SystemClock.uptimeMillis())
        }
    }

    private fun skipPrompt() {
        val session = heldSession ?: return
        if (pending != null) return
        if (session.skip(System.currentTimeMillis())) {
            sessionStatus.setText(R.string.debug_session_skipped)
            renderSession()
        }
    }

    /** Undo the pending press if there is one, else the last recorded or skipped prompt. */
    private fun undoLast() {
        val session = heldSession ?: return
        if (pending != null) {
            dropPending()
        } else if (!session.undo()) {
            return
        }
        // The field is emptied below, and with it whatever an earlier decode typed there.
        lastDecodedWord = null
        lateDecodes.fieldCleared()
        inputText.setText("")
        sessionStatus.setText(R.string.debug_session_hint)
        renderSession()
    }

    private fun confirmAbandon() {
        val session = heldSession ?: return
        if (session.isFinished) return
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.debug_session_abandon_title)
            .setMessage(R.string.debug_session_abandon_message)
            .setPositiveButton(R.string.debug_session_abandon) { _, _ ->
                dropPending()
                session.abandon(System.currentTimeMillis())
                inputText.setText("")
                renderSession()
            }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    private fun confirmDiscard(then: () -> Unit) {
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.debug_session_discard_title)
            .setMessage(R.string.debug_session_discard_message)
            .setPositiveButton(R.string.debug_session_discard_confirm) { _, _ -> then() }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    /** Done on the summary: back to free play (asking first when the session was never saved). */
    private fun closeSession(askFirst: Boolean) {
        if (askFirst && heldSession != null && !heldSessionSaved) {
            confirmDiscard { closeSession(askFirst = false) }
            return
        }
        switchTo(SessionActivity.FREE_PLAY)
    }

    /** Build and device facts for the export header. */
    private fun exportMeta(): GestureSessionExport.Meta {
        val info = packageManager.getPackageInfo(packageName, 0)
        return GestureSessionExport.Meta(
            versionName = info.versionName ?: "",
            versionCode = androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info),
            applicationId = packageName,
            buildType = BuildConfig.BUILD_TYPE,
            localBuild = BuildConfig.ENABLE_VERBOSE_LOGGING,
            apkSha256 = apkSha256 ?: computeApkSha256().also { apkSha256 = it },
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            device = Build.DEVICE,
            androidRelease = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
        )
    }

    /** SHA-256 (hex) of the installed base APK, or null when it cannot be read. */
    private fun computeApkSha256(): String? = try {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        File(applicationInfo.sourceDir).inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        null
    }

    /**
     * Write the session JSON next to the trace exports (getExternalFilesDir/swipe_ml_export/, the
     * FileProvider path the trace export already shares), log the path for `adb pull`, and offer
     * it through the share sheet, as [exportRecordedTraces] does.
     */
    private fun exportSession() {
        val session = heldSession ?: return
        val snapshot = session.snapshot()
        dbExecutor.execute {
            try {
                val json = GestureSessionExport.build(snapshot, exportMeta())
                val dir = File(getExternalFilesDir(null), "swipe_ml_export").apply { mkdirs() }
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val file = File(dir, "gesture_session_${session.activity.id}_$stamp.json")
                file.writeText(json.toString(1), Charsets.UTF_8)
                // The file exists whatever became of the screen; another session is not saved by it.
                runOnUiThread { if (heldSession === session) heldSessionSaved = true }
                onLiveScreen {
                    appendLog("── SESSION EXPORT ──\n${file.absolutePath}\n(adb pull that path, or share below)\n\n")
                    Toast.makeText(this, getString(R.string.debug_session_exported, file.name), Toast.LENGTH_SHORT).show()
                    shareExportedFile(file)
                }
            } catch (e: Exception) {
                onLiveScreen {
                    Toast.makeText(this, getString(R.string.common_export_failed_detail, errorDetail(e)), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * Copy the session JSON (compact) to the clipboard. A clip travels through one binder
     * transaction (about 1 MB), so past [GestureSessionExport.CLIPBOARD_MAX_CHARS] it is refused
     * with the size and Export file is the way out.
     */
    private fun copySession() {
        val session = heldSession ?: return
        val snapshot = session.snapshot()
        dbExecutor.execute {
            val text = try {
                GestureSessionExport.build(snapshot, exportMeta()).toString()
            } catch (e: Exception) {
                onLiveScreen {
                    Toast.makeText(this, getString(R.string.common_export_failed_detail, errorDetail(e)), Toast.LENGTH_LONG).show()
                }
                return@execute
            }
            onLiveScreen {
                if (text.length > GestureSessionExport.CLIPBOARD_MAX_CHARS) {
                    Toast.makeText(this, getString(R.string.debug_session_copy_too_large, text.length * 2 / 1024), Toast.LENGTH_LONG).show()
                    return@onLiveScreen
                }
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText("CleverKeys gesture session", text)
                // As the log copy: kept out of clipboard histories (CleverKeys' own included).
                clip.description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
                clipboard.setPrimaryClip(clip)
                if (heldSession === session) heldSessionSaved = true
                Toast.makeText(this, R.string.debug_session_copied, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** A failure's message for a toast, or the localized "Unknown error" when it has none. */
    private fun errorDetail(e: Exception): String = e.message ?: getString(R.string.common_unknown_error)
}
