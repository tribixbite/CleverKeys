package tribixbite.cleverkeys.backup

import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Where the exported headless `BackupRestoreActivity` may write an export or read an import
 * (pre-tag Fable audit 2026-11-28, MEDIUM; reachable since v1.5.0).
 *
 * The activity is exported, so any app can send it EXPORT_SETTINGS with a `file:` URI. The
 * manager opened `FileOutputStream(File(path))` for it, so a target such as
 * `<dataDir>/shared_prefs/<pkg>_preferences.xml` or `<dataDir>/databases/clipboard_history.db`
 * was replaced by ciphertext and the user's settings or clipboard were lost. An import from those
 * paths would hand the app's own files to the importer. Both are refused here, before the action
 * runs:
 *  - a `file:` target whose CANONICAL path is inside one of the app's private roots. The
 *    canonical path resolves `.`/`..` and every symlink that exists at check time (a link in a
 *    shared folder pointing into the app, or `/data/user/0` ↔ `/data/data`), and the roots are
 *    canonicalised too; the comparison is by whole path components, so `<dataDir>_x` is not
 *    inside `<dataDir>`.
 *  - a `content:` URI served by one of the app's own providers (its FileProvider exposes the
 *    app's private files), with or without a user id in front of the authority.
 *
 * Settings applies the same check to a pack ZIP another app hands it ([externalTargetVerdict]).
 *
 * Everything else is allowed, so the documented headless targets keep working: `/sdcard/Download`
 * and `/sdcard/Android/data/<pkg>/files` (external storage, not a private root).
 *
 * Pure (no Android types) so a JVM test can run it against a real filesystem.
 *
 * Residual risk: a symlink created or swapped AFTER this check (a race with the open) is not
 * covered; closing that needs an `O_NOFOLLOW` open the scoped-storage fallbacks do not offer.
 */
object HeadlessTargetGuard {

    enum class Verdict {
        /** Not an app-private location. */
        ALLOWED,

        /** A `file:` target inside the app's private storage (or not resolvable to a real path). */
        PRIVATE_STORAGE,

        /** A `content:` URI of one of the app's own providers. */
        OWN_PROVIDER,

        /** A `file:` URI without a path. */
        NO_PATH,
    }

    /**
     * Decide whether a headless action may use the URI with [scheme], [path] and [authority].
     *
     * @param privateRoots the app's private directories (data dirs, files, cache, no-backup, …)
     * @param ownAuthorities the authorities of the app's own content providers
     */
    fun check(
        scheme: String?,
        path: String?,
        authority: String?,
        privateRoots: Collection<File>,
        ownAuthorities: Set<String>,
    ): Verdict = when (scheme?.lowercase(Locale.ROOT)) {
        "file" -> when {
            path == null -> Verdict.NO_PATH
            isInsideAny(File(path), privateRoots) -> Verdict.PRIVATE_STORAGE
            else -> Verdict.ALLOWED
        }
        "content" -> {
            val own = ownAuthorities.map { it.lowercase(Locale.ROOT) }.toSet()
            // Android drops a leading user id ("10@authority", up to the last '@') before it
            // looks the provider up, so the name is compared without one.
            if (authority != null && authority.substringAfterLast('@').lowercase(Locale.ROOT) in own) {
                Verdict.OWN_PROVIDER
            } else {
                Verdict.ALLOWED
            }
        }
        else -> Verdict.ALLOWED
    }

    /**
     * True when [target] is one of [roots] or below one. Each side is compared in both its
     * canonical and its absolute spelling, so a root that cannot be canonicalised still matches
     * a target written the same way. A target whose canonical path cannot be resolved fails
     * closed (treated as inside).
     */
    private fun isInsideAny(target: File, roots: Collection<File>): Boolean {
        val targetForms = try {
            setOf(target.canonicalPath, target.absolutePath)
        } catch (_: IOException) {
            return true
        }
        val rootForms = roots.flatMap { root ->
            listOfNotNull(runCatching { root.canonicalPath }.getOrNull(), root.absolutePath)
        }.toSet()
        return targetForms.any { t ->
            rootForms.any { r -> t == r || t.startsWith(r.trimEnd(File.separatorChar) + File.separator) }
        }
    }
}
