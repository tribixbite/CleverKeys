package tribixbite.cleverkeys.langpack

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Test
import tribixbite.cleverkeys.BinaryDictionaryParser
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * Every published language pack (`scripts/dictionaries/langpack-*.zip`, the files users download
 * and import) checked against its own manifest and against the APK's bundled data (audit
 * 2026-12-02, H15).
 *
 * `LanguagePackImportTest` proves each pack IMPORTS (manifest and header accepted, attribution
 * present) and `PersianLangpackTest` compares one manifest with its dictionary. Nothing compared
 * the other 22 packs' declared word count with the words the loaders actually read, and nothing
 * tied a pack to the bundled list it shadows. That second gap is the one a user would feel: an
 * installed pack wins OUTRIGHT over the bundled dictionary and contraction file of its language
 * (`BinaryDictionaryLoader`: pack first, asset second; `ContractionManager.
 * loadLanguageContractions`), so a pack left stale after a list rebuild brings back every word
 * the rebuild removed, for exactly the users who took the trouble to install it.
 *
 * Pure tier: zip + the two production CKDT parsers, no Android type.
 */
class PublishedPackDataIntegrityTest {

    private val packsDir = File("scripts/dictionaries")
    private val bundledDir = File("src/main/assets/dictionaries")

    private val packs: List<File> by lazy {
        packsDir.listFiles { f -> f.name.startsWith("langpack-") && f.name.endsWith(".zip") }
            .orEmpty().sortedBy { it.name }
    }

    /** One pack read into memory: its members by name. */
    private class Pack(val file: File, val members: Map<String, ByteArray>) {
        val manifest: JsonObject by lazy {
            JsonParser.parseString(members.getValue("manifest.json").toString(Charsets.UTF_8)).asJsonObject
        }
        val code: String get() = manifest.get("code").asString
        val dictionary: ByteArray get() = members.getValue("dictionary.bin")
    }

    private fun read(zip: File): Pack = ZipFile(zip).use { z ->
        Pack(zip, z.entries().asSequence().associate { e -> e.name to z.getInputStream(e).use { it.readBytes() } })
    }

    /**
     * Each pack read on demand and dropped after use: together they inflate to ~70 MB (models,
     * prefix boosts), which a test class should not hold for its lifetime.
     */
    private val loaded: Sequence<Pack> get() = packs.asSequence().map(::read)

    @Test
    fun thePublishedSetIsNotEmptyAndEveryPackHasItsRequiredMembers() {
        // 23 on 2026-12-03. A glob that matched nothing would turn every loop below green.
        assertWithMessage("published packs under ${packsDir.path}").that(packs.size).isAtLeast(20)
        for (pack in loaded) {
            assertWithMessage("${pack.file.name}: members").that(pack.members.keys)
                .containsAtLeast("manifest.json", "dictionary.bin")
            // The importer installs these names and silently ignores any other: a misspelled
            // member (`contraction.json`) is data the user never gets.
            assertWithMessage("${pack.file.name}: members the importer does not install")
                .that(pack.members.keys - INSTALLED_MEMBERS).isEmpty()
        }
    }

    @Test
    fun everyManifestDescribesTheDictionaryItShipsWith() {
        for (pack in loaded) {
            val name = pack.file.name
            val buffer = ByteBuffer.wrap(pack.dictionary).order(ByteOrder.LITTLE_ENDIAN)
            val dictionary = HashMap<String, Int>()
            val index = HashMap<String, MutableSet<String>>()
            val result = BinaryDictionaryParser.parseWithPrefixIndex(buffer, dictionary, index)
            assertWithMessage("$name: the tap loader accepts dictionary.bin")
                .that(result).isInstanceOf(BinaryDictionaryParser.Result.Loaded::class.java)
            result as BinaryDictionaryParser.Result.Loaded

            // The pack installs under manifest.code; the header says whose words they are.
            assertWithMessage("$name: dictionary header language against manifest code")
                .that(result.language).isEqualTo(pack.code)
            assertWithMessage("$name: file name carries the manifest code")
                .that(name.removePrefix("langpack-").removeSuffix(".zip").substringBefore('-')).isEqualTo(pack.code)

            // The Language Packs screen shows manifest.wordCount to the user.
            val declared = pack.manifest.get("wordCount").asInt
            assertWithMessage("$name: manifest wordCount against the header's").that(result.wordCount).isEqualTo(declared)
            assertWithMessage("$name: distinct words the tap loader holds (a duplicate entry loses a word)")
                .that(dictionary.size).isEqualTo(declared)
            val entries = CkdtDictionaryReader.readEntries(pack.dictionary)
            assertWithMessage("$name: words the swipe loader reads").that(entries.size).isEqualTo(declared)
            assertWithMessage("$name: both loaders hold the same words")
                .that(entries.mapTo(HashSet()) { it.word }).isEqualTo(dictionary.keys)

            assertWithMessage("$name: dictionary size within the import cap")
                .that(pack.dictionary.size.toLong()).isAtMost(CkdtDictionaryReader.MAX_DICTIONARY_BYTES)
            val unusable = dictionary.keys.filter { w -> w.isBlank() || w.any { it.isWhitespace() || it.isISOControl() || it == '�' } }
            assertWithMessage("$name: words that are blank or carry whitespace, a control character or U+FFFD")
                .that(unusable.take(10)).isEmpty()
        }
    }

    @Test
    fun declaredOptionalMembersArePresentAndUndeclaredOnesAbsent() {
        for (pack in loaded) {
            val name = pack.file.name
            val declaresBoost = pack.manifest.get("hasPrefixBoost")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
            assertWithMessage("$name: prefix_boost.bin present exactly when the manifest says hasPrefixBoost")
                .that("prefix_boost.bin" in pack.members).isEqualTo(declaresBoost)
            val model = pack.manifest.getAsJsonObject("model")
            assertWithMessage("$name: model.onnx present exactly when the manifest declares a model")
                .that("model.onnx" in pack.members).isEqualTo(model != null)

            val unigrams = pack.members["unigrams.txt"]
            assertWithMessage("$name: unigrams.txt (language detection reads it)").that(unigrams).isNotNull()
            val words = unigrams!!.toString(Charsets.UTF_8).lineSequence()
                .map { it.substringBefore('\t').trim() }.filter { it.isNotEmpty() }.toList()
            assertWithMessage("$name: unigram words").that(words.size).isAtLeast(1_000)
            assertWithMessage("$name: unigram words listed twice").that(words.size - words.toSet().size).isEqualTo(0)
        }
    }

    @Test
    fun thePackOfABundledLanguageCarriesTheBundledList() {
        // English is the exception by design: the APK bundles the 98k list, and the four `en`
        // packs are smaller alternative lists a user picks on purpose.
        var compared = 0
        for (pack in loaded) {
            if (pack.code == "en") continue
            // FORK: `langpack-it-plus.zip` is an ADDITIONAL ~300k-word Italian list (the user
            // picks it on purpose, like the four en packs), not the pack that mirrors the
            // bundled list. The standard `langpack-it.zip` is still compared here.
            if (pack.file.name.endsWith("-plus.zip")) continue
            val bundled = File(bundledDir, "${pack.code}_enhanced.bin").takeIf { it.isFile } ?: continue
            compared++
            // The installed pack is read INSTEAD of the bundled list, so any difference is what
            // the user gets. Compare words and ranks, not bytes, so the message names the damage.
            val packWords = CkdtDictionaryReader.readEntries(pack.dictionary).associate { it.word to it.rank }
            val bundledWords = CkdtDictionaryReader.readEntries(bundled.readBytes()).associate { it.word to it.rank }
            val onlyInPack = (packWords.keys - bundledWords.keys).take(10)
            val onlyInBundled = (bundledWords.keys - packWords.keys).take(10)
            val reranked = packWords.filter { (w, r) -> bundledWords[w] != null && bundledWords[w] != r }.keys.take(10)
            assertWithMessage(
                "${pack.file.name} is stale against ${bundled.name}: importing it would bring back " +
                    "$onlyInPack, lose $onlyInBundled and re-rank $reranked. Rebuild the pack " +
                    "(scripts/build_all_languages.py) after a list rebuild.",
            ).that(onlyInPack.isEmpty() && onlyInBundled.isEmpty() && reranked.isEmpty()).isTrue()
        }
        assertWithMessage("bundled non-English languages that also publish a pack (de es fr it pt sv)")
            .that(compared).isEqualTo(6)
    }

    @Test
    fun aPacksContractionsAreTheBundledOnesForThatLanguage() {
        var compared = 0
        for (pack in loaded) {
            val raw = pack.members["contractions.json"] ?: continue
            val name = pack.file.name
            val packMap = JsonParser.parseString(raw.toString(Charsets.UTF_8)).asJsonObject
                .entrySet().associate { it.key to it.value.asString }
            assertWithMessage("$name: a pack ships contractions.json only when it has mappings").that(packMap).isNotEmpty()
            for ((key, value) in packMap) {
                // The overlay shows `value` wherever an engine produced `key`; an identity row does
                // nothing and a blank one would show an empty suggestion.
                assertWithMessage("$name: '$key' → '$value' must change the key").that(value).isNotEqualTo(key)
                assertWithMessage("$name: '$key' has a display form").that(value.isBlank() || key.isBlank()).isFalse()
            }
            // English's bundled source of truth is contractions.bin + pairings, not this file
            // (contraction-system skill §3); every other language's pack file replaces the
            // bundled `contractions_<lang>.json` outright when installed.
            if (pack.code == "en") continue
            val bundled = File(bundledDir, "contractions_${pack.code}.json").takeIf { it.isFile } ?: continue
            val bundledMap = JsonParser.parseString(bundled.readText()).asJsonObject
                .entrySet().associate { it.key to it.value.asString }
            compared++
            val changed = (packMap.keys + bundledMap.keys).filter { packMap[it] != bundledMap[it] }.take(10)
            assertWithMessage(
                "$name: contraction keys whose display form differs from ${bundled.name} " +
                    "(the installed pack's file wins outright)",
            ).that(changed).isEmpty()
        }
        assertWithMessage("packs compared with a bundled contraction file (de fr it nl)").that(compared).isEqualTo(4)
    }

    @Test
    fun noBundledLanguageWithContractionsPublishesAPackWithoutThem() {
        // The reverse of the test above: a pack that omits contractions.json falls back to the
        // bundled file, which is fine, but a bundled language whose file HAS mappings and whose
        // pack lacks them would mean the pack was built without them. Today: de fr it carry them,
        // es pt sv have none to carry.
        for (pack in loaded) {
            if (pack.code == "en") continue
            // FORK: `langpack-it-plus.zip` is an additional ~300k-word list (like the four `en`
            // packs), not the mirror of the bundled Italian list; it does not publish the
            // bundled contraction table either. `langpack-it.zip` is still checked.
            if (pack.file.name.endsWith("-plus.zip")) continue
            val bundled = File(bundledDir, "contractions_${pack.code}.json").takeIf { it.isFile } ?: continue
            val bundledCount = JsonParser.parseString(bundled.readText()).asJsonObject.size()
            assertWithMessage("${pack.file.name}: carries contractions.json exactly when ${bundled.name} has mappings ($bundledCount)")
                .that("contractions.json" in pack.members).isEqualTo(bundledCount > 0)
        }
        assertThat(loaded.map { it.code }.toList()).containsAtLeast("de", "fr", "it", "nl")
    }

    private companion object {
        /** Member names `LanguagePackManager.importFromStream` installs. */
        val INSTALLED_MEMBERS = setOf(
            "manifest.json", "dictionary.bin", "unigrams.txt", "contractions.json",
            "prefix_boost.bin", "model.onnx", "NOTICE.txt",
        )
    }
}
