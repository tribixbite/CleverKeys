package tribixbite.cleverkeys

import android.content.Context
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * gh #148 (stale-bot buried, verified live 2026-09-06) — content panes must NEVER replace
 * the whole input view.
 *
 * The container fix (cb7cebd4, ARC-002) makes PredictionViewSetup build the
 * topPane/contentPaneContainer hierarchy even with word prediction AND swipe typing both
 * off, so KeyboardReceiver's pane openers always have a host. What remained at HEAD were
 * the `keyboard2.setInputView(<bare pane>)` fallbacks in the openers themselves: dead in
 * the normal lifecycle, but exactly the #148 symptom (keyboard body vanishes, pane lands
 * behind the nav bar because the bare pane bypasses the aafec4da inset ladder) should any
 * propagation regression hand the receiver a null container again.
 *
 * This test pins the behavior at the receiver seam, mock-tier:
 *  1. With a container present, a pane open hosts the pane IN the container
 *     (container.addView + SuggestionBarPane.switchToContentPaneMode) and never calls
 *     keyboard2.setInputView.
 *  2. With the container absent (the pre-cb7cebd4 both-off state), the opener REFUSES —
 *     it must not fall back to setInputView(pane). The keyboard stays; the pane simply
 *     does not open.
 *  3. SWITCH_BACK with the container absent likewise never calls setInputView.
 *
 * RED (2026-09-06, pre-fix): cases 2/3 failed — SWITCH_CLIPBOARD/SWITCH_EMOJI/SWITCH_GIF
 * each called keyboard2.setInputView(<pane>) via their `?: run { … }` fallbacks, and
 * SWITCH_BACK_* called setInputView(keyboardView).
 */
class KeyboardReceiverPaneHostTest {

    private val objenesis = org.objenesis.ObjenesisStd()

    private lateinit var context: Context
    private lateinit var keyboard2: CleverKeysService
    // ClipboardManager lives in clipboard/ (directory-only grouping, ARC-048) but declares
    // this package — unqualified name resolves to the project class, not android.content's.
    private lateinit var clipboardManager: ClipboardManager

    private lateinit var receiver: KeyboardReceiver

    private lateinit var clipboardPane: ViewGroup
    private lateinit var inflatedPane: ViewGroup

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        context = mockk(relaxed = true)
        keyboard2 = mockk(relaxed = true)
        clipboardManager = mockk(relaxed = true)

        // Device is unlocked (clipboard pane is not blocked)
        mockkObject(DirectBootManager.Companion)
        val dbm = mockk<DirectBootManager>()
        every { DirectBootManager.getInstance(any()) } returns dbm
        every { dbm.isDeviceLocked } returns false

        // GIF panel enabled
        mockkObject(Config.Companion)
        val cfg = mockk<Config>(relaxed = true)
        every { Config.globalConfig() } returns cfg
        // gif_enabled / gif_thumbnail_columns are @JvmField — assign directly, not via every.
        cfg.gif_enabled = true
        cfg.gif_thumbnail_columns = 3

        // Pane view doubles. findViewById returns null so the wiring after the host
        // decision degrades to safe-call no-ops.
        clipboardPane = mockk(relaxed = true)
        every { clipboardPane.parent } returns null
        inflatedPane = mockk(relaxed = true)
        every { inflatedPane.parent } returns null
        every { inflatedPane.findViewById<View>(any()) } returns null

        every { clipboardManager.getClipboardPane(any()) } returns clipboardPane
        every { keyboard2.inflate_view(any()) } returns inflatedPane

        // switchTo*Mode are @JvmStatic object functions — Kotlin call sites dispatch through
        // the static bridge, so mockkStatic (not mockkObject) is what intercepts them. The
        // real bodies construct FrameLayout.LayoutParams, which the android.jar stub throws on.
        mockkStatic(SuggestionBarPane::class)
        every { SuggestionBarPane.switchToContentPaneMode(any(), any(), any(), any()) } just Runs
        every { SuggestionBarPane.switchToSuggestionBarMode(any(), any(), any(), any()) } just Runs

        // The receiver's own pane-sizing seam constructs FrameLayout.LayoutParams too.
        mockkObject(KeyboardReceiver.Companion)
        every { KeyboardReceiver.paneLayoutParams(any()) } returns mockk(relaxed = true)

        // Objenesis allocation + field seeding (same idiom as ContractionUserWordGuardTest /
        // SuggestionTrailingSpaceRepairTest): a constructed KeyboardReceiver needs a
        // Keyboard2View, whose companion <clinit> builds a RectF — the android.jar stub
        // constructor throws "Stub!" before MockK can intercept anything. The pane paths
        // under test never touch keyboardView, so it stays null.
        receiver = objenesis.newInstance(KeyboardReceiver::class.java)
        receiver.setField("context", context)
        receiver.setField("keyboard2", keyboard2)
        receiver.setField("clipboardManager", clipboardManager)
        // Objenesis skips field initializers; seed the enum-typed pane tracker to its default.
        seedPaneTypeNone(receiver)
    }

    @After
    fun teardown() {
        unmockkAll()
    }

    private fun Any.setField(name: String, value: Any?) {
        val field = this.javaClass.getDeclaredField(name)
        field.isAccessible = true
        field.set(this, value)
    }

    /** currentPaneType's initializer (`PaneType.NONE`) does not run under Objenesis. */
    private fun seedPaneTypeNone(target: KeyboardReceiver) {
        val field = KeyboardReceiver::class.java.getDeclaredField("currentPaneType")
        field.isAccessible = true
        val enumClass = field.type
        val none = enumClass.enumConstants!!.first { (it as Enum<*>).name == "NONE" }
        field.set(target, none)
    }

    private fun wireContainer(): Triple<ViewGroup, FrameLayout, FrameLayout> {
        val emojiPane = mockk<ViewGroup>(relaxed = true)
        val container = mockk<FrameLayout>(relaxed = true)
        val topPane = mockk<FrameLayout>(relaxed = true)
        val scrollView = mockk<HorizontalScrollView>(relaxed = true)
        receiver.setViewReferences(emojiPane, container, topPane, scrollView, 0, 400)
        return Triple(emojiPane, container, topPane)
    }

    // ── 1. Normal path: pane hosted in the container ─────────────────────────────

    @Test
    fun clipboardPaneIsHostedInTheContentPaneContainer() {
        val (_, container, topPane) = wireContainer()

        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)

        verify(exactly = 1) { container.addView(clipboardPane) }
        verify(exactly = 1) {
            SuggestionBarPane.switchToContentPaneMode(topPane, container, any(), 400)
        }
        verify(exactly = 0) { keyboard2.setInputView(any()) }
    }

    @Test
    fun gifPaneIsHostedInTheContentPaneContainer() {
        val (_, container, _) = wireContainer()

        receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)

        verify(exactly = 1) { container.addView(inflatedPane) }
        verify(exactly = 0) { keyboard2.setInputView(any()) }
    }

    /**
     * Pixel and Note10+ r32 (2026-11-29): with the GIF panel off in Settings the Fn key still
     * showed GIF, and the key (or a GIF short swipe) did nothing and said nothing. The key is
     * gone from the layout now ([LayoutModifierCacheKeyTest]); whatever still sends SWITCH_GIF
     * (a custom short swipe, the command palette) says where to turn the panel on.
     */
    @Test
    fun theGifKeyWithThePanelOffSaysSoAndOpensNothing() {
        val (_, container, _) = wireContainer()
        Config.globalConfig().gif_enabled = false
        every { context.getString(R.string.gif_key_panel_off) } returns "GIF panel is off"

        receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)

        verify(exactly = 0) { container.addView(any()) }
        verify(exactly = 1) { keyboard2.showSuggestionBarMessage("GIF panel is off", any()) }
        verify(exactly = 1) { keyboard2.restoreAutoCapitalisation() }
    }

    @Test
    fun emojiPaneIsHostedInTheContentPaneContainer() {
        val (_, container, _) = wireContainer()

        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)

        verify(exactly = 1) { container.addView(inflatedPane) }
        verify(exactly = 0) { keyboard2.setInputView(any()) }
    }

    /** Opens the emoji pane over a field of [inputType] holding "hunter2"; returns the prefilled query. */
    private fun emojiQueryOver(inputType: Int): String? {
        wireContainer()
        val editor = objenesis.newInstance(android.view.inputmethod.EditorInfo::class.java).apply { this.inputType = inputType }
        val connection = mockk<android.view.inputmethod.InputConnection>(relaxed = true)
        every { connection.getTextBeforeCursor(any(), any()) } returns "hunter2"
        every { keyboard2.currentInputEditorInfo } returns editor
        every { keyboard2.currentInputConnection } returns connection
        val search = mockk<EmojiSearchManager>(relaxed = true)
        every { search.extractWordBeforeCursor(any()) } answers { arg<CharSequence?>(0)?.toString() }
        val query = mutableListOf<String?>()
        every { search.onPaneOpened(any()) } answers { query += arg<String?>(0) }
        receiver.setField("emojiSearchManager", search)
        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        return query.single()
    }

    /**
     * Pre-tag audit 2026-12-27, 1.1: the emoji key copied the word before the cursor into its
     * search box, a plain text field, so it showed the end of a typed password in clear.
     */
    @Test
    fun theEmojiSearchNeverStartsWithAPassword() {
        val text = android.text.InputType.TYPE_CLASS_TEXT
        for (variation in listOf(
            android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
            android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        )) {
            seedPaneTypeNone(receiver)
            assertThat(emojiQueryOver(text or variation)).isNull()
        }
        seedPaneTypeNone(receiver)
        assertThat(emojiQueryOver(
            android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        )).isNull()
        seedPaneTypeNone(receiver)
        assertThat(emojiQueryOver(text)).isEqualTo("hunter2")
    }

    // ── 1b. Autofill chips with predictions off (audit 2026-12-24, H-8) ───────────

    /**
     * Predictions and swipe typing off: the strip rests at 0 px ([wireContainer]), so the password
     * manager's chips were laid out in no height at all.
     */
    @Test
    fun predictionsOffExpandsZeroHeightTopPaneOnChipsAndCollapsesOnClear() {
        every { SuggestionBarPane.stripHeightPx(any()) } returns 120
        val (_, container, topPane) = wireContainer()

        receiver.setInlineChipsShowing(true)
        verify(exactly = 1) { SuggestionBarPane.switchToSuggestionBarMode(topPane, container, any(), 120) }

        receiver.setInlineChipsShowing(false)
        verify(exactly = 1) { SuggestionBarPane.switchToSuggestionBarMode(topPane, container, any(), 0) }
    }

    @Test
    fun chipsBehindAnOpenPaneWaitForItsCloseToOpenTheStrip() {
        every { SuggestionBarPane.stripHeightPx(any()) } returns 120
        val (_, container, topPane) = wireContainer()
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)

        receiver.setInlineChipsShowing(true)
        verify(exactly = 0) { SuggestionBarPane.switchToSuggestionBarMode(any(), any(), any(), any()) }

        receiver.resetContentPaneState()
        verify(exactly = 1) { SuggestionBarPane.switchToSuggestionBarMode(topPane, container, any(), 120) }
    }

    @Test
    fun withPredictionsOnChipsLeaveTheStripAlone() {
        val container = mockk<FrameLayout>(relaxed = true)
        receiver.setViewReferences(mockk(relaxed = true), container, mockk(relaxed = true),
            mockk(relaxed = true), 120, 400)
        receiver.setInlineChipsShowing(true)
        receiver.setInlineChipsShowing(false)
        verify(exactly = 0) { SuggestionBarPane.switchToSuggestionBarMode(any(), any(), any(), any()) }
    }

    // ── 1c. Messages and the voice indicator with predictions off (2026-12-24) ────

    /** The height of every strip layout the receiver asked for, in order. */
    private fun recordStripHeights(): List<Int> {
        every { SuggestionBarPane.stripHeightPx(any()) } returns 120
        val heights = mutableListOf<Int>()
        every { SuggestionBarPane.switchToSuggestionBarMode(any(), any(), any(), any()) } answers { heights += arg<Int>(3) }
        return heights
    }

    /** The strip rests at 0 px, so a message or "Listening…" was laid out in no height at all. */
    @Test
    fun predictionsOffAMessageOrTheVoiceIndicatorOpensTheStripAndItClosesAfterwards() {
        val heights = recordStripHeights()
        wireContainer()

        receiver.setBarOverlayActive(true)
        assertWithMessage("while it shows").that(heights).containsExactly(120)

        receiver.setBarOverlayActive(false)
        assertWithMessage("afterwards").that(heights).containsExactly(120, 0).inOrder()
    }

    /** The bar reports the message, then the chips it replaced: open throughout, closed at the end. */
    @Test
    fun aMessageOverTheChipsKeepsTheStripOpenUntilItIsOver() {
        val heights = recordStripHeights()
        wireContainer()

        receiver.setInlineChipsShowing(true)
        receiver.setBarOverlayActive(true)
        receiver.setInlineChipsShowing(false)
        assertWithMessage("while the message shows").that(heights.toSet()).containsExactly(120)

        receiver.setBarOverlayActive(false)
        assertWithMessage("afterwards").that(heights.last()).isEqualTo(0)
    }

    @Test
    fun aPaneClosedWhileAMessageShowsLeavesTheStripOpenForIt() {
        stubBarOverlay()
        val heights = recordStripHeights()
        wireContainer()
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        receiver.setBarOverlayActive(true)
        assertWithMessage("the pane's own row is used").that(heights).isEmpty()

        receiver.handle_event_key(KeyValue.Event.SWITCH_BACK_CLIPBOARD)
        assertWithMessage("the pane closed").that(heights).containsExactly(120)

        receiver.setBarOverlayActive(false)
        assertWithMessage("the message is over").that(heights).containsExactly(120, 0).inOrder()
    }

    @Test
    fun withPredictionsOnAMessageLeavesTheStripAlone() {
        val heights = recordStripHeights()
        receiver.setViewReferences(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), 120, 400)
        receiver.setBarOverlayActive(true)
        receiver.setBarOverlayActive(false)
        assertThat(heights).isEmpty()
    }

    /** A field restart runs the view setup again, with the message or the indicator still up. */
    @Test
    fun aFieldRestartDoesNotCloseTheStripUnderAMessage() {
        every { SuggestionBarPane.stripHeightPx(any()) } returns 120
        every { SuggestionBarPane.calculateContentPaneHeight(any(), any(), any()) } returns 400
        val params = objenesis.newInstance(ViewGroup.LayoutParams::class.java)
        val scroll = mockk<HorizontalScrollView>(relaxed = true)
        val top = mockk<FrameLayout>(relaxed = true)
        every { scroll.parent } returns top
        every { top.layoutParams } returns params
        val bar = mockk<SuggestionBar>(relaxed = true)
        // The config double's word_prediction_enabled and swipe_typing_enabled fields are false.
        val setup = PredictionViewSetup(keyboard2, Config.globalConfig(), mockk(relaxed = true), null, null, null, null, null)

        for ((showing, height) in listOf(true to 120, false to 0)) {
            every { bar.isShowingOverlayContent() } returns showing
            params.height = 120
            setup.setupPredictionViews(bar, null, mockk(relaxed = true), top, scroll)
            assertWithMessage("strip height, message showing = $showing").that(params.height).isEqualTo(height)
        }
    }

    // ── 1a. The open pane, as the rotation guard reopens it (2026-11-19) ──────────

    @Test
    fun openPaneEventNamesTheOpenPaneAndNothingOnceTheHideResetsIt() {
        wireContainer()
        assertThat(receiver.openPaneEvent()).isNull()
        for (event in listOf(KeyValue.Event.SWITCH_CLIPBOARD, KeyValue.Event.SWITCH_EMOJI, KeyValue.Event.SWITCH_GIF)) {
            receiver.handle_event_key(event)
            assertWithMessage("after $event").that(receiver.openPaneEvent()).isEqualTo(event)
            receiver.resetContentPaneState()
            assertWithMessage("after the hide's reset ($event)").that(receiver.openPaneEvent()).isNull()
        }
    }

    /**
     * Saga r32 (2026-11-29): a word swiped into the clipboard search stayed on the main bar after
     * the pane closed, and a tap typed it into the app. Every pane close (the close/back event,
     * the hide's reset, a pane-to-pane switch) tells the service its inline fields went away.
     */
    @Test
    fun everyPaneCloseTellsTheServiceItsInlineFieldsWentAway() {
        wireContainer()
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        io.mockk.clearMocks(keyboard2, answers = false, recordedCalls = true, childMocks = false)

        receiver.handle_event_key(KeyValue.Event.SWITCH_BACK_CLIPBOARD)
        verify(atLeast = 1) { keyboard2.onInlineFieldsClosed() }

        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        io.mockk.clearMocks(keyboard2, answers = false, recordedCalls = true, childMocks = false)
        receiver.resetContentPaneState()
        verify(atLeast = 1) { keyboard2.onInlineFieldsClosed() }
    }

    // ── 1b. Side insets (display cutout): pane controls must stay touchable ───────
    //
    // Saga 2026-10-26, landscape: the clipboard editor's cancel and delete buttons sat under
    // the camera cutout at the right edge, where a systemui ScreenDecorOverlay window owns a
    // 118 px touchable square, so taps there never reached the keyboard. The keyboard keys
    // already keep out of systemBars|displayCutout (Keyboard2View margins); the content panes
    // did not. Each opener must hand its pane to WindowLayoutUtils.keepPaneClearOfSideInsets.

    @Test
    fun everyContentPaneIsKeptClearOfTheSideInsets() {
        // @JvmStatic object function: Kotlin call sites go through the static bridge, so
        // mockkStatic (as for SuggestionBarPane above) is what intercepts it.
        mockkStatic(WindowLayoutUtils::class)
        every { WindowLayoutUtils.keepPaneClearOfSideInsets(any()) } just Runs
        wireContainer()

        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        verify(exactly = 1) { WindowLayoutUtils.keepPaneClearOfSideInsets(clipboardPane) }

        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)
        // Emoji and GIF are inflated fresh (both the inflatedPane double here).
        verify(atLeast = 1) { WindowLayoutUtils.keepPaneClearOfSideInsets(inflatedPane) }
    }

    // ── 2. Missing container: refuse, never replace the keyboard ────────────────

    @Test
    fun clipboardOpenWithoutContainerNeverReplacesTheInputView() {
        // No setViewReferences call — the pre-ARC-002 both-off state.
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)

        verify(exactly = 0) { keyboard2.setInputView(any()) }
    }

    @Test
    fun emojiOpenWithoutContainerNeverReplacesTheInputView() {
        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)

        verify(exactly = 0) { keyboard2.setInputView(any()) }
    }

    @Test
    fun gifOpenWithoutContainerNeverReplacesTheInputView() {
        receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)

        verify(exactly = 0) { keyboard2.setInputView(any()) }
    }

    // ── 3. SWITCH_BACK without container: no setInputView restore either ────────

    @Test
    fun switchBackWithoutContainerNeverCallsSetInputView() {
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        receiver.handle_event_key(KeyValue.Event.SWITCH_BACK_CLIPBOARD)

        verify(exactly = 0) { keyboard2.setInputView(any()) }
    }

    // ── gh #149: GIF tap path — never a dead URL ─────────────────────────────────
    //
    // Build.VERSION.SDK_INT is 0 under the android.jar stubs, so the commitContent
    // branch is exercised by GifInsertPolicyTest (pure matrix); here we pin the
    // receiver-level outcomes reachable below API 25: the case-preserved URL text
    // path, and that a legacy pack (case-smashed keywords, no marked ID) commits
    // NOTHING instead of the old dead 404 link.

    @Test
    fun gifTapWithMarkedIdCommitsTheCasePreservedUrl() {
        val ic = mockk<android.view.inputmethod.InputConnection>(relaxed = true)
        every { keyboard2.currentInputConnection } returns ic
        every { keyboard2.currentInputEditorInfo } returns null
        every { context.filesDir } returns java.io.File("/nonexistent-cleverkeys-test")

        receiver.insertGif(
            tribixbite.cleverkeys.gif.Gif(
                id = 7, width = 1, height = 1,
                searchText = "cute cat gid:CdMYfhPEanE9CkV6Ys"
            )
        )

        verify(exactly = 1) {
            ic.commitText("https://media.giphy.com/media/CdMYfhPEanE9CkV6Ys/giphy.gif", 1)
        }
        // D4 (2026-11-29): a GIF written to the editor ends a dismissable bar prompt, through the
        // receiver's non-text entry (SuggestionHandler.handleNonTextInput → dismissBarPrompt).
        verify(exactly = 1) { keyboard2.handleNonTextInput() }
    }

    @Test
    fun gifTapOnLegacyPackNeverCommitsADeadUrl() {
        val ic = mockk<android.view.inputmethod.InputConnection>(relaxed = true)
        every { keyboard2.currentInputConnection } returns ic
        every { keyboard2.currentInputEditorInfo } returns null
        every { context.filesDir } returns java.io.File("/nonexistent-cleverkeys-test")
        // The message is a string resource since the 2026-09-29 i18n sweep; resolve it to its
        // shipped English text so the assertion still pins what the user reads.
        every { context.getString(R.string.gif_msg_media_unavailable) } returns
            EnglishResourceText.string(R.string.gif_msg_media_unavailable)

        // The reporter's pack shape: lowercased keywords, trailing compound token —
        // pre-fix this committed https://media.giphy.com/media/cutecdmyfhpeane9ckv6ys/giphy.gif.
        receiver.insertGif(
            tribixbite.cleverkeys.gif.Gif(
                id = 8, width = 1, height = 1,
                searchText = "cute cat cutecdmyfhpeane9ckv6ys"
            )
        )

        verify(exactly = 0) { ic.commitText(any(), any()) }
        // Feedback goes through the suggestion bar (IME toasts are suppressed on 13+).
        verify(exactly = 1) { keyboard2.showSuggestionBarMessage("GIF media unavailable", any()) }
    }

    // ── Audit A-3/E-2: pane-to-pane switches must clear the evicted pane's routing ──
    //
    // KeyEventHandler.sendText routes by flag priority (tag → edit → clipboard-search →
    // emoji → gif). The openers evict the previous pane with removeAllViews() but used to
    // leave its routing flag set, so a stale higher-priority flag shadowed the live pane:
    // typing (and the DEL ladder) landed in a DETACHED search EditText, and the GIF key
    // toggle-inverted (stale gifSearchActive made it close everything instead of opening).
    //
    // RED (2026-09-06, pre-fix): openingClipboardOverEmojiClearsEmojiRouting failed
    // (isEmojiPaneOpen stayed true); gifKeyOpensGifAfterEmojiEvictedTheGifPane failed
    // (second SWITCH_GIF emitted SWITCH_BACK_GIF — isGifPaneOpen false).

    /** EmojiSearchManager double whose searchActive flag behaves like the real one. */
    private fun statefulEmojiManager(): EmojiSearchManager {
        val esm = mockk<EmojiSearchManager>(relaxed = true)
        var open = false
        every { esm.onPaneOpened(any()) } answers { open = true }
        every { esm.onPaneClosed() } answers { open = false }
        every { esm.isEmojiPaneOpen() } answers { open }
        every { esm.extractWordBeforeCursor(any()) } returns null
        return esm
    }

    @Test
    fun openingClipboardOverEmojiClearsEmojiRouting() {
        wireContainer()
        receiver.setEmojiSearchManager(statefulEmojiManager())

        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        org.junit.Assert.assertTrue(
            "precondition: emoji open sets the routing flag", receiver.isEmojiPaneOpen()
        )

        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        org.junit.Assert.assertFalse(
            "evicting the emoji pane must clear its routing flag — otherwise every keystroke " +
                "routes into the detached emoji search EditText (A-3 failure 1)",
            receiver.isEmojiPaneOpen()
        )
    }

    @Test
    fun gifKeyOpensGifAfterEmojiEvictedTheGifPane() {
        wireContainer()
        receiver.setEmojiSearchManager(statefulEmojiManager())

        receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)
        org.junit.Assert.assertTrue("precondition: gif open", receiver.isGifPaneOpen())

        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        org.junit.Assert.assertFalse(
            "emoji eviction must clear the GIF routing flag (A-3 failure 1, gif variant)",
            receiver.isGifPaneOpen()
        )

        receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)
        org.junit.Assert.assertTrue(
            "GIF key while emoji shows must OPEN the GIF pane — a stale gifSearchActive made " +
                "it toggle-invert into SWITCH_BACK_GIF and close everything (A-3 failure 3)",
            receiver.isGifPaneOpen()
        )
    }

    @Test
    fun openingGifOverClipboardExitsClipboardSearchRouting() {
        wireContainer()
        receiver.setEmojiSearchManager(statefulEmojiManager())

        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        io.mockk.clearMocks(clipboardManager, answers = false)

        receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)
        // The user moved to another pane: their close (ClipboardRotationCarry ends a rotation's carry).
        verify(exactly = 1) { clipboardManager.resetSearchOnHide(byUser = true) }
    }

    /**
     * r35 (Pixel, Note10+): the system's close (onFinishInputView → resetContentPaneState) is
     * told apart from the user's, so a rotation's clipboard state survives the app hiding the
     * keyboard and the show guard's reopen.
     */
    @Test
    fun theInputViewsFinishClosesTheClipboardPaneAsTheSystem() {
        wireContainer()
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        io.mockk.clearMocks(clipboardManager, answers = false)

        receiver.resetContentPaneState()
        verify(exactly = 1) { clipboardManager.resetSearchOnHide(byUser = false) }
        verify(exactly = 0) { clipboardManager.resetSearchOnHide(byUser = true) }

        // The close button / clipboard key is the user's.
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        io.mockk.clearMocks(clipboardManager, answers = false)
        receiver.handle_event_key(KeyValue.Event.SWITCH_BACK_CLIPBOARD)
        verify(exactly = 1) { clipboardManager.resetSearchOnHide(byUser = true) }
    }

    // ── 4. Pane close in the hosted path restores suggestion-bar mode ────────────

    @Test
    fun switchBackInHostedPathRestoresSuggestionBarMode() {
        val (_, container, topPane) = wireContainer()

        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        receiver.handle_event_key(KeyValue.Event.SWITCH_BACK_CLIPBOARD)

        verify(exactly = 1) {
            SuggestionBarPane.switchToSuggestionBarMode(topPane, container, any(), any())
        }
        verify(exactly = 0) { keyboard2.setInputView(any()) }
        // The pane state must have reset so the next open is a fresh open, not a toggle-close.
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        verify(exactly = 2) { container.addView(clipboardPane) }
    }

    // ── 5. Rotation with a pane open: the pane takes the new orientation's height ─
    //
    // Maintainer report 2026-11-18 (reproduced on the Pixel 8 Pro): a clipboard pane opened
    // in portrait kept its 673 px portrait height after a rotation to landscape (1008 px
    // screen), pushing the keyboard's bottom row off screen; one opened in landscape stayed
    // 302 px tall back in portrait ("smaller than normal"). A rotation restarts the input
    // view (InputMethodService.resetStateForNewConfiguration -> onStartInputView) without
    // onFinishInputView, so the pane stays open and setViewReferences hands the receiver the
    // new orientation's height. The open pane must be resized to it.

    @Test
    fun openPaneIsResizedWhenTheContentPaneHeightChanges() {
        val (emojiPane, container, topPane) = wireContainer()
        every { container.childCount } returns 1
        every { container.getChildAt(0) } returns clipboardPane
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)

        // The rotation's onStartInputView re-propagates the view references with the
        // landscape height.
        receiver.setViewReferences(emojiPane, container, topPane, mockk(relaxed = true), 0, 250)

        verify(exactly = 1) {
            SuggestionBarPane.switchToContentPaneMode(topPane, container, any(), 250)
        }
        verify(atLeast = 1) { KeyboardReceiver.paneLayoutParams(250) }
    }

    @Test
    fun unchangedHeightOrClosedPaneIsNotResized() {
        val (emojiPane, container, topPane) = wireContainer()
        // Pane closed: a new height is only stored for the next open.
        receiver.setViewReferences(emojiPane, container, topPane, mockk(relaxed = true), 0, 250)
        verify(exactly = 0) { SuggestionBarPane.switchToContentPaneMode(any(), any(), any(), any()) }

        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        verify(exactly = 1) { SuggestionBarPane.switchToContentPaneMode(topPane, container, any(), 250) }

        // Same height again (every field focus re-propagates): no extra layout pass.
        receiver.setViewReferences(emojiPane, container, topPane, mockk(relaxed = true), 0, 250)
        verify(exactly = 1) { SuggestionBarPane.switchToContentPaneMode(any(), any(), any(), any()) }
    }

    // ── 6. The pane height's base is the window's full height, stable across rotations ─
    //
    // Pixel 8 Pro 2026-11-18: a fresh process measured the portrait pane from
    // displayMetrics.heightPixels = 2244 (673 px at 30 %), but after any configuration change
    // the service's displayMetrics reported 2020 in portrait (606 px), so every portrait pane
    // after a rotation was ~10 % shorter than before it. maximumWindowMetrics is the full
    // window for the current rotation on API 30+ and does not drift.

    @Test
    fun contentPaneHeightUsesTheMaximumWindowHeightNotTheDriftingDisplayMetrics() {
        val ctx = mockk<Context>(relaxed = true)
        val res = mockk<android.content.res.Resources>(relaxed = true)
        val dm = org.objenesis.ObjenesisStd().newInstance(android.util.DisplayMetrics::class.java)
        dm.heightPixels = 2020
        every { ctx.resources } returns res
        every { res.displayMetrics } returns dm
        val bounds = mockk<android.graphics.Rect>(relaxed = true)
        every { bounds.height() } returns 2244
        val metrics = mockk<android.view.WindowMetrics>(relaxed = true)
        every { metrics.bounds } returns bounds
        val wm = mockk<android.view.WindowManager>(relaxed = true)
        every { wm.maximumWindowMetrics } returns metrics
        every { ctx.getSystemService(android.view.WindowManager::class.java) } returns wm

        org.junit.Assert.assertEquals(673, SuggestionBarPane.calculateContentPaneHeight(ctx, 30, sdk = 34))
        // Below API 30 there is no WindowMetrics: displayMetrics is the only source.
        org.junit.Assert.assertEquals(606, SuggestionBarPane.calculateContentPaneHeight(ctx, 30, sdk = 29))
    }

    /** The emoji and GIF searches take typing over like the clipboard's: a dictation must hear of it. */
    @Test
    fun openingTheEmojiOrGifSearchTellsTheService() {
        wireContainer()
        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        verify(exactly = 1) { keyboard2.onInlineSearchOpened() }
        receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)
        verify(exactly = 2) { keyboard2.onInlineSearchOpened() }
    }

    // ── 7. A closed emoji pane is let go (audit 2026-12-24, M-31) ─────────────────

    /** The search manager outlives every pane: until the next one opened it held the closed pane's views. */
    @Test
    fun closingTheEmojiPaneReleasesItsViews() {
        for (close in listOf<() -> Unit>(
            { receiver.handle_event_key(KeyValue.Event.SWITCH_BACK_EMOJI) },
            { receiver.resetContentPaneState() },
            { receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD) },
        )) {
            wireContainer()
            val manager = statefulEmojiManager()
            receiver.setEmojiSearchManager(manager)
            receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
            io.mockk.clearMocks(manager, answers = false, recordedCalls = true, childMocks = false)

            close()
            verify(atLeast = 1) { manager.cleanup() }
            val pane = KeyboardReceiver::class.java.getDeclaredField("emojiPane").apply { isAccessible = true }.get(receiver)
            assertWithMessage("the receiver's emoji pane").that(pane).isNull()
            receiver.resetContentPaneState()
        }
    }

    /** ... and the container, which stays for the keyboard's life, drops the pane it hosted. */
    @Test
    fun aClosedPaneLeavesTheContainer() {
        val (_, container, _) = wireContainer()
        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
        io.mockk.clearMocks(container, answers = false, recordedCalls = true, childMocks = false)
        receiver.handle_event_key(KeyValue.Event.SWITCH_BACK_EMOJI)
        verify(exactly = 1) { container.removeAllViews() }
    }

    /** The GIF's long-press menu is a window of its own: it stayed over the keyboard. */
    @Test
    fun closingThePaneDismissesTheGifMenu() {
        wireContainer()
        receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)
        val popup = mockk<android.widget.PopupWindow>(relaxed = true)
        receiver.setField("gifPopup", popup)
        receiver.handle_event_key(KeyValue.Event.SWITCH_BACK_GIF)
        verify(exactly = 1) { popup.dismiss() }
    }

    // ── 8. The bar over an open pane (audit 2026-12-24, M-22) ─────────────────────

    private fun stubBarOverlay() {
        every { SuggestionBarPane.stripHeightPx(any()) } returns 40
        every { SuggestionBarPane.setContentPaneBarOverlay(any(), any(), any(), any(), any()) } answers {
            arg<Int>(3) - arg<Int>(4)
        }
    }

    @Test
    fun aMessageOrTheVoiceIndicatorGetsARowOfAnOpenPane() {
        stubBarOverlay()
        val (_, container, topPane) = wireContainer()
        every { container.childCount } returns 1
        receiver.handle_event_key(KeyValue.Event.SWITCH_EMOJI)

        receiver.setBarOverlayActive(true)
        verify(exactly = 1) { SuggestionBarPane.setContentPaneBarOverlay(topPane, container, any(), 400, 40) }
        verify(exactly = 1) { KeyboardReceiver.paneLayoutParams(360) }

        receiver.setBarOverlayActive(false)
        verify(exactly = 1) { SuggestionBarPane.setContentPaneBarOverlay(topPane, container, any(), 400, 0) }
    }

    @Test
    fun aPaneOpenedWhileTheBarHasSomethingToSayLeavesItItsRow() {
        stubBarOverlay()
        val (_, container, topPane) = wireContainer()
        receiver.setBarOverlayActive(true)
        verify(exactly = 0) { SuggestionBarPane.setContentPaneBarOverlay(any(), any(), any(), any(), any()) }
        receiver.handle_event_key(KeyValue.Event.SWITCH_CLIPBOARD)
        verify(exactly = 1) { SuggestionBarPane.setContentPaneBarOverlay(topPane, container, any(), 400, 40) }
    }
}
