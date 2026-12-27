package tribixbite.cleverkeys.stt

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Compact 7-bar live microphone amplitude visualizer drawn directly in the voice status bar.
 *
 * Shows immediately whether microphone audio is reaching the app: bars rest as small dots when
 * silent and bounce smoothly in a symmetric wave as speech level rises.
 */
class AudioLevelVisualizerView(context: Context) : View(context) {

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.CYAN
    }
    private val rect = RectF()

    /** Per-bar envelope weights so the waveform stays visually balanced. */
    private val weights = floatArrayOf(0.72f, 0.88f, 0.96f, 1.0f, 0.96f, 0.88f, 0.72f)

    /** Displayed heights (smoothed) for the 7 vertical bars. */
    private val levels = FloatArray(weights.size)

    /** Recent amplitude history so loud syllables visibly pulse across the bars. */
    private val history = FloatArray(weights.size)

    @Volatile
    private var active = true

    private var frameTick = 0

    fun setBarColor(color: Int) {
        barPaint.color = color
        invalidate()
    }

    /** Push a normalized perceptual mic level in `[0f, 1f]`. Call on the main thread. */
    fun setLevel(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        active = true
        frameTick++

        // Shift scrolling history left-to-right into the center-weighted envelope.
        for (i in 0 until history.size - 1) {
            history[i] = history[i + 1]
        }
        history[history.size - 1] = clamped

        // Blend live instantaneous peak with recent history so the user sees both exact loudness
        // right now AND dynamic movement across the bars.
        val center = history.size / 2
        for (i in levels.indices) {
            val distFromCenter = kotlin.math.abs(i - center)
            val histSample = history[(history.size - 1 - distFromCenter).coerceIn(0, history.size - 1)]
            val ripple = if (clamped > 0.03f) {
                0.86f + 0.14f * kotlin.math.sin(frameTick * 1.1 + i * 1.35).toFloat()
            } else {
                1.0f
            }
            val raw = (clamped * 0.55f + histSample * 0.45f) * weights[i] * ripple
            // Slight visual lift so quiet/normal speech is clearly distinguishable from silence.
            val target = if (raw <= 0.02f) 0f else kotlin.math.sqrt(raw.toDouble()).toFloat().coerceIn(0f, 1f)
            // Very snappy attack, visible decay.
            levels[i] = if (target >= levels[i]) {
                levels[i] * 0.12f + target * 0.88f
            } else {
                levels[i] * 0.42f + target * 0.58f
            }
        }
        invalidate()
    }

    /** Flatten bars (connecting / saving state). */
    fun setIdle() {
        active = false
        for (i in levels.indices) {
            levels[i] = 0f
            history[i] = 0f
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val count = levels.size
        val barWidth = (w / (count * 1.85f)).coerceAtLeast(3.5f)
        val gap = (w - barWidth * count) / (count + 1)
        val minBarH = barWidth.coerceAtLeast(4f)
        val maxBarH = (h * 0.84f).coerceAtLeast(minBarH)
        val centerY = h / 2f
        val radius = barWidth / 2f

        var x = gap
        for (i in 0 until count) {
            val lvl = levels[i]
            val barH = minBarH + (maxBarH - minBarH) * lvl
            // Brighter alpha as loudness climbs so voice strength reads at a glance.
            barPaint.alpha = when {
                !active -> 105
                lvl <= 0.04f -> 125
                else -> (165 + (90 * lvl)).toInt().coerceIn(125, 255)
            }
            val top = centerY - barH / 2f
            val bottom = centerY + barH / 2f
            rect.set(x, top, x + barWidth, bottom)
            canvas.drawRoundRect(rect, radius, radius, barPaint)
            x += barWidth + gap
        }
    }
}
