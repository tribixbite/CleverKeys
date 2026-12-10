package tribixbite.cleverkeys

import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.inputmethodservice.AbstractInputMethodService
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.testsupport.FrameworkStubBodies

/**
 * A real [CleverKeysService] on the JVM mock tier, for tests of the service's OWN lines: the
 * lifecycle overrides (`onStartInputView`, `onFinishInputView`, `onWindowHidden`, `onDestroy`,
 * `onComputeInsets`) and the tile entry points, which until now were pinned only by source scans
 * (docs/audit/2026-12-09-test-coverage-gaps.md).
 *
 * How it works:
 *  - [installFramework] (from `@BeforeClass`) gives the android.jar stubs of the service's
 *    superclasses working bodies ([FrameworkStubBodies]): the constructor then runs for real, so
 *    the field initialisers build the production state machines (minimizer, tile session, rotation
 *    guards) with the production lambdas; framework methods answer defaults unless a test answers
 *    them ([isInputViewShown], [inputConnection], [editorInfo]) and are recorded (`requestHideSelf`,
 *    `requestShowSelf`, `unregisterReceiver`). [uninstallFramework] (from `@AfterClass`) restores them.
 *  - the collaborators `onCreate` would build (keyboard view, suggestion handler, coordinators,
 *    handler, …) are relaxed MockK mocks set into the service's fields; [set] swaps any of them.
 *  - [handler] runs nothing: posted runnables are kept in [posted] for the test to run.
 *
 * `Log` is mocked statically (the verbose-build tile log calls it).
 */
internal class ImeServiceHarness {

    val keyboardView: Keyboard2View = mockk(relaxed = true)
    val suggestionHandler: SuggestionHandler = mockk(relaxed = true)
    val suggestionBar: SuggestionBar = mockk(relaxed = true)
    val inputCoordinator: InputCoordinator = mockk(relaxed = true)
    val contextTracker: PredictionContextTracker = mockk(relaxed = true)
    val keyEventHandler: KeyEventHandler = mockk(relaxed = true)
    val receiver: KeyboardReceiver = mockk(relaxed = true)
    val resources: Resources = mockk(relaxed = true)
    val handler: Handler = mockk(relaxed = true)

    /** Runnables given to [handler] (`post` / `postDelayed`), in order; none has run. */
    val posted = mutableListOf<Runnable>()

    /** What `isInputViewShown()` answers. */
    var isInputViewShown = false

    /** What `getCurrentInputConnection()` answers. */
    var inputConnection: InputConnection? = null

    /** What `getCurrentInputEditorInfo()` answers (and `getCurrentInputStarted()` is true while set). */
    var editorInfo: EditorInfo? = null

    val service: CleverKeysService

    init {
        mockkStatic(Log::class)
        every { Log.v(any(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0

        every { handler.post(any()) } answers { posted += firstArg<Runnable>(); true }
        every { handler.postDelayed(any(), any()) } answers { posted += firstArg<Runnable>(); true }
        every { handler.removeCallbacks(any()) } answers { posted.remove(firstArg<Runnable>()) }

        FrameworkStubBodies.clear()
        FrameworkStubBodies.answer("isInputViewShown") { _, _ -> isInputViewShown }
        FrameworkStubBodies.answer("getCurrentInputConnection") { _, _ -> inputConnection }
        FrameworkStubBodies.answer("getCurrentInputEditorInfo") { _, _ -> editorInfo }
        FrameworkStubBodies.answer("getCurrentInputStarted") { _, _ -> editorInfo != null }
        FrameworkStubBodies.answer("getResources") { _, _ -> resources }
        FrameworkStubBodies.answer("getPackageName") { _, _ -> "tribixbite.cleverkeys" }

        // Per harness, not per class: an unmockkAll() of an earlier test may have reverted them.
        installFramework()
        service = CleverKeysService()
        set("_keyboardView", keyboardView)
        set("_suggestionHandler", suggestionHandler)
        set("_suggestionBar", suggestionBar)
        set("_inputCoordinator", inputCoordinator)
        set("_contextTracker", contextTracker)
        set("_keyeventhandler", keyEventHandler)
        set("_receiver", receiver)
        set("_handler", handler)
        set("_config", ObjenesisStd().newInstance(Config::class.java))
    }

    /** Sets the service's private field [name] (also a `val`: its initialiser already ran). */
    fun set(name: String, value: Any?) {
        field(name).set(service, value)
    }

    /** Reads the service's private field [name]. */
    @Suppress("UNCHECKED_CAST")
    fun <T> get(name: String): T = field(name).get(service) as T

    private fun field(name: String) = CleverKeysService::class.java.getDeclaredField(name).apply { isAccessible = true }

    /** Runs and forgets the runnables posted so far (not the ones they post). */
    fun runPosted() {
        val now = posted.toList()
        posted.clear()
        now.forEach { it.run() }
    }

    companion object {
        /** The superclasses whose stub bodies stand in the way of the service's own code. */
        private val FRAMEWORK: List<Class<*>> = listOf(
            Context::class.java,
            ContextWrapper::class.java,
            Service::class.java,
            AbstractInputMethodService::class.java,
            InputMethodService::class.java,
        )

        /** Call from `@BeforeClass`. */
        fun installFramework() {
            FrameworkStubBodies.install(FRAMEWORK)
            // `_touchableRect = Rect()` in the service's initialisers; Rect's methods stay stubs.
            FrameworkStubBodies.install(listOf(android.graphics.Rect::class.java), delegateMethods = false)
        }

        /** Call from `@AfterClass`, after `unmockkAll()`. */
        fun uninstallFramework() = FrameworkStubBodies.uninstall()

        /** An editor of [inputType] in [packageName] (EditorInfo's stub constructor throws). */
        fun editor(
            inputType: Int = InputType.TYPE_CLASS_TEXT,
            packageName: String = "com.example.notes",
            fieldId: Int = 1,
        ): EditorInfo = ObjenesisStd().newInstance(EditorInfo::class.java).apply {
            this.inputType = inputType
            this.packageName = packageName
            this.fieldId = fieldId
        }
    }
}

/** A view mock for input-view plumbing (parent-less, so `setInputView` detaches nothing). */
internal fun detachedViewMock(): View = mockk<View>(relaxed = true).also { every { it.parent } returns null }
