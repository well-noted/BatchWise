package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Balance
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.people.ActivityLevel
import io.github.wellnoted.batchwise.core.people.Body
import io.github.wellnoted.batchwise.core.people.EnergyEstimator
import io.github.wellnoted.batchwise.core.people.Goal
import io.github.wellnoted.batchwise.core.people.Imperial
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.Sex
import io.github.wellnoted.batchwise.core.planning.BalanceResult
import io.github.wellnoted.batchwise.core.planning.BalanceSettings
import io.github.wellnoted.batchwise.AppContainer
import io.github.wellnoted.batchwise.data.Balance
import io.github.wellnoted.batchwise.data.ThisPhone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import kotlin.math.roundToInt

private fun kcalText(k: Double) = NumberFormat.getIntegerInstance().format(k.roundToInt()) + " kcal"

/** One person's balancing as the settings page and the Day chip show it. */
private class BalanceInfo(val person: Person, val result: BalanceResult?, val preview: BalanceResult?)

private suspend fun AppContainer.balanceInfo(personId: String, today: String): BalanceInfo? {
    val h = store.household() ?: return null
    val p = h.person(personId) ?: return null
    val r = Balance.forPerson(store, catalog, personId, today, household = h)
    val preview = if (p.balancing.enabled) null else Balance.forPerson(store, catalog, personId, today, p.balancing.copy(enabled = true), h)
    return BalanceInfo(p, r, preview)
}

/** "Calorie balancing" in Your preferences: each member's switch, spread and lowest day. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BalancingScreen(personId: String?, onBack: () -> Unit, onWorkOut: (String) -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val today = Dates.today().toString()
    val people by rememberQuery { (store.household() ?: Household()).let { h -> ThisPhone.firstPeople(h.members(), ThisPhone.personId(store, h)) } }
    var chosen by rememberSaveable { mutableStateOf(personId) }
    val who = people?.let { ps -> ps.firstOrNull { it.id == chosen } ?: ps.firstOrNull() }
    val info by rememberQuery(who?.id) { who?.let { balanceInfo(it.id, today) } }

    fun save(settings: BalanceSettings) {
        val p = info?.person ?: return
        scope.launch {
            val id = withContext(Dispatchers.IO) { Balance.set(c.store, p.id, settings) }
            UndoBus.offer("Saved ${p.name}'s balancing", id)
        }
    }

    ScreenScaffold("Calorie balancing", onBack) { pad ->
        val ps = people ?: return@ScreenScaffold Loading(Modifier.padding(pad))
        if (ps.isEmpty()) return@ScreenScaffold EmptyState("No one yet", "Add a person in Settings → Household first.", Modifier.padding(pad))
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            item {
                Text(
                    "Had a big day? Balancing makes your next few days' portions a little smaller, and a little bigger after a light day, so it evens out. " +
                        "Only how much is on your plate changes: recipes and cooking stay the same.",
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                )
                if (ps.size > 1) FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ps.forEach { p -> FilterChip(p.id == who?.id, { chosen = p.id }, label = { Text(p.name) }) }
                }
                val i = info ?: return@item Loading()
                val b = i.person.balancing.normalized()
                val normal = i.person.dailyKcal()
                HorizontalDivider(Modifier.padding(top = 8.dp))
                ListItem(
                    headlineContent = { Text("Balance ${i.person.name}'s calories") },
                    supportingContent = { Text(if (b.enabled) "On: big and light days even out over the next ${b.spread} days" else "Off: every day has the usual ${kcalText(normal)}") },
                    trailingContent = { Switch(b.enabled, { on -> save(b.copy(enabled = on)) }) },
                    modifier = Modifier.clickable { save(b.copy(enabled = !b.enabled)) },
                )
                StatusText(i)

                HorizontalDivider()
                SettingTitle("Spread it over")
                var spread by remember(b.spread) { mutableFloatStateOf(b.spread.toFloat()) }
                Text(
                    "${spread.roundToInt()} days. Fewer days evens things out sooner; more days makes each day's change smaller.",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    spread, { spread = it.roundToInt().toFloat() },
                    Modifier.padding(horizontal = 16.dp),
                    valueRange = BalanceSettings.MIN_SPREAD.toFloat()..BalanceSettings.MAX_SPREAD.toFloat(),
                    steps = BalanceSettings.MAX_SPREAD - BalanceSettings.MIN_SPREAD - 1,
                    onValueChangeFinished = { save(b.copy(spreadDays = spread.roundToInt())) },
                )

                HorizontalDivider()
                SettingTitle("Smallest day")
                var lowest by remember(b.lowestPercent) { mutableFloatStateOf(b.lowestPercent.toFloat()) }
                val low = lowest.roundToInt()
                Text(
                    (if (low == 0) "No limit: after a very big day, a day can go down to nothing, like a fast."
                    else "A day never drops below $low% of your usual, ${kcalText(normal * low / 100)}.") +
                        " It never goes above ${BalanceSettings.HIGHEST_PERCENT}%, ${kcalText(normal * BalanceSettings.HIGHEST_PERCENT / 100)}.",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    lowest, { lowest = ((it / 5).roundToInt() * 5).toFloat() },
                    Modifier.padding(horizontal = 16.dp),
                    valueRange = 0f..BalanceSettings.MAX_LOWEST.toFloat(),
                    steps = BalanceSettings.MAX_LOWEST / 5 - 1,
                    onValueChangeFinished = { save(b.copy(lowestPercent = lowest.roundToInt())) },
                )
                if (b.spreadDays != BalanceSettings.DEFAULT_SPREAD || b.lowestPercent != BalanceSettings.DEFAULT_LOWEST) {
                    TextButton(onClick = { save(b.copy(spreadDays = BalanceSettings.DEFAULT_SPREAD, lowestPercent = BalanceSettings.DEFAULT_LOWEST)) }, Modifier.padding(horizontal = 8.dp)) {
                        Text("Back to ${BalanceSettings.DEFAULT_SPREAD} days and ${BalanceSettings.DEFAULT_LOWEST}%")
                    }
                }

                HorizontalDivider(Modifier.padding(top = 8.dp))
                ListItem(
                    headlineContent = { Text("Work out ${i.person.name}'s calories") },
                    supportingContent = {
                        Text(
                            (if (i.result?.runningOver == true) "${i.person.name} has been eating well over on most days for two weeks, so the usual target may be too low. " else "") +
                                "From height, weight, age and how active they are.",
                        )
                    },
                    modifier = Modifier.clickable { onWorkOut(i.person.id) },
                )
            }
        }
    }
}

@Composable
private fun SettingTitle(text: String) =
    Text(text, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium)

/** Today's target and what's coming, or what balancing would do while it's off. */
@Composable
private fun StatusText(i: BalanceInfo) {
    val today = Dates.today().toString()
    val text = if (i.person.balancing.enabled) {
        val d = i.result?.day(today)
        val ahead = i.result?.ahead
        if (d == null || ahead == null) "Nothing to even out right now."
        else "Today: ${kcalText(d.kcal)} instead of ${kcalText(d.baseKcal)}. ${ahead.text().replaceFirstChar { it.uppercase() }}."
    } else i.preview?.ahead?.let { "If it were on: ${it.text()}." }
    text ?: return
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
}

/**
 * The Day screen's chip for [personId] on [date] (today or later): what
 * balancing does ("Balancing: −150 kcal a day for 3 days"), or with it off,
 * an offer when there's something to even out. Nothing otherwise. Tapping it
 * explains, with the switch.
 */
@Composable
fun BalancingChip(personId: String, date: String, onSettings: (String) -> Unit, modifier: Modifier = Modifier) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val today = Dates.today().toString()
    if (date < today) return
    val info by rememberQuery(personId) { balanceInfo(personId, today) }
    val i = info ?: return
    var open by remember { mutableStateOf(false) }
    val on = i.person.balancing.enabled
    val day = i.result?.day(date)
    val change = day?.change?.takeIf { on && kotlin.math.abs(it) >= io.github.wellnoted.batchwise.core.planning.Balancing.SHOW_FROM_KCAL }
    val label = when {
        change != null && date == today -> "Balancing: " + (i.result?.ahead?.text() ?: "")
        change != null -> "Balancing: ${if (change < 0) "−" else "+"}${kotlin.math.abs(change).roundToInt()} kcal this day"
        on -> "Balancing on"
        date == today && i.preview?.ahead != null -> "Even it out? " + i.preview.ahead!!.text()
        else -> return
    }
    AssistChip(
        onClick = { open = true },
        label = { Text(label) },
        leadingIcon = { Icon(Icons.Outlined.Balance, null, Modifier.padding(0.dp), tint = MaterialTheme.colorScheme.primary) },
        colors = if (on) AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else AssistChipDefaults.assistChipColors(),
        modifier = modifier,
    )
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Calorie balancing") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Going over one day doesn't matter much if it evens out. With balancing on, ${i.person.name}'s next few days get slightly smaller portions after a big day, " +
                        "and slightly bigger ones after a light day. Recipes and cooking stay the same.",
                )
                StatusText(i)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Balance ${i.person.name}'s calories", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Switch(on, { v ->
                        scope.launch {
                            val id = withContext(Dispatchers.IO) { Balance.set(c.store, i.person.id, i.person.balancing.copy(enabled = v)) }
                            UndoBus.offer(if (v) "Balancing on for ${i.person.name}" else "Balancing off for ${i.person.name}", id)
                        }
                        open = false
                    })
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Done") } },
        dismissButton = { TextButton(onClick = { open = false; onSettings(i.person.id) }) { Text("More settings") } },
    )
}

private val ACTIVITY_WORDS = listOf(
    ActivityLevel.SEDENTARY to "Mostly sitting, little exercise",
    ActivityLevel.LIGHT to "Light exercise 1 to 3 days a week",
    ActivityLevel.MODERATE to "Exercise 3 to 5 days a week",
    ActivityLevel.ACTIVE to "Hard exercise 6 or 7 days a week",
    ActivityLevel.VERY_ACTIVE to "A physical job, or training twice a day",
)

private val GOALS = listOf(Goal.LOSE to "Lose weight", Goal.LOSE_SLOW to "Lose slowly", Goal.MAINTAIN to "Stay the same", Goal.GAIN to "Gain")

/**
 * "Work out my calories": daily calories from height, weight, age, sex and
 * activity (Mifflin–St Jeor), and a goal. [onUse] gets the details and the
 * number to put in; it can still be changed by hand.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkOutCaloriesDialog(person: Person?, imperial: Boolean, onUse: (Body, Goal, Int) -> Unit, onDismiss: () -> Unit) {
    val body = person?.body
    var sex by remember { mutableStateOf(body?.sex ?: Sex.UNSPECIFIED) }
    var age by remember { mutableStateOf(body?.ageYears?.toString() ?: "") }
    var cm by remember { mutableStateOf(body?.heightCm?.roundToInt()?.toString() ?: "") }
    var feet by remember { mutableStateOf(body?.heightCm?.let { (it / 2.54 / 12).toInt().toString() } ?: "") }
    var inches by remember { mutableStateOf(body?.heightCm?.let { ((it / 2.54) % 12).roundToInt().toString() } ?: "") }
    var weight by remember { mutableStateOf(body?.weightKg?.let { if (imperial) (it / 0.45359237).roundToInt() else it.roundToInt() }?.toString() ?: "") }
    var activity by remember { mutableStateOf(body?.activity ?: ActivityLevel.LIGHT) }
    var goal by remember { mutableStateOf(person?.goal?.let { g -> GOALS.firstOrNull { it.first.name == g.name }?.first } ?: Goal.MAINTAIN) }

    val heightCm = if (imperial) feet.toIntOrNull()?.let { Imperial.feetInchesToCm(it, inches.toDoubleOrNull() ?: 0.0) } else cm.toDoubleOrNull()
    val weightKg = weight.toDoubleOrNull()?.let { if (imperial) Imperial.lbToKg(it) else it }
    val years = age.toIntOrNull()
    val worked = if (heightCm != null && heightCm in 90.0..250.0 && weightKg != null && weightKg in 25.0..350.0 && years != null && years in 12..110) {
        val b = Body(sex, heightCm, weightKg, years, activity)
        b to (EnergyEstimator.tdee(b) * (1 + goal.adjustment)).roundToInt()
    } else null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Work out ${person?.name?.let { "$it's" } ?: "my"} calories") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    val sexes = listOf(Sex.FEMALE to "Female", Sex.MALE to "Male", Sex.UNSPECIFIED to "Not saying")
                    sexes.forEachIndexed { n, (s, label) ->
                        SegmentedButton(sex == s, { sex = s }, SegmentedButtonDefaults.itemShape(n, sexes.size)) { Text(label, maxLines = 1) }
                    }
                }
                val number = KeyboardOptions(keyboardType = KeyboardType.Number)
                OutlinedTextField(age, { age = it.filter(Char::isDigit) }, label = { Text("Age") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                if (imperial) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(feet, { feet = it.filter(Char::isDigit) }, label = { Text("Height, feet") }, singleLine = true, keyboardOptions = number, modifier = Modifier.weight(1f))
                    OutlinedTextField(inches, { inches = it.filter(Char::isDigit) }, label = { Text("inches") }, singleLine = true, keyboardOptions = number, modifier = Modifier.weight(1f))
                } else OutlinedTextField(cm, { cm = it.filter(Char::isDigit) }, label = { Text("Height in cm") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(weight, { weight = it.filter { ch -> ch.isDigit() || ch == '.' } }, label = { Text(if (imperial) "Weight in pounds" else "Weight in kg") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                Text("How active", style = MaterialTheme.typography.titleSmall)
                ACTIVITY_WORDS.forEach { (level, words) ->
                    Row(
                        Modifier.fillMaxWidth().selectable(activity == level, onClick = { activity = level }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(activity == level, onClick = null)
                        Text(words, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Text("Goal", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GOALS.forEach { (g, label) -> FilterChip(goal == g, { goal = g }, label = { Text(label) }) }
                }
                Text(
                    worked?.let { "About ${NumberFormat.getIntegerInstance().format(it.second)} kcal a day. You can still change the number by hand." }
                        ?: "Fill in age, height and weight to see the number.",
                    style = MaterialTheme.typography.bodyLarge, color = if (worked != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(enabled = worked != null, onClick = { worked?.let { (b, k) -> onUse(b, goal, k) } }) {
                Text(worked?.let { "Use ${NumberFormat.getIntegerInstance().format(it.second)}" } ?: "Use it")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
