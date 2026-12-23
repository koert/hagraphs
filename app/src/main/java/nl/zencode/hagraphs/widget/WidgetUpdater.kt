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

    /** The entries in the launcher's widget list; those of one kind differ only in their initial size. */
    private val WidgetKind.providers: List<Class<out GraphWidgetProvider>>
        get() = when (this) {
            WidgetKind.GRAPH -> listOf(GraphWidgetProvider::class.java, SmallGraphWidgetProvider::class.java)
            WidgetKind.METER -> listOf(MeterWidgetProvider::class.java)
        }

    private fun layout(kind: WidgetKind, compact: Boolean): Int = when (kind) {
        WidgetKind.GRAPH -> if (compact) R.layout.widget_graph_compact else R.layout.widget_graph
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
            .flatMap { it.providers }
            .flatMap { manager.getAppWidgetIds(ComponentName(context, it)).asList() }
            .toIntArray()
    }

    fun kind(context: Context, id: Int): WidgetKind {
        val provider = AppWidgetManager.getInstance(context).getAppWidgetInfo(id)?.provider?.className
        return WidgetKind.entries.find { kind -> kind.providers.any { it.name == provider } } ?: WidgetKind.GRAPH
    }

    fun update(context: Context, id: Int) {
        val store = Store(context)
        val kind = kind(context, id)
        val config = store.config(id)
        val graph = store.graph(id)
        val failure = store.failure(id)
        val compact = isCompact(context, id, kind)
        val views = RemoteViews(context.packageName, layout(kind, compact))

        views.setOnClickPendingIntent(android.R.id.background, configureIntent(context, id))
        val title = config?.displayTitle ?: context.getString(kind.label)
        val status = graph?.let { status(context, it, failure != null) }
        // A narrow graph has no room for the time too, but that it is old matters more than its title.
        val narrow = compact || isNarrow(context, id, kind)
        views.setTextViewText(R.id.title, if (narrow && failure != null && status != null) status else title)
        if (!compact) {
            views.setOnClickPendingIntent(R.id.refresh, refreshIntent(context, id))
            views.setViewVisibility(R.id.refresh, if (config == null) View.GONE else View.VISIBLE)
            views.setTextViewText(R.id.status, status.orEmpty())
            views.setViewVisibility(R.id.status, if (narrow) View.GONE else View.VISIBLE)
        }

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
            setGraph(context, id, kind, compact, views, graph)
            views.setContentDescription(R.id.graph, description(context, kind, config, graph))
        }
        AppWidgetManager.getInstance(context).updateAppWidget(id, views)
    }

    fun showRefreshing(context: Context, id: Int) {
        val kind = kind(context, id)
        val compact = isCompact(context, id, kind)
        if (compact) return // It has no refresh button or status.
        val views = RemoteViews(context.packageName, layout(kind, compact))
        views.setTextViewText(R.id.status, context.getString(R.string.refreshing))
        views.setViewVisibility(R.id.status, View.VISIBLE)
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

    private fun setGraph(context: Context, id: Int, kind: WidgetKind, compact: Boolean, views: RemoteViews, graph: GraphData) {
        val metrics = context.resources.displayMetrics
        val size = chartSizeDp(context, id, kind, compact)
        // The system refuses widgets whose bitmaps together exceed 1.5 screens.
        val budget = metrics.widthPixels.toFloat() * metrics.heightPixels * 0.6f
        val pixels = size.width * size.height * metrics.density * metrics.density
        val density = metrics.density * min(1f, sqrt(budget / pixels))

        fun render(palette: ChartPalette): Bitmap = renderWidget(
            context, kind, palette, density, graph, (size.width * density).toInt(), (size.height * density).toInt(),
            compact,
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

    /**
     * Whether a graph is too small for its header and axes. This goes by the size in portrait
     * whatever the orientation is now: a refresh while the phone is held sideways must not change
     * the layout of a widget that is next seen on an upright home screen.
     */
    private fun isCompact(context: Context, id: Int, kind: WidgetKind): Boolean {
        if (kind != WidgetKind.GRAPH) return false
        val size = widgetSizeDp(context, id, landscape = false)
        return isCompactSize(size.width.toInt(), size.height.toInt())
    }

    /** One row is 60 to 120 dp high, depending on the launcher; a narrow header needs more room. */
    internal fun isCompactSize(width: Int, height: Int): Boolean = height < if (width < NARROW) 130 else 100

    private fun isNarrow(context: Context, id: Int, kind: WidgetKind): Boolean =
        kind == WidgetKind.GRAPH && widgetSizeDp(context, id, landscape = false).width < NARROW

    /** The widget's size, or its initial one if the launcher does not tell. */
    private fun widgetSizeDp(context: Context, id: Int, landscape: Boolean): SizeF {
        val manager = AppWidgetManager.getInstance(context)
        val options = manager.getAppWidgetOptions(id)
        val info = manager.getAppWidgetInfo(id)
        val density = context.resources.displayMetrics.density
        val width = options.getInt(
            if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,
        ).takeIf { it > 0 }?.toFloat() ?: info?.let { it.minWidth / density } ?: 250f
        val height = options.getInt(
            if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT,
        ).takeIf { it > 0 }?.toFloat() ?: info?.let { it.minHeight / density } ?: 110f
        return SizeF(width, height)
    }

    /** The space left for the chart; see the layouts for the header, title and paddings. */
    private fun chartSizeDp(context: Context, id: Int, kind: WidgetKind, compact: Boolean): SizeF {
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val size = widgetSizeDp(context, id, landscape)
        val around = when {
            compact -> 6 + 20 + 6 // Header, and padding above and below
            kind == WidgetKind.METER -> 40 + 22 + 4 + 8 // Header, title with its margin, and padding
            else -> 40 + 8 // Header and padding
        }
        return SizeF((size.width - 24).coerceAtLeast(60f), (size.height - around).coerceAtLeast(if (compact) 16f else 30f))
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

    /** Below this width in dp, a graph's header has no room for the time of the last refresh. */
    private const val NARROW = 220

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
}
