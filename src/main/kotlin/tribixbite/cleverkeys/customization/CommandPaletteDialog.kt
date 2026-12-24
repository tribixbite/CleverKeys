package tribixbite.cleverkeys.customization

import tribixbite.cleverkeys.ResourcesResultText
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import android.view.ViewGroup
import android.view.WindowManager
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import android.content.ClipboardManager
import android.content.Context
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SubLabelSizing
import tribixbite.cleverkeys.Theme

/** How many characters of a custom-text action are echoed back in the confirmation dialog. */
private const val TEXT_PREVIEW_CHARS = 30

/** Stand-in shown when a timestamp pattern cannot be formatted for preview. */
private const val UNKNOWN_PREVIEW = "?"

/** Text size of the label dialog's preview; icon/emoji previews scale from it (SubLabelSizing). */
private const val PREVIEW_TEXT_SP = 18f

/**
 * Intent definitions cross recreation as JSON (the mapping storage format): the palette keeps
 * its edit state in rememberSaveable, and an [IntentDefinition] is not Bundle-saveable.
 */
private val intentJson = com.google.gson.Gson()

/**
 * Data class to hold the complete mapping selection with separate label and action.
 */
data class MappingSelection(
    val displayLabel: String,  // What shows on the key (user-customizable)
    val actionType: ActionType,
    val actionValue: String,   // The actual command name or text to insert
    val useKeyFont: Boolean = false  // Whether to use the special keyboard icon font
)

/**
 * Searchable command palette dialog for selecting keyboard commands.
 *
 * Features:
 * - Full text search across command names, descriptions, and keywords
 * - Grouped by category for easy browsing
 * - Shows all 100+ commands from CommandRegistry
 * - Supports both command selection and custom text input
 * - Allows customizing the display label separately from the action
 * - Edits an existing mapping in place when given [initialMapping]
 *
 * Edit state (typed text, the open step, the pending label, intent/timestamp drafts) is held in
 * rememberSaveable, so rotating mid-edit keeps it (audit 2026-10-08).
 *
 * @param onMappingSelected Receives the chosen action with its label.
 * @param subtitle Optional context under the title, e.g. which key and direction is being set.
 * @param initialMapping The mapping being edited, or null to pick a new action. Its own editor
 *     opens straight away, filled in: custom text in the text editor, an intent in the intent
 *     editor, a timestamp in the pattern dialog, a command in the label step. The existing label
 *     is kept as the default. Backing out of that editor lands on the full list, so the same
 *     screen also reassigns.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommandPaletteDialog(
    onDismiss: () -> Unit,
    onMappingSelected: (MappingSelection) -> Unit,
    initialSearchQuery: String = "",
    subtitle: String? = null,
    initialMapping: ShortSwipeMapping? = null,
) {
    // Edit mode: what the editors start from. Icon-font labels are not kept as typed text: a
    // blank label lets the label step fall back to the command's own icon.
    val editing = initialMapping?.takeUnless { it.isRemoval }
    val editLabel = editing?.takeUnless { it.useKeyFont }?.displayText.orEmpty()
    val editCommand = remember(editing) {
        editing?.takeIf { it.actionType == ActionType.COMMAND }?.let { CommandRegistry.getByName(it.actionValue) }
    }
    val editIntent = remember(editing) { editing?.getIntentDefinition() }

    var searchQuery by rememberSaveable { mutableStateOf(initialSearchQuery) }
    var showTextInput by rememberSaveable { mutableStateOf(editing?.actionType in setOf(ActionType.TEXT, ActionType.TEMPLATE)) }
    var templateMode by rememberSaveable { mutableStateOf(editing?.actionType == ActionType.TEMPLATE) }
    var showIntentEditor by rememberSaveable { mutableStateOf(editIntent != null) }
    var showTimestampEditor by rememberSaveable { mutableStateOf(editing?.actionType == ActionType.TIMESTAMP) }
    var customText by rememberSaveable {
        mutableStateOf(editing?.takeIf { it.actionType in setOf(ActionType.TEXT, ActionType.TEMPLATE) }?.actionValue.orEmpty())
    }
    // The intent editor opens filled in only for the mapping being edited; the quick-action
    // tile always starts a new intent. Saved as JSON (see [intentJson]).
    var intentToEditJson by rememberSaveable { mutableStateOf(editIntent?.let { intentJson.toJson(it) }) }
    val intentToEdit = remember(intentToEditJson) { intentToEditJson?.let { IntentDefinition.parseFromGson(it) } }

    // State for label confirmation dialog. Commands are saved by name, intents as JSON.
    var pendingCommandName by rememberSaveable { mutableStateOf(editCommand?.name) }
    val pendingCommand = remember(pendingCommandName) { pendingCommandName?.let { CommandRegistry.getByName(it) } }
    var pendingText by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingIntentJsonValue by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingIntentDef = remember(pendingIntentJsonValue) { pendingIntentJsonValue?.let { IntentDefinition.parseFromGson(it) } }
    var pendingTimestampPattern by rememberSaveable { mutableStateOf<String?>(null) }
    var customLabel by rememberSaveable { mutableStateOf(if (editCommand != null) editLabel else "") }

    /** The label an editor proposes: the edited mapping's own when the type is unchanged. */
    fun proposedLabel(type: ActionType, fallback: String): String =
        if (editing?.actionType == type && editLabel.isNotEmpty()) editLabel else fallback

    // Command names/descriptions are string resources: search matches them in the UI
    // language and, secondarily, in English (users who learned the English names).
    val paletteContext = LocalContext.current
    val commandText = remember(paletteContext) { ResourcesResultText(paletteContext.resources) }
    val englishCommandText = remember(paletteContext) {
        val config = android.content.res.Configuration(paletteContext.resources.configuration)
        config.setLocale(java.util.Locale.ENGLISH)
        ResourcesResultText(paletteContext.createConfigurationContext(config).resources)
    }

    // Get filtered commands
    val filteredCommands = remember(searchQuery, commandText) {
        if (searchQuery.isBlank()) {
            CommandRegistry.getByCategory()
        } else {
            CommandRegistry.searchRanked(searchQuery, commandText, englishCommandText).groupBy { it.category }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        FitDialogWindowAboveKeyboard()
        // The window covers the screen (FitDialogWindowAboveKeyboard), so the platform's own
        // tap-outside dismissal never fires: a tap on the scrim around the palette dismisses
        // here, and the palette itself swallows taps so they do not reach the scrim.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                // Nearly full height: the command list is what the user is here for.
                modifier = Modifier
                    .fillMaxWidth(PALETTE_WIDTH_FRACTION)
                    .fillMaxHeight(PALETTE_HEIGHT_FRACTION)
                    .pointerInput(Unit) { detectTapGestures() },
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Custom text is confirmed from the header, where the keyboard cannot cover it.
                    val customTextValid = !templateMode || DynamicTemplate.isValid(customText)
                    fun confirmCustomText() {
                        if (customText.isNotBlank() && customTextValid) {
                            // Show label confirmation instead of directly calling callback
                            pendingText = customText
                            customLabel = proposedLabel(if (templateMode) ActionType.TEMPLATE else ActionType.TEXT, customText.take(4))
                        }
                    }
                    PaletteHeader(
                        title = stringResource(
                            if (showTextInput) R.string.command_palette_title_custom_text
                            else R.string.command_palette_title_select
                        ),
                        subtitle = subtitle,
                        showBack = showTextInput,
                        onNavigate = {
                            if (showTextInput) showTextInput = false else onDismiss()
                        },
                        action = {
                            if (showTextInput) {
                                Button(
                                    onClick = ::confirmCustomText,
                                    enabled = customText.isNotBlank() && customTextValid,
                                ) {
                                    Icon(Icons.Filled.Check, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.command_palette_use_text))
                                }
                            }
                        },
                    )

                    if (showTextInput) {
                        CustomTextInputSection(
                            options = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = templateMode, onCheckedChange = { templateMode = it })
                                    Text(stringResource(R.string.command_palette_template_title))
                                }
                                if (templateMode) Text(stringResource(R.string.command_palette_template_help))
                                if (templateMode && !DynamicTemplate.isValid(customText)) Text(stringResource(R.string.dynamic_template_invalid), color = MaterialTheme.colorScheme.error)
                            },
                            text = customText,
                            onTextChange = { customText = it },
                        )
                    } else {
                        // Command search and list mode
                        CommandSearchSection(
                            searchQuery = searchQuery,
                            onSearchChange = { searchQuery = it },
                            filteredCommands = filteredCommands,
                            onCommandSelected = { command ->
                                // Show label confirmation instead of directly calling callback
                                pendingCommandName = command.name
                                customLabel = CommandRegistry.initialPaletteLabel(command.name, commandText.string(command.nameRes))
                            },
                            onShowTextInput = { templateMode = false; showTextInput = true },
                            onShowTemplateInput = { templateMode = true; showTextInput = true },
                            onShowIntentEditor = {
                                intentToEditJson = null
                                showIntentEditor = true
                            },
                            onShowTimestampEditor = { showTimestampEditor = true }
                        )
                    }
                }
            }
        }
    }

    // The sub-dialogs come AFTER the palette dialog in composition order. Dialog windows are
    // stacked in the order they are first composed: in edit mode (initialMapping) a command's
    // label step or an intent/timestamp editor is composed in the very first frame, and placed
    // before the palette it opened UNDER it — invisible, so picking another command looked
    // like it did nothing (Saga, 2026-10-07).
    // Show label confirmation dialog when pending selection exists
    // Read the two `by mutableStateOf` selections once into locals: delegated state cannot be
    // smart-cast, and every branch below must see the same value its null check saw (audit L9).
    val textSelection = pendingText
    val timestampSelection = pendingTimestampPattern
    if (pendingCommand != null || textSelection != null || pendingIntentDef != null || timestampSelection != null) {
        // Get display info for commands (includes icon and font flag)
        val commandDisplayInfo = pendingCommand?.let {
            CommandRegistry.getDisplayInfo(it.name)
        }

        // Determine if this is an icon-based command
        val isIconMode = commandDisplayInfo?.useKeyFont == true

        // Pre-compute a live preview for timestamp patterns
        val timestampPreview = pendingTimestampPattern?.let { p ->
            runCatching {
                java.text.SimpleDateFormat(p, java.util.Locale.getDefault())
                    .format(java.util.Date())
            }.getOrNull()
        }

        // The label a selection gets unless the user types one (null: nothing selected).
        val defaultLabel: String? = when {
            pendingCommand != null -> commandDisplayInfo?.displayText ?: commandText.string(pendingCommand.nameRes).take(4)
            textSelection != null -> textSelection.take(4)
            pendingIntentDef != null -> pendingIntentDef.name.take(4)
            timestampSelection != null -> (timestampPreview ?: timestampSelection).take(4)
            else -> null
        }

        LabelConfirmationDialog(
            defaultLabel = defaultLabel ?: "",
            actionDescription = when {
                pendingCommand != null -> stringResource(
                    R.string.command_palette_action_command, stringResource(pendingCommand.nameRes)
                )
                textSelection != null -> stringResource(
                    R.string.command_palette_action_text,
                    textSelection.take(TEXT_PREVIEW_CHARS) +
                        if (textSelection.length > TEXT_PREVIEW_CHARS) "..." else ""
                )
                pendingIntentDef != null -> stringResource(
                    R.string.command_palette_action_intent, pendingIntentDef.name
                )
                timestampSelection != null -> stringResource(
                    R.string.command_palette_action_timestamp,
                    timestampSelection,
                    timestampPreview ?: UNKNOWN_PREVIEW
                )
                else -> ""
            },
            currentLabel = customLabel,
            isIconMode = isIconMode,
            iconPreviewText = if (isIconMode) pendingCommand?.let { stringResource(it.nameRes) } else null,
            onLabelChange = { customLabel = it },
            onConfirm = {
                val label = customLabel.ifBlank { defaultLabel ?: "?" }

                // Determine if we should use the icon font:
                // - If user customized the label, don't use icon font (they typed text)
                // - If using default label from command, use the command's font setting
                val useIconFont = customLabel.isBlank() && commandDisplayInfo?.useKeyFont == true

                val selection = when {
                    pendingCommand != null -> MappingSelection(
                        displayLabel = label,
                        actionType = ActionType.COMMAND,
                        actionValue = pendingCommand.name,
                        useKeyFont = useIconFont
                    )
                    textSelection != null -> MappingSelection(
                        displayLabel = label,
                        actionType = if (templateMode) ActionType.TEMPLATE else ActionType.TEXT,
                        actionValue = textSelection,
                        useKeyFont = false  // Text input never uses icon font
                    )
                    pendingIntentDef != null -> MappingSelection(
                        displayLabel = label,
                        actionType = ActionType.INTENT,
                        actionValue = intentJson.toJson(pendingIntentDef),
                        useKeyFont = false
                    )
                    timestampSelection != null -> MappingSelection(
                        displayLabel = label,
                        actionType = ActionType.TIMESTAMP,
                        actionValue = timestampSelection,
                        useKeyFont = false
                    )
                    else -> null
                }
                selection?.let { onMappingSelected(it) }

                pendingCommandName = null
                pendingText = null
                pendingIntentJsonValue = null
                pendingTimestampPattern = null
                customLabel = ""
            },
            onCancel = {
                pendingCommandName = null
                pendingText = null
                pendingIntentJsonValue = null
                pendingTimestampPattern = null
                customLabel = ""
            }
        )
    }

    if (showIntentEditor) {
        IntentEditorDialog(
            initialIntent = intentToEdit,
            onDismiss = {
                showIntentEditor = false
                intentToEditJson = null
            },
            onConfirm = { intentDef ->
                showIntentEditor = false
                intentToEditJson = null
                pendingIntentJsonValue = intentJson.toJson(intentDef)
                customLabel = proposedLabel(ActionType.INTENT, intentDef.name.take(4))
            }
        )
    }

    if (showTimestampEditor) {
        TimestampPatternDialog(
            initialPattern = editing?.getTimestampPattern(),
            onDismiss = { showTimestampEditor = false },
            onConfirm = { pattern ->
                showTimestampEditor = false
                pendingTimestampPattern = pattern
                // Default label: a short slice of the live formatted preview if possible,
                // else the first 4 chars of the pattern itself.
                customLabel = proposedLabel(
                    ActionType.TIMESTAMP,
                    runCatching {
                        java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault())
                            .format(java.util.Date())
                    }.getOrNull()?.take(4) ?: pattern.take(4)
                )
            }
        )
    }
}

/** Fraction of the window the palette fills; the rest shows what it is being opened over. */
private const val PALETTE_WIDTH_FRACTION = 0.96f
private const val PALETTE_HEIGHT_FRACTION = 0.94f

/**
 * Give the palette's dialog window the whole screen and let the platform RESIZE it above the
 * keyboard. A wrap-content dialog window is only panned: the platform shifted the palette up until
 * the focused text field cleared the keyboard, pushing the header (and its "Use This Text" button)
 * off the top of the screen (Saga, 2026-10-25). A full-screen window is resized instead, so the
 * palette's fractional height is taken of the space above the keyboard and nothing is hidden.
 */
@Composable
private fun FitDialogWindowAboveKeyboard() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    SideEffect {
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        @Suppress("DEPRECATION") // ADJUST_RESIZE is still how a window asks to be resized for the IME.
        window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
}

/**
 * Compact title row: a close (or back) button, the title and an optional subtitle. Replaces a
 * full TopAppBar, whose 64 dp plus large-font wrapping left room for one command on screen.
 */
@Composable
private fun PaletteHeader(
    title: String,
    subtitle: String?,
    showBack: Boolean,
    onNavigate: () -> Unit,
    action: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 0.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onNavigate) {
            Icon(
                imageVector = if (showBack) Icons.AutoMirrored.Filled.ArrowBack else Icons.Filled.Close,
                contentDescription = stringResource(if (showBack) R.string.common_back else R.string.common_close)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        action()
    }
}

/**
 * Dialog for confirming and customizing the display label for a mapping.
 */
@Composable
private fun LabelConfirmationDialog(
    defaultLabel: String,
    actionDescription: String,
    currentLabel: String,
    isIconMode: Boolean,  // Whether the default uses icon font (PUA chars)
    iconPreviewText: String?,  // Readable description to show instead of PUA char
    onLabelChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    Dialog(onDismissRequest = onCancel) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    stringResource(R.string.command_palette_customize_label),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    actionDescription,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(16.dp))

                // Determine what to show in the supportingText
                val defaultDescription = if (isIconMode && iconPreviewText != null) {
                    "[${iconPreviewText}]"  // Show readable description for icon
                } else {
                    "\"$defaultLabel\""
                }

                OutlinedTextField(
                    value = currentLabel,
                    onValueChange = {
                        if (it.length <= ShortSwipeMapping.MAX_DISPLAY_LENGTH) onLabelChange(it)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.command_palette_display_label)) },
                    placeholder = {
                        if (isIconMode && iconPreviewText != null) {
                            Text(stringResource(R.string.command_palette_icon_placeholder, iconPreviewText))
                        } else {
                            Text(defaultLabel)
                        }
                    },
                    supportingText = {
                        if (isIconMode) {
                            Text(stringResource(R.string.command_palette_icon_hint))
                        } else {
                            Text(
                                stringResource(
                                    R.string.command_palette_label_hint,
                                    ShortSwipeMapping.MAX_DISPLAY_LENGTH,
                                    defaultDescription
                                )
                            )
                        }
                    },
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Preview
                val context = LocalContext.current
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(R.string.command_palette_preview_prefix),
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        // Show actual icon using special font when in icon mode with default label
                        when {
                            currentLabel.isNotBlank() -> {
                                // User typed custom text - show it as regular text (emoji at the
                                // keyboard's glyph factor, SubLabelSizing)
                                Text(
                                    currentLabel,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = SubLabelSizing.previewSp(PREVIEW_TEXT_SP, false, currentLabel).sp,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            isIconMode -> {
                                // Icon mode with default label - render with special font, at the
                                // keyboard's icon factor against the 18 sp preview text
                                val tint = MaterialTheme.colorScheme.onPrimaryContainer.toArgb()
                                AndroidView(
                                    factory = { ctx ->
                                        android.widget.TextView(ctx).apply {
                                            typeface = Theme.getKeyFont(ctx)
                                            setTextSize(
                                                android.util.TypedValue.COMPLEX_UNIT_SP,
                                                SubLabelSizing.previewSp(PREVIEW_TEXT_SP, true, defaultLabel)
                                            )
                                        }
                                    },
                                    update = {
                                        it.setTextColor(tint)
                                        it.text = defaultLabel
                                    },
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                            }
                            else -> {
                                // Regular text label (emoji at the keyboard's glyph factor)
                                Text(
                                    defaultLabel,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = SubLabelSizing.previewSp(PREVIEW_TEXT_SP, false, defaultLabel).sp,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.common_cancel))
                    }

                    Button(
                        onClick = onConfirm,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.command_palette_confirm))
                    }
                }
            }
        }
    }
}

/** One of the palette's non-catalogue actions (custom text, intent, timestamp). */
private data class QuickAction(
    val title: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val onClick: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun CommandSearchSection(
    searchQuery: String,
    onSearchChange: (String) -> Unit,
    filteredCommands: Map<CommandRegistry.Category, List<CommandRegistry.Command>>,
    onCommandSelected: (CommandRegistry.Command) -> Unit,
    onShowTextInput: () -> Unit,
    onShowIntentEditor: () -> Unit,
    onShowTimestampEditor: () -> Unit = {},
    onShowTemplateInput: () -> Unit = {}
) {
    Column(modifier = Modifier.fillMaxSize()) {
        // Search bar: stays put while everything below scrolls.
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            placeholder = {
                Text(
                    stringResource(R.string.command_palette_search_hint),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingIcon = {
                Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.common_search))
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onSearchChange("") }) {
                        Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.common_clear))
                    }
                }
            },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outline
            )
        )

        // The four non-catalogue actions, as one compact row that is the list's first item:
        // it scrolls away with the list instead of permanently taking four tall cards' worth
        // of the dialog. While searching, only the tiles whose title matches stay.
        val quickActions = listOf(
            QuickAction(stringResource(R.string.command_palette_template_title), Icons.Filled.Edit, onShowTemplateInput),
            QuickAction(stringResource(R.string.command_palette_custom_text_title), Icons.Filled.Edit, onShowTextInput),
            QuickAction(stringResource(R.string.command_palette_send_intent_title), Icons.Filled.Share, onShowIntentEditor),
            QuickAction(stringResource(R.string.command_palette_timestamp_title), Icons.Filled.DateRange, onShowTimestampEditor),
        ).filter { searchQuery.isBlank() || it.title.contains(searchQuery.trim(), ignoreCase = true) }

        val resultCount = filteredCommands.values.sumOf { it.size }
        val countText = if (searchQuery.isBlank()) {
            stringResource(R.string.command_palette_count_available, CommandRegistry.totalCount)
        } else {
            pluralStringResource(R.plurals.command_palette_count_results, resultCount, resultCount, searchQuery)
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            if (quickActions.isNotEmpty()) {
                item(key = "quick_actions") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        quickActions.forEach { action ->
                            QuickActionTile(action, Modifier.weight(1f))
                        }
                    }
                }
            }

            item(key = "count") {
                Text(
                    text = countText,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            filteredCommands.toSortedMap(compareBy { it.sortOrder }).forEach { (category, commands) ->
                // Category header pins to the top while its commands scroll under it.
                stickyHeader(key = "header_${category.name}") {
                    CategoryHeader(category = category, commandCount = commands.size)
                }

                // Commands in category
                items(
                    items = commands,
                    key = { it.name }
                ) { command ->
                    CommandItem(
                        command = command,
                        onClick = { onCommandSelected(command) }
                    )
                }
            }
        }
    }
}

/** A compact tile for one [QuickAction]: icon over a title of up to two lines. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickActionTile(action: QuickAction, modifier: Modifier = Modifier) {
    Card(
        onClick = action.onClick,
        modifier = modifier.heightIn(min = 64.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                action.icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                action.title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun CategoryHeader(category: CommandRegistry.Category, commandCount: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Opaque: as a sticky header the rows scroll underneath it.
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Use available icons from Icons.Filled set
        val icon = when (category) {
            CommandRegistry.Category.CLIPBOARD -> Icons.Filled.List        // Clipboard actions
            CommandRegistry.Category.EDITING -> Icons.Filled.Edit          // Edit actions
            // Deliberately NOT auto-mirrored: this glyph depicts the physical cursor-right
            // key action (the category's commands are left/right/up/down cursor keys), not
            // "forward/next" navigation, so it must point right in RTL locales too.
            CommandRegistry.Category.CURSOR -> Icons.Filled.KeyboardArrowRight // Cursor movement
            CommandRegistry.Category.NAVIGATION -> Icons.Filled.Menu       // Navigation
            CommandRegistry.Category.SELECTION -> Icons.Filled.Done        // Selection
            CommandRegistry.Category.DELETE -> Icons.Filled.Delete         // Delete
            CommandRegistry.Category.EVENTS -> Icons.Filled.Settings       // Events
            CommandRegistry.Category.MODIFIERS -> Icons.Filled.MoreVert    // Modifiers
            CommandRegistry.Category.FUNCTION_KEYS -> Icons.Filled.Info    // Function keys
            CommandRegistry.Category.SPECIAL_KEYS -> Icons.Filled.Star     // Special keys
            CommandRegistry.Category.SPACES -> Icons.Filled.KeyboardArrowDown // Spaces
            CommandRegistry.Category.DIACRITICS -> Icons.Filled.Favorite   // Diacritics
            CommandRegistry.Category.DIACRITICS_SLAVONIC -> Icons.Filled.Favorite // Slavonic diacritics
            CommandRegistry.Category.DIACRITICS_ARABIC -> Icons.Filled.Favorite   // Arabic diacritics
            CommandRegistry.Category.HEBREW -> Icons.Filled.Favorite       // Hebrew marks
            CommandRegistry.Category.MEDIA -> Icons.Filled.PlayArrow       // Media controls
            CommandRegistry.Category.SYSTEM -> Icons.Filled.Build          // System/app keys
            CommandRegistry.Category.TEXT -> Icons.Filled.Create           // Text
            CommandRegistry.Category.LANGUAGE -> Icons.Filled.Refresh      // Language toggle
            CommandRegistry.Category.TEXT_ACTIONS -> Icons.Filled.Menu     // Text actions
            CommandRegistry.Category.TIMESTAMP -> Icons.Filled.DateRange   // Timestamps
        }

        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = stringResource(category.labelRes),
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = "$commandCount",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CommandItem(
    command: CommandRegistry.Command,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        colors = CardDefaults.cardColors(
            containerColor = Color.Transparent
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Command name badge
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = command.name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Display name and description
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(command.nameRes),
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(command.descriptionRes),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Icon(
                Icons.Filled.Add,
                contentDescription = stringResource(R.string.command_palette_select_desc),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * Custom text editor body; it scrolls, so in landscape the field stays reachable above the
 * keyboard.
 *
 * Its "Use This Text" button is in the palette header, not here. At the bottom of this body it
 * sat under the keyboard (Saga, 2026-10-25): the keyboard stays attached to the activity behind
 * the palette (Short Swipe Customization shows it there), and the wrap-content dialog window was
 * neither resized nor given IME insets. See also [FitDialogWindowAboveKeyboard].
 *
 * @param options the template toggle and its help, shown above the intro.
 */
@Composable
private fun CustomTextInputSection(
    text: String,
    options: @Composable ColumnScope.() -> Unit = {},
    onTextChange: (String) -> Unit,
) {
    val context = LocalContext.current
    val focusRequester = remember { FocusRequester() }

    // Auto-focus the text field when this section appears
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(modifier = Modifier.fillMaxWidth()) { options() }

            Text(
                stringResource(R.string.command_palette_custom_text_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(16.dp))

            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= ShortSwipeMapping.MAX_ACTION_LENGTH) onTextChange(it) },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
                label = { Text(stringResource(R.string.command_palette_text_to_insert)) },
                placeholder = { Text(stringResource(R.string.command_palette_text_placeholder)) },
                supportingText = {
                    Text(
                        pluralStringResource(
                            R.plurals.command_palette_char_count, text.length, text.length
                        )
                    )
                },
                trailingIcon = {
                    // Paste button — Compose text fields don't reliably receive
                    // performContextMenuAction(paste) from the IME, so provide
                    // a direct paste mechanism via ClipboardManager.
                    IconButton(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = clipboard?.primaryClip
                        if (clip != null && clip.itemCount > 0) {
                            val pasteText = clip.getItemAt(0).coerceToText(context).toString()
                            if (pasteText.isNotEmpty()) {
                                val combined = text + pasteText
                                onTextChange(combined.take(ShortSwipeMapping.MAX_ACTION_LENGTH))
                            }
                        }
                    }) {
                        // Create icon (page+pencil) — ContentPaste requires extended icons lib
                        Icon(
                            imageVector = Icons.Filled.Create,
                            contentDescription = stringResource(R.string.command_palette_paste_desc),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                },
                maxLines = 5,
                minLines = 3
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Quick insert suggestions
            Text(
                stringResource(R.string.command_palette_quick_suggestions),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(".", ",", "!", "?", "...", ":-)", "<3").forEach { suggestion ->
                    SuggestionChip(
                        onClick = { onTextChange(suggestion) },
                        label = { Text(suggestion) },
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        }
    }
}

/**
 * Simplified command picker for quick access.
 * Shows only commonly used commands without full search.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickCommandPicker(
    onCommandSelected: (CommandRegistry.Command) -> Unit,
    onShowFullPalette: () -> Unit,
    modifier: Modifier = Modifier
) {
    val quickCommands = remember {
        listOf(
            CommandRegistry.getByName("copy"),
            CommandRegistry.getByName("paste"),
            CommandRegistry.getByName("cut"),
            CommandRegistry.getByName("undo"),
            CommandRegistry.getByName("redo"),
            CommandRegistry.getByName("selectAll"),
            CommandRegistry.getByName("home"),
            CommandRegistry.getByName("end"),
            CommandRegistry.getByName("page_up"),
            CommandRegistry.getByName("page_down"),
            CommandRegistry.getByName("tab"),
            CommandRegistry.getByName("esc")
        ).filterNotNull()
    }

    Column(modifier = modifier) {
        Text(
            stringResource(R.string.command_palette_quick_commands),
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        quickCommands.chunked(4).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                row.forEach { command ->
                    FilterChip(
                        onClick = { onCommandSelected(command) },
                        label = {
                            Text(
                                stringResource(command.nameRes),
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        },
                        selected = false,
                        modifier = Modifier.weight(1f)
                    )
                }
                // Fill remaining space if row is incomplete
                repeat(4 - row.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedButton(
            onClick = onShowFullPalette,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Filled.Search, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.command_palette_browse_all, CommandRegistry.totalCount))
        }
    }
}

/**
 * Dialog for entering a [java.text.SimpleDateFormat] timestamp pattern.
 *
 * Features (per issue #141):
 * - Free-form pattern input with placeholder "yyyy-MM-dd HH:mm"
 * - Preset chips for common patterns
 * - Live preview of "what would be inserted right now"
 * - Inline validation: invalid patterns disable Confirm and show error supportingText
 *
 * @param initialPattern The pattern being edited; null starts from the first preset.
 * @param onDismiss Invoked when the user cancels.
 * @param onConfirm Invoked with the validated pattern when the user confirms.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimestampPatternDialog(
    initialPattern: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (pattern: String) -> Unit
) {
    // Preset patterns. The first is also the default text the input starts with.
    // Only the chip LABEL is localized; the SimpleDateFormat pattern each chip applies
    // is an API contract and stays a literal.
    data class TimestampPreset(@androidx.annotation.StringRes val labelRes: Int, val pattern: String)
    val presets = remember {
        listOf(
            TimestampPreset(R.string.command_palette_ts_date, "yyyy-MM-dd"),
            TimestampPreset(R.string.command_palette_ts_date_time, "yyyy-MM-dd HH:mm"),
            TimestampPreset(R.string.command_palette_ts_time, "HH:mm"),
            TimestampPreset(R.string.command_palette_ts_time_sec, "HH:mm:ss"),
            TimestampPreset(R.string.command_palette_ts_12h, "h:mm a"),
            TimestampPreset(R.string.command_palette_ts_day_mon_d, "EEE MMM d"),
            TimestampPreset(R.string.command_palette_ts_long_date, "EEEE, MMMM d, yyyy"),
            TimestampPreset(R.string.command_palette_ts_iso, "yyyy-MM-dd'T'HH:mm:ss"),
            TimestampPreset(R.string.command_palette_ts_slash_mdy, "MM/dd/yy")
        )
    }

    var pattern by rememberSaveable { mutableStateOf(initialPattern ?: presets.first().pattern) }

    // The validity computation runs inside `remember`, which is not @Composable —
    // resolve its three failure messages here first.
    val blankMsg = stringResource(R.string.command_palette_pattern_blank)
    val invalidFormatMsg = stringResource(R.string.command_palette_pattern_invalid_format)
    val formatFailedMsg = stringResource(R.string.command_palette_pattern_format_failed)

    // Re-evaluate preview + validity on every pattern change.
    val (isValid, preview, errorMsg) = remember(pattern, blankMsg, invalidFormatMsg, formatFailedMsg) {
        when {
            pattern.isBlank() -> Triple(false, "", blankMsg)
            else -> try {
                val formatted = java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault())
                    .format(java.util.Date())
                Triple(true, formatted, null)
            } catch (e: IllegalArgumentException) {
                Triple(false, "", e.message ?: invalidFormatMsg)
            } catch (e: Exception) {
                Triple(false, "", e.message ?: formatFailedMsg)
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        ) {
            Column(
                modifier = Modifier.padding(20.dp)
            ) {
                Text(
                    stringResource(R.string.command_palette_timestamp_dialog_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    stringResource(R.string.command_palette_timestamp_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = pattern,
                    onValueChange = {
                        // Cap at MAX_ACTION_LENGTH to match storage contract
                        if (it.length <= ShortSwipeMapping.MAX_ACTION_LENGTH) pattern = it
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.command_palette_pattern_label)) },
                    placeholder = { Text("yyyy-MM-dd HH:mm") },
                    isError = !isValid,
                    supportingText = {
                        if (isValid) {
                            Text(stringResource(R.string.command_palette_pattern_preview, preview))
                        } else {
                            Text(
                                errorMsg ?: stringResource(R.string.command_palette_pattern_invalid),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    },
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    stringResource(R.string.command_palette_presets),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(4.dp))

                // Render presets in rows of 3 so labels stay readable on narrow dialogs.
                presets.chunked(3).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        row.forEach { preset ->
                            AssistChip(
                                onClick = { pattern = preset.pattern },
                                label = {
                                    Text(
                                        stringResource(preset.labelRes),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                        // Pad incomplete rows so widths stay aligned
                        repeat(3 - row.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.common_cancel))
                    }

                    Button(
                        onClick = { if (isValid) onConfirm(pattern) },
                        enabled = isValid,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.command_palette_use_pattern))
                    }
                }
            }
        }
    }
}
