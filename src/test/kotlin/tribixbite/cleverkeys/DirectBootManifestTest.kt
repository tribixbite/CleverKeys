package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Before the first unlock after a boot, credential-encrypted storage throws. Only the keyboard
 * itself is written for that state (it defers those stores until the unlock); every activity opens
 * them, and an exported one could be started by another component and crash. `false` makes Android
 * refuse the start instead. The keyboard's own starts survive that refusal
 * ([KeyboardActivityStartTest]).
 */
class DirectBootManifestTest {

    private val android = "http://schemas.android.com/apk/res/android"

    private fun directBootAware(tag: String): Map<String, String> {
        val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("AndroidManifest.xml"))
        val nodes = document.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .associate { it.getAttributeNS(android, "name") to it.getAttributeNS(android, "directBootAware") }
    }

    @Test
    fun noActivityRunsBeforeTheFirstUnlock() {
        val activities = directBootAware("activity")
        assertThat(activities.keys).containsAtLeast(
            "tribixbite.cleverkeys.SettingsActivity",
            "tribixbite.cleverkeys.LauncherActivity",
            "tribixbite.cleverkeys.BackupRestoreActivity",
        )
        assertWithMessage("activities opening credential-encrypted storage on the lock screen")
            .that(activities.filterValues { it == "true" }.keys).isEmpty()
        assertWithMessage("application default").that(directBootAware("application").values.single()).isNotEqualTo("true")
    }

    @Test
    fun theKeyboardStillRunsBeforeTheFirstUnlock() {
        assertThat(directBootAware("service")["tribixbite.cleverkeys.CleverKeysService"]).isEqualTo("true")
    }

    /** `Intent` cannot be built on the JVM, so the call sites are read instead of run. */
    @Test
    fun theKeyboardsOwnStartsSurviveARefusedActivity() {
        val calls = mapOf(
            "KeyboardReceiver.kt" to 1, "VoiceInputBridge.kt" to 2, "stt/MicPermissionActivity.kt" to 1,
        )
        for ((file, expected) in calls) {
            val source = KotlinSourceScan.stripComments(File(KotlinSourceScan.sourceRoot, file).readText())
            assertWithMessage("$file: unguarded start").that(source).doesNotContain("context.startActivity(")
            assertWithMessage("$file: guarded starts")
                .that(source.split("context.startActivityFromKeyboard(").size - 1).isEqualTo(expected)
        }
    }
}
