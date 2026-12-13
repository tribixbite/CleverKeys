package tribixbite.cleverkeys.ml.gesture

import com.google.common.truth.Truth.assertThat
import org.json.JSONObject
import org.junit.Test

/**
 * The session export file ([GestureSessionExport], schema `cleverkeys.gesture_session` v1): the
 * header the maintainer needs to tell runs apart (build, device, seed, times), the summary and
 * one entry per prompt in each of its three states. Field names are the contract with the
 * analysis that reads these files; see docs/specs/swipe-playground.md § Recorded sessions.
 */
class GestureSessionExportTest {

    private val meta = GestureSessionExport.Meta(
        versionName = "2.0.0", versionCode = 200L, applicationId = "tribixbite.cleverkeys",
        buildType = "release", localBuild = false, apkSha256 = "ab".repeat(32),
        manufacturer = "Google", model = "Pixel 8 Pro", device = "husky",
        androidRelease = "16", sdkInt = 36,
    )

    private val prompts = listOf(
        SessionPrompt(0, PromptBlock.N, Expectation.SUBKEY, "5", "g", "n"),
        SessionPrompt(1, PromptBlock.W, Expectation.WORD, "see"),
        SessionPrompt(2, PromptBlock.T, Expectation.TAP, "e", "e", context = "the"),
    )

    private fun session(): GestureSession {
        val s = GestureSession(
            SessionActivity.SHORT_LONG_COLLISIONS, prompts, seed = 1234L,
            promptSource = PromptSource.LAYOUT, layoutName = "latn_qwerty_us", startedAtMs = 1_765_584_000_000L,
        )
        val payload = JSONObject().put("v", 1)
            .put("classification", JSONObject().put("outcome", "short_swipe").put("emitted", "5"))
            .put("release", JSONObject().put("dist_dp", 31.0))
        s.record(RecordedGesture.parse(payload), "5", null, listOf(JSONObject().put("extra", true)), 1_765_584_001_000L)
        s.skip(1_765_584_002_000L)
        return s
    }

    @Test
    fun headerCarriesSchemaBuildDeviceAndSession() {
        val j = GestureSessionExport.build(session(), meta)

        assertThat(j.getString("schema")).isEqualTo(GestureSessionExport.SCHEMA)
        assertThat(j.getInt("schema_version")).isEqualTo(GestureSessionExport.VERSION)
        assertThat(j.getString("activity")).isEqualTo("short_long_collisions")

        val app = j.getJSONObject("app")
        assertThat(app.getString("version_name")).isEqualTo("2.0.0")
        assertThat(app.getLong("version_code")).isEqualTo(200L)
        assertThat(app.getString("build_type")).isEqualTo("release")
        assertThat(app.getBoolean("local_build")).isFalse()
        assertThat(app.getString("apk_sha256")).hasLength(64)

        val dev = j.getJSONObject("device")
        assertThat(dev.getString("model")).isEqualTo("Pixel 8 Pro")
        assertThat(dev.getString("android_release")).isEqualTo("16")
        assertThat(dev.getInt("sdk_int")).isEqualTo(36)

        val ses = j.getJSONObject("session")
        assertThat(ses.getLong("seed")).isEqualTo(1234L)
        assertThat(ses.getString("status")).isEqualTo("in_progress")
        assertThat(ses.getString("started_at")).isEqualTo("2025-12-13T00:00:00.000Z")
        assertThat(ses.has("finished_at")).isFalse()
        assertThat(ses.getString("prompt_source")).isEqualTo("layout")
        assertThat(ses.getString("layout")).isEqualTo("latn_qwerty_us")
        assertThat(ses.getInt("prompt_count")).isEqualTo(3)
        assertThat(ses.getInt("gesture_schema_version")).isEqualTo(GestureTraceJson.VERSION)
    }

    @Test
    fun promptsCarryTheirStateResultAndGesture() {
        val arr = GestureSessionExport.build(session(), meta).getJSONArray("prompts")
        assertThat(arr.length()).isEqualTo(3)

        val recorded = arr.getJSONObject(0)
        assertThat(recorded.getString("status")).isEqualTo("recorded")
        assertThat(recorded.getString("block")).isEqualTo("N")
        assertThat(recorded.getString("expected")).isEqualTo("short_swipe")
        assertThat(recorded.getString("target")).isEqualTo("5")
        assertThat(recorded.getString("key")).isEqualTo("g")
        assertThat(recorded.getString("direction")).isEqualTo("n")
        assertThat(recorded.getString("committed_text")).isEqualTo("5")
        assertThat(recorded.getString("outcome")).isEqualTo("short_swipe")
        assertThat(recorded.getBoolean("outcome_matched")).isTrue()
        assertThat(recorded.getBoolean("matched")).isTrue()
        assertThat(recorded.getJSONObject("gesture").getInt("v")).isEqualTo(1)
        assertThat(recorded.getJSONArray("extra_gestures").length()).isEqualTo(1)
        assertThat(recorded.getLong("at_ms")).isEqualTo(1_765_584_001_000L)

        val skipped = arr.getJSONObject(1)
        assertThat(skipped.getString("status")).isEqualTo("skipped")
        assertThat(skipped.has("gesture")).isFalse()

        val pending = arr.getJSONObject(2)
        assertThat(pending.getString("status")).isEqualTo("pending")
        assertThat(pending.getString("context")).isEqualTo("the")
    }

    @Test
    fun summaryLeavesOutFiguresWithNoData() {
        val s = session()
        s.abandon(1_765_584_003_000L)
        val j = GestureSessionExport.build(s, meta)
        assertThat(j.getJSONObject("session").getString("status")).isEqualTo("abandoned")
        assertThat(j.getJSONObject("session").getString("finished_at")).isEqualTo("2025-12-13T00:00:03.000Z")

        val summary = j.getJSONArray("summary")
        val n = summary.getJSONObject(0)
        assertThat(n.getString("block")).isEqualTo("N")
        assertThat(n.getInt("recorded")).isEqualTo(1)
        assertThat(n.getDouble("matched_pct")).isEqualTo(100.0)
        assertThat(n.getDouble("median_dist_dp")).isEqualTo(31.0)
        val w = summary.getJSONObject(1)
        assertThat(w.getInt("skipped")).isEqualTo(1)
        assertThat(w.has("matched_pct")).isFalse()
        assertThat(w.has("median_dist_dp")).isFalse()

        // The whole file parses back (no NaN slipped into it).
        assertThat(JSONObject(j.toString()).getString("schema")).isEqualTo(GestureSessionExport.SCHEMA)
    }

    @Test
    fun summaryTextHasOneLinePerBlock() {
        val text = GestureSessionExport.summaryText(session().summary())
        val lines = text.lines()
        assertThat(lines).hasSize(3)
        assertThat(lines[0]).startsWith("N ")
        assertThat(lines[0]).contains("matched   1 (100%)")
        assertThat(lines[0]).contains("median 31.0 dp")
        assertThat(lines[1]).contains("median -")
    }
}
