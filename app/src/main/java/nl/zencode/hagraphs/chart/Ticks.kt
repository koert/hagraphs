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

/**
 * Round ends for a meter that cover [min] to [max] snugly, at most 5 steps apart. The scale
 * starts at zero when the data is not far from it, and percentages that fit run from 0 to 100.
 */
fun meterScale(min: Double, max: Double, percent: Boolean = false): ValueAxis {
    var low = min
    var high = max
    if (percent && low >= 0 && high <= 100) {
        low = 0.0
        high = 100.0
    }
    if (high - low <= abs(high) * 1e-9) { // Flat: give it some room.
        val pad = if (high == 0.0) 1.0 else abs(high) * 0.1
        low -= pad
        high += pad
    }
    val range = high - low
    if (low > 0 && low < range) low = 0.0
    if (high < 0 && -high < range) high = 0.0
    var exponent = floor(log10(range / 5)).toInt()
    while (true) {
        for (m in intArrayOf(1, 2, 5)) {
            val step = m * 10.0.pow(exponent)
            // The small slack keeps rounding errors from adding a step.
            val first = floor(low / step + 1e-9)
            val last = ceil(high / step - 1e-9)
            if (last - first <= 5) {
                val ticks = List((last - first).toInt() + 1) { (first + it) * step }
                return ValueAxis(ticks.first(), ticks.last(), ticks, maxOf(0, -exponent))
            }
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
