package nl.zencode.hagraphs.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import androidx.core.content.edit
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONArray
import org.json.JSONObject

/** Everything the app keeps on the device: the connection, and per widget its settings and last graph. */
class Store(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("hagraphs", Context.MODE_PRIVATE)

    /** Null when not connected yet, or when the stored token can no longer be decrypted. */
    var connection: Connection?
        get() {
            val url = prefs.getString("url", null) ?: return null
            val token = prefs.getString("token", null) ?: return null
            return runCatching { Connection(url, TokenCipher.decrypt(token)) }.getOrNull()
        }
        set(value) = prefs.edit {
            if (value == null) {
                remove("url")
                remove("token")
            } else {
                putString("url", value.url)
                putString("token", TokenCipher.encrypt(value.token))
            }
        }

    fun config(widgetId: Int): WidgetConfig? {
        val json = JSONObject(prefs.getString("widget_$widgetId", null) ?: return null)
        val entities = json.getJSONArray("entities")
        return WidgetConfig(
            json.getString("title"),
            List(entities.length()) { entities.getJSONObject(it).toEntity() },
            json.getInt("hours"),
            // Earlier versions stored minutes.
            json.optInt("refreshSeconds", json.optInt("refreshMinutes", 15) * 60),
        )
    }

    fun saveConfig(widgetId: Int, config: WidgetConfig) {
        val json = JSONObject()
            .put("title", config.title)
            .put("hours", config.hours)
            .put("refreshSeconds", config.refreshSeconds)
            .put("entities", JSONArray(config.entities.map { it.toJson() }))
        prefs.edit { putString("widget_$widgetId", json.toString()) }
        graphFile(widgetId).delete() // It belongs to the previous settings.
        setFailure(widgetId, null)
    }

    fun deleteWidget(widgetId: Int) {
        prefs.edit {
            remove("widget_$widgetId")
            remove("failure_$widgetId")
            remove("history_$widgetId")
        }
        graphFile(widgetId).delete()
    }

    /** When the stored graph's history was last fetched in full, in epoch milliseconds. */
    fun historyTime(widgetId: Int): Long = prefs.getLong("history_$widgetId", 0)

    fun setHistoryTime(widgetId: Int, time: Long) = prefs.edit { putLong("history_$widgetId", time) }

    /** Why the last refresh failed, or null if it succeeded. */
    fun failure(widgetId: Int): String? = prefs.getString("failure_$widgetId", null)

    fun setFailure(widgetId: Int, message: String?) =
        prefs.edit { putString("failure_$widgetId", message) }

    fun graph(widgetId: Int): GraphData? = runCatching {
        val json = JSONObject(graphFile(widgetId).readFully().decodeToString())
        val series = json.getJSONArray("series")
        GraphData(
            json.getLong("from"),
            json.getLong("to"),
            List(series.length()) { i ->
                val s = series.getJSONObject(i)
                val points = s.getJSONArray("points")
                Series(
                    s.getJSONObject("entity").toEntity(),
                    List(points.length() / 2) {
                        Point(points.getLong(it * 2), points.optDouble(it * 2 + 1))
                    },
                )
            },
        )
    }.getOrNull()

    fun saveGraph(widgetId: Int, graph: GraphData) {
        val series = graph.series.map { s ->
            val points = JSONArray()
            s.points.forEach {
                points.put(it.time)
                points.put(if (it.value.isNaN()) JSONObject.NULL else it.value)
            }
            JSONObject().put("entity", s.entity.toJson()).put("points", points)
        }
        val json = JSONObject()
            .put("from", graph.from)
            .put("to", graph.to)
            .put("series", JSONArray(series))
        val file = graphFile(widgetId)
        val out = file.startWrite()
        try {
            out.write(json.toString().encodeToByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    private fun graphFile(widgetId: Int) = AtomicFile(File(app.filesDir, "graph_$widgetId.json"))

    private fun Entity.toJson() = JSONObject().put("id", id).put("name", name).put("unit", unit)

    private fun JSONObject.toEntity() = Entity(getString("id"), getString("name"), getString("unit"))
}

/** Encrypts the access token with a key that cannot leave this device's keystore. */
private object TokenCipher {
    private const val ALIAS = "ha_token"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(plain.encodeToByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String {
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
        return cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }
}
