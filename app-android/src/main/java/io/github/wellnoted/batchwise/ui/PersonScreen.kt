package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.Schedule
import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.planning.DayTemplate
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.data.PlanView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private val ALLERGENS = DietRule.PRESETS.filter { it.id.startsWith("allergen_") }
private val DIETS = DietRule.PRESETS.filterNot { it.id.startsWith("allergen_") }

/**
 * One person's settings: calorie goal, macro profile, plan type (day
 * template), allergies and diets, and avatar. Saving is one undoable change.
 * [personId] null adds a new household member. [extras] go under Save:
 * settings that apply straight away, like "Your preferences" has.
 */
@Composable
fun PersonScreen(personId: String?, onBack: () -> Unit, title: String? = null, extras: @Composable () -> Unit = {}) {
    val name by rememberQuery(personId) { personId?.let { store.household()?.person(it)?.name } }
    ScreenScaffold(title ?: name ?: "Add a person", onBack) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())) {
            PersonEditor(personId, onSaved = { onBack() })
            if (personId != null) TravelSection(personId)
            extras()
        }
    }
}

/** The parts of a person's settings, so the setup wizard can show them a few at a time. */
enum class PersonSection { WHO, CALORIES, DAY, FOOD }

/**
 * The person's settings form without a screen around it: [sections] picks which parts show,
 * and one save writes them all. Settings shows every part; the setup wizard a few per step.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersonEditor(
    personId: String?, sections: Set<PersonSection> = PersonSection.entries.toSet(), saveLabel: String = "Save",
    /** What a new person is: a household member, or a friend added to a trip ([tripId]). */
    kind: PersonKind = PersonKind.MEMBER, tripId: String? = null,
    onSaved: (personId: String) -> Unit,
) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val loaded by rememberQuery(personId) { (store.household() ?: Household()) to store.avatars() }
    val (h, avatars) = loaded ?: return Loading(Modifier.fillMaxWidth().padding(32.dp))
    val existing = personId?.let(h::person)

    var name by remember(existing) { mutableStateOf(existing?.name ?: "") }
    var kcal by remember(existing) { mutableStateOf((existing?.let { it.kcalOverride ?: it.dailyKcal() } ?: 2000.0).roundToInt().toString()) }
    var profile by remember(existing) { mutableStateOf(existing?.macroProfile ?: MacroProfile.BALANCED) }
    var body by remember(existing) { mutableStateOf(existing?.body) }
    var goal by remember(existing) { mutableStateOf(existing?.goal ?: io.github.wellnoted.batchwise.core.people.Goal.MAINTAIN) }
    // Opened from the "calories may be set too low" notice or the balancing page.
    var workingOut by remember { mutableStateOf(FocusBus.take { (it as? io.github.wellnoted.batchwise.data.Inbox.Target.Calories)?.takeIf { t -> t.personId == personId } } != null) }
    val imperial by rememberQuery { WeightUnits.of(store) == WeightUnits.OUNCES }
    var template by remember(existing) { mutableStateOf(existing?.let { (h.schedules[it.id] ?: Schedule()).defaultTemplateId } ?: DayTemplate.STANDARD.id) }
    val restrictions = remember(existing) { mutableStateListOf<Restriction>().apply { addAll(existing?.restrictions.orEmpty()) } }
    val shownAvatar = remember(existing) {
        existing?.let { avatars[it.id] ?: PlanView.defaultAvatar(h, it.id) }
            ?: PlanView.AVATAR_CHOICES.first { e -> h.people.none { (avatars[it.id] ?: PlanView.defaultAvatar(h, it.id)) == e } }
    }
    var avatar by remember(existing) { mutableStateOf(shownAvatar) }

    run {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
          if (PersonSection.WHO in sections) {
            Avatar(avatar, 72)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PlanView.AVATAR_CHOICES.forEach { e -> Avatar(e, if (e == avatar) 44 else 36, Modifier.clickable { avatar = e }) }
            }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
          }
          if (PersonSection.CALORIES in sections) {
            OutlinedTextField(kcal, { kcal = it.filter { ch -> ch.isDigit() } }, label = { Text("Daily calorie goal") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            val suggested = body?.let { b -> (io.github.wellnoted.batchwise.core.people.EnergyEstimator.tdee(b) * (1 + goal.adjustment)).roundToInt() }
            if (suggested != null && suggested.toString() != kcal) Text(
                "Worked out from ${if (existing == null) "the" else "${name.ifBlank { "their" }}'s"} details: $suggested kcal. The number above is what portions use.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = { workingOut = true }) { Text(if (body == null) "Work out my calories" else "Work them out again") }
            if (workingOut) WorkOutCaloriesDialog(
                existing?.copy(name = name.ifBlank { existing.name }, body = body, goal = goal), imperial == true,
                onUse = { b, g, k -> body = b; goal = g; kcal = k.toString(); workingOut = false },
                onDismiss = { workingOut = false },
            )
            ProfilePicker(profile) { profile = it }
          }

          if (PersonSection.DAY in sections) {
            if (sections.size > 1) HorizontalDivider()
            Text("Plan type", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                h.dayTemplates.filter { it.occasions.isNotEmpty() && it.kcalMultiplier == 1.0 }.forEach { t ->
                    FilterChip(template == t.id, { template = t.id }, label = { Text(t.name) })
                }
            }
            h.dayTemplates.firstOrNull { it.id == template }?.let { t ->
                Text(t.occasions.joinToString(" · ") { "${it.label} ${(it.kcalShare / t.occasions.sumOf { o -> o.kcalShare } * 100).roundToInt()}%" },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

          }

          if (PersonSection.FOOD in sections) {
            if (sections.size > 1) HorizontalDivider()
            Text("Allergies", style = MaterialTheme.typography.titleMedium)
            RuleChips(ALLERGENS, Severity.ALLERGY, restrictions)
            Text("Diets and dislikes", style = MaterialTheme.typography.titleMedium)
            RuleChips(DIETS, Severity.PREFERENCE, restrictions)
            Text("Recipes flag ingredients that conflict. Allergen info from USDA foods is inferred, so treat flags as a prompt to check.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }

            Button(
                enabled = name.isNotBlank() && (kcal.toDoubleOrNull() ?: 0.0) > 0,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    scope.launch {
                        val id = existing?.id ?: newId(name.trim(), h)
                        withContext(Dispatchers.IO) {
                            val person = (existing ?: Person(id, name.trim(), kind, kcalOverride = kcal.toDouble(), tripId = tripId))
                                .copy(name = name.trim(), kcalOverride = kcal.toDouble(), macroProfile = profile, restrictions = restrictions.toList(), body = body, goal = goal,
                                    // Saved on the person so every device shows it. Left alone when it wasn't changed, so a default stays a default.
                                    avatar = if (existing != null && avatar == shownAvatar) existing.avatar else avatar)
                            val schedule = (h.schedules[id] ?: Schedule()).copy(defaultTemplateId = template)
                            val changes = listOfNotNull(
                                Change.UpsertPerson(person).takeIf { person != existing },
                                Change.SetSchedule(id, schedule).takeIf { schedule != (h.schedules[id] ?: Schedule()) },
                            )
                            c.store.commit(if (existing == null) (if (tripId != null) "Add ${person.name} to the trip" else "Add ${person.name}") else "Edit ${person.name}", changes)
                        }?.let { UndoBus.offer("Saved ${name.trim()}", it) }
                        onSaved(id)
                    }
                },
            ) { Text(saveLabel) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleChips(rules: List<DietRule>, severity: Severity, restrictions: MutableList<Restriction>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        rules.forEach { r ->
            val on = restrictions.any { it.rule.id == r.id }
            FilterChip(on, {
                if (on) restrictions.removeAll { it.rule.id == r.id } else restrictions += Restriction(r, severity)
            }, label = { Text(r.name) })
        }
    }
}

private fun newId(name: String, h: Household): String {
    val base = name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "person" }
    var id = base
    var n = 2
    while (h.person(id) != null) id = "$base-${n++}"
    return id
}
