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
 *  - each ruleset has at least one `<include>`, and every include is a shared-preference file
 *    (`sharedpref` or, for device-protected stores, `device_sharedpref`) from the approved list
 *    below (adding one is a deliberate change to this test);
 *  - no include names a database, the clipboard media folder, the main settings file, a whole
 *    domain (`.` or empty path) or another domain (`database`, `file`, `root`, `device_file`, ...);
 *  - every approved file is a store the app really opens, in the storage the domain names
 *    (2026-12-09 finding: the rules named `custom_theme_prefs.xml` / `material_theme_prefs.xml`,
 *    which no code writes, so Auto Backup carried only the emoji order);
 *  - the two theme stores are in every ruleset (the rule files' own stated intent: custom theme
 *    definitions and Material You settings are the appearance data worth restoring).
 *
 * Pure tier (JDK XML parser; the files are read from the source tree).
 */
class AutoBackupAllowlistTest {

    /** Where a shared-preferences file lives, i.e. the Auto Backup domain that reaches it. */
    private enum class PrefsStorage(val domain: String) {
        /** Credential-encrypted storage: `context.getSharedPreferences(...)`. */
        CREDENTIAL("sharedpref"),
        /** Device-protected storage: `createDeviceProtectedStorageContext().getSharedPreferences(...)`. */
        DEVICE_PROTECTED("device_sharedpref"),
    }

    /**
     * The only files Auto Backup may carry: appearance and emoji order, no typed text. Key: the
     * file name as the rules write it; value: the storage the app opens it in (minSdk is 24, so
     * the device-protected branch of the theme managers is the only one that runs).
     */
    private val approvedSharedPrefs = mapOf(
        "custom_keyboard_themes.xml" to PrefsStorage.DEVICE_PROTECTED, // CustomThemeManager: DIY themes
        "keyboard_theme.xml" to PrefsStorage.DEVICE_PROTECTED, // MaterialThemeManager: Material You settings
        "emoji_last_use.xml" to PrefsStorage.CREDENTIAL, // EmojiGridView: recent-emoji order
    )

    /** The theme stores that must be in every ruleset (see the class comment). */
    private val requiredThemeStores = setOf("custom_keyboard_themes.xml", "keyboard_theme.xml")

    private val mainSources = File("src/main/kotlin")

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
            assertWithMessage("$where: include domain for '$path'")
                .that(domain).isIn(PrefsStorage.values().map { it.domain })
            assertWithMessage("$where: include path must name one file").that(path.trim('/', '.')).isNotEmpty()
            for (fragment in forbiddenFragments) {
                assertWithMessage("$where: include '$path' names user data ('$fragment')")
                    .that(path.lowercase()).doesNotContain(fragment)
            }
            assertWithMessage("$where: include '$path' is not an approved file")
                .that(approvedSharedPrefs.keys).contains(path)
            assertWithMessage("$where: '$path' lives in ${approvedSharedPrefs[path]} storage, not domain '$domain'")
                .that(domain).isEqualTo(approvedSharedPrefs.getValue(path).domain)
        }
        assertWithMessage("$where must back up the theme stores")
            .that(includes.map { it.getAttribute("path") }).containsAtLeastElementsIn(requiredThemeStores)
    }

    /**
     * Every approved file must be a store some production file opens by that name, and a
     * device-protected one must be opened through `createDeviceProtectedStorageContext()` in that
     * file (a credential one through a plain `getSharedPreferences`). Otherwise the rule names a
     * file that never exists, and the data it was meant to carry is silently not backed up.
     */
    @Test
    fun everyApprovedFileIsAStoreTheAppOpens() {
        val sources = mainSources.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .map { it to it.readText() }.toList()
        assertWithMessage("production sources found").that(sources).isNotEmpty()
        for ((file, storage) in approvedSharedPrefs) {
            val storeName = file.removeSuffix(".xml")
            // The name appears as a string literal in the file that opens the store: either
            // inline in getSharedPreferences("name", ...) or as a `PREFS_NAME = "name"` constant.
            val openers = sources.filter { (_, text) ->
                text.contains("\"$storeName\"") && text.contains("getSharedPreferences(")
            }
            assertWithMessage("no production file opens a store named '$storeName'").that(openers).isNotEmpty()
            val openedDeviceProtected = openers.any { (_, text) -> text.contains("createDeviceProtectedStorageContext()") }
            assertWithMessage("'$storeName' (${openers.map { it.first.name }}) storage")
                .that(if (openedDeviceProtected) PrefsStorage.DEVICE_PROTECTED else PrefsStorage.CREDENTIAL)
                .isEqualTo(storage)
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
