package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDates
import kotlinx.browser.document
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import kotlin.math.roundToInt

/**
 * The people the plan screens show, for names and initials: the household's members, or on a trip the whole
 * party, guests included (see [scopedTo], which narrows a household to one or the other).
 */
internal fun Household.members() = people.filter { it.kind.name == "MEMBER" || it.tripId != null }

internal fun kcal(v: Double?) = v?.roundToInt()?.toString() ?: "–"

/** What a dialog on the plan screen is showing. */
private sealed interface PlanDialog {
    data class Add(val date: String, val occasion: String) : PlanDialog
    data class Move(val meal: MealView, val date: String) : PlanDialog
    data object Create : PlanDialog
    data object Calendar : PlanDialog
}

/**
 * Week (a grid of occasions by days, with the selected day beside it) and Day (the
 * selected day full width with a strip of the week). One screen, as the two share
 * everything; the rail decides which way round it opens.
 */
@Composable
fun PlanScreen(model: PlanModel, calendar: CalendarModel, household: Household, me: WebMe, dayFirst: Boolean, water: WaterModel? = null) {
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<PlanDialog?>(null) }
    LaunchedEffect(Unit) { if (model.week == null) model.load() }

    // Arrow keys move between days, unless a field or dialog has the keyboard.
    DisposableEffect(Unit) {
        val listener: (Event) -> Unit = { e ->
            val k = e as KeyboardEvent
            val typing = (document.activeElement?.tagName ?: "") in setOf("INPUT", "SELECT", "TEXTAREA")
            if (!typing && dialog == null && (k.key == "ArrowLeft" || k.key == "ArrowRight")) {
                scope.launch { model.select(IsoDates.plusDays(model.selected, if (k.key == "ArrowLeft") -1 else 1)) }
            }
        }
        document.addEventListener("keydown", listener)
        onDispose { document.removeEventListener("keydown", listener) }
    }

    Div(attrs = { classes("page-head") }) {
        H1(attrs = { classes("grow") }) { Text(if (dayFirst) "Day" else "Week") }
        Button(attrs = { classes("btn", "text"); onClick { scope.launch { model.goToWeek(-1) } }; attr("title", "Previous week") }) { Text("‹ Previous") }
        Button(attrs = { classes("btn", "outlined"); onClick { scope.launch { model.select(model.today) } } }) { Text("Today") }
        Button(attrs = { classes("btn", "text"); onClick { scope.launch { model.goToWeek(1) } }; attr("title", "Next week") }) { Text("Next ›") }
        Button(attrs = { classes("btn", "outlined"); onClick { dialog = PlanDialog.Calendar } }) { Icon("i-week"); Text("Calendar") }
        Button(attrs = { classes("btn", "tonal"); onClick { dialog = PlanDialog.Create } }) { Icon("i-week"); Text("Create plan") }
    }
    model.error?.let { msg ->
        Div(attrs = { classes("banner", "error", "row") }) {
            Span(attrs = { classes("grow") }) { Text(msg) }
            Button(attrs = { classes("btn", "text"); onClick { model.error = null } }) { Text("Dismiss") }
        }
    }
    val week = model.week
    if (week == null) {
        P(attrs = { classes("muted") }) { Text("Loading…") }
        return
    }

    if (dayFirst) {
        WeekStrip(model, week)
        model.selectedDay?.let { DayPanel(model, household, it, onAdd = { o -> dialog = PlanDialog.Add(it.date, o) }, onMove = { m -> dialog = PlanDialog.Move(m, it.date) }) }
        if (water != null) WaterSection(water, household, model.selected)
    } else {
        Div(attrs = { classes("plan-split") }) {
            WeekGrid(model, household, week, onAdd = { d, o -> dialog = PlanDialog.Add(d, o) })
            model.selectedDay?.let { day ->
                Div(attrs = { classes("plan-side") }) {
                    DayPanel(model, household, day, onAdd = { o -> dialog = PlanDialog.Add(day.date, o) }, onMove = { m -> dialog = PlanDialog.Move(m, day.date) })
                }
            }
        }
    }

    when (val d = dialog) {
        is PlanDialog.Add -> AddMealDialog(model, household, d.date, d.occasion) { dialog = null }
        is PlanDialog.Move -> MoveMealDialog(model, household, d.meal, d.date) { dialog = null }
        PlanDialog.Create -> CreatePlanDialog(model, household) { dialog = null }
        PlanDialog.Calendar -> CalendarDialog(model, calendar, household, me) { dialog = null }
        null -> {}
    }
}

/** Every occasion any member has this week, in day-template order. */
private fun occasions(week: PlanDaysView): List<OccasionView> {
    val seen = LinkedHashMap<String, OccasionView>()
    week.days.forEach { d -> d.people.forEach { p -> p.occasions.forEach { seen.getOrPut(it.id) { it } } } }
    week.days.forEach { d -> d.meals.forEach { m -> seen.getOrPut(m.occasionId) { OccasionView(m.occasionId, m.occasionId.replaceFirstChar { it.uppercase() }) } } }
    return seen.values.toList()
}

@Composable
private fun WeekStrip(model: PlanModel, week: PlanDaysView) {
    val scope = rememberCoroutineScope()
    Div(attrs = { classes("week-strip") }) {
        week.days.forEach { d ->
            Button(attrs = {
                classes("day-pill")
                if (d.date == model.selected) classes("on")
                if (d.date == week.today) classes("today")
                onClick { scope.launch { model.select(d.date) } }
            }) {
                Span { Text(Week.label(d.date)) }
                Span(attrs = { classes("small", "muted") }) { Text("${d.meals.size} meal${if (d.meals.size == 1) "" else "s"}") }
            }
        }
    }
}

@Composable
private fun WeekGrid(model: PlanModel, household: Household, week: PlanDaysView, onAdd: (String, String) -> Unit) {
    val scope = rememberCoroutineScope()
    val names = household.members().associate { it.id to it.name }
    var dragging by remember { mutableStateOf<String?>(null) }
    val occs = occasions(week)
    Div(attrs = { classes("week-grid"); attr("role", "grid") }) {
        Div(attrs = { classes("corner") })
        week.days.forEach { d ->
            Button(attrs = {
                classes("day-head")
                if (d.date == model.selected) classes("on")
                if (d.date == week.today) classes("today")
                onClick { scope.launch { model.select(d.date) } }
            }) { Text(Week.label(d.date)) }
        }
        occs.forEach { o ->
            Div(attrs = { classes("occ-head") }) { Text(o.label) }
            week.days.forEach { d ->
                val meals = d.meals.filter { it.occasionId == o.id }
                Div(attrs = {
                    classes("cell")
                    if (d.date == model.selected) classes("on")
                    // Drop a meal here to move it to this day and occasion.
                    addEventListener("dragover") { e -> e.preventDefault() }
                    addEventListener("drop") { e ->
                        e.preventDefault()
                        val id = dragging ?: return@addEventListener
                        dragging = null
                        scope.launch { model.move(id, o.id, d.date) }
                    }
                }) {
                    meals.forEach { m ->
                        Button(attrs = {
                            classes("meal-chip", m.kind)
                            if (m.eatenBy.isNotEmpty() && m.eatenBy.containsAll(m.people)) classes("eaten")
                            attr("draggable", "true")
                            attr("title", m.title + " · " + m.people.mapNotNull { names[it] }.joinToString())
                            addEventListener("dragstart") { dragging = m.entryId }
                            onClick { scope.launch { model.select(d.date) } }
                        }) {
                            Span(attrs = { classes("meal-title") }) { Text(m.title) }
                            Span(attrs = { classes("initials") }) { Text(m.people.mapNotNull { names[it]?.take(1) }.joinToString("")) }
                        }
                    }
                    Button(attrs = {
                        classes("add-slot")
                        attr("aria-label", "Add a meal: ${o.label}, ${Week.label(d.date)}")
                        onClick { onAdd(d.date, o.id) }
                    }) { Text("+") }
                }
            }
        }
    }
}

@Composable
private fun DayPanel(model: PlanModel, household: Household, day: PlanDayView, onAdd: (String) -> Unit, onMove: (MealView) -> Unit) {
    val scope = rememberCoroutineScope()
    val names = household.members().associate { it.id to it.name }
    H2 { Text(Week.label(day.date) + if (day.date == model.today) " · Today" else "") }

    // Each person's day against their target, as on the phone.
    Div(attrs = { classes("people-days") }) {
        day.people.forEach { p ->
            val target = p.targetKcal
            val pct = if (target != null && target > 0) (p.plannedKcal / target * 100).coerceIn(0.0, 130.0) else 0.0
            Div(attrs = { classes("person-day") }) {
                Div(attrs = { classes("row") }) {
                    Span(attrs = { classes("avatar", "small-avatar"); attr("aria-hidden", "true") }) { Text(io.github.wellnoted.batchwise.core.people.Avatars.of(household, p.personId)) }
                    Span(attrs = { classes("grow") }) { Text(p.name) }
                    Span(attrs = { classes("small", "muted") }) { Text("${kcal(p.plannedKcal)} / ${kcal(target)} kcal") }
                }
                Div(attrs = { classes("bar") }) {
                    Div(attrs = { classes("fill"); if (pct > 105) classes("over"); style { property("width", "${pct.coerceAtMost(100.0)}%") } })
                }
                P(attrs = { classes("small", "muted") }) {
                    Text("P ${kcal(p.proteinG)} g · C ${kcal(p.carbsG)} g · F ${kcal(p.fatG)} g · eaten ${kcal(p.eatenKcal)} kcal")
                }
            }
        }
    }

    val occs = LinkedHashMap<String, String>()
    day.people.forEach { p -> p.occasions.forEach { occs.getOrPut(it.id) { it.label } } }
    day.meals.forEach { m -> occs.getOrPut(m.occasionId) { m.occasionId.replaceFirstChar { it.uppercase() } } }
    occs.forEach { (id, label) ->
        Div(attrs = { classes("occasion-block") }) {
            Div(attrs = { classes("row") }) {
                H3(attrs = { classes("grow") }) { Text(label) }
                Button(attrs = { classes("btn", "text"); onClick { onAdd(id) } }) { Text("+ Add") }
            }
            day.meals.filter { it.occasionId == id }.forEach { m -> MealCard(model, m, names, onMove = { onMove(m) }) }
        }
    }
    if (model.busy) P(attrs = { classes("small", "muted") }) { Text("Saving…") }
}

@Composable
private fun MealCard(model: PlanModel, m: MealView, names: Map<String, String>, onMove: () -> Unit) {
    val scope = rememberCoroutineScope()
    var confirmRemove by remember(m.entryId) { mutableStateOf(false) }
    Div(attrs = { classes("card", "meal-card", m.kind) }) {
        Div(attrs = { classes("row") }) {
            if (m.image != null) {
                org.jetbrains.compose.web.dom.Img(src = "/api/images/${m.image}", alt = "", attrs = {
                    classes("thumb")
                    // A photo the server doesn't have (yet) leaves no empty frame.
                    addEventListener("error") { e -> (e.target as? org.w3c.dom.HTMLElement)?.style?.display = "none" }
                })
            }
            Div(attrs = { classes("grow") }) {
                P { Text(m.title) }
                P(attrs = { classes("small", "muted") }) {
                    Text(listOfNotNull(m.cookedOn?.let { "cooked $it" }, m.note, m.kcal?.let { "about ${kcal(it)} kcal each" }).joinToString(" · "))
                }
            }
            if (m.kind == "recipe" && m.cookedOn == null) {
                Button(attrs = { classes("btn", "text"); attr("title", "Takes what it used out of the kitchen and boxes leftovers"); onClick { scope.launch { model.cooked(m.entryId) } } }) { Text("Cooked") }
            }
            Button(attrs = { classes("btn", "text"); onClick { onMove() } }) { Text("Move") }
            if (confirmRemove) {
                Button(attrs = { classes("btn", "danger"); onClick { scope.launch { model.remove(m.entryId) } } }) { Text("Remove") }
                Button(attrs = { classes("btn", "text"); onClick { confirmRemove = false } }) { Text("Keep") }
            } else {
                Button(attrs = { classes("btn", "text"); onClick { confirmRemove = true } }) { Text("Remove") }
            }
        }
        Ul(attrs = { classes("list", "portions") }) {
            m.people.forEach { pid ->
                val p = m.portions.firstOrNull { it.personId == pid }
                val ate = pid in m.eatenBy
                Li {
                    Label(attrs = { classes("eat") }) {
                        Input(InputType.Checkbox, attrs = {
                            checked(ate)
                            onChange { scope.launch { model.eaten(m.entryId, pid, !ate) } }
                        })
                        Text(names[pid] ?: pid)
                    }
                    Div(attrs = { classes("grow") }) {
                        if (p != null) {
                            var open by remember(m.entryId, pid) { mutableStateOf(false) }
                            Button(attrs = { classes("link-btn"); attr("aria-expanded", open.toString()); onClick { open = !open } }) {
                                Text((if (open) "▾ " else "▸ ") + "${kcal(p.kcal)} kcal" + (p.share?.let { " · ${shareText(it)} of the recipe" } ?: "") +
                                    if (p.servings != 1.0 && p.share == null) " · ×${p.servings}" else "")
                            }
                            if (open) {
                                Ul(attrs = { classes("lines") }) { p.lines.forEach { l -> Li(attrs = { if (l.recorded) classes("recorded") }) { Text(l.text) } } }
                                p.balancing?.let { P(attrs = { classes("small", "muted") }) { Text(it) } }
                            }
                        } else if (m.kind == "recipe") {
                            Span(attrs = { classes("small", "muted") }) { Text("Can't be portioned yet") }
                        }
                    }
                    if (m.kind == "recipe") PortionMenu(model, m.entryId, pid, p)
                }
            }
        }
    }
}

private fun shareText(share: Double): String = when {
    share == 0.5 -> "half"
    share == 0.25 -> "a quarter"
    1.0 / share == (1.0 / share).roundToInt().toDouble() -> "1/${(1.0 / share).roundToInt()}"
    else -> "${(share * 100).roundToInt()}%"
}

/** "Had more or less": the phone's portion choices, as a compact menu. */
@Composable
private fun PortionMenu(model: PlanModel, entryId: String, personId: String, p: PortionView?) {
    val scope = rememberCoroutineScope()
    Select(attrs = {
        classes("compact")
        attr("aria-label", "Portion")
        onChange { e ->
            val v = e.value ?: return@onChange
            scope.launch {
                when {
                    v.startsWith("x") -> model.portion(entryId, personId, scale = v.drop(1).toDouble(), share = if (p?.share != null) 0.0 else null)
                    v.startsWith("split") -> model.portion(entryId, personId, share = 1.0 / v.drop(5).toInt())
                }
            }
        }
    }) {
        Option("", attrs = { attr("selected", ""); attr("disabled", "") }) { Text("Had…") }
        listOf(0.5 to "Half", 0.75 to "Three quarters", 1.0 to "Their portion", 1.25 to "A bit more", 1.5 to "Half again", 2.0 to "Double").forEach { (x, label) ->
            Option("x$x") { Text(label) }
        }
        listOf(2, 3, 4).forEach { n -> Option("split$n") { Text("1/$n of the whole recipe") } }
    }
}

// ---- Dialogs ----

@Composable
internal fun Dialog(title: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    DisposableEffect(Unit) {
        val listener: (Event) -> Unit = { e -> if ((e as KeyboardEvent).key == "Escape") onClose() }
        document.addEventListener("keydown", listener)
        onDispose { document.removeEventListener("keydown", listener) }
    }
    Div(attrs = { classes("scrim"); onClick { e -> if (e.target == e.currentTarget) onClose() } }) {
        Div(attrs = { classes("dialog"); attr("role", "dialog"); attr("aria-label", title) }) {
            Div(attrs = { classes("row") }) {
                H2(attrs = { classes("grow") }) { Text(title) }
                Button(attrs = { classes("btn", "text"); onClick { onClose() } }) { Text("Close") }
            }
            content()
        }
    }
}

/** Who eats at [occasion] on [date] by default: members whose day template has it, else everyone. */
private fun defaultPeople(model: PlanModel, household: Household, date: String, occasion: String): List<String> {
    val day = model.week?.days?.firstOrNull { it.date == date }
    val withIt = day?.people?.filter { p -> p.occasions.any { it.id == occasion } }?.map { it.personId }.orEmpty()
    return withIt.ifEmpty { household.members().map { it.id } }
}

@Composable
internal fun PeopleChips(household: Household, chosen: List<String>, onChange: (List<String>) -> Unit) {
    Div(attrs = { classes("row") }) {
        household.members().forEach { p ->
            val on = p.id in chosen
            Button(attrs = {
                classes("chip"); if (on) classes("on")
                attr("aria-pressed", on.toString())
                onClick { onChange(if (on) chosen - p.id else chosen + p.id) }
            }) { Text(p.name) }
        }
    }
}

@Composable
private fun AddMealDialog(model: PlanModel, household: Household, date: String, occasion: String, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var people by remember { mutableStateOf(defaultPeople(model, household, date, occasion)) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<DishSummary>>(emptyList()) }
    var outside by remember { mutableStateOf(false) }
    var outsideName by remember { mutableStateOf("") }
    var outsideKcal by remember { mutableStateOf("") }
    val label = model.week?.days?.flatMap { d -> d.people.flatMap { it.occasions } }?.firstOrNull { it.id == occasion }?.label ?: occasion

    // Search as you type, after a short pause.
    LaunchedEffect(query) {
        if (query.isBlank()) { results = emptyList(); return@LaunchedEffect }
        delay(250)
        results = model.search(query)
    }

    Dialog("Add to $label, ${Week.label(date)}", onClose) {
        P(attrs = { classes("small", "muted") }) { Text("Who's eating") }
        PeopleChips(household, people) { people = it }
        Div(attrs = { classes("row") }) {
            Button(attrs = { classes("chip"); if (!outside) classes("on"); onClick { outside = false } }) { Text("A recipe") }
            Button(attrs = { classes("chip"); if (outside) classes("on"); onClick { outside = true } }) { Text("Eating out") }
        }
        if (!outside) {
            Div(attrs = { classes("field") }) {
                Input(InputType.Search, attrs = {
                    attr("placeholder", "Search recipes")
                    // autofocus doesn't apply to a field added after the page loaded.
                    ref { it.focus(); onDispose {} }
                    value(query); onInput { query = it.value }
                })
            }
            Ul(attrs = { classes("list", "results") }) {
                results.forEach { r ->
                    Li {
                        Div(attrs = { classes("grow") }) {
                            P { Text(r.title) }
                            P(attrs = { classes("small", "muted") }) { Text(listOfNotNull(r.category.takeIf { it.isNotBlank() }, r.prep.takeIf { it != "bulk" }, r.prepMinutes?.let { "$it min" }).joinToString(" · ")) }
                        }
                        Button(attrs = {
                            classes("btn", "tonal")
                            if (people.isEmpty() || model.busy) disabled()
                            onClick { scope.launch { if (model.addRecipe(date, occasion, people, r.id)) onClose() } }
                        }) { Text("Add") }
                    }
                }
            }
            if (query.isNotBlank() && results.isEmpty()) P(attrs = { classes("muted", "small") }) { Text("No recipes match yet.") }
        } else {
            Div(attrs = { classes("field") }) {
                Label { Text("What they're having") }
                Input(InputType.Text, attrs = { attr("placeholder", "e.g. Chipotle: chicken burrito bowl"); value(outsideName); onInput { outsideName = it.value } })
            }
            Div(attrs = { classes("field") }) {
                Label { Text("About how many kcal each (optional)") }
                Input(InputType.Number, attrs = { value(outsideKcal); onInput { outsideKcal = it.value?.toString().orEmpty() } })
            }
            Button(attrs = {
                classes("btn")
                if (people.isEmpty() || outsideName.isBlank() || model.busy) disabled()
                onClick { scope.launch { if (model.addOutside(date, occasion, people, outsideName.trim(), outsideKcal.toDoubleOrNull())) onClose() } }
            }) { Text("Add") }
        }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}

@Composable
private fun MoveMealDialog(model: PlanModel, household: Household, meal: MealView, from: String, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var date by remember { mutableStateOf(from) }
    var occasion by remember { mutableStateOf(meal.occasionId) }
    val occs = model.week?.let { occasions(it) }.orEmpty()
    Dialog("Move ${meal.title}", onClose) {
        Div(attrs = { classes("row") }) {
            Div(attrs = { classes("field") }) {
                Label { Text("Day") }
                Input(InputType.Date, attrs = { value(date); onInput { date = it.value } })
            }
            Div(attrs = { classes("field") }) {
                Label { Text("Occasion") }
                Select(attrs = { onChange { occasion = it.value ?: occasion } }) {
                    occs.forEach { o -> Option(o.id, attrs = { if (o.id == occasion) attr("selected", "") }) { Text(o.label) } }
                }
            }
        }
        P(attrs = { classes("small", "muted") }) { Text("It stays the same meal: cooked state, who has eaten it and its containers go with it.") }
        Button(attrs = {
            classes("btn"); if (model.busy) disabled()
            onClick { scope.launch { if (model.move(meal.entryId, occasion, date)) onClose() } }
        }) { Text("Move") }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}

@Composable
private fun CreatePlanDialog(model: PlanModel, household: Household, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val week = model.week ?: return
    val occs = occasions(week)
    val days = Week.days(model.monday).filter { it >= week.today }.ifEmpty { Week.days(model.monday) }
    var chosenDays by remember { mutableStateOf(days) }
    var chosenOccasions by remember { mutableStateOf(occs.map { it.id }.filter { it == "lunch" || it == "dinner" }.ifEmpty { occs.take(1).map { it.id } }) }
    var people by remember { mutableStateOf(household.members().map { it.id }) }
    var perCook by remember { mutableStateOf(3) }
    var seed by remember { mutableStateOf(0) }
    var preview by remember { mutableStateOf<PlanPreview?>(null) }
    var applied by remember { mutableStateOf(false) }
    val names = household.members().associate { it.id to it.name }

    fun request(apply: Boolean) = model.planRequest(chosenDays, chosenOccasions, people, perCook, seed, apply)

    Dialog("Create plan", onClose) {
        if (!applied) {
            P(attrs = { classes("small", "muted") }) { Text("Days") }
            Div(attrs = { classes("row") }) {
                Week.days(model.monday).forEach { d ->
                    val on = d in chosenDays
                    Button(attrs = { classes("chip"); if (on) classes("on"); onClick { chosenDays = if (on) chosenDays - d else (chosenDays + d).sorted(); preview = null } }) { Text(Week.label(d)) }
                }
            }
            P(attrs = { classes("small", "muted") }) { Text("Occasions") }
            Div(attrs = { classes("row") }) {
                occs.forEach { o ->
                    val on = o.id in chosenOccasions
                    Button(attrs = { classes("chip"); if (on) classes("on"); onClick { chosenOccasions = if (on) chosenOccasions - o.id else chosenOccasions + o.id; preview = null } }) { Text(o.label) }
                }
            }
            P(attrs = { classes("small", "muted") }) { Text("Who") }
            PeopleChips(household, people) { people = it; preview = null }
            Div(attrs = { classes("field") }) {
                Label { Text("Cook once, eat for") }
                Select(attrs = { onChange { perCook = it.value?.toIntOrNull() ?: 3; preview = null } }) {
                    (1..7).forEach { n -> Option(n.toString(), attrs = { if (n == perCook) attr("selected", "") }) { Text(if (n == 1) "1 day (cook every day)" else "$n days") } }
                }
            }
            Div(attrs = { classes("row") }) {
                Button(attrs = {
                    classes("btn", "tonal")
                    if (chosenDays.isEmpty() || chosenOccasions.isEmpty() || people.isEmpty()) disabled()
                    onClick { scope.launch { preview = model.createPlan(request(apply = false)) } }
                }) { Text(if (preview == null) "Preview" else "Preview again") }
                if (preview != null) {
                    Button(attrs = { classes("btn", "text"); onClick { seed += 1; scope.launch { preview = model.createPlan(request(apply = false)) } } }) { Text("Shuffle") }
                    Button(attrs = {
                        classes("btn"); if (model.busy) disabled()
                        onClick { scope.launch { model.createPlan(request(apply = true))?.let { preview = it; applied = true } } }
                    }) { Text("Save plan") }
                }
            }
        } else {
            P { Text("Saved. Swap any recipe below, or close.") }
        }
        preview?.let { pv ->
            pv.notes.forEach { P(attrs = { classes("small", "muted") }) { Text(it) } }
            Ul(attrs = { classes("list") }) {
                pv.chunks.forEach { c ->
                    Li {
                        Div(attrs = { classes("grow") }) {
                            P { Text(c.title + if (c.fresh) " · fresh" else "") }
                            P(attrs = { classes("small", "muted") }) { Text("${c.occasion} · ${c.days.joinToString { Week.label(it) }} · ${c.people.mapNotNull { names[it] }.joinToString()}") }
                        }
                        if (applied && c.alternatives.isNotEmpty()) {
                            Select(attrs = {
                                classes("compact")
                                onChange { e -> val id = e.value ?: return@onChange; scope.launch { model.swapChunk(c, id) } }
                            }) {
                                Option("", attrs = { attr("selected", ""); attr("disabled", "") }) { Text("Swap for…") }
                                c.alternatives.forEach { a -> Option(a.id) { Text(a.title) } }
                            }
                        }
                    }
                }
            }
        }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}

/** Download the plan as `.ics`, or make a feed link a calendar app keeps refreshing. */
@Composable
private fun CalendarDialog(model: PlanModel, calendar: CalendarModel, household: Household, me: WebMe, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var weeks by remember { mutableStateOf(1) }
    var person by remember { mutableStateOf(me.personId) }
    var feedName by remember { mutableStateOf("") }
    var feedPerson by remember { mutableStateOf(me.personId) }
    var copied by remember { mutableStateOf(false) }
    val names = household.members().associate { it.id to it.name }
    LaunchedEffect(Unit) { calendar.load() }

    Dialog("Calendar", onClose) {
        H3 { Text("Download") }
        P(attrs = { classes("small", "muted") }) { Text("An .ics file to import into any calendar once. It doesn't update; download again after changing the plan.") }
        Div(attrs = { classes("row") }) {
            listOf(1 to "This week", 4 to "4 weeks").forEach { (n, label) ->
                Button(attrs = { classes("chip"); if (weeks == n) classes("on"); onClick { weeks = n } }) { Text(label) }
            }
        }
        WhoChips(household, person) { person = it }
        org.jetbrains.compose.web.dom.A(href = CalendarModel.downloadUrl(model.monday, weeks, person), attrs = {
            classes("btn"); attr("download", "")
        }) { Text("Download .ics") }

        H3 { Text("Subscribe") }
        P(attrs = { classes("small", "muted") }) {
            Text(
                "A private link your calendar app checks for changes, so the plan stays current there. " +
                    "It covers two weeks back and six ahead. Anyone with the link can see those meals, so keep it to your own devices, and revoke it here if it leaks. " +
                    "It works where this page works (your tailnet or home network): Outlook or Apple Calendar on your own computer or phone can use it, Google Calendar can't reach it.",
            )
        }
        calendar.created?.let { f ->
            Div(attrs = { classes("card", "filled", "stack") }) {
                P { Text("Your link for " + f.name + ". It's shown only now:") }
                Input(InputType.Text, attrs = {
                    attr("readonly", ""); classes("feed-url"); value(f.url.orEmpty())
                    onClick { e -> (e.target as? org.w3c.dom.HTMLInputElement)?.select() }
                })
                Div(attrs = { classes("row") }) {
                    Button(attrs = {
                        classes("btn", "tonal")
                        onClick {
                            val clip = kotlinx.browser.window.navigator.asDynamic().clipboard
                            // The clipboard needs https or localhost; on plain http the link is selected for Ctrl+C instead.
                            if (clip != null && clip.writeText != null) {
                                clip.writeText(f.url)
                                copied = true
                            } else {
                                (document.querySelector("input.feed-url") as? org.w3c.dom.HTMLInputElement)?.select()
                            }
                        }
                    }) { Text(if (copied) "Copied" else "Copy link") }
                    Button(attrs = { classes("btn", "text"); onClick { calendar.dismissCreated(); copied = false } }) { Text("Done") }
                }
                P(attrs = { classes("small", "muted") }) {
                    Text("Outlook: Add calendar, then Subscribe from web. Apple Calendar: File, New Calendar Subscription. iPhone: Settings, Calendar, Accounts, Add Subscribed Calendar.")
                }
            }
        }
        if (calendar.feeds.isNotEmpty()) {
            Ul(attrs = { classes("list") }) {
                calendar.feeds.forEach { f ->
                    Li {
                        Div(attrs = { classes("grow") }) {
                            P { Text(f.name) }
                            P(attrs = { classes("small", "muted") }) { Text((f.personId?.let { names[it] } ?: "Everyone") + " · made on " + f.createdBy + " · " + f.createdAt.take(10)) }
                        }
                        Button(attrs = { classes("btn", "text"); onClick { scope.launch { calendar.revoke(f.id) } } }) { Text("Revoke") }
                    }
                }
            }
        }
        Div(attrs = { classes("field") }) {
            Label { Text("New feed name") }
            Input(InputType.Text, attrs = { attr("placeholder", "e.g. Thomas's meals"); value(feedName); onInput { feedName = it.value } })
        }
        WhoChips(household, feedPerson) { feedPerson = it }
        Button(attrs = {
            classes("btn")
            onClick { scope.launch { calendar.create(feedName, feedPerson); feedName = ""; copied = false } }
        }) { Text("Make a feed link") }
        calendar.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}

/** Everyone, or one member. */
@Composable
private fun WhoChips(household: Household, chosen: String?, onPick: (String?) -> Unit) {
    Div(attrs = { classes("row") }) {
        Button(attrs = { classes("chip"); if (chosen == null) classes("on"); onClick { onPick(null) } }) { Text("Everyone") }
        household.members().forEach { p ->
            Button(attrs = { classes("chip"); if (chosen == p.id) classes("on"); onClick { onPick(p.id) } }) { Text(p.name) }
        }
    }
}
