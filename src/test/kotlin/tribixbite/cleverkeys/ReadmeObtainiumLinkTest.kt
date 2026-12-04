package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File
import java.net.URLDecoder

/**
 * The README's Obtainium badge must work on a repo whose newest 100 GitHub releases are all
 * `dev-*` pre-releases (build-apk.yml publishes one per push to main).
 *
 * Obtainium's GitHub source reads only `releases?per_page=100` (lib/app_sources/github.dart,
 * v1.7.5), drops pre-releases unless `includePrereleases`, and only with `verifyLatestTag` also
 * fetches `/releases/latest`. Seen on a Saga 2026-12-04 with Obtainium 1.7.5: the badge as it was
 * (`verifyLatestTag: false`) failed with "Could not find a suitable release"; with `true` it
 * resolved v1.5.0 and picked the arm64 APK.
 */
class ReadmeObtainiumLinkTest {

    private val readme = File("README.md").takeIf { it.exists() } ?: File("../README.md")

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
}
