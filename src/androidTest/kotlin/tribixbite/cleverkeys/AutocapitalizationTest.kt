package tribixbite.cleverkeys

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.autocorrect.IWordCapital

/**
 * Instrumented tests for [Autocapitalisation.started] (the field's EditorInfo decides whether the
 * first letter is shifted) and the Issue #72 I-word capital ([IWordCapital]).
 *
 * The input connection is a [BaseInputConnection] whose cursor caps mode echoes the requested
 * modes, i.e. an editor at the start of a sentence; the decision under test is the app's.
 */
@RunWith(AndroidJUnit4::class)
class AutocapitalizationTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        // ARC-044: initialize Config so started() reads a real setting.
        assertTrue(
            "Config must initialize for the Config-integration tests",
            TestConfigHelper.ensureConfigInitialized(context)
        )
    }

    /** Every update_shift_state call [started] makes, as (shouldEnable, shouldDisable). */
    private fun startedCalls(
        info: EditorInfo,
        autocapSetting: Boolean = true,
        cursorCapsMode: (Int) -> Int = { it },
    ): List<Pair<Boolean, Boolean>> {
        val calls = mutableListOf<Pair<Boolean, Boolean>>()
        val config = Config.globalConfig()
        val original = config.autocapitalisation
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            config.autocapitalisation = autocapSetting
            try {
                val ic = object : BaseInputConnection(View(context), false) {
                    override fun getCursorCapsMode(reqModes: Int): Int = cursorCapsMode(reqModes)
                }
                Autocapitalisation(Handler(Looper.getMainLooper())) { enable, disable ->
                    calls += enable to disable
                }.started(info, ic)
            } finally {
                config.autocapitalisation = original
            }
        }
        return calls
    }

    // =========================================================================
    // EditorInfo → started() decision
    // =========================================================================

    @Test
    fun testEditorInfoWithCapSentences() {
        val info = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            initialCapsMode = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        assertEquals("a CAP_SENTENCES field at a sentence start shifts the first letter",
            listOf(true to true), startedCalls(info))
    }

    @Test
    fun testEditorInfoWithCapSentencesMidSentence() {
        // A normal text field asks the editor at the cursor: mid-sentence it answers 0, so the
        // first letter is not shifted even though the field declares CAP_SENTENCES.
        val info = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            initialCapsMode = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        assertEquals(listOf(false to true), startedCalls(info, cursorCapsMode = { 0 }))
    }

    @Test
    fun testEditorInfoWithCapWords() {
        // A postal-address field is not re-queried at the cursor (started_should_update_state),
        // so its EditorInfo.initialCapsMode alone decides the first Shift; the cursor answer
        // is forced to 0 to prove it is not consulted.
        val info = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS or
                InputType.TYPE_TEXT_FLAG_CAP_WORDS
            initialCapsMode = InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        assertEquals(listOf(true to true), startedCalls(info, cursorCapsMode = { 0 }))
        info.initialCapsMode = 0
        assertEquals(listOf(false to true), startedCalls(info, cursorCapsMode = { 0 }))
    }

    @Test
    fun testEditorInfoNumberInput() {
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_NUMBER }
        assertEquals("a number field declares no caps mode: autocap stays off",
            emptyList<Pair<Boolean, Boolean>>(), startedCalls(info))
    }

    @Test
    fun testEditorInfoPasswordInput() {
        val info = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        assertEquals("a password field declares no caps mode: autocap stays off",
            emptyList<Pair<Boolean, Boolean>>(), startedCalls(info))
    }

    @Test
    fun testAutocapitalisationSettingOffDisablesCapSentencesField() {
        val info = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            initialCapsMode = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        assertEquals("the user setting off wins over the field's caps mode",
            emptyList<Pair<Boolean, Boolean>>(), startedCalls(info, autocapSetting = false))
    }

    // =========================================================================
    // I-word capitalization (Issue #72) through the production IWordCapital
    // =========================================================================

    private val english = setOf("en")

    @Test
    fun testIWordCapitalization_SingleI() {
        assertEquals("I", IWordCapital.apply("i", enabled = true, languages = english))
    }

    @Test
    fun testIWordCapitalization_SingleI_SettingDisabled() {
        assertEquals("i", IWordCapital.apply("i", enabled = false, languages = english))
    }

    @Test
    fun testIWordCapitalization_EnglishNotActive() {
        // Italian article "i" (i libri) must not be re-cased when English is not a user language.
        assertEquals("i", IWordCapital.apply("i", enabled = true, languages = setOf("it")))
        assertEquals("i", IWordCapital.apply("i", enabled = true, languages = setOf("fr")))
    }

    @Test
    fun testIWordCapitalization_Contractions() {
        for ((typed, expected) in listOf("i'm" to "I'm", "i'll" to "I'll", "i'd" to "I'd", "i've" to "I've")) {
            assertEquals(typed, expected, IWordCapital.apply(typed, enabled = true, languages = english))
        }
    }

    @Test
    fun testIWordCapitalization_NonIWordsUnchanged() {
        for (word in listOf("hello", "it", "ice")) {
            assertEquals(word, word, IWordCapital.apply(word, enabled = true, languages = english))
        }
    }

    @Test
    fun testIWordCapitalization_AlreadyCapitalized() {
        assertEquals("I", IWordCapital.apply("I", enabled = true, languages = english))
        assertEquals("I'M", IWordCapital.apply("I'M", enabled = true, languages = english))
    }
}
