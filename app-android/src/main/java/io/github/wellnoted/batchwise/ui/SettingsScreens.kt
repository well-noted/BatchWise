package io.github.wellnoted.batchwise.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.RestaurantMenu
import androidx.compose.material.icons.filled.Scale
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.Summarize
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.WaterDrop
import io.github.wellnoted.batchwise.ui.theme.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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

/** The settings icons' circle colours: one per kind of setting, the same in light and dark. */
internal object Tint {
    val Green = Color(0xFF4CAF6A)
    val Blue = Color(0xFF3D8BF2)
    val Purple = Color(0xFF8A63E8)
    val Orange = Color(0xFFF07F3C)
    val Teal = Color(0xFF1FA59A)
    val Pink = Color(0xFFE0567A)
    val Amber = Color(0xFFE5A23A)
    val Sky = Color(0xFF2FA6D8)
    val Grey = Color(0xFF7D8590)
}

/** The groups on the Settings screen, each opening its own screen. */
enum class SettingsCategory(val route: String, val title: String, val description: String, val icon: ImageVector, val tint: Color) {
    Household("settings/household", "Household", "The people, whose phone this is, and leftovers", Icons.Filled.Groups, Tint.Green),
    Recipes("settings/recipes", "Recipes and food", "Import recipes, stores and products, and ingredient matches", Icons.Filled.RestaurantMenu, Tint.Orange),
    Assistants("settings/assistants", "Assistants", "Which assistant to use, its keys, and approving its changes", Icons.Filled.AutoAwesome, Tint.Purple),
    Display("settings/display", "Display", "Appearance, accessibility and measurements", Icons.Filled.Palette, Tint.Teal),
    Sync("settings/sync", "Sync and history", "Server sync, and every change with undo", Icons.Filled.Sync, Tint.Blue),
    Advanced("settings/advanced", "Advanced", "Tools for checking how the app works", Icons.Filled.Build, Tint.Grey),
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
    /** Opens the first-time setup again. */
    val setupAgain: () -> Unit,
)

private data class PhoneInfo(val household: Household?, val avatars: Map<String, String>, val me: String?)

@Composable
private fun rememberPhoneInfo() = rememberQuery { PhoneInfo(store.household(), store.avatars(), ThisPhone.personId(store)) }

private fun Household.avatar(avatars: Map<String, String>, p: Person) = avatars[p.id] ?: PlanView.defaultAvatar(this, p.id)

/**
 * A settings screen: a large title that shrinks into the bar as the list
 * scrolls, over the page's own shade, with the rows in [content].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsPage(title: String, onBack: () -> Unit, content: LazyListScope.() -> Unit) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") } },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(bottom = 24.dp), content = content)
    }
}

/**
 * A rounded block of settings rows. Switch rows inside take the card's shade,
 * so they sit on it like the rest.
 */
@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    val cs = MaterialTheme.colorScheme
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainer),
    ) {
        MaterialTheme(colorScheme = cs.copy(surface = cs.surfaceContainer)) {
            Column(Modifier.padding(vertical = 6.dp), content = content)
        }
    }
}

/** The line between two rows of a group, starting after the icons. */
@Composable
private fun GroupDivider() {
    HorizontalDivider(Modifier.padding(start = 72.dp, end = 20.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
}

/** A white icon in a coloured circle, at the start of a settings row. */
@Composable
internal fun RowIcon(icon: ImageVector, tint: Color) {
    Surface(Modifier.size(40.dp), shape = CircleShape, color = tint) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(22.dp), tint = Color.White) }
    }
}

/** A settings row with an on/off switch at its end; tapping anywhere on it flips the switch. */
@Composable
internal fun SettingSwitch(icon: ImageVector, tint: Color, headline: String, description: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(icon, tint)
        Column(Modifier.padding(start = 16.dp, end = 12.dp).weight(1f)) {
            Text(headline, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        androidx.compose.material3.Switch(checked, onChange, enabled = enabled)
    }
}

@Composable
private fun SettingRow(icon: ImageVector, tint: Color, headline: String, description: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = if (description == null) 14.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(icon, tint)
        Column(Modifier.padding(start = 16.dp).weight(1f)) {
            Text(headline, style = MaterialTheme.typography.titleMedium)
            description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/**
 * Settings: this phone's person at the top in their own card (their
 * preferences), Export under it, then the groups. With no one picked for the
 * phone, the top card asks who it is.
 */
@Composable
fun SettingsScreen(onBack: () -> Unit, go: SettingsNav) {
    val context = LocalContext.current
    val info by rememberPhoneInfo()
    var choosingMe by remember { mutableStateOf(false) }
    var exportingMeals by remember { mutableStateOf(false) }
    var exportingSheets by remember { mutableStateOf(false) }
    var exportingRecipes by remember { mutableStateOf(false) }
    val hasDebug = remember { debugTools(context) != null }
    val loaded = info
    SettingsPage("Settings", onBack) {
        if (loaded == null) {
            item { Loading() }
            return@SettingsPage
        }
        val (h, avatars, me) = loaded
        val person = me?.let { h?.person(it) }
        item { ProfileCard(h, person, avatars) { if (person != null) go.preferences(person.id) else choosingMe = true } }
        item {
            SettingsGroup {
                SettingRow(Icons.Filled.Summarize, Tint.Amber, "Export my meals", "What was eaten, as a file for a doctor or a dietitian") { exportingMeals = true }
                GroupDivider()
                SettingRow(Icons.Filled.Summarize, Tint.Green, "Export to a spreadsheet", "Meals and ingredients for the days you pick, as files for Excel, Numbers or Sheets") { exportingSheets = true }
                GroupDivider()
                SettingRow(Icons.Filled.IosShare, Tint.Pink, "Export recipes", "Every recipe, for another phone with BatchWise") { exportingRecipes = true }
            }
        }
        val groups = listOf(
            listOf(SettingsCategory.Household, SettingsCategory.Recipes),
            listOf(SettingsCategory.Assistants, SettingsCategory.Sync),
            listOf(SettingsCategory.Display) + if (hasDebug) listOf(SettingsCategory.Advanced) else emptyList(),
        )
        groups.forEach { cats ->
            item {
                SettingsGroup {
                    cats.forEachIndexed { i, cat ->
                        if (i > 0) GroupDivider()
                        SettingRow(cat.icon, cat.tint, cat.title) { go.category(cat) }
                    }
                }
            }
        }
        item {
            SettingsGroup {
                SettingRow(Icons.Filled.PlayArrow, Tint.Green, "Run setup again", "Server, people, units, calories and your day, one step at a time", go.setupAgain)
            }
        }
    }
    val (h, avatars, me) = loaded ?: return
    if (choosingMe) WhosePhoneDialog(h?.members().orEmpty(), me, avatars, h) { choosingMe = false }
    if (exportingMeals) ExportMealsDialog(h, me) { exportingMeals = false }
    if (exportingSheets) ExportSheetsDialog(h) { exportingSheets = false }
    if (exportingRecipes) ShareRecipesDialog(null) { exportingRecipes = false }
}

/** This phone's person, large, with their avatar: opens their preferences. */
@Composable
private fun ProfileCard(h: Household?, person: Person?, avatars: Map<String, String>, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 24.dp, end = 16.dp, top = 18.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (h != null && person != null) {
                    Text(person.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "%,d kcal · %s".format(person.dailyKcal().roundToInt(), person.macroProfile.name.lowercase().replaceFirstChar { it.uppercase() }),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text("Your preferences", Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                } else {
                    Text("Who is this phone for?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Pick a person so their day, their portions and their preferences come first",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (h != null && person != null) Avatar(h.avatar(avatars, person), 72, Modifier.padding(start = 12.dp))
            else Surface(Modifier.padding(start = 12.dp).size(72.dp), shape = CircleShape, color = Tint.Sky) {
                Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Person, null, Modifier.size(40.dp), tint = Color.White) }
            }
        }
    }
}

/**
 * "Your preferences": this phone's person's own page (targets, diet, day
 * template), with their calorie balancing, water and this phone's drinks under it.
 */
@Composable
fun PreferencesScreen(personId: String, onBack: () -> Unit, go: SettingsNav) {
    PersonScreen(personId, onBack, title = "Your preferences") {
        SettingsGroup {
            SettingRow(Icons.Filled.Scale, Tint.Orange, "Calorie balancing", "After a big day, smaller portions for the next few days, so it evens out") { go.balancing(personId) }
            GroupDivider()
            SettingRow(Icons.Filled.WaterDrop, Tint.Sky, "Water", "The water card on the Day screen: on or off, daily goal, glass and bottle sizes") { go.water(personId) }
        }
        SettingsGroup { DrinkSettings() }
    }
}

@Composable
fun HouseholdSettingsScreen(onBack: () -> Unit, go: SettingsNav) {
    val info by rememberPhoneInfo()
    var choosingMe by remember { mutableStateOf(false) }
    val loaded = info
    SettingsPage(SettingsCategory.Household.title, onBack) {
        if (loaded == null) {
            item { Loading() }
            return@SettingsPage
        }
        val (h, avatars, me) = loaded
        item {
            SettingsGroup {
                ThisPhone.firstPeople(h?.members().orEmpty(), me).forEach { p ->
                    // This phone's person gets their whole preferences page; everyone else their own page.
                    Row(
                        Modifier.fillMaxWidth().clickable { if (p.id == me) go.preferences(p.id) else go.person(p.id) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(h!!.avatar(avatars, p), 40)
                        Column(Modifier.padding(start = 16.dp).weight(1f)) {
                            Text(p.name + if (p.id == me) "  ·  this phone" else "", style = MaterialTheme.typography.titleMedium, fontWeight = if (p.id == me) FontWeight.SemiBold else null)
                            Text(
                                "${p.dailyKcal().roundToInt()} kcal · ${p.macroProfile.name} · ${h.dayTemplates.firstOrNull { it.id == (h.schedules[p.id]?.defaultTemplateId ?: "standard") }?.name ?: "Standard"}" +
                                    (if (p.restrictions.isNotEmpty()) " · " + p.restrictions.joinToString { it.rule.name } else "") +
                                    if (p.tripId != null) " · travelling" else "",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    GroupDivider()
                }
                SettingRow(Icons.Filled.PersonAdd, Tint.Green, "Add a person") { go.person(null) }
            }
        }
        item {
            SettingsGroup {
                SettingRow(
                    Icons.Filled.Smartphone, Tint.Blue, "This phone belongs to",
                    h?.person(me ?: "")?.name?.let { "$it: their day opens first, Eaten marks are theirs, and their portion leads each recipe's nutrients" }
                        ?: "No one (a shared phone). Pick a person so their day and portions come first.",
                ) { choosingMe = true }
                GroupDivider()
                ShowEveryonesLeftoversSetting()
            }
        }
    }
    val (h, avatars, me) = loaded ?: return
    if (choosingMe) WhosePhoneDialog(h?.members().orEmpty(), me, avatars, h) { choosingMe = false }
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
    val loaded = info
    var storesOpen by remember { mutableStateOf(false) }
    if (storesOpen) StoresSheet { storesOpen = false }
    SettingsPage(SettingsCategory.Recipes.title, onBack) {
        val (recipes, review, needsLinks) = loaded ?: return@SettingsPage item { Loading() }
        item {
            SettingsGroup {
                SettingRow(Icons.Filled.Download, Tint.Orange, "Import recipes", "From a web page, a BatchWise recipe file, or another app's export file. $recipes recipes on this phone", go.import)
                GroupDivider()
                SettingRow(Icons.Filled.Storefront, Tint.Teal, "Stores", "Walmart and Kroger: which are on, your Kroger store, and cart sign-in") { storesOpen = true }
                GroupDivider()
                SettingRow(Icons.Filled.Storefront, Tint.Green, "Stores & products", "Your stores, what to buy for each food, and what you have at home", go.products)
                GroupDivider()
                SettingRow(
                    Icons.Filled.Link, Tint.Purple, "Ingredient matches",
                    listOfNotNull(
                        if (review == 0) null else "$review names need a food",
                        if (needsLinks == 0) null else "$needsLinks planned recipe${if (needsLinks == 1) " needs" else "s need"} ingredient links",
                    ).joinToString(" · ").ifEmpty { "Nothing to review" },
                    go.review,
                )
                GroupDivider()
                HomemadeBeansSetting()
                GroupDivider()
                KitchenEquipmentSetting()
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
    val loaded = server
    SettingsPage(SettingsCategory.Assistants.title, onBack) {
        val connected = (loaded ?: return@SettingsPage item { Loading() }).isNotEmpty()
        item {
            SettingsGroup {
                SettingRow(Icons.Filled.AutoAwesome, Tint.Purple, "Assistant", "Claude, OpenAI, Gemini or Ollama with your API key, or your subscription through your computer", go.assistant)
            }
        }
        item {
            SettingsGroup {
                if (connected) {
                    val waiting by rememberQuery { SyncClient.pendingCount(store) }
                    SettingRow(
                        Icons.Filled.FactCheck, Tint.Blue, "Agent proposals",
                        waiting?.takeIf { it > 0 }?.let { "$it waiting for approval" } ?: "Approve or dismiss changes agents suggested, like prices from receipts",
                        go.proposals,
                    )
                    GroupDivider()
                    AutoApproveSetting()
                } else {
                    SettingRow(Icons.Filled.FactCheck, Tint.Blue, "Agent proposals", "Changes agents suggest come through a server. Connect one in Server sync first", go.sync)
                }
            }
        }
    }
}

@Composable
fun DisplaySettingsScreen(onBack: () -> Unit, go: SettingsNav) {
    SettingsPage(SettingsCategory.Display.title, onBack) {
        item {
            SettingsGroup {
                SettingRow(Icons.Filled.Palette, Tint.Teal, "Appearance", "Light or dark, accent colour, background, and colours set by hand", go.appearance)
                GroupDivider()
                SettingRow(Icons.Filled.Accessibility, Tint.Blue, "Accessibility", "Text size, high contrast, bold text, bigger tap areas and less motion", go.accessibility)
            }
        }
        item { SettingsGroup { MeasurementsSetting(); GroupDivider(); KitchenLayoutSetting() } }
    }
}

@Composable
fun SyncSettingsScreen(onBack: () -> Unit, go: SettingsNav) {
    val server by rememberServer()
    val loaded = server
    SettingsPage(SettingsCategory.Sync.title, onBack) {
        val url = loaded ?: return@SettingsPage item { Loading() }
        item {
            SettingsGroup {
                SettingRow(Icons.Filled.Sync, Tint.Blue, "Server sync", if (url.isEmpty()) "Off. Connect to share with other phones and AI agents" else "Connected to $url", go.sync)
                GroupDivider()
                SettingRow(Icons.Filled.History, Tint.Grey, "History and undo", "Every change made on this phone", go.history)
            }
        }
    }
}

@Composable
fun AdvancedSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val walmartTest = remember { debugTools(context) }
    SettingsPage(SettingsCategory.Advanced.title, onBack) {
        if (walmartTest == null) return@SettingsPage item { EmptyState("Nothing here", "The testing tools come with test builds of the app only.") }
        item {
            SettingsGroup {
                SettingRow(Icons.Filled.Link, Tint.Grey, "Walmart link test", "Check the add-to-cart link format") { context.startActivity(walmartTest) }
            }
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

/**
 * "Export to a spreadsheet": meals and ingredients for a week or any days, as one formatted workbook (xlsx) offered to
 * the share sheet; CSV files sit behind "Other formats". The days come from a calendar range picker. It opens on this
 * week and on this person's own plan (their trip while their travel mode is on), with a choice of the household's or a
 * trip's when somebody is travelling. Amounts follow the phone's measurement system; the grams columns are always grams.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ExportSheetsDialog(h: Household?, onDone: () -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val today = Dates.today()
    val trips = h?.let { io.github.wellnoted.batchwise.core.household.Trips.trips(it) }.orEmpty()
    val mine by rememberQuery { store.myScope().tripId }
    var picked by remember { mutableStateOf<String?>(null) }
    var pickedSomething by remember { mutableStateOf(false) }
    val tripId = if (pickedSomething) picked else mine
    var from by remember { mutableStateOf(Dates.monday(today)) }
    var to by remember { mutableStateOf(Dates.monday(today).plusDays(6)) }
    var choosingDays by remember { mutableStateOf(false) }
    var other by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val problem = daysProblem(from, to)

    fun share(asWorkbook: Boolean) {
        busy = true
        scope.launch {
            val files = withContext(Dispatchers.IO) {
                runCatching {
                    val export = io.github.wellnoted.batchwise.data.MealsExportFiles.build(
                        c.store, c.catalog, from.toString(), to.toString(), io.github.wellnoted.batchwise.core.household.PlanScope.of(tripId),
                        if (WeightUnits.of(c.store) == WeightUnits.OUNCES) io.github.wellnoted.batchwise.core.units.UnitSystem.US else io.github.wellnoted.batchwise.core.units.UnitSystem.METRIC,
                    )
                    val dir = java.io.File(context.cacheDir, "exports")
                    if (asWorkbook) listOf(io.github.wellnoted.batchwise.data.MealsExportFiles.writeWorkbook(dir, export))
                    else io.github.wellnoted.batchwise.data.MealsExportFiles.write(dir, export)
                }
            }
            busy = false
            files.onSuccess { fs ->
                val uris = fs.map { FileProvider.getUriForFile(context, context.packageName + ".files", it) }
                val type = if (asWorkbook) "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" else "text/csv"
                val send = (if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris)))
                    .setType(type)
                    .putExtra(Intent.EXTRA_SUBJECT, "Meals ${Dates.range(from, to)}")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(send, if (asWorkbook) "Share the spreadsheet" else "Share the CSV files"))
                onDone()
            }.onFailure { context.toast("Couldn't export: ${it.message}") }
        }
    }

    if (choosingDays) DaysRangeDialog(from, to, onDismiss = { choosingDays = false }) { f, t -> from = f; to = t; choosingDays = false }

    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Export to a spreadsheet") },
        text = {
            Column {
                Text(
                    "One file with the meals, each meal's ingredients, each person's portion and the totals, ready for Excel, Numbers or Google Sheets.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (trips.isNotEmpty()) {
                    Text("Whose", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
                    androidx.compose.foundation.layout.FlowRow {
                        FilterChip(tripId == null, { picked = null; pickedSomething = true }, label = { Text("Household") }, modifier = Modifier.padding(end = 6.dp))
                        trips.forEach { t ->
                            FilterChip(tripId == t.id, { picked = t.id; pickedSomething = true }, label = { Text(io.github.wellnoted.batchwise.core.household.Trips.label(t)) }, modifier = Modifier.padding(end = 6.dp))
                        }
                    }
                }
                Text("Days", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
                androidx.compose.material3.OutlinedButton(onClick = { choosingDays = true }, modifier = Modifier.fillMaxWidth()) { Text(Dates.range(from, to)) }
                problem?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                TextButton(onClick = { other = !other }, Modifier.padding(top = 4.dp)) { Text(if (other) "Other formats ▴" else "Other formats ▾") }
                if (other) TextButton(onClick = { share(false) }, enabled = problem == null && !busy) { Text("Share as CSV files (meals, ingredients, totals)") }
            }
        },
        confirmButton = { TextButton(onClick = { share(true) }, enabled = problem == null && !busy) { Text(if (busy) "Making it…" else "Share spreadsheet") } },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

/** Why the days can't be exported (a year at most, the first before the last), or null. */
internal fun daysProblem(from: LocalDate, to: LocalDate): String? = when {
    to < from -> "The last day is before the first."
    ChronoUnit.DAYS.between(from, to) >= 366 -> "That's more than a year. Pick 366 days or fewer."
    else -> null
}

/** One calendar popup for the first and last day. Confirm waits for both days and for a range that can be exported. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun DaysRangeDialog(from: LocalDate, to: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate, LocalDate) -> Unit) {
    fun millis(d: LocalDate) = d.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
    fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC).toLocalDate()
    val state = androidx.compose.material3.rememberDateRangePickerState(initialSelectedStartDateMillis = millis(from), initialSelectedEndDateMillis = millis(to))
    val start = state.selectedStartDateMillis?.let(::day)
    val end = state.selectedEndDateMillis?.let(::day)
    val problem = if (start != null && end != null) daysProblem(start, end) else null
    androidx.compose.material3.DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { onPick(start!!, end!!) }, enabled = start != null && end != null && problem == null) { Text("Done") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    ) {
        Column {
            androidx.compose.material3.DateRangePicker(state, modifier = Modifier.weight(1f, fill = false).heightIn(max = 520.dp))
            problem?.let { Text(it, Modifier.padding(horizontal = 24.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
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
internal fun MeasurementsSetting() {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val units by rememberQuery { WeightUnits.of(store) }
    // The choice gets its own line under the words, so neither is squeezed.
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RowIcon(Icons.Filled.Straighten, Tint.Amber)
            Column(Modifier.padding(start = 16.dp).weight(1f)) {
                Text("Measurements", style = MaterialTheme.typography.titleMedium)
                Text("Recipes, portions, shopping lists and water. Nutrition stays in grams.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(start = 56.dp, top = 10.dp)) {
            WeightUnits.entries.forEachIndexed { i, u ->
                SegmentedButton(
                    units == u,
                    { scope.launch(Dispatchers.IO) { WeightUnits.set(c.store, u) } },
                    SegmentedButtonDefaults.itemShape(i, WeightUnits.entries.size),
                ) { Text(u.label) }
            }
        }
    }
}
