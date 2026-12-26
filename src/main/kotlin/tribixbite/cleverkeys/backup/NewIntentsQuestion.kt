package tribixbite.cleverkeys.backup

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking

/**
 * "This backup adds keys that start other apps. Import it?": an import running off the main thread
 * asks and waits, a screen shows [asked] (`NewIntentsDialog`) and answers.
 *
 * The answer is no unless somebody says yes: with no screen to ask on, or when the last one is
 * left, [ask] returns false. A screen that is only recreated (rotation) keeps the question.
 *
 * Pure coroutine code, pinned by `NewIntentsQuestionTest`.
 */
internal class NewIntentsQuestion {
    /** One question about [intents] (JSON). Only its first answer counts. */
    class Asked(val intents: List<String>) {
        private val reply = CompletableDeferred<Boolean>()

        fun answer(yes: Boolean) {
            reply.complete(yes)
        }

        fun await(): Boolean = runBlocking { reply.await() }
    }

    private val _asked = MutableStateFlow<Asked?>(null)

    /** The question on screen, or null. */
    val asked: StateFlow<Asked?> = _asked.asStateFlow()

    /** Guards [screens] and [left] together with a question being put. */
    private val lock = Any()
    private val screens = HashSet<Any>()

    /** No screen has been opened yet, or the last one was left for good. */
    private var left = true

    /** Ask about [intents] and block until the answer. Never call it on the main thread. */
    fun ask(intents: List<String>): Boolean {
        val question = Asked(intents)
        synchronized(lock) {
            if (left) return false
            _asked.value = question
        }
        try {
            return question.await()
        } finally {
            _asked.compareAndSet(question, null)
        }
    }

    /** [screen] shows this question from now on. */
    fun attach(screen: Any) {
        synchronized(lock) {
            screens += screen
            left = false
        }
    }

    /** [screen] is gone. [finishing] is false when another instance of it follows (rotation). */
    fun detach(screen: Any, finishing: Boolean) {
        synchronized(lock) {
            screens -= screen
            if (!finishing || screens.isNotEmpty()) return
            left = true
            _asked.value?.answer(false)
        }
    }
}
