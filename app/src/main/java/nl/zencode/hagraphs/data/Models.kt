package nl.zencode.hagraphs.data

/** A Home Assistant entity that can be graphed. */
data class Entity(val id: String, val name: String, val unit: String, val state: String = "")

data class WidgetConfig(
    val title: String,
    val entities: List<Entity>,
    val hours: Int,
    val refreshSeconds: Int = REFRESH_OPTIONS.first(),
) {
    val displayTitle: String
        get() = title.ifBlank { entities.joinToString { it.name } }

    /** Faster than WorkManager can refresh, so done with alarms. */
    val isFast: Boolean
        get() = refreshSeconds < SLOWEST_FAST

    companion object {
        /** Four colours stay distinguishable at widget size. */
        const val MAX_ENTITIES = 4
        val RANGES = listOf(1, 6, 24, 72, 168)

        /** In seconds. Starts at 15 minutes because Android does not allow periodic work more often. */
        val REFRESH_OPTIONS = listOf(900, 1_800, 3_600, 10_800, 21_600)

        /** In seconds; below [REFRESH_OPTIONS]. */
        val FAST_REFRESH_OPTIONS = listOf(10, 60, 300)

        private val SLOWEST_FAST = REFRESH_OPTIONS.first()
    }
}

/**
 * What a widget shows. Every kind is fetched and stored the same way, as [GraphData] over
 * [WidgetConfig.hours]; only the drawing differs. A widget's kind follows from its provider.
 */
enum class WidgetKind(val maxEntities: Int, val refreshOptions: List<Int>) {
    GRAPH(WidgetConfig.MAX_ENTITIES, WidgetConfig.REFRESH_OPTIONS),

    /** The latest value of one entity, on a scale that fits its values over the period. */
    METER(1, WidgetConfig.FAST_REFRESH_OPTIONS + WidgetConfig.REFRESH_OPTIONS),
}

/** A value at a moment. [value] is NaN where the entity became unavailable. */
data class Point(val time: Long, val value: Double)

data class Series(val entity: Entity, val points: List<Point>)

/** Everything needed to draw a graph. Times are epoch milliseconds. */
data class GraphData(val from: Long, val to: Long, val series: List<Series>) {

    /**
     * Moves the period to end at [now], [hours] long, and adds the [latest] value of each series
     * there. The value held at the new start is kept, so the line still starts at the left edge.
     */
    fun advance(latest: List<Double>, now: Long, hours: Int): GraphData {
        val start = now - hours * 3_600_000L
        return GraphData(
            start,
            now,
            series.mapIndexed { i, s ->
                val held = s.points.lastOrNull { it.time < start }?.copy(time = start)
                Series(s.entity, listOfNotNull(held) + s.points.filter { it.time in start..<now } + Point(now, latest[i]))
            },
        )
    }
}
