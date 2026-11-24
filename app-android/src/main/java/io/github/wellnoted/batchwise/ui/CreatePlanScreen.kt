package io.github.wellnoted.batchwise.ui

import io.github.wellnoted.batchwise.data.ThisPhone
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import io.github.wellnoted.batchwise.ui.theme.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.planning.GeneratedPlan
import io.github.wellnoted.batchwise.data.PlanGenerator
import io.github.wellnoted.batchwise.core.planning.PlanRequest
import io.github.wellnoted.batchwise.data.PlanView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.math.roundToInt

private enum class PlanStep(val title: String) {
    DAYS("What days are you planning meals for?"),
    MEALS("What meals do you want to include?"),
    PEOPLE("Who's eating?"),
    BATCH("Save time with meal prep?"),
    TOUCHES("Final touches"),
    PREVIEW("Your plan"),
}

/**
 * Create a plan, step by step: days, meals, people, how many portions to cook
 * at once, then diets, calories, allergies and dislikes. Recipes are picked by
 * [PlanGenerator]; the preview lets you swap or drop any before saving it as
 * one undoable change.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreatePlanScreen(onClose: () -> Unit, onDone: () -> Unit, onEditPerson: (String) -> Unit) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    val setup by rememberQuery {
        val h = store.household() ?: Household()
        Triple(h, PlanGenerator.lastRequest(store), Triple(PlanGenerator.dislikes(store), store.avatars(), store.summaries().associate { it.id to it.imagePath }))
    }
    var step by rememberSaveable { mutableStateOf(PlanStep.DAYS) }
    val today = Dates.today()
    val thisMonday = Dates.monday(today)
    val days = remember { mutableStateListOf<String>() }
    val occasions = remember { mutableStateListOf<String>() }
    val people = remember { mutableStateMapOf<String, Set<String>>() }
    var weeks by rememberSaveable { mutableStateOf(5) }
    var portions by rememberSaveable { mutableStateOf(3f) }
    var keepExisting by rememberSaveable { mutableStateOf(true) }
    var favoritesFirst by rememberSaveable { mutableStateOf(true) }
    var quickOnly by rememberSaveable { mutableStateOf(false) }
    var useInventory by rememberSaveable { mutableStateOf(true) }
    var useLeftovers by rememberSaveable { mutableStateOf(false) }
    val dislikes = remember { mutableStateListOf<String>() }
    var seed by rememberSaveable { mutableStateOf(System.currentTimeMillis()) }
    var plan by remember { mutableStateOf<GeneratedPlan?>(null) }
    var initialized by remember { mutableStateOf(false) }

    val s = setup
    if (s == null) return Loading()
    val (household, last, extra) = s
    val (savedDislikes, avatars, images) = extra
    val members = household.party(ThisPhone.personId(appContainer().store, household))
    val dayOccasions = household.occasionsOn(thisMonday.plusWeeks(1).toString())
    if (!initialized) {
        initialized = true
        // Start where the last plan left off: same meals, people and batch size; next week's days.
        occasions.addAll(last?.occasions?.filter { o -> dayOccasions.any { it.first == o } } ?: dayOccasions.map { it.first }.filter { it in setOf("lunch", "dinner") })
        members.forEach { p -> people[p.id] = (last?.people?.get(p.id)?.toSet() ?: occasions.toSet()) }
        (0L..6L).map { thisMonday.plusWeeks(1).plusDays(it).toString() }.forEach(days::add)
        last?.let {
            portions = it.portionsPerCook.toFloat(); keepExisting = it.keepExisting; favoritesFirst = it.favoritesFirst; quickOnly = it.maxPrepMinutes != null
            useInventory = it.useInventory; useLeftovers = it.useLeftovers
        }
        dislikes.addAll(savedDislikes)
    }

    fun request() = PlanRequest(
        days.sorted(), dayOccasions.map { it.first }.filter { it in occasions },
        people.filterValues { it.isNotEmpty() }.mapValues { (_, os) -> os.filter { it in occasions } }.filterValues { it.isNotEmpty() },
        portions.roundToInt(), keepExisting, favoritesFirst, if (quickOnly) 30 else null, seed,
        useInventory = useInventory, useLeftovers = useLeftovers,
    )
    fun generate() = scope.launch {
        plan = null
        val req = request()
        plan = withContext(Dispatchers.IO) { PlanGenerator.setDislikes(c.store, dislikes.toList()); PlanGenerator.generate(c.store, c.catalog, req) }
    }
    fun next() {
        val i = step.ordinal + 1
        if (i < PlanStep.entries.size) step = PlanStep.entries[i]
        if (step == PlanStep.PREVIEW) generate()
    }
    fun back() { if (step.ordinal == 0) onClose() else step = PlanStep.entries[step.ordinal - 1] }
    val eaters = people.filterValues { os -> os.any { it in occasions } }.size

    Scaffold(
        topBar = {
            Row(Modifier.fillMaxWidth().padding(top = 32.dp, start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
                LinearProgressIndicator(progress = { (step.ordinal + 1f) / PlanStep.entries.size }, Modifier.weight(1f).padding(horizontal = 24.dp))
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close") }
            }
        },
        bottomBar = {
            val (label, enabled) = when (step) {
                PlanStep.DAYS -> "${days.size} day${if (days.size == 1) "" else "s"} selected" to days.isNotEmpty()
                PlanStep.MEALS -> "${occasions.size} meal${if (occasions.size == 1) "" else "s"} selected" to occasions.isNotEmpty()
                PlanStep.PEOPLE -> "$eaters ${if (eaters == 1) "person" else "people"}" to (eaters > 0)
                PlanStep.BATCH -> portionsLabel(portions.roundToInt()) to true
                PlanStep.TOUCHES -> "Work that magic" to true
                PlanStep.PREVIEW -> "Add to my plan" to (plan?.entries()?.isNotEmpty() == true)
            }
            Button(
                enabled = enabled,
                onClick = {
                    if (step != PlanStep.PREVIEW) next()
                    else plan?.let { p ->
                        scope.launch {
                            val undo = withContext(Dispatchers.IO) { PlanGenerator.save(c.store, p) }
                            UndoBus.offer(p.summary().removePrefix("Create plan: ").replaceFirstChar { it.uppercase() }, undo)
                            onDone()
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            ) { Text("$label  →") }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(step.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            when (step) {
                PlanStep.DAYS -> {
                    Row {
                        listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN").forEach { Text(it, Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium) }
                    }
                    (0 until weeks).forEach { w ->
                        val monday = thisMonday.plusWeeks(w.toLong())
                        val weekDays = (0L..6L).map { monday.plusDays(it) }
                        val open = weekDays.filter { !it.isBefore(today) }.map { it.toString() }
                        val all = open.isNotEmpty() && open.all { it in days }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                when (w) { 0 -> "This week"; 1 -> "Next week"; else -> "${Dates.short(monday)} – ${Dates.short(monday.plusDays(6))}" },
                                Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            )
                            if (open.isNotEmpty()) TextButton(onClick = { if (all) days.removeAll(open) else open.filter { it !in days }.forEach(days::add) }) {
                                Text(if (all) "Remove week" else "Add week")
                            }
                        }
                        Row {
                            weekDays.forEach { d ->
                                val iso = d.toString()
                                val past = d.isBefore(today)
                                val on = iso in days
                                Box(Modifier.weight(1f).aspectRatio(1f).padding(3.dp), contentAlignment = Alignment.Center) {
                                    Box(
                                        Modifier.fillMaxSize()
                                            .then(if (on) Modifier.background(MaterialTheme.colorScheme.primary, CircleShape) else if (!past) Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier)
                                            .then(if (past) Modifier else Modifier.clickable { if (on) days.remove(iso) else days.add(iso) }),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("${d.dayOfMonth}", color = when { on -> MaterialTheme.colorScheme.onPrimary; past -> MaterialTheme.colorScheme.outline; else -> MaterialTheme.colorScheme.onSurface })
                                    }
                                }
                            }
                        }
                    }
                    TextButton(onClick = { weeks += 4 }) { Text("Show more weeks") }
                }

                PlanStep.MEALS -> Card {
                    dayOccasions.forEachIndexed { i, (id, label) ->
                        if (i > 0) HorizontalDivider()
                        ToggleRow(label, id in occasions) { on -> if (on) occasions.add(id) else occasions.remove(id) }
                    }
                }

                PlanStep.PEOPLE -> members.forEach { p ->
                    val mine = people[p.id].orEmpty()
                    Card {
                        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Avatar(avatars[p.id] ?: PlanView.defaultAvatar(household, p.id), 40)
                            Text(p.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Switch(mine.any { it in occasions }, { on -> people[p.id] = if (on) occasions.toSet() else emptySet() })
                        }
                        if (mine.any { it in occasions }) dayOccasions.filter { it.first in occasions }.forEach { (id, label) ->
                            HorizontalDivider()
                            val on = id in mine
                            Row(
                                Modifier.fillMaxWidth().pickable(on, androidx.compose.ui.graphics.RectangleShape) { people[p.id] = if (on) mine - id else mine + id }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(label, Modifier.weight(1f))
                                PickedTick(on)
                            }
                        }
                    }
                }

                PlanStep.BATCH -> Card {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row { Text("Cook less", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall); Text("Cook more", style = MaterialTheme.typography.bodySmall) }
                        // Reversed so "cook less" (bigger batches) is on the left, like the original.
                        Slider(8f - portions, { portions = 8f - it }, valueRange = 1f..7f, steps = 5)
                        Text(portionsLabel(portions.roundToInt()), Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
                        val n = portions.roundToInt()
                        val cooks = if (days.isEmpty()) 0 else (days.size + n - 1) / n * occasions.size
                        Text(
                            if (n == 1) "A different recipe every meal: no leftovers, more cooking."
                            else "Each recipe is cooked once and eaten $n days running. About $cooks cooking sessions for ${days.size} days.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                PlanStep.TOUCHES -> {
                    val calc = remember(household) { PlanCalculator(household, { null }, c.catalog) }
                    val first = days.minOrNull() ?: today.toString()
                    Text("Diet", style = MaterialTheme.typography.titleMedium)
                    members.filter { p -> people[p.id].orEmpty().any { it in occasions } }.forEach { p ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Avatar(avatars[p.id] ?: PlanView.defaultAvatar(household, p.id), 36)
                                Column(Modifier.weight(1f)) {
                                    Text(p.name, style = MaterialTheme.typography.titleSmall)
                                    val diets = p.restrictions.filter { it.severity == io.github.wellnoted.batchwise.core.food.Severity.PREFERENCE }.joinToString { it.rule.name }
                                    val allergies = p.restrictions.filter { it.severity == io.github.wellnoted.batchwise.core.food.Severity.ALLERGY }.joinToString { it.rule.name }
                                    Text("${p.macroProfile.name.lowercase().replaceFirstChar { it.uppercase() }} · " + (diets.ifEmpty { "Flexible" }), style = MaterialTheme.typography.bodySmall)
                                    Text("Allergies: " + allergies.ifEmpty { "none" }, style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        dayOccasions.filter { it.first in people[p.id].orEmpty() && it.first in occasions }
                                            .joinToString { (id, label) -> "$label ${calc.targetFor(p.id, first, id)?.kcal?.roundToInt() ?: "?"}" } + " kcal",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(onClick = { onEditPerson(p.id) }) { Text("Edit") }
                            }
                        }
                    }
                    Text("Dislikes", style = MaterialTheme.typography.titleMedium)
                    Text("Recipes with these in the title or ingredients are left out.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    var word by remember { mutableStateOf("") }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        dislikes.forEach { d -> InputChip(true, { dislikes.remove(d) }, label = { Text(d) }, trailingIcon = { Icon(Icons.Outlined.Close, "Remove", Modifier.size(16.dp)) }) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(word, { word = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("e.g. mushroom") })
                        TextButton(enabled = word.isNotBlank(), onClick = { word.trim().lowercase().takeIf { it !in dislikes }?.let(dislikes::add); word = "" }) { Text("Add") }
                    }
                    Text("Options", style = MaterialTheme.typography.titleMedium)
                    Card {
                        ToggleRow("Keep meals already planned", keepExisting) { keepExisting = it }
                        HorizontalDivider()
                        ToggleRow("Favourites first", favoritesFirst) { favoritesFirst = it }
                        HorizontalDivider()
                        ToggleRow("Quick recipes only (30 min or less)", quickOnly) { quickOnly = it }
                        HorizontalDivider()
                        ToggleRow("Use up what's in the kitchen", useInventory) { useInventory = it }
                        HorizontalDivider()
                        ToggleRow("Eat up leftovers first", useLeftovers) { useLeftovers = it }
                    }
                }

                PlanStep.PREVIEW -> {
                    val p = plan
                    if (p == null) Loading() else {
                        Text("Portions are sized to each person's calories. Swap anything you don't fancy, or remove it to fill yourself.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        p.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
                        p.chunks.forEachIndexed { i, ch ->
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    RecipeThumb(images[ch.recipeId], 56)
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            (dayOccasions.firstOrNull { it.first == ch.occasionId }?.second ?: ch.occasionId) + " · " +
                                                ch.days.joinToString { Dates.day(Dates.parse(it)) } + if (ch.fresh) " · made fresh" else "",
                                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                                        )
                                        Text(ch.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        AvatarStack(ch.people.map { avatars[it] ?: PlanView.defaultAvatar(household, it) }, 20)
                                        if (ch.usesUp.isNotEmpty()) Text("Uses up " + ch.usesUp.joinToString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                Row(Modifier.padding(start = 8.dp, bottom = 4.dp)) {
                                    TextButton(enabled = ch.alternatives.isNotEmpty(), onClick = {
                                        // Next alternative not already in the plan.
                                        val taken = p.chunks.map { it.recipeId }.toSet()
                                        val sameDays = p.chunks.filter { o -> o !== ch && o.days.any { it in ch.days } }.map { it.recipeId }.toSet()
                                        val nextId = ch.alternatives.firstOrNull { it !in taken }
                                            ?: ch.alternatives.firstOrNull { it !in sameDays } ?: ch.alternatives.first()
                                        scope.launch {
                                            val title = withContext(Dispatchers.IO) { c.store.recipe(nextId)?.title ?: nextId }
                                            plan = p.copy(chunks = p.chunks.mapIndexed { j, o ->
                                                if (j == i) ch.copy(recipeId = nextId, title = title, alternatives = ch.alternatives.filter { it != nextId } + ch.recipeId) else o
                                            })
                                        }
                                    }) { Text("Swap") }
                                    TextButton(onClick = { plan = p.copy(chunks = p.chunks.filterIndexed { j, _ -> j != i }) }) { Text("Remove") }
                                }
                            }
                        }
                        if (p.leftovers.isNotEmpty()) {
                            Text("From leftovers", style = MaterialTheme.typography.titleMedium)
                            p.leftovers.forEachIndexed { i, lo ->
                                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        RecipeThumb(lo.recipeId?.let { images[it] }, 40)
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                (dayOccasions.firstOrNull { it.first == lo.occasionId }?.second ?: lo.occasionId) + " · " + Dates.day(Dates.parse(lo.date)),
                                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Text(lo.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            AvatarStack(lo.people.map { avatars[it] ?: PlanView.defaultAvatar(household, it) }, 20)
                                        }
                                        TextButton(onClick = { plan = p.copy(leftovers = p.leftovers.filterIndexed { j, _ -> j != i }) }) { Text("Remove") }
                                    }
                                }
                            }
                        }
                        AssistChip({ seed += 1; generate() }, label = { Text("Shuffle all") })
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(on, onChange)
    }
}

private fun portionsLabel(n: Int) = when (n) {
    1 -> "1 portion (no leftovers)"
    3 -> "3 portions (popular)"
    else -> "$n portions"
}
