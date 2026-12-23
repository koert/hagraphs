package nl.zencode.hagraphs.ui

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import nl.zencode.hagraphs.data.Connection
import nl.zencode.hagraphs.data.Store
import nl.zencode.hagraphs.data.WidgetConfig
import nl.zencode.hagraphs.data.WidgetKind
import nl.zencode.hagraphs.widget.GraphWidgetProvider
import nl.zencode.hagraphs.widget.MeterWidgetProvider
import nl.zencode.hagraphs.widget.RefreshWorker
import nl.zencode.hagraphs.widget.SmallGraphWidgetProvider
import nl.zencode.hagraphs.widget.WidgetUpdater

class MainActivity : ComponentActivity() {
    private val store by lazy { Store(this) }
    private var url by mutableStateOf<String?>(null)
    private var widgets by mutableStateOf(emptyList<WidgetEntry>())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        url = store.connection?.url
        enableEdgeToEdge()
        setContent {
            AppTheme { MainScreen(url, widgets, onConnected = ::connect, onDisconnect = ::disconnect) }
        }
    }

    override fun onResume() {
        super.onResume()
        // Both can also be changed from a widget's settings.
        url = store.connection?.url
        widgets = WidgetUpdater.widgetIds(this).map { WidgetEntry(it, WidgetUpdater.kind(this, it), store.config(it)) }
    }

    private fun connect(connection: Connection) {
        store.connection = connection
        url = connection.url
        WidgetUpdater.widgetIds(this).forEach { RefreshWorker.refreshNow(this, it) }
    }

    private fun disconnect() {
        store.connection = null
        url = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(
    url: String?,
    widgets: List<WidgetEntry>,
    onConnected: (Connection) -> Unit,
    onDisconnect: () -> Unit,
) {
    Scaffold(topBar = { TopAppBar(title = { Text("HAgraphs") }) }) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (url == null) {
                ConnectForm(onConnected)
            } else {
                Text("Connected to $url")
                Widgets(widgets)
                OutlinedButton(onClick = onDisconnect) { Text("Disconnect") }
            }
        }
    }
}

@Composable
private fun Widgets(widgets: List<WidgetEntry>) {
    val context = LocalContext.current
    Text("Widgets", style = MaterialTheme.typography.titleLarge)
    if (widgets.isEmpty()) {
        Text("No widgets yet. Add one here, or long-press your home screen and choose Widgets.")
    }
    for ((id, kind, config) in widgets) {
        Card(
            Modifier
                .fillMaxWidth()
                .clickable { context.startActivity(WidgetConfigActivity.intent(context, id)) },
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(config?.displayTitle ?: "Not set up yet", style = MaterialTheme.typography.titleMedium)
                if (config != null) {
                    val range = rangeLabel(config.hours)
                    val what = if (kind == WidgetKind.METER) "Meter scaled to the last $range" else "Last $range"
                    Text("$what, refreshed every ${intervalLabel(config.refreshSeconds)}")
                }
            }
        }
    }
    if (AppWidgetManager.getInstance(context).isRequestPinAppWidgetSupported) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { pinWidget(context, GraphWidgetProvider::class.java) }) { Text("Add graph") }
            Button(onClick = { pinWidget(context, SmallGraphWidgetProvider::class.java) }) { Text("Add small graph") }
            Button(onClick = { pinWidget(context, MeterWidgetProvider::class.java) }) { Text("Add meter") }
        }
    }
}

private data class WidgetEntry(val id: Int, val kind: WidgetKind, val config: WidgetConfig?)

private fun pinWidget(context: Context, provider: Class<out GraphWidgetProvider>) {
    AppWidgetManager.getInstance(context).requestPinAppWidget(ComponentName(context, provider), null, null)
}
