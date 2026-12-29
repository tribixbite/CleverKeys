package tribixbite.cleverkeys

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import tribixbite.cleverkeys.backup.NewIntentsQuestion
import tribixbite.cleverkeys.customization.LayoutIntents

/**
 * Shows [question] while an import waits for its answer: the keys of the backup that start other
 * apps, and Import or Cancel. Back is Cancel; a tap beside the dialog does nothing, so that the
 * question cannot go away unseen.
 *
 * Another app can pick the moment (a headless import, or a screen opened over this one), so the
 * import button waits each time the dialog comes to the front ([rememberReadable]). Every intent is
 * listed: one left out would be agreed to unseen (audit 2026-12-27, 2.5).
 */
@Composable
internal fun NewIntentsDialog(question: NewIntentsQuestion) {
    val asked by question.asked.collectAsState()
    asked?.let { NewIntentsDialog(it.intents, onAnswer = it::answer) }
}

@Composable
private fun NewIntentsDialog(intents: List<String>, onAnswer: (Boolean) -> Unit) {
    val readable by rememberReadable(intents)
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.layout_manager_intents_title)) },
        text = {
            // Lazy: a file can hold thousands.
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text(stringResource(R.string.backup_intents_message)) }
                items(intents) { json ->
                    Text(LayoutIntents.describe(json), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = readable, onClick = { onAnswer(true) }) {
                Text(stringResource(R.string.backup_intents_import))
            }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(false) }) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}
