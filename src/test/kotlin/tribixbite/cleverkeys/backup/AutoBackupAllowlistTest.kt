package tribixbite.cleverkeys.backup

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Android Auto Backup and device transfer must never carry clipboard data, the main settings or
 * a database (test-coverage audit 2026-12-09, row 16).
 *
 * Both rule files work as ALLOWLISTS only while every ruleset holds at least one `<include>`: a
 * rule file (or a `<cloud-backup>` / `<device-transfer>` section) without one backs up the
 * app's WHOLE data directory: clipboard_history.db, clipboard_media/, the settings. So this
 * checks, by parsing the shipped XML:
 *  - the manifest points `fullBackupContent` and `dataExtractionRules` at these two files
 *    whenever `allowBackup` is true;
 *  - each ruleset has at least one `<include>`, and every include is a `sharedpref` file from
 *    the approved list below (adding one is a deliberate change to this test);
 *  - no include names a database, the clipboard media folder, the main settings file, a whole
 *    domain (`.` or empty path) or another domain (`database`, `file`, `root`, `device_*`, ...).
 *
 * Pure tier (JDK XML parser; the files are read from the source tree).
 */
class AutoBackupAllowlistTest {

    /**
     * The only files Auto Backup may carry: appearance and emoji order, no typed text.
     * NOTE (2026-12-09): the two theme names match no file the app writes today (the stores are
     * `custom_keyboard_themes` and `keyboard_theme`, in device-protected storage), so in practice
     * only `emoji_last_use.xml` is backed up. Reported, not changed here.
     */
    private val approvedSharedPrefs = setOf(
        "custom_theme_prefs.xml",
        "material_theme_prefs.xml",
        "emoji_last_use.xml",
    )

    /** Path fragments that hold clipboard data, the main settings or a database. */
    private val forbiddenFragments = listOf(
        "clipboard", "_preferences", ".db", "database", "gifs", "ck_backup_passphrase",
    )

    private val androidNs = "http://schemas.android.com/apk/res/android"

    private fun parse(path: String): Element {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(File(path)).documentElement
    }

    private fun Element.children(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    /** Fails unless [ruleset] is a non-empty allowlist of approved shared-preference files. */
    private fun assertAllowlist(where: String, ruleset: Element) {
        val includes = ruleset.children("include")
        assertWithMessage("$where has no <include>: Android would back up all app data")
            .that(includes).isNotEmpty()
        for (include in includes) {
            val domain = include.getAttribute("domain")
            val path = include.getAttribute("path")
            assertWithMessage("$where: include domain for '$path'").that(domain).isEqualTo("sharedpref")
            assertWithMessage("$where: include path must name one file").that(path.trim('/', '.')).isNotEmpty()
            for (fragment in forbiddenFragments) {
                assertWithMessage("$where: include '$path' names user data ('$fragment')")
                    .that(path.lowercase()).doesNotContain(fragment)
            }
            assertWithMessage("$where: include '$path' is not an approved file").that(approvedSharedPrefs).contains(path)
        }
    }

    @Test
    fun fullBackupContentIsAnAllowlistOfAppearanceFiles() {
        val root = parse("res/xml/backup_rules.xml")
        assertThat(root.tagName).isEqualTo("full-backup-content")
        assertAllowlist("backup_rules.xml", root)
    }

    @Test
    fun cloudBackupAndDeviceTransferAreAllowlistsOfAppearanceFiles() {
        val root = parse("res/xml/data_extraction_rules.xml")
        assertThat(root.tagName).isEqualTo("data-extraction-rules")
        // A missing section means that kind of transfer copies everything.
        for (section in listOf("cloud-backup", "device-transfer")) {
            val rulesets = root.children(section)
            assertWithMessage("data_extraction_rules.xml has exactly one <$section>").that(rulesets).hasSize(1)
            assertAllowlist("data_extraction_rules.xml <$section>", rulesets.single())
        }
    }

    @Test
    fun theManifestPointsBackupAtTheseRules() {
        val application = parse("AndroidManifest.xml").children("application").single()
        val allowBackup = application.getAttributeNS(androidNs, "allowBackup")
        if (allowBackup == "false") return  // nothing is backed up at all
        assertWithMessage("android:fullBackupContent (API 23-30 rules)")
            .that(application.getAttributeNS(androidNs, "fullBackupContent")).isEqualTo("@xml/backup_rules")
        assertWithMessage("android:dataExtractionRules (API 31+ rules)")
            .that(application.getAttributeNS(androidNs, "dataExtractionRules")).isEqualTo("@xml/data_extraction_rules")
        assertWithMessage("no custom backup agent bypasses the rules")
            .that(application.getAttributeNS(androidNs, "backupAgent")).isEmpty()
    }
}
