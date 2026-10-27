package io.github.wellnoted.batchwise.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.wellnoted.batchwise.data.RangeList
import io.github.wellnoted.batchwise.data.UndoRefused
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

private val WHEN = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm").withZone(ZoneId.systemDefault())

private data class ProfileInfo(
    val household: io.github.wellnoted.batchwise.core.household.Household?,
    val recipes: Long,
    val review: Int,
    val server: String?,
    val avatars: Map<String, String>,
    /** Recipes planned this week whose ingredient links need checking (scaled by servings, nutrition in doubt). */
    val needsLinks: Int,
)

@Composable
fun MoreScreen(onBack: () -> Unit, onPerson: (String?) -> Unit, onImport: () -> Unit, onReview: () -> Unit, onHistory: () -> Unit, onSync: () -> Unit, onProposals: () -> Unit, onProducts: () -> Unit, onAssistant: () -> Unit, onAppearance: () -> Unit, onAccessibility: () -> Unit, onBalancing: () -> Unit = {}, onWater: () -> Unit = {}) {
    val info by rememberQuery {
        ProfileInfo(
            store.household(), store.recipeCount(), store.reviewQueue().count { !it.skipped },
            store.meta(io.github.wellnoted.batchwise.data.SyncClient.META_URL).takeIf { syncConfigured() }, store.avatars(),
            Dates.monday(Dates.today()).let { mon -> RangeList.build(store, catalog, mon.toString(), mon.plusDays(6).toString()).needsLinks.size },
        )
    }
    val me by rememberQuery { io.github.wellnoted.batchwise.data.ThisPhone.personId(store) }
    var choosingMe by remember { androidx.compose.runtime.mutableStateOf(false) }
    var exporting by remember { androidx.compose.runtime.mutableStateOf(false) }
    ScreenScaffold("Profile", onBack) { pad ->
        val (h, recipes, review, server, avatars, needsLinks) = info ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item { Text("Household", Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge) }
            items(io.github.wellnoted.batchwise.data.ThisPhone.firstPeople(h?.members().orEmpty(), me), key = { it.id }) { p ->
                ListItem(
                    leadingContent = { Avatar(avatars[p.id] ?: io.github.wellnoted.batchwise.data.PlanView.defaultAvatar(h!!, p.id), 40) },
                    headlineContent = { Text(p.name + if (p.id == me) "  ·  this phone" else "", fontWeight = if (p.id == me) androidx.compose.ui.text.font.FontWeight.SemiBold else null) },
                    supportingContent = {
                        Text(
                            "${p.dailyKcal().roundToInt()} kcal · ${p.macroProfile.name} · ${h!!.dayTemplates.firstOrNull { it.id == (h.schedules[p.id]?.defaultTemplateId ?: "standard") }?.name ?: "Standard"}" +
                                if (p.restrictions.isNotEmpty()) " · " + p.restrictions.joinToString { it.rule.name } else "",
                        )
                    },
                    modifier = Modifier.clickable { onPerson(p.id) },
                )
            }
            item {
                ListItem(headlineContent = { Text("Add a person", color = MaterialTheme.colorScheme.primary) }, modifier = Modifier.clickable { onPerson(null) })
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("This phone belongs to") },
                    supportingContent = {
                        Text(h?.person(me ?: "")?.name?.let { "$it: their day opens first, Eaten marks are theirs, and their portion leads each recipe's nutrients" }
                            ?: "No one (a shared phone). Pick a person so their day and portions come first.")
                    },
                    modifier = Modifier.clickable { choosingMe = true },
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Export my meals") },
                    supportingContent = { Text("What you ate over a range of days, as a file for a doctor, a dietitian or their software") },
                    modifier = Modifier.clickable { exporting = true },
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Calorie balancing") },
                    supportingContent = { Text("After a big day, smaller portions for the next few days, so it evens out. Each person chooses") },
                    modifier = Modifier.clickable(onClick = onBalancing),
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Water") },
                    supportingContent = { Text("The water card on the Day screen: on or off, daily goal, glass and bottle sizes. Each person chooses") },
                    modifier = Modifier.clickable(onClick = onWater),
                )
                HorizontalDivider()
                MeasurementsSetting()
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Appearance") },
                    supportingContent = { Text("Light or dark, accent colour, and colours set by hand") },
                    modifier = Modifier.clickable(onClick = onAppearance),
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Accessibility") },
                    supportingContent = { Text("Text size, high contrast, bold text, bigger tap areas and less motion") },
                    modifier = Modifier.clickable(onClick = onAccessibility),
                )
                HorizontalDivider()
                ShowEveryonesLeftoversSetting()
                HorizontalDivider()
                DrinkSettings()
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Import another app's export") },
                    supportingContent = { Text("$recipes recipes on this phone") },
                    modifier = Modifier.clickable(onClick = onImport),
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Assistant") },
                    supportingContent = { Text("Claude, OpenAI, Gemini or Ollama with your API key, or your subscription through your computer") },
                    modifier = Modifier.clickable(onClick = onAssistant),
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Stores & products") },
                    supportingContent = { Text("Your stores, what to buy for each food, and what you have at home") },
                    modifier = Modifier.clickable(onClick = onProducts),
                )
                HorizontalDivider()
                ListItem(
                    headlineContent = { Text("Ingredient matches") },
                    supportingContent = {
                        Text(
                            listOfNotNull(
                                if (review == 0) null else "$review names need a food",
                                if (needsLinks == 0) null else "$needsLinks planned recipe${if (needsLinks == 1) " needs" else "s need"} ingredient links",
                            ).joinToString(" · ").ifEmpty { "Nothing to review" },
                        )
                    },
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
                        supportingContent = {
                            val waiting by rememberQuery { io.github.wellnoted.batchwise.data.SyncClient.pendingCount(store) }
                            Text(waiting?.takeIf { it > 0 }?.let { "$it waiting for approval" } ?: "Approve or dismiss changes agents suggested, like prices from receipts")
                        },
                        modifier = Modifier.clickable(onClick = onProposals),
                    )
                    HorizontalDivider()
                    AutoApproveSetting()
                    HorizontalDivider()
                }
                ListItem(
                    headlineContent = { Text("History and undo") },
                    supportingContent = { Text("Every change made on this phone") },
                    modifier = Modifier.clickable(onClick = onHistory),
                )
                DebugTools()
            }
        }
        if (choosingMe) WhosePhoneDialog(h?.members().orEmpty(), me, avatars, h) { choosingMe = false }
        if (exporting) ExportMealsDialog(h, me) { exporting = false }
    }
}

/** Pick which member this phone belongs to, or no one for a shared phone. */
@Composable
private fun WhosePhoneDialog(people: List<io.github.wellnoted.batchwise.core.people.Person>, me: String?, avatars: Map<String, String>, h: io.github.wellnoted.batchwise.core.household.Household?, onDone: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    fun pick(id: String?) {
        scope.launch(kotlinx.coroutines.Dispatchers.IO) { io.github.wellnoted.batchwise.data.ThisPhone.set(c.store, id) }
        onDone()
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDone,
        title = { Text("This phone belongs to") },
        text = {
            Column {
                people.forEach { p ->
                    ListItem(
                        leadingContent = { Avatar(avatars[p.id] ?: io.github.wellnoted.batchwise.data.PlanView.defaultAvatar(h!!, p.id), 32) },
                        headlineContent = { Text(p.name) },
                        trailingContent = { if (p.id == me) Text("current", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.clickable { pick(p.id) },
                    )
                }
                ListItem(headlineContent = { Text("No one (shared phone)") }, modifier = Modifier.clickable { pick(null) })
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

/**
 * "Export my meals": pick whose (this phone's person by default) and which
 * days, then the record is written as a JSON file and offered to the share sheet.
 */
@Composable
private fun ExportMealsDialog(h: io.github.wellnoted.batchwise.core.household.Household?, me: String?, onDone: () -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val people = io.github.wellnoted.batchwise.data.ThisPhone.firstPeople(h?.members().orEmpty(), me)
    var person by remember { androidx.compose.runtime.mutableStateOf(me ?: people.firstOrNull()?.id) }
    val today = Dates.today()
    var fromText by remember { androidx.compose.runtime.mutableStateOf(today.minusDays(29).toString()) }
    var toText by remember { androidx.compose.runtime.mutableStateOf(today.toString()) }
    var busy by remember { androidx.compose.runtime.mutableStateOf(false) }
    val from = runCatching { LocalDate.parse(fromText.trim()) }.getOrNull()
    val to = runCatching { LocalDate.parse(toText.trim()) }.getOrNull()
    val problem = when {
        person == null -> "Add a person first"
        from == null || to == null -> "Write dates as year-month-day, like ${today}"
        to < from -> "The last day is before the first"
        ChronoUnit.DAYS.between(from, to) >= io.github.wellnoted.batchwise.core.record.MealRecords.MAX_DAYS -> "At most a year at a time"
        else -> null
    }

    fun export() {
        val pid = person ?: return
        busy = true
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val record = io.github.wellnoted.batchwise.data.MealRecordExport.build(c.store, c.catalog, pid, from.toString(), to.toString())
                    io.github.wellnoted.batchwise.data.MealRecordExport.write(java.io.File(context.cacheDir, "exports"), record)
                }
            }
            busy = false
            file.onSuccess { f ->
                val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
                val send = Intent(Intent.ACTION_SEND).setType("application/json")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, "Meals ${Dates.range(from!!, to!!)}")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(send, "Share meal record"))
                onDone()
            }.onFailure { context.toast("Couldn't export: ${it.message}") }
        }
    }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Export my meals") },
        text = {
            Column {
                Text(
                    "The meals marked eaten, with amounts and nutrition for each, as a file a doctor's software can read. Meals that were only planned are left out.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (people.size > 1) {
                    Text("Whose", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
                    androidx.compose.foundation.layout.FlowRow {
                        people.forEach { p -> FilterChip(person == p.id, { person = p.id }, label = { Text(p.name) }, modifier = Modifier.padding(end = 6.dp)) }
                    }
                }
                Text("Days", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
                androidx.compose.foundation.layout.FlowRow {
                    listOf(7L, 30L, 90L).forEach { n ->
                        val start = today.minusDays(n - 1).toString()
                        FilterChip(fromText == start && toText == today.toString(), { fromText = start; toText = today.toString() }, label = { Text("Last $n days") }, modifier = Modifier.padding(end = 6.dp))
                    }
                }
                OutlinedTextField(fromText, { fromText = it }, label = { Text("First day") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(toText, { toText = it }, label = { Text("Last day") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                problem?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = ::export, enabled = problem == null && !busy) { Text(if (busy) "Exporting…" else "Export") } },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

@Composable
fun HistoryScreen(onBack: () -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val log by rememberQuery { store.recentChanges(200) to store.latestUndoable()?.localId }
    ScreenScaffold("History", onBack) { pad ->
        val (entries, latest) = log ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        val undone = entries.mapNotNull { it.undoOf }.toSet()
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item { AssistantChangesSection() }
            if (entries.isEmpty()) item { EmptyState("No changes yet", "Edits you make show up here, and you can undo them.") }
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


/** Debug builds only: their manifest adds these activities, so release builds show nothing here. */
@Composable
private fun DebugTools() {
    val context = LocalContext.current
    val walmartTest = remember {
        android.content.Intent().setClassName(context, "io.github.wellnoted.batchwise.debug.WalmartLinkTestActivity")
            .takeIf { context.packageManager.resolveActivity(it, 0) != null }
    } ?: return
    HorizontalDivider()
    Text("Debug", Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
    ListItem(
        headlineContent = { Text("Walmart link test") },
        supportingContent = { Text("Check the add-to-cart link format") },
        modifier = Modifier.clickable { context.startActivity(walmartTest) },
    )
}

/** Metric or imperial for recipes, portions and shopping lists, on this phone. */
@Composable
private fun MeasurementsSetting() {
    val c = appContainer()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val units by rememberQuery { WeightUnits.of(store) }
    ListItem(
        headlineContent = { Text("Measurements") },
        supportingContent = { Text("Recipes, portions, shopping lists and water. Nutrition stays in grams.") },
        trailingContent = {
            SingleChoiceSegmentedButtonRow {
                WeightUnits.entries.forEachIndexed { i, u ->
                    SegmentedButton(
                        units == u,
                        { scope.launch(kotlinx.coroutines.Dispatchers.IO) { WeightUnits.set(c.store, u) } },
                        SegmentedButtonDefaults.itemShape(i, WeightUnits.entries.size),
                    ) { Text(u.label) }
                }
            }
        },
    )
}
