package tribixbite.cleverkeys

import android.widget.Toast
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.ml.gesture.GestureOutcome
import tribixbite.cleverkeys.ml.gesture.GestureSession
import tribixbite.cleverkeys.ml.gesture.GestureSessionExport
import tribixbite.cleverkeys.ml.gesture.LateDecodeFilter
import tribixbite.cleverkeys.ml.gesture.RecordedGesture

/**
 * Pins v1.1.81's "Swipe Debug tool redesigned with copy/save actions" — the toolbar of
 * [SwipeDebugActivity] (the Swipe Playground) and what its two export actions do.
 *
 * What is pinned **behaviourally** ([saveRefusesToOpenAPickerWithNothingToSave],
 * [saveProceedsOnceThereIsSomethingToSave]): the Save action is guarded on log content, so
 * an empty session tells the user "No logs to save" (`R.string.swipe_debug_toast_no_logs`)
 * instead of opening an empty document picker, and a non-empty session does not take that
 * branch.
 *
 * What is pinned at **source/resource level** ([toolbarOffersCopyClearAndSave],
 * [copyPutsTheWholeBufferOnTheClipboard], [saveUsesTheStorageAccessFramework]): the button
 * ids and their handlers, the clipboard payload, and the SAF intent shape. Those paths call
 * `getSystemService` / construct an `Intent` on a live Activity, and both are android.jar
 * stubs that throw `RuntimeException("Stub!")` off-device — there is no JVM tier that can
 * execute them. The activity is final, so a MockK proxy would intercept the private methods
 * rather than run them; the object below is therefore constructed WITHOUT MockK (Objenesis,
 * no constructor) so the real method bodies execute.
 *
 * Mock tier: `Activity`/`Toast` must resolve from android.jar. Run with
 * `scripts/gradle-guard.sh runMockTests -PtestClass=SwipeDebugActionsTest`.
 */
class SwipeDebugActionsTest {

    private val activityClass = SwipeDebugActivity::class.java
    private lateinit var activity: SwipeDebugActivity

    @Before
    fun setUp() {
        mockkStatic(Toast::class)
        every { Toast.makeText(any(), any<CharSequence>(), any()) } returns mockk(relaxed = true)
        // The activity's toasts are string resources (localized), shown via the @StringRes
        // overload — which resolves the text on the device, so no Resources are touched here.
        every { Toast.makeText(any(), any<Int>(), any()) } returns mockk(relaxed = true)
        // No constructor: Activity's android.jar stub ctor throws. Objenesis leaves every
        // field null, so the one field the tested path reads is set explicitly below.
        activity = ObjenesisStd().newInstance(activityClass)
    }

    @After
    fun tearDown() {
        for (saved in listOf("heldSession" to null, "heldSessionSaved" to false)) field(saved.first).set(activity, saved.second)
        unmockkAll()
    }

    private fun setLogBuffer(content: String) {
        activityClass.getDeclaredField("logBuffer").apply { isAccessible = true }
            .set(activity, StringBuilder(content))
    }

    private fun invokeSaveLogsToFile(): Throwable? = try {
        activityClass.getDeclaredMethod("saveLogsToFile").apply { isAccessible = true }.invoke(activity)
        null
    } catch (e: java.lang.reflect.InvocationTargetException) {
        e.cause
    }

    // =========================================================================
    // Save action — the content guard
    // =========================================================================

    @Test
    fun saveRefusesToOpenAPickerWithNothingToSave() {
        setLogBuffer("")

        val thrown = invokeSaveLogsToFile()

        assertWithMessage("an empty session must return before touching the framework")
            .that(thrown).isNull()
        verify(exactly = 1) {
            Toast.makeText(any(), R.string.swipe_debug_toast_no_logs, Toast.LENGTH_SHORT)
        }
    }

    @Test
    fun saveProceedsOnceThereIsSomethingToSave() {
        setLogBuffer("=== Swipe Playground Session Started ===\n")

        // The method continues past the guard into `Intent(ACTION_CREATE_DOCUMENT)`, which an
        // android.jar stub cannot construct off-device; whatever that raises is swallowed
        // here, because the assertion is about which BRANCH ran, not about the framework.
        invokeSaveLogsToFile()

        // A non-empty buffer must NOT take the "nothing to save" branch.
        verify(exactly = 0) {
            Toast.makeText(any(), R.string.swipe_debug_toast_no_logs, Toast.LENGTH_SHORT)
        }
    }

    // =========================================================================
    // The redesigned toolbar
    // =========================================================================

    private val layout: String by lazy {
        val file = File("res/layout/swipe_debug_activity.xml")
        check(file.isFile) { "${file.path} not found — run with the project root as CWD." }
        file.readText()
    }

    private val source: String by lazy {
        val file = File("src/main/kotlin/tribixbite/cleverkeys/activities/SwipeDebugActivity.kt")
        check(file.isFile) { "${file.path} not found — run with the project root as CWD." }
        file.readText()
    }

    @Test
    fun toolbarOffersCopyClearAndSave() {
        for (id in listOf("back_button", "copy_button", "clear_button", "save_button")) {
            assertWithMessage("the redesigned toolbar must still declare @id/$id")
                .that(layout).contains("android:id=\"@+id/$id\"")
        }
        // Icon-only buttons: without a contentDescription they are unusable with TalkBack.
        for (description in listOf("debug_back", "debug_save_to_file", "debug_copy_to_clipboard", "debug_clear_logs")) {
            assertWithMessage("the toolbar icon for $description must stay described")
                .that(layout).contains("android:contentDescription=\"@string/$description\"")
        }
        val strings = File("res/values/strings.xml").readText()
        for (name in listOf("debug_back", "debug_save_to_file", "debug_copy_to_clipboard", "debug_clear_logs")) {
            assertWithMessage("the toolbar description string must exist: $name")
                .that(strings).contains("<string name=\"$name\"")
        }

        // Each toolbar affordance must be wired to its action — an unwired button is the
        // exact regression this row's claim is about.
        for ((button, handler) in mapOf(
            "copyButton" to "copyLogsToClipboard()",
            "clearButton" to "clearLogs()",
            "saveButton" to "saveLogsToFile()",
        )) {
            val wiring = Regex(
                """${Regex.escape(button)}\.setOnClickListener\s*\{\s*${Regex.escape(handler)}"""
            )
            assertWithMessage("$button must invoke $handler")
                .that(wiring.containsMatchIn(source)).isTrue()
        }
    }

    @Test
    fun copyPutsTheWholeBufferOnTheClipboard() {
        val body = Regex("""private fun copyLogsToClipboard\(\)\s*\{([\s\S]*?)\n    }""").find(source)
            ?.groupValues?.get(1)
            ?: throw AssertionError("SwipeDebugActivity no longer declares copyLogsToClipboard()")
        assertWithMessage("copy must take the full accumulated log, not the visible TextView")
            .that(body).contains("logBuffer.toString()")
        assertWithMessage("the clip must be labelled so the clipboard panel shows what it is")
            .that(body).contains("ClipData.newPlainText(\"Swipe Debug Logs\"")
        assertWithMessage("the clip must actually reach the system clipboard")
            .that(body).contains("setPrimaryClip(clip)")
    }

    @Test
    fun saveUsesTheStorageAccessFramework() {
        val body = Regex("""private fun saveLogsToFile\(\)\s*\{([\s\S]*?)\n    }""").find(source)
            ?.groupValues?.get(1)
            ?: throw AssertionError("SwipeDebugActivity no longer declares saveLogsToFile()")
        assertWithMessage("save must let the user choose the destination (SAF), not write blind")
            .that(body).contains("Intent.ACTION_CREATE_DOCUMENT")
        assertWithMessage("the picker must only offer openable destinations")
            .that(body).contains("Intent.CATEGORY_OPENABLE")
        assertWithMessage("debug logs are plain text")
            .that(body).contains("\"text/plain\"")
        assertWithMessage("the picker must be pre-named swipe_debug_<timestamp>.txt")
            .that(body).contains("\"swipe_debug_\$timestamp.txt\"")
        assertWithMessage("EXTRA_TITLE is what pre-names the document")
            .that(body).contains("Intent.EXTRA_TITLE")
    }

    // =========================================================================
    // Undo during a recorded session (audit H-31)
    // =========================================================================

    private fun field(name: String) = activityClass.getDeclaredField(name).apply { isAccessible = true }

    private fun call(name: String, vararg args: Any) {
        val method = activityClass.declaredMethods.single { it.name == name }.apply { isAccessible = true }
        try {
            method.invoke(activity, *args)
        } catch (e: java.lang.reflect.InvocationTargetException) {
            // onDecodedWord's late branch ends in appendLog -> runOnUiThread, an android.jar stub.
            if (e.cause?.message != "Stub!") throw e
        }
    }

    /** A running session with [pendingWord]'s press waiting for its decode, or no pending press. */
    private fun startRecordedSession(pendingWordPress: Boolean) {
        val session = mockk<GestureSession>(relaxed = true)
        every { session.isFinished } returns false
        every { session.current } returns null // renderSession then stops before the prompt views
        every { session.undo() } returns true
        field("heldSession").set(activity, session)
        field("lateDecodes").set(activity, LateDecodeFilter())
        field("uiHandler").set(activity, mockk<android.os.Handler>(relaxed = true))
        for (view in listOf("sessionPanel", "donePanel")) field(view).set(activity, mockk<android.view.View>(relaxed = true))
        field("sessionStatus").set(activity, mockk<android.widget.TextView>(relaxed = true))
        field("inputText").set(activity, mockk<android.widget.EditText>(relaxed = true))
        if (pendingWordPress) {
            val gesture = RecordedGesture(org.json.JSONObject(), GestureOutcome.WORD_SWIPE, null, 0.0)
            val pendingClass = Class.forName("${activityClass.name}\$PendingGesture")
            val pending = pendingClass.declaredConstructors.first().apply { isAccessible = true }.newInstance(gesture)
            field("pending").set(activity, pending)
        }
    }

    @Test
    fun undoingAWordPressBeforeItsDecodeLandsKeepsTheDecodeOutOfTheNextPrompt() {
        startRecordedSession(pendingWordPress = true)

        call("undoLast")
        call("onDecodedWord", "hello") // the undone press's result

        assertWithMessage("the undone press's decode must not wait for the next press")
            .that(field("lastDecodedWord").get(activity)).isNull()
    }

    @Test
    fun undoForgetsADecodeThatWasWaitingForItsPress() {
        startRecordedSession(pendingWordPress = false)
        call("onDecodedWord", "hello")
        assertWithMessage("a decode that beat its press waits").that(field("lastDecodedWord").get(activity)).isNotNull()

        call("undoLast")

        assertWithMessage("undo cleared the field, so the word is gone with it")
            .that(field("lastDecodedWord").get(activity)).isNull()
    }

    /**
     * A press waiting for its word whose decode found none (L-12): the empty result answers it.
     * It is recorded without a word, and nothing is owed that would swallow the next one.
     */
    @Test
    fun anEmptyDecodeAnswersThePressThatWaitsForIt() {
        startRecordedSession(pendingWordPress = true)
        val session = field("heldSession").get(activity) as GestureSession
        every { session.record(any(), any(), any(), any(), any()) } returns null

        call("onDecodedWord", "")
        call("finalizePending")

        verify(exactly = 1) { session.record(any(), any(), isNull(), any(), any()) }
        call("onDecodedWord", "hello")
        assertWithMessage("the next press's word is kept for it")
            .that((field("lastDecodedWord").get(activity) as Pair<*, *>).first).isEqualTo("hello")
    }

    // =========================================================================
    // Copy, export and teardown (audit M-18)
    // =========================================================================

    /** The activity as a spy: its own code runs, the framework calls it makes are answered here. */
    private fun spiedActivity(): SwipeDebugActivity {
        activity = spyk(activity, recordPrivateCalls = true)
        every { activity.getString(any()) } returns "text"
        every { activity.getString(any(), *anyVararg()) } answers { "string ${firstArg<Int>()}" }
        every { activity.runOnUiThread(any()) } answers { firstArg<Runnable>().run() }
        every { activity.isDestroyed } returns false
        every { activity.isFinishing } returns false
        every { activity.isChangingConfigurations } returns false
        return activity
    }

    @Test
    fun copyLogsRefusesOversizedBufferWithoutCallingClipboard() {
        spiedActivity()
        val clipboard = mockk<android.content.ClipboardManager>(relaxed = true)
        every { activity.getSystemService(any<String>()) } returns clipboard
        setLogBuffer("x".repeat(GestureSessionExport.CLIPBOARD_MAX_CHARS + 1))

        call("copyLogsToClipboard")

        verify(exactly = 0) { activity.getSystemService(any<String>()) }
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        verify(exactly = 1) {
            Toast.makeText(any(), "string ${R.string.debug_session_copy_too_large}", any())
        }
    }

    @Test
    fun onDestroyClearsHeldSessionOnFinishAndKeepsOnConfigChange() {
        val executor = mockk<java.util.concurrent.ExecutorService>(relaxed = true)
        val handler = mockk<android.os.Handler>(relaxed = true)
        fun destroy(finishing: Boolean, saved: Boolean = true) {
            spiedActivity()
            every { activity.isFinishing } returns finishing
            every { activity.isChangingConfigurations } returns !finishing
            val session = mockk<GestureSession>(relaxed = true)
            every { session.cursor } returns 12
            field("heldSession").set(activity, session)
            field("heldSessionSaved").set(activity, saved)
            field("uiHandler").set(activity, handler)
            field("dbExecutor").set(activity, executor)
            call("releaseScreen")
        }

        destroy(finishing = false)
        assertWithMessage("a rotation keeps the session").that(field("heldSession").get(activity)).isNotNull()
        assertThat(field("heldSessionSaved").get(activity)).isEqualTo(true)

        destroy(finishing = true)
        assertWithMessage("leaving the screen frees an exported session").that(field("heldSession").get(activity)).isNull()
        assertThat(field("heldSessionSaved").get(activity)).isEqualTo(false)

        destroy(finishing = true, saved = false)
        assertWithMessage("a stray Back does not throw away recorded gestures nobody saved")
            .that(field("heldSession").get(activity)).isNotNull()

        verify(exactly = 3) { handler.removeCallbacksAndMessages(null) }
        verify(exactly = 3) { executor.shutdown() }
    }

    @Test
    fun exportIdentityCheckIncrementalAppendAndLifecycleGuards() {
        spiedActivity()
        val output = mockk<android.widget.TextView>(relaxed = true)
        field("logOutput").set(activity, output)
        field("logScroll").set(activity, mockk<android.widget.ScrollView>(relaxed = true))

        // A line is appended to the view, not re-rendered with everything before it.
        setLogBuffer("old\n")
        call("appendLog", "new\n")
        verify(exactly = 1) { output.append("new\n") }
        verify(exactly = 0) { output.setText(any<CharSequence>()) }
        assertThat(field("logBuffer").get(activity).toString()).isEqualTo("old\nnew\n")

        // A long session does not grow without bound.
        repeat(6) { call("appendLog", "y".repeat(100_000)) }
        assertThat((field("logBuffer").get(activity) as StringBuilder).length).isAtMost(512_000)

        // Export finishes after the user started another session: that one is still unsaved.
        val tasks = ArrayList<Runnable>()
        val executor = mockk<java.util.concurrent.ExecutorService>(relaxed = true)
        every { executor.execute(any()) } answers { tasks += firstArg<Runnable>() }
        field("dbExecutor").set(activity, executor)
        val dir = java.nio.file.Files.createTempDirectory("ck-export").toFile()
        every { activity.getExternalFilesDir(any()) } returns dir
        every { activity["exportMeta"]() } returns mockk<GestureSessionExport.Meta>(relaxed = true)
        every { activity["shareExportedFile"](any<File>()) } returns Unit
        mockkObject(GestureSessionExport)
        val exported = slot<GestureSession>()
        every { GestureSessionExport.build(capture(exported), any()) } returns org.json.JSONObject()
        fun session() = GestureSession(
            tribixbite.cleverkeys.ml.gesture.SessionActivity.SHORT_LONG_COLLISIONS,
            tribixbite.cleverkeys.ml.gesture.CollisionPrompts.build(null, 1L).prompts.take(3), 1L,
            tribixbite.cleverkeys.ml.gesture.PromptSource.FALLBACK, null, 0L
        )
        try {
            val first = session()
            field("heldSession").set(activity, first)
            field("heldSessionSaved").set(activity, false)
            call("exportSession")
            first.skip(5L)
            field("heldSession").set(activity, session())
            tasks.single().run()
            assertWithMessage("the export holds the session as it was at the tap").that(exported.captured.cursor).isEqualTo(0)
            assertWithMessage("the new session was not exported").that(field("heldSessionSaved").get(activity)).isEqualTo(false)

            // Nothing touches the views of a screen that is gone.
            tasks.clear()
            call("exportSession")
            every { activity.isDestroyed } returns true
            tasks.single().run()
            assertWithMessage("the file was written, so the session is saved").that(field("heldSessionSaved").get(activity)).isEqualTo(true)
            verify(exactly = 1) { activity["shareExportedFile"](any<File>()) }
        } finally {
            dir.deleteRecursively()
        }
    }
}
