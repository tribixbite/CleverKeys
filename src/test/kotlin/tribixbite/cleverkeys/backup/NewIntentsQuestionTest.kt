package tribixbite.cleverkeys.backup

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

/** A backup's question about keys that start other apps ([NewIntentsQuestion]): no, unless somebody says yes. */
class NewIntentsQuestionTest {

    private val question = NewIntentsQuestion()
    private val intents = listOf("""{"name":"one"}""")

    /** Asks on another thread, hands [during] the question on screen, and returns the answer. */
    private fun answerTo(during: (NewIntentsQuestion.Asked) -> Unit): Boolean = runBlocking {
        val answer: Deferred<Boolean> = async(Dispatchers.IO) { question.ask(intents) }
        withTimeout(5_000) {
            val asked = question.asked.filterNotNull().first()
            assertThat(answer.isCompleted).isFalse()
            during(asked)
            answer.await()
        }
    }

    @Test
    fun theAnswerIsTheUsersAndTheQuestionGoesAway() {
        question.attach("screen")
        assertThat(answerTo { assertThat(it.intents).isEqualTo(intents); it.answer(true) }).isTrue()
        assertThat(question.asked.value).isNull()
        assertThat(answerTo { it.answer(false) }).isFalse()
    }

    @Test
    fun onlyTheFirstAnswerCounts() {
        question.attach("screen")
        assertThat(answerTo { it.answer(false); it.answer(true) }).isFalse()
    }

    @Test
    fun withoutAScreenItIsNo() {
        assertThat(question.ask(intents)).isFalse()
        question.attach("screen")
        question.detach("screen", finishing = true)
        assertThat(question.ask(intents)).isFalse()
        assertThat(question.asked.value).isNull()
    }

    @Test
    fun leavingTheScreenIsNo() {
        question.attach("screen")
        assertThat(answerTo { question.detach("screen", finishing = true) }).isFalse()
    }

    @Test
    fun aRotationKeepsTheQuestion() {
        question.attach("old")
        assertThat(answerTo { asked ->
            question.detach("old", finishing = false)
            question.attach("new")
            assertThat(question.asked.value).isSameInstanceAs(asked)
            asked.answer(true)
        }).isTrue()
    }

    /** The next instance can be created before the old one is destroyed. */
    @Test
    fun anOldScreenLeavingAfterTheNewOneCameDoesNotAnswer() {
        question.attach("old")
        assertThat(answerTo { asked ->
            question.attach("new")
            question.detach("old", finishing = true)
            asked.answer(true)
        }).isTrue()
    }
}
