package tribixbite.cleverkeys

import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import java.io.File

/**
 * F10 wiring (robustness audit 2026-12-10, F10; change audit 2026-12-18 "Test gaps"): a password
 * field without "swipe on password fields" turns swipe typing OFF in the snapshot the touch layer
 * reads, so a gesture there types its key instead of being decoded as a word and dropped. The
 * pure rule ([Config.snapshotSwipeTyping]) is pinned in `SwipeRobustnessTest`; this pins the path
 * from the focused field to the published snapshot:
 *
 *  - `CleverKeysService.onStartInputView` (through `installPredictionViews(info)` today)
 *    classifies the field with [SuggestionBar.isPasswordField] and passes the answer to
 *    [Config.setFocusedFieldPassword] (source scan: the service cannot be started off-device);
 *  - [Config.setFocusedFieldPassword] republishes [Config.snapshot] with swipe typing off, and
 *    back on for the next ordinary field, while the preference itself ([Config.swipe_typing_enabled])
 *    is left alone; the opt-in keeps it on. Run on a real [Config] (objenesis, seeded like
 *    [ConfigUnavailableSecondaryTest]).
 *
 * Mock tier: `scripts/gradle-guard.sh runMockTests -PtestClass=PasswordFieldSwipeWiringTest`.
 */
class PasswordFieldSwipeWiringTest {

    private val objenesis = ObjenesisStd()

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
    }

    @After
    fun teardown() = unmockkAll()

    /** A Config built without its constructor, with what [Config.snapshot] needs to publish. */
    private fun config(swipeOnPasswordFields: Boolean = false): Config =
        objenesis.newInstance(Config::class.java).apply {
            primary_language = "en"
            themeName = "dark"
            swipe_trail_effect = "glow"
            swipe_engine_mode = "ctc"
            swipe_typing_enabled = true
            swipe_on_password_fields = swipeOnPasswordFields
            edit { } // publish the starting snapshot: an ordinary field, swipe typing on
        }

    private fun field(inputType: Int): EditorInfo =
        objenesis.newInstance(EditorInfo::class.java).apply { this.inputType = inputType }

    /** What `onStartInputView` does with the field (the two calls the source scan pins). */
    private fun focus(config: Config, info: EditorInfo) = config.setFocusedFieldPassword(SuggestionBar.isPasswordField(info))

    private val password = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    private val webPassword = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
    private val pin = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
    private val plain = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL

    @Test
    fun aPasswordFieldTurnsSwipeTypingOffInThePublishedSnapshot() {
        val config = config()
        assertThat(config.snapshot.swipe_typing_enabled).isTrue()

        for (type in listOf(password, webPassword, pin)) {
            focus(config, field(type))
            assertWithMessage("inputType 0x${type.toString(16)}: the touch layer must see swipe typing off")
                .that(config.snapshot.swipe_typing_enabled).isFalse()
            assertWithMessage("the preference is not rewritten").that(config.swipe_typing_enabled).isTrue()
        }

        focus(config, field(plain))
        assertWithMessage("the next ordinary field swipes again").that(config.snapshot.swipe_typing_enabled).isTrue()
    }

    @Test
    fun theSnapshotIsRepublishedOnlyWhenTheAnswerChanges() {
        val config = config()
        val start = config.snapshot
        focus(config, field(plain))
        assertWithMessage("same answer: no new snapshot").that(config.snapshot).isSameInstanceAs(start)
        focus(config, field(password))
        val masked = config.snapshot
        assertThat(masked).isNotSameInstanceAs(start)
        focus(config, field(webPassword))
        assertWithMessage("still a password field: no new snapshot").that(config.snapshot).isSameInstanceAs(masked)
    }

    @Test
    fun theOptInKeepsSwipeTypingOnInAPasswordField() {
        val config = config(swipeOnPasswordFields = true)
        focus(config, field(password))
        assertThat(config.snapshot.swipe_typing_enabled).isTrue()
    }

    @Test
    fun swipeTypingOffStaysOffInAnOrdinaryField() {
        val config = config()
        config.edit { swipe_typing_enabled = false }
        focus(config, field(plain))
        assertThat(config.snapshot.swipe_typing_enabled).isFalse()
    }

    @Test
    fun onStartInputViewPassesThePasswordClassificationToConfig() {
        val src = File("src/main/kotlin/tribixbite/cleverkeys/CleverKeysService.kt").readText()
        val call = src.indexOf("_config?.setFocusedFieldPassword(")
        assertWithMessage("F10: the service must call Config.setFocusedFieldPassword").that(call).isAtLeast(0)
        // The member that makes the call: onStartInputView itself, or a helper it calls with the field.
        val members = Regex("""\n    (?:override |private |internal )?fun (\w+)\(""").findAll(src).toList()
        val owner = members.last { it.range.first < call }
        val ownerName = owner.groupValues[1]
        val ownerEnd = members.firstOrNull { it.range.first > call }?.range?.first ?: src.length
        val ownerBody = src.substring(owner.range.first, ownerEnd)
        if (ownerName != "onStartInputView") {
            val startView = members.single { it.groupValues[1] == "onStartInputView" }
            val startViewEnd = members.first { it.range.first > startView.range.first }.range.first
            assertWithMessage("onStartInputView must reach $ownerName(info), which calls setFocusedFieldPassword")
                .that(src.substring(startView.range.first, startViewEnd)).contains("$ownerName(info)")
        }
        val classified = Regex("""val (\w+) = SuggestionBar\.isPasswordField\(info\)""").find(ownerBody)
        assertWithMessage("$ownerName classifies the field with SuggestionBar.isPasswordField(info)")
            .that(classified).isNotNull()
        val name = classified!!.groupValues[1]
        assertWithMessage("F10: $ownerName must pass `$name` to Config.setFocusedFieldPassword")
            .that(ownerBody).contains("_config?.setFocusedFieldPassword($name)")
    }
}
