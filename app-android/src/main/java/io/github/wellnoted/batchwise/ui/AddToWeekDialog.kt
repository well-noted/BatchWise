package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.data.Planning

/** Pick a day, an occasion, the people and their servings. Past days are allowed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddToWeekDialog(
    recipe: Recipe,
    household: Household,
    initialDate: String,
    initialOccasion: String,
    initialAttendees: List<Attendee>,
    onDismiss: () -> Unit,
    onSave: (PlanEntry) -> Unit,
) {
    var date by remember { mutableStateOf(Dates.parse(initialDate)) }
    var week by remember { mutableStateOf(Dates.monday(Dates.parse(initialDate))) }
    var occasion by remember { mutableStateOf(initialOccasion) }
    val servings = remember {
        mutableStateMapOf<String, Double>().apply { initialAttendees.forEach { put(it.personId, it.servings) } }
    }
    val people = household.members().ifEmpty { household.people }
    val occasions = household.occasionsOn(date.toString())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to week") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(recipe.title, style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { week = week.minusWeeks(1) }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Previous week") }
                    Text("Week of ${Dates.short(week)}", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    IconButton(onClick = { week = week.plusWeeks(1) }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next week") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (0L..6L).map { week.plusDays(it) }.forEach { d ->
                        FilterChip(d == date, { date = d }, label = { Text(Dates.day(d).substringBeforeLast(' ')) })
                    }
                }
                Text("Occasion", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    occasions.forEach { (id, label) -> FilterChip(occasion == id, { occasion = id }, label = { Text(label) }) }
                }
                Text("Who's eating", style = MaterialTheme.typography.labelLarge)
                people.forEach { p ->
                    val s = servings[p.id]
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(s != null, { on -> if (on) servings[p.id] = 1.0 else servings.remove(p.id) })
                        Text(p.name, Modifier.weight(1f))
                        if (s != null) {
                            IconButton(onClick = { servings[p.id] = (s - 0.5).coerceAtLeast(0.5) }) { Icon(Icons.Outlined.Remove, "Fewer servings") }
                            Text(AmountFormat.number(s, true))
                            IconButton(onClick = { servings[p.id] = s + 0.5 }) { Icon(Icons.Outlined.Add, "More servings") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = servings.isNotEmpty() && occasions.any { it.first == occasion },
                onClick = {
                    val attendees = people.filter { it.id in servings }.map { Attendee(it.id, servings.getValue(it.id)) }
                    onSave(Planning.entry(date.toString(), occasion, recipe.id, attendees))
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
