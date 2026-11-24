package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.github.wellnoted.batchwise.core.cooking.CookPage
import io.github.wellnoted.batchwise.core.cooking.CookingAudience
import io.github.wellnoted.batchwise.core.cooking.CookingPlan
import io.github.wellnoted.batchwise.core.cooking.PrepSession
import io.github.wellnoted.batchwise.core.cooking.SegmentState
import io.github.wellnoted.batchwise.core.cooking.StepScene
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.data.ThisPhone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Tells the screen we came from that cooking finished, so it can lead into
 * the record-cooking flow it already has: the recipe screen's weigh-the-batch
 * dialog, or a prep session's Portion dialog. The value is a recipe id; the
 * screen that shows that recipe takes it and clears it.
 */
object CookingFinish {
    val recipeId = MutableStateFlow<String?>(null)
}

private class CookData(
    val plan: CookingPlan,
    val units: WeightUnits,
    /** Recipe photo by recipe id. */
    val photos: Map<String, String>,
    /** The cook's usual: what the recipe's portion is for (this phone's person), or the batch. */
    val forWhom: String,
)

/** Where the page position is remembered, so leaving mid-cook and coming back resumes. */
private fun positionKey(ids: List<String>, from: String?) = "cook_pos/" + ids.sorted().joinToString(",") + (from?.let { "/$it" } ?: "")

/**
 * Cooking Mode: one step per page, big and readable, over the recipe's photo,
 * with a timeline bar along the top, a preview of the next step, and the
 * ingredients that step uses at this person's amounts (or the batch's, in a
 * prep session). Pass one recipe id with no dates for a single recipe, or the
 * session's ids and dates for a prep session.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CookingModeScreen(recipeIds: List<String>, from: String?, to: String?, onExit: () -> Unit) {
    val session = from != null && to != null
    val data by rememberQuery(recipeIds, from, to) {
        val household = store.household() ?: Household()
        val units = WeightUnits.of(store)
        val photos = recipeIds.mapNotNull { id -> store.imagePath(id)?.let { id to it } }.toMap()
        if (session) {
            val s = PrepSession.build(recipeIds, from!!, to!!, store.scopedPlanEntries(from, to), store::recipe, household, catalog, io.github.wellnoted.batchwise.data.PrepOrder.load(store, recipeIds, from))
            val lines = s.recipes.associate { r -> r.recipe.id to r.lines.associateBy { ShoppingListBuilder.normalizeName(it.name) } }
            val plan = CookingPlan.forSession(s, amount = { rid, ing -> lines[rid]?.get(ShoppingListBuilder.normalizeName(ing.name))?.quantity })
            CookData(plan, units, photos, "the whole batch")
        } else {
            val recipe = store.recipe(recipeIds.first()) ?: return@rememberQuery null
            val calculator = PlanCalculator(household, store::recipe, catalog)
            val today = Dates.today()
            // The plan decides who it is for: today's meal of this recipe, else the next one planned.
            val audience = CookingAudience.choose(recipeIds.first(), store.scopedPlanEntries(today.toString(), today.plusDays(60).toString()), today.toString(), household)
            val planned = audience?.let { a -> a.entries.mapNotNull { runCatching { calculator.portions(it) }.getOrNull() } }.orEmpty()
            // Everyone's amounts added up, line by line: the whole meal for the attendees.
            val together = HashMap<RecipeIngredient, Quantity?>()
            fun add(ing: RecipeIngredient, q: Quantity?) {
                val have = together[ing]
                together[ing] = if (q == null) have else if (have == null) q else if (have.unit == q.unit) Quantity(have.amount + q.amount, q.unit) else have
            }
            planned.forEach { ep ->
                ep.portions.forEach { p -> p.solution.resolved.lines.map { it.ingredient }.zip(p.quantities()).forEach { (ing, q) -> add(ing, q) } }
                ep.byServings.forEach { a -> ep.recipe.ingredients.zip(ep.asWritten(a)).forEach { (ing, q) -> add(ing, q) } }
            }
            val usePlan = audience != null && together.isNotEmpty()
            val me = ThisPhone.personId(store, household)
            val person = me?.let { household.person(it) } ?: household.members().firstOrNull()
            // Not planned (or can't be portioned): this person's portion when the recipe can be portioned, otherwise one serving as written.
            val portion = if (usePlan) null else person?.let {
                runCatching {
                    calculator.portions(PlanEntry("cooking", today.toString(), "dinner", MealSource.FromRecipe(recipeIds.first()), listOf(Attendee(it.id))))
                        ?.portions?.firstOrNull()
                }.getOrNull()
            }
            val solved: Map<RecipeIngredient, Quantity?> = when {
                usePlan -> together
                portion != null -> portion.solution.resolved.lines.map { it.ingredient }.zip(portion.quantities()).toMap()
                else -> emptyMap()
            }
            val plan = CookingPlan.forRecipe(recipe, amount = { ing ->
                if (usePlan || portion != null) solved[ing]
                else ing.quantity?.let { q -> ing.unit?.let { u -> Quantity(q / recipe.servings, u) } }
            })
            CookData(plan, units, photos, if (usePlan) audience!!.label else if (portion != null) "${person?.name ?: "you"}'s portion" else "one serving")
        }
    }
    val d = data ?: return Loading()
    if (d.plan.size == 0) {
        Box(Modifier.fillMaxSize(), Alignment.Center) { Column(horizontalAlignment = Alignment.CenterHorizontally) { Text("This recipe has no steps."); TextButton(onExit) { Text("Back") } } }
        return
    }
    CookingPages(d, recipeIds, from, to, onExit)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CookingPages(d: CookData, recipeIds: List<String>, from: String?, to: String?, onExit: () -> Unit) {
    val c = appContainer()
    val plan = d.plan
    val key = positionKey(recipeIds, from)
    val saved = remember(key) { c.store.meta(key)?.toIntOrNull() ?: 0 }
    val pager = rememberPagerState(initialPage = plan.clamp(saved)) { plan.size }
    val scope = rememberCoroutineScope()
    val colors = plan.recipes.mapIndexed { i, (id, _) -> id to RECIPE_COLORS[i % RECIPE_COLORS.size] }.toMap()

    // Keep the screen on while cooking.
    val view = LocalView.current
    DisposableEffect(view) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    // Remember where we were.
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { c.store.setMeta(key, it.toString()) } }

    val page = pager.currentPage
    CookingSessionEffect(recipeIds, from, to, plan.recipes.map { it.second }, page, plan.size)
    fun go(to: Int) { scope.launch { pager.animateScrollToPage(plan.clamp(to)) } }
    fun finish() {
        c.store.setMeta(key, "0")
        CookingFinish.recipeId.value = plan.recipes.first().first
        onExit()
    }
    val current = plan.pages[page]

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxSize()) {
            // Backdrop: this step's own picture if it has one, else the recipe's photo, dimmed so the text stays readable.
            (current.imageRef ?: d.photos[current.recipeId])?.let {
                AsyncImage(File(it), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().alpha(0.22f))
            }
            // Built-in illustration for the step, big and faint in the corner.
            Text(emoji(current.scene), Modifier.align(Alignment.TopEnd).padding(top = 96.dp, end = 12.dp).alpha(0.25f), fontSize = 120.sp)

            BoxWithConstraints(Modifier.fillMaxSize()) {
                val wide = maxWidth >= 700.dp
                Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ onExit() }, Modifier.size(56.dp)) { Icon(Icons.Outlined.Close, "Leave cooking mode") }
                        Timeline(plan, page, colors, onJump = ::go, Modifier.weight(1f))
                    }
                    Text(
                        "${minutesText(plan.elapsedMinutes(page))} in · ${minutesText(plan.remainingMinutes(page))} left · for ${d.forWhom}",
                        Modifier.padding(start = 8.dp, top = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (wide) Row(Modifier.weight(1f).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Pager(plan, pager, d, colors, Modifier.weight(3f), withIngredients = false)
                        Column(Modifier.weight(2f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            IngredientsFor(current, d.units)
                            NextPreview(plan.next(page), colors) { go(page + 1) }
                            Controls(page, plan.size, { go(page - 1) }, { go(page + 1) }, ::finish)
                        }
                    } else {
                        Pager(plan, pager, d, colors, Modifier.weight(1f), withIngredients = true)
                        NextPreview(plan.next(page), colors) { go(page + 1) }
                        Controls(page, plan.size, { go(page - 1) }, { go(page + 1) }, ::finish, Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Pager(plan: CookingPlan, state: androidx.compose.foundation.pager.PagerState, d: CookData, colors: Map<String, Color>, modifier: Modifier, withIngredients: Boolean) {
    HorizontalPager(state, modifier.fillMaxWidth(), key = { plan.pages[it].id }) { i ->
        val p = plan.pages[i]
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(12.dp).background(colors.getValue(p.recipeId), CircleShape))
                Text(
                    listOfNotNull(p.lead, p.recipeTitle, "step ${p.stepIndex + 1} of ${p.stepCount}").joinToString(" · "),
                    style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            StepText(p.text, p.recipeTitle, style = MaterialTheme.typography.headlineMedium.copy(fontSize = 28.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium))
            val how = listOfNotNull(
                if (p.minutes > 0) minutesText(p.minutes) else null,
                if (p.handsFree) "hands-free: you can start the next step while this goes" else null,
                p.annotation.tempF?.let { "$it°F" },
            )
            if (how.isNotEmpty()) Text(how.joinToString(" · "), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            p.note?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.tertiary) }
            if (withIngredients) IngredientsFor(p, d.units)
        }
    }
}

/** Only the ingredients this step mentions, at this person's (or the batch's) amounts in their units. */
@Composable
private fun IngredientsFor(p: CookPage, units: WeightUnits) {
    if (p.ingredients.isEmpty()) return
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("For this step", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            p.ingredients.forEach { si ->
                Text(
                    listOfNotNull(si.quantity?.let { Measures.amount(it, units) }, si.ingredient.name, si.ingredient.prep?.let { "($it)" }).joinToString(" "),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}

/** A quieter look at the following step. Tapping it moves on. */
@Composable
private fun NextPreview(next: CookPage?, colors: Map<String, Color>, onClick: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().clickable(enabled = next != null, onClick = onClick), shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (next != null) Box(Modifier.size(8.dp).background(colors.getValue(next.recipeId), CircleShape))
            Text(
                if (next == null) "Last step" else "Next: ${next.text}",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Big buttons for wet hands. */
@Composable
private fun Controls(page: Int, size: Int, back: () -> Unit, next: () -> Unit, finish: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(back, Modifier.height(64.dp).weight(1f), enabled = page > 0) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, null); Text("Back", fontSize = 18.sp)
        }
        if (page < size - 1) Button(next, Modifier.height(64.dp).weight(2f)) { Text("Next", fontSize = 20.sp) }
        else Button(finish, Modifier.height(64.dp).weight(2f)) { Text("Finish", fontSize = 20.sp) }
    }
}

/**
 * One segment per page, as wide as the step is long, tinted by recipe: filled
 * when done, outlined-bright for the current step, and striped (lighter, with
 * a dot) for hands-free or timed steps. Tap one to jump to it.
 */
@Composable
private fun Timeline(plan: CookingPlan, current: Int, colors: Map<String, Color>, onJump: (Int) -> Unit, modifier: Modifier) {
    Row(modifier.height(40.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        plan.segments(current).forEach { s ->
            val tint = colors.getValue(s.recipeId)
            // The whole 40dp height is the tap target; the visible bar is slim, and thicker for the current step.
            Box(Modifier.weight(s.weight).height(40.dp).clickable(onClickLabel = "Go to step ${s.pageIndex + 1}") { onJump(s.pageIndex) }, contentAlignment = Alignment.Center) {
                Box(
                    Modifier.fillMaxWidth().height(if (s.state == SegmentState.CURRENT) 14.dp else 8.dp).clip(RoundedCornerShape(4.dp))
                        .background(
                            when (s.state) {
                                SegmentState.DONE -> tint
                                SegmentState.CURRENT -> tint
                                SegmentState.TODO -> tint.copy(alpha = if (s.handsFree) 0.18f else 0.38f)
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (s.handsFree && s.state != SegmentState.DONE) Box(Modifier.size(4.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), CircleShape))
                }
            }
        }
    }
}

/** Built-in illustration for a step: an emoji glyph, so it works with no network and no image files. */
private fun emoji(s: StepScene) = when (s) {
    StepScene.OVEN -> "🔥"; StepScene.PAN -> "🍳"; StepScene.SIMMER -> "🍲"; StepScene.MICROWAVE -> "♨️"; StepScene.BLENDER -> "🥤"
    StepScene.AIR_FRYER -> "🍟"; StepScene.SLOW_COOKER -> "🥘"; StepScene.GRILL -> "🥩"; StepScene.TOASTER -> "🍞"; StepScene.FRIDGE -> "🧊"
    StepScene.FREEZER -> "❄️"; StepScene.CHOP -> "🔪"; StepScene.MIX -> "🥣"; StepScene.REST -> "⏳"; StepScene.PACK -> "🥡"
    StepScene.SERVE -> "🍽️"; StepScene.GENERIC -> "👩‍🍳"
}

private fun minutesText(m: Int) = if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
