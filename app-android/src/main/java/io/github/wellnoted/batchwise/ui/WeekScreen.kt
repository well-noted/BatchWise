package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.data.LoggedBatch
import io.github.wellnoted.batchwise.data.UndoRefused
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

private class WeekModel(
    val household: Household,
    val entries: List<PlanEntry>,
    val titles: Map<String, String>,
    val images: Map<String, String?>,
    val undoable: LoggedBatch?,
)

@Composable
fun WeekScreen(onOpenEntry: (PlanEntry) -> Unit, onPick: (PickTarget) -> Unit) {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mondayText by rememberSaveable { mutableStateOf(Dates.monday(Dates.today()).toString()) }
    val monday = LocalDate.parse(mondayText)
    val sunday = monday.plusDays(6)
    val model by rememberQuery(mondayText) {
        val entries = store.planEntries(monday.toString(), sunday.toString())
        val ids = entries.mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.distinct()
        WeekModel(
            store.household() ?: Household(), entries,
            ids.associateWith { store.recipe(it)?.title ?: "Missing recipe" },
            ids.associateWith { store.imagePath(it) },
            store.latestUndoable(),
        )
    }

    ScreenScaffold(
        "Week",
        actions = {
            val u = model?.undoable
            IconButton(enabled = u != null, onClick = {
                if (u != null) scope.launch {
                    val msg = withContext(Dispatchers.IO) {
                        runCatching { c.store.undo(u.localId); "Undone: ${u.summary}" }.getOrElse { (it as? UndoRefused)?.message ?: "Couldn't undo" }
                    }
                    context.toast(msg)
                }
            }) { Icon(Icons.AutoMirrored.Outlined.Undo, "Undo ${u?.summary ?: ""}") }
        },
    ) { pad ->
        val m = model ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        Column(Modifier.fillMaxSize().padding(pad)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { mondayText = monday.minusWeeks(1).toString() }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Previous week") }
                Text(Dates.range(monday, sunday), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (monday != Dates.monday(Dates.today())) TextButton(onClick = { mondayText = Dates.monday(Dates.today()).toString() }) { Text("Today") }
                IconButton(onClick = { mondayText = monday.plusWeeks(1).toString() }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next week") }
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items((0L..6L).map { monday.plusDays(it) }, key = { it.toString() }) { day ->
                    DayCard(day, m, onOpenEntry, onPick)
                }
            }
        }
    }
}

@Composable
private fun DayCard(day: LocalDate, m: WeekModel, onOpenEntry: (PlanEntry) -> Unit, onPick: (PickTarget) -> Unit) {
    val iso = day.toString()
    val today = day == Dates.today()
    Card(
        colors = if (today) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else CardDefaults.cardColors(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(Dates.day(day) + if (today) " · today" else "", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            val dayEntries = m.entries.filter { it.date == iso }
            val occasions = m.household.occasionsOn(iso)
            val extra = dayEntries.map { it.occasionId }.distinct().filter { id -> occasions.none { it.first == id } }.map { it to it }
            (occasions + extra).forEach { (id, label) ->
                val here = dayEntries.filter { it.occasionId == id }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(0.28f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.weight(0.72f)) {
                        here.forEach { e ->
                            val recipeId = (e.source as? MealSource.FromRecipe)?.recipeId
                            Row(
                                Modifier.fillMaxWidth().clickable { onOpenEntry(e) }.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                RecipeThumb(recipeId?.let { m.images[it] }, 36)
                                Column(Modifier.weight(1f)) {
                                    Text(recipeId?.let { m.titles[it] } ?: e.source.toString(), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        e.attendees.joinToString { a ->
                                            (m.household.person(a.personId)?.name ?: a.personId) + if (a.servings != 1.0) " ×${a.servings}" else ""
                                        },
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (here.isEmpty()) {
                            TextButton(onClick = { onPick(PickTarget(iso, id)) }) {
                                Icon(Icons.Outlined.Add, null)
                                Text("Add")
                            }
                        }
                    }
                }
            }
        }
    }
}
