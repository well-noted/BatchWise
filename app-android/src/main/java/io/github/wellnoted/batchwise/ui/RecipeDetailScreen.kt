package io.github.wellnoted.batchwise.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Scale
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.WineBar
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Delete
import io.github.wellnoted.batchwise.ui.theme.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import io.github.wellnoted.batchwise.data.ThisPhone
import io.github.wellnoted.batchwise.core.state.Change
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.wellnoted.batchwise.AppContainer
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.AttendeePortion
import io.github.wellnoted.batchwise.core.household.EntryPortions
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanProblem
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.ResolveIssue
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.scaling.BasisChoice
import io.github.wellnoted.batchwise.core.scaling.BatchPlan
import io.github.wellnoted.batchwise.core.scaling.NutritionBasis
import io.github.wellnoted.batchwise.core.scaling.PortionSolver
import io.github.wellnoted.batchwise.core.scaling.PersonPortions
import io.github.wellnoted.batchwise.core.scaling.ScalingMode
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.cooking.CookedSplit
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.data.Categories
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups
import io.github.wellnoted.batchwise.data.PlanView
import io.github.wellnoted.batchwise.data.PlannedDrinks
import io.github.wellnoted.batchwise.data.Planning
import io.github.wellnoted.batchwise.data.Cook
import io.github.wellnoted.batchwise.data.Store
import io.github.wellnoted.batchwise.core.cooking.FinishFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

/** How the detail screen was opened. */
data class DetailArgs(
    val recipeId: String,
    val date: String? = null,
    val occasionId: String? = null,
    /** Opened from a plan entry: portions match that entry's people and servings. */
    val entryId: String? = null,
    /** Opened to pick a recipe for a slot: shows the Add sheet straight away. */
    val pick: PickTarget? = null,
)

/** One person's share of this recipe across the week. */
private class PersonWeek(val personId: String, val days: List<String>, val containers: Int, val portion: AttendeePortion?, val parts: List<PersonPortions> = emptyList(), val shownDate: String? = null)

private fun recipeOnScreen(m: DetailModel, args: DetailArgs) = io.github.wellnoted.batchwise.agent.OnScreen.Recipe(
    m.recipe.id, m.recipe.title, m.versions[m.recipe.id], m.entry?.date ?: args.date, m.entry?.occasionId ?: args.occasionId, m.entry?.id,
)

private class DetailModel(
    val recipe: Recipe,
    val household: Household,
    val imagePath: String?,
    val favorite: Boolean,
    val avatars: Map<String, String>,
    val resolved: ResolvedRecipe,
    val entry: PlanEntry?,
    val portions: EntryPortions?,
    val problems: List<PlanProblem>,
    val allergens: Set<FoodTrait>,
    val allergensUnconfirmed: Boolean,
    val monday: LocalDate,
    /** Members who eat this recipe this week, or everyone with one portion each when it isn't planned. */
    val week: List<PersonWeek>,
    val planned: Boolean,
    val units: WeightUnits,
    /** "Ande (Milk allergy): Greek yogurt" for each person whose restrictions this recipe breaks. */
    val conflicts: List<String>,
    /** Each member's kcal target for this occasion, to split a cooked batch when the recipe has no nutrition. */
    val targets: Map<String, Double>,
    /** Every version of this dish (recipe id → label), when there's more than one. */
    val versions: Map<String, String>,
    val category: MealCategory,
    /** False when the category is only guessed from the title. */
    val categorySet: Boolean,
    /** The member this phone belongs to, whose portion leads. */
    val me: String?,
) {
    /** A drink goes on the plan as a drink card with a count, not as a meal sized to someone's calories. */
    val isDrink get() = category == MealCategory.DRINK

    /** What portions are sized from, or null when the recipe has no calories to go on. */
    val basis: BasisChoice? get() = PortionSolver.chooseBasis(resolved)
    val portionable get() = basis != null
    val unmatched get() = resolved.warnings.count { it.issue == ResolveIssue.UNMATCHED_FOOD }
    val unconvertible get() = resolved.warnings.count { it.issue == ResolveIssue.UNCONVERTIBLE_UNIT }
    fun avatar(id: String) = avatars[id] ?: PlanView.defaultAvatar(household, id)
}


private fun AppContainer.loadDetail(args: DetailArgs, date: String, occasionId: String): DetailModel? {
    val recipe = store.recipe(args.recipeId) ?: return null
    val household = store.household() ?: Household()
    val entry = args.entryId?.let { id -> store.planEntries(args.date ?: date, args.date ?: date).firstOrNull { it.id == id } }
    val me = ThisPhone.personId(store, household)
    // The people this phone's person plans for: their party on a trip, else the members at home.
    val party = household.party(me)
    val resolved = ResolvedRecipe.resolve(recipe, catalog)
    val monday = Dates.monday(Dates.parse(date))
    // The week around the meal, so a meal's share of its occasion is worked out here as it is elsewhere.
    val around = store.scopedPlanEntries(monday.toString(), monday.plusDays(6).toString())
    // Portions on the plate follow calorie balancing for those who have it on; a batch is sized at the normal targets.
    val calc = io.github.wellnoted.batchwise.data.Balance.calculator(store, catalog, household, plan = around)
    val batchCalc = io.github.wellnoted.batchwise.core.household.PlanCalculator(household, store::recipe, catalog, plan = around)
    val problems = mutableListOf<PlanProblem>()
    val group = store.recipeIndex().groupOf(recipe.id)
    val category = group?.category ?: MealCategory.of(recipe.tags, recipe.title)
    val drink = category == MealCategory.DRINK
    val portionable = PortionSolver.chooseBasis(resolved) != null && !drink
    val portions = if (portionable) {
        val attendees = entry?.attendees ?: party.map { Attendee(it.id) }
        runCatching { calc.portions(PlanEntry("preview", date, occasionId, MealSource.FromRecipe(recipe.id), attendees), problems) }.getOrNull()
    } else null

    val planned = around
        .filter { (it.source as? MealSource.FromRecipe)?.recipeId == recipe.id }
    val fresh = recipe.prep == io.github.wellnoted.batchwise.core.recipe.PrepStyle.FRESH
    val viewed = entry ?: planned.firstOrNull { it.date == date && it.occasionId == occasionId }
    val week = if (drink) emptyList() else if (planned.isNotEmpty()) {
        io.github.wellnoted.batchwise.core.household.RecipeWeek.of(
            planned, io.github.wellnoted.batchwise.core.household.RecipeWeek.eating(party.map { it.id }, planned), viewed, fresh, calc, batchCalc, portionable,
        ).map { w ->
            // A recipe made fresh is cooked each day, so its amounts are one day's; a bulk one cooks the week's at once.
            val servings = w.entries.sumOf { e -> e.attendees.first { it.personId == w.personId }.servings }
            PersonWeek(w.personId, w.days, servings.roundToInt().coerceAtLeast(1), w.shown, w.parts, if (fresh) w.entries.firstOrNull()?.date else null)
        }
    } else {
        io.github.wellnoted.batchwise.core.household.RecipeWeek.unplanned(portions?.portions.orEmpty()).map { PersonWeek(it.personId, it.days, 1, it.shown, it.parts) }
    }
    val foods = resolved.lines.mapNotNull { it.food }
    return DetailModel(
        recipe, household, store.imagePath(recipe.id), recipe.id in store.favorites(), store.avatars(), resolved, entry, portions, problems,
        foods.flatMap { it.traits }.toSet(), foods.any { !it.traitsVerified && it.traits.isNotEmpty() },
        monday, week, planned.isNotEmpty(),
        WeightUnits.of(store),
        party.flatMap { p ->
            p.restrictions.mapNotNull { r ->
                val hits = resolved.lines.filter { l -> l.food?.let { !r.rule.allows(it) } == true }.map { it.ingredient.name }.distinct()
                if (hits.isEmpty()) null
                else "${p.name} (${r.rule.name}${if (r.severity == io.github.wellnoted.batchwise.core.food.Severity.ALLERGY) " allergy" else ""}): ${hits.joinToString()}"
            }
        },
        party.associate { p -> p.id to (batchCalc.targetFor(p.id, date, occasionId)?.kcal ?: 1.0) },
        group?.takeIf { it.size > 1 }?.let { g -> RecipeGroups.labels(g, store::recipe) }.orEmpty(),
        category,
        (group?.categorySet ?: MealCategory.tagged(recipe.tags)) != null,
        me,
    )
}

/** This recipe's planned meals from today to the end of the shown week that aren't cooked yet. */
private fun openMeals(store: Store, d: DetailModel) =
    store.planEntries(Dates.today().toString(), d.monday.plusDays(6).toString())
        .filter { (it.source as? MealSource.FromRecipe)?.recipeId == d.recipe.id && it.cookedOn == null }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecipeDetailScreen(
    args: DetailArgs,
    onBack: () -> Unit,
    onReview: () -> Unit,
    onSwap: (PickTarget) -> Unit,
    onPlanned: () -> Unit,
    onVersion: (String) -> Unit = {},
    onAsk: (String) -> Unit = {},
    onBatch: (String) -> Unit = {},
    onCook: () -> Unit = {},
) {
    var startingBatch by rememberSaveable { mutableStateOf(false) }
    val c = appContainer()
    val scope = rememberCoroutineScope()
    var date by rememberSaveable { mutableStateOf(args.date ?: args.pick?.date ?: Dates.today().toString()) }
    var occasion by rememberSaveable { mutableStateOf(args.occasionId ?: args.pick?.occasionId ?: "dinner") }
    var precise by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(args.pick != null) }
    var weighing by rememberSaveable { mutableStateOf(false) }
    var speaking by rememberSaveable { mutableStateOf(false) }
    val ticked = remember(args.recipeId) { mutableStateListOf<Int>() }
    val struck = remember(args.recipeId) { mutableStateListOf<Int>() }

    var celebrating by rememberSaveable { mutableStateOf(false) }
    var eating by rememberSaveable { mutableStateOf(false) }

    val model by rememberQuery(args, date, occasion) { loadDetail(args, date, occasion) }
    val m = model

    // Back from Cooking Mode with the recipe finished: a batch gets a cheer and the weigh-the-batch dialog below; one portion asks to eat it now.
    val finished by CookingFinish.recipeId.collectAsState()
    LaunchedEffect(finished, m) {
        if (finished != args.recipeId || m == null) return@LaunchedEffect
        CookingFinish.recipeId.value = null
        val open = withContext(Dispatchers.IO) { openMeals(c.store, m) }
        if (Cook.finishFlow(m.recipe, open) == FinishFlow.EAT_OR_SAVE) eating = true else celebrating = true
    }
    fun finishSingle(d: DetailModel, eatNow: Boolean) {
        scope.launch {
            val (id, plan) = withContext(Dispatchers.IO) { Cook.cookSingle(c.store, c.catalog, d.recipe, openMeals(c.store, d), Dates.today().toString(), eatNow) }
            UndoBus.offer("${d.recipe.title}: ${if (eatNow) "eaten" else Cook.madeText(plan)}", id)
        }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val pickPhoto = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            val old = c.store.imagePath(args.recipeId)
            val file = io.github.wellnoted.batchwise.importing.PhotoCopier(context.contentResolver, c.imagesDir).replace(args.recipeId, uri)
            if (file != null) {
                c.store.setImagePath(args.recipeId, file.path)
                old?.let { java.io.File(it) }?.takeIf { it.parentFile == c.imagesDir && it.path != file.path }?.delete()
            }
        }
    }

    ScreenScaffold(
        m?.recipe?.title ?: "Recipe", onBack,
        actions = {
            m?.let { d ->
                // Only with drink pairings on (Profile). Opens the assistant with the question filled in, to send or change.
                val drinks by rememberQuery { io.github.wellnoted.batchwise.data.Drinks.on(store) to io.github.wellnoted.batchwise.data.Drinks.alcohol(store) }
                drinks?.takeIf { it.first }?.let { (_, alcohol) ->
                    IconButton(onClick = { onAsk(io.github.wellnoted.batchwise.data.Drinks.question(d.recipe, d.category, alcohol)) }) {
                        Icon(if (alcohol) Icons.Outlined.WineBar else Icons.Outlined.LocalCafe, "Suggest a drink")
                    }
                }
                // A recipe file another phone with BatchWise can open.
                IconButton(onClick = { scope.launch { shareRecipes(context, c, listOf(d.recipe.id), photos = true)?.let(context::toast) } }) {
                    Icon(Icons.Outlined.Share, "Share recipe")
                }
            }
        },
        floating = {
            if (m != null) SpeakButton(
                { recipeOnScreen(m, args) }, { speaking = true },
                savedAction = { id, title -> if (id == m.recipe.id) null else "Show $title" to { onVersion(id) } },
            )
        },
    ) { pad ->
        if (m == null) return@ScreenScaffold Loading(Modifier.padding(pad))
        val members = m.household.party(m.me)
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())) {
            m.imagePath?.let {
                AsyncImage(File(it), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(16f / 10f))
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(m.recipe.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())

                // Action row: favorite, calories, plan.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    ActionTile(if (m.favorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, "Favorite") {
                        scope.launch(Dispatchers.IO) { c.store.setFavorite(m.recipe.id, !m.favorite) }
                    }
                    // This phone's person's portion, or the first one's.
                    // A drink: one serving of the recipe.
                    val kcal = if (m.isDrink) m.resolved.perServing.kcal.takeIf { it > 0 }?.roundToInt()
                    // The same portion the days line and the ingredient list below use, when the recipe is planned this week.
                    else ThisPhone.first(m.week.mapNotNull { it.portion }.ifEmpty { m.portions?.portions.orEmpty() }, m.me) { it.attendee.personId }.firstOrNull()
                        ?.let { it.rounded().nutrients.kcal.roundToInt() }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(kcal?.toString() ?: "—", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        Text("Calories", style = MaterialTheme.typography.labelMedium)
                    }
                    ActionTile(Icons.Outlined.CalendarMonth, if (m.entry != null) "Edit plan" else "Add to plan") { adding = true }
                    ActionTile(Icons.Outlined.PhotoCamera, if (m.imagePath == null) "Add photo" else "Photo") {
                        pickPhoto.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                    if (m.entry != null) {
                        ActionTile(Icons.Outlined.SwapHoriz, "Swap") { onSwap(PickTarget(m.entry.date, m.entry.occasionId, m.entry.id)) }
                        ActionTile(Icons.Outlined.Delete, "Remove") {
                            scope.launch {
                                val id = withContext(Dispatchers.IO) { Planning.remove(c.store, m.entry, m.recipe.title) }
                                UndoBus.offer("Removed from ${Dates.day(Dates.parse(m.entry.date))}", id)
                                onBack()
                            }
                        }
                    }
                }
                // The plan-quality notes (scaled by servings, nutrition in doubt) live here rather than on the shopping list.
                val notLinked = if (m.unmatched > 0) " · ${m.unmatched} ingredient${if (m.unmatched == 1) "" else "s"} not linked" else ""
                val b = m.basis
                when {
                    m.isDrink -> "A drink: calories are for one. Add it to a day, then count how many you had on the Day screen."
                    b == null -> "No nutrition to portion by, so it's made and bought as written for the servings planned$notLinked."
                    b.inDoubt -> "Check this recipe's ingredient links: ${b.reason}."
                    b.basis == NutritionBasis.DECLARED -> "Sized from the recipe's stated nutrition$notLinked"
                    m.unmatched > 0 -> "Sized from its linked ingredients · ${b.reason}"
                    else -> null
                }?.let { line ->
                    Text(
                        line, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall,
                        color = if (!m.isDrink && (b == null || b.inDoubt)) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    m.recipe.prepMinutes?.let { Chip("$it min") }
                    if (m.recipe.storage.freezable) Chip("freezable")
                    m.recipe.tags.filterNot { it.startsWith("meal:") || it.startsWith(RecipeGroups.VARIANT_TAG) }.forEach { Chip(it) }
                    m.allergens.sortedBy { it.ordinal }.forEach {
                        Chip(
                            it.name.lowercase().replace('_', ' ') + if (m.allergensUnconfirmed) " (unconfirmed)" else "",
                            MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
                if (m.versions.isNotEmpty()) {
                    Text("Versions", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        m.versions.forEach { (id, label) ->
                            FilterChip(id == m.recipe.id, { if (id != m.recipe.id) onVersion(id) }, label = { Text(label) })
                        }
                    }
                }
                FlowRow(verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("For", Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.titleSmall)
                    MealCategory.entries.forEach { k ->
                        FilterChip(m.category == k, {
                            scope.launch {
                                val ids = withContext(Dispatchers.IO) { Categories.set(c.store, listOf(m.recipe.id), k) }
                                UndoBus.offer("Filed under ${k.label}", ids.lastOrNull())
                            }
                        }, label = { Text(k.label, maxLines = 1, softWrap = false) })
                    }
                }
                Text(
                    (if (m.categorySet) "" else "Guessed from the title. ") + "Only where it shows when browsing: plan it for any meal and it's portioned for that meal.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Prepped in bulk (cooked once, eaten over days), made fresh (cooked each time) or ready to eat (nothing to make).
                val styles = listOf(
                    io.github.wellnoted.batchwise.core.recipe.PrepStyle.BULK to "In bulk",
                    io.github.wellnoted.batchwise.core.recipe.PrepStyle.FRESH to "Made fresh",
                    io.github.wellnoted.batchwise.core.recipe.PrepStyle.READY_TO_EAT to "Ready to eat",
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    styles.forEachIndexed { i, (style, label) ->
                        SegmentedButton(m.recipe.prep == style, {
                            if (m.recipe.prep != style) scope.launch {
                                val id = withContext(Dispatchers.IO) { c.store.commit("${style.label}: ${m.recipe.title}", listOf(Change.SetRecipePrep(m.recipe.id, style))) }
                                UndoBus.offer("${m.recipe.title}: ${style.label.lowercase()}", id)
                            }
                        }, SegmentedButtonDefaults.itemShape(i, styles.size)) { Text(label, maxLines = 1, softWrap = false) }
                    }
                }
                Text(
                    when (m.recipe.prep) {
                        io.github.wellnoted.batchwise.core.recipe.PrepStyle.FRESH -> "Cooked each day it's eaten: never boxed up ahead or added to a prep session."
                        io.github.wellnoted.batchwise.core.recipe.PrepStyle.READY_TO_EAT -> "Nothing to cook or prepare, like something eaten straight from the pack: never in a prep session or boxed up. It comes out of the Kitchen when it's eaten."
                        io.github.wellnoted.batchwise.core.recipe.PrepStyle.BULK -> "Cooked once and eaten over the days it's planned, from containers."
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (m.conflicts.isNotEmpty()) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Check before serving", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                            m.conflicts.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer) }
                            if (m.allergensUnconfirmed) Text("Based on inferred USDA traits; ingredient labels win.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
                if (m.allergens.isNotEmpty() && m.allergensUnconfirmed) {
                    Text("Allergen flags are inferred from USDA food names and haven't been checked by a person.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                m.recipe.intro?.let {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                        Text(it, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                }

                if (!m.portionable && !m.isDrink) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Match ingredients to portion this recipe", style = MaterialTheme.typography.titleSmall)
                            Text("Its ingredients aren't linked to foods and it states no nutrition, so there's nothing to size portions from. It's bought as written.", style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = onReview) { Text("Open the review queue") }
                        }
                    }
                }

                // Days in week. Not for a drink: those go on a day as drink cards, from Add to plan.
                if (!m.isDrink) Text("Days in week", style = MaterialTheme.typography.titleLarge)
                (if (m.isDrink) emptyList() else members).forEach { p ->
                    val w = m.week.firstOrNull { it.personId == p.id }
                    DaysRow(m.avatar(p.id), m.monday, w?.days.orEmpty()) { day ->
                        scope.launch {
                            val d = day.toString()
                            val on = d in w?.days.orEmpty()
                            val slots = m.household.occasionsOn(d).map { it.first }
                            val id = withContext(Dispatchers.IO) {
                                Planning.toggleDay(
                                    c.store, m.recipe.id, m.recipe.title, p.id, d, m.monday.toString(), m.monday.plusDays(6).toString(),
                                    occasion.takeIf { it in slots } ?: slots.firstOrNull() ?: occasion,
                                )
                            }
                            UndoBus.offer("${if (on) "Removed ${p.name} from" else "Planned ${p.name} for"} ${Dates.day(day)}", id)
                        }
                    }
                    val kcal = w?.portion?.let { it.rounded().nutrients.kcal.roundToInt() }
                    Text(
                        when {
                            !m.planned -> "Not planned this week. Tap a day to add it."
                            w == null -> "${p.name} isn't eating this one"
                            else -> "${p.name} eats ${kcal?.let { "$it cal" + (w.shownDate?.let { d -> " on ${Dates.day(Dates.parse(d))}" } ?: " a portion") } ?: "one portion a day"}, over ${w.days.size} day${if (w.days.size == 1) "" else "s"}"
                        },
                        Modifier.fillMaxWidth(), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Guests on this week's meals eat it too, so they're listed like everyone. Who they are is set on the Day screen: read-only here.
                if (!m.isDrink) m.week.filter { w -> members.none { it.id == w.personId } }.forEach { w ->
                    DaysRow(m.avatar(w.personId), m.monday, w.days, null)
                    val kcal = w.portion?.let { it.rounded().nutrients.kcal.roundToInt() }
                    Text(
                        "${m.household.person(w.personId)?.name ?: "A guest"} (guest) eats ${kcal?.let { "$it cal" + (w.shownDate?.let { d -> " on ${Dates.day(Dates.parse(d))}" } ?: " a portion") } ?: "one portion a day"}, over ${w.days.size} day${if (w.days.size == 1) "" else "s"}",
                        Modifier.fillMaxWidth(), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                OutlinedButton(onClick = { weighing = true }, Modifier.align(Alignment.CenterHorizontally)) {
                    Icon(Icons.Outlined.Scale, null); Box(Modifier.size(8.dp)); Text("Portion a cooked batch")
                }
                // Ferments, cures and starters take days: they're tracked as a batch in progress.
                if (m.recipe.process != null) androidx.compose.material3.Button(onClick = { startingBatch = true }, Modifier.align(Alignment.CenterHorizontally)) {
                    Icon(Icons.Outlined.Science, null); Box(Modifier.size(8.dp)); Text("Start batch")
                }

                // Ingredients for everyone's portions.
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ingredients", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    SingleChoiceSegmentedButtonRow {
                        WeightUnits.entries.forEachIndexed { i, u ->
                            SegmentedButton(m.units == u, { scope.launch(Dispatchers.IO) { WeightUnits.set(c.store, u) } }, SegmentedButtonDefaults.itemShape(i, 2)) {
                                Text(u.label)
                            }
                        }
                    }
                }
                val withPortions = m.week.filter { it.portion != null && it.parts.isNotEmpty() }
                if (withPortions.isNotEmpty()) {
                    val plan = BatchPlan.of(withPortions.flatMap { it.parts }, precise)
                    val fresh = m.recipe.prep == io.github.wellnoted.batchwise.core.recipe.PrepStyle.FRESH
                    val days = if (fresh) 1 else m.week.maxOfOrNull { it.days.size }?.coerceAtLeast(1) ?: 1
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Quantities are for:", style = MaterialTheme.typography.bodyMedium)
                        AvatarStack(withPortions.map { m.avatar(it.personId) }, 24)
                        Text("  ${io.github.wellnoted.batchwise.core.household.RecipeWeek.headcount(withPortions.size, withPortions.count { w -> members.none { it.id == w.personId } })} · $days day${if (days == 1) "" else "s"}" + (withPortions.firstNotNullOfOrNull { it.shownDate }?.takeIf { fresh }?.let { " (${Dates.day(Dates.parse(it))})" } ?: ""), style = MaterialTheme.typography.bodyMedium)
                    }
                    if (fresh && m.week.any { it.days.size > 1 }) Text(
                        "Made fresh, so these are one day's amounts. Make it again each day it's planned.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    plan.lines.forEachIndexed { i, l ->
                        val food = m.resolved.lines[i].food
                        TickRow(i in ticked, { if (i in ticked) ticked.remove(i) else ticked.add(i) }) {
                            Column {
                                Text((l.total?.let { Measures.format(it, food, m.units) + " " } ?: "") + l.name, style = MaterialTheme.typography.bodyLarge,
                                    textDecoration = if (i in ticked) TextDecoration.LineThrough else null)
                                l.prep?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    }
                    Text(
                        plan.portions.groupBy { it.personId }.entries.joinToString("  ·  ") { (id, pps) ->
                            val g = pps.first().solution.rounded(precise).lines.sumOf { it.grams ?: 0.0 }
                            "${m.household.person(id)?.name ?: id}: ${pps.sumOf { it.containers }} × ${Measures.weight(g, m.units)}"
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text("As written (${AmountFormat.decimal(m.recipe.servings)} servings${if (m.recipe.servingsInferred) ", estimated" else ""})",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    m.recipe.ingredients.forEachIndexed { i, ing ->
                        val q = if (ing.quantity != null && ing.unit != null) Measures.format(Quantity(ing.quantity!!, ing.unit!!), m.resolved.lines[i].food, m.units) + " " else ""
                        TickRow(i in ticked, { if (i in ticked) ticked.remove(i) else ticked.add(i) }) {
                            Text("$q${ing.name}${ing.prep?.let { ", $it" } ?: ""}" + if (ing.foodId == null) "  (unmatched)" else "",
                                style = MaterialTheme.typography.bodyLarge, textDecoration = if (i in ticked) TextDecoration.LineThrough else null)
                        }
                    }
                }
                if (m.portionable && (m.unmatched > 0 || m.unconvertible > 0)) {
                    Text(
                        listOfNotNull(
                            if (m.unmatched > 0) "${m.unmatched} unmatched" else null,
                            if (m.unconvertible > 0) "${m.unconvertible} with a unit the food can't convert" else null,
                        ).joinToString(" and ") + " ingredient line(s) don't count toward nutrition or scale.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                    )
                    TextButton(onClick = onReview) { Text("Review matches") }
                }

                if (m.recipe.steps.isNotEmpty()) {
                    @Composable
                    fun StepRow(i: Int) {
                        val done = i in struck
                        Row(
                            Modifier.fillMaxWidth().clickable { if (done) struck.remove(i) else struck.add(i) }.padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(Modifier.size(26.dp).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape), contentAlignment = Alignment.Center) {
                                Text("${i + 1}", style = MaterialTheme.typography.labelMedium)
                            }
                            StepText(m.recipe.steps[i].text, m.recipe.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                                decoration = if (done) TextDecoration.LineThrough else null,
                                color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                        }
                        HorizontalDivider()
                    }
                    HorizontalDivider()
                    Text("Steps", style = MaterialTheme.typography.titleLarge)
                    androidx.compose.material3.Button(onClick = onCook, Modifier.fillMaxWidth()) { Text("Start cooking") }
                    Text("Tap a step to cross it off.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    m.recipe.steps.indices.forEach { StepRow(it) }
                }

                // Nutrients for each person's portion, this phone's person first. How to portion it folds out under each.
                if (m.portionable) {
                    HorizontalDivider()
                    Text("Nutrients", style = MaterialTheme.typography.titleLarge)
                    if (m.entry == null) {
                        Text("Portioned for", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            m.household.occasionsOn(date).forEach { (id, label) -> FilterChip(occasion == id, { occasion = id }, label = { Text(label) }) }
                        }
                    }
                    ThisPhone.first(m.portions?.portions.orEmpty(), m.me) { it.attendee.personId }.forEach { p ->
                        PersonNutrients(p, m, precise, onPrecise = { precise = it })
                    }
                    m.problems.forEach { Text(describe(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
                // Room to scroll the last lines out from under the mic.
                androidx.compose.foundation.layout.Spacer(Modifier.size(96.dp))
            }
        }
        if (speaking) VoiceSheet(
            recipeOnScreen(m, args),
            onDismiss = { speaking = false },
            onOpenChat = { speaking = false; onAsk("") },
            // A new version, or another recipe it saved: switch to it. An edit to this one shows here already.
            savedAction = { id, title -> if (id == m.recipe.id) null else "Show $title" to { speaking = false; onVersion(id) } },
        )
        if (startingBatch) StartBatchSheet(m.recipe.process, m.recipe.title, m.recipe.id, onDismiss = { startingBatch = false }) { id -> startingBatch = false; onBatch(id) }
        if (celebrating) Celebration { celebrating = false; weighing = true }
        if (eating) EatNowDialog(
            m.recipe.title, onDismiss = { eating = false },
            onEat = { eating = false; finishSingle(m, true) }, onSave = { eating = false; finishSingle(m, false) },
        )
        if (weighing) {
            val byPortion = m.week.isNotEmpty() && m.week.all { it.portion != null }
            val shares = m.week.ifEmpty { members.map { PersonWeek(it.id, emptyList(), 1, null) } }.map { w ->
                val kcal = if (byPortion) w.portion!!.solution.rounded().nutrients.kcal else m.targets[w.personId] ?: 1.0
                CookedSplit.Share(w.personId, w.containers.coerceAtLeast(1), kcal)
            }
            PortionCalculatorDialog(
                shares, { id -> m.household.person(id)?.name ?: id }, m::avatar,
                if (byPortion) "Split by each person's portion calories." else "Split by each person's calorie target for this meal" +
                    if (!m.portionable) ", since this recipe has no nutrition yet." else ".",
                m.units, onDismiss = { weighing = false },
                // Cooked outside a prep session: the week's planned meals from today, or the whole recipe as shared containers.
                save = PortionSave("Add to the kitchen") { grams, eatingNow, whole ->
                    weighing = false
                    scope.launch {
                        val today = Dates.today().toString()
                        val (id, made) = withContext(Dispatchers.IO) {
                            val entries = c.store.planEntries(today, m.monday.plusDays(6).toString())
                                .filter { (it.source as? MealSource.FromRecipe)?.recipeId == m.recipe.id && it.cookedOn == null }
                            val plan = if (entries.isNotEmpty()) {
                                Cook.withEatingNow(Cook.plan(c.store, c.catalog, entries.map { it.id }, today, grams?.let { mapOf(m.recipe.id to it) }.orEmpty(), if (whole) setOf(m.recipe.id) else emptySet()), eatingNow, entries, today)
                            } else Cook.planUnplanned(c.store, c.catalog, m.recipe, today, eatingNow.size, whole = whole, cookedGrams = grams)
                            Cook.commit(c.store, plan, "Cooked ${m.recipe.title}") to Cook.madeText(plan)
                        }
                        UndoBus.offer("${m.recipe.title}: $made", id)
                    }
                },
            )
        }
        if (adding) {
            AddToWeekDialog(
                recipe = m.recipe,
                drink = m.isDrink,
                household = m.household,
                initialDate = m.entry?.date ?: args.pick?.date ?: date,
                initialOccasion = m.entry?.occasionId ?: args.pick?.occasionId ?: occasion,
                // A drink is one person's: whose day it was picked from, else this phone's.
                initialAttendees = if (m.isDrink) listOfNotNull((args.pick?.personId ?: m.me ?: members.firstOrNull()?.id)?.let(::Attendee))
                else m.entry?.attendees ?: members.map { Attendee(it.id) },
                imagePath = m.imagePath,
                onDismiss = { adding = false },
            ) { entries ->
                adding = false
                scope.launch {
                    val replacing = m.entry?.id ?: args.pick?.replacing
                    // A recipe meal this one takes the place of moves to a later day; the message says where.
                    val (id, moved) = withContext(Dispatchers.IO) {
                        if (!m.isDrink) Planning.saveAll(c.store, entries, m.recipe.title, replacing).let { it.id to Planning.movedText(c.store, it.moved) }
                        // A drink planned as a meal before (or the meal it's picked in place of) comes off.
                        else runCatching { PlannedDrinks.plan(c.store, c.catalog, m.recipe, entries, replacing) }
                            .getOrElse { err -> withContext(Dispatchers.Main) { context.toast(err.message ?: "Couldn't add that") }; null } to null
                    }
                    val entry = entries.first()
                    val label = m.household.occasionsOn(entry.date).firstOrNull { it.first == entry.occasionId }?.second ?: entry.occasionId
                    if (args.pick != null) onPlanned()
                    // The meal it was planned as is gone, so this screen's entry is too.
                    else if (m.isDrink && m.entry != null) onBack()
                    val what = if (m.isDrink) "${m.recipe.title} added" else "Planned"
                    UndoBus.offer(moved ?: if (entries.size == 1) "$what for ${Dates.day(Dates.parse(entry.date))} · $label" else "$what $label on ${entries.size} days", id)
                }
            }
        }
    }
}

@Composable
private fun ActionTile(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick).padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

/** An avatar and the week's seven days, filled where this person eats the recipe. Tapping a day toggles it. */
@Composable
private fun DaysRow(avatar: String, monday: LocalDate, days: List<String>, onToggle: ((LocalDate) -> Unit)?) {
    val primary = MaterialTheme.colorScheme.primary
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Avatar(avatar, 40)
        Box(Modifier.size(4.dp))
        (0L..6L).forEach { d ->
            val day = monday.plusDays(d)
            val on = day.toString() in days
            Box(
                Modifier.size(34.dp).clip(CircleShape).then(if (onToggle != null) Modifier.clickable { onToggle(day) } else Modifier).then(if (on) Modifier.background(primary, CircleShape) else Modifier.border(1.dp, primary.copy(alpha = 0.5f), CircleShape)),
                contentAlignment = Alignment.Center,
            ) {
                Text("${day.dayOfMonth}", style = MaterialTheme.typography.labelLarge, color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun TickRow(ticked: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(
            if (ticked) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked, if (ticked) "Got it" else "Not yet",
            tint = if (ticked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        )
        Box(Modifier.weight(1f)) { content() }
    }
}

private fun describe(p: PlanProblem) = io.github.wellnoted.batchwise.data.RangeList.describe(p)

@Composable
private fun PortionView(p: AttendeePortion, precise: Boolean, m: DetailModel) {
    val r = p.solution.rounded(precise = precise, servings = p.attendee.servings, amounts = p.attendee.amounts)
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
        r.lines.forEachIndexed { i, l ->
            Row(Modifier.fillMaxWidth()) {
                Text(l.quantity?.let { lineAmount(it, l.grams, precise, m.resolved.lines[i].food, m.units) } ?: "—", Modifier.weight(0.42f), style = MaterialTheme.typography.bodyMedium)
                Text(l.name + (l.prep?.let { ", $it" } ?: ""), Modifier.weight(0.58f), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

private fun lineAmount(q: Quantity, grams: Double?, precise: Boolean, food: io.github.wellnoted.batchwise.core.food.Food?, units: WeightUnits): String {
    if (!precise) return Measures.format(q, food, units)
    if (q.unit == MeasureUnit.G) return "${"%.1f".format(q.amount)} g"
    return "${"%.2f".format(q.amount)} ${q.unit.symbol}" + (grams?.let { " (${"%.1f".format(it)} g)" } ?: "")
}

/**
 * One person's portion: calories against their target, a pie of where the
 * calories come from, the nutrient grid, and how to portion it (collapsed).
 * This phone's person is outlined.
 */
@Composable
private fun PersonNutrients(p: AttendeePortion, m: DetailModel, precise: Boolean, onPrecise: (Boolean) -> Unit) {
    val id = p.attendee.personId
    val mine = id == m.me
    var open by rememberSaveable(id) { mutableStateOf(false) }
    val n = p.solution.rounded(precise, p.attendee.servings, p.attendee.amounts).nutrients
    val target = p.target * p.attendee.servings
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        border = if (mine) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Avatar(m.avatar(id), if (mine) 40 else 32)
                Column(Modifier.weight(1f)) {
                    Text((m.household.person(id)?.name ?: id) + if (mine) " · this phone" else "",
                        style = if (mine) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall)
                    Text("${n.kcal.roundToInt()} of ${target.kcal.roundToInt()} kcal" + if (p.attendee.servings != 1.0) " · ${AmountFormat.decimal(p.attendee.servings)} servings" else "",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                MacroPie(n, Modifier.size(if (mine) 104.dp else 88.dp))
                MacroLegend(n, Modifier.weight(1f))
            }
            NutrientGrid(p, precise)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { open = !open }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("How to portion", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) "Hide" else "Show", tint = MaterialTheme.colorScheme.primary)
            }
            if (open) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Precise (raw amounts, no rounding)", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(precise, onPrecise)
                }
                PortionView(p, precise, m)
            }
        }
    }
}

private val KCAL_PER_G = Triple(4.0, 4.0, 9.0)

/** Share of a portion's calories from protein, carbs and fat. */
private fun macroShares(n: io.github.wellnoted.batchwise.core.nutrition.Nutrients): Triple<Double, Double, Double> {
    val p = n.proteinG * KCAL_PER_G.first
    val c = n.carbsTotalG * KCAL_PER_G.second
    val f = n.fatG * KCAL_PER_G.third
    val total = p + c + f
    return if (total <= 0) Triple(0.0, 0.0, 0.0) else Triple(p / total, c / total, f / total)
}

/** A pie of the calories by macro, in the colors the macro bars use. */
@Composable
private fun MacroPie(n: io.github.wellnoted.batchwise.core.nutrition.Nutrients, modifier: Modifier) {
    val (p, c, f) = macroShares(n)
    val colors = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.tertiary)
    val track = MaterialTheme.colorScheme.surfaceVariant
    val gap = MaterialTheme.colorScheme.surfaceContainerHigh
    Box(modifier, contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            if (p + c + f <= 0) { drawCircle(track); return@Canvas }
            var start = -90f
            listOf(p, c, f).zip(colors).forEach { (share, color) ->
                val sweep = (share * 360).toFloat()
                if (sweep > 0) drawArc(color, start, sweep, useCenter = true)
                start += sweep
            }
            // A ring reads more clearly than a solid pie, and leaves room for the calories.
            drawCircle(gap, radius = size.minDimension * 0.30f)
        }
        Text("${n.kcal.roundToInt()}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun MacroLegend(n: io.github.wellnoted.batchwise.core.nutrition.Nutrients, modifier: Modifier) {
    val (p, c, f) = macroShares(n)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            Triple("Protein", n.proteinG to p, MaterialTheme.colorScheme.primary),
            Triple("Carbs", n.carbsTotalG to c, MaterialTheme.colorScheme.secondary),
            Triple("Fat", n.fatG to f, MaterialTheme.colorScheme.tertiary),
        ).forEach { (label, v, color) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(10.dp).background(color, CircleShape))
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text("${v.first.roundToInt()} g · ${(v.second * 100).roundToInt()}%", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun NutrientGrid(p: AttendeePortion, precise: Boolean) {
    val n = p.solution.rounded(precise, p.attendee.servings, p.attendee.amounts).nutrients
    fun g(x: Double) = "${x.roundToInt()}g"
    val cells = listOf(
        "Calories" to "${n.kcal.roundToInt()}", "Fiber" to g(n.fiberG), "Protein" to g(n.proteinG),
        "Sugar" to g(n.sugarG), "Fat" to g(n.fatG), "Carbs" to g(n.carbsTotalG),
        "Sodium" to "${n.sodiumMg.roundToInt()}mg", "Sat. fat" to g(n.satFatG), "Net carbs" to g(n.netCarbsG),
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        cells.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { (label, value) ->
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                        Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (n.missing.isNotEmpty()) {
            Text("Some foods don't report " + n.missing.joinToString { it.name.lowercase().replace('_', ' ') } + ", so those are at least the values shown.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}


