package tribixbite.cleverkeys.autocorrect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * r47 Pixel (2026-12-01): French-only `IVe` + space committed `Vie`. An upper-case Roman numeral
 * or Roman ordinal is typed on purpose; [SpaceCommitResolver] leaves it as typed.
 */
class RomanNumeralWordTest {

    @Test
    fun romanOrdinalsAndNumeralsMatch() {
        for (w in listOf("IVe", "XIXe", "Ier", "Ire", "IIe", "XXIe", "IVème", "IVeme", "IIde", "IInd", "IVth", "XXIst", "XIX", "XIV", "MMXXVI", "IV", "CM"))
            assertTrue(w, RomanNumeralWord.matches(w))
    }

    @Test
    fun wordsAndNonNumeralsDoNotMatch() {
        for (w in listOf("I", "V", "X", "Ie2", "ive", "Ive", "Vie", "vie", "iv", "Xix", "IIII", "VV", "IC", "XM", "IVx", "IVes", "NT", "THE", "TEH", "Teh", "IVE", ""))
            assertFalse(w, RomanNumeralWord.matches(w))
    }

    /**
     * Pre-tag audit P2 (2026-12-02): one capital plus an ordinal tail matched, so auto-capitalised
     * sentence-start typos were never corrected. A one-letter head is only a French ordinal.
     */
    @Test
    fun oneCapitalPlusAnOrdinalTailIsNotANumeral() {
        for (w in listOf("Mst", "Lst", "Cst", "Lrd", "Mde", "Cde", "Ver", "Ith", "Ist", "Vth", "Xth", "Ind", "Ide", "Cnd"))
            assertFalse(w, RomanNumeralWord.matches(w))
    }

    /** A one-capital French ordinal is kept only while French is active; r48's forms stay kept. */
    @Test
    fun oneCapitalFrenchOrdinalsNeedFrench() {
        val fr = setOf("fr")
        val enFr = linkedSetOf("en", "fr")
        val en = setOf("en")
        for (w in listOf("Ier", "Ire", "Ière", "Ve", "Vème", "Xe")) {
            assertTrue("fr $w", RomanNumeralWord.matches(w, fr))
            assertTrue("en+fr $w", RomanNumeralWord.matches(w, enFr))
            assertFalse("en $w", RomanNumeralWord.matches(w, en))
        }
        for (w in listOf("Ver", "Mde", "Le", "Ce", "De", "Me", "Ie", "Iere2"))
            assertFalse("fr $w", RomanNumeralWord.matches(w, fr))
        // r48: two or more capitals are kept in every language.
        for (w in listOf("IVe", "XIXe", "XIX", "IIe", "IVth", "XXIst", "LIV"))
            for (langs in listOf(fr, en, enFr)) assertTrue("$langs $w", RomanNumeralWord.matches(w, langs))
    }

    private fun resolve(typed: String, correction: String) = SpaceCommitResolver.resolve(
        typed = typed, autocorrectEnabled = true, inTerminal = false, stemUnmerged = false, resumed = false,
        capitalizeI = { it }, isKnownContraction = { false }, isNonProse = { false }, autoCorrect = { correction },
    )

    /**
     * r47 Saga .83: `NT` + space became `NE` (fr, it), `MT` (pt), `NY` (es), `N'T` (en). A two-letter
     * capitals word is an acronym ([TwoLetterAcronym]); three letters are still corrected.
     */
    @Test
    fun spaceLeavesATwoLetterAcronymAsTyped() {
        for ((typed, correction) in listOf("NT" to "ne", "NT" to "n't", "TV" to "to", "UK" to "us"))
            assertEquals(SpaceCommit(SpaceCommit.Kind.KEEP, typed), resolve(typed, correction))
        for (w in listOf("Nt", "nt", "N", "N1", "NTS")) assertFalse(w, TwoLetterAcronym.matches(w))
        assertEquals("THE", resolve("TEH", "the").commit)
    }

    @Test
    fun spaceLeavesARomanOrdinalAsTyped() {
        assertEquals(SpaceCommit(SpaceCommit.Kind.KEEP, "IVe"), resolve("IVe", "vie"))
        assertEquals(SpaceCommit(SpaceCommit.Kind.KEEP, "XIX"), resolve("XIX", "six"))
        // Pre-tag audit P2: a sentence-start typo with one capital is corrected.
        assertEquals(SpaceCommit(SpaceCommit.Kind.AUTOCORRECT, "Led"), resolve("Lrd", "led"))
        assertEquals(SpaceCommit(SpaceCommit.Kind.AUTOCORRECT, "Very"), resolve("Ver", "very"))
        // Ordinary capitals are still corrected.
        assertEquals(SpaceCommit.Kind.AUTOCORRECT, resolve("TEH", "the").kind)
        assertEquals("THE", resolve("TEH", "the").commit)
    }
}
