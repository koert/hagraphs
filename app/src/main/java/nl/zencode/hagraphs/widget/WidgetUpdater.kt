package nl.zencode.hagraphs.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Build
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import java.util.Date
import kotlin.math.min
import kotlin.math.sqrt
import nl.zencode.hagraphs.R
import nl.zencode.hagraphs.chart.ChartPalette
import nl.zencode.hagraphs.chart.current
import nl.zencode.hagraphs.chart.formatValue
import nl.zencode.hagraphs.chart.renderWidget
import nl.zencode.hagraphs.data.GraphData
import nl.zencode.hagraphs.data.Series
import nl.zencode.hagraphs.data.Store
import nl.zencode.hagraphs.data.WidgetConfig
import nl.zencode.hagraphs.data.WidgetKind
import nl.zencode.hagraphs.ui.WidgetConfigActivity

/** Draws widgets from what is stored on the device. */
object WidgetUpdater {

    val WidgetKind.provider: Class<out GraphWidgetProvider>
        get() = when (this) {
            WidgetKind.GRAPH -> GraphWidgetProvider::class.java
            WidgetKind.METER -> MeterWidgetProvider::class.java
        }

    private val WidgetKind.layout: Int
        get() = when (this) {
            WidgetKind.GRAPH -> R.layout.widget_graph
            WidgetKind.METER -> R.layout.widget_meter
        }

    private val WidgetKind.label: Int
        get() = when (this) {
            WidgetKind.GRAPH -> R.string.widget_label
            WidgetKind.METER -> R.string.meter_label
        }

    /** The widgets of every kind. */
    fun widgetIds(context: Context): IntArray {
        val manager = AppWidgetManager.getInstance(context)
        return WidgetKind.entries
            .flatMap { manager.getAppWidgetIds(ComponentName(context, it.provider)).asList() }
            .toIntArray()
    }

    fun kind(context: Context, id: Int): WidgetKind {
        val provider = AppWidgetManager.getInstance(context).getAppWidgetInfo(id)?.provider?.className
        return WidgetKind.entries.find { it.provider.name == provider } ?: WidgetKind.GRAPH
    }

    fun update(context: Context, id: Int) {
        val store = Store(context)
        val kind = kind(context, id)
        val config = store.config(id)
        val graph = store.graph(id)
        val failure = store.failure(id)
        val views = RemoteViews(context.packageName, kind.layout)

        views.setOnClickPendingIntent(android.R.id.background, configureIntent(context, id))
        views.setOnClickPendingIntent(R.id.refresh, refreshIntent(context, id))
        views.setViewVisibility(R.id.refresh, if (config == null) View.GONE else View.VISIBLE)
        views.setTextViewText(R.id.title, config?.displayTitle ?: context.getString(kind.label))
        views.setTextViewText(R.id.status, graph?.let { status(context, it, failure != null) }.orEmpty())

        val message = when {
            config == null -> context.getString(R.string.tap_to_set_up)
            graph != null -> null
            failure != null -> failure
            else -> context.getString(R.string.loading)
        }
        views.setTextViewText(R.id.message, message.orEmpty())
        views.setViewVisibility(R.id.message, if (message == null) View.GONE else View.VISIBLE)
        views.setViewVisibility(R.id.graph, if (message == null) View.VISIBLE else View.GONE)
        if (kind == WidgetKind.GRAPH) {
            val value = graph?.series?.singleOrNull()?.let { latestValue(context, it) }
            views.setTextViewText(R.id.value, value.orEmpty())
            views.setViewVisibility(R.id.value, if (value == null || message != null) View.GONE else View.VISIBLE)
        }
        if (config != null && graph != null) {
            setGraph(context, id, kind, views, graph)
            views.setContentDescription(R.id.graph, description(context, kind, config, graph))
        }
        AppWidgetManager.getInstance(context).updateAppWidget(id, views)
    }

    fun showRefreshing(context: Context, id: Int) {
        val views = RemoteViews(context.packageName, kind(context, id).layout)
        views.setTextViewText(R.id.status, context.getString(R.string.refreshing))
        AppWidgetManager.getInstance(context).partiallyUpdateAppWidget(id, views)
    }

    private fun status(context: Context, graph: GraphData, failed: Boolean): String {
        val date = Date(graph.to)
        val time = DateFormat.getTimeFormat(context).format(date)
        if (!failed) return time
        val since = if (DateUtils.isToday(graph.to)) time else DateFormat.getDateFormat(context).format(date)
        return context.getString(R.string.stale, since)
    }

    private fun description(context: Context, kind: WidgetKind, config: WidgetConfig, graph: GraphData): String =
        when (kind) {
            WidgetKind.GRAPH -> context.getString(R.string.graph_description, config.entities.joinToString { it.name })
            WidgetKind.METER -> {
                val value = graph.series.firstOrNull()?.let { latestValue(context, it) }
                    ?: context.getString(R.string.unavailable)
                context.getString(R.string.meter_description, config.displayTitle, value)
            }
        }

    private fun latestValue(context: Context, series: Series): String =
        series.current?.let { formatValue(it, series.entity.unit) } ?: context.getString(R.string.unavailable)

    private fun setGraph(context: Context, id: Int, kind: WidgetKind, views: RemoteViews, graph: GraphData) {
        val metrics = context.resources.displayMetrics
        val size = chartSizeDp(context, id, kind)
        // The system refuses widgets whose bitmaps together exceed 1.5 screens.
        val budget = metrics.widthPixels.toFloat() * metrics.heightPixels * 0.6f
        val pixels = size.width * size.height * metrics.density * metrics.density
        val density = metrics.density * min(1f, sqrt(budget / pixels))

        fun render(palette: ChartPalette): Bitmap = renderWidget(
            context, kind, palette, density, graph, (size.width * density).toInt(), (size.height * density).toInt(),
        )

        if (Build.VERSION.SDK_INT >= 31) {
            // The launcher switches between these when dark mode is toggled.
            views.setIcon(
                R.id.graph, "setImageIcon",
                Icon.createWithBitmap(render(ChartPalette.LIGHT)),
                Icon.createWithBitmap(render(ChartPalette.DARK)),
            )
        } else {
            val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val dark = night == Configuration.UI_MODE_NIGHT_YES
            views.setImageViewBitmap(R.id.graph, render(if (dark) ChartPalette.DARK else ChartPalette.LIGHT))
        }
    }

    /** The space left for the chart; see the layouts for the header, title and paddings. */
    private fun chartSizeDp(context: Context, id: Int, kind: WidgetKind): SizeF {
        val options = AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val width = options.getInt(
            if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,
        ).takeIf { it > 0 } ?: 250
        val height = options.getInt(
            if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT,
        ).takeIf { it > 0 } ?: 110
        val above = when (kind) {
            WidgetKind.GRAPH -> 40 // Header
            WidgetKind.METER -> 40 + 22 + 4 // Header, and title with its margin
        }
        return SizeF((width - 24).coerceAtLeast(60).toFloat(), (height - above - 8).coerceAtLeast(30).toFloat())
    }

    /** A task of its own, so that leaving the settings returns to the home screen. */
    private fun configureIntent(context: Context, id: Int): PendingIntent = PendingIntent.getActivity(
        context, id,
        WidgetConfigActivity.intent(context, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        FLAGS,
    )

    private fun refreshIntent(context: Context, id: Int): PendingIntent = PendingIntent.getBroadcast(
        context, id,
        Intent(context, GraphWidgetProvider::class.java)
            .setAction(GraphWidgetProvider.ACTION_REFRESH)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id),
        FLAGS,
    )

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
}
