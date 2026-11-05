package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import io.github.wellnoted.batchwise.ui.theme.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.work.WorkManager
import io.github.wellnoted.batchwise.data.AppJson
import io.github.wellnoted.batchwise.data.HttpTransport
import io.github.wellnoted.batchwise.data.normalizeServerUrl
import io.github.wellnoted.batchwise.core.state.ProposalView
import io.github.wellnoted.batchwise.data.SyncClient
import io.github.wellnoted.batchwise.data.SyncReport
import io.github.wellnoted.batchwise.data.SyncWorker
import androidx.compose.material.icons.outlined.Sync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val SYNCED_AT = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm").withZone(ZoneId.systemDefault())

private class SyncInfo(val url: String, val connected: Boolean, val deviceId: String, val lastSeq: String?, val outbox: Long, val report: SyncReport?, val warnings: List<String> = emptyList(), val photoStatus: String? = null)

/**
 * Connect this phone to the household's BatchWise server. Edits sync both
 * ways, and agents working through the server's MCP tools (matching
 * ingredients, planning) reach the phone.
 */
@Composable
fun SyncScreen(onBack: () -> Unit, onProposals: () -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val work by remember { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(SyncWorker.UNIQUE_NOW) }.collectAsState(emptyList())
    val running = work.any { it.state == androidx.work.WorkInfo.State.RUNNING }
    var photoRuns by remember { mutableIntStateOf(0) }
    var checkingPhotos by remember { mutableStateOf(false) }
    val info by rememberQuery(running, photoRuns) {
        SyncInfo(
            store.meta(SyncClient.META_URL).orEmpty(), syncConfigured(), SyncClient.deviceId(store),
            store.meta(SyncClient.META_LAST_SEQ), store.outboxSize(),
            store.meta(SyncClient.META_REPORT)?.let { runCatching { AppJson.decodeFromString(SyncReport.serializer(), it) }.getOrNull() },
            SyncClient.warnings(store), listOfNotNull(SyncClient.photoStatus(store), SyncClient.shareStatus(store)).joinToString(". ").ifBlank { null },
        )
    }
    var note by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var browser by remember { mutableStateOf<io.github.wellnoted.batchwise.data.BrowserLink?>(null) }

    ScreenScaffold("Server sync", onBack) { pad ->
        val i = info ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Optional. With a BatchWise server, your phones share one household, and AI agents connected to the server can match ingredients and plan meals. " +
                    "Their changes wait in Proposals until you approve them here.",
                style = MaterialTheme.typography.bodyMedium,
            )
            ServerConnectForm(i.url, i.connected, note) {
                if (i.connected) {
                    OutlinedButton(enabled = !running, onClick = { SyncWorker.now(context) }) { Text(if (running) "Syncing…" else "Sync now") }
                    OutlinedButton(enabled = !checkingPhotos, onClick = {
                        checkingPhotos = true
                        scope.launch {
                            withContext(Dispatchers.IO) { SyncClient.configured(c.store)?.checkPhotos(SyncClient.WORKER_DOWNLOAD_BUDGET_MS) }
                            photoRuns++
                            checkingPhotos = false
                        }
                    }) { Text(if (checkingPhotos) "Checking…" else "Check photos now") }
                }
            }
            if (i.connected && i.warnings.isNotEmpty()) ServerWarnings(i.warnings)
            if (i.connected) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Status", style = MaterialTheme.typography.titleSmall)
                        Text("This phone: ${i.deviceId}", style = MaterialTheme.typography.bodySmall)
                        Text("${i.outbox} change batch(es) waiting to send", style = MaterialTheme.typography.bodySmall)
                        Text("Server position: ${i.lastSeq ?: "not synced yet"}", style = MaterialTheme.typography.bodySmall)
                        i.photoStatus?.let { Text("Photos: $it", style = MaterialTheme.typography.bodySmall) }
                        i.report?.let { r ->
                            Text(
                                "Last sync ${SYNCED_AT.format(Instant.parse(r.at))}: " + (r.error?.let { "failed ($it)" }
                                    ?: if (r.tookSnapshot) "copied the household from the server" else "sent ${r.pushedBatches}, received ${r.pulledEvents}"),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            r.conflicts.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
                        }
                    }
                }
                Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) { Text("Add another phone") }
                OutlinedButton(onClick = {
                    scanBrowserCode(context) { link -> if (link != null) browser = link else context.toast("That isn't a BatchWise web app sign-in code.") }
                }, modifier = Modifier.fillMaxWidth()) { Text("Sign in a browser") }
                Text("Open ${i.url.trimEnd('/')}/app/ on a computer and scan the code it shows.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onProposals) { Text("Review agent proposals") }
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        c.store.setMeta(SyncClient.META_TOKEN, "")
                        WorkManager.getInstance(context).cancelUniqueWork(SyncWorker.UNIQUE_NOW)
                    }
                    note = "Disconnected. Edits stay on this phone and are sent if you reconnect."
                }) { Text("Disconnect") }
            }
        }
    }
    if (adding) AddPhoneDialog(onDismiss = { adding = false })
    browser?.let { BrowserSignInDialog(it) { browser = null } }
}

/**
 * The server address and device token, Connect (which tests the token against the server
 * before saving it), and scanning a pairing code. Server sync in Settings and the setup
 * wizard both show this. [actions] go beside Connect; [note] replaces the last result
 * (Disconnect uses it); [onConnected] runs after a connect or a join succeeds.
 */
@Composable
internal fun ServerConnectForm(
    savedUrl: String,
    connected: Boolean,
    note: String? = null,
    onConnected: () -> Unit = {},
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var joining by remember { mutableStateOf<io.github.wellnoted.batchwise.data.PairingLink?>(null) }
    LaunchedEffect(savedUrl) { if (url.isEmpty()) url = savedUrl }
    LaunchedEffect(note) { if (note != null) message = null }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(url, { url = it }, label = { Text("Server address") }, placeholder = { Text("https://nas.your-tailnet.ts.net") },
                supportingText = {
                    val used = normalizeServerUrl(url)
                    Column {
                        if (url.isNotBlank()) Text(if (used != null) "Will use: $used" else "That doesn't look like a server address.")
                        if (used?.startsWith("http://") == true) Text("Plain http sends your token unencrypted. Fine on a home network or over Tailscale; https is better.")
                    }
                },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(token, { token = it }, label = { Text(if (connected) "Device token (leave empty to keep)" else "Device token") },
                supportingText = { Text("Create one on the server: batchwise-server token create --name phone --admin") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !checking && normalizeServerUrl(url) != null && (token.isNotBlank() || connected), onClick = {
                    val address = normalizeServerUrl(url) ?: return@Button
                    url = address
                    checking = true
                    scope.launch {
                        message = withContext(Dispatchers.IO) {
                            val t = token.ifBlank { c.store.meta(SyncClient.META_TOKEN).orEmpty() }
                            // The address is saved first, so a failed test never leaves the old one in use.
                            if (c.store.meta(SyncClient.META_URL) != address) {
                                c.store.setMeta(SyncClient.META_URL, address)
                                c.store.setMeta(SyncClient.META_REPORT, "")
                            }
                            runCatching {
                                // A device token can read the sync feed; an agent token can't.
                                HttpTransport(address, t).get("/sync/changes?after=${Long.MAX_VALUE / 2}&limit=1")
                                c.store.setMeta(SyncClient.META_TOKEN, t)
                                SyncWorker.schedulePeriodic(context)
                                SyncWorker.now(context)
                                "Connected. Syncing now."
                            }.getOrElse { e ->
                                when {
                                    e.message?.contains("HTTP 401") == true -> "The server didn't accept that token."
                                    e.message?.contains("HTTP 403") == true -> "That token can't sync. Use a device token (--admin)."
                                    else -> "Address saved as $address, but the server isn't reachable. ${e.message}"
                                }
                            }
                        }
                        token = ""
                        checking = false
                        if (message?.startsWith("Connected") == true) onConnected()
                    }
                }) { Text(if (connected) "Save" else "Connect") }
                actions()
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            OutlinedButton(onClick = {
                scanPairingCode(context) { link -> if (link != null) joining = link else context.toast("That isn't a BatchWise pairing code.") }
            }, modifier = Modifier.fillMaxWidth()) { Text("Scan pairing code") }
            Text("Another phone in the household can show a pairing code under Add another phone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    joining?.let { link -> JoinServerDialog(link) { joined -> joining = null; if (joined) onConnected() } }
}

/** Changes agents proposed through the server, waiting for a person. */
@Composable
fun ProposalsScreen(onBack: () -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    val state by rememberQuery(reload) {
        val client = SyncClient.configured(store) ?: return@rememberQuery Result.failure<List<ProposalView>>(IllegalStateException("Connect a server first."))
        runCatching { client.pendingProposals() }
    }
    ScreenScaffold("Proposals", onBack, actions = { TextButton(onClick = { reload++ }) { Text("Refresh") } }) { pad ->
        val result = state ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        val list = result.getOrElse { return@ScreenScaffold EmptyState("Can't load proposals", it.message ?: "", Modifier.padding(pad)) }
        if (list.isEmpty()) return@ScreenScaffold EmptyState("Nothing to approve", "When an agent proposes a change through the server, it shows up here.", Modifier.padding(pad))
        var bulk by remember { mutableStateOf(false) }
        // Decided on this screen: they leave the list at once. Undo in the snackbar brings one back on Refresh.
        val decided = remember(list) { androidx.compose.runtime.mutableStateListOf<String>() }
        val shown = list.filter { it.id !in decided }
        if (shown.isEmpty()) return@ScreenScaffold EmptyState("Nothing to approve", "When an agent proposes a change through the server, it shows up here.", Modifier.padding(pad))
        // From a notice: that proposal's card flashes.
        var flashId by remember { mutableStateOf<String?>(null) }
        androidx.compose.runtime.LaunchedEffect(list) {
            FocusBus.take { it as? io.github.wellnoted.batchwise.data.Inbox.Target.Proposal }?.let { t ->
                flashId = t.id
                kotlinx.coroutines.delay(2_200)
                flashId = null
            }
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (shown.size > 1) item {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("${shown.size} waiting", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Button(enabled = !bulk, onClick = {
                        bulk = true
                        c.background.launch {
                            val (done, of) = io.github.wellnoted.batchwise.data.Proposals.approveAll(c.store)
                            withContext(Dispatchers.Main) {
                                context.toast("Approved $done of $of, and they're on this phone now. Each can be undone from History.")
                                bulk = false
                                reload++
                            }
                        }
                    }) { Text(if (bulk) "Approving…" else "Approve all") }
                }
            }
            items(shown, key = { it.id }) { p ->
                Card(Modifier.fillMaxWidth().flash(flashId == p.id, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(p.summary, style = MaterialTheme.typography.titleSmall)
                        Text("From ${p.actorName} · ${SYNCED_AT.format(Instant.parse(p.createdAt))}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        p.changes.take(8).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                        if (p.changes.size > 8) Text("… and ${p.changes.size - 8} more", style = MaterialTheme.typography.bodySmall)
                        ProposalButtons(p.id, p.summary, Modifier.padding(top = 6.dp), enabled = !bulk) { decided += p.id }
                    }
                }
            }
        }
    }
}

/**
 * Sync now, from a top bar: spins while the sync runs, then says how it went.
 * Shown only once a server is set up; setting one up stays in Settings.
 */
@Composable
fun SyncButton() {
    val context = LocalContext.current
    val configured by rememberQuery { syncConfigured() }
    if (configured != true) return
    val work by remember { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(SyncWorker.UNIQUE_NOW) }.collectAsState(emptyList())
    val running = work.any { it.state == androidx.work.WorkInfo.State.RUNNING }
    var asked by remember { mutableStateOf(false) }
    var seenRunning by remember { mutableStateOf(false) }
    val c = appContainer()
    LaunchedEffect(running) {
        if (running) seenRunning = true
        else if (asked && seenRunning) {
            asked = false
            seenRunning = false
            val error = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                c.store.meta(SyncClient.META_REPORT)?.let { runCatching { AppJson.decodeFromString(SyncReport.serializer(), it) }.getOrNull() }?.error
            }
            context.toast(if (error == null) "Synced" else "Couldn't sync: $error")
        }
    }
    androidx.compose.material3.IconButton(enabled = !running, onClick = {
        asked = true
        SyncWorker.now(context)
        // With no connection the sync waits for one; say so rather than look stuck.
        val net = context.getSystemService(android.net.ConnectivityManager::class.java)
        if (net?.activeNetwork == null) context.toast("Syncs when you're back online")
    }) {
        if (running) androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Sync, "Sync now")
    }
}
