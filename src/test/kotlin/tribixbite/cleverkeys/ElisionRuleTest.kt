package tribixbite.cleverkeys

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Audit A.4 (2026-11-30): [ElisionRule]'s parse — the closed clitic sets, one apostrophe (`'` or
 * `’`, kept as typed), a letters-only remainder that begins with a vowel, `y` or `h`. Pure JVM.
 */
class ElisionRuleTest {

    @Test
    fun frenchElisionsSplitAtTheirApostrophe() {
        assertEquals(ElisionRule.Parts("l'", "l", "école"), ElisionRule.split("l'école", "fr"))
        assertEquals(ElisionRule.Parts("qu'", "qu", "à"), ElisionRule.split("qu'à", "fr"))
        assertEquals(ElisionRule.Parts("L’", "l", "œil"), ElisionRule.split("L’œil", "fr"))
        assertEquals(ElisionRule.Parts("s'", "s", "y"), ElisionRule.split("s'y", "fr"))
        assertEquals(ElisionRule.Parts("jusqu'", "jusqu", "ici"), ElisionRule.split("jusqu'ici", "fr"))
        assertEquals(ElisionRule.Parts("l'", "l", "homme"), ElisionRule.split("l'homme", "fr"))
    }

    @Test
    fun italianElisionsUseTheirOwnClitics() {
        assertEquals(ElisionRule.Parts("dell'", "dell", "anno"), ElisionRule.split("dell'anno", "it"))
        assertEquals(ElisionRule.Parts("un'", "un", "altra"), ElisionRule.split("un'altra", "it"))
        assertEquals(ElisionRule.Parts("c'", "c", "è"), ElisionRule.split("c'è", "it"))
        assertNull("dell' is not French", ElisionRule.split("dell'anno", "fr"))
        assertNull("qu' is not Italian", ElisionRule.split("qu'à", "it"))
    }

    @Test
    fun otherShapesAreNotElisions() {
        assertNull("English contraction", ElisionRule.split("don't", "fr"))
        assertNull("consonant after the clitic", ElisionRule.split("l'table", "fr"))
        assertNull("two apostrophes", ElisionRule.split("l'a'i", "fr"))
        assertNull("nothing after the apostrophe", ElisionRule.split("l'", "fr"))
        assertNull("no clitic", ElisionRule.split("'est", "fr"))
        assertNull("digit in the remainder", ElisionRule.split("l'a2", "fr"))
        assertNull("language without the rule", ElisionRule.split("l'acqua", "es"))
        assertNull("no apostrophe", ElisionRule.split("lecole", "fr"))
    }
}
