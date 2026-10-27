package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.data.Proposals
import io.github.wellnoted.batchwise.data.ServerChange
import io.github.wellnoted.batchwise.data.SyncClient
import io.github.wellnoted.batchwise.data.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val SERVER_WHEN = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm").withZone(ZoneId.systemDefault())

/**
 * Approve and Dismiss for one waiting proposal, right on its card. One tap
 * decides it, and the snackbar offers Undo. When it changed since it was
 * suggested, the card says so and offers to approve it anyway. [onDecided]
 * runs once it's decided (or found already decided), on the main thread.
 */
@Composable
internal fun ProposalButtons(id: String, summary: String, modifier: Modifier = Modifier, enabled: Boolean = true, onDecided: () -> Unit = {}) {
    val c = appContainer()
    val context = LocalContext.current
    var busy by remember(id) { mutableStateOf<String?>(null) }
    var conflict by remember(id) { mutableStateOf<String?>(null) }
    fun decide(approve: Boolean, force: Boolean = false) {
        busy = if (approve) "Approving…" else "Dismissing…"
        // The app's scope, so leaving the screen doesn't stop it.
        c.background.launch {
            val outcome = Proposals.decide(c.store, id, approve, force)
            if (outcome is Proposals.Outcome.Done && !outcome.onPhone) SyncWorker.now(context)
            withContext(Dispatchers.Main) {
                busy = null
                when (outcome) {
                    is Proposals.Outcome.Done -> {
                        UndoBus.offer("${if (approve) "Approved" else "Dismissed"}: $summary") { Proposals.undo(c.store, id) }
                        if (!outcome.onPhone) context.toast(outcome.message)
                        onDecided()
                    }
                    Proposals.Outcome.AlreadyDecided -> { context.toast(outcome.message); onDecided() }
                    is Proposals.Outcome.Conflict -> conflict = outcome.message
                    is Proposals.Outcome.Failed -> context.toast(outcome.message)
                }
            }
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        conflict?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        val b = busy
        if (b != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(b, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (conflict == null) Button(onClick = { decide(true) }, enabled = enabled) { Text("Approve") }
            else Button(onClick = { decide(true, force = true) }, enabled = enabled) { Text("Approve anyway") }
            OutlinedButton(onClick = { decide(false) }, enabled = enabled) { Text("Dismiss") }
        }
    }
}

/**
 * The household's "approve automatically" switch. It syncs to the server,
 * which applies assistants' changes itself, so it works while this phone is
 * off. Turning it on offers to approve what's already waiting.
 */
@Composable
internal fun AutoApproveSetting() {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val on by rememberQuery { Proposals.autoApprove(store) }
    var waiting by remember { mutableIntStateOf(0) }
    ListItem(
        headlineContent = { Text("Approve changes from assistants automatically") },
        supportingContent = { Text("For everyone in the household. Their changes apply right away instead of waiting for you, and you can still undo them from History.") },
        trailingContent = {
            Switch(on == true, { v ->
                scope.launch(Dispatchers.IO) {
                    Proposals.setAutoApprove(c.store, v)
                    // Send it now, so the server stops waiting for approval straight away.
                    runCatching { SyncClient.configured(c.store)?.sync() }
                    val n = if (v) SyncClient.pending(c.store).size else 0
                    withContext(Dispatchers.Main) { waiting = n }
                }
            })
        },
    )
    if (waiting > 0) AlertDialog(
        onDismissRequest = { waiting = 0 },
        title = { Text("Approve the $waiting waiting now?") },
        text = { Text("New changes from assistants will apply on their own. ${if (waiting == 1) "One is" else "$waiting are"} still waiting from before.") },
        confirmButton = {
            TextButton(onClick = {
                waiting = 0
                c.background.launch {
                    val (done, of) = Proposals.approveAll(c.store)
                    withContext(Dispatchers.Main) { context.toast(if (done == of) "Approved $done" else "Approved $done of $of. The rest are in Proposals.") }
                }
            }) { Text("Approve all") }
        },
        dismissButton = { TextButton(onClick = { waiting = 0 }) { Text("Leave them") } },
    )
}

/**
 * Recent changes assistants made through the server (applied on their own,
 * or approved), with Undo. They aren't this phone's edits, so the History
 * list above doesn't have them.
 */
@Composable
internal fun AssistantChangesSection() {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    val changes by rememberQuery(reload) {
        val client = SyncClient.configured(store) ?: return@rememberQuery emptyList<ServerChange>()
        runCatching { client.serverHistory(100) }.getOrDefault(emptyList()).filter { it.byAssistant }.take(30)
    }
    val list = changes.orEmpty()
    if (list.isEmpty()) return
    Text("From assistants", Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
    list.forEach { e ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(e.summary, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "${e.actorName} · " + SERVER_WHEN.format(Instant.parse(e.at)) + (if (e.undone) " · undone" else ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (e.undoable) TextButton(onClick = {
                scope.launch {
                    val msg = withContext(Dispatchers.IO) {
                        val client = SyncClient.configured(c.store) ?: return@withContext "No server connected"
                        runCatching { client.undoOnServer(e.id); runCatching { client.sync() }; "Undone" }
                            .getOrElse { if ((it as? io.github.wellnoted.batchwise.data.SyncHttpException)?.code == 409) "Later changes touched the same things, so it can't be undone on its own" else "Couldn't undo: ${it.message}" }
                    }
                    context.toast(msg)
                    reload++
                }
            }) { Text("Undo") }
        }
        HorizontalDivider()
    }
}
