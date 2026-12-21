package nl.zencode.hagraphs.data

/**
 * Reduces a time-ordered stream of points to a few per time bucket while keeping every
 * peak and dip, so that a busy sensor's week of history never sits in memory.
 */
class Downsampler(private val from: Long, private val to: Long, private val buckets: Int = 400) {
    private val out = ArrayList<Point>()
    private var bucket = -1
    private var first: Point? = null
    private var min: Point? = null
    private var max: Point? = null
    private var last: Point? = null

    fun add(time: Long, value: Double) {
        val point = Point(time.coerceIn(from, to), value)
        if (value.isNaN()) {
            flush()
            if (out.lastOrNull()?.value?.isNaN() != true) out += point
            return
        }
        val b = ((point.time - from) * buckets / (to - from).coerceAtLeast(1)).toInt()
        if (b != bucket) {
            flush()
            bucket = b
        }
        if (first == null) first = point
        if (min.let { it == null || value < it.value }) min = point
        if (max.let { it == null || value > it.value }) max = point
        last = point
    }

    fun finish(): List<Point> {
        flush()
        return out
    }

    private fun flush() {
        out += listOfNotNull(first, min, max, last).distinct().sortedBy { it.time }
        first = null
        min = null
        max = null
        last = null
        bucket = -1
    }
}
