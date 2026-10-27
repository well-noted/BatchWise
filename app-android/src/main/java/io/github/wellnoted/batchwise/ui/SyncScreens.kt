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
import io.github.wellnoted.batchwise.core.state.ProposalView
import io.github.wellnoted.batchwise.data.SyncClient
import io.github.wellnoted.batchwise.data.SyncReport
import io.github.wellnoted.batchwise.data.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val SYNCED_AT = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm").withZone(ZoneId.systemDefault())

private class SyncInfo(val url: String, val connected: Boolean, val deviceId: String, val lastSeq: String?, val outbox: Long, val report: SyncReport?, val warnings: List<String> = emptyList())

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
    val info by rememberQuery(running) {
        SyncInfo(
            store.meta(SyncClient.META_URL).orEmpty(), syncConfigured(), SyncClient.deviceId(store),
            store.meta(SyncClient.META_LAST_SEQ), store.outboxSize(),
            store.meta(SyncClient.META_REPORT)?.let { runCatching { AppJson.decodeFromString(SyncReport.serializer(), it) }.getOrNull() },
            SyncClient.warnings(store),
        )
    }
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var joining by remember { mutableStateOf<io.github.wellnoted.batchwise.data.PairingLink?>(null) }
    LaunchedEffect(info?.url) { if (url.isEmpty()) url = info?.url.orEmpty() }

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
            OutlinedTextField(url, { url = it }, label = { Text("Server address") }, placeholder = { Text("https://nas.your-tailnet.ts.net") },
                supportingText = { if (url.trim().startsWith("http://")) Text("Plain http sends your token unencrypted. Fine on a home network; https (tailscale serve) is better.") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(token, { token = it }, label = { Text(if (i.connected) "Device token (leave empty to keep)" else "Device token") },
                supportingText = { Text("Create one on the server: batchwise-server token create --name phone --admin") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !checking && url.isNotBlank() && (token.isNotBlank() || i.connected), onClick = {
                    checking = true
                    scope.launch {
                        message = withContext(Dispatchers.IO) {
                            val t = token.ifBlank { c.store.meta(SyncClient.META_TOKEN).orEmpty() }
                            runCatching {
                                // A device token can read the sync feed; an agent token can't.
                                HttpTransport(url, t).get("/sync/changes?after=${Long.MAX_VALUE / 2}&limit=1")
                                c.store.setMeta(SyncClient.META_URL, url.trim())
                                c.store.setMeta(SyncClient.META_TOKEN, t)
                                SyncWorker.schedulePeriodic(context)
                                SyncWorker.now(context)
                                "Connected. Syncing now."
                            }.getOrElse { e ->
                                when {
                                    e.message?.contains("HTTP 401") == true -> "The server didn't accept that token."
                                    e.message?.contains("HTTP 403") == true -> "That token can't sync. Use a device token (--admin)."
                                    else -> "Couldn't reach the server: ${e.message}"
                                }
                            }
                        }
                        token = ""
                        checking = false
                    }
                }) { Text(if (i.connected) "Save" else "Connect") }
                if (i.connected) {
                    OutlinedButton(enabled = !running, onClick = { SyncWorker.now(context) }) { Text(if (running) "Syncing…" else "Sync now") }
                }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            OutlinedButton(onClick = {
                scanPairingCode(context) { link -> if (link != null) joining = link else context.toast("That isn't a BatchWise pairing code.") }
            }, modifier = Modifier.fillMaxWidth()) { Text("Scan pairing code") }
            Text("Another phone in the household can show a pairing code under Add another phone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (i.connected && i.warnings.isNotEmpty()) ServerWarnings(i.warnings)
            if (i.connected) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Status", style = MaterialTheme.typography.titleSmall)
                        Text("This phone: ${i.deviceId}", style = MaterialTheme.typography.bodySmall)
                        Text("${i.outbox} change batch(es) waiting to send", style = MaterialTheme.typography.bodySmall)
                        Text("Server position: ${i.lastSeq ?: "not synced yet"}", style = MaterialTheme.typography.bodySmall)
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
                TextButton(onClick = onProposals) { Text("Review agent proposals") }
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        c.store.setMeta(SyncClient.META_TOKEN, "")
                        WorkManager.getInstance(context).cancelUniqueWork(SyncWorker.UNIQUE_NOW)
                    }
                    message = "Disconnected. Edits stay on this phone and are sent if you reconnect."
                }) { Text("Disconnect") }
            }
        }
    }
    PairingDialogs(adding, joining, onAddDone = { adding = false }, onJoinDone = { joining = null })
}

@Composable
private fun PairingDialogs(adding: Boolean, joining: io.github.wellnoted.batchwise.data.PairingLink?, onAddDone: () -> Unit, onJoinDone: () -> Unit) {
    if (adding) AddPhoneDialog(onDismiss = onAddDone)
    joining?.let { JoinServerDialog(it) { onJoinDone() } }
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
        // What's happened to each card: "Approving…", "Approved", "Rejected" or an error.
        val status = remember { androidx.compose.runtime.mutableStateMapOf<String, String>() }
        val busy = status.filterValues { it.endsWith("…") }.keys
        // From a notice: that proposal's card flashes.
        var flashId by remember { mutableStateOf<String?>(null) }
        androidx.compose.runtime.LaunchedEffect(list) {
            FocusBus.take { it as? io.github.wellnoted.batchwise.data.Inbox.Target.Proposal }?.let { t ->
                flashId = t.id
                kotlinx.coroutines.delay(2_200)
                flashId = null
            }
        }
        /**
         * Approves or rejects in the app's background scope, so leaving the screen
         * doesn't stop it, then syncs at once so an approved change is on this phone.
         */
        fun decide(p: ProposalView, approve: Boolean) {
            status[p.id] = if (approve) "Approving…" else "Rejecting…"
            c.background.launch {
                val decided = runCatching {
                    SyncClient.configured(c.store)!!.decide(p.id, approve)
                    SyncClient.dropPending(c.store, p.id)
                }
                // The server has it; bring it here now. If that fails, the decision still stands and the next sync brings it.
                val pulled = decided.isSuccess && approve && runCatching { SyncClient.configured(c.store)!!.sync().error == null }.getOrDefault(false)
                if (decided.isSuccess && approve && !pulled) SyncWorker.now(context)
                val msg = when {
                    decided.isFailure -> "Couldn't ${if (approve) "approve" else "reject"}: ${decided.exceptionOrNull()?.message}"
                    !approve -> "Rejected"
                    pulled -> "Approved, and it's on this phone now"
                    else -> "Approved. It'll reach this phone on the next sync"
                }
                withContext(Dispatchers.Main) {
                    status[p.id] = msg
                    context.toast(msg)
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (list.size > 1) item {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("${list.size} waiting", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Button(enabled = !bulk && busy.isEmpty(), onClick = {
                        bulk = true
                        list.forEach { status[it.id] = "Approving…" }
                        c.background.launch {
                            val client = SyncClient.configured(c.store)
                            val done = list.count { p -> client != null && runCatching { client.decide(p.id, true); SyncClient.dropPending(c.store, p.id) }.isSuccess }
                            runCatching { client?.sync() }
                            withContext(Dispatchers.Main) {
                                list.forEach { status[it.id] = "Approved" }
                                context.toast("Approved $done of ${list.size}, and they're on this phone now. Each is undoable on the server.")
                                bulk = false
                            }
                        }
                    }) { Text(if (bulk) "Approving…" else "Approve all") }
                }
            }
            items(list, key = { it.id }) { p ->
                Card(Modifier.fillMaxWidth().flash(flashId == p.id, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(p.summary, style = MaterialTheme.typography.titleSmall)
                        Text("From ${p.actorName} · ${SYNCED_AT.format(Instant.parse(p.createdAt))}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        p.changes.take(8).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                        if (p.changes.size > 8) Text("… and ${p.changes.size - 8} more", style = MaterialTheme.typography.bodySmall)
                        val st = status[p.id]
                        if (st != null) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (st.endsWith("…")) androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(st, style = MaterialTheme.typography.labelLarge, color = if (st.startsWith("Couldn't")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                        }
                        if (st == null || st.startsWith("Couldn't")) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { decide(p, true) }, enabled = !bulk) { Text("Approve") }
                            OutlinedButton(onClick = { decide(p, false) }, enabled = !bulk) { Text("Reject") }
                        }
                    }
                }
            }
        }
    }
}
