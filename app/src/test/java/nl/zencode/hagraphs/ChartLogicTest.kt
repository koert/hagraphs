package nl.zencode.hagraphs

import java.time.Instant
import java.time.ZoneId
import nl.zencode.hagraphs.chart.meterScale
import nl.zencode.hagraphs.chart.timeTicks
import nl.zencode.hagraphs.chart.valueAxis
import nl.zencode.hagraphs.data.Downsampler
import nl.zencode.hagraphs.data.Entity
import nl.zencode.hagraphs.data.GraphData
import nl.zencode.hagraphs.data.HaClient
import nl.zencode.hagraphs.data.Point
import nl.zencode.hagraphs.data.Series
import nl.zencode.hagraphs.widget.WidgetUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartLogicTest {
    @Test
    fun graphsOneRowHighAreCompact() {
        assertTrue(WidgetUpdater.isCompactSize(150, 60))
        assertTrue(WidgetUpdater.isCompactSize(180, 118))
        assertFalse(WidgetUpdater.isCompactSize(180, 150))
        assertFalse(WidgetUpdater.isCompactSize(250, 110))
    }

    @Test
    fun valueAxisFitsTheDataWithRoundTicks() {
        val axis = valueAxis(18.3, 21.9, 5)
        assertEquals(listOf(19.0, 20.0, 21.0, 22.0), axis.ticks)
        assertEquals(0, axis.decimals)
    }

    @Test(timeout = 5_000)
    fun valueAxisAlwaysCoversTheDataAndHasTicks() {
        val ranges = listOf(0.0 to 0.0, 5.0 to 5.0, -5.0 to -5.0, -3.2 to 0.1, 1e9 to 1e9 + 50, 0.0 to 1e-4) +
            (1..300).map { 0.37 * it to 0.37 * it + 1.13 * (it % 17 + 1) }
        for ((lo, hi) in ranges) {
            for (n in 1..6) {
                val axis = valueAxis(lo, hi, n)
                assertTrue("$axis", axis.low < lo && axis.high > hi)
                assertTrue("$axis", axis.ticks.size in 1..maxOf(n, 3))
                assertTrue("$axis", axis.ticks.all { it in axis.low..axis.high })
            }
        }
    }

    @Test
    fun meterScaleHasRoundEnds() {
        val temperature = meterScale(18.3, 21.9)
        assertEquals(18.0, temperature.low, 1e-9)
        assertEquals(22.0, temperature.high, 1e-9)
        assertEquals(0, temperature.decimals)
        // Close to zero, so the scale starts there.
        val power = meterScale(50.0, 2_870.0)
        assertEquals(0.0, power.low, 0.0)
        assertEquals(3_000.0, power.high, 1e-9)
        val belowZero = meterScale(-12.5, -3.0)
        assertEquals(-15.0, belowZero.low, 1e-9)
        assertEquals(0.0, belowZero.high, 0.0)
    }

    @Test
    fun meterScaleShowsPercentagesOutOf100() {
        val battery = meterScale(72.0, 81.0, percent = true)
        assertEquals(0.0, battery.low, 0.0)
        assertEquals(100.0, battery.high, 1e-9)
        val humidity = meterScale(72.0, 81.0)
        assertEquals(72.0, humidity.low, 1e-9)
        assertEquals(82.0, humidity.high, 1e-9)
    }

    @Test(timeout = 5_000)
    fun meterScaleAlwaysCoversTheData() {
        val ranges = listOf(0.0 to 0.0, 5.0 to 5.0, -5.0 to -5.0, 0.3 to 0.3, -3.2 to 0.1, 1e9 to 1e9 + 50, 0.0 to 1e-4) +
            (1..300).map { 0.37 * it - 40 to 0.37 * it - 40 + 1.13 * (it % 17) }
        for ((lo, hi) in ranges) {
            val scale = meterScale(lo, hi)
            val slack = (scale.high - scale.low) * 1e-9
            assertTrue("$lo..$hi: $scale", scale.low < scale.high)
            assertTrue("$lo..$hi: $scale", scale.low <= lo + slack && scale.high >= hi - slack)
            assertTrue("$lo..$hi: $scale", scale.ticks.size in 2..6)
        }
    }

    @Test
    fun timeTicksStayOnRoundHoursAcrossDaylightSaving() {
        val from = Instant.parse("2026-03-28T12:00:00Z").toEpochMilli()
        val ticks = timeTicks(from, from + 24 * 3_600_000, 4, ZoneId.of("Europe/Amsterdam"))
        assertEquals(listOf(18, 0, 6, 12), ticks.map { it.hour })
    }

    @Test
    fun downsamplingKeepsPeaksAndTheLastValue() {
        val sampler = Downsampler(0, 1_000_000, 100)
        for (t in 0L..1_000_000L) sampler.add(t, if (t == 543_210L) 99.0 else (t % 7).toDouble())
        val points = sampler.finish()
        assertTrue(points.size <= 404)
        assertEquals(543_210L, points.maxBy { it.value }.time)
        assertEquals(1_000_000L, points.last().time)
        assertEquals(points.sortedBy { it.time }, points)
    }

    @Test
    fun downsamplingKeepsGaps() {
        val sampler = Downsampler(0, 100, 10)
        sampler.add(-50, 1.0)
        sampler.add(20, Double.NaN)
        sampler.add(21, Double.NaN)
        sampler.add(60, 2.0)
        val points = sampler.finish()
        assertEquals(listOf(0L, 20L, 60L), points.map { it.time })
        assertTrue(points[1].value.isNaN())
    }

    @Test
    fun advanceMovesThePeriodAndAddsTheLatestValue() {
        val entity = Entity("sensor.a", "A", "W")
        val graph = GraphData(0, 100, listOf(Series(entity, listOf(Point(10, 1.0), Point(40, 2.0), Point(90, 3.0)))))
        val hour = 3_600_000L
        val moved = graph.advance(listOf(4.0), now = hour + 50, hours = 1)
        assertEquals(50L, moved.from)
        assertEquals(hour + 50, moved.to)
        // The value held at the new start stays, at the start; older points go.
        assertEquals(
            listOf(Point(50, 2.0), Point(90, 3.0), Point(hour + 50, 4.0)),
            moved.series.single().points,
        )
    }

    @Test
    fun urlsAreNormalized() {
        assertEquals("http://ha.local:8123", HaClient.normalizeUrl(" http://ha.local:8123/lovelace/0 "))
        assertEquals("https://ha.example.com", HaClient.normalizeUrl("https://ha.example.com/"))
        assertNull(HaClient.normalizeUrl("ha.local:8123"))
        assertNull(HaClient.normalizeUrl("192.168.1.2:8123"))
        assertNull(HaClient.normalizeUrl(""))
    }
}
