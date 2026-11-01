package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Ol
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLInputElement

/** A recipe line as people read it: "2 tbsp Olive oil, divided". */
private fun lineText(i: RecipeIngredient): String {
    val amount = i.quantity?.let { q -> i.unit?.let { AmountFormat.format(Quantity(q, it)) } ?: AmountFormat.number(q, false) }
    return listOfNotNull(amount, i.name).joinToString(" ") + (i.prep?.let { ", $it" } ?: "")
}

private fun categoryOf(r: Recipe): Category? = Category.entries.firstOrNull { "meal:${it.key}" in r.tags }

/** Every occasion in the household's day templates, in order. */
private fun Household.allOccasions(): List<OccasionView> =
    dayTemplates.flatMap { it.occasions }.distinctBy { it.id }.map { OccasionView(it.id, it.label) }

/**
 * Recipes: the library on the left (search, categories, a page at a time) and the open
 * recipe on the right, or the ingredient names waiting for a decision.
 */
@Composable
fun RecipesScreen(api: BatchWiseApi, router: Router, household: Household, me: WebMe) {
    val scope = rememberCoroutineScope()
    val list = remember { RecipeListModel(api) }
    val review = remember { ReviewModel(api) }
    var reviewing by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }

    // Search as you type, after a short pause; a new category searches at once.
    LaunchedEffect(list.query, list.category) {
        delay(if (list.results.isEmpty()) 0 else 250)
        list.search()
    }
    LaunchedEffect(Unit) { review.load() }

    Div(attrs = { classes("page-head") }) {
        H1(attrs = { classes("grow") }) { Text("Recipes") }
        Button(attrs = { classes("btn", if (reviewing) "tonal" else "outlined"); onClick { reviewing = !reviewing } }) {
            Text("Review matches" + (review.pending?.total?.takeIf { it > 0 }?.let { " ($it)" } ?: ""))
        }
        Button(attrs = { classes("btn", "tonal"); onClick { importing = true } }) { Text("Import from a link") }
    }

    Div(attrs = { classes("recipes-split") }) {
        Div(attrs = { classes("recipe-list") }) {
            Div(attrs = { classes("field") }) {
                Input(InputType.Search, attrs = {
                    attr("placeholder", "Search recipes"); attr("aria-label", "Search recipes")
                    value(list.query); onInput { list.query = it.value }
                })
            }
            Div(attrs = { classes("row") }) {
                Button(attrs = { classes("chip"); if (list.category == null) classes("on"); onClick { list.category = null } }) { Text("All") }
                Category.entries.forEach { c ->
                    Button(attrs = { classes("chip"); if (list.category == c) classes("on"); onClick { list.category = c } }) { Text(c.label) }
                }
            }
            list.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
            Ul(attrs = { classes("list", "dish-list") }) {
                list.results.forEach { d ->
                    Li(attrs = {
                        if (router.sub == d.id && !reviewing) classes("on")
                        onClick { reviewing = false; router.go(Place.Recipes, d.id) }
                    }) {
                        Div(attrs = { classes("grow") }) {
                            P { Text(d.title) }
                            P(attrs = { classes("small", "muted") }) {
                                Text(listOfNotNull(
                                    Category.entries.firstOrNull { it.key == d.category }?.label,
                                    d.prep.takeIf { it != "bulk" }?.let(::prepLabel),
                                    d.prepMinutes?.let { "$it min" },
                                ).joinToString(" · "))
                            }
                        }
                    }
                }
            }
            if (list.loading) P(attrs = { classes("muted", "small") }) { Text("Loading…") }
            if (list.hasMore && !list.loading) {
                Button(attrs = { classes("btn", "text"); onClick { scope.launch { list.loadMore() } } }) { Text("Show more") }
            }
            if (!list.loading && list.results.isEmpty()) P(attrs = { classes("muted") }) { Text("No recipes match.") }
        }
        Div(attrs = { classes("recipe-pane") }) {
            when {
                reviewing -> ReviewPane(review)
                router.sub != null -> RecipeDetailPane(api, router.sub!!, household, me, router)
                else -> Div(attrs = { classes("card") }) { P(attrs = { classes("muted") }) { Text("Pick a recipe to see it with everyone's portions.") } }
            }
        }
    }

    if (importing) ImportDialog(api, onClose = { importing = false }) { id ->
        importing = false
        scope.launch { list.search(); review.load() }
        router.go(Place.Recipes, id)
    }
}

@Composable
private fun RecipeDetailPane(api: BatchWiseApi, id: String, household: Household, me: WebMe, router: Router) {
    val scope = rememberCoroutineScope()
    val model = remember { RecipeDetailModel(api) }
    val members = household.members()
    var people by remember { mutableStateOf(me.personId?.let { listOf(it) } ?: members.map { it.id }) }
    var occasion by remember { mutableStateOf("dinner") }
    var editing by remember { mutableStateOf(false) }
    var planning by remember { mutableStateOf(false) }
    var forking by remember { mutableStateOf(false) }
    var fixing by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(id, people, occasion) { model.load(id, people, me.today, occasion) }
    LaunchedEffect(model.note) { if (model.note != null) { delay(3000); model.note = null } }

    val d = model.detail
    if (d == null || d.recipe.id != id) {
        model.error?.let { Div(attrs = { classes("banner", "error") }) { Text(it) } } ?: P(attrs = { classes("muted") }) { Text("Loading…") }
        return
    }
    val r = d.recipe
    model.note?.let { Div(attrs = { classes("banner") }) { Text(it) } }
    model.error?.let { msg ->
        Div(attrs = { classes("banner", "error", "row") }) {
            Span(attrs = { classes("grow") }) { Text(msg) }
            Button(attrs = { classes("btn", "text"); onClick { model.error = null } }) { Text("Dismiss") }
        }
    }

    Div(attrs = { classes("recipe-head") }) {
        if (d.image != null) {
            Img(src = "/api/images/${d.image}", alt = "", attrs = {
                classes("hero")
                // A photo the server doesn't have (yet) leaves no empty frame.
                addEventListener("error") { e -> (e.target as? org.w3c.dom.HTMLElement)?.style?.display = "none" }
            })
        }
        Div(attrs = { classes("grow", "stack") }) {
            H2 { Text(r.title) }
            r.intro?.let { P(attrs = { classes("muted") }) { Text(it) } }
            P(attrs = { classes("small", "muted") }) {
                Text(listOfNotNull(
                    "Makes ${AmountFormat.number(r.servings, false)}",
                    prepLabel(d.prep),
                    r.prepMinutes?.let { "$it min" },
                    r.source.url,
                ).joinToString(" · "))
            }
            Div(attrs = { classes("row") }) {
                Button(attrs = { classes("btn"); onClick { planning = true } }) { Icon("i-week"); Text("Plan it") }
                Button(attrs = { classes("btn", "tonal"); onClick { editing = true } }) { Text("Edit") }
                Button(attrs = { classes("btn", "text"); onClick { forking = true } }) { Text("Make a copy") }
            }
            Div(attrs = { classes("row") }) {
                Select(attrs = {
                    classes("compact"); attr("aria-label", "Category")
                    onChange { e -> val v = e.value ?: ""; scope.launch { model.categorize(Category.entries.firstOrNull { it.key == v }) } }
                }) {
                    Option("", attrs = { if (categoryOf(r) == null) attr("selected", "") }) { Text("No category") }
                    Category.entries.forEach { c -> Option(c.key, attrs = { if (categoryOf(r) == c) attr("selected", "") }) { Text(c.label) } }
                }
                Select(attrs = {
                    classes("compact"); attr("aria-label", "How it's made")
                    onChange { e -> e.value?.let { v -> scope.launch { model.setPrep(v) } } }
                }) {
                    listOf("bulk", "fresh", "ready_to_eat").forEach { p -> Option(p, attrs = { if (d.prep == p) attr("selected", "") }) { Text(prepLabel(p).replaceFirstChar { it.uppercase() }) } }
                }
                Label(attrs = { classes("btn", "text", "file-btn") }) {
                    Text(if (d.image == null) "Add photo" else "Change photo")
                    Input(InputType.File, attrs = {
                        attr("accept", "image/jpeg,image/png,image/webp")
                        onChange { e ->
                            val file = (e.target as HTMLInputElement).files?.item(0) ?: return@onChange
                            scope.launch { model.uploadPhoto { uploadRecipePhoto(r.id, file) } }
                        }
                    })
                }
                if (d.image != null) Button(attrs = { classes("btn", "text"); onClick { scope.launch { model.removePhoto() } } }) { Text("Remove photo") }
            }
            d.prepGuess?.let { g -> P(attrs = { classes("small", "muted") }) { Text("Looks ${prepLabel(g)}; change it above if so.") } }
        }
    }

    // Each person's portion, as the phone's recipe screen shows it.
    Div(attrs = { classes("card", "stack") }) {
        Div(attrs = { classes("row") }) {
            H3(attrs = { classes("grow") }) { Text("Portions") }
            Select(attrs = { classes("compact"); attr("aria-label", "Occasion"); onChange { occasion = it.value ?: occasion } }) {
                household.allOccasions().forEach { o -> Option(o.id, attrs = { if (o.id == occasion) attr("selected", "") }) { Text(o.label) } }
            }
        }
        PeopleChips(household, people) { people = it.ifEmpty { people } }
        d.problems?.let { P(attrs = { classes("small", "error") }) { Text(it) } }
        Div(attrs = { classes("portion-grid") }) {
            d.portions.forEach { p ->
                Div(attrs = { classes("portion") }) {
                    P { Text((household.person(p.personId)?.name ?: p.personId) + " · ${kcal(p.kcal)} kcal") }
                    P(attrs = { classes("small", "muted") }) { Text("P ${kcal(p.proteinG)} g · C ${kcal(p.carbsG)} g · F ${kcal(p.fatG)} g") }
                    Ul(attrs = { classes("lines") }) { p.lines.forEach { l -> Li { Text(l.text) } } }
                    p.balancing?.let { P(attrs = { classes("small", "muted") }) { Text(it) } }
                }
            }
        }
    }

    Div(attrs = { classes("recipe-cols") }) {
        Div(attrs = { classes("card", "stack") }) {
            Div(attrs = { classes("row") }) {
                H3(attrs = { classes("grow") }) { Text("Ingredients") }
                if (r.ingredients.any { it.foodId == null && it.quantity != null }) {
                    Button(attrs = { classes("btn", "text"); if (model.busy) disabled(); onClick { scope.launch { model.matchIngredients() } } }) { Text("Match automatically") }
                }
            }
            Ul(attrs = { classes("list") }) {
                r.ingredients.forEach { i ->
                    Li {
                        Span(attrs = { classes("grow") }) { Text(lineText(i)) }
                        if (i.foodId == null && i.quantity != null) {
                            Button(attrs = { classes("chip"); onClick { fixing = i.name } }) { Text("Not matched · fix") }
                        }
                    }
                }
            }
        }
        Div(attrs = { classes("card", "stack") }) {
            H3 { Text("Steps") }
            Ol(attrs = { classes("steps") }) { r.steps.forEach { s -> Li { Text(s.text) } } }
        }
    }

    if (editing) EditRecipeDialog(model, r) { editing = false }
    if (planning) PlanRecipeDialog(model, household, me, people) { planning = false }
    if (forking) ForkDialog(model, r) { newId -> forking = false; newId?.let { router.go(Place.Recipes, it) } }
    fixing?.let { name -> FixMatchDialog(model, name) { fixing = null } }
}

@Composable
private fun ReviewPane(review: ReviewModel) {
    val scope = rememberCoroutineScope()
    H2 { Text("Review matches") }
    P(attrs = { classes("muted", "small") }) {
        Text("Ingredient names the matcher couldn't decide on, most-used first. Pick the food each one is; every recipe using that name is linked at once.")
    }
    review.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    val pending = review.pending
    if (pending == null) { P(attrs = { classes("muted") }) { Text("Loading…") }; return }
    if (pending.names.isEmpty()) { Div(attrs = { classes("card") }) { P { Text("Nothing to review.") } }; return }
    pending.names.forEach { n ->
        Div(attrs = { classes("card", "stack", "review-item") }) {
            P { Text(n.name) }
            P(attrs = { classes("small", "muted") }) { Text("${n.recipeLines} recipe line${if (n.recipeLines == 1) "" else "s"}" + if (n.inventoryItems > 0) " · ${n.inventoryItems} in the kitchen" else "") }
            Div(attrs = { classes("row") }) {
                n.candidates.take(5).forEach { c ->
                    Button(attrs = { classes("chip"); onClick { scope.launch { review.confirm(n.name, c.foodId) } }; attr("title", foodNote(c)) }) { Text(c.name) }
                }
            }
        }
    }
    if (pending.total > pending.names.size) P(attrs = { classes("muted", "small") }) { Text("${pending.total - pending.names.size} more after these.") }
}

private fun foodNote(c: FoodChoice) = listOfNotNull(c.kcalPer100g?.let { "${kcal(it)} kcal/100 g" }, c.category?.takeIf { it.isNotBlank() }).joinToString(" · ")

@Composable
private fun FixMatchDialog(model: RecipeDetailModel, name: String, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(name) }
    var results by remember { mutableStateOf<List<FoodChoice>>(emptyList()) }
    LaunchedEffect(query) {
        if (query.isBlank()) return@LaunchedEffect
        delay(250)
        results = model.searchFoods(query)
    }
    Dialog("Match “$name”", onClose) {
        P(attrs = { classes("small", "muted") }) { Text("Every recipe line named “$name” is linked to the food you pick, so it can be portioned.") }
        Div(attrs = { classes("field") }) {
            Input(InputType.Search, attrs = { value(query); onInput { query = it.value }; ref { it.focus(); onDispose {} } })
        }
        Ul(attrs = { classes("list", "results") }) {
            results.forEach { f ->
                Li {
                    Div(attrs = { classes("grow") }) {
                        P { Text(f.name) }
                        P(attrs = { classes("small", "muted") }) { Text(foodNote(f)) }
                    }
                    Button(attrs = { classes("btn", "tonal"); if (model.busy) disabled(); onClick { scope.launch { if (model.confirmMatch(name, f.foodId) != null) onClose() } } }) { Text("Use") }
                }
            }
        }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}

@Composable
private fun PlanRecipeDialog(model: RecipeDetailModel, household: Household, me: WebMe, initialPeople: List<String>, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var date by remember { mutableStateOf(me.today) }
    var occasion by remember { mutableStateOf("dinner") }
    var people by remember { mutableStateOf(initialPeople) }
    Dialog("Plan ${model.detail?.recipe?.title ?: ""}", onClose) {
        Div(attrs = { classes("row") }) {
            Div(attrs = { classes("field") }) {
                Label { Text("Day") }
                Input(InputType.Date, attrs = { value(date); onInput { date = it.value } })
            }
            Div(attrs = { classes("field") }) {
                Label { Text("Occasion") }
                Select(attrs = { onChange { occasion = it.value ?: occasion } }) {
                    household.allOccasions().forEach { o -> Option(o.id, attrs = { if (o.id == occasion) attr("selected", "") }) { Text(o.label) } }
                }
            }
        }
        PeopleChips(household, people) { people = it }
        Button(attrs = {
            classes("btn"); if (people.isEmpty() || model.busy) disabled()
            onClick { scope.launch { if (model.plan(date, occasion, people) != null) onClose() } }
        }) { Text("Add to the plan") }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}

@Composable
private fun ForkDialog(model: RecipeDetailModel, r: Recipe, onDone: (String?) -> Unit) {
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf("${r.title} (my version)") }
    Dialog("Make a copy", { onDone(null) }) {
        P(attrs = { classes("small", "muted") }) { Text("A copy you can change without touching the original. It keeps a link back to it.") }
        Div(attrs = { classes("field") }) {
            Label { Text("Title") }
            Input(InputType.Text, attrs = { value(title); onInput { title = it.value } })
        }
        Button(attrs = { classes("btn"); if (title.isBlank()) disabled(); onClick { scope.launch { model.fork(title.trim())?.let(onDone) } } }) { Text("Copy") }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}

/** A line being edited: amounts and names as text, with the parts the form doesn't show carried over. */
private data class EditLine(val quantity: String, val unit: MeasureUnit?, val name: String, val prep: String, val original: RecipeIngredient?)

@Composable
private fun EditRecipeDialog(model: RecipeDetailModel, r: Recipe, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(r.title) }
    var intro by remember { mutableStateOf(r.intro.orEmpty()) }
    var servings by remember { mutableStateOf(AmountFormat.number(r.servings, false)) }
    var lines by remember {
        mutableStateOf(r.ingredients.map { EditLine(it.quantity?.let { q -> AmountFormat.number(q, false) }.orEmpty(), it.unit, it.name, it.prep.orEmpty(), it) })
    }
    var steps by remember { mutableStateOf(r.steps.joinToString("\n") { it.text }) }
    val error = remember(lines, servings, title) {
        when {
            title.isBlank() -> "A recipe needs a title."
            servings.toDoubleOrNull()?.let { it > 0 } != true -> "Servings is a number above 0."
            lines.any { it.name.isBlank() } -> "Every ingredient needs a name."
            lines.any { it.quantity.isNotBlank() && it.quantity.toDoubleOrNull() == null } -> "Amounts are numbers, like 1.5."
            else -> null
        }
    }

    fun build(): Recipe {
        val byText = r.steps.associateBy { it.text }
        return r.copy(
            title = title.trim(),
            intro = intro.trim().ifEmpty { null },
            servings = servings.toDouble(),
            ingredients = lines.map { l ->
                val base = l.original?.takeIf { it.name == l.name.trim() } ?: RecipeIngredient(l.name.trim())
                base.copy(quantity = l.quantity.toDoubleOrNull(), unit = if (l.quantity.isBlank()) null else l.unit, prep = l.prep.trim().ifEmpty { null })
            },
            // Unchanged steps keep their timers and notes; new text is a plain step.
            steps = steps.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { byText[it] ?: Step(it) },
        )
    }

    Dialog("Edit recipe", onClose) {
        Div(attrs = { classes("field") }) { Label { Text("Title") }; Input(InputType.Text, attrs = { value(title); onInput { title = it.value } }) }
        Div(attrs = { classes("field") }) {
            Label { Text("Makes (servings)") }
            Input(InputType.Number, attrs = { value(servings); attr("step", "any"); onInput { servings = it.value?.toString().orEmpty() } })
        }
        Div(attrs = { classes("field") }) { Label { Text("Intro") }; TextArea(intro, attrs = { onInput { intro = it.value }; attr("rows", "2") }) }
        H3 { Text("Ingredients") }
        P(attrs = { classes("small", "muted") }) { Text("Amounts are for the whole recipe. Each person's portion is worked out from them.") }
        lines.forEachIndexed { idx, l ->
            Div(attrs = { classes("ing-row") }) {
                Input(InputType.Text, attrs = { classes("qty"); attr("aria-label", "Amount"); value(l.quantity); onInput { v -> lines = lines.mapIndexed { i, x -> if (i == idx) x.copy(quantity = v.value) else x } } })
                Select(attrs = { classes("compact"); attr("aria-label", "Unit"); onChange { v -> lines = lines.mapIndexed { i, x -> if (i == idx) x.copy(unit = MeasureUnit.entries.firstOrNull { it.name == v.value }) else x } } }) {
                    Option("", attrs = { if (l.unit == null) attr("selected", "") }) { Text("—") }
                    MeasureUnit.entries.forEach { u -> Option(u.name, attrs = { if (l.unit == u) attr("selected", "") }) { Text(u.name.lowercase().replace('_', ' ')) } }
                }
                Input(InputType.Text, attrs = { classes("grow"); attr("aria-label", "Ingredient"); value(l.name); onInput { v -> lines = lines.mapIndexed { i, x -> if (i == idx) x.copy(name = v.value) else x } } })
                Input(InputType.Text, attrs = { attr("aria-label", "Prep"); attr("placeholder", "prep, e.g. diced"); value(l.prep); onInput { v -> lines = lines.mapIndexed { i, x -> if (i == idx) x.copy(prep = v.value) else x } } })
                Button(attrs = { classes("btn", "text"); attr("aria-label", "Remove ${l.name}"); onClick { lines = lines.filterIndexed { i, _ -> i != idx } } }) { Text("✕") }
            }
        }
        Button(attrs = { classes("btn", "text"); onClick { lines = lines + EditLine("", MeasureUnit.G, "", "", null) } }) { Text("+ Add an ingredient") }
        Div(attrs = { classes("field") }) {
            Label { Text("Steps, one per line (what to do, not how much: amounts live in the ingredients)") }
            TextArea(steps, attrs = { onInput { steps = it.value }; attr("rows", "8") })
        }
        error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
        Button(attrs = {
            classes("btn"); if (error != null || model.busy) disabled()
            onClick { scope.launch { if (model.save(build()) != null) onClose() } }
        }) { Text("Save") }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}

@Composable
private fun ImportDialog(api: BatchWiseApi, onClose: () -> Unit, onImported: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Dialog("Import from a link", onClose) {
        P(attrs = { classes("small", "muted") }) { Text("Paste a recipe page's address. The server reads the recipe from it, then links its ingredients to foods where it's sure; Review matches has the rest.") }
        Div(attrs = { classes("field") }) {
            Input(InputType.Url, attrs = { attr("placeholder", "https://…"); value(url); onInput { url = it.value }; ref { it.focus(); onDispose {} } })
        }
        Button(attrs = {
            classes("btn"); if (busy || !url.startsWith("http")) disabled()
            onClick {
                busy = true
                scope.launch {
                    try {
                        importFromUrl(api, url).firstOrNull()?.let(onImported) ?: run { error = "No recipe was found on that page." }
                    } catch (e: ApiException) {
                        if (e.status == 401) throw e
                        error = e.message
                    } finally {
                        busy = false
                    }
                }
            }
        }) { Text(if (busy) "Importing…" else "Import") }
        error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}
