package tribixbite.cleverkeys

import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.graphics.drawable.ColorDrawable
import android.graphics.Color

/**
 * Utility functions for managing IME window and view layout parameters.
 *
 * This object centralizes logic for:
 * - Window layout height management
 * - View layout height management
 * - View gravity management (LinearLayout and FrameLayout)
 * - Edge-to-edge display configuration (API 35+)
 * - Fullscreen mode layout adjustments
 *
 * Responsibilities:
 * - Update window layout parameters dynamically
 * - Handle display cutout modes for modern Android versions
 * - Manage input area positioning and sizing
 * - Apply gravity to view layouts
 *
 * NOT included (remains in CleverKeysService):
 * - InputMethodService window access (getWindow())
 * - Fullscreen mode detection (isFullscreenMode())
 * - Edge-to-edge configuration policy decisions
 *
 * This utility is extracted from CleverKeysService.java for better code organization,
 * testability, and to demonstrate Kotlin usage (v1.32.375).
 *
 * @since v1.32.375
 */

/**
 * One system-bar inset read. Left/right/bottom only — the IME window never fits the top
 * (status-bar) inset, so it is deliberately absent rather than carried and ignored.
 */
data class SystemBarInsets(val left: Int, val right: Int, val bottom: Int)

/**
 * The display size the keyboard's percentage settings (height, margins) are measured against.
 *
 * Not `Resources.displayMetrics`: on Android 15+ an IME service targeting SDK 34 reads the FULL
 * display height there when it is created and the height WITHOUT the navigation bar (and on some
 * devices the status bar) after its first configuration change, so a night-mode switch or a
 * rotation and back left every row shorter (emulator.wtf API 36: 2400 → 2337 px; Pixel 8 Pro
 * row pitch 151 → 137 px, 2026-10-27). The maximum window bounds do not depend on that
 * compatibility path, follow the rotation and the fold state, and are the same at every refresh.
 */
data class ScreenSize(val width: Int, val height: Int) {
    companion object {
        /**
         * The current display's full bounds through [context]'s WindowManager (a UI context: the
         * IME service, an activity), or null when unavailable; callers then fall back to
         * `Resources.displayMetrics`.
         */
        @JvmStatic
        fun of(context: android.content.Context): ScreenSize? = try {
            val wm = context.getSystemService(WindowManager::class.java)
            if (wm == null) {
                null
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                wm.maximumWindowMetrics.bounds.let { ScreenSize(it.width(), it.height()) }
            } else {
                val dm = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(dm)
                ScreenSize(dm.widthPixels, dm.heightPixels)
            }
        } catch (e: RuntimeException) {
            null
        }?.takeIf { it.width > 0 && it.height > 0 }
    }
}

object WindowLayoutUtils {

    /**
     * Updates the height of a window's layout parameters if different from current value.
     *
     * @param window The window to update
     * @param layoutHeight The desired height (e.g., MATCH_PARENT, WRAP_CONTENT, or specific dp)
     */
    @JvmStatic
    fun updateLayoutHeightOf(window: Window, layoutHeight: Int) {
        val params = window.attributes
        if (params != null && params.height != layoutHeight) {
            params.height = layoutHeight
            window.attributes = params
        }
    }

    /**
     * Updates the height of a view's layout parameters if different from current value.
     *
     * @param view The view to update
     * @param layoutHeight The desired height (e.g., MATCH_PARENT, WRAP_CONTENT, or specific dp)
     */
    @JvmStatic
    fun updateLayoutHeightOf(view: View, layoutHeight: Int) {
        val params = view.layoutParams
        if (params != null && params.height != layoutHeight) {
            params.height = layoutHeight
            view.layoutParams = params
        }
    }

    /**
     * Updates the gravity of a view's layout parameters if different from current value.
     * Supports LinearLayout.LayoutParams and FrameLayout.LayoutParams.
     *
     * @param view The view to update
     * @param layoutGravity The desired gravity (e.g., Gravity.BOTTOM, Gravity.CENTER)
     */
    @JvmStatic
    fun updateLayoutGravityOf(view: View, layoutGravity: Int) {
        when (val lp = view.layoutParams) {
            is LinearLayout.LayoutParams -> {
                if (lp.gravity != layoutGravity) {
                    lp.gravity = layoutGravity
                    view.layoutParams = lp
                }
            }
            is FrameLayout.LayoutParams -> {
                if (lp.gravity != layoutGravity) {
                    lp.gravity = layoutGravity
                    view.layoutParams = lp
                }
            }
        }
    }

    /**
     * Configures window for edge-to-edge display.
     * Sets display cutout mode and allows drawing behind system bars.
     *
     * Extended to support API 29+ to fix white bar issues on OEM devices.
     * Previously only applied on API 35+, but this caused visual artifacts
     * on some OEM devices with API 29-34.
     *
     * @param window The window to configure
     */
    @JvmStatic
    @Suppress("DEPRECATION")
    fun configureEdgeToEdge(window: Window) {
        // Every branch that mutates the LayoutParams must write them back via
        // Window.setAttributes: getAttributes() returns the live params object,
        // and in-place mutation only reaches the WindowManager when the window
        // is FIRST added. On an already-showing IME window the write-back is
        // what dispatches onWindowAttributesChanged → ViewRootImpl relayout —
        // without it, the per-onStartInputView re-application of cutout mode +
        // fitInsetsTypes(0) silently no-ops, so a system-side reset was never
        // repaired until window recreation (issue #167, Android 15 nav-bar meld).

        // API 35+: Full edge-to-edge support
        if (Build.VERSION.SDK_INT >= 35) {
            val wattrs = window.attributes
            wattrs.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            // Allow drawing behind system bars
            wattrs.setFitInsetsTypes(0)
            window.attributes = wattrs
            window.setDecorFitsSystemWindows(false)
        }
        // API 30-34: Basic edge-to-edge support to avoid OEM scrim issues
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wattrs = window.attributes
            wattrs.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = wattrs
            window.setDecorFitsSystemWindows(false)
        }
        // API 29: Limited edge-to-edge support
        else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val wattrs = window.attributes
            wattrs.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = wattrs
        }

        // Clear any background on the decor view and window that might cause white bar
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.decorView.setBackgroundColor(Color.TRANSPARENT)
    }

    /**
     * The ONE API ladder for reading system-bar insets out of a [WindowInsets] (#167
     * residual). Keyboard2View previously kept two hand-rolled copies that disagreed on
     * API 30+ — its onApplyWindowInsets read `systemBars() | displayCutout()` while its
     * onMeasure recovery read `systemBars()` only, so a recovered value could differ from
     * the value the real dispatch later served. Both sites now delegate here.
     *
     * - API 30+: `getInsets(systemBars | displayCutout)` — the cutout term matters because
     *   the window opts into `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` on 35+ (see
     *   [configureEdgeToEdge]) and must keep keys out of the notch in landscape.
     * - API 29: `systemWindowInsets` (deprecated but the only aggregate on Q).
     * - API 24-28: the per-side deprecated getters (`getSystemWindowInsets()` unavailable).
     */
    // Samsung gesture navigation with the gesture hint off (final Fable audit M1, 2026-11-28;
    // resolved 2026-12-01): the bar is hidden until a keyboard shows, then the system shows a
    // 126 px bar with the hide-keyboard button and gives the IME window that height as its
    // navigationBars() inset (visible; the app's own navigation bar source stays 0 px tall, and
    // mandatorySystemGestures() is 52 px). systemBars() is therefore the right inset here too:
    // the keys belong above that bar. What put the bottom row at the screen edge was the window's
    // height, sized before the inset arrived; see WindowHeightRefit.onInsetsChanged.
    @JvmStatic
    fun readSystemBarInsets(wi: WindowInsets): SystemBarInsets {
        if (Build.VERSION.SDK_INT >= 30) {
            val insets = wi.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            return SystemBarInsets(insets.left, insets.right, insets.bottom)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            val insets = wi.systemWindowInsets
            return SystemBarInsets(insets.left, insets.right, insets.bottom)
        }
        @Suppress("DEPRECATION")
        return SystemBarInsets(
            wi.systemWindowInsetLeft,
            wi.systemWindowInsetRight,
            wi.systemWindowInsetBottom
        )
    }

    /**
     * The bottom inset of a window that may be no taller than the navigation bar: the minimized
     * bar (78 px on the Note10+, the system's bar 126 px). `InsetsSource.calculateInsets` (API 30+)
     * tests the shared TOP edge first, so a window lying wholly inside the bar gets its whole height
     * as a top inset and bottom 0; the minimized bar then never grew out of it and took no taps
     * (Note10+, turned back to portrait, 2026-12-26). The input window never touches the status bar,
     * so a top inset without a bottom one is that case. It is only the covered part of the bar: a
     * window grown by it reaches out of the bar, and the next inset is the real bottom one.
     */
    @JvmStatic
    fun readShortWindowBottomInset(wi: WindowInsets): Int {
        val bottom = readSystemBarInsets(wi).bottom
        if (bottom > 0 || Build.VERSION.SDK_INT < 30) return bottom
        return wi.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).top
    }

    /**
     * Keep a content pane's controls (clipboard, emoji, GIF) out of the side system bars and
     * the display cutout, the same left/right insets [readSystemBarInsets] gives the keys.
     *
     * The IME window lays out under the cutout (`LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` on 35+,
     * SHORT_EDGES below), and Keyboard2View turns those insets into key margins, but the panes
     * filled the full width. On the Saga in landscape the clipboard editor's cancel and delete
     * buttons then sat under the camera cutout at the right edge, where a systemui
     * ScreenDecorOverlay window owns a touchable square: taps there never reached the keyboard
     * (2026-10-26). The pane keeps its background edge to edge and pads its content instead.
     *
     * Top and bottom keep the pane's own padding (the keyboard below owns the bottom inset),
     * and the insets pass on unconsumed. The pane's own padding is stored under
     * `R.id.pane_base_padding` on first install, so the cached clipboard pane, re-added on
     * every open, never accumulates padding.
     */
    @JvmStatic
    fun keepPaneClearOfSideInsets(pane: View) {
        val base = pane.getTag(R.id.pane_base_padding) as? IntArray
            ?: intArrayOf(pane.paddingLeft, pane.paddingTop, pane.paddingRight, pane.paddingBottom)
                .also { pane.setTag(R.id.pane_base_padding, it) }
        pane.setOnApplyWindowInsetsListener { v, insets ->
            val side = readSystemBarInsets(insets)
            v.setPadding(base[0] + side.left, base[1], base[2] + side.right, base[3])
            insets
        }
        // A pane added after the window's last inset dispatch would otherwise wait for the next one.
        pane.requestApplyInsets()
    }

    /**
     * Configuration/navigation-mode change re-derivation (#167 residual — the staleness
     * half). A nav-mode switch (3-button bar → gesture pill) or rotation can change the
     * system-bar insets while the IME window survives; a cached inset with only
     * `== 0`-guarded recoveries then serves the stale bottom value (last keyboard row
     * melded into, or floating above, the nav bar) until full window recreation.
     *
     * This helper takes no cached value at all — it re-derives from the live root window
     * so a stale cache structurally cannot be served — and ALWAYS follows up with
     * [View.requestApplyInsets]: `rootWindowInsets` can itself lag mid-configuration-change,
     * and the fresh dispatch through onApplyWindowInsets is the authoritative corrector.
     *
     * @return the synchronously re-derived insets, or null when none are readable yet
     *         (detached root / pre-API-23) — the requested dispatch covers that case.
     */
    @JvmStatic
    fun refreshSystemBarInsets(view: View): SystemBarInsets? {
        val fresh = if (Build.VERSION.SDK_INT >= 23) {
            view.rootWindowInsets?.let { readSystemBarInsets(it) }
        } else {
            null
        }
        view.requestApplyInsets()
        return fresh
    }

    /**
     * Updates soft input window layout parameters for IME.
     * Configures edge-to-edge display, window height, input area height, and gravity.
     *
     * @param window The IME window
     * @param inputArea The input area view (typically found via android.R.id.inputArea)
     * @param isFullscreen Whether the IME is in fullscreen mode
     */
    @JvmStatic
    @Suppress("DEPRECATION")
    fun updateSoftInputWindowLayoutParams(
        window: Window,
        inputArea: View,
        isFullscreen: Boolean
    ) {
        // Configure edge-to-edge for API 35+
        configureEdgeToEdge(window)

        // Set window to WRAP_CONTENT to avoid white bar artifacts during animation
        // MATCH_PARENT causes the window to be full screen, exposing empty space
        updateLayoutHeightOf(window, ViewGroup.LayoutParams.WRAP_CONTENT)

        // Set input area parent height based on fullscreen mode
        val inputAreaParent = inputArea.parent as? View
        inputAreaParent?.let {
            val height = if (isFullscreen) {
                ViewGroup.LayoutParams.MATCH_PARENT
            } else {
                ViewGroup.LayoutParams.WRAP_CONTENT
            }
            updateLayoutHeightOf(it, height)
            updateLayoutGravityOf(it, Gravity.BOTTOM)
            // Clear any background that might cause white bar on OEM devices
            it.setBackgroundColor(Color.TRANSPARENT)
        }

        // Also clear inputArea background
        inputArea.setBackgroundColor(Color.TRANSPARENT)
    }
}
