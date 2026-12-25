package tribixbite.cleverkeys.ui.settings.io

import org.json.JSONObject
import tribixbite.cleverkeys.IoFailureReason
import tribixbite.cleverkeys.PackImportFailure
import tribixbite.cleverkeys.gif.GifPackImportResult
import tribixbite.cleverkeys.gif.GifPackManager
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
 * entries in order without writing anything, stops at the root `manifest.json`, and classifies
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

    /** The entries read before a manifest was found are more, or expand to more, than any importer accepts. */
    TOO_LARGE,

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

        /** Longest pack name a prompt shows; the name comes from an untrusted file. */
        internal const val MAX_DISPLAY_NAME_CHARS = 80

        /** The kind alone; see [inspect]. */
        fun classify(input: InputStream): PackArchiveKind = inspect(input).kind

        /**
         * Classify the ZIP in [input] by the `manifest.json` its importer will read. That is the
         * one at the root: the GIF importer reads no other, and the language and voice importers,
         * which flatten folders, refuse a second one. Only a ZIP without a root manifest is told
         * by the one inside a folder, which those two accept and the GIF importer does not. The
         * stream is read as far as the root manifest, else to its end, and is not closed here.
         *
         * Every entry before the manifest is expanded here, counted and thrown away: leaving that
         * to `ZipInputStream.nextEntry` expands it uncounted, so a small file could keep this busy
         * for hours. [maxSkippedBytes] is by default the most the largest importer accepts
         * ([GifPackManager.MAX_PACK_BYTES]), because a real pack may be re-zipped with its manifest
         * last, and a voice pack holds over 140 MB of models.
         */
        fun inspect(
            input: InputStream,
            maxSkippedBytes: Long = GifPackManager.MAX_PACK_BYTES,
        ): PackInspection = try {
            inspectEntries(ZipInputStream(input), maxSkippedBytes)
        } catch (e: java.io.IOException) {
            // A corrupt or truncated ZIP: no importer can read its manifest either.
            PackInspection(NO_MANIFEST)
        } catch (e: IllegalArgumentException) {
            // ZipInputStream rejects a malformed entry name encoding this way.
            PackInspection(NO_MANIFEST)
        }

        private fun inspectEntries(zis: ZipInputStream, maxSkippedBytes: Long): PackInspection {
            val buffer = ByteArray(8 * 1024)
            var entries = 0
            var skipped = 0L
            var inFolder: PackInspection? = null
            while (true) {
                val entry = zis.nextEntry ?: return inFolder ?: PackInspection(NO_MANIFEST)
                if (++entries > MAX_ENTRIES) return PackInspection(TOO_LARGE)
                if (!entry.isDirectory && entry.name.substringAfterLast('/') == MANIFEST_FILE) {
                    val found = readCapped(zis)?.let { inspectManifest(it) } ?: PackInspection(UNKNOWN)
                    if (isAtRoot(entry.name)) return found
                    inFolder = when {
                        inFolder != null -> PackInspection(UNKNOWN) // two files of one name once flattened
                        found.kind == GIF -> PackInspection(NO_MANIFEST) // where its importer looks
                        else -> found
                    }
                }
                // Directory entries too: nothing stops one from carrying data.
                while (true) {
                    val n = zis.read(buffer)
                    if (n < 0) break
                    skipped += n
                    if (skipped > maxSkippedBytes) return PackInspection(TOO_LARGE)
                }
            }
        }

        /** Whether an extracted entry [name] lands directly in the target folder, as `File` resolves it. */
        private fun isAtRoot(name: String): Boolean {
            val folders = ArrayList<String>()
            for (part in name.split('/')) when (part) {
                "", "." -> Unit
                ".." -> folders.removeLastOrNull() ?: return false
                else -> folders += part
            }
            return folders.size == 1
        }

        /** What a `manifest.json` with this [text] says about its pack. */
        private fun inspectManifest(text: String): PackInspection {
            val obj = parse(text) ?: return PackInspection(UNKNOWN)
            val kind = kindOf(obj)
            val id = when (kind) {
                GIF -> obj.opt("pack_id")
                LANGUAGE -> obj.opt("code")
                VOICE -> obj.opt("id")
                else -> null
            } as? String ?: return PackInspection(UNKNOWN) // no importer takes a pack without an id
            val name = displayName(obj.opt("name") as? String).ifEmpty { displayName(id) }
            return PackInspection(kind, name, id)
        }

        /**
         * [raw] as one short line. Control and format characters go: a line break or a
         * right-to-left override in the name could reshape the prompt that shows it.
         */
        private fun displayName(raw: String?): String = raw.orEmpty()
            .take(MAX_DISPLAY_NAME_CHARS * 4) // bounds the work; the manifest may be 64 KiB
            .map { if (it.isWhitespace()) ' ' else it }
            .filter { it.category != CharCategory.CONTROL && it.category != CharCategory.FORMAT }
            .joinToString("")
            .trim()
            .take(MAX_DISPLAY_NAME_CHARS)

        /** The kind a `manifest.json` with this [text] belongs to. */
        fun forManifest(text: String): PackArchiveKind = parse(text)?.let(::kindOf) ?: UNKNOWN

        private fun parse(text: String): JSONObject? = try {
            JSONObject(text)
        } catch (e: Exception) {
            null
        } catch (e: StackOverflowError) {
            // org.json recurses per nesting level, and 64 KiB hold more levels than a thread has stack.
            null
        }

        private fun kindOf(obj: JSONObject): PackArchiveKind = when {
            obj.opt("kind") == "voice" -> VOICE
            obj.opt("pack_id") is String -> GIF
            obj.opt("code") is String -> LANGUAGE
            else -> UNKNOWN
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
 * What a pack archive says about itself: its [kind], a [name] fit to show in a prompt (the id when
 * the manifest names nothing, empty when there is no pack), and the [id] an installed pack is
 * matched by (GIF `pack_id`, language `code`, voice `id`; null when there is no pack). Claims of an untrusted file: the
 * importer validates them.
 */
data class PackInspection(val kind: PackArchiveKind, val name: String = "", val id: String? = null)

/**
 * What Settings does with a pack ZIP that reached the GIF import (a share, an opened file, or the
 * GIF section's own picker), once [PackArchiveKind] has named it. Kept apart from the activity so
 * the routing is testable in `runPureTests`: the activity only renders the step.
 */
sealed interface SharedPackStep {
    /** A GIF pack: [result] is what the GIF importer returned. */
    data class Gif(val result: GifPackImportResult) : SharedPackStep

    /** A language pack: hand the same file to the language-pack import. */
    data object Language : SharedPackStep

    /** A voice pack: hand the same file to the voice-pack import. */
    data object Voice : SharedPackStep

    /**
     * No importer reads it. Reported as the GIF import's own "manifest.json missing" or
     * "manifest.json invalid" failure, whose copy is already translated, without extracting
     * anything.
     */
    data class NotAPack(val result: GifPackImportResult.Error) : SharedPackStep

    companion object {
        /**
         * The step for an archive of [kind]. [importGif] runs only for a GIF pack: before
         * 2026-12-09 every ZIP went through it and was extracted whole before being refused.
         */
        suspend fun forKind(
            kind: PackArchiveKind,
            importGif: suspend () -> GifPackImportResult,
        ): SharedPackStep = when (kind) {
            PackArchiveKind.GIF -> Gif(importGif())
            PackArchiveKind.LANGUAGE -> Language
            PackArchiveKind.VOICE -> Voice
            PackArchiveKind.TOO_LARGE, PackArchiveKind.NO_MANIFEST, PackArchiveKind.UNKNOWN ->
                checkNotNull(refusalOf(kind))
        }

        /** Why an archive of [kind] is no pack, or null when it is one. */
        fun refusalOf(kind: PackArchiveKind): NotAPack? {
            val failure = when (kind) {
                PackArchiveKind.GIF, PackArchiveKind.LANGUAGE, PackArchiveKind.VOICE -> return null
                PackArchiveKind.TOO_LARGE ->
                    PackImportFailure.Io(IoFailureReason.TOO_LARGE, "pack archive expands past every import cap")
                PackArchiveKind.NO_MANIFEST -> PackImportFailure.MissingMember(PackArchiveKind.MANIFEST_FILE)
                PackArchiveKind.UNKNOWN -> PackImportFailure.InvalidMember(PackArchiveKind.MANIFEST_FILE)
            }
            return NotAPack(GifPackImportResult.Error(failure))
        }
    }
}
