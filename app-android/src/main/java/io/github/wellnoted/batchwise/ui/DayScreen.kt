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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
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
import io.github.wellnoted.batchwise.data.EntryView
import io.github.wellnoted.batchwise.data.PlanView
import io.github.wellnoted.batchwise.data.Planning
import io.github.wellnoted.batchwise.data.ThisPhone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * One person's day: what they've eaten against their target, and each
 * planned meal with Eaten and Swap.
 */
@Composable
fun DayScreen(onAssistant: () -> Unit, onOpenEntry: (EntryView) -> Unit, onPick: (PickTarget) -> Unit, onBatch: (String) -> Unit = {}) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    var dateText by rememberSaveable { mutableStateOf(Dates.today().toString()) }
    var personId by rememberSaveable { mutableStateOf<String?>(null) }
    val date = LocalDate.parse(dateText)
    val view by rememberQuery(dateText) { PlanView.build(store, catalog, dateText, dateText) }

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
                val target = v.dayTarget(who.id, dateText)
                val eaten = v.eatenOn(who.id, dateText)
                val planned = v.plannedOn(who.id, dateText)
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
                                val id = withContext(Dispatchers.IO) { c.store.setEaten(e.entry, p.id, on) }
                                // Eating a meal cooked ahead takes its container out of the Kitchen.
                                if (on && e.entry.fromContainer) UndoBus.offer("Ate ${e.title}: one container out", id)
                            }
                        }
                    },
                    onSwap = { onPick(PickTarget(e.entry.date, e.entry.occasionId, e.entry.id)) },
                    onPortion = { scale ->
                        who?.let { p ->
                            scope.launch {
                                val id = withContext(Dispatchers.IO) { Planning.setPortion(c.store, e.entry, p.id, scale, e.title) }
                                UndoBus.offer("${e.title}: ${Planning.portionText(scale)}", id)
                            }
                        }
                    },
                    onRemove = {
                        scope.launch {
                            val id = withContext(Dispatchers.IO) { Planning.remove(c.store, e.entry, e.title) }
                            UndoBus.offer("Removed ${e.title}", id)
                        }
                    },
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
private fun MealCard(e: EntryView, v: PlanView, personId: String?, onOpen: () -> Unit, onEaten: (Boolean) -> Unit, onSwap: () -> Unit, onRemove: () -> Unit, onPortion: (Double) -> Unit = {}) {
    var menu by remember { mutableStateOf(false) }
    var portioning by remember { mutableStateOf(false) }
    // This person's portion, as a multiple of the one sized to their targets.
    val scale = personId?.let { p -> e.entry.attendees.firstOrNull { it.personId == p }?.servings }
    val label = v.household.occasionsOn(e.entry.date).firstOrNull { it.first == e.entry.occasionId }?.second ?: e.entry.occasionId
    val eaten = personId != null && v.isEaten(e, personId)
    val attending = personId != null && e.entry.attendees.any { it.personId == personId }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clickable(onClick = onOpen)) {
        Box {
            Surface(Modifier.fillMaxWidth().aspectRatio(16f / 10f), color = MaterialTheme.colorScheme.surfaceVariant) {
                if (e.imagePath != null) AsyncImage(File(e.imagePath), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Box(contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Restaurant, null, Modifier.size(48.dp)) }
            }
            Surface(Modifier.padding(12.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)) {
                Text(label + when { e.logged -> " · logged"; e.recipeId == null -> ""; e.cookDay -> " · cook"; else -> " · leftovers" }, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge)
            }
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(e.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val kcal = personId?.let(e::kcalFor)
                Text(
                    listOfNotNull(
                        e.prepMinutes?.let { "$it min" }, kcal?.let { "$it calories" } ?: if (attending) "match ingredients to portion" else null,
                        scale?.takeIf { Math.abs(it - 1.0) > 0.01 }?.let { Planning.portionText(it) },
                    ).joinToString(" · "),
                    // The text gives way, not the avatars.
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                AvatarStack(e.entry.attendees.map { v.avatar(it.personId) })
            }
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
                        if (attending) DropdownMenuItem(text = { Text("Had more or less…") }, onClick = { menu = false; portioning = true })
                        DropdownMenuItem(text = { Text("Remove from plan") }, onClick = { menu = false; onRemove() })
                    }
                }
            }
        }
    }
    if (portioning && personId != null) PortionDialog(e.title, scale ?: 1.0, personId.let(e::kcalFor), onDismiss = { portioning = false }) { s -> portioning = false; onPortion(s) }
}


/**
 * How much of a meal someone actually had, as a multiple of their portion.
 * Calories follow it; nothing else about the plan changes.
 */
@Composable
private fun PortionDialog(title: String, scale: Double, kcal: Int?, onDismiss: () -> Unit, onSave: (Double) -> Unit) {
    var s by remember { mutableStateOf(scale) }
    // Calories for one portion, from what's shown now.
    val perPortion = kcal?.let { it / scale }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("How much did you have?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("$title, compared with the portion sized to your calories. Calories for the day follow it.", style = MaterialTheme.typography.bodySmall)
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
                Text("To change just one thing (an extra egg), ask the assistant.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(s) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
