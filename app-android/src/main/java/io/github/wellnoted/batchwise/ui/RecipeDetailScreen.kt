package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.wellnoted.batchwise.AppContainer
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.EntryPortions
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanProblem
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.ResolveIssue
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.scaling.BatchPlan
import io.github.wellnoted.batchwise.core.scaling.PersonPortions
import io.github.wellnoted.batchwise.core.scaling.ScalingMode
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.data.Planning
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** How the detail screen was opened. */
data class DetailArgs(
    val recipeId: String,
    val date: String? = null,
    val occasionId: String? = null,
    /** Opened from a plan entry: portions match that entry's people and servings. */
    val entryId: String? = null,
    /** Opened to pick a recipe for a slot: shows the Add dialog straight away. */
    val pick: PickTarget? = null,
)

private class DetailModel(
    val recipe: Recipe,
    val household: Household,
    val imagePath: String?,
    val resolved: ResolvedRecipe,
    val entry: PlanEntry?,
    val portions: EntryPortions?,
    val problems: List<PlanProblem>,
    val allergens: Set<FoodTrait>,
    val allergensUnconfirmed: Boolean,
) {
    val portionable get() = resolved.perServing.kcal > 0
    val unmatched get() = resolved.warnings.count { it.issue == ResolveIssue.UNMATCHED_FOOD }
    val unconvertible get() = resolved.warnings.count { it.issue == ResolveIssue.UNCONVERTIBLE_UNIT }
}

private fun AppContainer.loadDetail(args: DetailArgs, date: String, occasionId: String): DetailModel? {
    val recipe = store.recipe(args.recipeId) ?: return null
    val household = store.household() ?: Household()
    val entry = args.entryId?.let { id -> store.planEntries(args.date ?: date, args.date ?: date).firstOrNull { it.id == id } }
    val resolved = ResolvedRecipe.resolve(recipe, catalog)
    val problems = mutableListOf<PlanProblem>()
    val portions = if (resolved.perServing.kcal > 0) {
        val attendees = entry?.attendees ?: household.members().map { Attendee(it.id) }
        val preview = PlanEntry("preview", date, occasionId, MealSource.FromRecipe(recipe.id), attendees)
        // The solver refuses recipes with no energy; PlanCalculator turns that into a problem, but guard anyway.
        runCatching { PlanCalculator(household, store::recipe, catalog).portions(preview, problems) }.getOrNull()
    } else null
    val foods = resolved.lines.mapNotNull { it.food }
    return DetailModel(
        recipe, household, store.imagePath(recipe.id), resolved, entry, portions, problems,
        foods.flatMap { it.traits }.toSet(), foods.any { !it.traitsVerified && it.traits.isNotEmpty() },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecipeDetailScreen(
    args: DetailArgs,
    onBack: () -> Unit,
    onReview: () -> Unit,
    onSwap: (PickTarget) -> Unit,
    onPlanned: () -> Unit,
) {
    val c = appContainer()
    val scope = rememberCoroutineScope()
    var date by rememberSaveable { mutableStateOf(args.date ?: args.pick?.date ?: Dates.today().toString()) }
    var occasion by rememberSaveable { mutableStateOf(args.occasionId ?: args.pick?.occasionId ?: "dinner") }
    var precise by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(0) }
    var adding by rememberSaveable { mutableStateOf(args.pick != null) }
    val containers = remember { mutableStateMapOf<String, Int>() }

    val model by rememberQuery(args, date, occasion) { loadDetail(args, date, occasion) }
    val m = model

    fun undoable(message: String, id: Long?) = UndoBus.offer(message, id)

    ScreenScaffold(m?.recipe?.title ?: "Recipe", onBack) { pad ->
        if (m == null) return@ScreenScaffold Loading(Modifier.padding(pad))
        val members = m.household.members()
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())) {
            m.imagePath?.let {
                AsyncImage(File(it), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(16f / 10f))
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(m.recipe.title, style = MaterialTheme.typography.headlineSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    m.recipe.prepMinutes?.let { Chip("$it min") }
                    if (m.recipe.storage.freezable) Chip("freezable")
                    m.recipe.tags.forEach { Chip(it) }
                    m.allergens.sortedBy { it.ordinal }.forEach {
                        Chip(
                            it.name.lowercase().replace('_', ' ') + if (m.allergensUnconfirmed) " (unconfirmed)" else "",
                            MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
                if (m.allergens.isNotEmpty() && m.allergensUnconfirmed) {
                    Text(
                        "Allergen flags are inferred from USDA food names and haven't been checked by a person.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                m.recipe.intro?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

                // Plan actions.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { adding = true }) { Text(if (m.entry != null) "Edit entry" else "Add to week") }
                    if (m.entry != null) {
                        OutlinedButton(onClick = { onSwap(PickTarget(m.entry.date, m.entry.occasionId, m.entry.id)) }) { Text("Swap") }
                        OutlinedButton(onClick = {
                            scope.launch {
                                val id = withContext(Dispatchers.IO) { Planning.remove(c.store, m.entry, m.recipe.title) }
                                undoable("Removed from ${Dates.day(Dates.parse(m.entry.date))}", id)
                            }
                        }) { Text("Remove") }
                    }
                }

                HorizontalDivider()
                Text("Portions", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (m.entry != null) "As planned for ${Dates.day(Dates.parse(date))}." else "Preview for ${Dates.day(Dates.parse(date))}.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (m.entry == null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        m.household.occasionsOn(date).forEach { (id, label) ->
                            FilterChip(occasion == id, { occasion = id }, label = { Text(label) })
                        }
                    }
                }
                if (!m.portionable) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Match ingredients to portion this recipe", style = MaterialTheme.typography.titleSmall)
                            Text("None of its ingredients are matched to a food yet, so there's no nutrition to scale.", style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = onReview) { Text("Open the review queue") }
                        }
                    }
                } else {
                    if (m.unmatched > 0 || m.unconvertible > 0) {
                        Text(
                            listOfNotNull(
                                if (m.unmatched > 0) "${m.unmatched} unmatched" else null,
                                if (m.unconvertible > 0) "${m.unconvertible} with a unit the food can't convert" else null,
                            ).joinToString(" and ") + " ingredient line(s) don't count toward nutrition.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                        )
                        TextButton(onClick = onReview) { Text("Review matches") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Precise (raw grams, no rounding)", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(precise, { precise = it })
                    }
                    val portions = m.portions?.portions.orEmpty()
                    val names = portions.map { p -> m.household.person(p.attendee.personId)?.name ?: p.attendee.personId }
                    val tabs = names + "All servings"
                    val selected = tab.coerceIn(0, tabs.lastIndex)
                    PrimaryTabRow(selectedTabIndex = selected) {
                        tabs.forEachIndexed { i, t -> Tab(selected == i, { tab = i }, text = { Text(t) }) }
                    }
                    m.problems.forEach { Text(describe(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    if (selected < portions.size) {
                        PortionView(portions[selected], precise)
                    } else if (portions.isNotEmpty()) {
                        val plan = BatchPlan.of(portions.map { p -> PersonPortions(p.attendee.personId, p.solution, containers[p.attendee.personId] ?: defaultContainers(p.attendee.servings)) }, precise)
                        AllServings(plan, m.household, precise) { id, n -> containers[id] = n }
                    }
                }

                HorizontalDivider()
                Text("Ingredients as written (${AmountFormat.decimal(m.recipe.servings)} servings${if (m.recipe.servingsInferred) ", estimated" else ""})", style = MaterialTheme.typography.titleMedium)
                m.recipe.ingredients.forEach { ing ->
                    val q = if (ing.quantity != null && ing.unit != null) AmountFormat.format(io.github.wellnoted.batchwise.core.units.Quantity(ing.quantity!!, ing.unit!!)) + " " else ""
                    Text("• $q${ing.name}${ing.prep?.let { ", $it" } ?: ""}" + if (ing.foodId == null) "  (unmatched)" else "", style = MaterialTheme.typography.bodyMedium)
                }
                if (m.recipe.steps.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Steps", style = MaterialTheme.typography.titleMedium)
                    m.recipe.steps.forEachIndexed { i, s -> Text("${i + 1}. ${s.text}", style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        if (adding) {
            AddToWeekDialog(
                recipe = m.recipe,
                household = m.household,
                initialDate = m.entry?.date ?: args.pick?.date ?: date,
                initialOccasion = m.entry?.occasionId ?: args.pick?.occasionId ?: occasion,
                initialAttendees = m.entry?.attendees ?: members.map { Attendee(it.id) },
                imagePath = m.imagePath,
                onDismiss = { adding = false },
            ) { entries ->
                adding = false
                scope.launch {
                    val replacing = m.entry?.id ?: args.pick?.replacing
                    val id = withContext(Dispatchers.IO) { Planning.saveAll(c.store, entries, m.recipe.title, replacing) }
                    val entry = entries.first()
                    val label = m.household.occasionsOn(entry.date).firstOrNull { it.first == entry.occasionId }?.second ?: entry.occasionId
                    if (args.pick != null) onPlanned()
                    undoable(if (entries.size == 1) "Planned for ${Dates.day(Dates.parse(entry.date))} · $label" else "Planned $label on ${entries.size} days", id)
                }
            }
        }
    }
}

private fun defaultContainers(servings: Double) = servings.roundToInt().coerceAtLeast(1)

private fun describe(p: PlanProblem) = when (p) {
    is PlanProblem.MissingPerson -> "Unknown person ${p.personId}"
    is PlanProblem.MissingRecipe -> "Recipe ${p.recipeId} is missing"
    is PlanProblem.Unscalable -> "Can't portion: ${p.reason}"
}

@Composable
private fun PortionView(p: io.github.wellnoted.batchwise.core.household.AttendeePortion, precise: Boolean) {
    val r = p.solution.rounded(precise = precise, servings = p.attendee.servings)
    val target = p.target * p.attendee.servings
    val n = r.nutrients
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val kcalErr = if (target.kcal > 0) (n.kcal - target.kcal) / target.kcal * 100 else 0.0
        Text(
            "${n.kcal.roundToInt()} kcal of ${target.kcal.roundToInt()} target" +
                (if (p.attendee.servings != 1.0) " · ${AmountFormat.decimal(p.attendee.servings)} servings" else "") +
                " · ${if (abs(kcalErr) < 0.5) "on target" else "${if (kcalErr > 0) "+" else ""}${"%.1f".format(kcalErr)}%"}",
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            when (p.solution.mode) {
                ScalingMode.BALANCED -> "Balanced: protein, carbs and fat were scaled separately to get close to the macro target."
                ScalingMode.WHOLE -> "Scaled: the whole recipe was scaled to the calories. Its own macro split is kept."
            } + if (!precise) " Amounts are rounded to measurable steps." else "",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        MacroBar("Protein", n.proteinG, target.proteinG, "g", MaterialTheme.colorScheme.primary)
        MacroBar("Carbs", n.carbsTotalG, target.carbsG, "g", MaterialTheme.colorScheme.secondary)
        MacroBar("Fat", n.fatG, target.fatG, "g", MaterialTheme.colorScheme.tertiary)
        r.lines.forEach { l ->
            Row(Modifier.fillMaxWidth()) {
                Text(l.quantity?.let { lineAmount(it, l.grams, precise) } ?: "—", Modifier.weight(0.38f), style = MaterialTheme.typography.bodyMedium)
                Text(l.name + (l.prep?.let { ", $it" } ?: ""), Modifier.weight(0.62f), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

private fun lineAmount(q: io.github.wellnoted.batchwise.core.units.Quantity, grams: Double?, precise: Boolean): String {
    if (!precise) return AmountFormat.format(q)
    if (q.unit == MeasureUnit.G) return "${"%.1f".format(q.amount)} g"
    return "${"%.2f".format(q.amount)} ${q.unit.symbol}" + (grams?.let { " (${"%.1f".format(it)} g)" } ?: "")
}

@Composable
private fun AllServings(plan: BatchPlan, household: Household, precise: Boolean, setContainers: (String, Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Cook ${plan.containerCount} portion(s) in total:", style = MaterialTheme.typography.titleSmall)
        plan.portions.forEach { pp ->
            val name = household.person(pp.personId)?.name ?: pp.personId
            val grams = pp.solution.rounded(precise).lines.sumOf { it.grams ?: 0.0 }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$name: ${pp.containers} × ${grams.roundToInt()} g", Modifier.weight(1f))
                IconButton(onClick = { setContainers(pp.personId, (pp.containers - 1).coerceAtLeast(0)) }) { Icon(Icons.Outlined.Remove, "Fewer") }
                IconButton(onClick = { setContainers(pp.personId, pp.containers + 1) }) { Icon(Icons.Outlined.Add, "More") }
            }
        }
        plan.lines.forEach { l ->
            Row(Modifier.fillMaxWidth()) {
                Text(l.total?.let { lineAmount(it, l.totalGrams, precise) } ?: "to taste", Modifier.weight(0.38f), style = MaterialTheme.typography.bodyMedium)
                Text(l.name + (l.prep?.let { ", $it" } ?: ""), Modifier.weight(0.62f), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
