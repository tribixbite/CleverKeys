package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * What the GitHub workflows may do (audit 2026-12-24, M-62, L-30, L-31): the repository token is
 * read-only except in the job that writes, and a secret reaches a script through its environment,
 * never spliced into the script text. Pure text checks; the workflows themselves run on GitHub.
 */
class CiWorkflowSecurityDriftTest {

    private val workflows: Map<String, String> = File(".github/workflows").listFiles { f -> f.extension == "yml" }.orEmpty()
        .associate { it.name to it.readText() }
        .also { check(it.size >= 8) { "workflows not found: run with the project root as CWD." } }

    private fun workflow(name: String) = checkNotNull(workflows[name]) { "$name is gone: re-point this test." }

    /** The top-level `permissions:` block, or null. */
    private fun topLevelPermissions(text: String): String? =
        Regex("""(?m)^permissions:(.*(?:\n[ ]{2}.*)*)""").find(text)?.groupValues?.get(1)

    /** Job name to its text. */
    private fun jobs(text: String): Map<String, String> {
        val body = text.substringAfter("\njobs:\n")
        val starts = Regex("""(?m)^  ([\w-]+):[ ]*$""").findAll(body).toList()
        return starts.mapIndexed { i, m ->
            m.groupValues[1] to body.substring(m.range.first, starts.getOrNull(i + 1)?.range?.first ?: body.length)
        }.toMap()
    }

    @Test
    fun everyWorkflowDeclaresItsTokenPermissionsAndNoneIsWritableByDefault() {
        val undeclared = workflows.filterValues { topLevelPermissions(it) == null }
            // The two callers of release.yml have one job, with its permissions on the job.
            .filterValues { text -> jobs(text).values.any { "    permissions:" !in it } }.keys
        assertWithMessage("workflows running with the repository's default token").that(undeclared).isEmpty()
        val writable = workflows.filterValues { topLevelPermissions(it).orEmpty().contains(Regex("contents:\\s*write")) }.keys
        assertWithMessage("every job can write the repository; grant it to the one that does").that(writable).isEmpty()
    }

    @Test
    fun onlyTheReleasePublishJobCanWriteTheRepository() {
        val writers = jobs(workflow("release.yml")).filterValues { it.contains("contents: write") }.keys
        assertThat(writers).containsExactly("publish")
        // A called workflow cannot hold more than its caller grants.
        for (caller in listOf("release-candidate.yml", "release-dry-run.yml")) {
            assertWithMessage(caller).that(workflow(caller)).contains("contents: write")
        }
    }

    /** `${{ secrets.X }}` in a `run:` script is pasted in before the shell parses it. */
    @Test
    fun secretsReachScriptsOnlyThroughTheEnvironment() {
        val mapping = Regex("""^\s+[A-Za-z_]+:\s*\$\{\{\s*secrets\.\w+\s*\}\}\s*$""")
        val offenders = workflows.flatMap { (name, text) ->
            text.lines().withIndex()
                .filter { (_, line) -> "secrets." in line && "\${{" in line && !line.trimStart().startsWith("#") && !mapping.matches(line) }
                .map { (i, line) -> "$name:${i + 1}: ${line.trim()}" }
        }
        assertWithMessage("secrets spliced into a script").that(offenders).isEmpty()
    }

    /** An issue opened without a body has `body: null`, and the labelling job failed on it. */
    @Test
    fun communityHealthGuardsNullableIssueBody() {
        val text = workflow("community-health.yml")
        assertThat(text).doesNotContain("issue.body.toLowerCase()")
        assertThat(text).contains("(issue.body || '').toLowerCase()")
    }

    /** `universalApk false`: no such file is built, so no table or upload may name one. */
    @Test
    fun noWorkflowAdvertisesAUniversalApk() {
        val offenders = workflows.filterValues { "**universal**" in it || "apks-universal" in it }.keys
        assertThat(offenders).isEmpty()
    }

    /** setup-gradle already restores and saves the Gradle home; a second cache only competes with it. */
    @Test
    fun gradleIsCachedOnce() {
        val twice = workflows.filterValues { "gradle/actions/setup-gradle@" in it && "actions/cache@" in it }.keys
        assertThat(twice).isEmpty()
    }
}
