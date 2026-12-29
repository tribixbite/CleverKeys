package tribixbite.cleverkeys.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.SettingsActivity
import tribixbite.cleverkeys.ui.settings.io.PackArchiveKind
import tribixbite.cleverkeys.ui.settings.io.confirmExternalPackImport

private const val READING_TIME_MS = 700L

/**
 * Asks before a pack ZIP from another app is imported: what it claims to be and which installed
 * pack it replaces. Shown while `pendingExternalPackImport` is set (ViewModel state, so a rotation
 * keeps it); anything but the confirm button drops the file.
 *
 * The sender picks the moment, and a second share replaces the pack shown: the import button takes
 * no tap until this pack has been on screen for [READING_TIME_MS], so a tap meant for something else
 * confirms nothing.
 */
@Composable
internal fun SettingsActivity.ExternalPackImportDialog() {
    val pending = pendingExternalPackImport ?: return
    val body = when (pending.kind) {
        PackArchiveKind.LANGUAGE -> R.string.pack_share_confirm_body_language
        PackArchiveKind.VOICE -> R.string.pack_share_confirm_body_voice
        else -> R.string.pack_share_confirm_body_gif
    }
    var readable by remember(pending) { mutableStateOf(false) }
    LaunchedEffect(pending) {
        delay(READING_TIME_MS)
        readable = true
    }
    AlertDialog(
        onDismissRequest = { settingsViewModel.dismissExternalPackImport() },
        title = { Text(stringResource(R.string.pack_share_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(body, pending.name))
                if (pending.previewOnly) Text(stringResource(R.string.gif_preview_only_note))
                pending.replacesName?.let {
                    Text(
                        stringResource(R.string.pack_share_confirm_replaces, it),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = readable, onClick = {
                if (settingsViewModel.takeExternalPackImport(pending)) confirmExternalPackImport(pending)
            }) {
                Text(stringResource(R.string.pack_share_confirm_import))
            }
        },
        dismissButton = {
            TextButton(onClick = { settingsViewModel.dismissExternalPackImport() }) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
