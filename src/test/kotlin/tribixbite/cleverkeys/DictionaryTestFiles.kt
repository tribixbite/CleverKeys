package tribixbite.cleverkeys

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Binary dictionary files built byte by byte to the format in [BinaryDictionaryLoader]'s KDoc, so
 * a test can change exactly one field of an otherwise valid file. Android-free (pure tier).
 */
internal object DictionaryTestFiles {

    private class Le {
        private val out = ByteArrayOutputStream()
        fun int(v: Int) = apply { out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()) }
        fun short(v: Int) = apply { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }
        fun byte(v: Int) = apply { out.write(v and 0xFF) }
        fun bytes(b: ByteArray) = apply { out.write(b) }
        fun zeros(n: Int) = apply { repeat(n) { out.write(0) } }
        fun build(): ByteArray = out.toByteArray()
    }

    /**
     * A V1 (`DICT`) file: [words] with [frequencies], and a prefix index stored in the file
     * (prefix → indices into [words]).
     */
    fun v1(
        words: List<String>,
        frequencies: List<Int>,
        prefixes: Map<String, List<Int>>,
        magic: Int = BinaryDictionaryParser.MAGIC_V1,
        version: Int = BinaryDictionaryParser.VERSION_V1,
    ): ByteArray {
        val wordSection = Le().apply { words.forEach { w -> val b = w.toByteArray(); short(b.size); bytes(b) } }.build()
        val freqSection = Le().apply { frequencies.forEach { int(it) } }.build()
        val prefixSection = Le().apply {
            int(prefixes.size)
            prefixes.forEach { (p, idx) -> val b = p.toByteArray(); byte(b.size); bytes(b); int(idx.size); idx.forEach { int(it) } }
        }.build()
        val dictOffset = 32
        val freqOffset = dictOffset + wordSection.size
        val prefixOffset = freqOffset + freqSection.size
        return Le().int(magic).int(version).int(words.size).int(dictOffset).int(freqOffset).int(prefixOffset).zeros(8)
            .bytes(wordSection).bytes(freqSection).bytes(prefixSection).build()
    }

    /**
     * A V2 (`CKDT`) file for [lang]: canonical [words] with their ranks (0 = most common), no
     * normalized or accent sections; [count] overrides the header's word count.
     */
    fun v2(
        lang: String,
        words: List<Pair<String, Int>>,
        magic: Int = BinaryDictionaryParser.MAGIC_V2,
        version: Int = BinaryDictionaryParser.VERSION_V2,
        count: Int = words.size,
    ): ByteArray {
        val canonical = Le().apply { words.forEach { (w, rank) -> val b = w.toByteArray(); short(b.size); bytes(b); byte(rank) } }.build()
        val langBytes = lang.toByteArray().copyOf(4)
        return Le().int(magic).int(version).bytes(langBytes).int(count).int(48).zeros(28).bytes(canonical).build()
    }

    /**
     * A complete V2 language-pack dictionary for [lang]: the canonical section plus the
     * normalized and accent-map sections the secondary (bilingual) loader reads. [words] must be
     * accent-free lowercase, so each word is its own normalized form.
     */
    fun v2Pack(lang: String, words: List<Pair<String, Int>>): ByteArray {
        val canonical = Le().apply { words.forEach { (w, rank) -> val b = w.toByteArray(); short(b.size); bytes(b); byte(rank) } }.build()
        val normalized = Le().apply { int(words.size); words.forEach { (w, _) -> val b = w.toByteArray(); short(b.size); bytes(b) } }.build()
        val accentMap = Le().apply { words.indices.forEach { byte(1); int(it) } }.build()
        val canonicalOffset = 48
        val normalizedOffset = canonicalOffset + canonical.size
        val accentMapOffset = normalizedOffset + normalized.size
        return Le().int(BinaryDictionaryParser.MAGIC_V2).int(BinaryDictionaryParser.VERSION_V2)
            .bytes(lang.toByteArray().copyOf(4)).int(words.size)
            .int(canonicalOffset).int(normalizedOffset).int(accentMapOffset).zeros(20)
            .bytes(canonical).bytes(normalized).bytes(accentMap).build()
    }
}
