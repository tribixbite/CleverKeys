package tribixbite.cleverkeys.ui.settings.sections

import tribixbite.cleverkeys.ui.settings.searchTarget
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.ui.settings.CollapsibleSettingsSection
import tribixbite.cleverkeys.ui.settings.FAQSection
import tribixbite.cleverkeys.ui.settings.openOpenSourceLicenses
import tribixbite.cleverkeys.ui.settings.openWikiInBrowser

@Composable
internal fun SettingsActivity.HelpSection() {
            // Help Section (Collapsible) - FAQ and Wiki
            CollapsibleSettingsSection(
                title = stringResource(R.string.settings_section_help),
                expanded = helpSectionExpanded,
                onExpandChange = { helpSectionExpanded = it },
                sectionId = "help_faq"
            ) {
                // FAQ Items
                FAQSection()

                Spacer(modifier = Modifier.height(16.dp))

                // Online Wiki Button
                Button(
                    onClick = { openWikiInBrowser() },
                    modifier = Modifier.fillMaxWidth().then(searchTarget("help_open_wiki")),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary
                    )
                ) {
                    Text(stringResource(R.string.help_open_wiki))
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Third-party data attribution (CC BY 4.0 / CC BY 2.0 FR require it to be
                // reachable from the app, not only from the repository's NOTICE file).
                Text(
                    text = stringResource(R.string.help_third_party_data),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(8.dp))

                // NOTICE and the full text of every licence it cites, read from APK assets: the
                // MIT, Unicode and LGPL notices of shipped components must travel with the app
                // (OpenSourceLicensesActivity).
                OutlinedButton(
                    onClick = { openOpenSourceLicenses() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.licenses_title))
                }
            }
}
