package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.LocalBar
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.SwapHoriz
import io.github.wellnoted.batchwise.ui.theme.Card
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.household.Water
import io.github.wellnoted.batchwise.data.DrinkCounts
import io.github.wellnoted.batchwise.data.EntryView
import io.github.wellnoted.batchwise.data.PlanView
import io.github.wellnoted.batchwise.data.PlannedDrinks
import io.github.wellnoted.batchwise.data.Planning
import io.github.wellnoted.batchwise.data.ThisPhone
import io.github.wellnoted.batchwise.data.WaterLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * One person's day: what they've eaten against their target, each planned
 * meal with Eaten and Swap, the day's drinks folded into one row, and their water.
 */
@Composable
fun DayScreen(onAssistant: () -> Unit, onOpenEntry: (EntryView) -> Unit, onPick: (PickTarget) -> Unit, onBatch: (String) -> Unit = {}, onBalancing: (String) -> Unit = {}, onWater: (String) -> Unit = {}) {
    val c = appContainer()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var dateText by rememberSaveable { mutableStateOf(Dates.today().toString()) }
    var personId by rememberSaveable { mutableStateOf<String?>(null) }
    val date = LocalDate.parse(dateText)
    val view by rememberQuery(dateText) { PlanView.build(store, catalog, dateText, dateText) }
    val drinks by rememberQuery(dateText) { PlannedDrinks.day(store, catalog, dateText) }
    val water by rememberQuery(dateText) { store.household()?.people.orEmpty().mapNotNull { WaterLog.day(store, it.id, dateText) }.associateBy { it.personId } }
    val imperial by rememberQuery { WeightUnits.of(store) == WeightUnits.OUNCES }
    // A day another screen asked for (a drink count on the Week view), once.
    val asked by DayDrinks.showDay.collectAsState()
    LaunchedEffect(asked) { asked?.let { dateText = it; DayDrinks.showDay.value = null } }

    ScreenScaffold(
        dayTitle(date),
        actions = { IconButton(onClick = onAssistant) { Icon(Icons.Outlined.AutoAwesome, "Ask the assistant", tint = MaterialTheme.colorScheme.primary) } },
        inbox = true,
        floating = {
            val v = view
            if (v != null) FloatingActionButton(onClick = {
                val taken = v.on(dateText).map { it.entry.occasionId }.toSet()
                val occasion = v.household.occasionsOn(dateText).firstOrNull { it.first !in taken }?.first ?: "dinner"
                onPick(PickTarget(dateText, occasion))
            }) { Icon(Icons.Outlined.Add, "Add a meal") }
        },
    ) { pad ->
        val v = view ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        val members = ThisPhone.firstPeople(v.household.members(), v.me)
        // This phone's person unless someone else was picked.
        val who = members.firstOrNull { it.id == personId } ?: members.firstOrNull()
        val meals = v.on(dateText).sortedBy { e -> v.household.occasionsOn(dateText).indexOfFirst { it.first == e.entry.occasionId }.let { if (it < 0) 99 else it } }
        // A drink shows to the people it's for. The meal it goes with is its own entry, else the first meal at its occasion.
        val day = drinks ?: PlannedDrinks.Day.EMPTY
        val shown = day.drinks.filter { d -> who == null || who.id in d.people }
        fun mealFor(d: PlannedDrink) = meals.firstOrNull { it.entry.id == d.entryId } ?: meals.firstOrNull { it.entry.occasionId == d.occasionId }
        val onDrinkCount: (PlannedDrink, Double) -> Unit = { d, n ->
            who?.let { p ->
                scope.launch {
                    val id = withContext(Dispatchers.IO) { c.store.setDrinkCount(d, p.id, n) }
                    UndoBus.offer(if (n == 0.0) "${d.drink.name} taken off ${p.name}'s day" else "${p.name} had ${DrinkCounts.text(n)} ${d.drink.name}", id)
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 96.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { dateText = date.minusDays(1).toString() }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Previous day") }
                    Text(Dates.day(date), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (date != Dates.today()) TextButton(onClick = { dateText = Dates.today().toString() }) { Text("Today") }
                    IconButton(onClick = { dateText = date.plusDays(1).toString() }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next day") }
                }
            }
            if (who != null) item {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    members.forEach { p ->
                        val selected = p.id == who.id
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable { personId = p.id },
                        ) {
                            Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Avatar(v.avatar(p.id), 24)
                                Text(p.name, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
                // Calorie balancing for this person: what it does to the day, or an offer when it's off.
                BalancingChip(who.id, dateText, onBalancing, Modifier.padding(horizontal = 16.dp))
                val target = v.dayTarget(who.id, dateText)
                // What they had to drink counts as had and as planned.
                val drunk = day.intake(who.id)
                val eaten = v.eatenOn(who.id, dateText) + drunk
                val planned = v.plannedOn(who.id, dateText) + drunk
                if (target != null) Summary(eaten.kcal, planned.kcal, target.kcal, listOf(
                    Triple("Protein", eaten.proteinG, target.proteinG),
                    Triple("Fat", eaten.fatG, target.fatG),
                    Triple("Carbs", eaten.carbsTotalG, target.carbsG),
                ))
            }
            if (meals.isEmpty()) item {
                EmptyState("Nothing planned", "Tap + to add a meal, or plan the week from the Week tab.", Modifier.padding(top = 24.dp))
            }
            items(meals, key = { it.entry.id }) { e ->
                MealCard(
                    e, v, who?.id,
                    onOpen = { onOpenEntry(e) },
                    onEaten = { on ->
                        who?.let { p ->
                            scope.launch {
                                val id = withContext(Dispatchers.IO) { io.github.wellnoted.batchwise.data.Balance.setEaten(c.store, c.catalog, e.entry, p.id, on) }
                                // Eating a meal cooked ahead takes its container out of the Kitchen.
                                if (on && e.entry.fromContainer) UndoBus.offer("Ate ${e.title}: one container out", id)
                            }
                        }
                    },
                    onSwap = { onPick(PickTarget(e.entry.date, e.entry.occasionId, e.entry.id)) },
                    imperial = imperial == true,
                    occasions = v.household.occasionsOn(dateText),
                    onPortion = { edit ->
                        who?.let { p ->
                            scope.launch {
                                val id = withContext(Dispatchers.IO) {
                                    runCatching {
                                        // A share (null leaves it, 0 sized again) and the rest are one undoable step each; the last one is what undo offers.
                                        val shared = edit.share?.let { Planning.setShare(c.store, e.entry, p.id, it.takeIf { s -> s > 0 }, e.title) }
                                        val portion = Planning.setPortion(c.store, c.catalog, e.entry, p.id, edit.scale, edit.amounts, e.title)
                                        portion ?: shared
                                    }.getOrElse { err -> null.also { withContext(Dispatchers.Main) { context.toast(err.message ?: "Couldn't save that") } } }
                                }
                                UndoBus.offer("${e.title}: portion saved", id)
                            }
                        }
                    },
                    onMove = { occasion ->
                        scope.launch {
                            val id = withContext(Dispatchers.IO) {
                                runCatching { Planning.moveToOccasion(c.store, e.entry, occasion, e.title) }.getOrElse { err -> null.also { withContext(Dispatchers.Main) { context.toast(err.message ?: "Couldn't move that") } } }
                            }
                            if (id != null) UndoBus.offer("${e.title} moved to ${v.household.occasionsOn(dateText).firstOrNull { it.first == occasion }?.second?.lowercase() ?: occasion}", id)
                        }
                    },
                    onWeight = { w ->
                        scope.launch { UndoBus.offer("${e.title}: weight saved", withContext(Dispatchers.IO) { runCatching { Planning.setWeight(c.store, e.entry, w, e.title) }.getOrNull() }) }
                    },
                    onAddBeside = { onPick(PickTarget(e.entry.date, e.entry.occasionId)) },
                    sharing = meals.count { it.entry.occasionId == e.entry.occasionId && who != null && it.entry.attendees.any { a -> a.personId == who.id } } > 1,
                    onRemove = {
                        scope.launch {
                            val id = withContext(Dispatchers.IO) { Planning.remove(c.store, e.entry, e.title) }
                            UndoBus.offer(Planning.removedText(e.entry, e.title), id)
                        }
                    },
                )
            }
            // Drinks fold into one row after the meals; open, the cards are in meal order, then the ones on their own.
            if (shown.isNotEmpty()) {
                val open = DayDrinks.open
                item(key = "drinks") {
                    val withMeals = shown.mapNotNull { mealFor(it) }.distinct().map { e ->
                        (v.household.occasionsOn(dateText).firstOrNull { it.first == e.entry.occasionId }?.second ?: e.entry.occasionId).lowercase()
                    }
                    DrinksRow(day.summary(who?.id), withMeals, open) { DayDrinks.open = !open }
                }
                if (open) {
                    val ordered = shown.sortedBy { d -> mealFor(d)?.let(meals::indexOf) ?: meals.size }
                    items(ordered, key = { it.id }) { d -> DrinkCard(d, v, who?.id, day, onDrinkCount) }
                    item(key = "add-drink") {
                        TextButton(onClick = { onPick(PickTarget(dateText, PlannedDrinks.DRINKS, personId = who?.id)) }, Modifier.padding(horizontal = 16.dp)) {
                            Icon(Icons.Outlined.Add, null); Text(" Add a drink")
                        }
                    }
                }
            }
            // Water after the meals and drinks, for someone who has it on.
            val drank = who?.let { water?.get(it.id) }
            if (who != null && drank != null && drank.settings.enabled) item(key = "water") {
                val units = imperial == true
                WaterCard(
                    drank, who.name, units,
                    onAdd = { ml -> scope.launch { UndoBus.offer("${Water.format(ml, units)} of water", withContext(Dispatchers.IO) { WaterLog.add(c.store, who.id, dateText, ml, units) }) } },
                    onTakeOff = { scope.launch { UndoBus.offer("Took the last water off", withContext(Dispatchers.IO) { WaterLog.removeLast(c.store, who.id, dateText, units) }) } },
                    onClear = { scope.launch { UndoBus.offer("Cleared ${who.name}'s water for the day", withContext(Dispatchers.IO) { WaterLog.clear(c.store, who.id, dateText) }) } },
                    onSettings = { onWater(who.id) },
                )
            }
        }
    }
}

fun dayTitle(d: LocalDate): String = when (d) {
    Dates.today() -> "Today"
    Dates.today().plusDays(1) -> "Tomorrow"
    Dates.today().minusDays(1) -> "Yesterday"
    else -> Dates.day(d)
}

@Composable
private fun Summary(eatenKcal: Double, plannedKcal: Double, targetKcal: Double, macros: List<Triple<String, Double, Double>>) {
    Card(Modifier.fillMaxWidth().padding(16.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val ring = MaterialTheme.colorScheme.primary
            val track = MaterialTheme.colorScheme.surfaceVariant
            Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round)
                    drawArc(track, -90f, 360f, false, style = stroke)
                    val sweep = if (targetKcal > 0) (eatenKcal / targetKcal).toFloat().coerceIn(0f, 1f) * 360f else 0f
                    if (sweep > 0) drawArc(ring, -90f, sweep, false, style = stroke)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${eatenKcal.roundToInt()}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("of ${targetKcal.roundToInt()}", style = MaterialTheme.typography.labelSmall)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.secondary)
                    .zip(macros).forEach { (color, m) -> MacroBar(m.first, m.second, m.third, "g", color) }
                Text("Planned today: ${plannedKcal.roundToInt()} kcal", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MealCard(
    e: EntryView, v: PlanView, personId: String?, onOpen: () -> Unit, onEaten: (Boolean) -> Unit, onSwap: () -> Unit, onRemove: () -> Unit,
    imperial: Boolean = false, occasions: List<Pair<String, String>> = emptyList(), sharing: Boolean = false,
    onPortion: (PortionEdit) -> Unit = {}, onMove: (String) -> Unit = {}, onWeight: (Double) -> Unit = {}, onAddBeside: () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var portioning by remember { mutableStateOf(false) }
    var weighing by remember { mutableStateOf(false) }
    // This person's portion, as a multiple of the one sized to their targets (or of their share of the recipe).
    val scale = personId?.let { p -> e.entry.attendees.firstOrNull { it.personId == p }?.servings }
    val share = personId?.let { p -> e.entry.attendees.firstOrNull { it.personId == p }?.share }
    val label = v.household.occasionsOn(e.entry.date).firstOrNull { it.first == e.entry.occasionId }?.second ?: e.entry.occasionId
    val eaten = personId != null && v.isEaten(e, personId)
    val attending = personId != null && e.entry.attendees.any { it.personId == personId }
    Card(onOpen, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Box {
            Surface(Modifier.fillMaxWidth().aspectRatio(16f / 10f), color = MaterialTheme.colorScheme.surfaceVariant) {
                if (e.imagePath != null) AsyncImage(File(e.imagePath), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Restaurant, null, Modifier.size(48.dp)) }
            }
            Surface(Modifier.padding(12.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)) {
                Text(label + when { e.logged -> " · logged"; e.recipeId == null || e.readyToEat -> ""; e.cookDay -> " · cook"; else -> " · leftovers" }, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge)
            }
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(e.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val kcal = personId?.let(e::kcalFor)
                Text(
                    listOfNotNull(
                        e.prepMinutes?.let { "$it min" }, kcal?.let { "$it calories" } ?: if (attending) "match ingredients to portion" else null,
                        share?.let { Planning.shareText(it * (scale ?: 1.0)) + " (not sized to your calories)" },
                        scale?.takeIf { Math.abs(it - 1.0) > 0.01 && share == null }?.let { Planning.portionText(it) },
                    ).joinToString(" · "),
                    // The text gives way, not the avatars.
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                AvatarStack(e.entry.attendees.map { v.avatar(it.personId) })
            }
            // Cooked already: how much of the batch is their portion, and grams to take once it's been weighed.
            val store = appContainer().store
            val units = remember { WeightUnits.of(store) }
            personId?.let { e.batchShares[it] }?.let { share ->
                Text(
                    share.text { g -> Measures.weight(g, units) }.replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                )
            }
            // Portion is one tap away: quick sizes for planning ahead or for what was had, and the full dialog.
            if (attending && e.recipeId != null && !e.logged && !e.readyToEat) androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                val current = scale ?: 1.0
                listOf(0.5, 0.75, 1.0, 1.5, 2.0).forEach { x ->
                    androidx.compose.material3.FilterChip(Math.abs(current - x) < 0.01, { onPortion(PortionEdit(x, null, null)) }, label = { Text(Planning.portionChip(x)) })
                }
                androidx.compose.material3.AssistChip({ portioning = true }, label = { Text("Portion…") })
            }
            if (sharing && attending) Text(
                "Shares this meal with another: weight ${AmountFormat.number(e.entry.weight, false)}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (attending) {
                    if (eaten) FilledTonalButton(onClick = { onEaten(false) }) { Icon(Icons.Outlined.Check, null); Text(" Eaten") }
                    else OutlinedButton(onClick = { onEaten(true) }) { Icon(Icons.Outlined.Check, null); Text(" Eaten") }
                }
                OutlinedButton(onClick = onSwap) { Icon(Icons.Outlined.SwapHoriz, null); Text(" Swap") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreHoriz, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Open recipe") }, onClick = { menu = false; onOpen() })
                        if (attending) DropdownMenuItem(text = { Text("Portion or share of the recipe…") }, onClick = { menu = false; portioning = true })
                        DropdownMenuItem(text = { Text("Add another meal here") }, onClick = { menu = false; onAddBeside() })
                        DropdownMenuItem(text = { Text("Move to another meal…") }, onClick = { menu = false; moving = true })
                        if (sharing) DropdownMenuItem(text = { Text("Make it a bigger or smaller part…") }, onClick = { menu = false; weighing = true })
                        DropdownMenuItem(text = { Text("Remove from plan") }, onClick = { menu = false; onRemove() })
                    }
                }
            }
        }
    }
    if (portioning && personId != null) {
        val c = appContainer()
        // The portion line by line, for changing one thing.
        val lines by androidx.compose.runtime.produceState<List<Planning.PortionLine>?>(null, e.entry, personId) {
            value = withContext(Dispatchers.IO) { Planning.portionLines(c.store, c.catalog, e.entry, personId) }
        }
        val whole by androidx.compose.runtime.produceState<Double?>(null, e.entry) { value = withContext(Dispatchers.IO) { Planning.wholeRecipeKcal(c.store, c.catalog, e.entry) } }
        PortionDialog(
            e.title, scale ?: 1.0, personId.let(e::kcalFor), lines, if (imperial) WeightUnits.OUNCES else WeightUnits.GRAMS, share, whole,
            onDismiss = { portioning = false },
        ) { edit -> portioning = false; onPortion(edit) }
    }
    if (moving) AlertDialog(
        onDismissRequest = { moving = false },
        title = { Text("Move ${e.title} to…") },
        text = {
            Column {
                occasions.filter { it.first != e.entry.occasionId }.forEach { (id, label) ->
                    TextButton(onClick = { moving = false; onMove(id) }, Modifier.fillMaxWidth()) { Text(label, Modifier.fillMaxWidth()) }
                }
                Text("Cooked and eaten state, containers and drinks go with it. Drinks themselves can't be moved here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { moving = false }) { Text("Cancel") } },
    )
    if (weighing) {
        var w by remember { mutableStateOf(e.entry.weight) }
        AlertDialog(
            onDismissRequest = { weighing = false },
            title = { Text("How big a part of ${label.lowercase()}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Meals at one occasion share its calories by weight. Equal weights split it evenly; a meal with 3 next to one with 1 gets three quarters.", style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { w = (w - 0.5).coerceAtLeast(0.5) }, enabled = w > 0.5) { Text("−") }
                        Text(AmountFormat.number(w, false), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        OutlinedButton(onClick = { w += 0.5 }) { Text("+") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { weighing = false; onWeight(w) }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { weighing = false }) { Text("Cancel") } },
        )
    }
}

/**
 * The drinks row on the Day screen: folded by default, and left open or folded for as
 * long as the app runs. Another screen can ask the Day screen to show a day with it open.
 */
object DayDrinks {
    var open by mutableStateOf(false)
    val showDay = MutableStateFlow<String?>(null)

    fun show(date: String) { open = true; showDay.value = date }
}

/** A day's drinks in one line: how many were had, their calories, and what meals they go with. Tapping it opens or folds the cards. */
@Composable
private fun DrinksRow(s: PlannedDrinks.Summary, withMeals: List<String>, open: Boolean, onToggle: () -> Unit) {
    val title = listOfNotNull("Drinks", DrinkCounts.text(s.had), s.kcal.roundToInt().takeIf { it > 0 }?.let { "$it kcal" }).joinToString(" · ")
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onToggle),
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.LocalBar, null)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (withMeals.isNotEmpty()) Text("with " + withMeals.joinToString(" and "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) "Hide drinks" else "Show drinks")
        }
    }
}

/** A drink on the person's day: what it is and how many they had. */
@Composable
private fun DrinkCard(d: PlannedDrink, v: PlanView, personId: String?, day: PlannedDrinks.Day, onCount: (PlannedDrink, Double) -> Unit) {
    val label = v.household.occasionsOn(d.date).firstOrNull { it.first == d.occasionId }?.second ?: d.occasionId
    val had = day.count(d.id, personId)
    val each = day.kcalEach[d.id]?.takeIf { it > 0 }?.let { "${it.roundToInt()} calories each" }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.LocalBar, null)
            Column(Modifier.weight(1f)) {
                Text(d.drink.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // A drink added on its own has no meal: say how big one is instead.
                val with = if (d.onItsOwn) day.sizeEach[d.id]?.let { "$it each" } else "with ${label.lowercase()}"
                Text(listOfNotNull(with, each, d.drink.note).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // A drink is the shown person's own, so no faces: just their count.
            if (personId != null && personId in d.people) {
                // Down to none takes them off the drink (and the card goes); undo brings it back.
                IconButton(onClick = { onCount(d, (had - 1).coerceAtLeast(0.0)) }, enabled = had > 0) { Icon(Icons.Outlined.Remove, if (had <= 1) "Take off" else "One less") }
                Text(DrinkCounts.text(had), style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { onCount(d, had + 1) }, enabled = had + 1 <= 100) { Icon(Icons.Outlined.Add, "One more") }
            }
        }
    }
}

/** What the portion dialog saves: the portion as a multiple, single-ingredient amounts (null leaves them), and a share of the whole recipe (null leaves it, 0 goes back to a sized portion). */
data class PortionEdit(val scale: Double, val amounts: Map<String, io.github.wellnoted.batchwise.core.units.Quantity>?, val share: Double?)

/**
 * How much of a meal someone has or had, for planning ahead or recording after: a multiple of the
 * portion sized to their calories, a part of the whole recipe (a pizza split between two), or single
 * ingredients. Amounts are shown and typed in the chosen unit system and saved in each line's own unit.
 * A part of the recipe is not sized to any calories: the day simply counts what it holds.
 */
@Composable
private fun PortionDialog(
    title: String, scale: Double, kcal: Int?, lines: List<Planning.PortionLine>?, units: WeightUnits, share: Double?, wholeKcal: Double?,
    onDismiss: () -> Unit, onSave: (PortionEdit) -> Unit,
) {
    var s by remember { mutableStateOf(scale) }
    var ofWhole by remember { mutableStateOf(share != null) }
    var part by remember { mutableStateOf(share ?: 0.5) }
    // What they had of single lines, as typed in the chosen units; blank keeps the portion's amount.
    val typed = remember(lines, units) {
        androidx.compose.runtime.mutableStateMapOf<String, String>().apply {
            lines?.forEach { l -> l.had?.let { put(l.key, io.github.wellnoted.batchwise.core.inventory.InventoryStock.fmt(Measures.toEntry(it, units).amount)) } }
        }
    }
    // Calories for one portion, from what's shown now.
    val perPortion = if (share == null) kcal?.let { it / scale } else null
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Portion") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (ofWhole) "$title: a fixed part of the whole recipe, whatever your calories are. The day counts what it holds and may end over; nothing is squeezed."
                    else "$title, compared with the portion sized to your calories. Calories for the day follow it.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    androidx.compose.material3.FilterChip(!ofWhole, { ofWhole = false }, label = { Text("Of my portion") })
                    androidx.compose.material3.FilterChip(ofWhole, { ofWhole = true }, label = { Text("Part of the recipe") })
                }
                if (ofWhole) {
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1.0 to "All", 0.5 to "Half", 1.0 / 3 to "A third", 0.25 to "A quarter", 1.0 / 6 to "A sixth").forEach { (x, label) ->
                            androidx.compose.material3.FilterChip(Math.abs(part - x) < 0.005, { part = x }, label = { Text(label) })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { part = (part - 0.125).coerceAtLeast(0.125) }, enabled = part > 0.125) { Text("−") }
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(Planning.shareText(part), style = MaterialTheme.typography.titleMedium)
                            wholeKcal?.let { Text("about ${Math.round(it * part * s)} calories", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        OutlinedButton(onClick = { part = (part + 0.125).coerceAtMost(20.0) }) { Text("+") }
                    }
                    Text("Split between ${(1 / part).let { n -> if (Math.abs(n - Math.round(n)) < 0.01) Math.round(n).toString() else "%.1f".format(n) }} people? Everyone who shares it takes the same part.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { s = (s - 0.25).coerceAtLeast(0.25) }, enabled = s > 0.25) { Text("−") }
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(Planning.portionText(s), style = MaterialTheme.typography.titleMedium)
                            perPortion?.let { Text("about ${Math.round(it * s)} calories", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                        OutlinedButton(onClick = { s += 0.25 }) { Text("+") }
                    }
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0.5, 1.0, 1.5, 2.0).forEach { x ->
                            androidx.compose.material3.FilterChip(Math.abs(s - x) < 0.01, { s = x }, label = { Text(Planning.portionText(x)) })
                        }
                    }
                }
                val measured = lines.orEmpty().filter { it.planned != null }
                if (measured.isNotEmpty() && !ofWhole) {
                    androidx.compose.material3.HorizontalDivider()
                    Text("Or change one thing", style = MaterialTheme.typography.titleSmall)
                    Text("What you had in total, where it differs (4 eggs where it says 3). Calories update when you save.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    measured.forEach { l ->
                        val planned = l.planned!!
                        val shown = Measures.toEntry(planned, units)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(l.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("planned " + Measures.amount(planned, units), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            androidx.compose.material3.OutlinedTextField(
                                typed[l.key].orEmpty(), { typed[l.key] = it }, Modifier.width(104.dp), singleLine = true,
                                placeholder = { Text(io.github.wellnoted.batchwise.core.inventory.InventoryStock.fmt(shown.amount)) },
                                suffix = { Text(shown.unit.symbol) },
                                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                // Only lines typed in count. They're typed in the chosen units and saved in the line's own.
                val amounts = if (lines == null || ofWhole) null else lines.filter { it.planned != null }.mapNotNull { l ->
                    typed[l.key]?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it >= 0 }?.let { l.key to Measures.fromEntry(it, l.planned!!.unit, units) }
                }.toMap()
                onSave(PortionEdit(s, amounts, if (ofWhole) part else if (share != null) 0.0 else null))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
