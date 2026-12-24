package tribixbite.cleverkeys.backup

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import java.io.File

/**
 * [HeadlessTargetGuard]'s verdict on a [uri] another app chose, for the exported activities that
 * open one with this app's own access (`BackupRestoreActivity`'s target, a pack ZIP shared to
 * Settings).
 */
internal fun Context.externalTargetVerdict(uri: Uri): HeadlessTargetGuard.Verdict = HeadlessTargetGuard.check(
    uri.scheme, uri.path, uri.authority, privateStorageRoots(), ownProviderAuthorities(),
)

/**
 * The app's private directories such a URI may not be inside: the credential- and
 * device-protected data dirs and the standard dirs below them (listed too, in case a device
 * places one elsewhere). External storage (`/sdcard/Android/data/<pkg>`) is not private and
 * stays a valid target.
 */
private fun Context.privateStorageRoots(): List<File> {
    val de = runCatching { createDeviceProtectedStorageContext() }.getOrNull()
    return listOfNotNull(
        runCatching { dataDir }.getOrNull(),
        de?.let { runCatching { it.dataDir }.getOrNull() },
        filesDir, cacheDir, noBackupFilesDir, codeCacheDir,
        runCatching { getDatabasePath("x").parentFile }.getOrNull(),
        de?.let { runCatching { it.filesDir }.getOrNull() },
    )
}

/** Authorities of this app's own content providers (its FileProvider serves private files). */
private fun Context.ownProviderAuthorities(): Set<String> {
    val declared = runCatching {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, PackageManager.GET_PROVIDERS)
            .providers.orEmpty().flatMap { it.authority.orEmpty().split(';') }
    }.getOrDefault(emptyList())
    // The manifest's FileProvider authority, also when the package query fails.
    return (declared + "$packageName.fileprovider").filter { it.isNotBlank() }.toSet()
}
