package io.github.wellnoted.batchwise.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.cart.KrogerLocation
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.data.KrogerClient
import io.github.wellnoted.batchwise.data.KrogerStatusView
import io.github.wellnoted.batchwise.data.StoreSwitches
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings > Stores: Walmart and Kroger on or off (both can be on), and for Kroger the
 * store to price at and whether the Kroger account is connected. The Kroger app's keys
 * live on the server (environment variables), never in this app.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoresSheet(onDismiss: () -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val household by rememberQuery { store.household() ?: Household() }
    val h = household ?: Household()
    val krogerOn = StoreSwitches.isOn(h, "kroger")
    val serverOn = c.syncConfigured()

    fun toggle(id: String, name: String, on: Boolean) {
        scope.launch {
            val undo = withContext(Dispatchers.IO) { StoreSwitches.set(c.store, id, on) }
            if (undo != null) UndoBus.offer(if (on) "$name is on" else "$name is off", undo)
            else if (!on) context.toast("Keep at least one store on")
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Stores", style = MaterialTheme.typography.titleLarge)
            Text(
                "Each shopping-list store sends its items to its own cart: Walmart opens its add-to-cart link, Kroger adds to your Kroger cart.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            StoreSwitch("Walmart", "Add-to-cart links", StoreSwitches.isOn(h, "walmart"), enabled = StoreSwitches.canTurnOff(h, "walmart") || !StoreSwitches.isOn(h, "walmart")) {
                toggle("walmart", "Walmart", it)
            }
            StoreSwitch("Kroger", "Search and cart through your server", krogerOn, enabled = StoreSwitches.canTurnOff(h, "kroger") || !krogerOn) {
                toggle("kroger", "Kroger", it)
            }
            if (krogerOn) KrogerSection(serverOn, c.store.let { KrogerClient.configured(it) }, onNeedPhoneSetup = onDismiss)
        }
    }
}

@Composable
private fun StoreSwitch(name: String, detail: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, onChange, enabled = enabled)
    }
}

@Composable
private fun KrogerSection(serverOn: Boolean, client: KrogerClient?, onNeedPhoneSetup: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<KrogerStatusView?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var zip by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<KrogerLocation>?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun refresh() {
        if (client == null) return
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { client.status() } }
            status = r.getOrNull(); problem = r.exceptionOrNull()?.let { "Couldn't reach the server: ${it.message ?: it}" }
        }
    }
    LaunchedEffect(client != null) { refresh() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            !serverOn || client == null -> {
                Text("Kroger works through your BatchWise server. Connect a server first (Settings > Server sync).", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onNeedPhoneSetup) { Text("Close") }
            }
            problem != null -> Text(problem!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            status == null -> Text("Checking Kroger…", style = MaterialTheme.typography.bodyMedium)
            status!!.configured.not() -> Text(status!!.message ?: "Kroger isn't set up on the server.", style = MaterialTheme.typography.bodyMedium)
            else -> {
                val s = status!!
                Text("Your Kroger store", style = MaterialTheme.typography.titleSmall)
                Text(s.locationName ?: if (s.locationId != null) "Store ${s.locationId}" else "Not picked yet. Prices and stock come from this store.", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(zip, { zip = it.filter(Char::isDigit).take(5) }, label = { Text("ZIP code") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedButton(enabled = zip.length == 5 && !busy, onClick = {
                        busy = true
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { client.locations(zip) } }
                            busy = false
                            r.onSuccess { found = it; if (it.isEmpty()) context.toast("No Kroger stores near $zip") }.onFailure { context.toast(it.message ?: "Couldn't look up stores") }
                        }
                    }) { Text("Find") }
                }
                found?.forEach { l ->
                    TextButton(onClick = {
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { client.pickLocation(l) } }
                            r.onSuccess { status = it; found = null }.onFailure { context.toast(it.message ?: "Couldn't save the store") }
                        }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(l.name, style = MaterialTheme.typography.bodyMedium)
                            l.address?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
                Text("Kroger cart", style = MaterialTheme.typography.titleSmall)
                Text(if (s.connected) "Connected. The cart button on a Kroger list adds items to your cart." else "Not connected. Connect to add items to your Kroger cart.", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!s.connected) OutlinedButton(onClick = {
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { client.authorizeUrl() } }
                            r.onSuccess { url ->
                                try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: ActivityNotFoundException) { context.toast("No browser to sign in with") }
                            }.onFailure { context.toast(it.message ?: "Couldn't start the Kroger sign-in") }
                        }
                    }) { Text("Connect Kroger") }
                    TextButton(onClick = { refresh() }) { Text("Check again") }
                    if (s.connected) TextButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { runCatching { client.disconnect() } }.onSuccess { status = it }
                        }
                    }) { Text("Disconnect") }
                }
            }
        }
    }
}
