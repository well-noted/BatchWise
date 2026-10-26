package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.ProcessLogKind
import io.github.wellnoted.batchwise.core.inventory.ProcessSpec
import io.github.wellnoted.batchwise.core.inventory.ProcessStatus
import io.github.wellnoted.batchwise.core.inventory.ProcessTemplates
import io.github.wellnoted.batchwise.core.inventory.Processes
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.data.Batches
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** "First ferment · day 9 (7–14 days)". */
internal fun stageText(s: ProcessStatus): String =
    if (s.finished != null) "Finished ${Dates.short(LocalDate.parse(s.finished))}"
    else "${s.stage} · day ${s.day}" + when {
        s.maxDays != null -> " (${s.minDays}–${s.maxDays} days)"
        s.ongoing -> ", kept going"
        else -> ""
    }

/** "Taste it … · due today", "Feed it · in 2 days", or past its longest time. */
internal fun nextText(s: ProcessStatus): String? {
    if (s.pastLongest) return "Past its longest time: " + (s.nextStage?.let { "move it on to ${it.lowercase()}" } ?: "finish it")
    val n = s.next ?: return null
    val d = s.overdueDays ?: 0
    return n.action + " · " + when {
        d > 1 -> "$d days overdue"
        d == 1 -> "a day overdue"
        d == 0 -> "due today"
        d == -1 -> "tomorrow"
        else -> "in ${-d} days"
    }
}

/** Commits one change off the main thread, with undo. */
private fun commitOne(c: io.github.wellnoted.batchwise.AppContainer, scope: kotlinx.coroutines.CoroutineScope, change: Change, summary: String = change.describe()) = scope.launch {
    val id = withContext(Dispatchers.IO) { c.store.commit(summary, listOf(change)) }
    UndoBus.offer(summary, id)
}

/** "Needs attention": batches with something due today, each with its one-tap action. */
@Composable
internal fun AttentionCard(due: List<ProcessStatus>, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    if (due.isEmpty()) return
    val c = appContainer()
    val scope = rememberCoroutineScope()
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Science, null)
                Text("Needs attention", style = MaterialTheme.typography.titleMedium)
            }
            due.forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { onOpen(s.itemId) }) {
                        Text(s.name, fontWeight = FontWeight.SemiBold)
                        Text(stageText(s), style = MaterialTheme.typography.bodySmall)
                        nextText(s)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    Batches.doNextLabel(s)?.let { label ->
                        FilledTonalButton(onClick = {
                            scope.launch {
                                val today = Dates.today().toString()
                                val id = withContext(Dispatchers.IO) {
                                    val item = Batches.item(c.store, s.itemId) ?: return@withContext null
                                    Batches.doNext(item, s, today)?.let { ch -> c.store.commit(ch.describe(), listOf(ch)) }
                                }
                                UndoBus.offer("${s.name}: ${label.lowercase()}", id)
                            }
                        }) { Text(label) }
                    }
                }
            }
            RemindMe("Remind me each day")
        }
    }
}

/** Everything being made, soonest needing something first, with Start a batch. */
@Composable
fun InProgressScreen(onBack: () -> Unit, onOpen: (String) -> Unit) {
    var showFinished by rememberSaveable { mutableStateOf(false) }
    var starting by rememberSaveable { mutableStateOf(false) }
    val list by rememberQuery(showFinished) { Batches.list(store, Dates.today().toString(), showFinished) }
    ScreenScaffold(
        "In progress", onBack,
        floating = { ExtendedFloatingActionButton(onClick = { starting = true }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text("Start a batch") }) },
    ) { pad ->
        val l = list ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 88.dp)) {
            item {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!showFinished, { showFinished = false }, label = { Text("Being made") })
                    FilterChip(showFinished, { showFinished = true }, label = { Text("Finished too") })
                }
            }
            if (l.isEmpty()) item {
                EmptyState("Nothing in progress", "Kombucha, sauerkraut, a sourdough starter, kimchi, a cure: start one and BatchWise keeps track of when to taste, feed or move it on.")
            }
            items(l, key = { it.itemId }) { s ->
                ListItem(
                    headlineContent = { Text(s.name) },
                    supportingContent = {
                        Column {
                            Text(stageText(s) + " · " + s.location.title.lowercase().let { if (it == "elsewhere") "on the counter" else "in the $it" })
                            nextText(s)?.let { Text(it, color = if ((s.overdueDays ?: -1) >= 0 || s.pastLongest) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    },
                    trailingContent = { if (s.stages > 1) Text("${s.stageIndex + 1}/${s.stages}", style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.clickable { onOpen(s.itemId) },
                )
            }
        }
    }
    if (starting) StartBatchSheet(null, "", null, onDismiss = { starting = false }) { id -> starting = false; onOpen(id) }
}

/** One batch: where it's at, its stages and log, and everything you can do to it. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun BatchDetailScreen(id: String, onBack: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val data by rememberQuery(id) { Batches.item(store, id)?.let { it to Processes.status(it, Dates.today().toString())!! } }
    var logging by remember { mutableStateOf<ProcessLogKind?>(null) }
    var finishing by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }

    ScreenScaffold(data?.first?.name ?: "Batch", onBack) { pad ->
        val (item, s) = data ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        val p = item.process!!
        val today = Dates.today().toString()
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(p.kind.replaceFirstChar { it.uppercase() } + (p.vessel?.let { " · $it" } ?: "") + " · started ${Dates.short(LocalDate.parse(p.started))}",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stageText(s), style = MaterialTheme.typography.titleMedium)
            nextText(s)?.let { Text(it, color = MaterialTheme.colorScheme.tertiary) }
            p.notes?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

            if (p.active) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { logging = ProcessLogKind.CHECK }) { Text("Log a check") }
                    if (p.current.feedEveryDays != null) OutlinedButton(onClick = { commitOne(c, scope, Batches.logChange(item, ProcessLogKind.FEED, today)) }) { Text("Fed it") }
                    OutlinedButton(onClick = { logging = ProcessLogKind.NOTE }) { Text("Note") }
                    s.nextStage?.let { next -> Button(onClick = { commitOne(c, scope, Batches.advanceChange(item, s.stageIndex + 1, today)) }) { Text("Move on to ${next.lowercase()}") } }
                    if (s.nextStage == null) Button(onClick = { finishing = true }) { Text("Finish") }
                    // A starter goes back and forth between the counter and the fridge.
                    if (s.ongoing && s.stageIndex > 0 && s.nextStage == null) OutlinedButton(onClick = { commitOne(c, scope, Batches.advanceChange(item, s.stageIndex - 1, today)) }) {
                        Text("Back to ${p.stages[s.stageIndex - 1].name.lowercase()}")
                    }
                    if (s.nextStage != null && s.ongoing) Button(onClick = { finishing = true }) { Text("Finish") }
                    TextButton(onClick = { discarding = true }) { Text("Discard") }
                }
            }

            HorizontalDivider()
            Text("Stages", style = MaterialTheme.typography.titleMedium)
            p.stages.forEachIndexed { i, st ->
                val here = i == p.stage && p.active
                Column {
                    Text(
                        "${i + 1}. ${st.name}" + (st.maxDays?.let { " · ${st.minDays}–$it days" } ?: " · kept going") +
                            (st.location?.let { " · " + if (it == StorageLocation.OTHER) "counter" else it.title.lowercase() } ?: ""),
                        fontWeight = if (here) FontWeight.Bold else FontWeight.Normal,
                        color = if (here) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                    listOfNotNull(st.instructions, st.check?.let { "Check: $it" }, st.action?.let { "Then: $it" }).forEach {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            if (p.log.isNotEmpty()) {
                HorizontalDivider()
                Text("Log", style = MaterialTheme.typography.titleMedium)
                p.log.asReversed().forEach { l ->
                    Text(
                        Dates.short(LocalDate.parse(l.on)) + " · " + when (l.kind) {
                            ProcessLogKind.CHECK -> "Checked"
                            ProcessLogKind.FEED -> "Fed"
                            ProcessLogKind.STAGE -> l.notes ?: "Moved on"
                            ProcessLogKind.NOTE -> "Note"
                        } + listOfNotNull(l.taste, l.ph?.let { "pH $it" }, l.notes.takeIf { l.kind != ProcessLogKind.STAGE }).joinToString(", ").let { if (it.isEmpty()) "" else ": $it" },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        logging?.let { kind ->
            LogDialog(kind, onDismiss = { logging = null }) { taste, ph, notes, again ->
                logging = null
                commitOne(c, scope, Batches.logChange(item, kind, today, notes, taste, ph, again))
            }
        }
        if (finishing) FinishDialog(p.finishLocation ?: StorageLocation.FRIDGE, onDismiss = { finishing = false }) { where, count ->
            finishing = false
            commitOne(c, scope, Batches.finishChange(item, today, where, count?.let { io.github.wellnoted.batchwise.core.units.Quantity(it, io.github.wellnoted.batchwise.core.units.MeasureUnit.ITEM) }))
        }
        if (discarding) AlertDialog(
            onDismissRequest = { discarding = false },
            title = { Text("Discard ${item.name}?") },
            text = { Text("For a batch that's gone wrong or that you've stopped keeping. Undo brings it back.") },
            confirmButton = { TextButton(onClick = { discarding = false; commitOne(c, scope, Batches.discardChange(item, today)); onBack() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { discarding = false }) { Text("Keep it") } },
        )
    }
}

/** A check (taste, pH, look again in N days) or a note. */
@Composable
private fun LogDialog(kind: ProcessLogKind, onDismiss: () -> Unit, onLog: (taste: String?, ph: Double?, notes: String?, againInDays: Int?) -> Unit) {
    var taste by rememberSaveable { mutableStateOf("") }
    var ph by rememberSaveable { mutableStateOf("") }
    var notes by rememberSaveable { mutableStateOf("") }
    var again by rememberSaveable { mutableStateOf("") }
    val check = kind == ProcessLogKind.CHECK
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (check) "Log a check" else "Add a note") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (check) {
                    OutlinedTextField(taste, { taste = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("How it tastes") }, placeholder = { Text("still sweet, nicely sour…") })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(ph, { ph = it }, Modifier.weight(1f), singleLine = true, label = { Text("pH") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        OutlinedTextField(again, { again = it }, Modifier.weight(1f), singleLine = true, label = { Text("Again in days") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    }
                }
                OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text("Notes") })
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onLog(taste.ifBlank { null }, ph.replace(',', '.').toDoubleOrNull(), notes.ifBlank { null }, again.toIntOrNull()?.takeIf { it > 0 })
            }, enabled = check || notes.isNotBlank()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Finishing: where the batch goes and, optionally, how many (6 bottles). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FinishDialog(usual: StorageLocation, onDismiss: () -> Unit, onFinish: (StorageLocation, Double?) -> Unit) {
    var where by rememberSaveable { mutableStateOf(usual) }
    var count by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Finish it") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("It becomes ordinary stock, with a use-by from how long it keeps.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StorageLocation.entries.forEach { loc -> FilterChip(where == loc, { where = loc }, label = { Text(loc.title) }) }
                }
                OutlinedTextField(count, { count = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("How many (bottles, jars), if you like") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
        },
        confirmButton = { TextButton(onClick = { onFinish(where, count.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }) }) { Text("Finish") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Starting a batch: a recipe's own process ([initial]), a built-in template,
 * or something else described by its days and checks.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun StartBatchSheet(initial: ProcessSpec?, initialName: String, recipeId: String?, onDismiss: () -> Unit, onStarted: (String) -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val options = listOfNotNull(initial?.let { "recipe" }) + ProcessTemplates.ALL.map { it.template!! } + "other"
    var choice by rememberSaveable { mutableStateOf(options.first()) }
    var name by rememberSaveable { mutableStateOf(initialName) }
    var vessel by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("") }
    var minDays by rememberSaveable { mutableStateOf("3") }
    var maxDays by rememberSaveable { mutableStateOf("7") }
    var checkEvery by rememberSaveable { mutableStateOf("1") }
    var keepDays by rememberSaveable { mutableStateOf("30") }
    val spec: ProcessSpec? = when (choice) {
        "recipe" -> initial
        "other" -> kind.takeIf { it.isNotBlank() }?.let {
            Batches.custom(it, minDays.toIntOrNull() ?: 0, maxDays.toIntOrNull(), checkEvery.toIntOrNull()?.takeIf { d -> d > 0 }, keepDays.toIntOrNull())
        }
        else -> ProcessTemplates.byId(choice)
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Start a batch", style = MaterialTheme.typography.titleLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                options.forEach { o ->
                    FilterChip(choice == o, { choice = o }, label = {
                        Text(when (o) {
                            "recipe" -> "This recipe"
                            "other" -> "Something else"
                            else -> ProcessTemplates.byId(o)?.kind?.replaceFirstChar { it.uppercase() } ?: o
                        })
                    })
                }
            }
            if (choice == "other") {
                OutlinedTextField(kind, { kind = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("What is it?") }, placeholder = { Text("kimchi, hot sauce, a cure…") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val number = KeyboardOptions(keyboardType = KeyboardType.Number)
                    OutlinedTextField(minDays, { minDays = it }, Modifier.weight(1f), singleLine = true, label = { Text("At least, days") }, keyboardOptions = number)
                    OutlinedTextField(maxDays, { maxDays = it }, Modifier.weight(1f), singleLine = true, label = { Text("At most, days") }, keyboardOptions = number)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val number = KeyboardOptions(keyboardType = KeyboardType.Number)
                    OutlinedTextField(checkEvery, { checkEvery = it }, Modifier.weight(1f), singleLine = true, label = { Text("Taste every, days") }, keyboardOptions = number)
                    OutlinedTextField(keepDays, { keepDays = it }, Modifier.weight(1f), singleLine = true, label = { Text("Keeps, days") }, keyboardOptions = number)
                }
            }
            spec?.let { ProcessTemplates.runCatching { resolve(it) }.getOrNull() }?.let { r ->
                r.description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                r.stages.forEachIndexed { i, st ->
                    Text("${i + 1}. ${st.name}" + (st.maxDays?.let { " · ${st.minDays}–$it days" } ?: " · kept going"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name (optional)") }, placeholder = { Text("Ginger kombucha") })
            OutlinedTextField(vessel, { vessel = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("In (optional)") }, placeholder = { Text("2 L jar") })
            Button(
                enabled = spec != null,
                onClick = {
                    val s = spec ?: return@Button
                    scope.launch {
                        val change = Batches.startChange(s, name, Dates.today().toString(), vessel.ifBlank { null }, recipeId = recipeId)
                        val id = withContext(Dispatchers.IO) { c.store.commit("Start ${change.item.name}", listOf(change)) }
                        UndoBus.offer("Started ${change.item.name}", id)
                        onStarted(change.item.id)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Start") }
        }
    }
}
