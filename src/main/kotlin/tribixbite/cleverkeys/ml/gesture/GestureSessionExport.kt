package tribixbite.cleverkeys.ml.gesture

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The export file of one [GestureSession] (schema [SCHEMA], version [VERSION]): who recorded it
 * on what, the per-block summary, and every prompt with its result and full gesture trace.
 * Pinned by `GestureSessionExportTest`; documented field by field in
 * `docs/specs/swipe-playground.md` § Recorded sessions.
 */
object GestureSessionExport {

    const val SCHEMA = "cleverkeys.gesture_session"
    const val VERSION = 1

    /** Above this many UTF-16 chars the JSON is not offered to the clipboard (binder limit ~1 MB). */
    const val CLIPBOARD_MAX_CHARS = 250_000

    /**
     * Build and device facts, gathered by the activity.
     *
     * @property apkSha256 SHA-256 of the installed APK: identifies the exact build (no git SHA is
     *   compiled into the app); null when the file could not be read
     * @property localBuild `BuildConfig.ENABLE_VERBOSE_LOGGING` (a locally built release logs typed text)
     */
    data class Meta(
        val versionName: String,
        val versionCode: Long,
        val applicationId: String,
        val buildType: String,
        val localBuild: Boolean,
        val apkSha256: String?,
        val manufacturer: String,
        val model: String,
        val device: String,
        val androidRelease: String,
        val sdkInt: Int,
    )

    fun build(session: GestureSession, meta: Meta): JSONObject = JSONObject().apply {
        put("schema", SCHEMA)
        put("schema_version", VERSION)
        put("activity", session.activity.id)
        put("app", JSONObject().apply {
            put("version_name", meta.versionName)
            put("version_code", meta.versionCode)
            put("application_id", meta.applicationId)
            put("build_type", meta.buildType)
            put("local_build", meta.localBuild)
            putOpt("apk_sha256", meta.apkSha256)
        })
        put("device", JSONObject().apply {
            put("manufacturer", meta.manufacturer)
            put("model", meta.model)
            put("device", meta.device)
            put("android_release", meta.androidRelease)
            put("sdk_int", meta.sdkInt)
        })
        put("session", JSONObject().apply {
            put("seed", session.seed)
            put("status", session.status.wire)
            put("started_at", iso(session.startedAtMs))
            put("started_at_ms", session.startedAtMs)
            session.finishedAtMs?.let { put("finished_at", iso(it)); put("finished_at_ms", it) }
            put("prompt_source", session.promptSource.wire)
            putOpt("layout", session.layoutName)
            put("prompt_count", session.prompts.size)
            put("gesture_schema_version", GestureTraceJson.VERSION)
        })
        put("summary", JSONArray().apply {
            for (s in session.summary()) put(JSONObject().apply {
                put("block", s.block.id)
                put("prompts", s.prompts)
                put("recorded", s.recorded)
                put("skipped", s.skipped)
                put("matched", s.matched)
                putFinite("matched_pct", s.matchedPercent)
                putFinite("median_dist_dp", s.medianDistDp)
            })
        })
        put("prompts", JSONArray().apply {
            for (p in session.prompts) put(promptJson(p, session.resultAt(p.index)))
        })
    }

    private fun promptJson(p: SessionPrompt, result: PromptResult?): JSONObject = JSONObject().apply {
        put("index", p.index)
        put("block", p.block.id)
        put("expected", p.expected.wire)
        put("target", p.target)
        putOpt("key", p.keyLabel)
        putOpt("direction", p.direction)
        putOpt("context", p.context)
        when (result) {
            null -> put("status", "pending")
            is PromptResult.Skipped -> {
                put("status", "skipped")
                put("at_ms", result.atMs)
            }
            is PromptResult.Recorded -> {
                put("status", "recorded")
                put("at_ms", result.atMs)
                put("committed_text", result.committed)
                putOpt("decoded_word", result.decodedWord)
                put("outcome", (result.gesture.outcome?.wire ?: "unknown"))
                put("outcome_matched", result.outcomeMatched)
                put("matched", result.matched)
                put("gesture", result.gesture.payload)
                if (result.extras.isNotEmpty()) put("extra_gestures", JSONArray(result.extras))
            }
        }
    }

    /** One line per block for the completion screen. */
    fun summaryText(summary: List<BlockSummary>): String = summary.joinToString("\n") { s ->
        val pct = if (s.matchedPercent.isNaN()) "-" else String.format(Locale.ROOT, "%.0f%%", s.matchedPercent)
        val dist = if (s.medianDistDp.isNaN()) "-" else String.format(Locale.ROOT, "%.1f dp", s.medianDistDp)
        String.format(
            Locale.ROOT, "%-3s %3d recorded, %2d skipped, matched %3d (%s), median %s",
            s.block.id, s.recorded, s.skipped, s.matched, pct, dist
        )
    }

    /** ISO-8601 UTC with milliseconds (java.time needs API 26; minSdk is 24). */
    fun iso(ms: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date(ms))

    /** org.json rejects NaN; a figure with no data is left out instead. */
    private fun JSONObject.putFinite(name: String, v: Double) {
        if (v.isFinite()) put(name, Math.round(v * 10.0) / 10.0)
    }
}
