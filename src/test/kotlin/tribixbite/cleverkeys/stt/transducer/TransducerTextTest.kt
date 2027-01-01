package tribixbite.cleverkeys.stt.transducer

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/** [TokenTable] and [InlineMarks] (pure). The mark cases follow `_tidy` in Peel's `peel_listen.py`. */
class TransducerTextTest {

    private val table = TokenTable.parse(
        listOf("<blk> 0", "<sos/eos> 1", "<.> 2", "<,> 3", "<?> 4", "<cap> 5", "<upp> 6", "<unk> 7", "▁hey 8", "▁pe 9", "el 10", "▁i 11", "'m 12")
            .joinToString("\n", postfix = "\n")
    )

    @Test
    fun tokensDecodeAsSherpaOnnxJoinsThem() {
        assertThat(table.size).isEqualTo(13)
        assertThat(table.piece(9)).isEqualTo("▁pe")
        assertThat(table.piece(13)).isNull()
        assertThat(table.piece(-1)).isNull()
        assertThat(table.idOf("<unk>")).isEqualTo(7)
        assertThat(table.idOf("<nope>")).isEqualTo(-1)
        assertThat(table.decode(intArrayOf(8, 5, 9, 10, 5, 3))).isEqualTo(" hey<cap> peel<cap><,>")
        // An id outside the table is skipped, not a crash.
        assertThat(table.decode(intArrayOf(8, 99, -3, 9, 10))).isEqualTo(" hey peel")
        assertThat(table.decode(IntArray(0))).isEmpty()
    }

    @Test
    fun specialPiecesAreLeftOutOfTinyAsrText() {
        // Spelled as in the German and Korean exports' tables.
        val pieces = listOf(
            "<blk>", "<sos/eos>", "<unk>", "▁", ",", "▁Haus", "<reserved23>", "<pad>", "<s>", "</s>", "<dup:de:<unk>>", "<dup:de:,>",
            "<dup:de:▁>", "<", ">", "<>", "a<b>", "<b>c",
        )
        val t = TokenTable.parse(pieces.withIndex().joinToString("\n") { (id, piece) -> "$piece $id" })
        val text = t.decodeWithoutSpecials(IntArray(pieces.size) { it })
        // Only whole `<…>` pieces go: a lone bracket, `<>` and brackets inside a piece are text.
        assertThat(text).isEqualTo(" , Haus<><>a<b><b>c")
        assertThat(t.decodeWithoutSpecials(intArrayOf(5, 2, 4, 99))).isEqualTo(" Haus,")
        // The other path still shows them: Peel's marks are such pieces.
        assertThat(t.decode(intArrayOf(5, 2, 4))).isEqualTo(" Haus<unk>,")
    }

    @Test
    fun aPieceMayHoldASpaceAndWindowsLineEndsAreNotPartOfTheId() {
        val t = TokenTable.parse("<blk> 0\na b 1\n")
        assertThat(t.piece(1)).isEqualTo("a b")
        // A file saved with Windows line ends parses the same: the "\r" is not part of the id.
        val crlf = TokenTable.parse("<blk> 0\r\nx 1\r\n")
        assertThat(crlf.size).isEqualTo(2)
        assertThat(crlf.piece(1)).isEqualTo("x")
    }

    @Test
    fun malformedTablesAreRefused() {
        for (bad in listOf("", "\n\n", "<blk>\n", "<blk> zero\n", "<blk> 0\nx 0\n", "<blk> 0\nx 2\n", "x 1\n", "<blk> -1\n", " 0\n", "<blk> 0\nx 70000\n", "${"p".repeat(300)} 0\n")) {
            assertThrows("\"${bad.take(20)}\"", IllegalArgumentException::class.java) { TokenTable.parse(bad) }
        }
    }

    @Test
    fun marksBecomeCapitalsAndPunctuation() {
        assertThat(InlineMarks.apply("hey <cap> peel <cap> <,>")).isEqualTo("Hey Peel,")
        assertThat(InlineMarks.apply(" hey<cap> peel<cap><,> how are you<?>")).isEqualTo("Hey Peel, how are you?")
        assertThat(InlineMarks.apply("nasa <upp> said so <.>")).isEqualTo("NASA said so.")
        assertThat(InlineMarks.apply("'tis <cap> fine")).isEqualTo("'Tis fine")
        assertThat(InlineMarks.apply("i'm <cap> here <.> <?>")).isEqualTo("I'm here.?")
    }

    @Test
    fun marksWithNothingBeforeThemAndUnknownsAreDropped() {
        assertThat(InlineMarks.apply("<cap> <.> <upp> hello")).isEqualTo("hello")
        assertThat(InlineMarks.apply("hello <unk> there")).isEqualTo("hello there")
        assertThat(InlineMarks.apply("")).isEmpty()
        assertThat(InlineMarks.apply("   ")).isEmpty()
        assertThat(InlineMarks.apply("<cap>")).isEmpty()
    }

    @Test
    fun aWordWithNoLowerCaseLetterIsLeftAlone() {
        assertThat(InlineMarks.apply("42 <cap> x")).isEqualTo("42 x")
        assertThat(InlineMarks.apply("Hey <cap>")).isEqualTo("HEy")
        // An unknown angle-bracket token is kept as a word, as the reference does.
        assertThat(InlineMarks.apply("a <foo> b")).isEqualTo("a <foo> b")
    }

    @Test
    fun tableAndMarksTogetherGiveTheTypedText() {
        assertThat(InlineMarks.apply(table.decode(intArrayOf(11, 12, 5, 8, 2)))).isEqualTo("I'm hey.")
    }
}
