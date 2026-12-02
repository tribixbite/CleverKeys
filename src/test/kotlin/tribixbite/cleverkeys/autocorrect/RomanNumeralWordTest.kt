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
        // Ordinary capitals are still corrected.
        assertEquals(SpaceCommit.Kind.AUTOCORRECT, resolve("TEH", "the").kind)
        assertEquals("THE", resolve("TEH", "the").commit)
    }
}
