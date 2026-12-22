package nl.zencode.hagraphs.chart

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import nl.zencode.hagraphs.R
import nl.zencode.hagraphs.data.GraphData
import nl.zencode.hagraphs.data.Series

/**
 * Draws the latest value of one entity as a meter on a transparent background. The scale fits
 * the entity's values over the period, see [meterScale]. Everything grows with the space given:
 * wide, low spaces get a horizontal bar, all others an arc.
 */
class MeterRenderer(private val context: Context, private val palette: ChartPalette, private val density: Float) {
    private val fontScale = context.resources.configuration.fontScale.coerceAtMost(1.3f)
    private val track = strokePaint(palette.grid)
    private val bar = strokePaint(palette.series[0])
    private val valuePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.textSecondary }

    /** Positions run from 0 at the low end of the scale to 1 at the high end. */
    private class Reading(
        val text: String,
        /** Where the bar starts: at zero if the scale includes it, else at the low end. */
        val start: Float,
        /** Null when there is no current value. */
        val end: Float?,
        val low: String?,
        val high: String?,
    )

    fun render(data: GraphData, width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val series = data.series.firstOrNull() ?: return bitmap
        val reading = reading(series)
        val canvas = Canvas(bitmap)
        if (width > height * 3) {
            drawBar(canvas, reading, width.toFloat(), height.toFloat())
        } else {
            drawArc(canvas, reading, width.toFloat(), height.toFloat())
        }
        return bitmap
    }

    private fun reading(series: Series): Reading {
        val values = series.points.map { it.value }.filterNot { it.isNaN() }
        val current = series.current
        valuePaint.color = if (current == null) palette.textSecondary else palette.textPrimary
        val text = when {
            current != null -> formatValue(current, series.entity.unit)
            values.isEmpty() -> context.getString(R.string.no_data)
            else -> context.getString(R.string.unavailable)
        }
        if (values.isEmpty()) return Reading(text, 0f, null, null, null)
        val scale = meterScale(values.min(), values.max(), series.entity.unit == "%")
        val position = { v: Double -> ((v - scale.low) / (scale.high - scale.low)).toFloat().coerceIn(0f, 1f) }
        return Reading(
            text,
            position(0.0.coerceIn(scale.low, scale.high)),
            current?.let(position),
            formatTick(scale.low, scale.decimals),
            formatTick(scale.high, scale.decimals),
        )
    }

    private fun drawArc(canvas: Canvas, reading: Reading, width: Float, height: Float) {
        // The arc is 2r wide and 1.5r high, plus its stroke, with the scale's ends below it.
        fun radiusFor(labelHeight: Float) = min(width / (2 + STROKE), (height - labelHeight) / (1.5f + STROKE))
        labelPaint.textSize = (radiusFor(0f) * 0.2f).coerceIn(dp(9f), dp(14f)) * fontScale
        val gap = dp(2f)
        val labelHeight = if (reading.low != null) gap + labelPaint.textSize * 1.1f else 0f
        val radius = radiusFor(labelHeight)
        if (radius < dp(10f)) return
        val stroke = radius * STROKE
        track.strokeWidth = stroke
        bar.strokeWidth = stroke

        val used = radius * (1.5f + STROKE) + labelHeight
        val cx = width / 2
        val cy = (height - used) / 2 + stroke / 2 + radius
        val oval = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawArc(oval, START, SWEEP, false, track)
        reading.end?.let { end ->
            val from = min(reading.start, end)
            // A round cap turns even an empty sweep into a dot, so the value is never invisible.
            canvas.drawArc(oval, START + from * SWEEP, max(abs(end - reading.start) * SWEEP, 0.1f), false, bar)
        }

        // The ends of the arc lie at 150° and 30°.
        val endY = cy + radius * 0.5f + stroke / 2 + gap + labelPaint.textSize * 0.9f
        val endDx = radius * 0.866f
        reading.low?.let { drawCentered(canvas, it, cx - endDx, endY, width) }
        reading.high?.let { drawCentered(canvas, it, cx + endDx, endY, width) }

        val inner = radius - stroke
        fitText(reading.text, inner * 0.6f, inner * 1.6f)
        canvas.drawText(
            reading.text, cx - valuePaint.measureText(reading.text) / 2, cy + valuePaint.textSize * 0.35f, valuePaint,
        )
    }

    private fun drawBar(canvas: Canvas, reading: Reading, width: Float, height: Float) {
        fitText(reading.text, min(height * 0.6f, dp(40f) * fontScale), width * 0.45f)
        val textWidth = valuePaint.measureText(reading.text)
        canvas.drawText(reading.text, 0f, height / 2 + valuePaint.textSize * 0.35f, valuePaint)

        val thickness = (height * 0.18f).coerceIn(dp(4f), dp(12f))
        track.strokeWidth = thickness
        bar.strokeWidth = thickness
        val left = textWidth + dp(12f) + thickness / 2
        val right = width - thickness / 2
        if (right - left < dp(24f)) return
        labelPaint.textSize = dp(10f) * fontScale
        val gap = dp(3f)
        val labels = reading.low != null && height >= thickness + gap + labelPaint.textSize * 1.1f
        val block = thickness + if (labels) gap + labelPaint.textSize else 0f
        val y = (height - block) / 2 + thickness / 2
        val x = { position: Float -> left + (right - left) * position }

        canvas.drawLine(left, y, right, y, track)
        reading.end?.let { canvas.drawLine(x(reading.start), y, x(it), y, bar) }
        if (labels) {
            val baseline = y + thickness / 2 + gap + labelPaint.textSize * 0.9f
            canvas.drawText(reading.low!!, left - thickness / 2, baseline, labelPaint)
            val high = reading.high!!
            canvas.drawText(high, width - labelPaint.measureText(high), baseline, labelPaint)
        }
    }

    /** Sets the value's size to [size], or smaller where the text would be wider than [maxWidth]. */
    private fun fitText(text: String, size: Float, maxWidth: Float) {
        valuePaint.textSize = size
        val width = valuePaint.measureText(text)
        if (width > maxWidth) valuePaint.textSize = size * maxWidth / width
    }

    /** Draws [text] centred on [x], but kept within the bitmap. */
    private fun drawCentered(canvas: Canvas, text: String, x: Float, baseline: Float, width: Float) {
        val half = labelPaint.measureText(text) / 2
        canvas.drawText(text, (x - half).coerceIn(0f, max(0f, width - 2 * half)), baseline, labelPaint)
    }

    private fun dp(value: Float) = value * density

    private fun strokePaint(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        this.color = color
    }

    private companion object {
        /** In degrees, clockwise from three o'clock: from lower left over the top to lower right. */
        const val START = 150f
        const val SWEEP = 240f

        /** The stroke's width, relative to the radius. */
        const val STROKE = 0.16f
    }
}
