package io.github.wellnoted.batchwise.ui

import io.github.wellnoted.batchwise.data.ThisPhone
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.data.Planning
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val LONG_DAY = DateTimeFormatter.ofPattern("EEEE, d MMM")

/**
 * Add a recipe to one or more days (cook once, eat over several days), for
 * chosen people and servings. Past days are allowed. A [drink] has no
 * servings and no meal: it goes on the day as a drink (occasion [io.github.wellnoted.batchwise.data.PlannedDrinks.DRINKS]),
 * one drink being one serving of its recipe. A drink is one person's own, so
 * it's for one person, who counts how many they had on the Day screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddToWeekDialog(
    recipe: Recipe,
    household: Household,
    initialDate: String,
    initialOccasion: String,
    initialAttendees: List<Attendee>,
    imagePath: String? = null,
    onDismiss: () -> Unit,
    drink: Boolean = false,
    onSave: (List<PlanEntry>) -> Unit,
) {
    val start = Dates.parse(initialDate)
    var week by remember { mutableStateOf(Dates.monday(start)) }
    val days = remember { mutableStateListOf(start) }
    // How much to make is a choice: one batch for one day, or one cook eaten over several days.
    var spread by remember { mutableStateOf(false) }
    // Part of the whole recipe for each person, not sized to calories (a pizza split between two).
    var splitting by remember { mutableStateOf(initialAttendees.any { it.share != null }) }
    var splitInto by remember { mutableStateOf(initialAttendees.firstNotNullOfOrNull { it.share }?.let { Math.round(1 / it).toInt().coerceIn(1, 12) } ?: 2) }
    var occasion by remember { mutableStateOf(if (drink) io.github.wellnoted.batchwise.data.PlannedDrinks.DRINKS else initialOccasion) }
    var choosingPeople by remember { mutableStateOf(false) }
    val servings = remember { mutableStateMapOf<String, Double>().apply { initialAttendees.forEach { put(it.personId, it.servings) } } }
    val me = appContainer().let { c -> remember(household) { ThisPhone.personId(c.store, household) } }
    val people = household.party(me).ifEmpty { household.people }
    val occasions = household.occasionsOn(days.minOrNull()?.toString() ?: initialDate)
    val today = Dates.today()

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { if (choosingPeople) choosingPeople = false else onDismiss() }) { Text(if (choosingPeople) "Back" else "Cancel") }
                    Text(if (choosingPeople) (if (drink) "Who's it for" else "Who's eating") else if (drink) "Add a drink" else "Add to plan", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                }
                HorizontalDivider()
                if (choosingPeople) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        people.forEach { p ->
                            val s = servings[p.id]
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text(p.name, style = MaterialTheme.typography.titleMedium)
                                    Text("${p.dailyKcal().toInt()} kcal a day", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (s != null && !drink) {
                                    IconButton(onClick = { servings[p.id] = (s - 0.5).coerceAtLeast(0.5) }) { Icon(Icons.Outlined.Remove, "Fewer servings") }
                                    Text(AmountFormat.number(s, true))
                                    IconButton(onClick = { servings[p.id] = s + 0.5 }) { Icon(Icons.Outlined.Add, "More servings") }
                                }
                                // A drink is one person's: picking someone picks only them.
                                if (drink) androidx.compose.material3.RadioButton(s != null, { servings.clear(); servings[p.id] = 1.0 })
                                else Switch(s != null, { on -> if (on) servings[p.id] = 1.0 else servings.remove(p.id) })
                            }
                            HorizontalDivider()
                        }
                        if (drink) Text("A drink is one person's. They count how many they had on their Day screen.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else Text("Servings are per day: 2 means a double portion each day.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RecipeThumb(imagePath, 64)
                            Column(Modifier.weight(1f)) {
                                Text(if (drink) "Drink" else occasions.firstOrNull { it.first == occasion }?.second ?: occasion, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(recipe.title, style = MaterialTheme.typography.titleMedium)
                                if (drink) io.github.wellnoted.batchwise.data.PlannedDrinks.size(recipe)?.let { Text("One drink: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                        Row(Modifier.fillMaxWidth().clickable { choosingPeople = true }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(if (drink) "For" else "People", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            Text(
                                people.filter { it.id in servings }.joinToString { it.name + (servings[it.id]?.takeIf { s -> s != 1.0 && !drink }?.let { s -> " ×${AmountFormat.number(s, true)}" } ?: "") }.ifEmpty { "Nobody" },
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
                        }
                        if (!drink) FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            occasions.forEach { (id, label) -> FilterChip(occasion == id, { occasion = id }, label = { Text(label) }) }
                        }
                        if (!drink) {
                            FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(!spread, { spread = false; while (days.size > 1) days.removeAt(days.lastIndex) }, label = { Text("Make once") })
                                FilterChip(spread, { spread = true }, label = { Text("Spread over days") })
                            }
                            Text(
                                if (spread) "Cooked once and eaten on each day you pick" + if (days.size > 1) ": ${days.size} days of it." else "."
                                else "One batch, for one day. A cake or a pizza is made once; pick Spread over days to eat it over several.",
                                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (!spread) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Split the whole recipe", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                    Switch(splitting, { splitting = it; if (it) splitInto = servings.size.coerceIn(2, 12) })
                                }
                                if (splitting) {
                                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = { splitInto = (splitInto - 1).coerceAtLeast(1) }) { Icon(Icons.Outlined.Remove, "Fewer shares") }
                                        Text("$splitInto equal shares", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                        IconButton(onClick = { splitInto = (splitInto + 1).coerceAtMost(12) }) { Icon(Icons.Outlined.Add, "More shares") }
                                    }
                                    Text(
                                        "Each person in the plan has one share of the recipe as written, not sized to their calories. The day counts what it holds, and may end over.",
                                        Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { week = week.minusWeeks(1) }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Previous week") }
                            Text(
                                if (week == Dates.monday(today)) "This week" else "Week of ${Dates.short(week)}",
                                Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            )
                            IconButton(onClick = { week = week.plusWeeks(1) }) { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next week") }
                        }
                        HorizontalDivider()
                        (0L..6L).map { week.plusDays(it) }.forEach { d ->
                            val on = d in days
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    if (drink || spread) { if (on) days.remove(d) else days.add(d) }
                                    else { days.clear(); days.add(d) }
                                }.padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(dayLabel(d, today), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = if (on) FontWeight.SemiBold else null)
                                Icon(
                                    if (on) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked, null,
                                    tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                )
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        }
                        val outside = days.filter { it < week || it > week.plusDays(6) }
                        if (outside.isNotEmpty()) {
                            Text("Also selected: " + outside.sorted().joinToString { Dates.short(it) }, Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Button(
                    enabled = servings.isNotEmpty() && days.isNotEmpty() && (drink || occasions.any { it.first == occasion }),
                    onClick = {
                        if (choosingPeople) { choosingPeople = false; return@Button }
                        val each = if (splitting && !spread && !drink) 1.0 / splitInto else null
                        val attendees = people.filter { it.id in servings }.map { Attendee(it.id, servings.getValue(it.id), share = each) }
                        onSave(days.sorted().map { d -> Planning.entry(d.toString(), occasion, recipe.id, attendees) })
                    },
                    modifier = Modifier.fillMaxWidth().padding(16.dp).navigationBarsPadding(),
                ) { Text(if (choosingPeople) "Done" else if (days.size == 1) "Add to plan" else "Add to ${days.size} days") }
            }
        }
    }
}

private fun dayLabel(d: LocalDate, today: LocalDate) = when (d) {
    today -> "Today"
    today.plusDays(1) -> "Tomorrow"
    today.minusDays(1) -> "Yesterday"
    else -> LONG_DAY.format(d)
}

