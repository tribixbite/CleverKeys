@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package tribixbite.cleverkeys.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.isSliderStop
import tribixbite.cleverkeys.sliderSteps
import tribixbite.cleverkeys.snapToSliderStop

// Composable helper components
@Composable
internal fun SettingsActivity.CollapsibleSettingsSection(
    title: String,
    expanded: Boolean,
    onExpandChange: (Boolean) -> Unit,
    sectionId: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .let { m ->
                if (sectionId != null) m.onGloballyPositioned { coords ->
                    // Track scroll offset so SearchableSetting can target a section header.
                    //
                    // The read MUST stay inside this layout lambda (issue #79). `ScrollState.value`
                    // is snapshot-backed, so hoisting it into the composition body — as this did
                    // between d2d0e456 and now — subscribes every one of the 18 sections to it and
                    // recomposes them on each scroll PIXEL. Worse, the lambda then captures the
                    // changed offset, so the Card's modifier is a fresh instance every frame and
                    // the whole node chain re-diffs and re-lays-out mid-scroll: visible jitter.
                    // The other three call sites (SettingsSwitch/Slider/Dropdown) always read it
                    // here; this one is now consistent with them.
                    recordSettingPosition(sectionId, contentYOf(coords))
                } else m
            },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // A search result for the section itself lands on this header: mark it like a row
            // (searchHighlight), or the user sees the section open with nothing pointing at it.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (sectionId != null) searchHighlight(sectionId) else Modifier)
                    .clickable { onExpandChange(!expanded) },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // weight(1f): the title takes only the space left after the chevron and wraps
                // onto a second line instead of running underneath it (device finding
                // 2026-09-29: hu "Biztonsági mentés & Visszaállítás" collided with the icon).
                Text(
                    text = title,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(
                        if (expanded) R.string.common_collapse else R.string.common_expand
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    content()
                }
            }
        }
    }
}

/**
 * The search highlight of the row registered as [settingId]: a pulsing primary border and tint
 * while a search result for it is shown ([highlightedSettingId], cleared after two seconds by
 * [expandAndScrollTo]); nothing otherwise. Shared by [searchTarget] and section headers.
 */
@Composable
internal fun SettingsActivity.searchHighlight(settingId: String): Modifier {
    if (highlightedSettingId != settingId) return Modifier
    val pulse by rememberInfiniteTransition(label = "searchPulse").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween(400), repeatMode = RepeatMode.Reverse),
        label = "searchPulseAlpha"
    )
    val primary = MaterialTheme.colorScheme.primary
    return Modifier
        .background(primary.copy(alpha = pulse * 0.3f), RoundedCornerShape(8.dp))
        .border(2.dp, primary.copy(alpha = 0.5f + pulse * 0.5f), RoundedCornerShape(8.dp))
}

/**
 * Makes the row this modifier is on the landing target of the hand-written search entry
 * [settingId] (`SettingsActivity.searchableSettings`): records its scroll position and highlights
 * it while that result is shown. For rows the generator does not index (buttons, link texts,
 * group headers, raw switches); SettingsSwitch / Slider / Dropdown register themselves.
 *
 * A bare `recordSettingPosition` scrolled to such rows with nothing marking them (Language Packs,
 * Saga 2026-11-29); `SettingsSearchRowCoverageTest` requires every in-page entry to land here,
 * on a section header, a switch `highlightId` or a FAQ item.
 */
@Composable
internal fun SettingsActivity.searchTarget(settingId: String): Modifier =
    Modifier
        .onGloballyPositioned { coords ->
            // Read the scroll offset inside the layout lambda only (issue #79).
            recordSettingPosition(settingId, contentYOf(coords))
        }
        .then(searchHighlight(settingId))

// Non-collapsible version for simple sections
@Composable
internal fun SettingsActivity.SettingsSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground
            )
            content()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SettingsActivity.SettingsSwitch(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    highlightId: String? = null,
    /**
     * False renders the switch VISIBLE but inert and dimmed — for a control whose prerequisite
     * toggle is off (audit 2026-08-26: the next-word switch was HIDDEN when the context LM was
     * off, which left a stale-on pref with no visible owner and made the search entry a dead
     * end). Visible-but-disabled keeps the stored state honest, keeps the control findable by
     * search, and lets the adjacent prerequisite toggle explain itself. Still composed, so its
     * scroll position registers either way.
     */
    enabled: Boolean = true
) {
    // Pulse animation for highlighting. Every control is reachable by the locale-independent
    // setting ids of its title (the generated search entries' settingId, see settingIdsFor);
    // gated entries also highlight via highlightId.
    val regIds = settingIdsFor(title)
    val isHighlighted = highlightedSettingId in regIds ||
        (highlightId != null && highlightedSettingId == highlightId)
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = if (isHighlighted) 1f else 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(400),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )
    val highlightColor = MaterialTheme.colorScheme.primary.copy(alpha = if (isHighlighted) pulseAlpha * 0.3f else 0f)
    val borderColor = MaterialTheme.colorScheme.primary.copy(alpha = if (isHighlighted) 0.5f + pulseAlpha * 0.5f else 0f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coordinates ->
                // Record position for scroll targeting. Always register under the title's
                // setting ids (the generated search entries' settingId); also under an
                // explicit highlightId when given (gated-setting highlight targets).
                val y = contentYOf(coordinates)
                regIds.forEach { recordSettingPosition(it, y) }
                if (highlightId != null && highlightId !in regIds) recordSettingPosition(highlightId, y)
            }
            .then(
                if (isHighlighted) {
                    Modifier
                        .background(highlightColor, RoundedCornerShape(8.dp))
                        .border(2.dp, borderColor, RoundedCornerShape(8.dp))
                } else Modifier
            )
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 8.dp, horizontal = if (isHighlighted) 8.dp else 0.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Material's disabled-content convention (38% alpha) — the row must read as inert,
        // not merely as an off switch.
        val contentAlpha = if (enabled) 1f else 0.38f
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = contentAlpha),
                fontSize = 16.sp
            )
            Text(
                text = description,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                fontSize = 12.sp
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

@Composable
internal fun SettingsActivity.SettingsSlider(
    title: String,
    description: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    /** Distance between two stops, in [value]'s unit; the Compose step count is derived from it. */
    increment: Float,
    onValueChange: (Float) -> Unit,
    displayValue: String,
    /** False = visible but inert and dimmed; see [SettingsSwitch]'s `enabled` for the rationale. */
    enabled: Boolean = true,
    /**
     * The setting's default. Pass it when it is not one of the stops (`isSliderStop`): it then
     * becomes one more stop, so the slider can always return to it (noise filter 1.26 px between
     * the 1.0 and 1.5 stops, maintainer 2026-11-24).
     */
    defaultValue: Float? = null,
) {
    // Register a scroll position under the title's setting ids so search results can scroll here.
    val regIds = settingIdsFor(title)
    val contentAlpha = if (enabled) 1f else 0.38f
    // Compose's Slider snaps only to evenly spaced stops; with a default between two of them it
    // runs continuously and snapToSliderStop does the snapping, the default included.
    val extraStop = defaultValue?.takeIf { it in valueRange && !isSliderStop(it, valueRange, increment) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coordinates ->
                val y = contentYOf(coordinates)
                regIds.forEach { recordSettingPosition(it, y) }
            }
            .then(
                if (highlightedSettingId in regIds)
                    Modifier.background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                        RoundedCornerShape(8.dp)
                    )
                else Modifier
            )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Same wrap-before-collide rule as the section header: a long translated title
            // must not push the value readout off the row or overlap it.
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = contentAlpha),
                fontSize = 16.sp,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            Text(
                text = displayValue,
                color = MaterialTheme.colorScheme.primary.copy(alpha = contentAlpha),
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Text(
            text = description,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
            fontSize = 12.sp,
            modifier = Modifier.padding(vertical = 4.dp)
        )

        Slider(
            value = value,
            onValueChange = if (extraStop == null) onValueChange
                else { raw -> onValueChange(snapToSliderStop(raw, valueRange, increment, extraStop)) },
            valueRange = valueRange,
            steps = if (extraStop == null) sliderSteps(valueRange, increment) else 0,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        )
    }
}

@Composable
internal fun SettingsActivity.SettingsDropdown(
    title: String,
    description: String,
    options: List<String>,
    selectedIndex: Int,
    onSelectionChange: (Int) -> Unit,
    /** False = visible but inert and dimmed; see [SettingsSwitch]'s `enabled` for the rationale. */
    enabled: Boolean = true
) {
    var expanded by remember { mutableStateOf(false) }

    // Register a scroll position under the title's setting ids so search results can scroll here.
    val regIds = settingIdsFor(title)
    val contentAlpha = if (enabled) 1f else 0.38f
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coordinates ->
                val y = contentYOf(coordinates)
                regIds.forEach { recordSettingPosition(it, y) }
            }
            .then(
                if (highlightedSettingId in regIds)
                    Modifier.background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                        RoundedCornerShape(8.dp)
                    )
                else Modifier
            )
    ) {
        Text(
            text = title,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = contentAlpha),
            fontSize = 16.sp
        )
        Text(
            text = description,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
            fontSize = 12.sp,
            modifier = Modifier.padding(vertical = 4.dp)
        )

        ExposedDropdownMenuBox(
            expanded = expanded,
            // Gate the open gesture, not just the field: the menu box's own toggle is what
            // expands the popup, and a disabled control must not open one.
            onExpandedChange = { if (enabled) expanded = !expanded }
        ) {
            OutlinedTextField(
                value = options[selectedIndex],
                onValueChange = {},
                readOnly = true,
                enabled = enabled,
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier
                    .menuAnchor()
                    .fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface
                )
            )

            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                options.forEachIndexed { index, option ->
                    DropdownMenuItem(
                        text = { Text(option) },
                        onClick = {
                            onSelectionChange(index)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}
