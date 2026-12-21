package nl.zencode.hagraphs.ui

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.launch
import nl.zencode.hagraphs.data.Connection
import nl.zencode.hagraphs.data.HaClient
import nl.zencode.hagraphs.data.HaException

private const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

/** Asks for the server; [onConnected] gets details that were tried and work. */
@Composable
fun ConnectForm(onConnected: (Connection) -> Unit) {
    var url by rememberSaveable { mutableStateOf("http://homeassistant.local:8123") }
    // Not saveable: saved state would hand the unencrypted token to the system.
    val token = remember { TextFieldState() }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun connect() {
        val base = HaClient.normalizeUrl(url)
        if (base == null) {
            error = "Enter the full address, starting with http:// or https://"
            return
        }
        busy = true
        error = null
        scope.launch {
            try {
                val connection = Connection(base, token.text.toString().trim())
                HaClient(connection).numericEntities()
                onConnected(connection)
            } catch (e: HaException) {
                error = e.message
            } finally {
                busy = false
            }
        }
    }

    // The answer does not matter here: a server on the internet works without the permission,
    // and for one at home the attempt itself will report the failure.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { connect() }

    Text("Connect to Home Assistant", style = MaterialTheme.typography.titleLarge)
    OutlinedTextField(
        value = url,
        onValueChange = { url = it },
        label = { Text("Address") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedSecureTextField(
        state = token,
        label = { Text("Long-lived access token") },
        supportingText = {
            Text("Create one in Home Assistant: your profile > Security > Long-lived access tokens")
        },
        modifier = Modifier.fillMaxWidth(),
    )
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Button(
        enabled = !busy && token.text.isNotBlank(),
        onClick = {
            if (Build.VERSION.SDK_INT >= 37) permission.launch(LOCAL_NETWORK) else connect()
        },
    ) { Text(if (busy) "Connecting…" else "Connect") }
}
