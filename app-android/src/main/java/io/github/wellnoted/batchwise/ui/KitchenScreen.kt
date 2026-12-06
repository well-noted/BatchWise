package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Kitchen
import androidx.compose.material.icons.filled.LocalDrink
import androidx.compose.material.icons.filled.WineBar
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.AcUnit
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Kitchen
import androidx.compose.material3.Checkbox
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import io.github.wellnoted.batchwise.ui.theme.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.AppContainer
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.inventory.BatchShare
import io.github.wellnoted.batchwise.core.inventory.Containers
import io.github.wellnoted.batchwise.data.BatchShares
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageArea
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.data.AreaEdits
import io.github.wellnoted.batchwise.core.inventory.InventoryStock
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.data.Barcodes
import io.github.wellnoted.batchwise.data.Kitchen
import io.github.wellnoted.batchwise.data.KitchenCheck
import io.github.wellnoted.batchwise.data.ProductPhotos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** What's in the fridge, freezer and pantry, and the prepped meals. */
@Composable
fun KitchenScreen(onSettings: () -> Unit, onPrepped: () -> Unit, onWhatToCook: () -> Unit, onInProgress: () -> Unit, onBatch: (String) -> Unit) {
    val c = appContainer()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var photos by remember { mutableStateOf(0) }
    val view by rememberQuery(photos) { Kitchen.load(store, catalog, Dates.today().toString(), imagesDir) { ProductPhotos.path(imagesDir, it) } }
    var scanned by remember { mutableStateOf<Scanned?>(null) }
    var open by remember { mutableStateOf<Kitchen.Row?>(null) }
    // A check question from a notice, shown at the top of the item's sheet.
    var question by remember { mutableStateOf<io.github.wellnoted.batchwise.core.inventory.CheckQuestion?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    // The section shown as a list ("View all"), as the Recipes screen does; null shows every section as a row of cards.
    var listing by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val listingState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Each row of cards keeps its own scroll; a notice replaces one to start at its item.
    val rowStates = remember { androidx.compose.runtime.mutableStateMapOf<String, androidx.compose.foundation.lazy.LazyListState>() }
    var flashId by remember { mutableStateOf<String?>(null) }
    // Lists or rows of cards: Settings sets which the kitchen opens with, the top bar switches for now.
    val listByDefault by rememberQuery { Kitchen.listLayout(store) }
    var switched by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val asList = switched ?: listByDefault ?: false
    var openGroups by rememberSaveable { mutableStateOf(setOf<String>()) }
    // The category chosen in the panel; kept while the screen is, not stored.
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    val collapse = remember { PanelCollapse() }
    androidx.activity.compose.BackHandler(enabled = listing != null) { listing = null }

    ScreenScaffold(
        listing?.let { k -> sectionTitle(k) } ?: "Kitchen",
        onBack = if (listing != null) ({ listing = null }) else null,
        actions = { if (listing == null) SyncButton() },
        floating = { ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text("Add") }) },
        inbox = true,
    ) { pad ->
        val all = view ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        if (all.isEmpty) return@ScreenScaffold EmptyState(
            "Nothing in the kitchen yet",
            "Add what's in your fridge, freezer and pantry. Counts are enough: nobody needs to weigh anything or type dates.",
            Modifier.padding(pad),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { adding = true }) { Text("Add something") }
                // The panel with the gear isn't shown while the kitchen is empty, and Settings (where a phone pairs with
                // a server) is reached only from there, so an empty phone needs its own way in.
                TextButton(onClick = onSettings) { Text("Settings") }
            }
        }
        val v = remember(all, category) { all.filtered(category) }
        val chosen = all.categories.firstOrNull { it.id == category }

        val actions = RowActions(
            onOpen = { open = it },
            onAdjust = { r, by -> scope.commit(c, null, Change.AdjustInventory(r.item.id, by, r.item.name)) },
            onMove = { r, to -> scope.commit(c, "Move ${r.label} to ${to.name}", AreaEdits.move(r.item, to, v.today)) },
        )
        val batchActions = RowActions({ r -> onBatch(r.item.id) }, actions.onAdjust, actions.onMove)
        // Each section is one row of cards; a notice's item is found by the row it's in.
        val sections = buildList {
            if (v.useSoon.isNotEmpty()) add("soon" to v.useSoon)
            if (v.prepped.isNotEmpty() || v.others.isNotEmpty()) add("prepped" to (v.prepped + v.others.flatMap { it.rows }))
            StorageLocation.entries.forEach { loc -> v.byLocation[loc].orEmpty().takeIf { it.isNotEmpty() }?.let { add("loc:${loc.name}" to it) } }
            if (v.inProgress.isNotEmpty()) add("proc" to v.inProgress)
            if (v.out.isNotEmpty()) add("out" to v.out)
        }
        LaunchedEffect(v) {
            val codes = sections.flatMap { it.second }.mapNotNull { it.item.barcode }
            if (codes.isNotEmpty() && withContext(Dispatchers.IO) { ProductPhotos.fetchMissing(c.imagesDir, codes) } > 0) photos++
        }
        // Taking the target clears it, which would restart this effect: the scroll and flash run in their own.
        val pendingFocus by FocusBus.pending.collectAsState()
        var target by remember { mutableStateOf<io.github.wellnoted.batchwise.data.Inbox.Target.KitchenItem?>(null) }
        LaunchedEffect(v, pendingFocus) { FocusBus.take { it as? io.github.wellnoted.batchwise.data.Inbox.Target.KitchenItem }?.let { target = it } }
        LaunchedEffect(target, category) {
            val t = target ?: return@LaunchedEffect
            // The item is hidden by the chosen category: show everything, and this runs again with the item in view.
            if (category != null && all.allRows.any { it.item.id == t.itemId } && v.allRows.none { it.item.id == t.itemId }) { category = null; return@LaunchedEffect }
            val row = sections.firstNotNullOfOrNull { (_, rows) -> rows.firstOrNull { it.item.id == t.itemId } }
            if (t.check && row != null) {
                question = withContext(Dispatchers.IO) { KitchenCheck.questions(c.store, c.catalog, v.today, limit = 50).firstOrNull { it.itemId == t.itemId } }
                open = row
            }
            val key = sections.firstOrNull { (_, rows) -> rows.any { it.item.id == t.itemId } }?.first
            if (listing != null && listing != key) listing = null
            if (asList) v.others.firstOrNull { g -> g.rows.any { it.item.id == t.itemId } }?.let { openGroups = openGroups + it.personId }
            if (key != null && listing == null && !asList) {
                // Start the section's row of cards at the item (others' meals are one card per person).
                val i = cardsOf(v, key).indexOfFirst { card -> card.any { it.item.id == t.itemId } }
                if (i >= 0) rowStates[key] = androidx.compose.foundation.lazy.LazyListState((i - 1).coerceAtLeast(0))
            }
            if (listing != null) scrollAndFlash(listingState, { sections.first { it.first == listing }.second.map { it.item.id } }, { it == t.itemId }) { k -> flashId = k as String? }
            else scrollAndFlash(listState, { sections.map { it.first } }, { k -> k == key }) { k -> flashId = if (k == null) null else t.itemId }
            target = null
        }
        val shownList = listing?.let { k -> sections.firstOrNull { it.first == k } }
        if (listing != null && shownList == null && category == null) listing = null
        Column(Modifier.fillMaxSize().padding(pad).nestedScroll(collapse)) {
        if (listing == null) KitchenPanel(
            asList, { switched = it }, all.inProgress.size, onWhatToCook, onInProgress, onSettings,
            all.chips(), category, { category = it }, collapse,
        ) else if (chosen != null) FilterLine("${chosen.emoji} ${chosen.name}") { category = null }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        if (v.isEmpty) EmptyState("Nothing in ${chosen?.name ?: "this category"}", "No items in the kitchen are in this category.") {
            OutlinedButton(onClick = { category = null }) { Text("Clear filter") }
        } else if (shownList != null) {
            // The list view: every item in the section as a wide card, with its counter.
            val (key, rows) = shownList
            LazyColumn(Modifier.fillMaxSize(), state = listingState, contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 4.dp, bottom = 88.dp)) {
                items(rows, key = { it.item.id }) { ItemRow(it, v, if (key == "proc") batchActions else actions, who = key == "prepped", flashing = flashId == it.item.id) }
            }
        } else if (asList) LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 4.dp, bottom = 88.dp)) {
            // The list layout: every section in full, each item a wide card with its counter.
            sections.forEach { (key, rows) ->
                item(key = key) {
                    val seeAll = when (key) { "prepped" -> onPrepped; "proc" -> onInProgress; else -> null }
                    KitchenSection(
                        sectionTitle(key) + if (key == "out") " (${v.out.size})" else "",
                        action = seeAll?.let { f -> { TextButton(onClick = f) { Text("See all") } } },
                    ) {
                        if (key == "prepped") {
                            v.prepped.forEach { ItemRow(it, v, actions, flashing = flashId == it.item.id) }
                            v.others.forEach { g ->
                                OthersGroup(g, g.personId in openGroups, { openGroups = if (g.personId in openGroups) openGroups - g.personId else openGroups + g.personId }) { r ->
                                    ItemRow(r, v, actions, flashing = flashId == r.item.id)
                                }
                            }
                        } else rows.forEach { ItemRow(it, v, if (key == "proc") batchActions else actions, flashing = flashId == it.item.id) }
                    }
                }
            }
        } else LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 4.dp, bottom = 88.dp)) {
            // The card view, as the Recipes screen: each section a row of picture cards, View all for the list.
            sections.forEach { (key, _) ->
                item(key = key) {
                    val viewAll = when (key) {
                        "prepped" -> onPrepped
                        "proc" -> onInProgress
                        else -> ({ listing = key })
                    }
                    val title = sectionTitle(key) + if (key == "out") " (${v.out.size})" else ""
                    KitchenSection(title, action = { TextButton(onClick = viewAll) { Text("View all") } }) {
                        androidx.compose.foundation.lazy.LazyRow(
                            state = rowStates[key] ?: androidx.compose.foundation.lazy.rememberLazyListState(),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(cardsOf(v, key), key = { card -> card.first().item.id }) { card ->
                                val first = card.first()
                                val group = v.others.firstOrNull { g -> g.rows === card }
                                ItemTile(
                                    first, faded = key == "out", flashing = card.any { it.item.id == flashId },
                                    groupTitle = group?.let { g -> "${g.name} · ${g.portions} meal${if (g.portions == 1) "" else "s"}" },
                                    onClick = { if (group != null) onPrepped() else if (key == "proc") onBatch(first.item.id) else open = first },
                                )
                            }
                        }
                    }
                }
            }
        }
        }
        }
        open?.let { r ->
            // Follow the item through edits made in the sheet (even ones the filter now hides); close it when the item goes.
            val live = all.allRows.firstOrNull { it.item.id == r.item.id }
            if (live == null) {
                open = null
                question = null
            } else {
                ItemSheet(
                    live, v.today, v.areas, v.categories, question?.takeIf { it.itemId == live.item.id },
                    onDismiss = { open = null; question = null },
                    onCommit = { summary, changes -> scope.commit(c, summary, *changes.toTypedArray()) },
                )
            }
        }
    }
    if (adding) AddItemSheet(
        scanned,
        onScan = { scanProduct(context) { code -> scope.launch { scanned = lookUp(c, code) } } },
        onDismiss = { adding = false; scanned = null },
    ) { p ->
        adding = false
        val s = scanned
        scanned = null
        scope.launch {
            val today = Dates.today().toString()
            val id = withContext(Dispatchers.IO) {
                if (s?.product != null) runCatching { ProductPhotos.save(c.imagesDir, s.code, s.product.imageUrl) }
                val changes = if (s == null) Kitchen.addChanges(c.store, c.catalog, p, today)
                else Barcodes.changes(c.store, c.catalog, p.copy(barcode = s.code), s.product, today)
                c.store.commit("Add ${p.name}", changes)
            }
            UndoBus.offer("Added ${p.name}", id)
        }
    }
}

/** Someone else's containers, folded to "Ande · 3 meals" until opened. */
@Composable
private fun OthersGroup(g: Kitchen.OthersGroup, expanded: Boolean, onToggle: () -> Unit, row: @Composable (Kitchen.Row) -> Unit) {
    ItemCard(onToggle) {
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Text("${g.name} · ${g.portions} meal${if (g.portions == 1) "" else "s"}", style = MaterialTheme.typography.titleMedium)
            g.rows.firstOrNull()?.let { Text("Soonest: ${it.useByText()}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (expanded) "Hide" else "Show", Modifier.padding(end = 12.dp))
    }
    if (expanded) g.rows.forEach { row(it) }
}

/**
 * The prepped meals: every container this phone shows, in the fridge and the
 * freezer, who it's for, a use-by colour and one-tap freeze or thaw. Other
 * people's (with "Show everyone's leftovers" on) are folded per person.
 */
@Composable
fun PreppedMealsScreen(onBack: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val data by rememberQuery { Kitchen.load(store, catalog, Dates.today().toString(), imagesDir) { ProductPhotos.path(imagesDir, it) } to WeightUnits.of(store) }
    var open by remember { mutableStateOf<Kitchen.Row?>(null) }
    var openGroups by rememberSaveable { mutableStateOf(setOf<String>()) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var flashId by remember { mutableStateOf<String?>(null) }

    ScreenScaffold("Prepped meals", onBack) { pad ->
        val (v, units) = data ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        if (v.prepped.isEmpty() && v.others.isEmpty()) return@ScreenScaffold EmptyState(
            "No prepped meals",
            "Portion a recipe in a prep session, or from a recipe's portion calculator, and its containers show here.",
            Modifier.padding(pad),
        )
        val actions = RowActions(
            onOpen = { open = it },
            onAdjust = { r, by -> scope.commit(c, null, Change.AdjustInventory(r.item.id, by, r.item.name)) },
            onMove = { r, to -> scope.commit(c, "Move ${r.label} to ${to.name}", AreaEdits.move(r.item, to, v.today)) },
        )
        val sections = buildList {
            listOf(StorageLocation.FRIDGE, StorageLocation.FREEZER).forEach { loc -> v.prepped.filter { it.item.location == loc }.takeIf { it.isNotEmpty() }?.let { add(loc.name to it) } }
            v.prepped.filter { it.item.location != StorageLocation.FRIDGE && it.item.location != StorageLocation.FREEZER }.takeIf { it.isNotEmpty() }?.let { add("ELSEWHERE" to it) }
            if (v.others.isNotEmpty()) add("OTHERS" to v.others.flatMap { it.rows })
        }
        val pendingFocus by FocusBus.pending.collectAsState()
        var target by remember { mutableStateOf<io.github.wellnoted.batchwise.data.Inbox.Target.Prepped?>(null) }
        LaunchedEffect(v, pendingFocus) { FocusBus.take { it as? io.github.wellnoted.batchwise.data.Inbox.Target.Prepped }?.let { target = it } }
        LaunchedEffect(target) {
            val t = target ?: return@LaunchedEffect
            v.others.firstOrNull { g -> g.rows.any { it.item.id == t.itemId } }?.let { openGroups = openGroups + it.personId }
            scrollAndFlash(listState, { sections.map { it.first } }, { k -> sections.first { it.first == k }.second.any { it.item.id == t.itemId } }) { k -> flashId = if (k == null) null else t.itemId }
            target = null
        }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 4.dp, bottom = 24.dp)) {
            sections.forEach { (key, rows) ->
                item(key = key) {
                    val n = rows.sumOf { (it.item.quantity?.amount ?: 1.0).toInt().coerceAtLeast(1) }
                    if (key == "OTHERS") {
                        KitchenSection("Everyone else") {
                            v.others.forEach { g ->
                                OthersGroup(g, g.personId in openGroups, { openGroups = if (g.personId in openGroups) openGroups - g.personId else openGroups + g.personId }) { r ->
                                    ItemRow(r, v, actions, who = true, units = units, flashing = flashId == r.item.id)
                                }
                            }
                        }
                    } else {
                        val title = if (key == "ELSEWHERE") "Elsewhere" else StorageLocation.valueOf(key).title
                        KitchenSection("$title · $n meal${if (n == 1) "" else "s"}") {
                            rows.forEach { ItemRow(it, v, actions, who = true, units = units, flashing = flashId == it.item.id) }
                        }
                    }
                }
            }
        }
        open?.let { r ->
            val live = (v.prepped + v.others.flatMap { it.rows }).firstOrNull { it.item.id == r.item.id }
            if (live == null) open = null else ItemSheet(live, v.today, v.areas, v.categories, null, onDismiss = { open = null }, onCommit = { summary, changes -> scope.commit(c, summary, *changes.toTypedArray()) })
        }
    }
}

private class RowActions(
    val onOpen: (Kitchen.Row) -> Unit,
    val onAdjust: (Kitchen.Row, Double) -> Unit,
    val onMove: (Kitchen.Row, StorageArea) -> Unit,
)

/** Commits [changes] off the main thread, offering undo when there's a [summary] to show. */
private fun CoroutineScope.commit(c: AppContainer, summary: String?, vararg changes: Change) = launch {
    val text = summary ?: changes.first().describe()
    val id = withContext(Dispatchers.IO) { c.store.commit(text, changes.toList()) }
    if (summary != null) UndoBus.offer(summary, id)
}


internal val StorageLocation.title: String get() = when (this) {
    StorageLocation.FRIDGE -> "Fridge"
    StorageLocation.FREEZER -> "Freezer"
    StorageLocation.PANTRY -> "Pantry"
    StorageLocation.OTHER -> "Elsewhere"
}

private val StorageLocation.place: String get() = if (this == StorageLocation.OTHER) "other place" else name.lowercase()

/** What to call a row: a leftover by its recipe. */
internal val Kitchen.Row.label: String get() = recipeTitle ?: item.name

/** "2 cans", "3", "500 g"; null when nobody counted. */
internal fun amountText(item: InventoryItem): String? {
    // A whole dish in one container: how much of it is left, not a count.
    if (item.batch?.single == true) return BatchShare.roundPercent((item.quantity?.amount ?: 1.0).coerceIn(0.0, 1.0)).toString() + "% left"
    val q = item.quantity ?: return null
    val n = InventoryStock.fmt(q.amount)
    return when {
        q.unit == MeasureUnit.ITEM -> n
        q.unit.dimension == Dimension.COUNT -> "$n ${q.unit.symbol}${if (q.amount == 1.0) "" else "s"}"
        else -> "$n ${q.unit.symbol}"
    }
}

/** Grams left in a whole dish's container, when the batch has been weighed. */
private fun batchLeftGrams(item: InventoryItem): Double? {
    val b = item.batch?.takeIf { it.single } ?: return null
    return b.grams?.let { BatchShare.roundGrams(it * (item.quantity?.amount ?: 1.0).coerceIn(0.0, 1.0)) }
}

/** "use today", "2 days past", "use by Thu"; the basis is left to the sheet. */
internal fun Kitchen.Row.useByText(): String {
    if (item.inProgress) return "in progress"
    val d = daysLeft ?: return when (useBy.basis) { "ongoing" -> "kept going"; "keeps" -> "keeps"; else -> "use-by unknown" }
    return when {
        d < -1 -> "${-d} days past use-by"
        d == -1 -> "a day past use-by"
        d == 0 -> "use today"
        d == 1 -> "use by tomorrow"
        d <= 6 -> "use by " + LocalDate.parse(useBy.date!!).dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault())
        d <= 300 -> "use by " + Dates.short(LocalDate.parse(useBy.date!!))
        // Cans and dry goods keep for years: the month is enough.
        else -> "use by " + LocalDate.parse(useBy.date!!).format(java.time.format.DateTimeFormatter.ofPattern("MMM yyyy"))
    }
}

/** Use-by colour: green, orange, red. Grey when it isn't known or doesn't apply. Colour never stands for a person. */
@Composable
internal fun useByColor(r: Kitchen.Row): Color {
    val d = r.daysLeft ?: return MaterialTheme.colorScheme.outlineVariant
    return when {
        d <= 0 -> Color(0xFFD93025)
        d <= Kitchen.SOON_DAYS -> Color(0xFFF29900)
        else -> Color(0xFF1E8E3E)
    }
}

/**
 * A section of the kitchen: a heading, then each item as its own card, like the
 * recipes. [action] sits at the heading's end ("See all").
 */
@Composable
private fun KitchenSection(title: String, action: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            action?.invoke()
        }
        content()
    }
}

/** The rounded card each kitchen item sits on. */
@Composable
private fun ItemCard(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Card(
        onClick, modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), content = content,
        )
    }
}

/** A section's heading, by its key. */
private fun sectionTitle(key: String): String = when {
    key == "soon" -> "Use soon"
    key == "prepped" -> "Prepped meals"
    key == "proc" -> "In progress"
    key == "out" -> "Out"
    key.startsWith("loc:") -> StorageLocation.valueOf(key.removePrefix("loc:")).title
    else -> key
}

/** The cards in a section's row: one per item, and one per person for others' prepped meals. */
private fun cardsOf(v: Kitchen.View, key: String): List<List<Kitchen.Row>> = when {
    key == "soon" -> v.useSoon.map(::listOf)
    key == "prepped" -> v.prepped.map(::listOf) + v.others.map { it.rows }
    key == "proc" -> v.inProgress.map(::listOf)
    key == "out" -> v.out.map(::listOf)
    key.startsWith("loc:") -> v.byLocation[StorageLocation.valueOf(key.removePrefix("loc:"))].orEmpty().map(::listOf)
    else -> emptyList()
}

/**
 * An item as a picture card in a section's row, like the recipe cards: the
 * photo, its amount on the corner, the name and the use-by. [groupTitle]
 * makes it someone else's meals, as one card.
 */
@Composable
private fun ItemTile(r: Kitchen.Row, faded: Boolean, flashing: Boolean, groupTitle: String?, onClick: () -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)
    Card(
        onClick, Modifier.width(168.dp).flash(flashing, shape).then(if (faded) Modifier.alpha(0.6f) else Modifier), shape = shape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Box {
            ItemPicture(r, Modifier.fillMaxWidth().height(120.dp))
            amountText(r.item)?.takeIf { groupTitle == null }?.let { amount ->
                androidx.compose.material3.Surface(
                    Modifier.align(Alignment.TopEnd).padding(8.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                ) { Text(amount, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium) }
            }
        }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(groupTitle ?: r.label, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.height(40.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                UseByDot(r)
                Text(
                    if (groupTitle != null) "soonest ${r.useByText()}" else r.useByText(),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The use-by colour as a dot. With high contrast it gets a ring, so it shows on any background. */
@Composable
private fun UseByDot(r: Kitchen.Row) {
    val ring = if (io.github.wellnoted.batchwise.ui.theme.LocalDisplay.current.highContrast) Modifier.border(1.5.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier
    Box(Modifier.size(10.dp).background(useByColor(r), CircleShape).then(ring))
}

/**
 * A card's picture, filling [modifier]: a recipe photo cropped to fit, a pack
 * photo whole on white (they're shot on white, and cropping cuts bottles off),
 * or the food's emoji.
 */
@Composable
private fun ItemPicture(r: Kitchen.Row, modifier: Modifier) {
    val path = r.imagePath
    val pack = r.picture == Kitchen.Picture.PACK
    androidx.compose.material3.Surface(
        modifier, color = if (pack) Color.White else if (path != null) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.secondaryContainer,
    ) {
        if (path != null) coil3.compose.AsyncImage(
            java.io.File(path), null, Modifier.fillMaxSize().then(if (pack) Modifier.padding(8.dp) else Modifier),
            contentScale = if (pack) androidx.compose.ui.layout.ContentScale.Fit else androidx.compose.ui.layout.ContentScale.Crop,
        )
        // No photo of any kind: the category tile. Hook: when StoreCategory lands, pick the icon with StoreCategories.of(...) instead of the shelf kind.
        else Box(contentAlignment = Alignment.Center) {
            Text(r.emoji, fontSize = androidx.compose.ui.unit.TextUnit(44f, androidx.compose.ui.unit.TextUnitType.Sp))
        }
    }
}

/** The list card's picture: [ItemPicture], small. */
@Composable
private fun ItemThumb(r: Kitchen.Row) = ItemPicture(r, Modifier.size(56.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)))

/** The emoji for an item without a photo: a jar for a batch being made, else its kind of food. */
private val Kitchen.Row.emoji: String get() = if (item.process != null) "🫙" else useBy.category.emoji

private val io.github.wellnoted.batchwise.core.inventory.ShelfCategory.emoji: String get() = when (this) {
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.LEAFY_GREENS -> "🥬"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.FRESH_HERBS -> "🌿"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.BERRIES -> "🍓"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.ROOT_VEG -> "🥔"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.VEGETABLES -> "🥕"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.FRUIT -> "🍎"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.MILK -> "🥛"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.YOGURT -> "🥣"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.SOFT_CHEESE, io.github.wellnoted.batchwise.core.inventory.ShelfCategory.HARD_CHEESE -> "🧀"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.BUTTER -> "🧈"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.EGGS -> "🥚"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.RAW_POULTRY -> "🍗"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.GROUND_MEAT, io.github.wellnoted.batchwise.core.inventory.ShelfCategory.RAW_MEAT -> "🥩"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.RAW_FISH -> "🐟"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.CURED_MEAT -> "🥓"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.TOFU -> "🥢"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.COOKED -> "🍲"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.BREAD -> "🍞"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.CANNED -> "🥫"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.DRY_GOODS -> "🌾"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.CONDIMENTS -> "🫙"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.OILS -> "🫒"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.SPICES -> "🧂"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.NUTS -> "🥜"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.SNACKS -> "🍪"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.SWEETS -> "🍯"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.BEVERAGES -> "🧃"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.FROZEN -> "🧊"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.LEFTOVERS -> "🍱"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.FERMENTED_PICKLED -> "🥒"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.BAKING_AGENTS -> "🧁"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.FLOUR_MEAL -> "🌾"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.PLANT_MILK -> "🥛"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.CULTURED_DAIRY -> "🥣"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.MUSHROOMS -> "🍄"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.ROOT_FRIDGE -> "🥕"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.ALCOHOL_SPIRITS -> "🥃"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.WINE -> "🍷"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.WINE_BOX -> "🍷"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.BEER_CIDER -> "🍺"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.SODA_WATER -> "🥤"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.SUGAR_HONEY -> "🍯"
    io.github.wellnoted.batchwise.core.inventory.ShelfCategory.OTHER -> "🍽"
}

/**
 * One item as a card. [who] always names whose container a leftover is (the
 * prepped-meals screen); otherwise only when everyone's show. [units] adds a container's weight.
 */
@Composable
private fun ItemRow(r: Kitchen.Row, v: Kitchen.View, a: RowActions, who: Boolean = false, units: WeightUnits? = null, flashing: Boolean = false) {
    val item = r.item
    val counted = item.count != null && item.batch?.single != true
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    ItemCard({ a.onOpen(r) }, Modifier.flash(flashing, androidx.compose.foundation.shape.RoundedCornerShape(20.dp))) {
        ItemThumb(r)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(r.label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // The use-by leads, with its colour: green, orange or red.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                UseByDot(r)
                Text(r.useByText(), style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val parts = listOfNotNull(
                // Whose it is, wherever more than this phone's own can show.
                if (item.isLeftover && (v.showEveryone || who || v.me == null)) (if (r.shared) "Shared" else r.personName) else if (r.shared) "Shared" else null,
                if (item.together != null) "Stored together" else null,
                units?.let { u -> if (item.together != null) Containers.totalGrams(item)?.let { "about " + Measures.weight(it, u) } else item.portionGrams?.let { Measures.weight(it, u) + " each" } },
                units?.let { u -> batchLeftGrams(item)?.let { "about ${Measures.weight(it, u)} left" } },
                // In the use-soon and prepped lists the place isn't in a header.
                if (item.isLeftover || r.daysLeft?.let { it <= Kitchen.SOON_DAYS } == true || v.severalAreas(item.location)) v.areaName(item) else null,
                levelText(item.level),
            )
            if (parts.isNotEmpty()) Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (item.restock || item.inProgress) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 2.dp)) {
                if (item.inProgress) Chip("In progress")
                if (item.restock) Chip("Regular")
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (item.isLeftover) {
                // One-tap freeze or thaw for prepped meals.
                val to = if (item.location == StorageLocation.FREEZER) StorageLocation.FRIDGE else StorageLocation.FREEZER
                var choosing by remember { mutableStateOf(false) }
                IconButton(onClick = { AreaEdits.quickTarget(v.areas, to)?.let { a.onMove(r, it) } ?: run { choosing = true } }) {
                    Icon(if (to == StorageLocation.FREEZER) Icons.Outlined.AcUnit else Icons.Outlined.Kitchen, if (to == StorageLocation.FREEZER) "Freeze" else "Thaw in the fridge")
                }
                // Several freezers (or fridges): it asks which.
                if (choosing) AreaPickerSheet(
                    if (to == StorageLocation.FREEZER) "Freeze ${r.label} in" else "Thaw ${r.label} in", current = null, onlyType = to,
                    onPick = { area -> choosing = false; area?.let { a.onMove(r, it) } }, onDismiss = { choosing = false },
                )
            }
            if (counted && !item.inProgress) {
                IconButton(onClick = { a.onAdjust(r, -1.0) }, enabled = (item.count ?: 0.0) > 0) { Icon(Icons.Outlined.Remove, "One fewer") }
                Text(amountText(item) ?: "", style = MaterialTheme.typography.titleSmall)
                IconButton(onClick = { a.onAdjust(r, 1.0) }) { Icon(Icons.Outlined.Add, "One more") }
            } else amountText(item)?.let { Text(it, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.titleSmall) }
        }
    }
}

private fun levelText(level: StockLevel): String? = when (level) {
    StockLevel.IN_STOCK -> null
    StockLevel.OPENED -> "Opened"
    StockLevel.LOW -> "Low"
    StockLevel.OUT -> "Out"
}

private fun basisText(r: Kitchen.Row): String = when (r.useBy.basis) {
    "given" -> "a date you gave"
    "estimate" -> "someone's estimate"
    "opened" -> "estimated from when it was opened"
    "fridge", "freezer", "pantry" -> "estimated for ${r.useBy.category.label.lowercase()} in the ${r.useBy.basis}"
    "keeps" -> "it doesn't spoil when kept sealed"
    "unknown" -> "no date known"
    else -> r.useBy.basis
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ItemSheet(r: Kitchen.Row, today: String, areas: List<StorageArea>, categories: List<io.github.wellnoted.batchwise.core.household.StoreCategoryDef>, question: io.github.wellnoted.batchwise.core.inventory.CheckQuestion?, onDismiss: () -> Unit, onCommit: (String, List<Change>) -> Unit) {
    val item = r.item
    var moving by remember { mutableStateOf<StorageArea?>(null) }
    var choosingArea by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(r.label, style = MaterialTheme.typography.titleLarge)
            Text(
                listOfNotNull(amountText(item), AreaEdits.placeName(areas, item), if (item.isLeftover) (if (r.shared) "Shared" else r.personName) else null).joinToString(" · "),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            r.useBy.hint?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            // The quick check that brought you here, answered with a tap.
            question?.let { q ->
                var asked by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { asked = true }
                Column(
                    Modifier.fillMaxWidth().flash(asked)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(q.question, style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        KitchenCheck.answers(q).forEach { ans ->
                            OutlinedButton(onClick = { onCommit("${q.name}: ${ans.label.lowercase()}", KitchenCheck.changes(q, ans, today)); onDismiss() }) { Text(ans.label) }
                        }
                    }
                }
            }

            if (Kitchen.canSwitch(item)) {
                val size = item.unitSize!!
                val byWeight = Kitchen.tracksWeight(item)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (byWeight) "Tracked by weight" else "Counted in packs", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "Packs of ${InventoryStock.fmt(size.amount)} ${size.unit.symbol}. " +
                                if (byWeight) "Using some takes off what was used." else "Using part of one marks it opened.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = {
                        Kitchen.switched(item)?.let { onCommit(if (byWeight) "Count ${item.name} in packs" else "Track ${item.name} by weight", listOf(Change.UpsertInventoryItem(it))) }
                    }) { Text(if (byWeight) "Count packs" else "Track weight") }
                }
            }
            if (!item.inProgress) {
                Text("How much is left", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StockLevel.entries.forEach { lvl ->
                        FilterChip(
                            selected = item.level == lvl,
                            onClick = { if (item.level != lvl) onCommit(Change.SetInventoryLevel(item.id, lvl, today, item.name).describe(), listOf(Change.SetInventoryLevel(item.id, lvl, today, item.name))) },
                            label = { Text(levelText(lvl) ?: "In stock") },
                        )
                    }
                }

                Text("Use by", style = MaterialTheme.typography.labelLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.useBy.date?.let { LocalDate.parse(it) }?.let { d -> Dates.day(d) + if (d.year != Dates.today().year) " ${d.year}" else "" } ?: "Not known")
                        Text(basisText(r), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { picking = true }) { Text("Change") }
                    if (item.expires != null) TextButton(onClick = {
                        onCommit("Estimate when ${item.name} goes off", listOf(Change.SetInventoryExpiry(item.id, null, name = item.name)))
                    }) { Text("Use estimate") }
                }

                Text("Where it is", style = MaterialTheme.typography.labelLarge)
                OutlinedButton(onClick = { choosingArea = true }) { Text(AreaEdits.placeName(areas, item) + " · Move…") }
            }

            if (!item.inProgress) CategoryRow(r, categories, appContainer().store.household(), onCommit)

            if (item.isLeftover && !item.inProgress) {
                BatchSection(item, today, onCommit)
                TogetherSection(item, today, onCommit)
            }

            if (!item.isLeftover) Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("A regular")
                    Text("Goes on the shopping list when it's low or out", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(item.restock, { on -> onCommit(if (on) "Keep ${item.name} stocked" else "Stop restocking ${item.name}", listOf(Change.UpsertInventoryItem(item.copy(restock = on)))) })
            }

            HorizontalDivider()
            TextButton(onClick = { confirmDelete = true }) { Text("Remove from the kitchen", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (choosingArea) {
        val here = AreaEdits.areaOf(areas, item)
        AreaPickerSheet("Move ${r.label} to", current = here.id, onDismiss = { choosingArea = false }, onPick = { area ->
            choosingArea = false
            if (area != null && area.id != here.id) {
                if ((item.count ?: 0.0) > 1.0) moving = area
                else onCommit("Move ${r.label} to ${area.name}", listOf(AreaEdits.move(item, area, today)))
            }
        })
    }
    moving?.let { to ->
        MoveSomeDialog(r, to, onDismiss = { moving = null }) { n ->
            moving = null
            val all = n >= (item.count ?: 0.0)
            onCommit(
                "Move ${if (all) "" else InventoryStock.fmt(n) + " of "}${r.label} to ${to.name}",
                listOf(AreaEdits.move(item, to, today, count = if (all) null else n, newId = if (all) null else Kitchen.newId())),
            )
        }
    }
    if (picking) {
        val initial = r.useBy.date?.let { LocalDate.parse(it).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
        val state = rememberDatePickerState(initialSelectedDateMillis = initial)
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    picking = false
                    state.selectedDateMillis?.let { ms ->
                        val d = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate().toString()
                        onCommit("${item.name}: use by $d", listOf(Change.SetInventoryExpiry(item.id, d, name = item.name)))
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Remove ${r.label}?") },
        text = { Text("To say it's used up instead, mark it Out: it stays here so it can be restocked.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; onDismiss(); onCommit("Remove ${r.label}", listOf(Change.DeleteInventoryItem(item.id))) }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

/**
 * A cooked batch's weight, optional: said once (or estimated), it turns each
 * planned portion into grams to take. Nothing asks for it.
 */
@Composable
private fun BatchSection(item: InventoryItem, today: String, onCommit: (String, List<Change>) -> Unit) {
    val c = appContainer()
    val units = remember { WeightUnits.of(c.store) }
    val shares by rememberQuery(item.id, item.quantity, item.batch) { BatchShares.planned(store, catalog, item, today) { g -> Measures.weight(g, units) } }
    var weighing by remember { mutableStateOf(false) }
    val total = item.batch?.grams
    Text("Weight", style = MaterialTheme.typography.labelLarge)
    val inBox = item.together?.let { Containers.totalGrams(item) }
    Text(
        when {
            item.together != null -> if (inBox == null) "Not weighed. Add what's in the container, or a guess, to see the grams to take." else
                "About ${Measures.weight(inBox, units)} in the container" + (if (Containers.estimated(item)) " (an estimate)" else "") + "."
            total == null -> "Not weighed. Add the batch's weight, or a guess, to see the grams to take for each portion."
            else -> "The whole batch is about ${Measures.weight(total, units)}" + (if (item.batch?.estimated == true) " (an estimate)" else "") +
                (batchLeftGrams(item)?.let { ", about ${Measures.weight(it, units)} left" } ?: "") + "."
        },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    shares?.forEach { Text("${it.label}: ${it.text}", style = MaterialTheme.typography.bodyMedium) }
    TextButton(onClick = { weighing = true }) { Text(if (total == null && inBox == null) "Add weight" else "Update weight") }
    if (weighing) WeighDialog(item, units, onDismiss = { weighing = false }) { changes ->
        weighing = false
        onCommit("Weigh ${item.name}", changes)
    }
}

/**
 * Portions stored together: what's in the container and each person's share,
 * and the one control for rearranging them. A shared container offers
 * "Split apart" (a second step: how many to take out); an ordinary one offers
 * "Put together" when there's another container of the same recipe in the same
 * place (a second step: which ones).
 */
@Composable
private fun TogetherSection(item: InventoryItem, today: String, onCommit: (String, List<Change>) -> Unit) {
    val c = appContainer()
    val units = remember { WeightUnits.of(c.store) }
    val household = remember { c.store.household() }
    val who: (String?) -> String = { id -> id?.let { household?.person(it)?.name } ?: "Anyone" }
    val peers by rememberQuery(item.id, item.quantity, item.together, item.location) {
        store.inventory().filter { it.id != item.id && Containers.combineProblem(listOf(item, it)) == null }
    }
    var step by remember { mutableStateOf(false) }
    val shared = item.together != null
    if (shared) {
        Text("Stored together", style = MaterialTheme.typography.labelLarge)
        val portions = InventoryStock.fmt(item.quantity?.amount ?: 0.0)
        Text(
            listOfNotNull("$portions portion${if (portions == "1") "" else "s"}", Containers.totalGrams(item)?.let { "about " + Measures.weight(it, units) }).joinToString(" · "),
            style = MaterialTheme.typography.bodyMedium,
        )
        Containers.shares(item).forEach { s ->
            Text(
                "${who(s.personId)}: ${s.percent}% (${s.portions} portion${if (s.portions == 1) "" else "s"})" + (s.grams?.let { " · " + Measures.weight(it, units) } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (shared && Containers.splitProblem(item) == null) TextButton(onClick = { step = true }) { Text("Split apart…") }
    else if (!shared && peers?.isNotEmpty() == true && Containers.wholeCount(item) != null) TextButton(onClick = { step = true }) { Text("Put together with another…") }
    if (step && shared) SplitDialog(item, onDismiss = { step = false }) { n ->
        step = false
        val all = n >= (Containers.wholeCount(item) ?: 0)
        val many = (household?.people?.size ?: 0) > 1
        onCommit(
            if (all) "Split ${item.name} into separate portions" else "Take $n out of ${item.name}",
            Containers.split(item.id, n, c.store.inventory()) { p -> Containers.baseName(item.name) + if (many && p.personId != null) " (${who(p.personId)})" else "" },
        )
    }
    if (step && !shared) CombineDialog(item, peers.orEmpty(), who, units, onDismiss = { step = false }) { ids ->
        step = false
        runCatching { Containers.combine(listOf(item.id) + ids, c.store.inventory(), c.store.planEntries(today, io.github.wellnoted.batchwise.core.household.IsoDates.plusDays(today, 60))) }
            .onSuccess { onCommit("Put ${Containers.baseName(item.name)} portions together", it) }
    }
}

/** Second step of splitting: how many portions come out into containers of their own. */
@Composable
private fun SplitDialog(item: InventoryItem, onDismiss: () -> Unit, onSplit: (Int) -> Unit) {
    val max = Containers.wholeCount(item) ?: 1
    var n by remember { mutableStateOf(max) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Take portions out of ${Containers.baseName(item.name)}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                    IconButton(onClick = { n = (n - 1).coerceAtLeast(1) }, enabled = n > 1) { Icon(Icons.Outlined.Remove, "Fewer") }
                    Text("$n of $max", style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { n = (n + 1).coerceAtMost(max) }, enabled = n < max) { Icon(Icons.Outlined.Add, "More") }
                }
                Text(
                    if (n == max) "Each portion goes in a container of its own." else "These come out as containers of their own; the other ${max - n} stay together.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSplit(n) }) { Text(if (n == max) "Split apart" else "Take out") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Second step of combining: which other containers of this recipe, in this place, join [item]. */
@Composable
private fun CombineDialog(item: InventoryItem, peers: List<InventoryItem>, who: (String?) -> String, units: WeightUnits, onDismiss: () -> Unit, onCombine: (List<String>) -> Unit) {
    var picked by remember { mutableStateOf(setOf<String>()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Put ${Containers.baseName(item.name)} together") },
        text = {
            Column {
                Text("Choose what joins this container. The portions keep their weights and who they're for.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                peers.forEach { p ->
                    val n = InventoryStock.fmt(p.quantity?.amount ?: 0.0)
                    Row(Modifier.fillMaxWidth().clickable { picked = if (p.id in picked) picked - p.id else picked + p.id }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(p.id in picked, { picked = if (it) picked + p.id else picked - p.id })
                        Text(
                            listOfNotNull(who(p.personId), "$n portion${if (n == "1") "" else "s"}", Containers.totalGrams(p)?.let { Measures.weight(it, units) }, p.added).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onCombine(picked.toList()) }, enabled = picked.isNotEmpty()) { Text("Put together") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Says what a batch weighs, or what's left of it, in the phone's unit. */
@Composable
private fun WeighDialog(item: InventoryItem, units: WeightUnits, onDismiss: () -> Unit, onSave: (List<Change>) -> Unit) {
    val shared = item.together != null
    val canLeft = shared || item.batch?.grams != null || !(item.batch?.single ?: false)
    var whole by remember { mutableStateOf(!shared && (item.batch?.grams == null || !canLeft)) }
    var text by remember { mutableStateOf("") }
    var estimate by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val unit = if (units == WeightUnits.OUNCES) "oz" else "g"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Weigh ${item.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!shared) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(whole, { whole = true }, label = { Text("The whole batch") })
                    FilterChip(!whole, { if (canLeft) whole = false }, label = { Text("What's left") }, enabled = canLeft)
                }
                OutlinedTextField(
                    text, { text = it; error = null }, label = { Text(if (shared) "Everything in the container, in $unit" else "Weight in $unit") }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                )
                if (whole || shared) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(estimate, { estimate = it })
                    Text("It's a guess", style = MaterialTheme.typography.bodyMedium)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val n = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }
                if (n == null) { error = "Enter a weight above zero"; return@TextButton }
                val grams = Measures.toGrams(n, units)
                runCatching { BatchShare.weighed(item, if (whole) grams else null, if (whole) null else grams, estimate) }
                    .onSuccess(onSave).onFailure { error = it.message }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** How many units to freeze, thaw or move, defaulting to all of them. */
@Composable
private fun MoveSomeDialog(r: Kitchen.Row, to: StorageArea, onDismiss: () -> Unit, onMove: (Double) -> Unit) {
    val max = r.item.count ?: 1.0
    var n by remember { mutableStateOf(max) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("How many to move to ${to.name}?") },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = { n = (n - 1).coerceAtLeast(1.0) }, enabled = n > 1) { Icon(Icons.Outlined.Remove, "Fewer") }
                Text("${InventoryStock.fmt(n)} of ${InventoryStock.fmt(max)}", style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { n = (n + 1).coerceAtMost(max) }, enabled = n < max) { Icon(Icons.Outlined.Add, "More") }
            }
        },
        confirmButton = { TextButton(onClick = { onMove(n) }) { Text("Move") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Units offered when adding by hand: counts first, since nobody needs to weigh anything. */
/** Units to add in, the phone's measurement system first. */
private fun addUnits(imperial: Boolean): List<MeasureUnit> {
    val counts = listOf(MeasureUnit.ITEM, MeasureUnit.CAN)
    val us = listOf(MeasureUnit.OZ, MeasureUnit.LB, MeasureUnit.FL_OZ)
    val metric = listOf(MeasureUnit.G, MeasureUnit.KG, MeasureUnit.ML, MeasureUnit.L)
    return counts + if (imperial) us + metric else metric + us
}

/** One block of the Add sheet: a rounded card with a small title. */
@Composable
private fun AddCard(title: String?, content: @Composable () -> Unit) {
    io.github.wellnoted.batchwise.ui.theme.Card(
        Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            content()
        }
    }
}

/**
 * Add something: what it is (typed or scanned), how much, and where (its
 * usual place unless picked). Weights and volumes are kept as they are, so
 * 24 oz of rice is 24 oz until some is used.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun AddItemSheet(scanned: Scanned?, onScan: () -> Unit, onDismiss: () -> Unit, onAdd: (Purchase) -> Unit) {
    val imperial by rememberQuery { WeightUnits.of(store) == WeightUnits.OUNCES }
    var name by rememberSaveable(scanned?.code) { mutableStateOf(scanned?.name.orEmpty()) }
    var count by rememberSaveable { mutableStateOf("1") }
    var unit by rememberSaveable { mutableStateOf(MeasureUnit.ITEM) }
    var whereArea by rememberSaveable { mutableStateOf<String?>(null) }
    var choosingWhere by remember { mutableStateOf(false) }
    val areas by rememberQuery { store.storageAreas() }
    val chosen = areas?.firstOrNull { it.id == whereArea }
    val amount = count.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }
    val counted = unit.dimension == Dimension.COUNT
    fun go() { if (name.isNotBlank() && amount != null) onAdd(Purchase(name.trim(), quantity = Quantity(amount, unit), location = chosen?.type, areaId = chosen?.id)) }
    fun step(by: Double) {
        val now = count.replace(',', '.').toDoubleOrNull() ?: 0.0
        count = InventoryStock.fmt((now + by).coerceAtLeast(if (counted) 1.0 else 0.0))
    }
    val field = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Add to the kitchen", Modifier.padding(start = 4.dp), style = MaterialTheme.typography.titleLarge)

            AddCard(null) {
                OutlinedTextField(
                    name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, shape = field,
                    placeholder = { Text("What is it? Rice, milk, black beans…") },
                    trailingIcon = { IconButton(onClick = onScan) { Icon(Icons.Outlined.QrCodeScanner, "Scan a barcode") } },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                )
                scanned?.let { s ->
                    Text(
                        when {
                            s.product != null -> "Scanned ${s.code}" + (s.product.quantityText?.let { " · $it" } ?: "") + " · details and photo from Open Food Facts"
                            s.known != null -> "Scanned ${s.code}"
                            s.offline -> "Couldn't look up ${s.code} without a connection. Name it and it's remembered."
                            else -> "Open Food Facts doesn't know ${s.code}. Name it and it's remembered."
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            AddCard(if (counted) "How many" else "How much") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.FilledTonalIconButton(onClick = { step(if (counted) -1.0 else -1.0) }) { Icon(Icons.Outlined.Remove, "Less") }
                    OutlinedTextField(
                        count, { count = it }, Modifier.weight(1f), singleLine = true, shape = field,
                        textStyle = MaterialTheme.typography.titleMedium.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                        suffix = { Text(if (unit == MeasureUnit.ITEM) "" else unit.symbol) },
                        keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal, imeAction = ImeAction.Done),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { go() }),
                    )
                    androidx.compose.material3.FilledTonalIconButton(onClick = { step(1.0) }) { Icon(Icons.Outlined.Add, "More") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    addUnits(imperial == true).forEach { u ->
                        FilterChip(unit == u, { unit = u }, label = { Text(if (u == MeasureUnit.ITEM) "items" else u.symbol) })
                    }
                }
            }

            AddCard("Where") {
                OutlinedButton(onClick = { choosingWhere = true }) { Text(chosen?.name ?: "Usual place") }
            }
            if (choosingWhere) AreaPickerSheet(
                "Where does it go?", current = whereArea, allowUsual = true, onDismiss = { choosingWhere = false },
                onPick = { area -> whereArea = area?.id; choosingWhere = false },
            )

            Text(
                "Dated today. How long it keeps is estimated from what it is and where it goes.",
                Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            androidx.compose.material3.Button(
                onClick = ::go, enabled = name.isNotBlank() && amount != null,
                modifier = Modifier.fillMaxWidth().height(52.dp), shape = androidx.compose.foundation.shape.RoundedCornerShape(26.dp),
            ) { Text("Add") }
        }
    }
}

/**
 * Drink pairings: off unless turned on, and alcohol only with its own switch.
 * Both are this phone's, so they suit whoever uses it.
 */
@Composable
internal fun DrinkSettings() {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val state by rememberQuery { Triple(io.github.wellnoted.batchwise.data.Drinks.on(store), io.github.wellnoted.batchwise.data.Drinks.alcoholSetting(store), io.github.wellnoted.batchwise.data.Drinks.personAvoidsAlcohol(store)) }
    val (on, alcohol, avoids) = state ?: return
    SettingSwitch(Icons.Filled.LocalDrink, Tint.Pink, "Drink pairings", "On this phone. Suggests a drink to go with a recipe.", on) { v ->
        scope.launch(Dispatchers.IO) { io.github.wellnoted.batchwise.data.Drinks.setOn(c.store, v) }
    }
    if (on) SettingSwitch(
        Icons.Filled.WineBar, Tint.Purple, "Include alcoholic drinks",
        if (avoids) "Off, because this phone's person avoids alcohol." else "Off, only coffee, tea, juice and other non-alcoholic drinks are suggested.",
        alcohol && !avoids, enabled = !avoids,
    ) { v -> scope.launch(Dispatchers.IO) { io.github.wellnoted.batchwise.data.Drinks.setAlcohol(c.store, v) } }
}

/** Whether the kitchen opens as rows of picture cards or as lists. */
@Composable
internal fun KitchenLayoutSetting() {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val asList by rememberQuery { Kitchen.listLayout(store) }
    // The choice gets its own line under the words, as Measurements does.
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RowIcon(Icons.Outlined.GridView, Tint.Teal)
            Column(Modifier.padding(start = 16.dp).weight(1f)) {
                Text("Kitchen layout", style = MaterialTheme.typography.titleMedium)
                Text("How the kitchen opens. The button at its top switches for now.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(start = 56.dp, top = 10.dp)) {
            listOf(false to "Cards", true to "List").forEachIndexed { i, (list, label) ->
                SegmentedButton(
                    (asList ?: false) == list,
                    { scope.launch(Dispatchers.IO) { Kitchen.setListLayout(c.store, list) } },
                    SegmentedButtonDefaults.itemShape(i, 2),
                ) { Text(label) }
            }
        }
    }
}

/** "Show everyone's leftovers": a per-phone setting for whoever does the main cooking. */
@Composable
internal fun ShowEveryonesLeftoversSetting() {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val on by rememberQuery { Kitchen.showEveryone(store) }
    SettingSwitch(
        Icons.Filled.Kitchen, Tint.Teal, "Show everyone's leftovers",
        "On this phone. Off, the kitchen shows only this phone's person's prepped meals and shared ones. For whoever does the main cooking.",
        on == true,
    ) { v -> scope.launch(Dispatchers.IO) { Kitchen.setShowEveryone(c.store, v) } }
}
