package nl.zencode.hagraphs.chart

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** The range an axis covers, and the round values within it to label. */
data class ValueAxis(val low: Double, val high: Double, val ticks: List<Double>, val decimals: Int)

/** An axis that fits the data closely, with one up to [maxTicks] (at least 3) round values. */
fun valueAxis(min: Double, max: Double, maxTicks: Int): ValueAxis {
    val range = max - min
    val pad = when {
        range > abs(max) * 1e-9 -> range * 0.06
        max == 0.0 -> 1.0
        else -> abs(max) * 0.05 // Flat line: give it some room.
    }
    val low = min - pad
    val high = max + pad
    // Fewer than 3 would let the 2 to 5 step jump over every round value.
    val limit = maxTicks.coerceAtLeast(3)
    var exponent = floor(log10((high - low) / (limit + 1))).toInt()
    while (true) {
        for (m in intArrayOf(1, 2, 5)) {
            val step = m * 10.0.pow(exponent)
            val first = ceil(low / step)
            val count = (floor(high / step) - first).toInt() + 1
            if (count <= limit) return ValueAxis(low, high, List(count) { (first + it) * step }, maxOf(0, -exponent))
        }
        exponent++
    }
}

private const val DAY = 24 * 60
private val STEPS = intArrayOf(5, 10, 15, 30, 60, 120, 180, 360, 720, DAY, 2 * DAY)

/** Moments on round local times between [from] and [to], at most about [maxCount] of them. */
fun timeTicks(from: Long, to: Long, maxCount: Int, zone: ZoneId): List<ZonedDateTime> {
    val minutes = (to - from) / 60_000
    val step = STEPS.firstOrNull { minutes / it <= maxCount } ?: return emptyList()
    val result = ArrayList<ZonedDateTime>()
    var day = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
    val lastDay = Instant.ofEpochMilli(to).atZone(zone).toLocalDate()
    // Per day, so that ticks stay on round hours across a daylight saving change.
    while (day <= lastDay) {
        if (step <= DAY || day.toEpochDay() % (step / DAY) == 0L) {
            for (m in 0 until DAY step step) {
                val t = day.atTime(LocalTime.ofSecondOfDay(m * 60L)).atZone(zone)
                if (t.toInstant().toEpochMilli() in from..to) result += t
            }
        }
        day = day.plusDays(1)
    }
    return result
}
