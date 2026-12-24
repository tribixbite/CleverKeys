package tribixbite.cleverkeys

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Insets
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.drawable.Drawable
import android.inputmethodservice.InputMethodService
import android.os.Build.VERSION
import android.util.AttributeSet
import android.util.DisplayMetrics
import android.util.Log
import android.util.LruCache
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import androidx.annotation.RequiresApi
import androidx.core.view.ViewCompat
import tribixbite.cleverkeys.a11y.KeyLabels
import tribixbite.cleverkeys.a11y.KeyboardAccessibilityHelper
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.a11y.ShortSwipeAccessibilityActions
import tribixbite.cleverkeys.customization.CommandRouting
import tribixbite.cleverkeys.customization.ActionType
import tribixbite.cleverkeys.customization.AvailableCommand
import tribixbite.cleverkeys.customization.CommandRegistry
import tribixbite.cleverkeys.customization.CustomShortSwipeExecutor
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.customization.SwipeDirection
import tribixbite.cleverkeys.popover.SubkeyAssignActivity
import tribixbite.cleverkeys.popover.SubkeyAssignRequest
import tribixbite.cleverkeys.popover.SubkeyPopoverMetrics
import tribixbite.cleverkeys.popover.SubkeyPopoverRenderer
import tribixbite.cleverkeys.popover.SubkeyPopoverState
import tribixbite.cleverkeys.prefs.ConfigSnapshot
import tribixbite.cleverkeys.theme.LookUserYield
import tribixbite.cleverkeys.theme.ThemeProvider
import java.util.ArrayList

/**
 * Custom View that renders and manages the keyboard interface.
 *
 * This view is responsible for:
 * - **Rendering**: Draws keyboard keys, labels, modifiers, and visual feedback
 * - **Touch Handling**: Processes multi-touch input via [Pointers] system
 * - **Swipe Gestures**: Recognizes swipe typing gestures through [EnhancedSwipeGestureRecognizer]
 * - **Visual Feedback**: Shows swipe trails, key press animations, and modifier states
 * - **Layout Management**: Positions keys based on screen size and [KeyboardData] layout
 * - **Theme Support**: Applies colors and styles from [Theme] configuration
 * - **Modifier States**: Displays and manages Shift, Fn, Ctrl, Alt, and Meta key states
 *
 * ## Touch Processing Flow
 * 1. [onTouch] receives raw MotionEvent
 * 2. [Pointers] tracks individual finger positions and gestures
 * 3. [EnhancedSwipeGestureRecognizer] detects swipe typing patterns
 * 4. [IPointerEventHandler] callbacks notify parent ([CleverKeysService]) of key events
 *
 * ## Swipe Typing
 * When swipe typing is enabled, the view:
 * - Captures touch trajectory as [List]<[PointF]> coordinates
 * - Visualizes swipe trail in real-time during gesture
 * - Sends completed gesture to the swipe pipeline for decoding
 * - Clears trail and resets state after prediction
 *
 * ## Performance Optimizations
 * - Draws the swipe trail as line segments from a reused array into one fixed-size layer (no
 *   allocation, no per-frame GPU mask: [TrailGlow])
 * - Caches [Theme.Computed] instances in [LruCache] for fast theme lookups
 * - Batches canvas draw calls for efficient rendering
 * - Handles system insets (notches, nav bars) for proper key positioning
 *
 * @param context Android context for accessing resources and system services
 * @param attrs XML attributes for view inflation (nullable for programmatic creation)
 * @since v1.0 (migrated to Kotlin in v1.32.874)
 */
class Keyboard2View @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs), View.OnTouchListener, Pointers.IPointerEventHandler {

    private var _keyboard: KeyboardData? = null

    /** The key holding the shift key is used to set shift state from autocapitalisation. */
    private var _shift_kv: KeyValue? = null
    private var _shift_key: KeyboardData.Key? = null

    /** Used to add fake pointers. */
    private var _compose_kv: KeyValue? = null
    private var _compose_key: KeyboardData.Key? = null

    private lateinit var _pointers: Pointers

    /**
     * TalkBack virtual-view tree. Constructed and installed in [init]. Cheap
     * no-op when no accessibility service is enabled (its event sends are
     * manager-gated by the platform).
     */
    private lateinit var _a11yHelper: KeyboardAccessibilityHelper

    /** Cached at construction; touch-exploration state is polled per hover event. */
    private val _a11yManager: AccessibilityManager? =
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager

    /**
     * Sentinel pointer id for accessibility-driven key activation. Must not
     * collide with real touch ids (always >= 0) or the `-1` fake-latch pointer id
     * that [Pointers] assigns to latched keys (Pointers.kt:607). `-2` is unused by
     * any other Pointers code path, so getPtr(-2) only ever matches our own tap.
     */
    private val a11yPointerId = A11Y_POINTER_ID

    private var _mods: Pointers.Modifiers = Pointers.Modifiers.EMPTY

    private lateinit var _config: Config

    private var _swipeRecognizer: EnhancedSwipeGestureRecognizer? = null
    private var _swipeTrailPaint: Paint? = null
    /** Sparkle particles: one cached blurred dot, drawn scaled with a mask-free paint. */
    private val _sparkleSprite = SparkleSprite()
    private val _sparklePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val _sparkleDst = android.graphics.RectF()
    private val _sparkleParticle = SparkleParticles.Particle()
    /** Halo radius (px) of the glow and sparkle trails, 0 for the other effects. */
    private var _trailGlowRadius = 0f
    /** Every trail stroke (halo rings and core): the trail paint's colour, SRC into the trail layer. */
    private val _trailGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC)
    }
    /** Trail segment endpoints (x0, y0, x1, y1 per segment), grown as swipes get longer. */
    private var _trailSegments = FloatArray(256)

    private var _keyboard2: CleverKeysService? = null

    // Custom short swipe executor for user-defined gesture mappings
    private val _customSwipeExecutor = CustomShortSwipeExecutor(context)

    // Custom short swipe mappings manager for visual display
    private val _shortSwipeManager: ShortSwipeCustomizationManager by lazy {
        ShortSwipeCustomizationManager.getInstance(context)
    }

    /**
     * Redraws the custom short-swipe labels after the mappings change while this view stays on
     * screen ("Reset all" in the customization screen left the deleted labels drawn, Saga
     * 2026-10-21). The manager calls it on its saving thread; [post] hops to the UI thread.
     */
    private val _shortSwipeMappingsChanged: () -> Unit = { post { invalidate() } }
    private var _shortSwipeListenerRegistered = false

    /**
     * Per-key cache of the main key's lowercased identifier, keyed by identity of the laid-out
     * [KeyboardData.Key] instance. Rebuilt once in [setKeyboard]; read (never mutated) in
     * [drawCustomMappings] to avoid a `mainKey.getString().lowercase()` String allocation per key
     * per frame (R2, ui-layer audit). Absent/empty entries are stored so custom-mapping candidacy
     * can be decided without re-deriving the code. Identity keys are safe because [onDraw] walks
     * the very same `_keyboard.rows` Key instances captured here.
     */
    private val _keyCodeLowerCache = java.util.IdentityHashMap<KeyboardData.Key, String>()

    // Reused by onLayout for systemGestureExclusionRects (avoid layout-time allocation)
    private val _gestureExclusionRect = Rect()

    private var _keyWidth = 0f
    private var _mainLabelSize = 0f
    /** A look's multiplier on function-key text labels (LookLabelSizing; 1 otherwise). */
    private var _functionLabelScale = 1f
    private var _subLabelSize = 0f
    private var _marginRight = 0f
    private var _marginLeft = 0f
    private var _marginBottom = 0f
    private var _insets_left = 0
    private var _insets_right = 0
    private var _insets_bottom = 0

    private lateinit var _theme: Theme
    private var _tc: Theme.Computed? = null
    private lateinit var _themeCache: LruCache<String, Theme.Computed>

    // ---------------------------------------------------------------------------------
    // Theme-editor preview mode (roadmap §4.1). The DIY theme creator renders THIS view —
    // not a look-alike — so every colour is judged with the real draw loop. Preview mode
    // makes the instance inert: no touch/a11y activation, no IME handler callbacks (the
    // settings activity shares the IME's process, so Config.handler may be the live
    // keyboard's), no window-inset margins and no global adjacency push.
    // ---------------------------------------------------------------------------------

    /** True once [enterThemePreviewMode] ran; never reverts for this instance. */
    private var _previewMode = false

    // ---- Backdrop motion (BackdropDrawable.motionEnabled) ----
    // A background drawable's invalidate re-runs onDraw, so while the backdrop moves the keys are
    // recorded once into a RenderNode and replayed on frames where only the backdrop changed.
    /** The cached key drawing (a [RenderNode], API 29+); null while the backdrop is still. */
    private var _keysNode: Any? = null
    /** Something other than the backdrop asked for a redraw since the keys were recorded. */
    private var _keysDirty = true
    /** True while the background drawable invalidates this view (a backdrop frame). */
    private var _backdropInvalidating = false
    /**
     * The frame-rate vote now set on this view: low on frames where only the backdrop moved, so
     * an LTPO panel need not refresh at its full rate for an 8 fps painting; the default as soon
     * as anything else redraws (typing, a swipe trail). Measured on the Pixel 8 Pro 2026-11-10:
     * the moving aurora cost 136 mW, 58 of them in the display rails.
     */
    private var _lowFrameRateVote = false
    /** What the cached keys were drawn from: a change to any of them re-records. */
    private var _keysSnap: Any? = null
    private var _keysTheme: Any? = null
    private var _keysKeyboard: Any? = null

    /** Static sample trail drawn in preview mode (view coordinates), or null. */
    private var _previewTrail: List<PointF>? = null

    /** Trail colour override from the edited scheme (preview mode only), or null. */
    private var _previewTrailColor: Int? = null

    enum class Vertical {
        TOP, CENTER, BOTTOM
    }

    // reset() runs during construction, so cancellation state must exist before init.
    private var continuousSegmenter: tribixbite.cleverkeys.gesture.ContinuousSwipe<KeyboardData.Key>? = null
    private var continuousQueue: tribixbite.cleverkeys.gesture.ContinuousSwipeQueue<tribixbite.cleverkeys.gesture.ContinuousSwipe.Segment<KeyboardData.Key>>? = null
    private var continuousExpected: EditorReadback? = null
    private var continuousEpoch = 0L
    private var continuousWasCancelled = false

    /**
     * `MotionEvent.getEventTime` of the touch event being dispatched ([onTouch]), -1 before
     * the first. [onSwipeMove] hands it to the recognizer, whose key registration measures the
     * time a finger spent on a key with the samples' own times rather than the time each event
     * happened to be handled (audit 2026-12-10, fix C).
     */
    private var touchEventTimeMs: Long = -1L

    /**
     * The sample being dispatched on the recognizer's wall clock: its own event time plus
     * [wallMinusUptimeMs], for the current sample and HISTORICAL ones (F13) alike; -1 before the
     * first touch. Read by [onSwipeMove] like [touchEventTimeMs], and by Pointers for the swipe's
     * start and lift ([touchPathTimeMs]). One mapping for every sample keeps the path in order
     * (change audit 2026-12-18, finding 6: historical samples stamped "handling time minus their
     * age" fell before the previous event's "handling time" after a late event and were dropped).
     */
    private var touchPathTimeMs: Long = -1L

    /**
     * Wall clock minus uptime, fixed at each first touch-down: maps a `MotionEvent` time (uptime
     * ms) onto the recognizer's wall clock. Fixed per gesture so two reads of the two clocks
     * cannot reorder a gesture's samples by a millisecond.
     */
    private var wallMinusUptimeMs: Long? = null

    private fun pathTimeOf(eventTimeMs: Long): Long {
        val offset = wallMinusUptimeMs
            ?: (System.currentTimeMillis() - android.os.SystemClock.uptimeMillis()).also { wallMinusUptimeMs = it }
        return eventTimeMs + offset
    }
    private val continuousGate = tribixbite.cleverkeys.gesture.ContinuousSelectionGate()
    private var continuousSpaceBounds: KeyboardGeometry.KeyBounds? = null
    private var continuousInsideSpace = false
    private val continuousTimer = android.os.Handler(android.os.Looper.getMainLooper())
    private var continuousDwell: Runnable? = null
    private var continuousAbort: (() -> Unit)? = null
    private var continuousSpaceCache: Triple<KeyboardData, KeyboardGeometry.Params, KeyboardGeometry.KeyBounds?>? = null

    init {
        // The ONE acquisition of the live Config in this file (ARC-072). A View inflated
        // from XML has no constructor to inject one into, so the static accessor is the
        // seam; everything downstream reads either the captured snapshot or the two
        // members the read-model deliberately excludes (`handler`, a dispatch callback).
        _config = Config.globalConfig()
        val snap = _config.snapshot
        // Load theme: use ThemeProvider for runtime themes (decorative/custom),
        // otherwise use XML-based Theme constructor
        _theme = if (snap.isRuntimeTheme) {
            ThemeProvider.getInstance(context).getTheme(snap.themeName)
        } else {
            Theme(getContext(), attrs)
        }
        // Fix #92: For runtime themes (custom/decorative), the XML attribute
        // ?attr/colorKeyboard resolves to the hardcoded base style (CleverKeysDark).
        // Override with the actual keyboard background from the Theme's color scheme.
        if (snap.isRuntimeTheme) applyThemeBackground(_theme)

        _pointers = Pointers(this, _config, getContext())
        _swipeRecognizer = _pointers._swipeRecognizer // Share the recognizer
        _themeCache = LruCache(5)

        // Install the TalkBack virtual-view tree. Must use
        // ViewCompat.setAccessibilityDelegate (NOT an override of
        // getAccessibilityNodeProvider) — the delegate bridges the helper's
        // provider to the platform. Node data is supplied via lambdas so the
        // geometry/labeller stay decoupled from this view's private state.
        _a11yHelper = KeyboardAccessibilityHelper(
            host = this,
            rectsProvider = ::computeAccessibilityKeyRects,
            // Live modifier transform so a latched Shift announces "A", not "a".
            describe = { kr ->
                val effective = KeyModifier.modify(kr.kv, _mods) ?: kr.kv
                KeyLabels.describe(effective) { id -> context.getString(id) }
            },
            // Route through Pointers (NOT the handler) so modifier latching works.
            onActivate = ::activateKeyForAccessibility,
            checkedState = ::accessibilityCheckedState,
            // Short swipes as TalkBack Actions (explore-by-touch consumes swipes).
            shortSwipeActions = ::accessibilityShortSwipeActions,
            onShortSwipe = ::performAccessibilityShortSwipe,
        )
        ViewCompat.setAccessibilityDelegate(this, _a11yHelper)

        refresh_navigation_bar(context)
        setOnTouchListener(this)
        val layout_id = attrs?.getAttributeResourceValue(null, "layout", 0) ?: 0
        if (layout_id != 0) {
            val kw = KeyboardData.load(resources, layout_id)
            if (kw != null)
                setKeyboard(kw)
        } else {
            reset()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncBackdropMotion()
        (background as? tribixbite.cleverkeys.theme.BackdropDrawable)?.wake()
        if (!_shortSwipeListenerRegistered) {
            _shortSwipeManager.addChangeListener(_shortSwipeMappingsChanged)
            _shortSwipeListenerRegistered = true
        }
        // Request insets callback
        requestApplyInsets()

        // FIX: If insets are 0, get nav bar height from system resources as fallback
        // This ensures keyboard is positioned correctly even before WindowInsets callback.
        // Preview mode (§4.1): the theme editor's preview is hosted in a settings window, so
        // the nav bar must not add a bottom margin once it attaches (enterThemePreviewMode
        // zeroed the insets; this fallback used to re-add them on attach).
        if (!_previewMode && _insets_bottom == 0) {
            val navBarHeight = getNavigationBarHeight()
            if (navBarHeight > 0) {
                _insets_bottom = navBarHeight
                post { requestLayout() }
            }
        }
    }

    /**
     * #167 residual (the staleness half): a navigation-mode switch (3-button bar →
     * gesture pill) or rotation changes the system-bar insets while this view stays
     * attached — the IME window survives hide/show. The cached `_insets_bottom` had only
     * `== 0`-guarded recoveries (onAttachedToWindow, onMeasure), so a stale NONZERO value
     * was never corrected: the last key row stayed melded into, or floating above, the
     * nav bar until full window recreation (the reporter's back-gesture "fix").
     *
     * View.onConfigurationChanged is the platform hook that fires on exactly those
     * transitions (a nav-mode switch is an RRO overlay change → configuration change
     * dispatched down the attached view tree). Re-derive synchronously from the live root
     * window so the very next measure uses fresh values, and request a fresh dispatch —
     * onApplyWindowInsets remains the authoritative corrector if rootWindowInsets lags.
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        WindowLayoutUtils.refreshSystemBarInsets(this)?.let { applySystemBarInsets(it) }
    }

    /**
     * Applies freshly derived system-bar insets to the cached fields; requests a
     * re-layout only when a value actually changed (Window.requestLayout on every
     * dispatch would thrash — the framework re-dispatches identical insets often).
     * CRITICAL: without the requestLayout on change, the keyboard may appear below
     * the nav bar on first load.
     */
    private fun applySystemBarInsets(insets: SystemBarInsets) {
        // Preview mode: the host is an ordinary settings view, not the IME window — the
        // activity's nav bar must not add a bottom margin to the scaled preview.
        if (_previewMode) return
        if (insets.left == _insets_left &&
            insets.right == _insets_right &&
            insets.bottom == _insets_bottom
        ) return
        _insets_left = insets.left
        _insets_right = insets.right
        _insets_bottom = insets.bottom
        requestLayout()
        noteInsetsChanged()
    }

    /**
     * The insets this view pads its keys by changed, so its height did. Tells the service, whose
     * window-height check then covers the layouts that follow
     * ([CleverKeysService.onKeyboardInsetsChanged]). The [requestLayout] beside it is not enough
     * when the insets arrive inside a layout pass of the window: a request made while the parents
     * are still marked for layout stops at them, the pass measures this view again against the
     * frame the window already has, and the window stays shorter than the keyboard, its bottom
     * row at the screen edge (Note10+ first show, Samsung gesture navigation without the hint,
     * 2026-12-01). Never from a theme preview, whose host is not the IME window.
     */
    private fun noteInsetsChanged() {
        if (!_previewMode) _keyboard2?.onKeyboardInsetsChanged()
    }

    /**
     * Get navigation bar height from system resources.
     * Fallback for when WindowInsets aren't available yet.
     */
    // Intentional resource reflection: this is the pre-WindowInsets fallback for
    // positioning the IME above the nav bar. The framework exposes no public API for
    // the nav-bar height, so reading the internal "config_showNavigationBar" bool and
    // "navigation_bar_height" dimen via getIdentifier is the established technique.
    // The primary path is onApplyWindowInsets(); this only runs when insets are 0.
    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun getNavigationBarHeight(): Int {
        // Check if device has navigation bar
        val hasNavBar = resources.getIdentifier("config_showNavigationBar", "bool", "android")
            .let { id -> id > 0 && resources.getBoolean(id) }

        // Also check for gesture navigation (no visible nav bar)
        val isGestureNav = if (android.os.Build.VERSION.SDK_INT >= 29) {
            val navMode = android.provider.Settings.Secure.getInt(
                context.contentResolver,
                "navigation_mode",
                0 // 0 = 3-button, 2 = gesture
            )
            navMode == 2
        } else false

        // If gesture nav, nav bar height is smaller (pill only)
        // If no nav bar at all, return 0
        if (!hasNavBar && !isGestureNav) {
            // Try to get height anyway - some devices report false but have nav bar
        }

        val resourceId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (resourceId > 0) {
            resources.getDimensionPixelSize(resourceId)
        } else {
            0
        }
    }

    private fun initSwipeTrailPaint() {
        // One capture for the whole paint build: colour, width, effect and glow radius must
        // describe the same configuration or the trail can end up (say) a "solid" alpha with
        // a glow mask filter.
        val snap = _config.snapshot
        val density = resources.displayMetrics.density

        _trailGlowRadius = 0f
        _swipeTrailPaint = Paint().apply {
            // A keyboard look's trail colour wins while it is the effective theme (0 otherwise);
            // the CleverKeys default look gives way to a trail colour the user changed.
            val lookTrail = _theme.swipeTrailColor.takeIf { it != 0 }?.let {
                if (_theme.lookYieldsToUser) {
                    LookUserYield.trailColor(it, snap.swipe_trail_color, Defaults.SWIPE_TRAIL_COLOR)
                } else it
            }
            color = _previewTrailColor ?: lookTrail ?: snap.swipe_trail_color
            strokeWidth = snap.swipe_trail_width * density
            style = Paint.Style.STROKE
            isAntiAlias = true
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND

            // Apply effect based on setting
            when (effectiveTrailEffect(snap)) {
                "glow" -> {
                    // Crisp core; the soft halo is drawn as stacked strokes (TrailGlow), not a
                    // BlurMaskFilter, whose per-frame GPU mask filled HWUI's cache.
                    maskFilter = null
                    _trailGlowRadius = (snap.swipe_trail_glow_radius * density * 0.5f).coerceAtLeast(1f)
                    alpha = 240 // More opaque for better visibility
                }
                "sparkle" -> {
                    // Sparkle effect uses the glow base + particles
                    maskFilter = null
                    _trailGlowRadius = (snap.swipe_trail_glow_radius * density * 0.5f).coerceAtLeast(1f)
                    alpha = 220
                }
                "solid" -> {
                    maskFilter = null
                    alpha = 255 // Fully opaque
                }
                "fade" -> {
                    maskFilter = null
                    alpha = 140 // More transparent
                }
                "rainbow" -> {
                    // Rainbow uses shader - will cycle colors during draw
                    maskFilter = null
                    alpha = 200
                }
                "none" -> {
                    alpha = 0 // Invisible
                }
                else -> {
                    maskFilter = null
                    alpha = 180
                }
            }
        }
    }

    private fun getParentWindow(context: Context): Window? {
        return when (context) {
            is InputMethodService -> context.window?.window
            is ContextWrapper -> getParentWindow(context.baseContext)
            else -> null
        }
    }

    @Suppress("DEPRECATION")
    fun refresh_navigation_bar(context: Context) {
        // minSdk 24: no lower SDK guard needed here.
        val w = getParentWindow(context) ?: return

        // KEY FIX: Allow IME window to draw behind system bars
        // This is required for truly transparent nav bar in InputMethodService
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, false)

        // FIX #1116: On Android 8-9 (API 26-28), transparent nav bar with light theme
        // causes white-on-white icons. Use theme's nav bar color instead.
        // The whole decision table is pure — see [NavBarAppearance.decide].
        val appearance = NavBarAppearance.decide(VERSION.SDK_INT, _theme.isLightNavBar)

        w.navigationBarColor =
            if (appearance.useThemeNavBarColor) _theme.colorNavBar else android.graphics.Color.TRANSPARENT

        // Legacy (API 26-28) light-navigation-bar flag: set for dark icons on a light bar,
        // cleared for light icons on a dark/transparent bar, untouched where the flag does
        // not exist (< 26) or the insets controller owns it (>= 29).
        appearance.legacyLightNavBarFlag?.let { wantLight ->
            val decorView = w.decorView
            val flags = decorView.systemUiVisibility
            decorView.systemUiVisibility = if (wantLight) {
                flags or android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            } else {
                flags and android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            }
        }

        // Disable navigation bar contrast enforcement on API 29+. The decision field
        // already encodes sdkInt >= 29; the explicit check restates it in the form
        // lint's NewApi detector can see (it cannot trace through NavBarAppearance).
        if (VERSION.SDK_INT >= 29 && appearance.disableContrastEnforcement) {
            w.isNavigationBarContrastEnforced = false
        }

        // Use modern WindowInsetsController for API 30+ (API 26-28 handled above with legacy flags)
        if (appearance.useInsetsController) {
            val controller = androidx.core.view.ViewCompat.getWindowInsetsController(w.decorView)
            controller?.isAppearanceLightNavigationBars = _theme.isLightNavBar
        }
    }

    /** Get the current keyboard layout data (#9: used for swipe support check). */
    fun getKeyboard(): KeyboardData? = _keyboard

    /**
     * The field's standard editor action (null: none, or the editor's own label), set by the
     * service at every field start before [setKeyboard]. A keyboard look draws its icon on the
     * action key and decides its fill from it (`theme/LookActionKeys.kt`).
     */
    private var _editorAction: tribixbite.cleverkeys.theme.ActionKind? = null

    fun setEditorAction(kind: tribixbite.cleverkeys.theme.ActionKind?) {
        if (_editorAction != kind) {
            _editorAction = kind
            invalidate()
        }
    }

    fun setKeyboard(kw: KeyboardData) {
        cancelContinuousSwipe()
        _keyboard = kw
        rebuildKeyCodeLowerCache(kw)
        val shiftKv = KeyValue.getKeyByName("shift")
        _shift_kv = shiftKv
        _shift_key = kw.findKeyWithValue(shiftKv)
        val composeKv = KeyValue.getKeyByName("compose")
        _compose_kv = composeKv
        _compose_key = kw.findKeyWithValue(composeKv)
        // ARC-088: null is a real layout transition, not "leave the previous modmap active".
        // It also invalidates KeyModifier's per-(key, modifiers) render memo.
        // Preview mode (§4.1): the modmap is process-global and the IME may share this
        // process — a theme-editor preview must not swap the live keyboard's modmap.
        if (!_previewMode) KeyModifier.set_modmap(kw.modmap)
        // Autocorrect adjacency for the letters the built-in QWERTY table cannot position
        // (Hebrew, Cyrillic, Greek …): without it every substitution on those boards cost the
        // maximum and neighbour-key typos were not corrected (Saga, Hebrew, 2026-10-08).
        // Process-global like the modmap, so never from a preview. Here and not in onLayout:
        // the grid depends only on the layout, and onLayout skips unchanged-size passes —
        // a layout switch at the same size would never reach it.
        if (!_previewMode) {
            tribixbite.cleverkeys.autocorrect.KeyAdjacency.setLayoutLetters(
                tribixbite.cleverkeys.autocorrect.LayoutLetterGrid.of(kw)
            )
        }

        // Refresh swipe trail paint with latest config settings
        initSwipeTrailPaint()

        // CRITICAL FIX: Pre-calculate key width based on screen width
        // This ensures getKeyAtPosition works immediately for swipes before onMeasure() runs
        // Always recalculate because layout or screen dims might have changed (view reuse)
        run {
            // One capture for this geometry pass: the margins and the cache generation must
            // describe the same configuration, or a layout computed from new margins gets
            // filed (and later served) under the previous generation's key.
            val snap = _config.snapshot
            val dm = resources.displayMetrics
            val screenWidth = keyGeometryWidth(width, dm.widthPixels)
            val marginLeft = maxOf(snap.margin_left, _insets_left.toFloat())
            val marginRight = maxOf(snap.margin_right, _insets_right.toFloat())
            _keyWidth = (screenWidth - marginLeft - marginRight) / kw.keysWidth

            // Ensure theme cache is initialized for key detection
            // Include config.version to invalidate cache when any config changes (e.g., keyboard height)
            val cacheKey = "${kw.name ?: ""}_${_keyWidth}_${snap.version}"
            _tc = _themeCache.get(cacheKey) ?: run {
                val computed = Theme.Computed(_theme, _config, _keyWidth, kw)
                _themeCache.put(cacheKey, computed)
                computed
            }
        }

        // Initialize swipe recognizer if not already created
        if (_swipeRecognizer == null) {
            _swipeRecognizer = EnhancedSwipeGestureRecognizer()
        }

        updateRecognizerGeometry(kw)

        reset()
        // Every preference change reaches here (PreferenceUIUpdateHandler), so "Animated scenes"
        // applies at once, also while the keyboard is hidden — not at the next key redraw, which
        // a re-shown keyboard with an unchanged display list never makes.
        syncBackdropMotion()
        // Layout changed → rebuild the TalkBack virtual-view tree.
        invalidateAccessibilityRoot()
    }

    /**
     * ENABLE PROBABILISTIC DETECTION: pass [kw] with its current key geometry to the recognizer,
     * so it can find "nearest keys" instead of failing on gaps/misalignment (crucial for the
     * startup race condition). Called with an estimate when the layout is set and again once
     * [onMeasure] has the real width, margins and row height: until the audit of 2026-12-24
     * (M-15) a rotation or a first show kept the estimate for the layout's whole life.
     */
    private fun updateRecognizerGeometry(kw: KeyboardData) {
        // Width and height are the key area alone; the margins offset the key positions.
        _swipeRecognizer?.setKeyboard(
            kw,
            _keyWidth * kw.keysWidth,
            _tc?.row_height?.times(kw.keysHeight) ?: 0f,
            marginLeft = _marginLeft,
            marginTop = _config.snapshot.marginTop,
        )
    }

    /**
     * The backdrop moves as the user's "Animated scenes" says, at their speed, intensity, twinkle
     * and sharpness; theme previews in Settings stay still.
     */
    private fun syncBackdropMotion() {
        val backdrop = background as? tribixbite.cleverkeys.theme.BackdropDrawable ?: return
        val snap = _config.snapshot
        backdrop.setTuning(snap.look_motion_tuning)
        backdrop.setMotionEnabled(snap.look_backdrop_motion && !_previewMode)
    }

    /**
     * The keyboard showing again (window visible) or re-attached: the backdrop moves for a while.
     * Its own visibility callback does not fire when the drawable never saw itself hidden, e.g.
     * after a detach that only stopped its frames.
     */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        val backdrop = background as? tribixbite.cleverkeys.theme.BackdropDrawable
        if (visibility == VISIBLE) {
            syncBackdropMotion()
            backdrop?.wake()
        } else {
            // Hidden (app switch, keyboard closed): stop at once rather than trusting the
            // drawable's own visibility callback, and free the keys' GPU layer until shown.
            backdrop?.stopMotion()
            releaseKeysNode()
        }
    }

    /** Drops the cached keys and their compositing layer's GPU memory; recorded again when needed. */
    private fun releaseKeysNode() {
        val node = _keysNode ?: return
        _keysNode = null
        if (VERSION.SDK_INT >= 29) (node as RenderNode).discardDisplayList()
    }

    fun reset() {
        cancelContinuousSwipe()
        _mods = Pointers.Modifiers.EMPTY
        _pointers.clear()
        requestLayout()
        invalidate()
    }

    /**
     * Clear swipe typing state after suggestion selection
     */
    fun clearSwipeState() {
        // Clear any ongoing swipe gestures
        _pointers.clear()
        invalidate()
    }

    /**
     * Roadmap §4.1: turn this instance into an inert theme-editor preview. Touch and
     * accessibility activation are disabled, IME handler callbacks are suppressed, and
     * window insets / adjacency side effects are skipped (see the field block above).
     * Idempotent; there is no way back — a preview instance is never used for typing.
     */
    fun enterThemePreviewMode() {
        if (_previewMode) return
        _previewMode = true
        // Previews stay still (the backdrop may have started moving during construction).
        syncBackdropMotion()
        setOnTouchListener(null)
        isClickable = false
        isFocusable = false
        // The host summarises the preview; per-key virtual views would invite activation.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // Drop any insets that were applied before the switch.
        _insets_left = 0
        _insets_right = 0
        _insets_bottom = 0
        initSwipeTrailPaint()
        requestLayout()
        invalidate()
    }

    /**
     * Roadmap §4.1: render with [theme] (built from the editor's scheme by
     * [tribixbite.cleverkeys.theme.ThemeEditorPreview.themeFor]) and draw the preview trail
     * in [trailColor]. Everything else — opacity, borders, label sizes, trail width/effect
     * — still comes from the user's real configuration, exactly as on the keyboard.
     */
    fun applyPreviewTheme(theme: Theme, trailColor: Int) {
        check(_previewMode) { "applyPreviewTheme requires enterThemePreviewMode()" }
        _theme = theme
        _previewTrailColor = trailColor
        // Cached frames hold the previous theme's paints.
        _themeCache.evictAll()
        applyThemeBackground(theme)
        val kw = _keyboard
        _tc = if (kw != null && _keyWidth > 0f) Theme.Computed(_theme, _config, _keyWidth, kw) else null
        initSwipeTrailPaint()
        requestLayout()
        invalidate()
    }

    /** Roadmap §4.1: static sample trail (view coordinates) for preview mode; null clears. */
    fun setPreviewTrail(points: List<PointF>?) {
        check(_previewMode) { "setPreviewTrail requires enterThemePreviewMode()" }
        _previewTrail = points?.takeIf { it.size >= 2 }
        invalidate()
    }

    /** Effect used for the trail; preview mode keeps a disabled/"none" trail visible. */
    private fun effectiveTrailEffect(snap: ConfigSnapshot): String =
        if (_previewMode) {
            tribixbite.cleverkeys.theme.ThemePreviewScene.previewTrailEffect(
                snap.swipe_trail_enabled, snap.swipe_trail_effect
            )
        } else {
            snap.swipe_trail_effect
        }

    fun set_fake_ptr_latched(key: KeyboardData.Key?, kv: KeyValue?, latched: Boolean, lock: Boolean) {
        if (_keyboard == null || key == null || kv == null)
            return
        _pointers.set_fake_pointer_state(key, kv, latched, lock)
    }

    /**
     * Locks the modifier [kv] (Ctrl lock) on the key the shown layout has it on, as a double tap
     * does; a tap on that key releases it. Nothing when the layout has no such key: a lock the user
     * cannot see could not be released.
     */
    fun lockModifier(kv: KeyValue) {
        val key = _keyboard?.findKeyWithValue(kv) ?: return
        _pointers.lockModifier(key, kv)
        _mods = _pointers.getModifiers()
        invalidate()
    }

    /** Called by auto-capitalisation. */
    fun set_shift_state(latched: Boolean, lock: Boolean) {
        val shiftKv = _shift_kv
        set_fake_ptr_latched(_shift_key, shiftKv, latched, lock)
        // CRITICAL: Update _mods so swipe typing can detect shift state
        _mods = _pointers.getModifiers()
        invalidate() // Redraw keyboard to show shift state
    }

    /**
     * The modifiers latched or locked now, to carry across a reset that is not the user's: a
     * rotation or another configuration change ([RotationModifierCarry]), a theme rebuild (to the
     * new view), a configuration refresh ([resetKeepingHeldModifiers]).
     */
    fun heldModifiers(): List<Pointers.HeldModifier> = _pointers.heldModifiers()

    /** [heldModifiers] without auto-capitalisation's Shift, for a rotation ([Pointers.userHeldModifiers]). */
    fun userHeldModifiers(): List<Pointers.HeldModifier> = _pointers.userHeldModifiers()

    /**
     * Puts [held] back after a [reset] dropped it (a rotation's restarts, a refresh, a rebuilt
     * view), on the keys of the layout shown now; a modifier this layout has no key for is
     * dropped. Redraws (and reports the modifiers to the IME) once, only if anything came back.
     */
    fun restoreHeldModifiers(held: List<Pointers.HeldModifier>) {
        val kw = _keyboard ?: return
        if (_pointers.restoreHeldModifiers(held) { kw.findKeyWithValue(it) } > 0) onPointerFlagsChanged(null)
    }

    /**
     * [reset] for a configuration refresh, keeping what is latched or locked (Shift, caps lock,
     * Ctrl …, auto-capitalisation's Shift as its own). A refresh runs for every preference written,
     * also while typing (a setting, a command such as True Black, a word added to the dictionary),
     * and is not the user leaving their modifiers (maintainer, 2026-11-23). A layout the user
     * switches to, a new field and a hidden keyboard still start with none ([reset]).
     */
    fun resetKeepingHeldModifiers() {
        val held = heldModifiers()
        reset()
        restoreHeldModifiers(held)
    }

    /** [setKeyboard] for a configuration refresh: [kw] shown again, keeping what is held as [resetKeepingHeldModifiers] does. */
    fun setKeyboardKeepingHeldModifiers(kw: KeyboardData) {
        val held = heldModifiers()
        setKeyboard(kw)
        restoreHeldModifiers(held)
    }

    /**
     * Clears latched modifier state (e.g., shift) after swipe word insertion.
     * Called from InputCoordinator when a swipe word is committed.
     */
    fun clearLatchedModifiers() {
        _pointers.clearLatched()
        _mods = _pointers.getModifiers()
        _config.handler?.mods_changed(_mods)
        invalidate()
    }

    /**
     * Check if shift is currently locked (caps lock mode, not just latched).
     * Used for ALL CAPS swipe typing: caps lock + swipe = ENTIRE WORD UPPERCASE.
     * @return true if shift is locked (caps lock), false if just latched or not active
     */
    override fun isShiftLocked(): Boolean {
        val shiftKv = _shift_kv ?: return false
        val flags = _pointers.getKeyFlags(shiftKv)
        return flags != -1 && (flags and Pointers.FLAG_P_LOCKED) != 0
    }

    /** Called from [KeyEventHandler]. */
    fun set_compose_pending(pending: Boolean) {
        val composeKv = _compose_kv
        set_fake_ptr_latched(_compose_key, composeKv, pending, false)
    }

    /** Called from [CleverKeysService.onUpdateSelection]. */
    fun set_selection_state(selection_state: Boolean) {
        val selectionModeKv = KeyValue.getKeyByName("selection_mode")
        set_fake_ptr_latched(
            KeyboardData.Key.EMPTY,
            selectionModeKv,
            selection_state,
            true
        )
    }

    override fun modifyKey(k: KeyValue?, mods: Pointers.Modifiers): KeyValue? {
        return KeyModifier.modify(k, mods)
    }

    override fun onPointerDown(k: KeyValue?, isSwipe: Boolean) {
        updateFlags()
        _config.handler?.key_down(k, isSwipe)
        invalidate()
        vibrate()
    }

    override fun onPointerUp(k: KeyValue?, mods: Pointers.Modifiers) {
        // [key_up] must be called before [updateFlags]. The latter might disable flags.
        _config.handler?.key_up(k, mods)
        updateFlags()
        invalidate()
    }

    override fun onPointerHold(k: KeyValue, mods: Pointers.Modifiers) {
        _config.handler?.key_up(k, mods, isKeyRepeat = true)
        updateFlags()
    }

    override fun onPointerFlagsChanged(hapticEvent: HapticEvent?) {
        updateFlags()
        invalidate()
        if (hapticEvent != null) {
            vibrate(hapticEvent)
        }
    }

    private fun updateFlags() {
        _mods = _pointers.getModifiers()
        // Preview mode: the latched/locked sample state must never reach the live IME.
        if (!_previewMode) _config.handler?.mods_changed(_mods)
        // Latched Shift changes every letter's spoken label ("a" -> "A") and the
        // Shift key's checked state — refresh the a11y tree. Cheap no-op when no
        // a11y service is enabled; kept out of onDraw/onTouch for that reason.
        invalidateAccessibilityRoot()
    }

    /**
     * Cancels pending segments; already accepted words remain in the editor. Every caller
     * that supersedes a phrase (next touch-down, typed key, explicit edit, layout or field
     * change, second finger) comes through here, so a segment that was still waiting or
     * decoding — typically the final word right after lift — is reported, not lost silently.
     */
    fun cancelContinuousSwipe() = stopContinuousSwipe(reportLoss = true)

    private fun stopContinuousSwipe(reportLoss: Boolean) {
        val segmenter = continuousSegmenter
        val lost = segmenter?.hasBoundary == true || continuousQueue?.hasOutstandingWork == true
        // Only a phrase (a deliberate boundary was crossed) discards the rest of its gesture.
        // Without a boundary the gesture is an ordinary swipe and still commits its word at lift.
        if (segmenter?.hasBoundary == true) continuousWasCancelled = true
        continuousEpoch++
        continuousDwell?.let { continuousTimer.removeCallbacks(it) }; continuousDwell = null
        segmenter?.cancel(); continuousSegmenter = null
        continuousQueue?.cancel(); continuousQueue = null
        continuousExpected = null; continuousInsideSpace = false
        continuousAbort = null
        continuousGate.reset()
        if (reportLoss && lost) _keyboard2?.showSuggestionBarMessage(context.getString(R.string.continuous_swipe_stopped))
    }
    override fun onSwipeCancel() = cancelContinuousSwipe()
    fun onContinuousSelectionChanged(start: Int, end: Int) {
        val expected = continuousExpected ?: return
        if (continuousGate.onSelection(start, end, expected.start) != tribixbite.cleverkeys.gesture.ContinuousSelectionGate.Decision.CANCEL) return
        // A foreign selection change. While phrase work is pending, stop it like any other
        // rejected commit (with feedback); a finished phrase just ends.
        val abort = continuousAbort
        if (abort != null && (continuousSegmenter?.hasBoundary == true || continuousQueue?.hasOutstandingWork == true)) abort()
        else stopContinuousSwipe(reportLoss = false)
    }

    /** Space-key bounds per (layout, geometry); recomputed only when either changes. */
    private fun continuousSpaceBoundsFor(layout: KeyboardData, params: KeyboardGeometry.Params): KeyboardGeometry.KeyBounds? {
        continuousSpaceCache?.let { (cachedLayout, cachedParams, bounds) ->
            if (cachedLayout === layout && cachedParams == params) return bounds
        }
        val bounds = KeyboardGeometry.computeKeyRects(layout, params)
            .firstOrNull { it.kv.getKind() == KeyValue.Kind.Char && it.kv.getChar() == ' ' }?.bounds
        continuousSpaceCache = Triple(layout, params, bounds)
        return bounds
    }

    override fun onSwipeStart(x: Float, y: Float, key: KeyboardData.Key, snapshot: ConfigSnapshot, recognizer: ImprovedSwipeGestureRecognizer) {
        cancelContinuousSwipe()
        continuousWasCancelled = false
        if (!snapshot.swipe_typing_enabled || !snapshot.continuous_swipe_enabled || _config.handler?.canUseEditorActions() != true) return
        // Word swipes only start on letters (Seeker 2026-10-07). Pointers enforces that for the
        // single-word routes; a phrase session dispatches segments itself at spacebar dwells,
        // so it must apply the same start-key rule or a swipe from Backspace/Space could still
        // commit words through this path.
        if (!tribixbite.cleverkeys.swipe.KeyLetter.startsWordSwipe(key)) return
        val service = _keyboard2 ?: return
        val ic = service.currentInputConnection ?: return
        val editor = service.currentInputEditorInfo ?: return
        if (SuggestionBar.isPasswordField(editor)) return
        val layout = _keyboard ?: return
        val params = geometryParams() ?: return
        val spaceBounds = continuousSpaceBoundsFor(layout, params) ?: return
        val epoch = continuousEpoch
        val language = snapshot.primary_language
        val mode = snapshot.swipe_engine_mode
        // Audit M7: the session's language identity is the snapshot's ACTIVE secondary (what the
        // decoders use), not a SharedPreferences read per ownership check.
        val secondary = snapshot.active_secondary_language
        continuousSpaceBounds = spaceBounds
        var first = true
        val shiftAtStart = recognizer.wasShiftActiveAtStart()
        val capsAtStart = recognizer.wasShiftLockedAtStart()
        fun ownsSession(): Boolean {
            val current = _config.snapshot
            return continuousEpoch == epoch && _keyboard === layout && current.version == snapshot.version &&
                current.primary_language == language && current.swipe_engine_mode == mode &&
                current.active_secondary_language == secondary &&
                current.continuous_swipe_enabled && current.swipe_typing_enabled && _config.handler?.canUseEditorActions() == true &&
                service.currentInputConnection === ic && service.currentInputEditorInfo === editor
        }
        fun valid(): Boolean = ownsSession() && continuousExpected?.matches(ic) == true
        fun abort() {
            if (ownsSession()) service.onContinuousCommitRejected()
            stopContinuousSwipe(reportLoss = false)
            service.showSuggestionBarMessage(context.getString(R.string.continuous_swipe_stopped))
        }
        continuousAbort = ::abort
        val queue = tribixbite.cleverkeys.gesture.ContinuousSwipeQueue<tribixbite.cleverkeys.gesture.ContinuousSwipe.Segment<KeyboardData.Key>>(
            valid = ::valid,
            aborted = ::abort,
            dispatch = { segment, current, done ->
                val shift = first && shiftAtStart; first = false
                val old = continuousExpected
                // Segment samples are already unsmoothed, so both engines keep receiving them;
                // the CTC copy additionally carries the final segment's lift sample.
                val ctcSamples = segment.ctcSamples
                val ctcTrace = RawSwipeTrace.withLift(
                    ctcSamples.map { android.graphics.PointF(it.x, it.y) }, ctcSamples.map { it.timestamp }, null)
                service.handleSwipeTyping(segment.keys, segment.samples.map { android.graphics.PointF(it.x, it.y) }, segment.samples.map { it.timestamp }, shift, capsAtStart,
                    InputCoordinator.SwipeCommitControl(current, complete = { word ->
                        if (continuousEpoch != epoch) { done(false); return@SwipeCommitControl }
                        // One readback serves every candidate spelling of the insertion.
                        var now = EditorReadback.capture(ic)
                        var accepted = word != null && old != null && now != null &&
                            listOf(word, "$word ", " $word", " $word ").any { inserted ->
                                EditorReadback.isReplacement(now!!, old, inserted, old.rangeStart + inserted.length)
                            }
                        // The deliberate boundary means one separator, even when automatic space is off.
                        if (accepted && segment.endedBySpace && now?.before?.endsWith(" ") != true) {
                            accepted = word != null && service.appendContinuousSeparator(ic, editor, word, ::ownsSession)
                            now = EditorReadback.capture(ic)
                        }
                        accepted = continuousGate.complete(accepted, old?.start, now?.start)
                        continuousExpected = if (accepted) now else null
                        done(accepted)
                    }, prepareCommit = { continuousGate.prepareCommit() },
                        commitGuard = old?.let { EditorCommitGuard(it, ::ownsSession) }),
                    ctcTrace = ctcTrace,
                )
            }
        )
        continuousQueue = queue
        continuousSegmenter = tribixbite.cleverkeys.gesture.ContinuousSwipe(
            emit = { segment ->
                // The editor baseline is read lazily at the first deliberate boundary, so a
                // gesture that never dwells on the spacebar costs no InputConnection round-trip.
                // An unreadable or selected editor keeps the gesture an ordinary swipe, exactly
                // as an eager touch-down read used to; later dispatches re-verify it (valid()).
                if (continuousExpected == null) continuousExpected = EditorReadback.capture(ic)?.takeIf { it.collapsed }
                if (continuousExpected == null) {
                    if (continuousEpoch == epoch) disableContinuousForGesture()
                } else {
                    recognizer.confirmContinuousSwipe(); queue.enqueue(segment)
                }
            }, overflow = ::abort,
            // Scales the spacebar-transit trim (SpacebarTransit): samples are view px, as is this.
            keyWidthPx = _keyWidth,
        )
        continuousSegmenter?.sample(x, y, sampleWallMs(), sampleUptimeMs(), key.takeIf { tribixbite.cleverkeys.swipe.KeyLetter.centreLetterOf(it.keys[0]) != null }, false)
    }

    /** Silent fallback: this gesture is an ordinary single swipe (no phrase, nothing lost). */
    private fun disableContinuousForGesture() {
        continuousEpoch++
        continuousDwell?.let { continuousTimer.removeCallbacks(it) }; continuousDwell = null
        continuousSegmenter?.cancel(); continuousSegmenter = null
        continuousQueue?.cancel(); continuousQueue = null
        continuousExpected = null; continuousInsideSpace = false; continuousAbort = null
        continuousGate.reset()
    }

    /**
     * The dispatched sample's own time on the path's wall clock ([touchPathTimeMs]). The down and
     * every later sample must read the same clock: with the down stamped at its HANDLING time, one
     * handled late lay after the first moves, which the segmenter then dropped as out of order
     * (audit 2026-12-24, H-17).
     */
    private fun sampleWallMs(): Long = touchPathTimeMs.takeIf { it >= 0L } ?: System.currentTimeMillis()

    /** The same sample's time on the uptime clock, which the spacebar dwell is measured on. */
    private fun sampleUptimeMs(): Long =
        if (touchPathTimeMs >= 0L) touchEventTimeMs else android.os.SystemClock.uptimeMillis()

    private fun sampleContinuousSwipe(x: Float, y: Float, key: KeyboardData.Key?) {
        val segmenter = continuousSegmenter ?: return
        val bounds = continuousSpaceBounds ?: return
        // Stay away from the physical key edges; touch slop and subkey geometry do not count.
        val insetX = (bounds.right - bounds.left) * 0.1f
        val insetY = (bounds.bottom - bounds.top) * 0.1f
        val inside = x >= bounds.left + insetX && x <= bounds.right - insetX && y >= bounds.top + insetY && y <= bounds.bottom - insetY
        val physicalSpace = x >= bounds.left && x <= bounds.right && y >= bounds.top && y <= bounds.bottom
        val wasInside = continuousInsideSpace
        continuousInsideSpace = inside
        // Every sample (current or historical, F13) carries its own wall and uptime.
        segmenter.sample(x, y, sampleWallMs(), sampleUptimeMs(), key?.takeIf { tribixbite.cleverkeys.swipe.KeyLetter.centreLetterOf(it.keys[0]) != null }, physicalSpace, inside)
        if (!inside) {
            continuousDwell?.let { continuousTimer.removeCallbacks(it) }; continuousDwell = null
        } else if (!wasInside) {
            val epoch = continuousEpoch
            continuousDwell = Runnable {
                if (continuousEpoch == epoch && continuousInsideSpace) continuousSegmenter?.dwell(android.os.SystemClock.uptimeMillis())
            }.also { continuousTimer.postDelayed(it, tribixbite.cleverkeys.gesture.ContinuousSwipe.DWELL_MS) }
        }
    }

    override fun onSwipeMove(x: Float, y: Float, recognizer: ImprovedSwipeGestureRecognizer) {
        val key = getKeyAtPosition(x, y)
        sampleContinuousSwipe(x, y, key)
        // The sample's own time: key registration measures time on a key with it (fix C). A
        // historical sample also carries its time on the path's clock (F13).
        recognizer.addPoint(
            x, y, key,
            eventTimeMs = touchEventTimeMs.takeIf { it >= 0L },
            pathTimeMs = touchPathTimeMs.takeIf { it >= 0L },
        )
        // Always invalidate to show visual trail, even before swipe typing confirmed
        invalidate()
    }

    override fun onSwipeEnd(recognizer: ImprovedSwipeGestureRecognizer) {
        if (continuousWasCancelled) { recognizer.endSwipe(); recognizer.reset(); invalidate(); return }
        continuousDwell?.let { continuousTimer.removeCallbacks(it) }; continuousDwell = null
        if (continuousSegmenter?.hasBoundary == true) {
            continuousSegmenter?.finish(recognizer.liftSample()); continuousSegmenter = null
            recognizer.endSwipe(); recognizer.reset(); invalidate()
            return
        }
        // With no deliberate boundary the original recognizer/path owns the entire swipe.
        cancelContinuousSwipe()
        if (recognizer.isSwipeTyping()) {
            val result = recognizer.endSwipe()
            if (_keyboard2 != null && result.keys != null && result.keys.isNotEmpty() &&
                result.path != null && result.timestamps != null) {
                // v1.2.8: Use shift state captured at swipe START, not END
                // This ensures autocap after period works correctly - shift was active when swipe began
                val wasShiftActive = recognizer.wasShiftActiveAtStart()
                val wasShiftLocked = recognizer.wasShiftLockedAtStart()

                // Pass full swipe data for ML collection
                // path/timestamps are SMOOTHED (geometric + ML capture); rawTrace is the CTC input.
                _keyboard2!!.handleSwipeTyping(result.keys, result.path, result.timestamps, wasShiftActive, wasShiftLocked,
                    ctcTrace = result.rawTrace)
            }
        } else {
            recognizer.endSwipe() // Clean up even if not swipe typing
        }
        recognizer.reset()
        invalidate() // Clear the trail
    }

    override fun isPointWithinKey(x: Float, y: Float, key: KeyboardData.Key): Boolean {
        return isPointWithinKeyWithTolerance(x, y, key, 0.0f)
    }

    override fun isPointWithinKeyWithTolerance(x: Float, y: Float, key: KeyboardData.Key, tolerance: Float): Boolean {
        if (_keyboard == null) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                android.util.Log.d("Keyboard2View", "isPointWithinKeyWithTolerance: key or keyboard is null")
            }
            return false
        }

        // Find the row containing this key
        var targetRow: KeyboardData.Row? = null
        for (row in _keyboard!!.rows) {
            for (k in row.keys) {
                if (k == key) {
                    targetRow = row
                    break
                }
            }
            if (targetRow != null) break
        }

        if (targetRow == null) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                android.util.Log.d("Keyboard2View", "isPointWithinKeyWithTolerance: targetRow not found")
            }
            return false
        }

        // Calculate key bounds
        var keyX = _marginLeft
        for (k in targetRow.keys) {
            if (k == key) {
                val xLeft = keyX + key.shift * _keyWidth
                val xRight = xLeft + key.width * _keyWidth

                // Calculate row bounds - MUST use _tc.row_height to scale like rendering does
                val tc = _tc
                if (tc == null) {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                        android.util.Log.d("Keyboard2View", "isPointWithinKeyWithTolerance: _tc is null")
                    }
                    return false
                }

                var rowTop = _config.snapshot.marginTop
                for (row in _keyboard!!.rows) {
                    if (row == targetRow) break
                    rowTop += (row.height + row.shift) * tc.row_height
                }
                val rowBottom = rowTop + targetRow.height * tc.row_height

                // FIXED: Use radial (circular) tolerance instead of rectangular
                val keyWidth = key.width * _keyWidth
                val keyHeight = targetRow.height * tc.row_height

                // Calculate key center
                val keyCenterX = (xLeft + xRight) / 2
                val keyCenterY = (rowTop + rowBottom) / 2

                // Calculate distance from touch point to key center
                val dx = x - keyCenterX
                val dy = y - keyCenterY
                val distanceFromCenter = kotlin.math.sqrt(dx * dx + dy * dy)

                // Calculate max allowed distance
                val maxHorizontal = keyWidth * (0.5f + tolerance)
                val maxVertical = keyHeight * (0.5f + tolerance)
                val maxDistance = kotlin.math.sqrt(maxHorizontal * maxHorizontal + maxVertical * maxVertical)

                return distanceFromCenter <= maxDistance
            }
            keyX += k.width * _keyWidth
        }

        if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
            android.util.Log.d("Keyboard2View", "isPointWithinKeyWithTolerance: key not found in targetRow")
        }
        return false
    }

    override fun getKeyHypotenuse(key: KeyboardData.Key): Float {
        val keyboard = _keyboard ?: return 0f
        val tc = _tc ?: return 0f  // Need theme computed for actual pixel scaling

        // Find the row containing this key to get normalized height
        var normalizedRowHeight = 0f
        for (row in keyboard.rows) {
            for (k in row.keys) {
                if (k == key) {
                    normalizedRowHeight = row.height
                    break
                }
            }
            if (normalizedRowHeight > 0) break
        }

        if (normalizedRowHeight == 0f) return 0f

        // Convert to actual pixels: normalized * row_height scaling factor
        val keyHeightPx = normalizedRowHeight * tc.row_height
        val keyWidthPx = key.width * _keyWidth

        // Calculate hypotenuse in pixels: sqrt(width² + height²)
        return kotlin.math.sqrt(keyWidthPx * keyWidthPx + keyHeightPx * keyHeightPx)
    }

    override fun getKeyWidth(key: KeyboardData.Key): Float {
        return key.width * _keyWidth
    }

    // ---- Subkey popover (docs/specs/subkey-popover.md) ----

    /** The open popover, drawn over the keys at the end of [onDraw]; null when closed. */
    private var _subkeyPopover: SubkeyPopoverState? = null
    private val _subkeyPopoverRenderer = SubkeyPopoverRenderer()

    override fun keyBounds(key: KeyboardData.Key): tribixbite.cleverkeys.a11y.KeyboardGeometry.KeyBounds? {
        val keyboard = _keyboard ?: return null
        val params = geometryParams() ?: return null
        return tribixbite.cleverkeys.a11y.KeyboardGeometry.keyBounds(keyboard, params, key)
    }

    override fun subkeyPopoverMetrics(key: KeyboardData.Key): SubkeyPopoverMetrics? {
        val keyboard = _keyboard ?: return null
        val tc = _tc ?: return null
        val row = keyboard.rows.firstOrNull { r -> r.keys.any { it === key } } ?: return null
        val cellW = key.width * _keyWidth
        val cellH = row.height * tc.row_height
        if (cellW <= 0f || cellH <= 0f || width == 0 || height == 0) return null
        // The grid stays above the navigation bar: the view reaches under it (`_insets_bottom`),
        // and a bottom-row key's lowest cells were drawn behind the system's buttons (Saga,
        // 2026-11-24: holding ABC on the phone pad put its 123+ cell under Back).
        return SubkeyPopoverMetrics(cellW, cellH, width.toFloat(), (height - _insets_bottom).toFloat())
    }

    override fun onSubkeyPopoverShow(state: SubkeyPopoverState) {
        _subkeyPopover = state
        invalidate()
    }

    override fun onSubkeyPopoverUpdate(state: SubkeyPopoverState) {
        invalidate()
    }

    override fun onSubkeyPopoverDismiss() {
        _subkeyPopover = null
        invalidate()
    }

    override fun onSubkeyAssignRequested(request: SubkeyAssignRequest) {
        SubkeyAssignActivity.launch(context, request)
    }

    /** TalkBack's touch exploration: the subkey popover stays closed (it has no a11y nodes). */
    override fun isTouchExplorationEnabled(): Boolean = _a11yManager?.isTouchExplorationEnabled == true

    // ---- Recorded gesture sessions (Swipe Debug screen, docs/specs/swipe-playground.md) ----

    /** Only a keyboard bound to the service, and only while it records (see the service's KDoc). */
    override fun gestureTraceActive(): Boolean = _keyboard2?.isGestureTraceRecording() == true

    override fun touchEventTimeMs(): Long = touchEventTimeMs

    override fun touchPathTimeMs(): Long = touchPathTimeMs

    /**
     * Add what only this view knows (density, keyboard height setting, orientation, layout) and
     * send the trace to the Swipe Debug screen. Re-checks the recording window at release: a
     * press that began in the playground field and ended after the field lost focus is dropped.
     */
    override fun onGestureTraced(trace: tribixbite.cleverkeys.ml.gesture.GestureTrace) {
        val service = _keyboard2 ?: return
        if (!service.isGestureTraceRecording()) return
        val res = context.resources
        val ctx = tribixbite.cleverkeys.ml.gesture.GestureTraceJson.Context(
            densityDpi = res.displayMetrics.densityDpi,
            // Through the service: this view may read only `snapshot` and `handler` of its live
            // Config (ConfigSnapshotRatchetTest), and the snapshot does not carry the height.
            keyboardHeightPercent = service.keyboardHeightPercentForTrace(),
            orientation = if (res.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
                "landscape" else "portrait",
            layoutName = _keyboard?.name,
            viewWidthPx = width,
            viewHeightPx = height,
        )
        val payload = tribixbite.cleverkeys.ml.gesture.GestureTraceJson.build(trace, ctx)
        tribixbite.cleverkeys.ml.gesture.GestureTraceChannel.send(service, payload.toString())
    }

    /**
     * Execute a custom short swipe mapping defined by the user.
     * This is called from Pointers when a custom mapping is found for a short swipe gesture.
     */
    override fun onCustomShortSwipe(mapping: ShortSwipeMapping) {
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Executing custom short swipe: ${mapping.keyCode}:${mapping.direction} -> ${mapping.actionType}")

        val service = _keyboard2
        if (service == null) {
            Log.w("Keyboard2View", "Cannot execute custom swipe: no service reference")
            return
        }

        val inputConnection = service.currentInputConnection
        val editorInfo = service.currentInputEditorInfo

        // A TYPED mapping — single-character TEXT (an apostrophe flick, "€") or a catalogue
        // command naming a character key (nbsp) — is the same input as a key: route it through
        // KeyEventHandler for smart punctuation, inline editors/search, autocap, automatic
        // space and typed-text bookkeeping (CommandRouting). Pointers already emits these
        // through the key pipeline; this covers any caller that reaches the view directly.
        // Multi-character TEXT macros stay literal: splitting "'s" into keys would change
        // existing macro semantics without providing a reversible possessive edit.
        // Explicit suffix commands below use verified attachment and suffix-only undo.
        val typedValue = CommandRouting.typedValue(mapping)
        val typedHandler = if (typedValue != null) _config.handler else null
        if (mapping.actionType == ActionType.COMMAND && mapping.actionValue in setOf("append_possessive", "append_apostrophe")) {
            val suffix = if (mapping.actionValue == "append_possessive") "'s" else "'"
            if (_config.handler?.execute_suffix(suffix) == true) performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            return
        }
        if (mapping.actionType == ActionType.TEMPLATE) {
            val executed = _config.handler?.execute_template(mapping.actionValue) == true
            if (executed) performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            return // A rejected template must never fall back to typing its payload.
        }
        // Editing commands (copy, paste, undo, clear, text assist, private copy, clear clipboard
        // …, catalogue or legacy AvailableCommand spelling) have ONE implementation:
        // KeyEventHandler.handleEditingKey, reached exactly as a layout key presses it. It owns
        // inline clipboard-editor routing, terminal paste and typed-word bookkeeping, which the
        // executor's own copies and the old executeEditingCommand skipped (todo 12, 2026-10-12;
        // EditingCommandParityTest). Like every executed custom swipe, it vibrates.
        // Key-event commands (home, end, arrows, backspace, delete, enter …, legacy CURSOR_*, raw
        // KEY_EVENT codes) are pressed the same way: the key handler sends them to the open
        // clipboard entry editor (visual-line Home / End, D7) instead of the app behind it, which
        // the executor's own InputConnection.sendKeyEvent did (2026-12-02).
        val pressedValue = CommandRouting.editingValue(mapping) ?: CommandRouting.keyEventValue(mapping)
        if (pressedValue != null) {
            val handler = _config.handler
            if (handler == null) {
                Log.w("Keyboard2View", "Cannot execute command ${mapping.actionValue}: no key handler")
                return
            }
            handler.key_up(pressedValue, Pointers.Modifiers.EMPTY)
            performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            return
        }
        // A multi-character TEXT macro or a TIMESTAMP behind an open inline field goes to that field,
        // literally (the executor commits on the APP's connection: pre-tag audit 2026-12-02).
        // With no inline field the handler declines and the literal commit below is unchanged.
        val inlineText = when {
            typedValue != null -> null
            mapping.actionType == ActionType.TEXT -> mapping.actionValue
            mapping.actionType == ActionType.TIMESTAMP -> CustomShortSwipeExecutor.formatTimestamp(mapping.actionValue)
            else -> null
        }
        if (inlineText != null && _config.handler?.insert_inline_text(inlineText) == true) {
            performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            return
        }
        val executed = if (typedHandler != null && typedValue != null) {
            typedHandler.key_up(typedValue, Pointers.Modifiers.EMPTY)
            true
        } else {
            _customSwipeExecutor.execute(mapping, inputConnection, editorInfo)
        }

        if (!executed) {
            // Executor couldn't handle it - try KeyValue-based execution
            // This handles Event-type keys (settings, clipboard, voice, numeric) that require
            // service/system handling. Editing and key-event keys never get here (see pressedValue above).
            val actionValue = mapping.actionValue
            val keyValue = KeyValue.getKeyByName(actionValue)

            // v1.2.0 custom commands - check before KeyValue to prevent String fallback interception
            val customCommandHandled = when (actionValue) {
                "primaryLangToggle" -> { togglePrimaryLanguage(); true }
                "secondaryLangToggle" -> { toggleSecondaryLanguage(); true }
                "showTextMenu" -> { showTextContextMenu(inputConnection); true }
                else -> false
            }

            // Audit H-7: no early return here — the success haptic at the bottom of this
            // function must fire for the custom text-action commands too (they used
            // to `return` past it and succeed silently while every other successful
            // custom swipe vibrated).
            //
            // Audit H-1: the KeyValue branch and the legacy AvailableCommand block are
            // EXCLUSIVE. `switch_forward`/`switch_backward` are both a KeyValue name and
            // an AvailableCommand name; dispatching via Kind.Event and then falling into
            // the legacy `getCommand()` block executed the layout switch TWICE per swipe
            // (with two layouts enabled the switch wrapped back and looked dead).
            // (getKeyByName is total — unknown names come back as String keys, which is
            // what the Kind.String fall-through below exists for.)
            var keyValueHandled = false
            if (!customCommandHandled) {
                when (keyValue.getKind()) {
                    KeyValue.Kind.Event -> {
                        // Event-type commands require keyboard service handling
                        val event = keyValue.getEvent()
                        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Executing Event command via service: $actionValue -> $event")
                        val handler = _config.handler
                        if (event == KeyValue.Event.ACTION && handler != null) {
                            // The IME action is pressed like the action key: the key handler keeps
                            // it inside an open inline field and ends the typed word first
                            // (pre-tag audit 2026-12-02; the service dispatch submitted the app).
                            handler.key_up(keyValue, Pointers.Modifiers.EMPTY)
                        } else {
                            service.triggerKeyboardEvent(event)
                        }
                        keyValueHandled = true
                    }
                    KeyValue.Kind.String -> {
                        // String keys that aren't our custom commands - fall through to legacy handling
                        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "String KeyValue, falling through to legacy handler")
                    }
                    else -> {
                        Log.w("Keyboard2View", "Unhandled KeyValue kind for custom swipe: ${keyValue.getKind()}")
                    }
                }
            }

            // Fallback to legacy AvailableCommand handling for backward compatibility.
            // Only reached when neither the custom-command nor the KeyValue branch
            // handled the action (H-1: never after a successful Event/Editing dispatch).
            // Since 2026-12-02 CustomShortSwipeExecutor.executeCommand runs no AvailableCommand
            // itself: the editing and cursor ones are pressed through the key handler above
            // (pressedValue) and the rest need the service, here.
            // TODO(audit 2026-10-08): fold this block into one dispatcher; not done because every
            // legacy name is pinned by Keyboard2ViewCustomSwipeDispatchTest/CommandRoutingTest and
            // a merge risks re-introducing H-1's double execution for names present on both sides.
            val command = if (customCommandHandled || keyValueHandled) null else mapping.getCommand()
            when (command) {
                AvailableCommand.SWITCH_IME -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Executing SWITCH_IME via InputMethodManager")
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showInputMethodPicker()
                }
                AvailableCommand.VOICE_INPUT -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Executing VOICE_INPUT via keyboard service")
                    service.triggerKeyboardEvent(KeyValue.Event.SWITCH_VOICE_TYPING)
                }
                AvailableCommand.SWITCH_FORWARD -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Executing SWITCH_FORWARD via keyboard service")
                    service.triggerKeyboardEvent(KeyValue.Event.SWITCH_FORWARD)
                }
                AvailableCommand.SWITCH_BACKWARD -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Executing SWITCH_BACKWARD via keyboard service")
                    service.triggerKeyboardEvent(KeyValue.Event.SWITCH_BACKWARD)
                }
                AvailableCommand.SHOW_TEXT_MENU -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Executing SHOW_TEXT_MENU")
                    showTextContextMenu(inputConnection)
                }
                AvailableCommand.PRIMARY_LANG_TOGGLE -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Executing PRIMARY_LANG_TOGGLE")
                    togglePrimaryLanguage()
                }
                AvailableCommand.SECONDARY_LANG_TOGGLE -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Executing SECONDARY_LANG_TOGGLE")
                    toggleSecondaryLanguage()
                }
                else -> {
                    if (command != null) {
                        Log.w("Keyboard2View", "Custom swipe command failed to execute: ${mapping.actionValue}")
                    }
                }
            }
        }

        // Provide haptic feedback for successful gesture
        performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
    }

    /**
     * Show text context menu by selecting the word under cursor.
     * This triggers the native floating toolbar with cut/copy/paste/translate options.
     */
    private fun showTextContextMenu(inputConnection: android.view.inputmethod.InputConnection?) {
        if (inputConnection == null) {
            Log.w("Keyboard2View", "Cannot show text menu: no input connection")
            return
        }

        try {
            // Check if there's already a selection
            val existingSelection = inputConnection.getSelectedText(0)?.toString()
            if (!existingSelection.isNullOrEmpty()) {
                // Already have selection, show message indicating menu should appear
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Text already selected, toolbar should be visible")
                _keyboard2?.showSuggestionBarMessage(context.getString(R.string.keyboard_text_menu_available))
                return
            }

            // No selection - try to select the word at cursor to trigger toolbar
            // Get text around cursor
            val textBefore = inputConnection.getTextBeforeCursor(50, 0)?.toString() ?: ""
            val textAfter = inputConnection.getTextAfterCursor(50, 0)?.toString() ?: ""

            if (textBefore.isEmpty() && textAfter.isEmpty()) {
                _keyboard2?.showSuggestionBarMessage(context.getString(R.string.keyboard_text_menu_no_text))
                return
            }

            // Find word boundaries (pure scan — see TextActionPolicy.wordAtCursor)
            val span = TextActionPolicy.wordAtCursor(textBefore, textAfter)

            // Calculate selection offsets relative to cursor
            val selectBackward = span.backward
            val selectForward = span.forward

            if (span.isEmpty) {
                _keyboard2?.showSuggestionBarMessage(context.getString(R.string.keyboard_text_menu_no_word))
                return
            }

            // Get extracted text to find cursor position
            val extracted = inputConnection.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
            if (extracted != null) {
                val cursorPos = extracted.selectionStart
                val wordStart = cursorPos - selectBackward
                val wordEnd = cursorPos + selectForward

                // Select the word using absolute positions
                inputConnection.setSelection(wordStart, wordEnd)
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Selected word at positions: $wordStart to $wordEnd")
                _keyboard2?.showSuggestionBarMessage(context.getString(R.string.keyboard_text_menu_word_selected))
            } else {
                // Fallback: try double-tap simulation via ctrl+shift+left then shift+right
                // Send Ctrl+Shift+Left to select word left
                val downTime = System.currentTimeMillis()
                val selectWordEvent = android.view.KeyEvent(
                    downTime, downTime,
                    android.view.KeyEvent.ACTION_DOWN,
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                    0,
                    android.view.KeyEvent.META_CTRL_ON or android.view.KeyEvent.META_SHIFT_ON
                )
                inputConnection.sendKeyEvent(selectWordEvent)
                inputConnection.sendKeyEvent(android.view.KeyEvent(
                    downTime, downTime,
                    android.view.KeyEvent.ACTION_UP,
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                    0,
                    android.view.KeyEvent.META_CTRL_ON or android.view.KeyEvent.META_SHIFT_ON
                ))
                _keyboard2?.showSuggestionBarMessage(context.getString(R.string.keyboard_text_menu_selection_attempted))
            }
        } catch (e: Exception) {
            Log.e("Keyboard2View", "Failed to show text menu", e)
            _keyboard2?.showSuggestionBarMessage(context.getString(R.string.keyboard_text_menu_failed))
        }
    }

    /**
     * Toggle between two primary languages.
     * Swaps the current primary language with the alternate primary language.
     */
    private fun togglePrimaryLanguage() {
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "togglePrimaryLanguage() called")
        if (explainLayoutLanguageBinding()) return
        try {
            val prefs = DirectBootAwarePreferences.get_shared_preferences(context)
            val currentPrimary = prefs.getString(LanguagePrefs.PRIMARY, Defaults.PRIMARY_LANGUAGE) ?: Defaults.PRIMARY_LANGUAGE
            val alternatePrimary = prefs.getString(LanguagePrefs.PRIMARY_ALT, Defaults.PRIMARY_LANGUAGE_ALT) ?: Defaults.PRIMARY_LANGUAGE_ALT
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Toggle primary: $currentPrimary -> $alternatePrimary")

            // Swap the languages
            prefs.edit()
                .putString(LanguagePrefs.PRIMARY, alternatePrimary)
                .putString(LanguagePrefs.PRIMARY_ALT, currentPrimary)
                // apply() is sufficient: the result isn't inspected and the
                // language switch is driven by the OnSharedPreferenceChangeListener
                // in CleverKeysService, which fires for apply() writes too. apply()
                // also flushes on process stop, so the swap survives IME teardown.
                .apply()

            // Show feedback in suggestion bar (Toast suppressed on Android 13+ IME)
            val langName = getLanguageDisplayName(alternatePrimary)
            _keyboard2?.showSuggestionBarMessage(context.getString(R.string.keyboard_lang_primary_toggled, langName))
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Primary language toggled to: $langName")
        } catch (t: Throwable) {
            // Catch Throwable (not just Exception) to prevent OOM/Error from killing IME
            Log.e("Keyboard2View", "Failed to toggle primary language", t)
            _keyboard2?.showSuggestionBarMessage(context.getString(R.string.keyboard_lang_toggle_failed))
        }
    }

    /**
     * Toggle between two secondary languages.
     * Swaps the current secondary language with the alternate secondary language.
     */
    private fun toggleSecondaryLanguage() {
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "toggleSecondaryLanguage() called")
        if (explainLayoutLanguageBinding()) return
        try {
            val prefs = DirectBootAwarePreferences.get_shared_preferences(context)
            val currentSecondary = prefs.getString(LanguagePrefs.SECONDARY, Defaults.SECONDARY_LANGUAGE) ?: Defaults.SECONDARY_LANGUAGE
            val alternateSecondary = prefs.getString(LanguagePrefs.SECONDARY_ALT, Defaults.SECONDARY_LANGUAGE_ALT) ?: Defaults.SECONDARY_LANGUAGE_ALT
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Toggle secondary: $currentSecondary -> $alternateSecondary")

            // Swap the languages
            prefs.edit()
                .putString(LanguagePrefs.SECONDARY, alternateSecondary)
                .putString(LanguagePrefs.SECONDARY_ALT, currentSecondary)
                .apply()

            // Show feedback in suggestion bar (Toast suppressed on Android 13+ IME)
            val langName = getLanguageDisplayName(alternateSecondary)
            _keyboard2?.showSuggestionBarMessage(context.getString(R.string.keyboard_lang_secondary_toggled, langName))
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Keyboard2View", "Secondary language toggled to: $langName")
            // PreferenceUIUpdateHandler will automatically reload dictionaries on preference change
        } catch (t: Throwable) {
            // Catch Throwable (not just Exception) to prevent OOM/Error from killing IME
            Log.e("Keyboard2View", "Failed to toggle secondary language", t)
            _keyboard2?.showSuggestionBarMessage(context.getString(R.string.keyboard_lang_toggle_failed))
        }
    }

    /**
     * GH #186/#61: while the current layout has a language binding, that binding decides the
     * language, so a primary/secondary toggle would change nothing the user can see. The
     * service says so (it owns the live Config; this view reads only its snapshot) and the
     * toggle leaves the preferences alone.
     *
     * @return true when the toggle was handled (a binding is active).
     */
    private fun explainLayoutLanguageBinding(): Boolean =
        _keyboard2?.explainLayoutLanguageBinding() == true

    /**
     * Display name for a language code in the keyboard's UI language (the "none" sentinel is
     * the translated "None"); see [LanguageDisplayNames].
     */
    private fun getLanguageDisplayName(langCode: String): String =
        if (langCode == LanguageDisplayNames.NONE) context.getString(R.string.common_none)
        else LanguageDisplayNames.displayName(langCode, context.resources.configuration.locales[0])

    // This view routes actions through the service; it never queries the predictor. Keep
    // the wiring signature, but do not retain dictionaries through retired keyboard views.
    fun setSwipeTypingComponents(@Suppress("UNUSED_PARAMETER") predictor: Predictor?, keyboard2: CleverKeysService?) {
        _keyboard2 = keyboard2
    }

    /**
     * Extract real key positions for accurate coordinate mapping
     * Returns map of character to actual center coordinates
     */
    fun getRealKeyPositions(): Map<Char, PointF> {
        val keyPositions = mutableMapOf<Char, PointF>()

        val keyboard = _keyboard
        val tc = _tc
        if (keyboard == null || tc == null) {
            android.util.Log.w("Keyboard2View", "Cannot extract key positions - layout not ready")
            return keyPositions
        }

        var y = _config.snapshot.marginTop

        for (row in keyboard.rows) {
            var x = _marginLeft

            for (key in row.keys) {
                val xLeft = x + key.shift * _keyWidth
                val xRight = xLeft + key.width * _keyWidth
                val yTop = y + row.shift * tc.row_height
                val yBottom = yTop + row.height * tc.row_height

                // Calculate center coordinates
                val centerX = (xLeft + xRight) / 2f
                val centerY = (yTop + yBottom) / 2f

                // The key's centre letter, by the shared single-letter rule (Locale.ROOT
                // folding, one code unit). Until 2026-10-08 this read `key.toString()`, which
                // for the `KeyboardData.Key` data class is "Key(keys=…)" — never one
                // character — so the map was ALWAYS empty: the theme editor preview drew no
                // sample trail (caught by the native ThemeKeyboardPreviewViewTest).
                tribixbite.cleverkeys.swipe.KeyLetter.centreLetterOf(key.keys[0])?.let { keyChar ->
                    keyPositions[keyChar] = PointF(centerX, centerY)
                }

                x = xRight
            }

            y += (row.shift + row.height) * tc.row_height
        }

        return keyPositions
    }

    override fun onTouch(v: View?, event: MotionEvent?): Boolean {
        if (event == null) return false
        // Read by onSwipeMove, which Pointers calls from inside this dispatch.
        touchEventTimeMs = event.eventTime
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            wallMinusUptimeMs = System.currentTimeMillis() - android.os.SystemClock.uptimeMillis()
        }
        touchPathTimeMs = pathTimeOf(event.eventTime)

        val action = event.actionMasked
        // Typing (a key press, or a finger tracing a swipe) holds a moving backdrop still; it
        // moves again a second after the finger last moved (SceneMotionTuning.resumeMs) and
        // rests after SceneMotionTuning.idleMs idle (both user settings).
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN ||
            action == MotionEvent.ACTION_MOVE
        ) {
            (background as? tribixbite.cleverkeys.theme.BackdropDrawable)?.touch()
        }

        when (action) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                // The release position feeds the CTC trace's single lift sample.
                val p = event.actionIndex
                try {
                    _pointers.onTouchUp(event.getPointerId(p), event.getX(p), event.getY(p))
                } finally {
                    // A look's key-press preview is drawn while the key is down: redraw on every
                    // release, whichever path the release took and even if a key action threw,
                    // so the preview can never outlive the press (maintainer 2026-10-30).
                    if (_theme.lookPreview != null) invalidate()
                }
            }
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                noteUserPress()
                // A first finger: any press still recorded lost its release (dropStalePointers).
                if (action == MotionEvent.ACTION_DOWN && _pointers.dropStalePointers()) invalidate()
                val p = event.actionIndex
                val tx = event.getX(p)
                val ty = event.getY(p)
                val key = getKeyAtPosition(tx, ty)
                if (key != null) {
                    _pointers.onTouchDown(tx, ty, event.getPointerId(p), key)
                    // A look's key-press preview must appear at touch-down. With swipe typing on,
                    // a character key's down is DEFERRED (Pointers: no onPointerDown, so no
                    // redraw) until release; redraw here so the pressed key and its preview show.
                    if (_theme.lookPreview != null) invalidate()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                // F13 (robustness audit 2026-12-10): the samples Android batched into this event
                // (a panel faster than the display, or a main-thread stall) feed the swipe path,
                // oldest first, each with its own event time and that time on the path's clock
                // ([pathTimeOf]), then the current sample as before.
                val history = event.historySize
                if (history > 0) {
                    val latest = event.eventTime
                    try {
                        for (h in 0 until history) {
                            val t = event.getHistoricalEventTime(h)
                            touchEventTimeMs = t
                            touchPathTimeMs = pathTimeOf(t)
                            for (p in 0 until event.pointerCount)
                                _pointers.onTouchMoveHistorical(event.getHistoricalX(p, h), event.getHistoricalY(p, h), event.getPointerId(p))
                        }
                    } finally {
                        touchEventTimeMs = latest
                        touchPathTimeMs = pathTimeOf(latest)
                    }
                }
                for (p in 0 until event.pointerCount)
                    _pointers.onTouchMove(event.getX(p), event.getY(p), event.getPointerId(p))
            }
            MotionEvent.ACTION_CANCEL -> {
                _pointers.onTouchCancel()
                invalidate()
            }
            else -> return false
        }
        return true
    }

    /**
     * Current hit-test geometry parameters, or null until the layout is measured.
     * Single source of truth shared by [getKeyAtPosition] and the accessibility
     * helper. marginLeft is computed dynamically (matching the historical
     * getKeyAtPosition fix) to avoid a stale [_marginLeft] from a delayed
     * onMeasure; marginTop uses the raw [Config.marginTop] (not tc.margin_top).
     */
    // WP9 R-1 step 8: `internal` (was private) so GeometricEngineAdapter can build
    // LayoutGeometry from the exact same rect math the a11y tree and hit-testing use.
    internal fun geometryParams(): KeyboardGeometry.Params? {
        val tc = _tc ?: return null
        // One capture per hit-test query: marginTop and marginLeft must come from the same
        // configuration or a tap can be resolved against a rect that never existed.
        val snap = _config.snapshot
        return KeyboardGeometry.Params(
            keyWidth = _keyWidth,
            rowHeight = tc.row_height,
            marginTop = snap.marginTop,
            marginLeft = maxOf(snap.margin_left, _insets_left.toFloat()),
        )
    }

    /**
     * Find the key at the given coordinates. Thin wrapper over
     * [KeyboardGeometry.keyAt] (the verbatim-extracted hit-test geometry) so tap
     * and swipe hit-testing share one code path with the a11y virtual-view tree.
     */
    private fun getKeyAtPosition(tx: Float, ty: Float): KeyboardData.Key? {
        val keyboard = _keyboard ?: return null
        val params = geometryParams() ?: return null
        return KeyboardGeometry.keyAt(keyboard, params, tx, ty)
    }

    // ── Accessibility (TalkBack) ─────────────────────────────────────────────

    /**
     * Per-key hit-test rects for the a11y virtual-view tree. Empty until the
     * layout is measured. Uses the SAME [KeyboardGeometry] the tap/swipe path
     * uses, so the box TalkBack highlights equals the tappable area.
     */
    private fun computeAccessibilityKeyRects(): List<KeyboardGeometry.KeyRect> {
        val keyboard = _keyboard ?: return emptyList()
        val params = geometryParams() ?: return emptyList()
        return KeyboardGeometry.computeAccessibilityKeyRects(keyboard, params, width.toFloat())
    }

    /**
     * Test hook: the exact virtual-view ids currently exposed to the accessibility
     * tree (one per real key). Instrumented tests must enumerate these rather than
     * probing ids 0..N — [ExploreByTouchHelper] returns a defensive dummy node (not
     * null) for unknown ids, so a null-terminated scan never ends.
     */
    @androidx.annotation.VisibleForTesting
    fun accessibilityVirtualViewIdsForTest(): List<Int> =
        computeAccessibilityKeyRects().map { it.virtualId }

    /**
     * `(isCheckable, isChecked)` for Shift/CapsLock so TalkBack announces their
     * toggle state; null for every other key. "Checked" means the key currently
     * has a latched or locked pointer.
     */
    private fun accessibilityCheckedState(kr: KeyboardGeometry.KeyRect): Pair<Boolean, Boolean>? {
        val kv = kr.kv
        val isShift = kv.getKind() == KeyValue.Kind.Modifier &&
            kv.getModifier() == KeyValue.Modifier.SHIFT
        val isCapsLock = kv.getKind() == KeyValue.Kind.Event &&
            kv.getEvent() == KeyValue.Event.CAPS_LOCK
        if (!isShift && !isCapsLock) return null
        val flags = _pointers.getKeyFlags(kv)
        val checked = flags != -1 &&
            (flags and (Pointers.FLAG_P_LATCHED or Pointers.FLAG_P_LOCKED)) != 0
        return true to checked
    }

    /**
     * Perform an accessibility ACTION_CLICK as a zero-movement tap at the key's
     * center. Routes through [Pointers] (NOT `Config.handler.key_down/key_up`
     * directly) because ALL modifier latching lives in Pointers —
     * `KeyEventHandler.key_up` no-ops modifiers. This gives byte-identical tap
     * behavior: key_down/up, latching, haptics, modifier application all for free.
     */
    private fun activateKeyForAccessibility(kr: KeyboardGeometry.KeyRect) {
        if (_previewMode) return // read-only preview: never type
        noteUserPress()
        val cx = (kr.bounds.left + kr.bounds.right) / 2f
        val cy = (kr.bounds.top + kr.bounds.bottom) / 2f
        _pointers.onTouchDown(cx, cy, a11yPointerId, kr.key)
        _pointers.onTouchUp(a11yPointerId)
    }

    /**
     * The key's short swipes as TalkBack custom actions — what each direction does right now
     * (custom mappings, layout subkeys, live modifiers), resolved by [Pointers]. None in the
     * read-only preview, which never types.
     */
    private fun accessibilityShortSwipeActions(
        kr: KeyboardGeometry.KeyRect,
    ): List<ShortSwipeAccessibilityActions.Action> {
        if (_previewMode) return emptyList()
        return ShortSwipeAccessibilityActions.actionsFor(_pointers.accessibilityShortSwipeSlots(kr.key)) { id ->
            context.getString(id)
        }
    }

    /**
     * Perform one short-swipe action. Routes through [Pointers.performAccessibilityShortSwipe]
     * (the real short-swipe dispatch), so the action does exactly what the swipe would — e.g.
     * Ctrl south-west opens the clipboard pane.
     */
    private fun performAccessibilityShortSwipe(kr: KeyboardGeometry.KeyRect, direction: SwipeDirection): Boolean {
        if (_previewMode) return false // read-only preview: never type
        noteUserPress()
        val cx = (kr.bounds.left + kr.bounds.right) / 2f
        val cy = (kr.bounds.top + kr.bounds.bottom) / 2f
        return _pointers.performAccessibilityShortSwipe(kr.key, direction, a11yPointerId, cx, cy)
    }

    /**
     * A finger (or a TalkBack activation) is on a key: the user is typing on the keyboard as it
     * is shown, so a rotation's carried modifiers must not come back over it
     * ([CleverKeysService.onKeyboardTouched]). Never from a theme preview.
     */
    private fun noteUserPress() {
        if (!_previewMode) _keyboard2?.onKeyboardTouched()
    }

    /**
     * Rebuild the virtual-view tree (labels/bounds change on layout, shift, and
     * modifier changes). Cheap no-op when no a11y service is enabled — safe to
     * call from hot paths like [updateFlags]. Guarded until [_a11yHelper] is
     * initialized (some setup calls fire during the constructor, before init
     * completes).
     */
    private fun invalidateAccessibilityRoot() {
        if (::_a11yHelper.isInitialized) {
            _a11yHelper.invalidateRoot()
        }
    }

    // public (widened from View's protected) so instrumented tests can drive the
    // hover-routing gate directly.
    public override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        // Only route hover events to the helper when touch-exploration is on. When
        // TalkBack is off the platform never synthesizes hover events, but the
        // explicit gate makes the fast-path guarantee greppable and defensive.
        if (_a11yManager?.isTouchExplorationEnabled == true &&
            _a11yHelper.dispatchHoverEvent(event)
        ) {
            return true
        }
        return super.dispatchHoverEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // ExploreByTouchHelper consumes d-pad/Tab keys only while a virtual view
        // holds accessibility focus (switch-access navigation). It leaves all
        // other key events — including IME hardware-key input — untouched.
        return _a11yHelper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        _a11yHelper.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    private fun vibrate(event: HapticEvent = HapticEvent.KEY_PRESS) {
        VibratorCompat.vibrate(this, _config, event)
    }

    /**
     * Trigger haptic feedback from external components (e.g., SuggestionBridge).
     * @param event The haptic event type to trigger
     */
    fun triggerHaptic(event: HapticEvent) {
        vibrate(event)
    }

    // DrawAllocation: onMeasure runs only on size/config changes (not per frame).
    // The two flagged allocations are structurally required and cannot be
    // preallocated: (1) WindowInsets.getInsets()/systemWindowInsets return a fresh
    // Insets object owned by the platform, and (2) the theme-cache key is a String
    // derived from mutable geometry (keyWidth/config.version) used for HashMap
    // lookup. Both are dwarfed by the Theme.Computed build on a cache miss.
    @SuppressLint("DrawAllocation")
    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val keyboard = _keyboard
        if (keyboard == null) {
            // CRITICAL: Must call setMeasuredDimension even when keyboard is null
            // to prevent IllegalStateException crash during theme changes
            setMeasuredDimension(0, 0)
            return
        }

        // ARC-072 FRAME-SCOPED CAPTURE. Every config-derived dimension this measure pass
        // produces — margins, the theme-cache generation, the label sizes, the measured
        // height — comes from one immutable copy, so a Config.refresh() landing halfway
        // through cannot size the labels from the new configuration and the keyboard from
        // the old one. It applies from the next measure instead.
        val snap = _config.snapshot

        var width = MeasureSpec.getSize(wSpec)

        // CRITICAL FIX: If measure returns 0, preserve existing valid keyWidth
        if (width == 0 && _keyWidth > 0) {
            // Reconstruct width from existing keyWidth
            width = (_keyWidth * keyboard.keysWidth + _marginLeft + _marginRight).toInt()
        }

        // FIX: If insets haven't been applied yet, try to get them from root window.
        // This fixes keyboard appearing behind nav bar on very first load. Same ladder
        // as onApplyWindowInsets (WindowLayoutUtils.readSystemBarInsets) — the two used
        // to disagree on API 30+ (systemBars-only here vs systemBars|displayCutout there),
        // so the recovered value could jump when the real dispatch landed (#167 residual).
        // No requestLayout here: we are inside onMeasure and consume the values below.
        if (!_previewMode && _insets_bottom == 0 && android.os.Build.VERSION.SDK_INT >= 23) {
            rootWindowInsets?.let { wi ->
                val insets = WindowLayoutUtils.readSystemBarInsets(wi)
                val changed = insets.bottom != _insets_bottom || insets.left != _insets_left ||
                    insets.right != _insets_right
                _insets_bottom = insets.bottom
                _insets_left = insets.left
                _insets_right = insets.right
                // Recovered inside a measure pass: the window may already be sized without them.
                if (changed) noteInsetsChanged()
            }
        }

        _marginLeft = maxOf(snap.margin_left, _insets_left.toFloat())
        _marginRight = maxOf(snap.margin_right, _insets_right.toFloat())
        _marginBottom = snap.margin_bottom + _insets_bottom.toFloat()

        // Only recalculate keyWidth if we have a valid new width
        if (width > 0) {
            _keyWidth = (width - _marginLeft - _marginRight) / keyboard.keysWidth
        }

        // Include config.version to invalidate cache when any config changes (e.g., keyboard height)
        val cacheKey = "${keyboard.name ?: ""}_${_keyWidth}_${snap.version}"
        _tc = _themeCache.get(cacheKey) ?: run {
            val computed = Theme.Computed(_theme, _config, _keyWidth, keyboard)
            _themeCache.put(cacheKey, computed)
            computed
        }

        val tc = _tc!!

        // Compute the size of labels
        val labelBaseSize = minOf(
            tc.row_height - tc.vertical_margin,
            (width / 10 - tc.horizontal_margin) * 3 / 2
        ) * snap.characterSize
        // A keyboard look scales the main label RELATIVE to the user's size (label_scale = 1
        // for every other theme), so the user's size setting keeps counting.
        _mainLabelSize = labelBaseSize * snap.labelTextSize * tc.label_scale
        _functionLabelScale = tc.function_label_scale
        // #133: secondary (flick) labels scale independently of the primary
        // label via secondary_label_size_scale (default 1.0 = unchanged).
        _subLabelSize = labelBaseSize * snap.sublabelTextSize * snap.secondary_label_size_scale
        // A keyboard look draws its hints in its own proportion to its label (LookHintLayout:
        // the look's fraction × the user's secondary scale, capped by the key height); every
        // corner-label path (drawSubLabel, drawCustomSubLabel) reads this one base size.
        _theme.lookHintStyle?.let { style ->
            _subLabelSize = tribixbite.cleverkeys.theme.LookHintLayout.size(
                style, _mainLabelSize, snap.secondary_label_size_scale, tc.row_height - tc.vertical_margin)
        }

        val height = (tc.row_height * keyboard.keysHeight + snap.marginTop + _marginBottom).toInt()
        setMeasuredDimension(width, height)
        updateRecognizerGeometry(keyboard)
        // Key geometry (bounds) just changed — rebuild the a11y virtual-view tree.
        invalidateAccessibilityRoot()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (!changed)
            return
        // Preview mode: no back-gesture exclusion and, above all, no push of the preview's
        // geometry into the process-global autocorrect adjacency model.
        if (_previewMode)
            return
        if (VERSION.SDK_INT >= 29) {
            // Disable the back-gesture on the keyboard area (reused Rect — onLayout
            // is a layout op, lint DrawAllocation applies). In the view's OWN coordinates, not
            // its position in the parent: under the suggestion strip or a pane the difference is
            // that strip's or pane's height (audit 2026-12-24, H-9).
            val excludedLeft = _marginLeft.toInt()
            val excludedTop = _config.snapshot.marginTop.toInt()
            _gestureExclusionRect.set(
                excludedLeft,
                excludedTop,
                (right - left - _marginRight.toInt()).coerceAtLeast(excludedLeft),
                (bottom - top - _marginBottom.toInt()).coerceAtLeast(excludedTop)
            )
            systemGestureExclusionRects = listOf(_gestureExclusionRect)
        }

        // Autocorrect adjacency keeps its default US-QWERTY (+ accents) table for Latin letters
        // (letters outside it are positioned from the layout grid in setKeyboard), which is what
        // every release so far has actually used: this block used to push
        // getRealKeyPositions(), but that map was always empty (see its comment), so
        // KeyAdjacency.setLayout always fell back to the default. Fixing the map must not
        // silently switch autocorrect to pixel-space live geometry (no accent rows, row
        // stagger in the distances) without measurement.
        // TODO(2026-10-08): evaluate live layout adjacency (AZERTY/QWERTZ/Dvorak/Colemak and
        // accent coverage) on the autocorrect replay before pushing getRealKeyPositions() here.
        tribixbite.cleverkeys.autocorrect.KeyAdjacency.resetLayout()
    }

    override fun onApplyWindowInsets(wi: WindowInsets?): WindowInsets? {
        if (wi == null) return wi
        // Preview mode: leave the host window's insets alone (neither applied nor consumed).
        if (_previewMode) return wi

        // #167 residual: the API ladder lives in WindowLayoutUtils.readSystemBarInsets —
        // ONE ladder shared with the onMeasure recovery and the onConfigurationChanged
        // re-derivation, so every path derives the same value for the same WindowInsets.
        applySystemBarInsets(WindowLayoutUtils.readSystemBarInsets(wi))

        // Consume the insets so child views don't re-apply them.
        // WindowInsets.CONSUMED is API 30; consumeSystemWindowInsets() is the API 24-29
        // equivalent (deprecated but functional — returns a fully-consumed WindowInsets).
        return if (VERSION.SDK_INT >= 30) {
            WindowInsets.CONSUMED
        } else {
            @Suppress("DEPRECATION")
            wi.consumeSystemWindowInsets()
        }
    }

    /**
     * The keyboard background of a runtime theme: the look's painted backdrop (aurora or scene,
     * and its particles: `LookBackdrop`) when its palette has one, otherwise the flat background
     * colour; a theme without a background colour (0) keeps the XML style's.
     */
    private fun applyThemeBackground(theme: Theme) {
        val base = theme.colorKeyboardBackground
        if (base == 0) return
        val backdrop = theme.lookBackdrop
        if (backdrop == null) {
            setBackgroundColor(base)
        } else {
            // onDraw sets the keyboard opacity on whichever background is current.
            background = tribixbite.cleverkeys.theme.BackdropDrawable(base, backdrop, theme.density) {
                tribixbite.cleverkeys.theme.BackdropDrawable.systemAllowsMotion(context)
            }
            syncBackdropMotion()
        }
    }

    override fun onDraw(canvas: Canvas) {
        // The user's "Animated scenes" (also applied as it changes: syncBackdropMotion).
        syncBackdropMotion()
        val backdrop = background as? tribixbite.cleverkeys.theme.BackdropDrawable
        if (VERSION.SDK_INT >= 29 && backdrop?.motionEnabled == true && canvas.isHardwareAccelerated) {
            drawKeysCached(canvas)
        } else {
            releaseKeysNode()
            drawKeys(canvas)
        }
    }

    /**
     * The keys from [_keysNode], re-recorded only when something besides the backdrop changed:
     * an invalidate that did not come from the background ([_keysDirty]), a new config
     * snapshot, theme or keyboard, or a new size. A backdrop frame thus costs a display-list
     * replay of the keys, not a redraw of them.
     */
    @RequiresApi(29)
    private fun drawKeysCached(canvas: Canvas) {
        val node = _keysNode as? RenderNode ?: RenderNode("CleverKeysKeys").also {
            // Rasterised once into a GPU texture: a backdrop frame blends one image instead of
            // replaying every key, label and outline (measured on the Pixel 8 Pro, 2026-11-10).
            it.setUseCompositingLayer(true, null)
            _keysNode = it
        }
        val snap = _config.snapshot
        val stale = _keysDirty || !node.hasDisplayList() || node.width != width || node.height != height ||
            _keysSnap !== snap || _keysTheme !== _theme || _keysKeyboard !== _keyboard
        if (stale) {
            // Cleared first: an invalidate() issued while drawing must still count.
            _keysDirty = false
            _keysSnap = snap
            _keysTheme = _theme
            _keysKeyboard = _keyboard
            node.setPosition(0, 0, width, height)
            val recording = node.beginRecording()
            try {
                drawKeys(recording)
            } finally {
                node.endRecording()
            }
        }
        canvas.drawRenderNode(node)
    }

    // Every redraw request except the backdrop's own marks the cached keys stale. (View's
    // invalidateDrawable reaches the four-int invalidate below.)
    override fun invalidate() {
        if (!_backdropInvalidating) keysChanged()
        super.invalidate()
    }

    /** Something besides the backdrop changed: re-record the keys and draw at the default rate. */
    private fun keysChanged() {
        _keysDirty = true
        if (_lowFrameRateVote) {
            _lowFrameRateVote = false
            FrameRateVote.set(this, FrameRateVote.DEFAULT)
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun invalidate(dirty: Rect) {
        if (!_backdropInvalidating) keysChanged()
        super.invalidate(dirty)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun invalidate(l: Int, t: Int, r: Int, b: Int) {
        if (!_backdropInvalidating) keysChanged()
        super.invalidate(l, t, r, b)
    }

    override fun invalidateDrawable(drawable: Drawable) {
        if (drawable !== background) return super.invalidateDrawable(drawable)
        val moving = (drawable as? tribixbite.cleverkeys.theme.BackdropDrawable)?.motionEnabled == true
        if (moving && !_lowFrameRateVote && !_keysDirty) {
            _lowFrameRateVote = true
            FrameRateVote.set(this, FrameRateVote.LOW)
        }
        _backdropInvalidating = true
        try {
            super.invalidateDrawable(drawable)
        } finally {
            _backdropInvalidating = false
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        _keysDirty = true
    }

    /** The keyboard itself: every key, its labels, the swipe trail and the key-press preview. */
    private fun drawKeys(canvas: Canvas) {
        val keyboard = _keyboard ?: return
        val tc = _tc ?: return

        // ARC-072 FRAME-SCOPED CAPTURE. One snapshot for the whole frame, threaded into
        // every helper that needs a config value (sub-label padding, the swipe trail), so a
        // Config.refresh() landing mid-frame cannot draw the first rows at one opacity or
        // padding and the rest at another. It applies from the next frame.
        val snap = _config.snapshot

        // Set keyboard background opacity
        background?.alpha = snap.keyboardOpacity
        // R2: only walk the custom-short-swipe overlay when any mapping exists (the common case
        // has none). Hoisted out of the per-key loop so the whole drawCustomMappings pass — call +
        // index lookup per key — is skipped entirely when the feature is unused.
        val hasCustomMappings = _shortSwipeManager.hasCustomMappings
        // Keyboard looks: which corner labels are drawn (LookLegendPolicy). Every non-look theme,
        // and any look with "Show gesture hints on familiar looks" on, draws all of them. Drawing
        // only — gestures, TalkBack labels and a11y short-swipe actions are untouched.
        val legends = tribixbite.cleverkeys.theme.LookLegendPolicy.effective(_theme.lookLegends, snap.look_show_hints)
        val allLegends = legends == tribixbite.cleverkeys.theme.LookLegends.ALL
        val pills = _theme.lookPillKeys
        // A look's key-press preview (LookPreviewPolicy): the first pressed character key is
        // remembered here and its preview drawn above every key after the loop.
        val lookPreview = _theme.lookPreview
        var previewKv: KeyValue? = null
        var previewX = 0f; var previewY = 0f; var previewW = 0f; var previewH = 0f; var previewR = 0f
        var rowY = tc.margin_top

        for (row in keyboard.rows) {
            rowY += row.shift * tc.row_height
            var cursorX = _marginLeft + tc.margin_left
            val rowKeyH = row.height * tc.row_height - tc.vertical_margin

            for (k in row.keys) {
                cursorX += k.shift * _keyWidth
                // Audit H-8 (#77 residual): the pane loc-strip can null EVERY slot of a
                // key (numeric's `loc switch_greekmath` cell with the checkbox off).
                // Such a cell must render as empty space, not a blank dead key frame —
                // no shipped layout has an intentionally key0-less cell, so this is
                // exactly the strip artefact. Geometry is preserved (x advances by the
                // cell's width), keeping every other key in place.
                if (keyCellIsEmpty(k)) {
                    cursorX += _keyWidth * k.width
                    continue
                }
                val cellX = cursorX
                val isKeyDown = _pointers.isKeyDown(k)
                // Audit H-4: role-aware frame selection so the Theme-Creator's
                // Key Locked / Key Modifier / Key Special colours render. For XML
                // themes every role colour equals the old default, so this draws
                // pixel-identically to the previous activated/normal split.
                val kv0 = k.keys[0]
                val kv0Flags = if (isKeyDown && kv0 != null) _pointers.getKeyFlags(kv0) else -1
                val isLocked = kv0Flags != -1 && (kv0Flags and Pointers.FLAG_P_LOCKED) != 0
                // Keyboard looks: Enter, the editor-action key and a look's function characters
                // (Gboard's comma/period) get their own frames; a latched Shift at rest draws the
                // look's latched fill (Gboard, Samsung: the function-key fill, Samsung's blue icon).
                // Any other latched modifier draws the toggled frame: an opaque fill that stands
                // apart from the key at rest (2026-11-22, Theme.toggledColors).
                val restingLatch = Theme.Computed.isRestingLatch(kv0Flags, _theme.colorKeyLatched != 0, kv0)
                val baseRole = Theme.Computed.roleOf(
                    kv0, isKeyDown, isLocked, _theme.functionChars, _theme.lookLetterKeys,
                    restingLatch,
                    toggled = !restingLatch && Theme.Computed.isToggledLatch(kv0Flags),
                )
                // A look's editor-action key takes the Enter key's colours for the actions its
                // product does not highlight (Gboard, SwiftKey: all; iOS: Next / Previous).
                val role = if (baseRole == Theme.Computed.KeyRole.ACTION && !tribixbite.cleverkeys.theme.LookActionKeys
                        .usesActionFill(_theme.lookAction, _editorAction)
                ) Theme.Computed.KeyRole.ENTER else baseRole
                // Per-key XML styling (KeyStyle): its own fill/border/label colours and gaps. The
                // frame stays centred on the key's cell (KeyStyles.frame), so hit-testing and the
                // swipe engines' key centres are unaffected.
                val style = k.style
                val styled = if (style != null) tc.styledFrame(role, style) else null
                val tc_key = styled?.key ?: tc.keyForRole(role)
                val x: Float
                val y: Float
                val keyW: Float
                val keyH: Float
                if (styled == null) {
                    x = cellX; y = rowY
                    keyW = _keyWidth * k.width - tc.horizontal_margin
                    keyH = rowKeyH
                } else {
                    val f = KeyStyles.frame(
                        cellX, rowY, _keyWidth * k.width, row.height * tc.row_height,
                        tc.horizontal_margin, tc.vertical_margin, styled.horizontalMargin, styled.verticalMargin,
                    )
                    x = f.left; y = f.top; keyW = f.width; keyH = f.height
                }

                // A look's pill keys (Gboard's ?123 and Enter): identity, so pressed stays a pill.
                val radius = if (pills.isEmpty() || kv0 == null) tc_key.border_radius else
                    tribixbite.cleverkeys.theme.LookShapes.cornerRadius(
                        tribixbite.cleverkeys.theme.LookShapes.isPill(
                            pills,
                            isEnter = kv0.getKind() == KeyValue.Kind.Keyevent && kv0.getKeyevent() == android.view.KeyEvent.KEYCODE_ENTER,
                            isAction = kv0.getKind() == KeyValue.Kind.Event && kv0.getEvent() == KeyValue.Event.ACTION,
                            isNumbers = kv0.getKind() == KeyValue.Kind.Event &&
                                (kv0.getEvent() == KeyValue.Event.SWITCH_NUMERIC || kv0.getEvent() == KeyValue.Event.SWITCH_SYMBOLS),
                        ),
                        tc_key.border_radius, keyW, keyH,
                    )
                drawKeyFrame(canvas, x, y, keyW, keyH, tc_key, radius)
                if (lookPreview != null && isKeyDown && previewKv == null && kv0 != null &&
                    tribixbite.cleverkeys.theme.LookPreviewPolicy.shows(
                        lookPreview, snap.look_key_preview,
                        isCharacter = kv0.getKind() == KeyValue.Kind.Char || kv0.getKind() == KeyValue.Kind.String,
                        isSpace = kv0.getKind() == KeyValue.Kind.Char && kv0.getChar() == ' ',
                    )
                ) {
                    previewKv = kv0; previewX = x; previewY = y; previewW = keyW; previewH = keyH; previewR = radius
                }
                // The main label's drawn width bounds the W/E sublabel slots (SubLabelSizing).
                // A look hides CleverKeys' space-bar glyph with the other hints (LookLegendPolicy).
                val isSpace = kv0 != null && kv0.getKind() == KeyValue.Kind.Char && kv0.getChar() == ' '
                val mainLabelW = if (isSpace && _theme.lookSpaceLanguage && snap.look_space_language)
                    drawSpaceLanguage(canvas, snap.primary_language, keyW / 2f + x, y, keyW, keyH, isKeyDown, tc_key)
                else if (k.keys[0] != null && (tribixbite.cleverkeys.theme.LookLegendPolicy.drawsSpaceBarGlyph(legends) || !isSpace))
                    drawLabel(canvas, k.keys[0]!!, keyW / 2f + x, y, keyH, isKeyDown, tc_key)
                else 0f
                // #171: a custom short-swipe mapping REPLACES the default sublabel in its
                // slot — suppress the default glyph wherever a mapping covers the slot, or
                // the two render overlaid. Mask is 0 (draw everything) for the common
                // no-custom-mappings case and for non-candidate keys (empty-string cache
                // sentinel -> empty mapping set).
                val coveredSubLabels = if (hasCustomMappings)
                    SwipeDirection.coveredSubLabelMask(
                        _shortSwipeManager.getMappingsForKey(_keyCodeLowerCache[k] ?: "").keys
                    )
                else 0
                // Which slots draw a label, and — where a band (top: NW N NE, bottom: SW S SE) holds
                // a centre label beside a corner — the band's shared shrink so they never overlap
                // (SubLabelSizing.bandScale; Pixel 2026-10-27 "ABC" over "GIF").
                var drawnMask = 0
                for (i in 1..8) {
                    val sub = k.keys[i] ?: continue
                    if ((coveredSubLabels and (1 shl i)) == 0 &&
                        (allLegends || tribixbite.cleverkeys.theme.LookLegendPolicy.drawsCornerLabel(legends, sub.getString())))
                        drawnMask = drawnMask or (1 shl i)
                }
                val topScale = bandScale(k, drawnMask, 1, 7, 2, keyW, isKeyDown, tc_key, snap, mainLabelW, radius)
                val bottomScale = bandScale(k, drawnMask, 3, 8, 4, keyW, isKeyDown, tc_key, snap, mainLabelW, radius)
                for (i in 1..8) {
                    if ((drawnMask and (1 shl i)) == 0) continue
                    val scale = when (i) { 1, 2, 7 -> topScale; 3, 4, 8 -> bottomScale; else -> 1f }
                    drawSubLabel(canvas, k.keys[i]!!, x, y, keyW, keyH, i, isKeyDown, tc_key, snap, mainLabelW, radius, scale)
                }
                // Draw custom short swipe mappings (they own their slots — see above).
                // Skip the whole overlay when no custom mappings are configured (R2 early-out),
                // and while a look hides corner labels (they are gesture hints too).
                if (hasCustomMappings && allLegends)
                    drawCustomMappings(canvas, k, x, y, keyW, keyH, tc, snap, mainLabelW)
                // A look's own legend on this key (SwiftKey's mic over the comma), in place of the
                // hidden hints (LookKeyLegends).
                if (!allLegends && _theme.lookKeyLegends.isNotEmpty()) drawLookKeyLegend(canvas, k, legends, x, y, keyW, tc_key, snap)
                drawIndication(canvas, k, x, y, keyW, keyH, tc)
                cursorX = cellX + _keyWidth * k.width
            }
            rowY += row.height * tc.row_height
        }

        // A look's key-press preview, above the keys; not while swipe typing or in the popover.
        if (previewKv != null && lookPreview != null && _subkeyPopover == null &&
            _swipeRecognizer?.isSwipeTyping() != true) {
            drawKeyPreview(canvas, lookPreview, previewKv, previewX, previewY, previewW, previewH, previewR, tc)
        }

        // Draw swipe trail if swipe typing is enabled and active
        val previewTrail = _previewTrail
        if (previewTrail != null) {
            drawSwipeTrail(canvas, snap, previewTrail)
        } else if (snap.swipe_typing_enabled && _swipeRecognizer != null && _swipeRecognizer!!.isSwipeTyping()) {
            if (snap.swipe_trail_enabled) drawSwipeTrail(canvas, snap, _swipeRecognizer!!.getSwipePath())
        }

        // Subkey popover on top of everything; keep frames coming while it animates.
        _subkeyPopover?.let { popover ->
            if (_subkeyPopoverRenderer.draw(canvas, popover, SubkeyPopoverState.now(), _theme, tc.key)) {
                postInvalidateOnAnimation()
            }
        }
    }

    /**
     * Draw swipe trail without allocations.
     * Draws the swipe path as segments into a reused array, without copying the path.
     * Supports glow, solid, fade, rainbow, and none effects.
     */
    private fun drawSwipeTrail(canvas: Canvas, snap: ConfigSnapshot, swipePath: List<PointF>) {
        val effect = effectiveTrailEffect(snap)
        if (swipePath.size < 2)
            return

        val paint = _swipeTrailPaint ?: return

        // Handle rainbow effect with cycling colors
        if (effect == "rainbow") {
            val hue = (System.currentTimeMillis() % 3600) / 10f // 0-360 cycling
            paint.color = android.graphics.Color.HSVToColor(200, floatArrayOf(hue, 0.8f, 1.0f))
        }
        if (paint.alpha == 0) return // "none"

        // Segments, not a Path (TrailGlow KDoc): a long stroked Path renders through a GPU mask
        // the size of its bounds, a new size every frame of a swipe.
        val segments = swipePath.size - 1
        if (_trailSegments.size < segments * 4) _trailSegments = FloatArray(segments * 8)
        val pts = _trailSegments
        for (i in 0 until segments) {
            val a = swipePath[i]
            val b = swipePath[i + 1]
            pts[i * 4] = a.x; pts[i * 4 + 1] = a.y; pts[i * 4 + 2] = b.x; pts[i * 4 + 3] = b.y
        }
        // One layer the size of the view (the same size every frame, so its render target is
        // reused), SRC inside it so overlapping segments of one pass do not darken their joints.
        val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        val stroke = _trailGlowPaint
        stroke.color = paint.color
        if (_trailGlowRadius > 0f) {
            for (k in TrailGlow.PASSES downTo 1) {
                stroke.strokeWidth = TrailGlow.passWidth(paint.strokeWidth, _trailGlowRadius, k)
                stroke.alpha = TrailGlow.passAlpha(paint.alpha, k)
                canvas.drawLines(pts, 0, segments * 4, stroke)
            }
        }
        stroke.strokeWidth = paint.strokeWidth
        stroke.alpha = paint.alpha
        canvas.drawLines(pts, 0, segments * 4, stroke)
        canvas.restoreToCount(layer)

        // Sparkle: particles along the trail, each a pre-blurred sprite (SparkleParticles KDoc:
        // drawn as circles with the trail paint's blur mask they filled the GPU cache).
        if (effect == "sparkle") {
            val glowRadius = _trailGlowRadius
            val sprite = _sparkleSprite.get(glowRadius)
            val time = System.currentTimeMillis()
            for (i in 0 until swipePath.size) {
                val point = swipePath[i]
                for (j in 0 until SparkleParticles.PER_POINT) {
                    val p = SparkleParticles.particle(i, j, time, _sparkleParticle)
                    val half = SparkleParticles.drawHalfExtent(p.radius, glowRadius)
                    val cx = point.x + p.dx
                    val cy = point.y + p.dy
                    _sparkleDst.set(cx - half, cy - half, cx + half, cy + half)
                    _sparklePaint.alpha = p.alpha
                    canvas.drawBitmap(sprite, null, _sparkleDst, _sparklePaint)
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        cancelContinuousSwipe()
        super.onDetachedFromWindow()
        (background as? tribixbite.cleverkeys.theme.BackdropDrawable)?.stopMotion()
        releaseKeysNode()
        _sparkleSprite.release()
        if (_shortSwipeListenerRegistered) {
            _shortSwipeManager.removeChangeListener(_shortSwipeMappingsChanged)
            _shortSwipeListenerRegistered = false
        }
        // R-6: cancel the Pointers-owned coroutine scope so the one-shot short-swipe
        // startup load doesn't leak an uncancelled scope when this view is detached or
        // replaced (theme change re-creates the whole Keyboard2View via
        // CleverKeysService.onThemeChanged / stale-theme rebuild in onStartInputView).
        // It also drops the presses in progress and their timers. Latched and locked modifiers
        // stay: an ordinary setInputView and a minimize detach this same view and attach it again.
        // A Keyboard2View is never re-attached after its replacement; the mappings are
        // held in the ShortSwipeCustomizationManager singleton, so cancelling the (idempotent,
        // already-guarded) load here loses nothing.
        if (::_pointers.isInitialized) {
            _pointers.close()
        }
    }

    /** Draw borders and background of the key. */
    private fun drawKeyFrame(
        canvas: Canvas, x: Float, y: Float, keyW: Float, keyH: Float, tc: Theme.Computed.Key,
        r: Float = tc.border_radius,
    ) {
        val w = tc.border_width
        val padding = w / 2f
        _tmpRect.set(x + padding, y + padding, x + keyW - padding, y + keyH - padding)
        // A look's key shadow (iOS-style): the frame's shape offset downward, under the fill.
        val shadow = tc.shadow_paint
        if (shadow != null) {
            _tmpRect.offset(0f, tc.shadow_dy)
            canvas.drawRoundRect(_tmpRect, r, r, shadow)
            _tmpRect.offset(0f, -tc.shadow_dy)
        }
        canvas.drawRoundRect(_tmpRect, r, r, tc.bg_paint)
        if (w > 0f) {
            canvas.drawRoundRect(_tmpRect, r, r, tc.border_paint)
        }
    }

    /**
     * A corner label's colour on frame [tc]: [base], except on a toggle frame (a latched or locked
     * modifier, Theme.toggledColors), whose fill may be an accent the theme's sub-label colour does not
     * read on: there it is the frame's readable label colour. Built-in and custom-mapping corner
     * labels both pass through here (2026-11-22).
     */
    private fun cornerLabelColor(tc: Theme.Computed.Key, base: Int): Int =
        if (tc.toggledLabelColor != 0) tc.toggledLabelColor else base

    private fun labelColor(k: KeyValue, isKeyDown: Boolean, sublabel: Boolean): Int {
        if (isKeyDown) {
            val flags = _pointers.getKeyFlags(k)
            if (flags != -1) {
                if ((flags and Pointers.FLAG_P_LOCKED) != 0)
                    return _theme.lockedColor
                return _theme.activatedColor
            }
        }
        if (k.hasFlagsAny(KeyValue.FLAG_SECONDARY or KeyValue.FLAG_GREYED)) {
            if (k.hasFlagsAny(KeyValue.FLAG_GREYED))
                return _theme.greyedLabelColor
            return _theme.secondaryLabelColor
        }
        return if (sublabel) _theme.subLabelColor else _theme.labelColor
    }

    /** Draws [kv] centred on [x]; returns the drawn label's width (0 when nothing is drawn). */
    private fun drawLabel(canvas: Canvas, kv: KeyValue, x: Float, y: Float, keyH: Float, isKeyDown: Boolean, tc: Theme.Computed.Key): Float {
        val modifiedKv = modifyKey(kv, _mods) ?: return 0f
        val textSize = scaleTextSize(modifiedKv, true)
        // A look's modifier / action label colour applies to the frame's plain label at rest;
        // pressed, locked, secondary and greyed labels keep their usual colours.
        val p = tc.label_paint(
            modifiedKv.hasFlagsAny(KeyValue.FLAG_KEY_FONT),
            // A per-key style's pressed label colour (KeyStyle) wins while the key is down; a
            // toggle frame's label is the one that reads on its fill (Theme.toggledColors).
            if (isKeyDown && tc.pressedLabelColorOverride != 0) tc.pressedLabelColorOverride
            else if (tc.toggledLabelColor != 0) tc.toggledLabelColor
            else Theme.Computed.frameLabelColor(labelColor(modifiedKv, isKeyDown, false), tc.labelColorOverride, _theme),
            textSize,
        )
        val lookAction = _theme.lookAction
        val isAction = modifiedKv.getKind() == KeyValue.Kind.Event && modifiedKv.getEvent() == KeyValue.Event.ACTION
        val isEnter = modifiedKv.getKind() == KeyValue.Kind.Keyevent && modifiedKv.getKeyevent() == android.view.KeyEvent.KEYCODE_ENTER
        if ((isAction || isEnter) && lookAction != null) {
            val glyph = tribixbite.cleverkeys.theme.LookActionKeys.glyph(
                lookAction,
                if (isEnter) tribixbite.cleverkeys.theme.ActionKind.ENTER
                else _editorAction,
            )
            if (glyph != null) {
                // CleverKeys' own line icon in the label colour, sized like a function-key glyph.
                val box = _mainLabelSize * tribixbite.cleverkeys.theme.LookActionKeys.BOX_SCALE * lookAction.iconScale
                drawActionIcon(canvas, glyph, x - box / 2f, y + (keyH - box) / 2f, box, p.color)
                return box
            }
        }
        if (_theme.lookShiftFilled && modifiedKv.getKind() == KeyValue.Kind.Modifier &&
            modifiedKv.getModifier() == KeyValue.Modifier.SHIFT
        ) {
            // Gboard-style: a filled arrow while shifted, over a bar in Caps Lock (our own icon).
            val flags = _pointers.getKeyFlags(kv)
            val state = tribixbite.cleverkeys.theme.LookShiftGlyph.state(
                down = flags != -1, locked = flags != -1 && (flags and Pointers.FLAG_P_LOCKED) != 0,
            )
            val parts = tribixbite.cleverkeys.theme.LookShiftGlyph.parts(true, state)
            if (parts != null) {
                val box = _mainLabelSize * tribixbite.cleverkeys.theme.LookShiftGlyph.BOX_SCALE
                drawIconParts(canvas, parts, x - box / 2f, y + (keyH - box) / 2f, box, p.color)
                return box
            }
        }
        val label = if (isAction) tribixbite.cleverkeys.theme.LookActionKeys.text(
            lookAction, modifiedKv.getString(), resources.configuration.locales[0],
        ) else modifiedKv.getString()
        canvas.drawText(label, x, (keyH - p.ascent() - p.descent()) / 2f + y, p)
        return p.measureText(label)
    }

    /**
     * A look's language name on the space bar ([tribixbite.cleverkeys.theme.SpaceLanguageLabel]:
     * "English (US)") in the key's label colour, [tribixbite.cleverkeys.theme.SpaceLanguageLabel.SIZE]
     * of the main label size, shrunk to fit the key. Returns the drawn width.
     */
    private fun drawSpaceLanguage(
        canvas: Canvas, language: String, x: Float, y: Float, keyW: Float, keyH: Float,
        isKeyDown: Boolean, tc: Theme.Computed.Key,
    ): Float {
        val text = tribixbite.cleverkeys.theme.SpaceLanguageLabel.text(language, resources.configuration.locales[0])
        if (text.isEmpty()) return 0f
        val size = _mainLabelSize * tribixbite.cleverkeys.theme.SpaceLanguageLabel.SIZE
        val p = tc.label_paint(
            false,
            if (isKeyDown && tc.pressedLabelColorOverride != 0) tc.pressedLabelColorOverride
            else Theme.Computed.frameLabelColor(_theme.labelColor, tc.labelColorOverride, _theme),
            size,
        )
        val room = keyW * 0.9f
        val w = p.measureText(text)
        if (w > room) p.textSize = size * room / w
        canvas.drawText(text, x, (keyH - p.ascent() - p.descent()) / 2f + y, p)
        return minOf(w, room)
    }

    /** Draw [glyph]'s strokes ([tribixbite.cleverkeys.theme.LookActionKeys.parts]) in a [box]-sized square at ([left], [top]). */
    private fun drawActionIcon(canvas: Canvas, glyph: tribixbite.cleverkeys.theme.ActionGlyph, left: Float, top: Float, box: Float, color: Int) =
        drawIconParts(canvas, tribixbite.cleverkeys.theme.LookActionKeys.parts(glyph), left, top, box, color)

    /** Draw icon [parts] (unit box, y down) into the [box]-sized square at ([left], [top]). */
    private fun drawIconParts(canvas: Canvas, parts: List<tribixbite.cleverkeys.theme.IconPart>, left: Float, top: Float, box: Float, color: Int) {
        val paint = _actionIconPaint
        // Round caps and joins, like the products' line icons.
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = color
        paint.strokeWidth = box * tribixbite.cleverkeys.theme.LookActionKeys.STROKE
        for (part in parts) when (part) {
            is tribixbite.cleverkeys.theme.IconPart.Circle -> {
                paint.style = Paint.Style.STROKE
                canvas.drawCircle(left + part.cx * box, top + part.cy * box, part.r * box, paint)
            }
            is tribixbite.cleverkeys.theme.IconPart.Path -> {
                val path = _actionIconPath
                path.rewind()
                part.points.forEachIndexed { i, (px, py) ->
                    if (i == 0) path.moveTo(left + px * box, top + py * box) else path.lineTo(left + px * box, top + py * box)
                }
                if (part.closed) path.close()
                paint.style = if (part.filled) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
                canvas.drawPath(path, paint)
            }
        }
    }

    /**
     * Draw a look's key-press preview for [kv] pressed at ([keyX], [keyY]) size [keyW] × [keyH]
     * with corner radius [keyR] ([tribixbite.cleverkeys.theme.LookPreviewPolicy.frame]: shape,
     * size and clamping inside the view; colours from [Theme.lookPopupColors]).
     */
    private fun drawKeyPreview(
        canvas: Canvas, preview: tribixbite.cleverkeys.theme.LookPreview, kv: KeyValue,
        keyX: Float, keyY: Float, keyW: Float, keyH: Float, keyR: Float, tc: Theme.Computed,
    ) {
        val colors = _theme.lookPopupColors ?: return
        val modifiedKv = modifyKey(kv, _mods) ?: return
        val f = tribixbite.cleverkeys.theme.LookPreviewPolicy.frame(
            preview, keyX, keyY, keyW, keyH, keyR, width.toFloat(), scaleTextSize(modifiedKv, true),
        )
        val fill = _previewFillPaint
        fill.color = colors.fill
        if (preview.shadow) {
            val dy = PREVIEW_SHADOW_DY_DP * _theme.density
            _previewShadowPaint.color = PREVIEW_SHADOW_COLOR
            _tmpRect.set(f.headLeft, f.headTop + dy, f.headRight, f.headBottom + dy)
            canvas.drawRoundRect(_tmpRect, f.headRadius, f.headRadius, _previewShadowPaint)
        }
        if (f.hasNeck) {
            _tmpRect.set(f.neckLeft, f.neckTop, f.neckRight, f.neckBottom)
            canvas.drawRoundRect(_tmpRect, f.neckRadius, f.neckRadius, fill)
        }
        _tmpRect.set(f.headLeft, f.headTop, f.headRight, f.headBottom)
        canvas.drawRoundRect(_tmpRect, f.headRadius, f.headRadius, fill)
        val p = tc.key.label_paint(modifiedKv.hasFlagsAny(KeyValue.FLAG_KEY_FONT), colors.label, f.labelSize)
        val label = modifiedKv.getString()
        canvas.drawText(label, f.labelCenterX, f.labelCenterY - (p.ascent() + p.descent()) / 2f, p)
    }

    /**
     * [snap] is the frame's captured configuration — see [onDraw]. [mainLabelW] is the key's
     * drawn main-label width, which bounds the W/E slots ([SubLabelSizing.maxWidth]); [radius]
     * the key's drawn corner radius (a look's corner hints keep clear of it).
     */
    private fun drawSubLabel(canvas: Canvas, kv: KeyValue, x: Float, y: Float, keyW: Float, keyH: Float, sub_index: Int, isKeyDown: Boolean, tc: Theme.Computed.Key, snap: ConfigSnapshot, mainLabelW: Float, radius: Float = tc.border_radius, bandScale: Float = 1f) {
        val a = LABEL_POSITION_H[sub_index]
        val v = LABEL_POSITION_V[sub_index]
        val p = subLabelPaint(kv, keyW, sub_index, isKeyDown, tc, snap, mainLabelW, radius) ?: return
        if (bandScale < 1f) p.textSize *= bandScale
        val label = _subLabelText
        val label_len = _subLabelLen
        val subPadding = _subLabelPadding
        var yPos = y
        var xPos = x

        yPos += when (v) {
            Vertical.CENTER -> (keyH - p.ascent() - p.descent()) / 2f
            Vertical.TOP -> subPadding - p.ascent()
            Vertical.BOTTOM -> keyH - subPadding - p.descent()
        }

        xPos += when (a) {
            Paint.Align.CENTER -> keyW / 2f
            Paint.Align.LEFT -> subPadding
            Paint.Align.RIGHT -> keyW - subPadding
        }

        canvas.drawText(label, 0, label_len, xPos, yPos, p)
    }

    /**
     * A look's legend for [k] ([tribixbite.cleverkeys.theme.LookKeyLegends.legendFor]): text or
     * a key-font icon at the top centre, in the hint colour at the hint size. Drawing only.
     */
    private fun drawLookKeyLegend(
        canvas: Canvas, k: KeyboardData.Key, legends: tribixbite.cleverkeys.theme.LookLegends,
        x: Float, y: Float, keyW: Float, tc: Theme.Computed.Key, snap: ConfigSnapshot,
    ) {
        val kv0 = k.keys[0] ?: return
        val mainChar = if (kv0.getKind() == KeyValue.Kind.Char) kv0.getChar() else null
        var hasSwipe = false
        var hasVoice = false
        for (i in 1..8) {
            val sub = k.keys[i] ?: continue
            hasSwipe = true
            if (sub.getKind() == KeyValue.Kind.Event) when (sub.getEvent()) {
                KeyValue.Event.SWITCH_VOICE_TYPING, KeyValue.Event.SWITCH_VOICE_TYPING_CHOOSER,
                KeyValue.Event.VOICE_INPUT -> hasVoice = true
                else -> Unit
            }
        }
        val legend = tribixbite.cleverkeys.theme.LookKeyLegends.legendFor(
            _theme.lookKeyLegends, legends, mainChar, hasVoiceSwipe = hasVoice, hasSwipe = hasSwipe,
        ) ?: return
        val glyph = legend.glyph
        val text = glyph?.fontChar?.toString() ?: legend.text ?: return
        val p = tc.sublabel_paint(glyph != null, _theme.subLabelColor, _subLabelSize, Paint.Align.CENTER)
        val padding = snap.keyPadding
        p.textSize = SubLabelSizing.fitToWidth(_subLabelSize, p.measureText(text), keyW - 2 * padding)
        canvas.drawText(text, x + keyW / 2f, y + padding - p.ascent(), p)
    }

    /** Outputs of [subLabelPaint] (main-thread draw path; fields avoid a per-label allocation). */
    private var _subLabelText: String = ""
    private var _subLabelLen = 0
    private var _subLabelPadding = 0f

    /**
     * The paint for sublabel slot [sub_index] at its individually fitted size, or null when the
     * modifiers hide the key. Also sets [_subLabelText], [_subLabelLen] and [_subLabelPadding].
     * Shared by [drawSubLabel] and the band measurement ([bandScale]) so both see the same size.
     */
    private fun subLabelPaint(kv: KeyValue, keyW: Float, sub_index: Int, isKeyDown: Boolean, tc: Theme.Computed.Key, snap: ConfigSnapshot, mainLabelW: Float, radius: Float): Paint? {
        val a = LABEL_POSITION_H[sub_index]
        val v = LABEL_POSITION_V[sub_index]
        val modifiedKv = modifyKey(kv, _mods) ?: return null
        // A look's hints: the base size comes from LookHintLayout (onMeasure), and corner slots
        // are inset clear of the rounded corner so they never clip on pills or large radii.
        val hintStyle = _theme.lookHintStyle
        // SubLabelSizing is shared with drawCustomSubLabel, KeyMagnifierView and the popover:
        // FLAG_SMALLER_FONT / colour-emoji scale, then shrink-to-fit the slot's width.
        val textSize = _subLabelSize * SubLabelSizing.scaleFor(modifiedKv)
        val p = tc.sublabel_paint(modifiedKv.hasFlagsAny(KeyValue.FLAG_KEY_FONT), cornerLabelColor(tc, labelColor(modifiedKv, isKeyDown, true)), textSize, a)
        val isCorner = v != Vertical.CENTER && a != Paint.Align.CENTER
        val subPadding = if (hintStyle != null && isCorner)
            tribixbite.cleverkeys.theme.LookHintLayout.cornerInset(snap.keyPadding, radius)
        else snap.keyPadding
        val label = modifiedKv.getString()
        var label_len = label.length
        // Limit the label of string keys to 3 characters
        if (label_len > 3 && modifiedKv.getKind() == KeyValue.Kind.String)
            label_len = 3
        p.textSize = SubLabelSizing.fitToBudget(
            textSize, p.measureText(label, 0, label_len), SubLabelSizing.maxWidth(keyW, subPadding, sub_index, mainLabelW))
        _subLabelText = label
        _subLabelLen = label_len
        _subLabelPadding = subPadding
        return p
    }

    /**
     * Shared shrink of one band of a key's sublabels ([SubLabelSizing.bandScale]): slots [left],
     * [centre], [right] (Keyboard2View numbering) as far as [drawnMask] draws them. 1 unless the
     * band has a centre label beside a corner (or two corners), so most keys measure nothing.
     */
    private fun bandScale(
        k: KeyboardData.Key, drawnMask: Int, left: Int, centre: Int, right: Int,
        keyW: Float, isKeyDown: Boolean, tc: Theme.Computed.Key, snap: ConfigSnapshot, mainLabelW: Float, radius: Float,
    ): Float {
        fun has(i: Int) = (drawnMask and (1 shl i)) != 0
        val count = (if (has(left)) 1 else 0) + (if (has(centre)) 1 else 0) + (if (has(right)) 1 else 0)
        if (count < 2) return 1f
        var cornerInset = snap.keyPadding
        fun width(i: Int): Float {
            if (!has(i)) return 0f
            val p = subLabelPaint(k.keys[i]!!, keyW, i, isKeyDown, tc, snap, mainLabelW, radius) ?: return 0f
            if (i != centre) cornerInset = _subLabelPadding
            return p.measureText(_subLabelText, 0, _subLabelLen)
        }
        val l = width(left)
        val c = width(centre)
        val r = width(right)
        return SubLabelSizing.bandScale(keyW, cornerInset, keyW * SubLabelSizing.SIDE_GAP_FRACTION, l, c, r)
    }

    /**
     * Rebuild [_keyCodeLowerCache] for the given layout. Called once per [setKeyboard] so the
     * per-frame [drawCustomMappings] path never re-derives the lowercased key code.
     *
     * Stores, per laid-out [KeyboardData.Key], its main key's lowercased identifier — but ONLY
     * when it is a valid custom-mapping candidate (non-empty and at most 4 chars, matching the
     * former inline guard). Non-candidates (null main key, empty, or too long / special keys) are
     * cached as the empty-string sentinel so the draw path can early-return without a lookup.
     */
    private fun rebuildKeyCodeLowerCache(kw: KeyboardData) {
        _keyCodeLowerCache.clear()
        for (row in kw.rows) {
            for (k in row.keys) {
                val code = k.keys[0]?.getString()?.lowercase() ?: ""
                // Empty or too long (likely a special key) → sentinel: not a candidate.
                _keyCodeLowerCache[k] = if (ShortSwipeCustomizationManager.isMappableKeyCode(code)) code else ""
            }
        }
    }

    /**
     * Draw custom short swipe mappings for a key.
     * Custom mappings are drawn with accent color to distinguish from built-in mappings.
     */
    private fun drawCustomMappings(
        canvas: Canvas,
        k: KeyboardData.Key,
        x: Float,
        y: Float,
        keyW: Float,
        keyH: Float,
        tc: Theme.Computed,
        /** The frame's captured configuration — see [onDraw]. */
        snap: ConfigSnapshot,
        /** The key's drawn main-label width — bounds the W/E slots. */
        mainLabelW: Float
    ) {
        // Get the pre-lowercased key identifier (cached per Key in setKeyboard) instead of
        // allocating a String via mainKey.getString().lowercase() every frame. Empty string is
        // the cached sentinel for "no eligible main key / not a custom-mapping candidate".
        val keyCode = _keyCodeLowerCache[k]
        if (keyCode.isNullOrEmpty()) return

        // Get custom mappings for this key (O(1), zero-alloc lookup)
        val customMappings = _shortSwipeManager.getMappingsForKey(keyCode)
        if (customMappings.isEmpty()) return

        // Use same color as default sublabels for visual consistency
        val sublabelColor = _theme.subLabelColor

        for ((direction, mapping) in customMappings) {
            val subIndex = directionToSubIndex(direction)
            if (subIndex < 1 || subIndex > 8) continue

            // Size parity with built-ins (v1.1.98, 2026-09-03, 2026-10-08): a mapping showing its
            // command's default label is sized exactly like that command's KeyValue on a layout
            // (FLAG_SMALLER_FONT, colour-emoji scale), whatever its typeface; typed labels are
            // plain text. SubLabelSizing caches the per-command lookup (draw path, per frame).
            drawCustomSubLabel(
                canvas,
                mapping.displayText,
                x, y, keyW, keyH,
                subIndex,
                sublabelColor,
                tc.key,
                snap,
                mapping.useKeyFont,
                SubLabelSizing.scaleFor(mapping),
                mainLabelW
            )
        }
    }

    /**
     * Convert SwipeDirection to sublabel index (1-8).
     * Layout: 1=NW, 2=NE, 3=SW, 4=SE, 5=W, 6=E, 7=N, 8=S.
     * Delegates to [SwipeDirection.subLabelIndex] — the same source the
     * default-sublabel suppression in [onDraw] reads, so the overlay and the
     * suppression can never disagree about which slot a mapping occupies (#171).
     */
    private fun directionToSubIndex(direction: SwipeDirection): Int = direction.subLabelIndex

    /**
     * Draw a custom sublabel with specific color (for custom short swipe mappings).
     * @param useKeyFont Whether to use the special keyboard icon font
     * @param sizeScale [SubLabelSizing.scaleFor] of the mapping — the size rule shared with
     *     layout sublabels ([drawSubLabel])
     * @param mainLabelW The key's drawn main-label width — bounds the W/E slots
     */
    private fun drawCustomSubLabel(
        canvas: Canvas,
        label: String,
        x: Float,
        y: Float,
        keyW: Float,
        keyH: Float,
        sub_index: Int,
        color: Int,
        tc_key: Theme.Computed.Key,
        /** The frame's captured configuration — see [onDraw]. */
        snap: ConfigSnapshot,
        useKeyFont: Boolean = false,
        sizeScale: Float = 1f,
        mainLabelW: Float = 0f
    ) {
        val a = LABEL_POSITION_H[sub_index]
        val v = LABEL_POSITION_V[sub_index]
        // Same base and factors as layout sublabels (drawSubLabel); useKeyFont only selects
        // the typeface, never the size.
        val textSize = _subLabelSize * sizeScale

        // Use the theme's sublabel_paint for consistent font selection
        val paint = tc_key.sublabel_paint(useKeyFont, cornerLabelColor(tc_key, color), textSize, a)

        val subPadding = snap.keyPadding
        // Limit label length for display, then keep it inside its slot (never over the main label)
        val displayLen = minOf(label.length, 4)
        paint.textSize = SubLabelSizing.fitToBudget(
            textSize, paint.measureText(label, 0, displayLen), SubLabelSizing.maxWidth(keyW, subPadding, sub_index, mainLabelW))
        var yPos = y
        var xPos = x

        yPos += when (v) {
            Vertical.CENTER -> (keyH - paint.ascent() - paint.descent()) / 2f
            Vertical.TOP -> subPadding - paint.ascent()
            Vertical.BOTTOM -> keyH - subPadding - paint.descent()
        }

        xPos += when (a) {
            Paint.Align.CENTER -> keyW / 2f
            Paint.Align.LEFT -> subPadding
            Paint.Align.RIGHT -> keyW - subPadding
        }

        canvas.drawText(label, 0, displayLen, xPos, yPos, paint)
    }

    private fun drawIndication(canvas: Canvas, k: KeyboardData.Key, x: Float, y: Float, keyW: Float, keyH: Float, tc: Theme.Computed) {
        if (k.indication.isNullOrEmpty())
            return
        val p = tc.indication_paint
        p.textSize = _subLabelSize
        canvas.drawText(k.indication, 0, k.indication.length,
            x + keyW / 2f, (keyH - p.ascent() - p.descent()) * 4 / 5 + y, p)
    }

    private fun scaleTextSize(k: KeyValue, main_label: Boolean): Float {
        val smaller = k.hasFlagsAny(KeyValue.FLAG_SMALLER_FONT)
        if (!main_label) return _subLabelSize * (if (smaller) tribixbite.cleverkeys.theme.LookLabelSizing.SMALLER_FONT else 1f)
        // A look may draw function-key TEXT ("!#1", "1/2", "ABC") larger (Samsung-style).
        return tribixbite.cleverkeys.theme.LookLabelSizing.mainLabelSize(
            _mainLabelSize, smaller, k.hasFlagsAny(KeyValue.FLAG_KEY_FONT), _functionLabelScale,
        )
    }

    fun getTheme(): Theme {
        return _theme
    }

    // ARC-084 (2026-08-29): the CGR prediction chain lived here — storeCGRPredictions /
    // clearCGRPredictions plus the two getters KeyboardDimensionsHelper polled. Nothing ever
    // CALLED the store, so `_cgrPredictions` was permanently empty and every consumer was
    // dead; only the blanket `-keep class ... {*;}` rule kept R8 from noticing, so it shipped
    // in every release while CLAUDE.md and ADR-011 state the project has no CGR. Swipe
    // predictions reach the bar through InputCoordinator.handlePredictionResults →
    // SuggestionHandler.handleSwipePredictionResults; there is no second path.
    // Pinned by DeadPlumbingDriftTest.

    companion object {
        /**
         * The width [setKeyboard] pre-computes the key width from: the view's own width once it
         * has been laid out, the display's only before the first layout.
         *
         * Minecraft landscape resize (Saga .83, 2026-12-19): Minecraft Bedrock's chat restarts
         * input on every character, and every restart calls [setKeyboard]. It used the display
         * width (2400 px) while [onMeasure] uses the view's (the Saga's landscape IME window
         * leaves out its 118 px camera cutout), and its [reset] draws at once while the layout
         * it requests lands a few frames later: for ~5 frames per character the key rows were
         * 118 px wider, left edge fixed, then snapped back. Where the view spans the display
         * (Pixel 8 Pro, cutout mode ALWAYS on API 35+) the two widths agree and nothing moved.
         */
        internal fun keyGeometryWidth(viewWidth: Int, displayWidth: Int): Int =
            if (viewWidth > 0) viewWidth else displayWidth

        private var _currentWhat = 0
        private val _tmpRect = RectF()
        /** Key-press preview paints (a look's), allocated once. */
        private val _previewFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val _previewShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        /**
         * A look's editor-action icon. Caps and joins are set where it is drawn, not here: this
         * companion initialises with the class, and the host tests' android stubs have no
         * `setStrokeCap` (a static-init call made 56 mock tests fail to load Keyboard2View).
         */
        private val _actionIconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        /** Lazy: the host tests' android stubs throw from `Path()`, and this companion initialises with the class. */
        private val _actionIconPath by lazy { android.graphics.Path() }
        /** Gboard-style preview elevation: a soft offset shadow. */
        private const val PREVIEW_SHADOW_DY_DP = 1.5f
        private const val PREVIEW_SHADOW_COLOR = 0x33000000

        /**
         * Audit H-8: whether a key cell has nothing to render — all nine slots null and
         * no indication string. Only the #77 pane loc-strip produces such cells (no
         * shipped layout has a key0-less cell); onDraw skips the key frame for them so
         * the stripped cell reads as empty space instead of a blank dead key.
         */
        @JvmStatic
        internal fun keyCellIsEmpty(key: KeyboardData.Key): Boolean =
            key.indication == null && key.keys.all { it == null }

        /**
         * Pointer id for accessibility ACTION_CLICK taps. `-2` is deliberately
         * distinct from real touch ids (>= 0) and the `-1` latched-pointer id
         * Pointers assigns when it latches, so it never collides with the
         * fake-pointer special cases. Pointers owns it: such a tap is no timed
         * tap, so it counts as a double tap at any delay (2026-11-23).
         */
        private const val A11Y_POINTER_ID = Pointers.ACCESSIBILITY_POINTER_ID

        /** Horizontal and vertical position of the 9 indexes. */
        val LABEL_POSITION_H = arrayOf(
            Paint.Align.CENTER, Paint.Align.LEFT, Paint.Align.RIGHT, Paint.Align.LEFT,
            Paint.Align.RIGHT, Paint.Align.LEFT, Paint.Align.RIGHT,
            Paint.Align.CENTER, Paint.Align.CENTER
        )

        val LABEL_POSITION_V = arrayOf(
            Vertical.CENTER, Vertical.TOP, Vertical.TOP, Vertical.BOTTOM,
            Vertical.BOTTOM, Vertical.CENTER, Vertical.CENTER, Vertical.TOP,
            Vertical.BOTTOM
        )
    }
}

/**
 * Pure policy behind the selection-driven text-action commands announced in v1.1.99
 * ("textAssist and replaceText actions now work — uses ACTION_PROCESS_TEXT intent instead of
 * unsupported context menu / shows app chooser / falls back gracefully if no text selected")
 * and v1.2.0 ("Show Text Menu selects the word at the cursor and triggers the native toolbar";
 * "Text Assist and Replace Text now show No text selected when no selection exists").
 *
 * Extracted from [Keyboard2View] verbatim so those shipped promises are pinnable off-device:
 * the surrounding methods reach `Intent`, `InputConnection` and `Window`, none of which are
 * constructible under the JVM test tiers (`android.jar` stubs throw `RuntimeException("Stub!")`),
 * but every *decision* they make — which intent action, which chooser title, whether the target
 * app may rewrite the selection, which message the user sees, and which characters form the word
 * under the cursor — is ordinary string and index arithmetic.
 */
internal object TextActionPolicy {

    /**
     * `android.content.Intent.ACTION_PROCESS_TEXT`, spelled out so this object stays
     * Android-free (same idiom as `clipboard.PrivateCopyIntentParser.ACTION_PROCESS_TEXT`).
     * `ReleaseClaimTextActionsTest` asserts it still equals the framework constant.
     */
    const val ACTION_PROCESS_TEXT = "android.intent.action.PROCESS_TEXT"

    /** MIME type advertised to the chooser; plain text is what an IME can offer. */
    const val MIME_TEXT_PLAIN = "text/plain"

    /**
     * The two selection-driven actions a short swipe can dispatch. User-visible text is carried
     * as string-resource ids (translated in all 21 locales) and resolved by the caller, so this
     * object stays Android-free.
     */
    enum class TextAction(
        /** Name used in the user-facing "no selection" message. */
        @androidx.annotation.StringRes val nameRes: Int,
        /** Title of the app chooser (v1.1.99: "Shows app chooser"). */
        @androidx.annotation.StringRes val chooserTitleRes: Int
    ) {
        ASSIST(R.string.text_action_assist_name, R.string.text_action_assist_chooser),
        REPLACE(R.string.text_action_replace_name, R.string.text_action_replace_chooser)
    }

    /**
     * The `ACTION_PROCESS_TEXT` dispatch for [selectedText], fully described as data.
     *
     * @property readOnly always `false`: the chosen app is allowed to hand back replacement
     *   text, which is what makes `replaceText` a replacement rather than a lookup.
     */
    data class ProcessTextRequest(
        val action: String,
        val mimeType: String,
        val text: String,
        val readOnly: Boolean,
        @androidx.annotation.StringRes val chooserTitleRes: Int
    )

    fun processTextRequest(selectedText: String, action: TextAction): ProcessTextRequest =
        ProcessTextRequest(
            action = ACTION_PROCESS_TEXT,
            mimeType = MIME_TEXT_PLAIN,
            text = selectedText,
            readOnly = false,
            chooserTitleRes = action.chooserTitleRes
        )

    /**
     * v1.2.0: shown in the suggestion bar when the action fires with nothing selected.
     * [getString] resolves a string resource with format args (`Context::getString` on device,
     * a map in tests): the message is [R.string.text_action_no_selection] naming the action.
     */
    fun noTextSelectedMessage(
        action: TextAction,
        getString: (id: Int, args: Array<out Any>) -> String
    ): String = getString(R.string.text_action_no_selection, arrayOf(getString(action.nameRes, emptyArray())))

    /**
     * How far either side of the cursor the word under it extends.
     *
     * @property backward characters BEFORE the cursor that belong to the word.
     * @property forward characters AFTER the cursor that belong to the word.
     */
    data class WordSpan(val backward: Int, val forward: Int) {
        /** No word touches the cursor — the caller reports "No word at cursor". */
        val isEmpty: Boolean get() = backward == 0 && forward == 0
    }

    /**
     * The word touching the cursor, given the text on either side of it.
     *
     * A word character is a letter, a digit, or an apostrophe — the apostrophe is included so
     * `don't` and `qu'est` select whole rather than splitting at the elision mark — or a Persian
     * half-space between Arabic-script letters ([WordChars]; `می‌شود` selects whole, and a
     * half-space just typed before the cursor stays with its word), or an Indic vowel sign or
     * virama on its letter (`আমি`, `किताब` select whole), or a ZWJ inside a Bengali word
     * (`র‍্যাব` selects whole; a ZWJ just typed before the cursor stays with its word).
     */
    fun wordAtCursor(textBefore: String, textAfter: String): WordSpan {
        var startOffset = textBefore.length
        for (i in textBefore.lastIndex downTo 0) {
            val c = textBefore[i]
            val inWord = when (c) {
                WordChars.ZWNJ -> WordChars.isZwnjWordCharBeforeCursor(textBefore, i, textAfter)
                WordChars.ZWJ -> WordChars.isZwjWordCharBeforeCursor(textBefore, i, textAfter)
                else -> isWordChar(c) || WordChars.isAttachedSpellingMarkAt(textBefore, i)
            }
            if (!inWord) break
            startOffset = i
        }

        var endOffset = 0
        for (i in textAfter.indices) {
            val c = textAfter[i]
            val inWord = when (c) {
                WordChars.ZWNJ -> WordChars.isZwnjWordCharAfterCursor(textAfter, i, textBefore)
                WordChars.ZWJ -> WordChars.isZwjWordCharAfterCursor(textAfter, i, textBefore)
                else -> isWordChar(c) || WordChars.isSpellingMarkWordCharAfterCursor(textAfter, i, textBefore)
            }
            if (!inWord) break
            endOffset = i + 1
        }

        return WordSpan(backward = textBefore.length - startOffset, forward = endOffset)
    }

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '\''
}

/**
 * Pure decision table for the navigation-bar appearance, published as
 * "Nav bar icons on Android 8-9 light themes (#1116)" in v1.2.6 and v1.2.8.
 *
 * The bug: an IME window that draws behind the system bars with a TRANSPARENT nav-bar colour
 * leaves a light theme rendering white icons on a white background. API 29+ fixes itself
 * (contrast enforcement off + `isAppearanceLightNavigationBars`), but API 26-28 has only the
 * legacy `SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR` bit, and below API 26 not even that — so on
 * 8.0-9.0 the window must fall back to the theme's own nav-bar colour AND ask for dark icons.
 *
 * Extracted from `Keyboard2View.refresh_navigation_bar`, which cannot run off-device
 * (`Window`, `decorView`, `systemUiVisibility`).
 */
internal object NavBarAppearance {

    /**
     * @property useThemeNavBarColor paint the nav bar with the theme colour instead of
     *   `Color.TRANSPARENT`.
     * @property legacyLightNavBarFlag `true` set `SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR` (dark
     *   icons), `false` clear it (light icons), `null` leave the legacy flags alone — either
     *   the flag does not exist yet (< API 26) or the insets controller owns the decision
     *   (>= API 29).
     * @property disableContrastEnforcement turn off the framework's scrim (API 29+).
     * @property useInsetsController drive the appearance through `WindowInsetsController`
     *   (API 30+).
     */
    data class Decision(
        val useThemeNavBarColor: Boolean,
        val legacyLightNavBarFlag: Boolean?,
        val disableContrastEnforcement: Boolean,
        val useInsetsController: Boolean
    )

    /** First API level with `SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR` (Android 8.0 Oreo). */
    const val FIRST_LEGACY_LIGHT_NAV_BAR_API = 26

    /** First API level that handles nav-bar contrast itself (Android 10). */
    const val FIRST_SELF_CONTRASTING_API = 29

    /** First API level with `WindowInsetsController` (Android 11). */
    const val FIRST_INSETS_CONTROLLER_API = 30

    fun decide(sdkInt: Int, isLightNavBar: Boolean): Decision {
        val legacyEra = sdkInt in FIRST_LEGACY_LIGHT_NAV_BAR_API until FIRST_SELF_CONTRASTING_API
        val useThemeColor = sdkInt < FIRST_SELF_CONTRASTING_API && isLightNavBar
        return Decision(
            useThemeNavBarColor = useThemeColor,
            legacyLightNavBarFlag = when {
                // #1116: light theme on 8.0-9.0 — theme-coloured bar plus DARK icons.
                useThemeColor && sdkInt >= FIRST_LEGACY_LIGHT_NAV_BAR_API -> true
                // Transparent bar on 8.0-9.0 — make sure a stale light flag is cleared.
                !useThemeColor && legacyEra -> false
                else -> null
            },
            disableContrastEnforcement = sdkInt >= FIRST_SELF_CONTRASTING_API,
            useInsetsController = sdkInt >= FIRST_INSETS_CONTROLLER_API
        )
    }
}

/**
 * `View.setRequestedFrameRate` (Android 15, API 35) through reflection: this build compiles
 * against API 34. The method is public SDK API, not a hidden one; below API 35 it is absent and
 * the vote is a no-op.
 */
// TODO: call View.setRequestedFrameRate directly once compileSdk is 35 or higher.
private object FrameRateVote {
    /** `View.REQUESTED_FRAME_RATE_CATEGORY_LOW`: content that updates slowly. */
    const val LOW = -2f

    /** `View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT`: the system decides. */
    const val DEFAULT = Float.NaN

    private val setter: java.lang.reflect.Method? by lazy {
        if (VERSION.SDK_INT < 35) null
        else runCatching { View::class.java.getMethod("setRequestedFrameRate", Float::class.javaPrimitiveType) }.getOrNull()
    }

    fun set(view: View, rate: Float) {
        val m = setter ?: return
        runCatching { m.invoke(view, rate) }
    }
}
