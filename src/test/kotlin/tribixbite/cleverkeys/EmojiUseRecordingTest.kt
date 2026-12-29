package tribixbite.cleverkeys

import android.view.View
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Test
import org.objenesis.ObjenesisStd

/**
 * "Recently used" emoji and the fields it must forget (pre-tag audit 2026-12-27, 3.5): uses were
 * counted in password and incognito fields, and the list is in Android's Auto Backup.
 *
 * Mock tier: the grid is a View, so it is allocated with Objenesis and its fields set.
 */
class EmojiUseRecordingTest {

    @After
    fun tearDown() = unmockkAll()

    private fun Any.setField(name: String, value: Any?) {
        javaClass.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    }

    @Test
    fun anEmojiTypedInAPrivateFieldIsNotCounted() {
        val keys = mockk<Config.IKeyEventHandler>(relaxed = true)
        val config = mockk<Config>(relaxed = true).also { it.setField("handler", keys) }
        mockkObject(Config.Companion)
        every { Config.globalConfig() } returns config
        val emoji = mockk<Emoji>(relaxed = true)
        val uses = mutableMapOf<Emoji, Int>()
        val grid = ObjenesisStd().newInstance(EmojiGridView::class.java).apply {
            setField("emojiArray", listOf(emoji))
            setField("lastUsed", uses)
            mayRecordUse = { false }
        }

        grid.onItemClick(null, mockk<View>(), 0, 0L)

        verify { keys.key_up(any(), any()) }
        assertWithMessage("recently used").that(uses).isEmpty()
    }

    @Test
    fun aPrivateFieldIsAPasswordOrAnIncognitoOne() {
        val incognito = LearningGate.IME_FLAG_NO_PERSONALIZED_LEARNING
        assertThat(LearningGate.fieldMayRecordUse(imeOptions = 0, passwordField = false)).isTrue()
        assertThat(LearningGate.fieldMayRecordUse(imeOptions = 0, passwordField = true)).isFalse()
        assertThat(LearningGate.fieldMayRecordUse(imeOptions = incognito, passwordField = false)).isFalse()
    }
}
