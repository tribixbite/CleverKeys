package tribixbite.cleverkeys

import android.os.Handler
import android.util.Log
import android.view.View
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

    // ── fixtures ────────────────────────────────────────────────────────────────────────

    /**
     * `showTemporaryMessage(message, clearAfter = true)` as far as the JVM can run it (see the
     * class comment), then the message view it would have added.
     */
    private fun showMessageOverTheBar(message: String) {
        try {
            bar.showTemporaryMessage(message, 3000L, clearAfter = true)
        } catch (e: RuntimeException) {
            // android.jar: `new TextView(context)` is a stub.
            assertWithMessage("only the TextView stub may stop showMessage").that(e).hasMessageThat().contains("Stub!")
        }
        assertWithMessage("the bar is in its message state").that(bar.isShowingMessage()).isTrue()
        if (children.isEmpty()) children += mockk<View>(relaxed = true)
    }

    private fun Any.setField(name: String, value: Any?) {
        val field = SuggestionBar::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(this, value)
    }
}
