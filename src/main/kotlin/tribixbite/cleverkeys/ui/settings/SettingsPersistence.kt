package tribixbite.cleverkeys.ui.settings

import tribixbite.cleverkeys.swipe.SwipeEngineRouter
import tribixbite.cleverkeys.LanguagePrefs
import tribixbite.cleverkeys.MarginPrefKeys
import tribixbite.cleverkeys.KeyboardHeightPrefs
import android.content.Intent
import android.content.SharedPreferences
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import kotlinx.coroutines.launch
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.ClipboardHistoryLimits
import tribixbite.cleverkeys.Defaults
import tribixbite.cleverkeys.Logs
import tribixbite.cleverkeys.PrivateCopyProcessTextActivity
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.SettingsRanges
import tribixbite.cleverkeys.SwipeMinDistance
import tribixbite.cleverkeys.floatScaleToPercent
import tribixbite.cleverkeys.coerceInFinite
import tribixbite.cleverkeys.autocorrect.AutocorrectTuning
import tribixbite.cleverkeys.ui.settings.sections.setPrivateCopyToolbarComponentEnabled
import tribixbite.cleverkeys.ui.settings.io.detectAvailableV2Dictionaries
import tribixbite.cleverkeys.ui.settings.io.refreshCustomRulesStatus
import tribixbite.cleverkeys.ui.settings.io.refreshInstalledGifPacks
import tribixbite.cleverkeys.ui.settings.io.refreshBoundLayoutLanguages
import tribixbite.cleverkeys.ui.settings.io.refreshInstalledLanguagePacks

/**
 * Handles the body of [SettingsActivity.onSharedPreferenceChanged].
 * The override in [SettingsActivity] delegates here with identical parameters.
 */
internal fun SettingsActivity.handlePreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        // Handle preference changes for reactive updates
        when (key) {
            "continuous_swipe_enabled" -> { continuousSwipeEnabled = prefs.getSafeBoolean(key, Defaults.CONTINUOUS_SWIPE_ENABLED) }
            "swipe_typing_enabled" -> {
                swipeTypingEnabled = prefs.getSafeBoolean(key, Defaults.SWIPE_TYPING_ENABLED)
            }
            // D2: a backup import or reset moves the switch too; a language choice that makes
            // German served for the first time seeds it from the system languages.
            LanguagePrefs.GERMAN_SWISS_SPELLING -> { germanSwissSpelling = LanguagePrefs.germanSwissSpelling(prefs) }
            LanguagePrefs.PRIMARY, LanguagePrefs.SECONDARY, LanguagePrefs.MULTILANG -> refreshGermanSwissSpelling()
            // GH #147/#87: a backup import or reset changes this outside the switch; the Swipe
            // Typing master switch's disabled state reads it, so keep the state in step.
            "short_swipes_only" -> {
                shortSwipesOnly = prefs.getSafeBoolean(key, Defaults.SHORT_SWIPES_ONLY)
            }
            SwipeEngineRouter.Mode.PREF_KEY -> {
                // L1: case-canonical at read, matching Config.refresh — an imported "CTC"
                // must select the same dropdown row/knob visibility as "ctc".
                swipeEngineMode = prefs.getSafeString(key, Defaults.SWIPE_ENGINE_MODE)
                    .lowercase(java.util.Locale.ROOT)
            }
            "keyboard_height" -> {
                keyboardHeight = prefs.getSafeInt(key, Defaults.KEYBOARD_HEIGHT_PORTRAIT)
                refreshUnfoldedHeights()   // an unset inner height follows this one
            }
            KeyboardHeightPrefs.PORTRAIT_UNFOLDED, KeyboardHeightPrefs.LANDSCAPE_UNFOLDED -> {
                refreshUnfoldedHeights()
            }
            // GH #190: a backup import or reset must move the dropdown/slider too.
            "selection_delete_mode" -> { selectionDeleteMode = readSelectionDeleteMode() }
            "selection_delete_step_dp" -> { selectionDeleteStepDp = readSelectionDeleteStepDp() }
            "vibration_enabled" -> {
                vibrationEnabled = prefs.getSafeBoolean(key, Defaults.HAPTIC_ENABLED)
            }
            "debug_enabled" -> {
                debugEnabled = prefs.getSafeBoolean(key, Defaults.DEBUG_ENABLED)
                Logs.setDebugEnabled(debugEnabled)
            }
            "clipboard_history_enabled" -> {
                clipboardHistoryEnabled = prefs.getSafeBoolean(key, Defaults.CLIPBOARD_HISTORY_ENABLED)
            }
            "gif_enabled" -> {
                gifEnabled = prefs.getSafeBoolean(key, Defaults.GIF_ENABLED)
            }
            "autocapitalisation" -> {
                autoCapitalizationEnabled = prefs.getSafeBoolean(key, Defaults.AUTOCAPITALISATION)
            }
            "autocapitalize_i_words" -> {
                capitalizeIWords = prefs.getSafeBoolean(key, Defaults.AUTOCAPITALIZE_I_WORDS)
            }
            // Adaptive layout settings
            "keyboard_height_landscape" -> {
                keyboardHeightLandscape = prefs.getSafeInt(key, Defaults.KEYBOARD_HEIGHT_LANDSCAPE)
                refreshUnfoldedHeights()
            }
            MarginPrefKeys.BOTTOM_PORTRAIT -> {
                marginBottomPortrait = prefs.getSafeInt(key, Defaults.MARGIN_BOTTOM_PORTRAIT)
            }
            MarginPrefKeys.BOTTOM_LANDSCAPE -> {
                marginBottomLandscape = prefs.getSafeInt(key, Defaults.MARGIN_BOTTOM_LANDSCAPE)
            }
            MarginPrefKeys.LEFT_PORTRAIT -> {
                marginLeftPortrait = prefs.getSafeInt(key, Defaults.MARGIN_LEFT_PORTRAIT)
            }
            MarginPrefKeys.LEFT_LANDSCAPE -> {
                marginLeftLandscape = prefs.getSafeInt(key, Defaults.MARGIN_LEFT_LANDSCAPE)
            }
            MarginPrefKeys.RIGHT_PORTRAIT -> {
                marginRightPortrait = prefs.getSafeInt(key, Defaults.MARGIN_RIGHT_PORTRAIT)
            }
            MarginPrefKeys.RIGHT_LANDSCAPE -> {
                marginRightLandscape = prefs.getSafeInt(key, Defaults.MARGIN_RIGHT_LANDSCAPE)
            }
            // Gesture sensitivity settings
            "swipe_dist" -> {
                swipeDistance = prefs.getSafeString(key, Defaults.SWIPE_DIST).toIntOrNull() ?: Defaults.SWIPE_DIST_FALLBACK.toInt()
            }
            // Long press settings
            "longpress_timeout" -> {
                longPressTimeout = prefs.getSafeInt(key, Defaults.LONGPRESS_TIMEOUT)
            }
            "longpress_interval" -> {
                longPressInterval = prefs.getSafeInt(key, Defaults.LONGPRESS_INTERVAL)
            }
            "keyrepeat_enabled" -> {
                keyRepeatEnabled = prefs.getSafeBoolean(key, Defaults.KEYREPEAT_ENABLED)
            }
            // Visual customization settings
            "label_brightness" -> {
                labelBrightness = prefs.getSafeInt(key, Defaults.LABEL_BRIGHTNESS)
            }
            "keyboard_opacity" -> {
                keyboardOpacity = prefs.getSafeInt(key, Defaults.KEYBOARD_OPACITY)
            }
            "key_opacity" -> {
                keyOpacity = prefs.getSafeInt(key, Defaults.KEY_OPACITY)
            }
            "key_activated_opacity" -> {
                keyActivatedOpacity = prefs.getSafeInt(key, Defaults.KEY_ACTIVATED_OPACITY)
            }
            "key_border_opacity" -> {
                keyBorderOpacity = prefs.getSafeInt(key, Defaults.KEY_BORDER_OPACITY)
            }
            // Spacing and sizing settings
            "character_size" -> {
                characterSize = floatScaleToPercent(prefs.getSafeFloat(key, Defaults.CHARACTER_SIZE), Defaults.CHARACTER_SIZE)
            }
            "secondary_label_size_scale" -> {
                secondaryLabelSizeScale = floatScaleToPercent(prefs.getSafeFloat(key, Defaults.SECONDARY_LABEL_SIZE_SCALE), Defaults.SECONDARY_LABEL_SIZE_SCALE)
            }
            "key_vertical_margin" -> {
                keyVerticalMargin = floatScaleToPercent(prefs.getSafeFloat(key, Defaults.KEY_VERTICAL_MARGIN), Defaults.KEY_VERTICAL_MARGIN)
            }
            "key_horizontal_margin" -> {
                keyHorizontalMargin = floatScaleToPercent(prefs.getSafeFloat(key, Defaults.KEY_HORIZONTAL_MARGIN), Defaults.KEY_HORIZONTAL_MARGIN)
            }
            // Border customization settings
            "border_config" -> {
                borderConfigEnabled = prefs.getSafeBoolean(key, Defaults.BORDER_CONFIG)
            }
            "look_show_hints" -> {
                lookShowHints = prefs.getSafeBoolean(key, Defaults.LOOK_SHOW_HINTS)
            }
            "look_key_preview" -> {
                lookKeyPreview = prefs.getSafeBoolean(key, Defaults.LOOK_KEY_PREVIEW)
            }
            "look_space_language" -> {
                lookSpaceLanguage = prefs.getSafeBoolean(key, Defaults.LOOK_SPACE_LANGUAGE)
            }
            "look_backdrop_motion" -> {
                lookBackdropMotion = prefs.getSafeBoolean(key, Defaults.LOOK_BACKDROP_MOTION)
            }
            "look_motion_speed" -> {
                lookMotionSpeed = prefs.getSafeInt(key, Defaults.LOOK_MOTION_SPEED)
            }
            "look_motion_intensity" -> {
                lookMotionIntensity = prefs.getSafeInt(key, Defaults.LOOK_MOTION_INTENSITY)
            }
            "look_motion_twinkle" -> {
                lookMotionTwinkle = prefs.getSafeInt(key, Defaults.LOOK_MOTION_TWINKLE)
            }
            "look_scene_crisp" -> {
                lookSceneCrisp = prefs.getSafeBoolean(key, Defaults.LOOK_SCENE_CRISP)
            }
            "look_scene_true_black" -> {
                lookSceneTrueBlack = prefs.getSafeBoolean(key, Defaults.LOOK_SCENE_TRUE_BLACK)
            }
            "look_motion_resume_ms" -> {
                lookMotionResumeMs = prefs.getSafeInt(key, Defaults.LOOK_MOTION_RESUME_MS)
            }
            "look_motion_idle_s" -> {
                lookMotionIdleS = prefs.getSafeInt(key, Defaults.LOOK_MOTION_IDLE_S)
            }
            "look_motion_fps" -> {
                lookMotionFps = prefs.getSafeInt(key, Defaults.LOOK_MOTION_FPS)
            }
            "look_scene_overlay" -> {
                lookSceneOverlay = prefs.getSafeBoolean(key, Defaults.LOOK_SCENE_OVERLAY)
            }
            "custom_border_radius" -> {
                customBorderRadius = prefs.getSafeInt(key, Defaults.CUSTOM_BORDER_RADIUS)
            }
            "custom_border_line_width" -> {
                customBorderLineWidth = prefs.getSafeInt(key, Defaults.CUSTOM_BORDER_LINE_WIDTH)
            }
            // Behavior settings
            "lock_double_tap" -> {
                doubleTapLockShift = prefs.getSafeBoolean(key, Defaults.DOUBLE_TAP_LOCK_SHIFT)
            }
            "switch_input_immediate" -> {
                switchInputImmediate = prefs.getSafeBoolean(key, Defaults.SWITCH_INPUT_IMMEDIATE)
            }
            "enter_always_newline" -> {
                enterAlwaysNewline = prefs.getSafeBoolean(key, Defaults.ENTER_ALWAYS_NEWLINE)
            }
            // Number row and numpad settings
            "number_row" -> {
                numberRowMode = prefs.getSafeString(key, Defaults.NUMBER_ROW)
            }
            "show_numpad" -> {
                showNumpadMode = prefs.getSafeString(key, Defaults.SHOW_NUMPAD)
            }
            "numpad_layout" -> {
                numpadLayout = prefs.getSafeString(key, Defaults.NUMPAD_LAYOUT)
            }
            // F-6: the Pin Entry switch is backed by number_entry_layout now —
            // pin_entry_enabled is DEPRECATED (its only reader was Config.migrate's
            // one-time seeding, so the old switch changed nothing post-install).
            "number_entry_layout" -> {
                pinEntryEnabled = prefs.getSafeString(key, Defaults.NUMBER_ENTRY_LAYOUT) == "pin"
            }
            // Phase 1: Exposed Config.kt settings listeners
            "word_prediction_enabled" -> {
                wordPredictionEnabled = prefs.getSafeBoolean(key, Defaults.WORD_PREDICTION_ENABLED)
            }
            "suggestion_bar_opacity" -> {
                suggestionBarOpacity = Config.safeGetInt(prefs, key, Defaults.SUGGESTION_BAR_OPACITY)
            }
            "autocorrect_enabled" -> {
                autoCorrectEnabled = prefs.getSafeBoolean(key, Defaults.AUTOCORRECT_ENABLED)
            }
            "custom_terminal_packages" -> {
                customTerminalPackages = prefs.getSafeString(key, Defaults.CUSTOM_TERMINAL_PACKAGES)
            }
            "vibrate_duration" -> {
                vibrationDuration = prefs.getSafeInt(key, Defaults.VIBRATE_DURATION)
            }
            "vibrate_custom" -> {
                vibrateCustom = prefs.getSafeBoolean(key, Defaults.VIBRATE_CUSTOM)
            }
            "swipe_show_debug_scores" -> {
                swipeDebugEnabled = prefs.getSafeBoolean(key, Defaults.SWIPE_SHOW_DEBUG_SCORES)
            }
            // Phase 5: Gesture settings listeners
            "slider_sensitivity" -> {
                sliderSensitivity = prefs.getSafeString(key, Defaults.SLIDER_SENSITIVITY).toIntOrNull() ?: Defaults.SLIDER_SENSITIVITY_FALLBACK.toInt()
            }
            "swipe_final_autocorrect_enabled" -> {
                swipeFinalAutocorrectEnabled = prefs.getSafeBoolean(key, Defaults.SWIPE_FINAL_AUTOCORRECT_ENABLED)
            }
            "autocorrect_max_length_diff" -> {
                autocorrectMaxLengthDiff = Config.safeGetIntIn(prefs, key, Defaults.AUTOCORRECT_MAX_LENGTH_DIFF, SettingsRanges.AUTOCORRECT_MAX_LENGTH_DIFF)
            }
            "autocorrect_prefix_length" -> {
                autocorrectPrefixLength = Config.safeGetIntIn(prefs, key, Defaults.AUTOCORRECT_PREFIX_LENGTH, SettingsRanges.AUTOCORRECT_PREFIX_LENGTH)
            }
            // Ranking & Tuning group: any of its keys (a slider, a backup import, the group's
            // reset) re-reads the whole snapshot through the predictor's own clamped reader.
            in AutocorrectTuning.Keys.ALL_KEYS -> {
                autocorrectTuning = AutocorrectTuning.fromPrefs(prefs)
            }
            // ARC-051: no branches for swipe_fuzzy_match_mode, autocorrect_max_beam_candidates,
            // swipe_prediction_source, swipe_common_words_boost, swipe_top5000_boost or
            // swipe_rare_words_penalty. All six are in SettingsValidation.DEPRECATED_KEYS and
            // their SettingsActivity backing fields are gone; parsing them here only produced a
            // write no one read. ARC-085 removed swipe_correction_preset for the same reason
            // (its "Correction Style" dropdown never had a reader at all).
        }
}

internal fun SettingsActivity.loadCurrentSettings() {
        // Swipe typing master switch
        continuousSwipeEnabled = prefs.getSafeBoolean("continuous_swipe_enabled", Defaults.CONTINUOUS_SWIPE_ENABLED)
        swipeTypingEnabled = prefs.getSafeBoolean("swipe_typing_enabled", Defaults.SWIPE_TYPING_ENABLED)
        swipeOnPasswordFields = prefs.getSafeBoolean("swipe_on_password_fields", Defaults.SWIPE_ON_PASSWORD_FIELDS)

        // Swipe engine settings (swipe_engine_mode case-canonicalized — L1, see
        // handlePreferenceChanged). The #9 "does this layout support swipe" state was
        // removed with the neural engine (2026-08-18): every layout swipes now.
        swipeEngineMode = prefs.getSafeString(SwipeEngineRouter.Mode.PREF_KEY, Defaults.SWIPE_ENGINE_MODE)
            .lowercase(java.util.Locale.ROOT)
        swipeSmoothingWindow =
            Config.safeGetInt(prefs, "swipe_smoothing_window", Defaults.SWIPE_SMOOTHING_WINDOW)
                .coerceIn(SettingsRanges.SWIPE_SMOOTHING_WINDOW)
        fingerOcclusionOffset =
            Config.safeGetInt(prefs, "finger_occlusion_offset", Defaults.FINGER_OCCLUSION_OFFSET)
                .coerceIn(SettingsRanges.FINGER_OCCLUSION_OFFSET)
        swipeContextRescoring =
            prefs.getSafeBoolean("swipe_context_rescoring", Defaults.SWIPE_CONTEXT_RESCORING)

        // Appearance settings
        keyboardHeight = prefs.getSafeInt("keyboard_height", Defaults.KEYBOARD_HEIGHT_PORTRAIT)
        keyboardHeightLandscape = prefs.getSafeInt("keyboard_height_landscape", Defaults.KEYBOARD_HEIGHT_LANDSCAPE)
        refreshUnfoldedHeights()
        scaleNumpadHeight = prefs.getSafeBoolean("scale_numpad_height", Defaults.SCALE_NUMPAD_HEIGHT)

        // Adaptive layout settings (percentages)
        marginBottomPortrait = prefs.getSafeInt(MarginPrefKeys.BOTTOM_PORTRAIT, Defaults.MARGIN_BOTTOM_PORTRAIT)
        marginBottomLandscape = prefs.getSafeInt(MarginPrefKeys.BOTTOM_LANDSCAPE, Defaults.MARGIN_BOTTOM_LANDSCAPE)
        marginLeftPortrait = prefs.getSafeInt(MarginPrefKeys.LEFT_PORTRAIT, Defaults.MARGIN_LEFT_PORTRAIT)
        marginLeftLandscape = prefs.getSafeInt(MarginPrefKeys.LEFT_LANDSCAPE, Defaults.MARGIN_LEFT_LANDSCAPE)
        marginRightPortrait = prefs.getSafeInt(MarginPrefKeys.RIGHT_PORTRAIT, Defaults.MARGIN_RIGHT_PORTRAIT)
        marginRightLandscape = prefs.getSafeInt(MarginPrefKeys.RIGHT_LANDSCAPE, Defaults.MARGIN_RIGHT_LANDSCAPE)

        // Visual customization settings
        labelBrightness = prefs.getSafeInt("label_brightness", Defaults.LABEL_BRIGHTNESS)
        keyboardOpacity = prefs.getSafeInt("keyboard_opacity", Defaults.KEYBOARD_OPACITY)
        keyOpacity = prefs.getSafeInt("key_opacity", Defaults.KEY_OPACITY)
        keyActivatedOpacity = prefs.getSafeInt("key_activated_opacity", Defaults.KEY_ACTIVATED_OPACITY)
        keyBorderOpacity = prefs.getSafeInt("key_border_opacity", Defaults.KEY_BORDER_OPACITY)

        // Spacing and sizing settings
        characterSize = floatScaleToPercent(prefs.getSafeFloat("character_size", Defaults.CHARACTER_SIZE), Defaults.CHARACTER_SIZE)
        secondaryLabelSizeScale = floatScaleToPercent(prefs.getSafeFloat("secondary_label_size_scale", Defaults.SECONDARY_LABEL_SIZE_SCALE), Defaults.SECONDARY_LABEL_SIZE_SCALE)
        keyVerticalMargin = floatScaleToPercent(prefs.getSafeFloat("key_vertical_margin", Defaults.KEY_VERTICAL_MARGIN), Defaults.KEY_VERTICAL_MARGIN)
        keyHorizontalMargin = floatScaleToPercent(prefs.getSafeFloat("key_horizontal_margin", Defaults.KEY_HORIZONTAL_MARGIN), Defaults.KEY_HORIZONTAL_MARGIN)

        // Border customization settings
        borderConfigEnabled = prefs.getSafeBoolean("border_config", Defaults.BORDER_CONFIG)
        lookShowHints = prefs.getSafeBoolean("look_show_hints", Defaults.LOOK_SHOW_HINTS)
        lookKeyPreview = prefs.getSafeBoolean("look_key_preview", Defaults.LOOK_KEY_PREVIEW)
        lookSpaceLanguage = prefs.getSafeBoolean("look_space_language", Defaults.LOOK_SPACE_LANGUAGE)
        lookBackdropMotion = prefs.getSafeBoolean("look_backdrop_motion", Defaults.LOOK_BACKDROP_MOTION)
        lookMotionSpeed = prefs.getSafeInt("look_motion_speed", Defaults.LOOK_MOTION_SPEED)
        lookMotionIntensity = prefs.getSafeInt("look_motion_intensity", Defaults.LOOK_MOTION_INTENSITY)
        lookMotionTwinkle = prefs.getSafeInt("look_motion_twinkle", Defaults.LOOK_MOTION_TWINKLE)
        lookSceneCrisp = prefs.getSafeBoolean("look_scene_crisp", Defaults.LOOK_SCENE_CRISP)
        lookSceneTrueBlack = prefs.getSafeBoolean("look_scene_true_black", Defaults.LOOK_SCENE_TRUE_BLACK)
        lookMotionResumeMs = prefs.getSafeInt("look_motion_resume_ms", Defaults.LOOK_MOTION_RESUME_MS)
        lookMotionIdleS = prefs.getSafeInt("look_motion_idle_s", Defaults.LOOK_MOTION_IDLE_S)
        lookMotionFps = prefs.getSafeInt("look_motion_fps", Defaults.LOOK_MOTION_FPS)
        lookSceneOverlay = prefs.getSafeBoolean("look_scene_overlay", Defaults.LOOK_SCENE_OVERLAY)
        customBorderRadius = prefs.getSafeInt("custom_border_radius", Defaults.CUSTOM_BORDER_RADIUS)
        customBorderLineWidth = prefs.getSafeInt("custom_border_line_width", Defaults.CUSTOM_BORDER_LINE_WIDTH)

        // Input behavior settings
        vibrationEnabled = prefs.getSafeBoolean("vibration_enabled", Defaults.HAPTIC_ENABLED)
        clipboardHistoryEnabled = prefs.getSafeBoolean("clipboard_history_enabled", Defaults.CLIPBOARD_HISTORY_ENABLED)
        // An older import left the limits as String: store them as the Int they are, once.
        ClipboardHistoryLimits.rewriteStoredTextAsInt(prefs)
        // The three clipboard limits are STORED as Int, as the sliders write them (Note10+ r17,
        // 2026-11-26: a String read logged a type warning each time); getSafeInt also takes the
        // numeric String an older import left. `ConfigMistypedPrefDriftTest` pins one type per key.
        clipboardHistoryLimit = prefs.getSafeInt("clipboard_history_limit", Defaults.CLIPBOARD_HISTORY_LIMIT_FALLBACK)
        clipboardHistoryDuration = prefs.getSafeString("clipboard_history_duration", Defaults.CLIPBOARD_HISTORY_DURATION).toIntOrNull() ?: Defaults.CLIPBOARD_HISTORY_DURATION_FALLBACK
        clipboardPaneHeightPercent = Config.safeGetInt(prefs, "clipboard_pane_height_percent", Defaults.CLIPBOARD_PANE_HEIGHT_PERCENT)
            .coerceIn(SettingsRanges.CLIPBOARD_PANE_HEIGHT_PERCENT)
        clipboardMaxItemSizeKb = prefs.getSafeInt("clipboard_max_item_size_kb", Defaults.CLIPBOARD_MAX_ITEM_SIZE_KB_FALLBACK)
            .coerceIn(SettingsRanges.CLIPBOARD_MAX_ITEM_SIZE_KB.first, SettingsRanges.CLIPBOARD_MAX_ITEM_SIZE_KB.last)
        // F-10: BIDIRECTIONAL write-back of any out-of-range stored value. The old
        // `<` guard migrated only OVERSIZE legacy values (5000KB-era), so an
        // imported sub-64 value displayed as "64KB" here while the clipboard
        // service enforced the raw value indefinitely. Only fires when the key
        // actually holds a numeric value that disagrees with the clamp.
        val storedMaxItemSizeKb = if (prefs.contains("clipboard_max_item_size_kb")) {
            prefs.getSafeInt("clipboard_max_item_size_kb", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
        } else null
        if (storedMaxItemSizeKb != null && storedMaxItemSizeKb != clipboardMaxItemSizeKb) {
            saveSetting("clipboard_max_item_size_kb", clipboardMaxItemSizeKb)
        }
        clipboardLimitType = prefs.getSafeString("clipboard_limit_type", Defaults.CLIPBOARD_LIMIT_TYPE)
        clipboardSizeLimitMb = prefs.getSafeInt("clipboard_size_limit_mb", Defaults.CLIPBOARD_SIZE_LIMIT_MB_FALLBACK)
            .coerceIn(SettingsRanges.CLIPBOARD_SIZE_LIMIT_MB)
        clipboardExcludePasswordManagers = prefs.getSafeBoolean("clipboard_exclude_password_managers", Defaults.CLIPBOARD_EXCLUDE_PASSWORD_MANAGERS)
        clipboardRespectSensitiveFlag = prefs.getSafeBoolean("clipboard_respect_sensitive_flag", Defaults.CLIPBOARD_RESPECT_SENSITIVE_FLAG)
        clipboardTextOnly = prefs.getSafeBoolean("clipboard_text_only", Defaults.CLIPBOARD_TEXT_ONLY)
        // F-8: media capture toggle + size cap (clamped through the shared range,
        // same value Config.refresh enforces at the read site).
        clipboardMediaEnabled = prefs.getSafeBoolean("clipboard_media_enabled", Defaults.CLIPBOARD_MEDIA_ENABLED)
        clipboardMaxMediaSizeMb = prefs.getSafeInt("clipboard_max_media_size_mb", Defaults.CLIPBOARD_MAX_MEDIA_SIZE_MB)
            .coerceIn(SettingsRanges.CLIPBOARD_MAX_MEDIA_SIZE_MB.first, SettingsRanges.CLIPBOARD_MAX_MEDIA_SIZE_MB.last)
        clipboardPinnedEnabled = prefs.getSafeBoolean("clipboard_pinned_enabled", Defaults.CLIPBOARD_PINNED_ENABLED)
        clipboardTodoEnabled = prefs.getSafeBoolean("clipboard_todo_enabled", Defaults.CLIPBOARD_TODO_ENABLED)
        clipboardSwipeDeleteEnabled = prefs.getSafeBoolean("clipboard_swipe_delete_enabled", Defaults.CLIPBOARD_SWIPE_DELETE_ENABLED)
        // #156: PROCESS_TEXT selection-toolbar entry point — opt-in, default false (design §6.6).
        clipboardPrivateCopyToolbarEnabled = prefs.getSafeBoolean(PrivateCopyProcessTextActivity.PREF_TOOLBAR_ENABLED, Defaults.CLIPBOARD_PRIVATE_COPY_TOOLBAR_ENABLED)
        // ARC-037: the PROCESS_TEXT confirmation toast — opt-OUT, default true.
        clipboardPrivateCopyToastEnabled = prefs.getSafeBoolean(PrivateCopyProcessTextActivity.PREF_TOAST_ENABLED, Defaults.CLIPBOARD_PRIVATE_COPY_TOAST_ENABLED)
        // Reconcile the OS component-enabled state with the persisted pref (e.g. after a restore or
        // reinstall the manifest default is disabled, but the pref may say the user opted in).
        setPrivateCopyToolbarComponentEnabled(clipboardPrivateCopyToolbarEnabled)

        // URL sanitization toggles (Chunk 4) — the same Defaults constants Config reads
        clipboardSanitizeLinksEnabled = prefs.getSafeBoolean("clipboard_sanitize_links_enabled", Defaults.CLIPBOARD_SANITIZE_LINKS_ENABLED)
        clipboardEmbedEnrichEnabled = prefs.getSafeBoolean("clipboard_embed_enrich_enabled", Defaults.CLIPBOARD_EMBED_ENRICH_ENABLED)
        clipboardCustomRulesEnabled = prefs.getSafeBoolean("clipboard_custom_rules_enabled", Defaults.CLIPBOARD_CUSTOM_RULES_ENABLED)
        clipboardSanitizeSystemClipboard = prefs.getSafeBoolean("clipboard_sanitize_system_clipboard", Defaults.CLIPBOARD_SANITIZE_SYSTEM_CLIPBOARD)
        clipboardCustomRulesUri = Config.safeGetString(prefs, "clipboard_custom_rules_uri", "").takeIf { it.isNotEmpty() }
        // Status text reflects the on-disk copy of custom.substitutions.json (read off the main thread).
        refreshCustomRulesStatus()

        // GIF Panel
        gifEnabled = prefs.getSafeBoolean("gif_enabled", Defaults.GIF_ENABLED)
        gifGiphyEnabled = tribixbite.cleverkeys.gif.giphy.GiphyConfig.isEnabled(prefs)
        gifGiphyHasKey = tribixbite.cleverkeys.gif.giphy.GiphyConfig.hasApiKey(this)
        gifThumbnailColumns = Config.safeGetInt(prefs, "gif_thumbnail_columns", Defaults.GIF_THUMBNAIL_COLUMNS)
            .coerceIn(SettingsRanges.GIF_THUMBNAIL_COLUMNS)
        refreshInstalledGifPacks()
        suggestionBarEmojiButton = prefs.getSafeBoolean(
            tribixbite.cleverkeys.SuggestionBarPane.PREF_EMOJI_BUTTON, true
        )
        suggestionBarVoiceButton = prefs.getSafeBoolean(
            tribixbite.cleverkeys.SuggestionBarPane.PREF_VOICE_BUTTON, true
        )
        suggestionBarEmojiSuggestions = prefs.getSafeBoolean(
            tribixbite.cleverkeys.EmojiSuggestionProvider.PREF_EMOJI_SUGGESTIONS,
            tribixbite.cleverkeys.EmojiSuggestionProvider.DEFAULT_ENABLED,
        )
        suggestionBarClipboardChip = prefs.getSafeBoolean(
            tribixbite.cleverkeys.clipboard.ClipboardSuggestionPolicy.PREF_CLIPBOARD_CHIP,
            tribixbite.cleverkeys.clipboard.ClipboardSuggestionPolicy.DEFAULT_ENABLED,
        )

        autoCapitalizationEnabled = prefs.getSafeBoolean("autocapitalisation", Defaults.AUTOCAPITALISATION)
        capitalizeIWords = prefs.getSafeBoolean("autocapitalize_i_words", Defaults.AUTOCAPITALIZE_I_WORDS)

        // Gesture sensitivity settings
        swipeDistance = prefs.getSafeString("swipe_dist", Defaults.SWIPE_DIST).toIntOrNull() ?: Defaults.SWIPE_DIST_FALLBACK.toInt()
        sliderSensitivity = prefs.getSafeString("slider_sensitivity", Defaults.SLIDER_SENSITIVITY).toIntOrNull() ?: Defaults.SLIDER_SENSITIVITY_FALLBACK.toInt()

        // Long press settings
        longPressTimeout = prefs.getSafeInt("longpress_timeout", Defaults.LONGPRESS_TIMEOUT)
        longPressInterval = prefs.getSafeInt("longpress_interval", Defaults.LONGPRESS_INTERVAL)
        keyRepeatEnabled = prefs.getSafeBoolean("keyrepeat_enabled", Defaults.KEYREPEAT_ENABLED)
        keyRepeatBackspaceOnly = prefs.getSafeBoolean("keyrepeat_backspace_only", Defaults.KEYREPEAT_BACKSPACE_ONLY)

        // Behavior settings
        doubleTapLockShift = prefs.getSafeBoolean("lock_double_tap", Defaults.DOUBLE_TAP_LOCK_SHIFT)
        switchInputImmediate = prefs.getSafeBoolean("switch_input_immediate", Defaults.SWITCH_INPUT_IMMEDIATE)
        enterAlwaysNewline = prefs.getSafeBoolean("enter_always_newline", Defaults.ENTER_ALWAYS_NEWLINE)
        smartPunctuationEnabled = prefs.getSafeBoolean("smart_punctuation", Defaults.SMART_PUNCTUATION)
        spaceBeforeOpeningPunctuation = prefs.getSafeBoolean(
            "space_before_opening_punctuation", Defaults.SPACE_BEFORE_OPENING_PUNCTUATION,
        )

        // Gesture tuning settings. The integer ones clamp exactly as Config.refresh does (A9), so
        // the screen shows the value the keyboard uses.
        tapDurationThreshold = Config.safeGetIntIn(prefs, "tap_duration_threshold", Defaults.TAP_DURATION_THRESHOLD,
            SettingsRanges.TAP_DURATION_THRESHOLD)
        doubleSpaceToPeriod = prefs.getSafeBoolean("double_space_to_period", Defaults.DOUBLE_SPACE_TO_PERIOD)
        doubleSpaceThreshold = Config.safeGetIntIn(prefs, "double_space_threshold", Defaults.DOUBLE_SPACE_THRESHOLD,
            SettingsRanges.ImportEnvelope.DOUBLE_SPACE_THRESHOLD)
        swipeMinDistance = Config.safeGetIntIn(prefs, SwipeMinDistance.PREF_KEY, Defaults.SWIPE_MIN_DISTANCE_PERCENT,
            SettingsRanges.SWIPE_MIN_DISTANCE_PERCENT)
        swipeMinKeyDistance = Config.safeGetFloat(prefs, "swipe_min_key_distance", Defaults.SWIPE_MIN_KEY_DISTANCE)
        swipeMinDwellTime = Config.safeGetIntIn(prefs, "swipe_min_dwell_time", Defaults.SWIPE_MIN_DWELL_TIME,
            SettingsRanges.SWIPE_MIN_DWELL_TIME)
        swipeNoiseThreshold = Config.safeGetFloat(prefs, "swipe_noise_threshold", Defaults.SWIPE_NOISE_THRESHOLD)
        swipeHighVelocityThreshold = Config.safeGetFloat(prefs, "swipe_high_velocity_threshold", Defaults.SWIPE_HIGH_VELOCITY_THRESHOLD)
        sliderSpeedSmoothing = Config.safeGetFloat(prefs, "slider_speed_smoothing", Defaults.SLIDER_SPEED_SMOOTHING)
        sliderSpeedMax = Config.safeGetFloat(prefs, "slider_speed_max", Defaults.SLIDER_SPEED_MAX)

        // Number row and numpad settings
        numberRowMode = prefs.getSafeString("number_row", Defaults.NUMBER_ROW)
        showNumpadMode = prefs.getSafeString("show_numpad", Defaults.SHOW_NUMPAD)
        numpadLayout = prefs.getSafeString("numpad_layout", Defaults.NUMPAD_LAYOUT)
        // F-6: derive from the key the runtime reads (see handlePreferenceChanged).
        pinEntryEnabled = prefs.getSafeString("number_entry_layout", Defaults.NUMBER_ENTRY_LAYOUT) == "pin"

        // Advanced settings
        debugEnabled = prefs.getSafeBoolean("debug_enabled", Defaults.DEBUG_ENABLED)

        // Phase 1: Load exposed Config.kt settings
        wordPredictionEnabled = prefs.getSafeBoolean("word_prediction_enabled", Defaults.WORD_PREDICTION_ENABLED)
        autoSpaceAfterSuggestion = prefs.getSafeBoolean("auto_space_after_suggestion", Defaults.AUTO_SPACE_AFTER_SUGGESTION)
        autoSpaceBeforeSuggestion = prefs.getSafeBoolean("auto_space_before_suggestion", Defaults.AUTO_SPACE_BEFORE_SUGGESTION)
        showExactTypedWord = prefs.getSafeBoolean("show_exact_typed_word", Defaults.SHOW_EXACT_TYPED_WORD)
        backspaceUndoSwipe = prefs.getSafeBoolean("backspace_undo_swipe", Defaults.BACKSPACE_UNDO_SWIPE)
        backspaceUndoAutocorrect = prefs.getSafeBoolean("backspace_undo_autocorrect", Defaults.BACKSPACE_UNDO_AUTOCORRECT)
        deleteWordUrlPairs = prefs.getSafeBoolean("delete_word_url_pairs", Defaults.DELETE_WORD_URL_PAIRS)
        suggestionBarOpacity = Config.safeGetInt(prefs, "suggestion_bar_opacity", Defaults.SUGGESTION_BAR_OPACITY)
        autoCorrectEnabled = prefs.getSafeBoolean("autocorrect_enabled", Defaults.AUTOCORRECT_ENABLED)
        customTerminalPackages = prefs.getSafeString("custom_terminal_packages", Defaults.CUSTOM_TERMINAL_PACKAGES)
        imeDefaultPromptEnabled = prefs.getSafeBoolean("ime_default_prompt_enabled", Defaults.IME_DEFAULT_PROMPT_ENABLED)
        vibrationDuration = prefs.getSafeInt("vibrate_duration", Defaults.VIBRATE_DURATION)
        vibrateCustom = prefs.getSafeBoolean("vibrate_custom", Defaults.VIBRATE_CUSTOM)
        // Per-event haptic feedback
        hapticKeyPress = prefs.getSafeBoolean("haptic_key_press", Defaults.HAPTIC_KEY_PRESS)
        hapticPredictionTap = prefs.getSafeBoolean("haptic_prediction_tap", Defaults.HAPTIC_PREDICTION_TAP)
        hapticTrackpointActivate = prefs.getSafeBoolean("haptic_trackpoint_activate", Defaults.HAPTIC_TRACKPOINT_ACTIVATE)
        hapticLongPress = prefs.getSafeBoolean("haptic_long_press", Defaults.HAPTIC_LONG_PRESS)
        hapticSwipeComplete = prefs.getSafeBoolean("haptic_swipe_complete", Defaults.HAPTIC_SWIPE_COMPLETE)
        swipeDebugEnabled = prefs.getSafeBoolean("swipe_show_debug_scores", Defaults.SWIPE_SHOW_DEBUG_SCORES)

        // Swipe Corrections settings
        swipeFinalAutocorrectEnabled = prefs.getSafeBoolean("swipe_final_autocorrect_enabled", Defaults.SWIPE_FINAL_AUTOCORRECT_ENABLED)
        autocorrectMaxLengthDiff = Config.safeGetIntIn(prefs, "autocorrect_max_length_diff", Defaults.AUTOCORRECT_MAX_LENGTH_DIFF,
            SettingsRanges.AUTOCORRECT_MAX_LENGTH_DIFF)
        autocorrectPrefixLength = Config.safeGetIntIn(prefs, "autocorrect_prefix_length", Defaults.AUTOCORRECT_PREFIX_LENGTH,
            SettingsRanges.AUTOCORRECT_PREFIX_LENGTH)
        autocorrectTuning = AutocorrectTuning.fromPrefs(prefs)
        // ARC-051 (six keys) + ARC-085 (swipe_correction_preset): the DEPRECATED_KEYS that used
        // to be read here are not loaded at all — see the note on the removed SettingsActivity
        // fields.

        // Swipe trail appearance settings
        swipeTrailEnabled = prefs.getSafeBoolean("swipe_trail_enabled", Defaults.SWIPE_TRAIL_ENABLED)
        swipeTrailEffect = prefs.getSafeString("swipe_trail_effect", Defaults.SWIPE_TRAIL_EFFECT)
        swipeTrailColor = prefs.getSafeInt("swipe_trail_color", Defaults.SWIPE_TRAIL_COLOR)
        swipeTrailWidth = prefs.getSafeFloat("swipe_trail_width", Defaults.SWIPE_TRAIL_WIDTH)
        swipeTrailGlowRadius = prefs.getSafeFloat("swipe_trail_glow_radius", Defaults.SWIPE_TRAIL_GLOW_RADIUS)

        // Word Prediction Advanced settings
        contextAwarePredictionsEnabled = prefs.getSafeBoolean("context_aware_predictions_enabled", Defaults.CONTEXT_AWARE_PREDICTIONS_ENABLED)
        personalizedLearningEnabled = prefs.getSafeBoolean("personalized_learning_enabled", Defaults.PERSONALIZED_LEARNING_ENABLED)
        nextWordPredictionEnabled = prefs.getSafeBoolean("next_word_prediction_enabled", Defaults.NEXT_WORD_PREDICTION_ENABLED)
        contextSource = prefs.getSafeString("context_source", Defaults.CONTEXT_SOURCE)
        personalizationWeight = Config.safeGetFloat(prefs, "personalization_weight", Defaults.PERSONALIZATION_WEIGHT)
            .coerceInFinite(SettingsRanges.PERSONALIZATION_WEIGHT, Defaults.PERSONALIZATION_WEIGHT)
        personalizationMaxWords = Config.safeGetIntIn(prefs, "personalization_max_words", Defaults.PERSONALIZATION_MAX_WORDS,
            SettingsRanges.PERSONALIZATION_MAX_WORDS)
        learningAggression = prefs.getSafeString("learning_aggression", Defaults.LEARNING_AGGRESSION)
        predictionContextBoost = Config.safeGetFloat(prefs, "prediction_context_boost", Defaults.PREDICTION_CONTEXT_BOOST)
            .coerceInFinite(SettingsRanges.PREDICTION_CONTEXT_BOOST, Defaults.PREDICTION_CONTEXT_BOOST)
        predictionFrequencyScale = Config.safeGetFloat(prefs, "prediction_frequency_scale", Defaults.PREDICTION_FREQUENCY_SCALE)
            .coerceInFinite(SettingsRanges.PREDICTION_FREQUENCY_SCALE, Defaults.PREDICTION_FREQUENCY_SCALE)

        // Auto-correction advanced settings
        autocorrectMinWordLength = Config.safeGetInt(prefs, "autocorrect_min_word_length", Defaults.AUTOCORRECT_MIN_WORD_LENGTH)
        autocorrectCharMatchThreshold = Config.safeGetFloat(prefs, "autocorrect_char_match_threshold", Defaults.AUTOCORRECT_CHAR_MATCH_THRESHOLD)
        autocorrectMinFrequency = Config.safeGetInt(prefs, "autocorrect_confidence_min_frequency", Defaults.AUTOCORRECT_MIN_FREQUENCY)

        // Multi-language settings
        multiLangEnabled = prefs.getSafeBoolean(LanguagePrefs.MULTILANG, Defaults.ENABLE_MULTILANG)
        primaryLanguage = prefs.getSafeString(LanguagePrefs.PRIMARY, Defaults.PRIMARY_LANGUAGE)
        secondaryLanguage = prefs.getSafeString(LanguagePrefs.SECONDARY, Defaults.SECONDARY_LANGUAGE)
        autoDetectLanguage = prefs.getSafeBoolean("pref_auto_detect_language", Defaults.AUTO_DETECT_LANGUAGE)
        languageDetectionSensitivity = Config.safeGetFloat(prefs, "pref_language_detection_sensitivity", Defaults.LANGUAGE_DETECTION_SENSITIVITY)
            .coerceInFinite(SettingsRanges.LANGUAGE_DETECTION_SENSITIVITY, Defaults.LANGUAGE_DETECTION_SENSITIVITY)
        secondaryPredictionWeight = Config.safeGetFloat(prefs, "pref_secondary_prediction_weight", Defaults.SECONDARY_PREDICTION_WEIGHT)
            .coerceInFinite(SettingsRanges.SECONDARY_PREDICTION_WEIGHT, Defaults.SECONDARY_PREDICTION_WEIGHT)
        primaryLanguageAlt = prefs.getSafeString(LanguagePrefs.PRIMARY_ALT, Defaults.PRIMARY_LANGUAGE_ALT)
        secondaryLanguageAlt = prefs.getSafeString(LanguagePrefs.SECONDARY_ALT, Defaults.SECONDARY_LANGUAGE_ALT)

        // Detect available V2 dictionaries for secondary language options
        availableSecondaryLanguages = detectAvailableV2Dictionaries()

        // Load installed language packs
        refreshInstalledLanguagePacks()
        refreshBoundLayoutLanguages()
        refreshGermanSwissSpelling()

        // Privacy settings - collection OFF by default (CleverKeys is fully offline);
        // the MASTER on-device learning gate defaults ON (it is the opt-OUT)
        onDeviceLearningEnabled = prefs.getSafeBoolean("on_device_learning_enabled", Defaults.ON_DEVICE_LEARNING_ENABLED)
        nextWordUseLearned = prefs.getSafeBoolean("next_word_use_learned", Defaults.NEXT_WORD_USE_LEARNED)
        completionsUseLearned = prefs.getSafeBoolean("completions_use_learned", Defaults.COMPLETIONS_USE_LEARNED)
        nextWordUseLearnedIncognito = prefs.getSafeBoolean("next_word_use_learned_incognito", Defaults.NEXT_WORD_USE_LEARNED_INCOGNITO)
        completionsUseLearnedIncognito = prefs.getSafeBoolean("completions_use_learned_incognito", Defaults.COMPLETIONS_USE_LEARNED_INCOGNITO)
        privacyCollectSwipe = prefs.getSafeBoolean("privacy_collect_swipe", Defaults.PRIVACY_COLLECT_SWIPE)
        privacyCollectPerformance = prefs.getSafeBoolean("privacy_collect_performance", Defaults.PRIVACY_COLLECT_PERFORMANCE)

        // Short gesture settings
        shortGesturesEnabled = prefs.getSafeBoolean("short_gestures_enabled", Defaults.SHORT_GESTURES_ENABLED)
        shortGestureMinDistance = Config.safeGetInt(prefs, "short_gesture_min_distance", Defaults.SHORT_GESTURE_MIN_DISTANCE)
        shortGestureMaxDistance = Config.safeGetInt(prefs, "short_gesture_max_distance", Defaults.SHORT_GESTURE_MAX_DISTANCE)
            .coerceIn(SettingsRanges.SHORT_GESTURE_MAX_DISTANCE) // the slider shows the value Config applies
        shortSwipesOnly = prefs.getSafeBoolean("short_swipes_only", Defaults.SHORT_SWIPES_ONLY)

        // Subkey popover settings
        subkeyPopoverEnabled = prefs.getSafeBoolean("subkey_popover_enabled", Defaults.SUBKEY_POPOVER_ENABLED)
        subkeyPopoverNeutralWidth = Config.safeGetIntIn(prefs, "subkey_popover_neutral_width", Defaults.SUBKEY_POPOVER_NEUTRAL_WIDTH,
            SettingsRanges.SUBKEY_POPOVER_NEUTRAL_PERCENT)
        subkeyPopoverNeutralHeight = Config.safeGetIntIn(prefs, "subkey_popover_neutral_height", Defaults.SUBKEY_POPOVER_NEUTRAL_HEIGHT,
            SettingsRanges.SUBKEY_POPOVER_NEUTRAL_PERCENT)

        // Selection-delete mode settings
        selectionDeleteVerticalThreshold = Config.safeGetIntIn(prefs, "selection_delete_vertical_threshold",
            Defaults.SELECTION_DELETE_VERTICAL_THRESHOLD, SettingsRanges.SELECTION_DELETE_VERTICAL_THRESHOLD)
        selectionDeleteVerticalSpeed = Config.safeGetFloat(prefs, "selection_delete_vertical_speed", Defaults.SELECTION_DELETE_VERTICAL_SPEED)
        selectionDeleteMode = readSelectionDeleteMode()
        selectionDeleteStepDp = readSelectionDeleteStepDp()

        // Swipe debug advanced settings
        swipeDebugDetailedLogging = prefs.getSafeBoolean("swipe_debug_detailed_logging", Defaults.SWIPE_DEBUG_DETAILED_LOGGING)
        suggestionProvenanceMarkers = prefs.getSafeBoolean("suggestion_provenance_markers", Defaults.SUGGESTION_PROVENANCE_MARKERS)
}

/**
 * GH #190: the stored backspace-swipe mode, canonicalised exactly as `Config.refresh` reads
 * it — anything other than "follow" is the speed-by-distance default.
 */
private fun SettingsActivity.readSelectionDeleteMode(): String =
    if (prefs.getSafeString("selection_delete_mode", Defaults.SELECTION_DELETE_MODE)
            .lowercase(java.util.Locale.ROOT) == Defaults.SELECTION_DELETE_MODE_FOLLOW
    ) Defaults.SELECTION_DELETE_MODE_FOLLOW else Defaults.SELECTION_DELETE_MODE_SPEED

/** GH #190: the stored follow-finger step, clamped like `Config.refresh` clamps it. */
private fun SettingsActivity.readSelectionDeleteStepDp(): Int =
    Config.safeGetInt(prefs, "selection_delete_step_dp", Defaults.SELECTION_DELETE_STEP_DP)
        .coerceIn(SettingsRanges.SELECTION_DELETE_STEP_DP)

internal fun SettingsActivity.saveSetting(key: String, value: Any) {
        val _self = this  // capture extension receiver for use inside non-inline lambdas
        lifecycleScope.launch {
            try {
                val editor = prefs.edit()
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                    is Long -> editor.putLong(key, value)
                }
                editor.apply()

                // Update configuration object
                _self.updateConfigFromSettings()

                // Broadcast language changes so other activities can refresh
                if (key in LanguagePrefs.SERVING_KEYS) {
                    LocalBroadcastManager.getInstance(_self)
                        .sendBroadcast(Intent("tribixbite.cleverkeys.LANGUAGE_CHANGED"))
                }

                // The value only in verbose builds (learning-toggle audit G5, 2026-11-29): values
                // include custom terminal package names and other user-entered text.
                if (tribixbite.cleverkeys.BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    android.util.Log.d(SettingsActivity.TAG, "Setting saved: $key = $value")
                }

            } catch (e: Exception) {
                android.util.Log.e(SettingsActivity.TAG, "Error saving setting: $key", e)
                Toast.makeText(_self,
                    _self.getString(R.string.settings_toast_error_saving, e.message ?: ""),
                    Toast.LENGTH_SHORT).show()
            }
        }
}

/**
 * D2: bring [SettingsActivity.germanSwissSpelling] in step with the stored preference, first
 * giving the preference its one-time value when German is selected (primary, secondary with
 * Multi-Language on, or a layout's bound language) and the key is still absent
 * ([LanguagePrefs.seedGermanSwissSpelling]: on for a de-CH / de-LI system language). Reads the
 * STORED language choice: this process may not have the keyboard's Config.
 */
internal fun SettingsActivity.refreshGermanSwissSpelling() {
    try {
        val user = LanguagePrefs.userLanguages(prefs)
        LanguagePrefs.seedGermanSwissSpelling(
            prefs,
            listOf(user.primary, user.secondary) + boundLayoutLanguages,
            LanguagePrefs.systemLocales(resources.configuration),
        )
    } catch (e: Exception) {
        android.util.Log.w(SettingsActivity.TAG, "Swiss spelling seed failed", e)
    }
    germanSwissSpelling = LanguagePrefs.germanSwissSpelling(prefs)
}

/** Re-reads the effective inner-screen heights (following the outer value while unset). */
internal fun SettingsActivity.refreshUnfoldedHeights() {
    keyboardHeightUnfolded = KeyboardHeightPrefs.percent(prefs, landscape = false, unfolded = true)
    keyboardHeightLandscapeUnfolded = KeyboardHeightPrefs.percent(prefs, landscape = true, unfolded = true)
}

internal fun SettingsActivity.updateConfigFromSettings() {
        // Update global config from current settings
        // Note: Config.theme uses R.style.* resource IDs, converted from theme name
        // vibrate_custom is intentionally NOT set here — it is only set to true when the
        // user explicitly drags the duration slider. Mapping vibrationEnabled → vibrate_custom
        // was the root cause of #154 (it forced every user into the slow createOneShot path).
        // keyboardHeightPercent is deliberately NOT set here — it is orientation-resolved
        // (keyboard_height / keyboard_height_landscape / *_unfolded) and Config.refresh(),
        // fired by the ConfigurationManager SharedPreferences listener during the same
        // apply(), is the only writer that knows which of the four keys applies right now.
        // Mapping the portrait slider state into it made every saveSetting() call stomp the
        // landscape height with the portrait value — root cause of #161 (portrait slider
        // controlled both orientations, landscape slider appeared dead). Same bug shape as
        // the #154 vibrate_custom stomp documented above; pinned by
        // KeyboardHeightOrientationDriftTest.
        config.apply {
            swipe_engine_mode = swipeEngineMode
            swipe_context_rescoring = swipeContextRescoring
            // Swipe corrections settings (these update the Config object)
            swipe_final_autocorrect_enabled = swipeFinalAutocorrectEnabled
            autocorrect_max_length_diff = autocorrectMaxLengthDiff
            autocorrect_prefix_length = autocorrectPrefixLength
            autocorrect_tuning = autocorrectTuning
            // swipe_fuzzy_match_mode, autocorrect_max_beam_candidates and the three word-scoring
            // multipliers were pushed here too. Their Config fields are gone: every consumer
            // died with OptimizedVocabulary, so the fields were being written on every settings
            // change and read by nothing.
        }
}
