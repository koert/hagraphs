package nl.zencode.hagraphs.data

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class Connection(val url: String, val token: String)

/** A failure with a message that can be shown to the user as is. */
open class HaException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Home Assistant itself failed to handle the request. */
private class ServerErrorException(message: String) : HaException(message)

/** Minimal client for the Home Assistant REST API. */
class HaClient(private val connection: Connection) {

    /** All entities with a numeric value, sorted by name. */
    suspend fun numericEntities(): List<Entity> {
        val entities = try {
            request("/api/states") { parseEntities(it) }
        } catch (original: ServerErrorException) {
            // One attribute that Home Assistant cannot serialize breaks its whole list of states.
            // A template can return just the fields needed here, without touching the others.
            try {
                request("/api/template", entitiesTemplate()) { parseEntities(it) }
            } catch (e: HaException) {
                throw HaException("${original.message} (Fallback: ${e.message})", original)
            }
        }
        return entities.sortedBy { it.name.lowercase() }
    }

    suspend fun history(entities: List<Entity>, hours: Int): GraphData {
        val to = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        val from = to.minus(hours.toLong(), ChronoUnit.HOURS)
        val ids = encode(entities.joinToString(",") { it.id })
        val path = "/api/history/period/$from?end_time=${encode(to.toString())}" +
            "&filter_entity_id=$ids&minimal_response&no_attributes"
        val points = request(path) { parseHistory(it, from.toEpochMilli(), to.toEpochMilli()) }
        return GraphData(
            from.toEpochMilli(),
            to.toEpochMilli(),
            entities.map { Series(it, points[it.id].orEmpty()) },
        )
    }

    /** The current value of each entity, NaN where it is unavailable. */
    suspend fun currentValues(entities: List<Entity>): List<Double> = entities.map {
        request("/api/states/${encode(it.id)}", notFound = "${it.name} no longer exists in Home Assistant.") { input ->
            parseState(input)
        }
    }

    private suspend fun <T> request(
        path: String,
        body: String? = null,
        notFound: String = "No Home Assistant API found at this address.",
        parse: (InputStream) -> T,
    ): T =
        withContext(Dispatchers.IO) {
            try {
                val http = URL(connection.url + path).openConnection() as HttpURLConnection
                try {
                    http.connectTimeout = 10_000
                    http.readTimeout = 45_000
                    // Following a redirect could hand the token to another server.
                    http.instanceFollowRedirects = false
                    http.setRequestProperty("Authorization", "Bearer ${connection.token}")
                    if (body != null) {
                        http.doOutput = true
                        http.setRequestProperty("Content-Type", "application/json")
                        http.outputStream.use { it.write(body.encodeToByteArray()) }
                    }
                    when (val code = http.responseCode) {
                        200 -> http.inputStream.use(parse)
                        401 -> throw HaException("Home Assistant rejected the access token.")
                        in 300..399 -> throw HaException(
                            "The server redirects to ${http.getHeaderField("Location")}. Use that address instead.",
                        )
                        404 -> throw HaException(notFound)
                        else -> {
                            val detail = http.errorStream?.use { it.reader().readText() }.orEmpty().trim().take(200)
                            val message = "Home Assistant answered with error $code on ${path.substringBefore('?')}. $detail"
                            throw if (code >= 500) ServerErrorException(message) else HaException(message)
                        }
                    }
                } finally {
                    http.disconnect()
                }
            } catch (e: UnknownHostException) {
                throw HaException("Server not found. Check the address and your network.", e)
            } catch (e: SocketTimeoutException) {
                throw HaException("The server did not respond in time.", e)
            } catch (e: SSLException) {
                throw HaException("No secure connection possible: ${e.message}", e)
            } catch (e: IOException) {
                throw HaException("Could not connect: ${e.message}", e)
            } catch (e: IllegalStateException) { // JsonReader: valid JSON of the wrong shape
                throw HaException("This does not look like a Home Assistant server.", e)
            } catch (e: IllegalArgumentException) { // A token with characters not allowed in a header
                throw HaException("The access token contains invalid characters.", e)
            }
        }

    companion object {
        /** Renders the same shape as /api/states, with only the fields that parseEntities reads. */
        private fun entitiesTemplate(): String = JSONObject().put(
            "template",
            """
            {%- set ns = namespace(items=[]) -%}
            {%- for s in states -%}
              {%- set unit = s.attributes.get('unit_of_measurement') -%}
              {%- if unit is not none or is_number(s.state) -%}
                {%- set ns.items = ns.items + [{
                  'entity_id': s.entity_id,
                  'state': s.state,
                  'attributes': {
                    'friendly_name': s.name | string,
                    'unit_of_measurement': none if unit is none else unit | string
                  }
                }] -%}
              {%- endif -%}
            {%- endfor -%}
            {{ ns.items | to_json }}
            """.trimIndent(),
        ).toString()

        /** Returns the base address, or null if [input] is not a usable http(s) address. */
        fun normalizeUrl(input: String): String? {
            val uri = runCatching { URI(input.trim()) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            if (uri.host.isNullOrEmpty() || uri.userInfo != null) return null
            val port = if (uri.port == -1) "" else ":${uri.port}"
            return "$scheme://${uri.host}$port"
        }

        private fun encode(s: String) = URLEncoder.encode(s, "UTF-8")

        fun parseEntities(input: InputStream): List<Entity> {
            val result = ArrayList<Entity>()
            JsonReader(input.reader()).use { r ->
                r.beginArray()
                while (r.hasNext()) {
                    var id = ""
                    var state = ""
                    var name: String? = null
                    var unit: String? = null
                    r.beginObject()
                    while (r.hasNext()) when (r.nextName()) {
                        "entity_id" -> id = r.stringOrNull().orEmpty()
                        "state" -> state = r.stringOrNull().orEmpty()
                        "attributes" -> {
                            r.beginObject()
                            while (r.hasNext()) when (r.nextName()) {
                                "friendly_name" -> name = r.stringOrNull()
                                "unit_of_measurement" -> unit = r.stringOrNull()
                                else -> r.skipValue()
                            }
                            r.endObject()
                        }
                        else -> r.skipValue()
                    }
                    r.endObject()
                    if (id.isNotEmpty() && (unit != null || !parseValue(state).isNaN())) {
                        result += Entity(id, name ?: id, unit.orEmpty(), state)
                    }
                }
                r.endArray()
            }
            return result
        }

        /** Parses a history response into downsampled points per entity id. */
        fun parseHistory(input: InputStream, from: Long, to: Long): Map<String, List<Point>> {
            val result = HashMap<String, List<Point>>()
            JsonReader(input.reader()).use { r ->
                r.beginArray()
                while (r.hasNext()) {
                    // With minimal_response only the first entry carries the entity id.
                    var id: String? = null
                    val sampler = Downsampler(from, to)
                    r.beginArray()
                    while (r.hasNext()) {
                        var state: String? = null
                        var changed: String? = null
                        var updated: String? = null
                        r.beginObject()
                        while (r.hasNext()) when (r.nextName()) {
                            "entity_id" -> id = r.stringOrNull() ?: id
                            "state" -> state = r.stringOrNull()
                            "last_changed" -> changed = r.stringOrNull()
                            "last_updated" -> updated = r.stringOrNull()
                            else -> r.skipValue()
                        }
                        r.endObject()
                        val time = (changed ?: updated)?.let(::parseTime)
                        if (time != null) sampler.add(time, parseValue(state))
                    }
                    r.endArray()
                    id?.let { result[it] = sampler.finish() }
                }
                r.endArray()
            }
            return result
        }

        /** Parses the value from a single state, as /api/states/<entity_id> returns it. */
        fun parseState(input: InputStream): Double {
            var state: String? = null
            JsonReader(input.reader()).use { r ->
                r.beginObject()
                while (r.hasNext()) {
                    if (r.nextName() == "state") state = r.stringOrNull() else r.skipValue()
                }
                r.endObject()
            }
            return parseValue(state)
        }

        private fun parseTime(s: String): Long? =
            runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()

        private fun parseValue(state: String?): Double =
            state?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: Double.NaN

        private fun JsonReader.stringOrNull(): String? = when (peek()) {
            JsonToken.STRING, JsonToken.NUMBER -> nextString()
            else -> {
                skipValue()
                null
            }
        }
    }
}
