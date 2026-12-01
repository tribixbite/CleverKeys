package tribixbite.cleverkeys

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for [LearningGate] (Task A master privacy gate): every gate
 * combination and the learn-funnel dispatch semantics.
 */
class LearningGateTest {

    // ---------------------------------------------------------------- gates

    @Test
    fun `context learning requires master AND feature gate`() {
        assertTrue(LearningGate.canLearnContext(onDeviceLearningEnabled = true, contextAwareEnabled = true))
        assertFalse(LearningGate.canLearnContext(onDeviceLearningEnabled = false, contextAwareEnabled = true))
        assertFalse(LearningGate.canLearnContext(onDeviceLearningEnabled = true, contextAwareEnabled = false))
        assertFalse(LearningGate.canLearnContext(onDeviceLearningEnabled = false, contextAwareEnabled = false))
    }

    @Test
    fun `personalization learning requires master AND feature gate`() {
        assertTrue(LearningGate.canLearnPersonalization(true, true))
        assertFalse(LearningGate.canLearnPersonalization(false, true))
        assertFalse(LearningGate.canLearnPersonalization(true, false))
        assertFalse(LearningGate.canLearnPersonalization(false, false))
    }

    @Test
    fun `adaptation learning follows the master gate alone`() {
        assertTrue(LearningGate.canLearnAdaptation(true))
        assertFalse(LearningGate.canLearnAdaptation(false))
    }

    /**
     * Learning-toggle audit G3 (maintainer decisions 2026-11-29): reads of learned data have
     * their own switch and a private-field switch on top of it; the master is not involved; a
     * password field never reads.
     */
    @Test
    fun `learned reads need the feature switch, the private-field switch in a private field, never a password field`() {
        for (use in listOf(true, false)) for (inPrivate in listOf(true, false))
            for (field in listOf(true, false)) for (password in listOf(true, false)) {
                assertEquals(
                    "use=$use inPrivate=$inPrivate fieldAllows=$field password=$password",
                    !password && use && (field || inPrivate),
                    LearningGate.canReadLearned(use, inPrivate, field, password)
                )
            }
    }

    @Test
    fun `incognito field flag decodes IME_FLAG_NO_PERSONALIZED_LEARNING`() {
        // M5: mirrors EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING (0x1000000).
        assertEquals(0x1000000, LearningGate.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertTrue(LearningGate.fieldAllowsPersonalizedLearning(0))
        assertFalse(LearningGate.fieldAllowsPersonalizedLearning(LearningGate.IME_FLAG_NO_PERSONALIZED_LEARNING))
        // Flag combined with unrelated imeOptions bits still detected.
        assertFalse(
            LearningGate.fieldAllowsPersonalizedLearning(
                LearningGate.IME_FLAG_NO_PERSONALIZED_LEARNING or 0x00000006
            )
        )
    }

    @Test
    fun `swipe ML collection requires master AND collection toggle`() {
        assertTrue(LearningGate.canCollectSwipeMl(true, true))
        assertFalse(LearningGate.canCollectSwipeMl(false, true))
        assertFalse(LearningGate.canCollectSwipeMl(true, false))
        assertFalse(LearningGate.canCollectSwipeMl(false, false))
    }

    @Test
    fun `learned next-word tier needs its switch, and in a private field its private-field switch too`() {
        // Maintainer decision 2026-09-26: the next-word STATIC tier is outside this gate. G3
        // (2026-11-29): the LEARNED tier is next_word_use_learned, plus
        // next_word_use_learned_incognito in a private field; the master is not involved.
        for (use in listOf(true, false)) for (inPrivate in listOf(true, false)) for (field in listOf(true, false)) {
            assertEquals(
                "use=$use inPrivate=$inPrivate field=$field",
                use && (field || inPrivate),
                LearningGate.canUseLearnedNextWord(use, inPrivate, field)
            )
        }
    }

    // --------------------------------------------------------------- funnel

    private class Recorder {
        val sequences = mutableListOf<List<String>>()
        val words = mutableListOf<String>()
        fun learn(
            recent: List<String>,
            word: String,
            master: Boolean,
            contextAware: Boolean = true,
            personalized: Boolean = true,
            fieldAllows: Boolean = true
        ) = LearningGate.learnCommittedWord(
            recentWords = recent,
            committedWord = word,
            onDeviceLearningEnabled = master,
            contextAwareEnabled = contextAware,
            personalizedLearningEnabled = personalized,
            recordSequence = { sequences.add(it) },
            recordWordUsage = { words.add(it) },
            fieldAllowsPersonalizedLearning = fieldAllows
        )
    }

    @Test
    fun `funnel records both paths when all gates pass`() {
        val r = Recorder()
        r.learn(listOf("i", "want", "to"), "to", master = true)
        assertEquals(listOf(listOf("i", "want", "to")), r.sequences)
        assertEquals(listOf("to"), r.words)
    }

    @Test
    fun `funnel caps the context window at CONTEXT_WINDOW words`() {
        val r = Recorder()
        r.learn(listOf("a", "b", "c", "d", "e", "f"), "f", master = true)
        assertEquals(listOf("c", "d", "e", "f"), r.sequences.single())
    }

    @Test
    fun `funnel skips the context path below two words`() {
        val r = Recorder()
        r.learn(listOf("hello"), "hello", master = true)
        assertTrue(r.sequences.isEmpty())
        assertEquals(listOf("hello"), r.words)
    }

    @Test
    fun `master off short-circuits BOTH sinks - no lambda runs at all`() {
        val r = Recorder()
        repeat(50) { i -> r.learn(listOf("w$i", "x$i"), "x$i", master = false) }
        assertTrue(r.sequences.isEmpty())
        assertTrue(r.words.isEmpty())
    }

    @Test
    fun `incognito field short-circuits BOTH sinks despite every pref being on`() {
        // M5: IME_FLAG_NO_PERSONALIZED_LEARNING outranks all user preferences.
        val r = Recorder()
        repeat(20) { i -> r.learn(listOf("a$i", "b$i"), "b$i", master = true, fieldAllows = false) }
        assertTrue(r.sequences.isEmpty())
        assertTrue(r.words.isEmpty())
    }

    @Test
    fun `per-feature gates operate independently under master on`() {
        val contextOnly = Recorder()
        contextOnly.learn(listOf("a", "b"), "b", master = true, personalized = false)
        assertEquals(1, contextOnly.sequences.size)
        assertTrue(contextOnly.words.isEmpty())

        val personalOnly = Recorder()
        personalOnly.learn(listOf("a", "b"), "b", master = true, contextAware = false)
        assertTrue(personalOnly.sequences.isEmpty())
        assertEquals(listOf("b"), personalOnly.words)
    }

    /**
     * Maintainer decision (final pre-tag audit, 2026-11-28): nothing typed in a terminal or a blind
     * REMOTE field (RustDesk, any TYPE_NULL editor) is learned — a remote login password, a shell
     * command. Only an ordinary text editor may learn; the per-field gate combines both bits.
     */
    @Test
    fun `only an ordinary text editor kind may learn`() {
        assertTrue(LearningGate.editorKindAllowsLearning(TerminalUtils.EditorKind.TEXT))
        assertFalse(LearningGate.editorKindAllowsLearning(TerminalUtils.EditorKind.TERMINAL))
        assertFalse(LearningGate.editorKindAllowsLearning(TerminalUtils.EditorKind.REMOTE))
    }

    /** Pixel r33 (2026-11-29): Chrome's address bar (a URI field) taught `xhi`. */
    @Test
    fun `uri and email address fields learn nothing, other text fields do`() {
        val text = android.text.InputType.TYPE_CLASS_TEXT
        for (v in listOf(
            android.text.InputType.TYPE_TEXT_VARIATION_URI,
            android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        )) {
            assertFalse("variation $v", LearningGate.inputTypeAllowsLearning(text or v))
            assertFalse("variation $v + no suggestions",
                LearningGate.inputTypeAllowsLearning(text or v or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        }
        for (v in listOf(
            android.text.InputType.TYPE_TEXT_VARIATION_NORMAL,
            android.text.InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            android.text.InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
            android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT,
            android.text.InputType.TYPE_TEXT_VARIATION_FILTER,
            android.text.InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
        )) assertTrue("variation $v", LearningGate.inputTypeAllowsLearning(text or v))
        assertTrue("no suggestions alone", LearningGate.inputTypeAllowsLearning(text or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        // URI's bit pattern in another class (a number field's variation) is not a URI field.
        assertTrue(LearningGate.inputTypeAllowsLearning(android.text.InputType.TYPE_CLASS_NUMBER or 0x10))
        // The mirrors match the platform.
        assertEquals(android.text.InputType.TYPE_MASK_CLASS, LearningGate.TYPE_MASK_CLASS)
        assertEquals(android.text.InputType.TYPE_MASK_VARIATION, LearningGate.TYPE_MASK_VARIATION)
        assertEquals(android.text.InputType.TYPE_TEXT_VARIATION_URI, LearningGate.TYPE_TEXT_VARIATION_URI)
        assertEquals(android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, LearningGate.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        assertEquals(android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, LearningGate.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)
        assertFalse(LearningGate.fieldAllowsLearning(true, TerminalUtils.EditorKind.TEXT, inputTypeAllowsLearning = false))
    }

    @Test
    fun `the field learning gate needs both the incognito bit and an ordinary editor`() {
        val text = TerminalUtils.EditorKind.TEXT
        val terminal = TerminalUtils.EditorKind.TERMINAL
        assertTrue(LearningGate.fieldAllowsLearning(fieldAllowsPersonalizedLearning = true, editorKind = text))
        assertFalse(LearningGate.fieldAllowsLearning(fieldAllowsPersonalizedLearning = false, editorKind = text))
        assertFalse(LearningGate.fieldAllowsLearning(fieldAllowsPersonalizedLearning = true, editorKind = terminal))
        assertFalse(LearningGate.fieldAllowsLearning(fieldAllowsPersonalizedLearning = false, editorKind = terminal))
    }
}
