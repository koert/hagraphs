package nl.zencode.hagraphs.chart

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import java.text.NumberFormat
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import nl.zencode.hagraphs.R
import nl.zencode.hagraphs.data.GraphData
import nl.zencode.hagraphs.data.Point
import nl.zencode.hagraphs.data.Series

/** Series colours are chosen to stay apart for colour-blind readers, in this order. */
enum class ChartPalette(
    val surface: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val grid: Int,
    val series: IntArray,
) {
    LIGHT(
        0xFFFFFFFF.toInt(), 0xFF191919.toInt(), 0xFF666666.toInt(), 0xFFE4E4E4.toInt(),
        intArrayOf(0xFF257DE0.toInt(), 0xFFF47230.toInt(), 0xFF00B894.toInt(), 0xFFF2A600.toInt()),
    ),
    DARK(
        0xFF191919.toInt(), 0xFFEFEFEF.toInt(), 0xFF9C9C9C.toInt(), 0xFF333333.toInt(),
        intArrayOf(0xFF338CED.toInt(), 0xFFE76624.toInt(), 0xFF00A888.toInt(), 0xFFD28E05.toInt()),
    ),
}

/**
 * Draws a graph on a transparent background. Entities with the same unit share a panel; each
 * other unit gets a panel of its own below it, on the same time axis.
 */
class ChartRenderer(private val context: Context, private val palette: ChartPalette, private val density: Float) {
    private val fontScale = context.resources.configuration.fontScale.coerceAtMost(1.3f)
    private val axisPaint = textPaint(10f, palette.textSecondary)
    private val namePaint = textPaint(12f, palette.textSecondary)
    private val valuePaint = textPaint(12f, palette.textPrimary).apply { typeface = Typeface.DEFAULT_BOLD }
    private val heroPaint = textPaint(20f, palette.textPrimary).apply { typeface = Typeface.DEFAULT_BOLD }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val gridPaint = Paint().apply {
        color = palette.grid
        strokeWidth = dp(1f)
    }

    private class Panel(val series: List<IndexedValue<Series>>) {
        var top = 0f
        var bottom = 0f
        var axis: ValueAxis? = null
    }

    fun render(data: GraphData, width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap), data, width.toFloat(), height.toFloat())
        return bitmap
    }

    private fun draw(canvas: Canvas, data: GraphData, width: Float, height: Float) {
        // The index is the entity's place in the widget settings, so its colour is stable.
        val panels = data.series.withIndex().groupBy { it.value.entity.unit }.values.map(::Panel)
        if (panels.isEmpty()) return
        val hero = data.series.size == 1
        val axisHeight = axisPaint.textSize + dp(8f)
        val gap = dp(8f)
        val panelHeight = (height - axisHeight - gap * (panels.size - 1)) / panels.size

        panels.forEachIndexed { i, panel ->
            val top = i * (panelHeight + gap)
            panel.bottom = top + panelHeight
            panel.top = top + drawLegend(canvas, panel, hero, top, width) + dp(6f)
            val values = panel.series.flatMap { s -> s.value.points.map { it.value } }.filterNot { it.isNaN() }
            if (values.isNotEmpty()) {
                val maxTicks = ((panel.bottom - panel.top) / dp(22f)).toInt().coerceAtMost(6)
                panel.axis = valueAxis(values.min(), values.max(), maxTicks)
            }
        }

        val left = panels.maxOf { p ->
            p.axis?.let { a -> a.ticks.maxOf { axisPaint.measureText(axisLabel(it, a)) } } ?: 0f
        } + dp(6f)
        val right = width - dp(6f) // Room for the end marker.
        if (right - left < dp(20f)) return
        val x = { time: Long -> left + (right - left) * (time - data.from) / (data.to - data.from) }

        drawTimeAxis(canvas, data, left, right, height, x)
        panels.forEach { drawPanel(canvas, it, data, left, right, x) }
    }

    private fun drawPanel(
        canvas: Canvas, panel: Panel, data: GraphData, left: Float, right: Float, x: (Long) -> Float,
    ) {
        if (panel.bottom - panel.top < dp(8f)) return
        val axis = panel.axis
        if (axis == null) {
            val text = context.getString(R.string.no_data)
            canvas.drawText(
                text, (left + right - namePaint.measureText(text)) / 2, (panel.top + panel.bottom) / 2, namePaint,
            )
            return
        }
        val y = { v: Double ->
            panel.bottom - (panel.bottom - panel.top) * ((v - axis.low) / (axis.high - axis.low)).toFloat()
        }
        for (tick in axis.ticks) {
            canvas.drawLine(left, y(tick), right, y(tick), gridPaint)
            val label = axisLabel(tick, axis)
            canvas.drawText(
                label, left - dp(6f) - axisPaint.measureText(label), y(tick) + axisPaint.textSize * 0.35f, axisPaint,
            )
        }
        for ((index, series) in panel.series) {
            val color = palette.series[index % palette.series.size]
            for (run in runs(series.points, data)) {
                val path = Path()
                run.forEachIndexed { i, p ->
                    if (i == 0) path.moveTo(x(p.time), y(p.value)) else path.lineTo(x(p.time), y(p.value))
                }
                if (panel.series.size == 1) {
                    val area = Path(path).apply {
                        lineTo(x(run.last().time), panel.bottom)
                        lineTo(x(run.first().time), panel.bottom)
                        close()
                    }
                    fill.color = (color and 0xFFFFFF) or (0x1A shl 24)
                    canvas.drawPath(area, fill)
                }
                line.color = color
                canvas.drawPath(path, line)
            }
        }
        // End markers go last so that no line crosses them.
        for ((index, series) in panel.series) {
            val value = series.current ?: continue
            fill.color = palette.surface
            canvas.drawCircle(right, y(value), dp(6f), fill)
            fill.color = palette.series[index % palette.series.size]
            canvas.drawCircle(right, y(value), dp(4f), fill)
        }
    }

    /**
     * Splits points where the entity was unavailable. Home Assistant only records changes, so a
     * value is held through a long silence instead of sloping slowly towards the next one.
     */
    private fun runs(points: List<Point>, data: GraphData): List<List<Point>> {
        val hold = (data.to - data.from) / 48
        val runs = ArrayList<List<Point>>()
        var run = ArrayList<Point>()
        for (p in points) {
            val previous = run.lastOrNull()
            if (previous != null && p.value.isNaN()) {
                run += Point(p.time, previous.value)
                runs += run
                run = ArrayList()
            } else if (!p.value.isNaN()) {
                if (previous != null && p.time - previous.time > 2 * hold) {
                    run += Point(p.time - hold, previous.value)
                }
                run += p
            }
        }
        run.lastOrNull()?.let {
            run += Point(data.to, it.value)
            runs += run
        }
        return runs
    }

    private fun drawTimeAxis(
        canvas: Canvas, data: GraphData, left: Float, right: Float, height: Float, x: (Long) -> Float,
    ) {
        val format = DateFormat.getTimeFormat(context)
        val slot = axisPaint.measureText(format.format(Date(data.to))) + dp(16f)
        val count = ((right - left) / slot).toInt()
        for (t in timeTicks(data.from, data.to, count, ZoneId.systemDefault())) {
            val millis = t.toInstant().toEpochMilli()
            val label = if (t.toLocalTime() == LocalTime.MIDNIGHT) {
                t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
            } else {
                format.format(Date(millis))
            }
            val half = axisPaint.measureText(label) / 2
            val center = x(millis)
            if (center - half < 0 || center + half > right + dp(6f)) continue
            canvas.drawText(label, center - half, height - dp(1f), axisPaint)
        }
    }

    /** Draws names and current values and returns the height used. */
    private fun drawLegend(canvas: Canvas, panel: Panel, hero: Boolean, top: Float, width: Float): Float {
        if (hero) { // The widget's title already names the only entity.
            canvas.drawText(valueLabel(panel.series[0].value), 0f, top + heroPaint.textSize * 0.85f, heroPaint)
            return heroPaint.textSize
        }
        val dot = dp(14f)
        val space = dp(6f)
        val between = dp(14f)
        val natural = panel.series.map { (_, s) ->
            dot + namePaint.measureText(s.entity.name) + space + valuePaint.measureText(valueLabel(s))
        }
        val oneRow = natural.sum() + between * (natural.size - 1) <= width
        val column = (width + between) / 2
        val rowHeight = namePaint.textSize + dp(5f)
        var left = 0f
        panel.series.forEachIndexed { i, (index, series) ->
            val row = if (oneRow) 0 else i / 2
            if (!oneRow) left = (i % 2) * column
            val alone = !oneRow && i % 2 == 0 && i == panel.series.lastIndex
            val available = if (oneRow) natural[i] else if (alone) width else column - between
            val baseline = top + row * rowHeight + namePaint.textSize
            fill.color = palette.series[index % palette.series.size]
            canvas.drawCircle(left + dp(4f), baseline - namePaint.textSize * 0.35f, dp(4f), fill)
            val value = valueLabel(series)
            val nameWidth = available - dot - space - valuePaint.measureText(value)
            // The small slack keeps rounding from shortening a name that fits exactly.
            val name = TextUtils.ellipsize(
                series.entity.name, namePaint, (nameWidth + 1f).coerceAtLeast(0f), TextUtils.TruncateAt.END,
            ).toString()
            canvas.drawText(name, left + dot, baseline, namePaint)
            canvas.drawText(value, left + dot + namePaint.measureText(name) + space, baseline, valuePaint)
            left += available + between
        }
        val rows = if (oneRow) 1 else (panel.series.size + 1) / 2
        return rows * rowHeight
    }

    private val Series.current: Double?
        get() = points.lastOrNull()?.value?.takeUnless { it.isNaN() }

    private fun valueLabel(series: Series): String {
        val value = series.current ?: return context.getString(R.string.unavailable)
        val number = NumberFormat.getNumberInstance().apply {
            maximumFractionDigits = if (abs(value) >= 100) 1 else 2
        }.format(value)
        val unit = series.entity.unit
        return if (unit.isEmpty() || unit == "%") number + unit else "$number $unit"
    }

    private fun axisLabel(value: Double, axis: ValueAxis): String =
        NumberFormat.getNumberInstance().apply {
            minimumFractionDigits = axis.decimals
            maximumFractionDigits = axis.decimals
        }.format(if (value == 0.0) 0.0 else value) // Avoids "-0".

    private fun dp(value: Float) = value * density

    private fun textPaint(size: Float, textColor: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(size) * fontScale
        color = textColor
    }
}
