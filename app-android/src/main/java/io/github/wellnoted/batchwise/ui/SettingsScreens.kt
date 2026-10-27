package io.github.wellnoted.batchwise.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.data.PlanView
import io.github.wellnoted.batchwise.data.RangeList
import io.github.wellnoted.batchwise.data.SyncClient
import io.github.wellnoted.batchwise.data.ThisPhone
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

/** The groups on the Settings screen, each opening its own screen. */
enum class SettingsCategory(val route: String, val title: String, val description: String) {
    Household("settings/household", "Household", "The people, whose phone this is, and leftovers"),
    Recipes("settings/recipes", "Recipes and food", "Import recipes, stores and products, and ingredient matches"),
    Assistants("settings/assistants", "Assistants", "Which assistant to use, its keys, and approving its changes"),
    Display("settings/display", "Display", "Appearance, accessibility and measurements"),
    Sync("settings/sync", "Sync and history", "Server sync, and every change with undo"),
    Advanced("settings/advanced", "Advanced", "Tools for checking how the app works"),
}

/** Where each settings row goes. One set of these is shared by every settings screen. */
class SettingsNav(
    val category: (SettingsCategory) -> Unit,
    val preferences: (String) -> Unit,
    /** A household member's page, or null to add one. */
    val person: (String?) -> Unit,
    val import: () -> Unit,
    val review: () -> Unit,
    val products: () -> Unit,
    val assistant: () -> Unit,
    val proposals: () -> Unit,
    val sync: () -> Unit,
    val history: () -> Unit,
    val appearance: () -> Unit,
    val accessibility: () -> Unit,
    val balancing: (String) -> Unit,
    val water: (String) -> Unit,
)

private data class PhoneInfo(val household: Household?, val avatars: Map<String, String>, val me: String?)

@Composable
private fun rememberPhoneInfo() = rememberQuery { PhoneInfo(store.household(), store.avatars(), ThisPhone.personId(store)) }

private fun Household.avatar(avatars: Map<String, String>, p: Person) = avatars[p.id] ?: PlanView.defaultAvatar(this, p.id)

@Composable
private fun SettingRow(headline: String, description: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(headline) },
        supportingContent = { Text(description) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)
}

/**
 * Settings: this phone's person at the top (their preferences), Export under
 * it, then the groups. With no one picked for the phone, the top row asks who it is.
 */
@Composable
fun SettingsScreen(onBack: () -> Unit, go: SettingsNav) {
    val context = LocalContext.current
    val info by rememberPhoneInfo()
    var choosingMe by remember { mutableStateOf(false) }
    var exportingMeals by remember { mutableStateOf(false) }
    var exportingRecipes by remember { mutableStateOf(false) }
    val hasDebug = remember { debugTools(context) != null }
    ScreenScaffold("Settings", onBack) { pad ->
        val (h, avatars, me) = info ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        val person = me?.let { h?.person(it) }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                if (h != null && person != null) ListItem(
                    leadingContent = { Avatar(h.avatar(avatars, person), 48) },
                    headlineContent = { Text(person.name, style = MaterialTheme.typography.titleMedium) },
                    supportingContent = { Text("%,d kcal · %s".format(person.dailyKcal().roundToInt(), person.macroProfile.name)) },
                    modifier = Modifier.clickable { go.preferences(person.id) },
                ) else ListItem(
                    leadingContent = { Icon(Icons.Outlined.AccountCircle, null, Modifier.padding(4.dp)) },
                    headlineContent = { Text("Who is this phone for?", style = MaterialTheme.typography.titleMedium) },
                    supportingContent = { Text("Pick a person so their day, their portions and their preferences come first") },
                    modifier = Modifier.clickable { choosingMe = true },
                )
                HorizontalDivider()
                SectionTitle("Export")
                SettingRow("Export my meals", "What was eaten over a range of days, as a file for a doctor, a dietitian or their software") { exportingMeals = true }
                SettingRow("Export recipes", "Every recipe as a file another phone with BatchWise can open") { exportingRecipes = true }
                HorizontalDivider()
            }
            items(SettingsCategory.entries.filter { it != SettingsCategory.Advanced || hasDebug }) { cat ->
                SettingRow(cat.title, cat.description) { go.category(cat) }
                HorizontalDivider()
            }
        }
        if (choosingMe) WhosePhoneDialog(h?.members().orEmpty(), me, avatars, h) { choosingMe = false }
        if (exportingMeals) ExportMealsDialog(h, me) { exportingMeals = false }
        if (exportingRecipes) ShareRecipesDialog(null) { exportingRecipes = false }
    }
}

/**
 * "Your preferences": this phone's person's own page (targets, diet, day
 * template), with their calorie balancing, water and this phone's drinks under it.
 */
@Composable
fun PreferencesScreen(personId: String, onBack: () -> Unit, go: SettingsNav) {
    PersonScreen(personId, onBack, title = "Your preferences") {
        HorizontalDivider()
        SectionTitle("Day to day")
        SettingRow("Calorie balancing", "After a big day, smaller portions for the next few days, so it evens out") { go.balancing(personId) }
        SettingRow("Water", "The water card on the Day screen: on or off, daily goal, glass and bottle sizes") { go.water(personId) }
        DrinkSettings()
    }
}

@Composable
fun HouseholdSettingsScreen(onBack: () -> Unit, go: SettingsNav) {
    val info by rememberPhoneInfo()
    var choosingMe by remember { mutableStateOf(false) }
    ScreenScaffold(SettingsCategory.Household.title, onBack) { pad ->
        val (h, avatars, me) = info ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            items(ThisPhone.firstPeople(h?.members().orEmpty(), me), key = { it.id }) { p ->
                ListItem(
                    leadingContent = { Avatar(h!!.avatar(avatars, p), 40) },
                    headlineContent = { Text(p.name + if (p.id == me) "  ·  this phone" else "", fontWeight = if (p.id == me) androidx.compose.ui.text.font.FontWeight.SemiBold else null) },
                    supportingContent = {
                        Text(
                            "${p.dailyKcal().roundToInt()} kcal · ${p.macroProfile.name} · ${h!!.dayTemplates.firstOrNull { it.id == (h.schedules[p.id]?.defaultTemplateId ?: "standard") }?.name ?: "Standard"}" +
                                if (p.restrictions.isNotEmpty()) " · " + p.restrictions.joinToString { it.rule.name } else "",
                        )
                    },
                    // This phone's person gets their whole preferences page; everyone else their own page.
                    modifier = Modifier.clickable { if (p.id == me) go.preferences(p.id) else go.person(p.id) },
                )
            }
            item {
                ListItem(headlineContent = { Text("Add a person", color = MaterialTheme.colorScheme.primary) }, modifier = Modifier.clickable { go.person(null) })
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
                ShowEveryonesLeftoversSetting()
            }
        }
        if (choosingMe) WhosePhoneDialog(h?.members().orEmpty(), me, avatars, h) { choosingMe = false }
    }
}

private data class RecipesInfo(
    val recipes: Long,
    val review: Int,
    /** Recipes planned this week whose ingredient links need checking (scaled by servings, nutrition in doubt). */
    val needsLinks: Int,
)

@Composable
fun RecipesSettingsScreen(onBack: () -> Unit, go: SettingsNav) {
    val info by rememberQuery {
        RecipesInfo(
            store.recipeCount(), store.reviewQueue().count { !it.skipped },
            Dates.monday(Dates.today()).let { mon -> RangeList.build(store, catalog, mon.toString(), mon.plusDays(6).toString()).needsLinks.size },
        )
    }
    ScreenScaffold(SettingsCategory.Recipes.title, onBack) { pad ->
        val (recipes, review, needsLinks) = info ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                SettingRow("Import recipes", "From a web page, a BatchWise recipe file, or another app's export file. $recipes recipes on this phone", go.import)
                HorizontalDivider()
                SettingRow("Stores & products", "Your stores, what to buy for each food, and what you have at home", go.products)
                HorizontalDivider()
                SettingRow(
                    "Ingredient matches",
                    listOfNotNull(
                        if (review == 0) null else "$review names need a food",
                        if (needsLinks == 0) null else "$needsLinks planned recipe${if (needsLinks == 1) " needs" else "s need"} ingredient links",
                    ).joinToString(" · ").ifEmpty { "Nothing to review" },
                    go.review,
                )
            }
        }
    }
}

/** The connected server's address, or "" when sync is off. */
@Composable
private fun rememberServer() = rememberQuery { store.meta(SyncClient.META_URL).takeIf { syncConfigured() }.orEmpty() }

@Composable
fun AssistantsSettingsScreen(onBack: () -> Unit, go: SettingsNav) {
    val server by rememberServer()
    ScreenScaffold(SettingsCategory.Assistants.title, onBack) { pad ->
        val connected = (server ?: return@ScreenScaffold Loading(Modifier.padding(pad))).isNotEmpty()
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                SettingRow("Assistant", "Claude, OpenAI, Gemini or Ollama with your API key, or your subscription through your computer", go.assistant)
                HorizontalDivider()
                if (connected) {
                    ListItem(
                        headlineContent = { Text("Agent proposals") },
                        supportingContent = {
                            val waiting by rememberQuery { SyncClient.pendingCount(store) }
                            Text(waiting?.takeIf { it > 0 }?.let { "$it waiting for approval" } ?: "Approve or dismiss changes agents suggested, like prices from receipts")
                        },
                        modifier = Modifier.clickable(onClick = go.proposals),
                    )
                    HorizontalDivider()
                    AutoApproveSetting()
                } else {
                    SettingRow("Agent proposals", "Changes agents suggest come through a server. Connect one in Server sync first", go.sync)
                }
            }
        }
    }
}

@Composable
fun DisplaySettingsScreen(onBack: () -> Unit, go: SettingsNav) {
    ScreenScaffold(SettingsCategory.Display.title, onBack) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                SettingRow("Appearance", "Light or dark, accent colour, and colours set by hand", go.appearance)
                HorizontalDivider()
                SettingRow("Accessibility", "Text size, high contrast, bold text, bigger tap areas and less motion", go.accessibility)
                HorizontalDivider()
                MeasurementsSetting()
            }
        }
    }
}

@Composable
fun SyncSettingsScreen(onBack: () -> Unit, go: SettingsNav) {
    val server by rememberServer()
    ScreenScaffold(SettingsCategory.Sync.title, onBack) { pad ->
        val url = server ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                SettingRow("Server sync", if (url.isEmpty()) "Off. Connect to share with other phones and AI agents" else "Connected to $url", go.sync)
                HorizontalDivider()
                SettingRow("History and undo", "Every change made on this phone", go.history)
            }
        }
    }
}

@Composable
fun AdvancedSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val walmartTest = remember { debugTools(context) }
    ScreenScaffold(SettingsCategory.Advanced.title, onBack) { pad ->
        if (walmartTest == null) return@ScreenScaffold EmptyState("Nothing here", "The testing tools come with test builds of the app only.", Modifier.padding(pad))
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item { SettingRow("Walmart link test", "Check the add-to-cart link format") { context.startActivity(walmartTest) } }
        }
    }
}

/** Pick which member this phone belongs to, or no one for a shared phone. */
@Composable
private fun WhosePhoneDialog(people: List<Person>, me: String?, avatars: Map<String, String>, h: Household?, onDone: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    fun pick(id: String?) {
        scope.launch(Dispatchers.IO) { ThisPhone.set(c.store, id) }
        onDone()
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDone,
        title = { Text("This phone belongs to") },
        text = {
            Column {
                people.forEach { p ->
                    ListItem(
                        leadingContent = { Avatar(h!!.avatar(avatars, p), 32) },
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
 * "Export my meals": pick whose (this phone's person by default, and anyone
 * else ticked too) and which days, then each person's record is written as a
 * JSON file and offered to the share sheet together.
 */
@Composable
private fun ExportMealsDialog(h: Household?, me: String?, onDone: () -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val people = ThisPhone.firstPeople(h?.members().orEmpty(), me)
    var chosen by remember { mutableStateOf(setOfNotNull(me ?: people.firstOrNull()?.id)) }
    val today = Dates.today()
    var fromText by remember { mutableStateOf(today.minusDays(29).toString()) }
    var toText by remember { mutableStateOf(today.toString()) }
    var busy by remember { mutableStateOf(false) }
    val from = runCatching { LocalDate.parse(fromText.trim()) }.getOrNull()
    val to = runCatching { LocalDate.parse(toText.trim()) }.getOrNull()
    val problem = when {
        people.isEmpty() -> "Add a person first"
        chosen.isEmpty() -> "Pick at least one person"
        from == null || to == null -> "Write dates as year-month-day, like ${today}"
        to < from -> "The last day is before the first"
        ChronoUnit.DAYS.between(from, to) >= io.github.wellnoted.batchwise.core.record.MealRecords.MAX_DAYS -> "At most a year at a time"
        else -> null
    }

    fun export() {
        val ids = people.map { it.id }.filter { it in chosen }
        busy = true
        scope.launch {
            val files = withContext(Dispatchers.IO) {
                runCatching {
                    ids.map { pid ->
                        val record = io.github.wellnoted.batchwise.data.MealRecordExport.build(c.store, c.catalog, pid, from.toString(), to.toString())
                        io.github.wellnoted.batchwise.data.MealRecordExport.write(java.io.File(context.cacheDir, "exports"), record)
                    }
                }
            }
            busy = false
            files.onSuccess { fs ->
                val uris = fs.map { FileProvider.getUriForFile(context, context.packageName + ".files", it) }
                val send = (if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris)))
                    .setType("application/json")
                    .putExtra(Intent.EXTRA_SUBJECT, "Meals ${Dates.range(from!!, to!!)}")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(send, if (uris.size == 1) "Share meal record" else "Share meal records"))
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
                        people.forEach { p ->
                            FilterChip(p.id in chosen, { chosen = if (p.id in chosen) chosen - p.id else chosen + p.id }, label = { Text(p.name) }, modifier = Modifier.padding(end = 6.dp))
                        }
                    }
                    if (chosen.size > 1) Text("One file for each person.", style = MaterialTheme.typography.bodySmall)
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

/** The Walmart link test, in debug builds only: their manifest adds the activity, so release builds get null. */
private fun debugTools(context: Context): Intent? =
    Intent().setClassName(context, "io.github.wellnoted.batchwise.debug.WalmartLinkTestActivity")
        .takeIf { context.packageManager.resolveActivity(it, 0) != null }

/** Metric or imperial for recipes, portions and shopping lists, on this phone. */
@Composable
private fun MeasurementsSetting() {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val units by rememberQuery { WeightUnits.of(store) }
    ListItem(
        headlineContent = { Text("Measurements") },
        supportingContent = { Text("Recipes, portions, shopping lists and water. Nutrition stays in grams.") },
        trailingContent = {
            SingleChoiceSegmentedButtonRow {
                WeightUnits.entries.forEachIndexed { i, u ->
                    SegmentedButton(
                        units == u,
                        { scope.launch(Dispatchers.IO) { WeightUnits.set(c.store, u) } },
                        SegmentedButtonDefaults.itemShape(i, WeightUnits.entries.size),
                    ) { Text(u.label) }
                }
            }
        },
    )
}
