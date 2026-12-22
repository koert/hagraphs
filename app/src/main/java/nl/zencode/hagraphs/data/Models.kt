package nl.zencode.hagraphs.data

/** A Home Assistant entity that can be graphed. */
data class Entity(val id: String, val name: String, val unit: String, val state: String = "")

data class WidgetConfig(
    val title: String,
    val entities: List<Entity>,
    val hours: Int,
    val refreshMinutes: Int = REFRESH_OPTIONS.first(),
) {
    val displayTitle: String
        get() = title.ifBlank { entities.joinToString { it.name } }

    companion object {
        /** Four colours stay distinguishable at widget size. */
        const val MAX_ENTITIES = 4
        val RANGES = listOf(1, 6, 24, 72, 168)

        /** In minutes. Starts at 15 because Android does not allow periodic work more often. */
        val REFRESH_OPTIONS = listOf(15, 30, 60, 180, 360)
    }
}

/**
 * What a widget shows. Every kind is fetched and stored the same way, as [GraphData] over
 * [WidgetConfig.hours]; only the drawing differs. A widget's kind follows from its provider.
 */
enum class WidgetKind(val maxEntities: Int) {
    GRAPH(WidgetConfig.MAX_ENTITIES),

    /** The latest value of one entity, on a scale that fits its values over the period. */
    METER(1),
}

/** A value at a moment. [value] is NaN where the entity became unavailable. */
data class Point(val time: Long, val value: Double)

data class Series(val entity: Entity, val points: List<Point>)

/** Everything needed to draw a graph. Times are epoch milliseconds. */
data class GraphData(val from: Long, val to: Long, val series: List<Series>)
