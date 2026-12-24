package tribixbite.cleverkeys.ui.settings.sections

import tribixbite.cleverkeys.ui.settings.searchTarget
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.ui.settings.CollapsibleSettingsSection
import tribixbite.cleverkeys.ui.settings.GitHubInfoCard
import tribixbite.cleverkeys.ui.settings.VersionInfoCard
import tribixbite.cleverkeys.ui.settings.resetAllSettings

@Composable
internal fun SettingsActivity.VersionActionsSection() {
            // Version and Actions Section (Collapsible)
            CollapsibleSettingsSection(
                title = stringResource(R.string.settings_section_info),
                expanded = infoSectionExpanded,
                onExpandChange = { infoSectionExpanded = it },
                sectionId = "section_info"
            ) {
                VersionInfoCard()

                // GitHub release info
                GitHubInfoCard()

                // Reset settings button
                Button(
                    onClick = { settingsViewModel.showResetAllSettingsDialog = true },
                    modifier = Modifier.fillMaxWidth().then(searchTarget("reset_all_settings")),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        // The default content colour is onPrimary: dark blue on dark grey here.
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                ) {
                    Text(stringResource(R.string.settings_reset_button))
                }

                // Note: Self-update feature removed for F-Droid compliance
                // F-Droid handles updates automatically

            }
}

/** "Reset all settings?": shown by the Settings content, so it survives a rotation. */
@Composable
internal fun SettingsActivity.ResetAllSettingsDialog() {
    if (!settingsViewModel.showResetAllSettingsDialog) return
    val close = { settingsViewModel.showResetAllSettingsDialog = false }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.settings_reset_dialog_title)) },
        text = { Text(stringResource(R.string.settings_reset_dialog_message)) },
        confirmButton = {
            TextButton(onClick = {
                close()
                resetAllSettings()
            }) { Text(stringResource(R.string.settings_reset_dialog_confirm), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.common_cancel)) } },
    )
}
