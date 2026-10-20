package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.data.UndoRefused
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private val WHEN = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm").withZone(ZoneId.systemDefault())

@Composable
fun MoreScreen(onHousehold: () -> Unit, onImport: () -> Unit, onReview: () -> Unit, onHistory: () -> Unit, onSync: () -> Unit, onProposals: () -> Unit) {
    val info by rememberQuery {
        Triple(store.household(), store.recipeCount(), store.reviewQueue().count { !it.skipped }) to
            (store.meta(io.github.wellnoted.batchwise.data.SyncClient.META_URL).takeIf { syncConfigured() })
    }
    ScreenScaffold("More") { pad ->
        val (counts, server) = info ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        val (h, recipes, review) = counts
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                ListItem(
                    headlineContent = { Text("Household") },
                    supportingContent = { Text(h?.members()?.joinToString { "${it.name} ${it.dailyKcal().roundToInt()} kcal" } ?: "Not set up") },
                    modifier = Modifier.clickable(onClick = onHousehold),
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Import another app's export") },
                    supportingContent = { Text("$recipes recipes on this phone") },
                    modifier = Modifier.clickable(onClick = onImport),
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Ingredient matches") },
                    supportingContent = { Text(if (review == 0) "Nothing to review" else "$review names need a food") },
                    modifier = Modifier.clickable(onClick = onReview),
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Server sync") },
                    supportingContent = { Text(server?.let { "Connected to $it" } ?: "Off. Connect to share with other phones and AI agents") },
                    modifier = Modifier.clickable(onClick = onSync),
                )
                HorizontalDivider()
                if (server != null) {
                    ListItem(
                        headlineContent = { Text("Agent proposals") },
                        supportingContent = { Text("Approve or reject changes agents suggested") },
                        modifier = Modifier.clickable(onClick = onProposals),
                    )
                    HorizontalDivider()
                }
                ListItem(
                    headlineContent = { Text("History and undo") },
                    supportingContent = { Text("Every change made on this phone") },
                    modifier = Modifier.clickable(onClick = onHistory),
                )
            }
        }
    }
}

@Composable
fun HistoryScreen(onBack: () -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val log by rememberQuery { store.recentChanges(200) to store.latestUndoable()?.localId }
    ScreenScaffold("History", onBack) { pad ->
        val (entries, latest) = log ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        if (entries.isEmpty()) return@ScreenScaffold EmptyState("No changes yet", "Edits you make show up here, and you can undo them.", Modifier.padding(pad))
        val undone = entries.mapNotNull { it.undoOf }.toSet()
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            items(entries, key = { it.localId }) { e ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(e.summary, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            WHEN.format(Instant.parse(e.at)) + (if (e.localId in undone) " · undone" else ""),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (e.undoOf == null && e.localId !in undone && !e.pushed) {
                        TextButton(onClick = {
                            scope.launch {
                                val msg = withContext(Dispatchers.IO) {
                                    runCatching { c.store.undo(e.localId); "Undone" }.getOrElse { (it as? UndoRefused)?.message ?: "Couldn't undo: ${it.message}" }
                                }
                                context.toast(msg)
                            }
                        }) { Text(if (e.localId == latest) "Undo" else "Undo…") }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
