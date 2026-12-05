package tribixbite.cleverkeys

import android.content.Context
import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Cancellation is not a format/read failure: callers must not fall back and keep allocating. */
internal fun checkDictionaryLoadInterrupted() {
    if (Thread.currentThread().isInterrupted) {
        throw java.util.concurrent.CancellationException("Dictionary load interrupted")
    }
}

/**
 * Smallest byte count that can hold a complete binary-dictionary header.
 *
 * V1 (`DICT`) headers are 32 bytes and V2 (`CKDT`) headers are 48. Which format a file uses is
 * only known after its magic has been read, so the larger of the two is the floor for both.
 * Nothing usable is rejected by that: a V1 file of 32–47 bytes declares section offsets that
 * necessarily point past its own EOF, so it could never have parsed.
 */
internal const val MIN_BINARY_DICT_BYTES = 48

/** Smallest byte count that can hold a complete `CTRB` contraction header. */
internal const val MIN_BINARY_CONTRACTION_BYTES = 16

/**
 * Fully read a binary asset into a little-endian [ByteBuffer], failing loudly when the stream is
 * too short to be a valid file of its kind.
 *
 * Replaces the `ByteBuffer.allocate(stream.available())` + single `channel.read(buffer)` idiom,
 * which was unsound twice over: [InputStream.available] is documented as an *estimate* that may
 * under-report, and `ReadableByteChannel.read` is explicitly permitted to return fewer bytes than
 * the destination buffer has room for. Neither was checked, so a short read produced a buffer
 * whose limit stopped early and the parser then either walked off the end (`BufferUnderflowException`,
 * or `IllegalArgumentException` from `ByteBuffer.position` — neither of which the loaders'
 * `catch (IOException)` handlers catch) or read a garbage length prefix and allocated a huge array.
 * For a 2.5 MB dictionary that failure was silent.
 *
 * The shared bounded reader loops until EOF and refuses dictionaries over 16 MiB or
 * 100,000 CKDT entries before parsers allocate their word arrays (GH #184).
 *
 * @param stream Source stream (NOT closed here — caller owns the lifecycle).
 * @param sourceDescription Human-readable origin used in error messages.
 * @param minSizeBytes Smallest byte count that could possibly be a valid file of this kind.
 * @throws IOException if fewer than [minSizeBytes] bytes were read.
 */
internal fun readBinaryAssetFully(
    stream: InputStream,
    sourceDescription: String,
    minSizeBytes: Int
): ByteBuffer {
    val bytes = tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader.readBoundedBytes(stream)
    if (bytes.size < minSizeBytes) {
        throw IOException(
            "Binary asset '$sourceDescription' is implausibly small (${bytes.size} bytes < " +
                "$minSizeBytes) — truncated or corrupt stream"
        )
    }
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    // Reject old installed oversized packs before any word/trie arrays are allocated.
    if (bytes.size >= 16 && buffer.getInt(0) == 0x54444B43) {
        val count = buffer.getInt(12)
        if (count !in 0..tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader.MAX_WORD_COUNT) {
            throw IOException("Unsupported dictionary word count $count")
        }
    }
    return buffer
}

/**
 * Position the buffer at a file-declared absolute section [offset], rejecting one that falls
 * outside the buffer.
 *
 * Section offsets are read out of the file header and are therefore untrusted: a truncated or
 * corrupt asset yields an offset past the limit, and a bare `ByteBuffer.position(int)` would then
 * throw `IllegalArgumentException` — an unchecked exception that the loaders' `catch (IOException)`
 * handlers do not catch, so it escapes as a crash rather than a clean load failure.
 *
 * @throws IOException if [offset] is negative or beyond the buffer limit.
 */
internal fun ByteBuffer.seekSection(offset: Int, sectionName: String) {
    if (offset < 0 || offset > limit()) {
        throw IOException(
            "$sectionName section offset $offset lies outside the ${limit()}-byte buffer — " +
                "truncated or corrupt binary dictionary"
        )
    }
    position(offset)
}

/**
 * Android-free parse of a V1 (`DICT`) or V2 (`CKDT`) binary dictionary into a word →
 * frequency map plus a 1–3 character prefix index — the TAP-typing dictionary that
 * `WordPredictor` (sync `loadDictionary`) and `AsyncDictionaryLoader` both load through
 * [BinaryDictionaryLoader.loadDictionaryWithPrefixIndex] /
 * [BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile].
 *
 * It lives outside [BinaryDictionaryLoader] (whose loaders use `android.os.Trace` and
 * `android.util.Log`) so pure-JVM harnesses can parse the shipped asset with the SAME code
 * the device runs. The JVM autocorrect harnesses used to re-derive the tap scale from
 * `en_enhanced.json` as `255 − byte`; that JSON is the CTC swipe lexicon's compressed
 * 134..255 scale, not the `.bin`'s rank, and 98,139 of 98,140 words disagreed
 * (`help`/`hello` 39 rank steps apart on device, 20 in the harness). See
 * `src/test/kotlin/tribixbite/cleverkeys/ShippedTapDictionary.kt` and its drift test.
 */
internal object BinaryDictionaryParser {
    const val MAGIC_V1 = 0x54434944 // "DICT" in little-endian
    const val MAGIC_V2 = 0x54444B43 // "CKDT" in little-endian (CleverKeys Dict)
    const val VERSION_V1 = 1
    const val VERSION_V2 = 2

    /**
     * Word count declared by a V1/V2 header, read with ABSOLUTE gets so the buffer's position
     * is untouched. Callers use it to size the destination map before [parseWithPrefixIndex]
     * populates it: a default-sized `LinkedHashMap` rehashes ~300k entries a dozen times, which
     * measured ~88 ms of a 280 ms Italian pack parse. Null when the header is not a supported
     * dictionary or the count is implausible.
     */
    fun peekWordCount(buffer: ByteBuffer): Int? {
        if (buffer.limit() < MIN_BINARY_DICT_BYTES) return null
        val magic = buffer.getInt(0)
        val version = buffer.getInt(4)
        val at = when {
            magic == MAGIC_V1 && version == VERSION_V1 -> 8
            magic == MAGIC_V2 && version == VERSION_V2 -> 12
            else -> return null
        }
        if (buffer.limit() < at + 4) return null
        val count = buffer.getInt(at)
        return count.takeIf { it in 0..tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader.MAX_WORD_COUNT }
    }

    /** [peekWordCount] for a stream: reads only the fixed-size header prefix. */
    fun peekWordCount(stream: java.io.InputStream): Int? {
        val head = ByteArray(MIN_BINARY_DICT_BYTES)
        var read = 0
        while (read < head.size) {
            val n = stream.read(head, read, head.size - read)
            if (n <= 0) break
            read += n
        }
        if (read < MIN_BINARY_DICT_BYTES) return null
        return peekWordCount(ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN))
    }

    /** V2 frequency of rank 0 (the most common word). */
    const val V2_TOP_FREQUENCY = 1_000_000

    /** V2 frequency lost per rank step: rank 255 → 5,500. */
    const val V2_FREQUENCY_PER_RANK = 3_900

    /** Prefix lengths indexed for V2 (V1 files carry their own pre-built index). */
    private const val V2_PREFIX_MAX_LENGTH = 3

    /**
     * Runtime frequency of a V2 rank (0 = most common, 255 = least):
     * `1 000 000 − rank · 3 900`, i.e. 1,000,000 … 5,500.
     */
    fun frequencyForRank(rank: Int): Int = V2_TOP_FREQUENCY - rank * V2_FREQUENCY_PER_RANK

    /** Outcome of [parseWithPrefixIndex]. */
    sealed class Result {
        /** Parsed; [language] is the V2 header's language code (null for V1). */
        data class Loaded(val formatVersion: Int, val language: String?, val wordCount: Int) : Result()

        /** Not a supported dictionary (bad magic or version); [reason] is for the log. */
        data class Rejected(val reason: String) : Result()
    }

    /**
     * Parse [buffer] (little-endian, positioned at 0) into [outDictionary] and
     * [outPrefixIndex], clearing both first on success of the header check.
     *
     * @throws java.io.IOException on a truncated/corrupt body (section offsets outside the buffer).
     */
    fun parseWithPrefixIndex(
        buffer: ByteBuffer,
        outDictionary: MutableMap<String, Int>,
        outPrefixIndex: MutableMap<String, MutableSet<String>>
    ): Result {
        val magic = buffer.int
        val isV1 = magic == MAGIC_V1
        val isV2 = magic == MAGIC_V2
        if (!isV1 && !isV2) {
            return Result.Rejected(String.format(
                "Invalid magic number: 0x%08X (expected V1=0x%08X or V2=0x%08X)", magic, MAGIC_V1, MAGIC_V2
            ))
        }
        val version = buffer.int
        if (isV1 && version != VERSION_V1) {
            return Result.Rejected("Unsupported V1 version: $version (expected $VERSION_V1)")
        }
        if (isV2 && version != VERSION_V2) {
            return Result.Rejected("Unsupported V2 version: $version (expected $VERSION_V2)")
        }

        outDictionary.clear()
        outPrefixIndex.clear()
        return if (isV1) {
            Result.Loaded(VERSION_V1, null, parseV1(buffer, outDictionary, outPrefixIndex))
        } else {
            val langBytes = ByteArray(4)
            buffer.get(langBytes)
            val language = String(langBytes, Charsets.UTF_8).trim('\u0000')
            Result.Loaded(VERSION_V2, language, parseV2(buffer, outDictionary, outPrefixIndex))
        }
    }

    /** V1 body: words, parallel uint32 frequencies, pre-built prefix index. Returns the word count. */
    private fun parseV1(
        buffer: ByteBuffer,
        outDictionary: MutableMap<String, Int>,
        outPrefixIndex: MutableMap<String, MutableSet<String>>
    ): Int {
        val wordCount = buffer.int
        val dictOffset = buffer.int
        val freqOffset = buffer.int
        val prefixOffset = buffer.int
        buffer.position(buffer.position() + 8) // Skip reserved bytes

        // Load dictionary words
        buffer.seekSection(dictOffset, "dictionary")
        val words = Array(wordCount) {
            checkDictionaryLoadInterrupted()
            val wordLen = buffer.short.toInt() and 0xFFFF // Unsigned short
            val wordBytes = ByteArray(wordLen)
            buffer.get(wordBytes)
            String(wordBytes, Charsets.UTF_8)
        }

        // Load frequencies
        buffer.seekSection(freqOffset, "frequency")
        for (i in 0 until wordCount) {
            checkDictionaryLoadInterrupted()
            outDictionary[words[i]] = buffer.int
        }

        // Load prefix index
        buffer.seekSection(prefixOffset, "prefix index")
        val prefixCount = buffer.int
        for (i in 0 until prefixCount) {
            checkDictionaryLoadInterrupted()
            val prefixLen = buffer.get().toInt() and 0xFF // Unsigned byte
            val prefixBytes = ByteArray(prefixLen)
            buffer.get(prefixBytes)
            val prefix = String(prefixBytes, Charsets.UTF_8)

            val matchCount = buffer.int
            // HashSet, not LinkedHashSet (mutableSetOf default): ~16 bytes/entry less.
            val matchingWords = HashSet<String>(matchCount)
            for (j in 0 until matchCount) {
                checkDictionaryLoadInterrupted()
                matchingWords.add(words[buffer.int])
            }
            outPrefixIndex[prefix] = matchingWords
        }
        return wordCount
    }

    /**
     * V2 body after the language code: canonical words with uint8 ranks, converted by
     * [frequencyForRank]; the 1–3 character prefix index is built here (V2 files carry none).
     * Returns the word count.
     */
    private fun parseV2(
        buffer: ByteBuffer,
        outDictionary: MutableMap<String, Int>,
        outPrefixIndex: MutableMap<String, MutableSet<String>>
    ): Int {
        val wordCount = buffer.int
        val canonicalOffset = buffer.int
        buffer.position(buffer.position() + 28) // Skip normalized/accent offsets + reserved

        buffer.seekSection(canonicalOffset, "canonical")
        // Reused decode buffer and a canonical prefix-string cache. The index holds only a few
        // thousand DISTINCT prefixes, but `substring(0, len)` used to allocate one string per
        // word per level (~900k for a 300k-word pack). The cache turns that into ~5k.
        var wordBytes = ByteArray(64)
        val prefixCache = HashMap<Int, String>(8192)
        val prefixChars = CharArray(V2_PREFIX_MAX_LENGTH)
        for (i in 0 until wordCount) {
            checkDictionaryLoadInterrupted()
            val wordLen = buffer.short.toInt() and 0xFFFF
            if (wordBytes.size < wordLen) wordBytes = ByteArray(wordLen)
            buffer.get(wordBytes, 0, wordLen)
            val word = String(wordBytes, 0, wordLen, Charsets.UTF_8)
            val rank = buffer.get().toInt() and 0xFF
            outDictionary[word] = frequencyForRank(rank)

            val maxPrefixLen = kotlin.math.min(V2_PREFIX_MAX_LENGTH, word.length)
            for (len in 1..maxPrefixLen) {
                val prefix = canonicalPrefix(word, len, prefixCache, prefixChars)
                outPrefixIndex.getOrPut(prefix) { HashSet() }.add(word)
            }
        }
        return wordCount
    }

    /**
     * `word.substring(0, len).lowercase()` without the per-call allocation: the result is
     * canonicalized through [cache] keyed by the lowercased characters. Latin-1 characters
     * (the shipped languages' letters, accents included) take the cache; anything wider falls
     * back to the allocating form, which is exact for every script.
     */
    private fun canonicalPrefix(
        word: String,
        len: Int,
        cache: HashMap<Int, String>,
        chars: CharArray,
    ): String {
        var key = len
        var i = 0
        while (i < len) {
            val c = word[i].lowercaseChar()
            if (c.code > 0xFF) return word.substring(0, len).lowercase()
            key = (key shl 8) or c.code
            i++
        }
        return cache.getOrPut(key) {
            for (j in 0 until len) chars[j] = word[j].lowercaseChar()
            String(chars, 0, len)
        }
    }
}

/**
 * Fast binary dictionary loader with pre-built prefix index.
 *
 * Loads dictionaries from optimized binary format (generated by
 * scripts/generate_binary_dict.py or scripts/build_dictionary.py)
 * instead of parsing JSON at runtime.
 *
 * Performance Benefits:
 * - No JSON parsing overhead (5-10x faster)
 * - Pre-built prefix index (no runtime computation)
 * - Direct byte buffer access (memory-efficient)
 * - Instant loading via memory mapping (future optimization)
 *
 * ## Binary Format V1 (Legacy):
 * Header (32 bytes):
 *   - Magic: b'DICT' (4 bytes)
 *   - Version: 1 (4 bytes)
 *   - Word count: uint32 (4 bytes)
 *   - Dict offset: uint32 (4 bytes)
 *   - Freq offset: uint32 (4 bytes)
 *   - Prefix offset: uint32 (4 bytes)
 *   - Reserved: 8 bytes
 *
 * Dictionary Section (sorted):
 *   - For each word:
 *     - Length: uint16 (2 bytes)
 *     - UTF-8 bytes
 *
 * Frequency Section (parallel):
 *   - For each word:
 *     - Frequency: uint32 (4 bytes)
 *
 * Prefix Index Section:
 *   - Prefix count: uint32 (4 bytes)
 *   - For each prefix:
 *     - Length: uint8 (1 byte)
 *     - UTF-8 bytes
 *     - Match count: uint32 (4 bytes)
 *     - Match indices: uint32[] (4 bytes each)
 *
 * ## Binary Format V2 (Multilanguage with Accent Support):
 * Header (48 bytes):
 *   - Magic: b'CKDT' (4 bytes) - CleverKeys Dict
 *   - Version: 2 (4 bytes)
 *   - Language: 4 bytes (e.g., "es\0\0")
 *   - Word count: uint32 (4 bytes)
 *   - Canonical offset: uint32 (4 bytes)
 *   - Normalized offset: uint32 (4 bytes)
 *   - Accent map offset: uint32 (4 bytes)
 *   - Reserved: 20 bytes
 *
 * Canonical Section:
 *   - For each word (wordCount entries):
 *     - Length: uint16 (2 bytes)
 *     - UTF-8 bytes (display form with accents)
 *     - Frequency rank: uint8 (0=most common, 255=least)
 *
 * Normalized Section:
 *   - Normalized word count: uint32 (4 bytes)
 *   - For each normalized word:
 *     - Length: uint16 (2 bytes)
 *     - UTF-8 bytes (accent-stripped lookup key)
 *
 * Accent Map Section:
 *   - For each normalized word (parallel to normalized section):
 *     - Canonical count: uint8 (how many canonical forms)
 *     - Canonical indices: uint32[] (indices into canonical section)
 *
 * @since v1.0.0 - V1 format
 * @since v1.2.0 - V2 format with accent normalization for multilanguage
 */
object BinaryDictionaryLoader {
    private const val TAG = "BinaryDictionaryLoader"
    private const val MAGIC_V1 = BinaryDictionaryParser.MAGIC_V1
    private const val MAGIC_V2 = BinaryDictionaryParser.MAGIC_V2
    private const val EXPECTED_VERSION = BinaryDictionaryParser.VERSION_V1
    private const val EXPECTED_VERSION_V2 = BinaryDictionaryParser.VERSION_V2
    private const val HEADER_SIZE = 32
    private const val HEADER_SIZE_V2 = 48  // Extended header for v2

    /**
     * Expected word count of a dictionary file/asset, for sizing the destination map before
     * parsing. Null when the source is missing or not a supported binary dictionary.
     */
    @JvmStatic
    fun peekWordCount(file: java.io.File): Int? = try {
        java.io.FileInputStream(file).use { BinaryDictionaryParser.peekWordCount(it) }
    } catch (e: java.io.IOException) {
        null
    }

    /**
     * [peekWordCount] for a bundled asset. Opens the asset for a header-only read; the full
     * load opens it again, so this costs one small extra read per dictionary load.
     */
    @JvmStatic
    fun peekWordCount(context: Context, filename: String): Int? = try {
        context.assets.open(filename).use { BinaryDictionaryParser.peekWordCount(it) }
    } catch (e: java.io.IOException) {
        null
    }

    /**
     * Map capacity for [wordCount] entries at the default 0.75 load factor, so population never
     * resizes. A non-positive count returns 0 (the map's own default).
     */
    @JvmStatic
    fun mapCapacityFor(wordCount: Int): Int =
        if (wordCount <= 0) 0 else wordCount + wordCount / 3 + 2

    /**
     * Load dictionary from binary format.
     *
     * Supports both V1 and V2 binary formats:
     * - V1: Magic "DICT", word+frequency pairs
     * - V2: Magic "CKDT", canonical words with frequency ranks (converted to frequencies)
     *
     * @param context Android context for asset access
     * @param filename Binary dictionary filename in assets
     * @return Dict mapping words to frequencies, or null if loading fails
     * @since v1.1.91 - Added V2 format support for multilanguage touch typing
     */
    @JvmStatic
    fun loadDictionary(context: Context, filename: String): Map<String, Int>? {
        // OPTIMIZATION v3 (perftodos3.md): Use android.os.Trace for system-level profiling
        android.os.Trace.beginSection("BinaryDictionaryLoader.loadDictionary")
        try {
            val startTime = System.currentTimeMillis()

            try {
                // Read the entire file into a byte buffer for fast access. Must be a read-fully
                // (see readBinaryAssetFully) — an available()-sized single read can truncate.
                val buffer = context.assets.open(filename).use { stream ->
                    readBinaryAssetFully(stream, filename, MIN_BINARY_DICT_BYTES)
                }

                // Parse header - check magic to determine format version
                val magic = buffer.int
                val isV1 = magic == MAGIC_V1
                val isV2 = magic == MAGIC_V2

                if (!isV1 && !isV2) {
                    Log.e(TAG, String.format("Invalid magic number: 0x%08X (expected V1=0x%08X or V2=0x%08X)",
                        magic, MAGIC_V1, MAGIC_V2))
                    return null
                }

                val version = buffer.int
                if (isV1 && version != EXPECTED_VERSION) {
                    Log.e(TAG, String.format("Unsupported V1 version: %d (expected %d)", version, EXPECTED_VERSION))
                    return null
                }
                if (isV2 && version != EXPECTED_VERSION_V2) {
                    Log.e(TAG, String.format("Unsupported V2 version: %d (expected %d)", version, EXPECTED_VERSION_V2))
                    return null
                }

                val dictionary = if (isV1) {
                    loadDictionaryV1(buffer)
                } else {
                    loadDictionaryV2(buffer)
                }

                val loadTime = System.currentTimeMillis() - startTime
                Log.i(TAG, String.format(
                    "Loaded %d words from binary dictionary (V%d) in %dms",
                    dictionary.size, if (isV1) 1 else 2, loadTime
                ))

                return dictionary
            } catch (e: IOException) {
                Log.e(TAG, "Failed to load binary dictionary: $filename", e)
                return null
            } catch (e: RuntimeException) {
                // A header-valid file with a corrupt body throws unchecked exceptions (buffer
                // underflow, an index out of range): the same failed load as a read error, not a
                // throw into the loader (review 2026-11-14). A cancelled load still propagates.
                if (e is java.util.concurrent.CancellationException) throw e
                Log.e(TAG, "Failed to load binary dictionary: $filename", e)
                return null
            }
        } finally {
            android.os.Trace.endSection()
        }
    }

    /**
     * Load V1 format dictionary (word + frequency pairs).
     */
    private fun loadDictionaryV1(buffer: ByteBuffer): Map<String, Int> {
        val wordCount = buffer.int
        val dictOffset = buffer.int
        val freqOffset = buffer.int
        val prefixOffset = buffer.int
        buffer.position(buffer.position() + 8) // Skip reserved bytes

        // Load dictionary words
        buffer.seekSection(dictOffset, "dictionary")
        val words = Array(wordCount) {
            checkDictionaryLoadInterrupted()
            val wordLen = buffer.short.toInt() and 0xFFFF // Unsigned short
            val wordBytes = ByteArray(wordLen)
            buffer.get(wordBytes)
            String(wordBytes, Charsets.UTF_8)
        }

        // Load frequencies
        buffer.seekSection(freqOffset, "frequency")
        val dictionary = mutableMapOf<String, Int>()
        for (i in 0 until wordCount) {
            checkDictionaryLoadInterrupted()
            val frequency = buffer.int
            dictionary[words[i]] = frequency
        }

        return dictionary
    }

    /**
     * Load V2 format dictionary (canonical words with frequency ranks).
     * Converts ranks (0-255) to frequencies for compatibility with WordPredictor.
     *
     * V2 rank 0 = most common, rank 255 = least common
     * Converted by [BinaryDictionaryParser.frequencyForRank]: freq = 1 000 000 − rank · 3 900,
     * i.e. 1,000,000 (rank 0) to 5,500 (rank 255)
     *
     * @since v1.1.91
     */
    private fun loadDictionaryV2(buffer: ByteBuffer): Map<String, Int> {
        // Read V2 header (magic+version already consumed)
        val langBytes = ByteArray(4)
        buffer.get(langBytes)
        val language = String(langBytes, Charsets.UTF_8).trim('\u0000')

        val wordCount = buffer.int
        val canonicalOffset = buffer.int
        val normalizedOffset = buffer.int
        val accentMapOffset = buffer.int
        buffer.position(buffer.position() + 20) // Skip reserved

        // Load canonical words with frequency ranks
        buffer.seekSection(canonicalOffset, "canonical")
        val dictionary = mutableMapOf<String, Int>()

        for (i in 0 until wordCount) {
            checkDictionaryLoadInterrupted()
            val wordLen = buffer.short.toInt() and 0xFFFF
            val wordBytes = ByteArray(wordLen)
            buffer.get(wordBytes)
            val word = String(wordBytes, Charsets.UTF_8)
            val rank = buffer.get().toInt() and 0xFF

            dictionary[word] = BinaryDictionaryParser.frequencyForRank(rank)
        }

        Log.d(TAG, "Loaded V2 dictionary for language '$language': $wordCount words")
        return dictionary
    }

    /**
     * Load dictionary and prefix index from binary format.
     *
     * This method loads both the word-to-frequency mapping and the prefix index.
     * - V1 format: Prefix index is pre-built in the file
     * - V2 format: Prefix index is built at runtime from loaded words
     *
     * @param context Android context for asset access
     * @param filename Binary dictionary filename in assets
     * @param outDictionary Map to populate with word-to-frequency mappings
     * @param outPrefixIndex Map to populate with prefix-to-words mappings
     * @return true if loading succeeded, false otherwise
     * @since v1.1.91 - Added V2 format support for multilanguage touch typing
     */
    @JvmStatic
    fun loadDictionaryWithPrefixIndex(
        context: Context,
        filename: String,
        outDictionary: MutableMap<String, Int>,
        outPrefixIndex: MutableMap<String, MutableSet<String>>
    ): Boolean {
        // OPTIMIZATION v3 (perftodos3.md): Use android.os.Trace for system-level profiling
        android.os.Trace.beginSection("BinaryDictionaryLoader.loadDictionaryWithPrefixIndex")
        try {
            val startTime = System.currentTimeMillis()

            try {
                // Read the entire file into a byte buffer for fast access. Must be a read-fully
                // (see readBinaryAssetFully) — an available()-sized single read can truncate.
                val buffer = context.assets.open(filename).use { stream ->
                    readBinaryAssetFully(stream, filename, MIN_BINARY_DICT_BYTES)
                }

                // Shared Android-free parse (BinaryDictionaryParser) — the same code the JVM
                // autocorrect harnesses load the shipped dictionary with.
                val loaded = when (val result = BinaryDictionaryParser.parseWithPrefixIndex(
                    buffer, outDictionary, outPrefixIndex
                )) {
                    is BinaryDictionaryParser.Result.Rejected -> {
                        Log.e(TAG, "${result.reason}: $filename")
                        return false
                    }
                    is BinaryDictionaryParser.Result.Loaded -> result
                }

                val loadTime = System.currentTimeMillis() - startTime
                Log.i(TAG, String.format(
                    "Loaded %d words + %d prefixes from binary dictionary (V%d%s) in %dms",
                    outDictionary.size, outPrefixIndex.size, loaded.formatVersion,
                    loaded.language?.let { ", '$it'" } ?: "", loadTime
                ))

                return true
            } catch (e: IOException) {
                Log.e(TAG, "Failed to load binary dictionary with prefix index: $filename", e)
                return false
            } catch (e: RuntimeException) {
                // A header-valid file with a corrupt body throws unchecked exceptions (buffer
                // underflow, an index out of range): the same failed load as a read error, not a
                // throw into the loader (review 2026-11-14). A cancelled load still propagates.
                if (e is java.util.concurrent.CancellationException) throw e
                Log.e(TAG, "Failed to load binary dictionary with prefix index: $filename", e)
                return false
            }
        } finally {
            android.os.Trace.endSection()
        }
    }

    /**
     * Load binary dictionary with prefix index from a File (for language packs).
     * v1.2.5: Added to support WordPredictor loading from installed language packs (issue #63 fix)
     *
     * @param file Dictionary file from language pack
     * @param outDictionary Output map for word -> frequency
     * @param outPrefixIndex Output map for prefix -> words
     * @return true if loaded successfully
     */
    fun loadDictionaryWithPrefixIndexFromFile(
        file: java.io.File,
        outDictionary: MutableMap<String, Int>,
        outPrefixIndex: MutableMap<String, MutableSet<String>>
    ): Boolean {
        android.os.Trace.beginSection("BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile")
        try {
            val startTime = System.currentTimeMillis()

            try {
                // file.length() sizes the buffer correctly, but a single channel.read() may still
                // return short; readBinaryAssetFully loops to EOF and fails loudly if truncated.
                val buffer = java.io.FileInputStream(file).use { stream ->
                    readBinaryAssetFully(stream, file.name, MIN_BINARY_DICT_BYTES)
                }

                when (val result = BinaryDictionaryParser.parseWithPrefixIndex(
                    buffer, outDictionary, outPrefixIndex
                )) {
                    is BinaryDictionaryParser.Result.Rejected -> {
                        Log.e(TAG, "${result.reason} (language pack ${file.name})")
                        return false
                    }
                    is BinaryDictionaryParser.Result.Loaded -> Unit
                }

                val loadTime = System.currentTimeMillis() - startTime
                Log.i(TAG, "Loaded ${outDictionary.size} words from language pack ${file.name} in ${loadTime}ms")

                return true
            } catch (e: IOException) {
                Log.e(TAG, "Failed to load dictionary from language pack: ${file.absolutePath}", e)
                return false
            } catch (e: RuntimeException) {
                // A header-valid file with a corrupt body throws unchecked exceptions (buffer
                // underflow, an index out of range): the same failed load as a read error, not a
                // throw into the loader (review 2026-11-14). A cancelled load still propagates.
                if (e is java.util.concurrent.CancellationException) throw e
                Log.e(TAG, "Failed to load dictionary from language pack: ${file.absolutePath}", e)
                return false
            }
        } finally {
            android.os.Trace.endSection()
        }
    }

    /**
     * Estimate JSON loading time for performance comparison.
     * Based on observed ~300ms for 50k words.
     */
    private fun estimateJsonLoadTime(wordCount: Int): Long {
        return (wordCount / 50000.0 * 300).toLong()
    }

    /**
     * Estimate JSON + prefix index building time for performance comparison.
     * Based on observed ~500ms total for 50k words.
     */
    private fun estimateJsonWithIndexLoadTime(wordCount: Int): Long {
        return (wordCount / 50000.0 * 500).toLong()
    }

    /**
     * Load dictionary into NormalizedPrefixIndex with accent support.
     *
     * Supports both V1 and V2 binary formats:
     * - V1: Words loaded as-is, no accent mapping
     * - V2: Full accent normalization with canonical/normalized separation
     *
     * For V1 format, words are normalized at load time and stored with
     * frequency converted to rank (0-255).
     *
     * @param context Android context for asset access
     * @param filename Binary dictionary filename in assets
     * @param outIndex NormalizedPrefixIndex to populate
     * @return true if loading succeeded, false otherwise
     */
    @JvmStatic
    fun loadIntoNormalizedIndex(
        context: Context,
        filename: String,
        outIndex: NormalizedPrefixIndex
    ): Boolean {
        android.os.Trace.beginSection("BinaryDictionaryLoader.loadIntoNormalizedIndex")
        try {
            val startTime = System.currentTimeMillis()

            try {
                // Read-fully; an available()-sized single read can truncate silently.
                val buffer = context.assets.open(filename).use { stream ->
                    readBinaryAssetFully(stream, filename, MIN_BINARY_DICT_BYTES)
                }

                // Check magic number to determine format version
                val magic = buffer.int
                val isV2 = magic == MAGIC_V2
                val isV1 = magic == MAGIC_V1

                if (!isV1 && !isV2) {
                    Log.e(TAG, String.format("Invalid magic number: 0x%08X", magic))
                    return false
                }

                val version = buffer.int
                if (isV1 && version != EXPECTED_VERSION) {
                    Log.e(TAG, "Unsupported V1 version: $version")
                    return false
                }
                if (isV2 && version != EXPECTED_VERSION_V2) {
                    Log.e(TAG, "Unsupported V2 version: $version")
                    return false
                }

                outIndex.clear()

                if (isV1) {
                    // Load V1 format and convert to normalized index
                    loadV1IntoNormalizedIndex(buffer, outIndex)
                } else {
                    // Load V2 format with native accent support
                    loadV2IntoNormalizedIndex(buffer, outIndex)
                }

                val loadTime = System.currentTimeMillis() - startTime
                Log.i(TAG, "Loaded ${outIndex.size()} words (${outIndex.normalizedCount()} normalized) " +
                        "into NormalizedPrefixIndex in ${loadTime}ms")

                return true
            } catch (e: IOException) {
                Log.e(TAG, "Failed to load dictionary into NormalizedPrefixIndex: $filename", e)
                return false
            } catch (e: RuntimeException) {
                // A header-valid file with a corrupt body throws unchecked exceptions (buffer
                // underflow, an index out of range): the same failed load as a read error, not a
                // throw into the loader (review 2026-11-14). A cancelled load still propagates.
                if (e is java.util.concurrent.CancellationException) throw e
                Log.e(TAG, "Failed to load dictionary into NormalizedPrefixIndex: $filename", e)
                return false
            }
        } finally {
            android.os.Trace.endSection()
        }
    }

    /**
     * Load V2 binary dictionary from a file path into NormalizedPrefixIndex.
     * Used for loading language packs from internal storage.
     *
     * @param file Binary dictionary file
     * @param outIndex NormalizedPrefixIndex to populate
     * @return true if loading succeeded, false otherwise
     */
    @JvmStatic
    fun loadIntoNormalizedIndexFromFile(
        file: java.io.File,
        outIndex: NormalizedPrefixIndex
    ): Boolean {
        android.os.Trace.beginSection("BinaryDictionaryLoader.loadFromFile")
        try {
            val startTime = System.currentTimeMillis()

            try {
                // file.length() sizes the buffer correctly, but a single channel.read() may still
                // return short; readBinaryAssetFully loops to EOF and fails loudly if truncated.
                val buffer = java.io.FileInputStream(file).use { stream ->
                    readBinaryAssetFully(stream, file.name, MIN_BINARY_DICT_BYTES)
                }

                // Check magic number - only V2 format supported for language packs
                val magic = buffer.int
                if (magic != MAGIC_V2) {
                    Log.e(TAG, String.format("Invalid magic number for language pack: 0x%08X", magic))
                    return false
                }

                val version = buffer.int
                if (version != EXPECTED_VERSION_V2) {
                    Log.e(TAG, "Unsupported V2 version: $version")
                    return false
                }

                outIndex.clear()
                loadV2IntoNormalizedIndex(buffer, outIndex)

                val elapsed = System.currentTimeMillis() - startTime
                Log.i(TAG, "Loaded ${outIndex.size()} entries from ${file.name} in ${elapsed}ms")
                return true
            } catch (e: IOException) {
                Log.e(TAG, "Failed to load dictionary from file: ${file.absolutePath}", e)
                return false
            } catch (e: RuntimeException) {
                // A header-valid file with a corrupt body throws unchecked exceptions (buffer
                // underflow, an index out of range): the same failed load as a read error, not a
                // throw into the loader (review 2026-11-14). A cancelled load still propagates.
                if (e is java.util.concurrent.CancellationException) throw e
                Log.e(TAG, "Failed to load dictionary from file: ${file.absolutePath}", e)
                return false
            }
        } finally {
            android.os.Trace.endSection()
        }
    }

    /**
     * Load V1 binary format into NormalizedPrefixIndex.
     * Converts raw frequencies to ranks (0-255).
     */
    private fun loadV1IntoNormalizedIndex(buffer: ByteBuffer, outIndex: NormalizedPrefixIndex) {
        val wordCount = buffer.int
        val dictOffset = buffer.int
        val freqOffset = buffer.int
        buffer.position(buffer.position() + 12) // Skip prefix offset + reserved

        // Load dictionary words
        buffer.seekSection(dictOffset, "dictionary")
        val words = Array(wordCount) {
            checkDictionaryLoadInterrupted()
            val wordLen = buffer.short.toInt() and 0xFFFF
            val wordBytes = ByteArray(wordLen)
            buffer.get(wordBytes)
            String(wordBytes, Charsets.UTF_8)
        }

        // Load frequencies and find max for rank conversion
        buffer.seekSection(freqOffset, "frequency")
        val frequencies = IntArray(wordCount)
        var maxFreq = 1
        for (i in 0 until wordCount) {
            checkDictionaryLoadInterrupted()
            frequencies[i] = buffer.int
            if (frequencies[i] > maxFreq) maxFreq = frequencies[i]
        }

        // Convert frequency to rank (0 = most frequent, 255 = least)
        // Use log scale for better distribution
        val logMax = kotlin.math.ln(maxFreq.toDouble() + 1)
        for (i in 0 until wordCount) {
            checkDictionaryLoadInterrupted()
            val logFreq = kotlin.math.ln(frequencies[i].toDouble() + 1)
            val rank = ((1.0 - logFreq / logMax) * 255).toInt().coerceIn(0, 255)
            outIndex.addWord(words[i], rank)
        }
    }

    /**
     * Load V2 binary format into NormalizedPrefixIndex.
     *
     * V2 Format Header (48 bytes):
     *   - Magic: "CKDT" (4 bytes)
     *   - Version: 2 (4 bytes)
     *   - Language: 4 bytes (e.g., "es\0\0")
     *   - Word count: uint32 (4 bytes)
     *   - Canonical offset: uint32 (4 bytes)
     *   - Normalized offset: uint32 (4 bytes)
     *   - Accent map offset: uint32 (4 bytes)
     *   - Reserved: 20 bytes
     *
     * Canonical Section:
     *   - For each word:
     *     - Length: uint16
     *     - UTF-8 bytes
     *     - Frequency rank: uint8 (0-255)
     *
     * Normalized Section:
     *   - Normalized word count: uint32
     *   - For each normalized word:
     *     - Length: uint16
     *     - UTF-8 bytes
     *
     * Accent Map Section:
     *   - For each normalized word (parallel to normalized section):
     *     - Canonical count: uint8
     *     - Canonical indices: uint32[]
     */
    private fun loadV2IntoNormalizedIndex(buffer: ByteBuffer, outIndex: NormalizedPrefixIndex) {
        // Read V2 header (version already read by caller)
        val langBytes = ByteArray(4)
        buffer.get(langBytes)
        val language = String(langBytes, Charsets.UTF_8).trim('\u0000')

        val wordCount = buffer.int
        val canonicalOffset = buffer.int
        val normalizedOffset = buffer.int
        val accentMapOffset = buffer.int
        buffer.position(buffer.position() + 20) // Skip reserved

        // Load canonical words with frequency ranks
        buffer.seekSection(canonicalOffset, "canonical")
        val canonicals = Array(wordCount) { "" }
        val ranks = IntArray(wordCount)

        for (i in 0 until wordCount) {
            checkDictionaryLoadInterrupted()
            val wordLen = buffer.short.toInt() and 0xFFFF
            val wordBytes = ByteArray(wordLen)
            buffer.get(wordBytes)
            canonicals[i] = String(wordBytes, Charsets.UTF_8)
            ranks[i] = buffer.get().toInt() and 0xFF
        }

        // Load normalized words
        buffer.seekSection(normalizedOffset, "normalized")
        val normalizedCount = buffer.int
        // A forged secondary count must not bypass the canonical-header budget.
        if (normalizedCount !in 0..wordCount || normalizedCount > buffer.remaining() / 2) {
            throw IOException("Invalid normalized dictionary count $normalizedCount")
        }
        val normalizeds = Array(normalizedCount) { "" }

        for (i in 0 until normalizedCount) {
            checkDictionaryLoadInterrupted()
            val wordLen = buffer.short.toInt() and 0xFFFF
            val wordBytes = ByteArray(wordLen)
            buffer.get(wordBytes)
            normalizeds[i] = String(wordBytes, Charsets.UTF_8)
        }

        // Load accent map and populate index
        buffer.seekSection(accentMapOffset, "accent map")
        for (i in 0 until normalizedCount) {
            checkDictionaryLoadInterrupted()
            val canonicalCount = buffer.get().toInt() and 0xFF
            for (j in 0 until canonicalCount) {
                checkDictionaryLoadInterrupted()
                val canonicalIdx = buffer.int
                if (canonicalIdx < wordCount) {
                    outIndex.addWord(canonicals[canonicalIdx], ranks[canonicalIdx])
                }
            }
        }

        Log.d(TAG, "Loaded V2 dictionary: language=$language, " +
                "$wordCount canonical words, $normalizedCount normalized forms")
    }

    /**
     * Check if a binary dictionary file exists in assets.
     *
     * @param context Android context for asset access
     * @param filename Binary dictionary filename in assets
     * @return true if file exists, false otherwise
     */
    @JvmStatic
    fun exists(context: Context, filename: String): Boolean {
        return try {
            val inputStream = context.assets.open(filename)
            inputStream.close()
            true
        } catch (e: IOException) {
            false
        }
    }
}
