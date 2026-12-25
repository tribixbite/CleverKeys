package tribixbite.cleverkeys.ui.settings.io

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import tribixbite.cleverkeys.PackImportFailure
import tribixbite.cleverkeys.gif.GifPackImportResult
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A ZIP that reaches Settings from outside (share, "open with", the GIF picker) is routed by its
 * manifest ([PackArchiveKind], [SharedPackStep]). Pixel 8 Pro pass 2026-12-09: a voice pack and a
 * language pack opened from a file manager both went to the GIF importer, which unpacked the
 * whole archive into the cache and then refused it ("invalid manifest.json", `No value for
 * pack_id`).
 *
 * The manifests below carry the keys the pack builders write (`tools/gif_pipeline/make_pack.py`,
 * `scripts/build_langpack.py`, `scripts/build_voice_pack.py`).
 */
class PackArchiveKindTest {

    private val gifManifest = """{"pack_id":"discord-01","name":"Discord 01","version":1,"gif_count":3}"""
    private val languageManifest = """{"code":"de","name":"Deutsch","version":2,"wordCount":50000}"""
    private val voiceManifest = """{"kind":"voice","format":1,"id":"moonshine-en","name":"English",
        |"engine":{"id":"moonshine","version":2},"languages":["en"],"sampleRate":16000,"files":[]}""".trimMargin()

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun classify(bytes: ByteArray) = PackArchiveKind.classify(ByteArrayInputStream(bytes))

    @Test
    fun eachPackKindIsNamedByItsOwnManifestKey() {
        assertThat(classify(zip("manifest.json" to gifManifest.toByteArray(), "pack.db" to byteArrayOf(1))))
            .isEqualTo(PackArchiveKind.GIF)
        assertThat(classify(zip("manifest.json" to languageManifest.toByteArray(), "dictionary.bin" to byteArrayOf(1))))
            .isEqualTo(PackArchiveKind.LANGUAGE)
        assertThat(classify(zip("manifest.json" to voiceManifest.toByteArray(), "encoder.ort" to byteArrayOf(1))))
            .isEqualTo(PackArchiveKind.VOICE)
    }

    @Test
    fun theManifestIsFoundAfterOtherEntriesAndInsideAWrapperFolder() {
        // The language and voice importers flatten one wrapper folder, so a re-zipped pack is
        // still theirs.
        assertThat(classify(zip("NOTICE.txt" to "x".toByteArray(), "de/manifest.json" to languageManifest.toByteArray())))
            .isEqualTo(PackArchiveKind.LANGUAGE)
        assertThat(classify(zip("voice/encoder.ort" to byteArrayOf(9), "voice/manifest.json" to voiceManifest.toByteArray())))
            .isEqualTo(PackArchiveKind.VOICE)
    }

    private fun inspect(vararg entries: Pair<String, String>) = PackArchiveKind.inspect(
        ByteArrayInputStream(zip(*entries.map { (name, text) -> name to text.toByteArray() }.toTypedArray()))
    )

    /**
     * The GIF importer reads the root manifest and nothing else, so that is the one the prompt must
     * name: a decoy in a folder named installed pack A while the root one replaced pack B.
     */
    @Test
    fun aManifestInAFolderNeverSpeaksForAPackWithARootManifest() {
        val installed = """{"pack_id":"b","name":"Pack B"}"""
        val root = PackInspection(PackArchiveKind.GIF, "Pack B", "b")
        for (decoy in listOf(gifManifest, languageManifest, voiceManifest, "{not json")) {
            assertThat(inspect("sub/manifest.json" to decoy, "manifest.json" to installed)).isEqualTo(root)
            assertThat(inspect("manifest.json" to installed, "sub/manifest.json" to decoy)).isEqualTo(root)
        }
        // Other spellings of the root file, as the importer's File(dir, name) resolves them.
        for (name in listOf("./manifest.json", "/manifest.json", "a/../manifest.json")) {
            assertThat(inspect("sub/manifest.json" to gifManifest, name to installed)).isEqualTo(root)
        }
    }

    /** The GIF importer does not flatten a folder, so it would find no manifest in this one. */
    @Test
    fun aGifPackInsideAFolderHasNoManifest() {
        assertThat(inspect("pack/manifest.json" to gifManifest).kind).isEqualTo(PackArchiveKind.NO_MANIFEST)
    }

    /** The importers that flatten folders refuse two files of one name; there is no pack to name. */
    @Test
    fun twoManifestsInFoldersAreNoPack() {
        assertThat(inspect("a/manifest.json" to languageManifest, "b/manifest.json" to voiceManifest).kind)
            .isEqualTo(PackArchiveKind.UNKNOWN)
    }

    /** Without an id the prompt could not say which installed pack is replaced. */
    @Test
    fun aVoiceManifestWithoutAnIdIsNoPack() {
        assertThat(inspect("manifest.json" to """{"kind":"voice","name":"English"}""").kind)
            .isEqualTo(PackArchiveKind.UNKNOWN)
    }

    @Test
    fun aZipThatNoImporterReadsIsNamedForWhatIsWrong() {
        assertThat(classify(zip("photo.jpg" to byteArrayOf(1, 2, 3)))).isEqualTo(PackArchiveKind.NO_MANIFEST)
        assertThat(classify("not a zip at all".toByteArray())).isEqualTo(PackArchiveKind.NO_MANIFEST)
        assertThat(classify(ByteArray(0))).isEqualTo(PackArchiveKind.NO_MANIFEST)
        assertThat(classify(zip("manifest.json" to "{not json".toByteArray()))).isEqualTo(PackArchiveKind.UNKNOWN)
        assertThat(classify(zip("manifest.json" to """{"name":"something else"}""".toByteArray())))
            .isEqualTo(PackArchiveKind.UNKNOWN)
        // A directory entry named like the manifest is not one.
        assertThat(classify(zip("manifest.json/" to ByteArray(0)))).isEqualTo(PackArchiveKind.NO_MANIFEST)
    }

    @Test
    fun keysOfTheWrongTypeDoNotClassify() {
        // `getString` in the GIF and language importers refuses a number, so the router must too.
        assertThat(PackArchiveKind.forManifest("""{"pack_id":7,"name":"x"}""")).isEqualTo(PackArchiveKind.UNKNOWN)
        assertThat(PackArchiveKind.forManifest("""{"code":7,"name":"x"}""")).isEqualTo(PackArchiveKind.UNKNOWN)
        assertThat(PackArchiveKind.forManifest("""{"kind":"gif","pack_id":"a"}""")).isEqualTo(PackArchiveKind.GIF)
        // A voice manifest is voice even if it happened to carry a `code` key.
        assertThat(PackArchiveKind.forManifest("""{"kind":"voice","code":"en"}""")).isEqualTo(PackArchiveKind.VOICE)
    }

    @Test
    fun anOversizedManifestIsNotReadWhole() {
        val huge = """{"pack_id":"a","pad":"${"x".repeat(PackArchiveKind.MAX_MANIFEST_BYTES)}"}"""
        assertThat(classify(zip("manifest.json" to huge.toByteArray()))).isEqualTo(PackArchiveKind.UNKNOWN)
    }

    @Test
    fun classificationStopsReadingAtTheManifest() {
        // The point of the router: a 50 MB pack must not be read (let alone extracted) to learn
        // what it is. 4 MB of incompressible payload after the manifest stays unread.
        val payload = ByteArray(4 * 1024 * 1024).also { java.util.Random(1).nextBytes(it) }
        val bytes = zip("manifest.json" to voiceManifest.toByteArray(), "encoder.ort" to payload)
        val counting = CountingStream(ByteArrayInputStream(bytes))
        assertThat(PackArchiveKind.classify(counting)).isEqualTo(PackArchiveKind.VOICE)
        assertThat(counting.count).isLessThan(256L * 1024)
    }

    @Test
    fun onlyAGifPackRunsTheGifImporter() = runBlocking<Unit> {
        val gifResult = GifPackImportResult.Success("discord-01", "Discord 01", 3)
        var gifImports = 0
        val importGif: suspend () -> GifPackImportResult = { gifImports++; gifResult }

        assertThat(SharedPackStep.forKind(PackArchiveKind.GIF, importGif)).isEqualTo(SharedPackStep.Gif(gifResult))
        assertThat(gifImports).isEqualTo(1)

        assertThat(SharedPackStep.forKind(PackArchiveKind.LANGUAGE, importGif)).isEqualTo(SharedPackStep.Language)
        assertThat(SharedPackStep.forKind(PackArchiveKind.VOICE, importGif)).isEqualTo(SharedPackStep.Voice)
        assertThat(SharedPackStep.forKind(PackArchiveKind.NO_MANIFEST, importGif)).isEqualTo(
            SharedPackStep.NotAPack(GifPackImportResult.Error(PackImportFailure.MissingMember("manifest.json")))
        )
        assertThat(SharedPackStep.forKind(PackArchiveKind.UNKNOWN, importGif)).isEqualTo(
            SharedPackStep.NotAPack(GifPackImportResult.Error(PackImportFailure.InvalidMember("manifest.json")))
        )
        // The language, voice and non-pack archives never reached the extracting importer.
        assertThat(gifImports).isEqualTo(1)
    }

    /** Counts the bytes a consumer actually pulled from [input]. */
    private class CountingStream(input: InputStream) : FilterInputStream(input) {
        var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
    }

    /** A ZIP of [bombBytes] zeros (which deflate about 1000:1) followed by a language manifest. */
    private fun zerosThenManifest(bombBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("bomb.bin"))
            val zeros = ByteArray(1024 * 1024)
            var left = bombBytes
            while (left > 0) {
                val n = minOf(left, zeros.size.toLong()).toInt()
                zos.write(zeros, 0, n)
                left -= n
            }
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(languageManifest.toByteArray())
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun anArchiveThatExpandsPastEveryImportersCapIsAbandoned() {
        val cap = tribixbite.cleverkeys.gif.GifPackManager.MAX_PACK_BYTES
        val bomb = zerosThenManifest(cap + 4L * 1024 * 1024)
        assertThat(bomb.size).isLessThan(2 * 1024 * 1024) // a tiny file
        assertThat(classify(bomb)).isEqualTo(PackArchiveKind.TOO_LARGE)
        val result = runBlocking { SharedPackStep.forKind(PackArchiveKind.TOO_LARGE) { error("must not import") } }
        val failure = (result as SharedPackStep.NotAPack).result.failure
        assertThat((failure as PackImportFailure.Io).reason)
            .isEqualTo(tribixbite.cleverkeys.IoFailureReason.TOO_LARGE)
    }

    @Test
    fun theSkippedBytesOfAllEntriesCountTogetherAndADirectoryEntrysDataToo() {
        val kib = ByteArray(1024)
        val bytes = zip("a" to kib, "b" to kib, "c/" to kib, "manifest.json" to languageManifest.toByteArray())
        fun at(cap: Long) = PackArchiveKind.inspect(ByteArrayInputStream(bytes), cap).kind
        assertThat(at(3 * 1024L)).isEqualTo(PackArchiveKind.LANGUAGE)
        assertThat(at(3 * 1024L - 1)).isEqualTo(PackArchiveKind.TOO_LARGE)
    }

    /**
     * A voice pack holds up to 142 MB of models today and may be re-zipped with its manifest last
     * (file managers sort by name): it must still be recognised.
     */
    @Test
    fun aReZippedVoicePackWithItsManifestAfterTheModelsIsStillAVoicePack() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.setLevel(1)
            zos.putNextEntry(ZipEntry("voice/encoder.ort"))
            val block = ByteArray(1024 * 1024)
            repeat(150) { zos.write(block) }
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("voice/manifest.json"))
            zos.write(voiceManifest.toByteArray())
            zos.closeEntry()
        }
        assertThat(classify(out.toByteArray())).isEqualTo(PackArchiveKind.VOICE)
    }

    @Test
    fun inspectionNamesThePackForTheConfirmation() {
        fun inspect(manifest: String) =
            PackArchiveKind.inspect(ByteArrayInputStream(zip("manifest.json" to manifest.toByteArray())))
        assertThat(inspect(gifManifest)).isEqualTo(PackInspection(PackArchiveKind.GIF, "Discord 01", "discord-01"))
        assertThat(inspect(languageManifest)).isEqualTo(PackInspection(PackArchiveKind.LANGUAGE, "Deutsch", "de"))
        assertThat(inspect(voiceManifest)).isEqualTo(PackInspection(PackArchiveKind.VOICE, "English", "moonshine-en"))
        // No usable name: the id is shown.
        assertThat(inspect("""{"code":"de","name":7}""").name).isEqualTo("de")
    }

    @Test
    fun anUntrustedPackNameCannotReshapeTheConfirmation() {
        val hostile = org.json.JSONObject().put("code", "de").put("name", "A\n\u202EB" + "x".repeat(5_000)).toString()
        val name = PackArchiveKind.inspect(ByteArrayInputStream(zip("manifest.json" to hostile.toByteArray()))).name
        assertThat(name).startsWith("A Bxx")
        assertThat(name.length).isAtMost(PackArchiveKind.MAX_DISPLAY_NAME_CHARS)
    }

    @Test
    fun aDeeplyNestedManifestIsRefusedNotACrash() {
        val deep = "{\"a\":" + "[".repeat(60_000) + "]".repeat(4)
        assertThat(PackArchiveKind.forManifest(deep)).isEqualTo(PackArchiveKind.UNKNOWN)
    }
}
