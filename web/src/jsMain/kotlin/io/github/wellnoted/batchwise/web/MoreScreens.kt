package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.household.Household
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.events.KeyboardEvent
import kotlin.math.roundToInt

// ---- Assistant chat ----

@Composable
fun AssistantScreen(model: AssistantModel) {
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { if (model.agents == null) model.load() }
    fun send() {
        val t = text
        if (t.isBlank() || model.waiting) return
        text = ""
        scope.launch { model.send(t) }
    }
    Div(attrs = { classes("page-head") }) {
        Div(attrs = { classes("grow") }) {
            H1 { Text("Assistant") }
            P(attrs = { classes("muted", "small") }) { Text("An agent on the server that plans, shops and fills the kitchen through BatchWise's own tools. Its changes show in History.") }
        }
        if (model.lines.isNotEmpty()) Button(attrs = { classes("btn", "outlined"); if (model.waiting) disabled(); onClick { model.newChat() } }) { Text("New chat") }
    }
    val agents = model.agents
    when {
        agents == null -> P(attrs = { classes("muted") }) { Text("Loading…") }
        agents.isEmpty() -> Div(attrs = { classes("card") }) {
            P { Text(model.error ?: "No assistant is set up on this server.") }
            P(attrs = { classes("muted", "small") }) { Text("The server runs Claude Code or Codex when one is installed and signed in where the server runs. See SERVER.md, \"Assistant bridge\".") }
        }
        else -> {
            Div(attrs = { classes("row") }) {
                agents.forEach { a ->
                    Button(attrs = { classes("chip"); if (model.agent == a.id) classes("on"); onClick { model.agent = a.id; model.model = null } }) { Text(a.name) }
                }
                agents.firstOrNull { it.id == model.agent }?.takeIf { it.models.isNotEmpty() }?.let { a ->
                    Select(attrs = { classes("compact"); attr("aria-label", "Model"); onChange { v -> model.model = v.value?.takeIf { it.isNotEmpty() } } }) {
                        Option("", attrs = { if (model.model == null) attr("selected", "") }) { Text("Default" + (a.defaultModel?.let { " ($it)" } ?: "")) }
                        a.models.forEach { m -> Option(m.id, attrs = { if (model.model == m.id) attr("selected", "") }) { Text(m.name) } }
                    }
                }
            }
            Div(attrs = { classes("chat") }) {
                if (model.lines.isEmpty()) P(attrs = { classes("muted") }) { Text("Ask for a plan for the week, what to cook tonight, or to put a shop away.") }
                model.lines.forEach { l ->
                    Div(attrs = { classes("bubble", if (l.fromYou) "you" else "agent"); if (l.failed) classes("failed") }) {
                        l.agent?.let { P(attrs = { classes("small", "muted") }) { Text(it) } }
                        l.text.split("\n").forEach { line -> if (line.isBlank()) Div(attrs = { classes("gap") }) else P { Text(line) } }
                        if (l.actions.isNotEmpty()) Ul(attrs = { classes("changes") }) {
                            l.actions.forEach { a -> Li { Text((if (a.isError) "✕ " else "✓ ") + a.summary) } }
                        }
                    }
                }
                if (model.waiting) P(attrs = { classes("muted", "small") }) { Text("Working… a long request can take a minute or two.") }
            }
            Div(attrs = { classes("row", "composer") }) {
                TextArea(attrs = {
                    classes("grow"); attr("rows", "2"); attr("aria-label", "Message"); attr("placeholder", "Message (Enter sends, Shift+Enter for a new line)"); value(text)
                    onInput { text = it.value }
                    onKeyDown { e ->
                        val k = e.nativeEvent as KeyboardEvent
                        if (k.key == "Enter" && !k.shiftKey) { e.preventDefault(); send() }
                    }
                })
                Button(attrs = { classes("btn"); if (text.isBlank() || model.waiting) disabled(); onClick { send() } }) { Text("Send") }
            }
        }
    }
}

// ---- Water and drinks, under the Day view ----

@Composable
fun WaterSection(model: WaterModel, household: Household, date: String) {
    val scope = rememberCoroutineScope()
    val members = household.members()
    LaunchedEffect(date, members.map { it.id }) { model.load(date, members.map { it.id }) }
    var adding by remember { mutableStateOf(false) }
    H3 { Text("Water and drinks") }
    model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    Div(attrs = { classes("people-days") }) {
        members.forEach { p ->
            val w = model.water[p.id] ?: return@forEach
            if (!w.on) return@forEach
            val pct = if (w.goalMl > 0) (w.totalMl.toDouble() / w.goalMl * 100).coerceIn(0.0, 100.0) else 0.0
            Div(attrs = { classes("person-day") }) {
                Div(attrs = { classes("row") }) {
                    Span(attrs = { classes("avatar", "small-avatar"); attr("aria-hidden", "true") }) { Text(io.github.wellnoted.batchwise.core.people.Avatars.default(household, p.id)) }
                    Span(attrs = { classes("grow") }) { Text(p.name) }
                }
                Div(attrs = { classes("bar", "water") }) { Div(attrs = { classes("fill"); style { property("width", "$pct%") } }) }
                P(attrs = { classes("small", "muted") }) { Text("${w.metric} · ${w.imperial}") }
                Div(attrs = { classes("row") }) {
                    Button(attrs = { classes("btn", "text"); if (model.busy) disabled(); onClick { scope.launch { model.addWater(p.id, "glass") } } }) { Text("+ Glass (${w.glassMl} ml)") }
                    Button(attrs = { classes("btn", "text"); if (model.busy) disabled(); onClick { scope.launch { model.addWater(p.id, "bottle") } } }) { Text("+ Bottle (${w.bottleMl} ml)") }
                    if (w.addsMl.isNotEmpty()) Button(attrs = { classes("btn", "text"); if (model.busy) disabled(); onClick { scope.launch { model.removeLastWater(p.id) } } }) { Text("Undo last") }
                }
            }
        }
    }
    val drinks = model.drinks?.drinks?.filter { it.date == date }.orEmpty()
    if (drinks.isNotEmpty()) Ul(attrs = { classes("list") }) {
        drinks.forEach { d ->
            Li {
                Div(attrs = { classes("grow") }) {
                    P { Text(d.name + if (d.alcoholic) " 🍷" else "") }
                    P(attrs = { classes("muted", "small") }) { Text("${d.kcalPerDrink.roundToInt()} kcal each" + (d.occasionId?.takeIf { !d.onItsOwn }?.let { " · with $it" } ?: "")) }
                }
                d.people.forEach { id ->
                    val count = d.counts[id] ?: 0.0
                    val name = household.person(id)?.name ?: id
                    Span(attrs = { classes("small") }) { Text(name) }
                    Button(attrs = { classes("btn", "text"); if (model.busy) disabled(); attr("aria-label", "One less for $name"); onClick { scope.launch { model.setCount(d, id, count - 1) } } }) { Text("−") }
                    Span(attrs = { classes("count") }) { Text(if (count % 1.0 == 0.0) count.toInt().toString() else count.toString()) }
                    Button(attrs = { classes("btn", "text"); if (model.busy) disabled(); attr("aria-label", "One more for $name"); onClick { scope.launch { model.setCount(d, id, count + 1) } } }) { Text("+") }
                }
                Button(attrs = { classes("btn", "text"); if (model.busy) disabled(); onClick { scope.launch { model.removeDrink(d) } } }) { Text("Remove") }
            }
        }
    }
    model.drinks?.totals?.filter { it.date == date && it.drinks > 0 }?.takeIf { it.isNotEmpty() }?.let { totals ->
        P(attrs = { classes("small", "muted") }) {
            Text(totals.joinToString(" · ") { t ->
                "${household.person(t.personId)?.name ?: t.personId}: ${t.kcal.roundToInt()} kcal from drinks" + if (t.standardDrinks > 0) ", ${(t.standardDrinks * 10).roundToInt() / 10.0} standard drinks" else ""
            })
        }
    }
    Button(attrs = { classes("btn", "text"); onClick { adding = true } }) { Text("+ Add a drink") }
    if (adding) AddDrinkDialog(model, household, onClose = { adding = false })
}

@Composable
private fun AddDrinkDialog(model: WaterModel, household: Household, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val members = household.members()
    var person by remember { mutableStateOf(members.firstOrNull()?.id) }
    var name by remember { mutableStateOf("") }
    var kcal by remember { mutableStateOf("") }
    var abv by remember { mutableStateOf("") }
    var ml by remember { mutableStateOf("") }
    Dialog("Add a drink", onClose) {
        Div(attrs = { classes("row") }) {
            members.forEach { p -> Button(attrs = { classes("chip"); if (person == p.id) classes("on"); onClick { person = p.id } }) { Text(p.name) } }
        }
        Div(attrs = { classes("field") }) {
            Label(forId = "d-name") { Text("Drink") }
            Input(InputType.Text, attrs = { id("d-name"); attr("placeholder", "e.g. Oat latte"); value(name); onInput { name = it.value } })
        }
        Div(attrs = { classes("row") }) {
            Div(attrs = { classes("field") }) { Label(forId = "d-kcal") { Text("kcal each") }; Input(InputType.Text, attrs = { id("d-kcal"); classes("qty"); value(kcal); onInput { kcal = it.value } }) }
            Div(attrs = { classes("field") }) { Label(forId = "d-abv") { Text("ABV %") }; Input(InputType.Text, attrs = { id("d-abv"); classes("qty"); attr("placeholder", "none"); value(abv); onInput { abv = it.value } }) }
            Div(attrs = { classes("field") }) { Label(forId = "d-ml") { Text("Size, ml") }; Input(InputType.Text, attrs = { id("d-ml"); classes("qty"); value(ml); onInput { ml = it.value } }) }
        }
        P(attrs = { classes("small", "muted") }) { Text("A drink with alcohol needs its ABV and size. It's refused for someone who avoids alcohol.") }
        Button(attrs = {
            classes("btn"); if (name.isBlank() || person == null || model.busy) disabled()
            onClick { scope.launch { if (model.addDrink(person!!, name, kcal.toDoubleOrNull(), abv.toDoubleOrNull(), ml.toDoubleOrNull())) onClose() } }
        }) { Text("Add") }
        model.error?.let { P(attrs = { classes("error", "small") }) { Text(it) } }
    }
}
