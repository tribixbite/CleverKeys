package tribixbite.cleverkeys

import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd

/**
 * An ellipsis is not part of a word (#201). Typing `…` ended the word on the tap path, but
 * cursor sync (after a backspace, an autocorrect undo or moving the cursor) read `space…` and
 * `…space` back as one word, so the next space offered `space…` for the dictionary. The
 * tracker's word-character rule listed `.` but not U+2026.
 */
class EllipsisWordBoundaryTest {
    private val objenesis = ObjenesisStd()
    private lateinit var tracker: PredictionContextTracker
    private lateinit var ic: InputConnection
    private val editor = StringBuilder()
    private var afterCursor = ""

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        mockkObject(Config.Companion)
        val config = mockk<Config>(relaxed = true)
        config.custom_terminal_packages = emptySet()
        every { Config.globalConfig() } returns config
        every { Config.globalConfigOrNull() } returns config
        tracker = PredictionContextTracker()
        ic = mockk(relaxed = true)
        every { ic.getTextBeforeCursor(any(), any()) } answers {
            editor.substring(maxOf(0, editor.length - firstArg<Int>()))
        }
        every { ic.getTextAfterCursor(any(), any()) } answers { afterCursor.take(firstArg()) }
    }

    @After
    fun teardown() = unmockkAll()

    private fun field(): EditorInfo =
        objenesis.newInstance(EditorInfo::class.java).apply {
            packageName = "com.example.notes"
            inputType = InputType.TYPE_CLASS_TEXT
        }

    private fun wordAt(before: String, after: String = ""): Pair<String, String> {
        editor.setLength(0)
        editor.append(before)
        afterCursor = after
        tracker.synchronizeWithCursor(ic, "en", field())
        return tracker.getCurrentWord() to tracker.getRawSuffix()
    }

    @Test
    fun anEllipsisAfterAWordIsNotPartOfIt() {
        assertWithMessage("word then ellipsis").that(wordAt("space…").first).isEmpty()
        assertWithMessage("letters after an ellipsis").that(wordAt("…spa").first).isEqualTo("spa")
        assertWithMessage("between two words").that(wordAt("wait…the").first).isEqualTo("the")
    }

    @Test
    fun theWordAfterTheCursorStopsAtAnEllipsis() {
        assertWithMessage("suffix up to the ellipsis").that(wordAt("spa", "ce…").second).isEqualTo("ce")
    }

    @Test
    fun catalanMiddleDotStaysInsideTheWord() {
        // Same Unicode category (Po) as the ellipsis; a word character in Catalan (col·legi).
        assertWithMessage("l·l").that(wordAt("col·le").first).isEqualTo("col·le")
    }
}
