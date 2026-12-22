package nl.zencode.hagraphs.ui

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nl.zencode.hagraphs.chart.ChartPalette
import nl.zencode.hagraphs.chart.renderWidget
import nl.zencode.hagraphs.data.Connection
import nl.zencode.hagraphs.data.Entity
import nl.zencode.hagraphs.data.GraphData
import nl.zencode.hagraphs.data.HaClient
import nl.zencode.hagraphs.data.HaException
import nl.zencode.hagraphs.data.Store
import nl.zencode.hagraphs.data.WidgetConfig
import nl.zencode.hagraphs.data.WidgetKind
import nl.zencode.hagraphs.widget.FastRefreshReceiver
import nl.zencode.hagraphs.widget.RefreshWorker
import nl.zencode.hagraphs.widget.WidgetUpdater

/** Opened by the launcher for a new widget, and by tapping an existing one. */
class WidgetConfigActivity : ComponentActivity() {
    private val model: ConfigModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        // Leaving without saving makes the launcher drop a new widget.
        setResult(Activity.RESULT_CANCELED, result)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        model.open(id)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                ConfigScreen(model) {
                    model.save(id)
                    setResult(Activity.RESULT_OK, result)
                    finish()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        model.checkExactAlarms()
    }

    companion object {
        fun intent(context: Context, widgetId: Int): Intent =
            Intent(context, WidgetConfigActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
    }
}

class ConfigModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private var opened = false

    var connection by mutableStateOf(store.connection)
        private set
    var entities by mutableStateOf<List<Entity>?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var title by mutableStateOf("")
    var hours by mutableStateOf(24)
    var refreshSeconds by mutableStateOf(WidgetConfig.REFRESH_OPTIONS.first())
    var selected by mutableStateOf(emptyList<Entity>())
        private set
    var kind by mutableStateOf(WidgetKind.GRAPH)
        private set
    var exactAlarms by mutableStateOf(FastRefreshReceiver.canScheduleExact(app))
        private set

    /** The user may have granted or revoked the permission in the system settings. */
    fun checkExactAlarms() {
        exactAlarms = FastRefreshReceiver.canScheduleExact(getApplication())
    }

    fun open(widgetId: Int) {
        if (opened) return
        opened = true
        kind = WidgetUpdater.kind(getApplication(), widgetId)
        store.config(widgetId)?.let {
            title = it.title
            hours = it.hours
            if (it.refreshSeconds in kind.refreshOptions) refreshSeconds = it.refreshSeconds
            selected = it.entities.take(kind.maxEntities)
        }
        load()
    }

    fun connect(new: Connection) {
        store.connection = new
        connection = new
        load()
    }

    fun load() {
        val client = HaClient(connection ?: return)
        error = null
        viewModelScope.launch {
            try {
                val loaded = client.numericEntities()
                entities = loaded
                // Pick up renames and unit changes made in Home Assistant.
                selected = selected.map { old -> loaded.find { it.id == old.id } ?: old }
            } catch (e: HaException) {
                error = e.message
            }
        }
    }

    fun toggle(entity: Entity) {
        selected = when {
            selected.any { it.id == entity.id } -> selected.filterNot { it.id == entity.id }
            kind.maxEntities == 1 -> listOf(entity)
            else -> selected + entity
        }
    }

    fun save(widgetId: Int) {
        val entities = selected.map { it.copy(state = "") }
        store.saveConfig(widgetId, WidgetConfig(title.trim(), entities, hours, refreshSeconds))
        WidgetUpdater.update(getApplication(), widgetId)
        RefreshWorker.reschedule(getApplication(), widgetId)
        RefreshWorker.refreshNow(getApplication(), widgetId)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfigScreen(model: ConfigModel, onSave: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (model.kind == WidgetKind.METER) "Configure meter" else "Configure graph") },
                actions = {
                    Button(
                        onClick = onSave,
                        enabled = model.selected.isNotEmpty(),
                        modifier = Modifier.padding(end = 8.dp),
                    ) { Text("Save") }
                },
            )
        },
    ) { padding ->
        val modifier = Modifier
            .padding(padding)
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = 16.dp)
        if (model.connection == null) {
            Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                ConnectForm(model::connect)
            }
        } else {
            Settings(model, modifier)
        }
    }
}

@Composable
private fun Settings(model: ConfigModel, modifier: Modifier) {
    var search by rememberSaveable { mutableStateOf("") }
    val entities = model.entities
    val single = model.kind.maxEntities == 1
    // Selected ones stay on top, also when they no longer exist in Home Assistant.
    val shown = remember(entities, model.selected, search) {
        val ids = model.selected.map { it.id }.toSet()
        model.selected + entities.orEmpty().filter {
            it.id !in ids && (it.name.contains(search, true) || it.id.contains(search, true))
        }
    }
    LazyColumn(modifier) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Preview(model)
                val rangeTitle = if (single) "Fit the scale to the last" else "Show the last"
                Choice(rangeTitle, WidgetConfig.RANGES, model.hours, ::rangeLabel) { model.hours = it }
                Choice("Refresh every", model.kind.refreshOptions, model.refreshSeconds, ::intervalLabel) {
                    model.refreshSeconds = it
                }
                val fast = model.refreshSeconds < WidgetConfig.REFRESH_OPTIONS.first()
                if (Build.VERSION.SDK_INT >= 31 && fast && !model.exactAlarms) {
                    ExactAlarmPrompt()
                }
                OutlinedTextField(
                    value = model.title,
                    onValueChange = { model.title = it },
                    label = { Text("Title (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Search entities") },
                    supportingText = { Text(if (single) "Choose one" else "Choose up to ${model.kind.maxEntities}") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        items(shown, key = { it.id }) { entity ->
            val checked = model.selected.any { it.id == entity.id }
            EntityRow(
                entity, checked, single,
                enabled = checked || single || model.selected.size < model.kind.maxEntities,
            ) { model.toggle(entity) }
        }
        item {
            val error = model.error
            Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) {
                when {
                    error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = model::load) { Text("Try again") }
                    }
                    entities == null -> CircularProgressIndicator()
                    shown.isEmpty() -> Text("No numeric entities found")
                }
            }
        }
    }
}

/** Only needed from Android 12; before that apps may set exact alarms without asking. */
@RequiresApi(31)
@Composable
private fun ExactAlarmPrompt() {
    val context = LocalContext.current
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "To refresh on time this often, HAgraphs needs to set alarms. They only fire while your " +
                    "phone is awake, so they do not drain the battery. Without them, refreshes may come " +
                    "minutes late.",
            )
            TextButton(
                onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri()),
                    )
                },
            ) { Text("Allow alarms") }
        }
    }
}

@Composable
private fun Choice(title: String, options: List<Int>, selected: Int, label: (Int) -> String, onSelect: (Int) -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (option in options) {
                FilterChip(
                    selected = selected == option,
                    onClick = { onSelect(option) },
                    label = { Text(label(option)) },
                )
            }
        }
    }
}

@Composable
private fun EntityRow(entity: Entity, checked: Boolean, single: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(checked, enabled = enabled, role = if (single) Role.RadioButton else Role.Checkbox) {
                onToggle()
            }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (single) {
            RadioButton(checked, onClick = null, enabled = enabled)
        } else {
            Checkbox(checked, onCheckedChange = null, enabled = enabled)
        }
        Column(Modifier.weight(1f)) {
            Text(entity.name)
            Text(
                entity.id,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text("${entity.state} ${entity.unit}".trim(), style = MaterialTheme.typography.bodyMedium)
    }
}

/** The graph or meter as the widget will draw it, with live data. */
@Composable
private fun Preview(model: ConfigModel) {
    val palette = if (isSystemInDarkTheme()) ChartPalette.DARK else ChartPalette.LIGHT
    var graph by remember { mutableStateOf<GraphData?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val connection = model.connection
    val selected = model.selected
    val hours = model.hours
    val kind = model.kind

    LaunchedEffect(connection, selected.map { it.id }, hours) {
        error = null
        if (connection == null || selected.isEmpty()) {
            graph = null
            return@LaunchedEffect
        }
        delay(300) // Let quick successive taps settle.
        try {
            graph = HaClient(connection).history(selected, hours)
        } catch (e: HaException) {
            graph = null
            error = e.message
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(if (kind == WidgetKind.METER) 160.dp else 200.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Color(palette.surface))
            .padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        val context = LocalContext.current
        val density = LocalDensity.current.density
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val data = graph
        if (data != null) {
            val image = remember(data, kind, palette, width, height) {
                renderWidget(context, kind, palette, density, data, width, height).asImageBitmap()
            }
            Image(image, contentDescription = "Preview of the widget")
        } else {
            val text = error ?: if (selected.isEmpty()) "Choose an entity below" else "Loading…"
            Text(text, color = Color(palette.textSecondary))
        }
    }
}
