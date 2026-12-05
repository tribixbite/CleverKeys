package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File
import java.net.URLDecoder

/**
 * The README's Obtainium badge must work on a repo whose newest 100 GitHub releases are all
 * `dev-*` pre-releases (build-apk.yml published one per push to main until 2026-12-04; ~400 are
 * kept). Since then build-apk.yml keeps ONE rolling `dev` pre-release, so a stable tag that is
 * newer than the old `dev-*` releases stays on Obtainium's first page and a pasted repo URL works
 * too; [devBuildsKeepOneRollingRelease] pins that.
 *
 * Obtainium's GitHub source reads only `releases?per_page=100` (lib/app_sources/github.dart,
 * v1.7.5), drops pre-releases unless `includePrereleases`, and only with `verifyLatestTag` also
 * fetches `/releases/latest`. Seen on a Saga 2026-12-04 with Obtainium 1.7.5: the badge as it was
 * (`verifyLatestTag: false`) failed with "Could not find a suitable release"; with `true` it
 * resolved v1.5.0 and picked the arm64 APK.
 */
class ReadmeObtainiumLinkTest {

    private val readme = File("README.md").takeIf { it.exists() } ?: File("../README.md")

    private val buildApkWorkflow = File(".github/workflows/build-apk.yml").takeIf { it.exists() }
        ?: File("../.github/workflows/build-apk.yml")

    /**
     * The badge's `obtainium://app/<json>` link, URL-decoded. Its `additionalSettings` is a JSON
     * string inside the JSON, so a setting reads `\"name\":value` here. (Plain text matching:
     * org.json on the pure tier can resolve to android.jar's stubs.)
     */
    private fun badgeJson(): String {
        val encoded = Regex("""r=obtainium://app/([^"]+)""").find(readme.readText())
            ?.groupValues?.get(1)
            ?: error("no obtainium://app/ link in ${readme.path}")
        val json = URLDecoder.decode(encoded, "UTF-8")
        assertWithMessage("badge app id").that(json).contains("\"id\":\"tribixbite.cleverkeys\"")
        return json
    }

    /** The value of one boolean in `additionalSettings`; fails when the key is missing. */
    private fun setting(name: String): Boolean {
        val m = Regex("""\\"${Regex.escape(name)}\\":(true|false)""").find(badgeJson())
            ?: error("$name not in the badge's additionalSettings")
        return m.groupValues[1].toBoolean()
    }

    @Test
    fun theBadgeVerifiesTheLatestTag() {
        assertWithMessage("README Obtainium badge: verifyLatestTag must be true, or Obtainium sees only dev pre-releases")
            .that(setting("verifyLatestTag")).isTrue()
    }

    @Test
    fun theBadgeSkipsPreReleasesAndPicksTheDeviceAbi() {
        assertWithMessage("includePrereleases (dev builds are debug-signed pre-releases)")
            .that(setting("includePrereleases")).isFalse()
        assertWithMessage("autoApkFilterByArch (one APK per ABI per release)")
            .that(setting("autoApkFilterByArch")).isTrue()
    }

    /**
     * One release per push buried every stable release beyond Obtainium's 100-release page. The
     * dev build must replace a single `dev` pre-release (tag moved to the new commit) and never
     * claim "latest".
     */
    @Test
    fun devBuildsKeepOneRollingRelease() {
        val yml = buildApkWorkflow.readText()
        assertWithMessage("build-apk.yml must publish to the one rolling `dev` tag")
            .that(Regex("""(?m)^\s*tag_name:\s*dev\s*$""").containsMatchIn(yml)).isTrue()
        assertWithMessage("no per-commit dev-<sha> releases: they push stable releases off Obtainium's page")
            .that(yml).doesNotContain("tag_name: \"dev-")
        assertWithMessage("the previous dev release and its tag are deleted before republishing")
            .that(yml).contains("gh release delete dev")
        assertWithMessage("a dev build never becomes the repo's latest release")
            .that(yml).contains("make_latest: false")
    }
}
