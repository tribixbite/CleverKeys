package tribixbite.cleverkeys

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * A full backup carries the clipboard to another phone (test-coverage audit 2026-12-09,
 * row 21): export → wipe → import through the REAL clipboard database and media folder.
 *
 * Every JVM manager test mocks [ClipboardDatabase]; here the clipboard holds a History row, a
 * pinned row with tags, a to-do with a status, an image row whose file is in
 * `clipboard_media/`, and (encrypted case) a private row. After the export the tables and the
 * file are wiped, the backup is imported, and each row must be back with its tags, status,
 * privacy marker and the image's exact bytes.
 *
 * The wrong-password case checks the import changes nothing: the clipboard still holds what it
 * held, no media file appears, and no `ck_decrypt_*` temp is left in the cache.
 *
 * Settings go to a scratch preferences file (deleted afterwards), never the app's own.
 * The encrypted cases use a fixed passphrase store, so the device's Keystore is not touched.
 *
 * androidTest: runs on the GitHub emulator job / the LAN phones (debug APK, orchestrator).
 */
@RunWith(AndroidJUnit4::class)
class BackupFullRoundTripInstrumentedTest {

    private lateinit var context: Context
    private lateinit var db: ClipboardDatabase
    private lateinit var prefs: SharedPreferences
    private lateinit var backupFile: File
    private lateinit var mediaPath: String
    private lateinit var imageBytes: ByteArray
    private val future get() = System.currentTimeMillis() + 3_600_000L

    /** A passphrase store with a fixed password: no Keystore, nothing persisted. */
    private class FixedPassphrase(context: Context, private val password: String) : BackupPassphraseStore(context) {
        override fun hasPassphrase(): Boolean = true
        override fun getPassphrase(): CharArray = password.toCharArray()
    }

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
        db = ClipboardDatabase.getInstance(context)
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        clearTables()
        val stamp = System.nanoTime()
        backupFile = File(context.cacheDir, "roundtrip_$stamp.zip")
        mediaPath = "clipboard_media/099/roundtrip_$stamp.png"
        imageBytes = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366CC.toInt()) }
                .compress(Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        decryptTemps().forEach { it.delete() }
    }

    @After
    fun tearDown() {
        clearTables()
        mediaFile().delete()
        backupFile.delete()
        prefs.edit().clear().commit()
        context.deleteSharedPreferences(PREFS)
    }

    private fun clearTables() {
        for (table in listOf("clipboard_entries", "pinned_entries", "todo_entries")) {
            db.writableDatabase.delete(table, null, null)
        }
    }

    private fun mediaFile(): File = ClipboardMediaManager(context).getMediaFile(mediaPath)

    private fun decryptTemps(): List<File> =
        context.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("ck_decrypt_") }

    /** The clipboard the user had before the backup. */
    private fun fillClipboard(withPrivateRow: Boolean) {
        assertTrue(db.addClipboardEntry("history text", future))
        assertTrue(db.addClipboardEntry("pinned text", future))
        assertTrue(db.pinEntry("pinned text"))
        assertTrue(db.setPinnedEntryTags("pinned text", listOf("work", "keys")))
        assertTrue(db.addClipboardEntry("todo text", future))
        assertTrue(db.addTodoEntry("todo text"))
        assertTrue(db.setTodoEntryStatus("todo text", TodoEntry.STATUS_COMPLETED))
        if (withPrivateRow) assertTrue(db.addClipboardEntry("private text", future, isPrivate = true, sourcePackage = "com.bank"))
        val file = mediaFile()
        file.parentFile!!.mkdirs()
        file.writeBytes(imageBytes)
        assertTrue(db.addMediaClipboardEntry("photo.png", future, "image/png", null, mediaPath, "sha-$mediaPath"))
    }

    /** The clipboard as comparable values: (History, pinned, to-dos). */
    private fun snapshot(): Triple<Set<Any>, Set<Any>, Set<Any>> = Triple(
        db.getActiveClipboardEntries()
            .map { listOf(it.content, it.mimeType, it.mediaPath, it.isPrivate, it.sourcePackage) }.toSet(),
        db.getPinnedEntriesFull().map { listOf(it.content, it.tags) }.toSet(),
        db.getTodoEntriesFull().map { listOf(it.content, it.status) }.toSet(),
    )

    private fun wipe() {
        clearTables()
        assertTrue(mediaFile().delete())
    }

    private fun roundTrip(manager: BackupRestoreManager, withPrivateRow: Boolean) {
        fillClipboard(withPrivateRow)
        val before = snapshot()

        val exported = manager.exportFullBackup(Uri.fromFile(backupFile), prefs)
        assertTrue("export: ${exported.errorMessage}", exported.success)
        assertEquals("one media file in the backup", 1, exported.mediaFileCount)

        wipe()
        assertTrue("wiped", db.getActiveClipboardEntries().isEmpty())

        val imported = manager.importFullBackup(Uri.fromFile(backupFile), prefs)
        assertTrue("import: ${imported.errorMessage}", imported.success)

        assertEquals("every row, tag, status and marker is back", before, snapshot())
        assertArrayEquals("the image's bytes are back", imageBytes, mediaFile().readBytes())
        assertTrue("no decrypt temp left", decryptTemps().isEmpty())
    }

    @Test
    fun aPlaintextFullBackupRestoresTheClipboardAndItsMedia() {
        val manager = BackupRestoreManager(context)
        manager.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_PLAINTEXT_OPTOUT
        roundTrip(manager, withPrivateRow = false)
    }

    @Test
    fun anEncryptedFullBackupRestoresPrivateRowsToo() {
        val manager = BackupRestoreManager(context, passphraseStore = FixedPassphrase(context, PASSWORD))
        manager.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_DEFAULT
        roundTrip(manager, withPrivateRow = true)
        assertNotNull(
            "the private row came back marked private",
            db.getActiveClipboardEntries().firstOrNull { it.content == "private text" && it.isPrivate },
        )
    }

    @Test
    fun aWrongPasswordImportChangesNothingAndLeavesNoTemp() {
        val exporter = BackupRestoreManager(context, passphraseStore = FixedPassphrase(context, PASSWORD))
        fillClipboard(withPrivateRow = true)
        assertTrue(exporter.exportFullBackup(Uri.fromFile(backupFile), prefs).success)

        // The phone the backup is restored to: different clipboard, no image yet.
        wipe()
        assertTrue(db.addClipboardEntry("already here", future))
        val before = snapshot()

        val importer = BackupRestoreManager(context, passphraseStore = FixedPassphrase(context, "not the password"))
        // A decrypt failure is thrown (the settings UI prompts for the password again).
        try {
            importer.importFullBackup(Uri.fromFile(backupFile), prefs)
            fail("wrong password must fail the import")
        } catch (e: BackupRestoreManager.BackupDecryptException) {
            assertEquals(IoFailureReason.WRONG_PASSWORD_OR_CORRUPT, e.reason)
        }
        assertEquals("the clipboard is unchanged", before, snapshot())
        assertFalse("no media file was restored", mediaFile().exists())
        assertTrue("no decrypt temp left: ${decryptTemps()}", decryptTemps().isEmpty())
        assertTrue("no setting written", prefs.all.isEmpty())
    }

    private companion object {
        const val PREFS = "ck_backup_roundtrip_test"
        const val PASSWORD = "round-trip-password"
    }
}
