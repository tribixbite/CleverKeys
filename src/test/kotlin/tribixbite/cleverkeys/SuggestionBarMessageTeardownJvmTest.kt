package tribixbite.cleverkeys

import android.os.Handler
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RelativeLayout
import android.widget.TextView
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.spyk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd

/**
 * Note10+ r18 (bf5d090b4, 2026-11-26): a bar message ("Added “X” to dictionary") shown over an
 * EMPTY bar stayed on screen for minutes. When it ended, the bar was set to the empty list it
 * already held, the identical-content skip in `setSuggestionsWithScores` returned before the
 * rebind, and the message view was never removed.
 *
 * The real-view proof is the instrumented `SuggestionBarMessageTeardownTest`, which until now was
 * the only behavioural pin (plus a source scan in `CoreImeHygieneDriftTest`), so nothing in the
 * JVM tiers failed when the fix was taken out. This is the JVM counterpart: the bar's own code
 * runs (`showTemporaryMessage`, `dismissTemporaryMessage`, `clearSuggestions`,
 * `setSuggestionsWithScores`, the rebind and `reconcileChildren`) on an Objenesis instance whose
 * child list is kept by the test.
 *
 * One stand-in, stated plainly: android.jar's `TextView` constructor is `Stub!` on the JVM, so
 * `showMessage` stops where it builds the message view, AFTER it has put the bar in its message
 * state and emptied it. [showMessageOverTheBar] lets it run to that point and adds the view it
 * could not build to the child list. Everything asserted afterwards is the bar's doing.
 */
class SuggestionBarMessageTeardownJvmTest {

    private lateinit var bar: SuggestionBar

    /** The bar's child views, as the `LinearLayout` would hold them. */
    private val children = mutableListOf<View>()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0

        bar = spyk(ObjenesisStd().newInstance(SuggestionBar::class.java))
        // Objenesis skips the initializers: restore what a constructed bar starts with.
        for (list in listOf("currentSuggestions", "currentScores", "currentMetas", "suggestionViews", "dividerViews", "spacerViews")) {
            bar.setField(list, mutableListOf<Any>())
        }
        bar.setField("currentHighlightIndex", 0)
        bar.setField("alwaysVisible", true)
        bar.setField("mainHandler", mockk<Handler>(relaxed = true))

        // The ViewGroup surface the bar's code calls, over [children].
        every { bar.context } returns mockk(relaxed = true)
        every { bar.parent } returns null
        every { bar.visibility = any() } just runs
        every { bar.childCount } answers { children.size }
        every { bar.getChildAt(any()) } answers { children.getOrNull(firstArg()) }
        every { bar.indexOfChild(any()) } answers { children.indexOf(firstArg<View>()) }
        every { bar.addView(any<View>()) } answers { children.add(firstArg()); Unit }
        every { bar.addView(any<View>(), any<Int>()) } answers { children.add(secondArg(), firstArg()) }
        every { bar.removeView(any()) } answers { children.remove(firstArg<View>()); Unit }
        every { bar.removeViewAt(any()) } answers { children.removeAt(firstArg()); Unit }
        every { bar.removeAllViews() } answers { children.clear() }
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun `a new field drops a message shown over an empty bar`() {
        showMessageOverTheBar("Added “git” to dictionary")

        // CleverKeysService.onStartInputView for another field.
        if (bar.dismissTemporaryMessage()) bar.clearSuggestions()

        assertWithMessage("the message is over").that(bar.isShowingMessage()).isFalse()
        assertWithMessage("the bar's children after the field change (the message view must be gone)")
            .that(children).isEmpty()
    }

    @Test
    fun `a message that ends by setting the empty list the bar already held leaves the bar`() {
        showMessageOverTheBar("Added “git” to dictionary")

        // What the timeout's restore and the undo tap do: end the message, set the saved (empty) list.
        bar.dismissTemporaryMessage()
        bar.setSuggestionsWithScores(emptyList(), emptyList())

        assertWithMessage("the bar's children after the message ended (the message view must be gone)")
            .that(children).isEmpty()
    }

    @Test
    fun `a message refuses a prediction while it shows and the bar is cleared once it is dismissed`() {
        showMessageOverTheBar("Already in dictionary")
        val message = children.single()

        bar.clearSuggestions() // a cursor sync while the message shows: it must stay
        assertWithMessage("the message stays while it shows").that(children).containsExactly(message)

        bar.dismissTemporaryMessage()
        bar.clearSuggestions()
        assertWithMessage("cleared after the dismissal").that(children).isEmpty()
    }

    @Test
    fun `typing ends a plain message at once so the bar takes predictions again`() {
        // Change audit 2026-12-18, finding 5: "No word found for that swipe" is a plain message,
        // which dismissUndoableMessage (typing's old call) left on screen for its 2 s.
        showMessageOverTheBar("No word found for that swipe")

        assertWithMessage("an undoable-only dismissal leaves a plain message")
            .that(bar.dismissUndoableMessage()).isFalse()
        assertWithMessage("typing's dismissal ends it").that(bar.dismissMessageOnInput()).isTrue()

        assertWithMessage("the message is over").that(bar.isShowingMessage()).isFalse()
        assertWithMessage("the bar's children once typing ended the message (the message view must be gone)")
            .that(children).isEmpty()
        assertWithMessage("nothing left to dismiss").that(bar.dismissMessageOnInput()).isFalse()
    }

    @Test
    fun `an identical empty list leaves children that are no message alone`() {
        // Inline autofill chips sit on the bar outside the suggestion pools too, and an empty
        // prediction post must not wipe them: the skip still applies when no message was shown.
        val chips = mockk<View>()
        children += chips

        bar.setSuggestions(emptyList())

        assertWithMessage("the autofill chips after an identical (empty) prediction post")
            .that(children).containsExactly(chips)
    }

    // ── messages over suggestions (audit 2026-12-24, M-10) ──────────────────────────────

    /** The bar's own `savedSuggestions` came back on the first key typed after a plain message. */
    @Test
    fun dismissMessageOnInputDoesNotResurrectSavedSuggestionsFromPlainMessage() {
        seedList("currentSuggestions", "stale", "older")
        seedList("currentScores", 9, 5)
        bar.setField("currentTypedWord", "stal")
        showMessageOverTheBar("Language: English", clearAfter = false)
        val shown = mutableListOf<List<String>?>()
        every { bar.setSuggestionsWithScores(any(), any(), any(), any(), any()) } answers { shown += firstArg<List<String>?>() }

        assertWithMessage("a message was dismissed").that(bar.dismissMessageOnInput()).isTrue()

        assertWithMessage("what the bar was given when typing ended the message")
            .that(shown).containsExactly(emptyList<String>())
        assertSavedStateCleared()
    }

    /** The timeout still puts the slate back: only input makes it stale. */
    @Test
    fun aPlainMessageThatTimesOutStillRestoresItsSlate() {
        seedList("currentSuggestions", "kept")
        showMessageOverTheBar("Language: English", clearAfter = false)
        val shown = mutableListOf<List<String>?>()
        every { bar.setSuggestionsWithScores(any(), any(), any(), any(), any()) } answers { shown += firstArg<List<String>?>() }

        SuggestionBar::class.java.getDeclaredMethod("endMessageAndRestore").apply { isAccessible = true }.invoke(bar)

        assertWithMessage("the slate after the timeout").that(shown).containsExactly(listOf("kept"))
    }

    @Test
    fun clearSavedSuggestionsResetsHighlightAndTypedWord() {
        seedSavedState()
        bar.clearSavedSuggestions()
        assertSavedStateCleared()
    }

    @Test
    fun aMessageThatClearsAfterForgetsTheWholeSavedState() {
        seedSavedState()
        showMessageOverTheBar("Added “git” to dictionary", clearAfter = true)
        assertSavedStateCleared()
    }

    /** A message replaces the emoji-search status; a later `clearEmojiSearchStatus` must not wipe it. */
    @Test
    fun aMessageOverTheEmojiSearchStatusEndsThatMode() {
        bar.setField("isInEmojiSearchMode", true)
        showMessageOverTheBar("Already in dictionary")
        val message = children.single()

        bar.clearEmojiSearchStatus()

        assertWithMessage("the message stays on the bar").that(children).containsExactly(message)
    }

    // ── autofill chips over the password UI (audit 2026-12-24, H-8) ─────────────────────

    @Test
    fun emptyResponseInPasswordModeRestoresPasswordContainerAndZeroPadding() {
        val container = passwordFieldWithChips()

        bar.setInlineAutofillView(null)

        assertWithMessage("the password UI is back").that(children).containsExactly(container)
        assertWithMessage("password mode uses the full bar height").that(paddings.last()).isEqualTo(listOf(0, 0, 0, 0))
    }

    /** Chrome restarts input for the next password field without finishing the old one's view. */
    @Test
    fun passwordToPasswordTransitionClearsInlineAutofillAndRestoresEyeToggle() {
        val container = passwordFieldWithChips()

        bar.setPasswordMode(true)

        assertWithMessage("the old field's chips are gone, the eye toggle's container is back")
            .that(children).containsExactly(container)
        assertWithMessage("still the full bar height").that(paddings.last()).isEqualTo(listOf(0, 0, 0, 0))
    }

    /** The keyboard opens and collapses the strip on this (predictions off). */
    @Test
    fun theChipsLeavingAreAnnouncedOnceWhicheverWayTheyLeave() {
        for (leave in listOf<Pair<String, () -> Unit>>(
            "an empty response" to { bar.setInlineAutofillView(null) },
            "the next password field" to { bar.setPasswordMode(true) },
        )) {
            children.clear()
            passwordFieldWithChips()
            val heard = mutableListOf<Boolean>()
            bar.onInlineAutofillVisibilityChanged = { heard += it }
            assertWithMessage("chips on the bar").that(bar.isInInlineAutofillMode()).isTrue()

            leave.second()
            bar.setInlineAutofillView(null) // nothing left to clear

            assertWithMessage(leave.first).that(heard).containsExactly(false)
            assertWithMessage(leave.first).that(bar.isInInlineAutofillMode()).isFalse()
        }
    }

    /**
     * What replaces the chips takes them off the bar for good, so they must be reported gone: with
     * predictions off the strip stayed open and empty until the field was left. The message is
     * reported first, so the strip does not close and open again under it.
     */
    @Test
    fun whatReplacesTheChipsReportsThemGone() {
        for ((what, replace, expected) in listOf<Triple<String, () -> Unit, List<String>>>(
            Triple("a message", { showMessageOverTheBar("Copied") }, listOf("overlay true", "chips false")),
            Triple(
                "the voice indicator",
                { runCatching { bar.showVoiceStatus("Listening", "", "stop", "cancel", {}, {}) } },
                listOf("overlay true", "chips false"),
            ),
            Triple("the emoji search", { runCatching { bar.showEmojiSearchStatus("Search") } }, listOf("chips false")),
        )) {
            val chips = textFieldWithChips()
            val told = mutableListOf<String>()
            bar.onOverlayActiveChanged = { told += "overlay $it" }
            bar.onInlineAutofillVisibilityChanged = { told += "chips $it" }

            replace()

            assertWithMessage(what).that(told).containsExactlyElementsIn(expected).inOrder()
            assertWithMessage(what).that(bar.isInInlineAutofillMode()).isFalse()
            assertWithMessage(what).that(children).doesNotContain(chips)
            assertWithMessage("$what: the bar's own padding is back").that(paddings.last()).isEqualTo(listOf(8, 8, 8, 8))

            bar.onOverlayActiveChanged = null
            bar.dismissTemporaryMessage()
            bar.clearVoiceStatus()
            bar.clearEmojiSearchStatus()
        }
    }

    /** The voice key's refusal was written on the password UI the chips had taken off the bar. */
    @Test
    fun aPasswordNoticeReplacesTheChipsAndShows() {
        val container = passwordFieldWithChips()
        val told = heard()

        bar.showPasswordModeNotice("No voice input here", 3_500L)

        assertWithMessage("the password UI, which holds the notice").that(children).containsExactly(container)
        val text = field("passwordTextView") as TextView
        io.mockk.verify(exactly = 1) { text.text = "No voice input here" }
        assertWithMessage("the strip never closes in between").that(told)
            .containsExactly("overlay true", "chips false").inOrder()
        assertWithMessage("chips gone").that(bar.isInInlineAutofillMode()).isFalse()
    }

    /**
     * Chips over a message: its timeout set the saved suggestions 1.5 s later, which took the chips
     * off the bar without telling the keyboard.
     */
    @Test
    fun chipsThatReplaceAMessageStayWhenItsTimeWouldHaveEnded() {
        val due = scheduledRestores()
        seedList("currentSuggestions", "stale")
        showMessageOverTheBar("Language: English", clearAfter = false)
        due += field("restoreRunnable") as Runnable // showMessage stops at its view, before this
        val told = heard()

        val chips = chipsArrive()

        assertWithMessage("the message is over").that(bar.isShowingMessage()).isFalse()
        due.toList().forEach { it.run() }
        assertWithMessage("the chips are still there").that(children).containsExactly(chips)
        assertWithMessage("and known to be").that(bar.isInInlineAutofillMode()).isTrue()
        assertWithMessage("the strip opens for the chips before it closes for the message").that(told)
            .containsExactly("chips true", "overlay false").inOrder()
        assertSavedStateCleared()
    }

    @Test
    fun chipsThatReplaceAPasswordNoticeEndItAndRestoreTheMaskedText() {
        passwordFieldWithChips()
        bar.showPasswordModeNotice("No voice input here", 3_500L)
        val told = heard()

        val chips = chipsArrive()

        assertWithMessage("on the bar").that(children).containsExactly(chips)
        assertWithMessage("told").that(told).containsExactly("chips true", "overlay false").inOrder()
        val text = field("passwordTextView") as TextView
        io.mockk.verifyOrder {
            text.text = "No voice input here"
            text.text = "●●●●●●"
        }
    }

    /**
     * A dictation into a login field changes the field, and the password manager answers with new
     * chips. The indicator is the only way to stop the microphone, so they wait until it is gone.
     */
    @Test
    fun chipsThatArriveWhileListeningWaitForTheIndicator() {
        textFieldWithChips()
        runCatching { bar.showVoiceStatus("Listening", "", "stop", "cancel", {}, {}) }
        children.clear()
        val indicator = mockk<View>(relaxed = true)
        children += indicator
        val told = heard()

        val chips = mockk<View>(relaxed = true)
        setChips(chips)
        assertWithMessage("while listening").that(children).containsExactly(indicator)
        assertWithMessage("while listening").that(bar.isInVoiceMode()).isTrue()
        assertWithMessage("while listening").that(told).isEmpty()

        runCatching { bar.clearVoiceStatus() } // LayoutParams stub, as in [setChips]
        assertWithMessage("the indicator is gone").that(children).doesNotContain(indicator)
        assertWithMessage("the chips' turn").that(bar.isInInlineAutofillMode()).isTrue()
        assertWithMessage("told").that(told).containsExactly("chips true", "overlay false").inOrder()
    }

    /** ... unless the platform took them back, or a message replaced the indicator, meanwhile. */
    @Test
    fun waitingChipsAreDroppedWhenTheyAreTakenBackOrReplaced() {
        for ((what, drop) in listOf<Pair<String, () -> Unit>>(
            "an empty response" to { bar.setInlineAutofillView(null) },
            "a message" to { showMessageOverTheBar("Copied") },
        )) {
            textFieldWithChips()
            runCatching { bar.showVoiceStatus("Listening", "", "stop", "cancel", {}, {}) }
            setChips(mockk(relaxed = true))
            drop()
            bar.dismissTemporaryMessage()
            bar.clearVoiceStatus()
            assertWithMessage(what).that(bar.isInInlineAutofillMode()).isFalse()
        }
    }

    /** Typing on in a field with chips: the predictions take their place, and must say so. */
    @Test
    fun suggestionsThatReplaceTheChipsReportThemGone() {
        val chips = textFieldWithChips()
        val told = heard()

        bar.setSuggestionsWithScores(listOf("word"), listOf(1))

        assertWithMessage("told").that(told).containsExactly("chips false")
        assertWithMessage("bar").that(children).doesNotContain(chips)
        assertWithMessage("the bar's own padding is back").that(paddings.last()).isEqualTo(listOf(8, 8, 8, 8))
    }

    // ── fixtures ────────────────────────────────────────────────────────────────────────

    /**
     * `showTemporaryMessage(message, clearAfter = true)` as far as the JVM can run it (see the
     * class comment), then the message view it would have added.
     */
    private fun showMessageOverTheBar(message: String, clearAfter: Boolean = true) {
        try {
            bar.showTemporaryMessage(message, 3000L, clearAfter)
        } catch (e: RuntimeException) {
            // android.jar: `new TextView(context)` is a stub.
            assertWithMessage("only the TextView stub may stop showMessage").that(e).hasMessageThat().contains("Stub!")
        }
        assertWithMessage("the bar is in its message state").that(bar.isShowingMessage()).isTrue()
        if (children.isEmpty()) children += mockk<View>(relaxed = true)
    }

    /** What the keyboard is told about the strip from here on, in order. */
    private fun heard(): MutableList<String> = mutableListOf<String>().also { told ->
        bar.onOverlayActiveChanged = { told += "overlay $it" }
        bar.onInlineAutofillVisibilityChanged = { told += "chips $it" }
    }

    /** The bar's handler as a list of what is due, and a real [restoreRunnable] (Objenesis left it null). */
    private fun scheduledRestores(): MutableList<Runnable> {
        val due = mutableListOf<Runnable>()
        val end = SuggestionBar::class.java.getDeclaredMethod("endMessageAndRestore").apply { isAccessible = true }
        bar.setField("restoreRunnable", Runnable { end.invoke(bar) })
        val main = mockk<Handler>(relaxed = true)
        every { main.removeCallbacks(any()) } answers { due.remove(firstArg<Runnable>()); Unit }
        bar.setField("mainHandler", main)
        return due
    }

    private fun setChips(chips: View) {
        try {
            bar.setInlineAutofillView(chips)
        } catch (e: RuntimeException) {
            assertWithMessage("only the LayoutParams stub may stop it").that(e).hasMessageThat().contains("Stub!")
        }
    }

    /** Chips for the bar as it is now; added here, as in [passwordFieldWithChips]. */
    private fun chipsArrive(): View = mockk<View>(relaxed = true).also { chips ->
        every { bar.setPadding(any(), any(), any(), any()) } answers {
            paddings.add(listOf<Int>(firstArg(), secondArg(), thirdArg(), lastArg())); Unit
        }
        setChips(chips)
        if (chips !in children) children += chips
    }

    private fun field(name: String): Any? =
        SuggestionBar::class.java.getDeclaredField(name).apply { isAccessible = true }.get(bar)

    private val paddings = mutableListOf<List<Int>>()

    /**
     * A bar in password mode whose UI autofill chips replaced. As in [showMessageOverTheBar], the
     * bar's code runs up to the stubbed `LayoutParams` constructor; the chips are then added here.
     */
    private fun passwordFieldWithChips(): View {
        every { bar.setPadding(any(), any(), any(), any()) } answers {
            paddings.add(listOf<Int>(firstArg(), secondArg(), thirdArg(), lastArg())); Unit
        }
        mockkStatic(TypedValue::class)
        every { TypedValue.applyDimension(any(), any(), any()) } answers { secondArg() }
        val container = mockk<RelativeLayout>(relaxed = true)
        bar.setField("isPasswordMode", true)
        bar.setField("currentPasswordText", StringBuilder("secret"))
        bar.setField("passwordContainer", container)
        bar.setField("passwordTextView", mockk<TextView>(relaxed = true))
        children += container
        val chips = mockk<View>(relaxed = true)
        try {
            bar.setInlineAutofillView(chips)
        } catch (e: RuntimeException) {
            assertWithMessage("only the LayoutParams stub may stop it").that(e).hasMessageThat().contains("Stub!")
        }
        if (chips !in children) children += chips
        assertWithMessage("the chips replaced the password UI").that(children).containsExactly(chips)
        return container
    }

    /** A bar in an ordinary field with autofill chips on it, as [setInlineAutofillView] leaves it. */
    private fun textFieldWithChips(): View {
        every { bar.setPadding(any(), any(), any(), any()) } answers {
            paddings.add(listOf<Int>(firstArg(), secondArg(), thirdArg(), lastArg())); Unit
        }
        // 1 px per dp for the padding the bar takes back.
        val metrics = ObjenesisStd().newInstance(android.util.DisplayMetrics::class.java).apply { density = 1f }
        val resources = mockk<android.content.res.Resources>(relaxed = true)
        every { resources.displayMetrics } returns metrics
        every { bar.context } returns mockk(relaxed = true) { every { this@mockk.resources } returns resources }
        val chips = mockk<View>(relaxed = true)
        children.clear()
        children += chips
        bar.setField("inlineAutofillView", chips)
        bar.setField("isInlineAutofillMode", true)
        return chips
    }

    private fun seedSavedState() {
        bar.setField("savedSuggestions", listOf("old"))
        bar.setField("savedScores", listOf(1))
        bar.setField("savedMetas", emptyList<SuggestionMeta>())
        bar.setField("savedHighlightIndex", 2)
        bar.setField("savedTypedWord", "ol")
    }

    private fun assertSavedStateCleared() {
        for ((name, cleared) in listOf(
            "savedSuggestions" to emptyList<String>(), "savedScores" to emptyList<Int>(),
            "savedMetas" to emptyList<SuggestionMeta>(), "savedHighlightIndex" to 0, "savedTypedWord" to null,
        )) {
            val field = SuggestionBar::class.java.getDeclaredField(name).apply { isAccessible = true }
            assertWithMessage(name).that(field.get(bar)).isEqualTo(cleared)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun seedList(name: String, vararg values: Any) {
        val field = SuggestionBar::class.java.getDeclaredField(name).apply { isAccessible = true }
        (field.get(bar) as MutableList<Any>).addAll(values)
    }

    private fun Any.setField(name: String, value: Any?) {
        val field = SuggestionBar::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(this, value)
    }

    // ── the bar tells the keyboard when a pane must make room for it (M-22) ─────────────

    @Test
    fun aMessageAsksForRoomUntilItIsOver() {
        val told = mutableListOf<Boolean>()
        bar.onOverlayActiveChanged = { told += it }
        showMessageOverTheBar("first")
        showMessageOverTheBar("second")
        assertWithMessage("told once for two messages in a row").that(told).containsExactly(true)
        bar.dismissTemporaryMessage()
        assertWithMessage("after the message").that(told).containsExactly(true, false).inOrder()
        assertWithMessage("asks for room").that(bar.isShowingOverlayContent()).isFalse()
    }

    @Test
    fun theVoiceIndicatorAsksForRoomUntilItIsCleared() {
        val told = mutableListOf<Boolean>()
        bar.onOverlayActiveChanged = { told += it }
        // As in [showMessageOverTheBar], only the TextView stub stops it.
        runCatching { bar.showVoiceStatus("Listening", "", "stop", "cancel", {}, {}) }
        assertWithMessage("while listening").that(told).containsExactly(true)
        bar.clearVoiceStatus()
        assertWithMessage("afterwards").that(told).containsExactly(true, false).inOrder()
    }
}
