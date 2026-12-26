package tribixbite.cleverkeys

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import tribixbite.cleverkeys.backup.NewIntentsQuestion
import tribixbite.cleverkeys.customization.LayoutIntents

/** The import button takes no tap before the list has been in front for this long. */
internal const val NEW_INTENTS_READING_TIME_MS = 700L

/** More lines than anybody reads; a file can hold thousands. */
private const val MAX_LISTED = 30

/**
 * Shows [question] while an import waits for its answer: the keys of the backup that start other
 * apps, and Import or Cancel. Back is Cancel; a tap beside the dialog does nothing, so that the
 * question cannot go away unseen.
 *
 * Another app can pick the moment (a headless import, or a screen opened over this one), so the
 * import button waits [NEW_INTENTS_READING_TIME_MS] each time the dialog comes to the front.
 */
@Composable
internal fun NewIntentsDialog(question: NewIntentsQuestion) {
    val asked by question.asked.collectAsState()
    asked?.let { NewIntentsDialog(it.intents, onAnswer = it::answer) }
}

@Composable
private fun NewIntentsDialog(intents: List<String>, onAnswer: (Boolean) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var readable by remember(intents) { mutableStateOf(false) }
    LaunchedEffect(intents, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                delay(NEW_INTENTS_READING_TIME_MS)
                readable = true
                awaitCancellation()
            } finally {
                readable = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.layout_manager_intents_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.backup_intents_message))
                for (json in intents.take(MAX_LISTED)) {
                    Text(LayoutIntents.describe(json), style = MaterialTheme.typography.bodySmall)
                }
                val rest = intents.size - MAX_LISTED
                if (rest > 0) Text(pluralStringResource(R.plurals.import_preview_names_more, rest, rest))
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
