package tribixbite.cleverkeys

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import tribixbite.cleverkeys.langpack.LanguagePacksChangedPlan
import tribixbite.cleverkeys.langpack.PrimaryPackStamp

/**
 * `CleverKeysService.onLanguagePacksChanged`: the refresh re-resolves the active languages
 * ([LayoutLanguageBinding.resolve], as `Config.recomputeActiveLanguages` calls it), then
 * [LanguagePacksChangedPlan] decides what to reload. The service cannot be constructed in a JVM
 * test, so the decision is driven here through the same two steps (pre-tag coverage audit
 * 2026-12-02).
 */
class LanguagePacksChangedTest {

    private var installed = setOf("en")

    /** The active secondary the refresh resolves for a stored `de` secondary under primary `en`. */
    private fun resolvedSecondary(): String? = LayoutLanguageBinding.resolve(
        bindings = listOf(null),
        currentIndex = 0,
        userPrimary = "en",
        multilangEnabled = true,
        userSecondary = "de",
        isAvailable = { it in installed },
    ).secondary

    private val enPack = PrimaryPackStamp.of("en", "/packs/en.bin", 100, 1)

    @Test
    fun aStoredSecondaryWhosePackAppearsBecomesActiveAndIsLoadedByTheRefreshNotReloadedHere() {
        val before = resolvedSecondary()
        assertNull("no pack yet: the stored secondary is not active", before)
        installed = setOf("en", "de")
        val after = resolvedSecondary()
        assertNotNull("the refreshed active secondary is the stored one", after)
        assertEquals("de", after)

        val plan = LanguagePacksChangedPlan.plan(before, after, "en", enPack, enPack)
        assertNull("a resolution change: ActiveLanguageSync loads it, not a second reload", plan.reloadSecondary)
        assertNull("the primary's pack did not change", plan.reloadPrimary)
    }

    @Test
    fun aPackReimportedForTheActiveSecondaryReloadsItHere() {
        installed = setOf("en", "de")
        val before = resolvedSecondary()
        val after = resolvedSecondary()
        val plan = LanguagePacksChangedPlan.plan(before, after, "en", enPack, enPack)
        assertEquals("de", plan.reloadSecondary)
        assertNull(plan.reloadPrimary)
    }

    @Test
    fun aSecondaryWhosePackWentAwayIsDroppedByTheRefreshNotReloaded() {
        installed = setOf("en", "de")
        val before = resolvedSecondary()
        installed = setOf("en")
        val after = resolvedSecondary()
        assertNull(after)
        assertNull(LanguagePacksChangedPlan.plan(before, after, "en", enPack, enPack).reloadSecondary)
    }

    @Test
    fun thePrimaryReloadsOnlyWhenItsPackStampDiffers() {
        val reimported = PrimaryPackStamp.of("en", "/packs/en.bin", 100, 2)
        assertEquals("en", LanguagePacksChangedPlan.plan(null, null, "en", enPack, reimported).reloadPrimary)
        assertNull("same stamp", LanguagePacksChangedPlan.plan(null, null, "en", enPack, enPack).reloadPrimary)
        val removed = PrimaryPackStamp.of("en", null)
        assertEquals("a removed pack reloads the bundled dictionary", "en",
            LanguagePacksChangedPlan.plan(null, null, "en", enPack, removed).reloadPrimary)
        assertNull("first observation: nothing to compare with",
            LanguagePacksChangedPlan.plan(null, null, "en", null, reimported).reloadPrimary)
        val french = PrimaryPackStamp.of("fr", "/packs/fr.bin", 100, 1)
        assertNull("a language change reloads through ActiveLanguageSync",
            LanguagePacksChangedPlan.plan(null, null, "fr", enPack, french).reloadPrimary)
        assertEquals("the new stamp is kept", reimported, LanguagePacksChangedPlan.plan(null, null, "en", enPack, reimported).stamp)
    }

    @Test
    fun withNoConfigNothingReloadsAndTheStampIsKept() {
        val plan = LanguagePacksChangedPlan.plan(null, null, null, enPack, null)
        assertNull(plan.reloadSecondary)
        assertNull(plan.reloadPrimary)
        assertNull("null = keep the old stamp", plan.stamp)
    }
}
