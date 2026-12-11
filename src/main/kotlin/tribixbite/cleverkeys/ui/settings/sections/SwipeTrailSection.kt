package tribixbite.cleverkeys.ui.settings.sections

import tribixbite.cleverkeys.SettingsRanges
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.ui.settings.CollapsibleSettingsSection
import tribixbite.cleverkeys.ui.settings.SettingsDropdown
import tribixbite.cleverkeys.ui.settings.SettingsSlider
import tribixbite.cleverkeys.ui.settings.SettingsSwitch
import tribixbite.cleverkeys.ui.settings.saveSetting

@Composable
internal fun SettingsActivity.SwipeTrailSection() {
            CollapsibleSettingsSection(
                title = stringResource(R.string.settings_section_swipe_trail),
                expanded = swipeTrailSectionExpanded,
                onExpandChange = { swipeTrailSectionExpanded = it },
                sectionId = "section_swipe_trail"
            ) {
                SettingsSwitch(
                    title = stringResource(R.string.swipe_trail_enable_title),
                    description = stringResource(R.string.swipe_trail_enable_desc),
                    checked = swipeTrailEnabled,
                    onCheckedChange = {
                        swipeTrailEnabled = it
                        saveSetting("swipe_trail_enabled", it)
                    }
                )

                if (swipeTrailEnabled) {
                    // Trail effect dropdown
                    // F-5 (2026-09-06): "Sparkle" is the SHIPPED DEFAULT effect and is
                    // fully implemented by the renderer, but was missing from this list —
                    // fresh installs displayed "Glow" while sparkle rendered, and one
                    // touch of the dropdown made the default unreachable from the UI.
                    // SettingsSurfaceDriftTest pins dropdown coverage of every renderer
                    // effect literal.
                    SettingsDropdown(
                        title = stringResource(R.string.swipe_trail_effect_title),
                        description = stringResource(R.string.swipe_trail_effect_desc),
                        // Display labels, index-aligned with the `when` blocks below; the stored
                        // pref value is the lowercase effect id ("sparkle", "glow", …), never the label.
                        options = listOf(
                            stringResource(R.string.swipe_trail_effect_sparkle),
                            stringResource(R.string.swipe_trail_effect_glow),
                            stringResource(R.string.swipe_trail_effect_solid),
                            stringResource(R.string.swipe_trail_effect_fade),
                            stringResource(R.string.swipe_trail_effect_rainbow),
                            stringResource(R.string.common_none)
                        ),
                        selectedIndex = when (swipeTrailEffect) {
                            "sparkle" -> 0
                            "glow" -> 1
                            "solid" -> 2
                            "fade" -> 3
                            "rainbow" -> 4
                            "none" -> 5
                            else -> 0
                        },
                        onSelectionChange = { index ->
                            swipeTrailEffect = when (index) {
                                0 -> "sparkle"
                                1 -> "glow"
                                2 -> "solid"
                                3 -> "fade"
                                4 -> "rainbow"
                                5 -> "none"
                                else -> "sparkle"
                            }
                            saveSetting("swipe_trail_effect", swipeTrailEffect)
                        }
                    )

                    // Trail width
                    SettingsSlider(
                        title = stringResource(R.string.swipe_trail_width_title),
                        description = stringResource(R.string.swipe_trail_width_desc),
                        value = swipeTrailWidth,
                        valueRange = SettingsRanges.SWIPE_TRAIL_WIDTH,
                        increment = 1f,
                        onValueChange = {
                            swipeTrailWidth = it
                            saveSetting("swipe_trail_width", swipeTrailWidth)
                        },
                        displayValue = "%.0fdp".format(swipeTrailWidth)
                    )

                    // Glow radius — sparkle renders on the glow base (Keyboard2View),
                    // so the radius applies to both effects (F-5).
                    if (swipeTrailEffect == "glow" || swipeTrailEffect == "sparkle") {
                        SettingsSlider(
                            title = stringResource(R.string.swipe_trail_glow_radius_title),
                            description = stringResource(R.string.swipe_trail_glow_radius_desc),
                            value = swipeTrailGlowRadius,
                            valueRange = SettingsRanges.SWIPE_TRAIL_GLOW_RADIUS,
                            increment = 1f,
                            onValueChange = {
                                swipeTrailGlowRadius = it
                                saveSetting("swipe_trail_glow_radius", swipeTrailGlowRadius)
                            },
                            displayValue = "%.0fdp".format(swipeTrailGlowRadius)
                        )
                    }

                    // Color picker (simple preset colors)
                    SettingsDropdown(
                        title = stringResource(R.string.swipe_trail_color_title),
                        description = stringResource(R.string.swipe_trail_color_desc),
                        // Display labels, index-aligned with the ARGB `when` blocks below; the
                        // stored pref value is the colour int, never the label.
                        options = listOf(
                            stringResource(R.string.swipe_trail_color_jewel_purple),
                            stringResource(R.string.swipe_trail_color_electric_blue),
                            stringResource(R.string.swipe_trail_color_emerald_green),
                            stringResource(R.string.swipe_trail_color_sunset_orange),
                            stringResource(R.string.swipe_trail_color_ruby_red),
                            stringResource(R.string.swipe_trail_color_silver),
                            stringResource(R.string.swipe_trail_color_gold)
                        ),
                        selectedIndex = when (swipeTrailColor) {
                            0xFF9B59B6.toInt() -> 0  // Jewel Purple
                            0xFF3498DB.toInt() -> 1  // Electric Blue
                            0xFF2ECC71.toInt() -> 2  // Emerald Green
                            0xFFF39C12.toInt() -> 3  // Sunset Orange
                            0xFFE74C3C.toInt() -> 4  // Ruby Red
                            0xFFC0C0C0.toInt() -> 5  // Silver
                            0xFFFFD700.toInt() -> 6  // Gold
                            else -> 0
                        },
                        onSelectionChange = { index ->
                            swipeTrailColor = when (index) {
                                0 -> 0xFF9B59B6.toInt()  // Jewel Purple
                                1 -> 0xFF3498DB.toInt()  // Electric Blue
                                2 -> 0xFF2ECC71.toInt()  // Emerald Green
                                3 -> 0xFFF39C12.toInt()  // Sunset Orange
                                4 -> 0xFFE74C3C.toInt()  // Ruby Red
                                5 -> 0xFFC0C0C0.toInt()  // Silver
                                6 -> 0xFFFFD700.toInt()  // Gold
                                else -> 0xFF9B59B6.toInt()
                            }
                            saveSetting("swipe_trail_color", swipeTrailColor)
                        }
                    )
                }
            }
}
