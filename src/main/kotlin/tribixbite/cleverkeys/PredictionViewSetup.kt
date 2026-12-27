package tribixbite.cleverkeys

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout

/**
 * Handles prediction and swipe typing view setup in onStartInputView().
 *
 * This class encapsulates the complex logic for:
 * - Initializing prediction engines (lazy initialization)
 * - Setting up suggestion bar and view hierarchy
 * - Configuring keyboard dimensions for the swipe pipeline
 * - Setting up GlobalLayoutListener for accurate coordinate mapping
 * - Cleaning up when predictions are disabled
 *
 * The setup handler pattern simplifies onStartInputView() by consolidating
 * all prediction-related view setup into a single operation.
 *
 * This utility is extracted from CleverKeysService.java as part of Phase 4 refactoring
 * to reduce the main class size (v1.32.400).
 *
 * @since v1.32.400
 */
class PredictionViewSetup(
    private val keyboard2: CleverKeysService,
    private val config: Config,
    private val keyboardView: Keyboard2View,
    private val predictionCoordinator: PredictionCoordinator?,
    private val inputCoordinator: InputCoordinator?,
    private val suggestionHandler: SuggestionHandler?,
    private val receiver: KeyboardReceiver?,
    private val emojiPane: ViewGroup?
) {
    /**
     * Result of prediction view setup.
     *
     * @property inputView The view to set as input view (container or keyboard view)
     * @property suggestionBar The created suggestion bar (null if predictions disabled)
     * @property inputViewContainer The input view container (null if predictions disabled)
     * @property contentPaneContainer The content pane container (null if predictions disabled)
     * @property topPane The topPane FrameLayout (null if predictions disabled)
     * @property scrollView The scrollView with suggestion bar (null if predictions disabled)
     */
    data class SetupResult(
        val inputView: View,
        val suggestionBar: SuggestionBar?,
        val inputViewContainer: LinearLayout?,
        val contentPaneContainer: android.widget.FrameLayout?,
        val topPane: android.widget.FrameLayout?,
        val scrollView: android.widget.HorizontalScrollView?
    )

    /**
     * Setup prediction views and components.
     *
     * Handles two scenarios:
     * 1. Predictions enabled: Initialize engines, create suggestion bar, setup dimensions
     * 2. Predictions disabled: Clean up and return keyboard view
     *
     * @param existingSuggestionBar The current suggestion bar (null if not yet created)
     * @param existingInputViewContainer The current input view container (null if not yet created)
     * @param existingContentPaneContainer The current content pane container (null if not yet created)
     * @return SetupResult containing the input view and created components
     */
    fun setupPredictionViews(
        existingSuggestionBar: SuggestionBar?,
        existingInputViewContainer: LinearLayout?,
        existingContentPaneContainer: android.widget.FrameLayout?,
        existingTopPane: android.widget.FrameLayout?,
        existingScrollView: android.widget.HorizontalScrollView?
    ): SetupResult {
        // A theme change inflates a NEW keyboard view (CleverKeysService.onThemeChanged and the
        // stale-theme branch of onStartInputView) while the container built around the OLD one
        // persists. Reusing that container kept showing the old keyboard, so a theme switch —
        // and Monet Auto following system dark mode — never appeared until the IME process
        // restarted (Saga, 2026-10-07). When the container does not hold THIS view, rebuild the
        // whole hierarchy; the suggestion bar is themed too, so it is rebuilt with it.
        if (existingInputViewContainer != null && keyboardView.parent !== existingInputViewContainer) {
            return setupPredictionViews(null, null, null, null, null)
        }

        // Check if word prediction or swipe typing is enabled
        if (config.word_prediction_enabled || config.swipe_typing_enabled) {
            // Re-wire the view's predictor handle whenever a prediction-capable input view is
            // built. `setSwipeTypingComponents` is null-tolerant and idempotent; the initial
            // (unconditional) wiring happens in KeyboardComponentGraph.wireSwipeTypingComponents.
            if (predictionCoordinator != null) {
                keyboardView.setSwipeTypingComponents(
                    predictionCoordinator.getWordPredictor(),
                    keyboard2
                )
            }

            // Create suggestion bar if needed
            var suggestionBar = existingSuggestionBar
            var inputViewContainer: LinearLayout? = existingInputViewContainer
            var contentPaneContainer = existingContentPaneContainer
            // CRITICAL: Use existing references - don't try to extract from hierarchy
            // because topPane's child changes between scrollView and contentPaneContainer
            var topPane: android.widget.FrameLayout? = existingTopPane
            var scrollView: android.widget.HorizontalScrollView? = existingScrollView

            if (suggestionBar == null) {
                // Initialize suggestion bar and input view hierarchy
                val theme = keyboardView.getTheme()
                val result = SuggestionBarPane.initialize(
                    keyboard2,
                    theme,
                    config.suggestion_bar_opacity,
                    config.clipboard_pane_height_percent
                )

                // One line per (re)build — rare (first show, theme change): names the theme and
                // the colours the bar was given, so a device report can be checked from logcat.
                theme?.let {
                    android.util.Log.i("PredictionViewSetup", "Suggestion bar built: theme=${config.themeName} " +
                        "text=#%08X highlight=#%08X bg=#%08X".format(
                            it.suggestionTextColor, it.suggestionHighConfidenceColor, it.suggestionBackgroundColor))
                }
                inputViewContainer = result.inputViewContainer
                suggestionBar = result.suggestionBar
                contentPaneContainer = result.contentPaneContainer
                topPane = result.topPane
                scrollView = result.scrollView

                // Register suggestion selection listener
                suggestionBar?.setOnSuggestionSelectedListener(keyboard2)

                // Pin optional 1-tap buttons on the suggestion bar: Emoji (left) and Voice (right).
                val barPrefs = try {
                    DirectBootAwarePreferences.get_shared_preferences(keyboard2)
                } catch (_: Exception) {
                    null
                }
                SuggestionBarPane.attachSideButtons(
                    context = keyboard2,
                    topPane = result.topPane,
                    scrollView = result.scrollView,
                    suggestionBar = result.suggestionBar,
                    theme = theme,
                    opacity = config.suggestion_bar_opacity,
                    showEmoji = barPrefs?.getBoolean(SuggestionBarPane.PREF_EMOJI_BUTTON, true) ?: true,
                    showVoice = barPrefs?.getBoolean(SuggestionBarPane.PREF_VOICE_BUTTON, true) ?: true,
                    onEmojiClick = { keyboard2.onEmojiButtonClicked() },
                    onVoiceClick = { keyboard2.onVoiceInputKey() },
                    onVoiceLongClick = { keyboard2.onVoiceTranslateKey() },
                )

                // Calculate heights for topPane resizing
                val suggestionBarHeight = SuggestionBarPane.stripHeightPx(keyboard2)
                val contentPaneHeight = SuggestionBarPane.calculateContentPaneHeight(
                    keyboard2,
                    config.clipboard_pane_height_percent
                )

                // Propagate suggestion bar and view references to managers
                val suggestionBarPropagator = SuggestionBarPropagator.create(
                    inputCoordinator,
                    suggestionHandler,
                    receiver
                )
                suggestionBarPropagator.propagateAll(
                    suggestionBar,
                    emojiPane,
                    contentPaneContainer,
                    result.topPane,
                    result.scrollView,
                    suggestionBarHeight,
                    contentPaneHeight
                )

                // CRITICAL FIX: Remove keyboardView from existing parent (e.g. Window)
                // before adding to new container to prevent IllegalStateException
                (keyboardView.parent as? android.view.ViewGroup)?.removeView(keyboardView)
                // Add keyboard with wrap_content height
                val keyboardParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                inputViewContainer?.addView(keyboardView, keyboardParams)
            } else {
                // CRITICAL FIX: If views already exist, we MUST still propagate them to the receiver/managers
                // because the receiver/managers might have been recreated (e.g. onStartInputView)
                // while the views persisted.
                // NOTE: topPane and scrollView are now passed in as parameters, not extracted from hierarchy
                // This fixes the bug where scrollView becomes null when content pane is showing

                // Calculate heights for topPane resizing
                val suggestionBarHeight = SuggestionBarPane.stripHeightPx(keyboard2)
                val contentPaneHeight = SuggestionBarPane.calculateContentPaneHeight(
                    keyboard2,
                    config.clipboard_pane_height_percent
                )

                android.util.Log.i("PredictionViewSetup", "Else branch: topPane=$topPane, scrollView=$scrollView, suggestionBarHeight=$suggestionBarHeight, contentPaneHeight=$contentPaneHeight")

                val suggestionBarPropagator = SuggestionBarPropagator.create(
                    inputCoordinator,
                    suggestionHandler,
                    receiver
                )
                suggestionBarPropagator.propagateAll(
                    suggestionBar,
                    emojiPane,
                    contentPaneContainer,
                    topPane,
                    scrollView,
                    suggestionBarHeight,
                    contentPaneHeight
                )
            }

            // Determine which view to use as input view
            val inputView = inputViewContainer ?: keyboardView

            // #148: if this container was first built while predictions were disabled, the
            // suggestion strip is collapsed to 0 height — restore it now (only in suggestion
            // mode; a showing content pane owns the height until it closes).
            topPane?.let { top ->
                val stripHeight = SuggestionBarPane.stripHeightPx(keyboard2)
                if (scrollView?.parent == top && top.layoutParams != null &&
                    top.layoutParams.height != stripHeight
                ) {
                    top.layoutParams.height = stripHeight
                    // A pane or autofill chips closed while predictions were off left the bar's
                    // scroll view an explicit height of 0 (switchToSuggestionBarMode).
                    scrollView?.layoutParams?.height = stripHeight
                    top.requestLayout()
                }
            }

            // topPane and scrollView are now tracked throughout the method
            return SetupResult(inputView, suggestionBar, inputViewContainer, contentPaneContainer, topPane, scrollView)
        } else {
            // #148 (ARC-002): predictions disabled must NOT collapse the whole container to the
            // bare keyboard view. With no contentPaneContainer, every pane opener
            // (KeyboardReceiver SWITCH_EMOJI/SWITCH_CLIPBOARD/SWITCH_GIF) takes its
            // `setInputView(pane)` fallback and REPLACES the keyboard until the pane closes —
            // deterministic on every device, not the "HyperOS-specific" mystery #148 was filed
            // as. Build the same hierarchy with the suggestion strip collapsed to 0 height so
            // panes overlay above a still-visible keyboard exactly as in the enabled mode.
            var suggestionBar = existingSuggestionBar
            var inputViewContainer: LinearLayout? = existingInputViewContainer
            var contentPaneContainer = existingContentPaneContainer
            var topPane: android.widget.FrameLayout? = existingTopPane
            var scrollView: android.widget.HorizontalScrollView? = existingScrollView

            if (suggestionBar == null) {
                val theme = keyboardView.getTheme()
                val result = SuggestionBarPane.initialize(
                    keyboard2,
                    theme,
                    config.suggestion_bar_opacity,
                    config.clipboard_pane_height_percent
                )
                inputViewContainer = result.inputViewContainer
                suggestionBar = result.suggestionBar
                contentPaneContainer = result.contentPaneContainer
                topPane = result.topPane
                scrollView = result.scrollView
                suggestionBar.setOnSuggestionSelectedListener(keyboard2)

                (keyboardView.parent as? android.view.ViewGroup)?.removeView(keyboardView)
                inputViewContainer.addView(
                    keyboardView,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
            }

            // Propagate with suggestionBarHeight = 0: hideContentPane restores the strip to
            // this stored height, so pane close returns to a 0-height (invisible) strip
            // rather than an empty 40 dp suggestion row.
            val contentPaneHeight = SuggestionBarPane.calculateContentPaneHeight(
                keyboard2,
                config.clipboard_pane_height_percent
            )
            SuggestionBarPropagator.create(
                inputCoordinator,
                suggestionHandler,
                receiver
            ).propagateAll(
                suggestionBar,
                emojiPane,
                contentPaneContainer,
                topPane,
                scrollView,
                0,
                contentPaneHeight
            )

            // Collapse the strip now unless a content pane currently owns topPane. Autofill chips
            // (H-8), a message or the voice indicator on the bar keep it open; KeyboardReceiver
            // (setInlineChipsShowing, setBarOverlayActive) collapses it when they go.
            val barInUse = suggestionBar.isInInlineAutofillMode() || suggestionBar.isShowingOverlayContent()
            val stripHeight = if (barInUse) SuggestionBarPane.stripHeightPx(keyboard2) else 0
            topPane?.let { top ->
                if (scrollView?.parent == top && top.layoutParams != null &&
                    top.layoutParams.height != stripHeight
                ) {
                    top.layoutParams.height = stripHeight
                    top.requestLayout()
                }
            }

            val inputView: View = inputViewContainer ?: keyboardView
            return SetupResult(inputView, suggestionBar, inputViewContainer, contentPaneContainer, topPane, scrollView)
        }
    }

    companion object {
        /**
         * Create a PredictionViewSetup.
         *
         * @param keyboard2 The CleverKeysService service
         * @param config The configuration
         * @param keyboardView The keyboard view
         * @param predictionCoordinator The prediction coordinator
         * @param inputCoordinator The input coordinator (nullable)
         * @param suggestionHandler The suggestion handler (nullable)
         * @param receiver The keyboard receiver (nullable)
         * @param emojiPane The emoji pane (nullable)
         * @return A new PredictionViewSetup instance
         */
        @JvmStatic
        fun create(
            keyboard2: CleverKeysService,
            config: Config,
            keyboardView: Keyboard2View,
            predictionCoordinator: PredictionCoordinator?,
            inputCoordinator: InputCoordinator?,
            suggestionHandler: SuggestionHandler?,
            receiver: KeyboardReceiver?,
            emojiPane: ViewGroup?
        ): PredictionViewSetup {
            return PredictionViewSetup(
                keyboard2,
                config,
                keyboardView,
                predictionCoordinator,
                inputCoordinator,
                suggestionHandler,
                receiver,
                emojiPane
            )
        }
    }
}
