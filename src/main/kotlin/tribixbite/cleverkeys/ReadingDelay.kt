package tribixbite.cleverkeys

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

/** How long a question another app can raise is in front before its confirm button takes a tap. */
internal const val READING_TIME_MS = 700L

/**
 * True once the question about [subject] has been in front for [READING_TIME_MS], so that a tap meant
 * for something else confirms nothing. It starts again each time the screen comes back to the front:
 * another app can cover it with a see-through one while the time runs, then step aside.
 */
@Composable
internal fun rememberReadable(subject: Any): State<Boolean> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val readable = remember(subject) { mutableStateOf(false) }
    LaunchedEffect(subject, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                delay(READING_TIME_MS)
                readable.value = true
                awaitCancellation()
            } finally {
                readable.value = false
            }
        }
    }
    return readable
}
