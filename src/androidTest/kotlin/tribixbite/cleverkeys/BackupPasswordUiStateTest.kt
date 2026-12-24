package tribixbite.cleverkeys

import android.net.Uri
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore

/**
 * The backup-password UI keeps up with the password, found on the Note10+ and a Saga (2026-11-24):
 *
 *  - right after a password was set, "Export unencrypted…" was missing until Settings was reopened:
 *    the section asked the store directly, which no recomposition followed;
 *  - after a wrong password, the import prompt kept "Wrong backup password…" under the field while
 *    the next password was typed.
 *
 * Starts each test with no backup password and puts the device's own one back afterwards.
 */
@RunWith(AndroidJUnit4::class)
class BackupPasswordUiStateTest {

    @get:Rule
    val compose = createAndroidComposeRule<SettingsActivity>()

    private var savedPassphrase: CharArray? = null

    private fun text(id: Int): String = compose.activity.getString(id)

    private fun inDialog(label: String) = hasText(label) and hasAnyAncestor(isDialog())

    @Before
    fun startWithoutAPassword() {
        val store = BackupPassphraseStore(InstrumentationRegistry.getInstrumentation().targetContext)
        savedPassphrase = store.getPassphrase()
        store.clear()
        // The section reads the store when it is first composed; start from a fresh one.
        compose.activityRule.scenario.recreate()
    }

    @After
    fun restoreThePassword() {
        val store = BackupPassphraseStore(InstrumentationRegistry.getInstrumentation().targetContext)
        store.clear()
        savedPassphrase?.let {
            store.setPassphrase(it)
            it.fill(' ')
        }
    }

    private fun openBackupSection() {
        compose.onNodeWithText(text(R.string.settings_section_backup_restore), substring = true)
            .performScrollTo()
            .performClick()
    }

    private fun setPassword(pass: String) {
        compose.onNodeWithText(text(R.string.backup_password_set)).performScrollTo().performClick()
        compose.onNode(hasText(text(R.string.backup_password_new_label)) and hasSetTextAction())
            .performTextInput(pass)
        compose.onNode(hasText(text(R.string.backup_password_confirm_label)) and hasSetTextAction())
            .performTextInput(pass)
        compose.onNode(inDialog(text(R.string.common_save)) and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    /**
     * Scrolls the Settings node matching [matcher] into view and asserts it is displayed, once the
     * layout has settled after a dialog with a text field closed.
     *
     * Why (Tab S11, landscape, 2026-12-14): the password dialog's soft keyboard was still hiding
     * when the test scrolled, so the window's insets and the list's viewport changed under
     * `performScrollTo()`, and `assertIsDisplayed()` then found the row outside the visible area
     * ("The component is not displayed!", 1 run in 4). The test now waits for the IME to be gone
     * and retries scroll + assert until both hold, so only a row that never becomes visible fails.
     */
    private fun scrollIntoViewAndAssertDisplayed(matcher: SemanticsMatcher) {
        compose.waitUntil(IME_SETTLE_TIMEOUT_MS) {
            var imeVisible = false
            compose.runOnUiThread {
                val insets = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                imeVisible = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            !imeVisible
        }
        compose.waitUntil(IME_SETTLE_TIMEOUT_MS) {
            runCatching {
                compose.onNode(matcher).performScrollTo().assertIsDisplayed()
            }.isSuccess
        }
        // Once more outside waitUntil, so a failure reports Compose's own message.
        compose.onNode(matcher).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theUnencryptedExportOfferAppearsOnceAPasswordIsSet() {
        openBackupSection()
        compose.onNodeWithText(text(R.string.backup_section_plaintext_offer)).assertDoesNotExist()

        setPassword("ui-state-test-passphrase")

        scrollIntoViewAndAssertDisplayed(hasText(text(R.string.backup_section_plaintext_offer)))
    }

    @Test
    fun theArmedLabelEndsWhenAnExportUsesIt() {
        openBackupSection()
        setPassword("ui-state-test-passphrase")
        scrollIntoViewAndAssertDisplayed(hasText(text(R.string.backup_section_plaintext_offer)))
        compose.onNodeWithText(text(R.string.backup_section_plaintext_offer)).performClick()
        compose.onNode(inDialog(text(R.string.backup_section_plaintext_dialog_confirm))).performClick()
        scrollIntoViewAndAssertDisplayed(hasText(text(R.string.backup_section_plaintext_armed)))

        // What the next export does when it starts (SettingsBackupHandlers.exportPolicy).
        compose.runOnUiThread { compose.activity.consumePlaintextOptOut() }

        scrollIntoViewAndAssertDisplayed(hasText(text(R.string.backup_section_plaintext_offer)))
        compose.onNodeWithText(text(R.string.backup_section_plaintext_armed)).assertDoesNotExist()
    }

    @Test
    fun typingANewPasswordClearsTheWrongPasswordError() {
        val wrong = text(IoFailureReason.WRONG_PASSWORD_OR_CORRUPT.messageRes)
        compose.runOnUiThread {
            val vm = compose.activity.backupRestoreViewModel
            vm.pendingPassphraseImport = PendingPassphraseImport(
                EncryptedImportKind.CLIPBOARD_ZIP,
                Uri.parse("content://tribixbite.cleverkeys.test/backup.zip.ckenc"),
            )
            vm.passphrasePromptError = wrong
        }
        compose.onNodeWithText(wrong).assertIsDisplayed()

        compose.onNode(hasText(text(R.string.backup_passphrase_prompt_label)) and hasSetTextAction())
            .performTextInput("w")

        compose.onNodeWithText(wrong).assertDoesNotExist()
        // The prompt stays open for the new attempt; Cancel leaves no import pending.
        compose.onNode(inDialog(text(R.string.common_cancel)) and hasClickAction()).performClick()
        compose.runOnIdle {
            check(compose.activity.backupRestoreViewModel.pendingPassphraseImport == null)
        }
    }

    /**
     * The Keystore key is gone, so the saved password can never be compared: Set and Remove must
     * work without it (both answered "incorrect password" for ever).
     */
    @Test
    fun aPasswordThatCannotBeReadIsReplacedAndRemovedWithoutTypingIt() {
        val store = BackupPassphraseStore(InstrumentationRegistry.getInstrumentation().targetContext)
        fun loseTheKey() {
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                .deleteEntry(BackupPassphraseStore.KEY_ALIAS)
            compose.activityRule.scenario.recreate()
        }
        val unreadable = hasText(text(IoFailureReason.BACKUP_PASSWORD_UNREADABLE.messageRes))
        openBackupSection()
        setPassword("ui-state-test-passphrase")

        loseTheKey()
        compose.waitUntil(IME_SETTLE_TIMEOUT_MS) { compose.onAllNodes(unreadable).fetchSemanticsNodes().isNotEmpty() }
        setPassword("a-second-test-passphrase")
        compose.onNode(unreadable).assertDoesNotExist()
        check(String(store.getPassphrase()!!) == "a-second-test-passphrase")

        loseTheKey()
        compose.waitUntil(IME_SETTLE_TIMEOUT_MS) { compose.onAllNodes(unreadable).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(text(R.string.backup_password_remove)) and hasClickAction()).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.backup_password_current_label)).assertDoesNotExist()
        compose.onNode(inDialog(text(R.string.backup_password_remove)) and hasClickAction()).performClick()
        compose.waitForIdle()
        check(!store.hasPassphrase())
    }

    private companion object {
        /** Long enough for a slow IME hide animation on a loaded phone; a real miss still fails. */
        const val IME_SETTLE_TIMEOUT_MS = 5_000L
    }
}
