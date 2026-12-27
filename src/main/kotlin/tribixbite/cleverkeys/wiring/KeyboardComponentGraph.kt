package tribixbite.cleverkeys

import android.content.Context
import android.content.res.Resources
import android.os.Handler
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/**
 * ARC-072 slice 3 — the keyboard's hand-written composition root.
 *
 * This class absorbed the six `*Initializer` factory files (Manager / Prediction /
 * Propagator / Receiver / SubtypeLayout / SuggestionBar, ~841 lines): each was a
 * `create()` + `initialize()` that newed up objects and returned a result holder —
 * exactly what a composition root does, spread over six files. The construction logic
 * lives here now, in one place, in dependency order. No DI framework: `by lazy` gives
 * the ordering + single-instance semantics a hand-written graph needs, and it stays
 * debuggable/steppable.
 *
 * Shape of the graph:
 *  - **`by lazy` vals** for stable one-shot singletons ([managers], [suggestionBridge]).
 *    `CleverKeysService.onCreate` reads them in its (unchanged) wiring order, so
 *    construction order and every side effect are identical to the retired Initializers.
 *  - **explicit functions** for the phases with temporal coupling to service-mutable
 *    state ([wireSwipeTypingComponents], [buildConfigPropagator], [refreshSubtypeAndLayout],
 *    [createReceiverIfNeeded]) — they run more than once and/or read `LayoutManager` /
 *    `SubtypeManager` references the service owns and replaces over its lifetime, so a
 *    lazy would freeze the wrong instant.
 *
 * The Bridges (KeyEventReceiverBridge, LayoutBridge, SuggestionBridge) are KEPT — they
 * are genuine delegation seams the service forwards through, not wiring — and co-located
 * in this `wiring/` directory.
 *
 * Dir-only grouping (ARC-048 R4 convention): the file keeps `package tribixbite.cleverkeys`
 * so nothing outside the tree layout changes. Pinned by [WiringCompositionRootDriftTest].
 */
class KeyboardComponentGraph(
    private val service: CleverKeysService,
    private val config: Config,
    private val keyboardViewProvider: () -> Keyboard2View,
    private val keyEventHandler: KeyEventHandler,
    private val handler: Handler,
    private val receiverBridge: KeyEventReceiverBridge,
) {

    /**
     * Audit A-2: the graph never captures the view instance. `onThemeChanged` and the
     * stale-theme branch of `onStartInputView` replace the service's `_keyboardView`;
     * everything the graph builds that needs the view gets the PROVIDER, so calls always
     * resolve to the live view. Pinned by [KeyboardViewLateBindingDriftTest].
     */
    private val keyboardView: Keyboard2View get() = keyboardViewProvider()

    /**
     * The manager cluster (formerly `ManagerInitializer.InitializationResult`).
     *
     * Cross-dependencies:
     *  - InputCoordinator requires contextTracker, predictionCoordinator, keyboardView
     *  - SuggestionHandler requires contextTracker, predictionCoordinator,
     *    contractionManager, keyEventHandler
     *
     * SuggestionBar references are set later (onStartInputView) via SuggestionBarPropagator.
     */
    data class Managers(
        val contractionManager: ContractionManager,
        val clipboardManager: ClipboardManager,
        val contextTracker: PredictionContextTracker,
        val predictionCoordinator: PredictionCoordinator,
        val inputCoordinator: InputCoordinator,
        val suggestionHandler: SuggestionHandler,
        val mlDataCollector: MLDataCollector,
    )

    /**
     * Builds the manager cluster in dependency order (formerly `ManagerInitializer.initialize()`,
     * v1.32.388). One-shot: the first read constructs everything below, later reads reuse it.
     *
     * Order (unchanged): ContractionManager → ClipboardManager → PredictionContextTracker →
     * PredictionCoordinator (+`initialize()`, which loads the dictionary) → InputCoordinator →
     * SuggestionHandler (+ delegate wiring) → MLDataCollector. (KeyboardDimensionsHelper, built
     * between those two until 2026-10-28, was deleted: no production caller — todo 13c.)
     */
    val managers: Managers by lazy {
        MemoryProbe.reset()
        MemoryProbe.mark("init.enter", settle = true)

        // Contraction mappings for apostrophe insertion, scoped to the languages the user
        // actually selected (v1.32.341; language-scoped 2026-08-19).
        //
        // This used to load the English base, then the primary language, then English AGAIN
        // unconditionally — so a German user got "I'm" when typing `im` (rank 16) and a French
        // user got "don't" for `dont` (rank 104), because the base loaded first and both
        // loaders are earlier-wins. loadTypingMappings encodes the precedence: primary,
        // then secondary, then the English base ONLY if English is one of the two.
        //
        // GH #186/#61: the ACTIVE languages (Config resolves the current layout's binding), the
        // same pair ActiveLanguageSync reloads with on every later language change.
        val contractionManager = ContractionManager(service)
        contractionManager.loadTypingMappings(config.primary_language, config.active_secondary_language)
        // Before the first unlock the pack directory is unreadable; reload once it is.
        contractionManager.reloadAfterFirstUnlock(DirectBootManager.getInstance(service)) { config.activeLanguages() }
        MemoryProbe.mark("init.contractionManager", settle = true) {
            "known=${contractionManager.getTotalKnownCount()}"
        }

        // Clipboard manager (v1.32.349)
        val clipboardManager = ClipboardManager(service, config)

        // Prediction context tracker (v1.32.342)
        val contextTracker = PredictionContextTracker()
        MemoryProbe.mark("init.clipboard+contextTracker", settle = true)

        // Prediction coordinator (v1.32.346)
        val predictionCoordinator = PredictionCoordinator(service, config)
        // Audit A.1: one contraction authority — the predictor's alias rewrite obeys the typing
        // mappings' cross-language demotions (fr + en `my` is not `m'y`).
        predictionCoordinator.setContractionDemotions(contractionManager)
        // v1.1.90: CRITICAL - Must call initialize() to load the dictionary
        predictionCoordinator.initialize()
        MemoryProbe.mark("init.predictionCoordinator", settle = true)

        // Input coordinator (v1.32.350). SuggestionBar is set later in onStartInputView.
        val inputCoordinator = InputCoordinator(
            service,
            config,
            contextTracker,
            predictionCoordinator,
            null, // suggestionBar created later
            keyboardViewProvider
        )

        // Suggestion handler (v1.32.361)
        val suggestionHandler = SuggestionHandler(
            service,
            config,
            contextTracker,
            predictionCoordinator,
            contractionManager,
            keyEventHandler
        )

        // WP9 R-1 steps 4-6: wire the unified delegates now that both exist. MANDATORY since
        // step 6 — InputCoordinator has no fallback pipelines anymore. SuggestionHandler owns
        // the whole swipe-results flow (possessives, password guard, THE single commit engine)
        // and the cursor-sync prediction+post phase (guarded pipeline, R-7). Bookkeeping
        // (debounce, cursor sync, swipe gesture/ML capture) stays in InputCoordinator.
        inputCoordinator.setSwipeResultDelegate(suggestionHandler)
        // Swipes and bar taps while an inline panel field owns typing go to that field.
        suggestionHandler.setInlineTargetProvider(keyEventHandler::activeInlineTarget)
        inputCoordinator.setCursorSyncDelegate(suggestionHandler)

        // ML data collector (v1.32.370)
        val mlDataCollector = MLDataCollector(service)
        MemoryProbe.mark("init.done", settle = true)

        Managers(
            contractionManager,
            clipboardManager,
            contextTracker,
            predictionCoordinator,
            inputCoordinator,
            suggestionHandler,
            mlDataCollector
        )
    }

    /**
     * GH #186/#61 — the ONE language-change path ([ActiveLanguageSync]). The service feeds it
     * [Config.activeLanguages] after every Config refresh, so a layout switch onto or off a
     * layout with a language binding, a Settings selector, a language toggle and a backup import
     * all reload through the same diff. Seeded with the languages the [managers] cluster was
     * just constructed with (the service reads this right after the managers), so startup does
     * not reload a dictionary it already loaded.
     */
    val activeLanguageSync: ActiveLanguageSync by lazy {
        val coordinator = predictionCoordinator
        val contractions = contractionManager
        ActiveLanguageSync(config.activeLanguages(), object : ActiveLanguageSync.Sink {
            override fun reloadPrimary(language: String) =
                coordinator.reloadWordPredictorDictionary(language)

            override fun reloadSecondary(language: String?) =
                coordinator.reloadWordPredictorSecondaryDictionary(language ?: LanguageDisplayNames.NONE)

            // Same policy method as the construction-time load above (language-scoped
            // precedence: primary, then secondary, then English only if selected).
            override fun reloadContractions(primary: String, secondary: String?) =
                contractions.loadTypingMappings(primary, secondary)

            override fun rewarmSwipe() = CleverKeysService.requestGeometricRewarm()

            override fun announce(active: ActiveLanguages) = service.announceLayoutLanguage(active.primary)
        }, initialSwissSpelling = config.german_swiss_spelling)
    }

    // Convenience reads — each forces the [managers] cluster on first access.
    val contractionManager: ContractionManager get() = managers.contractionManager
    val clipboardManager: ClipboardManager get() = managers.clipboardManager
    val contextTracker: PredictionContextTracker get() = managers.contextTracker
    val predictionCoordinator: PredictionCoordinator get() = managers.predictionCoordinator
    val inputCoordinator: InputCoordinator get() = managers.inputCoordinator
    val suggestionHandler: SuggestionHandler get() = managers.suggestionHandler
    val mlDataCollector: MLDataCollector get() = managers.mlDataCollector

    /**
     * Suggestion/prediction delegation bridge (v1.32.406). Kept as a Bridge — the service
     * forwards suggestion callbacks through it; only its construction moved here.
     */
    val suggestionBridge: SuggestionBridge by lazy {
        SuggestionBridge.create(
            service,
            suggestionHandler,
            mlDataCollector,
            inputCoordinator,
            contextTracker,
            predictionCoordinator,
            keyboardViewProvider
        )
    }

    /**
     * Wires the view's service handle and (when predictions/swipe are enabled) loads the
     * prediction models synchronously. Formerly `PredictionInitializer.initializeIfEnabled()`
     * (v1.32.405/v1.32.529).
     *
     * The FIRST `setSwipeTypingComponents` call runs UNCONDITIONALLY — outside every config
     * check, before any model loading, and with no engine-readiness gate.
     *
     * Despite the name, `setSwipeTypingComponents` is what gives `Keyboard2View` its
     * `_keyboard2` reference, and that handle is load-bearing far beyond word swipes:
     * custom short swipes (`onCustomShortSwipe` returns early with "no service reference"
     * without it), suggestion-bar messages, the selection menu, and the primary/secondary
     * language toggles all go through it. **No subkey behaviour may depend on prediction
     * or swipe-typing settings** — a user with both switched off still gets their custom
     * subkey gestures, which is the whole point of the Short Swipe Customization feature.
     *
     * Three wrong gates lived here, each narrower than the last was assumed to be:
     *  1. `isSwipeTypingAvailable()`, then literally "the transformer engine is built" —
     *     the wrong dependency twice over, since this call passes the word predictor and
     *     the service handle and touched that engine not at all. It only ever worked
     *     because something always built the engine eagerly.
     *  2. `swipe_typing_enabled`, which still stranded users who keep swipe typing off.
     *  3. the enclosing `word_prediction_enabled || swipe_typing_enabled`, which stranded
     *     users who have BOTH off.
     * When that build became conditional on routing, gate 1 went permanently false in CTC
     * mode, the call stopped happening, and `_keyboard2` stayed null — killing word swipes
     * and user-created subkey short swipes together, while layout-defined subkeys kept
     * working because they never take this path. The gate is gone; keep it gone.
     *
     * `setSwipeTypingComponents` is null-tolerant by signature, so passing a not-yet-built
     * predictor is safe: the predictor is re-read per gesture, the service handle is not.
     */
    fun wireSwipeTypingComponents() {
        keyboardView.setSwipeTypingComponents(
            predictionCoordinator.getWordPredictor(),
            service
        )

        if (config.word_prediction_enabled || config.swipe_typing_enabled) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                android.util.Log.d("KeyboardComponentGraph", "Starting model initialization (synchronous)...")
            }
            val startTime = System.currentTimeMillis()

            // OPTIMIZATION v1.32.529: load models synchronously to guarantee the first swipe
            // works (236ms load, instant after — the singleton persists for the app lifecycle).
            predictionCoordinator.initialize()

            val loadTime = System.currentTimeMillis() - startTime
            android.util.Log.i("KeyboardComponentGraph", "✅ Models loaded in ${loadTime}ms (ready for swipes)")

            // Re-push the predictor now that it exists; the handle above was wired before the
            // synchronous load, so on a cold start the first call passed null for it.
            keyboardView.setSwipeTypingComponents(
                predictionCoordinator.getWordPredictor(),
                service
            )
        }
    }

    /**
     * Creates + registers the DebugModePropagator and builds the ConfigPropagator.
     * Formerly `PropagatorInitializer.initialize()` (v1.32.396).
     *
     * [layoutManager] and [subtypeManager] are parameters (not graph reads) because the
     * service owns and replaces those references over its lifetime; at onCreate time both
     * are still null — same values the retired Initializer captured.
     */
    fun buildConfigPropagator(
        debugLoggerImpl: SuggestionHandler.DebugLogger,
        debugLoggingManager: DebugLoggingManager,
        layoutManager: LayoutManager?,
        subtypeManager: SubtypeManager?,
    ): ConfigPropagator {
        // Create debug mode propagator and register it with the debug logging manager
        val debugModePropagator = DebugModePropagator.create(
            suggestionHandler,
            predictionCoordinator,
            debugLoggerImpl,
            debugLoggingManager
        )
        debugLoggingManager.registerDebugModeListener(debugModePropagator)

        // Build config propagator with all managers
        return ConfigPropagator.builder()
            .setClipboardManager(clipboardManager)
            .setPredictionCoordinator(predictionCoordinator)
            .setInputCoordinator(inputCoordinator)
            .setSuggestionHandler(suggestionHandler)
            .setLayoutManager(layoutManager)
            .setKeyboardViewProvider(keyboardViewProvider)
            .setSubtypeManager(subtypeManager)
            .build()
    }

    /**
     * Result of subtype + layout refresh (formerly `SubtypeLayoutInitializer.InitializationResult`).
     *
     * @property layoutBridge non-null ONLY when the LayoutManager was just created (first call);
     *   callers must not overwrite an existing bridge with null.
     */
    data class SubtypeLayoutResult(
        val subtypeManager: SubtypeManager,
        val layoutManager: LayoutManager?,
        val layoutBridge: LayoutBridge?,
    )

    /**
     * Refreshes the IME subtype and creates/updates the LayoutManager (+LayoutBridge on first
     * call). Formerly `SubtypeLayoutInitializer.refreshSubtypeAndLayout()` (v1.32.409).
     *
     * Not a lazy: it runs on every subtype change and takes the service's CURRENT manager
     * references, updating in place when they already exist.
     */
    fun refreshSubtypeAndLayout(
        existingSubtypeManager: SubtypeManager?,
        existingLayoutManager: LayoutManager?,
        resources: Resources,
        changedTo: android.view.inputmethod.InputMethodSubtype? = null,
    ): SubtypeLayoutResult {
        // Initialize SubtypeManager if needed (lazy initialization)
        val subtypeManager = existingSubtypeManager ?: SubtypeManager(service)

        // Refresh subtype and get default layout. gh #160: when this refresh is driven by
        // onCurrentInputMethodSubtypeChanged the delivered subtype is passed through and wins
        // over the IMM re-derivation (stale/aliased answers) — see SubtypeManager.refreshSubtype.
        val resolved = subtypeManager.refreshSubtype(config, resources, changedTo)
        val defaultLayout = resolved ?: KeyboardData.load(resources, R.raw.latn_qwerty_us)

        // Update or create LayoutManager
        val layoutManager: LayoutManager?
        val layoutBridge: LayoutBridge?

        if (existingLayoutManager != null && defaultLayout != null) {
            // Update existing LayoutManager with locale layout
            // A fallback (resolution failed) is not a subtype change: it must not move the user's
            // selection (review 2026-11-14 M13).
            existingLayoutManager.setLocaleTextLayout(defaultLayout, followSelection = resolved != null)
            layoutManager = existingLayoutManager
            layoutBridge = null // Don't recreate bridge
        } else if (defaultLayout != null) {
            // First call - initialize LayoutManager with default layout, plus its bridge
            layoutManager = LayoutManager(service, config, defaultLayout)
            layoutBridge = LayoutBridge.create(layoutManager, keyboardViewProvider)
        } else {
            // defaultLayout is null - return null result
            layoutManager = null
            layoutBridge = null
        }

        return SubtypeLayoutResult(subtypeManager, layoutManager, layoutBridge)
    }

    /**
     * Lazily creates the KeyboardReceiver and registers it on the KeyEventReceiverBridge.
     * Formerly `ReceiverInitializer.initializeIfNeeded()` (v1.32.397).
     *
     * @param existingReceiver the current receiver (returned unchanged when non-null)
     * @return the existing receiver, a newly created one, or null when layoutManager /
     *   subtypeManager are not ready yet (creation deferred to a later onStartInputView)
     */
    fun createReceiverIfNeeded(
        existingReceiver: KeyboardReceiver?,
        layoutManager: LayoutManager?,
        subtypeManager: SubtypeManager?,
    ): KeyboardReceiver? {
        // Return existing receiver if already created
        if (existingReceiver != null) {
            return existingReceiver
        }

        // Cannot create receiver without layoutManager or subtypeManager - defer until initialized
        if (layoutManager == null || subtypeManager == null) {
            return null
        }

        // Create new KeyboardReceiver with all dependencies
        val newReceiver = KeyboardReceiver(
            service,
            service,
            keyboardViewProvider,
            layoutManager,
            clipboardManager,
            contextTracker,
            inputCoordinator,
            subtypeManager,
            handler
        )

        // Set receiver on bridge for KeyEventHandler delegation
        receiverBridge.setReceiver(newReceiver)

        return newReceiver
    }
}

/**
 * Suggestion-bar pane construction + pane/strip mode switching (formerly
 * `SuggestionBarInitializer`, v1.32.381). Static view plumbing rather than service wiring,
 * so it stays an object; it lives in this file because its `initialize` is construction —
 * the same composition concern as the graph above. Callers: PredictionViewSetup (build +
 * height), KeyboardReceiver (pane/strip switching).
 *
 * Simplified approach: no ViewFlipper. Just a topPane FrameLayout that contains either the
 * scrollView (suggestion bar) or contentPaneContainer (emoji/clipboard). Views are swapped
 * by removing/adding children.
 *
 * Hierarchy:
 * - inputViewContainer (LinearLayout, VERTICAL)
 *   - topPane (FrameLayout) - contains either scrollView OR contentPaneContainer
 *   - keyboardView (added by caller)
 */
object SuggestionBarPane {

    /**
     * Result of suggestion bar initialization.
     */
    data class InitializationResult(
        val inputViewContainer: LinearLayout,
        val suggestionBar: SuggestionBar,
        val contentPaneContainer: FrameLayout,
        val scrollView: HorizontalScrollView,
        val topPane: FrameLayout,
    )

    /** The suggestion strip's height: the 40 dp row topPane starts with. */
    @JvmStatic
    fun stripHeightPx(context: Context): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        40f,
        context.resources.displayMetrics
    ).toInt()

    /**
     * Initialize suggestion bar and input view container.
     */
    @JvmStatic
    fun initialize(
        context: Context,
        theme: Theme?,
        opacity: Int,
        clipboardPaneHeightPercent: Int
    ): InitializationResult {
        // Root container - NO gravity setting, just stack vertically
        val inputViewContainer = LinearLayout(context)
        inputViewContainer.orientation = LinearLayout.VERTICAL

        // Create suggestion bar with theme
        val suggestionBar = if (theme != null) {
            SuggestionBar(context, theme)
        } else {
            SuggestionBar(context)
        }
        suggestionBar.setOpacity(opacity)

        // Wrap suggestion bar in horizontal scroll view
        val scrollView = HorizontalScrollView(context)
        scrollView.isHorizontalScrollBarEnabled = false
        scrollView.isFillViewport = true

        val suggestionParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        suggestionBar.layoutParams = suggestionParams
        scrollView.addView(suggestionBar)

        // Create content pane container (for clipboard/emoji)
        val contentPaneContainer = FrameLayout(context)

        val suggestionBarHeight = stripHeightPx(context)

        // Create topPane - a simple FrameLayout that holds the current view
        val topPane = FrameLayout(context)
        topPane.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            suggestionBarHeight
        )

        // Set scrollView to fill topPane
        scrollView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )

        // Start with scrollView (suggestion bar)
        topPane.addView(scrollView)

        // Add topPane to container (keyboard view added by caller)
        inputViewContainer.addView(topPane)

        return InitializationResult(
            inputViewContainer,
            suggestionBar,
            contentPaneContainer,
            scrollView,
            topPane
        )
    }

    const val EMOJI_BUTTON_TAG = "suggestion_bar_emoji_button"
    const val MIC_BUTTON_TAG = "suggestion_bar_mic_button"
    const val PREF_EMOJI_BUTTON = "suggestion_bar_emoji_button"
    const val PREF_VOICE_BUTTON = "suggestion_bar_voice_button"
    private const val SIDE_BUTTON_WIDTH_DP = 48
    private const val VOICE_TRANSLATE_HOLD_MS = 1_000L
    private const val TRANSLATE_HOLD_VIBRATE_MS = 60L

    private fun sideButtonBackground(bgColor: Int, rippleColor: Int): android.graphics.drawable.Drawable {
        val base = android.graphics.drawable.ColorDrawable(bgColor)
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
            android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(rippleColor),
                base,
                android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE),
            )
        } else {
            base
        }
    }

    /**
     * Attach optional pinned buttons to the suggestion bar strip:
     * - Emoji toggle button on the far LEFT (`Gravity.START`), when [showEmoji] is true.
     * - Voice input mic button on the far RIGHT (`Gravity.END`), when [showVoice] is true.
     * Reserves left/right padding on [scrollView] only for visible buttons, and hides both while
     * [suggestionBar] is showing its active voice status bar so the visualizer gets full width.
     */
    @JvmStatic
    fun attachSideButtons(
        context: Context,
        topPane: FrameLayout,
        scrollView: HorizontalScrollView,
        suggestionBar: SuggestionBar,
        theme: Theme?,
        opacity: Int,
        showEmoji: Boolean,
        showVoice: Boolean,
        onEmojiClick: () -> Unit,
        onVoiceClick: () -> Unit,
        onVoiceLongClick: (() -> Unit)? = null,
    ) {
        topPane.findViewWithTag<android.view.View>(EMOJI_BUTTON_TAG)?.let { topPane.removeView(it) }
        topPane.findViewWithTag<android.view.View>(MIC_BUTTON_TAG)?.let { topPane.removeView(it) }

        val dm = context.resources.displayMetrics
        val widthPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, SIDE_BUTTON_WIDTH_DP.toFloat(), dm).toInt()
        val heightPx = stripHeightPx(context)

        val bgBase = theme?.suggestionBackgroundColor?.takeIf { it != 0 } ?: 0xFF1A1A1A.toInt()
        val bgAlpha = ((opacity.coerceIn(0, 100) * 255) / 100)
        val bgColor = android.graphics.Color.argb(
            bgAlpha,
            android.graphics.Color.red(bgBase),
            android.graphics.Color.green(bgBase),
            android.graphics.Color.blue(bgBase),
        )
        val iconColor = theme?.suggestionTextColor?.takeIf { it != 0 } ?: android.graphics.Color.WHITE
        val rippleColor = android.graphics.Color.argb(
            64,
            android.graphics.Color.red(iconColor),
            android.graphics.Color.green(iconColor),
            android.graphics.Color.blue(iconColor),
        )
        val pad = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 11f, dm).toInt()
        val zPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 4f, dm)

        scrollView.clipToPadding = false

        val emojiBtn = android.widget.ImageButton(context).apply {
            tag = EMOJI_BUTTON_TAG
            setImageResource(R.drawable.ic_suggestion_emoji)
            setColorFilter(iconColor)
            background = sideButtonBackground(bgColor, rippleColor)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            setPadding(pad, pad, pad, pad)
            contentDescription = context.getString(R.string.key_descr_switch_emoji)
            isClickable = true
            isFocusable = true
            translationZ = zPx
            setOnClickListener { v ->
                Config.globalConfigOrNull()?.let { cfg ->
                    VibratorCompat.vibrate(v, cfg, HapticEvent.KEY_PRESS)
                }
                onEmojiClick()
            }
            // Keep the far-left edge tap target from being swallowed by Android's Back gesture.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                addOnLayoutChangeListener { v, left, top, right, bottom, _, _, _, _ ->
                    if (right > left && bottom > top) {
                        v.systemGestureExclusionRects = listOf(android.graphics.Rect(0, 0, right - left, bottom - top))
                    }
                }
            }
            layoutParams = FrameLayout.LayoutParams(widthPx, heightPx, Gravity.TOP or Gravity.START)
        }
        val micBtn = android.widget.ImageButton(context).apply {
            tag = MIC_BUTTON_TAG
            setImageResource(R.drawable.ic_voice_mic)
            setColorFilter(iconColor)
            background = sideButtonBackground(bgColor, rippleColor)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            setPadding(pad, pad, pad, pad)
            contentDescription = context.getString(R.string.key_descr_voice_input)
            isClickable = true
            isFocusable = true
            translationZ = zPx
            val holdHandler = Handler(android.os.Looper.getMainLooper())
            var triggeredTranslate = false
            val holdRunnable = Runnable {
                val callback = onVoiceLongClick ?: return@Runnable
                triggeredTranslate = true
                setImageResource(R.drawable.ic_voice_translate)
                // Distinct firm pulse so the user feels Translate mode kick in at 2 seconds.
                val vib = context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
                if (vib != null && vib.hasVibrator()) {
                    try {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                            vib.vibrate(
                                android.os.VibrationEffect.createOneShot(
                                    TRANSLATE_HOLD_VIBRATE_MS,
                                    android.os.VibrationEffect.DEFAULT_AMPLITUDE,
                                )
                            )
                        } else {
                            @Suppress("DEPRECATION")
                            vib.vibrate(TRANSLATE_HOLD_VIBRATE_MS)
                        }
                    } catch (_: Exception) {
                        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    }
                } else {
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                }
                callback()
            }
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        triggeredTranslate = false
                        v.isPressed = true
                        holdHandler.removeCallbacks(holdRunnable)
                        if (onVoiceLongClick != null) {
                            holdHandler.postDelayed(holdRunnable, VOICE_TRANSLATE_HOLD_MS)
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        holdHandler.removeCallbacks(holdRunnable)
                        v.isPressed = false
                        if (!triggeredTranslate) {
                            Config.globalConfigOrNull()?.let { cfg ->
                                VibratorCompat.vibrate(v, cfg, HapticEvent.KEY_PRESS)
                            }
                            onVoiceClick()
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> {
                        holdHandler.removeCallbacks(holdRunnable)
                        v.isPressed = false
                        true
                    }
                    else -> false
                }
            }
            layoutParams = FrameLayout.LayoutParams(widthPx, heightPx, Gravity.TOP or Gravity.END)
        }

        topPane.addView(emojiBtn)
        topPane.addView(micBtn)

        refreshSideButtons(topPane, scrollView, suggestionBar, showEmoji, showVoice)

        suggestionBar.setOnVoiceModeChangedListener { inVoiceMode ->
            if (!inVoiceMode) {
                micBtn.setImageResource(R.drawable.ic_voice_mic)
            }
            val prefs = try {
                tribixbite.cleverkeys.DirectBootAwarePreferences.get_shared_preferences(context)
            } catch (_: Exception) {
                null
            }
            val emojiOn = prefs?.getBoolean(PREF_EMOJI_BUTTON, true) ?: showEmoji
            val voiceOn = prefs?.getBoolean(PREF_VOICE_BUTTON, true) ?: showVoice
            refreshSideButtons(topPane, scrollView, suggestionBar, emojiOn, voiceOn)
        }
    }

    /** Read the user's current side-button toggles safely (defaulting to visible). */
    private fun sideButtonPrefs(context: Context): Pair<Boolean, Boolean> = try {
        val prefs = tribixbite.cleverkeys.DirectBootAwarePreferences.get_shared_preferences(context)
        prefs.getBoolean(PREF_EMOJI_BUTTON, true) to prefs.getBoolean(PREF_VOICE_BUTTON, true)
    } catch (_: Exception) {
        true to true
    }

    /** Update visibility, height, z-order, and scroll padding for the pinned emoji and voice buttons. */
    @JvmStatic
    fun refreshSideButtons(
        topPane: FrameLayout?,
        scrollView: HorizontalScrollView?,
        suggestionBar: SuggestionBar?,
        showEmoji: Boolean,
        showVoice: Boolean,
        barHeightPx: Int? = null,
    ) {
        if (topPane == null || scrollView == null) return
        val inVoiceMode = suggestionBar?.isInVoiceMode() == true
        val widthPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            SIDE_BUTTON_WIDTH_DP.toFloat(),
            topPane.resources.displayMetrics
        ).toInt()
        val emojiVisible = showEmoji && !inVoiceMode
        val voiceVisible = showVoice && !inVoiceMode
        topPane.findViewWithTag<android.view.View>(EMOJI_BUTTON_TAG)?.let { btn ->
            if (barHeightPx != null) {
                btn.layoutParams = FrameLayout.LayoutParams(widthPx, barHeightPx, Gravity.TOP or Gravity.START)
            }
            btn.visibility = if (emojiVisible) android.view.View.VISIBLE else android.view.View.GONE
            if (emojiVisible) btn.bringToFront()
        }
        topPane.findViewWithTag<android.view.View>(MIC_BUTTON_TAG)?.let { btn ->
            if (barHeightPx != null) {
                btn.layoutParams = FrameLayout.LayoutParams(widthPx, barHeightPx, Gravity.TOP or Gravity.END)
            }
            btn.visibility = if (voiceVisible) android.view.View.VISIBLE else android.view.View.GONE
            if (voiceVisible) btn.bringToFront()
        }
        scrollView.setPadding(
            if (emojiVisible) widthPx else 0,
            scrollView.paddingTop,
            if (voiceVisible) widthPx else 0,
            scrollView.paddingBottom,
        )
    }

    @JvmStatic
    fun attachMicButton(
        context: Context,
        topPane: FrameLayout,
        scrollView: HorizontalScrollView,
        suggestionBar: SuggestionBar,
        theme: Theme?,
        opacity: Int,
        onClick: () -> Unit,
    ) {
        attachSideButtons(
            context = context,
            topPane = topPane,
            scrollView = scrollView,
            suggestionBar = suggestionBar,
            theme = theme,
            opacity = opacity,
            showEmoji = false,
            showVoice = true,
            onEmojiClick = {},
            onVoiceClick = onClick,
        )
    }

    /**
     * Calculate content pane height in pixels: [heightPercent] of the window's full height in
     * the current rotation.
     *
     * API 30+ reads [android.view.WindowManager.getMaximumWindowMetrics]. The service's
     * `displayMetrics.heightPixels` drifts: on the Pixel 8 Pro (2026-11-18) it was 2244 in a
     * fresh process but 2020 in portrait after any configuration change, so every portrait
     * pane after a rotation came out ~10 % shorter. Older releases have only displayMetrics.
     * [sdk] is a test seam (SDK_INT is a folded constant under the mock tier).
     */
    @JvmStatic
    @JvmOverloads
    fun calculateContentPaneHeight(context: Context, heightPercent: Int, sdk: Int = android.os.Build.VERSION.SDK_INT): Int {
        val screenHeight = windowHeightPx(context, sdk)
        return (screenHeight * heightPercent) / 100
    }

    // [sdk] guards the API 30 call: it is SDK_INT in production and a seam in tests (the mock
    // tier folds SDK_INT to 0), which lint's NewApi check cannot follow.
    @android.annotation.SuppressLint("NewApi")
    private fun windowHeightPx(context: Context, sdk: Int): Int {
        if (sdk >= android.os.Build.VERSION_CODES.R) {
            val height = maximumWindowHeightPx(context)
            if (height > 0) return height
        }
        return context.resources.displayMetrics.heightPixels
    }

    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.R)
    private fun maximumWindowHeightPx(context: Context): Int = try {
        context.getSystemService(android.view.WindowManager::class.java)
            ?.maximumWindowMetrics?.bounds?.height() ?: 0
    } catch (e: RuntimeException) {
        // A context without a window manager (never the IME service): fall back.
        0
    }

    /**
     * Switch topPane to show content pane with specified height.
     */
    @JvmStatic
    fun switchToContentPaneMode(topPane: FrameLayout, contentPane: FrameLayout, scrollView: HorizontalScrollView, height: Int) {
        android.util.Log.i("SuggestionBarInit", "switchToContentPaneMode: height=$height, contentPane.childCount=${contentPane.childCount}")

        // Remove scrollView if present
        if (scrollView.parent == topPane) {
            topPane.removeView(scrollView)
        }
        topPane.findViewWithTag<android.view.View>(EMOJI_BUTTON_TAG)?.visibility = android.view.View.GONE
        topPane.findViewWithTag<android.view.View>(MIC_BUTTON_TAG)?.visibility = android.view.View.GONE

        // Resize topPane
        val params = topPane.layoutParams
        params.height = height
        topPane.layoutParams = params

        // Set contentPane with explicit height (not MATCH_PARENT)
        contentPane.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            height
        )

        // Add contentPane if not already added
        if (contentPane.parent != topPane) {
            if (contentPane.parent != null) {
                (contentPane.parent as? android.view.ViewGroup)?.removeView(contentPane)
            }
            topPane.addView(contentPane)
        }

        topPane.requestLayout()
        android.util.Log.i("SuggestionBarInit", "switchToContentPaneMode complete: topPane.childCount=${topPane.childCount}")
    }

    /**
     * With a content pane open, show the suggestion bar as the first [barHeight] px of its
     * [paneHeight] px, the pane below it; 0 gives the pane all of it again. topPane keeps its
     * height, so the keyboard does not move. Returns the height left to the pane.
     */
    @JvmStatic
    fun setContentPaneBarOverlay(
        topPane: FrameLayout,
        contentPane: FrameLayout,
        scrollView: HorizontalScrollView,
        paneHeight: Int,
        barHeight: Int,
    ): Int {
        val contentHeight = (paneHeight - barHeight).coerceAtLeast(1)
        contentPane.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, contentHeight)
            .apply { topMargin = barHeight }
        val bar = scrollView.getChildAt(0) as? SuggestionBar
        if (barHeight > 0) {
            scrollView.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, barHeight, Gravity.TOP)
            if (scrollView.parent != topPane) {
                (scrollView.parent as? android.view.ViewGroup)?.removeView(scrollView)
                topPane.addView(scrollView)
            }
            val (emojiOn, voiceOn) = sideButtonPrefs(topPane.context)
            refreshSideButtons(topPane, scrollView, bar, emojiOn, voiceOn, barHeightPx = barHeight)
        } else {
            if (scrollView.parent == topPane) {
                topPane.removeView(scrollView)
            }
            topPane.findViewWithTag<android.view.View>(EMOJI_BUTTON_TAG)?.visibility = android.view.View.GONE
            topPane.findViewWithTag<android.view.View>(MIC_BUTTON_TAG)?.visibility = android.view.View.GONE
        }
        topPane.requestLayout()
        return contentHeight
    }

    /**
     * Switch topPane to show suggestion bar with specified height.
     */
    @JvmStatic
    fun switchToSuggestionBarMode(topPane: FrameLayout, contentPane: FrameLayout, scrollView: HorizontalScrollView, height: Int) {
        android.util.Log.i("SuggestionBarInit", "switchToSuggestionBarMode: height=$height")

        // Remove contentPane if present
        if (contentPane.parent == topPane) {
            topPane.removeView(contentPane)
        }

        // Resize topPane
        val params = topPane.layoutParams
        params.height = height
        topPane.layoutParams = params

        // Set scrollView with explicit height
        scrollView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            height
        )

        // Add scrollView if not already added
        if (scrollView.parent != topPane) {
            if (scrollView.parent != null) {
                (scrollView.parent as? android.view.ViewGroup)?.removeView(scrollView)
            }
            topPane.addView(scrollView)
        }
        val bar = scrollView.getChildAt(0) as? SuggestionBar
        val (emojiOn, voiceOn) = sideButtonPrefs(topPane.context)
        refreshSideButtons(topPane, scrollView, bar, emojiOn, voiceOn, barHeightPx = height)

        topPane.requestLayout()
        android.util.Log.i("SuggestionBarInit", "switchToSuggestionBarMode complete: topPane.childCount=${topPane.childCount}")
    }
}
