package nl.zencode.hagraphs.chart

import android.content.Context
import android.graphics.Bitmap
import java.text.NumberFormat
import kotlin.math.abs
import nl.zencode.hagraphs.data.GraphData
import nl.zencode.hagraphs.data.Series
import nl.zencode.hagraphs.data.WidgetKind

/** The latest value, or null when the entity is unavailable now. */
val Series.current: Double?
    get() = points.lastOrNull()?.value?.takeUnless { it.isNaN() }

fun formatValue(value: Double, unit: String): String {
    val number = NumberFormat.getNumberInstance().apply {
        maximumFractionDigits = if (abs(value) >= 100) 1 else 2
    }.format(value)
    return if (unit.isEmpty() || unit == "%") number + unit else "$number $unit"
}

/** A value on an axis or scale, with as many decimals as its step needs. */
fun formatTick(value: Double, decimals: Int): String =
    NumberFormat.getNumberInstance().apply {
        minimumFractionDigits = decimals
        maximumFractionDigits = decimals
    }.format(if (value == 0.0) 0.0 else value) // Avoids "-0".

/**
 * Draws [data] the way a widget of [kind] shows it, on a transparent background. A [compact]
 * graph has only the lines; it makes no difference to a meter.
 */
fun renderWidget(
    context: Context, kind: WidgetKind, palette: ChartPalette, density: Float, data: GraphData, width: Int, height: Int,
    compact: Boolean = false,
): Bitmap = when (kind) {
    WidgetKind.GRAPH -> ChartRenderer(context, palette, density).render(data, width, height, compact)
    WidgetKind.METER -> MeterRenderer(context, palette, density).render(data, width, height)
}
