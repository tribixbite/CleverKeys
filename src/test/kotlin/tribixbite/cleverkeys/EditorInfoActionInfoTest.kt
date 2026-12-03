package tribixbite.cleverkeys

import android.content.res.Resources
import android.text.InputType
import android.view.inputmethod.EditorInfo
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * What the Enter key shows and does for the focused field: [EditorInfoHelper.extractActionInfo]
 * is read by `CleverKeysService` on every field change. Coverage baseline 2026-12-02: only the
 * swap rule had a test (`EditorInfoHelperEnterSwapTest`); the label, the action id and the
 * custom-label path were executed by none.
 *
 * The Resources mock answers with the NAME of the string it was asked for, so an assertion reads
 * "a Search field shows the `key_action_search` string".
 */
class EditorInfoActionInfoTest {

    private lateinit var resources: Resources

    private val stringNames: Map<Int, String> =
        R.string::class.java.fields.filter { it.name.startsWith("key_action_") }
            .associate { it.getInt(null) to it.name }

    @Before
    fun setup() {
        resources = mockk()
        every { resources.getString(any()) } answers { stringNames.getValue(firstArg()) }
    }

    @After
    fun teardown() = unmockkAll()

    /** A field as the app describes it. `EditorInfo()` is an android.jar stub: mock, then set fields. */
    private fun field(
        imeOptions: Int,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        actionLabel: CharSequence? = null,
        actionId: Int = 0,
    ): EditorInfo = mockk<EditorInfo>(relaxed = true).also {
        it.imeOptions = imeOptions
        it.inputType = inputType
        it.actionLabel = actionLabel
        it.actionId = actionId
    }

    @Test
    fun `each standard action shows its own label`() {
        val expected = mapOf(
            EditorInfo.IME_ACTION_NEXT to "key_action_next",
            EditorInfo.IME_ACTION_DONE to "key_action_done",
            EditorInfo.IME_ACTION_GO to "key_action_go",
            EditorInfo.IME_ACTION_PREVIOUS to "key_action_prev",
            EditorInfo.IME_ACTION_SEARCH to "key_action_search",
            EditorInfo.IME_ACTION_SEND to "key_action_send",
        )
        for ((action, name) in expected) {
            assertEquals("label of IME action $action", name, EditorInfoHelper.actionLabelFor(action, resources))
            assertEquals(
                "resource of IME action $action", name,
                stringNames[EditorInfoHelper.actionResourceIdFor(action)],
            )
        }
    }

    @Test
    fun `no action and an unknown action have no label and ask for no string`() {
        for (action in listOf(EditorInfo.IME_ACTION_UNSPECIFIED, EditorInfo.IME_ACTION_NONE, 0xFE)) {
            assertNull("IME action $action", EditorInfoHelper.actionLabelFor(action, resources))
            assertNull("IME action $action", EditorInfoHelper.actionResourceIdFor(action))
        }
        verify(exactly = 0) { resources.getString(any()) }
    }

    @Test
    fun `a search field shows Search on Enter and performs the search action`() {
        // Flags share imeOptions with the action; they must not leak into the action id, which
        // is what performEditorAction is later called with.
        val info = field(
            EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN,
        )

        assertEquals(
            EditorInfoHelper.EditorActionInfo("key_action_search", EditorInfo.IME_ACTION_SEARCH, swapEnterActionKey = true),
            EditorInfoHelper.extractActionInfo(info, resources),
        )
    }

    @Test
    fun `an editor that opts out keeps Enter as Enter but its action stays labelled`() {
        val info = field(EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION)

        assertEquals(
            EditorInfoHelper.EditorActionInfo("key_action_send", EditorInfo.IME_ACTION_SEND, swapEnterActionKey = false),
            EditorInfoHelper.extractActionInfo(info, resources),
        )
    }

    @Test
    fun `Enter always newline keeps Enter in a multi-line composer and Go in a URL bar`() {
        val composer = field(
            EditorInfo.IME_ACTION_SEND,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
        )
        val urlBar = field(EditorInfo.IME_ACTION_GO, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)

        assertEquals(
            EditorInfoHelper.EditorActionInfo("key_action_send", EditorInfo.IME_ACTION_SEND, swapEnterActionKey = false),
            EditorInfoHelper.extractActionInfo(composer, resources, enterAlwaysNewline = true),
        )
        assertEquals(
            "the preference is off by default: the composer's Send takes the Enter position",
            EditorInfoHelper.EditorActionInfo("key_action_send", EditorInfo.IME_ACTION_SEND, swapEnterActionKey = true),
            EditorInfoHelper.extractActionInfo(composer, resources),
        )
        assertEquals(
            EditorInfoHelper.EditorActionInfo("key_action_go", EditorInfo.IME_ACTION_GO, swapEnterActionKey = true),
            EditorInfoHelper.extractActionInfo(urlBar, resources, enterAlwaysNewline = true),
        )
    }

    @Test
    fun `a field with no action has no label and action id zero`() {
        val info = field(EditorInfo.IME_ACTION_UNSPECIFIED or EditorInfo.IME_FLAG_NO_EXTRACT_UI)

        val actual = EditorInfoHelper.extractActionInfo(info, resources)

        assertNull(actual.actionLabel)
        assertEquals(EditorInfo.IME_ACTION_UNSPECIFIED, actual.actionId)
    }

    @Test
    fun `the app's own action label and id win over imeOptions, on the action subkey`() {
        // An app-defined action ("Join", id 77) with a standard action also set in imeOptions.
        val info = field(EditorInfo.IME_ACTION_SEARCH, actionLabel = StringBuilder("Join"), actionId = 77)

        assertEquals(
            EditorInfoHelper.EditorActionInfo("Join", 77, swapEnterActionKey = false),
            EditorInfoHelper.extractActionInfo(info, resources),
        )
        verify(exactly = 0) { resources.getString(any()) }
    }
}
