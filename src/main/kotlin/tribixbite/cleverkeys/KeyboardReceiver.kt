package tribixbite.cleverkeys

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.view.ViewCompat
import tribixbite.cleverkeys.gif.Gif
import tribixbite.cleverkeys.gif.GifAssetManager
import tribixbite.cleverkeys.gif.GifInsertPolicy
import tribixbite.cleverkeys.gif.GifMediaCommit
import tribixbite.cleverkeys.minimize.MinimizedStyle
import tribixbite.cleverkeys.gif.GifGridManager
import tribixbite.cleverkeys.gif.GifGroupButtonsBar
import tribixbite.cleverkeys.clipboard.ClipboardEditCaret

/**
 * Handles keyboard events and state changes for CleverKeysService.
 *
 * This class centralizes logic for:
 * - Keyboard event handling (special keys, layout switching)
 * - View state management (shift, compose, selection)
 * - Layout switching (text, numeric, emoji, clipboard)
 * - Input method switching
 * - Clipboard and emoji pane management
 *
 * Responsibilities:
 * - Handle special key events (CONFIG, SWITCH_TEXT, SWITCH_NUMERIC, etc.)
 * - Manage keyboard view state updates
 * - Coordinate with managers for layout, clipboard, and input operations
 * - Bridge between KeyEventHandler and CleverKeysService
 *
 * NOT included (remains in CleverKeysService):
 * - InputMethodService lifecycle methods
 * - Manager initialization
 * - Configuration management
 *
 * This class is extracted from CleverKeysService.java for better separation of concerns
 * and testability (v1.32.368).
 */
class KeyboardReceiver(
    private val context: Context,
    private val keyboard2: CleverKeysService,
    private val keyboardViewProvider: () -> Keyboard2View,
    private val layoutManager: LayoutManager,
    private val clipboardManager: ClipboardManager,
    private val contextTracker: PredictionContextTracker,
    private val inputCoordinator: InputCoordinator,
    private val subtypeManager: SubtypeManager,
    private val handler: Handler
) : KeyEventHandler.IReceiver {

    /**
     * Audit A-2: the view is LATE-BOUND. `onThemeChanged` (and the stale-theme branch of
     * `onStartInputView`) replace the service's `_keyboardView` with a freshly inflated view;
     * a constructor-captured `Keyboard2View` val would keep dispatching layout switches and
     * shift-state updates to the detached OLD view for the rest of the process lifetime.
     * Resolving through the provider on every access guarantees calls land on the live view.
     * Pinned by [KeyboardViewLateBindingDriftTest].
     */
    private val keyboardView: Keyboard2View get() = keyboardViewProvider()

    // View references
    private var emojiPane: ViewGroup? = null
    private var contentPaneContainer: android.widget.FrameLayout? = null
    private var topPane: android.widget.FrameLayout? = null
    private var scrollView: android.widget.HorizontalScrollView? = null
    private var suggestionBarHeight: Int = 0
    private var contentPaneHeight: Int = 0

    /**
     * The tallest an open pane may be on this screen with this keyboard (N1, r41 2026-11-30;
     * [RotationHeightClamp.paneHeightCap], set by the service after each shown layout); 0 = none.
     */
    private var paneHeightCap: Int = 0

    // Track if content pane is showing (to reset on keyboard hide)
    private var isContentPaneShowing: Boolean = false

    /** Autofill chips are on the suggestion bar ([setInlineChipsShowing]). */
    private var inlineChipsShowing: Boolean = false

    /** The bar shows something that must be seen over an open pane ([setBarOverlayActive]). */
    private var barOverlayActive: Boolean = false

    /** The open pane's container is out of layout for a rotation ([suspendOpenPaneLayout]). */
    private var paneLayoutSuspended: Boolean = false

    // Track which pane is currently visible for toggle behavior
    private var currentPaneType: PaneType = PaneType.NONE

    private enum class PaneType { NONE, EMOJI, CLIPBOARD, GIF }

    // #41: Emoji search manager (uses suggestion bar for status display)
    private var emojiSearchManager: EmojiSearchManager? = null

    // GIF search: reference to search EditText for key routing
    private var gifSearchInput: EditText? = null
    // GIF search active flag — like EmojiSearchManager.searchActive / ClipboardManager.searchMode
    private var gifSearchActive: Boolean = false

    /**
     * The open GIF pane's grid, owned here so the pane's close can destroy it (Android 17 memory
     * plan §5 P3, test B4). Each grid builds its own `GifThumbnailLoader` with a 32 MB bitmap cache
     * and a coroutine scope; before this field `GifGridManager.destroy()` had no caller, so every
     * opening of the pane left the previous grid's loader, scope and cached thumbnails for the
     * garbage collector to find, if anything stopped referencing them.
     */
    private var gifGrid: GifGridManager? = null

    /** The long-press menu of a GIF ([showGifPopup]), a window of its own: the pane's close ends it. */
    private var gifPopup: PopupWindow? = null

    /**
     * Sets references to views for content pane management.
     *
     * @param emojiPane Emoji pane view
     * @param contentPaneContainer Container for emoji/clipboard panes
     * @param topPane The FrameLayout that holds either scrollView or contentPaneContainer
     * @param scrollView The HorizontalScrollView containing suggestion bar
     * @param suggestionBarHeight Height of suggestion bar in pixels
     * @param contentPaneHeight Height of content pane in pixels
     */
    fun setViewReferences(
        emojiPane: ViewGroup?,
        contentPaneContainer: android.widget.FrameLayout?,
        topPane: android.widget.FrameLayout? = null,
        scrollView: android.widget.HorizontalScrollView? = null,
        suggestionBarHeight: Int = 0,
        contentPaneHeight: Int = 0
    ) {
        this.emojiPane = emojiPane
        this.contentPaneContainer = contentPaneContainer
        this.topPane = topPane
        this.scrollView = scrollView
        this.suggestionBarHeight = suggestionBarHeight
        val previousPaneHeight = effectivePaneHeight()
        this.contentPaneHeight = contentPaneHeight
        val paneHeight = effectivePaneHeight()
        // A rotation restarts the input view (InputMethodService.resetStateForNewConfiguration
        // -> onStartInputView) WITHOUT onFinishInputView, so an open pane stays open and this
        // call brings the new orientation's height. Without the resize a pane opened in
        // portrait kept its portrait height in landscape (the keyboard's bottom row pushed
        // off screen) and one opened in landscape stayed short in portrait (maintainer
        // report, Pixel 8 Pro repro 2026-11-18).
        if (isContentPaneShowing && paneHeight > 0 && paneHeight != previousPaneHeight) {
            resizeOpenPane(paneHeight)
        }

        // Set up clipboard close button callback to trigger SWITCH_BACK_CLIPBOARD event
        clipboardManager.setOnCloseCallback {
            handle_event_key(KeyValue.Event.SWITCH_BACK_CLIPBOARD)
        }
        // The search box or an entry edit now owns typing: not with the app's auto-capitalisation
        // Shift (r37, Saga .83 / Note10+: `clip` + `x` typed `clipX` after a rotation).
        clipboardManager.setOnInlineFieldOpened { keyboard2.onInlineFieldOpened() }
    }

    /**
     * The pane height to open or resize to: the setting's height for this screen, under
     * [paneHeightCap] when the keyboard leaves less ([RotationHeightClamp.effectivePaneHeight]).
     */
    fun effectivePaneHeight(): Int = RotationHeightClamp.effectivePaneHeight(contentPaneHeight, paneHeightCap)

    /**
     * The service's pane cap after a shown layout (N1): an open pane taller than it (or one
     * that was cut and may now be taller again) is resized at once. Main thread, outside layout.
     */
    fun setPaneHeightCap(cap: Int) {
        val before = effectivePaneHeight()
        paneHeightCap = cap.coerceAtLeast(0)
        val after = effectivePaneHeight()
        if (isContentPaneShowing && after > 0 && after != before) resizeOpenPane(after)
    }

    /**
     * A rotation: the cap belonged to the old screen. Dropped without a resize; the restart's
     * [setViewReferences] brings the new orientation's height and the next shown layout a new cap.
     */
    fun clearPaneHeightCap() {
        paneHeightCap = 0
    }

    /**
     * A rotation's clamped layout (N1 residual, r42 2026-12-01): the window still holds the old
     * orientation's views, and laying the open pane out again at the new width was the slow part
     * of that layout for the emoji grid (Saga .83: its clamped draws reached 40-48 ms, the
     * clipboard's 16-30 ms; the two slowest were two of its three blurred pages). The container
     * leaves the layout (GONE, so neither measured nor drawn) until [resumeOpenPaneLayout]; the
     * pane stays open and keeps its state.
     */
    fun suspendOpenPaneLayout() {
        if (!isContentPaneShowing) return
        val content = contentPaneContainer ?: return
        content.visibility = View.GONE
        paneLayoutSuspended = true
    }

    /** Puts a pane [suspendOpenPaneLayout] took out back in the layout; a no-op otherwise. */
    fun resumeOpenPaneLayout() {
        if (!paneLayoutSuspended) return
        paneLayoutSuspended = false
        contentPaneContainer?.visibility = View.VISIBLE
    }

    /**
     * Give the open pane (every child of [contentPaneContainer], each sized with an explicit
     * height by its opener) and [topPane] the new [height].
     */
    private fun resizeOpenPane(height: Int) {
        val top = topPane ?: return
        val content = contentPaneContainer ?: return
        val scroll = scrollView ?: return
        for (i in 0 until content.childCount) {
            content.getChildAt(i)?.layoutParams = paneLayoutParams(height)
        }
        SuggestionBarPane.switchToContentPaneMode(top, content, scroll, height)
        if (barOverlayActive) layOutBarOverlay()
    }

    /**
     * The suggestion bar shows a message or the voice indicator ([SuggestionBar.isShowingOverlayContent]),
     * or no longer does. An open pane takes the bar's place, so both were invisible there, and
     * with the indicator the only way to stop or cancel a dictation (audit 2026-12-24, M-22): the
     * bar comes back as the first row of the pane's area, whose height stays, until it is over.
     * With no pane open, a strip collapsed for predictions off opens until then, as for autofill
     * chips ([setInlineChipsShowing]).
     */
    fun setBarOverlayActive(active: Boolean) {
        if (barOverlayActive == active) return
        barOverlayActive = active
        if (isContentPaneShowing) layOutBarOverlay() else layOutRestingStrip()
    }

    /** Share the open pane's area between the bar, while [barOverlayActive], and the pane. */
    private fun layOutBarOverlay() {
        val top = topPane ?: return
        val content = contentPaneContainer ?: return
        val scroll = scrollView ?: return
        val barHeight = if (barOverlayActive) SuggestionBarPane.stripHeightPx(context) else 0
        val paneHeight = SuggestionBarPane.setContentPaneBarOverlay(top, content, scroll, effectivePaneHeight(), barHeight)
        for (i in 0 until content.childCount) content.getChildAt(i)?.layoutParams = paneLayoutParams(paneHeight)
    }

    /**
     * Show content pane and hide suggestion bar.
     * Uses simple view swapping in topPane.
     */
    private fun showContentPane() {
        val top = topPane ?: return
        val content = contentPaneContainer ?: return
        val scroll = scrollView ?: return

        // A pane opened while a rotation had the container out of layout is shown, not hidden.
        resumeOpenPaneLayout()
        SuggestionBarPane.switchToContentPaneMode(top, content, scroll, effectivePaneHeight())
        isContentPaneShowing = true
        if (barOverlayActive) layOutBarOverlay()
    }

    /**
     * Hide content pane and show suggestion bar.
     * Uses simple view swapping in topPane.
     */
    private fun hideContentPane() {
        // CRITICAL: Always reset state flag, even if views are null
        // Otherwise toggle logic will think pane is still showing
        isContentPaneShowing = false

        val top = topPane
        val content = contentPaneContainer
        val scroll = scrollView

        if (top == null || content == null || scroll == null) {
            return
        }

        SuggestionBarPane.switchToSuggestionBarMode(top, content, scroll, restingStripHeight())
        // The container stays for the keyboard's life; the pane need not (each opening hosts anew).
        content.removeAllViews()
    }

    /**
     * The strip's height with no pane open: [suggestionBarHeight], which is 0 with predictions and
     * swipe typing off (#148), or the full strip while autofill chips, a message or the voice
     * indicator are on it.
     */
    private fun restingStripHeight(): Int =
        if (suggestionBarHeight == 0 && (inlineChipsShowing || barOverlayActive)) SuggestionBarPane.stripHeightPx(context)
        else suggestionBarHeight

    /**
     * Autofill chips appeared on the suggestion bar or left it. With predictions and swipe typing
     * off the strip is collapsed, and the chips were laid out in 0 px (audit 2026-12-24, H-8): it
     * opens for them and collapses after them. An open pane keeps [topPane]; its close
     * ([hideContentPane]) reads the same height.
     */
    fun setInlineChipsShowing(showing: Boolean) {
        if (inlineChipsShowing == showing) return
        inlineChipsShowing = showing
        layOutRestingStrip()
    }

    /** Opens or collapses the strip that rests at 0 px ([restingStripHeight]); no-op with predictions on or a pane open. */
    private fun layOutRestingStrip() {
        if (suggestionBarHeight != 0 || isContentPaneShowing) return
        val top = topPane ?: return
        val content = contentPaneContainer ?: return
        val scroll = scrollView ?: return
        SuggestionBarPane.switchToSuggestionBarMode(top, content, scroll, restingStripHeight())
    }

    /**
     * The event that opens the content pane showing now, or null when none is. The service
     * keeps it across a rotation the app's relaunch hides ([RotationShowGuard]): the hide runs
     * [resetContentPaneState], so the pane is reopened with this when the keyboard comes back.
     */
    fun openPaneEvent(): KeyValue.Event? {
        if (!isContentPaneShowing) return null
        return when (currentPaneType) {
            PaneType.EMOJI -> KeyValue.Event.SWITCH_EMOJI
            PaneType.CLIPBOARD -> KeyValue.Event.SWITCH_CLIPBOARD
            PaneType.GIF -> KeyValue.Event.SWITCH_GIF
            PaneType.NONE -> null
        }
    }

    /**
     * Reset content pane state when keyboard hides (e.g., app switch).
     * Call this from CleverKeysService.onFinishInputView().
     */
    fun resetContentPaneState() {
        // CRITICAL: Always reset state, even if views are null
        // This prevents stale state after app switches
        if (isContentPaneShowing) {
            hideContentPane()  // This now always resets isContentPaneShowing
        }

        // Always reset pane type to prevent toggle issues
        currentPaneType = PaneType.NONE
        // The system's close (input view finished: a hide, an app switch, a rotation's restart),
        // which a rotation's clipboard state outlives (ClipboardRotationCarry).
        closeCurrentPaneRoutingState(byUser = false)
    }

    /**
     * #41: Sets the emoji search manager.
     * Called from CleverKeysService after initialization.
     */
    fun setEmojiSearchManager(manager: EmojiSearchManager) {
        this.emojiSearchManager = manager
    }

    /**
     * Audit A-3/E-2: clears EVERY pane's key-routing state — the SWITCH_BACK_* prologue,
     * extracted so the three openers run it too. The openers physically evict the showing
     * pane (`removeAllViews()`) but used to leave its routing flag set; since
     * KeyEventHandler.sendText routes strictly by flag priority (tag → edit → search →
     * emoji → gif), a direct pane-to-pane switch left a stale higher-priority flag
     * shadowing the live pane: typing (and the DEL ladder) went into a DETACHED search
     * EditText, and the GIF key toggle-inverted (a stale `gifSearchActive` made it close
     * everything instead of opening GIF). Callers: the three SWITCH_* openers (after their
     * toggle/guard checks, before hosting the new pane) and SWITCH_BACK_*.
     *
     * [byUser]: false only for [resetContentPaneState], the system's close; the openers and
     * SWITCH_BACK_* act for the user (an opener reopening a rotation's pane clears a pane that is
     * already closed, which the clipboard's rotation carry ignores).
     */
    private fun closeCurrentPaneRoutingState(byUser: Boolean = true) {
        // Exit clipboard search mode
        clipboardManager.resetSearchOnHide(byUser)
        // #41 v4: notify emoji search manager its pane is going away (clears searchActive), then
        // let the pane go: the manager and this receiver outlive it and kept its views alive.
        emojiSearchManager?.onPaneClosed()
        emojiSearchManager?.cleanup()
        emojiPane = null
        dismissGifPopup()
        // Clear GIF search state so isGifPaneOpen() returns false
        gifSearchActive = false
        gifSearchInput = null
        // Every close of the GIF pane runs through here (SWITCH_BACK_*, another pane's opener,
        // SWITCH_GIF itself before it builds the new grid, and the system's close through
        // resetContentPaneState): free the grid's thumbnail cache and cancel its work.
        releaseGifGrid()
        // With every flag above reset no inline field owns typing: drop a slate a swipe into one
        // of them left on the suggestion bar (Saga r32 2026-11-29).
        keyboard2.onInlineFieldsClosed()
    }

    private fun dismissGifPopup() {
        gifPopup?.dismiss()
        gifPopup = null
    }

    /** Destroy the GIF pane's grid, if one is open: its image loader, bitmap cache and coroutines. */
    private fun releaseGifGrid() {
        gifGrid?.destroy()
        gifGrid = null
    }

    /**
     * Audit H-3 (the #130 class on the two remaining surfaces): paint a freshly inflated
     * emoji/GIF pane with the ACTIVE runtime theme's colors. Every color in those layouts
     * is a theme-attr (`?attr`) reference, but `Config.getThemeId` maps all `custom_*`/`decorative_*`
     * names to the hardcoded CleverKeysDark base style — so under any runtime theme the
     * panes rendered base-purple until this repaint (the clipboard pane got the same
     * treatment in a7940256). No-op for built-in XML themes, whose attrs resolve correctly.
     *
     * @param searchBarId/groupBarId/paginationBarId chrome bars painted colorKey
     * @param labelViewIds  ImageButtons tinted / TextViews colored with labelColor
     * @param subLabelViewIds TextViews colored with subLabelColor (hints handled inline)
     */
    private fun applyRuntimeThemeToPane(
        pane: ViewGroup,
        searchBarId: Int,
        groupBarId: Int,
        searchInputId: Int,
        gridId: Int,
        noResultsId: Int,
        labelViewIds: IntArray,
        paginationBarId: Int? = null,
        subLabelViewIds: IntArray = intArrayOf(),
    ) {
        val config = Config.globalConfig()
        if (!config.isRuntimeTheme()) return
        val theme = try {
            tribixbite.cleverkeys.theme.ThemeProvider.getInstance(context).getTheme(config.themeName)
        } catch (e: Exception) {
            // Dangling custom theme id (H-2 territory) — leave the XML base colors up.
            android.util.Log.w(TAG, "Runtime theme unavailable for pane repaint: ${e.message}")
            return
        }
        PaneRuntimeTheme.paint(
            pane,
            PaneRuntimeTheme.Colors(
                background = theme.colorKeyboardBackground,
                key = theme.colorKey,
                label = theme.labelColor,
                subLabel = theme.subLabelColor,
            ),
            searchBarId, groupBarId, searchInputId, gridId, noResultsId,
            labelViewIds, paginationBarId, subLabelViewIds,
        )
    }

    override fun handle_event_key(ev: KeyValue.Event) {
        when (ev) {
            KeyValue.Event.CONFIG -> {
                val intent = Intent(context, SettingsActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivityFromKeyboard(intent)
            }

            KeyValue.Event.SWITCH_TEXT -> showTextLayout(layoutManager.clearSpecialLayout())

            KeyValue.Event.SWITCH_NUMERIC -> {
                // Static resource name → direct R reference (no reflection needed).
                val numpad = layoutManager.loadNumpad(R.raw.numeric)
                if (numpad != null) {
                    keyboardView.setKeyboard(numpad)
                }
            }

            KeyValue.Event.SWITCH_SYMBOLS -> {
                // The layout's own symbol pane (Samsung-style's pages), else the number pane.
                layoutManager.loadSymbols(keyboardView.getKeyboard())?.let { keyboardView.setKeyboard(it) }
            }

            KeyValue.Event.SWITCH_EMOJI -> {
                // Toggle behavior: if emoji pane already visible, close it
                if (currentPaneType == PaneType.EMOJI && isContentPaneShowing) {
                    handle_event_key(KeyValue.Event.SWITCH_BACK_EMOJI)
                    return
                }

                // #148: refuse without a host container — NEVER setInputView(pane), which
                // replaced the whole keyboard and bypassed the inset-aware wrapper. The
                // container is built unconditionally since ARC-002 (cb7cebd4), so this only
                // fires on a propagation regression.
                val container = contentPaneContainer ?: run {
                    android.util.Log.e(TAG, "SWITCH_EMOJI with no contentPaneContainer — refusing (gh #148)")
                    return
                }

                // A-3/E-2: evicting another pane must also clear its routing flags
                closeCurrentPaneRoutingState()

                // Always inflate fresh to avoid stale view issues after app switch
                emojiPane = keyboard2.inflate_view(R.layout.emoji_pane) as ViewGroup

                // Capture for null safety
                val pane = emojiPane

                // Show emoji pane in content container (keyboard stays visible below)
                container.removeAllViews()
                // Detach pane from any existing parent first
                (pane?.parent as? ViewGroup)?.removeView(pane)
                // Set pane with explicit height
                pane?.layoutParams = paneLayoutParams(effectivePaneHeight())
                container.addView(pane)
                // Keep the pane's controls out of the display cutout / side bars, like the keys.
                pane?.let { WindowLayoutUtils.keepPaneClearOfSideInsets(it) }
                showContentPane()

                // H-3: runtime (custom/decorative) themes need a programmatic repaint
                pane?.let {
                    applyRuntimeThemeToPane(
                        it,
                        searchBarId = R.id.emoji_search_bar,
                        groupBarId = R.id.emoji_group_buttons,
                        searchInputId = R.id.emoji_search_input,
                        gridId = R.id.emoji_grid,
                        noResultsId = R.id.emoji_no_results,
                        labelViewIds = intArrayOf(R.id.emoji_search_clear, R.id.emoji_close_button),
                    )
                }

                currentPaneType = PaneType.EMOJI

                // #41 v4: Initialize emoji search manager with the pane and notify pane opened
                emojiPane?.let { pane ->
                    emojiSearchManager?.initialize(pane)
                    // Auto-detect context word for initial search query
                    val textBeforeCursor = keyboard2.currentInputConnection
                        ?.getTextBeforeCursor(100, 0)
                    val contextWord = emojiSearchManager?.extractWordBeforeCursor(textBeforeCursor)
                    emojiSearchManager?.onPaneOpened(contextWord)

                    // Wire up search manager to category buttons
                    pane.findViewById<EmojiGroupButtonsBar>(R.id.emoji_group_buttons)
                        ?.setSearchManager(emojiSearchManager!!)

                    // #41 v8: Wire up search manager to emoji grid for selection bypass
                    pane.findViewById<EmojiGridView>(R.id.emoji_grid)?.let { grid ->
                        grid.setSearchManager(emojiSearchManager!!)
                        // #41 v10: Wire up service for suggestion bar messages on long-press
                        grid.setService(keyboard2)
                    }

                    // #41 v10: Close button callback to return to keyboard
                    emojiSearchManager?.setOnCloseCallback {
                        handle_event_key(KeyValue.Event.SWITCH_BACK_EMOJI)
                    }
                }
                keyboard2.onInlineSearchOpened()
            }

            KeyValue.Event.SWITCH_CLIPBOARD -> {
                // Toggle behavior: if clipboard pane already visible, close it
                if (currentPaneType == PaneType.CLIPBOARD && isContentPaneShowing) {
                    handle_event_key(KeyValue.Event.SWITCH_BACK_CLIPBOARD)
                    return
                }

                // SECURITY: Block clipboard access on lock screen (contains PII)
                if (DirectBootManager.getInstance(context).isDeviceLocked) {
                    return
                }

                // #148: refuse without a host container — see the SWITCH_EMOJI guard.
                val container = contentPaneContainer ?: run {
                    android.util.Log.e(TAG, "SWITCH_CLIPBOARD with no contentPaneContainer — refusing (gh #148)")
                    return
                }

                // A-3/E-2: evicting another pane must also clear its routing flags
                closeCurrentPaneRoutingState()

                // Get clipboard pane from manager (lazy initialization)
                val clipboardPane = clipboardManager.getClipboardPane(keyboard2.layoutInflater)

                // Reset search mode and clear any previous search when showing clipboard pane
                clipboardManager.resetSearchOnShow()

                // Show clipboard pane in content container (keyboard stays visible below)
                container.removeAllViews()
                // Detach pane from any existing parent first
                (clipboardPane.parent as? ViewGroup)?.removeView(clipboardPane)
                // Set pane with explicit height
                clipboardPane.layoutParams = paneLayoutParams(effectivePaneHeight())
                container.addView(clipboardPane)
                // Saga landscape 2026-10-26: the editor's cancel/delete sat under the camera
                // cutout, where a systemui overlay owns the touches. Pad like the keys.
                WindowLayoutUtils.keepPaneClearOfSideInsets(clipboardPane)
                showContentPane()

                currentPaneType = PaneType.CLIPBOARD
            }

            KeyValue.Event.SWITCH_GIF -> {
                // GIF panel is opt-in — ignore key if disabled in settings. The key's swipe has
                // already spent auto-capitalisation's Shift (a subkey spends one-shot modifiers),
                // so ask again: at a sentence start the next letter stays a capital (Note10+,
                // 2026-11-25).
                if (!Config.globalConfig().gif_enabled) {
                    keyboard2.restoreAutoCapitalisation()
                    // The layout has no GIF key then (LayoutModifier), but a custom short swipe or
                    // the command palette can still send this: say where the panel is turned on
                    // instead of doing nothing (Note10+ r32, 2026-11-29).
                    keyboard2.showSuggestionBarMessage(context.getString(R.string.gif_key_panel_off), GIF_OFF_MESSAGE_MS)
                    return
                }

                // Toggle behavior: if GIF pane already visible, close it
                if (gifSearchActive) {
                    handle_event_key(KeyValue.Event.SWITCH_BACK_GIF)
                    return
                }

                // #148: refuse without a host container — see the SWITCH_EMOJI guard.
                val container = contentPaneContainer ?: run {
                    android.util.Log.e(TAG, "SWITCH_GIF with no contentPaneContainer — refusing (gh #148)")
                    return
                }

                // A-3/E-2: evicting another pane must also clear its routing flags
                closeCurrentPaneRoutingState()

                // Inflate fresh GIF pane layout
                val gifPaneView = keyboard2.inflate_view(R.layout.gif_pane) as ViewGroup

                // Show GIF pane in content container (keyboard stays visible below)
                container.removeAllViews()
                (gifPaneView.parent as? ViewGroup)?.removeView(gifPaneView)
                gifPaneView.layoutParams = paneLayoutParams(effectivePaneHeight())
                container.addView(gifPaneView)
                WindowLayoutUtils.keepPaneClearOfSideInsets(gifPaneView)
                showContentPane()

                // H-3: runtime (custom/decorative) themes need a programmatic repaint
                applyRuntimeThemeToPane(
                    gifPaneView,
                    searchBarId = R.id.gif_search_bar,
                    groupBarId = R.id.gif_group_buttons,
                    searchInputId = R.id.gif_search_input,
                    gridId = R.id.gif_grid,
                    noResultsId = R.id.gif_no_results,
                    labelViewIds = intArrayOf(
                        R.id.gif_search_clear, R.id.gif_close_button,
                        R.id.gif_page_prev, R.id.gif_page_next
                    ),
                    paginationBarId = R.id.gif_pagination_bar,
                    subLabelViewIds = intArrayOf(R.id.gif_page_info),
                )

                currentPaneType = PaneType.GIF

                // Wire up GIF grid with RecyclerView
                val recyclerView = gifPaneView.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.gif_grid)
                val gifColumns = Config.globalConfig().gif_thumbnail_columns
                val gifGrid = recyclerView?.let { gifGridFactory(context, it, gifColumns) }
                this.gifGrid = gifGrid
                gifGrid?.onGifSelected = { gif ->
                    // #149: primary delivery is the locally-shipped media via commitContent;
                    // a (case-preserved) Giphy URL is only the text fallback. See insertGif.
                    insertGif(gif)
                    // Close the GIF pane (the grid recorded the use before calling this)
                    handle_event_key(KeyValue.Event.SWITCH_BACK_GIF)
                }
                gifGrid?.onOnlineGifSelected = { giphy ->
                    insertOnlineGif(giphy)
                    handle_event_key(KeyValue.Event.SWITCH_BACK_GIF)
                }

                // Long press: IME-safe PopupWindow with title + copy actions
                // (PopupMenu fails in IME context — no window token)
                gifGrid?.onGifLongPress = { gif, anchor ->
                    showGifPopup(gif, anchor)
                }

                // Wire up search bar — store reference and activate routing flag
                // (same pattern as EmojiSearchManager.searchActive / ClipboardManager.searchMode)
                val searchInput = gifPaneView.findViewById<EditText>(R.id.gif_search_input)
                gifSearchInput = searchInput
                gifSearchActive = true
                keyboard2.onInlineSearchOpened()
                searchInput?.requestFocus()
                val searchClear = gifPaneView.findViewById<ImageButton>(R.id.gif_search_clear)
                val noResults = gifPaneView.findViewById<TextView>(R.id.gif_no_results)

                // Audit E-5: "No results" keys off the async results callback — reading
                // getResultCount() right after search() returns the PREVIOUS query's count
                // (search debounces 150 ms + queries on IO), so the indicator never showed
                // for the query actually typed.
                // A tab with nothing in it says so too, but not while it is still loading; the
                // view is kept between openings, so a message left over goes first.
                noResults?.visibility = View.GONE
                gifGrid?.onLoadStarted = { noResults?.visibility = View.GONE }
                gifGrid?.onResultsChanged = { _, count ->
                    if (count == 0) {
                        noResults?.visibility = View.VISIBLE
                        // Set once visible: the text change is what a live region announces.
                        noResults?.setText(R.string.gif_no_results)
                    } else {
                        noResults?.visibility = View.GONE
                    }
                }

                searchInput?.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        val query = s?.toString()?.trim() ?: ""
                        searchClear?.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
                        gifGrid?.search(query)
                    }
                })

                searchClear?.setOnClickListener {
                    searchInput?.text?.clear()
                }

                // Wire up close button
                gifPaneView.findViewById<ImageButton>(R.id.gif_close_button)?.setOnClickListener {
                    handle_event_key(KeyValue.Event.SWITCH_BACK_GIF)
                }

                // Wire up pagination controls
                val paginationBar = gifPaneView.findViewById<android.widget.LinearLayout>(R.id.gif_pagination_bar)
                val pageInfo = gifPaneView.findViewById<TextView>(R.id.gif_page_info)
                val pagePrev = gifPaneView.findViewById<TextView>(R.id.gif_page_prev)
                val pageNext = gifPaneView.findViewById<TextView>(R.id.gif_page_next)
                // ◀/▶ swap under RTL, where the bar lays "previous" out on the right.
                PanePagerArrows.apply(pagePrev, pageNext)
                PanePagerArrows.fitBar(paginationBar)

                gifGrid?.onPaginationChanged = { needsPagination, currentPage, totalPages ->
                    paginationBar?.visibility = if (needsPagination) View.VISIBLE else View.GONE
                    pageInfo?.text = context.getString(R.string.page_indicator, currentPage, totalPages)
                    PanePagerArrows.setAvailable(pagePrev, gifGrid.hasPreviousPage())
                    PanePagerArrows.setAvailable(pageNext, gifGrid.hasNextPage())
                }

                pagePrev?.setOnClickListener { gifGrid?.previousPage() }
                pageNext?.setOnClickListener { gifGrid?.nextPage() }

                // Wire up category buttons — clear search + switch grid category
                val groupButtons = gifPaneView.findViewById<GifGroupButtonsBar>(R.id.gif_group_buttons)
                groupButtons?.setOnCategorySelectedListener {
                    searchInput?.text?.clear()
                }
                groupButtons?.onCategoryChanged = { category ->
                    gifGrid?.setCategory(category)
                }
            }

            KeyValue.Event.SWITCH_BACK_EMOJI,
            KeyValue.Event.SWITCH_BACK_CLIPBOARD,
            KeyValue.Event.SWITCH_BACK_GIF -> {
                // A-3/E-2: shared routing-state clear (clipboard search, emoji, GIF)
                closeCurrentPaneRoutingState()

                // Reset pane tracking
                currentPaneType = PaneType.NONE

                // Swap back: hide content pane, show suggestion bar, resize wrapper.
                // #148: no setInputView restore here — a pane can no longer BE the input
                // view (the openers refuse without a container), so there is nothing to
                // restore; hideContentPane() is a safe no-op when the views are null.
                hideContentPane()
                // The key that opened the pane spent the one-shot Shift like any key, so ask
                // auto-capitalisation again: in an empty field the letters came back lowercase
                // (Pixel, 2026-11-24). The editor decides, so after an inserted emoji it stays off.
                keyboard2.restoreAutoCapitalisation()
            }

            // gh #175: collapse to a thin bar / a floating button; tapping it expands again.
            KeyValue.Event.MINIMIZE_BAR -> keyboard2.minimizeKeyboard(MinimizedStyle.BAR)
            KeyValue.Event.MINIMIZE_FAB -> keyboard2.minimizeKeyboard(MinimizedStyle.FAB)
            // gh #175: hide the keyboard entirely (the app's own focus/tap brings it back).
            KeyValue.Event.HIDE_KEYBOARD -> keyboard2.hideKeyboardByUser()
            // Apply the next / previous theme in Theme Manager's order.
            KeyValue.Event.THEME_NEXT -> keyboard2.cycleTheme(1)
            KeyValue.Event.THEME_PREVIOUS -> keyboard2.cycleTheme(-1)
            KeyValue.Event.TOGGLE_SCENE_MOTION -> keyboard2.toggleSceneMotion()
            KeyValue.Event.TOGGLE_TRUE_BLACK -> keyboard2.toggleTrueBlack()

            KeyValue.Event.CHANGE_METHOD_PICKER -> {
                subtypeManager.inputMethodManager.showInputMethodPicker()
            }

            KeyValue.Event.CHANGE_METHOD_AUTO -> {
                if (Build.VERSION.SDK_INT < 28) {
                    keyboard2.getConnectionToken()?.let { token ->
                        subtypeManager.inputMethodManager.switchToLastInputMethod(token)
                    }
                } else {
                    keyboard2.switchToNextInputMethod(false)
                }
            }

            KeyValue.Event.ACTION -> {
                keyboard2.currentInputConnection?.performEditorAction(keyboard2.actionId)
                // A submit: the rotation show guard lets the app's hide stand.
                keyboard2.onEditorSubmit()
            }

            KeyValue.Event.SWITCH_FORWARD -> {
                if (layoutManager.getLayoutCount() > 1) showTextLayout(layoutManager.incrTextLayout(1))
            }

            KeyValue.Event.SWITCH_BACKWARD -> {
                if (layoutManager.getLayoutCount() > 1) showTextLayout(layoutManager.incrTextLayout(-1))
            }

            KeyValue.Event.SWITCH_GREEKMATH -> {
                val greekmath = layoutManager.loadNumpad(R.xml.greekmath)
                if (greekmath != null) {
                    keyboardView.setKeyboard(greekmath)
                }
            }

            KeyValue.Event.CAPS_LOCK -> {
                set_shift_state(true, true)
            }

            // Ctrl's North subkey (2026-11-29): Ctrl stays on until its key is tapped again.
            KeyValue.Event.CTRL_LOCK -> keyboardView.lockModifier(KeyValue.getKeyByName("ctrl"))

            // The mic key and its long press: the built-in voice input when it is ready, else a
            // system voice IME, else the built-in path's Settings message (VoiceKeyRouting).
            KeyValue.Event.SWITCH_VOICE_TYPING -> VoiceImeSwitcher.onVoiceTypingKey(
                keyboard2, subtypeManager.inputMethodManager, Config.globalPrefs(), builtInVoice()
            )

            // On-device voice input (docs/specs/voice-input.md): start/stop listening.
            KeyValue.Event.VOICE_INPUT -> keyboard2.onVoiceInputKey()

            KeyValue.Event.SWITCH_VOICE_TYPING_CHOOSER -> VoiceImeSwitcher.onVoiceChooserKey(
                keyboard2, subtypeManager.inputMethodManager, Config.globalPrefs(), builtInVoice()
            )

            else -> {} // Unhandled events
        }
    }

    /**
     * Shows a letter layout: ABC back from a pane, the next or previous layout. Setting a layout
     * resets the view, which drops every modifier, auto-capitalisation's Shift with it, so the
     * service is asked to show it again (todo item 42). The number, symbol and Greek/Math panes
     * are not letter layouts: the number pane has a Shift key of its own, and a Shift latched there
     * would turn its arrow keys into selection.
     */
    private fun showTextLayout(layout: KeyboardData) {
        keyboardView.setKeyboard(layout)
        keyboard2.restoreAutoCapitalisation()
    }

    /**
     * CleverKeys' own voice input for the voice keys: ready when switched on in Settings with a
     * usable pack installed (read at the press; a directory scan of the installed packs).
     */
    private fun builtInVoice(): VoiceImeSwitcher.BuiltInVoice {
        val prefs = Config.globalPrefs()
        val ready = tribixbite.cleverkeys.stt.VoicePacks.isReady(context, prefs)
        return VoiceImeSwitcher.BuiltInVoice(
            ready = ready,
            label = context.getString(R.string.voice_chooser_builtin),
            start = keyboard2::onVoiceInputKey,
        )
    }

    /**
     * #149: insert a tapped GIF.
     *
     * Delivery ladder (decided by the pure [GifInsertPolicy] so the matrix is unit-tested):
     *  1. COMMIT_MEDIA — the locally-shipped animated WebP via InputConnection.commitContent
     *     (API 25+, editor accepts image/webp). Works for EVERY pack, old and new, and is
     *     the only path that inserts the actual GIF; the pack ships the media offline and
     *     the app has no INTERNET permission.
     *  2. COMMIT_URL_TEXT — the case-preserved Giphy URL as text. Only available when the
     *     pack carries a marked ID ([Gif.getGiphyId]); legacy packs return null there,
     *     because their reconstructed URLs were dead 404s (case-smashed/compound tokens —
     *     the original #149 defect).
     *  3. COPY_MEDIA_TO_CLIPBOARD / COPY_URL_TO_CLIPBOARD — clipboard fallbacks when no
     *     InputConnection (or no URL) is available.
     *
     * Internal (not private) so the mock tier can drive it directly
     * (KeyboardReceiverPaneHostTest) — the grid-manager wiring needs a real RecyclerView.
     */
    internal fun insertGif(gif: Gif) {
        val ic = keyboard2.currentInputConnection
        val url = gif.getGiphyUrl()
        val fullFile = java.io.File(context.filesDir, gif.getFullPath())
        val hasLocalMedia = fullFile.exists() && fullFile.length() > 0
        val editorMimes: Array<String> = try {
            keyboard2.currentInputEditorInfo?.let {
                androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(it)
            } ?: emptyArray()
        } catch (e: Exception) {
            emptyArray()
        }
        val editorAcceptsWebp =
            GifInsertPolicy.editorAcceptsMime(editorMimes, GifInsertPolicy.MIME_WEBP)

        val action = GifInsertPolicy.decide(
            GifMediaCommit.platformSdk(), ic != null, hasLocalMedia, editorAcceptsWebp, url != null
        )
        android.util.Log.d(
            "GifPanel",
            "onGifSelected: action=$action media=$hasLocalMedia editorWebp=$editorAcceptsWebp url=${url != null}"
        )
        // D4 (2026-11-29): a GIF is written to the editor (media or URL text). commitContent may
        // change no text the selection callback could see, so a dismissable bar prompt
        // ("Add “x” to dictionary?") is ended here, through the receiver's non-text entry.
        if (action == GifInsertPolicy.Action.COMMIT_MEDIA || action == GifInsertPolicy.Action.COMMIT_URL_TEXT) {
            keyboard2.handleNonTextInput()
        }
        when (action) {
            GifInsertPolicy.Action.COMMIT_MEDIA -> {
                val editorInfo = keyboard2.currentInputEditorInfo
                val committed = editorInfo != null &&
                    GifMediaCommit.commit(context, fullFile, gif.getDisplayName(), ic!!, editorInfo)
                if (!committed) {
                    // Editor advertised support but refused at runtime — same ladder minus media.
                    when (GifInsertPolicy.afterFailedMediaCommit(true, url != null)) {
                        GifInsertPolicy.Action.COMMIT_URL_TEXT -> ic!!.commitText(url, 1)
                        else -> copyGifMediaToClipboard(fullFile, gif)
                    }
                }
            }
            GifInsertPolicy.Action.COMMIT_URL_TEXT -> ic!!.commitText(url, 1)
            GifInsertPolicy.Action.COPY_MEDIA_TO_CLIPBOARD -> copyGifMediaToClipboard(fullFile, gif)
            GifInsertPolicy.Action.COPY_URL_TO_CLIPBOARD -> {
                val clip = android.content.ClipData.newPlainText("GIF URL", url)
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(clip)
                keyboard2.showSuggestionBarMessage(context.getString(R.string.gif_msg_url_copied))
            }
            GifInsertPolicy.Action.NONE ->
                // Legacy pack without full media in a URL-less world: nothing honest to
                // insert (the old behavior committed a dead link). Toasts are IME-suppressed
                // on Android 13+; the suggestion bar is the feedback surface (#156 pattern).
                keyboard2.showSuggestionBarMessage(context.getString(R.string.gif_msg_media_unavailable))
        }
    }

    /** Put the local GIF media on the system clipboard (same shape as long-press "Copy GIF"). */
    private fun copyGifMediaToClipboard(file: java.io.File, gif: Gif) {
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", file
            )
            val clip = android.content.ClipData.newUri(
                context.contentResolver, gif.getDisplayName(), uri
            )
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(clip)
            keyboard2.showSuggestionBarMessage(context.getString(R.string.gif_msg_gif_copied))
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Copy GIF failed: ${e.message}")
        }
    }

    /**
     * Download an online GIPHY GIF into `cacheDir/gifs/giphy/` off the main thread and insert it
     * via `commitContent` using its real MIME type (`image/gif` or `image/webp`), falling back to
     * URL text or clipboard copy when the editor declines content.
     */
    internal fun insertOnlineGif(giphy: tribixbite.cleverkeys.gif.giphy.GiphyGif) {
        keyboard2.showSuggestionBarMessage(context.getString(R.string.gif_giphy_downloading))
        val appCacheDir = context.cacheDir
        Thread({
            val file = tribixbite.cleverkeys.gif.giphy.GiphyClient.downloadToCache(appCacheDir, giphy)
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            main.post {
                val ic = keyboard2.currentInputConnection
                val url = giphy.pageUrl ?: giphy.mediaUrl
                if (file == null || !file.exists()) {
                    if (ic != null) {
                        ic.commitText(url, 1)
                    } else {
                        keyboard2.showSuggestionBarMessage(context.getString(R.string.gif_giphy_download_failed))
                    }
                    return@post
                }
                val editorMimes: Array<String> = try {
                    keyboard2.currentInputEditorInfo?.let {
                        androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(it)
                    } ?: emptyArray()
                } catch (_: Exception) {
                    emptyArray()
                }
                val acceptsMime = GifInsertPolicy.editorAcceptsMime(editorMimes, giphy.mimeType)
                val action = GifInsertPolicy.decide(
                    GifMediaCommit.platformSdk(),
                    ic != null,
                    hasLocalMedia = true,
                    editorAcceptsWebp = acceptsMime,
                    hasUrl = true,
                )
                if (action == GifInsertPolicy.Action.COMMIT_MEDIA || action == GifInsertPolicy.Action.COMMIT_URL_TEXT) {
                    keyboard2.handleNonTextInput()
                }
                when (action) {
                    GifInsertPolicy.Action.COMMIT_MEDIA -> {
                        val editorInfo = keyboard2.currentInputEditorInfo
                        val committed = editorInfo != null && GifMediaCommit.commit(
                            context, file, giphy.title, ic!!, editorInfo, giphy.mimeType
                        )
                        if (!committed) {
                            when (GifInsertPolicy.afterFailedMediaCommit(true, true)) {
                                GifInsertPolicy.Action.COMMIT_URL_TEXT -> ic!!.commitText(url, 1)
                                else -> copyOnlineGifToClipboard(file, giphy.title)
                            }
                        }
                    }
                    GifInsertPolicy.Action.COMMIT_URL_TEXT -> ic!!.commitText(url, 1)
                    GifInsertPolicy.Action.COPY_MEDIA_TO_CLIPBOARD -> copyOnlineGifToClipboard(file, giphy.title)
                    GifInsertPolicy.Action.COPY_URL_TO_CLIPBOARD -> {
                        val clip = android.content.ClipData.newPlainText("GIF URL", url)
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(clip)
                        keyboard2.showSuggestionBarMessage(context.getString(R.string.gif_msg_url_copied))
                    }
                    GifInsertPolicy.Action.NONE ->
                        keyboard2.showSuggestionBarMessage(context.getString(R.string.gif_msg_media_unavailable))
                }
            }
        }, "giphy-download").start()
    }

    private fun copyOnlineGifToClipboard(file: java.io.File, title: String) {
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", file
            )
            val clip = android.content.ClipData.newUri(context.contentResolver, title, uri)
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(clip)
            keyboard2.showSuggestionBarMessage(context.getString(R.string.gif_msg_gif_copied))
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Copy online GIF failed: ${e.message}")
        }
    }

    /**
     * Show an IME-safe popup for GIF long-press.
     * Uses PopupWindow (not PopupMenu) because IME views lack a window token
     * for standard menus. Same approach as EmojiTooltipManager.
     */
    private fun showGifPopup(gif: Gif, anchor: View) {
        val density = context.resources.displayMetrics.density
        val padding = (12 * density).toInt()
        val cornerRadius = 8 * density

        val background = GradientDrawable().apply {
            setColor(0xEE222222.toInt())
            this.cornerRadius = cornerRadius
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            this.background = background
        }

        // Title: display name of the GIF
        val titleView = TextView(context).apply {
            text = gif.getDisplayName()
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
            maxWidth = (220 * density).toInt()
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        container.addView(titleView)

        val popup = PopupWindow(
            container,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            isFocusable = false // Must be false — focusable popup steals focus from content pane
            isTouchable = true
            isOutsideTouchable = true
            elevation = 8f
        }
        dismissGifPopup()
        gifPopup = popup

        // Helper to create a tappable action row
        fun addAction(label: String, onClick: () -> Unit) {
            val actionView = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(0xFF90CAF9.toInt()) // Light blue
                setPadding(0, (6 * density).toInt(), 0, (6 * density).toInt())
                setOnClickListener {
                    onClick()
                    popup.dismiss()
                }
            }
            container.addView(actionView)
        }

        // "Copy URL" — copies the Giphy animated GIF URL
        val url = gif.getGiphyUrl()
        if (url != null) {
            addAction(context.getString(R.string.gif_action_copy_url)) {
                val clip = android.content.ClipData.newPlainText("GIF URL", url)
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(clip)
                // E-10: suggestion-bar feedback — Toasts are IME-suppressed on Android 13+ (#156)
                keyboard2.showSuggestionBarMessage(context.getString(R.string.gif_msg_url_copied))
            }
        }

        // "Copy GIF" — only shown when full animated file exists on device
        val fullGifFile = java.io.File(context.filesDir, gif.getFullPath())
        if (fullGifFile.exists()) {
            addAction(context.getString(R.string.gif_action_copy_gif)) {
                try {
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        fullGifFile
                    )
                    val clip = android.content.ClipData.newUri(
                        context.contentResolver,
                        gif.getDisplayName(),
                        uri
                    )
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(clip)
                    // E-10: suggestion-bar feedback — Toasts are IME-suppressed on Android 13+ (#156)
                    keyboard2.showSuggestionBarMessage(context.getString(R.string.gif_msg_gif_copied))
                } catch (e: Exception) {
                    android.util.Log.w("KeyboardReceiver", "Copy GIF failed: ${e.message}")
                }
            }
        }

        // "Copy keywords"
        val keywords = gif.getKeywords()
        if (keywords.isNotEmpty()) {
            addAction(context.getString(R.string.gif_action_copy_keywords)) {
                val clip = android.content.ClipData.newPlainText("GIF keywords", keywords.joinToString(", "))
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(clip)
                // E-10: suggestion-bar feedback — Toasts are IME-suppressed on Android 13+ (#156)
                keyboard2.showSuggestionBarMessage(context.getString(R.string.gif_msg_keywords_copied))
            }
        }

        // Show anchored above the tapped cell (same positioning as EmojiTooltipManager)
        try {
            container.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val popupWidth = container.measuredWidth
            val popupHeight = container.measuredHeight
            val offsetX = (anchor.width - popupWidth) / 2
            val offsetY = -anchor.height - popupHeight - (8 * density).toInt()
            popup.showAsDropDown(anchor, offsetX, offsetY, Gravity.TOP or Gravity.START)
        } catch (e: Exception) {
            android.util.Log.w("KeyboardReceiver", "GIF popup failed: ${e.message}")
        }
    }

    override fun set_shift_state(state: Boolean, lock: Boolean) {
        keyboardView.set_shift_state(state, lock)
    }

    override fun set_compose_pending(pending: Boolean) {
        keyboardView.set_compose_pending(pending)
    }

    override fun selection_state_changed(selectionIsOngoing: Boolean) {
        keyboardView.set_selection_state(selectionIsOngoing)
    }

    override fun getCurrentInputConnection(): InputConnection? {
        return keyboard2.currentInputConnection
    }

    override fun getCurrentEditorInfo(): EditorInfo? {
        return keyboard2.currentInputEditorInfo
    }

    override fun getContext(): Context {
        return context
    }

    // #156: private-copy feedback via the suggestion bar (Toasts are IME-suppressed on Android 13+).
    override fun onExplicitEditStarted() { inputCoordinator.resetSwipeData(); keyboard2.cancelContinuousSwipe() }

    override fun showPrivateCopyFeedback(message: String) {
        keyboard2.showSuggestionBarMessage(message)
    }

    override fun showClipboardBarMessage(message: String): Boolean =
        keyboard2.showSuggestionBarMessageIfShown(message, CLIPBOARD_BAR_MESSAGE_MS)

    override fun showProcessTextNotice(message: String) {
        keyboard2.showNoticeAfterInputStart(message)
    }

    override fun getHandler(): Handler {
        return handler
    }

    override fun handle_text_typed(text: String) {
        keyboard2.cancelContinuousSwipe()
        // Reset swipe tracking when regular typing occurs
        contextTracker.setWasLastInputSwipe(false)
        inputCoordinator.resetSwipeData()
        keyboard2.handleRegularTyping(text)
    }

    override fun handle_backspace() {
        keyboard2.handleBackspace()
    }

    override fun handle_non_text_input() {
        keyboard2.handleNonTextInput()
    }

    override fun onEditorSubmit() {
        keyboard2.onEditorSubmit()
    }

    override fun handle_delete_last_word() {
        keyboard2.handleDeleteLastWord()
    }

    override fun isClipboardSearchMode(): Boolean {
        return clipboardManager.isInSearchMode()
    }

    override fun appendToClipboardSearch(text: String) {
        clipboardManager.appendToSearch(text)
    }

    override fun backspaceClipboardSearch() {
        clipboardManager.deleteFromSearch()
    }

    override fun exitClipboardSearchMode() {
        clipboardManager.clearSearch()
    }

    // Clipboard tag dialog mode — highest priority modal (checked before edit)
    override fun isClipboardTagMode(): Boolean {
        return clipboardManager.isInTagMode()
    }

    override fun insertToClipboardTag(text: String) {
        clipboardManager.insertToTag(text)
    }

    override fun backspaceClipboardTag() {
        clipboardManager.backspaceFromTag()
    }

    // Clipboard edit mode — delegates to ClipboardManager → ClipboardHistoryView
    override fun isClipboardEditMode(): Boolean {
        return clipboardManager.isInEditMode()
    }

    override fun insertToClipboardEdit(text: String) {
        clipboardManager.insertToEdit(text)
    }

    override fun backspaceClipboardEdit() {
        clipboardManager.backspaceFromEdit()
    }

    override fun pasteToClipboardEdit() {
        clipboardManager.pasteToEdit()
    }

    override fun cutFromClipboardEdit() {
        clipboardManager.cutFromEdit()
    }

    override fun selectAllClipboardEdit() {
        clipboardManager.selectAllInEdit()
    }

    override fun undoClipboardEdit() {
        clipboardManager.undoInEdit()
    }

    override fun redoClipboardEdit() {
        clipboardManager.redoInEdit()
    }

    override fun copyFromClipboardEdit() {
        clipboardManager.copyFromEdit()
    }

    override fun dispatchKeyToClipboardEdit(keyCode: Int) {
        clipboardManager.dispatchKeyToEdit(keyCode)
    }

    override fun extendClipboardEditSelection(keyCode: Int) {
        clipboardManager.extendSelectionInEdit(keyCode)
    }

    override fun jumpClipboardEditToEdge(toEnd: Boolean, select: Boolean) {
        clipboardManager.jumpToDocumentEdgeInEdit(toEnd, select)
    }

    override fun navigateClipboardEdit(command: EditorTextNavigation.Command): Boolean =
        clipboardManager.navigateInEdit(command)

    // #41 v5: Emoji search routes typing to visible EditText (IME can't type into own views)
    override fun isEmojiPaneOpen(): Boolean {
        return emojiSearchManager?.isEmojiPaneOpen() ?: false
    }

    override fun appendToEmojiSearch(text: String) {
        emojiSearchManager?.appendToSearch(text)
    }

    override fun backspaceEmojiSearch() {
        emojiSearchManager?.backspaceSearch()
    }

    // GIF search routing — uses dedicated boolean flag like emoji/clipboard
    // (searchActive flag is independent of content pane state flags which get
    // reset by resetContentPaneState() on onFinishInputView)
    override fun isGifPaneOpen(): Boolean {
        return gifSearchActive
    }

    override fun appendToGifSearch(text: String) {
        // Use setText + setSelection (same pattern as EmojiSearchManager.appendToSearch)
        // EditText.append() doesn't reliably work when the IME owns the view
        val input = gifSearchInput ?: return
        val current = input.text?.toString() ?: ""
        val newText = current + text
        input.setText(newText)
        input.setSelection(newText.length)
    }

    override fun backspaceGifSearch() {
        val input = gifSearchInput ?: return
        val current = input.text?.toString() ?: ""
        if (current.isNotEmpty()) {
            val newText = ClipboardEditCaret.dropLastCodePoint(current)
            input.setText(newText)
            input.setSelection(newText.length)
        }
    }

    // Swipe typing into inline fields: each field's state / range replacement, read from and
    // written to the SAME views the tap-typing routes above use (setText + setSelection).
    override fun inlineFieldState(field: InlineField): InlineFieldState? = when (field) {
        InlineField.CLIPBOARD_TAG, InlineField.CLIPBOARD_EDIT, InlineField.CLIPBOARD_SEARCH ->
            clipboardManager.inlineFieldState(field)
        InlineField.EMOJI_SEARCH -> emojiSearchManager?.takeIf { it.isEmojiPaneOpen() }?.searchFieldState()
        InlineField.GIF_SEARCH -> gifSearchInput?.takeIf { gifSearchActive }?.let {
            InlineFieldState.appendOnly(it.text?.toString() ?: "", System.identityHashCode(it).toLong())
        }
    }

    override fun replaceInInlineField(field: InlineField, start: Int, end: Int, text: String): Boolean =
        when (field) {
            InlineField.CLIPBOARD_TAG, InlineField.CLIPBOARD_EDIT, InlineField.CLIPBOARD_SEARCH ->
                clipboardManager.replaceInInlineField(field, start, end, text)
            InlineField.EMOJI_SEARCH ->
                emojiSearchManager?.takeIf { it.isEmojiPaneOpen() }?.replaceSearchText(start, end, text) ?: false
            InlineField.GIF_SEARCH -> {
                val input = gifSearchInput?.takeIf { gifSearchActive }
                val newText = input?.let {
                    InlineFieldState.appendOnlyReplace(it.text?.toString() ?: "", start, end, text)
                }
                if (input != null && newText != null) {
                    input.setText(newText)
                    input.setSelection(newText.length)
                    true
                } else {
                    false
                }
            }
        }

    // #110: Backspace undo swipe — expose swipe state to KeyEventHandler
    override fun wasLastInputSwipe(): Boolean = contextTracker.wasLastInputSwipe()
    override fun getLastAutoInsertedWord(): String? = contextTracker.getLastAutoInsertedWord()
    override fun clearSwipeUndoState() {
        contextTracker.setWasLastInputSwipe(false)
        contextTracker.clearLastAutoInsertedWord()
        inputCoordinator.resetSwipeData()
    }

    // #110: Backspace undo autocorrect — expose autocorrect state to KeyEventHandler, and only
    // while the autocorrect is still the last commit (Note10+ r32, 2026-11-29).
    override fun getLastAutocorrectOriginalWord(): String? = contextTracker.backspaceAutocorrectUndoOriginal()
    override fun clearAutocorrectUndoState() {
        contextTracker.clearAutocorrectTracking()
        contextTracker.clearLastAutoInsertedWord()
        inputCoordinator.resetSwipeData()
    }

    companion object {
        private const val TAG = "KeyboardReceiver"

        /** A clipboard refusal stays as long as a long Toast would (Toast.LENGTH_LONG, 3.5 s). */
        private const val CLIPBOARD_BAR_MESSAGE_MS = 3500L

        /** The GIF-panel-off message is read in full: a long Toast's 3.5 s, as the clipboard refusal. */
        private const val GIF_OFF_MESSAGE_MS = 3500L

        /**
         * Seam for the pane-sizing LayoutParams the three openers assign. Constructed here
         * rather than inline so the mock tier can intercept it (android.jar stub
         * constructors throw "Stub!"); behavior is identical to the previous inline
         * FrameLayout.LayoutParams(MATCH_PARENT, height).
         */
        /**
         * Builds the GIF pane's grid. A seam so the mock tier can open and close the pane without
         * a real RecyclerView and thumbnail loader (`GifPaneGridReleaseTest`); production passes the
         * constructor through unchanged.
         */
        @Volatile
        internal var gifGridFactory: (Context, androidx.recyclerview.widget.RecyclerView, Int) -> GifGridManager =
            { ctx, recycler, columns -> GifGridManager(ctx, recycler, columns) }

        @JvmStatic
        internal fun paneLayoutParams(height: Int): android.widget.FrameLayout.LayoutParams =
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                height
            )
    }
}

/**
 * The view-painting half of [KeyboardReceiver.applyRuntimeThemeToPane] (audit H-3), split out so
 * an instrumented test can paint a really inflated pane with known colours. The receiver resolves
 * the runtime theme; this only writes colours onto views. A colour of 0 means "the theme does
 * not define it" and leaves the XML base colour in place.
 */
internal object PaneRuntimeTheme {

    /** The four runtime-theme colours a content pane uses. */
    data class Colors(val background: Int, val key: Int, val label: Int, val subLabel: Int)

    @JvmStatic
    fun paint(
        pane: ViewGroup,
        colors: Colors,
        searchBarId: Int,
        groupBarId: Int,
        searchInputId: Int,
        gridId: Int,
        noResultsId: Int,
        labelViewIds: IntArray,
        paginationBarId: Int? = null,
        subLabelViewIds: IntArray = intArrayOf(),
    ) {
        val bg = colors.background
        val key = colors.key
        val label = colors.label
        val sub = colors.subLabel

        if (bg != 0) {
            pane.setBackgroundColor(bg)
            pane.findViewById<View?>(gridId)?.setBackgroundColor(bg)
            pane.findViewById<View?>(noResultsId)?.setBackgroundColor(bg)
        }
        if (key != 0) {
            pane.findViewById<View?>(searchBarId)?.setBackgroundColor(key)
            pane.findViewById<View?>(groupBarId)?.setBackgroundColor(key)
            paginationBarId?.let { pane.findViewById<View?>(it)?.setBackgroundColor(key) }
        }
        // The category tabs fill the bar with the base style's own key colour (audit 2026-12-24, M-29).
        when (val tabs = pane.findViewById<View?>(groupBarId)) {
            is EmojiGroupButtonsBar -> tabs.applyRuntimeTheme(key, label)
            is GifGroupButtonsBar -> tabs.applyRuntimeTheme(key, label)
        }
        if (label != 0) {
            for (id in labelViewIds) {
                when (val v = pane.findViewById<View?>(id)) {
                    is ImageButton -> v.setColorFilter(label, android.graphics.PorterDuff.Mode.SRC_IN)
                    is TextView -> v.setTextColor(label)
                    else -> {}
                }
            }
            (pane.findViewById<View?>(searchInputId) as? TextView)?.setTextColor(label)
            // The emoji grid's cells (text faces like `:)` show this colour) take it too, now
            // and when they are created later; the GIF grid has no text cells.
            (pane.findViewById<View?>(gridId) as? EmojiGridView)?.setCellTextColor(label)
        }
        val message = if (label != 0) label else sub
        if (message != 0) {
            // The only text in an empty pane, on the keyboard background rather than a key: the
            // label colour where it can be read there, else black or white.
            val readable = if (bg == 0) message else SuggestionBarPalette.resolve(message, message, message, bg).text
            (pane.findViewById<View?>(noResultsId) as? TextView)?.setTextColor(readable)
        }
        if (sub != 0) {
            (pane.findViewById<View?>(searchInputId) as? TextView)?.setHintTextColor(sub)
            for (id in subLabelViewIds) {
                (pane.findViewById<View?>(id) as? TextView)?.setTextColor(sub)
            }
        }
    }
}
