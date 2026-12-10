package tribixbite.cleverkeys.ui.settings.io

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Which importer a ZIP opened from outside the app belongs to, told from its `manifest.json`
 * alone (Pixel 8 Pro pass 2026-12-09).
 *
 * Settings receives every shared or opened `application/zip` (ACTION_SEND / ACTION_VIEW). It used
 * to hand all of them to the GIF importer, which extracts the WHOLE archive into the cache before
 * it reads the manifest: a 50 MB voice pack or a language pack opened from a file manager was
 * unpacked and then refused with "invalid manifest.json" (`No value for pack_id`). This reads the
 * entries in order without writing anything, stops at the first `manifest.json`, and classifies
 * it by the key each importer itself requires:
 *  - a voice pack: `"kind": "voice"` (`stt/VoicePackManifest.parse` refuses anything else);
 *  - a GIF pack: `pack_id` (`gif/GifPackManager.parseManifest` reads it with `getString`);
 *  - a language pack: `code` (`langpack/LanguagePackManager.parseManifest`, same).
 * The voice check comes first because it is the only one stated positively; the pack builders
 * (`scripts/build_voice_pack.py`, `tools/gif_pipeline/make_pack.py`, `scripts/build_langpack.py`)
 * never write a second pack's key.
 *
 * This is routing, not validation: the chosen importer still checks the pack in full. Pure
 * (`java.util.zip` + org.json), unit-tested in `runPureTests` (`ui.settings.io.PackArchiveKindTest`).
 */
enum class PackArchiveKind {
    GIF,
    LANGUAGE,
    VOICE,

    /** Not a ZIP (or a truncated one), or a ZIP without a `manifest.json`. */
    NO_MANIFEST,

    /** A `manifest.json` none of the importers would accept (not JSON, too large, no known key). */
    UNKNOWN;

    companion object {
        const val MANIFEST_FILE = "manifest.json"

        /**
         * A manifest is a few hundred bytes; every importer caps it at 64 KiB
         * (`LanguagePackManager`'s member cap), so a larger one is not a pack of ours.
         */
        internal const val MAX_MANIFEST_BYTES = 64 * 1024

        /**
         * Entries read before giving up. The GIF importer's own cap
         * (`GifPackManager.MAX_PACK_ENTRIES`); a pack's manifest is written first by every
         * builder, so a real pack stops at entry one.
         */
        internal const val MAX_ENTRIES = 20_000

        /**
         * Classify the ZIP in [input] by its first `manifest.json` (at the root or inside one
         * wrapper folder, which the language and voice importers flatten). The stream is read
         * only as far as that entry and is not closed here.
         */
        fun classify(input: InputStream): PackArchiveKind = try {
            val zis = ZipInputStream(input)
            var entries = 0
            var kind: PackArchiveKind? = null
            var entry = zis.nextEntry
            while (entry != null && kind == null) {
                if (++entries > MAX_ENTRIES) break
                if (!entry.isDirectory && entry.name.substringAfterLast('/') == MANIFEST_FILE) {
                    kind = readCapped(zis)?.let { forManifest(it) } ?: UNKNOWN
                }
                entry = if (kind == null) zis.nextEntry else null
            }
            kind ?: NO_MANIFEST
        } catch (e: java.io.IOException) {
            // A corrupt or truncated ZIP: no importer can read its manifest either.
            NO_MANIFEST
        } catch (e: IllegalArgumentException) {
            // ZipInputStream rejects a malformed entry name encoding this way.
            NO_MANIFEST
        }

        /** The kind a `manifest.json` with this [text] belongs to. */
        fun forManifest(text: String): PackArchiveKind {
            val obj = try {
                JSONObject(text)
            } catch (e: Exception) {
                return UNKNOWN
            }
            return when {
                obj.opt("kind") == "voice" -> VOICE
                obj.opt("pack_id") is String -> GIF
                obj.opt("code") is String -> LANGUAGE
                else -> UNKNOWN
            }
        }

        /** The current entry as UTF-8, or null when it is larger than [MAX_MANIFEST_BYTES]. */
        private fun readCapped(zis: ZipInputStream): String? {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val n = zis.read(buffer)
                if (n < 0) break
                if (out.size() + n > MAX_MANIFEST_BYTES) return null
                out.write(buffer, 0, n)
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }
}

/**
 * What Settings does with a pack ZIP that reached the GIF import (a share, an opened file, or the
 * GIF section's own picker), once [PackArchiveKind] has named it. Kept apart from the activity so
 * the routing is testable in `runPureTests`: the activity only renders the step.
 */
sealed interface SharedPackStep {
    /** A GIF pack: [result] is what the GIF importer returned. */
    data class Gif(val result: tribixbite.cleverkeys.gif.GifPackImportResult) : SharedPackStep

    /** A language pack: hand the same file to the language-pack import. */
    data object Language : SharedPackStep

    /** A voice pack: hand the same file to the voice-pack import. */
    data object Voice : SharedPackStep

    /**
     * No importer reads it. Reported as the GIF import's own "manifest.json missing" or
     * "manifest.json invalid" failure, whose copy is already translated, without extracting
     * anything.
     */
    data class NotAPack(val result: tribixbite.cleverkeys.gif.GifPackImportResult.Error) : SharedPackStep

    companion object {
        /**
         * The step for an archive of [kind]. [importGif] runs only for a GIF pack: before
         * 2026-12-09 every ZIP went through it and was extracted whole before being refused.
         */
        suspend fun forKind(
            kind: PackArchiveKind,
            importGif: suspend () -> tribixbite.cleverkeys.gif.GifPackImportResult,
        ): SharedPackStep = when (kind) {
            PackArchiveKind.GIF -> Gif(importGif())
            PackArchiveKind.LANGUAGE -> Language
            PackArchiveKind.VOICE -> Voice
            PackArchiveKind.NO_MANIFEST -> NotAPack(
                tribixbite.cleverkeys.gif.GifPackImportResult.Error(
                    tribixbite.cleverkeys.PackImportFailure.MissingMember(PackArchiveKind.MANIFEST_FILE)
                )
            )
            PackArchiveKind.UNKNOWN -> NotAPack(
                tribixbite.cleverkeys.gif.GifPackImportResult.Error(
                    tribixbite.cleverkeys.PackImportFailure.InvalidMember(PackArchiveKind.MANIFEST_FILE)
                )
            )
        }
    }
}
