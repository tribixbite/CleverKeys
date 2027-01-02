package tribixbite.cleverkeys.stt.transducer

/**
 * The token table of a transducer pack (`tokens.txt`, the k2/sherpa-onnx format): one
 * `piece id` pair per line, ids dense from 0, id 0 the blank. Pieces are SentencePiece units in
 * which `▁` (U+2581) starts a word.
 *
 * Pure (`TransducerTextTest`). The file is pack input, so [parse] bounds what it accepts.
 */
class TokenTable private constructor(private val pieces: Array<String>) {

    val size: Int get() = pieces.size

    /** The piece of [id], or null when the id is outside the table. */
    fun piece(id: Int): String? = pieces.getOrNull(id)

    /** The id of the first token spelled exactly [piece], or -1. */
    fun idOf(piece: String): Int = pieces.indexOf(piece)

    /**
     * The text of [ids] as sherpa-onnx builds it: the pieces joined, `▁` turned into a space.
     * Ids outside the table are skipped. Nothing is trimmed or collapsed here; [InlineMarks] and
     * the caller's word split do that.
     */
    fun decode(ids: IntArray): String {
        val out = StringBuilder(ids.size * 4)
        for (id in ids) out.append(pieces.getOrNull(id) ?: continue)
        return out.toString().replace(WORD_START, ' ')
    }

    /**
     * [decode] without the special pieces, those spelled `<…>` ([isSpecial]): the TinyASR tables
     * hold dozens (`<sos/eos>`, `<unk>`, `<reserved23>`, `<pad>`, `<s>`, `<dup:de:,>`), their
     * search keeps whatever id wins, and none of them is something a person said.
     *
     * A guard, not a correction of anything seen: no such piece appeared in 80 Spanish and German
     * Common Voice clips through the reference decode, and the German model writes its punctuation
     * with the plain pieces `,` and `.`, not their `<dup:de:…>` copies. The ids stay in the
     * search's history, as in the reference; only the text leaves them out.
     */
    fun decodeWithoutSpecials(ids: IntArray): String =
        decode(ids.filter { id -> pieces.getOrNull(id)?.let(::isSpecial) != true }.toIntArray())

    companion object {
        private const val WORD_START = '\u2581'

        /** A whole piece in angle brackets with something between them; `<`, `>` and `<>` are text. */
        private fun isSpecial(piece: String): Boolean = piece.length >= 3 && piece.startsWith('<') && piece.endsWith('>')

        /** Largest vocabulary accepted (Peel Listen 1: 500; the TinyASR exports: 2,080 to 7,200). */
        const val MAX_TOKENS = 1 shl 16

        /** Largest `tokens.txt` read into memory (Peel Listen 1: 5 kB). */
        const val MAX_FILE_BYTES = 4L * 1024 * 1024

        /** Longest piece accepted, in UTF-16 units. */
        private const val MAX_PIECE_LENGTH = 256

        /**
         * Parse the text of a `tokens.txt`. Each non-empty line is a piece, one space, and its
         * id; the piece itself may hold spaces, so the id is what follows the LAST space.
         *
         * @throws IllegalArgumentException for a malformed line, an id given twice, ids that
         *   are not exactly `0 until n`, or a table over [MAX_TOKENS].
         */
        fun parse(text: String): TokenTable {
            val byId = HashMap<Int, String>()
            for (line in text.lineSequence()) {
                if (line.isEmpty()) continue
                val cut = line.lastIndexOf(' ')
                require(cut > 0 && cut < line.length - 1) { "token line without an id" }
                val id = line.substring(cut + 1).toIntOrNull()
                require(id != null && id in 0 until MAX_TOKENS) { "token id out of range" }
                val piece = line.substring(0, cut)
                require(piece.length <= MAX_PIECE_LENGTH) { "token $id is ${piece.length} characters long" }
                require(byId.put(id, piece) == null) { "token id $id given twice" }
            }
            require(byId.isNotEmpty()) { "empty token table" }
            require(byId.size <= MAX_TOKENS) { "more than $MAX_TOKENS tokens" }
            return TokenTable(Array(byId.size) { byId[it] ?: throw IllegalArgumentException("token id $it is missing") })
        }
    }
}

/**
 * Rewrites the inline marks some transducers emit in place of capitals and punctuation into
 * ordinary text.
 *
 * Peel Listen 1 writes lower-case words followed by marks: `hey <cap> peel <cap> <,>` is
 * "Hey Peel,". This is a port of `_tidy` in that model's `peel_listen.py` (Apache-2.0):
 * `<cap>` capitalises the first lower-case ASCII letter of the word before it, `<upp>`
 * upper-cases that word, `<.>`, `<,>` and `<?>` append their character to it, and `<unk>` is
 * dropped. A mark with no word before it is dropped. Words come out separated by one space.
 *
 * Pure (`TransducerTextTest`).
 */
object InlineMarks {

    private val MARK = Regex("<[^<> ]+>")
    private val WHITESPACE = Regex("\\s+")
    private val PUNCTUATION = mapOf("<.>" to '.', "<,>" to ',', "<?>" to '?')
    private const val CAPITAL = "<cap>"
    private const val UPPER = "<upp>"
    private const val UNKNOWN = "<unk>"

    /** [text] (pieces already joined, see [TokenTable.decode]) with its marks applied. */
    fun apply(text: String): String {
        val out = ArrayList<String>()
        for (w in MARK.replace(text) { " ${it.value} " }.split(WHITESPACE)) {
            if (w.isEmpty()) continue
            when {
                w == CAPITAL -> if (out.isNotEmpty()) out[out.lastIndex] = capitalise(out.last())
                w == UPPER -> if (out.isNotEmpty()) out[out.lastIndex] = upper(out.last())
                w in PUNCTUATION -> if (out.isNotEmpty()) out[out.lastIndex] = out.last() + PUNCTUATION.getValue(w)
                w == UNKNOWN -> Unit
                else -> out += w
            }
        }
        return out.joinToString(" ")
    }

    /** The first `a`–`z` of [word] in upper case ("'tis" → "'Tis"); the rest untouched. */
    private fun capitalise(word: String): String {
        val i = word.indexOfFirst { it in 'a'..'z' }
        return if (i < 0) word else word.substring(0, i) + word[i].uppercaseChar() + word.substring(i + 1)
    }

    /** Locale-independent upper case: the reference is Python's `str.upper()`. */
    private fun upper(word: String): String = word.uppercase(java.util.Locale.ROOT)
}
