package tribixbite.cleverkeys.backup

import com.google.common.truth.Truth.assertWithMessage
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.backup.HeadlessTargetGuard.Verdict
import java.io.File
import java.nio.file.Files

/**
 * Pre-tag Fable audit (2026-11-28, MEDIUM): the exported headless `BackupRestoreActivity` opened
 * `FileOutputStream(File(path))` for any `file:` URI, so another app could point EXPORT_SETTINGS at
 * `shared_prefs/…` or `databases/…` and replace them with ciphertext. [HeadlessTargetGuard] refuses
 * every target inside the app's private storage, decided on the CANONICAL path so `..` and
 * symlinks cannot walk around it, and every `content:` URI served by the app's own providers.
 *
 * The roots are real temp directories so canonicalisation runs against a real filesystem.
 */
class HeadlessTargetGuardTest {

    private lateinit var tmp: File
    private lateinit var dataDir: File        // stands in for context.dataDir (CE)
    private lateinit var deDataDir: File      // the device-protected data dir
    private lateinit var shared: File         // stands in for /sdcard/Download
    private lateinit var roots: List<File>
    private val ownAuthorities = setOf("tribixbite.cleverkeys.fileprovider")

    @Before
    fun setUp() {
        tmp = Files.createTempDirectory("ck-headless-guard").toFile()
        dataDir = File(tmp, "data/tribixbite.cleverkeys").apply { mkdirs() }
        File(dataDir, "shared_prefs").mkdirs()
        File(dataDir, "databases").mkdirs()
        deDataDir = File(tmp, "user_de/0/tribixbite.cleverkeys").apply { mkdirs() }
        File(deDataDir, "shared_prefs").mkdirs()
        shared = File(tmp, "sdcard/Download").apply { mkdirs() }
        roots = listOf(dataDir, deDataDir, File(dataDir, "files"), File(dataDir, "cache"))
    }

    @After
    fun tearDown() {
        tmp.deleteRecursively()
    }

    private fun file(path: String) = HeadlessTargetGuard.check("file", path, null, roots, ownAuthorities)

    @Test
    fun aSharedFolderTargetIsAllowed() {
        assertThat(file(File(shared, "CleverKeys/settings.ckenc").path)).isEqualTo(Verdict.ALLOWED)
    }

    @Test
    fun theAppsExternalFilesDirIsAllowed() {
        // /sdcard/Android/data/<pkg>/files is the documented Pixel target (test-devices memory).
        val ext = File(tmp, "sdcard/Android/data/tribixbite.cleverkeys/files").apply { mkdirs() }
        assertThat(file(File(ext, "backup.ckenc").path)).isEqualTo(Verdict.ALLOWED)
    }

    @Test
    fun sharedPrefsAndDatabasesAreRefused() {
        val prefs = File(dataDir, "shared_prefs/tribixbite.cleverkeys_preferences.xml")
        val db = File(dataDir, "databases/clipboard_history.db")
        val dePrefs = File(deDataDir, "shared_prefs/tribixbite.cleverkeys_preferences.xml")
        assertThat(file(prefs.path)).isEqualTo(Verdict.PRIVATE_STORAGE)
        assertThat(file(db.path)).isEqualTo(Verdict.PRIVATE_STORAGE)
        assertThat(file(dePrefs.path)).isEqualTo(Verdict.PRIVATE_STORAGE)
    }

    @Test
    fun aPrivateRootItselfIsRefused() {
        assertThat(file(dataDir.path)).isEqualTo(Verdict.PRIVATE_STORAGE)
    }

    @Test
    fun aDotDotWalkIntoPrivateStorageIsRefused() {
        val sneaky = "${shared.path}/../../data/tribixbite.cleverkeys/shared_prefs/x.xml"
        assertThat(file(sneaky)).isEqualTo(Verdict.PRIVATE_STORAGE)
    }

    @Test
    fun aSymlinkedDirectoryIntoPrivateStorageIsRefused() {
        val link = File(shared, "innocent")
        Files.createSymbolicLink(link.toPath(), File(dataDir, "shared_prefs").toPath())
        assertThat(file(File(link, "tribixbite.cleverkeys_preferences.xml").path))
            .isEqualTo(Verdict.PRIVATE_STORAGE)
    }

    @Test
    fun aSymlinkedFileIntoPrivateStorageIsRefused() {
        val target = File(dataDir, "databases/clipboard_history.db").apply { writeText("db") }
        val link = File(shared, "backup.ckenc")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        assertThat(file(link.path)).isEqualTo(Verdict.PRIVATE_STORAGE)
    }

    @Test
    fun aRootReachedThroughASymlinkedAliasIsStillMatched() {
        // /data/user/0 is a symlink to /data/data on Android: a root handed over in one spelling
        // must match a target written in the other.
        val alias = File(tmp, "user0")
        Files.createSymbolicLink(alias.toPath(), File(tmp, "data").toPath())
        val viaAlias = File(alias, "tribixbite.cleverkeys/shared_prefs/x.xml")
        assertThat(file(viaAlias.path)).isEqualTo(Verdict.PRIVATE_STORAGE)
        val aliasRoots = listOf(File(alias, "tribixbite.cleverkeys"))
        val direct = File(dataDir, "databases/clipboard_history.db")
        assertThat(HeadlessTargetGuard.check("file", direct.path, null, aliasRoots, ownAuthorities))
            .isEqualTo(Verdict.PRIVATE_STORAGE)
    }

    @Test
    fun aSiblingWithTheSamePrefixIsAllowed() {
        // `<dataDir>_evil` is not inside `<dataDir>`: the check compares whole path components.
        val sibling = File(tmp, "data/tribixbite.cleverkeys_evil").apply { mkdirs() }
        assertThat(file(File(sibling, "x.ckenc").path)).isEqualTo(Verdict.ALLOWED)
    }

    @Test
    fun aFileUriWithoutAPathIsRefused() {
        assertThat(HeadlessTargetGuard.check("file", null, null, roots, ownAuthorities))
            .isEqualTo(Verdict.NO_PATH)
    }

    @Test
    fun theAppsOwnProviderIsRefused_otherProvidersAreAllowed() {
        assertThat(HeadlessTargetGuard.check("content", "/x", "tribixbite.cleverkeys.fileprovider", roots, ownAuthorities))
            .isEqualTo(Verdict.OWN_PROVIDER)
        // Authorities are case-insensitive on Android.
        assertThat(HeadlessTargetGuard.check("content", "/x", "Tribixbite.CleverKeys.FileProvider", roots, ownAuthorities))
            .isEqualTo(Verdict.OWN_PROVIDER)
        assertThat(
            HeadlessTargetGuard.check("content", "/x", "com.android.externalstorage.documents", roots, ownAuthorities)
        ).isEqualTo(Verdict.ALLOWED)
    }

    @Test
    fun aFileSchemeIsMatchedCaseInsensitively() {
        val prefs = File(dataDir, "shared_prefs/x.xml")
        assertThat(HeadlessTargetGuard.check("FILE", prefs.path, null, roots, ownAuthorities))
            .isEqualTo(Verdict.PRIVATE_STORAGE)
    }

    /**
     * Android drops everything up to the last `@` of an authority (the user id of a cross-user
     * URI) before it looks the provider up, so a prefixed authority still names our provider.
     */
    @Test
    fun aUserIdPrefixDoesNotHideTheAppsOwnProvider() {
        for (authority in listOf(
            "0@tribixbite.cleverkeys.fileprovider",
            "10@Tribixbite.CleverKeys.FileProvider",
            "0@1@tribixbite.cleverkeys.fileprovider",
            "@tribixbite.cleverkeys.fileprovider",
        )) {
            assertWithMessage(authority)
                .that(HeadlessTargetGuard.check("content", "/clipboard_media/a.jpg", authority, roots, ownAuthorities))
                .isEqualTo(Verdict.OWN_PROVIDER)
        }
        // A work-profile document stays a valid target.
        assertThat(
            HeadlessTargetGuard.check("content", "/x", "10@com.android.externalstorage.documents", roots, ownAuthorities)
        ).isEqualTo(Verdict.ALLOWED)
    }
}
