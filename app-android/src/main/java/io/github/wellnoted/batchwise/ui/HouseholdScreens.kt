package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.planning.DayTemplate
import io.github.wellnoted.batchwise.core.state.Change
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Editable fields for one person. */
private class PersonDraft(val id: String, name: String, kcal: String, profile: MacroProfile, val existing: Person?) {
    var name by mutableStateOf(name)
    var kcal by mutableStateOf(kcal)
    var profile by mutableStateOf(profile)

    fun valid() = name.isNotBlank() && (kcal.toDoubleOrNull() ?: 0.0) > 0

    fun toPerson(): Person = (existing ?: Person(id, name.trim(), kind = PersonKind.MEMBER, kcalOverride = kcal.toDouble()))
        .copy(name = name.trim(), kcalOverride = kcal.toDouble(), macroProfile = profile)
}

/** The first screen when there's no household yet. Comes before import, which sizes servings from it. */
@Composable
fun SetupScreen(onDone: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val drafts = remember {
        mutableStateListOf(
            PersonDraft("thomas", "Thomas", "2200", MacroProfile.BALANCED, null),
            PersonDraft("ande", "Ande", "1200", MacroProfile.BALANCED, null),
        )
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Welcome to BatchWise", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Who's eating? Each person gets portions sized to their own calories and macros. " +
                "Days follow the ${DayTemplate.STANDARD.name.lowercase()} template. You can change all of this later.",
            style = MaterialTheme.typography.bodyMedium,
        )
        drafts.forEach { PersonCard(it) }
        Button(
            enabled = drafts.all { it.valid() },
            onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) { c.store.commit("Set up household", drafts.map { Change.UpsertPerson(it.toPerson()) }) }
                    onDone()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Continue") }
    }
}

@Composable
private fun PersonCard(d: PersonDraft) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(d.name, { d.name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                d.kcal, { d.kcal = it.filter { ch -> ch.isDigit() || ch == '.' } },
                label = { Text("Calories per day") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
            )
            ProfilePicker(d.profile) { d.profile = it }
            d.kcal.toDoubleOrNull()?.let { kcal ->
                val t = d.profile.target(kcal)
                val dinner = DayTemplate.STANDARD.occasionTargets(t)["dinner"]!!
                Text(
                    "Per day: ${t.proteinG.roundToInt()} g protein, ${t.carbsG.roundToInt()} g carbs, ${t.fatG.roundToInt()} g fat. Dinner ≈ ${dinner.kcal.roundToInt()} kcal.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfilePicker(selected: MacroProfile, onPick: (MacroProfile) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(
            value = describe(selected), onValueChange = {}, readOnly = true, label = { Text("Macro profile") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            MacroProfile.PRESETS.forEach { p ->
                DropdownMenuItem(text = { Text(describe(p)) }, onClick = { onPick(p); open = false })
            }
        }
    }
}

private fun describe(p: MacroProfile): String {
    val s = p.split
    return if (s is io.github.wellnoted.batchwise.core.macros.MacroSplit.Percent)
        "${p.name} (P${s.protein.roundToInt()} / C${s.carbs.roundToInt()} / F${s.fat.roundToInt()})" else p.name
}

/** Edit the household's people later. Each save is one logged change. */
@Composable
fun HouseholdScreen(onBack: () -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val household by rememberQuery { store.household() }
    val h = household ?: return Loading()
    val drafts = remember(h) {
        h.members().map { PersonDraft(it.id, it.name, (it.kcalOverride ?: it.dailyKcal()).roundToInt().toString(), it.macroProfile, it) }
    }
    ScreenScaffold("Household", onBack) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            drafts.forEach { d ->
                PersonCard(d)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        enabled = d.valid() && d.toPerson() != d.existing,
                        onClick = { scope.launch(Dispatchers.IO) { c.store.commit("Edit ${d.name.trim()}", listOf(Change.UpsertPerson(d.toPerson()))) } },
                    ) { Text("Save ${d.name}") }
                }
            }
        }
    }
}
