package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Pre-tag Fable audit (2026-11-28, LOW): the release body that `.github/workflows/release.yml`
 * generates said "Min Android 5.0 (API 21)" a year after minSdk went to 24 (ARC-113). The row is
 * now built from build.gradle's `minSdk` and `targetSdkVersion` through a level→version table in
 * the workflow; this pins that no SDK level is typed into the body, that both values are read
 * from build.gradle, and that the table names the levels build.gradle has today (the workflow
 * fails the release on a level it cannot name).
 */
class ReleaseNotesSdkTextTest {

    private val workflow = File("../.github/workflows/release.yml").takeIf { it.exists() }
        ?: File(".github/workflows/release.yml")
    private val gradle = File("build.gradle").takeIf { it.exists() } ?: File("../build.gradle")

    private fun gradleLevel(key: String): Int =
        Regex("""^\s*$key\s+(\d+)""", RegexOption.MULTILINE).find(gradle.readText())
            ?.groupValues?.get(1)?.toInt()
            ?: error("$key not found in ${gradle.path}")

    /**
     * `docs/release-notes/v<version>.md` is the GitHub body when it exists. F-Droid's update bot
     * takes the FIRST `Version:` / `VersionCode:` of the page, so no notes file may hold one above
     * the workflow's own lines.
     */
    @Test
    fun theDetailedNotesAreUsedAndHideNoVersionLine() {
        assertWithMessage("release.yml reads the notes of exactly this version")
            .that(workflow.readText()).contains("docs/release-notes/v\${{ env.VERSION }}.md")
        val dir = File("docs/release-notes").takeIf { it.exists() } ?: File("../docs/release-notes")
        val notes = dir.listFiles { f -> f.name.endsWith(".md") }.orEmpty()
        assertWithMessage("no notes in ${dir.path}").that(notes).isNotEmpty()
        for (file in notes) {
            assertWithMessage("${file.name} carries a line F-Droid's bot would read as the version")
                .that(Regex("""Version(Code)?:\s""").containsMatchIn(file.readText())).isFalse()
        }
    }

    @Test
    fun theSdkRowsNameNoLevelOfTheirOwn() {
        val rows = workflow.readLines().filter { "| Min Android |" in it || "| Target Android |" in it }
        assertWithMessage("release.yml must write both SDK rows").that(rows).hasSize(2)
        for (row in rows) {
            assertWithMessage("a typed SDK level in: $row").that(Regex("""API \d""").containsMatchIn(row)).isFalse()
        }
    }

    @Test
    fun bothLevelsAreReadFromBuildGradle() {
        val text = workflow.readText()
        assertWithMessage("minSdk is read from build.gradle").that(text).contains("minSdk")
        assertWithMessage("targetSdkVersion is read from build.gradle").that(text).contains("targetSdkVersion")
    }

    @Test
    fun theVersionTableNamesTodaysLevels() {
        val text = workflow.readText()
        for (level in listOf(gradleLevel("minSdk"), gradleLevel("targetSdkVersion"))) {
            assertWithMessage("release.yml's android_version table has no entry for API $level")
                .that(Regex("""^\s*$level\)\s*echo\s""", RegexOption.MULTILINE).containsMatchIn(text)).isTrue()
        }
    }
}
