package tribixbite.cleverkeys

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Resources
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import android.widget.FrameLayout
import android.widget.LinearLayout
import tribixbite.cleverkeys.minimize.KeyboardMinimizer
import tribixbite.cleverkeys.minimize.MinimizedKeyboardView
import tribixbite.cleverkeys.minimize.MinimizedStyle
import tribixbite.cleverkeys.ml.SwipeMLData
import tribixbite.cleverkeys.theme.KeyboardViewThemeStamp
import tribixbite.cleverkeys.theme.KeyboardViewThemeTracker
import tribixbite.cleverkeys.theme.ThemeProvider

/**
 * Main InputMethodService implementation for Unexpected Keyboard.
 *
 * This class serves as the central coordinator for the keyboard, managing:
 * - **View Lifecycle**: Creates and manages keyboard views, content panes (emoji/clipboard), and input views
 * - **Layout Management**: Delegates to [LayoutManager] for keyboard layout loading and switching
 * - **Input Processing**: Coordinates with [KeyEventHandler] for key events and text input
 * - **Prediction System**: Manages swipe typing and tap prediction via [PredictionCoordinator]
 * - **Configuration**: Maintains keyboard settings through [ConfigurationManager]
 * - **Clipboard**: Handles clipboard history via [ClipboardManager]
 * - **Suggestions**: Displays word predictions through [SuggestionBar] and [SuggestionHandler]
 *
 * ## Architecture
 * The class has undergone extensive refactoring (v1.32.341-v1.32.412) to extract concerns into
 * specialized helper classes. This improves maintainability while keeping the InputMethodService
 * lifecycle methods (onCreate, onCreateInputView, onStartInputView, etc.) in this class.
 *
 * ## Prediction Strategy
 * All predictions wait for gesture completion to avoid premature suggestions — a partial trace
 * is not evidence about the intended word, and decoding one produces suggestions the user never
 * asked for.
 *
 * ## Key Lifecycle Methods
 * - [onCreate]: Initialize managers and load configuration
 * - [onCreateInputView]: Create keyboard view and UI components
 * - [onStartInputView]: Configure keyboard for current input field (restarting={true/false})
 * - [onFinishInputView]: Clean up when keyboard is hidden
 * - [onDestroy]: Release resources and unregister listeners
 *
 * @since v1.0 (migrated to Kotlin in v1.32.884)
 */
class CleverKeysService : InputMethodService(),
    SharedPreferences.OnSharedPreferenceChangeListener,
    SuggestionBar.OnSuggestionSelectedListener,
    ConfigChangeListener {

    // Unified prediction strategy: all predictions wait for gesture completion, so a partial
    // trace never produces a suggestion.
    private lateinit var _keyboardView: Keyboard2View

    /**
     * gh #175: the minimize_bar / minimize_fab commands swap the input view for a thin bar or a
     * floating button; every setInputView goes through it (see [setInputView]).
     */
    private val _minimizer: KeyboardMinimizer<View> = KeyboardMinimizer(
        show = { setInputView(it) },
        createMinimized = {
            MinimizedKeyboardView(this).apply {
                onExpand = { _minimizer.expand() }
                onInsetsChanged = ::onKeyboardInsetsChanged
            }
        },
    )
    private lateinit var _keyeventhandler: KeyEventHandler

    // Layout management (v1.32.363: extracted to LayoutManager)
    private var _layoutManager: LayoutManager? = null

    private var _emojiPane: ViewGroup? = null
    private var _contentPaneContainer: FrameLayout? = null // Container for emoji/clipboard panes
    private var _topPane: FrameLayout? = null // TopPane that holds scrollView or contentPaneContainer
    private var _scrollView: android.widget.HorizontalScrollView? = null // ScrollView with suggestion bar
    var actionId: Int = 0 // Action performed by the Action key.

    /** The field's standard editor action, pushed to the keyboard view with every layout (a look's action icon). */
    private var editorAction: tribixbite.cleverkeys.theme.ActionKind? = null
    private lateinit var _handler: Handler

    // Clipboard management (v1.32.349: extracted to ClipboardManager)
    private lateinit var _clipboardManager: ClipboardManager

    // Configuration management (v1.32.345: extracted to ConfigurationManager)
    private lateinit var _configManager: ConfigurationManager
    private var _config: Config? = null // Cached reference from _configManager, updated by ConfigChangeListener

    /** The preferences [onCreate] registered this service's listeners on; null until then. */
    private var _listenerPrefs: SharedPreferences? = null

    /**
     * Set by [onDestroy]. A retired service can stay reachable for minutes (the framework's IME
     * back-callback root, see [releaseRetiredViews]) after its views were released, so the
     * callbacks that touch views return early once it is set; the framework calls none of them
     * after onDestroy, this guards posted work and test drivers that still hold the instance.
     */
    @Volatile
    private var _destroyed = false

    /**
     * Stale-view detection for the keyboard view: what it was inflated with (style id, effective
     * theme name and, for runtime themes, the colours). An edit of the displayed custom theme
     * changes only the colours, so a name/id comparison missed it (Pixel 2026-10-25).
     */
    private val _viewTheme = KeyboardViewThemeTracker { currentKeyboardThemeStamp() }

    // Prediction coordination (v1.32.346: extracted to PredictionCoordinator)
    private var _predictionCoordinator: PredictionCoordinator? = null

    // UI components (remain in CleverKeysService for view integration)
    private var _suggestionBar: SuggestionBar? = null

    /**
     * On-device voice input (docs/specs/voice-input.md), created on the first voice_input key
     * press — nothing about it (no thread, no model, no microphone) exists before that.
     */
    private var _voiceInput: tribixbite.cleverkeys.stt.VoiceInputController? = null
    private var _inputViewContainer: LinearLayout? = null

    // Prediction context tracking (v1.32.342: extracted to PredictionContextTracker)
    private lateinit var _contextTracker: PredictionContextTracker

    // Contraction mappings for apostrophe insertion (v1.32.341: extracted to ContractionManager)
    private lateinit var _contractionManager: ContractionManager

    // Input coordination (v1.32.350: extracted to InputCoordinator)
    private lateinit var _inputCoordinator: InputCoordinator

    // Suggestion handling (v1.32.361: extracted to SuggestionHandler)
    private lateinit var _suggestionHandler: SuggestionHandler

    // Subtype management (v1.32.365: extracted to SubtypeManager)
    private var _subtypeManager: SubtypeManager? = null

    // Event handling (v1.32.368: extracted to KeyboardReceiver)
    private var _receiver: KeyboardReceiver? = null

    // Emoji search management (#41 v5: persistent to survive onStartInputView recreations)
    private var _emojiSearchManager: EmojiSearchManager? = null

    /** Dedupe key of the last pasted or dismissed clipboard suggestion pill. */
    private var _lastDismissedClipKey: String? = null

    // KeyEventHandler bridge (v1.32.390: extracted to KeyEventReceiverBridge)
    private lateinit var _receiverBridge: KeyEventReceiverBridge

    // Composition root (ARC-072 slice 3: the six *Initializer files collapsed into
    // wiring/KeyboardComponentGraph). Built in onCreate once config exists; the
    // manager fields below are cached reads from it.
    private lateinit var _graph: KeyboardComponentGraph

    // ML data collection (v1.32.370: extracted to MLDataCollector)
    private lateinit var _mlDataCollector: MLDataCollector

    // Debug logging management (v1.32.384: extracted to DebugLoggingManager)
    private lateinit var _debugLoggingManager: DebugLoggingManager

    // Config propagation (v1.32.386: extracted to ConfigPropagator)
    private var _configPropagator: ConfigPropagator? = null

    // Suggestion/prediction bridge (v1.32.406: extracted to SuggestionBridge)
    private lateinit var _suggestionBridge: SuggestionBridge


    // Layout bridge (v1.32.408: extracted to LayoutBridge)
    private lateinit var _layoutBridge: LayoutBridge

    // Preference UI update handler (v1.32.412: extracted to PreferenceUIUpdateHandler)
    private var _preferenceUIUpdateHandler: PreferenceUIUpdateHandler? = null

    // GH #186/#61: the single language-change path, built by the composition root.
    private var _activeLanguageSync: ActiveLanguageSync? = null

    // Theme change broadcast receiver
    private var _themeChangeReceiver: BroadcastReceiver? = null

    /** [ACTION_LANGUAGE_PACKS_CHANGED] receiver, unregistered in onDestroy. */
    private var _languagePacksReceiver: BroadcastReceiver? = null

    /**
     * The primary language and its installed pack's dictionary as the keyboard last loaded it
     * ([tribixbite.cleverkeys.langpack.PrimaryPackStamp]). Lets [onLanguagePacksChanged] tell a
     * re-imported or removed PRIMARY pack (audit B5, 2026-11-26: only the secondary was reloaded).
     */
    private var _primaryPackStamp: tribixbite.cleverkeys.langpack.PrimaryPackStamp? = null

    private fun primaryPackStamp(language: String): tribixbite.cleverkeys.langpack.PrimaryPackStamp =
        tribixbite.cleverkeys.langpack.PrimaryPackStamp.of(language, try {
            tribixbite.cleverkeys.langpack.LanguagePackManager.getInstance(this).getDictionaryPath(language)
        } catch (e: Exception) {
            null
        })

    companion object {
        /** Lets a theme change re-inflate the keyboard before its name shows in the bar. */
        private const val THEME_MESSAGE_DELAY_MS = 350L

        /** Broadcast action sent when theme changes in ThemeSettingsActivity */
        const val ACTION_THEME_CHANGED = "tribixbite.cleverkeys.ACTION_THEME_CHANGED"

        /**
         * App-private broadcast: a language pack was imported or removed (Settings →
         * Multi-Language). An import changes no preference, so without it the keyboard kept a
         * stored secondary whose pack had just arrived resolved to none until its next Config
         * refresh (2026-11-26).
         */
        const val ACTION_LANGUAGE_PACKS_CHANGED = "tribixbite.cleverkeys.ACTION_LANGUAGE_PACKS_CHANGED"

        /** Tell a running keyboard that the installed language packs changed. Any thread. */
        @JvmStatic
        fun notifyLanguagePacksChanged(context: Context) {
            context.sendBroadcast(Intent(ACTION_LANGUAGE_PACKS_CHANGED).setPackage(context.packageName))
        }

        /**
         * Boolean extra of [ACTION_THEME_CHANGED]: rebuild the keyboard view even when its theme
         * looks current (Theme Manager's "Restart keyboard" button). It replaced a process kill,
         * which left the next text field without a keyboard until two field switches.
         */
        const val EXTRA_REBUILD_KEYBOARD = "tribixbite.cleverkeys.extra.REBUILD_KEYBOARD"

        /** Logcat tag for the Quick Settings tile diagnostics (verbose builds only). */
        const val TILE_TAG = "CleverKeys/Tile"

        /** How long a returned process-text result waits for an editor to restart input. */
        private const val PROCESS_TEXT_SETTLE_MS = 3_000L
        /** A deferred notice stays this long on the bar: long enough to read a sentence. */
        private const val NOTICE_BAR_MS = 3_500L

        /** Flag indicating we're in short swipe customization mode (for UI to react) */
        @Volatile
        private var _customizationMode: Boolean = false

        /** Reference to the current service instance for UI components */
        // Self-reference to the live IME service (a Context). Not a leak: it is assigned in
        // onCreate() and cleared in onDestroy() (guarded by `_instance == this`), so it never
        // outlives the service. Callers need the actual service instance for IME operations,
        // so applicationContext cannot substitute here.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var _instance: CleverKeysService? = null

        /** Set whether we're in short swipe customization mode */
        @JvmStatic
        fun setCustomizationMode(enabled: Boolean) {
            _customizationMode = enabled
        }

        /** Check if we're in short swipe customization mode */
        @JvmStatic
        fun isCustomizationMode(): Boolean = _customizationMode

        /** Get the current service instance (may be null if service not running) */
        @JvmStatic
        fun getInstance(): CleverKeysService? = _instance

        /**
         * Re-warms the geometric swipe engine after a Full Geometric Settings knob change
         * (WP9 audit m-3). The adapter bakes the three user knobs into an immutable
         * `GeometricEngineConfig`, so a change invalidates the built engine AND its template
         * cache; without this hook the rebuild happened lazily inside the first post-change
         * swipe (150-400 ms on the decode thread — no jank, but the first swipe pays it),
         * which made the "background re-warm" claim in the spec and the activity header
         * aspirational rather than true.
         *
         * Safe to call from any UI in this process (settings run in the IME's process): a
         * no-op when the service is not running, when swipe typing is off, when the mode does
         * not route to the geometric engine, or when the keyboard view is not laid out yet —
         * in which case `onStartInputView`'s prewarm covers the next appearance anyway. The
         * warm-up itself runs in the adapter's BACKGROUND task slot, so it can never cancel an
         * in-flight decode (audit M-2).
         *
         * Must be called on the main thread (it touches the live keyboard view).
         */
        @JvmStatic
        fun requestGeometricRewarm() {
            val instance = _instance ?: return
            if (!instance::_inputCoordinator.isInitialized) return
            instance._inputCoordinator.prewarmGeometricEngine(rewarm = true)
        }

        /**
         * Find a key by its main character in the current keyboard layout.
         * This looks through all rows and keys to find one where the main key (index 0)
         * matches the given character.
         *
         * @param char The lowercase character to search for
         * @return The KeyboardData.Key if found, null otherwise
         */
        @JvmStatic
        fun findKeyByChar(char: String): KeyboardData.Key? {
            val instance = _instance ?: return null
            val layout = try {
                instance.current_layout()
            } catch (e: Exception) {
                return null
            }

            return findKeyByTypedText(layout, char)
        }

        /**
         * The key of [layout] that types [text]: a character or string key whose value is [text],
         * or a key-font key (Enter, Space, Tab) whose runtime short-swipe code
         * ([tribixbite.cleverkeys.customization.ShortSwipeKeyCodes]) is the one [text] maps to —
         * the customization screen captures Enter as "\n", which matches no character key.
         */
        @JvmStatic
        fun findKeyByTypedText(layout: KeyboardData, text: String): KeyboardData.Key? {
            val lower = text.lowercase()
            val code = tribixbite.cleverkeys.customization.ShortSwipeKeyCodes.canonical(text)
            for (row in layout.rows) {
                for (key in row.keys) {
                    val mainKv = key.keys.getOrNull(0) ?: continue
                    val typed = when (mainKv.getKind()) {
                        KeyValue.Kind.Char -> mainKv.getChar().lowercaseChar().toString()
                        KeyValue.Kind.String -> mainKv.getString().lowercase()
                        else -> null
                    }
                    if (typed == lower) return key
                }
            }
            // No key types it as text: the key whose glyph code it maps to (Enter for "\n").
            for (row in layout.rows) {
                for (key in row.keys) {
                    if (tribixbite.cleverkeys.customization.ShortSwipeKeyCodes.ofKey(key.keys.getOrNull(0)) == code) return key
                }
            }
            return null
        }

        /**
         * Where the keyboard's current layout comes from, for Short Swipe Customization's
         * subkey sources (docs/specs/subkey-customization-current.md): the index of the current
         * entry of the `layouts` preference, the layout as that entry defines it (before Extra
         * Keys and the bottom row are added), whether a pane (numeric, emoji …) is showing
         * instead, and — for the System entry — which built-in layout it resolves to.
         * Null when the keyboard is not running.
         */
        @JvmStatic
        fun layoutSourceSnapshot(): LayoutSourceSnapshot? {
            val instance = _instance ?: return null
            val manager = instance._layoutManager ?: return null
            return try {
                val unmodified = manager.current_layout_unmodified()
                LayoutSourceSnapshot(
                    entryIndex = manager.getCurrentLayoutIndex(),
                    unmodified = unmodified,
                    paneShowing = manager.getCurrentSpecialLayout() != null,
                    builtInName = KeyboardData.cachedResourceIdOf(unmodified)
                        ?.let { tribixbite.cleverkeys.prefs.LayoutsPreference.nameOfLayoutId(instance.resources, it) },
                )
            } catch (e: Exception) {
                null
            }
        }

        /**
         * The layout the keyboard shows now, for the Swipe Debug screen's recorded sessions to
         * build their subkey prompts from; null when the keyboard is not running.
         */
        @JvmStatic
        fun currentLayoutOrNull(): KeyboardData? {
            val instance = _instance ?: return null
            return try {
                instance.current_layout()
            } catch (e: Exception) {
                null
            }
        }

        /** See [layoutSourceSnapshot]. */
        data class LayoutSourceSnapshot(
            val entryIndex: Int,
            val unmodified: KeyboardData,
            val paneShowing: Boolean,
            val builtInName: String?,
        )

        /**
         * Get the row height for a key in the current layout.
         * Searches for the key and returns the height of its containing row.
         *
         * @param key The key to find the row height for
         * @return The row height, or 1.0f if not found
         */
        @JvmStatic
        fun getRowHeightForKey(key: KeyboardData.Key): Float {
            val instance = _instance ?: return 1.0f
            val layout = try {
                instance.current_layout()
            } catch (e: Exception) {
                return 1.0f
            }

            for (row in layout.rows) {
                if (row.keys.contains(key)) {
                    return row.height
                }
            }
            return 1.0f
        }
    }

    /**
     * Layout currently visible before it has been modified.
     * (v1.32.363: Delegated to LayoutManager)
     * (v1.32.408: Delegated to LayoutBridge)
     */
    fun current_layout_unmodified(): KeyboardData {
        return _layoutBridge.getCurrentLayoutUnmodified()
    }

    /**
     * Layout currently visible.
     * (v1.32.363: Delegated to LayoutManager)
     * (v1.32.408: Delegated to LayoutBridge)
     */
    fun current_layout(): KeyboardData {
        return _layoutBridge.getCurrentLayout()
    }

    /**
     * Set text layout by index.
     * (v1.32.363: Delegated to LayoutManager)
     * (v1.32.408: Delegated to LayoutBridge)
     */
    fun setTextLayout(l: Int) {
        _layoutBridge.setTextLayout(l)
    }

    /**
     * Cycle to next/previous text layout.
     * (v1.32.363: Delegated to LayoutManager)
     * (v1.32.408: Delegated to LayoutBridge)
     */
    fun incrTextLayout(delta: Int) {
        _layoutBridge.incrTextLayout(delta)
    }

    /**
     * Set special layout (numeric, emoji, etc.).
     * (v1.32.363: Delegated to LayoutManager)
     * (v1.32.408: Delegated to LayoutBridge)
     */
    fun setSpecialLayout(l: KeyboardData) {
        _layoutBridge.setSpecialLayout(l)
    }

    /**
     * Load a layout from resources.
     * (v1.32.363: Delegated to LayoutManager)
     * (v1.32.408: Delegated to LayoutBridge)
     */
    fun loadLayout(layout_id: Int): KeyboardData? {
        return _layoutBridge.loadLayout(layout_id)
    }

    /**
     * Load a layout that contains a numpad.
     * (v1.32.363: Delegated to LayoutManager)
     * (v1.32.408: Delegated to LayoutBridge)
     */
    fun loadNumpad(layout_id: Int): KeyboardData? {
        return _layoutBridge.loadNumpad(layout_id)
    }

    /**
     * Load a pinentry layout.
     * (v1.32.363: Delegated to LayoutManager)
     * (v1.32.408: Delegated to LayoutBridge)
     */
    fun loadPinentry(layout_id: Int): KeyboardData? {
        return _layoutBridge.loadPinentry(layout_id)
    }

    override fun onCreate() {
        super.onCreate()

        // Store instance for static access (needed by ShortSwipeCustomizationActivity)
        _instance = this

        // Initialize ComposeKeyData early (required for shift key modifier operations)
        ComposeKeyData.initialize(this)

        val prefs = DirectBootAwarePreferences.get_shared_preferences(this)
        _handler = Handler(mainLooper)
        _lastOrientation = resources.configuration.orientation

        // Why the previous process died (a memory-limiter or lmkd kill otherwise looks like a
        // normal restart): one log line per new exit, on a background thread (memory plan P1).
        ProcessExitRecorder.recordInBackground(this)

        // Create bridge for KeyEventHandler to KeyboardReceiver delegation (v1.32.390)
        // Receiver will be initialized later and set on the bridge
        _receiverBridge = KeyEventReceiverBridge.create(this, _handler)
        _keyeventhandler = KeyEventHandler(_receiverBridge)
        // textAssist / replaceText: when a result arrives and no editor restarts input to take
        // it (onStartInput below), deliver it anyway after a short settle delay.
        ProcessTextReturn.onResultReady = {
            _handler.postDelayed({ _keyeventhandler.deliverProcessTextResult() }, PROCESS_TEXT_SETTLE_MS)
        }

        // Create FoldStateTracker for device fold state monitoring
        val foldStateTracker = FoldStateTracker(this)

        // Per-layout theme binding: let Config tell a missing bound theme (deleted DIY theme,
        // backup from another device) from an available one, so it renders the global theme.
        // Installed BEFORE initGlobalConfig, whose refresh resolves the first effective theme.
        val themeProvider = tribixbite.cleverkeys.theme.ThemeProvider.getInstance(this)
        Config.themeAvailability = themeProvider::isAvailable
        // A stored secondary with no installed or bundled dictionary resolves to none at read
        // time ([Config.languageAvailability]); before initGlobalConfig, like the theme check.
        Config.ensureLanguageAvailability(this)

        // Keyboard sizing reads the display's full bounds, never this service's displayMetrics
        // (their height changes after the first configuration change on Android 15+).
        // Weakly held: the hook is static and must not keep a destroyed service alive.
        val sizingContext = java.lang.ref.WeakReference(this)
        Config.screenSize = { sizingContext.get()?.let { ScreenSize.of(it) } }

        // Initialize global config for KeyEventHandler
        Config.initGlobalConfig(prefs, resources, _keyeventhandler, foldStateTracker.isUnfolded())

        // D2: an install that already serves German (an upgrade, a restored backup) gets its
        // Swiss-spelling value here, before any dictionary loads and before the preference
        // listeners exist, so the write refreshes nothing.
        seedGermanSwissSpelling(Config.globalConfig())?.let { Config.globalConfig().german_swiss_spelling = it }

        // The emoji keyword index (7.66 MiB of trie) is NOT loaded here: the emoji grid starts its
        // background load when the emoji pane opens (2026-11-26 memory analysis, candidate 5).

        // Let the pure CTC language table see this device's imported language packs. Must run
        // before the first swipe: `performCtcSwipeTyping` asks CtcEngineAdapter.supportsLanguage
        // BEFORE it creates the adapter, so without this the first swipe in an
        // imported-pack language would fall to geometric even with a measured-eligible pack.
        // Cheap — it registers a resolver and touches no file. Pinned by CoreImeHygieneDriftTest.
        tribixbite.cleverkeys.swipe.CtcInstalledPacks.bind(this)

        // Initialize configuration manager (v1.32.345: extracted configuration management)
        _configManager = ConfigurationManager(this, Config.globalConfig(), foldStateTracker)
        _config = _configManager.getConfig() // Cache reference for convenience
        _configManager.registerConfigChangeListener(this) // Register for config change notifications

        // Register ConfigurationManager as SharedPreferences listener
        prefs.registerOnSharedPreferenceChangeListener(_configManager)
        // Also register this service to handle theme changes directly
        prefs.registerOnSharedPreferenceChangeListener(this)
        // Kept so onDestroy unregisters from the same instance (releasePreferenceListeners).
        _listenerPrefs = prefs

        // Register theme change broadcast receiver (for immediate theme updates from ThemeSettingsActivity)
        val themeChangeReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == ACTION_THEME_CHANGED) {
                    // 1. Refresh config to pick up new values (colors, etc.)
                    _configManager.refresh(resources)
                    
                    // 2. Rebuild the view when its colours are stale. The style id and the theme
                    // name may be unchanged (an edited custom theme): the tracker compares the
                    // colours too. A theme switch was already re-inflated by the refresh above
                    // (onThemeChanged), so it is not stale here. A HIDDEN keyboard is left
                    // alone: onStartInputView rebuilds it before it is shown (Pixel 2026-10-25:
                    // the old `if (isInputViewShown)` alone dropped hidden edits for good).
                    // EXTRA_REBUILD_KEYBOARD forces it (shown now, hidden at the next show).
                    val forced = intent.getBooleanExtra(EXTRA_REBUILD_KEYBOARD, false)
                    if (_viewTheme.shouldRebuildOnThemeBroadcast(isInputViewShown, forced)) {
                        onThemeChanged(0, 0)
                    }
                }
            }
        }
        // App-private on every API level (review 2026-11-14 M3: the plain form was exported
        // below API 33; the sender, ThemeSettingsActivity, is this app).
        _themeChangeReceiver = themeChangeReceiver
        PrivateReceivers.register(this, themeChangeReceiver, IntentFilter(ACTION_THEME_CHANGED))

        // A language pack imported or removed in Settings: re-resolve the languages at once.
        val languagePacksReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == ACTION_LANGUAGE_PACKS_CHANGED) onLanguagePacksChanged()
            }
        }
        _languagePacksReceiver = languagePacksReceiver
        PrivateReceivers.register(this, languagePacksReceiver, IntentFilter(ACTION_LANGUAGE_PACKS_CHANGED))
        _primaryPackStamp = _config?.activeLanguages()?.primary?.let { primaryPackStamp(it) }

        // The default-keyboard reminder (I-7) is NOT checked here: Android creates this service
        // only while CleverKeys is becoming the selected keyboard, so the check could only misfire
        // (reading the previous default mid-switch) and burn the once-per-boot slot. The launcher
        // and Settings check on resume instead (IMEStatusHelper.checkAndPromptFromApp).
        _keyboardView = inflate_view(R.layout.keyboard) as Keyboard2View
        _keyboardView.reset()
        Logs.set_debug_logs(resources.getBoolean(R.bool.debug_logs))
        ClipboardHistoryService.on_startup(this, _keyeventhandler)

        // Fold state change callback is handled by ConfigurationManager

        // Build the composition root (ARC-072 slice 3: was ManagerInitializer +
        // PredictionInitializer + PropagatorInitializer wiring spread over 6 files).
        // The read order below is the construction order — the graph's `by lazy` members
        // fire on first read, preserving the retired Initializers' exact sequence.
        val config = _config ?: return  // Early return if config not initialized
        // A-2: hand the graph a PROVIDER, not the view instance — onThemeChanged (and the
        // stale-theme branch of onStartInputView) replace _keyboardView, and everything the
        // graph wires (receiver, bridges, coordinators, propagator) must follow to the live view.
        _graph = KeyboardComponentGraph(this, config, { _keyboardView }, _keyeventhandler, _handler, _receiverBridge)

        // Managers (first read constructs the whole cluster in dependency order)
        _contractionManager = _graph.contractionManager
        _clipboardManager = _graph.clipboardManager
        _contextTracker = _graph.contextTracker
        _receiverBridge.setContextTracker(_contextTracker)  // v1.2.7: for smart punctuation
        _predictionCoordinator = _graph.predictionCoordinator
        _inputCoordinator = _graph.inputCoordinator
        _suggestionHandler = _graph.suggestionHandler
        // Learning-system audit 2026-09-26 (W2/W5): the #110 backspace undos and Enter / the IME
        // action are only visible to KeyEventHandler; route them to the learn-funnel owner.
        _keyeventhandler.learningHooks = _suggestionHandler
        _keyeventhandler.onUserEdit = { _voiceInput?.onManualEdit() }
        _mlDataCollector = _graph.mlDataCollector
        // Read right after the managers so its seed is the languages they were built with.
        _activeLanguageSync = _graph.activeLanguageSync

        // Suggestion bridge (v1.32.406: extracted to SuggestionBridge; built by the graph)
        _suggestionBridge = _graph.suggestionBridge

        // Wire the view's service handle (unconditional) and load prediction models if enabled
        _graph.wireSwipeTypingComponents()

        // Initialize debug logging manager (v1.32.384)
        _debugLoggingManager = DebugLoggingManager(this, packageName)

        // Connect debug logger to input coordinator for prediction handling logging
        // This enables prediction selection/insertion logs to appear in SwipeDebugActivity
        _inputCoordinator.setDebugLogger { message -> _debugLoggingManager.sendDebugLog(message) }

        // Provide the LIVE input connection/editor so the cold-start swipe replay can drop a
        // deferred commit when the focused field has changed since the swipe (avoids writing
        // into a stale/other field). Reads the service's current values at call time.
        _inputCoordinator.setCurrentInputProvider { currentInputConnection to currentInputEditorInfo }

        // Propagators (v1.32.396; ARC-072: built by the graph). Creates and registers the
        // DebugModePropagator, then builds the ConfigPropagator with all managers.
        // _layoutManager/_subtypeManager are still null here — same values the retired
        // PropagatorInitializer captured at this point in onCreate.
        _configPropagator = _graph.buildConfigPropagator(
            _debugLoggerImpl,
            _debugLoggingManager,
            _layoutManager,
            _subtypeManager
        )

        // Register broadcast receiver for debug mode control (v1.32.384: delegated to DebugLoggingManager)
        _debugLoggingManager.registerDebugModeReceiver(this)
    }

    /**
     * Memory pressure, or the keyboard's UI hidden: releases the rebuildable caches
     * [MemoryTrimPolicy] names for [level] — the painted backdrops beyond the one used last, the
     * emoji keyword index and an idle voice engine once nothing is on screen, and both swipe
     * engines and the sentence models once the process is in the background. The level is logged
     * (rare, no user data) so a field log shows whether the system asked before a low-memory kill.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val releases = MemoryTrimPolicy.releasesFor(level)
        Log.i("CleverKeys/Memory", "onTrimMemory level=$level releases=$releases")
        if (TrimRelease.BACKDROP_CACHE in releases) tribixbite.cleverkeys.theme.BackdropDrawable.trimCache()
        if (TrimRelease.EMOJI_KEYWORDS in releases) EmojiKeywordIndex.release()
        // An idle voice engine only: a dictation in progress keeps its model (memory plan P2).
        if (TrimRelease.VOICE_ENGINE in releases) _voiceInput?.releaseEngineIfIdle()
        if (TrimRelease.SWIPE_LEXICONS in releases && ::_inputCoordinator.isInitialized) {
            _inputCoordinator.releaseSwipeEngines()
        }
        if (TrimRelease.SENTENCE_MODELS in releases) BigramModel.getInstance(this).releaseSwipeModels()
    }

    override fun onDestroy() {
        super.onDestroy()
        _destroyed = true
        // First: a retired service must not react to any preference write made from here on.
        releasePreferenceListeners()
        Utils.dismiss_ime_dialogs()
        _voiceInput?.release()
        _voiceInput = null
        // Tile: stop the deferred-show loop so no callback outlives the service.
        _tileShow.cancel()
        _rotationGuard.cancel()
        _rotationModifiers.cancel()
        _rotationPane.cancel()
        if (::_handler.isInitialized) {
            _handler.removeCallbacks(_tileShowTick)
            _handler.removeCallbacks(_rotationShowTick)
            // A rotation's restart still posted (onConfigurationChanged) must not run on a dead service.
            _pendingConfigChange.cancel()
            // And the clamp hold's timeout (RotationClampHold.MAX_HOLD_MS).
            _handler.removeCallbacks(_rotationClampExpiry)
        }
        ProcessTextReturn.onResultReady = null

        // Clear static instance reference
        if (_instance == this) {
            _instance = null
        }

        // Unregister theme change broadcast receiver
        _themeChangeReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: Exception) {
                // Receiver may not have been registered
            }
            _themeChangeReceiver = null
        }
        _languagePacksReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: Exception) {
                // Receiver may not have been registered
            }
            _languagePacksReceiver = null
        }

        // A content pane still open (a destroy that did not finish the input view first) closes the
        // way a hide closes it, while the managers it reaches are still alive.
        _receiver?.resetContentPaneState()

        // Cleanup all managers (v1.32.404: extracted to CleanupHandler)
        CleanupHandler.create(
            this,
            _configManager,
            _clipboardManager,
            _predictionCoordinator,
            _debugLoggingManager,
            if (::_inputCoordinator.isInitialized) _inputCoordinator else null,
            if (::_suggestionHandler.isInitialized) _suggestionHandler else null
        ).cleanup()

        // Cleanup DirectBootManager (v1.1.75: Direct Boot compatibility)
        DirectBootManager.getInstance(this).cleanup()

        // Last: the managers above are shut down; now let go of the contraction maps and the view
        // tree, what a retired service the framework keeps reachable would otherwise hold.
        if (::_contractionManager.isInitialized) _contractionManager.release()
        releaseRetiredViews()
    }

    /**
     * Makes a retired service cheap to keep. The framework keeps a destroyed InputMethodService
     * reachable until system_server collects a binder proxy: a JNI global on
     * `WindowOnBackInvokedDispatcher$OnBackInvokedCallbackWrapper` → `CallbackRef.mStrongRef` →
     * InputMethodService's back-callback lambda → this service (proven on emulator dumps,
     * docs/audit/2026-09-10-memory-oom-root-cause.md; on the API 34 CI emulator all 10 services
     * retired by ImeMemoryLeakInstrumentedTest#serviceRecreation stayed reachable, on the Pixel 8 Pro
     * and the Note10+ none did). The app cannot drop that reference, so a retired service must not
     * hold much: the dictionaries and engines went in [CleanupHandler]; this drops the input view
     * tree. The views are removed from the platform's input frame (which the service's own
     * `mInputFrame` / `mWindow` keep) and from each other, and the nullable fields that point at
     * them are cleared; [_keyboardView] (lateinit) stays, detached and without parent, so a late
     * read finds a view, not a crash. Every view-touching callback checks [_destroyed] first.
     * Pinned by RetiredServiceReleaseDriftTest.
     * TODO(memory plan B9): read the dominator tree of a CI dump of a retired service
     *  (tools/hprof_retention.py) and release whatever large remains here.
     */
    private fun releaseRetiredViews() {
        if (::_handler.isInitialized) _handler.removeCallbacksAndMessages(null)
        _windowRefitDecor?.viewTreeObserver?.let { if (it.isAlive) it.removeOnGlobalLayoutListener(_windowRefitListener) }
        _windowRefitDecor = null
        RetiredViews.detach(_shownInputView, _inputViewContainer, _contentPaneContainer, _topPane, _scrollView, _emojiPane, _suggestionBar)
        if (::_keyboardView.isInitialized) RetiredViews.detach(_keyboardView)
        RetiredViews.detach(_minimizer.minimized)
        _minimizer.release()
        if (::_receiverBridge.isInitialized) _receiverBridge.clearReceiver()
        _shownInputView = null
        _inputViewContainer = null
        _contentPaneContainer = null
        _topPane = null
        _scrollView = null
        _emojiPane = null
        _suggestionBar = null
        _receiver = null
        _emojiSearchManager = null
    }

    /**
     * Undo [onCreate]'s preference registrations (2026-11-26 debug-build log analysis).
     *
     * They were never removed. The framework keeps a retired service reachable (the IME
     * back-callback root, docs/audit/2026-11-26-memory-analysis.md), so SharedPreferences' weakly
     * held listeners stayed alive, and every preference write refreshed each retired service's
     * Config and ran its [ActiveLanguageSync]: one primary-language change loaded the typing
     * contractions six times on the Saga (five retired services, each "WordPredictor not
     * initialized"). Pinned by `ServicePrefListenerLifecycleDriftTest`.
     */
    private fun releasePreferenceListeners() {
        _listenerPrefs?.let { prefs ->
            if (::_configManager.isInitialized) {
                prefs.unregisterOnSharedPreferenceChangeListener(_configManager)
            }
            prefs.unregisterOnSharedPreferenceChangeListener(this)
        }
        _listenerPrefs = null
        if (::_configManager.isInitialized) {
            _configManager.unregisterConfigChangeListener(this)
        }
    }

    /**
     * Send debug log message to SwipeDebugActivity if debug mode is enabled.
     * (v1.32.384: Delegated to DebugLoggingManager)
     */
    private fun sendDebugLog(message: String) {
        _debugLoggingManager.sendDebugLog(message)
    }

    /** The keyboard height setting in effect (orientation and fold resolved), -1 before config loads. */
    fun keyboardHeightPercentForTrace(): Int = _config?.keyboardHeightPercent ?: -1

    /**
     * Whether presses are traced for the Swipe Debug screen's recorded sessions
     * (`Pointers.IPointerEventHandler.gestureTraceActive`): debug mode is on, which the screen
     * holds only while visible (I-1), AND the bound editor is this app's own field, neither a
     * password nor a private one (audit M-16), the same second fence as `PlaygroundTraceRecorder` and `DebugLoggingManager.sendDebugLog`. Debug mode
     * off (every ordinary keyboard use) answers on the first test. The decision itself is
     * [tribixbite.cleverkeys.ml.gesture.GestureTraceFence] (pure, `GestureTraceFenceTest`).
     */
    fun isGestureTraceRecording(): Boolean =
        ::_debugLoggingManager.isInitialized && tribixbite.cleverkeys.ml.gesture.GestureTraceFence.isRecording(
            debugMode = _debugLoggingManager.isDebugMode(),
            editorPackage = currentInputEditorInfo?.packageName,
            ownPackage = packageName,
            isPasswordField = SuggestionBar.isPasswordField(currentInputEditorInfo),
            noPersonalizedLearning = currentInputEditorInfo
                ?.let { !LearningGate.fieldAllowsPersonalizedLearning(it.imeOptions) } == true,
        )

    /**
     * DebugLogger implementation for SuggestionHandler.
     */
    private val _debugLoggerImpl = object : SuggestionHandler.DebugLogger {
        override fun sendDebugLog(message: String) {
            this@CleverKeysService.sendDebugLog(message)
        }
    }

    /**
     * Gets InputMethodManager.
     * (v1.32.365: Delegated to SubtypeManager)
     */
    fun get_imm(): InputMethodManager {
        return _subtypeManager!!.getInputMethodManager()
    }

    /**
     * Refreshes IME subtype settings and initializes managers.
     * (v1.32.365: Simplified by delegating to SubtypeManager)
     * (v1.32.409: extracted to SubtypeLayoutInitializer; ARC-072: absorbed into the graph)
     */
    private fun refreshSubtypeImm(changedTo: InputMethodSubtype? = null) {
        if (!::_graph.isInitialized) {
            // Degenerate pre-config path: onCreate early-returned before building the graph
            // (config was null). Preserves the retired SubtypeLayoutInitializer's null-config
            // behavior — create the SubtypeManager, leave LayoutManager/LayoutBridge unset.
            _subtypeManager = _subtypeManager ?: SubtypeManager(this)
            return
        }
        val result =
            _graph.refreshSubtypeAndLayout(_subtypeManager, _layoutManager, resources, changedTo)

        _subtypeManager = result.subtypeManager
        _layoutManager = result.layoutManager

        // Initialize LayoutBridge on first call (result.layoutBridge is non-null only on first call)
        result.layoutBridge?.let { _layoutBridge = it }
    }

    /**
     * Refresh action label configuration from EditorInfo.
     *
     * v1.32.379: EditorInfo parsing extracted to EditorInfoHelper (Kotlin).
     * Extracts action label, action ID, and Enter/Action key swap behavior.
     */
    private fun refresh_action_label(info: EditorInfo) {
        // #139: the "Enter always inserts a new line" preference keeps Enter a newline key
        // in multi-line fields. Read per field start, so a change applies from the next field.
        val actionInfo = EditorInfoHelper.extractActionInfo(
            info, resources, _config?.enter_always_newline ?: Defaults.ENTER_ALWAYS_NEWLINE
        )

        _config?.actionLabel = actionInfo.actionLabel
        actionId = actionInfo.actionId
        // A look draws the action's icon (LookActionKeys) only for a standard action; an editor's
        // own label (EditorInfo.actionLabel) is shown as text, so it has no kind.
        editorAction = if (info.actionLabel != null) null else tribixbite.cleverkeys.theme.ActionKind.of(actionInfo.actionId)
        _config?.swapEnterActionKey = actionInfo.swapEnterActionKey
    }

    /** Might re-create the keyboard view. [_keyboardView.setKeyboard()] and
     [setInputView()] must be called soon after. */
    private fun refresh_config() {
        // Delegate to ConfigurationManager, which will trigger listener callbacks
        _configManager.refresh(resources)
    }

    // ConfigChangeListener implementation (v1.32.345)

    /**
     * Called when configuration has been refreshed.
     * Updates local config reference and propagates to components.
     */
    override fun onConfigChanged(newConfig: Config) {
        if (_destroyed) return
        // Update cached reference
        _config = newConfig

        // D2: the first time German becomes a served language, Swiss spelling gets its value
        // from the system languages (on for de-CH / de-LI). The write is a preference change:
        // it refreshes this same Config and re-enters this method with the key present, so the
        // German dictionary below loads with the seeded value. Once per install.
        seedGermanSwissSpelling(newConfig)

        // Propagate config to all managers (v1.32.386: delegated to ConfigPropagator)
        _configPropagator?.propagateConfig(newConfig, resources)

        // GH #186/#61: the ONE language-change path. Runs after every Config refresh, so a
        // layout switch onto/off a layout with a language binding reloads exactly like a
        // language preference change does. Guarded like the other propagation: a failed
        // dictionary reload must never take the IME down.
        try {
            _activeLanguageSync?.apply(newConfig.activeLanguages())
            // M2: the primary pack stamp follows a primary change, so a later re-import of the
            // NEW primary is seen by onLanguagePacksChanged (it compared against the old one).
            _primaryPackStamp = tribixbite.cleverkeys.langpack.PrimaryPackStamp.afterPrimaryResolved(
                _primaryPackStamp, newConfig.activeLanguages().primary, ::primaryPackStamp
            )
            // D2: a Swiss-spelling flip reloads the German lexicons (same refresh, after the
            // languages themselves are settled).
            _activeLanguageSync?.applySwissSpelling(newConfig.german_swiss_spelling)
        } catch (t: Throwable) {
            android.util.Log.e("CleverKeysService", "Active language sync failed", t)
        }
    }

    /**
     * D2: [LanguagePrefs.seedGermanSwissSpelling] for the languages [config] serves now.
     *
     * @return the value written, or null when the key already existed, German is not served, or
     *   the preferences could not be written (never fatal: the static default stays in force)
     */
    private fun seedGermanSwissSpelling(config: Config): Boolean? = try {
        val active = config.activeLanguages()
        LanguagePrefs.seedGermanSwissSpelling(
            DirectBootAwarePreferences.get_shared_preferences(this),
            listOf(active.primary, active.secondary),
            LanguagePrefs.systemLocales(resources.configuration),
        )
    } catch (t: Throwable) {
        android.util.Log.e("CleverKeysService", "Swiss spelling seed failed", t)
        null
    }

    /**
     * GH #186/#61: called by the primary/secondary language toggles. While the current layout
     * has a language binding the toggles would change nothing visible, so say which language
     * the layout sets instead.
     *
     * @return true when a binding is active (the toggle must then do nothing else).
     */
    fun explainLayoutLanguageBinding(): Boolean {
        val bound = _config?.layout_bound_language ?: return false
        val name = LanguageDisplayNames.displayName(bound, resources.configuration.locales[0])
        showSuggestionBarMessage(getString(R.string.keyboard_lang_bound_by_layout, name))
        return true
    }

    /**
     * GH #186/#61: tell the user a layout's language binding changed the active language,
     * and warn when that language has no dictionary on this device (the layout still works;
     * predictions and autocorrect stay empty until its language pack is imported).
     */
    fun announceLayoutLanguage(language: String) {
        val name = LanguageDisplayNames.displayName(language, resources.configuration.locales[0])
        if (LanguageAvailability.isAvailable(this, language)) {
            showSuggestionBarMessage(getString(R.string.keyboard_lang_layout_active, name))
        } else {
            // Longer: the warning has to be readable, not just glimpsed.
            showSuggestionBarMessage(getString(R.string.keyboard_lang_layout_missing, name), 3000L)
        }
    }

    /**
     * Called when theme has changed.
     * Re-creates keyboard views with new theme.
     */
    override fun onThemeChanged(oldTheme: Int, newTheme: Int) {
        if (_destroyed) return
        // Timed for the keyboard-look switch budget (space-bar swipe between familiar-style
        // layouts re-inflates the view; docs/specs/layout-system.md "Keyboard looks").
        val rebuildStartNs = System.nanoTime()
        // The new view starts with no modifiers. What is latched or locked on the old one (caps
        // lock, Ctrl, auto-capitalisation's Shift) goes over to it: a theme change mid-typing (a
        // command, a layout bound to another theme, the system's dark mode) is not the user
        // leaving them (maintainer, 2026-11-23). A hidden keyboard holds none (onFinishInputView).
        val held = _keyboardView.heldModifiers()
        recreateThemedViews()

        // Per-layout theme binding: a theme change can arrive MID-TYPING (switching onto a layout
        // bound to another theme). Handing the bare view to setInputView would drop the
        // suggestion strip until the next field focus, so while the keyboard is shown rebuild
        // the whole input hierarchy now through the same setup onStartInputView uses (it sees
        // the container no longer holds this view and rebuilds it, suggestion bar included).
        // Hidden: the next onStartInputView does that rebuild.
        val info = currentInputEditorInfo
        if (isInputViewShown && info != null && _config != null) {
            installPredictionViews(info)
        } else {
            setInputView(_keyboardView)
        }
        _keyboardView.restoreHeldModifiers(held)
        android.util.Log.i("CleverKeysService", "Theme rebuild: theme=${_config?.themeName} shown=$isInputViewShown " +
            "took ${(System.nanoTime() - rebuildStartNs) / 1_000_000} ms")
    }

    /**
     * Re-inflate the keyboard view with the current theme and drop every view built with the
     * old one (emoji pane, clipboard pane views). Shared by [onThemeChanged] and the stale-view
     * branch of [onStartInputView], so a theme edited while the keyboard was hidden restyles
     * the clipboard pane as well (Pixel 2026-10-25). The caller installs the new view.
     */
    private fun recreateThemedViews() {
        _keyboardView = inflate_view(R.layout.keyboard) as Keyboard2View
        _emojiPane = null

        // Clean up clipboard manager views for theme change
        _clipboardManager.cleanup()

        // CRITICAL: Set the keyboard layout on the new view to enable swipe/touch handling
        // Without this, _keyboard is null and key positions aren't calculated
        _keyboardView.setEditorAction(editorAction)
        _keyboardView.setKeyboard(current_layout())

        // Re-initialize swipe typing components on the new view
        // Pass null for word predictor (re-wired by PredictionViewSetup on next input)
        // The service reference enables swipe handling callbacks
        _keyboardView.setSwipeTypingComponents(null, this)
    }

    /**
     * Determine special layout based on input type.
     * (v1.32.363: Delegated to LayoutManager)
     */
    private fun refresh_special_layout(info: EditorInfo): KeyboardData? {
        return _layoutManager?.refresh_special_layout(info)
    }

    /**
     * textAssist / replaceText (2026-10-17): a process-text app's result waits in
     * [ProcessTextReturn] until an editor starts input again; deliver it then (posted, so the
     * connection is settled). Our own trampoline activity is skipped — it has no editor.
     */
    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        // The connection is the new editor's from here on, and one without an input view never
        // reaches onStartInputView: a dictation ends here (FR-8).
        if (!restarting) _voiceInput?.onFieldChanged()
        // Tile: a deferred show armed for another app's editor must not land here.
        if (_tileShow.hasPending) tileLog { "onStartInput ${attribute?.packageName} while a deferred show is armed" }
        _tileShow.onStartInput(attribute?.packageName)
        // Another editor bound (not a restart): the next input view may be a look-alike field.
        if (::_suggestionHandler.isInitialized) _suggestionHandler.onInputStarted(restarting)
        _rotationGuard.onStartInput(attribute?.packageName, restarting)
        _rotationModifiers.onStartInput(attribute?.packageName)
        if (ProcessTextReturn.hasResult() && attribute != null && attribute.packageName != packageName) {
            _handler.post { if (::_keyeventhandler.isInitialized) _keyeventhandler.deliverProcessTextResult() }
        }
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        if (_destroyed) return
        // Voice input belongs to the field it started in: a new field ends it (FR-8) without a
        // write — the connection is already the new field's (a clear would delete its selection).
        _voiceInput?.onFieldChanged()
        // A caret sync still waiting out its debounce read the field, or the connection, before this one.
        _inputCoordinator.cancelPendingCursorSync()
        _viewEditor = editorRefOf(info)
        _keyboardView.cancelContinuousSwipe()
        _suggestionHandler.onEditorSessionChanged()
        // Only a new field resets the detected next-word language (not a restart or a re-show).
        _suggestionHandler.onInputFieldStarted(info, restarting, currentInputConnection)
        // A confirmation ("Added “X” to dictionary") belongs to the field it was shown in. The bar
        // refuses clearSuggestions while a message shows, so drop it first (Note10+ r18,
        // 2026-11-26: it stayed ~3 min). A restart of the same field keeps it, and with no message
        // the bar is left alone (inline autofill chips may already be on it).
        if (!restarting) _suggestionBar?.let { bar -> if (bar.dismissTemporaryMessage()) bar.clearSuggestions() }
        // A notice for THIS field (a process-text result put on the clipboard) shows only now,
        // after the old field's message was dropped above.
        _deferredNotice.onInputViewStarted()
        // Record a copy the clipboard listener could not see (Saga 2026-10-07): one bounded
        // read of the current clip, recorded only if this service has not observed it.
        ClipboardHistoryService.on_keyboard_shown()
        // NOTE: Config refresh is handled by SharedPreferences listener (onSharedPreferenceChanged)
        // We only do initial config load here if config is completely null (shouldn't happen normally)
        if (_config == null) {
            refresh_config()
        }

        // ARC-006: the per-field `clearLanguageHistory()` call that stood here was deleted
        // 2026-08-28 along with UnigramLanguageDetector — it cleared a word window nothing
        // read. The remaining per-field resets live in KeyEventHandler.started(info) below.

        // Initialize subtype and layout if not already done (v1.32.413: ensure layoutManager is ready)
        // This is needed for receiver initialization which depends on layoutManager. It runs
        // BEFORE the stale-view rebuild below, which reads the current layout through the bridge
        // this creates: a fresh service whose view went stale before its first show crashed
        // there (Saga 2026-11-25, a dark-mode switch; CoreImeHygieneDriftTest).
        if (_layoutManager == null) {
            refreshSubtypeImm()
        }

        // Rebuild a view inflated with a stale theme: another style id, another theme name
        // (runtime themes, and layouts bound to them, share one style id) or other colours of
        // the same runtime theme (edited while the keyboard was hidden).
        if (_viewTheme.shouldRebuildOnShow()) {
            recreateThemedViews()
            setInputView(_keyboardView)
        } else if (_keyboardView.parent == null) {
            // Ensure view is attached if it was detached
            setInputView(_keyboardView)
        }

        // Initialize KeyboardReceiver if needed (v1.32.397: extracted to ReceiverInitializer;
        // ARC-072: absorbed into the graph)
        // Lazy initialization: creates receiver on first call, returns existing on subsequent calls
        // Note: createReceiverIfNeeded() may return null if layoutManager not ready (rare edge case)
        _receiver = _graph.createReceiverIfNeeded(_receiver, _layoutManager, _subtypeManager)

        // NOTE: Content pane state is now managed by KeyboardReceiver.resetContentPaneState()
        // which is called in onFinishInputView. No visibility manipulation needed here.

        refresh_action_label(info)

        // Set special layout if needed (v1.32.363: use LayoutManager)
        val specialLayout = refresh_special_layout(info)
        if (specialLayout != null) {
            _layoutManager?.setSpecialLayout(specialLayout)
        } else {
            _layoutManager?.clearSpecialLayout()
        }

        _keyboardView.setEditorAction(editorAction)
        _keyboardView.setKeyboard(current_layout())
        // A rotation's restarts (the IME's own, and the new window of an app recreated by it) reset
        // the view: put back what was latched or locked at the rotation. Before started(): its
        // auto-capitalisation then sees the user's Shift and leaves it alone.
        restoreRotationModifiers(editorRefOf(info))
        // WP9 R-1 step 8: background-warm the geometric engine when this layout routes to it,
        // so the first non-QWERTY swipe avoids the synchronous template-index build. No-op
        // unless swipe typing is on AND swipe_engine_mode is hybrid/geometric.
        if (::_inputCoordinator.isInitialized) _inputCoordinator.prewarmGeometricEngine()
        _keyeventhandler.started(info)

        // Setup prediction views (v1.32.400: extracted prediction/swipe setup logic)
        // Handles initialization, suggestion bar creation, keyboard dimensions, and cleanup
        installPredictionViews(info)

        // Key positions are read per swipe from Keyboard2View.geometryParams()
        // The manual post() call here was causing redundant "key positions set" logs and layout updates

        _config?.let { Logs.debug_startup_input_view(info, it) }
        // A rotation's new window finishes the old input view (closing the pane) even when the
        // system restores the keyboard itself, with no hide in between.
        reopenRotationPane()
        maybeShowClipboardChip(info)
    }

    /**
     * Show a SwiftKey-style clipboard paste pill on the suggestion bar when the keyboard opens
     * with recently copied non-sensitive text. Automatically yields as soon as the user types.
     */
    private fun maybeShowClipboardChip(info: EditorInfo) {
        val bar = _suggestionBar ?: return
        if (bar.getCurrentSuggestions().isNotEmpty() || bar.isShowingOverlayContent() || bar.isInInlineAutofillMode()) {
            return
        }
        val prefs = DirectBootAwarePreferences.get_shared_preferences(this)
        val enabled = prefs.getBoolean(
            tribixbite.cleverkeys.clipboard.ClipboardSuggestionPolicy.PREF_CLIPBOARD_CHIP,
            tribixbite.cleverkeys.clipboard.ClipboardSuggestionPolicy.DEFAULT_ENABLED,
        )
        if (!enabled) return
        val isPassword = SuggestionBar.isPasswordField(info)
        if (isPassword) return
        val cm = try {
            getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        } catch (_: Exception) {
            null
        } ?: return
        val desc = try {
            cm.primaryClipDescription
        } catch (_: Exception) {
            null
        } ?: return
        val isSensitive = desc.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
        if (isSensitive) return
        val timestampMs = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            desc.timestamp
        } else {
            0L
        }
        val clip = try {
            cm.primaryClip
        } catch (_: Exception) {
            null
        } ?: return
        if (clip.itemCount <= 0) return
        val rawText = try {
            clip.getItemAt(0)?.text?.toString()
        } catch (_: Exception) {
            null
        } ?: return
        val nowMs = System.currentTimeMillis()
        if (!tribixbite.cleverkeys.clipboard.ClipboardSuggestionPolicy.shouldShow(
                rawText = rawText,
                isSensitive = false,
                isPasswordField = false,
                chipEnabled = true,
                timestampMs = timestampMs,
                nowMs = nowMs,
                dismissedKey = _lastDismissedClipKey,
            )
        ) {
            return
        }
        val preview = tribixbite.cleverkeys.clipboard.ClipboardSuggestionPolicy.formatPreview(rawText) ?: return
        val clipKey = tribixbite.cleverkeys.clipboard.ClipboardSuggestionPolicy.clipKey(rawText, timestampMs)
        bar.showClipboardSuggestion(
            preview = preview,
            onPaste = {
                _lastDismissedClipKey = clipKey
                bar.clearClipboardSuggestion()
                currentInputConnection?.commitText(rawText, 1)
                if (::_contextTracker.isInitialized) _contextTracker.clearCurrentWord()
            },
            onDismiss = {
                _lastDismissedClipKey = clipKey
                bar.clearClipboardSuggestion()
            },
        )
    }

    /**
     * Build (or re-propagate) the input-view hierarchy around [_keyboardView] — suggestion bar,
     * content-pane container, top pane — and install it as the input view, then apply the
     * per-field state for [info] (password mode, personalized-learning gate). The ONE setup path:
     * [onStartInputView] calls it per field, and [onThemeChanged] calls it while the keyboard is
     * shown so a theme switch from a layout binding keeps the suggestion strip.
     * (v1.32.400: prediction/swipe setup extracted to PredictionViewSetup.)
     */
    private fun installPredictionViews(info: EditorInfo) {
        val cfg = _config ?: return  // Capture for null safety
        val predCoordinator = _predictionCoordinator  // Capture for null safety

        val predictionSetup = PredictionViewSetup.create(
            this,
            cfg,
            _keyboardView,
            predCoordinator,
            _inputCoordinator,
            _suggestionHandler,
            _receiver,
            _emojiPane
        ).setupPredictionViews(_suggestionBar, _inputViewContainer, _contentPaneContainer, _topPane, _scrollView)

        // Update components from setup result
        _suggestionBar = predictionSetup.suggestionBar
        _inputViewContainer = predictionSetup.inputViewContainer
        _contentPaneContainer = predictionSetup.contentPaneContainer
        _topPane = predictionSetup.topPane
        _scrollView = predictionSetup.scrollView
        // With predictions and swipe off the strip has no height; autofill chips need one (H-8).
        _suggestionBar?.let { bar ->
            bar.onInlineAutofillVisibilityChanged = { showing -> _receiver?.setInlineChipsShowing(showing) }
            _receiver?.setInlineChipsShowing(bar.isInInlineAutofillMode())
            // Messages and the voice indicator need that height too, and a row of an open pane (M-22).
            bar.onOverlayActiveChanged = { active -> _receiver?.setBarOverlayActive(active) }
            _receiver?.setBarOverlayActive(bar.isShowingOverlayContent())
        }
        setInputView(predictionSetup.inputView)

        // #41 v5: Emoji search manager persists across onStartInputView calls
        // Only create once; it gets initialized when emoji pane is first opened
        if (_emojiSearchManager == null) {
            _emojiSearchManager = EmojiSearchManager()
        }
        _receiver?.setEmojiSearchManager(_emojiSearchManager!!)

        // Password field detection: disable predictions and show eye toggle
        val isPasswordField = SuggestionBar.isPasswordField(info)
        _suggestionBar?.setPasswordMode(isPasswordField)
        _suggestionHandler?.setPasswordMode(isPasswordField)
        // F10 (robustness audit 2026-12-10): the touch layer must know too, or a word-classed
        // gesture here is decoded and dropped with nothing typed (Config.snapshotSwipeTyping).
        _config?.setFocusedFieldPassword(isPasswordField)

        // M5 (review 2026-08-06): honor IME_FLAG_NO_PERSONALIZED_LEARNING —
        // incognito fields (private browser tabs etc.) suppress the learn
        // funnel, selection-adaptation recording, and next-word surfacing.
        _suggestionHandler?.setFieldPersonalizedLearningAllowed(
            LearningGate.fieldAllowsPersonalizedLearning(info.imeOptions)
        )
        // #39: Allow swipe predictions in password fields if enabled
        _suggestionBar?.setAllowSwipeInPasswordMode(_config?.swipe_on_password_fields ?: false)
        // Wire up InputConnectionProvider for accurate password text reading
        // This enables the eye toggle to show actual field content even after cursor moves
        _suggestionBar?.setInputConnectionProvider { currentInputConnection }
    }

    override fun setInputView(v: View) {
        // While minimized the requested view is remembered as the one to expand back to, and
        // the minimized view stays (gh #175).
        val shown = _minimizer.resolve(v)
        val parent = shown.parent
        if (parent != null && parent is ViewGroup) {
            parent.removeView(shown)
        }
        super.setInputView(shown)
        _shownInputView = shown
        installWindowRefit()
        updateSoftInputWindowLayoutParams()
        shown.requestApplyInsets()
    }

    // =========================================================================
    // Window height after a configuration change ([WindowHeightRefit], Saga r34 2026-11-29).
    // =========================================================================

    /** Lays the window out again when a configuration change left it shorter than its content. */
    private val _windowRefit = WindowHeightRefit()

    /** The view last handed to the platform's setInputView: the container, a pane, or the minimized view. */
    private var _shownInputView: View? = null

    /** The IME window's decor view [_windowRefitListener] was added to. */
    private var _windowRefitDecor: View? = null

    private val _windowRefitListener = android.view.ViewTreeObserver.OnGlobalLayoutListener { checkWindowHeight() }

    /**
     * Hears every layout of the IME window, once per window. The decor view lives as long as the
     * IME window (the platform's initViews replaces only its content), so this runs once in practice.
     */
    private fun installWindowRefit() {
        val decor = window?.window?.decorView ?: return
        if (_windowRefitDecor === decor) return
        _windowRefitDecor?.viewTreeObserver?.removeOnGlobalLayoutListener(_windowRefitListener)
        decor.viewTreeObserver.addOnGlobalLayoutListener(_windowRefitListener)
        _windowRefitDecor = decor
    }

    /**
     * The system-bar insets of the keyboard view or the minimized one changed: its height did too,
     * so the next shown layouts check the window holds it ([WindowHeightRefit.onInsetsChanged];
     * the Note10+ first show, where the navigation bar inset arrives after the window was sized).
     */
    fun onKeyboardInsetsChanged() {
        _windowRefit.onInsetsChanged()
    }

    /**
     * After a layout of the IME window: if a configuration change or a change of the keyboard's
     * insets left the shown window shorter than its content (rotated while hidden, the window kept
     * the landscape height; the navigation bar inset came after the window was sized), lay it
     * out again; the new layout measures against the display and resizes the window.
     */
    private fun checkWindowHeight() {
        // The shown window's height, for the old height a later hidden-window check logs.
        _windowRefit.onWindowLayout(isTileWindowVisible(), _windowRefitDecor?.height ?: 0)
        // The rotation's clamped window (clampWindowForRotation) is short on purpose: no refit
        // attempt while it holds. Before the restart its layouts hold the old orientation's views;
        // the first shown layout after it measured the new keyboard, so the pane is capped for it
        // and the window released after that (posted behind the cap; RotationClampHold).
        if (_rotationClampHold.isHeld) {
            val shown = _shownInputView
            if (shown != null && shown.isAttachedToWindow && isTileWindowVisible() &&
                _rotationClampHold.onShownLayout() == RotationClampHold.Action.CAP_THEN_RELEASE
            ) {
                updatePaneHeightCap()
                _handler.post {
                    if (_rotationClampHold.phase == RotationClampHold.Phase.RELEASING) releaseRotationClamp()
                }
            }
            return
        }
        val view = _shownInputView ?: return
        if (!view.isAttachedToWindow) return
        updatePaneHeightCap()
        // The two heights are measured only while a configuration or inset change armed the check:
        // onLayout answers false without them otherwise, and this runs on every layout pass
        // (pre-tag latency audit 2026-12-02).
        if (_windowRefit.isArmed) {
            val wanted = wantedHeight(view)
            val inWindow = heightInWindow(view)
            if (_windowRefit.onLayout(isTileWindowVisible(), wanted, inWindow)) {
                Log.i("CleverKeysService", "Window $inWindow px for $wanted px of " +
                    "content after a configuration or inset change: laying it out again")
                view.requestLayout()
            }
        }
        // The first shown layout at the height set before the show: back to WRAP_CONTENT, so panes
        // and the strip size the window again. Posted: not from inside the layout pass.
        if (_windowRefit.releaseHeightAfterLayout(isTileWindowVisible())) _handler.post { wrapWindowHeight() }
    }

    /**
     * Saga r35: after a configuration change made while the keyboard was hidden, gives the window
     * the height of its content for the new configuration BEFORE it is shown ([WindowHeightRefit]).
     * Called from [onWindowShown], which the platform runs before `mWindow.show()`. The input view
     * is measured here at the display's width (the IME's resources already carry the new
     * configuration; the view still has the old layout's width). Not for fullscreen mode, whose
     * input area fills the window, nor for a view other than the input column (the minimized key).
     */
    private fun setWindowHeightBeforeShow() {
        // Only after a configuration change made while hidden: an ordinary re-show (Minecraft
        // re-shows the keyboard after every character) measured the view at the display's width
        // and left the keys drawn at it (Minecraft landscape resize, Saga .83, 2026-12-19).
        if (!_windowRefit.wantsHeightBeforeShow) return
        val view = _shownInputView as? LinearLayout ?: return
        if (view.orientation != LinearLayout.VERTICAL || isFullscreenMode) return
        // A first show before the window's first traversal: attached to nothing, the keyboard view
        // does not know the navigation bar's inset, and the show would start that much too low.
        // There is no old height to replace either. Nothing measured: the change is spent.
        if (!view.isAttachedToWindow) {
            _windowRefit.heightToSetBeforeShow(wantedHeight = 0, windowHeight = 0)
            return
        }
        val window = window?.window ?: return
        val metrics = resources.displayMetrics
        view.measure(
            View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.AT_MOST),
        )
        val wanted = wantedHeight(view)
        // The measure above used the display's width, which is not the IME window's where the
        // window extends into a cutout: lay the view out again at the window's own width before
        // it is drawn (Keyboard2View keeps the key width of its last measure).
        view.requestLayout()
        val height = _windowRefit.heightToSetBeforeShow(wanted, window.decorView.height) ?: return
        // A hidden window can read 0 (Note10+ r37); the old height is then its last shown one.
        Log.i("CleverKeysService", "Window ${_windowRefit.oldHeightForLog(window.decorView.height)} px " +
            "(now ${window.decorView.height} px) from before a configuration change made while hidden: " +
            "setting $height px before it is shown")
        WindowLayoutUtils.updateLayoutHeightOf(window, height)
    }

    // =========================================================================
    // The keyboard's height against the screen ([RotationHeightClamp], N1 r40/r41 2026-11-30).
    // =========================================================================

    /**
     * How long [clampWindowForRotation]'s exact height stays on the window: through the input
     * restart (which resets it) until the new keyboard's first layout capped the pane, or a hide,
     * or [RotationClampHold.MAX_HOLD_MS] ([_rotationClampExpiry]).
     */
    private val _rotationClampHold = RotationClampHold()

    /** The exact height [clampWindowForRotation] set, put back after the restart reset it. */
    private var _rotationClampHeight = 0

    /** Ends a hold no shown layout ended ([RotationClampHold.MAX_HOLD_MS]); removed in onDestroy. */
    private val _rotationClampExpiry = Runnable {
        if (_rotationClampHold.onHiddenOrExpired() == RotationClampHold.Action.RELEASE) releaseRotationClamp()
    }

    /**
     * The input restart + refresh of each configuration change, posted for a clamped rotation and
     * superseded by a later change ([PendingConfigRestart]); a posted one is removed in onDestroy.
     */
    private val _pendingConfigChange = PendingConfigRestart(
        post = { _handler.post(it) },
        remove = { _handler.removeCallbacks(it) },
    )

    /** The pane cap last handed to the receiver, so a layout that changes nothing posts nothing. */
    private var _lastPaneHeightCap = -1

    /**
     * The height windows get below the status bar on the screen as it is now (the IME's
     * configuration is the new one inside onConfigurationChanged). API 30+ reads the maximum
     * window bounds and their status-bar/cutout inset; older releases have only displayMetrics.
     */
    private fun usableScreenHeight(): Int {
        val config = resources.configuration
        val key = ScreenHeightCache.Key(config.orientation, config.screenWidthDp, config.screenHeightDp, config.densityDpi)
        return _usableScreenHeight.get(key) { readUsableScreenHeight() }
    }

    /**
     * [usableScreenHeight] once per screen configuration ([ScreenHeightCache]): its API 30 read is
     * a window-manager binder call, and the pane cap asks it after every layout of the IME window.
     * Dropped in onConfigurationChanged.
     */
    private val _usableScreenHeight = ScreenHeightCache()

    /** The read behind [usableScreenHeight]. */
    private fun readUsableScreenHeight(): Int {
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val usable = usableScreenHeightApi30(landscape)
            if (usable > 0) return usable
        }
        val dm = resources.displayMetrics
        return RotationHeightClamp.usableHeight(landscape, dm.widthPixels, dm.heightPixels, 0)
    }

    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.R)
    private fun usableScreenHeightApi30(landscape: Boolean): Int = try {
        val metrics = getSystemService(android.view.WindowManager::class.java)?.maximumWindowMetrics
        if (metrics == null) {
            0
        } else {
            val top = metrics.windowInsets.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.displayCutout()
            ).top
            RotationHeightClamp.usableHeight(landscape, metrics.bounds.width(), metrics.bounds.height(), top)
        }
    } catch (e: RuntimeException) {
        0
    }

    /** [RotationHeightClamp.maxImeHeight] for the screen as it is now; 0 when unknown. */
    private fun maxImeHeightNow(): Int =
        RotationHeightClamp.maxImeHeight(usableScreenHeight(), resources.displayMetrics.density)

    /**
     * At a rotation (inside onConfigurationChanged, before super's input restart): when the shown
     * window is taller than the NEW screen allows, give it that exact height now. The window
     * manager laid the rotated screen out with the window's old height (Note10+ 1,432 px over
     * 1,017 px of landscape) and keeps it until this window's next layout; when that came after
     * Chrome's, Chrome's page was 0 px tall and blurred (N1). Returns true when it set the height:
     * the caller then posts the restart, so the layout this schedules reaches the window manager
     * first. Not in fullscreen mode, whose window fills the screen by design.
     */
    private fun clampWindowForRotation(newConfig: android.content.res.Configuration): Boolean {
        if (isFullscreenMode) return false
        val window = window?.window ?: return false
        val maxIme = maxImeHeightNow()
        val height = RotationHeightClamp.shouldClampAtRotation(isTileWindowVisible(), window.decorView.height, maxIme)
            ?: return false
        Log.i("CleverKeysService", "Rotation to ${newConfig.orientation}: window ${window.decorView.height} px " +
            "over a screen allowing $maxIme px: clamping it before the restart")
        _rotationClampHold.onClamped()
        _rotationClampHeight = height
        // The clamped layout re-lays the old views out at the new width; an open pane (the emoji
        // grid above all) is the slow part of it and is not shown at this height anyway. Back
        // after the restart (onConfigurationChanged) or at any release.
        _receiver?.suspendOpenPaneLayout()
        WindowLayoutUtils.updateLayoutHeightOf(window, height)
        _handler.removeCallbacks(_rotationClampExpiry)
        _handler.postDelayed(_rotationClampExpiry, RotationClampHold.MAX_HOLD_MS)
        return true
    }

    /**
     * The end of a rotation clamp ([_rotationClampHold] decided it): the window goes back to
     * `WRAP_CONTENT` (keyboard + capped pane) and a pane taken out of the layout comes back.
     */
    private fun releaseRotationClamp() {
        _handler.removeCallbacks(_rotationClampExpiry)
        _rotationClampHold.onReleased()
        _receiver?.resumeOpenPaneLayout()
        wrapWindowHeight()
    }

    /**
     * N1 residual (r42 2026-12-01): reads one character before the caret of the editor a guarded
     * rotation is about ([stage] names the moment for the log). Chrome blurred its page at the
     * rotation in the runs that lost the typing and answered `… on inactive InputConnection` to
     * the reads made then (7 of 9 blurred rotations, none of ~54 clean ones; Saga .83 / Note10+
     * build/nov30-r42-*). A null answer from an ordinary editor ([RotationShowGuard.readSaysConnectionLost])
     * marks the connection lost: the guard lets the app's hide stand instead of showing the
     * keyboard over a page that drops every edit. Terminals and blind remote fields are not judged
     * (they may answer null while working). One bounded IPC read, only inside the guard's own
     * window ([RotationShowGuard.isGuarding]): r43 (Saga .83 / Note10+) ran it at ordinary hides
     * 16 s and 28 s after a rotation, because the guard stays set until something ends it.
     *
     * The probe drops nothing. A relaunching app (Settings' search, the Google app, r43 D) answers
     * inactive from its OLD window and its recreated window keeps the text (`te`, then `tex`), so
     * the word in progress is dropped only when the guard ends with the connection still lost
     * ([_rotationShowTick]). The drop forgets the IME's tracking of the word, never editor text
     * (letters are committed as typed, no composing span).
     */
    private fun probeRotationConnection(stage: String) {
        if (!_rotationGuard.isGuarding(android.os.SystemClock.uptimeMillis())) return
        val ic = currentInputConnection ?: return
        val blind = TerminalUtils.isTerminalApp(currentInputEditorInfo, _config?.custom_terminal_packages)
        val before = try {
            ic.getTextBeforeCursor(1, 0)
        } catch (e: RuntimeException) {
            // A read that threw decides nothing.
            return
        }
        if (!RotationShowGuard.readSaysConnectionLost(blind, before)) return
        _rotationGuard.onConnectionLost(android.os.SystemClock.uptimeMillis())
        Log.i("CleverKeysService", "Rotation ($stage): the editor's connection answered as inactive; " +
            "no show over it unless a recreated window starts input")
    }

    /**
     * After a shown layout: caps an open content pane so the keyboard and the pane fit
     * [maxImeHeightNow] ([RotationHeightClamp.paneHeightCap]); the receiver resizes it. Posted:
     * not from inside the layout pass. Not in fullscreen mode, nor for the minimized keyboard
     * (its STYLE: the minimizer keeps the minimized view after an expand).
     */
    private fun updatePaneHeightCap() {
        if (!isTileWindowVisible() || isFullscreenMode || _minimizer.style != null) return
        val keyboard = _keyboardView.measuredHeight
        val cap = RotationHeightClamp.paneHeightCap(maxImeHeightNow(), keyboard, resources.displayMetrics.density)
        if (cap == _lastPaneHeightCap) return
        _lastPaneHeightCap = cap
        _handler.post { _receiver?.setPaneHeightCap(cap) }
    }

    /** The IME window's usual `WRAP_CONTENT` height, after [setWindowHeightBeforeShow] held it exactly. */
    private fun wrapWindowHeight() {
        val window = window?.window ?: return
        WindowLayoutUtils.updateLayoutHeightOf(window, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /**
     * The height [view]'s content needs. A vertical column (the input view container) clips its
     * own height to a short window but its children keep theirs; any other view's measured height
     * is what it asked for (Keyboard2View sizes itself from the configuration, whatever the spec).
     */
    private fun wantedHeight(view: View): Int {
        if (view !is LinearLayout || view.orientation != LinearLayout.VERTICAL) return view.measuredHeight
        val heights = (0 until view.childCount).mapNotNull { i ->
            val child = view.getChildAt(i)
            if (child == null || child.visibility == View.GONE) return@mapNotNull null
            val lp = child.layoutParams as? ViewGroup.MarginLayoutParams
            child.measuredHeight + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)
        }
        return WindowHeightRefit.columnHeight(view.paddingTop, view.paddingBottom, heights)
    }

    /** The part of [view]'s height inside the IME window (a child laid out past the window's bottom is cut). */
    private fun heightInWindow(view: View): Int {
        val windowHeight = view.rootView.height
        val at = IntArray(2).also { view.getLocationInWindow(it) }
        return minOf(view.height, windowHeight - at[1]).coerceAtLeast(0)
    }

    /** gh #175: collapse the keyboard to [style] until it is tapped or hidden. */
    fun minimizeKeyboard(style: MinimizedStyle) {
        _minimizer.minimize(style) { view ->
            (view as MinimizedKeyboardView).bind(style, _keyboardView.getTheme())
        }
    }

    // =========================================================================
    // Quick Settings tile (KeyboardTileService). The tile runs in this process on the main
    // thread and reaches this service through [getInstance], which is set in onCreate and
    // cleared in onDestroy, so the tile never holds the service past its lifetime.
    // =========================================================================

    /** Tile bookkeeping: the hide time and editor, whose hide it was, and a deferred show. */
    private val _tileShow = TileShowSession()

    /** Asks the keyboard back when an app's relaunch hides it on rotation; see [RotationShowGuard]. */
    private val _rotationGuard = RotationShowGuard()

    /**
     * The Shift, caps lock, Ctrl, Alt or Fn held at a rotation, put back after each reset the
     * rotation causes; see [RotationModifierCarry] (maintainer report 2026-11-22).
     */
    private val _rotationModifiers = RotationModifierCarry<List<Pointers.HeldModifier>>()

    /** The orientation of the last configuration seen, so [onConfigurationChanged] can tell a rotation. */
    private var _lastOrientation = android.content.res.Configuration.ORIENTATION_UNDEFINED

    /**
     * The content pane open when [_rotationGuard] armed (its opening event), reopened when the
     * keyboard comes back if the system closed it (the hide in between resets it), never when the
     * user closed or changed it; see [RotationPaneRestore].
     */
    private val _rotationPane = RotationPaneRestore<KeyValue.Event>()

    /** Uptime of the last orientation change, for the rotation diagnostics in [onWindowHidden]. */
    private var _rotationAtMs = 0L

    /**
     * Reopens [_rotationPane] once the keyboard is back after a rotation and the pane is closed:
     * the rotated app's new window finishes the old input view (resetContentPaneState), whether
     * the system restores the keyboard itself or [_rotationGuard] asks for it. Posted, so the
     * input view being started is in place; a no-op once the guard's window has passed.
     */
    private fun reopenRotationPane() {
        if (_rotationPane.pendingPane == null) return
        if (!_rotationGuard.isArmed) {
            _rotationPane.cancel()
            return
        }
        _handler.post {
            if (!isTileWindowVisible()) return@post
            val pane = _rotationPane.paneToReopen(_rotationGuard.isArmed, _receiver?.openPaneEvent()) ?: return@post
            _receiver?.handle_event_key(pane)
            // The field's restart asked auto-capitalisation for the APP's caret before the pane came
            // back; a search the pane restored owns typing now (r37: `clip` + `x` gave `clipX`).
            onInlineFieldOpened()
            tileLog { "rotation: reopened pane $pane" }
        }
    }

    /**
     * Whether the IME window is on screen, from onWindowShown / onWindowHidden. Read through
     * [isTileWindowVisible], which also requires `isInputViewShown()`.
     */
    private var _windowVisible = false

    /** The editor the input view was last started for (onStartInputView). */
    private var _viewEditor: EditorRef? = null

    /** Deferred-show requests sent since the tile armed the current one (for the log). */
    private var _tileShowAttempts = 0

    /**
     * Both visibility signals must agree: on the Saga the platform's own flags disagreed
     * (`mIsInputViewShown=true` with `mDecorViewVisible=false` on the home screen, 2026-10-20),
     * so one stale signal must never read as "the keyboard is showing".
     */
    private fun isTileWindowVisible(): Boolean = _windowVisible && isInputViewShown

    /** The editor input is bound to now, or null when input has not started / no connection. */
    private fun currentEditorRef(): EditorRef? {
        if (!currentInputStarted || currentInputConnection == null) return null
        return editorRefOf(currentInputEditorInfo)
    }

    private fun editorRefOf(info: EditorInfo?): EditorRef? = info?.let {
        EditorRef(
            packageName = it.packageName,
            fieldId = it.fieldId,
            typeNull = (it.inputType and android.text.InputType.TYPE_MASK_CLASS) == android.text.InputType.TYPE_NULL,
        )
    }

    /** Verbose-build-only tile diagnostics (logcat tag [TILE_TAG]). */
    private fun tileLog(message: () -> String) {
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TILE_TAG, message())
    }

    /** The deferred-show retry loop; posted on [_handler], removed in onDestroy. */
    private val _tileShowTick = object : Runnable {
        override fun run() {
            val visible = isTileWindowVisible()
            when (_tileShow.tick(android.os.SystemClock.uptimeMillis(), visible)) {
                TileShowSession.Tick.REQUEST_SHOW -> {
                    _tileShowAttempts++
                    requestShowSelfCompat()
                    tileLog {
                        "retry #$_tileShowAttempts: requestShowSelf sent " +
                            "(started=$currentInputStarted editor=${currentEditorRef()})"
                    }
                    _handler.postDelayed(this, TileShowSession.RETRY_INTERVAL_MS)
                }
                TileShowSession.Tick.EXPIRED ->
                    tileLog { "deferred show expired after $_tileShowAttempts attempts, never shown" }
                TileShowSession.Tick.IDLE ->
                    tileLog { "retry loop stopped (visible=$visible pending=${_tileShow.hasPending})" }
            }
        }
    }

    /** [RotationShowGuard]'s loop; posted on [_handler] after a hide, removed in onDestroy. */
    private val _rotationShowTick = object : Runnable {
        override fun run() {
            val visible = isTileWindowVisible()
            val current = currentEditorRef()
            when (_rotationGuard.check(android.os.SystemClock.uptimeMillis(), visible, current)) {
                RotationShowGuard.Check.REQUEST_SHOW -> {
                    // N1: a connection found lost at the rotation (probeRotationConnection, Chrome's
                    // blurred page) never gets here; the guard waits instead and its hide stands.
                    // TODO(N1 residual, r42 2026-12-01): a blur whose connection stays active (Saga
                    //  .83 emo-17: no inactive warning; the restart's caps read gave 0 on an empty
                    //  field) is caught only if Chrome's getTextBeforeCursor answers null there too,
                    //  unverified (r43 reads the probe's log line). Otherwise this show brings the
                    //  keyboard back over a page that drops every edit until the user's tap
                    //  (onShowInputRequested reconciles the word). See memory/todo.md
                    //  "Status 2026-12-01, r42 (agent)".
                    requestShowSelfCompat()
                    tileLog { "rotation: requestShowSelf sent (editor=$current)" }
                    _handler.postDelayed(this, RotationShowGuard.SHOW_SETTLE_MS)
                }
                RotationShowGuard.Check.WAIT -> _handler.postDelayed(this, RotationShowGuard.RETRY_INTERVAL_MS)
                RotationShowGuard.Check.DONE -> {
                    // The connection is still lost at the guard's end (no recreated window
                    // replaced it): the pane waiting for the re-show will not come back over it,
                    // and the word in progress, typed for that page, is dropped (the IME's
                    // tracking only; the editor's text is untouched).
                    val lost = _rotationGuard.lastHideWasForALostConnection
                    var dropped = false
                    if (lost) {
                        _rotationPane.cancel()
                        dropped = ::_suggestionHandler.isInitialized && _suggestionHandler.dropTrackedWord()
                        if (dropped) Log.i("CleverKeysService", "Rotation: the guard ended with the editor's " +
                            "connection still lost; the word in progress dropped")
                    }
                    tileLog {
                        "rotation: loop done (visible=$visible armed=${_rotationGuard.isArmed}" +
                            (if (_rotationGuard.lastHideWasTheAppsOwn) "; the app kept its window and hid the keyboard itself: its hide stands" else "") +
                            (if (lost) "; the editor's connection was lost at the rotation: the app's hide stands" else "") +
                            (if (dropped) "; the word in progress dropped" else "") + ")"
                    }
                }
            }
        }
    }

    /** The input window as the Quick Settings tile sees it. Main thread. */
    fun tileSnapshot(): TileWindowSnapshot = TileWindowSnapshot(
        windowVisible = isTileWindowVisible(),
        current = currentEditorRef(),
        lastEditor = _tileShow.lastEditor,
        hiddenAgeMs = _tileShow.hiddenAgeMs(android.os.SystemClock.uptimeMillis()),
        dismissedByUser = _tileShow.dismissedByUser,
    )

    /**
     * Logs one tile decision with every input (verbose builds), so a device run can be read
     * from logcat alone. [source] is "tap" or "label".
     */
    fun logTileDecision(source: String, isCurrentIme: Boolean, snapshot: TileWindowSnapshot, action: KeyboardTileAction) {
        tileLog {
            "$source: currentIme=$isCurrentIme $snapshot " +
                "flags(windowShownCb=$_windowVisible isInputViewShown=$isInputViewShown) -> $action"
        }
    }

    /**
     * Tile tap while the keyboard shows (full or minimized): hide it, as the user's own
     * dismissal, the same path the `hide_keyboard` command takes. When the shade has already
     * hidden it ([KeyboardTileDecision.wasShownBeforeTheShade]) it stays hidden, and that hide
     * now counts as the user's, so the next tap shows it.
     */
    fun hideFromTile() {
        _tileShow.cancel()
        _handler.removeCallbacks(_tileShowTick)
        if (isTileWindowVisible()) hideKeyboardByUser() else _tileShow.markHiddenByUser()
    }

    /**
     * Tile tap while the keyboard is hidden: arm a deferred show and start the retry loop. The
     * first request goes out at once when an editor is focused (it works under the shade, and
     * with `cmd statusbar click-tile`); the loop keeps asking while an app hides its own
     * keyboard around the shade, and waits while no editor is focused, until the window shows
     * or [TileShowSession.RETRY_WINDOW_MS] passes. [onWindowShown] then brings it back full
     * size. The request is bound to the app the keyboard was last shown in.
     */
    fun showFromTile() {
        val editorPackage = _tileShow.lastEditor?.packageName ?: currentEditorRef()?.packageName
        _tileShow.request(editorPackage, android.os.SystemClock.uptimeMillis())
        _tileShowAttempts = 0
        tileLog { "deferred show armed for $editorPackage" }
        _handler.removeCallbacks(_tileShowTick)
        _tileShowTick.run()
    }

    /**
     * Ask the system to show this IME (the tile's deferred show and [RotationShowGuard]). API 28+
     * has [requestShowSelf]; older releases take the IME window token. The system ignores either
     * while no client is focused.
     */
    private fun requestShowSelfCompat() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            requestShowSelf(0)
        } else {
            val token = window?.window?.attributes?.token ?: return
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
            @Suppress("DEPRECATION")
            imm.showSoftInputFromInputMethod(token, 0)
        }
    }

    /**
     * The user's own hide: the hide_keyboard key or the tile. Marks the hide as a dismissal (so
     * the tile does not read it as the shade's) before asking the system to hide the window.
     */
    fun hideKeyboardByUser() {
        _tileShow.noteUserDismiss()
        requestHideSelf(0)
    }

    /**
     * The `theme_next` / `theme_previous` commands: applies the theme [delta] steps from the
     * current one in Theme Manager's order (wrapping), exactly as choosing its card does, and
     * names it in the suggestion bar once the keyboard has redrawn (a Toast would sit under
     * the keyboard window).
     */
    fun cycleTheme(delta: Int) {
        val themes = ThemeSettingsActivity.themesInOrder(this)
        val current = DirectBootAwarePreferences.get_shared_preferences(this).getString("theme", Defaults.THEME) ?: Defaults.THEME
        val next = tribixbite.cleverkeys.theme.ThemeOrder.step(themes.map { it.first }, current, delta) ?: return
        ThemeSettingsActivity.applyTheme(this, next)
        val name = themes.first { it.first == next }.second
        _handler.postDelayed({ showSuggestionBarMessage(getString(R.string.theme_cycle_message, name)) }, THEME_MESSAGE_DELAY_MS)
    }

    /**
     * The `toggle_scene_motion` command: flips Appearance → Animated scenes
     * (`look_backdrop_motion`). The preference listener reloads the config and the keyboard
     * view applies it at once (`setKeyboard`); the suggestion bar names the new state.
     */
    fun toggleSceneMotion() {
        val prefs = DirectBootAwarePreferences.get_shared_preferences(this)
        val on = !Config.safeGetBoolean(prefs, "look_backdrop_motion", Defaults.LOOK_BACKDROP_MOTION)
        prefs.edit().putBoolean("look_backdrop_motion", on).apply()
        showSuggestionBarMessage(getString(if (on) R.string.scene_motion_on_message else R.string.scene_motion_off_message))
    }

    /**
     * The `toggle_true_black` command: flips Appearance → True Black Scenes
     * (`look_scene_true_black`); the keyboard repaints its scene (BackdropDrawable.setTuning)
     * and the suggestion bar names the new state.
     */
    fun toggleTrueBlack() {
        val prefs = DirectBootAwarePreferences.get_shared_preferences(this)
        val on = !Config.safeGetBoolean(prefs, "look_scene_true_black", Defaults.LOOK_SCENE_TRUE_BLACK)
        prefs.edit().putBoolean("look_scene_true_black", on).apply()
        showSuggestionBarMessage(getString(if (on) R.string.scene_true_black_on_message else R.string.scene_true_black_off_message))
    }

    /**
     * N-f (Note10+ r41): a show request for an input view that is already shown gets no
     * onStartInputView, so nothing reads the editor again. After the N1 blur, a tap on the page
     * sent only this; the keyboard kept `Xyz` (typed while the page dropped every edit) as the word
     * in progress, predicted `xyzq` and typed the next letter lowercase into an empty field. A
     * tracked word the editor does not end with is dropped here, and auto-capitalisation is asked
     * again for the editor's real caret.
     */
    override fun onShowInputRequested(flags: Int, configChange: Boolean): Boolean {
        val show = super.onShowInputRequested(flags, configChange)
        if (show && !configChange && isInputViewShown && ::_suggestionHandler.isInitialized) {
            if (_suggestionHandler.reconcileTypedWordWithEditor(currentInputConnection, currentInputEditorInfo)) {
                tileLog { "show request: the tracked word is not in the editor; dropped" }
                restoreAutoCapitalisation()
            }
        }
        return show
    }

    override fun onWindowShown() {
        super.onWindowShown()
        if (_destroyed) return
        // Before anything else and before the platform shows the window (it calls this first):
        // a configuration change made while hidden must not reach the screen at the old height.
        setWindowHeightBeforeShow()
        _windowVisible = true
        _handler.removeCallbacks(_tileShowTick)
        val requested = _tileShow.onWindowShown()
        tileLog { "onWindowShown: editor=$_viewEditor tileShow=$requested after $_tileShowAttempts attempts" }
        // The tile's show is the full keyboard (a minimized one is reset on hide already).
        if (requested) _minimizer.expand()
        // Back after a rotation: reopen the pane the new window's input start closed.
        reopenRotationPane()
        // Shown again after the app hid it at a rotation (Chrome): the carried modifiers were put
        // back by this show's input view start; its later resets get them for the short window,
        // and a show over another field ends the carry.
        _rotationModifiers.onWindowShown(_viewEditor, android.os.SystemClock.uptimeMillis())
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        if (_destroyed) return
        _voiceInput?.cancel()
        _windowVisible = false
        if (_windowRefit.releaseHeightOnHide()) wrapWindowHeight()
        // A rotation clamp still held: nothing left to protect, and a stale exact height must not
        // reach the next show.
        if (_rotationClampHold.onHiddenOrExpired() == RotationClampHold.Action.RELEASE) releaseRotationClamp()
        val now = android.os.SystemClock.uptimeMillis()
        _tileShow.onWindowHidden(_viewEditor, now)
        tileLog { "onWindowHidden: editor=$_viewEditor byUser=${_tileShow.dismissedByUser}" }
        // A hide the user did not make right after a rotation (Chrome hides the keyboard then)
        // keeps the carried modifiers until the keyboard is next shown; the user's hide ends them.
        _rotationModifiers.onWindowHidden(_tileShow.dismissedByUser, now)
        // A hide right after a rotation that the user did not make: the app's relaunch, or Chrome's
        // hide of a page it blurred (N1). Read the editor first: a lost connection lets the hide stand.
        if (!_tileShow.dismissedByUser) probeRotationConnection("hide")
        // Only a hide inside the guard's window is the rotation's (and logged as such).
        val guarded = _rotationGuard.isGuarding(now)
        val restore = _rotationGuard.onWindowHidden(_tileShow.dismissedByUser, now)
        if (guarded) tileLog { "rotation: hidden ${now - _rotationAtMs} ms after it, restore=$restore" }
        if (restore) {
            _handler.removeCallbacks(_rotationShowTick)
            _handler.postDelayed(_rotationShowTick, RotationShowGuard.RETRY_INTERVAL_MS)
        }
    }

    /**
     * Back while the keyboard shows is the user dismissing it (marked for the tile); any
     * hardware key while a deferred show is armed means the user is typing: drop the show, the
     * rotation guards, and (for a key that types) the carried modifiers.
     */
    // TODO(Saga r25, 2026-11-27): words typed on a hardware keyboard go straight to the app; the
    // keyboard sees only selection updates, so they are never learned (no commit reaches the learn
    // funnel). Out of scope for the learning fixes; deletions there do close the learn window.
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK && isTileWindowVisible()) _tileShow.noteUserDismiss()
        if (_tileShow.hasPending) tileLog { "deferred show cancelled by key $keyCode" }
        _tileShow.onUserInput()
        _rotationGuard.onUserInput(RotationShowGuard.UserInput.HARDWARE_KEY)
        _rotationPane.onUserInput()
        // Typing on a hardware keyboard (while the soft one is hidden after a rotation, say) ends
        // the carried modifiers. System keys (volume, Back, media) are not typing: Back while the
        // keyboard shows is the user's hide, which onWindowHidden reports.
        if (event?.isSystem != true) _rotationModifiers.onUserInput()
        return super.onKeyDown(keyCode, event)
    }

    /**
     * The floating button leaves the app the whole screen (content insets at the window's
     * bottom) and takes touches only on the button itself, so the rest of the strip it sits in
     * passes taps and scrolls through to the app. The bar keeps the default insets: the app is
     * resized to sit above it.
     */
    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val view = _minimizer.minimized as? MinimizedKeyboardView ?: return
        val plan = tribixbite.cleverkeys.minimize.MinimizedInsets.plan(
            _minimizer.style, view.isAttachedToWindow
        ) { view.rootView.height } ?: return
        outInsets.contentTopInsets = plan.topInsets
        outInsets.visibleTopInsets = plan.topInsets
        if (plan.touchRegionOnly) {
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
            view.touchableArea(_touchableRect)
            outInsets.touchableRegion.set(_touchableRect)
        }
    }

    private val _touchableRect = android.graphics.Rect()

    override fun updateFullscreenMode() {
        super.updateFullscreenMode()
        updateSoftInputWindowLayoutParams()
    }

    /**
     * Updates soft input window layout parameters for IME.
     *
     * v1.32.375: Window layout management extracted to WindowLayoutUtils (Kotlin).
     * Configures edge-to-edge display, window height, input area height, and gravity.
     */
    private fun updateSoftInputWindowLayoutParams() {
        val window = window?.window ?: return
        val inputArea = window.findViewById<View>(android.R.id.inputArea)
        WindowLayoutUtils.updateSoftInputWindowLayoutParams(window, inputArea, isFullscreenMode)
    }

    override fun onCurrentInputMethodSubtypeChanged(subtype: InputMethodSubtype) {
        // gh #160: pass the DELIVERED subtype through — re-deriving via the IMM inside this
        // callback can return the old subtype, and tag-only matching aliases duplicate
        // languageTags (ar/ar_TN); either way the switch was invisible.
        refreshSubtypeImm(changedTo = subtype)
        _keyboardView.setEditorAction(editorAction)
        _keyboardView.setKeyboard(current_layout())
        restoreAutoCapitalisation()
        // REMOVED: Redundant layout update - now handled exclusively by PredictionViewSetup's GlobalLayoutListener
        // This eliminates double initialization and input lag on app switches
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        if (_destroyed) {
            super.onConfigurationChanged(newConfig)
            return
        }
        val changedAtMs = android.os.SystemClock.uptimeMillis()
        // The screen may be another one now (a rotation, a size, a density, a fold).
        _usableScreenHeight.invalidate()
        // Shown or hidden: the window's height comes from its last layout, so the next shown
        // layouts check it holds the content measured for this configuration (Saga r34).
        _windowRefit.onConfigurationChanged(isTileWindowVisible())
        // Taken before super, for every configuration change: its restart resets the view
        // (Keyboard2View.reset), and the app may be recreated by it, for a rotation and as much for
        // the system's dark mode, a font size or a resize (maintainer, 2026-11-23). Only what the
        // user latched or locked: auto-capitalisation's Shift is asked again for the field shown
        // after the change, and a carried one landed in the clipboard pane's search (r37).
        _rotationModifiers.onConfigurationChanged(
            currentEditorRef(), _keyboardView.userHeldModifiers().ifEmpty { null }, changedAtMs
        )
        // Before super: its RESET_NEW_CONFIGURATION re-show comes next, and the guard needs the
        // window and editor as they were before the rotation.
        if (newConfig.orientation != _lastOrientation &&
            _lastOrientation != android.content.res.Configuration.ORIENTATION_UNDEFINED
        ) {
            _rotationAtMs = changedAtMs
            val pane = _receiver?.openPaneEvent()
            _rotationGuard.onOrientationChanged(isTileWindowVisible(), currentEditorRef(), _rotationAtMs, pane != null)
            _rotationPane.onRotation(pane, _rotationGuard.isArmed)
            // The clipboard pane usually stays open through the rotation; its search/tab carry
            // must still count the app's hide that may follow as this rotation's (Saga .83 r39).
            if (::_clipboardManager.isInitialized) _clipboardManager.onOrientationChanged(newConfig.orientation)
            // The pane cap was the old screen's (N1): the next shown layout sets the new one.
            _receiver?.clearPaneHeightCap()
            _lastPaneHeightCap = -1
            tileLog { "rotation: ${_lastOrientation} -> ${newConfig.orientation} armed=${_rotationGuard.isArmed} " +
                "modifiers=${_rotationModifiers.isArmed}" }
        }
        val rotated = newConfig.orientation != _lastOrientation &&
            _lastOrientation != android.content.res.Configuration.ORIENTATION_UNDEFINED
        _lastOrientation = newConfig.orientation
        // A clamped rotation's restart still posted is superseded by this change: run twice, the
        // older one would apply its stale configuration and restart input once more, after or
        // before this one (pre-tag audit 2026-12-02). The superseded restart owned a clamp hold: a
        // rotation that needs no clamp ends it; any other change keeps it (the screen is the
        // clamped one) and takes over its restart. The bookkeeping is [PendingConfigRestart]'s.
        //
        // The restart and the refresh take this thread ~50-80 ms (Note10+ r41); run at once they
        // delayed the clamped layout past Chrome's (Saga: 67-74 ms in the blurred runs, 26 ms in
        // the clean ones). For a clamped change they are posted, so they wait behind the layout
        // traversal the clamp scheduled (its sync barrier) and the short window reaches the window
        // manager first.
        _pendingConfigChange.onConfigurationChanged(
            rotated = rotated,
            // N1 (r41): a rotation while shown first gives the window a height the new screen allows.
            clamp = { clampWindowForRotation(newConfig) },
            endSupersededClamp = ::endSupersededRotationClamp,
        ) { clamped ->
            super.onConfigurationChanged(newConfig)
            // CRITICAL: Refresh config when orientation changes to update landscape/portrait margins
            // Without this, landscape margins are never applied because Config.orientation_landscape
            // isn't updated when the device rotates
            refresh_config()
            if (clamped) {
                // The pane is back in the layout for the new views. The restart's window show
                // reset the height to WRAP_CONTENT (onConfigureWindow / updateFullscreenMode) while
                // its input view start reopened the pane uncapped (Saga r42: keyboard 565 + pane
                // 324 = 889 px over 859 px of Chrome's page): the clamped height goes back until
                // the new keyboard's first layout has capped the pane (checkWindowHeight).
                _receiver?.resumeOpenPaneLayout()
                when (_rotationClampHold.onRestartDone(isTileWindowVisible())) {
                    RotationClampHold.Action.REASSERT ->
                        window?.window?.let { WindowLayoutUtils.updateLayoutHeightOf(it, _rotationClampHeight) }
                    RotationClampHold.Action.RELEASE -> releaseRotationClamp()
                    else -> Unit
                }
            }
            // N1 residual: did the rotation leave the editor's connection alive? (After super: its
            // restart's own reads came first in the logged runs.)
            if (rotated) probeRotationConnection("restart")
            // The refresh keeps what the view holds (ConfigPropagator.resetKeyboardView; a theme rebuild
            // in it hands that to the new view). Once more for the field shown now, in case super's
            // restart showed it without them (a no-op when it put them back), and auto-capitalisation
            // asked again.
            if (isInputViewShown) {
                restoreRotationModifiers(currentEditorRef())
                restoreAutoCapitalisation()
            }
        }
    }

    /**
     * A clamped rotation whose posted restart a later rotation superseded (onConfigurationChanged),
     * when the later one needs no clamp: the pane taken out of the layout comes back and the window
     * returns to WRAP_CONTENT, as the superseded restart's own release would have done.
     */
    private fun endSupersededRotationClamp() {
        if (_rotationClampHold.isHeld) releaseRotationClamp() else _receiver?.resumeOpenPaneLayout()
    }

    /** Puts back what [_rotationModifiers] carries for [editor], if anything. */
    private fun restoreRotationModifiers(editor: EditorRef?) {
        val held = _rotationModifiers.heldFor(editor, android.os.SystemClock.uptimeMillis()) ?: return
        _keyboardView.restoreHeldModifiers(held)
        tileLog { "rotation: put back ${held.size} held modifier(s)" }
    }

    /**
     * Shows auto-capitalisation's Shift again after something other than a field start reset the
     * keyboard view, which drops every modifier ([Keyboard2View.reset]): a letter layout shown
     * again (KeyboardReceiver), a subtype change, a configuration refresh. A field start needs
     * none: onStartInputView runs auto-capitalisation itself. Todo item 42.
     */
    fun restoreAutoCapitalisation() {
        if (isInputViewShown && ::_keyeventhandler.isInitialized) _keyeventhandler.onKeyboardReset()
    }

    /**
     * A finger or a TalkBack activation on a key (Keyboard2View): the user is typing. Drops the
     * carried modifiers and the pane restore (pre-tag review S3, 2026-11-25), and tells the show
     * guard, which stays armed: typing while the phone rotates still gets the keyboard back in an
     * app whose relaunch hides it. Only a submit ([onEditorSubmit]) or a hardware key disarms it.
     */
    fun onKeyboardTouched() {
        _rotationModifiers.onUserInput()
        _rotationGuard.onUserInput(RotationShowGuard.UserInput.KEY_TOUCH)
        _rotationPane.onUserInput()
    }

    /**
     * Enter or the action key went to the app (KeyEventHandler, KeyboardReceiver): the user
     * submitted. An app that hides the keyboard right after (a search showing its results) keeps
     * its hide, so the rotation show guard is disarmed (pre-tag review S3 and its follow-up).
     */
    fun onEditorSubmit() {
        _rotationGuard.onUserInput(RotationShowGuard.UserInput.SUBMIT)
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (_destroyed) return
        // Selection UI sees every callback, including ranges owned by a suffix
        // edit. Only manual/unowned movement reaches phrase and cursor tracking.
        _keyeventhandler.selection_updated(oldSelStart, newSelStart)
        _voiceInput?.onSelectionChanged(newSelStart, newSelEnd, candidatesStart)
        if ((oldSelStart == oldSelEnd) != (newSelStart == newSelEnd)) {
            _keyboardView.set_selection_state(newSelStart != newSelEnd)
        }
        _suggestionHandler.onEditorSelectionChanged(newSelStart, newSelEnd) {
            _keyboardView.onContinuousSelectionChanged(newSelStart, newSelEnd)

            // An edit may have deleted the newest learned word (Saga r20 F5; a deleted or overtyped
            // selection too, audit A2): its learning goes now, before the cursor sync below decides
            // the bar. The handler decides which updates can be such an edit.
            _suggestionHandler.onUnownedSelectionUpdate(
                oldSelStart, oldSelEnd, newSelStart, newSelEnd, currentInputConnection
            )

            // Cursor prediction sync applies only to a caret that moved or replaced a selection.
            if (InputCoordinator.leavesCaretToSync(oldSelStart, oldSelEnd, newSelStart, newSelEnd)) {
                _inputCoordinator.onCursorMoved(
                    newPosition = newSelStart,
                    ic = currentInputConnection,
                    language = _config?.primary_language ?: "en",
                    editorInfo = currentInputEditorInfo,
                    selectionDeleted = InputCoordinator.endsSelectionAtItsStart(
                        oldSelStart, oldSelEnd, newSelStart, newSelEnd
                    ),
                )
            } else if (newSelStart != newSelEnd) {
                _inputCoordinator.onSelectionMade(
                    currentInputConnection, _config?.primary_language ?: "en", currentInputEditorInfo
                )
            }
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        if (_destroyed) {
            super.onFinishInputView(finishingInput)
            return
        }
        // Keyboard hidden / field left: stop listening and drop the uncommitted tail (FR-8).
        _voiceInput?.cancel()
        _keyboardView.cancelContinuousSwipe()
        _suggestionHandler.onEditorSessionChanged()
        // Dialogs shown over the keyboard (clipboard filter, private-exposure confirm, …) go with
        // it; left open they reappear with the keyboard in the next app.
        Utils.dismiss_ime_dialogs()
        super.onFinishInputView(finishingInput)
        // gh #175: a minimized keyboard comes back full size the next time it is shown.
        _minimizer.reset()
        _keyboardView.reset()

        // Clear suggestions to prevent stale state/crashes on app switch. A live bar message is
        // dropped first: clearSuggestions leaves one alone (Note10+ r18, 2026-11-26).
        _suggestionBar?.dismissTemporaryMessage()
        // The field's autofill chips go with it, in password mode too (clearSuggestions returns
        // early there).
        _suggestionBar?.setInlineAutofillView(null)
        _suggestionBar?.clearSuggestions()
        // clearSuggestions leaves the password UI alone; the field's password must not outlive it.
        _suggestionBar?.clearPasswordText()

        // v1.2.6: Cancel any pending cursor sync
        _inputCoordinator.cancelPendingCursorSync()

        // W5 (audit 2026-09-26): the word typed right before leaving the field ("…see you" +
        // tap elsewhere) never passed through a space/punctuation completion. Learn it through
        // the normal gated funnel (password/incognito/master all apply) BEFORE the tracker is
        // cleared and the learned stores are checkpointed below.
        if (::_suggestionHandler.isInitialized) {
            _suggestionHandler.flushTypedWordOnFinishInput(currentInputConnection)
        }

        // TODO(r24 observation, 2026-11-27): this also runs when a rotation finishes the input
        // view (Chrome's input restart, an app that recreates its window such as Settings
        // search; Samsung Notes keeps the view and keeps the undo), so the swipe's auto-insert
        // tracking is gone and the first Backspace deletes only the trailing space instead of the
        // #110 whole-word undo. Older than the 2026-11-26/27 learning work (clearAll here dates
        // from 2026-03-12). Keeping it across a same-field restart would need the editor to prove
        // the word is still there. Learning is correct either way.
        // Clear prediction context to prevent cross-app text leaking
        // (e.g., typing "t" in app A then "h" in app B showing "th" predictions)
        _contextTracker.clearAll()

        // Checkpoint learned data (context LM bigrams + user vocabulary) — the
        // natural "user left the field" moment. Async debounced-store flush;
        // no-op when nothing is dirty (2026-08-06 persistence fix).
        _predictionCoordinator?.flushLearnedData()

        // Before the reset closes it: a pane the rotation's pane restore holds that is still open
        // is being closed by the system and may come back; none open means the user closed it.
        _rotationPane.onInputViewFinishing(_receiver?.openPaneEvent())
        // Reset content pane state (hide emoji/clipboard if open)
        _receiver?.resetContentPaneState()
    }

    // ==================== Inline Autofill Support (API 30+) ====================
    // These callbacks enable seamless password manager integration without button presses.
    // The system automatically calls these when focusing on autofill-enabled fields.

    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: android.os.Bundle): android.view.inputmethod.InlineSuggestionsRequest? {
        // Always allow inline autofill suggestions when the feature is available

        return try {
            tribixbite.cleverkeys.autofill.InlineAutofillUtils.createInlineSuggestionsRequest(this)
        } catch (e: Exception) {
            android.util.Log.e("CleverKeysService", "Failed to create inline suggestions request", e)
            null
        }
    }

    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: android.view.inputmethod.InlineSuggestionsResponse): Boolean {
        // Always handle inline autofill suggestions when available

        val inlineSuggestions = response.inlineSuggestions
        if (inlineSuggestions.isEmpty()) {
            // The platform sends an empty response to remove the chips it sent before (AOSP
            // InlineSuggestionSession skips one only after another empty response): clear them,
            // or chips for a field that no longer matches stay in the bar.
            _suggestionBar?.setInlineAutofillView(null)
            return false
        }
        // No bar yet (a response before the first input view): not shown, so not handled.
        val bar = _suggestionBar ?: return false

        return try {
            val inlineSuggestionView = tribixbite.cleverkeys.autofill.InlineAutofillUtils.createView(
                inlineSuggestions,
                this
            )

            // Display inline autofill suggestions in the suggestion bar
            bar.setInlineAutofillView(inlineSuggestionView)

            true
        } catch (e: Exception) {
            android.util.Log.e("CleverKeysService", "Failed to display inline suggestions", e)
            false
        }
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
        // NOTE: ConfigurationManager is the primary SharedPreferences listener and handles
        // config refresh. This method handles additional UI updates.
        // (v1.32.412: Delegated to PreferenceUIUpdateHandler)

        // Skip if keyboard components aren't initialized yet (happens when SettingsActivity
        // triggers preference changes before keyboard has been used)
        if (!::_layoutBridge.isInitialized) {
            return
        }

        // Initialize handler lazily (depends on components that may not exist yet)
        if (_preferenceUIUpdateHandler == null) {
            // Language reloads are not here: they go through ActiveLanguageSync from
            // onConfigChanged (GH #186/#61), which also sees layout switches.
            _preferenceUIUpdateHandler = PreferenceUIUpdateHandler.create(
                _config,
                _layoutBridge,
                { _keyboardView },
                { _suggestionBar },
                // Cancels a warm-up of the layout just left and builds for the new one (M-20).
                { if (::_inputCoordinator.isInitialized) _inputCoordinator.prewarmGeometricEngine() }
            )
        }

        _preferenceUIUpdateHandler?.handlePreferenceChange(key)
        if (key == tribixbite.cleverkeys.SuggestionBarPane.PREF_EMOJI_BUTTON ||
            key == tribixbite.cleverkeys.SuggestionBarPane.PREF_VOICE_BUTTON
        ) {
            tribixbite.cleverkeys.SuggestionBarPane.refreshSideButtons(
                _topPane,
                _scrollView,
                _suggestionBar,
                prefs.getBoolean(tribixbite.cleverkeys.SuggestionBarPane.PREF_EMOJI_BUTTON, true),
                prefs.getBoolean(tribixbite.cleverkeys.SuggestionBarPane.PREF_VOICE_BUTTON, true),
            )
        }
        if (key == EmojiSuggestionProvider.PREF_EMOJI_SUGGESTIONS) {
            _suggestionBar?.setEmojiSuggestionsEnabled(
                prefs.getBoolean(EmojiSuggestionProvider.PREF_EMOJI_SUGGESTIONS, EmojiSuggestionProvider.DEFAULT_ENABLED)
            )
        }
        // The secondary language's custom / disabled words: its dictionary is rebuilt.
        if (key != null) _predictionCoordinator?.onUserWordsChanged(key)
        // A disabled-words change reaches the predictor's disabled sets (both languages) now,
        // before the next swipe is filtered (Saga r20 F6: they reloaded only at the next tap).
        if (key != null && LanguagePreferenceKeys.languageFromDisabledWordsKey(key) != null) {
            _predictionCoordinator?.getWordPredictor()?.reloadDisabledWords()
        }
    }

    /**
     * [ACTION_LANGUAGE_PACKS_CHANGED]: re-resolve the active languages now. The refresh runs
     * [onConfigChanged], whose ActiveLanguageSync loads a secondary that became available (a pack
     * imported for a stored-but-missing secondary) and drops one that went. A pack re-imported
     * for the SAME active secondary changes no resolution, so its dictionary is reloaded here from
     * the new file.
     */
    private fun onLanguagePacksChanged() {
        val before = _config?.activeLanguages()?.secondary
        _configManager.refresh(resources)
        val after = _config?.activeLanguages()?.secondary
        // The PRIMARY's pack re-imported or removed: its dictionary is reloaded from what is there
        // now (a language change reloads through ActiveLanguageSync instead). The decision is
        // LanguagePacksChangedPlan's (LanguagePacksChangedTest).
        val primary = _config?.activeLanguages()?.primary
        val plan = tribixbite.cleverkeys.langpack.LanguagePacksChangedPlan.plan(
            before, after, primary, _primaryPackStamp, primary?.let { primaryPackStamp(it) },
        )
        plan.reloadSecondary?.let { _predictionCoordinator?.reloadWordPredictorSecondaryDictionary(it) }
        if (primary != null && plan.reloadPrimary == primary) _predictionCoordinator?.reloadWordPredictorDictionary(primary)
        plan.stamp?.let { _primaryPackStamp = it }
    }

    override fun onEvaluateFullscreenMode(): Boolean {
        /* Entirely disable fullscreen mode. */
        return false
    }

    /** Not static */
    // v1.32.368: Receiver inner class removed - functionality moved to KeyboardReceiver class

    /**
     * Gets connection token for IME operations.
     * (v1.32.368: Made public for KeyboardReceiver)
     */
    fun getConnectionToken(): IBinder? {
        return window?.window?.attributes?.token
    }

    /**
     * Gets current configuration.
     * (v1.32.368: Added for KeyboardReceiver)
     */
    fun getConfig(): Config? {
        return _config
    }

    // v1.32.349: showDateFilterDialog() moved to ClipboardManager (now showFilterDialog())

    // SuggestionBar.OnSuggestionSelectedListener implementation
    /**
     * Update context with a completed word
     * (v1.32.361: Delegated to SuggestionHandler)
     *
     * NOTE: This is a legacy helper method. New code should use
     * _contextTracker.commitWord() directly with appropriate PredictionSource.
     */
    private fun updateContext(word: String) {
        _suggestionHandler.updateContext(word)
    }

    // Suggestion/Prediction Methods (v1.32.406: Delegated to SuggestionBridge)
    // WP9 R-1 step 6: the dead handlePredictionResults chain (service → bridge → SH's legacy
    // auto-inserting entry; zero callers) was deleted — swipe results flow only through
    // InputCoordinator → SuggestionHandler.handleSwipePredictionResults.

    override fun onSuggestionSelected(word: String) {
        _suggestionBridge.onSuggestionSelected(word)
    }

    fun handleRegularTyping(text: String) {
        _suggestionBridge.handleRegularTyping(text)
    }

    fun handleBackspace() {
        _suggestionBridge.handleBackspace()
    }

    fun handleNonTextInput() {
        _suggestionBridge.handleNonTextInput()
    }

    fun handleDeleteLastWord() {
        _suggestionBridge.handleDeleteLastWord()
    }

    /**
     * Trigger a keyboard event (like SWITCH_FORWARD) from external callers.
     * Used by custom short swipe mappings for layout switching.
     * (v1.33.x: Added for short swipe customization support)
     */
    fun triggerKeyboardEvent(event: KeyValue.Event) {
        _receiver?.handle_event_key(event)
    }

    /** The voice_input key / command (KeyboardReceiver → here). */
    fun onEmojiButtonClicked() {
        _receiver?.handle_event_key(KeyValue.Event.SWITCH_EMOJI)
    }

    private fun getOrCreateVoiceController(): tribixbite.cleverkeys.stt.VoiceInputController =
        _voiceInput ?: tribixbite.cleverkeys.stt.VoiceInputController(
            VoiceInputBridge(
                context = this,
                prefsProvider = { DirectBootAwarePreferences.get_shared_preferences(this) },
                editorInfo = { currentInputEditorInfo },
                inputConnection = { currentInputConnection },
                inlineTarget = { if (::_keyeventhandler.isInitialized) _keyeventhandler.activeInlineTarget() else null },
                suggestionBar = { _suggestionBar },
                announcer = { if (::_keyboardView.isInitialized) _keyboardView else null },
                config = { _config },
                onExternalEdit = {
                    // Dictation wrote to the field: the typed-word state no longer describes it.
                    if (::_contextTracker.isInitialized) _contextTracker.clearCurrentWord()
                    if (::_suggestionHandler.isInitialized) _suggestionHandler.onEditorSessionChanged()
                },
            )
        ).also { _voiceInput = it }

    fun onVoiceInputKey() {
        getOrCreateVoiceController().onKeyPressed()
    }

    /** Triggered by holding the suggestion bar mic button for 2 seconds. */
    fun onVoiceTranslateKey() {
        getOrCreateVoiceController().onTranslateKeyPressed()
    }

    // Todo 13c (2026-10-28): the private calculateDynamicKeyboardHeight /
    // getUserKeyboardHeightPercent wrappers had no caller, and they were the only callers of
    // KeyboardDimensionsHelper's height methods; the helper is deleted (DeadPlumbingDriftTest).
    // The keyboard height comes from Config.refresh (KeyboardHeightPrefs.percent).

    // Called by Keyboard2View when swipe typing completes.
    // wasShiftActive (v1.32.926): shift state for capitalize-first-letter;
    // wasShiftLocked (v1.33.8): caps-lock state for ALL CAPS.
    fun cancelContinuousSwipe() { _keyboardView.cancelContinuousSwipe() }

    /** Drop destructive ownership after an editor-verification failure in a phrase. */
    fun onContinuousCommitRejected() { _suggestionHandler.onExplicitEdit() }

    /** The verified separator belongs to the same word; do not learn it again. */
    fun appendContinuousSeparator(ic: android.view.inputmethod.InputConnection,
        info: android.view.inputmethod.EditorInfo, word: String, ownsSession: () -> Boolean): Boolean =
        _suggestionHandler.appendContinuousSeparator(ic, info, word, ownsSession)

    fun handleSwipeTyping(
        swipedKeys: List<KeyboardData.Key>,
        swipePath: List<android.graphics.PointF>,
        timestamps: List<Long>,
        wasShiftActive: Boolean = false,
        wasShiftLocked: Boolean = false,
        control: InputCoordinator.SwipeCommitControl? = null,
        /** CTC-only unsmoothed trace (+ lift sample); null → CTC uses [swipePath]. */
        ctcTrace: RawSwipeTrace? = null,
    ) {
        _voiceInput?.onManualEdit() // the swiped word would replace the dictation's underlined tail
        // v1.32.350: Delegated to InputCoordinator
        val ic = currentInputConnection
        val editorInfo = currentInputEditorInfo
        _inputCoordinator.handleSwipeTyping(swipedKeys, swipePath, timestamps, ic, editorInfo, resources, wasShiftActive, wasShiftLocked, control, ctcTrace)
    }

    /**
     * Inflates a view with the current theme.
     * (v1.32.368: Made public for KeyboardReceiver)
     * (v1.32.500: Stamps _currentViewThemeId for stale view detection)
     */
    fun inflate_view(layout: Int): View {
        val themeId = _config?.theme ?: 0
        // Stamp the keyboard view's theme (for stale view detection in onStartInputView and
        // the theme-changed receiver)
        if (layout == R.layout.keyboard) {
            _viewTheme.onKeyboardViewInflated()
        }
        return View.inflate(ContextThemeWrapper(this, themeId), layout, null)
    }

    /** The theme a keyboard view inflated now would be drawn with. */
    private fun currentKeyboardThemeStamp(): KeyboardViewThemeStamp {
        val cfg = _config
        val provider = ThemeProvider.getInstance(this)
        return KeyboardViewThemeStamp.of(
            cfg?.theme ?: 0, cfg?.themeName ?: "",
            runtimeAppearance = { name -> provider.appearanceOf(name) },
        ) { name -> provider.getColorScheme(name) }
    }

    // ARC-084 (2026-08-29): updateCGRPredictions/checkCGRPredictions were re-exported here
    // for "Keyboard2View's CGR store/clear path" — a path whose store had no caller. The
    // whole chain is deleted; pinned by DeadPlumbingDriftTest.

    // ARC-099 (2026-08-30): three pass-throughs to the KeyboardDimensionsHelper "legacy"
    // swipe-prediction methods were re-exported here with zero callers of their own — the
    // only thing that made those helpers reachable by the linker. Whole chain deleted;
    // pinned by DeadPlumbingDriftTest.

    /**
     * Show a temporary message in the suggestion bar.
     * Used for feedback when Toast is suppressed (Android 13+ IME restrictions).
     *
     * @param message The message to display
     * @param durationMs How long to show the message (default 1500ms)
     * @since v1.2.0
     */
    /**
     * KeyboardReceiver: the content pane's inline fields (clipboard search/editor/tags, emoji and
     * GIF search) went away. Clears suggestions a swipe into one of them left on the bar.
     */
    fun onInlineFieldsClosed() {
        if (::_suggestionHandler.isInitialized) _suggestionHandler.onInlineFieldsClosed()
        _voiceInput?.onInlineFieldsChanged()
    }

    /**
     * KeyboardReceiver: a clipboard search or entry edit took typing over without a key press
     * (a tap on the search box, an edit started or resumed, a rotation's search restored):
     * auto-capitalisation's Shift for the app's caret goes ([KeyEventHandler.onInlineFieldOpened]).
     */
    fun onInlineFieldOpened() {
        if (::_keyeventhandler.isInitialized) _keyeventhandler.onInlineFieldOpened()
        _voiceInput?.onInlineFieldsChanged()
    }

    /** KeyboardReceiver: the emoji or GIF search took typing over ([onInlineFieldOpened] is the clipboard's). */
    fun onInlineSearchOpened() {
        _voiceInput?.onInlineFieldsChanged()
    }

    fun showSuggestionBarMessage(message: String, durationMs: Long = 1500L) {
        _suggestionBar?.showTemporaryMessage(message, durationMs)
    }

    /**
     * [showSuggestionBarMessage] only while the keyboard is on screen and has a bar. False when
     * the message was not shown, so a caller outside the keyboard's own input (the clipboard
     * service's size refusal, Pixel r31 2026-11-29) can fall back to a Toast. Main thread.
     */
    /** See [DeferredBarNotice]; the bar shows it for [NOTICE_BAR_MS]. */
    private val _deferredNotice by lazy {
        DeferredBarNotice(
            schedule = { r, ms -> _handler.postDelayed(r, ms) },
            unschedule = { r -> _handler.removeCallbacks(r) },
            showOnBar = { m -> showSuggestionBarMessage(m, NOTICE_BAR_MS) },
            showOnBarIfShown = { m -> showSuggestionBarMessageIfShown(m, NOTICE_BAR_MS) },
            toast = { m -> android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_LONG).show() },
        )
    }

    /** Queue a notice for the field whose input view starts next ([DeferredBarNotice]). Main thread. */
    fun showNoticeAfterInputStart(message: String) = _deferredNotice.show(message)

    fun showSuggestionBarMessageIfShown(message: String, durationMs: Long): Boolean {
        if (!isInputViewShown) return false
        val bar = _suggestionBar ?: return false
        bar.showTemporaryMessage(message, durationMs)
        return true
    }

    // v1.32.341: loadContractionMappings() method removed - functionality moved to ContractionManager class
}
