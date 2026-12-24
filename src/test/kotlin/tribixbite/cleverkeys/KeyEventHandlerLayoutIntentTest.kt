package tribixbite.cleverkeys

import android.content.Context
import android.os.Handler
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.customization.ActionType
import tribixbite.cleverkeys.customization.IntentDefinition
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.customization.SwipeDirection
import tribixbite.cleverkeys.customization.XmlAttributeMapper

/**
 * A layout key written as `label:intent:'json'` (Export XML of an INTENT short swipe, 2026-10-30)
 * is a [KeyValue.Kind.Intent] key: KeyEventHandler starts the intent, the same way the custom short
 * swipe it was exported from did, and types nothing. Until 2026-12-24 it was a text key carrying
 * [IntentDefinition.INTENT_PREFIX], so any key or paste of such text ran as an intent too.
 */
class KeyEventHandlerLayoutIntentTest {

    private lateinit var recv: KeyEventHandler.IReceiver
    private lateinit var conn: InputConnection
    private lateinit var handler: KeyEventHandler
    private val ran = mutableListOf<String>()

    private val json = """{"name":"Share","targetType":"ACTIVITY","action":"android.intent.action.SEND","extras":{"k":"it's"}}"""

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        mockkObject(Config.Companion)
        every { Config.globalConfig() } returns mockk(relaxed = true)
        conn = mockk(relaxed = true)
        every { conn.commitText(any(), any()) } returns true
        recv = mockk(relaxed = true)
        every { recv.getHandler() } returns mockk<Handler>(relaxed = true)
        every { recv.getCurrentInputConnection() } returns conn
        // An ordinary text field; an unset inputType is a blind-field signal.
        every { recv.getCurrentEditorInfo() } returns mockk<EditorInfo>(relaxed = true).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        every { recv.getContext() } returns mockk<Context>(relaxed = true)
        handler = KeyEventHandler(recv)
        handler.layoutIntentRunner = { _, payload -> ran += payload; true }
    }

    @After
    fun teardown() = unmockkAll()

    @Test
    fun anIntentKeyStartsTheIntentAndTypesNothing() {
        handler.key_up(KeyValue.makeIntentKey("↗", json), Pointers.Modifiers.EMPTY, false)
        assertThat(ran).containsExactly(json)
        verify(exactly = 0) { conn.commitText(any(), any()) }
    }

    @Test
    fun anExportedIntentSubkeyStartsTheSameIntent() {
        // The exported value, parsed exactly as a layout file's subkey attribute is.
        val exported = XmlAttributeMapper.layoutValue(
            ShortSwipeMapping("a", SwipeDirection.NE, "INT", ActionType.INTENT, json)
        )!!
        handler.key_up(KeyValueParser.parse(exported), Pointers.Modifiers.EMPTY, false)
        assertThat(ran).containsExactly(json)
        verify(exactly = 0) { conn.commitText(any(), any()) }
    }

    @Test
    fun textThatLooksLikeTheOldIntentMarkerIsTypedNeverRun() {
        // `label:'…'` is a key that types text, whatever the text says.
        val text = IntentDefinition.INTENT_PREFIX + json
        val key = KeyValueParser.parse("x:'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'")
        handler.key_up(key, Pointers.Modifiers.EMPTY, false)
        assertThat(ran).isEmpty()
        verify(exactly = 1) { conn.commitText(text, 1) }
    }
}
