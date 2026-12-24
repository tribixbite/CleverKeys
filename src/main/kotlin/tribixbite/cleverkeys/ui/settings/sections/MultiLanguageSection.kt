package tribixbite.cleverkeys.ui.settings.sections

import tribixbite.cleverkeys.ui.settings.searchTarget
import tribixbite.cleverkeys.LanguageDetector
import tribixbite.cleverkeys.LanguagePrefs
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.SwissSpelling
import tribixbite.cleverkeys.LayoutLanguageBinding
import tribixbite.cleverkeys.SettingsRanges
import tribixbite.cleverkeys.langpack.LanguagePackManifest
import tribixbite.cleverkeys.langpack.NoticeTextLayout
import tribixbite.cleverkeys.langpack.PackAttributionDisplay
import tribixbite.cleverkeys.ui.settings.CollapsibleSettingsSection
import tribixbite.cleverkeys.ui.settings.SettingsDropdown
import tribixbite.cleverkeys.ui.settings.SettingsSlider
import tribixbite.cleverkeys.ui.settings.SettingsSwitch
import tribixbite.cleverkeys.ui.settings.io.LanguagePackImportStatus
import tribixbite.cleverkeys.ui.settings.io.deleteLanguagePack
import tribixbite.cleverkeys.ui.settings.io.getLanguageDisplayName
import tribixbite.cleverkeys.ui.settings.io.importLanguagePack
import tribixbite.cleverkeys.ui.settings.io.loadLanguagePackNotice
import tribixbite.cleverkeys.ui.settings.io.rescanContractionCollisions
import tribixbite.cleverkeys.ui.settings.openExternalUrl
import tribixbite.cleverkeys.ui.settings.saveSetting
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The NOTICE.txt viewer's state: which pack is open, and its text once loaded. [text] is null
 * while loading AND when the pack kept no notice; [loaded] tells the two apart.
 */
private data class PackNoticeViewer(val packName: String, val loaded: Boolean, val text: String?)

/**
 * Whether Settings shows a language PAIR (pure, `MultiLanguagePairTest`). The secondary block —
 * its note, weight and the Auto-Detect row — used to show for any stored secondary other than
 * "none", so a blank one or one equal to the primary (the primary changed to the old secondary;
 * the dropdown, which never lists the primary, then shows "None") showed "Auto-Detect is not
 * available for this pair" with no pair (todo 2026-11-26).
 */
internal object MultiLanguagePair {
    /**
     * The secondary language that forms a pair with [primary], or null when there is none. The
     * blank/"none" rule is the shared resolver's ([LayoutLanguageBinding.resolve], as for
     * `LanguagePrefs.userLanguages`); this adds only that a language is no pair with itself.
     * Called inside the Multi-Language block, so Multi-Language counts as on.
     *
     * A secondary not among [available] (its pack was removed, or a restored backup names one
     * not installed) is no pair either: the dropdown, which lists only [available], shows "None"
     * for it, and the block under it must agree (Saga 2026-11-26). The check is the resolver's
     * `isAvailable`, the one the keyboard's Config resolves its active secondary with.
     */
    fun chosenSecondary(primary: String, secondary: String?, available: Collection<String>): String? =
        LayoutLanguageBinding.resolve(
            bindings = emptyList(),
            currentIndex = 0,
            userPrimary = primary,
            multilangEnabled = true,
            userSecondary = secondary?.trim(),
            isAvailable = { it in available },
        ).secondary?.takeIf { it.isNotBlank() && it != primary }
}

@Composable
internal fun SettingsActivity.MultiLanguageSection() {
            // Language-pack NOTICE.txt viewer (licensing-audit follow-up). Local, not in the
            // ViewModel: it is a read-only view that is cheap to reopen after a rotation.
            var noticeViewer by remember { mutableStateOf<PackNoticeViewer?>(null) }
            // Pack awaiting delete confirmation (device finding 2026-09-29: a single tap on
            // Delete used to remove an installed pack outright). Holds code + display name.
            var pendingPackDelete by remember { mutableStateOf<Pair<String, String>?>(null) }

            // Multi-Language Section (Collapsible)
            CollapsibleSettingsSection(
                title = stringResource(R.string.settings_section_multilang),
                expanded = multiLangSectionExpanded,
                onExpandChange = { multiLangSectionExpanded = it },
                sectionId = "section_multilang"
            ) {
                SettingsSwitch(
                    title = stringResource(R.string.multilang_enable_title),
                    description = stringResource(R.string.multilang_enable_desc),
                    checked = multiLangEnabled,
                    onCheckedChange = {
                        multiLangEnabled = it
                        saveSetting(LanguagePrefs.MULTILANG, it)
                    },
                    highlightId = "multilang"
                )

                // GH #186/#61: a layout can carry its own language (Layout Manager). Shown
                // whether or not Multi-Language is on — a binding works in both cases.
                Text(
                    text = stringResource(R.string.multilang_layout_binding_hint),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp)
                )
                // 2026-10-08 audit: say when a binding is actually configured, not only that one
                // can be — the selectors below are then overridden while that layout is active.
                if (boundLayoutLanguages.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            R.string.multilang_layout_bound_note,
                            boundLayoutLanguages.joinToString(", ") { getLanguageDisplayName(it) },
                        ),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                    )
                }

                // D2: Swiss German spelling. Shown only while German is selected in any way it can
                // be served: as the primary (with or without Multi-Language), as the secondary
                // while Multi-Language is on, or as a layout's bound language.
                val germanSelected = SwissSpelling.isGerman(primaryLanguage) ||
                    (multiLangEnabled && SwissSpelling.isGerman(secondaryLanguage)) ||
                    boundLayoutLanguages.any { SwissSpelling.isGerman(it) }
                if (germanSelected) {
                    SettingsSwitch(
                        title = stringResource(R.string.multilang_swiss_spelling_title),
                        description = stringResource(R.string.multilang_swiss_spelling_desc),
                        checked = germanSwissSpelling,
                        onCheckedChange = {
                            germanSwissSpelling = it
                            // Reload: Config refresh -> ActiveLanguageSync.applySwissSpelling.
                            saveSetting(LanguagePrefs.GERMAN_SWISS_SPELLING, it)
                        }
                    )
                }

                if (multiLangEnabled) {
                    // Primary Language selector - any QWERTY-compatible language
                    // NN outputs 26 letters, dictionary provides accent recovery
                    // v1.1.94: Filter out "en" from availableSecondaryLanguages to avoid duplicate
                    val primaryOptions = listOf("en") + availableSecondaryLanguages.filter { it != "en" }
                    val primaryDisplayOptions = primaryOptions.map { getLanguageDisplayName(it) }
                    val primarySelectedIndex = primaryOptions.indexOf(primaryLanguage).coerceAtLeast(0)

                    SettingsDropdown(
                        title = stringResource(R.string.multilang_primary_title),
                        description = stringResource(R.string.multilang_primary_desc),
                        options = primaryDisplayOptions,
                        selectedIndex = primarySelectedIndex,
                        onSelectionChange = { index ->
                            primaryLanguage = primaryOptions.getOrElse(index) { "en" }
                            saveSetting(LanguagePrefs.PRIMARY, primaryLanguage)
                        rescanContractionCollisions()
                            // Reload per-language prefix boost settings
                        }
                    )

                    // Secondary Language selector - shows available V2 dictionaries
                    val secondaryOptions = listOf("none") + availableSecondaryLanguages.filter { it != primaryLanguage }
                    val secondaryDisplayOptions = secondaryOptions.map { getLanguageDisplayName(it) }
                    val secondarySelectedIndex = secondaryOptions.indexOf(secondaryLanguage).coerceAtLeast(0)

                    SettingsDropdown(
                        title = stringResource(R.string.multilang_secondary_title),
                        description = stringResource(
                            if (availableSecondaryLanguages.isEmpty()) R.string.multilang_secondary_none_available
                            else R.string.multilang_secondary_desc
                        ),
                        options = secondaryDisplayOptions,
                        selectedIndex = secondarySelectedIndex,
                        onSelectionChange = { index ->
                            secondaryLanguage = secondaryOptions.getOrElse(index) { "none" }
                            saveSetting(LanguagePrefs.SECONDARY, secondaryLanguage)
                        rescanContractionCollisions()
                            // Dictionary reload: Config refresh -> ActiveLanguageSync (GH #186/#61)
                        }
                    )

                    if (MultiLanguagePair.chosenSecondary(primaryLanguage, secondaryLanguage, availableSecondaryLanguages) != null) {
                        Text(
                            text = stringResource(R.string.multilang_secondary_note),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 8.dp)
                        )

                        // v1.1.94: Secondary language prediction weight slider
                        SettingsSlider(
                            title = stringResource(R.string.multilang_secondary_weight_title),
                            description = stringResource(R.string.multilang_secondary_weight_desc),
                            value = secondaryPredictionWeight,
                            valueRange = SettingsRanges.SECONDARY_PREDICTION_WEIGHT,
                            increment = 0.05f,
                            onValueChange = {
                                secondaryPredictionWeight = it
                                saveSetting("pref_secondary_prediction_weight", secondaryPredictionWeight)
                            },
                            displayValue = "%.2f".format(secondaryPredictionWeight)
                        )

                        // Detection switches only between the primary and this secondary
                        // language (WordPredictor.tryAutoLanguageDetection), so it is offered
                        // only while one is chosen (2026-11-25), and only when the detector can
                        // score both: with one it has no profile for (Italian, Dutch, an imported
                        // pack) it could switch away and never back, so the keyboard does not
                        // run it for that pair and Settings says why (pre-tag review S7).
                        val detectable = LanguageDetector.canChooseBetween(listOf(primaryLanguage, secondaryLanguage))
                        if (detectable) {
                            SettingsSwitch(
                                title = stringResource(R.string.multilang_auto_detect_title),
                                description = stringResource(R.string.multilang_auto_detect_desc),
                                checked = autoDetectLanguage,
                                onCheckedChange = {
                                    autoDetectLanguage = it
                                    saveSetting("pref_auto_detect_language", it)
                                }
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.multilang_auto_detect_unavailable),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 8.dp)
                            )
                        }

                        if (detectable && autoDetectLanguage) {
                            SettingsSlider(
                                title = stringResource(R.string.multilang_detection_sensitivity_title),
                                description = stringResource(R.string.multilang_detection_sensitivity_desc),
                                value = languageDetectionSensitivity,
                                valueRange = SettingsRanges.LANGUAGE_DETECTION_SENSITIVITY,
                                increment = 0.05f,
                                onValueChange = {
                                    languageDetectionSensitivity = it
                                    saveSetting("pref_language_detection_sensitivity", languageDetectionSensitivity)
                                },
                                displayValue = "%.2f".format(languageDetectionSensitivity)
                            )
                        }
                    }

                    // The per-language "Prefix Boost" block (boost strength / max boost /
                    // max cumulative boost / strict start char) was removed on 2026-08-18.
                    // Every one of those sliders wrote a `neural_prefix_boost_*` pref read
                    // ONLY by the deleted transformer's beam search; the CTC and geometric
                    // engines score candidates from the lexicon and key geometry instead.

                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(12.dp))

                    // Quick Language Toggle Section (v1.2.0)
                    Text(
                        text = stringResource(R.string.multilang_quick_toggle_header),
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                    Text(
                        text = stringResource(R.string.multilang_quick_toggle_desc),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    // Alternate Primary Language selector
                    val altPrimaryOptions = availableSecondaryLanguages.filter { it != primaryLanguage }
                    if (altPrimaryOptions.isNotEmpty()) {
                        val altPrimaryDisplayOptions = altPrimaryOptions.map { getLanguageDisplayName(it) }
                        val altPrimarySelectedIndex = altPrimaryOptions.indexOf(primaryLanguageAlt).coerceAtLeast(0)

                        SettingsDropdown(
                            title = stringResource(R.string.multilang_alternate_primary_title),
                            description = stringResource(R.string.multilang_toggle_between, getLanguageDisplayName(primaryLanguage), getLanguageDisplayName(primaryLanguageAlt)),
                            options = altPrimaryDisplayOptions,
                            selectedIndex = altPrimarySelectedIndex,
                            onSelectionChange = { index ->
                                primaryLanguageAlt = altPrimaryOptions.getOrElse(index) { "es" }
                                saveSetting(LanguagePrefs.PRIMARY_ALT, primaryLanguageAlt)
                                rescanContractionCollisions()
                            }
                        )
                    }

                    // Alternate Secondary Language selector
                    val altSecondaryOptions = listOf("none") + availableSecondaryLanguages.filter {
                        it != secondaryLanguage && it != primaryLanguage
                    }
                    val altSecondaryDisplayOptions = altSecondaryOptions.map { getLanguageDisplayName(it) }
                    val altSecondarySelectedIndex = altSecondaryOptions.indexOf(secondaryLanguageAlt).coerceAtLeast(0)

                    SettingsDropdown(
                        title = stringResource(R.string.multilang_alternate_secondary_title),
                        description = stringResource(R.string.multilang_toggle_between, getLanguageDisplayName(secondaryLanguage), getLanguageDisplayName(secondaryLanguageAlt)),
                        options = altSecondaryDisplayOptions,
                        selectedIndex = altSecondarySelectedIndex,
                        onSelectionChange = { index ->
                            secondaryLanguageAlt = altSecondaryOptions.getOrElse(index) { "none" }
                            saveSetting(LanguagePrefs.SECONDARY_ALT, secondaryLanguageAlt)
                            rescanContractionCollisions()
                        }
                    )

                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(12.dp))

                    // Language Packs Section
                    Text(
                        text = stringResource(R.string.multilang_packs_header),
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        // Landing row of the "Language Packs" search entry: scrolled to AND
                        // highlighted (Saga 2026-11-29: a bare position registration left the
                        // result on a header nothing marked).
                        modifier = Modifier.padding(bottom = 4.dp).then(searchTarget("language_packs"))
                    )
                    Text(
                        text = stringResource(R.string.multilang_packs_desc),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                    // Link to the GitHub `langpacks` release carrying the prebuilt zips
                    // (opens the browser; SAF import below).
                    Text(
                        text = stringResource(R.string.multilang_browse_packs),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable {
                                openExternalUrl(SettingsActivity.LANGUAGE_PACKS_URL)
                            }
                            .padding(bottom = 8.dp)
                    )

                    // Installed packs count
                    Text(
                        text = pluralStringResource(
                            R.plurals.multilang_installed_count,
                            installedLanguagePacks.size,
                            installedLanguagePacks.size
                        ),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = { importLanguagePack() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.multilang_import_pack))
                        }
                        OutlinedButton(
                            onClick = { showLanguagePackDialog = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.multilang_manage))
                        }
                    }

                    // Import status message
                    languagePackImportStatus?.let { status ->
                        Text(
                            text = status.message,
                            fontSize = 11.sp,
                            color = if (status is LanguagePackImportStatus.Failed)
                                MaterialTheme.colorScheme.error
                            else
                                MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
            }

            // Cross-language contraction collision warning (2026-08-20).
            //
            // Shown ONLY when an imported pack contributed a collision. Bundled-language
            // collisions are handled by the shipped sidecars and were handled before the user
            // touched anything, so announcing those too would be noise — and a dialog that
            // usually says nothing actionable is a dialog people learn to dismiss unread.
            //
            // The framing is deliberately "this was prevented", not "this is broken": by the
            // time the dialog appears the demotion is already cached and will apply on the next
            // language load. The user is being told what their pack does, not asked to fix it.
            if (showCollisionWarningDialog) {
                AlertDialog(
                    onDismissRequest = { showCollisionWarningDialog = false },
                    title = { Text(stringResource(R.string.collision_warning_title)) },
                    text = {
                        Column {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.collision_warning_body,
                                    collisionWarningKeyCount,
                                    collisionWarningKeyCount,
                                    collisionWarningLanguages,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (collisionWarningExamples.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = stringResource(R.string.collision_warning_examples),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp
                                )
                                collisionWarningExamples.forEach { (key, display) ->
                                    Text(
                                        text = stringResource(R.string.multilang_collision_example, key, display),
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showCollisionWarningDialog = false }) {
                            Text(stringResource(android.R.string.ok))
                        }
                    }
                )
            }

            // Language Pack Management Dialog
            if (showLanguagePackDialog) {
                AlertDialog(
                    onDismissRequest = { showLanguagePackDialog = false },
                    title = { Text(stringResource(R.string.multilang_packs_dialog_title)) },
                    text = {
                        // Scrollable: with the per-pack "Source & license" sections expanded the
                        // list easily outgrows the dialog.
                        val packProblemText = tribixbite.cleverkeys.rememberResultText()
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            if (installedLanguagePacks.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.multilang_packs_dialog_empty),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                installedLanguagePacks.forEach { pack ->
                                    key(pack.code) {
                                        Card(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 4.dp)
                                        ) {
                                            Column {
                                                Row(
                                                    // No bottom padding: the "Source & license"
                                                    // header below supplies the card's lower edge.
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(start = 12.dp, end = 12.dp, top = 12.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = pack.name,
                                                            fontWeight = FontWeight.Medium
                                                        )
                                                        Text(
                                                            text = pluralStringResource(
                                                                R.plurals.multilang_pack_stats,
                                                                pack.wordCount,
                                                                pack.code,
                                                                pack.wordCount
                                                            ),
                                                            fontSize = 11.sp,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                        // gh #184: say why this pack is not used.
                                                        languagePackProblems[pack.code]?.let { problem ->
                                                            Text(
                                                                text = problem.render(packProblemText),
                                                                fontSize = 11.sp,
                                                                color = MaterialTheme.colorScheme.error
                                                            )
                                                        }
                                                    }
                                                    TextButton(
                                                        onClick = { pendingPackDelete = pack.code to pack.name }
                                                    ) {
                                                        Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                                                    }
                                                }
                                                LanguagePackAttributionSection(
                                                    pack = pack,
                                                    onViewNotice = {
                                                        noticeViewer = PackNoticeViewer(pack.name, loaded = false, text = null)
                                                        loadLanguagePackNotice(pack.code) { text ->
                                                            // Ignore a late result for a viewer the user already closed.
                                                            if (noticeViewer?.packName == pack.name) {
                                                                noticeViewer = PackNoticeViewer(pack.name, loaded = true, text = text)
                                                            }
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showLanguagePackDialog = false }) {
                            Text(stringResource(R.string.common_close))
                        }
                    }
                )
            }

            // Destructive-action confirmation, same shape as the GIF pack removal dialog:
            // named title, what is removed vs kept, error-coloured confirm, Cancel to dismiss.
            // Stacks over the management dialog; either button returns there.
            pendingPackDelete?.let { (code, name) ->
                AlertDialog(
                    onDismissRequest = { pendingPackDelete = null },
                    title = { Text(stringResource(R.string.multilang_pack_delete_title, name)) },
                    text = { Text(stringResource(R.string.multilang_pack_delete_body)) },
                    confirmButton = {
                        TextButton(onClick = {
                            pendingPackDelete = null
                            deleteLanguagePack(code)
                        }) {
                            Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingPackDelete = null }) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    }
                )
            }

            // Full NOTICE.txt of one pack, opened from its "Source & license" section. Stacks
            // over the management dialog; closing it returns there.
            noticeViewer?.let { viewer ->
                AlertDialog(
                    onDismissRequest = { noticeViewer = null },
                    title = { Text(stringResource(R.string.multilang_pack_notice_title, viewer.packName)) },
                    text = {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            when {
                                // Loading a ~3 KB file: leave the body empty rather than flash a spinner.
                                !viewer.loaded -> Unit
                                viewer.text == null -> Text(
                                    text = stringResource(R.string.multilang_pack_notice_missing),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                // NOTICE.txt is laid out for 80 columns; rendered verbatim its
                                // ===== rules and hard-wrapped prose wrapped raggedly in a phone
                                // dialog (device finding 2026-09-29). NoticeTextLayout re-flows
                                // the prose, draws rules as dividers and keeps indented lines
                                // verbatim. Selectable, so a URL or a credit can be copied out.
                                else -> SelectionContainer {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        NoticeTextLayout.parse(viewer.text).forEach { block ->
                                            when (block) {
                                                NoticeTextLayout.Block.Rule -> HorizontalDivider()
                                                is NoticeTextLayout.Block.Paragraph -> Text(
                                                    text = block.text,
                                                    fontSize = 12.sp,
                                                    lineHeight = 16.sp,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                is NoticeTextLayout.Block.Preformatted -> Text(
                                                    text = block.text,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 11.sp,
                                                    lineHeight = 15.sp,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { noticeViewer = null }) {
                            Text(stringResource(R.string.common_close))
                        }
                    }
                )
            }
}

/**
 * A pack card's collapsible "Source & license" section (data-licensing audit 2026-09-26
 * follow-up): the pack licence, the data credit line and the source link(s) from the pack's
 * manifest, plus a button for the full NOTICE.txt. Collapsed by default so the card stays one
 * line tall. Packs built before 2026-09-27 carry no attribution and get a one-line note
 * instead. Every display decision is made by [PackAttributionDisplay].
 */
@Composable
private fun SettingsActivity.LanguagePackAttributionSection(
    pack: LanguagePackManifest,
    onViewNotice: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val display = remember(pack) { PackAttributionDisplay.from(pack) }

    Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp)) {
        // Header row: full-width, 48dp minimum touch target.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { expanded = !expanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.multilang_pack_attribution_toggle),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.primary
            )
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(bottom = 8.dp)
            ) {
                if (!display.hasAttribution) {
                    Text(
                        text = stringResource(R.string.multilang_pack_attribution_missing),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    display.license?.let { license ->
                        Text(
                            text = stringResource(R.string.multilang_pack_license, license),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    display.attribution?.let { credit ->
                        SelectionContainer {
                            Text(
                                text = credit,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (display.sources.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.multilang_pack_source_label),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                        display.sources.forEach { source ->
                            if (source.isLink) {
                                // Only http(s) reaches here (PackAttributionDisplay), so the
                                // intent can only ever open a web page. 48dp row = touch target.
                                Box(
                                    contentAlignment = Alignment.CenterStart,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clickable(role = Role.Button) {
                                            // No browser: the URL is still readable on screen.
                                            openExternalUrl(source.text)
                                        }
                                ) {
                                    Text(
                                        text = source.text,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.primary,
                                        textDecoration = TextDecoration.Underline
                                    )
                                }
                            } else {
                                SelectionContainer {
                                    Text(
                                        text = source.text,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    TextButton(onClick = onViewNotice) {
                        Text(stringResource(R.string.multilang_pack_view_notice), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
