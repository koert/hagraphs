package nl.zencode.hagraphs

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import nl.zencode.hagraphs.chart.ChartPalette
import nl.zencode.hagraphs.chart.ChartRenderer
import nl.zencode.hagraphs.chart.MeterRenderer
import nl.zencode.hagraphs.data.Connection
import nl.zencode.hagraphs.data.Entity
import nl.zencode.hagraphs.data.GraphData
import nl.zencode.hagraphs.data.HaClient
import nl.zencode.hagraphs.data.Point
import nl.zencode.hagraphs.data.Series
import nl.zencode.hagraphs.data.Store
import nl.zencode.hagraphs.data.WidgetConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Covers the code that needs Android's own JSON classes. */
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    @Test
    fun parsesMinimalHistoryResponse() {
        val from = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        val json = """[[
            {"entity_id":"sensor.a","state":"1.5","attributes":{"x":null},"last_changed":"2026-01-01T00:00:00+00:00"},
            {"state":"unavailable","last_changed":"2026-01-01T01:00:00.123456+00:00"},
            {"state":"2","last_changed":"2026-01-01T02:00:00+00:00"}]]"""
        val points = HaClient.parseHistory(json.byteInputStream(), from, from + 86_400_000).getValue("sensor.a")
        assertEquals(listOf(1.5, Double.NaN, 2.0), points.map { it.value })
        assertEquals(from + 7_200_000, points.last().time)
    }

    @Test
    fun parsesASingleState() {
        val json = """{"entity_id":"sensor.a","state":"21.5","attributes":{"unit_of_measurement":"°C"}}"""
        assertEquals(21.5, HaClient.parseState(json.byteInputStream()), 0.0)
        assertTrue(HaClient.parseState("""{"state":"unavailable"}""".byteInputStream()).isNaN())
    }

    @Test
    fun keepsOnlyNumericEntities() {
        val json = """[
            {"entity_id":"sensor.t","state":"unavailable","attributes":{"friendly_name":"T","unit_of_measurement":"°C"}},
            {"entity_id":"counter.c","state":"3","attributes":{}},
            {"entity_id":"light.l","state":"on","attributes":{"friendly_name":null}}]"""
        assertEquals(
            listOf(Entity("sensor.t", "T", "°C", "unavailable"), Entity("counter.c", "counter.c", "", "3")),
            HaClient.parseEntities(json.byteInputStream()),
        )
    }

    @Test
    fun storesConfigAndGraph() {
        val store = Store(InstrumentationRegistry.getInstrumentation().targetContext)
        val id = -42
        val entity = Entity("sensor.a", "A", "W")
        val config = WidgetConfig("Title", listOf(entity), 24, 10)
        val graph = GraphData(1, 9, listOf(Series(entity, listOf(Point(1, 1.0), Point(2, Double.NaN), Point(3, 2.5)))))
        store.saveConfig(id, config)
        store.saveGraph(id, graph)
        assertEquals(config, store.config(id))
        assertEquals(graph, store.graph(id))
        store.deleteWidget(id)
        assertNull(store.config(id))
        assertNull(store.graph(id))
    }

    @Test
    fun meterDrawsAtEverySize() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val entity = Entity("sensor.p", "Power", "W")
        val graphs = listOf(
            GraphData(0, 10, listOf(Series(entity, listOf(Point(0, 120.0), Point(5, 2_400.0), Point(10, 860.0))))),
            GraphData(0, 10, listOf(Series(entity, listOf(Point(0, 120.0), Point(10, Double.NaN))))),
            GraphData(0, 10, listOf(Series(entity, emptyList()))),
        )
        val sizes = listOf(20 to 20, 200 to 150, 150 to 300, 600 to 80, 900 to 60, 1 to 1)
        for (graph in graphs) for ((width, height) in sizes) for (palette in ChartPalette.entries) {
            val bitmap = MeterRenderer(context, palette, 2.6f).render(graph, width, height)
            assertEquals(width, bitmap.width)
            assertEquals(height, bitmap.height)
        }
    }

    @Test
    fun compactGraphDrawsAtEverySize() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val power = Series(Entity("sensor.p", "Power", "W"), listOf(Point(0, 120.0), Point(5, 2_400.0), Point(10, 860.0)))
        val gone = Series(Entity("sensor.t", "Outside", "°C"), listOf(Point(0, 12.0), Point(10, Double.NaN)))
        val empty = Series(Entity("sensor.h", "Humidity", "%"), emptyList())
        val graphs = listOf(listOf(power), listOf(power, gone, empty), listOf(empty), emptyList())
        for (series in graphs) for ((width, height) in listOf(320 to 90, 900 to 60, 20 to 20, 1 to 1)) {
            val bitmap = ChartRenderer(context, ChartPalette.LIGHT, 2.6f)
                .render(GraphData(0, 10, series), width, height, compact = true)
            assertEquals(width, bitmap.width)
            assertEquals(height, bitmap.height)
        }
    }

    @Test
    fun fallsBackToTemplateWhenTheStateListFails() = runBlocking {
        val requests = ArrayList<String>()
        val answers = listOf(
            "500 Internal Server Error" to "broken",
            "200 OK" to """[{"entity_id":"sensor.a","state":"1","attributes":{"friendly_name":"A","unit_of_measurement":"W"}}]""",
        )
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            thread {
                for ((status, body) in answers) server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    requests += reader.readLine()
                    var length = 0
                    while (true) {
                        val header = reader.readLine()
                        if (header.isEmpty()) break
                        if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
                    }
                    repeat(length) { reader.read() }
                    socket.getOutputStream().write(
                        "HTTP/1.1 $status\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray(),
                    )
                }
            }
            val entities = HaClient(Connection("http://127.0.0.1:${server.localPort}", "t")).numericEntities()
            assertEquals(listOf(Entity("sensor.a", "A", "W", "1")), entities)
        }
        assertEquals(listOf("GET /api/states HTTP/1.1", "POST /api/template HTTP/1.1"), requests)
    }
}
