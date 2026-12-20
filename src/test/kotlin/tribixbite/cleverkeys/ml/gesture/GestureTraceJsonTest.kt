package tribixbite.cleverkeys.ml.gesture

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Wire schema of one recorded gesture ([GestureTraceJson], version 1) and the sample store of
 * [GestureTrace]. Field names here are the contract with the export reader: a rename must
 * change this test and the spec (docs/specs/swipe-playground.md § Recorded sessions) together.
 */
class GestureTraceJsonTest {

    /** 420 dpi reference phone: 2.625 px per dp; key 108 x 160 px. */
    private val ctx = GestureTraceJson.Context(
        densityDpi = 420, keyboardHeightPercent = 27, orientation = "portrait",
        layoutName = "latn_qwerty_us", viewWidthPx = 1080, viewHeightPx = 640,
    )

    private fun trace(): GestureTrace = GestureTrace(
        keyLabel = "g",
        subkeys = linkedMapOf("c" to "g", "n" to "5"),
        downX = 500f, downY = 300f, downTimeMs = 10_000L,
        geometry = GestureTrace.KeyGeometry(108f, 160f, 193f, GestureTrace.Bounds(446f, 220f, 554f, 380f)),
        thresholds = GestureTrace.Thresholds(
            shortMinPercent = 28, shortMaxPercent = 140, shortMinPx = 54.04f, shortMaxPx = 270.2f,
            swipeMinDistancePercent = 67, longPressTimeoutMs = 600L, holdStillnessPx = 21f,
            tapDurationThresholdMs = 150L, shortGesturesEnabled = true, shortSwipesOnly = false,
            swipeTypingEnabled = true, subkeyPopoverEnabled = true,
        ),
    )

    @Test
    fun samplesStartAtTouchDownAndDropExactRepeats() {
        val t = trace()
        assertThat(t.pointCount).isEqualTo(1)
        t.addPoint(500f, 280f, 10_008L)
        t.addPoint(500f, 280f, 10_008L) // the same MOVE seen again (another pointer's event)
        t.addPoint(500f, 280f, 10_016L) // same place later: a real sample
        assertThat(t.pointCount).isEqualTo(3)
        assertThat(t.t(2)).isEqualTo(16f)
        // Growth past the initial capacity keeps every sample.
        repeat(100) { t.addPoint(500f, 279f - it, 10_020L + it) }
        assertThat(t.pointCount).isEqualTo(103)
        assertThat(t.y(102)).isEqualTo(180f)
    }

    /**
     * Change audit 2026-12-18 (nit): the sample array grew without bound while the finger moved,
     * and a trace past the binder limit was dropped whole. Past [GestureTrace.MAX_POINTS] the
     * newest sample replaces the last stored one: the start of the path and the release stay,
     * and the export says how many were replaced.
     */
    @Test
    fun aVeryLongPressIsCappedAndKeepsItsRelease() {
        val t = trace()
        val max = GestureTrace.MAX_POINTS
        repeat(max + 500) { t.addPoint(500f + (it % 50), 300f, 10_001L + it) }
        assertThat(t.pointCount).isEqualTo(max)
        assertThat(t.droppedPoints).isEqualTo(501) // max + 500 added after touch-down, max - 1 slots
        t.addPoint(620f, 310f, 99_000L) // the release
        assertThat(t.pointCount).isEqualTo(max)
        assertThat(t.x(max - 1)).isEqualTo(620f)
        assertThat(t.t(max - 1)).isEqualTo(89_000f)
        assertThat(t.x(0)).isEqualTo(500f) // touch-down kept
        assertThat(t.x(1)).isEqualTo(500f)
        assertThat(t.t(1)).isEqualTo(1f)
        val json = GestureTraceJson.build(t, ctx)
        assertThat(json.getJSONArray("points").length()).isEqualTo(max)
        assertThat(json.getInt("points_dropped")).isEqualTo(502)
        // A trace under the cap carries no such field.
        assertThat(GestureTraceJson.build(trace(), ctx).has("points_dropped")).isFalse()
    }

    @Test
    fun resolveKeepsTheFirstOutcome() {
        val t = trace()
        t.resolve(GestureOutcome.POPOVER)
        t.resolve(GestureOutcome.SHORT_SWIPE, "subkey")
        assertThat(t.outcome).isEqualTo(GestureOutcome.POPOVER)
        assertThat(t.route).isNull()
    }

    @Test
    fun aNorthFlickSerialisesEveryFieldTheExportPromises() {
        val t = trace()
        t.addPoint(500f, 270f, 10_016L)
        t.addPoint(501f, 220f, 10_040L)
        t.releaseX = 501f; t.releaseY = 220f; t.releaseTimeMs = 10_048L
        t.addPoint(501f, 220f, 10_048L)
        t.resolve(GestureOutcome.SHORT_SWIPE, "subkey")
        t.emitted = "5"
        t.direction16 = 0
        t.sector = "n"
        t.wordCandidate = false
        t.classifierVerdict = "TAP"
        t.classifierEffective = "TAP"
        t.farthestFromDownPx = 80f

        val j = GestureTraceJson.build(t, ctx)

        assertThat(j.getInt("v")).isEqualTo(GestureTraceJson.VERSION)
        val key = j.getJSONObject("key")
        assertThat(key.getString("label")).isEqualTo("g")
        assertThat(key.getJSONObject("subkeys").getString("n")).isEqualTo("5")
        assertThat(key.getDouble("height_px")).isEqualTo(160.0)
        assertThat(key.getDouble("diagonal_dp")).isEqualTo(73.5) // 193 / 2.625
        assertThat(key.getJSONObject("bounds").getDouble("top")).isEqualTo(220.0)
        assertThat(j.getJSONObject("down").getLong("t_uptime_ms")).isEqualTo(10_000L)

        val points = j.getJSONArray("points")
        assertThat(points.length()).isEqualTo(4)
        assertThat(points.getJSONArray(0).toString()).isEqualTo("[500,300,0]")
        assertThat(points.getJSONArray(3).toString()).isEqualTo("[501,220,48]")

        val release = j.getJSONObject("release")
        assertThat(release.getDouble("dy")).isEqualTo(-80.0)
        assertThat(release.getDouble("dist_px")).isEqualTo(80.0)
        assertThat(release.getDouble("dist_dp")).isEqualTo(30.5) // 80.006 / 2.625
        assertThat(release.getDouble("dist_key_heights")).isEqualTo(0.5)
        assertThat(release.getDouble("angle_deg")).isEqualTo(0.7) // a hair east of north
        assertThat(release.getDouble("path_px")).isEqualTo(80.0)
        assertThat(release.getLong("duration_ms")).isEqualTo(48L)
        assertThat(release.getDouble("farthest_px")).isEqualTo(80.0)

        val th = j.getJSONObject("thresholds")
        assertThat(th.getInt("short_min_pct")).isEqualTo(28)
        assertThat(th.getInt("short_max_pct")).isEqualTo(140)
        assertThat(th.getDouble("short_min_px")).isEqualTo(54.0)
        assertThat(th.getDouble("short_max_px")).isEqualTo(270.2)
        assertThat(th.getDouble("short_max_dp")).isEqualTo(102.9)
        assertThat(th.getLong("longpress_timeout_ms")).isEqualTo(600L)
        assertThat(th.getBoolean("subkey_popover_enabled")).isTrue()

        val cls = j.getJSONObject("classification")
        assertThat(cls.getString("outcome")).isEqualTo("short_swipe")
        assertThat(cls.getString("route")).isEqualTo("subkey")
        assertThat(cls.getString("emitted")).isEqualTo("5")
        assertThat(cls.getInt("direction16")).isEqualTo(0)
        assertThat(cls.getString("sector")).isEqualTo("n")
        assertThat(cls.getBoolean("word_candidate")).isFalse()
        assertThat(cls.getString("classifier")).isEqualTo("TAP")
        assertThat(cls.has("bend")).isFalse() // only computed for word candidates
        assertThat(cls.getBoolean("long_press_fired")).isFalse()

        val c = j.getJSONObject("context")
        assertThat(c.getInt("density_dpi")).isEqualTo(420)
        assertThat(c.getInt("keyboard_height_pct")).isEqualTo(27)
        assertThat(c.getString("orientation")).isEqualTo("portrait")
        assertThat(c.getString("layout")).isEqualTo("latn_qwerty_us")
    }

    @Test
    fun anUnresolvedTraceReadsAsATapAndCompassAnglesRunClockwise() {
        val t = trace()
        t.releaseX = 400f; t.releaseY = 300f // due west
        val j = GestureTraceJson.build(t, ctx)
        assertThat(j.getJSONObject("classification").getString("outcome")).isEqualTo("tap")
        assertThat(j.getJSONObject("release").getDouble("angle_deg")).isEqualTo(270.0)
        assertThat(j.getJSONObject("classification").has("direction16")).isFalse()
    }

    @Test
    fun outcomeWireNamesRoundTrip() {
        for (o in GestureOutcome.entries) assertThat(GestureOutcome.fromWire(o.wire)).isEqualTo(o)
        assertThat(GestureOutcome.fromWire("nonsense")).isNull()
    }
}
